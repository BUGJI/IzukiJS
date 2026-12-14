package com.benton.izukijs.service

/** 由 ScreenCapture 的 captureLock 保护。缓存年龄使用本地单调时钟，不依赖厂商帧时间基准。 */
internal class CaptureHealth {
    private var acceptedAt: Long? = null
    private var lastProbe: Long? = null
    private var lastWarning: Long? = null
    private var degraded = false

    fun age(now: Long): Long? = acceptedAt?.let { (now - it).coerceAtLeast(0) }

    fun accepted(now: Long): Boolean {
        acceptedAt = now
        lastProbe = null
        val recovered = degraded
        degraded = false
        return recovered
    }

    fun failed(now: Long): Boolean {
        acceptedAt = null
        degraded = true
        return warnOnce(now)
    }

    /** 静止页允许复用，隔一段时间才额外等一帧。 */
    fun shouldProbe(now: Long): Boolean {
        if ((age(now) ?: return false) < STALE_MS) return false
        if (lastProbe?.let { now - it < STALE_MS } == true) return false
        lastProbe = now
        return true
    }

    fun stale(now: Long): Boolean {
        degraded = true
        return warnOnce(now)
    }

    private fun warnOnce(now: Long): Boolean {
        if (lastWarning?.let { now - it < 5000 } == true) return false
        lastWarning = now
        return true
    }

    companion object {
        const val STALE_MS = 2000L

        /** 仅用于提示，暗色界面也可能几乎没有亮度变化。 */
        fun nearUniform(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
            if (width <= 0 || height <= 0) return false
            var min = 255
            var max = 0
            for (row in 0 until 16) for (col in 0 until 12) {
                val rgb = pixel((2 * col + 1) * width / 24, (2 * row + 1) * height / 32)
                val y = (77 * (rgb shr 16 and 255) + 150 * (rgb shr 8 and 255) + 29 * (rgb and 255)) shr 8
                min = minOf(min, y)
                max = maxOf(max, y)
                if (max - min > 6) return false
            }
            return true
        }
    }
}
