package com.skynet.capture.core

import android.content.Context
import android.os.Build
import com.skynet.capture.data.api.DaemonApiClient
import kotlinx.coroutines.delay
import java.io.File

data class CaInstallStatus(
    val installedInRuntimeStore: Boolean = false,
    val installedInMagiskModule: Boolean = false,
    val details: String = "未检测到系统证书"
) {
    val isReady: Boolean get() = installedInRuntimeStore
}

class DaemonController(
    private val context: Context,
    private val apiClient: DaemonApiClient
) {
    companion object {
        const val DATA_DIR = "/data/local/tmp/skynet"
        const val FALLBACK_DAEMON_PATH = "$DATA_DIR/skynet-daemon"
        const val DAEMON_LOG_PATH = "$DATA_DIR/daemon.log"
        const val DAEMON_PID_PATH = "$DATA_DIR/daemon.pid"
        const val MAGISK_MODULE_DIR = "/data/adb/modules/skynet_ca"
        const val PROXY_PORT = 18080
        const val API_PORT = 18081
    }

    fun resolveDaemonBinaryPath(): String {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val bundled = File(nativeLibDir, "libskynet_daemon.so")
        return if (bundled.exists()) {
            bundled.absolutePath
        } else {
            FALLBACK_DAEMON_PATH
        }
    }

    suspend fun startDaemon(): Result<String> {
        if (!RootManager.isRootAvailable()) {
            return Result.failure(IllegalStateException("未获取 Root 权限 (MagiskSU)"))
        }

        // If already healthy, return immediately
        if (apiClient.getHealth().isSuccess) {
            return Result.success("Daemon 已在运行中")
        }

        val bundledPath = File(context.applicationInfo.nativeLibraryDir, "libskynet_daemon.so").absolutePath
        val launchScript = buildString {
            append("mkdir -p $DATA_DIR; ")
            append("if [ -f '$bundledPath' ]; then ")
            append("  cp -f '$bundledPath' '$FALLBACK_DAEMON_PATH' && chmod 755 '$FALLBACK_DAEMON_PATH'; ")
            append("  BIN='$FALLBACK_DAEMON_PATH'; ")
            append("elif [ -f '$FALLBACK_DAEMON_PATH' ]; then ")
            append("  chmod 755 '$FALLBACK_DAEMON_PATH'; ")
            append("  BIN='$FALLBACK_DAEMON_PATH'; ")
            append("else ")
            append("  echo 'DAEMON_NOT_FOUND' >&2; exit 127; ")
            append("fi; ")
            append("for p in \$(pidof skynet-daemon 2>/dev/null); do kill \"\$p\" >/dev/null 2>&1 || true; done; ")
            append("sleep 0.2; ")
            append("setsid \"\$BIN\" --proxy-port $PROXY_PORT --api-port $API_PORT --data-dir '$DATA_DIR' --manage-iptables > '$DAEMON_LOG_PATH' 2>&1 < /dev/null & ")
            append("echo \$! > '$DAEMON_PID_PATH'; ")
            append("echo STARTED")
        }

        val shellRes = RootManager.exec(launchScript, timeoutMs = 10_000L)
        if (!shellRes.isSuccess) {
            val msg = if (shellRes.stderr.contains("DAEMON_NOT_FOUND")) {
                "未找到 Daemon 可执行文件 ($bundledPath 或 $FALLBACK_DAEMON_PATH)"
            } else {
                "启动 Daemon 失败: ${shellRes.combinedOutput}"
            }
            return Result.failure(IllegalStateException(msg))
        }

        // Wait up to 4 seconds for HTTP API to come online
        repeat(16) {
            delay(250)
            val health = apiClient.getHealth()
            if (health.isSuccess) {
                return Result.success("Daemon 已启动 (v${health.getOrNull()?.version ?: "0.1.0"})")
            }
        }

        val logTail = RootManager.exec("tail -n 15 '$DAEMON_LOG_PATH' 2>/dev/null || true", 3_000L).stdout
        return Result.failure(
            IllegalStateException(
                "Daemon 进程启动后未响应健康检查。\n日志: ${logTail.ifBlank { "(无日志输出)" }}"
            )
        )
    }

    suspend fun stopDaemon(): Result<String> {
        // First ask daemon to stop capture cleanly so it cleans iptables
        apiClient.stopCapture()

        val stopCmd = """
            if [ -f '$DAEMON_PID_PATH' ]; then
              PID=$(cat '$DAEMON_PID_PATH')
              kill "${'$'}PID" 2>/dev/null || true
              sleep 0.3
              kill -9 "${'$'}PID" 2>/dev/null || true
              rm -f '$DAEMON_PID_PATH'
            fi
            for p in $(pidof skynet-daemon 2>/dev/null); do
              kill "${'$'}p" 2>/dev/null || true
            done
            sleep 0.3
            for p in $(pidof skynet-daemon 2>/dev/null); do
              kill -9 "${'$'}p" 2>/dev/null || true
            done
            echo STOPPED
        """.trimIndent()

        val res = RootManager.exec(stopCmd, timeoutMs = 10_000L)
        // Always ensure iptables rules are cleaned as fail-safe
        emergencyResetNetworkRules()

        return if (res.isSuccess) {
            Result.success("Daemon 已停止并清理网络规则")
        } else {
            Result.failure(IllegalStateException("停止 Daemon 异常: ${res.combinedOutput}"))
        }
    }

    /**
     * Emergency fail-safe: directly strips SKYNET_OUTPUT and SKYNET_QUIC iptables chains via root.
     */
    suspend fun emergencyResetNetworkRules(): Result<String> {
        if (!RootManager.isRootAvailable()) {
            return Result.failure(IllegalStateException("未获取 Root 权限"))
        }

        val cmd = """
            for BIN in iptables ip6tables; do
              while ${'$'}BIN -w -t nat -D OUTPUT -p tcp -j SKYNET_OUTPUT 2>/dev/null; do :; done
              while ${'$'}BIN -w -t nat -D OUTPUT -j SKYNET_OUTPUT 2>/dev/null; do :; done
              ${'$'}BIN -w -t nat -F SKYNET_OUTPUT 2>/dev/null || true
              ${'$'}BIN -w -t nat -X SKYNET_OUTPUT 2>/dev/null || true
              while ${'$'}BIN -w -t filter -D OUTPUT -p udp -j SKYNET_QUIC 2>/dev/null; do :; done
              while ${'$'}BIN -w -t filter -D OUTPUT -j SKYNET_QUIC 2>/dev/null; do :; done
              ${'$'}BIN -w -t filter -F SKYNET_QUIC 2>/dev/null || true
              ${'$'}BIN -w -t filter -X SKYNET_QUIC 2>/dev/null || true
            done
            echo RESET_OK
        """.trimIndent()

        val res = RootManager.exec(cmd, timeoutMs = 10_000L)
        return if (res.isSuccess) {
            Result.success("已紧急重置 SKYNET_OUTPUT 与 SKYNET_QUIC 网络规则")
        } else {
            Result.failure(IllegalStateException("重置网络规则失败: ${res.combinedOutput}"))
        }
    }

    suspend fun checkSystemCaInstalled(subjectHashName: String): CaInstallStatus {
        if (subjectHashName.isBlank()) {
            return CaInstallStatus(details = "CA 证书尚未生成")
        }
        val safeHash = subjectHashName.replace(Regex("[^a-zA-Z0-9._-]"), "")
        val runtimePath = if (Build.VERSION.SDK_INT >= 34) {
            "/apex/com.android.conscrypt/cacerts/$safeHash"
        } else {
            "/system/etc/security/cacerts/$safeHash"
        }
        val magiskPath = "$MAGISK_MODULE_DIR/system/etc/security/cacerts/$safeHash"

        val checkCmd = """
            R=0; M=0
            [ -f '$runtimePath' ] || [ -f '/system/etc/security/cacerts/$safeHash' ] && R=1
            [ -f '$magiskPath' ] && M=1
            echo "${'$'}R:${'$'}M"
        """.trimIndent()

        val res = RootManager.exec(checkCmd, timeoutMs = 5_000L, globalMountNamespace = true)
        val parts = res.stdout.trim().split(":")
        val runtimeOk = parts.getOrNull(0) == "1"
        val magiskOk = parts.getOrNull(1) == "1"

        val details = when {
            runtimeOk && magiskOk -> "已安装 (当前生效 + Magisk 重启持久化)"
            runtimeOk -> "已安装 (当前生效，未配置 Magisk 持久化)"
            magiskOk -> "已写入 Magisk 模块 (重启设备后生效)"
            else -> "未安装到系统证书存储"
        }
        return CaInstallStatus(
            installedInRuntimeStore = runtimeOk,
            installedInMagiskModule = magiskOk,
            details = details
        )
    }

    /**
     * Installs the daemon CA certificate into Android System CA store:
     * - Persists via Magisk module `/data/adb/modules/skynet_ca/system/etc/security/cacerts/<hash>`
     * - Android 10-13 (API 29-33): temporary tmpfs bind-mount over `/system/etc/security/cacerts`
     * - Android 14+ (API 34+): Conscrypt APEX `/apex/com.android.conscrypt/cacerts` tmpfs mount
     */
    suspend fun installSystemCa(certPath: String, subjectHashName: String): Result<String> {
        if (!RootManager.isRootAvailable()) {
            return Result.failure(IllegalStateException("未获取 Root 权限"))
        }
        if (certPath.isBlank() || subjectHashName.isBlank()) {
            return Result.failure(IllegalArgumentException("无效的 CA 证书路径或 Hash"))
        }

        val safeHash = subjectHashName.replace(Regex("[^a-zA-Z0-9._-]"), "")
        val apiLevel = Build.VERSION.SDK_INT

        val magiskSetup = """
            if [ ! -f '$certPath' ]; then
              echo "CERT_NOT_FOUND: $certPath" >&2
              exit 1
            fi
            mkdir -p '$MAGISK_MODULE_DIR/system/etc/security/cacerts'
            cp -f '$certPath' '$MAGISK_MODULE_DIR/system/etc/security/cacerts/$safeHash'
            chmod 644 '$MAGISK_MODULE_DIR/system/etc/security/cacerts/$safeHash'
            cat << 'EOF' > '$MAGISK_MODULE_DIR/module.prop'
            id=skynet_ca
            name=SkyNet System CA
            version=1.0
            versionCode=1
            author=SkyNet
            description=Installs SkyNet local debugging CA into Android system trust store
            EOF
        """.trimIndent()

        val liveMount = if (apiLevel >= 34) {
            """
            APEX_DIR='/apex/com.android.conscrypt/cacerts'
            TMP_CA='/data/local/tmp/skynet_cacerts_tmp'
            rm -rf "${'$'}TMP_CA" && mkdir -p "${'$'}TMP_CA"
            cp -f "${'$'}APEX_DIR"/* "${'$'}TMP_CA"/ 2>/dev/null || true
            cp -f '$certPath' "${'$'}TMP_CA/$safeHash"
            mount -t tmpfs tmpfs "${'$'}APEX_DIR"
            cp -f "${'$'}TMP_CA"/* "${'$'}APEX_DIR"/
            chown -R 0:0 "${'$'}APEX_DIR"
            chmod 644 "${'$'}APEX_DIR"/*
            chcon -R u:object_r:system_file:s0 "${'$'}APEX_DIR" 2>/dev/null || true
            rm -rf "${'$'}TMP_CA"
            echo "INSTALLED_API34"
            """.trimIndent()
        } else {
            """
            SYS_DIR='/system/etc/security/cacerts'
            TMP_CA='/data/local/tmp/skynet_cacerts_tmp'
            rm -rf "${'$'}TMP_CA" && mkdir -p "${'$'}TMP_CA"
            cp -f "${'$'}SYS_DIR"/* "${'$'}TMP_CA"/ 2>/dev/null || true
            cp -f '$certPath' "${'$'}TMP_CA/$safeHash"
            mount -t tmpfs tmpfs "${'$'}SYS_DIR"
            cp -f "${'$'}TMP_CA"/* "${'$'}SYS_DIR"/
            chown -R 0:0 "${'$'}SYS_DIR"
            chmod 644 "${'$'}SYS_DIR"/*
            chcon -R u:object_r:system_file:s0 "${'$'}SYS_DIR" 2>/dev/null || true
            rm -rf "${'$'}TMP_CA"
            echo "INSTALLED_LEGACY"
            """.trimIndent()
        }

        val userCaSetup = """
            USER_CA_DIR='/data/misc/user/0/cacerts-added'
            mkdir -p "${'$'}USER_CA_DIR"
            cp -f '$certPath' "${'$'}USER_CA_DIR/$safeHash"
            chown system:system "${'$'}USER_CA_DIR" "${'$'}USER_CA_DIR/$safeHash" 2>/dev/null || true
            chmod 755 "${'$'}USER_CA_DIR"
            chmod 644 "${'$'}USER_CA_DIR/$safeHash"
            chcon u:object_r:misc_user_data_file:s0 "${'$'}USER_CA_DIR" "${'$'}USER_CA_DIR/$safeHash" 2>/dev/null || true
        """.trimIndent()

        val fullScript = "$magiskSetup\n$userCaSetup\n$liveMount"
        val res = RootManager.exec(fullScript, timeoutMs = 20_000L, globalMountNamespace = true)
        return if (res.isSuccess) {
            Result.success("系统与用户 CA 证书安装成功 ($safeHash)，已即时生效并兼容 Chromium/WebView 内核")
        } else {
            Result.failure(IllegalStateException("安装系统证书失败: ${res.combinedOutput}"))
        }
    }
}
