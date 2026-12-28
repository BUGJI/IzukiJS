package com.benton.izukijs.runtime.api

import com.benton.izukijs.vision.BatchRegion
import com.benton.izukijs.vision.MatchBatchPlan
import com.benton.izukijs.vision.MatchWindow
import kotlin.math.abs

internal data class ColorMatch(val x: Int, val y: Int)

/** 每个脚本实例复用一份缓冲。只在取帧时复制像素，匹配在截图锁外执行。 */
internal class ColorPixelBuffer {
    private var pixels = IntArray(0)

    /** 仅小区域允许锁内读帧，每次至多复制 1 MiB。缓冲扩容也放在锁外。 */
    fun prepareDirectRead(region: BatchRegion?): Boolean {
        val w = region?.width ?: return false
        val h = region.height ?: return false
        if (w <= 0 || h <= 0 || w.toLong() * h > 256 * 1024) return false
        ensureCapacity(w * h)
        return true
    }

    private fun ensureCapacity(count: Int) {
        if (pixels.size < count) pixels = IntArray(count)
    }

    fun read(
        region: BatchRegion?,
        width: Int,
        height: Int,
        copy: (MatchWindow, IntArray) -> Unit,
    ): MatchWindow? {
        val window = MatchBatchPlan.clampRegion(region, width, height) ?: return null
        ensureCapacity(window.width * window.height)
        copy(window, pixels)
        return window
    }

    fun find(window: MatchWindow, target: Int, tolerance: Int, limit: Int): List<ColorMatch> {
        val tr = (target shr 16) and 0xFF
        val tg = (target shr 8) and 0xFF
        val tb = target and 0xFF
        val tol = tolerance.coerceIn(0, 255)
        val matches = ArrayList<ColorMatch>(minOf(limit, 16))
        val data = pixels
        for (row in 0 until window.height) {
            val offset = row * window.width
            for (column in 0 until window.width) {
                val p = data[offset + column]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (abs(r - tr) <= tol && abs(g - tg) <= tol && abs(b - tb) <= tol) {
                    matches.add(ColorMatch(window.x + column, window.y + row))
                    if (matches.size >= limit) return matches
                }
            }
        }
        return matches
    }
}
