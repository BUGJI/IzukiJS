package com.benton.izukijs.vision

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class MatchPeaksTest {
    @Test
    fun clusteredPeaksCannotCrowdOutAnIsolatedTarget() {
        val row = FloatArray(80)
        for (x in 0..36 step 2) row[x] = 1f
        row[60] = .9f
        var reads = 0
        val hits = MatchPeaks.collect(row.size, 1, 40, 1, .8, 2) { _, buffer ->
            reads++
            row.copyInto(buffer)
        }
        assertEquals(listOf(0, 60), hits.map { it.x })
        assertEquals(2, reads)
    }

    @Test
    fun normalCaseReadsOnceAndBreaksTiesByRowThenColumn() {
        val rows = arrayOf(floatArrayOf(.8f, .8f, 0f, .8f), floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(.8f, Float.NaN, 0f, 0f))
        var reads = 0
        val hits = MatchPeaks.collect(4, 3, 3, 2, .8, 3) { y, buffer ->
            reads++
            rows[y].copyInto(buffer)
        }
        assertEquals(listOf(0 to 0, 3 to 0, 0 to 2), hits.map { it.x to it.y })
        assertEquals(3, reads)
    }

    @Test
    fun boundedHeapMatchesExhaustiveSuppression() {
        val random = Random(57)
        repeat(200) {
            val w = random.nextInt(1, 50)
            val h = random.nextInt(1, 45)
            val tw = random.nextInt(1, 36)
            val th = random.nextInt(1, 36)
            val limit = random.nextInt(1, 13)
            val rows = Array(h) { FloatArray(w) { random.nextInt(10) / 10f } }
            val peaks = mutableListOf<MatchPeak>()
            rows.forEachIndexed { y, row ->
                row.forEachIndexed { x, v ->
                    if (v >= .5f && (x == 0 || row[x - 1] < v) && (y == 0 || rows[y - 1][x] < v) &&
                        (x == w - 1 || row[x + 1] <= v) && (y == h - 1 || rows[y + 1][x] <= v)
                    ) peaks.add(MatchPeak(x, y, v.toDouble()))
                }
            }
            val expected = mutableListOf<MatchPeak>()
            for (p in peaks.sortedByDescending { it.confidence }) {
                if (expected.none { abs(it.x - p.x) < tw && abs(it.y - p.y) < th }) expected.add(p)
                if (expected.size == limit) break
            }
            val actual = MatchPeaks.collect(w, h, tw, th, .5, limit) { y, buffer -> rows[y].copyInto(buffer) }
            assertEquals(expected, actual)
        }
    }
}
