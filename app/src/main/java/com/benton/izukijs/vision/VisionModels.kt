package com.benton.izukijs.vision

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** 屏幕像素坐标的包围盒，右/下边界为开区间。 */
data class Box(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)

    val height: Int get() = (bottom - top).coerceAtLeast(0)

    val centerX: Int get() = (left + right) / 2

    val centerY: Int get() = (top + bottom) / 2

    val area: Long get() = width.toLong() * height

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom

    fun contains(point: PointLike): Boolean = contains(point.x.toInt(), point.y.toInt())

    fun intersects(other: Box): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    fun intersect(other: Box): Box? {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        if (r <= l || b <= t) return null
        return Box(l, t, r, b)
    }

    companion object {
        fun of(x: Int, y: Int, width: Int, height: Int): Box =
            Box(x, y, x + width.coerceAtLeast(0), y + height.coerceAtLeast(0))
    }
}

/** 与 OpenCV Point 解耦的最小点接口，便于纯 JVM 测试。 */
interface PointLike {
    val x: Double
    val y: Double
}

enum class ResultOrderBy {
    Horizontal,
    Vertical,
    Score,
    Area,
    Length,
    Random,
    Expected,
}

/**
 * 统一识别结果。
 *
 * - [box] 为屏幕像素包围盒；
 * - [score] 对模板匹配是相似度、对找色/特征是像素或特征点数量、对 OCR 是置信度；
 * - [count] 仅找色/特征匹配使用；
 * - [text] 仅 OCR 使用；
 * - [clsIndex]/[label] 仅神经网络使用。
 */
data class VisionResult(
    val box: Box,
    val score: Double = 0.0,
    val count: Int = 0,
    val text: String? = null,
    val clsIndex: Int = -1,
    val label: String? = null,
)

class VisionSpecException(message: String) : Exception(message)

/** 与 Python 一致的负数下标：-1 表示最后一个。 */
fun pythonicIndex(total: Int, index: Int): Int? {
    if (index >= 0 && index < total) return index
    if (index < 0 && -index.toLong() <= total.toLong()) return total + index
    return null
}

fun parseOrderBy(raw: String?, default: ResultOrderBy): ResultOrderBy = when (raw?.trim()?.lowercase(java.util.Locale.ROOT)) {
    null, "" -> default
    "horizontal" -> ResultOrderBy.Horizontal
    "vertical" -> ResultOrderBy.Vertical
    "score" -> ResultOrderBy.Score
    "area" -> ResultOrderBy.Area
    "length" -> ResultOrderBy.Length
    "random" -> ResultOrderBy.Random
    "expected" -> ResultOrderBy.Expected
    else -> default
}

/**
 * 按 [orderBy] 排序；`Expected` 优先按 [expectedText] 正则顺序，其次按 [expectedIndices] 分类下标。
 */
fun orderResults(
    results: List<VisionResult>,
    orderBy: ResultOrderBy,
    expectedText: List<Regex> = emptyList(),
    expectedIndices: List<Int> = emptyList(),
): List<VisionResult> {
    if (results.size <= 1) return results
    return when (orderBy) {
        ResultOrderBy.Horizontal -> results.sortedWith(compareBy({ it.box.left }, { it.box.top }))
        ResultOrderBy.Vertical -> results.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        ResultOrderBy.Score -> results.sortedByDescending { it.score }
        ResultOrderBy.Area -> results.sortedByDescending { it.box.area }
        ResultOrderBy.Length -> results.sortedByDescending { it.text?.length ?: 0 }
        ResultOrderBy.Random -> results.shuffled(Random.Default)
        ResultOrderBy.Expected -> when {
            expectedText.isNotEmpty() -> {
                results
                    .map { result -> result to expectedText.indexOfFirst { it.containsMatchIn(result.text.orEmpty()) } }
                    .sortedWith(
                        compareBy(
                            { if (it.second < 0) Int.MAX_VALUE else it.second },
                            { it.first.box.top },
                            { it.first.box.left },
                        ),
                    )
                    .map { it.first }
            }

            expectedIndices.isNotEmpty() -> {
                results
                    .map { result -> result to expectedIndices.indexOf(result.clsIndex) }
                    .sortedWith(
                        compareBy(
                            { if (it.second < 0) Int.MAX_VALUE else it.second },
                            { it.first.box.top },
                            { it.first.box.left },
                        ),
                    )
                    .map { it.first }
            }

            else -> results.sortedWith(compareBy({ it.box.left }, { it.box.top }))
        }
    }
}

