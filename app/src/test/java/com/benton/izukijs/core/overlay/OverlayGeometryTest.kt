package com.benton.izukijs.core.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayGeometryTest {

    @Test
    fun sameSizeKeepsCoordinatesPlusMargin() {
        val mapped = OverlayGeometry.toBitmapRects(
            listOf(OverlayRect(100, 200, 300, 260)),
            screenWidth = 1080,
            screenHeight = 2400,
            bitmapWidth = 1080,
            bitmapHeight = 2400,
            margin = 4,
        )
        assertEquals(listOf(OverlayRect(96, 196, 304, 264)), mapped)
    }

    @Test
    fun scaledCaptureScalesRectsOutward() {
        // 截图缩小一半：坐标减半，左上向下取整、右下向上取整。
        val mapped = OverlayGeometry.toBitmapRects(
            listOf(OverlayRect(101, 201, 301, 261)),
            screenWidth = 1080,
            screenHeight = 2400,
            bitmapWidth = 540,
            bitmapHeight = 1200,
            margin = 0,
        )
        assertEquals(listOf(OverlayRect(50, 100, 151, 131)), mapped)
    }

    @Test
    fun rectsAreClippedToBitmapAndOffscreenDropped() {
        val mapped = OverlayGeometry.toBitmapRects(
            listOf(
                // 拖到屏幕左上外侧一半
                OverlayRect(-50, -20, 100, 80),
                // 完全在屏幕外
                OverlayRect(2000, 3000, 2100, 3100),
                // 空矩形
                OverlayRect(10, 10, 10, 50),
            ),
            screenWidth = 1080,
            screenHeight = 2400,
            bitmapWidth = 1080,
            bitmapHeight = 2400,
            margin = 0,
        )
        assertEquals(listOf(OverlayRect(0, 0, 100, 80)), mapped)
    }

    @Test
    fun statusBarAreaIsPartOfScreenCoordinates() {
        // 状态栏高 80：悬浮窗 y=0 也要从位图顶部开始涂，而不是偏移到状态栏之下。
        val mapped = OverlayGeometry.toBitmapRects(
            listOf(OverlayRect(0, 0, 1080, 80)),
            screenWidth = 1080,
            screenHeight = 2400,
            bitmapWidth = 720,
            bitmapHeight = 1600,
            margin = 0,
        )
        assertEquals(listOf(OverlayRect(0, 0, 720, 54)), mapped)
    }

    @Test
    fun orientationMismatchReturnsNull() {
        val mapped = OverlayGeometry.toBitmapRects(
            listOf(OverlayRect(0, 0, 100, 100)),
            screenWidth = 1080,
            screenHeight = 2400,
            bitmapWidth = 2400,
            bitmapHeight = 1080,
        )
        assertNull(mapped)
    }

    @Test
    fun invalidSizesReturnNull() {
        assertNull(OverlayGeometry.toBitmapRects(listOf(OverlayRect(0, 0, 1, 1)), 0, 100, 10, 10))
        assertNull(OverlayGeometry.toBitmapRects(listOf(OverlayRect(0, 0, 1, 1)), 100, 100, 10, 0))
    }

    @Test
    fun noRectsMeansNothingToMaskEvenWhenOrientationDiffers() {
        val mapped = OverlayGeometry.toBitmapRects(emptyList(), 1080, 2400, 2400, 1080)
        assertEquals(emptyList<OverlayRect>(), mapped)
    }

    @Test
    fun pointInsideOrNearOverlayHits() {
        val rects = listOf(OverlayRect(100, 100, 200, 200))
        assertTrue(OverlayGeometry.touchHitsOverlay(listOf(floatArrayOf(150f, 150f)), rects, 0))
        // 贴边外 8px，在 12px 容差内
        assertTrue(OverlayGeometry.touchHitsOverlay(listOf(floatArrayOf(92f, 150f)), rects, 12))
        assertFalse(OverlayGeometry.touchHitsOverlay(listOf(floatArrayOf(92f, 150f)), rects, 0))
        assertFalse(OverlayGeometry.touchHitsOverlay(listOf(floatArrayOf(500f, 500f)), rects, 12))
    }

    @Test
    fun swipeCrossingOverlayHitsEvenIfEndpointsOutside() {
        val rects = listOf(OverlayRect(100, 100, 200, 200))
        val crossing = floatArrayOf(50f, 150f, 300f, 150f)
        val beside = floatArrayOf(50f, 300f, 300f, 300f)
        assertTrue(OverlayGeometry.touchHitsOverlay(listOf(crossing), rects, 0))
        assertFalse(OverlayGeometry.touchHitsOverlay(listOf(beside), rects, 0))
    }

    @Test
    fun multiStrokeGestureChecksEveryStroke() {
        val rects = listOf(OverlayRect(100, 100, 200, 200))
        val strokes = listOf(
            floatArrayOf(500f, 500f, 600f, 600f),
            floatArrayOf(10f, 10f, 20f, 20f, 150f, 150f),
        )
        assertTrue(OverlayGeometry.touchHitsOverlay(strokes, rects, 0))
        assertFalse(OverlayGeometry.touchHitsOverlay(strokes.take(1), rects, 0))
    }

    @Test
    fun noOverlaysNeverHit() {
        assertFalse(OverlayGeometry.touchHitsOverlay(listOf(floatArrayOf(1f, 1f)), emptyList()))
        assertFalse(
            OverlayGeometry.touchHitsOverlay(listOf(floatArrayOf()), listOf(OverlayRect(0, 0, 9, 9))),
        )
    }

    @Test
    fun segmentIntersectionHandlesVerticalAndDiagonal() {
        val rect = OverlayRect(100, 100, 200, 200)
        assertTrue(OverlayGeometry.segmentIntersects(rect, 150f, 0f, 150f, 300f))
        assertFalse(OverlayGeometry.segmentIntersects(rect, 250f, 0f, 250f, 300f))
        assertTrue(OverlayGeometry.segmentIntersects(rect, 0f, 0f, 300f, 300f))
        assertFalse(OverlayGeometry.segmentIntersects(rect, 0f, 150f, 90f, 300f))
    }
}
