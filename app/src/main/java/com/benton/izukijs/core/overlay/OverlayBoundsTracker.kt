package com.benton.izukijs.core.overlay

import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver

/**
 * 在主线程跟踪悬浮窗根视图的屏幕范围，供脚本线程无锁读取。
 *
 * 截图 / 触摸发生在脚本线程，直接调用 `getLocationOnScreen` 不是线程安全的，
 * 也不能每次都切主线程等待（主线程忙时会拖慢截图）。因此在每帧绘制前（拖动、
 * 旋转、内容变化都会触发）刷新一次快照，读取方拿到的是最近一帧的位置。
 *
 * 只要视图仍附着在窗口上就报告范围（即使正被 [OverlayCoordinator] 临时隐藏）：
 * 多涂黑一块比漏掉一次「恢复显示」更安全。
 *
 * 录屏帧比屏幕上的实际画面晚 1~3 帧：悬浮窗刚移动（拖动、`floaty.update`）时，截到的帧里
 * 它还在旧位置。因此位置变化后 [RECENT_MOVE_MS] 内同时报告这段时间走过的范围（并集），一起涂黑。
 */
class OverlayBoundsTracker(private val view: View) {

    /**
     * 当前位置、最近一段移动经过的范围（[trail]，不含当前位置）及最后变化时刻（uptime 毫秒）。
     * 整体替换以便无锁读取。
     */
    private class Snapshot(val current: Rect, val trail: Rect?, val changedAt: Long)

    @Volatile
    private var snapshot: Snapshot? = null

    private val location = IntArray(2)

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        refresh()
        true
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            v.viewTreeObserver.addOnPreDrawListener(preDraw)
            refresh()
        }

        override fun onViewDetachedFromWindow(v: View) {
            v.viewTreeObserver.removeOnPreDrawListener(preDraw)
            snapshot = null
        }
    }

    /** 在主线程调用：开始跟踪。可在 addView 之前或之后调用。 */
    fun start() {
        view.addOnAttachStateChangeListener(attachListener)
        if (view.isAttachedToWindow) attachListener.onViewAttachedToWindow(view)
    }

    /** 在主线程调用：停止跟踪并清空快照。 */
    fun stop() {
        view.removeOnAttachStateChangeListener(attachListener)
        runCatching { view.viewTreeObserver.removeOnPreDrawListener(preDraw) }
        snapshot = null
    }

    /** 最近一帧的屏幕范围；未附着或尺寸为 0 时返回空列表。任意线程可调用。 */
    fun bounds(): List<Rect> {
        val state = snapshot ?: return emptyList()
        val trail = state.trail
        return if (trail != null && SystemClock.uptimeMillis() - state.changedAt < RECENT_MOVE_MS) {
            listOf(Rect(state.current), Rect(trail))
        } else {
            listOf(Rect(state.current))
        }
    }

    private fun refresh() {
        if (!view.isAttachedToWindow || view.visibility == View.GONE ||
            view.width <= 0 || view.height <= 0
        ) {
            snapshot = null
            return
        }
        view.getLocationOnScreen(location)
        val rect = Rect(
            location[0],
            location[1],
            location[0] + view.width,
            location[1] + view.height,
        )
        val old = snapshot
        if (old == null) {
            snapshot = Snapshot(rect, null, 0L)
            return
        }
        if (old.current == rect) return
        val now = SystemClock.uptimeMillis()
        // 连续拖动时累积并集：录屏可能落后好几步，只记上一个位置不够。
        val trail = Rect(old.current)
        if (old.trail != null && now - old.changedAt < RECENT_MOVE_MS) trail.union(old.trail)
        snapshot = Snapshot(rect, trail, now)
    }

    private companion object {
        /** 录屏延迟 1~3 帧，加上缓存帧，200 ms 足够覆盖。 */
        const val RECENT_MOVE_MS = 200L
    }
}
