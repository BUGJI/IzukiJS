package com.benton.izukijs.service

import android.os.SystemClock
import org.json.JSONObject
import kotlin.math.roundToLong

/**
 * 截屏帧时间：把 `Image.getTimestamp()`（纳秒）换算成脚本能直接用的「这帧有多旧」与墙上时间。
 *
 * MediaProjection 帧的时间戳通常与 [System.nanoTime]（CLOCK_MONOTONIC）同基准，个别 ROM 可能用
 * [SystemClock.elapsedRealtimeNanos]；依次尝试，换算出的帧龄落在 [0, MAX_AGE_NS] 才采信，否则视为无效
 * （结果里不写帧时间字段，脚本按旧办法处理）。
 */
object FrameTime {
    /** 无效时间戳（非持续录屏来源、或尚无帧）。 */
    const val UNAVAILABLE = -1L

    /** 帧龄上限：超过即认为时间戳基准不对。 */
    const val MAX_AGE_NS = 5_000_000_000L

    data class Stamp(
        /** 原始时间戳（纳秒）。 */
        val monoNs: Long,
        /** 返回时这一帧已经过去的毫秒数（保留 1 位小数）。 */
        val ageMs: Double,
        /** 这一帧对应的墙上时间（毫秒）。 */
        val wallMs: Long,
        /** 采用的时钟基准：`monotonic` 或 `elapsed`。 */
        val clock: String,
    )

    /** 纯函数：给定帧时间戳与当前三种时钟读数，算出帧时间；无效返回 null。 */
    fun stamp(timestampNs: Long, nowMonoNs: Long, nowElapsedNs: Long, nowWallMs: Long): Stamp? {
        if (timestampNs <= 0L) return null
        val candidates = arrayOf("monotonic" to nowMonoNs, "elapsed" to nowElapsedNs)
        for ((clock, now) in candidates) {
            val ageNs = now - timestampNs
            if (ageNs in 0..MAX_AGE_NS) {
                return Stamp(
                    monoNs = timestampNs,
                    ageMs = (ageNs / 100_000.0).roundToLong() / 10.0,
                    wallMs = nowWallMs - ageNs / 1_000_000L,
                    clock = clock,
                )
            }
        }
        return null
    }

    /** 以当前时刻换算。 */
    fun stampNow(timestampNs: Long): Stamp? =
        stamp(timestampNs, System.nanoTime(), SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())

    /** 在识别结果里写入 `frameMonoNs` / `frameAgeMs` / `frameWallMs` / `frameClock`；本地缓存时间独立提供。 */
    fun put(json: JSONObject, timestampNs: Long, cacheAgeMs: Long? = null): JSONObject {
        // 原始时间戳可能缺失或超过可信窗口，仍提供本地缓存的实际驻留时间。
        if (cacheAgeMs != null) {
            json.put("frameCacheAgeMs", cacheAgeMs)
            json.put("frameStale", cacheAgeMs >= CaptureHealth.STALE_MS)
        }
        if (timestampNs <= 0L) return json
        val stamp = stampNow(timestampNs) ?: return json
        return json.apply {
            put("frameMonoNs", stamp.monoNs)
            put("frameAgeMs", stamp.ageMs)
            put("frameWallMs", stamp.wallMs)
            put("frameClock", stamp.clock)
        }
    }
}
