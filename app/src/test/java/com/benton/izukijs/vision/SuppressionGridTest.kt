package com.benton.izukijs.vision

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class SuppressionGridTest {
    /** 直接维护被抑制下标，作为独立于空间索引的原算法对照。 */
    private fun reference(items: List<VisionResult>, byScore: Boolean, threshold: Double): List<VisionResult> {
        val order = if (byScore) items.indices.sortedByDescending { items[it].score }
        else items.indices.sortedByDescending { items[it].count }
        val suppressed = BooleanArray(items.size)
        val kept = mutableListOf<VisionResult>()
        for (i in order) {
            val v = items[i]
            if (suppressed[i] || (if (byScore) v.score < .3 else v.count <= 0)) continue
            kept.add(v)
            for (j in order) {
                val box = items[j].box
                if (j != i && box.area > 0 && intersectionArea(v.box, box) >= threshold * box.area) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    @Test
    fun matchesStableExhaustiveSuppressionIncludingTies() {
        val random = Random(58)
        repeat(120) {
            val size = random.nextInt(2, 210)
            val items = List(size) { index ->
                VisionResult(
                    Box.of(random.nextInt(360), random.nextInt(520), random.nextInt(1, 170), random.nextInt(1, 120)),
                    score = random.nextInt(12) / 10.0, count = random.nextInt(15), text = index.toString(),
                )
            }
            assertEquals(reference(items, false, .7), nmsByCount(items))
            assertEquals(reference(items, true, .2), nmsByScore(items, .2, .3))
        }
    }

    @Test
    fun usesWholeCandidateAreaEvenAcrossCellEdges() {
        val large = VisionResult(Box(1, 2, 72, 70), count = 200)
        val edge = VisionResult(Box(65, 32, 75, 42), count = 10)
        val touching = VisionResult(Box(72, 2, 82, 12), count = 10)
        val points = List(100) { VisionResult(Box.of(it * 32, 128, 1, 1), count = 1) }
        assertEquals(listOf(large, touching) + points, nmsByCount(listOf(large, edge, touching) + points))
    }

    @Test
    fun unusualCoordinatesAndThresholdsHaveTheSameFallbackSemantics() {
        val items = List(75) { VisionResult(Box.of(it * 32, 0, 32, 32), count = 1) }
        for (box in listOf(Box(-1, 0, 4, 2), Box(0, 0, 0, 1), Box(0, 0, Int.MAX_VALUE, Int.MAX_VALUE))) {
            val mixed = items + VisionResult(box, count = 9)
            for (threshold in listOf(0.0, .7, 1.0)) {
                assertEquals(reference(mixed, false, threshold), nmsByCount(mixed, threshold))
            }
        }
        assertEquals(reference(items, false, 0.0), nmsByCount(items, 0.0))
    }
}
