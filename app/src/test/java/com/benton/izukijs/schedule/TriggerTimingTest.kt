package com.benton.izukijs.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerTimingTest {

    private val now = 1_800_000_000_000L

    @Test
    fun invalidCronReturnsNull() {
        assertNull(TriggerTiming.normalize(ScheduleKind.CRON, "not-a-cron", now, now))
    }

    @Test
    fun cronUsesNextOccurrence() {
        val at = TriggerTiming.normalize(ScheduleKind.CRON, "*/15 * * * *", now, now)
        assertNotNull(at)
        assertTrue("Cron 下次触发必须晚于当前时间", at!! > now)
    }

    @Test
    fun timeInPastIsPushedOneSecondAhead() {
        assertEquals(
            now + 1_000L,
            TriggerTiming.normalize(ScheduleKind.TIME, "", now - 5_000L, now),
        )
    }

    @Test
    fun futureTimeIsKept() {
        assertEquals(
            now + 60_000L,
            TriggerTiming.normalize(ScheduleKind.TIME, "", now + 60_000L, now),
        )
    }

    @Test
    fun eventKeepsConfiguredTimestamp() {
        assertEquals(
            now + 123L,
            TriggerTiming.normalize(ScheduleKind.EVENT, "", now + 123L, now),
        )
    }
}
