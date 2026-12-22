package com.skynet.capture.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import com.skynet.capture.ui.theme.SkyNetIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.core.BodyCursor
import com.skynet.capture.core.BodyFormatter
import com.skynet.capture.core.BodyPreview
import com.skynet.capture.core.BodyViewMode
import com.skynet.capture.core.FormattedBodyResult
import com.skynet.capture.core.ProtobufSchemaStore
import com.skynet.capture.data.model.FlowDetail
import com.skynet.capture.data.model.ReplayResponse
import com.skynet.capture.data.model.WsFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val WS_FRAME_PREVIEW_CHARS = 8 * 1024
private const val REPLAY_MAX_EDIT_BODY_CHARS = 64 * 1024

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
    val scope = rememberCoroutineScope()
    var selectedTab by remember(flow.id) { mutableIntStateOf(0) }
    var showReplayDialog by remember(flow.id) { mutableStateOf(false) }
    var showCopyMenu by remember(flow.id) { mutableStateOf(false) }

    val hasWebSocket = flow.wsFrames.isNotEmpty() ||
        flow.protocol.equals("WS", ignoreCase = true) ||
        flow.protocol.equals("WSS", ignoreCase = true)
    val tabs = if (hasWebSocket) {
        listOf("Overview", "Request", "Response", "WS 帧 (${flow.wsFrames.size})")
    } else {
        listOf("Overview", "Request", "Response")
    }
    val safeTab = selectedTab.coerceIn(0, tabs.lastIndex)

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
                    Box {
                        IconButton(onClick = { showCopyMenu = true }) {
                            Icon(SkyNetIcons.ContentCopy, contentDescription = "复制代码片段")
                        }
                        DropdownMenu(
                            expanded = showCopyMenu,
                            onDismissRequest = { showCopyMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("复制 cURL") },
                                onClick = {
                                    showCopyMenu = false
                                    scope.launch {
                                        val snippet = withContext(Dispatchers.Default) {
                                            BodyFormatter.buildCurlCommand(flow)
                                        }
                                        copyTextSafely(context, "cURL", snippet, "已复制 cURL 命令", onCopiedToast)
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("复制 Python (requests)") },
                                onClick = {
                                    showCopyMenu = false
                                    scope.launch {
                                        val snippet = withContext(Dispatchers.Default) {
                                            BodyFormatter.buildPythonRequestsSnippet(flow)
                                        }
                                        copyTextSafely(context, "Python", snippet, "已复制 Python 代码", onCopiedToast)
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("复制 OkHttp (Kotlin)") },
                                onClick = {
                                    showCopyMenu = false
                                    scope.launch {
                                        val snippet = withContext(Dispatchers.Default) {
                                            BodyFormatter.buildOkHttpKotlinSnippet(flow)
                                        }
                                        copyTextSafely(context, "OkHttp", snippet, "已复制 OkHttp 代码", onCopiedToast)
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("复制 HTTPie") },
                                onClick = {
                                    showCopyMenu = false
                                    scope.launch {
                                        val snippet = withContext(Dispatchers.Default) {
                                            BodyFormatter.buildHttpieCommand(flow)
                                        }
                                        copyTextSafely(context, "HTTPie", snippet, "已复制 HTTPie 命令", onCopiedToast)
                                    }
                                }
                            )
                        }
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
            TabRow(selectedTabIndex = safeTab) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = safeTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title) }
                    )
                }
            }

            when (safeTab) {
                0 -> OverviewTab(
                    flow = flow,
                    appInfoCache = appInfoCache,
                    onCopyUrl = {
                        copyTextSafely(context, "URL", flow.url, "已复制 URL", onCopiedToast)
                    }
                )
                1 -> key(flow.id, "req") {
                    MessageTab(
                        headers = flow.reqHeaders,
                        bodyText = flow.reqBodyText,
                        bodyBase64 = flow.reqBodyBase64,
                        isBinary = flow.reqIsBinary,
                        textTruncated = flow.reqTextTruncated,
                        wireSize = flow.reqSize,
                        host = flow.host,
                        path = flow.path,
                        response = false,
                        onCopiedToast = onCopiedToast
                    )
                }
                2 -> key(flow.id, "res") {
                    MessageTab(
                        headers = flow.resHeaders,
                        bodyText = flow.resBodyText,
                        bodyBase64 = flow.resBodyBase64,
                        isBinary = flow.resIsBinary,
                        textTruncated = flow.resTextTruncated,
                        wireSize = flow.resSize,
                        host = flow.host,
                        path = flow.path,
                        response = true,
                        onCopiedToast = onCopiedToast
                    )
                }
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

private fun copyTextSafely(
    context: Context,
    label: String,
    text: String,
    successMessage: String,
    onToast: (String) -> Unit
) {
    val truncated = text.length > BodyFormatter.MAX_CLIPBOARD_CHARS
    val payload = if (truncated) text.substring(0, BodyFormatter.MAX_CLIPBOARD_CHARS) else text
    val ok = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, payload))
    }.isSuccess
    if (!ok) {
        onToast("复制失败：内容过大")
    } else if (truncated) {
        onToast("$successMessage（已截取前 ${BodyFormatter.formatBytes(BodyFormatter.MAX_CLIPBOARD_CHARS.toLong())}）")
    } else {
        onToast(successMessage)
    }
}

