package com.benton.izukijs.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.json.JSONObject

class FrameTimeTest {
    @Test
    fun cacheMetadataSurvivesMissingProducerTime() {
        for (age in listOf(0L, 1999L, 2000L, 12000L)) {
            val json = FrameTime.put(JSONObject(), FrameTime.UNAVAILABLE, age)
            assertEquals(age, json.getLong("frameCacheAgeMs"))
            assertEquals(age >= 2000L, json.getBoolean("frameStale"))
            assertEquals(false, json.has("frameWallMs"))
        }
        assertEquals(0, FrameTime.put(JSONObject(), FrameTime.UNAVAILABLE).length())
    }

    private val wall = 1_797_000_000_000L

    @Test
    fun monotonicTimestampGivesAgeAndWallTime() {
        val s = FrameTime.stamp(timestampNs = 10_000_000_000L, nowMonoNs = 10_037_250_000L, nowElapsedNs = 99_000_000_000L, nowWallMs = wall)!!
        assertEquals(37.3, s.ageMs, 1e-9)
        assertEquals(wall - 37, s.wallMs)
        assertEquals("monotonic", s.clock)
        assertEquals(10_000_000_000L, s.monoNs)
    }

    @Test
    fun fallsBackToElapsedRealtimeWhenMonotonicIsImplausible() {
        // 时间戳比单调时钟还晚（基准不同），但落在 elapsedRealtime 的合理范围内
        val s = FrameTime.stamp(timestampNs = 50_000_000_000L, nowMonoNs = 10_000_000_000L, nowElapsedNs = 50_020_000_000L, nowWallMs = wall)!!
        assertEquals("elapsed", s.clock)
        assertEquals(20.0, s.ageMs, 1e-9)
        assertEquals(wall - 20, s.wallMs)
    }

    @Test
    fun invalidTimestampsGiveNothing() {
        assertNull(FrameTime.stamp(0L, 10_000_000_000L, 10_000_000_000L, wall))
        assertNull(FrameTime.stamp(FrameTime.UNAVAILABLE, 10_000_000_000L, 10_000_000_000L, wall))
        // 比两种时钟都晚
        assertNull(FrameTime.stamp(20_000_000_000L, 10_000_000_000L, 11_000_000_000L, wall))
        // 比两种时钟都早超过 5 秒
        assertNull(FrameTime.stamp(1_000_000_000L, 10_000_000_000L, 11_000_000_000L, wall))
    }

    @Test
    fun ageOfExactlyNowIsZero() {
        val s = FrameTime.stamp(10_000_000_000L, 10_000_000_000L, 0L, wall)!!
        assertEquals(0.0, s.ageMs, 1e-9)
        assertEquals(wall, s.wallMs)
    }
}
