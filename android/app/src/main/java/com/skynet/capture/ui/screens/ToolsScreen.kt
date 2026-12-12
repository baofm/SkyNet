package com.skynet.capture.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import com.skynet.capture.ui.theme.SkyNetIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.skynet.capture.ui.SkyNetUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    state: SkyNetUiState,
    onRefreshStatus: () -> Unit,
    onStartDaemon: () -> Unit,
    onStopDaemon: () -> Unit,
    onInstallSystemCa: () -> Unit,
    onRegenerateCa: () -> Unit,
    onPortModeChange: (String) -> Unit,
    onCustomPortsTextChange: (String) -> Unit,
    onApplyCustomPorts: (String) -> Unit,
    onBypassHostsChange: (String) -> Unit,
    onBlockQuicChange: (Boolean) -> Unit,
    onToggleFloatingWindow: () -> Unit,
    onEmergencyResetNetwork: () -> Unit
) {
    var showEmergencyConfirm by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("工具与设置", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = onRefreshStatus) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新状态")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            ProtobufSchemaCard()

            // 1. Environment Status Card (Root, Daemon, LSPosed)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("运行环境状态", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                    StatusLine(
                        title = "Root 权限 (MagiskSU)",
                        ok = state.isRootAvailable == true,
                        subtitle = when (state.isRootAvailable) {
                            true -> "已授权 (uid=0)"
                            false -> "未授权或未检测到 su"
                            null -> "检测中..."
                        }
                    )

                    StatusLine(
                        title = "本地抓包守护进程 (Daemon)",
                        ok = state.isDaemonOnline,
                        subtitle = if (state.isDaemonOnline) {
                            "在线 · v${state.health?.version ?: "?"} · API :${state.health?.apiPort ?: 18081} / Proxy :${state.health?.proxyPort ?: 18080}"
                        } else {
                            "离线 (${state.daemonBinaryPath})"
                        }
                    )

                    StatusLine(
                        title = "LSPosed 辅助模块",
                        ok = state.isLsposedActive,
                        subtitle = if (state.isLsposedActive) {
                            "已激活 (HookStatus.isModuleActive = true)"
                        } else {
                            "未激活 (可在 LSPosed 管理器中勾选 SkyNet)"
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onStartDaemon,
                            enabled = !state.isBusy && !state.isDaemonOnline,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("启动 Daemon")
                        }
                        OutlinedButton(
                            onClick = onStopDaemon,
                            enabled = !state.isBusy && state.isDaemonOnline,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("停止 Daemon")
                        }
                    }
                }
            }

            // 2. CA Certificate Management Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            SkyNetIcons.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("HTTPS 系统 CA 证书", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }

                    val ca = state.caInfo
                    if (ca != null && ca.exists) {
                        Text(
                            text = "安装状态: ${state.caInstallStatus.details}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.caInstallStatus.isReady) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = "Subject Hash: ${ca.subjectHashName}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                        Text(
                            text = "SHA-256: ${ca.sha256Fingerprint}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "有效期: ${ca.notBefore} ~ ${ca.notAfter}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "请先启动 Daemon 以自动生成本地调试 CA 证书。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onInstallSystemCa,
                            enabled = !state.isBusy && state.caInfo?.exists == true,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("安装到系统证书")
                        }
                        OutlinedButton(
                            onClick = onRegenerateCa,
                            enabled = !state.isBusy && state.isDaemonOnline,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("重新生成")
                        }
                    }
                }
            }

            // 3. TCP Port Capture Range Card (v1.1)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("TCP 端口捕获范围", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (state.isCapturing) "修改端口范围将自动热更新 iptables 规则，无需中断抓包。"
                        else "选择需要透明代理重定向的 TCP 端口范围。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "standard" to "仅 80/443 (标准)",
                            "custom" to "自定义端口",
                            "all" to "全 TCP 端口"
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = state.portMode == mode,
                                onClick = { onPortModeChange(mode) },
                                label = { Text(label) }
                            )
                        }
                    }

                    if (state.portMode == "custom") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = state.customPortsText,
                                onValueChange = onCustomPortsTextChange,
                                label = { Text("自定义端口 (逗号分隔)") },
                                placeholder = { Text("80, 443, 8080, 8443") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = { onApplyCustomPorts(state.customPortsText) }
                            ) {
                                Text("应用")
                            }
                        }
                    }
                }
            }

            // 4. Floating Window Card (v1.1)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = SkyNetIcons.PictureInPictureAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text("悬浮窗实时流监控", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = if (state.isFloatingWindowRunning) "悬浮窗运行中 — 可在任意应用上方查看实时请求"
                                else "在其他应用上方悬浮显示最近抓包请求与快捷开关",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = state.isFloatingWindowRunning,
                        onCheckedChange = { onToggleFloatingWindow() }
                    )
                }
            }

            // 5. Bypass Hosts & QUIC Options Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("代理高级设置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("屏蔽 QUIC (UDP 443)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "促使应用回落到 TCP/TLS，避免 HTTP/3 绕过抓包",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.blockQuic,
                            onCheckedChange = onBlockQuicChange
                        )
                    }

                    OutlinedTextField(
                        value = state.bypassHostsText,
                        onValueChange = onBypassHostsChange,
                        label = { Text("Bypass 透传域名 (每行一个，支持通配符 *)") },
                        placeholder = { Text("*.icbc.com.cn\n*.alipay.com") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // 3.5 LSPosed Config Card
            XposedConfigCard(isLsposedActive = state.isLsposedActive)

            // 4. Emergency Network Reset Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "防断网紧急恢复",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    Text(
                        "如果异常退出导致手机无法上网，点击下方按钮立即通过 Root 清理 SKYNET_OUTPUT 和 SKYNET_QUIC 全部 iptables 规则。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Button(
                        onClick = { showEmergencyConfirm = true },
                        enabled = !state.isBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("紧急重置网络规则 (防断网恢复)")
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showEmergencyConfirm) {
        AlertDialog(
            onDismissRequest = { showEmergencyConfirm = false },
            title = { Text("确认紧急重置网络规则？") },
            text = {
                Text("此操作将停止当前抓包并立即执行 root iptables 清理 SKYNET_OUTPUT / SKYNET_QUIC 链，恢复设备正常网络连接。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEmergencyConfirm = false
                        onEmergencyResetNetwork()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("立即重置")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmergencyConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun StatusLine(
    title: String,
    ok: Boolean,
    subtitle: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (ok) Icons.Default.CheckCircle else SkyNetIcons.Error,
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
