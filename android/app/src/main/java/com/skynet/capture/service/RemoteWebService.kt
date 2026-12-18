package com.skynet.capture.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import com.skynet.capture.BuildConfig
import androidx.core.app.NotificationCompat
import com.skynet.capture.MainActivity
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.core.CaptureFilterState
import com.skynet.capture.core.ContentCategory
import com.skynet.capture.core.DaemonController
import com.skynet.capture.core.FlowFilterEngine
import com.skynet.capture.core.ProtocolFilter
import com.skynet.capture.data.api.DaemonApiClient
import com.skynet.capture.data.model.CaptureStartRequest
import com.skynet.capture.data.model.CreateBreakpointRuleRequest
import com.skynet.capture.data.model.CreateRewriteRuleRequest
import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowSummary
import com.skynet.capture.data.model.HealthResponse
import com.skynet.capture.data.model.ReplayRequest
import com.skynet.capture.data.model.ResolveBreakpointRequest
import com.skynet.capture.data.prefs.RemoteWebPreferences
import com.skynet.capture.data.prefs.SkyNetPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

data class RemoteWebStatus(
    val running: Boolean = false,
    val port: Int = RemoteWebService.PORT,
    val deviceId: String = "",
    val pairingCode: String = "",
    val addresses: List<String> = emptyList()
)

/**
 * LAN-only web console. The daemon remains bound to loopback; this service is
 * the only component exposed to the local network and requires a fresh pairing
 * code each time it starts.
 */
class RemoteWebService : Service() {
    companion object {
        const val PORT = 18082
        const val ACTION_START = "com.skynet.capture.action.START_REMOTE_WEB"
        const val ACTION_STOP = "com.skynet.capture.action.STOP_REMOTE_WEB"
        private const val CHANNEL_ID = "skynet_remote_web_channel"
        private const val NOTIFICATION_ID = 1002

        private val _status = MutableStateFlow(RemoteWebStatus())
        val status: StateFlow<RemoteWebStatus> = _status.asStateFlow()

        private val _stateChangedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val stateChangedEvents: SharedFlow<Unit> = _stateChangedEvents.asSharedFlow()

        internal fun notifyStateChanged() {
            _stateChangedEvents.tryEmit(Unit)
        }

        fun start(context: Context) {
            val intent = Intent(context, RemoteWebService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RemoteWebService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private lateinit var session: RemoteSession
    private lateinit var gateway: RemoteGateway

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val prefs = RemoteWebPreferences(this)
        val deviceName = prefs.deviceName.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}".trim() }
        if (prefs.deviceName.isBlank()) prefs.deviceName = deviceName
        session = RemoteSession(prefs.deviceId, deviceName)
        gateway = RemoteGateway(this, session)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServer()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        startServerIfNeeded()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?) = null

    override fun onDestroy() {
        stopServer()
        serviceScope.cancel()
        _status.value = RemoteWebStatus()
        super.onDestroy()
    }

    private fun startServerIfNeeded() {
        if (!running.compareAndSet(false, true)) return
        session.reset()
        val addresses = localAddresses()
        _status.value = RemoteWebStatus(true, PORT, session.deviceId, session.pairingCode, addresses)
        serviceScope.launch {
            try {
                val socket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), PORT), 64)
                }
                if (!running.get()) {
                    socket.close()
                    return@launch
                }
                serverSocket = socket
                while (running.get() && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    serviceScope.launch { handleClient(client) }
                }
            } catch (err: Exception) {
                running.set(false)
                _status.value = RemoteWebStatus()
                android.util.Log.e("SkyNetRemoteWeb", "LAN web server stopped", err)
            }
        }
    }

    private fun stopServer() {
        if (!running.getAndSet(false)) return
        session.invalidate()
        runCatching { serverSocket?.close() }
        serverSocket = null
        _status.value = RemoteWebStatus()
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { client ->
            runCatching {
                client.soTimeout = 15_000
                val request = readRequest(BufferedInputStream(client.getInputStream()))
                val response = gateway.handle(request)
                writeResponse(BufferedOutputStream(client.getOutputStream()), response)
            }.onFailure { err ->
                android.util.Log.d("SkyNetRemoteWeb", "request failed: ${err.message}")
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SkyNet LAN Web",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "SkyNet 桌面 Web 控制台"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, RemoteWebService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val address = localAddresses().firstOrNull()?.let { "http://$it:$PORT" } ?: "端口 $PORT"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle("SkyNet 桌面 Web 已开启")
            .setContentText("$address · 配对码 ${session.pairingCode}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stop)
            .build()
    }

    private fun localAddresses(): List<String> = buildList {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress) add(address.hostAddress)
                }
            }
        }
        if (isEmpty()) add("127.0.0.1")
    }.distinct()
}

