package com.skynet.capture.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.core.BodyFormatter
import com.skynet.capture.core.CaptureFilterState
import com.skynet.capture.core.ContentCategory
import com.skynet.capture.core.FilterPreset
import com.skynet.capture.core.FlowFilterEngine
import com.skynet.capture.core.FlowOrder
import com.skynet.capture.core.ProtocolFilter
import com.skynet.capture.data.model.FlowSummary
import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.ui.SkyNetUiState
import com.skynet.capture.ui.theme.SkyNetIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureScreen(
    state: SkyNetUiState,
    appInfoCache: AppInfoCache,
    onToggleCapture: () -> Unit,
    onOrderChange: (FlowOrder) -> Unit,
    onUpdateAnnotation: (FlowSummary, Boolean, String) -> Unit,
    onFilterQueryChange: (String) -> Unit,
    onAppendFilterQuery: (String) -> Unit,
    onUpdateFilterState: (CaptureFilterState) -> Unit,
    onToggleMethodFilter: (String) -> Unit,
    onToggleStatusFilter: (String) -> Unit,
    onToggleContentCategory: (ContentCategory) -> Unit,
    onToggleHideAssets: () -> Unit,
    onToggleOnlyRewritten: () -> Unit,
    onToggleSlowFilter: () -> Unit,
    onFocusHost: (String) -> Unit,
    onRemoveFocusHost: (String) -> Unit,
    onExcludeHost: (String) -> Unit,
    onRemoveExcludeHost: (String) -> Unit,
    onFocusAppUid: (Int, String) -> Unit,
    onRemoveFilterAppUid: (Int) -> Unit,
    onResetFilters: () -> Unit,
    onApplyPreset: (FilterPreset) -> Unit,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (String) -> Unit,
    onClearFlows: (List<FlowRef>) -> Unit,
    onExportHar: (List<FlowRef>, Boolean) -> Unit,
    onRefresh: () -> Unit,
    onFlowClick: (Long) -> Unit,
    onToggleFloatingWindow: () -> Unit,
    onOpenPendingBreakpoint: () -> Unit,
    onStartDaemon: () -> Unit,
    onNavigateToApps: () -> Unit,
    onNavigateToTools: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val context = LocalContext.current
    val filter = state.filterState
    val focusManager = LocalFocusManager.current
    val searchFocus = remember { FocusRequester() }
    var focusAfterHelp by remember { mutableStateOf(false) }
    LaunchedEffect(focusAfterHelp) {
        if (focusAfterHelp) {
            searchFocus.requestFocus()
            focusAfterHelp = false
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(state.flowOrder) { listState.scrollToItem(0) }
    var showAdvancedSheet by remember { mutableStateOf(false) }
    var showSyntaxHelp by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<FlowAction?>(null) }
    val actionsEnabled = state.isDaemonOnline && !state.isBusy && state.rawFlows.isNotEmpty() &&
        !state.isSearchingContent && state.filterSyntaxWarning == null
    var longPressedFlow by remember { mutableStateOf<FlowSummary?>(null) }

    val statusDotColor = when {
        !state.isDaemonOnline -> MaterialTheme.colorScheme.error
        state.isCapturing -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val modeLabel = when (state.captureMode) {
        "whitelist" -> "白名单 ${state.selectedUids.size} 应用"
        "blacklist" -> "黑名单排除 ${state.selectedUids.size}"
        else -> "全局捕获"
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor)
                            )
                            Text("SkyNet", fontWeight = FontWeight.Bold)
                        }
                        val countDesc = if (filter.hasActiveFilters) {
                            "筛选 ${state.flows.size}/${state.rawFlows.size}"
                        } else {
                            "${state.totalFlows} 条"
                        }
                        val statusText = when {
                            !state.isDaemonOnline -> "Daemon 未连接"
                            state.isCapturing -> "抓包中 · $countDesc · $modeLabel"
                            else -> "已就绪 · $countDesc · $modeLabel"
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.isCapturing) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onToggleFloatingWindow) {
                        Icon(
                            imageVector = SkyNetIcons.PictureInPictureAlt,
                            contentDescription = "悬浮窗",
                            tint = if (state.isFloatingWindowRunning) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                    IconButton(onClick = { action = FlowAction.Delete }, enabled = actionsEnabled) {
                        Icon(SkyNetIcons.DeleteSweep, contentDescription = "删除记录")
                    }
                    IconButton(onClick = { action = FlowAction.Export }, enabled = actionsEnabled) {
                        Icon(SkyNetIcons.Download, contentDescription = "导出 HAR")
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
                        imageVector = if (state.isCapturing) SkyNetIcons.Stop else Icons.Default.PlayArrow,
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

            // Actionable guidance banner when daemon is offline or whitelist has no apps selected
            if (!state.isDaemonOnline) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "本地抓包守护进程未启动",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onNavigateToTools) {
                            Text("设置")
                        }
                        Button(
                            onClick = onStartDaemon,
                            enabled = !state.isBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("启动", fontSize = 12.sp)
                        }
                    }
                }
            } else if (state.captureMode == "whitelist" && state.selectedUids.isEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "白名单模式尚未勾选任何目标应用",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = onNavigateToApps,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("选择应用", fontSize = 12.sp)
                        }
                    }
                }
            }

            // Search & Expression Filter Box (Charles + mitmproxy style)
            OutlinedTextField(
                value = filter.query,
                onValueChange = onFilterQueryChange,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                isError = state.filterSyntaxWarning != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .focusRequester(searchFocus),
                placeholder = {
                    Text(
                        text = if (filter.useRegex) "URL 正则或筛选表达式"
                        else "URL、~m POST、~b 正文",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (filter.query.isNotEmpty()) {
                            IconButton(
                                onClick = { onFilterQueryChange("") },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    Icons.Default.Clear,
                                    contentDescription = "清除",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = { showSyntaxHelp = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                SkyNetIcons.HelpOutline,
                                contentDescription = "过滤语法",
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        IconButton(
                            onClick = { showAdvancedSheet = true },
                            modifier = Modifier.size(40.dp)
                        ) {
                            val advCount = filter.activeAdvancedCount
                            if (advCount > 0) {
                                BadgedBox(badge = { Badge { Text("$advCount") } }) {
                                    Icon(
                                        SkyNetIcons.FilterList,
                                        contentDescription = "高级筛选",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                Icon(
                                    SkyNetIcons.FilterList,
                                    contentDescription = "高级筛选"
                                )
                            }
                        }
                    }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                shape = RoundedCornerShape(12.dp)
            )

            if (!state.filterSyntaxWarning.isNullOrBlank()) {
                Text(
                    text = state.filterSyntaxWarning,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFD97706),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 1.dp)
                )
            }

            // Quick Filter Chips Row (LazyRow avoids composing/measuring offscreen Material3 chips on first frame)
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item(key = "order") {
                    FlowOrderChip(state.flowOrder, onOrderChange)
                }
                item(key = "marked") {
                    FilterChip(
                        selected = filter.onlyMarked,
                        onClick = { onUpdateFilterState(filter.copy(onlyMarked = !filter.onlyMarked)) },
                        leadingIcon = { Icon(Icons.Default.Star, null, Modifier.size(16.dp)) },
                        label = { Text("已标记") }
                    )
                }
                item(key = "hide_assets") {
                    FilterChip(
                        selected = filter.hideAssets,
                        onClick = onToggleHideAssets,
                        label = { Text("去静态 !~a") }
                    )
                }
                item(key = "cat_json") {
                    FilterChip(
                        selected = ContentCategory.JSON in filter.contentCategories,
                        onClick = { onToggleContentCategory(ContentCategory.JSON) },
                        label = { Text("JSON") }
                    )
                }
                item(key = "cat_html") {
                    FilterChip(
                        selected = ContentCategory.HTML_XML in filter.contentCategories,
                        onClick = { onToggleContentCategory(ContentCategory.HTML_XML) },
                        label = { Text("HTML") }
                    )
                }
                item(key = "cat_img") {
                    FilterChip(
                        selected = ContentCategory.IMAGE in filter.contentCategories,
                        onClick = { onToggleContentCategory(ContentCategory.IMAGE) },
                        label = { Text("图片") }
                    )
                }
                item(key = "cat_ws") {
                    FilterChip(
                        selected = ContentCategory.WS in filter.contentCategories,
                        onClick = { onToggleContentCategory(ContentCategory.WS) },
                        label = { Text("WS") }
                    )
                }
                items(
                    items = listOf("GET", "POST", "PUT", "DELETE"),
                    key = { "method_$it" }
                ) { m ->
                    FilterChip(
                        selected = m in filter.methods,
                        onClick = { onToggleMethodFilter(m) },
                        label = { Text(m) }
                    )
                }
                items(
                    items = listOf(
                        "2xx" to "2xx",
                        "3xx" to "3xx",
                        "4xx" to "4xx",
                        "5xx" to "5xx",
                        "err" to "ERR"
                    ),
                    key = { "status_${it.first}" }
                ) { (key, label) ->
                    FilterChip(
                        selected = key in filter.statusGroups,
                        onClick = { onToggleStatusFilter(key) },
                        label = { Text(label) }
                    )
                }
                item(key = "slow") {
                    FilterChip(
                        selected = filter.minDurationMs >= 500L,
                        onClick = onToggleSlowFilter,
                        label = { Text("慢≥500ms") }
                    )
                }
                item(key = "rw") {
                    FilterChip(
                        selected = filter.onlyRewritten,
                        onClick = onToggleOnlyRewritten,
                        label = { Text("RW/Mock") }
                    )
                }
            }

            // Active Filter Summary & Removable Chips (Focus / Exclude / App / Modes)
            if (filter.hasActiveFilters) {
                ActiveFilterSummaryBar(
                    matchedCount = state.flows.size,
                    totalCount = state.rawFlows.size,
                    filter = filter,
                    appInfoCache = appInfoCache,
                    onRemoveFocusHost = onRemoveFocusHost,
                    onRemoveExcludeHost = onRemoveExcludeHost,
                    onRemoveAppUid = onRemoveFilterAppUid,
                    onUpdateFilter = onUpdateFilterState,
                    onReset = onResetFilters
                )
            }

            if (state.isSearchingContent) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                )
            } else {
                HorizontalDivider()
            }

            if (state.flows.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                imageVector = SkyNetIcons.NetworkCheck,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = when {
                                    state.filterSyntaxWarning != null -> "请检查筛选条件或刷新列表"
                                    state.isSearchingContent -> "正在筛选…"
                                    filter.hasActiveFilters && state.rawFlows.isNotEmpty() ->
                                        "当前过滤条件下无匹配请求（共 ${state.rawFlows.size} 条）"
                                    state.isCapturing -> "正在监听网络流量..."
                                    else -> "暂无抓包记录"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (filter.hasActiveFilters && state.rawFlows.isNotEmpty()) {
                                OutlinedButton(onClick = onResetFilters) {
                                    Text("重置全部过滤条件")
                                }
                            } else {
                                Text(
                                    text = when {
                                        !state.isDaemonOnline -> "先启动本地 Root Daemon，然后点击右下角「开始抓包」。"
                                        state.captureMode == "whitelist" && state.selectedUids.isEmpty() ->
                                            "当前为白名单模式，请先在「应用」页勾选需要抓包的目标 App。"
                                        state.isCapturing -> "切换到目标应用发起网络请求，流量将实时显示在此处。"
                                        else -> "点击右下角「开始抓包」开始捕获 HTTP/HTTPS/H2/SSE/WebSocket 流量。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    items(state.flows, key = { it.id }) { flow ->
                        FlowListItem(
                            flow = flow,
                            appInfoCache = appInfoCache,
                            isFocusedHost = flow.host in filter.focusHosts,
                            onClick = { onFlowClick(flow.id) },
                            onLongClick = { longPressedFlow = flow }
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
            }
        }
    }

    action?.let { current ->
        FlowActionSheet(
            action = current,
            selection = remember {
                FlowSelection(state.rawFlows, state.flows, filter.hasActiveFilters)
            },
            onDismiss = { action = null },
            onConfirm = { rows, redact ->
                action = null
                when (current) {
                    FlowAction.Delete -> onClearFlows(rows)
                    FlowAction.Export -> onExportHar(rows, redact)
                }
            }
        )
    }

    if (showAdvancedSheet) {
        AdvancedFilterSheet(
            filterState = filter,
            rawFlows = state.rawFlows,
            savedPresets = state.savedFilterPresets,
            appInfoCache = appInfoCache,
            onUpdateFilter = onUpdateFilterState,
            onReset = onResetFilters,
            onApplyPreset = { preset ->
                onApplyPreset(preset)
                showAdvancedSheet = false
            },
            onSavePreset = onSavePreset,
            onDeletePreset = onDeletePreset,
            onDismiss = { showAdvancedSheet = false }
        )
    }

    if (showSyntaxHelp) {
        FilterSyntaxHelpDialog(
            onInsertExample = { snippet ->
                onAppendFilterQuery(snippet)
                focusAfterHelp = true
                showSyntaxHelp = false
            },
            onDismiss = { showSyntaxHelp = false }
        )
    }

    val targetFlow = longPressedFlow
    if (targetFlow != null) {
        val cacheVer by appInfoCache.cacheVersion.collectAsState()
        val targetApp = remember(targetFlow.uid, cacheVer) { appInfoCache.peekAppInfoForUid(targetFlow.uid) }
        val isFocused = targetFlow.host in filter.focusHosts
        FlowQuickFilterSheet(
            flow = targetFlow,
            onAnnotate = { marked, note ->
                onUpdateAnnotation(targetFlow, marked, note)
                longPressedFlow = null
            },
            appName = targetApp.appName,
            isFocused = isFocused,
            onDismiss = { longPressedFlow = null },
            onToggleFocusHost = {
                if (isFocused) onRemoveFocusHost(targetFlow.host)
                else onFocusHost(targetFlow.host)
                longPressedFlow = null
            },
            onExcludeHost = {
                onExcludeHost(targetFlow.host)
                longPressedFlow = null
            },
            onFocusApp = {
                onFocusAppUid(targetFlow.uid, targetApp.appName)
                longPressedFlow = null
            },
            onFilterPathPrefix = {
                val cleanPath = targetFlow.path.substringBefore('?')
                val prefix = cleanPath.substringBeforeLast('/').ifBlank { cleanPath }
                if (prefix.isNotBlank()) {
                    val literal = Regex.escape(prefix).replace("\\", "\\\\").replace("\"", "\\\"")
                    onAppendFilterQuery("path:\"^$literal\"")
                }
                longPressedFlow = null
            },
            onCopyUrl = {
                runCatching {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("URL", targetFlow.url))
                }
                onShowToast("已复制 URL")
                longPressedFlow = null
            }
        )
    }
}

@Composable
private fun ActiveFilterSummaryBar(
    matchedCount: Int,
    totalCount: Int,
    filter: CaptureFilterState,
    appInfoCache: AppInfoCache,
    onRemoveFocusHost: (String) -> Unit,
    onRemoveExcludeHost: (String) -> Unit,
    onRemoveAppUid: (Int) -> Unit,
    onUpdateFilter: (CaptureFilterState) -> Unit,
    onReset: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f))
            .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$matchedCount/$totalCount",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.width(6.dp))
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (filter.bodyQuery.isNotBlank()) {
                RemovableTinyChip("正文: ${filter.bodyQuery}") {
                    onUpdateFilter(filter.copy(bodyQuery = ""))
                }
            }
            if (filter.reqBodyQuery.isNotBlank()) {
                RemovableTinyChip("请求体: ${filter.reqBodyQuery}") {
                    onUpdateFilter(filter.copy(reqBodyQuery = ""))
                }
            }
            if (filter.resBodyQuery.isNotBlank()) {
                RemovableTinyChip("响应体: ${filter.resBodyQuery}") {
                    onUpdateFilter(filter.copy(resBodyQuery = ""))
                }
            }
            if (filter.headerQuery.isNotBlank()) {
                RemovableTinyChip("Header: ${filter.headerQuery}") {
                    onUpdateFilter(filter.copy(headerQuery = ""))
                }
            }
            if (filter.invertMatch) {
                RemovableTinyChip("反向过滤") { onUpdateFilter(filter.copy(invertMatch = false)) }
            }
            if (filter.useRegex) {
                RemovableTinyChip("正则") { onUpdateFilter(filter.copy(useRegex = false)) }
            }
            if (filter.protocolFilter != ProtocolFilter.ALL) {
                RemovableTinyChip(filter.protocolFilter.label) {
                    onUpdateFilter(filter.copy(protocolFilter = ProtocolFilter.ALL))
                }
            }
            if (filter.minDurationMs > 0L) {
                RemovableTinyChip("耗时≥${filter.minDurationMs}ms") {
                    onUpdateFilter(filter.copy(minDurationMs = 0L))
                }
            }
            if (filter.minResponseBytes > 0L) {
                RemovableTinyChip("响应≥${BodyFormatter.formatBytes(filter.minResponseBytes)}") {
                    onUpdateFilter(filter.copy(minResponseBytes = 0L))
                }
            }
            filter.focusHosts.forEach { host ->
                RemovableTinyChip("聚焦: $host") { onRemoveFocusHost(host) }
            }
            filter.excludeHosts.forEach { host ->
                RemovableTinyChip("排除: $host") { onRemoveExcludeHost(host) }
            }
            val cacheVer by appInfoCache.cacheVersion.collectAsState()
            filter.selectedAppUids.forEach { uid ->
                val appName = remember(uid, cacheVer) { appInfoCache.peekAppInfoForUid(uid).appName }
                RemovableTinyChip("App: $appName") { onRemoveAppUid(uid) }
            }
        }
        TextButton(
            onClick = onReset,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
        ) {
            Text("重置", fontSize = 12.sp)
        }
    }
}

