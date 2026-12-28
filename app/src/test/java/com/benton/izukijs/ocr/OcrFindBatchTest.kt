package com.benton.izukijs.ocr

import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrFindBatchTest {
    @Test
    fun recognizesOnceKeepsOrderAndConvertsCentersToScreenCoordinates() {
        val queries = JSONArray("""["确认支付", "无此项", "重试", "确认 支付"]""")
        val batch = OcrFindBatch.parse(queries, JSONObject("""{"fuzzy":false,"threshold":0.8}"""))!!
        val blocks = listOf(
            OcrBlock("重试", 0, 0, 20, 10, .4),
            OcrBlock("确认", 0, 30, 20, 40),
            OcrBlock("支付", 20, 30, 40, 40),
            OcrBlock("重试", 0, 60, 20, 70, .9),
        )
        var calls = 0
        val results = batch.find(100, 200) {
            calls++
            OcrResult("", blocks)
        }!!.getJSONArray("results")
        assertEquals(1, calls)
        assertEquals(4, results.length())
        val first = results.getJSONObject(0)
        assertEquals(120, first.getInt("x"))
        assertEquals(235, first.getInt("y"))
        assertEquals(40, first.getInt("width"))
        assertEquals(10, first.getInt("height"))
        assertTrue(results.isNull(1))
        assertEquals(265, results.getJSONObject(2).getInt("y"))
        assertEquals(first.toString(), results.getJSONObject(3).toString())

        // 下一次请求不能复用上次文字，无文字的帧和识别失败也可区分。
        val empty = batch.find(0, 0) { OcrResult("", emptyList()) }!!
        assertEquals("[null,null,null,null]", empty.getJSONArray("results").toString())
        assertNull(batch.find(0, 0) { null })
    }

    @Test
    fun rejectsInvalidBatchesBeforeRecognition() {
        for (json in listOf("[]", "[null]", "[123]", """[" "]""", """["ok",false]""")) {
            assertNull(OcrFindBatch.parse(JSONArray(json), JSONObject()))
        }
        val queries = JSONArray().put("ok")
        for (json in listOf(
            """{"roi":[]}""", """{"roi":{"width":"x"}}""", """{"roi":{"w":0.2}}""",
            """{"threshold":2}""", """{"fuzzy":1}""",
        )) {
            assertNull(OcrFindBatch.parse(queries, JSONObject(json)))
        }
        assertNull(OcrFindBatch.parse(JSONArray().put("x".repeat(257)), JSONObject()))
        val items = JSONArray()
        repeat(64) { items.put("ok") }
        assertTrue(OcrFindBatch.parse(items, JSONObject()) != null)
        assertNull(OcrFindBatch.parse(items.put("ok"), JSONObject()))
    }

    @Test
    fun exactBeatsEarlierFuzzyAndNormalizedDuplicatesShareTheResult() {
        val near = OcrLine("读取超时", 0, 0, 4, 2)
        val exact = OcrLine("读取超市", 0, 10, 4, 12)
        val hits = OcrMatcher.findFirstBatch(listOf(near, exact), listOf("读取超市", "读取 超市", "读取消时"))
        assertEquals(OcrLineMatch(exact), hits[0])
        assertTrue(hits[0] === hits[1])
        assertTrue(hits[2]!!.fuzzy)
        assertEquals(near, hits[2]!!.line)
    }

    @Test
    fun batchMatchesRepeatedScalarSearch() {
        val random = Random(114)
        fun word() = List(random.nextInt(1, 12)) { "AbC甲乙丙 ".random(random) }.joinToString("")
        repeat(50) {
            val lines = List(12) { i -> OcrLine(word(), 0, i, 8, i + 1, if (i % 3 == 0) null else random.nextDouble()) }
            val queries = List(10) { word() } + listOf(lines.last().text, "ABC", "a b c")
            for (fuzzy in listOf(false, true)) {
                val expected = queries.map { OcrMatcher.match(lines, it, fuzzy, .6).firstOrNull() }
                assertEquals(expected, OcrMatcher.findFirstBatch(lines, queries, fuzzy, .6))
            }
        }
    }
}