private class RemoteSession(
    val deviceId: String,
    initialDeviceName: String
) {
    private val random = SecureRandom()
    @Volatile
    var deviceName: String = initialDeviceName
    @Volatile
    var pairingCode: String = ""
        private set
    private val tokens = CopyOnWriteArraySet<String>()

    fun reset() {
        pairingCode = (100000 + random.nextInt(900000)).toString()
        tokens.clear()
    }

    fun pair(code: String): String? {
        val currentCode = pairingCode
        if (currentCode.isEmpty() || !MessageDigest.isEqual(code.trim().toByteArray(), currentCode.toByteArray())) {
            return null
        }
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        val generated = bytes.joinToString("") { "%02x".format(Locale.US, it) }
        if (tokens.size >= 16) tokens.clear()
        tokens.add(generated)
        return generated
    }

    fun authorized(request: RemoteRequest): Boolean {
        val supplied = request.headers["authorization"]?.removePrefix("Bearer ")?.trim()
        if (supplied.isNullOrBlank()) return false
        val suppliedBytes = supplied.toByteArray()
        return tokens.any { MessageDigest.isEqual(suppliedBytes, it.toByteArray()) }
    }

    fun invalidate() {
        tokens.clear()
        pairingCode = ""
    }
}

private data class RemoteRequest(
    val method: String,
    val target: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: String
)

private data class RemoteResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray
) {
    companion object {
        fun json(status: Int, body: String) = RemoteResponse(
            status,
            "application/json; charset=utf-8",
            body.toByteArray(StandardCharsets.UTF_8)
        )

        fun text(status: Int, body: String, contentType: String) = RemoteResponse(
            status,
            contentType,
            body.toByteArray(StandardCharsets.UTF_8)
        )
    }
}

@Serializable
private data class DeviceResponse(
    val deviceId: String,
    val deviceName: String,
    val addresses: List<String>,
    val port: Int,
    val appVersion: String,
    val paired: Boolean,
    val pairingRequired: Boolean
)

@Serializable
private data class DeviceUpdateRequest(val deviceName: String = "")

@Serializable
private data class PairRequest(val code: String = "")

@Serializable
private data class PairResponse(
    val token: String,
    val deviceId: String,
    val deviceName: String,
    val addresses: List<String>,
    val port: Int
)

@Serializable
private data class RemoteCaptureConfig(
    val capturing: Boolean = false,
    val mode: String = "whitelist",
    val targetUids: List<Int> = emptyList(),
    val bypassHosts: List<String> = emptyList(),
    val blockQuic: Boolean = true,
    val portMode: String = "standard",
    val customPorts: List<Int> = listOf(80, 443, 8080, 8443),
    val flowCount: Int = 0,
    val pendingBreakpoints: Int = 0
)

@Serializable
private data class CaptureUpdateRequest(
    val mode: String? = null,
    val targetUids: List<Int>? = null,
    val bypassHosts: List<String>? = null,
    val blockQuic: Boolean? = null,
    val portMode: String? = null,
    val customPorts: List<Int>? = null,
    val capturing: Boolean? = null
)

@Serializable
private data class AppsResponse(val apps: List<RemoteApp>)

@Serializable
private data class RemoteApp(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSystem: Boolean
)

@Serializable
private data class AppSelectionRequest(
    val mode: String? = null,
    val targetUids: List<Int>? = null,
    val showSystemApps: Boolean? = null
)

