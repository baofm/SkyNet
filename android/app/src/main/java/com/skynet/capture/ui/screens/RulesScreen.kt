package com.skynet.capture.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import com.skynet.capture.ui.theme.SkyNetIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skynet.capture.data.model.BreakpointRule
import com.skynet.capture.data.model.CreateBreakpointRuleRequest
import com.skynet.capture.data.model.CreateRewriteRuleRequest
import com.skynet.capture.data.model.PendingBreakpoint
import com.skynet.capture.data.model.RewriteRule
import com.skynet.capture.ui.SkyNetUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
    state: SkyNetUiState,
    onRefresh: () -> Unit,
    onCreateRewriteRule: (CreateRewriteRuleRequest) -> Unit,
    onToggleRewriteRule: (Long) -> Unit,
    onDeleteRewriteRule: (Long) -> Unit,
    onCreateBreakpointRule: (CreateBreakpointRuleRequest) -> Unit,
    onToggleBreakpointRule: (Long) -> Unit,
    onDeleteBreakpointRule: (Long) -> Unit,
    onOpenPendingBreakpoint: () -> Unit
) {
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var showCreateRewriteDialog by remember { mutableStateOf(false) }
    var showCreateBreakpointDialog by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("规则与断点", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "重写 ${state.rewriteRules.size} 条 · 断点 ${state.breakpointRules.size} 条",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新规则")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    if (selectedSubTab == 0) {
                        showCreateRewriteDialog = true
                    } else {
                        showCreateBreakpointDialog = true
                    }
                }
            ) {
                Icon(Icons.Default.Add, contentDescription = "新增规则")
            }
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

            TabRow(selectedTabIndex = selectedSubTab) {
                Tab(
                    selected = selectedSubTab == 0,
                    onClick = { selectedSubTab = 0 },
                    text = { Text("重写 / Mock (${state.rewriteRules.size})") }
                )
                Tab(
                    selected = selectedSubTab == 1,
                    onClick = { selectedSubTab = 1 },
                    text = { Text("断点 (${state.breakpointRules.size})") }
                )
            }

            when (selectedSubTab) {
                0 -> RewriteRulesList(
                    rules = state.rewriteRules,
                    isDaemonOnline = state.isDaemonOnline,
                    onToggle = onToggleRewriteRule,
                    onDelete = onDeleteRewriteRule
                )
                1 -> BreakpointRulesList(
                    rules = state.breakpointRules,
                    isDaemonOnline = state.isDaemonOnline,
                    onToggle = onToggleBreakpointRule,
                    onDelete = onDeleteBreakpointRule
                )
            }
        }
    }

    if (showCreateRewriteDialog) {
        CreateRewriteRuleDialog(
            onDismiss = { showCreateRewriteDialog = false },
            onConfirm = { req ->
                showCreateRewriteDialog = false
                onCreateRewriteRule(req)
            }
        )
    }

    if (showCreateBreakpointDialog) {
        CreateBreakpointRuleDialog(
            onDismiss = { showCreateBreakpointDialog = false },
            onConfirm = { req ->
                showCreateBreakpointDialog = false
                onCreateBreakpointRule(req)
            }
        )
    }
}

