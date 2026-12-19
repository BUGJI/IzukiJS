package com.benton.izukijs.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSeqTrackerTest {

    /** 模拟一次读帧：取图前快照、可选取到新帧，返回结果序号。 */
    private fun read(tracker: FrameSeqTracker, newImage: Boolean, arrivedDuringAcquire: Boolean = false): Long {
        val snapshot = tracker.snapshotAvailable()
        if (arrivedDuringAcquire) tracker.onImageAvailable()
        if (newImage) tracker.onAcquired()
        return tracker.seqFor(snapshot)
    }

    @Test
    fun startsAtZeroAndGeometryBumps() {
        val tracker = FrameSeqTracker()
        assertEquals(0L, tracker.value())
        tracker.onGeometryChanged()
        assertEquals(1L, tracker.value())
    }

    @Test
    fun staticScreenKeepsSequenceAfterRead() {
        val tracker = FrameSeqTracker()
        tracker.onImageAvailable()
        val seq = read(tracker, newImage = true)
        // 读完后没有新帧：序号与读帧结果相等，可安全跳过。
        assertEquals(seq, tracker.value())
        // 再读一次缓存帧也不改变序号。
        assertEquals(seq, read(tracker, newImage = false))
        assertTrue(FrameSeqTracker.unchanged(seq, tracker.value()))
    }

    @Test
    fun newFrameAfterReadChangesSequence() {
        val tracker = FrameSeqTracker()
        tracker.onImageAvailable()
        val seq = read(tracker, newImage = true)
        tracker.onImageAvailable()
        assertNotEquals(seq, tracker.value())
    }

    @Test
    fun acquisitionByAnotherCallerChangesSequence() {
        val tracker = FrameSeqTracker()
        val seq = tracker.value()
        // 另一个调用方（如 OCR）取走了一帧：保守地视为变化。
        tracker.onAcquired()
        assertNotEquals(seq, tracker.value())
    }

    @Test
    fun frameArrivingDuringAcquireIsNotLost() {
        val tracker = FrameSeqTracker()
        tracker.onImageAvailable()
        // 快照之后、取图之前到达的帧：结果序号使用旧快照，下一次查询必然不同。
        val seq = read(tracker, newImage = true, arrivedDuringAcquire = true)
        assertNotEquals(seq, tracker.value())
        // 处理完这一轮后序号稳定。
        val next = read(tracker, newImage = false)
        assertEquals(next, tracker.value())
    }

    @Test
    fun delayedAvailabilityCallbackStillChangesSequence() {
        val tracker = FrameSeqTracker()
        // 帧已在队列、回调尚未派发到主线程时就被取走。
        val seq = read(tracker, newImage = true)
        tracker.onImageAvailable()
        assertNotEquals(seq, tracker.value())
    }

    @Test
    fun sequenceIsMonotonic() {
        val tracker = FrameSeqTracker()
        var previous = tracker.value()
        repeat(50) { i ->
            when (i % 3) {
                0 -> tracker.onImageAvailable()
                1 -> tracker.onAcquired()
                else -> tracker.onGeometryChanged()
            }
            val current = tracker.value()
            assertTrue(current > previous)
            previous = current
        }
    }

    @Test
    fun unavailableIsNeverUnchanged() {
        assertFalse(FrameSeqTracker.unchanged(FrameSeqTracker.UNAVAILABLE, FrameSeqTracker.UNAVAILABLE))
        assertFalse(FrameSeqTracker.unchanged(5L, FrameSeqTracker.UNAVAILABLE))
        assertFalse(FrameSeqTracker.unchanged(FrameSeqTracker.UNAVAILABLE, 5L))
        assertFalse(FrameSeqTracker.unchanged(4L, 5L))
        assertTrue(FrameSeqTracker.unchanged(5L, 5L))
    }
}
