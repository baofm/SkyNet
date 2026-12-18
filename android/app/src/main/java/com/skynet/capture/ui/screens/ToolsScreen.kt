package com.skynet.capture.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skynet.capture.ui.SkyNetUiState
import com.skynet.capture.ui.theme.SkyNetIcons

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
    onStartRemoteWeb: () -> Unit,
    onStopRemoteWeb: () -> Unit,
    onEmergencyResetNetwork: () -> Unit
) {
    var selectedSection by remember { mutableIntStateOf(0) }
    var showEmergencyConfirm by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("工具与设置", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (state.isDaemonOnline) {
                                "Daemon v${state.health?.version ?: "?"} · :${state.health?.proxyPort ?: 18080}"
                            } else {
                                "Daemon 未运行"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.isDaemonOnline) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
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
        ) {
            if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Compact Environment Health Summary Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HealthPill("Root", state.isRootAvailable == true)
                HealthPill("Daemon", state.isDaemonOnline)
                HealthPill("系统 CA", state.caInstallStatus.isReady)
                HealthPill("LSPosed", state.isLsposedActive)
            }

            TabRow(selectedTabIndex = selectedSection) {
                Tab(
                    selected = selectedSection == 0,
                    onClick = { selectedSection = 0 },
                    text = { Text("核心运行") }
                )
                Tab(
                    selected = selectedSection == 1,
                    onClick = { selectedSection = 1 },
                    text = { Text("代理与证书") }
                )
                Tab(
                    selected = selectedSection == 2,
                    onClick = { selectedSection = 2 },
                    text = { Text("进阶扩展") }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedSection) {
                    0 -> CoreToolsSection(
                        state = state,
                        onStartDaemon = onStartDaemon,
                        onStopDaemon = onStopDaemon,
                        onToggleFloatingWindow = onToggleFloatingWindow,
                        onStartRemoteWeb = onStartRemoteWeb,
                        onStopRemoteWeb = onStopRemoteWeb,
                        onRequestEmergencyReset = { showEmergencyConfirm = true }
                    )
                    1 -> ProxyAndCaSection(
                        state = state,
                        onInstallSystemCa = onInstallSystemCa,
                        onRegenerateCa = onRegenerateCa,
                        onPortModeChange = onPortModeChange,
                        onCustomPortsTextChange = onCustomPortsTextChange,
                        onApplyCustomPorts = onApplyCustomPorts,
                        onBypassHostsChange = onBypassHostsChange,
                        onBlockQuicChange = onBlockQuicChange
                    )
                    2 -> AdvancedToolsSection(state = state)
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    if (showEmergencyConfirm) {
        AlertDialog(
            onDismissRequest = { showEmergencyConfirm = false },
            title = { Text("确认紧急重置网络规则？") },
            text = {
                Text("此操作将停止当前抓包并立即执行 Root iptables / ip6tables 清理 SKYNET_OUTPUT 与 SKYNET_QUIC 链，恢复设备正常网络连接。")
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
private fun CoreToolsSection(
    state: SkyNetUiState,
    onStartDaemon: () -> Unit,
    onStopDaemon: () -> Unit,
    onToggleFloatingWindow: () -> Unit,
    onStartRemoteWeb: () -> Unit,
    onStopRemoteWeb: () -> Unit,
    onRequestEmergencyReset: () -> Unit
) {
    SectionCard(title = "运行环境与守护进程") {
        StatusLine(
            title = "Root 权限 (MagiskSU / KernelSU)",
            ok = state.isRootAvailable == true,
            subtitle = when (state.isRootAvailable) {
                true -> "已授权 (uid=0)"
                false -> "未授权或未检测到 su"
                null -> "检测中..."
            }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        StatusLine(
            title = "本地抓包守护进程 (Daemon)",
            ok = state.isDaemonOnline,
            subtitle = if (state.isDaemonOnline) {
                "在线 · v${state.health?.version ?: "?"} · API :${state.health?.apiPort ?: 18081} / Proxy :${state.health?.proxyPort ?: 18080}"
            } else {
                "离线 (${state.daemonBinaryPath})"
            }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        StatusLine(
            title = "LSPosed 协同模块",
            ok = state.isLsposedActive,
            subtitle = if (state.isLsposedActive) {
                "已激活 · 支持 Java/Native SSL Pinning 绕过"
            } else {
                "未激活（可在 LSPosed 管理器中勾选 SkyNet 与目标 App）"
            }
        )
        Spacer(modifier = Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onStartDaemon,
                enabled = !state.isBusy && !state.isDaemonOnline,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("启动 Daemon")
            }
            OutlinedButton(
                onClick = onStopDaemon,
                enabled = !state.isBusy && state.isDaemonOnline,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("停止 Daemon")
            }
        }
    }

    SectionCard(title = "快捷体验") {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                    Text(
                        "悬浮窗实时流监控",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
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
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            text = "提示：也可在系统下拉快捷设置中编辑添加「SkyNet 抓包」磁贴，一键启停抓包。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    SectionCard(title = "桌面 Web 控制台") {
        val remote = state.remoteWebStatus
        Text(
            text = if (remote.running) {
                "电脑与手机在同一局域网时，可使用下面任一地址打开控制台。每次启动都会生成新的配对码。"
            } else {
                "开启后，电脑可以查看抓包数据并修改抓包、规则和应用配置。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (remote.running) {
            remote.addresses.forEach { address ->
                Text(
                    text = "http://$address:${remote.port}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = "配对码：${remote.pairingCode}",
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.Bold
            )
            OutlinedButton(
                onClick = onStopRemoteWeb,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) { Text("停止桌面 Web") }
        } else {
            Button(
                onClick = onStartRemoteWeb,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) { Text("开启桌面 Web") }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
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
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Text(
                "若异常退出导致手机无法上网，点击下方按钮立即清理全部 IPv4/IPv6 SKYNET 路由规则。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Button(
                onClick = onRequestEmergencyReset,
                enabled = !state.isBusy,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("紧急重置网络规则")
            }
        }
    }
}

@Composable
private fun ProxyAndCaSection(
    state: SkyNetUiState,
    onInstallSystemCa: () -> Unit,
    onRegenerateCa: () -> Unit,
    onPortModeChange: (String) -> Unit,
    onCustomPortsTextChange: (String) -> Unit,
    onApplyCustomPorts: (String) -> Unit,
    onBypassHostsChange: (String) -> Unit,
    onBlockQuicChange: (Boolean) -> Unit
) {
    SectionCard(title = "HTTPS 系统 CA 证书") {
        val ca = state.caInfo
        if (ca != null && ca.exists) {
            StatusLine(
                title = if (state.caInstallStatus.isReady) "系统证书已就绪" else "尚未安装到系统信任区",
                ok = state.caInstallStatus.isReady,
                subtitle = state.caInstallStatus.details
            )
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "Hash: ${ca.subjectHashName}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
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
                }
            }
        } else {
            Text(
                text = "请先在「核心运行」中启动 Daemon 以自动生成本地调试 CA 证书。",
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
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("安装系统证书")
            }
            OutlinedButton(
                onClick = onRegenerateCa,
                enabled = !state.isBusy && state.isDaemonOnline,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("重新生成")
            }
        }
    }

    SectionCard(title = "TCP 端口捕获范围") {
        Text(
            text = if (state.isCapturing) "修改端口范围将自动热更新路由规则，无需中断抓包。"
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
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { onApplyCustomPorts(state.customPortsText) },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("应用")
                }
            }
        }
    }

    SectionCard(title = "QUIC 降级与透传域名") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "屏蔽 QUIC (UDP 443)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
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
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun AdvancedToolsSection(state: SkyNetUiState) {
    XposedConfigCard(isLsposedActive = state.isLsposedActive)
    ProtobufSchemaCard()
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun HealthPill(label: String, ok: Boolean) {
    val dotColor = if (ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = dotColor.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, dotColor.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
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
