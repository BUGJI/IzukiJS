package com.benton.izukijs.vision

import java.util.PriorityQueue
import kotlin.math.ceil

/** 统一识别的多模板候选。每个模板 / ROI 按需提供一页，按全局分数合并后才做抑制。 */
internal class TemplatePeaks(limit: Int) {
    private val capacity = (limit * 4).coerceIn(32, 4096)

    class Page(val hits: List<VisionResult>, val overflow: Boolean)

    private class Cursor(
        val order: Int,
        val load: (List<VisionResult>) -> Page,
        var page: Page,
        var index: Int = 0,
        var kept: Int = 0,
    ) {
        val head: VisionResult get() = page.hits[index]
    }

    private val sources = ArrayList<Cursor>()

    fun add(load: (List<VisionResult>) -> Page) {
        val page = load(emptyList())
        if (page.hits.isNotEmpty()) sources.add(Cursor(sources.size, load, page))
    }

    fun finish(): List<VisionResult> {
        if (sources.none { it.page.overflow }) {
            return nmsByScore(sources.flatMap { it.page.hits }, COVERAGE, Double.NEGATIVE_INFINITY)
        }
        val heads = PriorityQueue(compareByDescending<Cursor> { it.head.score }.thenBy { it.order })
        heads.addAll(sources)
        val out = ArrayList<VisionResult>()
        while (heads.isNotEmpty()) {
            val cursor = heads.remove()
            val hit = cursor.head
            val required = COVERAGE * hit.box.area
            if (out.none { intersectionArea(it.box, hit.box) >= required }) {
                out.add(hit)
                if (++cursor.kept >= capacity) continue
            }
            if (++cursor.index == cursor.page.hits.size) {
                // 沿用原来每个来源的容量上界。只有已确认保留的框才能从下一页排除候选。
                if (!cursor.page.overflow) continue
                cursor.page = cursor.load(out)
                cursor.index = 0
                if (cursor.page.hits.isEmpty()) continue
            }
            heads.add(cursor)
        }
        return out
    }

    fun scan(
        roi: Box,
        width: Int,
        height: Int,
        threshold: Double,
        kept: List<VisionResult>,
        readRow: (Int, FloatArray) -> Unit,
    ): Page {
        val columns = roi.width - width + 1
        val rows = roi.height - height + 1
        require(columns > 0 && rows > 0 && width > 0 && height > 0)
        val heap = PriorityQueue(capacity, bestFirst.reversed())
        val buffer = Array(3) { FloatArray(columns) }
        val excluded = if (kept.isEmpty()) null else BooleanArray(columns)
        val minArea = ceil(COVERAGE * (width.toLong() * height)).toLong()
        var overflow = false
        readRow(0, buffer[0])
        for (y in 0 until rows) {
            val current = buffer[y % 3]
            val previous = if (y > 0) buffer[(y - 1) % 3] else null
            val next = if (y + 1 < rows) buffer[(y + 1) % 3] else null
            if (next != null) readRow(y + 1, next)
            if (excluded != null) {
                excluded.fill(false)
                val top = roi.top + y
                for (hit in kept) {
                    val b = hit.box
                    val dy = minOf(b.bottom, top + height) - maxOf(b.top, top)
                    if (dy <= 0) continue
                    // 交集高为 dy 时，有效交集宽至少为 ceil(minArea / dy)。
                    val dx = (minArea + dy - 1) / dy
                    if (dx > minOf(width, b.width)) continue
                    val left = maxOf(0, b.left - roi.left - (width - dx.toInt()))
                    val end = minOf(columns, b.right - roi.left - dx.toInt() + 1)
                    if (left < end) excluded.fill(true, left, end)
                }
            }
            for (x in 0 until columns) {
                val value = current[x]
                if (!value.isFinite() || value < threshold || excluded?.get(x) == true) continue
                // 判峰仍用原始分数，不能让已排除的邻居产生伪峰。
                if (x > 0 && current[x - 1] >= value) continue
                if (previous != null && previous[x] >= value) continue
                if (x + 1 < columns && current[x + 1] > value) continue
                if (next != null && next[x] > value) continue
                if (heap.size == capacity) {
                    overflow = true
                    if (value <= heap.element().score) continue
                    heap.remove()
                }
                val box = Box.of(roi.left + x, roi.top + y, width, height)
                heap.add(VisionResult(box, score = value.toDouble()))
            }
        }
        return Page(heap.sortedWith(bestFirst), overflow)
    }

    private companion object {
        const val COVERAGE = 0.2
        val bestFirst = compareByDescending<VisionResult> { it.score }.thenBy { it.box.top }.thenBy { it.box.left }
    }
}
