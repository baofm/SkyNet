#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <mutex>
#include <sys/mman.h>
#include <unistd.h>

#define LOG_TAG "SkyNet-NativeSSL"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

using CustomVerifyCb = int (*)(void *ssl, uint8_t *out_alert);
using VerifyCb = int (*)(int preverify_ok, void *x509_ctx);

using FnCtxSetCustomVerify = void (*)(void *ctx, int mode, CustomVerifyCb cb);
using FnSslSetCustomVerify = void (*)(void *ssl, int mode, CustomVerifyCb cb);
using FnCtxSetVerify = void (*)(void *ctx, int mode, VerifyCb cb);
using FnSslSetVerify = void (*)(void *ssl, int mode, VerifyCb cb);
using FnGetVerifyResult = long (*)(const void *ssl);
using FnSslNew = void *(*)(void *ctx);
using FnDlsym = void *(*)(void *handle, const char *symbol);

// BoringSSL ssl_verify_result_t:
//   0 = ssl_verify_ok
//   1 = ssl_verify_invalid
//   2 = ssl_verify_retry
int trust_all_custom_verify(void * /*ssl*/, uint8_t * /*out_alert*/) {
    return 0;
}

constexpr int kMaxSlots = 16;

// Per-symbol multi-library trampoline pools so multiple BoringSSL/OpenSSL
// implementations (e.g., libssl.so + libttboringssl.so + libcronet.so) can
// coexist in the same process and each forwards to its own original function.
template <typename Fn>
struct HookPool {
    Fn orig[kMaxSlots]{};
    int count = 0;

    int get_or_alloc(Fn fn) {
        for (int i = 0; i < count; ++i) {
            if (orig[i] == fn) return i;
        }
        if (count >= kMaxSlots) return -1;
        int idx = count++;
        orig[idx] = fn;
        return idx;
    }
};

std::mutex g_hook_mutex;

HookPool<FnCtxSetCustomVerify> g_ctx_custom_pool;
HookPool<FnSslSetCustomVerify> g_ssl_custom_pool;
HookPool<FnCtxSetVerify> g_ctx_verify_pool;
HookPool<FnSslSetVerify> g_ssl_verify_pool;
HookPool<FnSslNew> g_ssl_new_pool;
HookPool<CustomVerifyCb> g_custom_cb_pool;

FnSslSetCustomVerify g_ssl_new_set_custom[kMaxSlots]{};
constexpr int kMaxWrappedCtxs = 64;
void *g_wrapped_ctxs[kMaxWrappedCtxs]{};
int g_wrapped_ctx_count = 0;

FnDlsym g_orig_dlsym = nullptr;

std::atomic<int> g_verify_override_logs{0};
std::atomic<int> g_ssl_new_override_logs{0};

void record_wrapped_ctx(void *ctx) {
    if (!ctx) return;
    std::lock_guard<std::mutex> lock(g_hook_mutex);
    for (int i = 0; i < g_wrapped_ctx_count; ++i) {
        if (g_wrapped_ctxs[i] == ctx) return;
    }
    if (g_wrapped_ctx_count < kMaxWrappedCtxs) {
        g_wrapped_ctxs[g_wrapped_ctx_count++] = ctx;
    }
}

bool is_wrapped_ctx(void *ctx) {
    if (!ctx) return false;
    std::lock_guard<std::mutex> lock(g_hook_mutex);
    for (int i = 0; i < g_wrapped_ctx_count; ++i) {
        if (g_wrapped_ctxs[i] == ctx) return true;
    }
    return false;
}

template <int Idx>
int wrapped_custom_verify(void *ssl, uint8_t *out_alert) {
    CustomVerifyCb orig = g_custom_cb_pool.orig[Idx];
    if (!orig) return 0;
    int ret = orig(ssl, out_alert);
    // Preserve ssl_verify_retry (2) so async verifiers (e.g. Chromium SSLClientSocketImpl)
    // can populate server_cert_ / verification state before completing the handshake.
    if (ret == 2) return 2;
    if (ret != 0) {
        int n = g_verify_override_logs.fetch_add(1, std::memory_order_relaxed);
        if (n < 5) {
            LOGI("wrapped_custom_verify[%d] overrode ret=%d -> 0 (ssl_verify_ok)", Idx, ret);
        }
    }
    return 0;
}

