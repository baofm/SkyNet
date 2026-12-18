package com.skynet.capture.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.skynet.capture.MainActivity
import com.skynet.capture.data.api.DaemonApiClient
import com.skynet.capture.data.model.CaptureStartRequest
import com.skynet.capture.data.model.FlowSummary
import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.prefs.SkyNetPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingWindowService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var apiClient: DaemonApiClient
    private lateinit var prefs: SkyNetPreferences

    private var rootView: View? = null
    private var isExpanded: Boolean = false
    private var isCapturing: Boolean = false
    private var isDaemonOnline: Boolean = false
    private var totalFlows: Int = 0
    private var latestFlows: List<FlowSummary> = emptyList()

    // View references for incremental UI updates
    private var pillStatusText: TextView? = null
    private var pillDotView: View? = null
    private var expandedStatusText: TextView? = null
    private var expandedToggleBtn: TextView? = null
    private var flowListContainer: LinearLayout? = null

    private var pollingJob: Job? = null

    companion object {
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _stateChangedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val stateChangedEvents: SharedFlow<Unit> = _stateChangedEvents.asSharedFlow()

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            context.startService(Intent(context, FloatingWindowService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingWindowService::class.java))
        }

        fun toggle(context: Context): Boolean {
            return if (_isRunning.value) {
                stop(context)
                false
            } else {
                start(context)
                true
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        apiClient = DaemonApiClient()
        prefs = SkyNetPreferences(applicationContext)

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(120)
        }

        _isRunning.value = true
        showCollapsedPill()
        startPolling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        pollingJob?.cancel()
        removeCurrentView()
        _isRunning.value = false
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = serviceScope.launch {
            while (isActive) {
                val healthRes = apiClient.getHealth()
                if (healthRes.isSuccess) {
                    val health = healthRes.getOrThrow()
                    isDaemonOnline = true
                    isCapturing = health.capturing
                    totalFlows = health.flowCount
                    val flowsRes = apiClient.getFlows(sinceId = 0L, limit = 8)
                    if (flowsRes.isSuccess) {
                        val resp = flowsRes.getOrThrow()
                        latestFlows = resp.flows.take(8)
                        totalFlows = resp.total
                    }
                } else {
                    isDaemonOnline = false
                    isCapturing = false
                    latestFlows = emptyList()
                }
                renderDynamicState()
                delay(1_200L)
            }
        }
    }

    private fun removeCurrentView() {
        rootView?.let { v ->
            try {
                windowManager.removeView(v)
            } catch (_: Exception) {
            }
        }
        rootView = null
        pillStatusText = null
        pillDotView = null
        expandedStatusText = null
        expandedToggleBtn = null
        flowListContainer = null
    }

    private fun showCollapsedPill() {
        isExpanded = false
        removeCurrentView()

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60F172A"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#38BDF8"))
            }
            elevation = dp(6).toFloat()
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#94A3B8"))
            }
        }
        pillDotView = dot

        val tv = TextView(this).apply {
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            text = "SkyNet · 待机 · 0"
        }
        pillStatusText = tv

        pill.addView(dot)
        pill.addView(tv)
        attachDragTouchListener(pill, onTap = { showExpandedCard() })

        layoutParams.width = WindowManager.LayoutParams.WRAP_CONTENT
        layoutParams.height = WindowManager.LayoutParams.WRAP_CONTENT
        try {
            windowManager.addView(pill, layoutParams)
            rootView = pill
            renderDynamicState()
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun showExpandedCard() {
        isExpanded = true
        removeCurrentView()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB0F172A"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            elevation = dp(8).toFloat()
        }

        // Header Row (Draggable)
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val statusTv = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = "SkyNet · 待机"
        }
        expandedStatusText = statusTv

        val minBtn = createChipButton("最小化", "#334155", "#E2E8F0") {
            showCollapsedPill()
        }
        val closeBtn = createChipButton("关闭", "#7F1D1D", "#FECACA") {
            stopSelf()
        }

        headerRow.addView(statusTv)
        headerRow.addView(minBtn)
        headerRow.addView(spaceView(dp(6)))
        headerRow.addView(closeBtn)
        attachDragTouchListener(headerRow, onTap = null)

        // Action Row
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            }
        }

        val toggleBtn = createChipButton("开始", "#0284C7", "#FFFFFF") {
            handleToggleCapture()
        }
        expandedToggleBtn = toggleBtn

        val clearBtn = createChipButton("删除本页", "#1E293B", "#CBD5E1") {}
        var pending: List<FlowRef>? = null
        val reset = Runnable {
            pending = null
            clearBtn.text = "删除本页"
        }
        clearBtn.setOnClickListener {
            clearBtn.removeCallbacks(reset)
            val rows = pending
            if (rows != null) {
                reset.run()
                handleClearFlows(rows)
            } else if (latestFlows.isNotEmpty()) {
                pending = latestFlows.map(::FlowRef)
                clearBtn.text = "确认删除 " + latestFlows.size + " 条"
                clearBtn.postDelayed(reset, 3500)
            }
        }

        val openAppBtn = createChipButton("打开应用", "#1E293B", "#38BDF8") {
            try {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
            } catch (_: Exception) {
            }
        }

        actionRow.addView(toggleBtn)
        actionRow.addView(spaceView(dp(6)))
        actionRow.addView(clearBtn)
        actionRow.addView(spaceView(dp(6)))
        actionRow.addView(openAppBtn)

        // Divider
        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                bottomMargin = dp(4)
            }
            setBackgroundColor(Color.parseColor("#334155"))
        }

        // Scrollable Live Flows List
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isVerticalScrollBarEnabled = false
        }
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        flowListContainer = listLayout
        scrollView.addView(listLayout)

        card.addView(headerRow)
        card.addView(actionRow)
        card.addView(divider)
        card.addView(scrollView)

        layoutParams.width = dp(306)
        layoutParams.height = dp(264)
        try {
            windowManager.addView(card, layoutParams)
            rootView = card
            renderDynamicState()
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun renderDynamicState() {
        val statusLabel = when {
            !isDaemonOnline -> "Daemon 离线"
            isCapturing -> "录制中 · $totalFlows"
            else -> "待机 · $totalFlows"
        }

        if (!isExpanded) {
            pillStatusText?.text = "SkyNet · $statusLabel"
            (pillDotView?.background as? GradientDrawable)?.setColor(
                when {
                    !isDaemonOnline -> Color.parseColor("#EF4444")
                    isCapturing -> Color.parseColor("#34D399")
                    else -> Color.parseColor("#94A3B8")
                }
            )
            return
        }

        expandedStatusText?.text = "SkyNet · $statusLabel"
        expandedToggleBtn?.apply {
            text = if (isCapturing) "停止" else "开始"
            (background as? GradientDrawable)?.setColor(
                if (isCapturing) Color.parseColor("#DC2626") else Color.parseColor("#059669")
            )
        }

        val container = flowListContainer ?: return
        container.removeAllViews()

        if (latestFlows.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = if (isCapturing) "等待实时网络请求..." else "暂无抓包记录"
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(4), dp(12), dp(4), dp(12))
            }
            container.addView(emptyTv)
            return
        }

        for (flow in latestFlows) {
            container.addView(buildFlowRow(flow))
        }
    }

    private fun buildFlowRow(flow: FlowSummary): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val methodTv = TextView(this).apply {
            text = flow.method.take(4).ifBlank { "?" }
            setTextColor(methodColor(flow.method))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(dp(36), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val statusTv = TextView(this).apply {
            text = if (!flow.error.isNullOrBlank() || flow.status == 0) "ERR" else flow.status.toString()
            setTextColor(statusColor(flow.status, flow.error))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(dp(30), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val hostPath = "${flow.host}${flow.path}".ifBlank { flow.url }
        val urlTv = TextView(this).apply {
            text = hostPath
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
        }

        val durTv = TextView(this).apply {
            text = "${flow.durationMs}ms"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
        }

        row.addView(methodTv)
        row.addView(statusTv)
        row.addView(urlTv)
        row.addView(durTv)
        return row
    }

    private fun handleToggleCapture() {
        serviceScope.launch {
            if (isCapturing) {
                val res = apiClient.stopCapture()
                if (res.isSuccess) {
                    isCapturing = false
                    CaptureForegroundService.stop(applicationContext)
                    _stateChangedEvents.tryEmit(Unit)
                    renderDynamicState()
                }
            } else {
                val mode = prefs.captureMode
                val uids = prefs.targetUids.toList().sorted()
                if (mode == "whitelist" && uids.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            applicationContext,
                            "白名单模式下尚未勾选应用，请先在 SkyNet 应用页选择目标应用",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }
                val req = CaptureStartRequest(
                    mode = mode,
                    targetUids = uids,
                    bypassHosts = prefs.bypassHosts,
                    blockQuic = prefs.blockQuic,
                    portMode = prefs.portMode,
                    customPorts = SkyNetPreferences.parsePorts(prefs.customPorts)
                )
                val res = apiClient.startCapture(req)
                res.onSuccess { resp ->
                    isCapturing = resp.capturing
                    if (resp.capturing) {
                        CaptureForegroundService.start(applicationContext, totalFlows)
                    }
                    _stateChangedEvents.tryEmit(Unit)
                    renderDynamicState()
                }.onFailure {
                    Toast.makeText(applicationContext, "启动抓包失败，请先启动 Daemon", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun handleClearFlows(rows: List<FlowRef>) {
        serviceScope.launch {
            val res = apiClient.removeFlows(rows)
            if (res.isSuccess) {
                latestFlows = latestFlows.filterNot { FlowRef(it) in rows }
                totalFlows = (totalFlows - rows.size).coerceAtLeast(0)
                _stateChangedEvents.tryEmit(Unit)
                renderDynamicState()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragTouchListener(view: View, onTap: (() -> Unit)?) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    layoutParams.x = initialX + dx
                    layoutParams.y = initialY + dy
                    rootView?.let { rv ->
                        try {
                            windowManager.updateViewLayout(rv, layoutParams)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && onTap != null) {
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun createChipButton(
        label: String,
        bgHex: String,
        fgHex: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(fgHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(6).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun spaceView(widthPx: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(widthPx, 1)
    }

    private fun methodColor(method: String): Int = when (method.uppercase()) {
        "GET" -> Color.parseColor("#38BDF8")
        "POST" -> Color.parseColor("#34D399")
        "PUT" -> Color.parseColor("#FBBF24")
        "DELETE" -> Color.parseColor("#F87171")
        else -> Color.parseColor("#94A3B8")
    }

    private fun statusColor(status: Int, error: String?): Int = when {
        !error.isNullOrBlank() || status == 0 -> Color.parseColor("#F87171")
        status in 200..299 -> Color.parseColor("#4ADE80")
        status in 300..399 -> Color.parseColor("#38BDF8")
        status in 400..499 -> Color.parseColor("#FBBF24")
        status >= 500 -> Color.parseColor("#F87171")
        else -> Color.parseColor("#94A3B8")
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
