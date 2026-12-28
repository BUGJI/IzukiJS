package com.benton.izukijs.vision

import java.util.PriorityQueue
import kotlin.math.abs

/** 匹配矩阵中的局部极大值，坐标对应模板左上角。 */
internal data class MatchPeak(val x: Int, val y: Int, val confidence: Double)

internal object MatchPeaks {
    private val bestFirst = compareByDescending<MatchPeak> { it.confidence }
        .thenBy { it.y }.thenBy { it.x }

    /**
     * 按分数从高到低做非极大值抑制，分数相同时按行、列顺序。
     * 通常只读一遍。只有堆溢出且抑制后结果不足，才跳过已选区域，补读同一张
     * 分数矩阵。每次补读都能选出剩余最高峰或确认已无候选，无需重做模板匹配。
     */
    fun collect(
        width: Int,
        height: Int,
        templateWidth: Int,
        templateHeight: Int,
        threshold: Double,
        limit: Int,
        readRow: (Int, FloatArray) -> Unit,
    ): List<MatchPeak> {
        if (width <= 0 || height <= 0 || limit <= 0) return emptyList()
        require(templateWidth > 0 && templateHeight > 0)
        val rows = Array(3) { FloatArray(width) }
        val capacity = maxOf(16, limit * 4)
        val candidates = PriorityQueue(capacity, bestFirst.reversed())
        val matches = ArrayList<MatchPeak>(limit)
        do {
            var overflow = false
            val excluded = if (matches.isEmpty()) null else BooleanArray(width)
            readRow(0, rows[0])
            for (y in 0 until height) {
                val current = rows[y % 3]
                val previous = if (y > 0) rows[(y - 1) % 3] else null
                val next = if (y + 1 < height) rows[(y + 1) % 3] else null
                if (next != null) readRow(y + 1, next)
                if (excluded != null) {
                    excluded.fill(false)
                    for (peak in matches) {
                        if (abs(peak.y - y) < templateHeight) {
                            excluded.fill(true, maxOf(0, peak.x - templateWidth + 1), minOf(width, peak.x + templateWidth))
                        }
                    }
                }
                for (x in 0 until width) {
                    val value = current[x]
                    if (!value.isFinite() || value < threshold || excluded?.get(x) == true) continue
                    // 始终用原始邻居判峰，避免已排除区域边缘冒出新的伪峰。
                    if (x > 0 && current[x - 1] >= value) continue
                    if (previous != null && previous[x] >= value) continue
                    if (x + 1 < width && current[x + 1] > value) continue
                    if (next != null && next[x] > value) continue
                    if (candidates.size == capacity) {
                        overflow = true
                        // 按行扫描，同分的后来者排在堆中所有同分候选之后。
                        if (value <= candidates.element().confidence) continue
                        candidates.poll()
                    }
                    candidates.add(MatchPeak(x, y, value.toDouble()))
                }
            }
            for (peak in candidates.sortedWith(bestFirst)) {
                if (matches.none { abs(it.x - peak.x) < templateWidth && abs(it.y - peak.y) < templateHeight }) {
                    matches.add(peak)
                    if (matches.size == limit) return matches
                }
            }
            candidates.clear()
        } while (overflow)
        return matches
    }
}
