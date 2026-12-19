package com.benton.izukijs.core.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ImageToBitmapConverterTest {

    /** 模拟 ImageReader：每行 rowStride 字节，行尾填充 0xEE，按本机字节序。 */
    private fun paddedPlane(width: Int, height: Int, rowStride: Int, lastRowPadded: Boolean): ByteBuffer {
        val size = rowStride * (height - 1) + if (lastRowPadded) rowStride else width * 4
        val buf = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        for (y in 0 until height) {
            for (x in 0 until width) {
                buf.put((y * rowStride + x * 4 + 0), (10 + x).toByte()) // R
                buf.put((y * rowStride + x * 4 + 1), (20 + y).toByte()) // G
                buf.put((y * rowStride + x * 4 + 2), 0x30) // B
                buf.put((y * rowStride + x * 4 + 3), 0xFF.toByte()) // A
            }
            val padEnd = minOf(size, (y + 1) * rowStride)
            for (i in y * rowStride + width * 4 until padEnd) buf.put(i, 0xEE.toByte())
        }
        return buf
    }

    @Test
    fun packRowsKeepsRgbaByteOrderAndDropsPadding() {
        val width = 3
        val height = 2
        val src = paddedPlane(width, height, rowStride = 16, lastRowPadded = false)
        val dst = ByteBuffer.allocateDirect(width * 4 * height)

        ImageToBitmapConverter.packRows(src, width, height, 16, dst)

        assertEquals(0, dst.position())
        val out = ByteArray(width * 4 * height).also { dst.get(it) }
        val expected = byteArrayOf(
            10, 20, 0x30, -1, 11, 20, 0x30, -1, 12, 20, 0x30, -1,
            10, 21, 0x30, -1, 11, 21, 0x30, -1, 12, 21, 0x30, -1,
        )
        assertArrayEquals(expected, out)
    }

    @Test
    fun packRowsReusesLargerBufferAndLeavesSourceUntouched() {
        val src = paddedPlane(2, 3, rowStride = 12, lastRowPadded = true)
        src.position(5)
        val dst = ByteBuffer.allocateDirect(64)

        ImageToBitmapConverter.packRows(src, 2, 3, 12, dst)

        assertEquals(5, src.position())
        assertEquals(0, dst.position())
        // 第 2 行第 2 列的 R = 11、第 3 行第 1 列的 G = 22：行间没有混入填充字节。
        assertEquals(11.toByte(), dst.get(1 * 2 * 4 + 1 * 4 + 0))
        assertEquals(22.toByte(), dst.get(2 * 2 * 4 + 0 * 4 + 1))
        assertEquals(0xFF.toByte(), dst.get(2 * 2 * 4 + 1 * 4 + 3))
    }
}
