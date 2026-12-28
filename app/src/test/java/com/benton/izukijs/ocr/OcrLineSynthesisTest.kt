package com.benton.izukijs.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrLineSynthesisTest {

    private fun block(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        confidence: Double? = null,
    ) = OcrBlock(text, left, top, right, bottom, confidence)

    @Test
    fun joinsBlocksOnSameRow() {
        val blocks = listOf(
            block("Read", 100, 100, 200, 130),
            block("timed", 210, 101, 300, 131),
            block("out", 310, 99, 380, 129),
        )
        val lines = OcrLineSynthesis.synthesize(blocks)
        assertEquals(1, lines.size)
        val line = lines.first()
        assertEquals(100, line.left)
        assertEquals(380, line.right)
        assertEquals(3, line.blockCount)
        assertTrue(line.text.contains("Read"))
    }

    @Test
    fun expandingRowBoundsAffectLaterBlocksAndSegmentGaps() {
        // B 扩大上下边界后 C 才能并入第一行，且 A 与 B 之间的间距未超过扩展后的行高阈值。
        val blocks = listOf(
            block("C", 80, 23, 90, 33),
            block("A", 0, 10, 10, 20),
            block("B", 50, 5, 60, 29),
            block("D", 0, 50, 10, 60),
        )
        val lines = OcrLineSynthesis.synthesize(blocks)
        assertEquals(listOf("A B C", "D"), lines.map { it.text })
        assertEquals(5, lines.first().top)
        assertEquals(33, lines.first().bottom)
    }

    @Test
    fun doesNotJoinDifferentRows() {
        val blocks = listOf(
            block("first", 100, 100, 200, 130),
            block("second", 100, 200, 220, 230),
        )
        val lines = OcrLineSynthesis.synthesize(blocks)
        assertEquals(2, lines.size)
    }

    @Test
    fun splitsFarApartColumns() {
        val blocks = listOf(
            block("left", 100, 100, 200, 130),
            block("right", 900, 100, 1000, 130),
        )
        val lines = OcrLineSynthesis.synthesize(blocks)
        assertEquals(2, lines.size)
    }

    @Test
    fun maxGapYCanMergeBlocksWithSlightJitter() {
        val blocks = listOf(
            block("微信团队", 100, 100, 300, 128),
            block("搜索", 310, 116, 400, 144),
        )
        assertEquals(2, OcrLineSynthesis.synthesize(blocks).size)
        val merged = OcrLineSynthesis.synthesize(
            blocks,
            OcrLineSynthesis.Options(maxGapY = 18),
        )
        assertEquals(1, merged.size)
        assertEquals(2, merged.first().blockCount)
    }

    @Test
    fun maxGapXControlsSameRowSplitting() {
        val blocks = listOf(
            block("left", 100, 100, 200, 130),
            block("right", 400, 100, 500, 130),
        )
        assertEquals(2, OcrLineSynthesis.synthesize(blocks).size)
        val merged = OcrLineSynthesis.synthesize(
            blocks,
            OcrLineSynthesis.Options(maxGapX = 250),
        )
        assertEquals(1, merged.size)
        assertEquals("left right", merged.first().text)
    }

    @Test
    fun readingOrderIsTopThenLeft() {
        val blocks = listOf(
            block("B", 500, 200, 600, 230),
            block("A", 100, 100, 200, 130),
            block("C", 100, 300, 200, 330),
        )
        val lines = OcrLineSynthesis.synthesize(blocks)
        assertEquals(listOf("A", "B", "C"), lines.map { it.text })
    }

    @Test
    fun matchesAcrossJoinedBlocksIgnoringWhitespace() {
        val lines = listOf(OcrLine("Read timed out", 100, 100, 500, 140))
        val matches = OcrMatcher.match(lines, "Read timed out")
        assertEquals(1, matches.size)
        assertFalse(matches.first().fuzzy)
    }

    @Test
    fun fuzzyMatchesOcrTypo() {
        val lines = listOf(OcrLine("并发三个请求,只有", 100, 100, 500, 140))
        val matches = OcrMatcher.match(lines, "并发三个靖求")
        assertEquals(1, matches.size)
        assertTrue(matches.first().fuzzy)
        assertTrue(matches.first().similarity > 0.5)
    }

    @Test
    fun fuzzyFindsInteriorInsertionsAndDeletionsButPrefersExactLines() {
        val inserted = OcrLine("提示 开始新识别 详情", 0, 0, 400, 40)
        val deleted = OcrLine("提示 开识别 详情", 0, 50, 400, 90)
        val exact = OcrLine("开始 识别", 0, 100, 400, 140)
        val hits = OcrMatcher.match(listOf(inserted, deleted), "开始识别")
        assertEquals(listOf(inserted, deleted), hits.map { it.line })
        assertTrue(hits.all { it.fuzzy && it.similarity == 0.75 })
        assertEquals(listOf(OcrLineMatch(exact)), OcrMatcher.match(listOf(inserted, exact), "开始识别"))
    }

    @Test
    fun fuzzyKeepsWholeShortLinesAndPicksBestLongWindow() {
        fun line(text: String) = OcrLine(text, 0, 0, 400, 40)
        assertTrue(OcrMatcher.match(listOf(line("无匹配")), "搜").isEmpty())
        assertTrue(OcrMatcher.match(listOf(line("XABCDEFG")), "ABCDEFGH").isNotEmpty())
        assertTrue(OcrMatcher.match(listOf(line("XYABCDEF")), "ABCDEFGH").isEmpty())
        val result = OcrMatcher.match(listOf(line("ABXXEFGH / ABCDEFGX")), "ABCDEFGH").single()
        assertEquals(0.875, result.similarity, 0.0)
    }

    @Test
    fun fuzzyCanBeDisabled() {
        val lines = listOf(OcrLine("请求", 100, 100, 200, 140))
        assertTrue(OcrMatcher.match(lines, "靖求").isNotEmpty())
        assertTrue(OcrMatcher.match(lines, "靖求", fuzzy = false).isEmpty())
    }

    @Test
    fun lowConfidenceBlocksCanBeIgnored() {
        val lines = listOf(OcrLine("验证码 1234", 100, 100, 400, 140, confidence = 0.3))
        assertTrue(OcrMatcher.match(lines, "验证码", minConfidence = 0.5).isEmpty())
        assertEquals(1, OcrMatcher.match(lines, "验证码", minConfidence = 0.2).size)
    }
}
