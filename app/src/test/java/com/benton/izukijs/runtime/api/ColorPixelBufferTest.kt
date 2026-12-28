package com.benton.izukijs.runtime.api

import com.benton.izukijs.vision.BatchRegion
import com.benton.izukijs.vision.MatchBatchPlan
import com.benton.izukijs.vision.MatchWindow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorPixelBufferTest {
    private val buffer = ColorPixelBuffer()
    private val red = 0xFFFF0000.toInt()

    @Test
    fun clipsBeforeMatchingAndRestoresCoordinates() {
        val region = MatchBatchPlan.parseRegion(JSONObject("""{"x":2,"y":1,"w":9,"h":2}"""))
        assertTrue(buffer.prepareDirectRead(region))
        val screen = intArrayOf(
            red, 0, 0, 0,
            0, 0, 0, red,
            0, 0, red - 0x10000, 0,
        )
        var copied = 0
        val clipped = buffer.read(region, 4, 3) { win, out ->
            for (row in 0 until win.height) {
                val start = (win.y + row) * 4 + win.x
                screen.copyInto(out, row * win.width, start, start + win.width)
                copied += win.width
            }
        }!!
        assertEquals(4, copied)
        assertEquals(MatchWindow(2, 1, 2, 2), clipped)
        assertEquals(listOf(ColorMatch(3, 1)), buffer.find(clipped, red, 0, 10))
        assertEquals(listOf(ColorMatch(3, 1), ColorMatch(2, 2)), buffer.find(clipped, red, 1, 10))
        assertEquals(listOf(ColorMatch(3, 1)), buffer.find(clipped, red, 1, 1))
        val tiny = buffer.read(BatchRegion(0, 1, 1, 1), 4, 3) { _, out -> out[0] = 0 }!!
        assertTrue(buffer.find(tiny, red, 0, 10).isEmpty())
    }

    @Test
    fun directReadIsBoundedAndInvalidRegionsDoNotReadPixels() {
        assertFalse(buffer.prepareDirectRead(null))
        assertFalse(buffer.prepareDirectRead(BatchRegion(0, 0, null, 10)))
        assertFalse(buffer.prepareDirectRead(BatchRegion(0, 0, Int.MAX_VALUE, 8)))
        assertFalse(buffer.prepareDirectRead(BatchRegion(0, 0, 512, 513)))
        assertTrue(buffer.prepareDirectRead(BatchRegion(0, 0, 512, 512)))
        for (r in listOf(BatchRegion(10, 8, 1, 1), BatchRegion(0, 0, -1, 5))) {
            assertNull(buffer.read(r, 8, 8) { _, _ -> error("区域越界时不应读取像素") })
        }
    }
}
