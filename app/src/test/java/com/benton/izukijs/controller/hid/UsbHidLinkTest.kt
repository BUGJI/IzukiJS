package com.benton.izukijs.controller.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbHidLinkTest {

    private class FakeLink(override val isReady: Boolean) : HidLink {
        val sent = mutableListOf<ByteArray>()
        override fun send(payload: ByteArray): Boolean = isReady.also { if (it) sent.add(payload) }
        override fun supportsGesture(): Boolean = true
    }

    @Test
    fun readsFirmwareVersionFromInterfaceName() {
        assertEquals("0.1.0", UsbHidLink.parseFirmwareVersion("Izuki Control fw=0.1.0"))
        assertEquals("1.2.3-rc1", UsbHidLink.parseFirmwareVersion(" Izuki Control fw=1.2.3-rc1 "))
        assertNull(UsbHidLink.parseFirmwareVersion("Izuki Control"))
        assertNull(UsbHidLink.parseFirmwareVersion("Izuki Control fw="))
        assertNull(UsbHidLink.parseFirmwareVersion("Izuki Control fw=0.1.0 extra"))
        assertNull(UsbHidLink.parseFirmwareVersion(null))
    }

    @Test
    fun matchesBoardBeforeAndAfterPermission() {
        assertTrue(UsbHidLink.matchesBoard(0x303a, 0x4004, "Izuki USB HID"))
        // 未授权时部分系统读不到产品名：按 VID/PID 放行。
        assertTrue(UsbHidLink.matchesBoard(0x303a, 0x4004, null))
        assertFalse(UsbHidLink.matchesBoard(0x303a, 0x4004, "Other"))
        assertFalse(UsbHidLink.matchesBoard(0x303a, 0x4003, "Izuki USB OTG HID"))
        assertFalse(UsbHidLink.matchesBoard(0x303a, 0x4003, null))
    }

    @Test
    fun summaryNamesTheUsbBoard() {
        val ack = HidProtocol.HandshakeAck(version = 3, width = 32767, height = 32767)
        assertEquals("USB HID 板 v0.1.0，协议 v3，数位板 32767x32767", UsbHidLink.boardSummary("0.1.0", ack))
        assertEquals("USB HID 板（版本未知），协议 v3，数位板 32767x32767", UsbHidLink.boardSummary(null, ack))
    }

    @Test
    fun usbWinsOnlyWhenReady() {
        val bluetooth = FakeLink(isReady = true)
        val usbReady = FakeLink(isReady = true)
        val usbIdle = FakeLink(isReady = false)
        assertSame(usbReady, HidController.selectLink(bluetooth, usbReady))
        assertSame(bluetooth, HidController.selectLink(bluetooth, usbIdle))
        assertSame(bluetooth, HidController.selectLink(bluetooth, null))
        // 两条都不就绪：落到蓝牙，发送失败，不会误走 USB。
        val bluetoothIdle = FakeLink(isReady = false)
        assertSame(bluetoothIdle, HidController.selectLink(bluetoothIdle, usbIdle))
    }

    @Test
    fun textChunksFitOneFirmwareFrame() {
        val frame = HidProtocol.text(ByteArray(HidController.MAX_TEXT_CHUNK_BYTES) { 'a'.code.toByte() })
        assertEquals(HidProtocol.MAX_FRAME_BYTES, frame.size)
        assertEquals(frame.size + UsbHidFraming.OVERHEAD, UsbHidFraming.encode(frame)!!.size)
    }
}