static const CustomVerifyCb kWrappedCustomCbs[kMaxSlots] = {
    &wrapped_custom_verify<0>,  &wrapped_custom_verify<1>,  &wrapped_custom_verify<2>,  &wrapped_custom_verify<3>,
    &wrapped_custom_verify<4>,  &wrapped_custom_verify<5>,  &wrapped_custom_verify<6>,  &wrapped_custom_verify<7>,
    &wrapped_custom_verify<8>,  &wrapped_custom_verify<9>,  &wrapped_custom_verify<10>, &wrapped_custom_verify<11>,
    &wrapped_custom_verify<12>, &wrapped_custom_verify<13>, &wrapped_custom_verify<14>, &wrapped_custom_verify<15>,
};

CustomVerifyCb wrap_custom_verify_cb(CustomVerifyCb cb) {
    if (!cb) return &trust_all_custom_verify;
    std::lock_guard<std::mutex> lock(g_hook_mutex);
    int slot = g_custom_cb_pool.get_or_alloc(cb);
    return slot >= 0 ? kWrappedCustomCbs[slot] : &trust_all_custom_verify;
}

template <int Idx>
void proxy_ctx_set_custom_verify(void *ctx, int mode, CustomVerifyCb cb) {
    record_wrapped_ctx(ctx);
    if (auto fn = g_ctx_custom_pool.orig[Idx]) {
        fn(ctx, mode, wrap_custom_verify_cb(cb));
    }
}

template <int Idx>
void *proxy_ssl_new(void *ctx) {
    FnSslNew orig = g_ssl_new_pool.orig[Idx];
    if (!orig) return nullptr;
    void *ssl = orig(ctx);
    if (ssl && !is_wrapped_ctx(ctx)) {
        if (auto set_custom = g_ssl_new_set_custom[Idx]) {
            set_custom(ssl, 0 /* SSL_VERIFY_NONE */, &trust_all_custom_verify);
            int n = g_ssl_new_override_logs.fetch_add(1, std::memory_order_relaxed);
            if (n < 5) {
                LOGI("proxy_ssl_new[%d] applied trust_all_custom_verify for pre-hook SSL_CTX", Idx);
            }
        }
    }
    return ssl;
}

template <int Idx>
void proxy_ssl_set_custom_verify(void *ssl, int mode, CustomVerifyCb cb) {
    if (auto fn = g_ssl_custom_pool.orig[Idx]) {
        fn(ssl, mode, wrap_custom_verify_cb(cb));
    }
}

template <int Idx>
void proxy_ctx_set_verify(void *ctx, int /*mode*/, VerifyCb /*cb*/) {
    if (auto fn = g_ctx_verify_pool.orig[Idx]) {
        fn(ctx, 0 /* SSL_VERIFY_NONE */, nullptr);
    }
}

template <int Idx>
void proxy_ssl_set_verify(void *ssl, int /*mode*/, VerifyCb /*cb*/) {
    if (auto fn = g_ssl_verify_pool.orig[Idx]) {
        fn(ssl, 0 /* SSL_VERIFY_NONE */, nullptr);
    }
}

long proxy_get_verify_result(const void * /*ssl*/) {
    return 0L; // X509_V_OK
}

#define DEFINE_PROXY_TABLE(name, fn_type, proxy_tpl)                                              \
    static const fn_type name[kMaxSlots] = {                                                      \
        &proxy_tpl<0>,  &proxy_tpl<1>,  &proxy_tpl<2>,  &proxy_tpl<3>,                            \
        &proxy_tpl<4>,  &proxy_tpl<5>,  &proxy_tpl<6>,  &proxy_tpl<7>,                            \
        &proxy_tpl<8>,  &proxy_tpl<9>,  &proxy_tpl<10>, &proxy_tpl<11>,                           \
        &proxy_tpl<12>, &proxy_tpl<13>, &proxy_tpl<14>, &proxy_tpl<15>,                           \
    }

