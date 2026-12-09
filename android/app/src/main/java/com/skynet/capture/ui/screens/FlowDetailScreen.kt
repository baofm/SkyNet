package com.skynet.capture.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.core.BodyFormatter
import com.skynet.capture.core.BodyViewMode
import com.skynet.capture.data.model.FlowDetail
import com.skynet.capture.data.model.ReplayResponse
import com.skynet.capture.data.model.WsFrame

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowDetailScreen(
    flow: FlowDetail,
    appInfoCache: AppInfoCache,
    isReplaying: Boolean,
    lastReplayResponse: ReplayResponse?,
    onBack: () -> Unit,
    onReplay: (method: String, url: String, headersText: String, bodyText: String) -> Unit,
    onCopiedToast: (String) -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var showReplayDialog by remember { mutableStateOf(false) }

    val hasWebSocket = flow.wsFrames.isNotEmpty() ||
        flow.protocol.equals("WS", ignoreCase = true) ||
        flow.protocol.equals("WSS", ignoreCase = true)
    val tabs = if (hasWebSocket) {
        listOf("Overview", "Request", "Response", "WS 帧 (${flow.wsFrames.size})")
    } else {
        listOf("Overview", "Request", "Response")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "${flow.method} ${flow.host}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = flow.path,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val curl = BodyFormatter.buildCurlCommand(flow)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("cURL", curl))
                            onCopiedToast("已复制 cURL 命令")
                        }
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "复制 cURL")
                    }
                    IconButton(onClick = { showReplayDialog = true }) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "重放请求")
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
            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title) }
                    )
                }
            }

            when (selectedTab) {
                0 -> OverviewTab(flow = flow, appInfoCache = appInfoCache)
                1 -> MessageTab(
                    headers = flow.reqHeaders,
                    bodyText = flow.reqBodyText,
                    bodyBase64 = flow.reqBodyBase64,
                    isBinary = flow.reqIsBinary
                )
                2 -> MessageTab(
                    headers = flow.resHeaders,
                    bodyText = flow.resBodyText,
                    bodyBase64 = flow.resBodyBase64,
                    isBinary = flow.resIsBinary
                )
                3 -> WsFramesTab(frames = flow.wsFrames)
            }
        }
    }

    if (showReplayDialog) {
        ReplayEditDialog(
            flow = flow,
            isReplaying = isReplaying,
            replayResponse = lastReplayResponse,
            onDismiss = { showReplayDialog = false },
            onSend = onReplay
        )
    }
}

