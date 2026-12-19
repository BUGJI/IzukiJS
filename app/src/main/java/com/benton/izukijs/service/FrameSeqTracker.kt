package com.benton.izukijs.service

import java.util.concurrent.atomic.AtomicLong

/**
 * 持续录屏的帧序号：用于判断「自上次读取以来是否产生过新帧」，不依赖整帧转换。
 *
 * 由两个单调计数器组成：
 * - [acquired]：任一调用方从 ImageReader 取到并接受一帧新图像时自增；
 * - [available]：ImageReader 的 `OnImageAvailableListener` 回调时自增（不转换、不取图）。
 *
 * 对外序号是两者之和，所以只要有新帧到达或被取走，序号必然变化；画面静止时 VirtualDisplay
 * 不产出新帧，序号保持不变。它是「变化检测令牌」而不是帧计数：BufferQueue 在未取走的帧被
 * 新帧替换时不会再回调，一次到达也可能让序号 +2（到达 +1、被取走 +1）。
 *
 * 读帧结果应使用 [seqFor]：可用计数在取图**之前**快照。取图之后才到达的帧会让下一次
 * [value] 与返回值不同，从而只会多处理一次，不会漏掉变化。
 *
 * 计数器跨 stop / 重新授权保持单调，避免脚本保存的旧序号恰好与重启后的新序号相等。
 */
class FrameSeqTracker {
    private val acquired = AtomicLong(0L)
    private val available = AtomicLong(0L)

    /** ImageReader 回调（任意线程）：有新帧可取。 */
    fun onImageAvailable() {
        available.incrementAndGet()
    }

    /** 取到并接受一帧新图像后调用；返回新的 acquired 计数。 */
    fun onAcquired(): Long = acquired.incrementAndGet()

    /** 几何变化（旋转 / 重建 ImageReader）时调用：保证跨几何的序号不会与旧值相等。 */
    fun onGeometryChanged() {
        available.incrementAndGet()
    }

    /** 取图前快照可用计数，传给 [seqFor]。 */
    fun snapshotAvailable(): Long = available.get()

    /** 本次读帧对应的序号：取图前的可用计数 + 当前已取计数。 */
    fun seqFor(availableSnapshot: Long): Long = availableSnapshot + acquired.get()

    /** 当前序号；未产出过任何帧时为 0。 */
    fun value(): Long = available.get() + acquired.get()

    companion object {
        /** 序号不可用（非持续录屏来源、旋转稳定窗口内等）。 */
        const val UNAVAILABLE = -1L

        /** 只有两个序号都有效且相等时才能断定「没有新帧」；任一不可用都按已变化处理。 */
        fun unchanged(previous: Long, current: Long): Boolean =
            previous >= 0L && current >= 0L && previous == current
    }
}
