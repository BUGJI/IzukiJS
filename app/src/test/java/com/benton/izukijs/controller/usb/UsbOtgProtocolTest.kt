package com.benton.izukijs.controller.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbOtgProtocolTest {
    private val nonce = "1020304050607080"

    @Test
    fun mapsOnlyFiniteCoordinatesOnScreen() {
        assertEquals(0, UsbOtgProtocol.axis(0.0, 1200))
        assertEquals(32767, UsbOtgProtocol.axis(1199.0, 1200))
        assertEquals(16384, UsbOtgProtocol.axis(599.5, 1200))
        assertNull(UsbOtgProtocol.axis(1200.0, 1200))
        assertNull(UsbOtgProtocol.axis(-1.0, 1200))
        assertNull(UsbOtgProtocol.axis(Double.NaN, 1200))
        assertNull(UsbOtgProtocol.axis(Double.POSITIVE_INFINITY, 1200))
        assertNull(UsbOtgProtocol.axis(0.0, 1))
    }

    @Test
    fun emitsProtocolFramesWithFixedWidthHex() {
        assertEquals("IZUKI-HELLO $nonce\n", UsbOtgProtocol.hello(nonce).decodeToString())
        assertEquals("IZUKI-TAP $nonce 000a 7fff\n", UsbOtgProtocol.tap(nonce, 10, 32767).decodeToString())
    }

    @Test
    fun rejectsStaleAndMalformedRepliesAndRequiresNewline() {
        val reader = UsbOtgProtocol.Reader(nonce)
        val malformed = "IZUKI-TAP-SENT 0000000000000000\n" + "x".repeat(65) +
            "IZUKI-TAP-SENT $nonce\n" + "\u0000IZUKI-TAP-SENT $nonce\n"
        malformed.forEach { assertNull(reader.offer(it.code)) }
        "IZUKI-TAP-SENT $nonce".forEach { assertNull(reader.offer(it.code)) }
        assertEquals(UsbOtgProtocol.Reply.SENT, reader.offer('\n'.code))
    }

    @Test
    fun distinguishesReadyFromTouchAndFailure() {
        val reader = UsbOtgProtocol.Reader(nonce)
        val replies = "IZUKI-READY $nonce\nIZUKI-TAP-FAILED $nonce\n"
            .mapNotNull { reader.offer(it.code) }
        assertEquals(listOf(UsbOtgProtocol.Reply.READY, UsbOtgProtocol.Reply.FAILED), replies)
    }
}
