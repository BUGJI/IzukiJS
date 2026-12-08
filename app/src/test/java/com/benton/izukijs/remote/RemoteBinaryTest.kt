package com.benton.izukijs.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteBinaryTest {

    @Test
    fun fileChunkRoundTrips() {
        val payload = ByteArray(64 * 1024) { (it % 251).toByte() }
        val bytes = RemoteBinary.build(
            type = RemoteBinary.TYPE_FILE_CHUNK,
            flags = RemoteBinary.FLAG_LAST,
            channel = 7,
            seq = 42,
            payload = payload,
        )

        val frame = RemoteBinary.parse(bytes)!!
        assertEquals(RemoteBinary.TYPE_FILE_CHUNK, frame.type)
        assertEquals(RemoteBinary.FLAG_LAST, frame.flags)
        assertEquals(7, frame.channel)
        assertEquals(42, frame.seq)
        assertEquals(0, frame.ptsMs)
        assertArrayEquals(payload, frame.payload)
    }

    @Test
    fun videoConfigRoundTrips() {
        val frame = RemoteBinary.parse(
            RemoteBinary.build(
                type = RemoteBinary.TYPE_VIDEO_CONFIG,
                flags = RemoteBinary.FLAG_CONFIG,
                channel = 2,
                seq = 0,
                ptsMs = 123,
                payload = byteArrayOf(0, 0, 0, 1, 0x67),
            ),
        )!!
        assertEquals(RemoteBinary.TYPE_VIDEO_CONFIG, frame.type)
        assertEquals(2, frame.channel)
        assertEquals(123, frame.ptsMs)
    }

    @Test
    fun truncatedOrMismatchedFramesAreRejected() {
        val bytes = RemoteBinary.build(
            type = RemoteBinary.TYPE_FILE_CHUNK,
            channel = 1,
            seq = 0,
            payload = byteArrayOf(1, 2, 3),
        )
        assertNull(RemoteBinary.parse(bytes.copyOf(RemoteBinary.HEADER_SIZE - 1)))
        assertNull(RemoteBinary.parse(bytes.copyOf(bytes.size - 1)))
    }

    @Test
    fun oversizedPayloadIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            RemoteBinary.build(
                type = RemoteBinary.TYPE_FILE_CHUNK,
                channel = 1,
                seq = 0,
                payload = ByteArray(RemoteBinary.MAX_PAYLOAD + 1),
            )
        }
    }

    @Test
    fun invalidChannelIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            RemoteBinary.build(
                type = RemoteBinary.TYPE_FILE_CHUNK,
                channel = 0x10000,
                seq = 0,
                payload = ByteArray(0),
            )
        }
    }
}
