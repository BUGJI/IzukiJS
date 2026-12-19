package com.benton.izukijs.controller.hid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 与固件主机测试 lab/tests/usb_hid_frame/frame_test.c 共用同一组标准字节：
 * App 编出的帧固件能收，固件编出的帧 App 能解。
 */
class UsbHidFramingTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun decodeAll(decoder: UsbHidFraming.Decoder, data: ByteArray, nowMs: Long = 0L): List<UsbHidFraming.Result> =
        data.toList().mapNotNull { decoder.feed(it.toInt(), nowMs) }

    @Test
    fun crcMatchesSmbusCheckValue() {
        assertEquals(0xF4, UsbHidFraming.crc8("123456789".toByteArray()))
    }

    @Test
    fun encodeMatchesFirmwareGoldenVectors() {
        assertArrayEquals(bytes(0xA5, 0x01, 0x00, 0x07, 0x7E), UsbHidFraming.encode(HidProtocol.ping()))
        assertArrayEquals(bytes(0xA5, 0x02, 0x00, 0x01, 0x02, 0x37), UsbHidFraming.encode(HidProtocol.handshake()))
        assertArrayEquals(
            bytes(0xA5, 0x07, 0x00, 0x03, 0x10, 0x00, 0x20, 0x00, 0x32, 0x00, 0x8D),
            UsbHidFraming.encode(HidProtocol.tap(0x10, 0x20, 0x32)),
        )
    }

    @Test
    fun decodesFirmwareHandshakeAck() {
        val decoder = UsbHidFraming.Decoder()
        val results = decodeAll(decoder, bytes(0xA5, 0x06, 0x00, 0x81, 0x03, 0xFF, 0x7F, 0xFF, 0x7F, 0x55))
        val frame = results.single() as UsbHidFraming.Result.Frame
        val ack = HidProtocol.parseHandshakeAck(frame.payload)!!
        assertEquals(3, ack.version)
        assertEquals(32767, ack.width)
        assertEquals(32767, ack.height)
    }

    @Test
    fun rejectsEmptyAndOversizedPayloads() {
        assertNull(UsbHidFraming.encode(ByteArray(0)))
        assertNull(UsbHidFraming.encode(ByteArray(HidProtocol.MAX_FRAME_BYTES + 1)))
        val max = UsbHidFraming.encode(ByteArray(HidProtocol.MAX_FRAME_BYTES) { it.toByte() })!!
        val frame = decodeAll(UsbHidFraming.Decoder(), max).single() as UsbHidFraming.Result.Frame
        assertEquals(HidProtocol.MAX_FRAME_BYTES, frame.payload.size)
    }

    @Test
    fun skipsGarbageAndRecoversAfterBadCrcOrLength() {
        val good = UsbHidFraming.encode(HidProtocol.tap(1, 2, 3))!!
        val corrupt = good.copyOf().also { it[5] = (it[5].toInt() xor 0x40).toByte() }
        val decoder = UsbHidFraming.Decoder()
        val results = decodeAll(decoder, bytes(0x00, 0x13) + corrupt + bytes(0xA5, 0x00, 0x00) + bytes(0xA5, 0x05, 0x01) + good)
        assertEquals(UsbHidFraming.Result.BadCrc, results[0])
        assertEquals(UsbHidFraming.Result.BadLength, results[1])
        assertEquals(UsbHidFraming.Result.BadLength, results[2])
        assertArrayEquals(HidProtocol.tap(1, 2, 3), (results[3] as UsbHidFraming.Result.Frame).payload)
        assertEquals(4, results.size)
        assertEquals(2L, decoder.skippedBytes)
    }

    @Test
    fun dropsPartialFrameAfterGap() {
        val good = UsbHidFraming.encode(HidProtocol.ping())!!
        val decoder = UsbHidFraming.Decoder()
        assertTrue(decodeAll(decoder, good.copyOfRange(0, 3), 1_000L).isEmpty())
        assertEquals(UsbHidFraming.Result.Timeout, decoder.feed(good[0].toInt(), 1_000L + UsbHidFraming.GAP_MS + 1))
        val rest = decodeAll(decoder, good.copyOfRange(1, good.size), 1_000L + UsbHidFraming.GAP_MS + 2)
        assertTrue(rest.single() is UsbHidFraming.Result.Frame)
    }
}
