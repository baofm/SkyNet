package com.skynet.capture.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.skynet.capture.data.model.SessionMeta
import com.skynet.capture.data.model.UpstreamProxyConfig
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
    onUpdateUpstreamProxy: (UpstreamProxyConfig) -> Unit,
    onHostMappingsChange: (String) -> Unit,
    onIgnoreUpstreamTlsChange: (Boolean) -> Unit,
    onClearAutoBypassHosts: () -> Unit,
    onRefreshSessions: () -> Unit,
    onSaveSession: (name: String, note: String) -> Unit,
    onLoadSession: (id: String, replace: Boolean) -> Unit,
    onDeleteSession: (id: String) -> Unit,
    onImportHarUri: (uri: Uri, replace: Boolean) -> Unit,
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
                        onBlockQuicChange = onBlockQuicChange,
                        onUpdateUpstreamProxy = onUpdateUpstreamProxy,
                        onHostMappingsChange = onHostMappingsChange,
                        onIgnoreUpstreamTlsChange = onIgnoreUpstreamTlsChange,
                        onClearAutoBypassHosts = onClearAutoBypassHosts
                    )
                    2 -> AdvancedToolsSection(
                        state = state,
                        onRefreshSessions = onRefreshSessions,
                        onSaveSession = onSaveSession,
                        onLoadSession = onLoadSession,
                        onDeleteSession = onDeleteSession,
                        onImportHarUri = onImportHarUri
                    )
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
    onBlockQuicChange: (Boolean) -> Unit,
    onUpdateUpstreamProxy: (UpstreamProxyConfig) -> Unit,
    onHostMappingsChange: (String) -> Unit,
    onIgnoreUpstreamTlsChange: (Boolean) -> Unit,
    onClearAutoBypassHosts: () -> Unit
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

        if (state.autoBypassHosts.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "本次会话自动放行 (${state.autoBypassHosts.size})",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        state.autoBypassHosts.joinToString(", "),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onClearAutoBypassHosts) {
                    Text("清除")
                }
            }
        }
    }

    UpstreamNetworkCard(
        state = state,
        onUpdateUpstreamProxy = onUpdateUpstreamProxy,
        onHostMappingsChange = onHostMappingsChange,
        onIgnoreUpstreamTlsChange = onIgnoreUpstreamTlsChange
    )
}

@Composable
private fun UpstreamNetworkCard(
    state: SkyNetUiState,
    onUpdateUpstreamProxy: (UpstreamProxyConfig) -> Unit,
    onHostMappingsChange: (String) -> Unit,
    onIgnoreUpstreamTlsChange: (Boolean) -> Unit
) {
    var scheme by remember(state.upstreamProxy.scheme) { mutableStateOf(state.upstreamProxy.scheme) }
    var host by remember(state.upstreamProxy.host) { mutableStateOf(state.upstreamProxy.host) }
    var portText by remember(state.upstreamProxy.port) { mutableStateOf(state.upstreamProxy.port.toString()) }
    var username by remember(state.upstreamProxy.username) { mutableStateOf(state.upstreamProxy.username) }
    var password by remember(state.upstreamProxy.password) { mutableStateOf(state.upstreamProxy.password) }
    val enabled = state.upstreamProxy.enabled

    fun saveProxy(nextEnabled: Boolean = enabled, nextScheme: String = scheme) {
        val parsedPort = portText.trim().toIntOrNull()?.coerceIn(1, 65535) ?: 7890
        onUpdateUpstreamProxy(
            UpstreamProxyConfig(
                enabled = nextEnabled,
                scheme = nextScheme,
                host = host.trim(),
                port = parsedPort,
                username = username.trim(),
                password = password
            )
        )
    }

    SectionCard(title = "上游代理与开发网络") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "启用上游代理链 (HTTP / SOCKS5)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    "将抓包流量二次转发到公司代理、本地 VPN 或开发机代理",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = { saveProxy(nextEnabled = it) }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("http" to "HTTP CONNECT", "socks5" to "SOCKS5").forEach { (s, label) ->
                FilterChip(
                    selected = scheme.equals(s, true),
                    onClick = {
                        scheme = s
                        saveProxy(nextScheme = s)
                    },
                    label = { Text(label) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("代理主机") },
                placeholder = { Text("192.168.1.10 或 127.0.0.1") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(2f)
            )
            OutlinedTextField(
                value = portText,
                onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                label = { Text("端口") },
                placeholder = { Text("7890") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("用户名 (可选)") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("密码 (可选)") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            )
        }

        Button(
            onClick = { saveProxy() },
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("保存并热更新上游代理")
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        OutlinedTextField(
            value = state.hostMappingsText,
            onValueChange = onHostMappingsChange,
            label = { Text("自定义 Hosts 映射 (每行一条，支持通配符与端口)") },
            placeholder = { Text("api.example.com -> 192.168.1.50:8443\n*.dev.local -> 127.0.0.1") },
            minLines = 2,
            maxLines = 6,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "忽略上游自签名/无效 TLS 证书",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    "仅用于内网/测试环境自签名服务端，日常抓包建议保持关闭",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = state.ignoreUpstreamTlsErrors,
                onCheckedChange = onIgnoreUpstreamTlsChange
            )
        }
    }
}

