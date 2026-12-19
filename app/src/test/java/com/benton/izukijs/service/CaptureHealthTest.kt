package com.benton.izukijs.service

import org.junit.Assert.*
import org.junit.Test

class CaptureHealthTest {
    @Test fun staticFrameProbeIsBoundedAndFreshFrameResetsAge() {
        val health = CaptureHealth()
        assertFalse(health.shouldProbe(8000))
        assertFalse(health.accepted(8000))
        assertFalse(health.shouldProbe(9999))
        assertTrue(health.shouldProbe(10000))
        assertFalse(health.shouldProbe(10001))
        assertTrue(health.stale(10016))
        assertEquals(2016L, health.age(10016))
        assertTrue(health.shouldProbe(12000))
        assertTrue(health.accepted(12001))
        assertEquals(0L, health.age(12001))
        assertFalse(health.shouldProbe(12002))
    }

    @Test fun failureInvalidatesAgeEvenWhenWarningSuppressed() {
        val health = CaptureHealth()
        health.accepted(0)
        assertTrue(health.failed(400))
        assertNull(health.age(401))
        assertTrue(health.accepted(410))
        assertFalse(health.failed(450))
        assertNull(health.age(500))
        assertTrue(health.failed(5400))
        assertTrue(health.accepted(5410))
        assertFalse(health.accepted(5420))
    }

    @Test fun sampleIsBoundedAndDistinguishesContrastFromLowBrightness() {
        assertTrue(CaptureHealth.nearUniform(1, 1) { x, y -> assertEquals(0, x + y); 0 })
        assertTrue(CaptureHealth.nearUniform(1200, 2608) { _, _ -> 0xffffff })
        assertFalse(CaptureHealth.nearUniform(1200, 2608) { x, _ -> if (x < 600) 0 else 0x101010 })
    }
}
