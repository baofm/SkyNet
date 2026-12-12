package com.skynet.capture.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.skynet.capture.core.RootManager
import com.skynet.capture.xposed.XposedConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun XposedConfigCard(isLsposedActive: Boolean) {
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(true) }
    var sslUnpinning by remember { mutableStateOf(true) }
    var bypassNoProxy by remember { mutableStateOf(true) }
    var webViewSslBypass by remember { mutableStateOf(true) }
    var logVerbose by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(XposedConfig.MODE_BLACKLIST) }
    var packagesText by remember { mutableStateOf("com.skynet.capture") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val cfg = withContext(Dispatchers.IO) { XposedConfig.load() }
        enabled = cfg.enabled
        sslUnpinning = cfg.sslUnpinning
        bypassNoProxy = cfg.bypassNoProxy
        webViewSslBypass = cfg.webViewSslBypass
        logVerbose = cfg.logVerbose
        mode = if (cfg.mode == XposedConfig.MODE_WHITELIST) {
            XposedConfig.MODE_WHITELIST
        } else {
            XposedConfig.MODE_BLACKLIST
        }
        packagesText = if (mode == XposedConfig.MODE_WHITELIST) {
            cfg.enabledPackages.joinToString(", ")
        } else {
            cfg.disabledPackages.joinToString(", ")
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "LSPosed 协同策略配置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (isLsposedActive) {
                    "修改后点击保存并重启目标 App 即可生效。"
                } else {
                    "当前 LSPosed 模块未激活；保存的配置将在激活并勾选目标 App 后生效。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            ToggleRow("启用 LSPosed Hook", enabled) { enabled = it }
            ToggleRow("SSL Pinning 绕过 (Java + Native BoringSSL)", sslUnpinning) { sslUnpinning = it }
            ToggleRow("代理策略修正 (绕过 Proxy.NO_PROXY)", bypassNoProxy) { bypassNoProxy = it }
            ToggleRow("WebView SSL 证书错误放行", webViewSslBypass) { webViewSslBypass = it }
            ToggleRow("输出详细 Hook 日志 (LSPosed Logs)", logVerbose) { logVerbose = it }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == XposedConfig.MODE_BLACKLIST,
                    onClick = { mode = XposedConfig.MODE_BLACKLIST },
                    label = { Text("黑名单排除") }
                )
                FilterChip(
                    selected = mode == XposedConfig.MODE_WHITELIST,
                    onClick = { mode = XposedConfig.MODE_WHITELIST },
                    label = { Text("白名单仅启用") }
                )
            }

            OutlinedTextField(
                value = packagesText,
                onValueChange = { packagesText = it },
                label = {
                    Text(
                        if (mode == XposedConfig.MODE_WHITELIST) "仅 Hook 包名 (逗号分隔)"
                        else "排除 Hook 包名 (逗号分隔)"
                    )
                },
                placeholder = { Text("com.example.app1, com.example.app2") },
                minLines = 1,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            if (!statusMsg.isNullOrBlank()) {
                Text(
                    text = statusMsg!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Button(
                onClick = {
                    scope.launch {
                        isSaving = true
                        statusMsg = null
                        val cleanedPkgs = packagesText
                            .split(',', '\n')
                            .map { it.trim() }
                            .filter { it.matches(Regex("[a-zA-Z0-9._]+")) }
                        val enabledPkgs = if (mode == XposedConfig.MODE_WHITELIST) {
                            cleanedPkgs.joinToString(",")
                        } else {
                            ""
                        }
                        val disabledPkgs = if (mode == XposedConfig.MODE_BLACKLIST) {
                            (cleanedPkgs + "com.skynet.capture").distinct().joinToString(",")
                        } else {
                            "com.skynet.capture"
                        }
                        val content = buildString {
                            appendLine("enabled=$enabled")
                            appendLine("ssl_unpinning=$sslUnpinning")
                            appendLine("bypass_no_proxy=$bypassNoProxy")
                            appendLine("webview_ssl_bypass=$webViewSslBypass")
                            appendLine("log_verbose=$logVerbose")
                            appendLine("log_proxy_env=false")
                            appendLine("mode=$mode")
                            appendLine("enabled_packages=$enabledPkgs")
                            appendLine("disabled_packages=$disabledPkgs")
                        }
                        val cmd = """
                            mkdir -p /data/local/tmp/skynet
                            chmod 755 /data/local/tmp/skynet
                            cat << 'EOF' > ${XposedConfig.CONFIG_PATH}
$content
EOF
                            chmod 644 ${XposedConfig.CONFIG_PATH}
                            echo SAVED_OK
                        """.trimIndent()
                        val res = RootManager.exec(cmd, timeoutMs = 8_000L)
                        isSaving = false
                        statusMsg = if (res.isSuccess) {
                            "已同步到 ${XposedConfig.CONFIG_PATH}（重启目标 App 生效）"
                        } else {
                            "保存失败：${res.combinedOutput}"
                        }
                    }
                },
                enabled = !isSaving,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isSaving) "保存中..." else "保存并同步 LSPosed 配置")
            }
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
