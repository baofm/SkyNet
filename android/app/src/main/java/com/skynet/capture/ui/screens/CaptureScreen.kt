package com.skynet.capture.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.core.BodyFormatter
import com.skynet.capture.data.model.FlowSummary
import com.skynet.capture.ui.SkyNetUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureScreen(
    state: SkyNetUiState,
    appInfoCache: AppInfoCache,
    onToggleCapture: () -> Unit,
    onSearchChange: (String) -> Unit,
    onMethodFilterChange: (String) -> Unit,
    onStatusFilterChange: (String) -> Unit,
    onClearFlows: () -> Unit,
    onExportHar: () -> Unit,
    onRefresh: () -> Unit,
    onFlowClick: (Long) -> Unit,
    onToggleFloatingWindow: () -> Unit,
    onOpenPendingBreakpoint: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("SkyNet 抓包", fontWeight = FontWeight.SemiBold)
                        val statusText = when {
                            !state.isDaemonOnline -> "Daemon 未连接"
                            state.isCapturing -> "抓包中 · ${state.totalFlows} 条 (${state.captureMode})"
                            else -> "已就绪 · ${state.totalFlows} 条"
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.isCapturing) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onToggleFloatingWindow) {
                        Icon(
                            imageVector = Icons.Default.PictureInPictureAlt,
                            contentDescription = "悬浮窗",
                            tint = if (state.isFloatingWindowRunning) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                    IconButton(onClick = onClearFlows, enabled = state.isDaemonOnline) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "清空记录")
                    }
                    IconButton(onClick = onExportHar, enabled = state.isDaemonOnline && state.flows.isNotEmpty()) {
                        Icon(Icons.Default.Download, contentDescription = "导出 HAR")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onToggleCapture,
                containerColor = if (state.isCapturing) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
                contentColor = if (state.isCapturing) MaterialTheme.colorScheme.onError
                else MaterialTheme.colorScheme.onPrimary,
                icon = {
                    Icon(
                        imageVector = if (state.isCapturing) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                },
                text = {
                    Text(if (state.isCapturing) "停止抓包" else "开始抓包")
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (state.pendingBreakpoints.isNotEmpty()) {
                PendingBreakpointBanner(
                    pendingCount = state.pendingBreakpoints.size,
                    onClick = onOpenPendingBreakpoint
                )
            }

            // Search box
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onSearchChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                placeholder = { Text("搜索 URL / Host / Path...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "清除")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            // Quick Filter Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("ALL", "GET", "POST").forEach { m ->
                    FilterChip(
                        selected = state.selectedMethod == m,
                        onClick = { onMethodFilterChange(m) },
                        label = { Text(if (m == "ALL") "全部方法" else m) }
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                listOf(
                    "ALL" to "全部状态",
                    "2xx" to "2xx",
                    "4xx" to "4xx",
                    "5xx" to "5xx",
                    "err" to "ERR"
                ).forEach { (key, label) ->
                    FilterChip(
                        selected = state.selectedStatusGroup == key,
                        onClick = { onStatusFilterChange(key) },
                        label = { Text(label) }
                    )
                }
            }

            HorizontalDivider()

            if (state.flows.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (state.isCapturing) "等待网络流量..." else "暂无抓包记录",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (!state.isDaemonOnline) "请先在「工具与设置」中启动 Daemon 或直接点击右下角开始抓包"
                            else "点击右下角「开始抓包」捕获目标应用 HTTP/HTTPS 请求",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    items(state.flows, key = { it.id }) { flow ->
                        FlowListItem(
                            flow = flow,
                            appInfoCache = appInfoCache,
                            onClick = { onFlowClick(flow.id) }
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun FlowListItem(
    flow: FlowSummary,
    appInfoCache: AppInfoCache,
    onClick: () -> Unit
) {
    val appInfo = remember(flow.uid) { appInfoCache.getAppInfoForUid(flow.uid) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // App Icon
        if (appInfo.icon != null) {
            Image(
                bitmap = appInfo.icon,
                contentDescription = appInfo.appName,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Android,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            // Top Row: Method Pill + Status Badge + v1.1 Badges + Host
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MethodPill(method = flow.method)
                StatusBadge(status = flow.status, error = flow.error)
                if (flow.rewritten) {
                    val rwLabel = if (flow.matchedRule?.contains("mock", ignoreCase = true) == true) "MOCK" else "RW"
                    Surface(
                        color = Color(0xFF7C3AED).copy(alpha = 0.16f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = rwLabel,
                            color = Color(0xFF7C3AED),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                if (flow.protocol.equals("WS", ignoreCase = true) ||
                    flow.protocol.equals("WSS", ignoreCase = true) ||
                    flow.wsFrameCount > 0
                ) {
                    Surface(
                        color = Color(0xFF0891B2).copy(alpha = 0.16f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = "WS · ${flow.wsFrameCount}帧",
                            color = Color(0xFF0891B2),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = flow.host.ifBlank { flow.url },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(3.dp))

            // Middle Row: Path
            Text(
                text = flow.path.ifBlank { "/" },
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Bottom Metadata Row: App Name + Duration + Size + Timestamp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${appInfo.appName} (UID ${flow.uid})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${flow.durationMs}ms · ${BodyFormatter.formatBytes(flow.resSize)} · ${BodyFormatter.formatTimestamp(flow.timestampMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun MethodPill(method: String) {
    val bgColor = when (method.uppercase()) {
        "GET" -> Color(0xFF0284C7)
        "POST" -> Color(0xFF059669)
        "PUT" -> Color(0xFFD97706)
        "DELETE" -> Color(0xFFDC2626)
        "PATCH" -> Color(0xFF7C3AED)
        else -> Color(0xFF475569)
    }
    Surface(
        color = bgColor.copy(alpha = 0.16f),
        shape = RoundedCornerShape(4.dp)
    ) {
        Text(
            text = method.ifBlank { "?" },
            color = bgColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun StatusBadge(status: Int, error: String?) {
    val (label, color) = when {
        !error.isNullOrBlank() || status == 0 -> "ERR" to Color(0xFFDC2626)
        status in 200..299 -> status.toString() to Color(0xFF16A34A)
        status in 300..399 -> status.toString() to Color(0xFF0284C7)
        status in 400..499 -> status.toString() to Color(0xFFD97706)
        status >= 500 -> status.toString() to Color(0xFFDC2626)
        else -> status.toString() to Color(0xFF64748B)
    }
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(4.dp)
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