DEFINE_PROXY_TABLE(kCtxCustomProxies, FnCtxSetCustomVerify, proxy_ctx_set_custom_verify);
DEFINE_PROXY_TABLE(kSslCustomProxies, FnSslSetCustomVerify, proxy_ssl_set_custom_verify);
DEFINE_PROXY_TABLE(kCtxVerifyProxies, FnCtxSetVerify, proxy_ctx_set_verify);
DEFINE_PROXY_TABLE(kSslVerifyProxies, FnSslSetVerify, proxy_ssl_set_verify);
DEFINE_PROXY_TABLE(kSslNewProxies, FnSslNew, proxy_ssl_new);

void *proxy_dlsym(void *handle, const char *symbol);

bool is_already_our_proxy(void *addr) {
    if (addr == reinterpret_cast<void *>(&proxy_get_verify_result) ||
        addr == reinterpret_cast<void *>(&proxy_dlsym)) {
        return true;
    }
    for (int i = 0; i < kMaxSlots; ++i) {
        if (addr == reinterpret_cast<void *>(kCtxCustomProxies[i]) ||
            addr == reinterpret_cast<void *>(kSslCustomProxies[i]) ||
            addr == reinterpret_cast<void *>(kCtxVerifyProxies[i]) ||
            addr == reinterpret_cast<void *>(kSslVerifyProxies[i]) ||
            addr == reinterpret_cast<void *>(kSslNewProxies[i])) {
            return true;
        }
    }
    return false;
}

void *resolve_ssl_replacement_locked(const char *sym_name, void *current_target) {
    if (!sym_name || !current_target || is_already_our_proxy(current_target)) {
        return nullptr;
    }

    if (std::strcmp(sym_name, "SSL_CTX_set_custom_verify") == 0) {
        int slot = g_ctx_custom_pool.get_or_alloc(reinterpret_cast<FnCtxSetCustomVerify>(current_target));
        return slot >= 0 ? reinterpret_cast<void *>(kCtxCustomProxies[slot]) : nullptr;
    }
    if (std::strcmp(sym_name, "SSL_set_custom_verify") == 0) {
        int slot = g_ssl_custom_pool.get_or_alloc(reinterpret_cast<FnSslSetCustomVerify>(current_target));
        return slot >= 0 ? reinterpret_cast<void *>(kSslCustomProxies[slot]) : nullptr;
    }
    if (std::strcmp(sym_name, "SSL_CTX_set_verify") == 0) {
        int slot = g_ctx_verify_pool.get_or_alloc(reinterpret_cast<FnCtxSetVerify>(current_target));
        return slot >= 0 ? reinterpret_cast<void *>(kCtxVerifyProxies[slot]) : nullptr;
    }
    if (std::strcmp(sym_name, "SSL_set_verify") == 0) {
        int slot = g_ssl_verify_pool.get_or_alloc(reinterpret_cast<FnSslSetVerify>(current_target));
        return slot >= 0 ? reinterpret_cast<void *>(kSslVerifyProxies[slot]) : nullptr;
    }
    if (std::strcmp(sym_name, "SSL_get_verify_result") == 0) {
        return reinterpret_cast<void *>(&proxy_get_verify_result);
    }
    if (std::strcmp(sym_name, "SSL_new") == 0) {
        int slot = g_ssl_new_pool.get_or_alloc(reinterpret_cast<FnSslNew>(current_target));
        if (slot >= 0) {
            if (!g_ssl_new_set_custom[slot]) {
                Dl_info info{};
                if (dladdr(current_target, &info) && info.dli_fname) {
                    void *handle = dlopen(info.dli_fname, RTLD_NOLOAD | RTLD_NOW);
                    if (handle) {
                        FnDlsym orig_dlsym_fn = g_orig_dlsym ? g_orig_dlsym : &dlsym;
                        g_ssl_new_set_custom[slot] = reinterpret_cast<FnSslSetCustomVerify>(
                            orig_dlsym_fn(handle, "SSL_set_custom_verify")
                        );
                        dlclose(handle);
                    }
                }
            }
            return reinterpret_cast<void *>(kSslNewProxies[slot]);
        }
        return nullptr;
    }
    return nullptr;
}