@Serializable
private data class RemoteFlowFilterRequest(
    val query: String = "",
    val bodyQuery: String = "",
    val reqBodyQuery: String = "",
    val resBodyQuery: String = "",
    val headerQuery: String = "",
    val useRegex: Boolean = false,
    val invertMatch: Boolean = false,
    val hideAssets: Boolean = false,
    val onlyRewritten: Boolean = false,
    val methods: List<String> = emptyList(),
    val statusGroups: List<String> = emptyList(),
    val contentCategories: List<String> = emptyList(),
    val protocolFilter: String = ProtocolFilter.ALL.name,
    val minDurationMs: Long = 0L,
    val minResponseBytes: Long = 0L,
    val focusHosts: List<String> = emptyList(),
    val excludeHosts: List<String> = emptyList(),
    val selectedAppUids: List<Int> = emptyList()
)

@Serializable
private data class HostFacet(val host: String, val count: Int)

@Serializable
private data class AppFacet(val uid: Int, val appName: String, val count: Int)

@Serializable
private data class RemoteFlowFilterResponse(
    val flows: List<FlowSummary> = emptyList(),
    val total: Int = 0,
    val matched: Int = 0,
    val syntaxWarning: String? = null,
    val topHosts: List<HostFacet> = emptyList(),
    val capturedApps: List<AppFacet> = emptyList()
)

