package com.skynet.capture.xposed

import de.robv.android.xposed.XposedBridge
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loads SkyNet's native BoringSSL/OpenSSL PLT/GOT hook library (`libskynet_ssl_hook.so`)
 * into scoped target app processes and refreshes GOT hooks as native libraries load.
 *
 * NOTE: Intentionally does NOT hook `Runtime.loadLibrary0` / `Runtime.nativeLoad`, because
 * inserting an Xposed frame into `Runtime.loadLibrary0` breaks ART's caller ClassLoader
 * stack walk (`VMStack.getCallingClassLoader`), causing `FindClass` to return null in
 * target apps' `JNI_OnLoad`.
 */
object NativeSslHookBridge {

    private const val TAG = "[SkyNet-NativeSSL]"
    private val loaded = AtomicBoolean(false)
    private val watcherStarted = AtomicBoolean(false)

    @JvmStatic
    private external fun nativeRefreshHooks(): Int

    fun install(moduleApkPath: String?, verbose: Boolean): Boolean {
        if (moduleApkPath.isNullOrBlank()) {
            log("moduleApkPath is blank; cannot locate libskynet_ssl_hook.so")
            return false
        }

        val soFile = resolveNativeLib(moduleApkPath)
        if (soFile == null) {
            log("libskynet_ssl_hook.so not found near $moduleApkPath")
            return false
        }

        if (loaded.compareAndSet(false, true)) {
            try {
                System.load(soFile.absolutePath)
                val patched = refreshNow()
                log("Loaded ${soFile.absolutePath} (post-load patched GOT entries=$patched)")
            } catch (t: Throwable) {
                loaded.set(false)
                log("Failed to load ${soFile.absolutePath}: ${t.message}")
                return false
            }
        } else {
            refreshNow()
        }

        startBackgroundWatcher(verbose)
        return true
    }

    fun refreshNow(): Int {
        if (!loaded.get()) return 0
        return try {
            nativeRefreshHooks()
        } catch (_: Throwable) {
            0
        }
    }

    private fun resolveNativeLib(moduleApkPath: String): File? {
        val apkDir = File(moduleApkPath).parentFile ?: return null
        val candidates = listOf(
            File(apkDir, "lib/arm64/libskynet_ssl_hook.so"),
            File(apkDir, "lib/arm64-v8a/libskynet_ssl_hook.so"),
            File(apkDir, "lib/arm/libskynet_ssl_hook.so"),
            File(apkDir, "lib/armeabi-v7a/libskynet_ssl_hook.so")
        )
        return candidates.firstOrNull { it.exists() && it.canRead() }
    }

    private fun startBackgroundWatcher(verbose: Boolean) {
        if (!watcherStarted.compareAndSet(false, true)) return
        val thread = Thread({
            try {
                // Fast scan during app cold-start when libsscronet / libttboringssl load
                repeat(100) {
                    Thread.sleep(25)
                    val patched = refreshNow()
                    if (patched > 0 && verbose) {
                        log("Watcher patched $patched new GOT entries")
                    }
                }
                // Keep a low-frequency daemon scan alive for lazily loaded mini-programs/plugins/WebViews
                while (true) {
                    Thread.sleep(2000)
                    val patched = refreshNow()
                    if (patched > 0 && verbose) {
                        log("Watcher tail patched $patched new GOT entries")
                    }
                }
            } catch (_: Throwable) {
            }
        }, "skynet-ssl-watcher")
        thread.isDaemon = true
        thread.start()
    }

    private fun log(msg: String) {
        try {
            XposedBridge.log("$TAG $msg")
        } catch (_: Throwable) {
        }
    }
}