@Composable
private fun OverviewTab(
    flow: FlowDetail,
    appInfoCache: AppInfoCache,
    onCopyUrl: () -> Unit
) {
    val appInfo = remember(flow.uid) { appInfoCache.getAppInfoForUid(flow.uid) }
    val statusColor = when {
        flow.error != null || flow.status == 0 -> MaterialTheme.colorScheme.error
        flow.status in 200..299 -> MaterialTheme.colorScheme.tertiary
        flow.status in 300..399 -> MaterialTheme.colorScheme.primary
        flow.status in 400..499 -> Color(0xFFD97706)
        else -> MaterialTheme.colorScheme.error
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Hero Summary Card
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MethodPill(method = flow.method)
                    Surface(
                        color = statusColor.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = if (flow.status > 0) "${flow.status}" else "ERR",
                            color = statusColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = flow.protocol.ifBlank { "HTTP/1.1" },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = BodyFormatter.formatTimestamp(flow.timestampMs),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // 3-Column Metric Tiles
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OverviewMetricTile(
                        label = "耗时",
                        value = "${flow.durationMs} ms",
                        modifier = Modifier.weight(1f)
                    )
                    OverviewMetricTile(
                        label = "请求大小",
                        value = BodyFormatter.formatBytes(flow.reqSize),
                        modifier = Modifier.weight(1f)
                    )
                    OverviewMetricTile(
                        label = "响应大小",
                        value = BodyFormatter.formatBytes(flow.resSize),
                        modifier = Modifier.weight(1f)
                    )
                }

                // Copyable Full URL Box
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Text(
                                text = flow.url,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(onClick = onCopyUrl, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = SkyNetIcons.ContentCopy,
                                contentDescription = "复制 URL",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        // 2. Rewritten / Error Highlight Cards
        if (!flow.error.isNullOrBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
            ) {
                SelectionContainer {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "错误信息",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = flow.error,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }

        if (flow.rewritten || !flow.matchedRule.isNullOrBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF7C3AED).copy(alpha = 0.10f)),
                border = BorderStroke(1.dp, Color(0xFF7C3AED).copy(alpha = 0.35f))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "已命中重写 / Mock 规则",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF7C3AED)
                    )
                    Text(
                        text = flow.matchedRule?.ifBlank { "已应用重写规则" } ?: "已应用重写规则",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // 3. Connection & App Attribution Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            SelectionContainer {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "连接与应用归属",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    KeyValueRow("来源应用", "${appInfo.appName} (${appInfo.packageName}, UID=${flow.uid})")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    KeyValueRow("远端地址", flow.remoteAddr.ifBlank { "-" })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    KeyValueRow("Content-Type", flow.contentType.ifBlank { "-" })
                }
            }
        }
    }
}

