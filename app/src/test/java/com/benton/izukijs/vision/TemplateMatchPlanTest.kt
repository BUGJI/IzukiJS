package com.benton.izukijs.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateMatchPlanTest {

    @Test
    fun defaultOptionsKeepLegacyPath() {
        assertTrue(TemplateMatchOptions.DEFAULT.isDefault)
        assertFalse(TemplateMatchOptions(coarse = true).isDefault)
        assertFalse(TemplateMatchOptions(baseWidth = 1080).isDefault)
        assertFalse(TemplateMatchOptions(preprocess = TemplatePreprocess.GRAY).isDefault)
    }

    @Test
    fun preprocessParsing() {
        assertEquals(TemplatePreprocess.RAW, TemplatePreprocess.parse(null))
        assertEquals(TemplatePreprocess.RAW, TemplatePreprocess.parse(""))
        assertEquals(TemplatePreprocess.BINARY, TemplatePreprocess.parse(" Binary "))
        assertEquals(TemplatePreprocess.COLOR, TemplatePreprocess.parse("COLOR"))
        assertNull(TemplatePreprocess.parse("inrange"))
    }

    @Test
    fun templateScaleUsesShortEdge() {
        assertEquals(1440.0 / 1080, TemplateMatchPlan.templateScale(1440, 3200, 1080), 1e-9)
        // 横屏同样取短边。
        assertEquals(720.0 / 1080, TemplateMatchPlan.templateScale(1600, 720, 1080), 1e-9)
        assertEquals(1.0, TemplateMatchPlan.templateScale(1080, 2400, 0), 0.0)
        assertEquals(1.0, TemplateMatchPlan.templateScale(1080, 2400, 1080), 0.0)
        assertEquals(1.0, TemplateMatchPlan.templateScale(1082, 2400, 1080), 0.0)
    }

    @Test
    fun interpolationFollowsDirection() {
        assertEquals(ResizeInterpolation.AREA, TemplateMatchPlan.interpolation(0.75))
        assertEquals(ResizeInterpolation.CUBIC, TemplateMatchPlan.interpolation(1.33))
        assertEquals(ResizeInterpolation.NONE, TemplateMatchPlan.interpolation(1.0))
    }

    @Test
    fun scaledSizeNeverZero() {
        assertEquals(75 to 38, TemplateMatchPlan.scaledSize(100, 50, 0.75))
        assertEquals(1 to 1, TemplateMatchPlan.scaledSize(1, 1, 0.1))
    }

    @Test
    fun coarseRequiresEnoughTemplateDetail() {
        assertTrue(TemplateMatchPlan.coarseUsable(40, 40, 1080, 600))
        // 短边 9 缩小后约 7 像素，低于下限 8；短边 11 缩小后为 8，恰好可用。
        assertFalse(TemplateMatchPlan.coarseUsable(9, 40, 1080, 600))
        assertTrue(TemplateMatchPlan.coarseUsable(11, 40, 1080, 600))
        // 缩小后区域放不下缩小后的模板。
        assertFalse(TemplateMatchPlan.coarseUsable(40, 40, 50, 30))
    }

    @Test
    fun coarseThresholdClamped() {
        assertEquals(0.75, TemplateMatchPlan.coarseThreshold(0.85, 0.1), 1e-9)
        assertEquals(0.0, TemplateMatchPlan.coarseThreshold(0.05, 0.1), 0.0)
        assertEquals(0.0, TemplateMatchPlan.coarseThreshold(0.85, 5.0), 0.0)
    }

    @Test
    fun verifyWindowCoversScaledCandidate() {
        val window = TemplateMatchPlan.verifyWindow(75, 30, 0.75, 40, 20, 1000, 500, margin = 4)!!
        assertEquals(MatchWindow(96, 36, 48, 28), window)
    }

    @Test
    fun verifyWindowClampedToRegion() {
        val atOrigin = TemplateMatchPlan.verifyWindow(0, 0, 0.75, 40, 20, 100, 50, margin = 4)!!
        assertEquals(0, atOrigin.x)
        assertEquals(0, atOrigin.y)
        assertTrue(atOrigin.width >= 40 && atOrigin.height >= 20)

        val atEdge = TemplateMatchPlan.verifyWindow(60, 30, 0.75, 40, 20, 100, 50, margin = 4)!!
        assertTrue(atEdge.x + atEdge.width <= 100)
        assertTrue(atEdge.y + atEdge.height <= 50)
        assertTrue(atEdge.width >= 40 && atEdge.height >= 20)
    }

    @Test
    fun verifyWindowRejectsOversizedTemplate() {
        assertNull(TemplateMatchPlan.verifyWindow(0, 0, 0.75, 120, 20, 100, 50))
    }

    @Test
    fun defaultMarginCoversRounding() {
        assertTrue(TemplateMatchPlan.defaultVerifyMargin(0.75) >= 4)
        assertTrue(TemplateMatchPlan.defaultVerifyMargin(0.25) >= 6)
    }

    @Test
    fun variantKeyDistinguishesScaleAndPreprocess() {
        val gray = TemplateMatchOptions(preprocess = TemplatePreprocess.GRAY)
        val binary = TemplateMatchOptions(preprocess = TemplatePreprocess.BINARY, binaryThreshold = 100)
        assertNotEquals(TemplateMatchPlan.variantKey(1.0, gray), TemplateMatchPlan.variantKey(1.25, gray))
        assertNotEquals(TemplateMatchPlan.variantKey(1.0, gray), TemplateMatchPlan.variantKey(1.0, binary))
        assertNotEquals(
            TemplateMatchPlan.variantKey(1.0, binary),
            TemplateMatchPlan.variantKey(1.0, binary.copy(binaryThreshold = 150)),
        )
        // coarse 不影响全尺寸模板变体，粗搜模板另加后缀。
        assertEquals(
            TemplateMatchPlan.variantKey(1.0, gray),
            TemplateMatchPlan.variantKey(1.0, gray.copy(coarse = true)),
        )
    }

    @Test
    fun variantKeyIncludesColorAndTolerance() {
        val red = TemplateMatchOptions(preprocess = TemplatePreprocess.COLOR, color = 0xFF0000, colorTolerance = 40)
        assertNotEquals(
            TemplateMatchPlan.variantKey(1.0, red),
            TemplateMatchPlan.variantKey(1.0, red.copy(color = 0x00FF00)),
        )
        assertNotEquals(
            TemplateMatchPlan.variantKey(1.0, red),
            TemplateMatchPlan.variantKey(1.0, red.copy(colorTolerance = 20)),
        )
        assertEquals("color:FF0000:40", TemplateMatchPlan.preprocessKey(red))
        // 非颜色预处理不受 color 字段影响，避免无关字段打散缓存。
        val gray = TemplateMatchOptions(preprocess = TemplatePreprocess.GRAY)
        assertEquals(
            TemplateMatchPlan.variantKey(1.0, gray),
            TemplateMatchPlan.variantKey(1.0, gray.copy(color = 0x123456, colorTolerance = 3)),
        )
    }

    @Test
    fun constantTemplateDetection() {
        assertTrue(TemplateMatchPlan.isConstantTemplate(doubleArrayOf(0.0)))
        // RGBA 纯色模板：四个通道都为 0。
        assertTrue(TemplateMatchPlan.isConstantTemplate(doubleArrayOf(0.0, 0.0, 0.0, 0.0)))
        assertTrue(TemplateMatchPlan.isConstantTemplate(doubleArrayOf(Double.NaN)))
        // alpha 恒定但颜色有变化：不是纯色。
        assertFalse(TemplateMatchPlan.isConstantTemplate(doubleArrayOf(12.0, 3.0, 0.0, 0.0)))
        assertFalse(TemplateMatchPlan.isConstantTemplate(doubleArrayOf(0.5)))
        assertFalse(TemplateMatchPlan.isConstantTemplate(doubleArrayOf()))
    }

    @Test
    fun templateMayFitUsesScaledSizeAndBothOrientations() {
        assertTrue(TemplateMatchPlan.templateMayFit(100, 50, 1.0, 100, 50))
        assertFalse(TemplateMatchPlan.templateMayFit(101, 50, 1.0, 100, 100))
        // 缩小后能放下。
        assertTrue(TemplateMatchPlan.templateMayFit(200, 100, 0.5, 100, 50))
        // EXIF 旋转可能对调宽高：任一方向放得下就交给解码后检查。
        assertTrue(TemplateMatchPlan.templateMayFit(50, 100, 1.0, 100, 50))
        assertFalse(TemplateMatchPlan.templateMayFit(1440, 3200, 1.0, 480, 120))
    }
}
