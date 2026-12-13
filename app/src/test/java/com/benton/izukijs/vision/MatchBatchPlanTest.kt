package com.benton.izukijs.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchBatchPlanTest {

    private fun items(json: String, maxMatches: Int = 200): List<BatchItem> {
        val parsed = MatchBatchPlan.parseItems(json, maxMatches)
        assertTrue("应为有效批次: $parsed", parsed is BatchParse.Valid)
        return (parsed as BatchParse.Valid).items
    }

    private fun invalidReason(json: String): String {
        val parsed = MatchBatchPlan.parseItems(json, 200)
        assertTrue("应为无效批次: $parsed", parsed is BatchParse.Invalid)
        return (parsed as BatchParse.Invalid).reason
    }

    @Test
    fun defaultsApplied() {
        val item = items("""[{"path":"/sdcard/0.png"}]""").single()
        // 未给 id 时为下标（数字）。
        assertEquals(0, item.id)
        assertEquals("/sdcard/0.png", item.path)
        assertEquals(MatchBatchPlan.DEFAULT_THRESHOLD, item.threshold, 0.0)
        assertNull(item.region)
        assertEquals(1, item.limit)
        assertTrue(item.options.isDefault)
        assertNull(item.failure)
    }

    @Test
    fun fieldsParsed() {
        val item = items(
            """[{"id":"d7","path":"/t/7.png","threshold":0.9,"limit":5,
                "region":{"x":10,"y":20,"w":30,"h":40},
                "preprocess":"color","color":"#FFFFFF","colorSim":0.9}]""",
        ).single()
        assertEquals("d7", item.id)
        assertEquals(0.9, item.threshold, 0.0)
        assertEquals(5, item.limit)
        assertEquals(BatchRegion(10, 20, 30, 40), item.region)
        assertEquals(TemplatePreprocess.COLOR, item.options.preprocess)
        assertEquals(0xFFFFFF, item.options.color)
        assertEquals(26, item.options.colorTolerance)
    }

    @Test
    fun widthWinsOverAlias() {
        val item = items("""[{"path":"a","region":{"x":1,"y":2,"width":3,"w":99,"height":4}}]""").single()
        assertEquals(BatchRegion(1, 2, 3, 4), item.region)
    }

    @Test
    fun limitCapped() {
        assertEquals(7, items("""[{"path":"a","limit":1000}]""", maxMatches = 7).single().limit)
        assertEquals(1, items("""[{"path":"a","limit":0}]""").single().limit)
    }

    @Test
    fun badItemsDoNotFailBatch() {
        val list = items(
            """[{"path":"ok"}, 5, {"id":"x"}, {"path":"p","preprocess":"color"},
                {"path":"p","region":"top"}, {"path":"p","threshold":"abc"}]""",
        )
        assertEquals(6, list.size)
        assertNull(list[0].failure)
        assertEquals(MatchBatchPlan.REASON_OPTIONS_INVALID, list[1].failure)
        assertEquals(1, list[1].id)
        assertEquals(MatchBatchPlan.REASON_TEMPLATE_MISSING, list[2].failure)
        assertEquals("x", list[2].id)
        assertEquals(MatchBatchPlan.REASON_OPTIONS_INVALID, list[3].failure)
        assertEquals(MatchBatchPlan.REASON_REGION_INVALID, list[4].failure)
        assertEquals(MatchBatchPlan.REASON_OPTIONS_INVALID, list[5].failure)
    }

    @Test
    fun batchLevelErrors() {
        assertEquals(MatchBatchPlan.REASON_ITEMS_INVALID, invalidReason("not json"))
        assertEquals(MatchBatchPlan.REASON_ITEMS_INVALID, invalidReason("{}"))
        assertEquals(MatchBatchPlan.REASON_ITEMS_INVALID, invalidReason("[]"))
        val many = (0..MatchBatchPlan.MAX_ITEMS).joinToString(",", "[", "]") { """{"path":"$it"}""" }
        assertEquals(MatchBatchPlan.REASON_TOO_MANY_ITEMS, invalidReason(many))
        val max = (1..MatchBatchPlan.MAX_ITEMS).joinToString(",", "[", "]") { """{"path":"$it"}""" }
        assertEquals(MatchBatchPlan.MAX_ITEMS, items(max).size)
    }

    @Test
    fun clampRegionLikeFindImage() {
        assertEquals(MatchWindow(0, 0, 1080, 2400), MatchBatchPlan.clampRegion(null, 1080, 2400))
        // 未给宽高时取截图宽高，再与截图求交。
        assertEquals(
            MatchWindow(100, 200, 980, 2200),
            MatchBatchPlan.clampRegion(BatchRegion(100, 200, null, null), 1080, 2400),
        )
        assertEquals(MatchWindow(0, 0, 50, 60), MatchBatchPlan.clampRegion(BatchRegion(-50, -40, 100, 100), 1080, 2400))
        assertEquals(MatchWindow(1000, 2300, 80, 100), MatchBatchPlan.clampRegion(BatchRegion(1000, 2300, 500, 500), 1080, 2400))
        assertNull(MatchBatchPlan.clampRegion(BatchRegion(0, 0, 0, 10), 1080, 2400))
        assertNull(MatchBatchPlan.clampRegion(BatchRegion(2000, 0, 10, 10), 1080, 2400))
        assertNull(MatchBatchPlan.clampRegion(BatchRegion(Int.MAX_VALUE, 0, Int.MAX_VALUE, 10), 1080, 2400))
    }

    @Test
    fun regionKeySharesSamePreprocessOnly() {
        val window = MatchWindow(0, 1800, 1080, 300)
        val white = TemplateMatchOptions(preprocess = TemplatePreprocess.COLOR, color = 0xFFFFFF)
        // 同区域同预处理共用一份；baseWidth / coarse 只影响模板，不影响区域预处理。
        assertEquals(
            MatchBatchPlan.regionKey(window, white),
            MatchBatchPlan.regionKey(window, white.copy(baseWidth = 720, coarse = true)),
        )
        assertTrue(MatchBatchPlan.regionKey(window, white) != MatchBatchPlan.regionKey(window, white.copy(color = 0)))
        assertTrue(
            MatchBatchPlan.regionKey(window, white) != MatchBatchPlan.regionKey(window.copy(y = 1801), white),
        )
    }

    @Test
    fun idKeepsJsonType() {
        val list = items("""[{"id":7,"path":"a"},{"id":"7","path":"a"},{"id":1.5,"path":"a"},{"id":null,"path":"a"}]""")
        assertEquals(7, list[0].id)
        assertEquals("7", list[1].id)
        assertEquals(1.5, list[2].id)
        assertEquals(3, list[3].id)
    }

    @Test
    fun templateCacheEntriesCountsDistinctVariants() {
        val digits = (0..9).joinToString(",", "[", "]") {
            """{"path":"/t/$it.png","preprocess":"color","color":"#FFFFFF"}"""
        }
        assertEquals(10, MatchBatchPlan.templateCacheEntries(items(digits)))
        // 同一模板同一预处理只算一格；粗搜单结果多一格；失败项不计。
        val mixed = items(
            """[{"path":"a"},{"path":"a"},{"path":"a","preprocess":"gray"},
                {"path":"b","preprocess":"gray","coarse":true},
                {"path":"c","preprocess":"gray","coarse":true,"limit":3},
                {"path":"d","preprocess":"color"}]""",
        )
        assertEquals(5, MatchBatchPlan.templateCacheEntries(mixed))
    }

    @Test
    fun frameCacheBudgetEvictsLeastRecentlyUsed() {
        val budget = FrameCacheBudget(100)
        budget.touch("a", 40)
        budget.touch("b", 40)
        assertTrue(budget.evictOverBudget().isEmpty())
        budget.touch("a", 40) // 访问 a，b 成为最久未用
        budget.touch("roi", 0)
        budget.touch("c", 40)
        assertEquals(120L, budget.totalBytes)
        assertEquals(listOf("b"), budget.evictOverBudget())
        assertEquals(80L, budget.totalBytes)
        // 单项超预算：全部淘汰后仍可继续使用，记账归零。
        budget.touch("huge", 500)
        val evicted = budget.evictOverBudget()
        assertTrue(evicted.contains("huge"))
        assertTrue(budget.totalBytes <= 100)
        budget.remove("c")
        budget.clear()
        assertEquals(0L, budget.totalBytes)
    }

    @Test
    fun failuresCarryIndexAndFieldOnly() {
        val list = items(
            """[{"path":"ok"},{"id":{"secret":"x"},"path":"p","preprocess":"color","color":"bad"},
                {"path":"p","region":5},{"id":"y"}]""",
        )
        assertEquals(listOf(0, 1, 2, 3), list.map { it.index })
        assertNull(list[0].field)
        assertEquals("color", list[1].field)
        assertEquals("region", list[2].field)
        assertEquals("path", list[3].field)
        // id 原样留给结果，但不进入用于日志的字段。
        assertTrue(list[1].id.toString().contains("secret"))
        assertTrue(list.none { it.field?.contains("secret") == true })
    }
}