@Composable
private fun OverviewMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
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
    isBinary: Boolean,
    textTruncated: Boolean?,
    wireSize: Long,
    host: String,
    path: String,
    response: Boolean,
    onCopiedToast: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val schemaStore = remember { ProtobufSchemaStore.get(context) }
    val catalog by schemaStore.catalog.collectAsState()
    var explicitType by remember(host, path, response, catalog.schema) {
        mutableStateOf(schemaStore.selectedType(host, path, response))
    }
    var showTypePicker by remember { mutableStateOf(false) }
    LaunchedEffect(schemaStore) { schemaStore.load() }
    if (showTypePicker) {
        ProtobufTypeDialog(
            schema = catalog.schema,
            selected = explicitType,
            onSelect = { type ->
                schemaStore.selectType(host, path, response, type)
                explicitType = type
                showTypePicker = false
            },
            onDismiss = { showTypePicker = false }
        )
    }

    val mayUseProtobuf = remember(isBinary, explicitType, headers) {
        isBinary || explicitType != null || headers.any { header ->
            header.firstOrNull().equals("content-type", ignoreCase = true) &&
                header.getOrNull(1)?.let {
                    it.contains("grpc", ignoreCase = true) ||
                        it.contains("protobuf", ignoreCase = true) ||
                        it.contains("octet-stream", ignoreCase = true)
                } == true
        }
    }
    val prepared by produceState<BodyPreview?>(
        null, bodyText, bodyBase64, isBinary, textTruncated, wireSize, headers, path, response,
        catalog.schema, catalog.loaded, explicitType, mayUseProtobuf
    ) {
        value = null
        if (mayUseProtobuf && !catalog.loaded) return@produceState
        value = withContext(Dispatchers.Default) {
            val message = catalog.schema?.message(path, response, explicitType)
            BodyFormatter.preparePreview(bodyText, bodyBase64, isBinary, textTruncated, wireSize, headers, message)
        }
    }
    val body = prepared
    if (body == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    var selectedMode by remember(body) { mutableStateOf(body.defaultMode) }
    val viewMode = selectedMode
    val pages = remember(body, viewMode) { mutableStateListOf(BodyCursor()) }
    val cursor = pages.last()
    var maxHexBytes by remember(body, viewMode) { mutableIntStateOf(BodyFormatter.DEFAULT_HEX_BYTES) }
    val hexLimit = maxHexBytes
    val formattedResult by key(body, viewMode, cursor, hexLimit) {
        produceState<FormattedBodyResult?>(null) {
            value = withContext(Dispatchers.Default) {
                BodyFormatter.formatBodyPage(body, bodyBase64, viewMode, cursor, hexLimit)
            }
        }
    }
    val isFormatting = formattedResult == null

    val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant
    val bodyMonoStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 18.sp
    )

    val queryParams = remember(path, response) {
        if (!response) BodyFormatter.parseQueryParams(path) else emptyList()
    }
    val cookies = remember(headers, response) {
        BodyFormatter.parseCookies(headers, isResponse = response)
    }
    val contentTypeHeader = remember(headers) {
        headers.firstOrNull { it.getOrNull(0)?.equals("content-type", ignoreCase = true) == true }
            ?.getOrNull(1).orEmpty().lowercase()
    }
    val isImageContent = contentTypeHeader.startsWith("image/") && bodyBase64.isNotEmpty()
    val decodedImage by produceState<Pair<ImageBitmap, Pair<Int, Int>>?>(null, isImageContent, bodyBase64) {
        if (!isImageContent) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            runCatching {
                val raw = BodyFormatter.decodeBase64Safe(bodyBase64)
                val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return@runCatching null
                bmp.asImageBitmap() to (bmp.width to bmp.height)
            }.getOrNull()
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp)
    ) {
        if (queryParams.isNotEmpty()) {
            item(key = "query_params_section") {
                StructuredKeyValueCard(
                    title = "Query Params (${queryParams.size})",
                    entries = queryParams,
                    containerColor = surfaceVariantColor
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }

        if (cookies.isNotEmpty()) {
            item(key = "cookies_section") {
                StructuredKeyValueCard(
                    title = if (response) "Set-Cookie (${cookies.size})" else "Cookies (${cookies.size})",
                    entries = cookies,
                    containerColor = surfaceVariantColor
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }

        item(key = "headers_title") {
            Text(
                text = "Headers (${headers.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        if (headers.isEmpty()) {
            item(key = "headers_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(surfaceVariantColor, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        "(No Headers)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            itemsIndexed(
                items = headers,
                key = { index, _ -> "hdr_$index" }
            ) { index, pair ->
                val isFirst = index == 0
                val isLast = index == headers.lastIndex
                val shape = RoundedCornerShape(
                    topStart = if (isFirst) 8.dp else 0.dp,
                    topEnd = if (isFirst) 8.dp else 0.dp,
                    bottomStart = if (isLast) 8.dp else 0.dp,
                    bottomEnd = if (isLast) 8.dp else 0.dp
                )
                val k = pair.getOrNull(0).orEmpty()
                val v = pair.getOrNull(1).orEmpty()
                SelectionContainer {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(surfaceVariantColor, shape)
                            .padding(
                                start = 10.dp,
                                end = 10.dp,
                                top = if (isFirst) 10.dp else 2.dp,
                                bottom = if (isLast) 10.dp else 2.dp
                            )
                    ) {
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

        item(key = "body_toolbar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Body",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    val bytesEst = body.storedBytes
                    if (bytesEst > 0) {
                        Text(
                            text = BodyFormatter.formatBytes(bytesEst.toLong()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isFormatting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    IconButton(
                        modifier = Modifier.size(28.dp),
                        enabled = !isFormatting && (!body.binary || viewMode == BodyViewMode.HEX ||
                            (viewMode == BodyViewMode.JSON && body.grpc?.json != null)),
                        onClick = {
                            scope.launch {
                                val textToCopy = withContext(Dispatchers.Default) {
                                    when {
                                        viewMode == BodyViewMode.HEX -> {
                                            formattedResult?.chunks?.joinToString("\n").orEmpty()
                                        }
                                        viewMode == BodyViewMode.JSON && body.json -> BodyFormatter.prettyPrintJsonFast(
                                            body.jsonText, maxOutputChars = BodyFormatter.MAX_CLIPBOARD_CHARS + 1
                                        ).first
                                        body.text.isNotEmpty() -> body.text
                                        else -> formattedResult?.chunks?.joinToString("\n").orEmpty()
                                    }
                                }
                                if (textToCopy.isBlank()) {
                                    onCopiedToast("Body 为空")
                                } else {
                                    copyTextSafely(
                                        context = context,
                                        label = "SkyNet Body",
                                        text = textToCopy,
                                        successMessage = "已复制 Body",
                                        onToast = onCopiedToast
                                    )
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = SkyNetIcons.ContentCopy,
                            contentDescription = "复制 Body",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BodyViewMode.entries.forEach { mode ->
                        FilterChip(
                            selected = viewMode == mode,
                            onClick = { selectedMode = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }
            }
        }

        if (isImageContent && decodedImage != null) {
            val (imgBitmap, dims) = decodedImage!!
            item(key = "image_preview") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    colors = CardDefaults.cardColors(containerColor = surfaceVariantColor)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "图片预览 (${dims.first} × ${dims.second})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Image(
                            bitmap = imgBitmap,
                            contentDescription = "Response Image Preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 80.dp, max = 320.dp)
                        )
                    }
                }
            }
        }

        if (body.grpc != null || mayUseProtobuf) {
            item(key = "protobuf_type") {
                TextButton(onClick = { showTypePicker = true }) {
                    Text(if (explicitType == null) "Protobuf 协议：自动匹配 · 选择消息类型" else "消息类型：" + explicitType)
                }
                if (explicitType != null && catalog.schema?.message(path, response, explicitType) == null) {
                    Text("所选消息类型未加载，请重新导入协议或选择类型。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (viewMode == BodyViewMode.JSON && body.grpc?.json != null) {
            item(key = "grpc_format") {
                Text(body.grpc.note, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
            }
        } else if (viewMode != BodyViewMode.HEX && body.truncated && !body.binary) {
            item(key = "capture_limit") {
                Text(
                    text = "正文超出保存上限，仅可查看已保存的部分。",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
        }

        val currentResult = formattedResult
        if (currentResult == null) {
            item(key = "body_loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(surfaceVariantColor, RoundedCornerShape(8.dp))
                        .padding(vertical = 24.dp, horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "正在格式化正文…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            val chunks = currentResult.chunks
            itemsIndexed(
                items = chunks,
                key = { index, _ -> "body_${viewMode.name}_${cursor.offset}_$index" }
            ) { index, chunk ->
                val isFirst = index == 0
                val isLast = index == chunks.lastIndex
                val shape = RoundedCornerShape(
                    topStart = if (isFirst) 8.dp else 0.dp,
                    topEnd = if (isFirst) 8.dp else 0.dp,
                    bottomStart = if (isLast) 8.dp else 0.dp,
                    bottomEnd = if (isLast) 8.dp else 0.dp
                )
                SelectionContainer {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(surfaceVariantColor, shape)
                            .padding(
                                start = 10.dp,
                                end = 10.dp,
                                top = if (isFirst) 10.dp else 0.dp,
                                bottom = if (isLast) 10.dp else 0.dp
                            )
                    ) {
                        Text(
                            text = chunk,
                            style = bodyMonoStyle
                        )
                    }
                }
            }

            if (viewMode == BodyViewMode.HEX && currentResult.hexBytesShown < body.storedBytes) {
                item(key = "hex_more") {
                    Column(Modifier.padding(top = 10.dp)) {
                        Text("已显示 ${BodyFormatter.formatBytes(currentResult.hexBytesShown.toLong())} / ${BodyFormatter.formatBytes(body.storedBytes.toLong())}")
                        if (maxHexBytes < BodyFormatter.MAX_HEX_BYTES) {
                            OutlinedButton(onClick = {
                                maxHexBytes = (maxHexBytes + BodyFormatter.HEX_LOAD_STEP_BYTES).coerceAtMost(BodyFormatter.MAX_HEX_BYTES)
                            }) { Text("加载更多 (+16KB)") }
                        }
                    }
                }
            }
            if (viewMode != BodyViewMode.HEX && (pages.size > 1 || currentResult.nextPage != null)) {
                item(key = "body_pages") {
                    val toolbarIndex = 1 + headers.size.coerceAtLeast(1)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (pages.size > 1 && pages.last() == cursor) pages.removeAt(pages.lastIndex)
                                scope.launch { listState.scrollToItem(toolbarIndex) }
                            },
                            enabled = pages.size > 1
                        ) { Text("上一页") }
                        Text("第 ${pages.size} 页")
                        OutlinedButton(
                            onClick = {
                                if (pages.last() == cursor) currentResult.nextPage?.let { pages.add(it) }
                                scope.launch { listState.scrollToItem(toolbarIndex) }
                            },
                            enabled = currentResult.nextPage != null
                        ) { Text("下一页") }
                    }
                }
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
            WsFrameCard(frame = frame)
        }
    }
}

@Composable
private fun WsFrameCard(frame: WsFrame) {
    val isSend = frame.direction.equals("send", ignoreCase = true)
    val dirColor = if (isSend) Color(0xFF0284C7) else Color(0xFF059669)
    val dirLabel = if (isSend) "↑ 发送" else "↓ 接收"
    var expanded by remember(frame.id) { mutableStateOf(false) }

    val limit = if (expanded) 64 * 1024 else WS_FRAME_PREVIEW_CHARS
    val formattedPair by produceState(
        initialValue = (if (frame.payloadText.isBlank()) "(Empty Payload)" else "格式化中...") to false,
        key1 = frame.id,
        key2 = frame.payloadText,
        key3 = limit
    ) {
        value = withContext(Dispatchers.Default) {
            if (frame.payloadText.isBlank()) {
                "(Empty Payload)" to false
            } else if (BodyFormatter.looksLikeJson(frame.payloadText)) {
                BodyFormatter.prettyPrintJsonFast(frame.payloadText, maxOutputChars = limit)
            } else {
                val truncated = frame.payloadText.length > limit
                val text = if (truncated) frame.payloadText.substring(0, limit) else frame.payloadText
                text to truncated
            }
        }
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
                        text = formattedPair.first,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    )
                }
            }
            if (formattedPair.second && !expanded) {
                TextButton(
                    onClick = { expanded = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text("展开更多内容")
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
    val bodyWasTruncated = remember(flow.id) { flow.reqBodyText.length > REPLAY_MAX_EDIT_BODY_CHARS }
    var bodyText by remember(flow.id) {
        mutableStateOf(
            if (flow.reqBodyText.length > REPLAY_MAX_EDIT_BODY_CHARS) {
                flow.reqBodyText.substring(0, REPLAY_MAX_EDIT_BODY_CHARS)
            } else {
                flow.reqBodyText
            }
        )
    }

    val replayPreview by produceState(
        initialValue = "",
        key1 = replayResponse?.resBodyText
    ) {
        val raw = replayResponse?.resBodyText.orEmpty()
        value = if (raw.isEmpty()) {
            ""
        } else {
            withContext(Dispatchers.Default) {
                BodyFormatter.prettyPrintJson(raw, maxOutputChars = 2000)
            }
        }
    }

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
                    label = {
                        Text(
                            if (bodyWasTruncated) "Request Body（已截断前 64KB 以便编辑）"
                            else "Request Body"
                        )
                    },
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
                    if (replayPreview.isNotEmpty()) {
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
                                    text = replayPreview,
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

@Composable
private fun StructuredKeyValueCard(
    title: String,
    entries: List<Pair<String, String>>,
    containerColor: Color
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(bottom = 6.dp)
        )
        Surface(
            color = containerColor,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            SelectionContainer {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    entries.forEach { (k, v) ->
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "$k = ",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.secondary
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
}
