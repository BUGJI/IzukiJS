package com.benton.izukijs.controller.shell

import com.benton.izukijs.controller.GesturePoint
import com.benton.izukijs.controller.GestureStroke
import com.benton.izukijs.controller.ShellResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellGesturePathTest {
    private val stroke = GestureStroke(
        listOf(
            GesturePoint(10f, 20f, 0), GesturePoint(60f, 90f, 100),
            GesturePoint(10f, 20f, 210), GesturePoint(10f, 20f, 900),
        ),
    )
    private var now = 0L
    private val sent = mutableListOf<Pair<Long, String>>()
    private fun play(
        input: GestureStroke = stroke,
        display: Int? = 7,
        fail: Int = -1,
        stoppedAt: Long = Long.MAX_VALUE,
    ) = ShellGesturePath.play(
        input, display,
        run = {
            sent.add(now to it)
            now += 9
            ShellResult("", "", if (sent.size == fail) 1 else 0)
        },
        now = { now },
        sleep = { now += it },
        cancelled = { now >= stoppedAt },
    )

    @Test
    fun onlyUsesAdvertisedMotionCommands() {
        assertFalse(ShellGesturePath.advertised(null))
        assertFalse(ShellGesturePath.advertised(ShellResult("tap swipe", "", 0)))
        assertFalse(ShellGesturePath.advertised(ShellResult("motionevent", "", 1)))
        assertTrue(ShellGesturePath.advertised(ShellResult("  motionevent <DOWN|UP|MOVE> <x> <y>", "", 0)))
    }

    @Test
    fun preservesTurnAndLongHoldOnSameDisplayWithoutAddingCommandLatency() {
        assertTrue(play())
        assertEquals(
            listOf(
                0L to "cmd input -d 7 motionevent DOWN 10 20",
                100L to "cmd input -d 7 motionevent MOVE 60 90",
                210L to "cmd input -d 7 motionevent MOVE 10 20",
                900L to "cmd input -d 7 motionevent UP 10 20",
            ),
            sent,
        )
    }

    @Test
    fun onErrorReleasesLastSuccessfulPositionAndReportsFailure() {
        assertFalse(play(fail = 3))
        assertEquals(4, sent.size)
        assertEquals("cmd input -d 7 motionevent UP 60 90", sent.last().second)
    }

    @Test
    fun cancellationDuringHoldLiftsEarly() {
        assertFalse(play(display = null, stoppedAt = 400))
        assertEquals("cmd input motionevent UP 10 20", sent.last().second)
        assertTrue(sent.last().first in 400L..425L)
    }

    @Test
    fun displayChangeReleasesOriginalTarget() {
        var activeDisplay = 7
        val output = mutableListOf<String>()
        val ok = ShellGesturePath.play(
            stroke, 7,
            run = {
                output.add(it)
                activeDisplay = 8
                ShellResult("", "", 0)
            },
            now = { now },
            sleep = { now += it },
            cancelled = { activeDisplay != 7 },
        )
        assertFalse(ok)
        assertEquals(listOf("cmd input -d 7 motionevent DOWN 10 20", "cmd input -d 7 motionevent UP 10 20"), output)
    }

    @Test
    fun invalidOrCancelledInputNeverPressesDown() {
        assertFalse(play(stoppedAt = 0))
        assertFalse(play(GestureStroke(stroke.points.reversed())))
        assertFalse(play(GestureStroke(stroke.points + GesturePoint(Float.NaN, 0f, 999))))
        assertTrue(sent.isEmpty())
    }
}
