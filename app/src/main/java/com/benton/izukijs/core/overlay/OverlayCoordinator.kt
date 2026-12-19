package com.benton.izukijs.core.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import com.benton.izukijs.core.perf.PerfMetrics
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 截图 / 触摸注入时临时隐藏悬浮层的中枢。
 *
 * 悬浮窗服务注册 [Listener]；脚本执行任何截图（找图 / 找色 / OCR / captureScreen / AI）
 * 或触摸注入（点击 / 长按 / 滑动 / 手势）前调用 [withoutOverlay]，先隐藏悬浮窗并等待一帧，
 * 操作完成后再恢复显示：既避免悬浮窗内容被截入画面，也避免点击落在悬浮条上而非目标应用。
 * 没有注册监听器时该调用无任何开销。
 *
 * 支持同时注册多个监听者（脚本日志悬浮窗、调试面板等），隐藏 / 恢复会作用于全部监听者。
 * 连续操作（例如循环找图或连点）不会每次都重新隐藏 / 等待：隐藏状态会保持到最后一帧后
 * 延迟 [SHOW_DELAY_MS] 再恢复，兼顾正确性与性能。
 *
 * 开启 [keepVisible]（「截图时保留悬浮窗」）后改为不闪烁策略：
 * - 截图（[captureAvoidingOverlay]）不再隐藏，而是把各悬浮窗当前范围在位图上涂黑；
 * - 触摸（[withoutOverlayForTouch]）只有当触点 / 轨迹落在悬浮窗上时才走原有隐藏流程。
 */
object OverlayCoordinator {

    interface Listener {
        fun hide()

        fun show()

