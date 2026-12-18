package com.skynet.capture.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import com.skynet.capture.ui.theme.SkyNetIcons
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.skynet.capture.service.FloatingWindowService
import com.skynet.capture.ui.screens.AppFilterScreen
import com.skynet.capture.ui.screens.BreakpointEditorDialog
import com.skynet.capture.ui.screens.CaptureScreen
import com.skynet.capture.ui.screens.CreateRewriteRuleScreen
import com.skynet.capture.ui.screens.FlowDetailScreen
import com.skynet.capture.ui.screens.RulesScreen
import com.skynet.capture.ui.screens.ToolsScreen

@Composable
fun SkyNetAppScaffold(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var currentTab by remember { mutableIntStateOf(0) }
    var showBreakpointDialog by remember { mutableStateOf(false) }
    var showCreateRewritePage by remember { mutableStateOf(false) }

    val handleToggleFloatingWindow: () -> Unit = {
        if (!Settings.canDrawOverlays(context)) {
            viewModel.showMessage("请先授予「显示在其他应用的上层」悬浮窗权限，授权后再点击开启")
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                viewModel.showMessage("无法打开悬浮窗权限设置页，请在系统设置中手动授权")
            }
        } else {
            val started = FloatingWindowService.toggle(context)
            viewModel.showMessage(if (started) "已开启抓包悬浮窗" else "已关闭抓包悬浮窗")
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(currentTab, state.isDaemonOnline) {
        when (currentTab) {
            1 -> if (state.isDaemonOnline) viewModel.refreshRules()
            2 -> viewModel.ensureInstalledAppsLoaded()
            3 -> if (state.isDaemonOnline && state.caInfo == null) viewModel.refreshCaInfo()
        }
    }

    if (showCreateRewritePage) {
        BackHandler { showCreateRewritePage = false }
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets(0, 0, 0, 0)
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                CreateRewriteRuleScreen(
                    onBack = { showCreateRewritePage = false },
                    onSave = { req ->
                        showCreateRewritePage = false
                        viewModel.createRewriteRule(req)
                    }
                )
            }
        }
        return
    }

    val detail = state.selectedFlowDetail
    if (detail != null) {
        BackHandler { viewModel.closeFlowDetail() }
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets(0, 0, 0, 0)
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                FlowDetailScreen(
                    flow = detail,
                    appInfoCache = viewModel.appInfoCache,
                    isReplaying = state.isReplaying,
                    lastReplayResponse = state.lastReplayResponse,
                    onBack = { viewModel.closeFlowDetail() },
                    onReplay = { method, url, headers, body ->
                        viewModel.replayFlow(method, url, headers, body)
                    },
                    onCopiedToast = { msg ->
                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == 0,
                    onClick = { currentTab = 0 },
                    icon = { Icon(SkyNetIcons.NetworkCheck, contentDescription = null) },
                    label = { Text("抓包") }
                )
                NavigationBarItem(
                    selected = currentTab == 1,
                    onClick = { currentTab = 1 },
                    icon = {
                        if (state.pendingBreakpoints.isNotEmpty()) {
                            BadgedBox(
                                badge = {
                                    Badge { Text("${state.pendingBreakpoints.size}") }
                                }
                            ) {
                                Icon(SkyNetIcons.Tune, contentDescription = null)
                            }
                        } else {
                            Icon(SkyNetIcons.Tune, contentDescription = null)
                        }
                    },
                    label = { Text("规则") }
                )
                NavigationBarItem(
                    selected = currentTab == 2,
                    onClick = { currentTab = 2 },
                    icon = { Icon(SkyNetIcons.Apps, contentDescription = null) },
                    label = { Text("应用") }
                )
                NavigationBarItem(
                    selected = currentTab == 3,
                    onClick = { currentTab = 3 },
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("工具") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                0 -> CaptureScreen(
                    state = state,
                    appInfoCache = viewModel.appInfoCache,
                    onToggleCapture = { viewModel.toggleCapture() },
                    onOrderChange = viewModel::setFlowOrder,
                    onUpdateAnnotation = viewModel::updateAnnotation,
                    onFilterQueryChange = { viewModel.updateFilterQuery(it) },
                    onAppendFilterQuery = { viewModel.appendFilterQuery(it) },
                    onUpdateFilterState = { viewModel.updateFilterState(it) },
                    onToggleMethodFilter = { viewModel.toggleMethodFilter(it) },
                    onToggleStatusFilter = { viewModel.toggleStatusFilter(it) },
                    onToggleContentCategory = { viewModel.toggleContentCategory(it) },
                    onToggleHideAssets = { viewModel.toggleHideAssets() },
                    onToggleOnlyRewritten = { viewModel.toggleOnlyRewritten() },
                    onToggleSlowFilter = { viewModel.toggleSlowFilter() },
                    onFocusHost = { viewModel.addFocusHost(it) },
                    onRemoveFocusHost = { viewModel.removeFocusHost(it) },
                    onExcludeHost = { viewModel.addExcludeHost(it) },
                    onRemoveExcludeHost = { viewModel.removeExcludeHost(it) },
                    onFocusAppUid = { uid, name -> viewModel.focusOnlyAppUid(uid, name) },
                    onRemoveFilterAppUid = { viewModel.removeFilterAppUid(it) },
                    onResetFilters = { viewModel.resetCaptureFilters() },
                    onApplyPreset = { viewModel.applyFilterPreset(it) },
                    onSavePreset = { viewModel.saveCurrentFilterAsPreset(it) },
                    onDeletePreset = { viewModel.deleteFilterPreset(it) },
                    onClearFlows = viewModel::clearFlows,
                    onExportHar = { rows, redact ->
                        viewModel.exportHar(rows, redact) { shareIntent: Intent ->
                            context.startActivity(shareIntent)
                        }
                    },
                    onRefresh = { viewModel.refreshDaemonHealth() },
                    onFlowClick = { id -> viewModel.openFlowDetail(id) },
                    onToggleFloatingWindow = handleToggleFloatingWindow,
                    onOpenPendingBreakpoint = { showBreakpointDialog = true },
                    onStartDaemon = { viewModel.startDaemon() },
                    onNavigateToApps = { currentTab = 2 },
                    onNavigateToTools = { currentTab = 3 },
                    onShowToast = { msg ->
                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                )
                1 -> RulesScreen(
                    state = state,
                    onRefresh = { viewModel.refreshRules() },
                    onOpenCreateRewriteRule = { showCreateRewritePage = true },
                    onToggleRewriteRule = { viewModel.toggleRewriteRule(it) },
                    onDeleteRewriteRule = { viewModel.deleteRewriteRule(it) },
                    onCreateBreakpointRule = { viewModel.createBreakpointRule(it) },
                    onToggleBreakpointRule = { viewModel.toggleBreakpointRule(it) },
                    onDeleteBreakpointRule = { viewModel.deleteBreakpointRule(it) },
                    onOpenPendingBreakpoint = { showBreakpointDialog = true }
                )
                2 -> AppFilterScreen(
                    state = state,
                    appInfoCache = viewModel.appInfoCache,
                    onModeChange = { viewModel.setCaptureMode(it) },
                    onSearchChange = { viewModel.updateAppSearchQuery(it) },
                    onShowSystemAppsChange = { viewModel.setShowSystemApps(it) },
                    onToggleUid = { viewModel.toggleAppUid(it) },
                    onClearSelected = { viewModel.clearSelectedUids() }
                )
                3 -> ToolsScreen(
                    state = state,
                    onRefreshStatus = { viewModel.refreshEnvironmentStatus() },
                    onStartDaemon = { viewModel.startDaemon() },
                    onStopDaemon = { viewModel.stopDaemon() },
                    onInstallSystemCa = { viewModel.installSystemCa() },
                    onRegenerateCa = { viewModel.regenerateCa() },
                    onPortModeChange = { viewModel.setPortMode(it) },
                    onCustomPortsTextChange = { viewModel.updateCustomPortsText(it) },
                    onApplyCustomPorts = { viewModel.applyCustomPorts(it) },
                    onBypassHostsChange = { viewModel.updateBypassHosts(it) },
                    onBlockQuicChange = { viewModel.setBlockQuic(it) },
                    onUpdateUpstreamProxy = { viewModel.updateUpstreamProxy(it) },
                    onHostMappingsChange = { viewModel.updateHostMappingsText(it) },
                    onIgnoreUpstreamTlsChange = { viewModel.setIgnoreUpstreamTlsErrors(it) },
                    onClearAutoBypassHosts = { viewModel.clearAutoBypassHosts() },
                    onRefreshSessions = { viewModel.refreshSessions() },
                    onSaveSession = { name, note -> viewModel.saveCurrentSession(name, note) },
                    onLoadSession = { id, replace -> viewModel.loadSavedSession(id, replace) },
                    onDeleteSession = { id -> viewModel.deleteSavedSession(id) },
                    onImportHarUri = { uri, replace -> viewModel.importHarFromUri(uri, replace) },
                    onToggleFloatingWindow = handleToggleFloatingWindow,
                    onStartRemoteWeb = { viewModel.startRemoteWeb() },
                    onStopRemoteWeb = { viewModel.stopRemoteWeb() },
                    onEmergencyResetNetwork = { viewModel.emergencyResetNetworkRules() }
                )
            }

            if (state.isLoadingDetail) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        }
    }

    val activePending = state.pendingBreakpoints.firstOrNull()
    if (showBreakpointDialog && activePending != null) {
        BreakpointEditorDialog(
            pending = activePending,
            onDismiss = { showBreakpointDialog = false },
            onResolve = { action, status, headersText, bodyText ->
                viewModel.resolvePendingBreakpoint(
                    id = activePending.id,
                    action = action,
                    status = status,
                    headersText = headersText,
                    bodyText = bodyText
                )
                if (state.pendingBreakpoints.size <= 1) {
                    showBreakpointDialog = false
                }
            }
        )
    } else if (showBreakpointDialog && activePending == null) {
        showBreakpointDialog = false
    }
}