@Composable
fun PendingBreakpointBanner(
    pendingCount: Int,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        color = Color(0xFFD97706)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = SkyNetIcons.PauseCircle,
                contentDescription = null,
                tint = Color.White
            )
            Text(
                text = "⏸ 命中断点 ($pendingCount 个等待处理) — 点击编辑并放行",
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun BreakpointEditorDialog(
    pending: PendingBreakpoint,
    onDismiss: () -> Unit,
    onResolve: (action: String, status: Int, headersText: String, bodyText: String) -> Unit
) {
    val isResponsePhase = pending.phase.equals("response", ignoreCase = true)
    var statusText by remember(pending.id) {
        mutableStateOf(if (pending.status > 0) pending.status.toString() else "200")
    }
    var headersText by remember(pending.id) {
        mutableStateOf(
            pending.headers.joinToString("\n") { pair ->
                "${pair.getOrNull(0).orEmpty()}: ${pair.getOrNull(1).orEmpty()}"
            }
        )
    }
    var bodyText by remember(pending.id) { mutableStateOf(pending.bodyText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val phaseColor = if (isResponsePhase) Color(0xFF059669) else Color(0xFFD97706)
                Surface(
                    color = phaseColor.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = pending.phase.uppercase(),
                        color = phaseColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text("断点编辑 #${pending.id}", style = MaterialTheme.typography.titleMedium)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MethodPill(method = pending.method)
                    Text(
                        text = pending.url,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (isResponsePhase) {
                    OutlinedTextField(
                        value = statusText,
                        onValueChange = { statusText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("HTTP Status") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    label = { Text("Headers (Key: Value 每行一条)") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = bodyText,
                    onValueChange = { bodyText = it },
                    label = { Text(if (isResponsePhase) "Response Body" else "Request Body") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "提示：60 秒内未操作将由守护进程自动放行，避免目标应用卡死。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val statusInt = statusText.toIntOrNull() ?: if (isResponsePhase) 200 else 0
                    onResolve("continue", statusInt, headersText, bodyText)
                }
            ) {
                Text("放行 (Continue)")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onDismiss) {
                    Text("稍后")
                }
                OutlinedButton(
                    onClick = {
                        val statusInt = statusText.toIntOrNull() ?: 0
                        onResolve("abort", statusInt, headersText, bodyText)
                    },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("中止请求")
                }
            }
        }
    )
}

@Composable
private fun RewriteRulesList(
    rules: List<RewriteRule>,
    isDaemonOnline: Boolean,
    onToggle: (Long) -> Unit,
    onDelete: (Long) -> Unit
) {
    if (rules.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "暂无重写 / Map Local 规则",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isDaemonOnline) "点击右下角 + 添加本地 Mock 或 Header 重写规则"
                    else "请先启动 Daemon 后管理规则",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(rules, key = { it.id }) { rule ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val (badgeLabel, badgeColor) = when (rule.actionType) {
                                "map_local" -> "MOCK" to Color(0xFF7C3AED)
                                "map_remote" -> "REMOTE" to Color(0xFF0D9488)
                                else -> "REWRITE" to Color(0xFF0284C7)
                            }
                            Surface(
                                color = badgeColor.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = badgeLabel,
                                    color = badgeColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            if (rule.method.isNotBlank()) {
                                MethodPill(method = rule.method)
                            }
                            Text(
                                text = rule.name.ifBlank { "未命名规则 #${rule.id}" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = rule.urlPattern,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val delaySuffix = if (rule.delayMs > 0) " · 延迟 ${rule.delayMs}ms" else ""
                        val bodySuffix = if (rule.resBodyReplaceFrom.isNotBlank()) " · 替换响应体" else ""
                        val detailLine = when (rule.actionType) {
                            "map_local" ->
                                "HTTP ${rule.mockStatus} · ${rule.mockContentType.ifBlank { "text/plain" }} · ${rule.mockBody.length} chars$delaySuffix"
                            "map_remote" ->
                                "→ ${rule.mapRemoteUrl.ifBlank { "(未设置目标)" }}$delaySuffix$bodySuffix"
                            else ->
                                "+${rule.addReqHeaders.size}/-${rule.removeReqHeaders.size} 请求头 · +${rule.addResHeaders.size}/-${rule.removeResHeaders.size} 响应头$bodySuffix$delaySuffix"
                        }
                        Text(
                            text = detailLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Switch(
                        checked = rule.enabled,
                        onCheckedChange = { onToggle(rule.id) }
                    )
                    IconButton(onClick = { onDelete(rule.id) }) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "删除规则",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BreakpointRulesList(
    rules: List<BreakpointRule>,
    isDaemonOnline: Boolean,
    onToggle: (Long) -> Unit,
    onDelete: (Long) -> Unit
) {
    if (rules.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "暂无断点规则",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isDaemonOnline) "点击右下角 + 添加请求前 / 响应后断点"
                    else "请先启动 Daemon 后管理断点",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(rules, key = { it.id }) { rule ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val (phaseLabel, phaseColor) = when (rule.phase.lowercase()) {
                                "request" -> "请求前" to Color(0xFFD97706)
                                "response" -> "响应后" to Color(0xFF059669)
                                else -> "双向" to Color(0xFFDC2626)
                            }
                            Surface(
                                color = phaseColor.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = phaseLabel,
                                    color = phaseColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            if (rule.method.isNotBlank()) {
                                MethodPill(method = rule.method)
                            }
                            Text(
                                text = rule.name.ifBlank { "未命名断点 #${rule.id}" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = rule.urlPattern,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = rule.enabled,
                        onCheckedChange = { onToggle(rule.id) }
                    )
                    IconButton(onClick = { onDelete(rule.id) }) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "删除断点",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateRewriteRuleDialog(
    onDismiss: () -> Unit,
    onConfirm: (CreateRewriteRuleRequest) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var urlPattern by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("") }
    var actionType by remember { mutableStateOf("map_local") }
    var mockStatus by remember { mutableStateOf("200") }
    var mockContentType by remember { mutableStateOf("application/json") }
    var mockBody by remember { mutableStateOf("{\"mock\":true}") }
    var addReqHeadersText by remember { mutableStateOf("") }
    var addResHeadersText by remember { mutableStateOf("") }
    var removeReqHeadersText by remember { mutableStateOf("") }
    var removeResHeadersText by remember { mutableStateOf("") }
    var mapRemoteUrl by remember { mutableStateOf("") }
    var resBodyReplaceFrom by remember { mutableStateOf("") }
    var resBodyReplaceTo by remember { mutableStateOf("") }
    var delayMsText by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }

    val actionDescription = when (actionType) {
        "map_local" -> "不请求真实服务器，直接返回下方自定义的本地 Mock 响应（适合前端/客户端离线调试）。"
        "map_remote" -> "将命中请求透明转发到目标测试/预发环境地址，自动保留原路径与参数。"
        else -> "正常请求服务器，同时按规则修改请求/响应头或替换响应体中的指定内容。"
    }
    val canSave = urlPattern.isNotBlank() && (actionType != "map_remote" || mapRemoteUrl.isNotBlank())

    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.72f).dp

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .clickable(enabled = false, onClick = {}),
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                ) {
            // Header bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "新建重写 / Mock 规则",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "保存后立即生效，无需重启抓包",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "关闭")
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Scrollable form body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. Action Type Section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "1. 选择规则类型",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "map_local" to "本地 Mock",
                            "map_remote" to "远程映射",
                            "rewrite_headers" to "内容重写"
                        ).forEach { (type, label) ->
                            FilterChip(
                                selected = actionType == type,
                                onClick = { actionType = type },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = actionDescription,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                // 2. Match Conditions Card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "2. 匹配条件",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        OutlinedTextField(
                            value = urlPattern,
                            onValueChange = { urlPattern = it },
                            label = { Text("URL 匹配模式（必填）") },
                            placeholder = { Text("子串或通配符 *，如 api.example.com/v1/config") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("规则名称（选填）") },
                            placeholder = { Text("留空将自动使用 URL 模式") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "方法:",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            listOf("" to "任意", "GET" to "GET", "POST" to "POST", "PUT" to "PUT", "DELETE" to "DELETE")
                                .forEach { (value, label) ->
                                    FilterChip(
                                        selected = method == value,
                                        onClick = { method = value },
                                        label = { Text(label) }
                                    )
                                }
                        }
                    }
                }

                // 3. Action-specific Configuration Card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = when (actionType) {
                                "map_local" -> "3. Mock 响应内容"
                                "map_remote" -> "3. 目标环境地址"
                                else -> "3. 重写内容"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )

                        when (actionType) {
                            "map_local" -> {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedTextField(
                                        value = mockStatus,
                                        onValueChange = { mockStatus = it.filter { ch -> ch.isDigit() } },
                                        label = { Text("状态码") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.width(104.dp)
                                    )
                                    OutlinedTextField(
                                        value = mockContentType,
                                        onValueChange = { mockContentType = it },
                                        label = { Text("Content-Type") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                OutlinedTextField(
                                    value = mockBody,
                                    onValueChange = { mockBody = it },
                                    label = { Text("Mock 响应体 (Body)") },
                                    minLines = 3,
                                    maxLines = 5,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            "map_remote" -> {
                                OutlinedTextField(
                                    value = mapRemoteUrl,
                                    onValueChange = { mapRemoteUrl = it },
                                    label = { Text("目标地址 URL（必填）") },
                                    placeholder = { Text("https://staging.example.com:8443") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            else -> {
                                OutlinedTextField(
                                    value = addReqHeadersText,
                                    onValueChange = { addReqHeadersText = it },
                                    label = { Text("添加/覆盖请求头 (Key: Value 每行一条)") },
                                    placeholder = { Text("X-Debug: 1") },
                                    minLines = 2,
                                    maxLines = 4,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = addResHeadersText,
                                    onValueChange = { addResHeadersText = it },
                                    label = { Text("添加/覆盖响应头 (Key: Value 每行一条)") },
                                    placeholder = { Text("Access-Control-Allow-Origin: *") },
                                    minLines = 2,
                                    maxLines = 4,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = resBodyReplaceFrom,
                                        onValueChange = { resBodyReplaceFrom = it },
                                        label = { Text("响应体查找") },
                                        placeholder = { Text("\"vip\":false") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = resBodyReplaceTo,
                                        onValueChange = { resBodyReplaceTo = it },
                                        label = { Text("替换为") },
                                        placeholder = { Text("\"vip\":true") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Collapsible Advanced Options (keeps main form clean & spacious)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAdvanced = !showAdvanced },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "高级选项（延迟注入 / 删除 Header / 附加头）",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (showAdvanced) "收起" else "展开",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        if (showAdvanced) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = delayMsText,
                                    onValueChange = { delayMsText = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("延迟注入 / 弱网模拟 (ms)") },
                                    placeholder = { Text("0") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf("0", "500", "2000", "5000").forEach { preset ->
                                        FilterChip(
                                            selected = delayMsText == preset,
                                            onClick = { delayMsText = if (preset == "0") "" else preset },
                                            label = { Text(if (preset == "0") "无延迟" else "${preset}ms") }
                                        )
                                    }
                                }
                                if (actionType != "rewrite_headers") {
                                    OutlinedTextField(
                                        value = addResHeadersText,
                                        onValueChange = { addResHeadersText = it },
                                        label = { Text("附加响应头 (Key: Value 每行一条)") },
                                        placeholder = { Text("X-SkyNet-Mock: true") },
                                        minLines = 2,
                                        maxLines = 4,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (actionType != "map_local") {
                                    if (actionType == "map_remote") {
                                        OutlinedTextField(
                                            value = addReqHeadersText,
                                            onValueChange = { addReqHeadersText = it },
                                            label = { Text("附加请求头 (Key: Value 每行一条)") },
                                            minLines = 2,
                                            maxLines = 4,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    OutlinedTextField(
                                        value = removeReqHeadersText,
                                        onValueChange = { removeReqHeadersText = it },
                                        label = { Text("删除请求头 (逗号分隔)") },
                                        placeholder = { Text("If-None-Match, If-Modified-Since") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = removeResHeadersText,
                                        onValueChange = { removeResHeadersText = it },
                                        label = { Text("删除响应头 (逗号分隔)") },
                                        placeholder = { Text("Content-Security-Policy") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Action Bar
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("取消")
                }
                Button(
                    onClick = {
                        val reqHeaders = parseHeaderLines(addReqHeadersText)
                        val resHeaders = parseHeaderLines(addResHeadersText)
                        val rmReq = removeReqHeadersText.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                        val rmRes = removeResHeadersText.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                        onConfirm(
                            CreateRewriteRuleRequest(
                                name = name.trim().ifBlank { urlPattern.trim() },
                                enabled = true,
                                urlPattern = urlPattern.trim(),
                                method = method,
                                actionType = actionType,
                                addReqHeaders = if (actionType != "map_local") reqHeaders else emptyList(),
                                addResHeaders = resHeaders,
                                removeReqHeaders = if (actionType != "map_local") rmReq else emptyList(),
                                removeResHeaders = rmRes,
                                mockStatus = mockStatus.toIntOrNull() ?: 200,
                                mockContentType = mockContentType.trim().ifBlank { "application/json" },
                                mockBody = mockBody,
                                mapRemoteUrl = if (actionType == "map_remote") mapRemoteUrl.trim() else "",
                                resBodyReplaceFrom = if (actionType != "map_local") resBodyReplaceFrom else "",
                                resBodyReplaceTo = if (actionType != "map_local") resBodyReplaceTo else "",
                                delayMs = delayMsText.toLongOrNull() ?: 0L
                            )
                        )
                    },
                    enabled = canSave,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1.6f)
                ) {
                    Text("保存规则")
                }
            }
                }
            }
        }
    }
}

@Composable
private fun CreateBreakpointRuleDialog(
    onDismiss: () -> Unit,
    onConfirm: (CreateBreakpointRuleRequest) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var urlPattern by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("") }
    var phase by remember { mutableStateOf("request") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建断点规则") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("断点名称") },
                    placeholder = { Text("例如: 拦截登录请求") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = urlPattern,
                    onValueChange = { urlPattern = it },
                    label = { Text("URL 匹配子串 / 模式") },
                    placeholder = { Text("/api/login") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("HTTP 方法", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("" to "任意", "GET" to "GET", "POST" to "POST", "PUT" to "PUT", "DELETE" to "DELETE")
                        .forEach { (value, label) ->
                            FilterChip(
                                selected = method == value,
                                onClick = { method = value },
                                label = { Text(label) }
                            )
                        }
                }

                Text("拦截时机 (Phase)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "request" to "请求前",
                        "response" to "响应后",
                        "both" to "双向"
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = phase == value,
                            onClick = { phase = value },
                            label = { Text(label) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        CreateBreakpointRuleRequest(
                            name = name.trim().ifBlank { urlPattern.trim() },
                            enabled = true,
                            urlPattern = urlPattern.trim(),
                            method = method,
                            phase = phase
                        )
                    )
                },
                enabled = urlPattern.isNotBlank()
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

private fun parseHeaderLines(raw: String): List<List<String>> {
    return raw.lines()
        .map { it.trim() }
        .filter { it.contains(":") }
        .map { line ->
            val idx = line.indexOf(":")
            listOf(line.substring(0, idx).trim(), line.substring(idx + 1).trim())
        }
}
