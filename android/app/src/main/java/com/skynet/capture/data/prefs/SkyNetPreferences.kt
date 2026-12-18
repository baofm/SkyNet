package com.skynet.capture.data.prefs

import android.content.Context
import android.content.SharedPreferences
import com.skynet.capture.core.FilterPreset
import com.skynet.capture.data.model.HostMapping
import com.skynet.capture.data.model.NetworkConfig
import com.skynet.capture.data.model.UpstreamProxyConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SkyNetPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    companion object {
        private const val PREFS_NAME = "skynet_prefs"
        private const val KEY_MODE = "capture_mode"
        private const val KEY_TARGET_UIDS = "target_uids"
        private const val KEY_BYPASS_HOSTS = "bypass_hosts"
        private const val KEY_BLOCK_QUIC = "block_quic"
        private const val KEY_SHOW_SYSTEM_APPS = "show_system_apps"
        private const val KEY_PORT_MODE = "port_mode"
        private const val KEY_CUSTOM_PORTS = "custom_ports"
        private const val KEY_FILTER_PRESETS = "capture_filter_presets"
        private const val KEY_UPSTREAM_PROXY = "upstream_proxy_json"
        private const val KEY_HOST_MAPPINGS = "host_mappings_text"
        private const val KEY_IGNORE_UPSTREAM_TLS = "ignore_upstream_tls_errors"

        const val DEFAULT_PORT_MODE = "standard"
        const val DEFAULT_CUSTOM_PORTS = "80,443,8080,8443"

        fun parseHostMappings(raw: String): List<HostMapping> = raw.lines().mapNotNull { line ->
            val trimmed = line.substringBefore('#').trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            val parts = if (trimmed.contains("->")) {
                trimmed.split("->", limit = 2).map { it.trim() }
            } else if (trimmed.contains('=')) {
                trimmed.split('=', limit = 2).map { it.trim() }
            } else {
                trimmed.split(Regex("\\s+"), limit = 2).map { it.trim() }
            }
            if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return@mapNotNull null
            // Support either "192.168.1.10 api.example.com" (/etc/hosts style) or "api.example.com -> 192.168.1.10:8443".
            val firstLooksIp = parts[0].matches(Regex("^(\\d+\\.\\d+\\.\\d+\\.\\d+|\\[?[0-9a-fA-F:]+\\]?)(:\\d+)?$"))
            val (host, targetRaw) = if (!trimmed.contains("->") && !trimmed.contains('=') && firstLooksIp) {
                parts[1] to parts[0]
            } else {
                parts[0] to parts[1]
            }
            HostMapping(host = host, target = targetRaw)
        }

        fun formatHostMappings(mappings: List<HostMapping>): String = mappings.joinToString("\n") { m ->
            val target = if (m.port != null && !m.target.contains(':')) "${m.target}:${m.port}" else m.target
            "${m.host} -> $target"
        }

        fun parsePorts(raw: String): List<Int> {
            val parsed = raw.split(",", " ", ";", "\n")
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it in 1..65535 }
                .distinct()
            return parsed.ifEmpty { listOf(80, 443, 8080, 8443) }
        }

        val DEFAULT_BYPASS_HOSTS = listOf(
            "*.icbc.com.cn",
            "*.alipay.com",
            "*.tenpay.com",
            "*.unionpay.com"
        )
    }

    var captureMode: String
        get() = prefs.getString(KEY_MODE, "whitelist") ?: "whitelist"
        set(value) = prefs.edit().putString(KEY_MODE, value).apply()

    var targetUids: Set<Int>
        get() = prefs.getStringSet(KEY_TARGET_UIDS, emptySet())
            ?.mapNotNull { it.toIntOrNull() }
            ?.toSet()
            ?: emptySet()
        set(value) = prefs.edit()
            .putStringSet(KEY_TARGET_UIDS, value.map { it.toString() }.toSet())
            .apply()

    var bypassHosts: List<String>
        get() {
            val raw = prefs.getString(KEY_BYPASS_HOSTS, null) ?: return DEFAULT_BYPASS_HOSTS
            return raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        }
        set(value) = prefs.edit()
            .putString(KEY_BYPASS_HOSTS, value.joinToString("\n"))
            .apply()

    var blockQuic: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_QUIC, true)
        set(value) = prefs.edit().putBoolean(KEY_BLOCK_QUIC, value).apply()

    var showSystemApps: Boolean
        get() = prefs.getBoolean(KEY_SHOW_SYSTEM_APPS, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_SYSTEM_APPS, value).apply()

    var portMode: String
        get() = prefs.getString(KEY_PORT_MODE, DEFAULT_PORT_MODE) ?: DEFAULT_PORT_MODE
        set(value) = prefs.edit().putString(KEY_PORT_MODE, value).apply()

    var customPorts: String
        get() = prefs.getString(KEY_CUSTOM_PORTS, DEFAULT_CUSTOM_PORTS) ?: DEFAULT_CUSTOM_PORTS
        set(value) = prefs.edit().putString(KEY_CUSTOM_PORTS, value).apply()

    var filterPresets: List<FilterPreset>
        get() {
            val raw = prefs.getString(KEY_FILTER_PRESETS, null) ?: return emptyList()
            return runCatching { json.decodeFromString<List<FilterPreset>>(raw) }.getOrDefault(emptyList())
        }
        set(value) {
            val encoded = runCatching { json.encodeToString(value) }.getOrNull() ?: return
            prefs.edit().putString(KEY_FILTER_PRESETS, encoded).apply()
        }

    var upstreamProxy: UpstreamProxyConfig
        get() {
            val raw = prefs.getString(KEY_UPSTREAM_PROXY, null) ?: return UpstreamProxyConfig()
            return runCatching { json.decodeFromString<UpstreamProxyConfig>(raw) }
                .getOrDefault(UpstreamProxyConfig())
        }
        set(value) {
            val encoded = runCatching { json.encodeToString(value) }.getOrNull() ?: return
            prefs.edit().putString(KEY_UPSTREAM_PROXY, encoded).apply()
        }

    var hostMappingsText: String
        get() = prefs.getString(KEY_HOST_MAPPINGS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_HOST_MAPPINGS, value).apply()

    var hostMappings: List<HostMapping>
        get() = parseHostMappings(hostMappingsText)
        set(value) {
            hostMappingsText = formatHostMappings(value)
        }

    var ignoreUpstreamTlsErrors: Boolean
        get() = prefs.getBoolean(KEY_IGNORE_UPSTREAM_TLS, false)
        set(value) = prefs.edit().putBoolean(KEY_IGNORE_UPSTREAM_TLS, value).apply()

    fun currentNetworkConfig(): NetworkConfig = NetworkConfig(
        upstreamProxy = upstreamProxy.takeIf { it.host.isNotBlank() || it.enabled },
        hostMappings = hostMappings,
        ignoreUpstreamTlsErrors = ignoreUpstreamTlsErrors
    )

    fun registerChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