@Composable
private fun RemovableTinyChip(label: String, onRemove: () -> Unit) {
    InputChip(
        selected = true,
        onClick = onRemove,
        label = { Text(label, maxLines = 1, fontSize = 11.sp) },
        trailingIcon = {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "移除",
                modifier = Modifier.size(14.dp)
            )
        }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FlowListItem(
    flow: FlowSummary,
    appInfoCache: AppInfoCache,
    isFocusedHost: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val cacheVer by appInfoCache.cacheVersion.collectAsState()
    val appInfo = remember(flow.uid, cacheVer) { appInfoCache.peekAppInfoForUid(flow.uid) }
    LaunchedEffect(flow.uid) {
        if (flow.uid > 2000 && (appInfo.packageName.startsWith("uid.") || appInfo.icon == null)) {
            appInfoCache.warmUpUids(listOf(flow.uid), loadIcons = true)
        }
    }
    val categoryTag = remember(flow.id, flow.contentType, flow.path, flow.protocol, flow.wsFrameCount) {
        when (FlowFilterEngine.classifyContentCategory(flow)) {
            ContentCategory.JSON -> "JSON"
            ContentCategory.HTML_XML -> "HTML"
            ContentCategory.JS_CSS -> "ASSET"
            ContentCategory.IMAGE -> "IMG"
            ContentCategory.MEDIA -> "MEDIA"
            ContentCategory.WS -> null
            ContentCategory.BINARY -> "BIN"
            ContentCategory.TEXT -> null
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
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
                    imageVector = SkyNetIcons.Android,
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
                horizontalArrangement = Arrangement.spacedBy(5.dp)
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
                if (FlowFilterEngine.isWebSocket(flow)) {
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
                } else if (flow.protocol.equals("SSE", ignoreCase = true)) {
                    Surface(
                        color = Color(0xFF059669).copy(alpha = 0.16f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = "SSE",
                            color = Color(0xFF059669),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                } else if (flow.protocol.contains("2.0")) {
                    Surface(
                        color = Color(0xFF2563EB).copy(alpha = 0.14f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = "H2",
                            color = Color(0xFF2563EB),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp)
                        )
                    }
                } else if (categoryTag != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = categoryTag,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp)
                        )
                    }
                }
                if (flow.marker.isNotEmpty()) {
                    Icon(
                        Icons.Default.Star, contentDescription = "已标记",
                        tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(16.dp)
                    )
                }
                if (isFocusedHost) {
                    Icon(
                        imageVector = SkyNetIcons.CenterFocusStrong,
                        contentDescription = "已聚焦",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp)
                    )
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

            if (flow.comment.isNotBlank()) {
                Text(
                    text = flow.comment,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
            // Bottom Metadata Row: App Name + Duration + Size + Timestamp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val appLabel = if (appInfo.appName.isNotBlank() && !appInfo.appName.startsWith("UID ")) {
                    appInfo.appName
                } else {
                    "UID ${flow.uid}"
                }
                Text(
                    text = appLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${flow.durationMs}ms",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (flow.durationMs >= 1000L) Color(0xFFD97706)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (flow.durationMs >= 1000L) FontWeight.SemiBold else FontWeight.Normal
                    )
                    Text(
                        text = "· ${BodyFormatter.formatBytes(flow.resSize)} · ${BodyFormatter.formatTimestamp(flow.timestampMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AdvancedFilterSheet(
    filterState: CaptureFilterState,
    rawFlows: List<FlowSummary>,
    savedPresets: List<FilterPreset>,
    appInfoCache: AppInfoCache,
    onUpdateFilter: (CaptureFilterState) -> Unit,
    onReset: () -> Unit,
    onApplyPreset: (FilterPreset) -> Unit,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hostInput by remember { mutableStateOf("") }
    var showSavePresetDialog by remember { mutableStateOf(false) }

    val topHosts = remember(rawFlows) {
        rawFlows
            .asSequence()
            .map { it.host.trim() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(12)
            .map { it.key to it.value }
    }

    val cacheVer by appInfoCache.cacheVersion.collectAsState()
    val capturedApps = remember(rawFlows, cacheVer) {
        rawFlows
            .groupingBy { it.uid }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { (uid, count) ->
                val info = appInfoCache.peekAppInfoForUid(uid)
                Triple(uid, info.appName, count)
            }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "高级过滤",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row {
                    TextButton(onClick = onReset) { Text("重置") }
                    TextButton(onClick = onDismiss) { Text("完成") }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 540.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 0. Body & Header Content Search (server-side in daemon)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("正文与标头")
                    OutlinedTextField(
                        value = filterState.bodyQuery,
                        onValueChange = { onUpdateFilter(filterState.copy(bodyQuery = it)) },
                        label = { Text("全部正文（含 WS）", fontSize = 12.sp) },
                        placeholder = { Text("如订单编号或商品名", fontSize = 12.sp) },
                        singleLine = true,
                        trailingIcon = {
                            if (filterState.bodyQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { onUpdateFilter(filterState.copy(bodyQuery = "")) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Clear, contentDescription = "清除", modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = filterState.reqBodyQuery,
                            onValueChange = { onUpdateFilter(filterState.copy(reqBodyQuery = it)) },
                            label = { Text("仅请求体 (~bq)", fontSize = 12.sp) },
                            singleLine = true,
                            trailingIcon = {
                                if (filterState.reqBodyQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { onUpdateFilter(filterState.copy(reqBodyQuery = "")) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Clear, contentDescription = "清除", modifier = Modifier.size(15.dp))
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                        OutlinedTextField(
                            value = filterState.resBodyQuery,
                            onValueChange = { onUpdateFilter(filterState.copy(resBodyQuery = it)) },
                            label = { Text("仅响应体 (~bs)", fontSize = 12.sp) },
                            singleLine = true,
                            trailingIcon = {
                                if (filterState.resBodyQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { onUpdateFilter(filterState.copy(resBodyQuery = "")) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Clear, contentDescription = "清除", modifier = Modifier.size(15.dp))
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                    OutlinedTextField(
                        value = filterState.headerQuery,
                        onValueChange = { onUpdateFilter(filterState.copy(headerQuery = it)) },
                        label = { Text("请求头或响应头", fontSize = 12.sp) },
                        placeholder = { Text("如 Authorization、Cookie、X-Trace-Id", fontSize = 12.sp) },
                        singleLine = true,
                        trailingIcon = {
                            if (filterState.headerQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { onUpdateFilter(filterState.copy(headerQuery = "")) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Clear, contentDescription = "清除", modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }

                // 1. Presets
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionTitle("快捷过滤预设 (Presets)")
                        TextButton(
                            onClick = { showSavePresetDialog = true },
                            enabled = filterState.hasActiveFilters,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Icon(
                                SkyNetIcons.BookmarkAdd,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("保存当前", fontSize = 12.sp)
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlowFilterEngine.BUILT_IN_PRESETS.forEach { preset ->
                            OutlinedButton(
                                onClick = { onApplyPreset(preset) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(preset.name, fontSize = 12.sp)
                            }
                        }
                        savedPresets.forEach { preset ->
                            InputChip(
                                selected = false,
                                onClick = { onApplyPreset(preset) },
                                label = { Text(preset.name, fontSize = 12.sp) },
                                trailingIcon = {
                                    IconButton(
                                        onClick = { onDeletePreset(preset.id) },
                                        modifier = Modifier.size(18.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "删除预设",
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                // 2. Focus & Exclude Hosts (Charles style)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("域名聚焦 / 排除 (Focus / Exclude)")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = hostInput,
                            onValueChange = { hostInput = it },
                            placeholder = { Text("输入域名或通配符，如 *.api.com", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                        OutlinedButton(
                            onClick = {
                                val h = hostInput.trim()
                                if (h.isNotEmpty()) {
                                    onUpdateFilter(
                                        filterState.copy(
                                            focusHosts = filterState.focusHosts + h,
                                            excludeHosts = filterState.excludeHosts - h
                                        )
                                    )
                                    hostInput = ""
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("聚焦", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                val h = hostInput.trim()
                                if (h.isNotEmpty()) {
                                    onUpdateFilter(
                                        filterState.copy(
                                            excludeHosts = filterState.excludeHosts + h,
                                            focusHosts = filterState.focusHosts - h
                                        )
                                    )
                                    hostInput = ""
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("排除", fontSize = 12.sp)
                        }
                    }

                    if (filterState.focusHosts.isNotEmpty() || filterState.excludeHosts.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            filterState.focusHosts.forEach { host ->
                                RemovableTinyChip("聚焦: $host") {
                                    onUpdateFilter(filterState.copy(focusHosts = filterState.focusHosts - host))
                                }
                            }
                            filterState.excludeHosts.forEach { host ->
                                RemovableTinyChip("排除: $host") {
                                    onUpdateFilter(filterState.copy(excludeHosts = filterState.excludeHosts - host))
                                }
                            }
                        }
                    }

                    if (topHosts.isNotEmpty()) {
                        Text(
                            text = "当前捕获热门域名（快捷聚焦 / 隐藏）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            topHosts.forEach { (host, count) ->
                                val focused = host in filterState.focusHosts
                                val excluded = host in filterState.excludeHosts
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "$host ($count)",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        modifier = Modifier.size(30.dp),
                                        onClick = {
                                            onUpdateFilter(
                                                if (focused) {
                                                    filterState.copy(focusHosts = filterState.focusHosts - host)
                                                } else {
                                                    filterState.copy(
                                                        focusHosts = filterState.focusHosts + host,
                                                        excludeHosts = filterState.excludeHosts - host
                                                    )
                                                }
                                            )
                                        }
                                    ) {
                                        Icon(
                                            imageVector = SkyNetIcons.CenterFocusStrong,
                                            contentDescription = "聚焦域名",
                                            modifier = Modifier.size(17.dp),
                                            tint = if (focused) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        modifier = Modifier.size(30.dp),
                                        onClick = {
                                            onUpdateFilter(
                                                if (excluded) {
                                                    filterState.copy(excludeHosts = filterState.excludeHosts - host)
                                                } else {
                                                    filterState.copy(
                                                        excludeHosts = filterState.excludeHosts + host,
                                                        focusHosts = filterState.focusHosts - host
                                                    )
                                                }
                                            )
                                        }
                                    ) {
                                        Icon(
                                            imageVector = SkyNetIcons.VisibilityOff,
                                            contentDescription = "隐藏域名",
                                            modifier = Modifier.size(17.dp),
                                            tint = if (excluded) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Captured Apps Filter
                if (capturedApps.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionTitle("按应用筛选（当前列表）")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            capturedApps.forEach { (uid, name, count) ->
                                val selected = uid in filterState.selectedAppUids
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        val next = filterState.selectedAppUids.toMutableSet()
                                        if (!next.add(uid)) next.remove(uid)
                                        onUpdateFilter(filterState.copy(selectedAppUids = next))
                                    },
                                    label = { Text("$name ($count)", fontSize = 12.sp) }
                                )
                            }
                        }
                    }
                }

                // 4. Methods
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle("HTTP 方法（多选，不选即全部）")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS").forEach { m ->
                            val selected = m in filterState.methods
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = filterState.methods.toMutableSet()
                                    if (!next.add(m)) next.remove(m)
                                    onUpdateFilter(filterState.copy(methods = next))
                                },
                                label = { Text(m) }
                            )
                        }
                    }
                }

                // 5. Status Codes
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle("状态码分组（多选）")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("2xx" to "2xx 成功", "3xx" to "3xx 重定向", "4xx" to "4xx 客户端错", "5xx" to "5xx 服务端错", "err" to "ERR 网络错")
                            .forEach { (key, label) ->
                                val selected = key in filterState.statusGroups
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        val next = filterState.statusGroups.toMutableSet()
                                        if (!next.add(key)) next.remove(key)
                                        onUpdateFilter(filterState.copy(statusGroups = next))
                                    },
                                    label = { Text(label) }
                                )
                            }
                    }
                }

                // 6. Content Types
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle("内容类型 (Content-Type)")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ContentCategory.entries.forEach { cat ->
                            val selected = cat in filterState.contentCategories
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = filterState.contentCategories.toMutableSet()
                                    if (!next.add(cat)) next.remove(cat)
                                    onUpdateFilter(filterState.copy(contentCategories = next))
                                },
                                label = { Text(cat.label) }
                            )
                        }
                    }
                }

                // 7. Protocol
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle("协议类型")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ProtocolFilter.entries.forEach { proto ->
                            FilterChip(
                                selected = filterState.protocolFilter == proto,
                                onClick = { onUpdateFilter(filterState.copy(protocolFilter = proto)) },
                                label = { Text(proto.label) }
                            )
                        }
                    }
                }

                // 8. Duration & Size Thresholds
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle("最小耗时阈值（排查慢请求）")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(0L to "不限", 200L to ">200ms", 500L to ">500ms", 1000L to ">1s", 3000L to ">3s")
                            .forEach { (ms, label) ->
                                FilterChip(
                                    selected = filterState.minDurationMs == ms,
                                    onClick = { onUpdateFilter(filterState.copy(minDurationMs = ms)) },
                                    label = { Text(label) }
                                )
                            }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle("最小响应体大小")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            0L to "不限",
                            10L * 1024L to ">10KB",
                            100L * 1024L to ">100KB",
                            500L * 1024L to ">500KB"
                        ).forEach { (bytes, label) ->
                            FilterChip(
                                selected = filterState.minResponseBytes == bytes,
                                onClick = { onUpdateFilter(filterState.copy(minResponseBytes = bytes)) },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                // 9. Switches
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SectionTitle("过滤选项开关")
                    FilterSwitchRow(
                        title = "隐藏静态资源 (!~a)",
                        subtitle = "按响应类型隐藏图片、JS、CSS 和字体",
                        checked = filterState.hideAssets,
                        onCheckedChange = { onUpdateFilter(filterState.copy(hideAssets = it)) }
                    )
                    FilterSwitchRow(
                        title = "仅显示命中 Rewrite / Mock 的请求",
                        subtitle = "快速核对本地重写与 Mock 规则是否生效",
                        checked = filterState.onlyRewritten,
                        onCheckedChange = { onUpdateFilter(filterState.copy(onlyRewritten = it)) }
                    )
                    FilterSwitchRow(
                        title = "高级搜索使用正则",
                        subtitle = "适用于正文和标头输入框，也可将搜索框整体作为 URL 正则",
                        checked = filterState.useRegex,
                        onCheckedChange = { onUpdateFilter(filterState.copy(useRegex = it)) }
                    )
                    FilterSwitchRow(
                        title = "反向过滤 (Invert Match)",
                        subtitle = "仅显示不满足以上条件的请求（排查排除项）",
                        checked = filterState.invertMatch,
                        onCheckedChange = { onUpdateFilter(filterState.copy(invertMatch = it)) }
                    )
                }
            }
        }
    }

    if (showSavePresetDialog) {
        var presetName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text("保存为过滤预设") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("预设名称") },
                    placeholder = { Text("例如：支付接口调试") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSavePreset(presetName)
                        showSavePresetDialog = false
                    },
                    enabled = presetName.isNotBlank()
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun FilterSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun FilterSyntaxHelpDialog(
    onInsertExample: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("过滤语法速查（点击示例填入）") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "直接输入正则匹配 URL。含空格的参数请加引号。正文和标头不支持环视或反向引用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowFilterEngine.SYNTAX_HELP_ITEMS.forEach { item ->
                    Surface(
                        onClick = { onInsertExample(item.example) },
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = item.syntax,
                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "点此填入",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            Text(
                                text = item.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FlowQuickFilterSheet(
    flow: FlowSummary,
    onAnnotate: (Boolean, String) -> Unit,
    appName: String,
    isFocused: Boolean,
    onDismiss: () -> Unit,
    onToggleFocusHost: () -> Unit,
    onExcludeHost: () -> Unit,
    onFocusApp: () -> Unit,
    onFilterPathPrefix: () -> Unit,
    onCopyUrl: () -> Unit
) {
    val marked = flow.marker.isNotEmpty()
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        var note by remember { mutableStateOf(flow.comment) }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("本次会话备注") },
            text = {
                OutlinedTextField(
                    value = note,
                    onValueChange = { if (it.length <= 500) note = it },
                    label = { Text("备注") },
                    supportingText = { Text("仅在本次会话显示 · ${note.length}/500") },
                    minLines = 2,
                    maxLines = 5,
                    trailingIcon = {
                        if (note.isNotEmpty()) IconButton(onClick = { note = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "清除备注")
                        }
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { onAnnotate(marked, note) }) {
                    Text(if (note.isBlank() && flow.comment.isNotEmpty()) "删除备注" else "保存")
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
        )
        return
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "${flow.method} ${flow.host}${flow.path}",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onAnnotate(!marked, flow.comment) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Star, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (marked) "取消标记" else "标记")
                }
                OutlinedButton(
                    onClick = { editing = true },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Edit, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (flow.comment.isEmpty()) "添加备注" else "编辑备注")
                }
            }
            HorizontalDivider()
            if (flow.host.isNotBlank()) {
                OutlinedButton(
                    onClick = onToggleFocusHost,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(SkyNetIcons.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isFocused) "取消聚焦域名: ${flow.host}" else "聚焦域名: ${flow.host}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onExcludeHost,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(SkyNetIcons.VisibilityOff, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "排除域名: ${flow.host}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            OutlinedButton(
                onClick = onFocusApp,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(SkyNetIcons.Android, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("仅看此应用: $appName", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onFilterPathPrefix,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(SkyNetIcons.FilterList, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("按路径前缀过滤", maxLines = 1)
            }
            OutlinedButton(
                onClick = onCopyUrl,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(SkyNetIcons.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("复制完整 URL")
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