fun selectIndex(results: List<VisionResult>, index: Int): VisionResult? =
    pythonicIndex(results.size, index)?.let(results::get)

fun intersectionArea(a: Box, b: Box): Long {
    val l = max(a.left, b.left)
    val t = max(a.top, b.top)
    val r = min(a.right, b.right)
    val btm = min(a.bottom, b.bottom)
    if (r <= l || btm <= t) return 0
    return (r - l).toLong() * (btm - t).toLong()
}

/**
 * 模板匹配 NMS：交集覆盖候选框 [threshold] 以上即抑制。
 * 与 MaaFramework 的 `NMS` 语义一致（比较的是被抑制框自身面积）。
 */
fun nmsByScore(
    results: List<VisionResult>,
    threshold: Double = 0.2,
    minScore: Double = 0.0,
): List<VisionResult> {
    if (results.size <= 1) return results
    return suppress(results.sortedByDescending { it.score }, threshold) { it.score < minScore }
}

/** 找色/特征匹配的按数量 NMS。 */
fun nmsByCount(results: List<VisionResult>, threshold: Double = 0.7): List<VisionResult> {
    if (results.size <= 1) return results
    return suppress(results.sortedByDescending { it.count }, threshold) { it.count <= 0 }
}

/** 仅先前保留的框能抑制当前候选，稳定排序保证同分顺序与原遍历一致。 */
private inline fun suppress(
    ordered: List<VisionResult>,
    threshold: Double,
    skip: (VisionResult) -> Boolean,
): List<VisionResult> {
    val kept = ArrayList<VisionResult>(ordered.size)
    val grid = if (threshold > 0.0) SuppressionGrid.create(ordered) else null
    for (candidate in ordered) {
        if (skip(candidate)) continue
        val box = candidate.box
        val area = box.area
        if (area > 0) {
            val required = threshold * area
            val suppressed = grid?.overlaps(box, required)
                ?: kept.any { intersectionArea(it.box, box) >= required }
            if (suppressed) continue
        }
        kept.add(candidate)
        grid?.add(box)
    }
    return kept
}

/** 网格只缩小搜索范围，真正的抑制条件仍是交集覆盖候选框自身的比例。 */
private class SuppressionGrid(private val columns: Int, rows: Int) {
    private val buckets = arrayOfNulls<MutableList<Box>>(columns * rows)

    private inline fun forCells(box: Box, visit: (Int) -> Unit) {
        val left = box.left shr SHIFT
        val right = (box.right - 1) shr SHIFT
        for (y in (box.top shr SHIFT)..((box.bottom - 1) shr SHIFT)) {
            val start = y * columns
            for (x in left..right) visit(start + x)
        }
    }

    fun overlaps(box: Box, required: Double): Boolean {
        forCells(box) { cell ->
            val entries = buckets[cell] ?: return@forCells
            for (i in entries.indices) {
                if (intersectionArea(entries[i], box) >= required) return true
            }
        }
        return false
    }

    fun add(box: Box) {
        forCells(box) { cell ->
            val entries = buckets[cell] ?: ArrayList<Box>(4).also { buckets[cell] = it }
            entries.add(box)
        }
    }

    companion object {
        private const val SHIFT = 5 // 32 像素一格
        private const val MIN_ITEMS = 64
        private const val MAX_CELLS = 65_536L
        private const val MAX_REFERENCES = 262_144L

        /** 小列表直接比较。异常坐标、过大画布或大框密集时也走原判定，限制索引开销。 */
        fun create(items: List<VisionResult>): SuppressionGrid? {
            if (items.size < MIN_ITEMS) return null
            var columns = 0
            var rows = 0
            var references = 0L
            for (item in items) {
                val box = item.box
                if (box.left < 0 || box.top < 0 || box.right <= box.left || box.bottom <= box.top) return null
                val xEnd = ((box.right - 1) shr SHIFT) + 1
                val yEnd = ((box.bottom - 1) shr SHIFT) + 1
                columns = maxOf(columns, xEnd)
                rows = maxOf(rows, yEnd)
                if (columns.toLong() * rows > MAX_CELLS) return null
                references += (xEnd - (box.left shr SHIFT)).toLong() * (yEnd - (box.top shr SHIFT))
                if (references > MAX_REFERENCES) return null
            }
            return SuppressionGrid(columns, rows)
        }
    }
}
