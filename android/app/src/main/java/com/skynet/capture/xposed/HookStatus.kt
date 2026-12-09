package com.skynet.capture.xposed

/**
 * Self-check target hooked by [SkyNetHookEntry] when loaded in LSPosed.
 */
object HookStatus {
    @JvmStatic
    fun isModuleActive(): Boolean {
        return false
    }
}