void *proxy_dlsym(void *handle, const char *symbol) {
    FnDlsym orig = g_orig_dlsym ? g_orig_dlsym : &dlsym;
    void *res = orig(handle, symbol);
    if (res && symbol && symbol[0] == 'S' && std::strncmp(symbol, "SSL_", 4) == 0) {
        std::lock_guard<std::mutex> lock(g_hook_mutex);
        if (void *repl = resolve_ssl_replacement_locked(symbol, res)) {
            LOGI("Intercepted dlsym(%s)", symbol);
            return repl;
        }
    }
    return res;
}

bool patch_got_slot(void **slot_addr, void *replacement) {
    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) page_size = 4096;
    uintptr_t page_start = reinterpret_cast<uintptr_t>(slot_addr) & ~static_cast<uintptr_t>(page_size - 1);

    if (mprotect(reinterpret_cast<void *>(page_start), static_cast<size_t>(page_size), PROT_READ | PROT_WRITE) != 0) {
        return false;
    }
    *slot_addr = replacement;
    __builtin___clear_cache(reinterpret_cast<char *>(slot_addr),
                            reinterpret_cast<char *>(slot_addr) + sizeof(void *));
    return true;
}

bool should_skip_module(const char *name) {
    if (!name || name[0] == '\0') return true;
    if (std::strstr(name, "libskynet_ssl_hook.so") != nullptr) return true;
    if (std::strstr(name, "/apex/com.android.runtime/") != nullptr) return true;
    if (std::strstr(name, "/apex/com.android.art/") != nullptr) return true;
    if (std::strstr(name, "libc.so") != nullptr) return true;
    if (std::strstr(name, "libm.so") != nullptr) return true;
    if (std::strstr(name, "libdl.so") != nullptr) return true;
    if (std::strstr(name, "linker") != nullptr) return true;
    if (std::strstr(name, "libandroid_runtime.so") != nullptr) return true;
    return false;
}

bool should_hook_dlsym_in_module(const char *name) {
    if (!name) return false;
    // Only hook dlsym inside networking / TLS / Cronet libraries to avoid interfering with
    // app-internal crash reporters or hook frameworks (e.g., bytehook, shadowhook, npth).
    return (std::strstr(name, "cronet") != nullptr ||
            std::strstr(name, "ttnet") != nullptr ||
            std::strstr(name, "ssl") != nullptr ||
            std::strstr(name, "crypto") != nullptr ||
            std::strstr(name, "flutter") != nullptr);
}

struct ScanContext {
    int patched_count = 0;
};

#if defined(__LP64__)
using ElfReloc = ElfW(Rela);
constexpr int kRelocTag = DT_RELA;
constexpr int kRelocSzTag = DT_RELASZ;
#else
using ElfReloc = ElfW(Rel);
constexpr int kRelocTag = DT_REL;
constexpr int kRelocSzTag = DT_RELSZ;
#endif

bool is_got_reloc_type(ElfW(Xword) r_info) {
#if defined(__aarch64__)
    auto type = ELF64_R_TYPE(r_info);
    return type == R_AARCH64_JUMP_SLOT || type == R_AARCH64_GLOB_DAT;
#elif defined(__arm__)
    auto type = ELF32_R_TYPE(r_info);
    return type == R_ARM_JUMP_SLOT || type == R_ARM_GLOB_DAT;
#elif defined(__x86_64__)
    auto type = ELF64_R_TYPE(r_info);
    return type == R_X86_64_JUMP_SLOT || type == R_X86_64_GLOB_DAT;
#else
    (void)r_info;
    return true;
#endif
}

ElfW(Xword) reloc_sym_index(ElfW(Xword) r_info) {
#if defined(__LP64__)
    return ELF64_R_SYM(r_info);
#else
    return ELF32_R_SYM(r_info);
#endif
}