private class RemoteGateway(
    context: Context,
    private val session: RemoteSession
) {
    private val appContext = context.applicationContext
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }
    private val api = DaemonApiClient()
    private val daemon = DaemonController(appContext, api)
    private val prefs = SkyNetPreferences(appContext)
    private val remotePrefs = RemoteWebPreferences(appContext)
    private val apps = AppInfoCache(appContext)

    suspend fun handle(request: RemoteRequest): RemoteResponse {
        if (request.path == "/" || !request.path.startsWith("/remote-api/")) {
            return serveStatic(request.path)
        }
        if (request.method == "OPTIONS") return RemoteResponse(204, "text/plain", ByteArray(0))
        val isPublic = (request.path == "/remote-api/v1/device" && request.method == "GET") ||
            (request.path == "/remote-api/v1/pair" && request.method == "POST")
        if (!isPublic && !session.authorized(request)) return error(401, "需要先使用配对码连接此设备")

        return runCatching { dispatch(request) }.getOrElse { err ->
            error(500, err.message ?: "请求失败")
        }
    }

    private suspend fun dispatch(request: RemoteRequest): RemoteResponse {
        val path = request.path.removePrefix("/remote-api/v1")
        return when {
            path == "/device" && request.method == "GET" -> device(request)
            path == "/device" && request.method == "PUT" -> updateDevice(request)
            path == "/pair" && request.method == "POST" -> pair(request)
            path == "/capture" && request.method == "GET" -> captureConfig()
            path == "/capture" && request.method == "PUT" -> updateCapture(request)
            path == "/capture/start" && request.method == "POST" -> startCapture(request)
            path == "/capture/stop" && request.method == "POST" -> stopCapture()
            path == "/flows" && request.method == "GET" -> flows(request)
            path == "/flows/filter" && request.method == "POST" -> filterFlows(request)
            path == "/flows" && request.method == "DELETE" -> clearFlows()
            path == "/flows/remove" && request.method == "POST" -> removeFlows(request)
            path == "/flows/export/har" && request.method == "GET" -> exportHar(request)
            path == "/flows/export/har" && request.method == "POST" -> exportSelectedHar(request)
            path.startsWith("/flows/") && request.method == "GET" -> flowDetail(path)
            path == "/replay" && request.method == "POST" -> replay(request)
            path == "/rules/rewrite" && request.method == "GET" -> rewriteRules()
            path == "/rules/rewrite" && request.method == "POST" -> upsertRewrite(request)
            path.startsWith("/rules/rewrite/") && path.endsWith("/toggle") && request.method == "POST" ->
                toggleRewrite(path)
            path.startsWith("/rules/rewrite/") && request.method == "DELETE" -> deleteRewrite(path)
            path == "/breakpoints/rules" && request.method == "GET" -> breakpointRules()
            path == "/breakpoints/rules" && request.method == "POST" -> upsertBreakpoint(request)
            path.startsWith("/breakpoints/rules/") && path.endsWith("/toggle") && request.method == "POST" ->
                toggleBreakpoint(path)
            path.startsWith("/breakpoints/rules/") && request.method == "DELETE" -> deleteBreakpoint(path)
            path == "/breakpoints/pending" && request.method == "GET" -> pendingBreakpoints()
            path.startsWith("/breakpoints/pending/") && path.endsWith("/resolve") && request.method == "POST" ->
                resolveBreakpoint(path, request)
            path == "/apps" && request.method == "GET" -> listApps(request)
            path == "/apps/selection" && request.method == "PUT" -> updateAppSelection(request)
            path == "/filter-presets" && request.method == "GET" -> jsonOk(prefs.filterPresets)
            path == "/filter-presets" && request.method == "PUT" -> updateFilterPresets(request)
            path == "/remote/stop" && request.method == "POST" -> {
                appContext.startService(Intent(appContext, RemoteWebService::class.java).apply {
                    action = RemoteWebService.ACTION_STOP
                })
                jsonOk(mapOf("ok" to true))
            }
            else -> error(404, "接口不存在")
        }
    }

    private fun device(request: RemoteRequest): RemoteResponse = jsonOk(
        DeviceResponse(
            deviceId = session.deviceId,
            deviceName = session.deviceName,
            addresses = localAddresses(),
            port = RemoteWebService.PORT,
            appVersion = BuildConfig.VERSION_NAME,
            paired = session.authorized(request),
            pairingRequired = !session.authorized(request)
        )
    )

    private fun updateDevice(request: RemoteRequest): RemoteResponse {
        val input = decode<DeviceUpdateRequest>(request.body) ?: return error(400, "设备信息格式错误")
        val nextName = input.deviceName.trim().take(48)
        if (nextName.isEmpty()) return error(400, "设备名称不能为空")
        remotePrefs.deviceName = nextName
        session.deviceName = nextName
        return device(request)
    }

    private fun pair(request: RemoteRequest): RemoteResponse {
        val input = decode<PairRequest>(request.body) ?: return error(400, "配对码格式错误")
        val token = session.pair(input.code) ?: return error(401, "配对码错误或已失效")
        return jsonOk(
            PairResponse(
                token = token,
                deviceId = session.deviceId,
                deviceName = session.deviceName,
                addresses = localAddresses(),
                port = RemoteWebService.PORT
            )
        )
    }

    private suspend fun captureConfig(): RemoteResponse {
        val health = api.getHealth().getOrNull() ?: HealthResponse()
        return jsonOk(
            RemoteCaptureConfig(
                capturing = health.capturing,
                mode = prefs.captureMode,
                targetUids = prefs.targetUids.toList().sorted(),
                bypassHosts = prefs.bypassHosts,
                blockQuic = prefs.blockQuic,
                portMode = prefs.portMode,
                customPorts = SkyNetPreferences.parsePorts(prefs.customPorts),
                flowCount = health.flowCount,
                pendingBreakpoints = health.pendingBreakpoints
            )
        )
    }

    private suspend fun updateCapture(request: RemoteRequest): RemoteResponse {
        val update = decode<CaptureUpdateRequest>(request.body) ?: return error(400, "抓包配置格式错误")
        applyCapturePreferences(update)
        val health = api.getHealth().getOrNull()
        val shouldCapture = update.capturing ?: (health?.capturing == true)
        if (shouldCapture) {
            val result = startDaemonAndCapture()
            if (result.isFailure) return error(503, result.exceptionOrNull()?.message ?: "无法启动抓包")
        } else if (update.capturing == false && health?.capturing == true) {
            api.stopCapture().getOrElse { return error(503, it.message ?: "无法停止抓包") }
            runCatching { CaptureForegroundService.stop(appContext) }
        }
        RemoteWebService.notifyStateChanged()
        return captureConfig()
    }

    private suspend fun startCapture(request: RemoteRequest): RemoteResponse {
        decode<CaptureUpdateRequest>(request.body)?.let { applyCapturePreferences(it) }
        val result = startDaemonAndCapture()
        if (result.isFailure) return error(503, result.exceptionOrNull()?.message ?: "无法启动抓包")
        RemoteWebService.notifyStateChanged()
        return captureConfig()
    }

    private suspend fun startDaemonAndCapture(): Result<Unit> {
        if (prefs.captureMode == "whitelist" && prefs.targetUids.isEmpty()) {
            return Result.failure(IllegalStateException("白名单模式下请先在应用页选择至少一个目标应用"))
        }
        if (api.getHealth().isFailure) {
            daemon.startDaemon().onFailure { return Result.failure(it) }
        }
        val req = CaptureStartRequest(
            mode = prefs.captureMode,
            targetUids = prefs.targetUids.toList().sorted(),
            bypassHosts = prefs.bypassHosts,
            blockQuic = prefs.blockQuic,
            portMode = prefs.portMode,
            customPorts = SkyNetPreferences.parsePorts(prefs.customPorts)
        )
        return api.startCapture(req).map { resp ->
            if (resp.capturing) {
                val flowCount = api.getHealth().getOrNull()?.flowCount ?: 0
                runCatching { CaptureForegroundService.start(appContext, flowCount) }
            }
            Unit
        }
    }

    private suspend fun stopCapture(): RemoteResponse =
        api.stopCapture().fold({
            runCatching { CaptureForegroundService.stop(appContext) }
            RemoteWebService.notifyStateChanged()
            captureConfig()
        }, { error(503, it.message ?: "无法停止抓包") })

    private fun applyCapturePreferences(update: CaptureUpdateRequest) {
        update.mode?.trim()?.lowercase()?.takeIf { it in setOf("whitelist", "blacklist", "all") }?.let {
            prefs.captureMode = it
        }
        update.targetUids?.let { prefs.targetUids = it.filter { uid -> uid >= 0 }.toSet() }
        update.bypassHosts?.let { prefs.bypassHosts = it.map(String::trim).filter(String::isNotEmpty).distinct() }
        update.blockQuic?.let { prefs.blockQuic = it }
        update.portMode?.trim()?.lowercase()?.takeIf { it in setOf("standard", "custom", "all") }?.let {
            prefs.portMode = it
        }
        update.customPorts?.let { ports ->
            val normalized = ports.filter { it in 1..65535 }.distinct()
            if (normalized.isNotEmpty()) prefs.customPorts = normalized.joinToString(",")
        }
    }

    private suspend fun flows(request: RemoteRequest): RemoteResponse {
        val result = api.getFlows(
            sinceId = request.query["since_id"]?.toLongOrNull() ?: 0L,
            limit = request.query["limit"]?.toIntOrNull() ?: 200,
            query = request.query["q"].orEmpty(),
            method = request.query["method"].orEmpty(),
            statusGroup = request.query["status_group"].orEmpty(),
            uid = request.query["uid"]?.toIntOrNull(),
            bodyQuery = request.query["body_q"].orEmpty(),
            reqBodyQuery = request.query["req_body_q"].orEmpty(),
            resBodyQuery = request.query["res_body_q"].orEmpty(),
            headerQuery = request.query["header_q"].orEmpty(),
            reqHeaderQuery = request.query["req_header_q"].orEmpty(),
            resHeaderQuery = request.query["res_header_q"].orEmpty()
        )
        return result.fold({ jsonOk(it) }, { error(503, it.message ?: "无法读取流量") })
    }

    private suspend fun clearFlows(): RemoteResponse =
        api.clearFlows().fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(503, it.message ?: "无法清空流量") })

    private suspend fun removeFlows(request: RemoteRequest): RemoteResponse {
        val refs = decode<List<FlowRef>>(request.body) ?: return error(400, "记录选择格式错误")
        return api.removeFlows(refs).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(409, it.message ?: "记录已发生变化") })
    }

    private suspend fun flowDetail(path: String): RemoteResponse {
        val id = path.substringAfterLast('/').toLongOrNull() ?: return error(400, "记录 ID 错误")
        return api.getFlowDetail(id).fold({ jsonOk(it) }, { error(404, it.message ?: "记录不存在") })
    }

    private suspend fun filterFlows(request: RemoteRequest): RemoteResponse {
        val req = decode<RemoteFlowFilterRequest>(request.body) ?: RemoteFlowFilterRequest()
        val filterState = CaptureFilterState(
            query = req.query,
            bodyQuery = req.bodyQuery,
            reqBodyQuery = req.reqBodyQuery,
            resBodyQuery = req.resBodyQuery,
            headerQuery = req.headerQuery,
            useRegex = req.useRegex,
            invertMatch = req.invertMatch,
            hideAssets = req.hideAssets,
            onlyRewritten = req.onlyRewritten,
            methods = req.methods.map { it.uppercase(Locale.US) }.filter { it.isNotBlank() }.toSet(),
            statusGroups = req.statusGroups.map { it.lowercase(Locale.US) }.filter { it.isNotBlank() }.toSet(),
            contentCategories = req.contentCategories.mapNotNull {
                runCatching { ContentCategory.valueOf(it) }.getOrNull()
            }.toSet(),
            protocolFilter = runCatching { ProtocolFilter.valueOf(req.protocolFilter) }
                .getOrDefault(ProtocolFilter.ALL),
            minDurationMs = req.minDurationMs.coerceAtLeast(0L),
            minResponseBytes = req.minResponseBytes.coerceAtLeast(0L),
            focusHosts = req.focusHosts.map(String::trim).filter(String::isNotEmpty).toSet(),
            excludeHosts = req.excludeHosts.map(String::trim).filter(String::isNotEmpty).toSet(),
            selectedAppUids = req.selectedAppUids.toSet()
        )

        val plan = FlowFilterEngine.prepare(filterState)
        val viewRes = api.getFlowView(plan.terms)
        if (viewRes.isFailure) {
            val err = viewRes.exceptionOrNull()?.message.orEmpty()
            val status = if (err.startsWith("HTTP 400")) 400 else 503
            val msg = if (err.startsWith("HTTP 400")) err.substringAfter(": ", err) else "无法读取流量"
            return error(status, msg)
        }
        val allFlows = viewRes.getOrThrow().flows
        val eval = plan.evaluate(allFlows, apps::getAppInfoForUid)

        val topHosts = allFlows
            .asSequence()
            .filter { it.host.isNotBlank() }
            .groupingBy { it.host }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(24)
            .map { HostFacet(it.key, it.value) }

        val capturedApps = allFlows
            .asSequence()
            .filter { it.uid >= 0 }
            .groupingBy { it.uid }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { (uid, count) ->
                val info = apps.getAppInfoForUid(uid)
                AppFacet(uid, info.appName, count)
            }

        return jsonOk(
            RemoteFlowFilterResponse(
                flows = eval.flows,
                total = allFlows.size,
                matched = eval.flows.size,
                syntaxWarning = eval.syntaxWarning,
                topHosts = topHosts,
                capturedApps = capturedApps
            )
        )
    }

    private suspend fun exportHar(request: RemoteRequest): RemoteResponse {
        val redact = request.query["redact"]?.equals("true", true) == true
        return api.exportAllHar(redact).fold(
            { RemoteResponse.text(200, it, "application/json; charset=utf-8") },
            { error(503, it.message ?: "无法导出 HAR") }
        )
    }

    private suspend fun exportSelectedHar(request: RemoteRequest): RemoteResponse {
        val redact = request.query["redact"]?.equals("true", true) == true
        val refs = decode<List<FlowRef>>(request.body) ?: return error(400, "导出记录格式错误")
        return api.exportHar(refs, redact).fold(
            { RemoteResponse.text(200, it, "application/json; charset=utf-8") },
            { error(503, it.message ?: "无法导出 HAR") }
        )
    }

    private suspend fun replay(request: RemoteRequest): RemoteResponse {
        val body = decode<ReplayRequest>(request.body) ?: return error(400, "重放请求格式错误")
        return api.replay(body).fold({ jsonOk(it) }, { error(503, it.message ?: "重放失败") })
    }

    private suspend fun rewriteRules(): RemoteResponse =
        api.getRewriteRules().fold({ jsonOk(it) }, { error(503, it.message ?: "无法读取规则") })

    private suspend fun upsertRewrite(request: RemoteRequest): RemoteResponse {
        val body = decode<CreateRewriteRuleRequest>(request.body) ?: return error(400, "重写规则格式错误")
        return api.createRewriteRule(body).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(400, it.message ?: "保存规则失败") })
    }

    private suspend fun toggleRewrite(path: String): RemoteResponse {
        val id = path.substringAfter("/rules/rewrite/").substringBefore('/').toLongOrNull()
            ?: return error(400, "规则 ID 错误")
        return api.toggleRewriteRule(id).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(404, it.message ?: "规则不存在") })
    }

    private suspend fun deleteRewrite(path: String): RemoteResponse {
        val id = path.substringAfterLast('/').toLongOrNull() ?: return error(400, "规则 ID 错误")
        return api.deleteRewriteRule(id).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(404, it.message ?: "规则不存在") })
    }

    private suspend fun breakpointRules(): RemoteResponse =
        api.getBreakpointRules().fold({ jsonOk(it) }, { error(503, it.message ?: "无法读取断点规则") })

    private suspend fun upsertBreakpoint(request: RemoteRequest): RemoteResponse {
        val body = decode<CreateBreakpointRuleRequest>(request.body) ?: return error(400, "断点规则格式错误")
        return api.createBreakpointRule(body).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(400, it.message ?: "保存断点规则失败") })
    }

    private suspend fun toggleBreakpoint(path: String): RemoteResponse {
        val id = path.substringAfter("/breakpoints/rules/").substringBefore('/').toLongOrNull()
            ?: return error(400, "断点规则 ID 错误")
        return api.toggleBreakpointRule(id).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(404, it.message ?: "断点规则不存在") })
    }

    private suspend fun deleteBreakpoint(path: String): RemoteResponse {
        val id = path.substringAfterLast('/').toLongOrNull() ?: return error(400, "断点规则 ID 错误")
        return api.deleteBreakpointRule(id).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(404, it.message ?: "断点规则不存在") })
    }

    private suspend fun pendingBreakpoints(): RemoteResponse =
        api.getPendingBreakpoints().fold({ jsonOk(it) }, { error(503, it.message ?: "无法读取待处理断点") })

    private suspend fun resolveBreakpoint(path: String, request: RemoteRequest): RemoteResponse {
        val id = path.substringAfter("/breakpoints/pending/").substringBefore('/').toLongOrNull()
            ?: return error(400, "断点 ID 错误")
        val body = decode<ResolveBreakpointRequest>(request.body) ?: return error(400, "断点处理格式错误")
        return api.resolvePendingBreakpoint(id, body).fold({
            RemoteWebService.notifyStateChanged()
            jsonOk(it)
        }, { error(404, it.message ?: "断点不存在") })
    }

    private suspend fun listApps(request: RemoteRequest): RemoteResponse {
        val includeSystem = request.query["include_system"]?.equals("true", true) ?: prefs.showSystemApps
        val list = apps.loadInstalledApps(includeSystem).map {
            RemoteApp(it.uid, it.packageName, it.appName, it.isSystem)
        }
        return jsonOk(AppsResponse(list))
    }

    private suspend fun updateAppSelection(request: RemoteRequest): RemoteResponse {
        val update = decode<AppSelectionRequest>(request.body) ?: return error(400, "应用配置格式错误")
        update.mode?.trim()?.lowercase()?.takeIf { it in setOf("whitelist", "blacklist", "all") }?.let {
            prefs.captureMode = it
        }
        update.targetUids?.let { prefs.targetUids = it.filter { uid -> uid >= 0 }.toSet() }
        update.showSystemApps?.let { prefs.showSystemApps = it }
        if (api.getHealth().getOrNull()?.capturing == true) {
            startDaemonAndCapture().getOrElse { return error(503, it.message ?: "应用配置热更新失败") }
        }
        RemoteWebService.notifyStateChanged()
        return captureConfig()
    }

    private fun updateFilterPresets(request: RemoteRequest): RemoteResponse {
        val value = decode<List<com.skynet.capture.core.FilterPreset>>(request.body)
            ?: return error(400, "过滤预设格式错误")
        prefs.filterPresets = value
        return jsonOk(value)
    }

    private inline fun <reified T> jsonOk(value: T): RemoteResponse = RemoteResponse.json(200, json.encodeToString(value))

    private inline fun <reified T> decode(body: String): T? = runCatching { json.decodeFromString<T>(body) }.getOrNull()

    private fun error(status: Int, message: String): RemoteResponse =
        RemoteResponse.json(status, json.encodeToString(mapOf("error" to message)))

    private fun serveStatic(path: String): RemoteResponse {
        val asset = when {
            path == "/" || path.isBlank() -> "remote-web/index.html"
            path.startsWith("/assets/") && !path.contains("..") -> "remote-web$path"
            path == "/favicon.ico" -> "remote-web/favicon.ico"
            else -> "remote-web/index.html"
        }
        return try {
            val bytes = appContext.assets.open(asset).use { it.readBytes() }
            RemoteResponse(200, mimeType(asset), bytes)
        } catch (_: IOException) {
            RemoteResponse.text(404, "Not found", "text/plain; charset=utf-8")
        }
    }

    private fun mimeType(asset: String): String = when {
        asset.endsWith(".html") -> "text/html; charset=utf-8"
        asset.endsWith(".js") -> "text/javascript; charset=utf-8"
        asset.endsWith(".css") -> "text/css; charset=utf-8"
        asset.endsWith(".json") -> "application/json; charset=utf-8"
        asset.endsWith(".svg") -> "image/svg+xml"
        else -> "application/octet-stream"
    }

    private fun localAddresses(): List<String> = buildList {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress) add(address.hostAddress)
                }
            }
        }
        if (isEmpty()) add("127.0.0.1")
    }.distinct()
}

