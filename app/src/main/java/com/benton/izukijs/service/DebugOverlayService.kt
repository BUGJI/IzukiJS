package com.benton.izukijs.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.benton.izukijs.IzukiApp
import com.benton.izukijs.R
import com.benton.izukijs.core.navigation.AppRoutes
import com.benton.izukijs.core.overlay.OverlayBoundsTracker
import com.benton.izukijs.core.overlay.OverlayCoordinator
import com.benton.izukijs.controller.NodeSnapshot
import com.benton.izukijs.notification.NotificationIntents

import com.benton.izukijs.model.Capability
import com.benton.izukijs.ocr.OcrBlock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 调试悬浮窗：一键获取当前布局树 / OCR 结果（含每个结果的位置坐标）。
 * 抓取与识别期间会临时隐藏自身；脚本执行截图或触摸注入时也会经 [OverlayCoordinator]
 * 一并隐藏，避免被截入画面或拦截点击。识别结果可用叠加层在屏幕上标出位置。
 */
class DebugOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var panel: View? = null
    private var output: TextView? = null
    private var boxOverlay: View? = null
    private lateinit var params: WindowManager.LayoutParams

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val container get() = (application as IzukiApp).container

    private val overlayListener = object : OverlayCoordinator.Listener {
        override fun hide() {
            mainHandler.post { panel?.visibility = View.INVISIBLE }
        }

        override fun show() {
            mainHandler.post { panel?.visibility = View.VISIBLE }
        }

        override fun awaitHidden(timeoutMs: Long) {
            panel?.let { OverlayCoordinator.awaitViewHidden(it, timeoutMs) }
        }

        override fun overlayBounds(): List<Rect> = boundsTracker?.bounds().orEmpty()
    }

    /** 「截图时保留悬浮窗」模式下提供调试面板的屏幕范围。 */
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
        OverlayCoordinator.register(overlayListener)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 旋转后窗口尺寸与可拖动范围都会变化，重新贴合当前屏幕，避免面板留在屏幕外。
        val view = panel
        if (view != null) view.post { applyOrientationLayout() } else applyOrientationLayout()
    }

    override fun onDestroy() {
        isActive = false
        OverlayCoordinator.unregister(overlayListener)
        boundsTracker?.stop()
        boundsTracker = null
        scope.cancel()
        removeBoxOverlay()
        panel?.let { runCatching { windowManager.removeView(it) } }
        panel = null
        super.onDestroy()
    }

    private fun applyOrientationLayout() {
        val view = panel ?: return
        val metrics = resources.displayMetrics
        params.width = (metrics.widthPixels * 0.86f).toInt()
        val width = params.width
        val height = view.height.takeIf { it > 0 } ?: (metrics.heightPixels / 2)
        params.x = params.x.coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun showPanel() {
        val density = resources.displayMetrics.density
        val panelWidth = (resources.displayMetrics.widthPixels * 0.86f).toInt()

        params = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (12 * density).toInt()
            y = (120 * density).toInt()
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(getColor(R.color.overlay_surface_strong))
                setStroke(1, getColor(R.color.overlay_stroke))
            }
            elevation = 12f
        }

        val title = TextView(this).apply {
            text = getString(R.string.debug_drag_me)
            setTextColor(getColor(R.color.overlay_text_primary))
            textSize = 14f
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(getColor(R.color.overlay_error))
            contentDescription = getString(R.string.debug_close)
            textSize = 16f
            setPadding(24, 0, 0, 0)
            setOnClickListener { stopSelf() }
        }
        root.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(close)
            },
        )

        val layoutBtn = Button(this).apply {
            text = getString(R.string.debug_tab_layout)
            setOnClickListener { runTask(getString(R.string.debug_capturing_layout), ::captureLayout) }
        }
        val ocrBtn = Button(this).apply {
            text = "OCR"
            setOnClickListener { runTask(getString(R.string.debug_recognizing_text), ::captureOcr) }
        }
        val clearBtn = Button(this).apply {
            text = getString(R.string.common_clear)
            setOnClickListener {
                output?.text = ""
                removeBoxOverlay()
            }
        }
        root.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 16, 0, 12)
                addView(layoutBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ocrBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(clearBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            },
        )

        val text = TextView(this).apply {
            setTextColor(getColor(R.color.overlay_text_secondary))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            movementMethod = ScrollingMovementMethod()
            text = getString(R.string.debug_start_hint)
        }
        output = text
        root.addView(
            ScrollView(this).apply {
                addView(text)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (240 * density).toInt(),
                )
            },
        )

        attachDrag(root, root.getChildAt(0) as View)

        panel = root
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
                    val width = container.width.takeIf { it > 0 } ?: params.width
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

    /** 抓取/识别前隐藏自身，完成后再显示，避免被截入画面。 */
    private fun runTask(progress: String, block: () -> TaskResult) {
        output?.text = progress
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                OverlayCoordinator.withoutOverlay {
                    runCatching { block() }.getOrElse {
                        TaskResult(getString(R.string.debug_task_failed, it.message.orEmpty()), emptyList())
                    }
                }
            }
            output?.text = result.text
            showBoxes(result.blocks)
        }
    }

    private data class TaskResult(val text: String, val blocks: List<OcrBlock>)

    private fun captureLayout(): TaskResult {
        val controller = container.controllerManager.accessibilityController()
            ?: return TaskResult(getString(R.string.debug_no_accessibility), emptyList())
        val root = controller.nodeTree() ?: return TaskResult(getString(R.string.debug_no_node_tree), emptyList())
        val builder = StringBuilder()
        fun walk(node: NodeSnapshot, depth: Int) {
            if (depth > 6 || builder.length > 6000) return
            builder.append("  ".repeat(depth))
            builder.append(node.className?.substringAfterLast('.') ?: "View")
            node.viewId?.let { builder.append(" #").append(it.substringAfterLast('/')) }
            node.text?.takeIf { it.isNotBlank() }?.let {
                builder.append(" \"").append(it.take(24)).append('"')
            }
            if (node.clickable) builder.append(' ').append(getString(R.string.debug_clickable_tag))
            builder.append(" @(${(node.left + node.right) / 2},${(node.top + node.bottom) / 2})")
            builder.append('\n')
            node.children.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return TaskResult(builder.toString().ifBlank { getString(R.string.debug_empty_layout) }, emptyList())
    }

    private fun captureOcr(): TaskResult {
        val bitmap = container.screenCapture.capture()
            ?: container.controllerManager.controllerFor(Capability.SCREENSHOT)?.screenshot()
            ?: return TaskResult(getString(R.string.debug_no_screenshot), emptyList())

        val result = try {
            container.ocrProcessor.recognize(bitmap)
        } finally {
            bitmap.recycle()
        } ?: return TaskResult(getString(R.string.debug_ocr_no_result), emptyList())

        val builder = StringBuilder()
        builder.append(getString(R.string.debug_ocr_element_count, result.blocks.size))
        result.blocks.forEach { block ->
            builder.append("[${block.x},${block.y} ${block.width}x${block.height}] ")
                .append(block.text)
                .append('\n')
        }
        if (result.blocks.isEmpty()) builder.append(result.text)
        return TaskResult(builder.toString(), result.blocks)
    }

    // ---- 识别结果叠加显示 ----

    private fun showBoxes(blocks: List<OcrBlock>) {
        removeBoxOverlay()
        if (blocks.isEmpty()) return
        val view = ResultOverlayView(this, blocks)
        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        runCatching { windowManager.addView(view, overlayParams) }
        boxOverlay = view
        scope.launch {
            delay(BOX_DISPLAY_MS)
            removeBoxOverlay()
        }
    }

    private fun removeBoxOverlay() {
        boxOverlay?.let { runCatching { windowManager.removeView(it) } }
        boxOverlay = null
    }

    private class ResultOverlayView(
        context: Context,
        private val blocks: List<OcrBlock>,
    ) : View(context) {

        private val fill = Paint().apply { color = 0x3300E5FF }
        private val stroke = Paint().apply {
            color = 0xFF00E5FF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 4f
            isAntiAlias = true
        }
        private val label = Paint().apply {
            color = 0xFFFFEB3B.toInt()
            textSize = 30f
            typeface = Typeface.MONOSPACE
            isAntiAlias = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            blocks.forEach { block ->
                val halfW = block.width / 2f
                val halfH = block.height / 2f
                val left = block.x - halfW
                val top = block.y - halfH
                val right = block.x + halfW
                val bottom = block.y + halfH
                canvas.drawRect(left, top, right, bottom, fill)
                canvas.drawRect(left, top, right, bottom, stroke)
                canvas.drawText("(${block.x},${block.y})", left, (top - 8f).coerceAtLeast(28f), label)
            }
        }
    }

    private fun overlayType(): Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_debug_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun startForegroundInternal() {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_script)
            .setContentTitle(getString(R.string.notif_debug_title))
            .setContentText(getString(R.string.notif_debug_text))
            .setContentIntent(
                NotificationIntents.contentIntent(
                    context = this,
                    route = AppRoutes.SETUP,
                    requestCode = 14,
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

    companion object {
        private const val CHANNEL_ID = "izuki_debug_overlay"
        private const val NOTIFICATION_ID = NotificationIds.DEBUG_OVERLAY
        private const val BOX_DISPLAY_MS = 6000L

        private val _active = MutableStateFlow(false)

        /** 服务运行状态的响应式订阅，供「设置 → 悬浮窗与虚拟屏」页同步开关。 */
        val active: StateFlow<Boolean> = _active.asStateFlow()

        @Volatile
        var isActive: Boolean = false
            private set(value) {
                field = value
                _active.value = value
            }

        fun start(context: Context) {
            // 无悬浮窗权限时直接不启动，避免白白拉起一个前台服务（也规避 FGS 超时风险）。
            if (!Settings.canDrawOverlays(context)) return
            context.startForegroundService(Intent(context, DebugOverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DebugOverlayService::class.java))
        }
    }
}
