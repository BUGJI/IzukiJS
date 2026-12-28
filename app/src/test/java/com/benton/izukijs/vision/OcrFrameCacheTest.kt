package com.benton.izukijs.vision

import com.benton.izukijs.ocr.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class OcrFrameCacheTest {
    private val roi = Box(1, 2, 40, 50)
    private val spec = VisionSpecParser.parse("""{"type":"OCR","expected":"开始"}""") as OcrSpec
    private val line = OcrLine("开始", 0, 1, 10, 6)

    @Test
    fun sharesRawLinesOnlyForEquivalentPreprocessingWithinOneFrame() {
        val frame = OcrFrameCache()
        fun filter() = ColorFilterSpec(4, listOf(intArrayOf(0, 1, 2) to intArrayOf(8, 9, 10)))
        val key = frame.key(roi, spec.copy(colorFilter = filter()))!!
        val lines = listOf(line)
        frame.put(key, lines)
        val other = spec.copy(colorFilter = filter(), expected = listOf("结束"), threshold = .9, replace = listOf("a" to "b"))
        assertSame(lines, frame[frame.key(roi, other)!!])
        assertNotEquals(key, frame.key(roi, other.copy(onlyRec = true)))
        assertNotEquals(key, frame.key(roi.copy(left = 2), other))
        assertNotEquals(key, frame.key(roi, spec))
        assertNotEquals(key, frame.key(roi, other.copy(colorFilter = filter().copy(method = 40))))
        other.colorFilter!!.ranges.first().first[0] = 1
        assertNotEquals(key, frame.key(roi, other))
        assertNull(OcrFrameCache()[key])
    }

    @Test
    fun boundsStorageWithoutConfusingEmptyAndMissingResults() {
        val frame = OcrFrameCache()
        val key = frame.key(roi, spec)!!
        frame.put(key, List(1025) { line })
        frame.put(key, listOf(line.copy(text = "a".repeat(65537))))
        assertNull(frame[key])
        frame.put(key, emptyList())
        assertEquals(emptyList<OcrLine>(), frame[key])
        repeat(8) { i -> frame.put(key.copy(roi = roi.copy(top = i + 3)), listOf(line)) }
        assertNull(frame[key.copy(roi = roi.copy(top = 10))])
    }
}
