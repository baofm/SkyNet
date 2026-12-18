package com.skynet.capture.ui

import android.app.Application
import android.content.SharedPreferences
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.content.ContentValues
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skynet.capture.core.AppDisplayInfo
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.core.BodyFormatter
import com.skynet.capture.core.CaInstallStatus
import com.skynet.capture.core.CaptureFilterState
import com.skynet.capture.core.ContentCategory
import com.skynet.capture.core.DaemonController
import com.skynet.capture.core.FilterPreset
import com.skynet.capture.core.FlowAnnotationStore
import com.skynet.capture.core.FlowFilterEngine
import com.skynet.capture.core.FlowOrder
import com.skynet.capture.core.retainAnnotations
import com.skynet.capture.core.ProtocolFilter
import com.skynet.capture.data.model.ContentTerm
import com.skynet.capture.core.RootManager
import com.skynet.capture.data.api.DaemonApiClient
import com.skynet.capture.data.model.BreakpointRule
import com.skynet.capture.data.model.CaInfo
import com.skynet.capture.data.model.CaptureStartRequest
import com.skynet.capture.data.model.CreateBreakpointRuleRequest
import com.skynet.capture.data.model.CreateRewriteRuleRequest
import com.skynet.capture.data.model.FlowDetail
import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowSummary
import com.skynet.capture.data.model.HealthResponse
import com.skynet.capture.data.model.NetworkConfig
import com.skynet.capture.data.model.PendingBreakpoint
import com.skynet.capture.data.model.ReplayRequest
import com.skynet.capture.data.model.ReplayResponse
import com.skynet.capture.data.model.ResolveBreakpointRequest
import com.skynet.capture.data.model.RewriteRule
import com.skynet.capture.data.model.SaveSessionRequest
import com.skynet.capture.data.model.SessionMeta
import com.skynet.capture.data.model.UpstreamProxyConfig
import com.skynet.capture.data.prefs.SkyNetPreferences
import com.skynet.capture.service.CaptureForegroundService
import com.skynet.capture.service.FloatingWindowService
import com.skynet.capture.service.RemoteWebService
import com.skynet.capture.service.RemoteWebStatus
import com.skynet.capture.xposed.HookStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SkyNetUiState(
    // Environment & daemon
    val isRootAvailable: Boolean? = null,
    val isLsposedActive: Boolean = false,
    val isDaemonOnline: Boolean = false,
    val health: HealthResponse? = null,
    val isCapturing: Boolean = false,
    val daemonBinaryPath: String = "",
    val isBusy: Boolean = false,

    // Flows
    val rawFlows: List<FlowSummary> = emptyList(),
    val flows: List<FlowSummary> = emptyList(),
    val totalFlows: Int = 0,
    val flowOrder: FlowOrder = FlowOrder(),
    val filterState: CaptureFilterState = CaptureFilterState(),
    val filterSyntaxWarning: String? = null,
    val isSearchingContent: Boolean = false,
    val savedFilterPresets: List<FilterPreset> = emptyList(),

    // Detail & Replay
    val selectedFlowDetail: FlowDetail? = null,
    val isLoadingDetail: Boolean = false,
    val isReplaying: Boolean = false,
    val lastReplayResponse: ReplayResponse? = null,

    // App Filter
    val installedApps: List<AppDisplayInfo> = emptyList(),
    val isLoadingApps: Boolean = false,
    val appSearchQuery: String = "",
    val showSystemApps: Boolean = false,
    val captureMode: String = "whitelist", // whitelist, blacklist, all
    val selectedUids: Set<Int> = emptySet(),

    // Tools & CA
    val caInfo: CaInfo? = null,
    val caInstallStatus: CaInstallStatus = CaInstallStatus(),
    val bypassHostsText: String = "",
    val blockQuic: Boolean = true,
    val portMode: String = "standard", // standard, custom, all
    val customPortsText: String = SkyNetPreferences.DEFAULT_CUSTOM_PORTS,
    val upstreamProxy: UpstreamProxyConfig = UpstreamProxyConfig(),
    val hostMappingsText: String = "",
    val ignoreUpstreamTlsErrors: Boolean = false,
    val autoBypassHosts: List<String> = emptyList(),
    val sessions: List<SessionMeta> = emptyList(),

    // v1.1 Rules & Breakpoints
    val rewriteRules: List<RewriteRule> = emptyList(),
    val breakpointRules: List<BreakpointRule> = emptyList(),
    val pendingBreakpoints: List<PendingBreakpoint> = emptyList(),

    // Floating Window
    val isFloatingWindowRunning: Boolean = false,
    val remoteWebStatus: RemoteWebStatus = RemoteWebStatus(),

    // Transient feedback
    val snackbarMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val apiClient = DaemonApiClient()
    val daemonController = DaemonController(appContext, apiClient)
    val appInfoCache = AppInfoCache(appContext)
    private val prefs by lazy { SkyNetPreferences(appContext) }
    private val prefsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        syncCapturePreferencesFromDisk()
    }

    private val _uiState = MutableStateFlow(
        SkyNetUiState(
            isLsposedActive = HookStatus.isModuleActive(),
            isFloatingWindowRunning = FloatingWindowService.isRunning.value
        )
    )
    val uiState: StateFlow<SkyNetUiState> = _uiState.asStateFlow()

    private var pollingJob: Job? = null
    private var bypassHotReloadJob: Job? = null
    private var networkHotReloadJob: Job? = null
    private var filterJob: Job? = null
    private var appsLoadedOnce: Boolean = false
    private var snapshotTerms: List<ContentTerm>? = null

    init {
        // Keep constructor and first frame free of blocking disk I/O and su forks.
        observeServiceStopRequests()
        observeFloatingWindowState()
        observeRemoteWebState()
        prefs.registerChangeListener(prefsChangeListener)
        loadInitialPreferencesAndEnvironment()
        refreshDaemonHealth(deferSecondary = true)
    }

    private fun syncCapturePreferencesFromDisk() {
        _uiState.update {
            it.copy(
                showSystemApps = prefs.showSystemApps,
                captureMode = prefs.captureMode,
                selectedUids = prefs.targetUids,
                bypassHostsText = prefs.bypassHosts.joinToString("\n"),
                blockQuic = prefs.blockQuic,
                portMode = prefs.portMode,
                customPortsText = prefs.customPorts,
                savedFilterPresets = prefs.filterPresets,
                upstreamProxy = prefs.upstreamProxy,
                hostMappingsText = prefs.hostMappingsText,
                ignoreUpstreamTlsErrors = prefs.ignoreUpstreamTlsErrors
            )
        }
    }

    private fun loadInitialPreferencesAndEnvironment() {
        viewModelScope.launch {
            // 1. Load local prefs & daemon binary path on IO (fast, ~2-5ms)
            val loadedPrefs = withContext(Dispatchers.IO) {
                InitialPrefsSnapshot(
                    daemonBinaryPath = daemonController.resolveDaemonBinaryPath(),
                    showSystemApps = prefs.showSystemApps,
                    captureMode = prefs.captureMode,
                    selectedUids = prefs.targetUids,
                    bypassHostsText = prefs.bypassHosts.joinToString("\n"),
                    blockQuic = prefs.blockQuic,
                    portMode = prefs.portMode,
                    customPortsText = prefs.customPorts,
                    savedFilterPresets = prefs.filterPresets,
                    upstreamProxy = prefs.upstreamProxy,
                    hostMappingsText = prefs.hostMappingsText,
                    ignoreUpstreamTlsErrors = prefs.ignoreUpstreamTlsErrors
                )
            }
            _uiState.update {
                it.copy(
                    daemonBinaryPath = loadedPrefs.daemonBinaryPath,
                    showSystemApps = loadedPrefs.showSystemApps,
                    captureMode = loadedPrefs.captureMode,
                    selectedUids = loadedPrefs.selectedUids,
                    bypassHostsText = loadedPrefs.bypassHostsText,
                    blockQuic = loadedPrefs.blockQuic,
                    portMode = loadedPrefs.portMode,
                    customPortsText = loadedPrefs.customPortsText,
                    savedFilterPresets = loadedPrefs.savedFilterPresets,
                    upstreamProxy = loadedPrefs.upstreamProxy,
                    hostMappingsText = loadedPrefs.hostMappingsText,
                    ignoreUpstreamTlsErrors = loadedPrefs.ignoreUpstreamTlsErrors
                )
            }

            // 2. Check root availability in parallel without blocking daemon health / first frame
            val rootOk = RootManager.isRootAvailable()
            _uiState.update {
                it.copy(
                    isRootAvailable = rootOk,
                    isLsposedActive = HookStatus.isModuleActive()
                )
            }
        }
    }

    private data class InitialPrefsSnapshot(
        val daemonBinaryPath: String,
        val showSystemApps: Boolean,
        val captureMode: String,
        val selectedUids: Set<Int>,
        val bypassHostsText: String,
        val blockQuic: Boolean,
        val portMode: String,
        val customPortsText: String,
        val savedFilterPresets: List<FilterPreset>,
        val upstreamProxy: UpstreamProxyConfig,
        val hostMappingsText: String,
        val ignoreUpstreamTlsErrors: Boolean
    )

    private fun observeFloatingWindowState() {
        viewModelScope.launch {
            FloatingWindowService.isRunning.collect { running ->
                _uiState.update { it.copy(isFloatingWindowRunning = running) }
            }
        }
        viewModelScope.launch {
            FloatingWindowService.stateChangedEvents.collect {
                refreshDaemonHealth()
            }
        }
    }

    private fun observeRemoteWebState() {
        viewModelScope.launch {
            RemoteWebService.status.collect { status ->
                _uiState.update { it.copy(remoteWebStatus = status) }
            }
        }
        viewModelScope.launch {
            RemoteWebService.stateChangedEvents.collect {
                refreshDaemonHealth()
            }
        }
    }

    fun startRemoteWeb() {
        RemoteWebService.start(appContext)
        showMessage("桌面 Web 正在启动，请使用通知中的地址和配对码连接")
    }

    fun stopRemoteWeb() {
        RemoteWebService.stop(appContext)
        showMessage("桌面 Web 已停止，现有连接令牌已失效")
    }

    private fun observeServiceStopRequests() {
        viewModelScope.launch {
            CaptureForegroundService.stopRequests.collect {
                stopCapture()
            }
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(msg: String) {
        _uiState.update { it.copy(snackbarMessage = msg) }
    }

    fun refreshEnvironmentStatus() {
        viewModelScope.launch {
            // Run root check and daemon health check concurrently
            launch { refreshDaemonHealth(deferSecondary = false) }
            val binPath = withContext(Dispatchers.IO) { daemonController.resolveDaemonBinaryPath() }
            val rootOk = RootManager.isRootAvailable()
            val lsposedOk = HookStatus.isModuleActive()
            _uiState.update {
                it.copy(
                    isRootAvailable = rootOk,
                    isLsposedActive = lsposedOk,
                    daemonBinaryPath = binPath
                )
            }
        }
    }

    fun refreshDaemonHealth(deferSecondary: Boolean = false) {
        viewModelScope.launch {
            val healthRes = apiClient.getHealth()
            if (healthRes.isSuccess) {
                val h = healthRes.getOrThrow()
                _uiState.update {
                    it.copy(
                        isDaemonOnline = true,
                        health = h,
                        isCapturing = h.capturing,
                        totalFlows = h.flowCount
                    )
                }
                if (h.capturing) {
                    ensurePollingActive()
                    runCatching { CaptureForegroundService.start(appContext, h.flowCount) }
                } else {
                    stopPolling()
                    runCatching { CaptureForegroundService.stop(appContext) }
                    _uiState.update { it.copy(pendingBreakpoints = emptyList()) }
                }
                fetchFlowsOnce()
                if (deferSecondary) {
                    // Defer non-first-screen rules & CA checks until after initial frame settles
                    launch {
                        delay(1_000L)
                        refreshRules()
                    }
                } else {
                    refreshCaInfo()
                    refreshRules()
                    refreshAutoBypassHosts()
                    refreshSessions()
                }
                syncNetworkConfigToDaemonQuietly()
            } else {
                _uiState.update {
                    it.copy(
                        isDaemonOnline = false,
                        health = null,
                        isCapturing = false,
                        pendingBreakpoints = emptyList()
                    )
                }
                stopPolling()
            }
        }
    }

    fun startDaemon() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val result = daemonController.startDaemon()
            _uiState.update { it.copy(isBusy = false) }
            result.onSuccess { msg ->
                showMessage(msg)
                refreshDaemonHealth()
            }.onFailure { err ->
                showMessage(err.message ?: "启动 Daemon 失败")
            }
        }
    }

    fun stopDaemon() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            stopPolling()
            CaptureForegroundService.stop(appContext)
            val result = daemonController.stopDaemon()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    isDaemonOnline = false,
                    isCapturing = false,
                    health = null
                )
            }
            result.onSuccess { showMessage(it) }
                .onFailure { showMessage(it.message ?: "停止 Daemon 失败") }
        }
    }

    fun toggleCapture() {
        if (_uiState.value.isCapturing) {
            stopCapture()
        } else {
            startCapture()
        }
    }

    private fun buildCaptureStartRequest(state: SkyNetUiState): CaptureStartRequest {
        val bypassList = state.bypassHostsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val customPorts = SkyNetPreferences.parsePorts(state.customPortsText)
        val mappings = SkyNetPreferences.parseHostMappings(state.hostMappingsText)
        return CaptureStartRequest(
            mode = state.captureMode,
            targetUids = state.selectedUids.toList().sorted(),
            bypassHosts = bypassList,
            blockQuic = state.blockQuic,
            portMode = state.portMode,
            customPorts = customPorts,
            upstreamProxy = state.upstreamProxy,
            hostMappings = mappings,
            ignoreUpstreamTlsErrors = state.ignoreUpstreamTlsErrors
        )
    }

    fun startCapture() {
        val preState = _uiState.value
        if (preState.captureMode == "whitelist" && preState.selectedUids.isEmpty()) {
            showMessage("白名单模式下尚未勾选应用，请先在「应用」页选择目标应用，或切换为「全局」模式")
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            // Auto-start daemon if offline
            if (!_uiState.value.isDaemonOnline) {
                val startRes = daemonController.startDaemon()
                if (startRes.isFailure) {
                    _uiState.update { it.copy(isBusy = false) }
                    showMessage(startRes.exceptionOrNull()?.message ?: "Daemon 未运行且启动失败")
                    return@launch
                }
            }

            val state = _uiState.value
            val req = buildCaptureStartRequest(state)
            val res = apiClient.startCapture(req)
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess { resp ->
                _uiState.update {
                    it.copy(
                        isDaemonOnline = true,
                        isCapturing = resp.capturing
                    )
                }
                if (resp.capturing) {
                    CaptureForegroundService.start(appContext, _uiState.value.totalFlows)
                    ensurePollingActive()
                    refreshRules()
                    showMessage("已开始抓包 (${state.captureMode} / ${state.portMode})")
                } else {
                    showMessage(resp.message.ifBlank { "启动抓包未生效" })
                }
            }.onFailure { err ->
                showMessage("开始抓包失败: ${err.message}")
            }
        }
    }

    fun hotReloadCaptureRules() {
        val state = _uiState.value
        if (!state.isCapturing) return
        if (state.captureMode == "whitelist" && state.selectedUids.isEmpty()) {
            showMessage("白名单模式下尚未勾选应用，请勾选目标应用或切换为「全局」模式")
            return
        }
        viewModelScope.launch {
            val req = buildCaptureStartRequest(_uiState.value)
            val res = apiClient.startCapture(req)
            res.onSuccess {
                showMessage("已热更新抓包规则 (${req.mode} / ${req.portMode})")
            }.onFailure { err ->
                showMessage("热更新规则失败: ${err.message}")
            }
        }
    }

    fun stopCapture() {
        viewModelScope.launch {
            stopPolling()
            CaptureForegroundService.stop(appContext)
            val res = apiClient.stopCapture()
            _uiState.update { it.copy(isCapturing = false, pendingBreakpoints = emptyList()) }
            res.onSuccess {
                showMessage("已停止抓包")
                refreshDaemonHealth()
            }.onFailure { err ->
                showMessage("停止抓包请求失败: ${err.message}")
            }
        }
    }

    private fun ensurePollingActive() {
        if (pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            while (isActive) {
                fetchFlowsOnce()
                fetchPendingBreakpointsOnce()
                delay(1_000L)
            }
        }
    }

    private fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun fetchFlowsOnce() {
        if (filterJob?.isActive != true) refreshView(forceFetch = true)
    }

    fun updateAnnotation(target: FlowSummary, marked: Boolean, comment: String) {
        val ref = FlowRef(target)
        val state = _uiState.value
        val row = state.rawFlows.firstOrNull { FlowRef(it) == ref }
        if (row == null) {
            showMessage("这条记录已移出列表")
            return
        }
        val marker = if (marked) ":star:" else ""
        val trimmedComment = comment.trim()
        FlowAnnotationStore.set(ref, marker, trimmedComment)
        val updated = row.copy(marker = marker, comment = trimmedComment)
        _uiState.update {
            it.copy(
                rawFlows = state.rawFlows.map { item -> if (item === row) updated else item },
                isSearchingContent = true
            )
        }
        refreshView(forceFetch = false)
    }

    fun setFlowOrder(order: FlowOrder) {
        if (_uiState.value.flowOrder == order) return
        _uiState.update { it.copy(flowOrder = order) }
        refreshView(forceFetch = false)
    }

    private fun applyFilterStateChange(transform: (CaptureFilterState) -> CaptureFilterState) {
        val next = transform(_uiState.value.filterState)
        if (next == _uiState.value.filterState) return
        _uiState.update { it.copy(filterState = next, isSearchingContent = true, filterSyntaxWarning = null) }
        refreshView(forceFetch = false)
    }

    // One job owns the snapshot and its results. A change cancels both the debounce
    // and the pending evaluation, and polling never starts a second concurrent read.
    private fun refreshView(forceFetch: Boolean) {
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            val state = _uiState.value
            val plan = withContext(Dispatchers.Default) { FlowFilterEngine.prepare(state.filterState) }
            val fetch = forceFetch || snapshotTerms == null || (plan.terms.isNotEmpty() && plan.terms != snapshotTerms)
            val rows = if (fetch) {
                if (!forceFetch) delay(220)
                val data = apiClient.getFlowView(plan.terms).getOrElse { err ->
                    val message = when (err.message?.substringBefore(':')) {
                        "HTTP 404", "HTTP 405" -> "请重启后台服务以使用新版筛选"
                        "HTTP 400" -> err.message.orEmpty().substringAfter(": ")
                        else -> "加载列表失败，请刷新重试"
                    }
                    _uiState.update {
                        it.copy(flows = emptyList(), isSearchingContent = false, filterSyntaxWarning = message)
                    }
                    return@launch
                }
                withContext(Dispatchers.Default) { retainAnnotations(state.rawFlows, data.flows) }
            } else state.rawFlows
            val result = withContext(Dispatchers.Default) {
                val filtered = plan.evaluate(rows, appInfoCache::getAppInfoForUid)
                filtered.copy(flows = state.flowOrder.applyTo(filtered.flows))
            }
            if (fetch) snapshotTerms = plan.terms
            _uiState.update {
                it.copy(
                    isDaemonOnline = fetch || it.isDaemonOnline,
                    rawFlows = rows,
                    flows = result.flows,
                    totalFlows = rows.size,
                    filterSyntaxWarning = result.syntaxWarning,
                    isSearchingContent = false
                )
            }
            if (fetch) {
                val uids = result.flows.asSequence().map { it.uid }.distinct().take(32).toList()
                if (uids.isNotEmpty()) viewModelScope.launch { appInfoCache.warmUpUids(uids, loadIcons = true) }
                if (state.isCapturing) CaptureForegroundService.updateCount(appContext, rows.size)
            }
        }
    }

    fun updateFilterQuery(query: String) {
        applyFilterStateChange { it.copy(query = query) }
    }

    fun appendFilterQuery(snippet: String) {
        applyFilterStateChange { cur ->
            val trimmed = cur.query.trim()
            val next = if (trimmed.isEmpty()) snippet else "$trimmed $snippet"
            cur.copy(query = next)
        }
    }

    fun updateFilterState(newState: CaptureFilterState) {
        applyFilterStateChange { newState }
    }

    fun toggleMethodFilter(method: String) {
        val upper = method.uppercase()
        applyFilterStateChange { cur ->
            val next = cur.methods.toMutableSet()
            if (!next.add(upper)) next.remove(upper)
            cur.copy(methods = next)
        }
    }

    fun toggleStatusFilter(statusGroup: String) {
        val lower = statusGroup.lowercase()
        applyFilterStateChange { cur ->
            val next = cur.statusGroups.toMutableSet()
            if (!next.add(lower)) next.remove(lower)
            cur.copy(statusGroups = next)
        }
    }

    fun toggleContentCategory(category: ContentCategory) {
        applyFilterStateChange { cur ->
            val next = cur.contentCategories.toMutableSet()
            if (!next.add(category)) next.remove(category)
            cur.copy(contentCategories = next)
        }
    }

    fun toggleHideAssets() {
        applyFilterStateChange { it.copy(hideAssets = !it.hideAssets) }
    }

    fun toggleOnlyRewritten() {
        applyFilterStateChange { it.copy(onlyRewritten = !it.onlyRewritten) }
    }

    fun toggleSlowFilter() {
        applyFilterStateChange { cur ->
            cur.copy(minDurationMs = if (cur.minDurationMs >= 500L) 0L else 500L)
        }
    }

    fun addFocusHost(host: String) {
        val cleaned = host.trim()
        if (cleaned.isEmpty()) return
        applyFilterStateChange { cur ->
            cur.copy(
                focusHosts = cur.focusHosts + cleaned,
                excludeHosts = cur.excludeHosts - cleaned
            )
        }
        showMessage("已聚焦域名: $cleaned")
    }

    fun removeFocusHost(host: String) {
        applyFilterStateChange { cur -> cur.copy(focusHosts = cur.focusHosts - host) }
    }

    fun addExcludeHost(host: String) {
        val cleaned = host.trim()
        if (cleaned.isEmpty()) return
        applyFilterStateChange { cur ->
            cur.copy(
                excludeHosts = cur.excludeHosts + cleaned,
                focusHosts = cur.focusHosts - cleaned
            )
        }
        showMessage("已隐藏域名: $cleaned")
    }

    fun removeExcludeHost(host: String) {
        applyFilterStateChange { cur -> cur.copy(excludeHosts = cur.excludeHosts - host) }
    }

    fun focusOnlyAppUid(uid: Int, appName: String) {
        applyFilterStateChange { cur ->
            cur.copy(selectedAppUids = setOf(uid))
        }
        showMessage("仅显示应用: $appName")
    }

    fun removeFilterAppUid(uid: Int) {
        applyFilterStateChange { cur -> cur.copy(selectedAppUids = cur.selectedAppUids - uid) }
    }

    fun resetCaptureFilters() {
        applyFilterStateChange { CaptureFilterState() }
    }

    fun applyFilterPreset(preset: FilterPreset) {
        applyFilterStateChange { CaptureFilterState.fromPreset(preset) }
        showMessage("已应用预设: ${preset.name}")
    }

    fun saveCurrentFilterAsPreset(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val cur = _uiState.value.filterState
        val newPreset = cur.toPreset(
            id = "custom_${System.currentTimeMillis()}",
            name = trimmed
        )
        val updated = _uiState.value.savedFilterPresets + newPreset
        prefs.filterPresets = updated
        _uiState.update { it.copy(savedFilterPresets = updated) }
        showMessage("已保存过滤预设: $trimmed")
    }

    fun deleteFilterPreset(presetId: String) {
        val updated = _uiState.value.savedFilterPresets.filterNot { it.id == presetId }
        prefs.filterPresets = updated
        _uiState.update { it.copy(savedFilterPresets = updated) }
        showMessage("已删除预设")
    }

    fun clearFlows(rows: List<FlowRef>) {
        if (rows.isEmpty() || _uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = apiClient.removeFlows(rows)
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess { response ->
                filterJob?.cancel()
                val removed = rows.toSet()
                _uiState.update { state ->
                    val remaining = state.rawFlows.filterNot { FlowRef(it) in removed }
                    state.copy(
                        rawFlows = remaining,
                        flows = state.flows.filterNot { FlowRef(it) in removed },
                        totalFlows = remaining.size,
                        isSearchingContent = false
                    )
                }
                showMessage("已删除 ${response.cleared} 条记录")
            }.onFailure { showMessage("删除失败，记录可能已变化，请刷新重试") }
            fetchFlowsOnce()
        }
    }

    fun exportHar(rows: List<FlowRef>, redact: Boolean, onShareUriReady: (Intent) -> Unit) {
        if (rows.isEmpty() || _uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = apiClient.exportHar(rows, redact)
            res.onSuccess { harJson ->
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
                val tag = if (redact) "_redacted" else ""
                val fileName = "skynet_${timestamp}${tag}.har"
                val saved = saveHarToDownloadsAndCache(fileName, harJson)
                if (saved != null) {
                    showMessage("HAR 已保存: $fileName")
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, saved)
                        putExtra(Intent.EXTRA_SUBJECT, fileName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    onShareUriReady(Intent.createChooser(shareIntent, "分享 HAR 文件"))
                } else {
                    showMessage("保存 HAR 文件失败")
                }
            }.onFailure { err ->
                showMessage(if (err.message?.startsWith("HTTP 409") == true) "记录已变化，请刷新后重新导出" else "导出 HAR 失败")
            }
            _uiState.update { it.copy(isBusy = false) }
        }
    }

    private suspend fun saveHarToDownloadsAndCache(fileName: String, content: String): Uri? =
        withContext(Dispatchers.IO) {
            try {
                // Save a copy into Downloads via MediaStore on API 29+
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/json")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SkyNet")
                    }
                    val resolver = appContext.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            out.write(content.toByteArray(Charsets.UTF_8))
                        }
                    }
                }

                // Also write to cache/exports for FileProvider sharing
                val exportDir = File(appContext.cacheDir, "exports").apply { mkdirs() }
                val cacheFile = File(exportDir, fileName)
                cacheFile.writeText(content, Charsets.UTF_8)
                FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    cacheFile
                )
            } catch (_: Exception) {
                null
            }
        }

    fun openFlowDetail(flowId: Long) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingDetail = true,
                    lastReplayResponse = null
                )
            }
            val res = apiClient.getFlowDetail(flowId)
            res.onSuccess { detail ->
                _uiState.update {
                    it.copy(
                        selectedFlowDetail = detail,
                        isLoadingDetail = false
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoadingDetail = false) }
                showMessage("加载请求详情失败: ${err.message}")
            }
        }
    }

    fun closeFlowDetail() {
        _uiState.update {
            it.copy(
                selectedFlowDetail = null,
                lastReplayResponse = null
            )
        }
    }

    fun replayFlow(method: String, url: String, headersText: String, bodyText: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isReplaying = true, lastReplayResponse = null) }
            val headers = headersText.lines()
                .map { it.trim() }
                .filter { it.contains(":") }
                .map { line ->
                    val idx = line.indexOf(":")
                    listOf(line.substring(0, idx).trim(), line.substring(idx + 1).trim())
                }
            val req = ReplayRequest(
                method = method.trim().uppercase(Locale.US),
                url = url.trim(),
                headers = headers,
                bodyBase64 = BodyFormatter.encodeBase64(bodyText)
            )
            val res = apiClient.replay(req)
            res.onSuccess { resp ->
                _uiState.update {
                    it.copy(
                        isReplaying = false,
                        lastReplayResponse = resp
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isReplaying = false,
                        lastReplayResponse = ReplayResponse(
                            ok = false,
                            error = err.message ?: "重放失败"
                        )
                    )
                }
            }
        }
    }

    // ---- App Filter ----

    fun ensureInstalledAppsLoaded() {
        if (appsLoadedOnce || _uiState.value.isLoadingApps) return
        loadInstalledApps()
    }

    fun loadInstalledApps() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingApps = true) }
            val apps = appInfoCache.loadInstalledApps(_uiState.value.showSystemApps)
            appsLoadedOnce = true
            _uiState.update { it.copy(installedApps = apps, isLoadingApps = false) }
        }
    }

    fun setShowSystemApps(show: Boolean) {
        prefs.showSystemApps = show
        _uiState.update { it.copy(showSystemApps = show) }
        loadInstalledApps()
    }

    fun updateAppSearchQuery(q: String) {
        _uiState.update { it.copy(appSearchQuery = q) }
    }

    fun setCaptureMode(mode: String) {
        prefs.captureMode = mode
        _uiState.update { it.copy(captureMode = mode) }
        hotReloadCaptureRules()
    }

    fun toggleAppUid(uid: Int) {
        val updated = _uiState.value.selectedUids.toMutableSet()
        if (!updated.add(uid)) {
            updated.remove(uid)
        }
        prefs.targetUids = updated
        _uiState.update { it.copy(selectedUids = updated) }
        hotReloadCaptureRules()
    }

    fun clearSelectedUids() {
        prefs.targetUids = emptySet()
        _uiState.update { it.copy(selectedUids = emptySet()) }
        hotReloadCaptureRules()
    }

    // ---- Tools & CA ----

    fun refreshCaInfo() {
        viewModelScope.launch {
            val res = apiClient.getCaInfo()
            res.onSuccess { info ->
                val status = if (info.exists && info.subjectHashName.isNotBlank()) {
                    daemonController.checkSystemCaInstalled(info.subjectHashName)
                } else {
                    CaInstallStatus(details = "CA 证书尚未生成")
                }
                _uiState.update { it.copy(caInfo = info, caInstallStatus = status) }
            }
        }
    }

    fun installSystemCa() {
        viewModelScope.launch {
            val info = _uiState.value.caInfo
            if (info == null || !info.exists) {
                showMessage("请先启动 Daemon 以生成 CA 证书")
                return@launch
            }
            _uiState.update { it.copy(isBusy = true) }
            val res = daemonController.installSystemCa(info.certPath, info.subjectHashName)
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess {
                showMessage(it)
                refreshCaInfo()
            }.onFailure { err ->
                showMessage(err.message ?: "安装系统证书失败")
            }
        }
    }

    fun regenerateCa() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = apiClient.regenerateCa()
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess { info ->
                val status = daemonController.checkSystemCaInstalled(info.subjectHashName)
                _uiState.update { it.copy(caInfo = info, caInstallStatus = status) }
                showMessage("已重新生成 CA 证书，请重新安装到系统证书")
            }.onFailure { err ->
                showMessage("重新生成 CA 失败: ${err.message}")
            }
        }
    }

    fun updateBypassHosts(text: String) {
        _uiState.update { it.copy(bypassHostsText = text) }
        prefs.bypassHosts = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (_uiState.value.isCapturing) {
            bypassHotReloadJob?.cancel()
            bypassHotReloadJob = viewModelScope.launch {
                delay(650L)
                hotReloadCaptureRules()
            }
        }
    }

    fun setBlockQuic(enabled: Boolean) {
        prefs.blockQuic = enabled
        _uiState.update { it.copy(blockQuic = enabled) }
        hotReloadCaptureRules()
    }

    fun setPortMode(mode: String) {
        prefs.portMode = mode
        _uiState.update { it.copy(portMode = mode) }
        hotReloadCaptureRules()
    }

    fun updateCustomPortsText(text: String) {
        _uiState.update { it.copy(customPortsText = text) }
    }

    fun applyCustomPorts(text: String) {
        val parsed = SkyNetPreferences.parsePorts(text)
        val normalized = parsed.joinToString(",")
        prefs.customPorts = normalized
        _uiState.update { it.copy(customPortsText = normalized) }
        if (_uiState.value.isCapturing) {
            hotReloadCaptureRules()
        } else {
            showMessage("自定义端口已保存: $normalized")
        }
    }

    fun updateUpstreamProxy(config: UpstreamProxyConfig) {
        val cleaned = config.copy(
            scheme = if (config.scheme.equals("socks5", true)) "socks5" else "http",
            host = config.host.trim(),
            port = config.port.coerceIn(1, 65535),
            username = config.username.trim()
        )
        prefs.upstreamProxy = cleaned
        _uiState.update { it.copy(upstreamProxy = cleaned) }
        pushNetworkConfigToDaemon(showToast = true)
    }

    fun updateHostMappingsText(text: String) {
        prefs.hostMappingsText = text
        _uiState.update { it.copy(hostMappingsText = text) }
        networkHotReloadJob?.cancel()
        networkHotReloadJob = viewModelScope.launch {
            delay(650L)
            pushNetworkConfigToDaemon(showToast = false)
        }
    }

    fun setIgnoreUpstreamTlsErrors(ignore: Boolean) {
        prefs.ignoreUpstreamTlsErrors = ignore
        _uiState.update { it.copy(ignoreUpstreamTlsErrors = ignore) }
        pushNetworkConfigToDaemon(showToast = true)
    }

    fun refreshAutoBypassHosts() {
        viewModelScope.launch {
            apiClient.getAutoBypassHosts().onSuccess { resp ->
                _uiState.update { it.copy(autoBypassHosts = resp.hosts) }
            }
        }
    }

    fun clearAutoBypassHosts() {
        viewModelScope.launch {
            apiClient.clearAutoBypassHosts().onSuccess { resp ->
                _uiState.update { it.copy(autoBypassHosts = emptyList()) }
                showMessage("已清除 ${resp.cleared} 个自动放行域名")
            }.onFailure { err ->
                showMessage("清除自动放行域名失败: ${err.message}")
            }
        }
    }

    // ---- v1.2 Sessions & HAR Import ----

    fun refreshSessions() {
        viewModelScope.launch {
            apiClient.getSessions().onSuccess { resp ->
                _uiState.update { it.copy(sessions = resp.sessions) }
            }
        }
    }

    fun saveCurrentSession(name: String, note: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = apiClient.saveSession(SaveSessionRequest(name.trim().ifBlank { null }, note.trim().ifBlank { null }))
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess { meta ->
                showMessage("已归档会话「${meta.name}」(${meta.flowCount} 条)")
                refreshSessions()
            }.onFailure { err ->
                showMessage("保存会话失败: ${err.message}")
            }
        }
    }

    fun loadSavedSession(id: String, replace: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = apiClient.loadSession(id, replace)
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess { resp ->
                if (replace) FlowAnnotationStore.clear()
                showMessage("已加载会话（${resp.loaded} 条记录）")
                fetchFlowsOnce()
                refreshDaemonHealth()
            }.onFailure { err ->
                showMessage("加载会话失败: ${err.message}")
            }
        }
    }

    fun renameSavedSession(id: String, name: String, note: String) {
        viewModelScope.launch {
            apiClient.updateSession(id, SaveSessionRequest(name.trim(), note.trim())).onSuccess {
                showMessage("已更新会话信息")
                refreshSessions()
            }.onFailure { err ->
                showMessage("更新会话失败: ${err.message}")
            }
        }
    }

    fun deleteSavedSession(id: String) {
        viewModelScope.launch {
            apiClient.deleteSession(id).onSuccess {
                showMessage("已删除历史会话")
                refreshSessions()
            }.onFailure { err ->
                showMessage("删除会话失败: ${err.message}")
            }
        }
    }

    fun importHarFromUri(uri: Uri, replace: Boolean, saveAs: String? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val textRes = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取所选文件")
                    require(bytes.size <= 24 * 1024 * 1024) { "HAR 文件不能超过 24 MiB" }
                    bytes.toString(Charsets.UTF_8)
                }
            }
            if (textRes.isFailure) {
                _uiState.update { it.copy(isBusy = false) }
                showMessage(textRes.exceptionOrNull()?.message ?: "读取 HAR 失败")
                return@launch
            }
            if (!_uiState.value.isDaemonOnline) {
                val started = daemonController.startDaemon()
                if (started.isFailure) {
                    _uiState.update { it.copy(isBusy = false) }
                    showMessage(started.exceptionOrNull()?.message ?: "Daemon 未启动")
                    return@launch
                }
            }
            val res = apiClient.importHar(textRes.getOrThrow(), replace, saveAs)
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess { resp ->
                if (replace) FlowAnnotationStore.clear()
                showMessage("已导入 ${resp.imported} 条 HAR 记录")
                fetchFlowsOnce()
                refreshSessions()
                refreshDaemonHealth()
            }.onFailure { err ->
                showMessage("导入 HAR 失败: ${err.message}")
            }
        }
    }

    private fun syncNetworkConfigToDaemonQuietly() {
        viewModelScope.launch {
            val state = _uiState.value
            apiClient.updateNetworkConfig(
                NetworkConfig(
                    upstreamProxy = state.upstreamProxy,
                    hostMappings = SkyNetPreferences.parseHostMappings(state.hostMappingsText),
                    ignoreUpstreamTlsErrors = state.ignoreUpstreamTlsErrors
                )
            )
        }
    }

    private fun pushNetworkConfigToDaemon(showToast: Boolean) {
        viewModelScope.launch {
            val state = _uiState.value
            val config = NetworkConfig(
                upstreamProxy = state.upstreamProxy,
                hostMappings = SkyNetPreferences.parseHostMappings(state.hostMappingsText),
                ignoreUpstreamTlsErrors = state.ignoreUpstreamTlsErrors
            )
            if (!state.isDaemonOnline) {
                if (showToast) showMessage("网络配置已保存，启动 Daemon 后自动生效")
                return@launch
            }
            apiClient.updateNetworkConfig(config).onSuccess {
                if (showToast) showMessage("网络配置已热更新到 Daemon")
            }.onFailure { err ->
                if (showToast) showMessage("更新网络配置失败: ${err.message}")
            }
        }
    }

    // ---- v1.1 Rewrite & Breakpoint Rules ----

    fun refreshRules() {
        viewModelScope.launch {
            val rewriteRes = apiClient.getRewriteRules()
            rewriteRes.onSuccess { resp ->
                _uiState.update { it.copy(rewriteRules = resp.rules) }
            }
            val bpRes = apiClient.getBreakpointRules()
            bpRes.onSuccess { resp ->
                _uiState.update { it.copy(breakpointRules = resp.rules) }
            }
            fetchPendingBreakpointsOnce()
        }
    }

    fun createRewriteRule(req: CreateRewriteRuleRequest) {
        viewModelScope.launch {
            val res = apiClient.createRewriteRule(req)
            res.onSuccess {
                showMessage("已添加重写规则: ${it.name}")
                refreshRules()
            }.onFailure { err ->
                showMessage("添加规则失败: ${err.message}")
            }
        }
    }

    fun toggleRewriteRule(id: Long) {
        viewModelScope.launch {
            val res = apiClient.toggleRewriteRule(id)
            res.onSuccess { updated ->
                _uiState.update { s ->
                    s.copy(rewriteRules = s.rewriteRules.map { if (it.id == updated.id) updated else it })
                }
            }.onFailure { err ->
                showMessage("切换规则失败: ${err.message}")
            }
        }
    }

    fun deleteRewriteRule(id: Long) {
        viewModelScope.launch {
            val res = apiClient.deleteRewriteRule(id)
            res.onSuccess {
                _uiState.update { s ->
                    s.copy(rewriteRules = s.rewriteRules.filterNot { it.id == id })
                }
                showMessage("已删除重写规则")
            }.onFailure { err ->
                showMessage("删除规则失败: ${err.message}")
            }
        }
    }

    fun createBreakpointRule(req: CreateBreakpointRuleRequest) {
        viewModelScope.launch {
            val res = apiClient.createBreakpointRule(req)
            res.onSuccess {
                showMessage("已添加断点规则: ${it.name}")
                refreshRules()
            }.onFailure { err ->
                showMessage("添加断点规则失败: ${err.message}")
            }
        }
    }

    fun toggleBreakpointRule(id: Long) {
        viewModelScope.launch {
            val res = apiClient.toggleBreakpointRule(id)
            res.onSuccess { updated ->
                _uiState.update { s ->
                    s.copy(breakpointRules = s.breakpointRules.map { if (it.id == updated.id) updated else it })
                }
            }.onFailure { err ->
                showMessage("切换断点失败: ${err.message}")
            }
        }
    }

    fun deleteBreakpointRule(id: Long) {
        viewModelScope.launch {
            val res = apiClient.deleteBreakpointRule(id)
            res.onSuccess {
                _uiState.update { s ->
                    s.copy(breakpointRules = s.breakpointRules.filterNot { it.id == id })
                }
                showMessage("已删除断点规则")
            }.onFailure { err ->
                showMessage("删除断点失败: ${err.message}")
            }
        }
    }

    fun fetchPendingBreakpointsOnce() {
        viewModelScope.launch {
            val res = apiClient.getPendingBreakpoints()
            res.onSuccess { resp ->
                _uiState.update { it.copy(pendingBreakpoints = resp.pending) }
            }
        }
    }

    fun resolvePendingBreakpoint(
        id: Long,
        action: String,
        status: Int,
        headersText: String,
        bodyText: String
    ) {
        viewModelScope.launch {
            val headers = headersText.lines()
                .map { it.trim() }
                .filter { it.contains(":") }
                .map { line ->
                    val idx = line.indexOf(":")
                    listOf(line.substring(0, idx).trim(), line.substring(idx + 1).trim())
                }
            val req = ResolveBreakpointRequest(
                action = action,
                status = status,
                headers = headers,
                bodyText = bodyText
            )
            val res = apiClient.resolvePendingBreakpoint(id, req)
            res.onSuccess {
                _uiState.update { s ->
                    s.copy(pendingBreakpoints = s.pendingBreakpoints.filterNot { it.id == id })
                }
                showMessage(if (action == "abort") "已中止该断点请求" else "已放行该断点请求")
                fetchPendingBreakpointsOnce()
                fetchFlowsOnce()
            }.onFailure { err ->
                showMessage("处理断点失败: ${err.message}")
            }
        }
    }

    fun emergencyResetNetworkRules() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            stopPolling()
            CaptureForegroundService.stop(appContext)
            apiClient.stopCapture()
            val res = daemonController.emergencyResetNetworkRules()
            _uiState.update { it.copy(isBusy = false, isCapturing = false, pendingBreakpoints = emptyList()) }
            res.onSuccess { showMessage(it) }
                .onFailure { showMessage(it.message ?: "紧急重置失败") }
        }
    }

    override fun onCleared() {
        prefs.unregisterChangeListener(prefsChangeListener)
        bypassHotReloadJob?.cancel()
        stopPolling()
        super.onCleared()
    }
}
