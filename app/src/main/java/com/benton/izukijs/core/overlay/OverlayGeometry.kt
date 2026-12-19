package com.benton.izukijs.core.overlay

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 与 Android 无关的整数矩形（左上闭、右下开），便于在 JVM 单测里验证几何计算。 */
data class OverlayRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val isEmpty: Boolean get() = right <= left || bottom <= top
}

/**
 * 「截图时保留悬浮窗」模式下的纯几何计算：把悬浮窗在屏幕坐标中的范围换算到截图位图坐标，
 * 以及判断触摸轨迹是否落在悬浮窗上。
 *
 * 悬浮窗范围来自 `View.getLocationOnScreen`，与 `Display.getRealMetrics` 同属整块物理屏
 * （含状态栏 / 刘海区域）的坐标系；截图位图可能被缩放，因此需要按两者比例换算。
 */
object OverlayGeometry {

    /** 涂黑时向外扩的像素（屏幕坐标），覆盖阴影、圆角抗锯齿与拖动中一帧的位移。 */
    const val MASK_MARGIN_PX = 4

    /** 判断触摸是否落在悬浮窗上的容差（屏幕坐标），避免贴边点击打在悬浮窗边缘。 */
    const val TOUCH_MARGIN_PX = 12

    /**
     * 把屏幕坐标中的悬浮窗范围换算为位图坐标，并裁剪到位图内。
     *
     * 返回 `null` 表示屏幕与位图方向不一致（例如旋转过程中），无法可靠换算，
     * 调用方应退回「隐藏悬浮窗后再截图」。返回空列表表示无需涂黑。
     */
    fun toBitmapRects(
        rects: List<OverlayRect>,
        screenWidth: Int,
        screenHeight: Int,
        bitmapWidth: Int,
        bitmapHeight: Int,
        margin: Int = MASK_MARGIN_PX,
    ): List<OverlayRect>? {
        if (screenWidth <= 0 || screenHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
            return null
        }
        val visible = rects.filterNot { it.isEmpty }
        if (visible.isEmpty()) return emptyList()
        // 横竖方向不一致说明截图与悬浮窗范围不属于同一次屏幕几何，宁可退回隐藏。
        if ((screenWidth >= screenHeight) != (bitmapWidth >= bitmapHeight) &&
            screenWidth != screenHeight && bitmapWidth != bitmapHeight
        ) {
            return null
        }
        val sx = bitmapWidth.toDouble() / screenWidth
        val sy = bitmapHeight.toDouble() / screenHeight
        return visible.mapNotNull { r ->
            // 外扩后向外取整：宁可多涂一像素，也不要漏出悬浮窗边缘。
            val left = floor((r.left - margin) * sx).toInt().coerceIn(0, bitmapWidth)
            val top = floor((r.top - margin) * sy).toInt().coerceIn(0, bitmapHeight)
            val right = ceil((r.right + margin) * sx).toInt().coerceIn(0, bitmapWidth)
            val bottom = ceil((r.bottom + margin) * sy).toInt().coerceIn(0, bitmapHeight)
            OverlayRect(left, top, right, bottom).takeUnless { it.isEmpty }
        }
    }

    /**
     * 触摸轨迹是否触碰任一悬浮窗（含 [margin] 容差）。
     *
     * [paths] 中每个元素是一条折线，按 `x0, y0, x1, y1, …` 排列；单点即点击 / 长按。
     * 相邻两点之间按线段判断，避免滑动起终点都在外面、中途却划过悬浮窗。
     */
    fun touchHitsOverlay(
        paths: List<FloatArray>,
        rects: List<OverlayRect>,
        margin: Int = TOUCH_MARGIN_PX,
    ): Boolean {
        val targets = rects.filterNot { it.isEmpty }.map {
            OverlayRect(it.left - margin, it.top - margin, it.right + margin, it.bottom + margin)
        }
        if (targets.isEmpty()) return false
        for (path in paths) {
            val count = path.size / 2
            if (count == 0) continue
            for (i in 0 until count) {
                val x = path[i * 2]
                val y = path[i * 2 + 1]
                if (targets.any { containsPoint(it, x, y) }) return true
                if (i > 0) {
                    val px = path[i * 2 - 2]
                    val py = path[i * 2 - 1]
                    if (targets.any { segmentIntersects(it, px, py, x, y) }) return true
                }
            }
        }
        return false
    }

    fun containsPoint(rect: OverlayRect, x: Float, y: Float): Boolean =
        x >= rect.left && x < rect.right && y >= rect.top && y < rect.bottom

    /** 线段与矩形是否相交（Liang–Barsky 裁剪）。 */
    fun segmentIntersects(rect: OverlayRect, x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        if (rect.isEmpty) return false
        val dx = x1 - x0
        val dy = y1 - y0
        var t0 = 0f
        var t1 = 1f
        val p = floatArrayOf(-dx, dx, -dy, dy)
        val q = floatArrayOf(
            x0 - rect.left,
            rect.right - x0,
            y0 - rect.top,
            rect.bottom - y0,
        )
        for (i in 0 until 4) {
            if (p[i] == 0f) {
                if (q[i] < 0f) return false
            } else {
                val t = q[i] / p[i]
                if (p[i] < 0f) t0 = max(t0, t) else t1 = min(t1, t)
                if (t0 > t1) return false
            }
        }
        return true
    }
}
