package com.benton.izukijs.controller.usb

import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbOtgControllerTest {

    private class FakeBoard : UsbOtgTouch {
        var ready = true
        var tapResult = true
        var motionResult = UsbOtgMotionResult.SENT
        var lastSelected: (() -> Boolean)? = null
        val calls = mutableListOf<String>()

        override fun canTap(): Boolean = ready
        override fun tap(x: Double, y: Double, stillSelected: () -> Boolean): Boolean {
            calls += "tap $x,$y"; lastSelected = stillSelected; return tapResult
        }
        override fun press(x: Double, y: Double, durationMs: Long, stillSelected: () -> Boolean): UsbOtgMotionResult {
            calls += "press $x,$y $durationMs"; lastSelected = stillSelected; return motionResult
        }
        override fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, durationMs: Long, stillSelected: () -> Boolean): UsbOtgMotionResult {
            calls += "swipe $x1,$y1->$x2,$y2 $durationMs"; lastSelected = stillSelected; return motionResult
        }
    }

    private val board = FakeBoard()
    private var stop = false
    private val logBus = LogBus(
        clock = { 1_000L },
        elapsed = { 0L },
        logcat = { _, _ -> },
        emitIntervalMs = 0L,
        scope = CoroutineScope(Dispatchers.Unconfined),
    )
    private val controller = UsbOtgController(board, logBus, stopRequested = { stop })

    @Test
    fun isTheUsbHidBackendWithTouchOnly() {
        assertEquals(ControlMode.USB_HID, controller.mode)
        assertEquals(setOf(Capability.GESTURE, Capability.ABSOLUTE_POINTER), controller.capabilities())
        assertFalse(controller.supportsGesture())
        assertFalse(controller.pressKey(66))
        assertFalse(controller.inputText("a"))
    }

    @Test
    fun readinessFollowsTheBoard() {
        assertTrue(controller.isReady())
        board.ready = false
        assertFalse(controller.isReady())
    }

    @Test
    fun forwardsTouchesAndMapsResults() {
        assertTrue(controller.click(10f, 20f))
        assertTrue(controller.longClick(10f, 20f, 800))
        assertTrue(controller.swipe(1f, 2f, 3f, 4f, 400))
        assertEquals(listOf("tap 10.0,20.0", "press 10.0,20.0 800", "swipe 1.0,2.0->3.0,4.0 400"), board.calls)
        for (result in UsbOtgMotionResult.entries - UsbOtgMotionResult.SENT) {
            board.motionResult = result
            assertFalse(result.name, controller.longClick(1f, 1f, 100))
            assertFalse(result.name, controller.swipe(1f, 1f, 2f, 2f, 100))
        }
        board.tapResult = false
        assertFalse(controller.click(1f, 1f))
    }

    @Test
    fun negativeDurationIsNotSent() {
        board.calls.clear()
        assertFalse(controller.longClick(1f, 1f, -1))
        assertTrue(board.calls.isEmpty())
    }

    @Test
    fun scriptStopCancelsTheMotionInFlight() {
        controller.swipe(1f, 2f, 3f, 4f, 400)
        val selected = board.lastSelected!!
        assertTrue(selected())
        stop = true
        assertFalse(selected())
    }
}