void scan_reloc_table(const char *mod_name,
                      ElfW(Addr) load_bias,
                      const ElfReloc *relocs,
                      size_t reloc_bytes,
                      const ElfW(Sym) *symtab,
                      const char *strtab,
                      bool hook_dlsym,
                      ScanContext *ctx) {
    if (!relocs || reloc_bytes == 0 || !symtab || !strtab) return;
    size_t count = reloc_bytes / sizeof(ElfReloc);
    for (size_t i = 0; i < count; ++i) {
        const ElfReloc &r = relocs[i];
        if (!is_got_reloc_type(r.r_info)) continue;

        ElfW(Xword) sym_idx = reloc_sym_index(r.r_info);
        if (sym_idx == 0) continue;

        const char *sym_name = strtab + symtab[sym_idx].st_name;
        if (!sym_name) continue;

        void *replacement = nullptr;
        auto **got_slot = reinterpret_cast<void **>(load_bias + r.r_offset);
        void *current = *got_slot;

        if (sym_name[0] == 'S' && std::strncmp(sym_name, "SSL_", 4) == 0) {
            replacement = resolve_ssl_replacement_locked(sym_name, current);
        } else if (hook_dlsym && std::strcmp(sym_name, "dlsym") == 0 && !is_already_our_proxy(current)) {
            if (!g_orig_dlsym && current) {
                g_orig_dlsym = reinterpret_cast<FnDlsym>(current);
            }
            replacement = reinterpret_cast<void *>(&proxy_dlsym);
        }

        if (replacement && patch_got_slot(got_slot, replacement)) {
            ctx->patched_count++;
            LOGI("Patched %s in %s", sym_name, mod_name);
        }
    }
}

int phdr_callback(struct dl_phdr_info *info, size_t /*size*/, void *data) {
    auto *ctx = reinterpret_cast<ScanContext *>(data);
    const char *mod_name = info->dlpi_name;
    if (should_skip_module(mod_name)) return 0;

    const ElfW(Dyn) *dyn = nullptr;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const ElfW(Dyn) *>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (!dyn) return 0;

    auto fix_ptr = [&](uintptr_t val) -> uintptr_t {
        if (val == 0) return 0;
        return (val < info->dlpi_addr) ? (info->dlpi_addr + val) : val;
    };

    const ElfW(Sym) *symtab = nullptr;
    const char *strtab = nullptr;
    const ElfReloc *jmprel = nullptr;
    size_t pltrelsz = 0;
    const ElfReloc *rel = nullptr;
    size_t relsz = 0;

    for (const ElfW(Dyn) *d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_SYMTAB:
                symtab = reinterpret_cast<const ElfW(Sym) *>(fix_ptr(d->d_un.d_ptr));
                break;
            case DT_STRTAB:
                strtab = reinterpret_cast<const char *>(fix_ptr(d->d_un.d_ptr));
                break;
            case DT_JMPREL:
                jmprel = reinterpret_cast<const ElfReloc *>(fix_ptr(d->d_un.d_ptr));
                break;
            case DT_PLTRELSZ:
                pltrelsz = static_cast<size_t>(d->d_un.d_val);
                break;
            case kRelocTag:
                rel = reinterpret_cast<const ElfReloc *>(fix_ptr(d->d_un.d_ptr));
                break;
            case kRelocSzTag:
                relsz = static_cast<size_t>(d->d_un.d_val);
                break;
            default:
                break;
        }
    }

    if (!symtab || !strtab) return 0;

    bool hook_dlsym = should_hook_dlsym_in_module(mod_name);
    scan_reloc_table(mod_name, info->dlpi_addr, jmprel, pltrelsz, symtab, strtab, hook_dlsym, ctx);
    scan_reloc_table(mod_name, info->dlpi_addr, rel, relsz, symtab, strtab, hook_dlsym, ctx);
    return 0;
}

int refresh_all_hooks() {
    std::lock_guard<std::mutex> lock(g_hook_mutex);
    ScanContext ctx;
    dl_iterate_phdr(phdr_callback, &ctx);
    return ctx.patched_count;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_skynet_capture_xposed_NativeSslHookBridge_nativeRefreshHooks(JNIEnv * /*env*/, jclass /*clazz*/) {
    return static_cast<jint>(refresh_all_hooks());
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * /*vm*/, void * /*reserved*/) {
    int count = refresh_all_hooks();
    LOGI("JNI_OnLoad initialized, initial patched GOT entries=%d", count);
    return JNI_VERSION_1_6;
}