        /**
         * 在 [hide] 之后等待悬浮层真正从画面消失。
         *
         * 默认退化为固定睡眠；悬浮窗实现可改为等待一帧绘制完成，通常比固定睡眠更快。
         */
        fun awaitHidden(timeoutMs: Long) {
            try {
                Thread.sleep(timeoutMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        /**
         * 悬浮层当前在屏幕上的范围（`getLocationOnScreen` 坐标，含状态栏 / 刘海区域）。
         *
         * 仅在 [keepVisible] 模式下使用，可能在任意线程调用，实现方应返回主线程缓存的快照
         * （见 [OverlayBoundsTracker]）。默认空列表：该悬浮层不参与涂黑与触点判断。
         */
        fun overlayBounds(): List<Rect> = emptyList()
    }

    /**
     * 「截图时保留悬浮窗（不闪烁）」开关，由运行设置同步；默认关闭（截图 / 触摸前隐藏）。
     */
    @Volatile
    var keepVisible: Boolean = false

    private val maskPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.FILL
        isAntiAlias = false
    }

    private val LOCK = Any()

    private val listeners = LinkedHashSet<Listener>()

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 当前是否处于隐藏状态。 */
    private var hidden = false

    /** 正在执行 withoutOverlay 的调用数；只有归零后才能恢复悬浮层。 */
    private var inFlight = 0

    /**
     * 当前这轮隐藏的完成信号。
     *
     * 第一个调用者负责真正 hide + 等待；并发调用者必须等同一个信号，不能因为
     * `hidden == true` 就直接开始截图，否则可能截到尚未完成隐藏的悬浮层。
     */
    private var hideSignal: CountDownLatch? = null

    private val showRunnable = Runnable {
        val snapshot = synchronized(LOCK) {
            // 仍有操作在途时不能显示；最后一个操作收尾时会重新调度。
            if (!hidden || inFlight > 0) return@synchronized null
            hidden = false
            hideSignal = null
            listeners.toList()
        } ?: return@Runnable
        snapshot.forEach { it.show() }
    }

    fun register(value: Listener) {
        val hideNow = synchronized(LOCK) {
            listeners.add(value)
            hidden
        }
        if (hideNow) value.hide()
    }

    fun unregister(value: Listener) {
        synchronized(LOCK) {
            listeners.remove(value)
            if (listeners.isEmpty()) {
                mainHandler.removeCallbacks(showRunnable)
                hidden = false
                hideSignal?.countDown()
                hideSignal = null
            }
        }
    }

    /**
     * 在截图 / 触摸注入前后临时隐藏 / 显示悬浮层。应在非主线程调用（操作发生在脚本线程）。
     */
    fun <T> withoutOverlay(block: () -> T): T {
        var owner = false
        val targets: List<Listener>
        val signal: CountDownLatch?
        synchronized(LOCK) {
            targets = listeners.toList()
            if (targets.isEmpty()) return block()
            inFlight++
            if (!hidden) {
                hidden = true
                owner = true
                // 先发布信号再 hide：监听器抛异常时等待者也不会永久阻塞。
                hideSignal = CountDownLatch(1)
                signal = hideSignal
                targets.forEach { runCatching { it.hide() } }
            } else {
                signal = hideSignal
            }
        }
        if (owner) {
            try {
                PerfMetrics.measure("overlay.hideWait") {
                    targets.forEach { it.awaitHidden(HIDE_TIMEOUT_MS) }
                }
            } finally {
                signal?.countDown()
            }
        } else {
            // 等待首个调用者完成隐藏；超时兜底避免监听器异常导致永久等待。
            try {
                signal?.await(
                    HIDE_TIMEOUT_MS * targets.size + WAIT_SLACK_MS,
                    TimeUnit.MILLISECONDS,
                )
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return try {
            block()
        } finally {
            synchronized(LOCK) {
                inFlight--
                if (inFlight == 0 && hidden) {
                    mainHandler.removeCallbacks(showRunnable)
                    mainHandler.postDelayed(showRunnable, SHOW_DELAY_MS)
                }
            }
        }
    }

    /** 当前全部悬浮层的屏幕范围快照。 */
    fun currentOverlayBounds(): List<OverlayRect> {
        val targets = synchronized(LOCK) { listeners.toList() }
        if (targets.isEmpty()) return emptyList()
        return targets.flatMap { listener ->
            runCatching { listener.overlayBounds() }.getOrDefault(emptyList())
        }.map { OverlayRect(it.left, it.top, it.right, it.bottom) }
    }

    /**
     * 主屏截图入口。
     *
     * 默认模式等同 [withoutOverlay]；[keepVisible] 模式下不隐藏悬浮层，截图返回后把悬浮层
     * 范围涂黑，避免 OCR / 找图读到悬浮窗内容。[screenSize] 返回当前物理屏 `(宽, 高)`，
     * 用于把屏幕坐标换算到（可能缩放过的）位图坐标；无法换算时退回隐藏后重截。
     *
     * [capture] 的参数为「必须等新帧」：退回隐藏重截时传 true，否则持续录屏会把刚才那张
     * 还带着悬浮窗、未涂黑的缓存帧原样返回。
     */
    fun captureAvoidingOverlay(
        screenSize: () -> Pair<Int, Int>?,
        capture: (forceFresh: Boolean) -> Bitmap?,
    ): Bitmap? {
        if (!keepVisible) return withoutOverlay { capture(false) }
        val bitmap = capture(false) ?: return null
        val rects = currentOverlayBounds()
        if (rects.isEmpty()) return bitmap
        val size = screenSize()
        val mapped = size?.let { (w, h) ->
            OverlayGeometry.toBitmapRects(rects, w, h, bitmap.width, bitmap.height)
        }
        if (mapped == null) {
            // 几何不一致（旋转中 / 读不到屏幕尺寸）：无法可靠涂黑，退回隐藏重截。
            PerfMetrics.count("overlay.mask.fallback")
            runCatching { bitmap.recycle() }
            return withoutOverlay { capture(true) }
        }
        if (mapped.isEmpty()) return bitmap
        return PerfMetrics.measure("overlay.mask") { maskBitmap(bitmap, mapped) }
            ?: run {
                // 位图无法写入（内存不足等）：同样退回隐藏重截，不把悬浮窗内容交给识别。
                PerfMetrics.count("overlay.mask.fallback")
                runCatching { bitmap.recycle() }
                withoutOverlay { capture(true) }
            }
    }

    /**
     * 触摸注入入口。[paths] 为屏幕坐标折线（`x0, y0, x1, y1, …`），单点即点击。
     *
     * 默认模式等同 [withoutOverlay]；[keepVisible] 模式下只有触摸落在悬浮层上（含容差）
     * 才隐藏，其余直接注入，不产生闪烁。
     */
    fun <T> withoutOverlayForTouch(paths: List<FloatArray>, block: () -> T): T {
        if (!keepVisible) return withoutOverlay(block)
        val rects = currentOverlayBounds()
        return if (OverlayGeometry.touchHitsOverlay(paths, rects)) {
            PerfMetrics.count("overlay.touch.hide")
            withoutOverlay(block)
        } else {
            block()
        }
    }

    /** 单点触摸的便捷入口。 */
    fun <T> withoutOverlayForTouch(x: Float, y: Float, block: () -> T): T =
        withoutOverlayForTouch(listOf(floatArrayOf(x, y)), block)

    /**
     * 在位图上涂黑 [rects]（位图坐标）。不可写 / 硬件位图先复制为可写副本并回收原图。
     * 复制失败返回 `null`（原图未回收，由调用方处理）。
     */
    private fun maskBitmap(source: Bitmap, rects: List<OverlayRect>): Bitmap? {
        val target = if (source.isMutable && source.config != Bitmap.Config.HARDWARE) {
            source
        } else {
            val copy = runCatching { source.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
            if (copy == null) {
                PerfMetrics.count("overlay.mask.copyFailed")
                return null
            }
            runCatching { source.recycle() }
            copy
        }
        val canvas = Canvas(target)
        rects.forEach {
            canvas.drawRect(
                it.left.toFloat(),
                it.top.toFloat(),
                it.right.toFloat(),
                it.bottom.toFloat(),
                maskPaint,
            )
        }
        return target
    }

    /**
     * 等待视图在隐藏后真正完成一帧绘制。主线程调用或视图未附着时立即返回，避免阻塞主线程。
     */
    fun awaitViewHidden(view: View, timeoutMs: Long) {
        if (Looper.myLooper() == Looper.getMainLooper() || !view.isAttachedToWindow) return
        val latch = CountDownLatch(1)
        view.post {
            if (!view.isAttachedToWindow) {
                latch.countDown()
                return@post
            }
            // 等两帧：第一帧完成隐藏后的 traversal / draw，第二帧确认画面已更新。
            view.postOnAnimation {
                view.postOnAnimation { latch.countDown() }
            }
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** 隐藏后等待一帧绘制的最长时间；实现方通常在一帧内返回。 */
    private const val HIDE_TIMEOUT_MS = 100L

    /** 并发等待隐藏完成的额外余量，避免调度抖动导致等待者提前放行。 */
    private const val WAIT_SLACK_MS = 1_000L

    /** 连续操作结束后延迟恢复显示，避免高频操作时反复闪烁。 */
    private const val SHOW_DELAY_MS = 300L
}
