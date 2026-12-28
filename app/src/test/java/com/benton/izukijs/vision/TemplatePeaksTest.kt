package com.benton.izukijs.vision

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class TemplatePeaksTest {
    @Test
    fun recoversTargetBehindMoreThanEightHundredHigherPeaks() {
        val peaks = TemplatePeaks(200)
        var scans = 0
        peaks.add { kept ->
            scans++
            peaks.scan(Box.of(9, 11, 560, 240), 144, 144, .96, kept) { y, row ->
                row.fill(0f)
                if (y in 12..72 step 2) for (x in 12..72 step 2) row[x] = 1f
                if (y == 52) row[352] = .98f
            }
        }
        assertEquals(listOf(21 to 23, 361 to 63), peaks.finish().map { it.box.left to it.box.top })
        assertEquals(2, scans)
    }

    @Test
    fun suppressedTemplateCannotSuppressAnotherTemplatesTarget() {
        // A 抑制 B，B 原本能抑制 C，但 A 与 C 不重叠。先做单模板 NMS 会丢掉 C。
        val peaks = TemplatePeaks(10)
        peaks.add { kept ->
            peaks.scan(Box.of(0, 0, 60, 30), 60, 30, .5, kept) { _, row -> row[0] = 1f }
        }
        peaks.add { kept ->
            peaks.scan(Box.of(20, 0, 120, 38), 60, 30, .5, kept) { y, row ->
                row.fill(0f)
                if (y <= 6 && y % 2 == 0) for (x in 0..20 step 2) row[x] = .9f
                if (y == 0) row[44] = .8f
            }
        }
        val hits = peaks.finish()
        assertEquals(listOf(0, 64), hits.map { it.box.left })
    }

    @Test
    fun mergedPagesMatchExhaustiveGlobalOrder() {
        val random = Random(2026)
        repeat(80) {
            val peaks = TemplatePeaks(10)
            val all = mutableListOf<VisionResult>()
            repeat(3) { source ->
                val width = random.nextInt(12, 29)
                val height = random.nextInt(10, 26)
                val roi = Box.of(source * 23, source * 5, width + 36, height + 30)
                val matrix = Array(31) { FloatArray(37) }
                for (y in 0..30 step 2) for (x in 0..36 step 2) {
                    val score = random.nextInt(4, 11) / 10f
                    matrix[y][x] = score
                    if (score >= .5f) {
                        all.add(VisionResult(Box.of(x + roi.left, y + roi.top, width, height), score.toDouble()))
                    }
                }
                peaks.add { kept ->
                    peaks.scan(roi, width, height, .5, kept) { y, row -> matrix[y].copyInto(row) }
                }
            }
            assertEquals(nmsByScore(all), peaks.finish())
        }
    }
}
