package com.benton.izukijs.controller.hid

import com.benton.izukijs.controller.GesturePoint
import com.benton.izukijs.controller.GestureStroke
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.model.ControlMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidGestureFramesTest {
    private fun stroke(size: Int) = GestureStroke(List(size) { GesturePoint(it.toFloat(), 12f, it * 23L) })

    @Test
    fun respectsMtuAndPreservesEveryDeltaAcrossFrameBoundaries() {
        for (budget in listOf(20, 182, 244, 260)) {
            val frames = HidGestureFrames.build(listOf(stroke(85)), budget)!!
            var seen = 0
            frames.forEachIndexed { index, frame ->
                assertTrue(frame.size <= budget)
                val input = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(HidProtocol.CMD_GESTURE, input.get().toInt())
                val flags = input.get().toInt()
                assertEquals(index == 0, flags and HidProtocol.GESTURE_START != 0)
                assertEquals(index < frames.lastIndex, flags and HidProtocol.GESTURE_KEEP_DOWN != 0)
                repeat(input.get().toInt()) {
                    assertEquals(seen, input.short.toInt())
                    assertEquals(12, input.short.toInt())
                    assertEquals(if (seen == 0) 0 else 23, input.short.toInt())
                    seen++
                }
                assertFalse(input.hasRemaining())
            }
            assertEquals(85, seen)
        }
    }

    @Test
    fun invalidStrokeOrOverBudgetRejectsWholeBatch() {
        assertNull(HidGestureFrames.build(listOf(stroke(2), stroke(1)), 260))
        assertNull(HidGestureFrames.build(listOf(stroke(2)), 14))
        assertNull(HidGestureFrames.build(listOf(stroke(513)), 20))
        assertNull(HidGestureFrames.build(listOf(GestureStroke(stroke(2).points.reversed())), 260))
    }

    @Test
    fun bothTransportsSubmitOneBatchAndPropagateRejection() {
        val log = LogBus(elapsed = { 0L }, logcat = { _, _ -> })
        for (mode in listOf(ControlMode.HID, ControlMode.USB_HID)) {
            var calls = 0
            val link = object : HidLink {
                override val isReady = true
                override fun supportsGesture() = true
                override fun send(payload: ByteArray): Boolean = error("手势不能逐帧尝试入队")
                override fun sendGesture(frames: List<ByteArray>): Boolean {
                    calls++
                    assertEquals(3, frames.size)
                    return false
                }
            }
            assertFalse(HidController(link, log, mode).gesture(listOf(stroke(85))))
            assertEquals(1, calls)
        }
    }
}
