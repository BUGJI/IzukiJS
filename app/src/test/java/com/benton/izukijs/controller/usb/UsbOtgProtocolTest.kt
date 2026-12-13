package com.benton.izukijs.controller.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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
        val malformed = "IZUKI-TAP-SENT 0000000000000000\n" + "x".repeat(161) +
            "IZUKI-TAP-SENT $nonce\n" + "\u0000IZUKI-TAP-SENT $nonce\n"
        malformed.forEach { assertNull(reader.offer(it.code)) }
        "IZUKI-TAP-SENT $nonce".forEach { assertNull(reader.offer(it.code)) }
        assertEquals(UsbOtgProtocol.Reply.SENT, reader.offer('\n'.code))
    }

    @Test
    fun parsesFirmwareCapsLineAndLongerFutureCapsLine() {
        // 与 firmware/usb_otg_hid/izuki_otg_core.h 的 IZUKI_OTG_CAPS 一致。
        val current = UsbOtgProtocol.Reader(nonce)
        val currentReplies = "IZUKI-CAPS $nonce v2 TAP DOWN MOVE UP BOOTLOADER\nIZUKI-READY $nonce\n"
            .mapNotNull { current.offer(it.code) }
        assertEquals(listOf(UsbOtgProtocol.Reply.READY), currentReplies)
        assertEquals(true, current.caps?.supportsContact)

        // 固件以后多几个动词，CAPS 行超过 64 字符也不能被丢弃。
        val future = UsbOtgProtocol.Reader(nonce)
        "IZUKI-CAPS $nonce v2 TAP DOWN MOVE UP BOOTLOADER PING STATUS MULTITOUCH\nIZUKI-READY $nonce\n"
            .forEach { future.offer(it.code) }
        assertEquals(true, future.caps?.supportsContact)
    }

    @Test
    fun readsFirmwareVersionFromInfoLine() {
        // 与 firmware/usb_otg_hid/izuki_otg_core.h 的 HELLO 回复顺序一致：CAPS、INFO、READY。
        val reader = UsbOtgProtocol.Reader(nonce)
        val replies = ("IZUKI-CAPS $nonce v2 TAP DOWN MOVE UP BOOTLOADER\n" +
            "IZUKI-INFO $nonce fw=1.0.0\n" + "IZUKI-READY $nonce\n").mapNotNull { reader.offer(it.code) }
        assertEquals(listOf(UsbOtgProtocol.Reply.READY), replies)
        assertEquals("1.0.0", reader.firmwareVersion)

        // 旧固件没有 INFO 行。
        val legacy = UsbOtgProtocol.Reader(nonce)
        "IZUKI-CAPS $nonce v2 TAP DOWN MOVE UP\nIZUKI-READY $nonce\n".forEach { legacy.offer(it.code) }
        assertNull(legacy.firmwareVersion)
    }

    @Test
    fun ignoresForeignOrMalformedInfoLines() {
        assertNull(UsbOtgProtocol.parseFirmwareVersion("IZUKI-INFO 0000000000000000 fw=1.0.0", nonce))
        assertNull(UsbOtgProtocol.parseFirmwareVersion("IZUKI-INFO $nonce build=abc", nonce))
        assertNull(UsbOtgProtocol.parseFirmwareVersion("IZUKI-INFO $nonce fw=", nonce))
        assertNull(UsbOtgProtocol.parseFirmwareVersion("IZUKI-INFO $nonce fw=1.0<script>", nonce))
        assertEquals("1.2.3", UsbOtgProtocol.parseFirmwareVersion("IZUKI-INFO $nonce fw=1.2.3 extra=1", nonce))
    }

    @Test
    fun boardIsMatchedByTheFirmwareProductName() {
        // 与 firmware/usb_otg_hid/usb_otg_hid.ino 的 USB.productName 一致；界面叫 USB HID，但这里不能跟着改。
        assertEquals("Izuki USB OTG HID", UsbOtgManager.USB_OTG_PRODUCT_NAME)
        assertEquals(0x303a, UsbOtgManager.USB_OTG_VID)
        assertEquals(0x4003, UsbOtgManager.USB_OTG_PID)
    }

    @Test
    fun boardSummaryNamesVersionAndAbilities() {
        val v2 = UsbOtgProtocol.Caps(2, setOf(UsbOtgProtocol.Verb.TAP, UsbOtgProtocol.Verb.DOWN, UsbOtgProtocol.Verb.MOVE, UsbOtgProtocol.Verb.UP))
        assertEquals("USB HID 板 v1.0.0，协议 v2（点击 / 滑动 / 长按）", UsbOtgManager.boardSummary("1.0.0", v2))
        assertEquals("USB HID 板（版本未知，旧固件），协议 v1（仅点击）", UsbOtgManager.boardSummary(null, UsbOtgProtocol.Caps.LEGACY))
    }

    @Test
    fun distinguishesReadyFromTouchAndFailure() {
        val reader = UsbOtgProtocol.Reader(nonce)
        val replies = "IZUKI-READY $nonce\nIZUKI-TAP-FAILED $nonce\n"
            .mapNotNull { reader.offer(it.code) }
        assertEquals(listOf(UsbOtgProtocol.Reply.READY, UsbOtgProtocol.Reply.FAILED), replies)
    }

    @Test
    fun emitsContactFramesMatchingFirmwareGrammar() {
        assertEquals("IZUKI-DOWN $nonce 0000 7fff\n", UsbOtgProtocol.down(nonce, 0, 32767).decodeToString())
        assertEquals("IZUKI-MOVE $nonce 0100 0abc\n", UsbOtgProtocol.move(nonce, 256, 2748).decodeToString())
        assertEquals("IZUKI-UP $nonce\n", UsbOtgProtocol.up(nonce).decodeToString())
        // 越界坐标与非法 nonce 不能编码成帧（板端也会丢弃）。
        assertThrows(IllegalArgumentException::class.java) { UsbOtgProtocol.down(nonce, 32768, 0) }
        assertThrows(IllegalArgumentException::class.java) { UsbOtgProtocol.move(nonce, 0, -1) }
        assertThrows(IllegalArgumentException::class.java) { UsbOtgProtocol.up("1020304050607O80") }
        assertThrows(IllegalArgumentException::class.java) { UsbOtgProtocol.tap("ABCDEF0123456789", 0, 0) }
    }

    @Test
    fun readerMatchesOnlyTheExpectedVerb() {
        val reader = UsbOtgProtocol.Reader(nonce, UsbOtgProtocol.Verb.MOVE)
        val replies = "IZUKI-TAP-SENT $nonce\nIZUKI-DOWN-SENT $nonce\nIZUKI-MOVE-FAILED $nonce\nIZUKI-MOVE-SENT $nonce\n"
            .mapNotNull { reader.offer(it.code) }
        assertEquals(listOf(UsbOtgProtocol.Reply.FAILED, UsbOtgProtocol.Reply.SENT), replies)
        val up = UsbOtgProtocol.Reader(nonce, UsbOtgProtocol.Verb.UP)
        assertEquals(
            listOf(UsbOtgProtocol.Reply.SENT),
            "IZUKI-UP-SENT 0000000000000000\nIZUKI-UP-SENT $nonce\n".mapNotNull { up.offer(it.code) },
        )
    }

    @Test
    fun helloCapturesCapsBeforeReady() {
        val reader = UsbOtgProtocol.Reader(nonce)
        val replies = "IZUKI-CAPS $nonce v2 TAP DOWN MOVE UP\nIZUKI-READY $nonce\n".mapNotNull { reader.offer(it.code) }
        assertEquals(listOf(UsbOtgProtocol.Reply.READY), replies)
        val caps = reader.caps!!
        assertEquals(2, caps.version)
        assertTrue(caps.supportsContact)
    }

    @Test
    fun legacyFirmwareHasNoCapsAndOnlyTap() {
        val reader = UsbOtgProtocol.Reader(nonce)
        assertEquals(UsbOtgProtocol.Reply.READY, "IZUKI-READY $nonce\n".mapNotNull { reader.offer(it.code) }.single())
        assertNull(reader.caps)
        assertFalse(UsbOtgProtocol.Caps.LEGACY.supportsContact)
    }

    @Test
    fun parsesCapsStrictlyButToleratesUnknownVerbs() {
        val future = UsbOtgProtocol.parseCaps("IZUKI-CAPS $nonce v3 TAP DOWN MOVE UP PINCH", nonce)!!
        assertEquals(3, future.version)
        assertTrue(future.supportsContact)
        val partial = UsbOtgProtocol.parseCaps("IZUKI-CAPS $nonce v2 TAP DOWN", nonce)!!
        assertFalse(partial.supportsContact)
        // v1 即使声明了动词也不启用触点模式。
        assertFalse(UsbOtgProtocol.parseCaps("IZUKI-CAPS $nonce v1 TAP DOWN MOVE UP", nonce)!!.supportsContact)
        assertNull(UsbOtgProtocol.parseCaps("IZUKI-CAPS 0000000000000000 v2 TAP DOWN MOVE UP", nonce))
        assertNull(UsbOtgProtocol.parseCaps("IZUKI-CAPS $nonce 2 TAP DOWN MOVE UP", nonce))
        assertNull(UsbOtgProtocol.parseCaps("IZUKI-CAPS $nonce v0 TAP", nonce))
        assertNull(UsbOtgProtocol.parseCaps("IZUKI-CAPS $nonce vx TAP", nonce))
        assertNull(UsbOtgProtocol.parseCaps("IZUKI-CAPS $nonce", nonce))
        // 其他 nonce 的 CAPS 不会被记入本次会话。
        val reader = UsbOtgProtocol.Reader(nonce)
        "IZUKI-CAPS 0000000000000000 v2 TAP DOWN MOVE UP\nIZUKI-READY $nonce\n".forEach { reader.offer(it.code) }
        assertNull(reader.caps)
    }
}
