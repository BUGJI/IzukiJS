package com.benton.izukijs.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.benton.izukijs.IzukiApp
import com.benton.izukijs.R
import com.benton.izukijs.core.navigation.AppRoutes
import com.benton.izukijs.core.overlay.OverlayBoundsTracker
import com.benton.izukijs.core.overlay.OverlayCoordinator
import com.benton.izukijs.core.log.LogEntry
import com.benton.izukijs.notification.NotificationIntents
import com.benton.izukijs.core.log.LogLevel
import com.benton.izukijs.core.perf.PerfMetrics
import com.benton.izukijs.core.runtime.RunControl
import com.benton.izukijs.developer.DeveloperTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 脚本日志悬浮窗。脚本运行时自动显示，默认展示 INFO 及以上级别的日志，
 * 提供最小化、停止脚本与关闭窗口按钮；停止脚本后悬浮窗保持显示，需手动关闭。
 *
 * 脚本进行任何截图或触摸注入（点击 / 长按 / 滑动 / 手势）时，会通过 [OverlayCoordinator]
 * 临时隐藏自身，避免被截入画面或拦截点击。
 */
class FloatingWindowService : android.app.Service() {

    private lateinit var windowManager: WindowManager
    private var rootView: View? = null
    private var bodyView: View? = null
    private var statusView: TextView? = null
    private var logView: TextView? = null
    private var scrollView: ScrollView? = null
    private var minimizeButton: TextView? = null
    private lateinit var params: WindowManager.LayoutParams

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 是否已折叠日志区域。 */
    private var minimized = false

    private val executionManager: RunControl
        get() = (application as IzukiApp).container.runControl

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val renderDate = Date()

    private var latestEntries: List<LogEntry> = emptyList()
    private var lastRenderedId = -1L
    private var lastRenderAt = 0L
    private var renderScheduled = false

    private val renderTick = object : Runnable {
        override fun run() {
            renderScheduled = false
            if (minimized || rootView?.visibility != View.VISIBLE) return
            renderLogs(latestEntries)
        }
    }

    private val overlayListener = object : OverlayCoordinator.Listener {
        override fun hide() {
            mainHandler.post { rootView?.visibility = View.INVISIBLE }
        }

        override fun show() {
            mainHandler.post {
                rootView?.visibility = View.VISIBLE
                scheduleRender()
            }
        }

        override fun awaitHidden(timeoutMs: Long) {
            rootView?.let { OverlayCoordinator.awaitViewHidden(it, timeoutMs) }
        }

        override fun overlayBounds(): List<Rect> = boundsTracker?.bounds().orEmpty()
    }

    /** 「截图时保留悬浮窗」模式下提供悬浮条的屏幕范围。 */
    @Volatile
    private var boundsTracker: OverlayBoundsTracker? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Android 12+ 要求 startForegroundService() 启动后必须在约 5 秒内调用 startForeground()，
        // 否则进程会被判定超时并崩溃。因此先无条件进入前台，再判断悬浮窗权限。
        createChannel()
        startForegroundInternal()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        isActive = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showPanel()
        observeState()
        observeLogs()
        OverlayCoordinator.register(overlayListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.hasExtra(EXTRA_COLLAPSED) == true) {
            setMinimized(intent.getBooleanExtra(EXTRA_COLLAPSED, false))
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 旋转后屏幕可用范围变化，重新约束悬浮条位置，避免拖到屏幕外后找不回来。
        val view = rootView
        if (view != null) view.post { clampToScreen() } else clampToScreen()
    }

    override fun onDestroy() {
        isActive = false
        OverlayCoordinator.unregister(overlayListener)
        boundsTracker?.stop()
        boundsTracker = null
        mainHandler.removeCallbacks(renderTick)
        scope.cancel()
        rootView?.let { runCatching { windowManager.removeView(it) } }
        rootView = null
        super.onDestroy()
    }