private fun readRequest(input: BufferedInputStream): RemoteRequest {
    val headerBytes = ByteArrayOutputStream()
    var matched = 0
    while (headerBytes.size() < 64 * 1024) {
        val value = input.read()
        if (value < 0) throw IOException("连接已关闭")
        headerBytes.write(value)
        matched = when {
            matched == 0 && value == '\r'.code -> 1
            matched == 1 && value == '\n'.code -> 2
            matched == 2 && value == '\r'.code -> 3
            matched == 3 && value == '\n'.code -> 4
            value == '\r'.code -> 1
            else -> 0
        }
        if (matched == 4) break
    }
    if (matched != 4) throw IOException("请求头过大或格式错误")
    val headerText = headerBytes.toByteArray().toString(StandardCharsets.ISO_8859_1)
    val lines = headerText.substring(0, headerText.length - 4).split("\r\n")
    val first = lines.firstOrNull()?.split(' ', limit = 3) ?: throw IOException("请求行错误")
    if (first.size < 2) throw IOException("请求行错误")
    val headers = lines.drop(1).mapNotNull { line ->
        val index = line.indexOf(':')
        if (index <= 0) null else line.substring(0, index).trim().lowercase() to line.substring(index + 1).trim()
    }.toMap()
    val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 2 * 1024 * 1024) ?: 0
    val bodyBytes = ByteArray(length)
    var bodyOffset = 0
    while (bodyOffset < length) {
        val count = input.read(bodyBytes, bodyOffset, length - bodyOffset)
        if (count < 0) throw IOException("请求体未完整接收")
        bodyOffset += count
    }
    val target = first[1]
    val uri = runCatching { URI(target) }.getOrNull()
    val path = uri?.path?.ifBlank { "/" } ?: target.substringBefore('?')
    val query = (uri?.rawQuery ?: target.substringAfter('?', "")).split('&')
        .filter { it.isNotBlank() }
        .associate { pair ->
            val index = pair.indexOf('=')
            val key = if (index < 0) pair else pair.substring(0, index)
            val value = if (index < 0) "" else pair.substring(index + 1)
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
    return RemoteRequest(first[0].uppercase(), target, path, query, headers, bodyBytes.toString(StandardCharsets.UTF_8))
}

private fun writeResponse(output: BufferedOutputStream, response: RemoteResponse) {
    val reason = when (response.status) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        409 -> "Conflict"
        503 -> "Service Unavailable"
        else -> "Internal Server Error"
    }
    val head = buildString {
        append("HTTP/1.1 ${response.status} $reason\r\n")
        append("Content-Type: ${response.contentType}\r\n")
        append("Content-Length: ${response.body.size}\r\n")
        append("Cache-Control: no-store\r\n")
        append("Access-Control-Allow-Origin: *\r\n")
        append("Access-Control-Allow-Headers: Authorization, Content-Type\r\n")
        append("Access-Control-Allow-Methods: GET, POST, PUT, DELETE, OPTIONS\r\n")
        append("Access-Control-Allow-Private-Network: true\r\n")
        append("Access-Control-Max-Age: 600\r\n")
        append("Connection: close\r\n\r\n")
    }
    output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
    output.write(response.body)
    output.flush()
}