@Composable
private fun OverviewTab(
    flow: FlowDetail,
    appInfoCache: AppInfoCache
) {
    val appInfo = remember(flow.uid) { appInfoCache.getAppInfoForUid(flow.uid) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            SelectionContainer {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KeyValueRow("URL", flow.url)
                    KeyValueRow("Method", flow.method)
                    KeyValueRow("Status", if (flow.status > 0) "${flow.status} (${flow.protocol})" else "ERR")
                    KeyValueRow("App / UID", "${appInfo.appName} (${appInfo.packageName}, UID=${flow.uid})")
                    KeyValueRow("Remote Addr", flow.remoteAddr.ifBlank { "-" })
                    KeyValueRow("Content-Type", flow.contentType.ifBlank { "-" })
                    KeyValueRow("Request Size", BodyFormatter.formatBytes(flow.reqSize))
                    KeyValueRow("Response Size", BodyFormatter.formatBytes(flow.resSize))
                    KeyValueRow("Duration", "${flow.durationMs} ms")
                    KeyValueRow("Timestamp", BodyFormatter.formatTimestamp(flow.timestampMs))
                    if (flow.rewritten || !flow.matchedRule.isNullOrBlank()) {
                        KeyValueRow(
                            "Rewritten / Matched Rule",
                            flow.matchedRule?.ifBlank { "已命中重写规则" } ?: "已命中重写规则"
                        )
                    }
                    if (!flow.error.isNullOrBlank()) {
                        KeyValueRow("Error", flow.error, isError = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyValueRow(key: String, value: String, isError: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = key,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun MessageTab(
    headers: List<List<String>>,
    bodyText: String,
    bodyBase64: String,
    isBinary: Boolean
) {
    var viewMode by remember { mutableStateOf(if (isBinary) BodyViewMode.HEX else BodyViewMode.JSON) }
    val formattedBody = remember(bodyText, bodyBase64, isBinary, viewMode) {
        BodyFormatter.formatBody(bodyText, bodyBase64, isBinary, viewMode)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Headers (${headers.size})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            SelectionContainer {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (headers.isEmpty()) {
                        Text(
                            "(No Headers)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        headers.forEach { pair ->
                            val k = pair.getOrNull(0).orEmpty()
                            val v = pair.getOrNull(1).orEmpty()
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "$k: ",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = v,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Body",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BodyViewMode.entries.forEach { mode ->
                    FilterChip(
                        selected = viewMode == mode,
                        onClick = { viewMode = mode },
                        label = { Text(mode.label) }
                    )
                }
            }
        }

        SelectionContainer {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .padding(10.dp)
            ) {
                Text(
                    text = formattedBody,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                )
            }
        }
    }
}

@Composable
private fun WsFramesTab(frames: List<WsFrame>) {
    if (frames.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "暂无 WebSocket 帧记录",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(frames, key = { it.id }) { frame ->
            val isSend = frame.direction.equals("send", ignoreCase = true)
            val dirColor = if (isSend) Color(0xFF0284C7) else Color(0xFF059669)
            val dirLabel = if (isSend) "↑ 发送" else "↓ 接收"
            val formattedPayload = remember(frame.id, frame.payloadText) {
                if (frame.payloadText.isBlank()) "(Empty Payload)"
                else BodyFormatter.prettyPrintJson(frame.payloadText)
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = dirColor.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = dirLabel,
                                color = dirColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = frame.opcode.uppercase(),
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = BodyFormatter.formatBytes(frame.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = BodyFormatter.formatTimestamp(frame.timestampMs),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SelectionContainer {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .padding(8.dp)
                        ) {
                            Text(
                                text = formattedPayload,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplayEditDialog(
    flow: FlowDetail,
    isReplaying: Boolean,
    replayResponse: ReplayResponse?,
    onDismiss: () -> Unit,
    onSend: (method: String, url: String, headersText: String, bodyText: String) -> Unit
) {
    var method by remember(flow.id) { mutableStateOf(flow.method) }
    var url by remember(flow.id) { mutableStateOf(flow.url) }
    var headersText by remember(flow.id) {
        mutableStateOf(
            flow.reqHeaders.joinToString("\n") { pair ->
                "${pair.getOrNull(0).orEmpty()}: ${pair.getOrNull(1).orEmpty()}"
            }
        )
    }
    var bodyText by remember(flow.id) { mutableStateOf(flow.reqBodyText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑并重放请求 (Replay)") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = method,
                        onValueChange = { method = it },
                        label = { Text("Method") },
                        singleLine = true,
                        modifier = Modifier.width(100.dp)
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("URL") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    label = { Text("Headers (Key: Value per line)") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = bodyText,
                    onValueChange = { bodyText = it },
                    label = { Text("Request Body") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )

                if (isReplaying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.height(20.dp).width(20.dp), strokeWidth = 2.dp)
                        Text("正在发送重放请求...", style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (replayResponse != null) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = if (replayResponse.ok) {
                            "响应: HTTP ${replayResponse.status} (${replayResponse.durationMs}ms)"
                        } else {
                            "重放失败: ${replayResponse.error ?: "未知错误"}"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (replayResponse.ok) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.error
                    )
                    if (replayResponse.resBodyText.isNotEmpty()) {
                        SelectionContainer {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant,
                                        RoundedCornerShape(6.dp)
                                    )
                                    .padding(8.dp)
                            ) {
                                Text(
                                    text = BodyFormatter.prettyPrintJson(replayResponse.resBodyText).take(2000),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSend(method, url, headersText, bodyText) },
                enabled = !isReplaying && url.isNotBlank()
            ) {
                Text("发送重放")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}
