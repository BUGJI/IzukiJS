package com.benton.izukijs.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateCacheLimitsTest {

    @Test
    fun reserveRaisesFloorOnlyWhileActive() {
        assertEquals(10, TemplateCacheLimits.effectiveMaxEntries(8, 10, reservedUntilNanos = 1_000, nowNanos = 500))
        // 过期后立即回落到设置值。
        assertEquals(8, TemplateCacheLimits.effectiveMaxEntries(8, 10, reservedUntilNanos = 1_000, nowNanos = 1_000))
        // 下限只抬高，不降低设置值。
        assertEquals(8, TemplateCacheLimits.effectiveMaxEntries(8, 3, reservedUntilNanos = 1_000, nowNanos = 0))
        assertEquals(1, TemplateCacheLimits.effectiveMaxEntries(0, 0, 0, 0))
    }

    @Test
    fun reserveActiveToleratesNanoTimeWrap() {
        assertTrue(TemplateCacheLimits.reserveActive(5, Long.MIN_VALUE + 10, Long.MAX_VALUE - 10))
        assertFalse(TemplateCacheLimits.reserveActive(0, 1_000, 0))
    }

    @Test
    fun overLimitByCountOrBytes() {
        assertFalse(TemplateCacheLimits.overLimit(8, 100, 8, 100))
        assertTrue(TemplateCacheLimits.overLimit(9, 100, 8, 100))
        // 条目数没超但字节超了（例如两三张整屏大模板）也要淘汰。
        assertTrue(TemplateCacheLimits.overLimit(2, 101, 64, 100))
    }
}
