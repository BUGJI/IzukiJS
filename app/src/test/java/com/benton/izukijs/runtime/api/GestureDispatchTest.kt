package com.benton.izukijs.runtime.api

import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.DeviceController
import com.benton.izukijs.controller.GestureStroke
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureDispatchTest {
    private class Backend(
        override val mode: ControlMode,
        val motion: Boolean = false,
        val accept: Boolean = true,
    ) : DeviceController {
        var gestures = 0
        var swipes = 0
        override fun capabilities() = setOf(Capability.GESTURE)
        override fun isReady() = true
        override fun supportsDisplayTarget() = mode == ControlMode.ROOT || mode == ControlMode.SHIZUKU
        override fun supportsGesture() = !supportsDisplayTarget()
        override fun supportsMultiTouch() = mode == ControlMode.ACCESSIBILITY
        override fun supportsMotionEvents() = motion
        override fun gesture(strokes: List<GestureStroke>): Boolean {
            gestures++
            return accept
        }
        override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
            swipes++
            return true
        }
    }

    private val log = LogBus(elapsed = { 0L }, logcat = { _, _ -> })
    private val path = "[[10,20,0],[60,90,100],[10,20,210],[10,20,900]]"

    @Test
    fun virtualDisplayKeepsMotionOnShellEvenWhenOtherBackendsAreReady() {
        for (mode in listOf(ControlMode.ROOT, ControlMode.SHIZUKU)) {
            val controllers = ControllerManager()
            val shell = Backend(mode, motion = true)
            val ble = Backend(ControlMode.HID)
            val service = Backend(ControlMode.ACCESSIBILITY)
            listOf(ble, service, shell).forEach { controllers.register(it) }
            controllers.targetDisplayId = 7
            val api = InputApi(controllers, log)
            assertTrue(api.gestureRaw(path))
            assertEquals(1, shell.gestures)
            assertEquals(0, shell.swipes + ble.gestures + service.gestures)
            controllers.setDisabledModes(setOf(mode))
            assertFalse(api.gestureRaw(path))
            assertEquals(0, ble.gestures + service.gestures)
        }
    }

    @Test
    fun failedMotionIsNotRetriedAsSwipeButMissingSupportStillFallsBack() {
        val controllers = ControllerManager()
        controllers.targetDisplayId = 3
        val api = InputApi(controllers, log)
        val failed = Backend(ControlMode.ROOT, motion = true, accept = false)
        controllers.register(failed)
        assertFalse(api.gestureRaw(path))
        assertEquals(1, failed.gestures)
        assertEquals(0, failed.swipes)
        val old = Backend(ControlMode.ROOT)
        controllers.register(old)
        assertTrue(api.gestureRaw("[[10,20,0],[60,90,100],[100,300,210]]"))
        assertEquals(0, old.gestures)
        assertEquals(1, old.swipes)
    }
}
