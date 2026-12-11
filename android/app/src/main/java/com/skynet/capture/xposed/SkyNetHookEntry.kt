package com.skynet.capture.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Integrated LSPosed module entry point for SkyNet.
 *
 * 1. Self-hooks [HookStatus.isModuleActive] to return true inside SkyNet itself.
 * 2. Applies JustTrustMe-style Java TLS/Cronet/WebView hooks AND native BoringSSL/OpenSSL
 *    PLT/GOT hooks (`libskynet_ssl_hook.so`) to scoped target apps.
 */
class SkyNetHookEntry : IXposedHookZygoteInit, IXposedHookLoadPackage {

    companion object {
        private const val SELF_PACKAGE = "com.skynet.capture"
        private const val HOOK_STATUS_CLASS = "com.skynet.capture.xposed.HookStatus"
        private const val TAG = "[SkyNet-Xposed]"

        @Volatile
        private var moduleApkPath: String? = null
    }

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        moduleApkPath = startupParam.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            if (lpparam.packageName == SELF_PACKAGE) {
                hookSelfStatus(lpparam)
                return
            }
            // Never hook auxiliary system plugins (e.g. MIUI contentcatcher) loaded into SkyNet's own process
            if (lpparam.processName == SELF_PACKAGE) {
                return
            }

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
            val config = XposedConfig.load()
            if (!config.shouldHookPackage(lpparam.packageName)) {
                return
            }

            val installedHooks = SslUnpinningHooks.installAll(lpparam, config).toMutableList()
            if (config.sslUnpinning) {
                if (NativeSslHookBridge.install(moduleApkPath, config.logVerbose)) {
                    installedHooks += "NativeBoringSSL"
                }
            }

            safeLog(
                "Attached to ${lpparam.packageName} (process=${lpparam.processName}) | " +
                    "hooks=[${installedHooks.joinToString(", ")}]"
            )

            if (config.logProxyEnv) {
                val httpHost = System.getProperty("http.proxyHost") ?: "<none>"
                val httpPort = System.getProperty("http.proxyPort") ?: "<none>"
                safeLog("Proxy env for ${lpparam.packageName}: http.proxy=$httpHost:$httpPort")
            }
        } catch (t: Throwable) {
            safeLog("Target hook error in ${lpparam.packageName}: ${t.message}")
        }
    }

    private fun safeLog(message: String) {
        try {
            XposedBridge.log("$TAG $message")
        } catch (_: Throwable) {
        }
    }
}
