package com.benton.izukijs.controller

import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureRoutingTest {
    private class Backend(
        override val mode: ControlMode,
        private val ready: Boolean = true,
    ) : DeviceController {
        override fun isReady() = ready
        override fun capabilities() = setOf(Capability.GESTURE)
        override fun supportsGesture() = mode in setOf(ControlMode.HID, ControlMode.USB_HID, ControlMode.ACCESSIBILITY)
        override fun supportsMultiTouch() = mode == ControlMode.ACCESSIBILITY
    }

    private val ble = Backend(ControlMode.HID)
    private val usb = Backend(ControlMode.USB_HID)
    private val accessibility = Backend(ControlMode.ACCESSIBILITY)
    private val all = listOf(ble, usb, accessibility)

    @Test
    fun prefersSimultaneousTouchForMultipleStrokesOnly() {
        assertEquals(listOf(usb, ble, accessibility), GestureRouting.candidates(usb, all, { false }, null, false))
        assertEquals(listOf(accessibility, usb, ble), GestureRouting.candidates(usb, all, { false }, null, true))
        for (mode in listOf(ControlMode.ROOT, ControlMode.SHIZUKU)) {
            assertEquals(accessibility, GestureRouting.candidates(Backend(mode), all, { false }, null, true).first())
        }
    }

    @Test
    fun respectsDisabledUnavailableAndVirtualDisplay() {
        val candidates = GestureRouting.candidates(ble, all, { it == ControlMode.ACCESSIBILITY }, null, true)
        assertEquals(listOf(ble, usb), candidates)
        assertTrue(GestureRouting.candidates(ble, all, { false }, 3, true).isEmpty())
        val offline = Backend(ControlMode.ACCESSIBILITY, false)
        assertTrue(GestureRouting.candidates(offline, listOf(offline), { false }, null, true).isEmpty())
    }

    @Test
    fun preservesSimpleSwipeAndHoldFastPaths() {
        val a = GesturePoint(5f, 5f, 0)
        val b = GesturePoint(15f, 30f, 20)
        fun needs(vararg points: GesturePoint) = GestureRouting.needsMotionEvents(listOf(GestureStroke(points.toList())))
        assertFalse(needs(a, b))
        assertFalse(needs(a, a.copy(timeMs = 30), a.copy(timeMs = 90)))
        assertTrue(needs(a, b, b.copy(timeMs = 300)))
        assertTrue(needs(a, b, a.copy(timeMs = 45)))
        assertFalse(GestureRouting.needsMotionEvents(List(2) { GestureStroke(listOf(a, b, a.copy(timeMs = 45))) }))
    }
}