    private fun clampToScreen() {
        val view = rootView ?: return
        if (!::params.isInitialized) return
        val metrics = resources.displayMetrics
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) return
        params.x = params.x.coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun showPanel() {
        val density = resources.displayMetrics.density
        val panelWidth = (resources.displayMetrics.widthPixels * 0.8f).toInt()

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 200
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 12, 24, 12)
            background = GradientDrawable().apply {
                cornerRadius = 32f
                setColor(getColor(R.color.overlay_surface))
                setStroke(1, getColor(R.color.overlay_stroke))
            }
            elevation = 8f
        }

        val status = TextView(this).apply {
            text = getString(R.string.floating_status_ready)
            setTextColor(getColor(R.color.overlay_text_muted))
            textSize = 14f
            setPadding(4, 8, 16, 8)
            maxLines = 1
        }
        statusView = status

        val minimize = TextView(this).apply {
            text = "—"
            setTextColor(getColor(R.color.overlay_text_primary))
            contentDescription = getString(R.string.floating_collapse)
            textSize = 18f
            setPadding(20, 8, 20, 8)
            setOnClickListener { setMinimized(!minimized) }
        }
        minimizeButton = minimize

        val stop = TextView(this).apply {
            text = "■"
            setTextColor(getColor(R.color.overlay_error))
            contentDescription = getString(R.string.floating_stop)
            textSize = 14f
            setPadding(20, 8, 4, 8)
            setOnClickListener { executionManager.requestStop() }
        }

        val close = TextView(this).apply {
            text = "✕"
            setTextColor(getColor(R.color.overlay_text_primary))
            contentDescription = getString(R.string.floating_close)
            textSize = 14f
            setPadding(20, 8, 4, 8)
            setOnClickListener { stopSelf() }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(status)
            addView(minimize)
            addView(stop)
            addView(close)
        }
        root.addView(header)

        val log = TextView(this).apply {
            setTextColor(getColor(R.color.overlay_text_secondary))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            text = getString(R.string.floating_waiting_log)
        }
        logView = log

        val scroll = ScrollView(this).apply {
            setPadding(0, 12, 0, 0)
            addView(log)
        }
        scrollView = scroll
        bodyView = scroll
        root.addView(
            scroll,
            LinearLayout.LayoutParams(panelWidth, (160 * density).toInt()),
        )

        attachDrag(root, status)

        rootView = root
        boundsTracker = OverlayBoundsTracker(root).also { it.start() }
        runCatching { windowManager.addView(root, params) }
    }

    private fun attachDrag(container: LinearLayout, handle: View) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val metrics = resources.displayMetrics
                    val width = container.width.takeIf { it > 0 } ?: 0
                    val height = container.height.takeIf { it > 0 } ?: 0
                    params.x = (startX + (event.rawX - touchX).toInt())
                        .coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
                    params.y = (startY + (event.rawY - touchY).toInt())
                        .coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }

                else -> false
            }
        }
    }

    private fun setMinimized(value: Boolean) {
        minimized = value
        bodyView?.visibility = if (value) View.GONE else View.VISIBLE
        minimizeButton?.apply {
            text = if (value) "▢" else "—"
            contentDescription = getString(
                if (value) R.string.floating_expand else R.string.floating_collapse,
            )
        }
        if (!value) {
            // 折叠期间跳过渲染，展开时补一次全量绘制。
            lastRenderedId = -1L
            scheduleRender()
        }
    }

    private fun observeState() {
        scope.launch {
            combine(executionManager.running, executionManager.runningScript) { running, name ->
                running to name
            }.collectLatest { (running, name) ->
                val status = statusView ?: return@collectLatest
                if (running) {
                    status.text = name?.takeIf { it.isNotBlank() }?.let { "● $it" }
                        ?: getString(R.string.floating_status_running)
                    status.setTextColor(getColor(R.color.overlay_success))
                } else {
                    status.text = getString(R.string.floating_status_ready)
                    status.setTextColor(getColor(R.color.overlay_text_muted))
                }
            }
        }
    }

    private fun observeLogs() {
        scope.launch {
            (application as IzukiApp).container.logBus.entries.collectLatest { entries ->
                latestEntries = entries
                scheduleRender()
            }
        }
    }

    /**
     * 节流渲染：日志可达每秒数十条，原先每条都全量重建 200 行 Spannable 会明显卡主线程。
     * 这里按开发者选项的刷新间隔绘制一次；折叠 / 悬浮窗被截图临时隐藏时直接跳过。
     */
    private fun scheduleRender() {
        if (minimized || rootView?.visibility != View.VISIBLE) return
        if (renderScheduled) return
        val interval = DeveloperTuning.current.floatingWindowRefreshMs.toLong()
        val wait = (interval - (android.os.SystemClock.elapsedRealtime() - lastRenderAt))
            .coerceAtLeast(0L)
        renderScheduled = true
        mainHandler.postDelayed(renderTick, wait)
    }

    private fun renderLogs(entries: List<LogEntry>) {
        val view = logView ?: return
        val lastId = entries.lastOrNull()?.id ?: -1L
        if (lastId == lastRenderedId) return
        lastRenderedId = lastId
        lastRenderAt = android.os.SystemClock.elapsedRealtime()

        PerfMetrics.measure("floating.logs.render") {
            val visible = entries.filter { it.level.ordinal >= LogLevel.INFO.ordinal }
            val builder = SpannableStringBuilder()
            if (visible.isEmpty()) {
                builder.append(getString(R.string.floating_waiting_log))
            } else {
                visible.takeLast(DeveloperTuning.current.floatingWindowMaxLogLines)
                    .forEach { entry ->
                    val start = builder.length
                    renderDate.time = entry.timeMillis
                    builder.append(timeFormat.format(renderDate))
                        .append(' ')
                        .append(tagOf(entry.level))
                        .append(' ')
                        .append(entry.message)
                    builder.setSpan(
                        ForegroundColorSpan(colorOf(entry.level)),
                        start,
                        builder.length,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    builder.append('\n')
                }
            }
            view.setText(builder, TextView.BufferType.SPANNABLE)
            scrollView?.post { scrollView?.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun tagOf(level: LogLevel): String = when (level) {
        LogLevel.DEBUG -> "D"
        LogLevel.INFO -> "I"
        LogLevel.SUCCESS -> "✓"
        LogLevel.WARN -> "W"
        LogLevel.ERROR -> "E"
    }

    private fun colorOf(level: LogLevel): Int = when (level) {
        LogLevel.DEBUG -> getColor(R.color.overlay_text_muted)
        LogLevel.INFO -> getColor(R.color.overlay_text_secondary)
        LogLevel.SUCCESS -> getColor(R.color.overlay_success)
        LogLevel.WARN -> getColor(R.color.overlay_warning)
        LogLevel.ERROR -> getColor(R.color.overlay_error)
    }

    private fun startForegroundInternal() {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_script)
            .setContentTitle(getString(R.string.notif_floating_title))
            .setContentText(getString(R.string.notif_floating_text))
            .setContentIntent(
                NotificationIntents.contentIntent(
                    context = this,
                    route = AppRoutes.SETUP,
                    requestCode = 15,
                ),
            )
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_floating_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    companion object {
        private const val CHANNEL_ID = "izuki_floating"
        private const val NOTIFICATION_ID = NotificationIds.FLOATING_WINDOW
        private const val EXTRA_COLLAPSED = "extra_collapsed"

        private val _active = MutableStateFlow(false)

        /** 服务运行状态的响应式订阅，供「设置 → 悬浮窗与虚拟屏」页同步开关。 */
        val active: StateFlow<Boolean> = _active.asStateFlow()

        @Volatile
        var isActive: Boolean = false
            private set(value) {
                field = value
                _active.value = value
            }

        /** 开启悬浮窗。开启后常驻，脚本结束也不会自动关闭，需手动点击关闭按钮或开关。 */
        fun start(context: Context, collapsed: Boolean = false) {
            // 无悬浮窗权限时直接不启动，避免白白拉起一个前台服务（也规避 FGS 超时风险）。
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingWindowService::class.java)
                .putExtra(EXTRA_COLLAPSED, collapsed)
            runCatching { context.startForegroundService(intent) }
        }

        /** 脚本开始时确保悬浮窗显示（脚本结束后保持显示）。 */
        fun showForRun(context: Context, collapsed: Boolean) {
            if (isActive) return
            start(context, collapsed)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingWindowService::class.java))
        }
    }
}
