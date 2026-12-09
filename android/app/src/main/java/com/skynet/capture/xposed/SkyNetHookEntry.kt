package com.skynet.capture.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import java.util.Properties

/**
 * Integrated LSPosed module entry point.
 *
 * 1. Self-hooks [HookStatus.isModuleActive] to return true inside SkyNet itself.
 * 2. Provides a crash-safe diagnostic hook skeleton for scoped target apps.
 */
class SkyNetHookEntry : IXposedHookLoadPackage {

    companion object {
        private const val SELF_PACKAGE = "com.skynet.capture"
        private const val HOOK_STATUS_CLASS = "com.skynet.capture.xposed.HookStatus"
        private const val CONFIG_PATH = "/data/local/tmp/skynet/xposed_config.properties"
        private const val TAG = "[SkyNet-Xposed]"
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            if (lpparam.packageName == SELF_PACKAGE) {
                hookSelfStatus(lpparam)
                return
            }

            // Safe diagnostic hook entry for scoped target applications
            handleTargetPackage(lpparam)
        } catch (t: Throwable) {
            safeLog("Unhandled error in handleLoadPackage(${lpparam.packageName}): ${t.message}")
        }
    }

    private fun hookSelfStatus(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                HOOK_STATUS_CLASS,
                lpparam.classLoader,
                "isModuleActive",
                XC_MethodReplacement.returnConstant(true)
            )
            safeLog("Self-hook active for $SELF_PACKAGE")
        } catch (t: Throwable) {
            safeLog("Failed to hook HookStatus.isModuleActive: ${t.message}")
        }
    }

    private fun handleTargetPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            val props = readOptionalConfig()
            val enabled = props.getProperty("enabled", "true").equals("true", ignoreCase = true)
            if (!enabled) return

            val disabledPkgs = props.getProperty("disabled_packages", "")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()

            if (lpparam.packageName in disabledPkgs) {
                return
            }

            safeLog("Diagnostic hook attached to ${lpparam.packageName} (process=${lpparam.processName})")

            // Optional proxy property diagnostic check (only when explicitly requested via config)
            val logProxyEnv = props.getProperty("log_proxy_env", "false").equals("true", ignoreCase = true)
            if (logProxyEnv) {
                val httpHost = System.getProperty("http.proxyHost") ?: "<none>"
                val httpPort = System.getProperty("http.proxyPort") ?: "<none>"
                safeLog("Proxy env for ${lpparam.packageName}: http.proxy=$httpHost:$httpPort")
            }
        } catch (t: Throwable) {
            safeLog("Target hook error in ${lpparam.packageName}: ${t.message}")
        }
    }

    private fun readOptionalConfig(): Properties {
        val props = Properties()
        try {
            val file = File(CONFIG_PATH)
            if (file.exists() && file.canRead()) {
                file.inputStream().use { props.load(it) }
            }
        } catch (_: Throwable) {
            // Config file may not exist or be unreadable inside app sandbox; fall back to defaults
        }
        return props
    }

    private fun safeLog(message: String) {
        try {
            XposedBridge.log("$TAG $message")
        } catch (_: Throwable) {
        }
    }
}
