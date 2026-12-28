package com.benton.izukijs.controller.hid

import com.benton.izukijs.controller.GestureStroke
import kotlin.math.roundToInt

/** 先构建整条轨迹再交给队列，避免只发出 KEEP_DOWN 前缀而丢失抬手帧。 */
internal object HidGestureFrames {
    const val MAX_FRAMES = 256

    fun build(strokes: List<GestureStroke>, maxBytes: Int): List<ByteArray>? {
        if (maxBytes < 15 || strokes.isEmpty()) return null
        val perFrame = minOf((maxBytes - 3) / 6, HidProtocol.MAX_GESTURE_POINTS)
        val frames = ArrayList<ByteArray>()
        for (stroke in strokes) {
            val points = stroke.points
            if (points.size < 2 || points.size > (MAX_FRAMES - frames.size) * perFrame) return null
            var start = 0
            while (start < points.size) {
                val end = minOf(start + perFrame, points.size)
                val samples = ArrayList<HidProtocol.GestureSample>(end - start)
                for (i in start until end) {
                    val p = points[i]
                    if (!p.x.isFinite() || !p.y.isFinite() || p.timeMs < 0) return null
                    val delta = if (i == 0) 0L else p.timeMs - points[i - 1].timeMs
                    if (delta !in 0..65535L) return null
                    samples.add(HidProtocol.GestureSample(p.x.roundToInt(), p.y.roundToInt(), delta.toInt()))
                }
                var flags = if (start == 0) HidProtocol.GESTURE_START else 0
                if (end < points.size) flags = flags or HidProtocol.GESTURE_KEEP_DOWN
                frames.add(HidProtocol.gesture(flags, samples))
                start = end
            }
        }
        return frames
    }
}
