package com.skynet.capture.ui

import android.app.Application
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
import com.skynet.capture.core.DaemonController
import com.skynet.capture.core.RootManager
import com.skynet.capture.data.api.DaemonApiClient
import com.skynet.capture.data.model.BreakpointRule
import com.skynet.capture.data.model.CaInfo
import com.skynet.capture.data.model.CaptureStartRequest
import com.skynet.capture.data.model.CreateBreakpointRuleRequest
import com.skynet.capture.data.model.CreateRewriteRuleRequest
import com.skynet.capture.data.model.FlowDetail
import com.skynet.capture.data.model.FlowSummary
import com.skynet.capture.data.model.HealthResponse
import com.skynet.capture.data.model.PendingBreakpoint
import com.skynet.capture.data.model.ReplayRequest
import com.skynet.capture.data.model.ReplayResponse
import com.skynet.capture.data.model.ResolveBreakpointRequest
import com.skynet.capture.data.model.RewriteRule
import com.skynet.capture.data.prefs.SkyNetPreferences
import com.skynet.capture.service.CaptureForegroundService
import com.skynet.capture.service.FloatingWindowService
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
    val flows: List<FlowSummary> = emptyList(),
    val totalFlows: Int = 0,
    val searchQuery: String = "",
    val selectedMethod: String = "ALL", // ALL, GET, POST
    val selectedStatusGroup: String = "ALL", // ALL, 2xx, 4xx, 5xx, err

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

    // v1.1 Rules & Breakpoints
    val rewriteRules: List<RewriteRule> = emptyList(),
    val breakpointRules: List<BreakpointRule> = emptyList(),
    val pendingBreakpoints: List<PendingBreakpoint> = emptyList(),

    // Floating Window
    val isFloatingWindowRunning: Boolean = false,

    // Transient feedback
    val snackbarMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val apiClient = DaemonApiClient()
    val daemonController = DaemonController(appContext, apiClient)
    val appInfoCache = AppInfoCache(appContext)
    private val prefs = SkyNetPreferences(appContext)

    private val _uiState = MutableStateFlow(
        SkyNetUiState(
            isLsposedActive = HookStatus.isModuleActive(),
            daemonBinaryPath = daemonController.resolveDaemonBinaryPath(),
            showSystemApps = prefs.showSystemApps,
            captureMode = prefs.captureMode,
            selectedUids = prefs.targetUids,
            bypassHostsText = prefs.bypassHosts.joinToString("\n"),
            blockQuic = prefs.blockQuic,
            portMode = prefs.portMode,
            customPortsText = prefs.customPorts,
            isFloatingWindowRunning = FloatingWindowService.isRunning.value
        )
    )
    val uiState: StateFlow<SkyNetUiState> = _uiState.asStateFlow()

    private var pollingJob: Job? = null
    private var bypassHotReloadJob: Job? = null

    init {
        refreshEnvironmentStatus()
        loadInstalledApps()
        observeServiceStopRequests()
        observeFloatingWindowState()
    }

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
            val rootOk = RootManager.isRootAvailable()
            val lsposedOk = HookStatus.isModuleActive()
            _uiState.update {
                it.copy(
                    isRootAvailable = rootOk,
                    isLsposedActive = lsposedOk,
                    daemonBinaryPath = daemonController.resolveDaemonBinaryPath()
                )
            }
            refreshDaemonHealth()
        }
    }

    fun refreshDaemonHealth() {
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
                    CaptureForegroundService.start(appContext, h.flowCount)
                } else {
                    stopPolling()
                    _uiState.update { it.copy(pendingBreakpoints = emptyList()) }
                }
                refreshCaInfo()
                fetchFlowsOnce()
                refreshRules()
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
        return CaptureStartRequest(
            mode = state.captureMode,
            targetUids = state.selectedUids.toList().sorted(),
            bypassHosts = bypassList,
            blockQuic = state.blockQuic,
            portMode = state.portMode,
            customPorts = customPorts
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
        viewModelScope.launch {
            val s = _uiState.value
            val methodParam = if (s.selectedMethod == "ALL") "" else s.selectedMethod
            val statusParam = if (s.selectedStatusGroup == "ALL") "" else s.selectedStatusGroup
            val res = apiClient.getFlows(
                sinceId = 0L,
                limit = 200,
                query = s.searchQuery,
                method = methodParam,
                statusGroup = statusParam
            )
            res.onSuccess { data ->
                _uiState.update {
                    it.copy(
                        isDaemonOnline = true,
                        flows = data.flows,
                        totalFlows = data.total
                    )
                }
                if (_uiState.value.isCapturing) {
                    CaptureForegroundService.updateCount(appContext, data.total)
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        fetchFlowsOnce()
    }

    fun updateMethodFilter(method: String) {
        _uiState.update { it.copy(selectedMethod = method) }
        fetchFlowsOnce()
    }

    fun updateStatusFilter(statusGroup: String) {
        _uiState.update { it.copy(selectedStatusGroup = statusGroup) }
        fetchFlowsOnce()
    }

    fun clearFlows() {
        viewModelScope.launch {
            val res = apiClient.clearFlows()
            res.onSuccess {
                _uiState.update { s -> s.copy(flows = emptyList(), totalFlows = 0) }
                if (_uiState.value.isCapturing) {
                    CaptureForegroundService.updateCount(appContext, 0)
                }
                showMessage("已清空 ${it.cleared} 条抓包记录")
            }.onFailure { err ->
                showMessage("清空失败: ${err.message}")
            }
        }
    }

    fun exportHar(onShareUriReady: (Intent) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = apiClient.exportHar()
            _uiState.update { it.copy(isBusy = false) }
            res.onSuccess { harJson ->
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fileName = "skynet_$timestamp.har"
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
                showMessage("导出 HAR 失败: ${err.message}")
            }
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

    fun loadInstalledApps() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingApps = true) }
            val apps = appInfoCache.loadInstalledApps(_uiState.value.showSystemApps)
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
        bypassHotReloadJob?.cancel()
        stopPolling()
        super.onCleared()
    }
}
