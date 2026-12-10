package com.skynet.capture.xposed

import java.io.File
import java.util.Properties

/**
 * Runtime configuration for SkyNet's LSPosed JustTrustMe hooks.
 * Loaded from `/data/local/tmp/skynet/xposed_config.properties` (mode 0644).
 */
data class XposedConfig(
    val enabled: Boolean = true,
    val sslUnpinning: Boolean = true,
    val bypassNoProxy: Boolean = true,
    val webViewSslBypass: Boolean = true,
    val logVerbose: Boolean = false,
    val logProxyEnv: Boolean = false,
    val mode: String = MODE_BLACKLIST,
    val enabledPackages: Set<String> = emptySet(),
    val disabledPackages: Set<String> = setOf("com.skynet.capture")
) {
    companion object {
        const val CONFIG_PATH = "/data/local/tmp/skynet/xposed_config.properties"
        const val MODE_BLACKLIST = "blacklist"
        const val MODE_WHITELIST = "whitelist"

        fun load(): XposedConfig {
            val props = Properties()
            try {
                val file = File(CONFIG_PATH)
                if (file.exists() && file.canRead()) {
                    file.inputStream().use { props.load(it) }
                }
            } catch (_: Throwable) {
                // Config may be absent or unreadable inside strict SELinux app sandboxes; use defaults.
            }

            return XposedConfig(
                enabled = props.getBool("enabled", true),
                sslUnpinning = props.getBool("ssl_unpinning", true),
                bypassNoProxy = props.getBool("bypass_no_proxy", true),
                webViewSslBypass = props.getBool("webview_ssl_bypass", true),
                logVerbose = props.getBool("log_verbose", false),
                logProxyEnv = props.getBool("log_proxy_env", false),
                mode = props.getProperty("mode", MODE_BLACKLIST).trim().lowercase(),
                enabledPackages = props.getCsvSet("enabled_packages"),
                disabledPackages = props.getCsvSet("disabled_packages", "com.skynet.capture")
            )
        }

        private fun Properties.getBool(key: String, default: Boolean): Boolean {
            return getProperty(key, default.toString()).trim().equals("true", ignoreCase = true)
        }

        private fun Properties.getCsvSet(key: String, default: String = ""): Set<String> {
            return getProperty(key, default)
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
    }

    fun shouldHookPackage(packageName: String): Boolean {
        if (!enabled) return false
        return when (mode) {
            MODE_WHITELIST -> packageName in enabledPackages
            else -> packageName !in disabledPackages
        }
    }
}