@Composable
private fun AdvancedToolsSection(
    state: SkyNetUiState,
    onRefreshSessions: () -> Unit,
    onSaveSession: (name: String, note: String) -> Unit,
    onLoadSession: (id: String, replace: Boolean) -> Unit,
    onDeleteSession: (id: String) -> Unit,
    onImportHarUri: (uri: Uri, replace: Boolean) -> Unit
) {
    SessionArchiveCard(
        state = state,
        onRefreshSessions = onRefreshSessions,
        onSaveSession = onSaveSession,
        onLoadSession = onLoadSession,
        onDeleteSession = onDeleteSession,
        onImportHarUri = onImportHarUri
    )
    XposedConfigCard(isLsposedActive = state.isLsposedActive)
    ProtobufSchemaCard()
}

@Composable
private fun SessionArchiveCard(
    state: SkyNetUiState,
    onRefreshSessions: () -> Unit,
    onSaveSession: (name: String, note: String) -> Unit,
    onLoadSession: (id: String, replace: Boolean) -> Unit,
    onDeleteSession: (id: String) -> Unit,
    onImportHarUri: (uri: Uri, replace: Boolean) -> Unit
) {
    var showSaveDialog by remember { mutableStateOf(false) }
    var saveName by remember { mutableStateOf("") }
    var saveNote by remember { mutableStateOf("") }
    var replaceOnImport by remember { mutableStateOf(true) }

    val harPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportHarUri(uri, replaceOnImport)
    }

    SectionCard(title = "历史会话与 HAR 导入") {
        Text(
            text = "将当前内存抓包记录压缩归档到本地磁盘，或直接导入外部 .har 档案回放分析。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    saveName = ""
                    saveNote = ""
                    showSaveDialog = true
                },
                enabled = !state.isBusy && state.isDaemonOnline && state.totalFlows > 0,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("归档当前 (${state.totalFlows})")
            }
            OutlinedButton(
                onClick = { harPicker.launch(arrayOf("application/json", "application/octet-stream", "*/*")) },
                enabled = !state.isBusy,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("导入 .har")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "导入或加载会话时替换当前列表",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Switch(checked = replaceOnImport, onCheckedChange = { replaceOnImport = it })
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "已归档会话 (${state.sessions.size})",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium
            )
            TextButton(onClick = onRefreshSessions, enabled = state.isDaemonOnline) {
                Text("刷新")
            }
        }

        if (state.sessions.isEmpty()) {
            Text(
                "暂无已保存的历史会话。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            state.sessions.forEach { sess: SessionMeta ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sess.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "${sess.flowCount} 条 · ${(sess.sizeBytes / 1024).coerceAtLeast(1)} KB" +
                                    if (sess.note.isNotBlank()) " · ${sess.note}" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row {
                            TextButton(onClick = { onLoadSession(sess.id, replaceOnImport) }) {
                                Text("加载")
                            }
                            TextButton(onClick = { onDeleteSession(sess.id) }) {
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("归档当前抓包会话") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = saveName,
                        onValueChange = { saveName = it },
                        label = { Text("会话名称 (留空自动按时间命名)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = saveNote,
                        onValueChange = { saveNote = it },
                        label = { Text("备注 (可选)") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showSaveDialog = false
                    onSaveSession(saveName, saveNote)
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("取消") }
            }
        )
    }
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
