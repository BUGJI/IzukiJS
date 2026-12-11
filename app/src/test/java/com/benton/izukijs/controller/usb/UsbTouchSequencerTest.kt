package com.benton.izukijs.controller.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbTouchSequencerTest {
    /** 1:1 换算，只拒绝负数与 >= 1000 的像素，便于断言插值结果。 */
    private val identity: (Double, Double) -> AxisPoint? = { x, y ->
        if (x < 0 || y < 0 || x >= 1000 || y >= 1000) null else AxisPoint(Math.round(x).toInt(), Math.round(y).toInt())
    }

    private fun moves(plan: List<ScheduledCommand>) = plan.filter { it.command is UsbTouchCommand.Move }

    @Test
    fun swipeStepCountIsClamped() {
        assertEquals(2, UsbTouchPlanner.swipeSteps(0))
        assertEquals(2, UsbTouchPlanner.swipeSteps(79))
        assertEquals(7, UsbTouchPlanner.swipeSteps(300))
        assertEquals(40, UsbTouchPlanner.swipeSteps(1600))
        assertEquals(40, UsbTouchPlanner.swipeSteps(60_000))
    }

    @Test
    fun swipeInterpolatesAndDistributesRemainder() {
        val plan = UsbTouchPlanner.swipe(100.0, 200.0, 400.0, 800.0, 300, identity)!!
        assertEquals(ScheduledCommand(0, UsbTouchCommand.Down(AxisPoint(100, 200))), plan.first())
        assertEquals(ScheduledCommand(300, UsbTouchCommand.Up), plan.last())
        val moves = moves(plan)
        assertEquals(7, moves.size)
        // 300 / 7 = 42 余 6：前 6 个间隔 43 ms，最后一个 42 ms。
        assertEquals(listOf(43L, 86L, 129L, 172L, 215L, 258L, 300L), moves.map { it.atMs })
        assertEquals(UsbTouchCommand.Move(AxisPoint(400, 800)), moves.last().command)
        assertEquals(UsbTouchCommand.Move(AxisPoint(143, 286)), moves.first().command)
        assertTrue(plan.zipWithNext().all { (a, b) -> a.atMs <= b.atMs })
    }

    @Test
    fun swipeRejectsOffscreenInvalidOrOverlongInput() {
        assertNull(UsbTouchPlanner.swipe(100.0, 100.0, 1000.0, 100.0, 300, identity))
        assertNull(UsbTouchPlanner.swipe(-1.0, 100.0, 10.0, 100.0, 300, identity))
        assertNull(UsbTouchPlanner.swipe(1.0, 1.0, 2.0, 2.0, -1, identity))
        assertNull(UsbTouchPlanner.swipe(1.0, 1.0, 2.0, 2.0, UsbTouchPlanner.MAX_DURATION_MS + 1, identity))
        val fastest = UsbTouchPlanner.swipe(1.0, 1.0, 2.0, 2.0, 0, identity)!!
        assertEquals(4, fastest.size)
        assertTrue(fastest.all { it.atMs == 0L })
    }

    @Test
    fun pressKeepsContactAliveBelowWatchdog() {
        val short = UsbTouchPlanner.press(5.0, 6.0, 500, identity)!!
        assertEquals(
            listOf(
                ScheduledCommand(0, UsbTouchCommand.Down(AxisPoint(5, 6))),
                ScheduledCommand(500, UsbTouchCommand.Up),
            ),
            short,
        )
        val long = UsbTouchPlanner.press(5.0, 6.0, 3500, identity)!!
        assertEquals(listOf(1000L, 2000L, 3000L), moves(long).map { it.atMs })
        assertTrue(moves(long).all { it.command == UsbTouchCommand.Move(AxisPoint(5, 6)) })
        val longest = UsbTouchPlanner.press(5.0, 6.0, UsbTouchPlanner.MAX_DURATION_MS, identity)!!
        assertTrue(longest.size <= UsbCommandQueue.DEFAULT_CAPACITY)
        assertTrue(longest.zipWithNext().all { (a, b) -> b.atMs - a.atMs <= UsbTouchPlanner.KEEPALIVE_MS })
        assertNull(UsbTouchPlanner.press(1000.0, 6.0, 100, identity))
        assertNull(UsbTouchPlanner.press(5.0, 6.0, UsbTouchPlanner.MAX_DURATION_MS + 1, identity))
    }

    @Test
    fun longestSwipeFitsQueue() {
        val plan = UsbTouchPlanner.swipe(0.0, 0.0, 999.0, 999.0, UsbTouchPlanner.MAX_DURATION_MS, identity)!!
        assertEquals(42, plan.size)
        assertTrue(plan.size <= UsbCommandQueue.DEFAULT_CAPACITY)
    }

    private fun scheduled(vararg commands: UsbTouchCommand) = commands.map { ScheduledCommand(0, it) }

    @Test
    fun queueKeepsOneCommandInFlight() {
        val queue = UsbCommandQueue()
        assertTrue(queue.offer(scheduled(UsbTouchCommand.Down(AxisPoint(1, 1)), UsbTouchCommand.Up)))
        val first = queue.poll()!!
        assertNull(queue.poll())
        assertTrue(queue.contactMayBeDown)
        assertFalse(queue.complete(true))
        assertEquals(UsbTouchCommand.Up, queue.poll()!!.command)
        assertFalse(queue.complete(true))
        assertFalse(queue.contactMayBeDown)
        assertNull(queue.poll())
        assertTrue(first.command is UsbTouchCommand.Down)
    }

    @Test
    fun queueIsBoundedAndAllOrNothing() {
        val queue = UsbCommandQueue(capacity = 3)
        assertFalse(queue.offer(scheduled(*Array(4) { UsbTouchCommand.Up })))
        assertEquals(0, queue.size)
        assertTrue(queue.offer(scheduled(UsbTouchCommand.Up, UsbTouchCommand.Up)))
        assertFalse(queue.offer(scheduled(UsbTouchCommand.Up, UsbTouchCommand.Up)))
        assertEquals(2, queue.size)
    }

    @Test
    fun failureClearsQueueAndRequestsReleaseOnlyIfContactMayBeDown() {
        val queue = UsbCommandQueue()
        queue.offer(scheduled(UsbTouchCommand.Down(AxisPoint(1, 1)), UsbTouchCommand.Move(AxisPoint(2, 2)), UsbTouchCommand.Up))
        queue.poll()
        assertTrue(queue.complete(false))
        assertEquals(0, queue.size)
        assertNull(queue.inFlight)
        assertFalse(queue.contactMayBeDown)
        // 只排了 UP（例如单独的释放）失败时不需要再补发。
        queue.offer(scheduled(UsbTouchCommand.Up))
        queue.poll()
        assertFalse(queue.complete(false))
    }

    private class FakeClock : UsbTouchClock {
        var now = 1_000L
        val sleeps = mutableListOf<Long>()
        override fun nowMs() = now
        override fun sleepMs(ms: Long) {
            sleeps += ms
            now += ms
        }
    }

    private class FakeLink(private val clock: FakeClock, private val replies: (Int, UsbTouchCommand) -> Boolean?) : UsbTouchLink {
        val sent = mutableListOf<Pair<Long, UsbTouchCommand>>()
        var releases = 0
        override fun send(command: UsbTouchCommand): Boolean? {
            sent += clock.now to command
            clock.now += 5 // 回执往返
            return replies(sent.size - 1, command)
        }

        override fun release(): Boolean? {
            releases++
            return true
        }
    }

    @Test
    fun runnerSendsOnSchedulePacedByAcks() {
        val clock = FakeClock()
        val link = FakeLink(clock) { _, _ -> true }
        val plan = UsbTouchPlanner.swipe(0.0, 0.0, 100.0, 0.0, 100, identity)!!
        assertEquals(UsbTouchOutcome.SENT, UsbTouchRunner(link, clock).run(plan) { false })
        assertEquals(plan.map { it.command }, link.sent.map { it.second })
        // 计划 0 / 50 / 100 / 100；UP 在最后一个 MOVE 回执（+5 ms）之后才发。
        assertEquals(listOf(1_000L, 1_050L, 1_100L, 1_105L), link.sent.map { it.first })
        assertEquals(0, link.releases)
        assertTrue(clock.sleeps.all { it <= 20 })
    }

    @Test
    fun runnerReleasesAfterFailedMove() {
        val clock = FakeClock()
        val link = FakeLink(clock) { index, _ -> index != 2 }
        val plan = UsbTouchPlanner.swipe(0.0, 0.0, 100.0, 0.0, 200, identity)!!
        assertEquals(UsbTouchOutcome.FAILED, UsbTouchRunner(link, clock).run(plan) { false })
        assertEquals(3, link.sent.size)
        assertEquals(1, link.releases)
    }

    @Test
    fun runnerReportsMissingReplyAndReleases() {
        val clock = FakeClock()
        val link = FakeLink(clock) { index, _ -> if (index == 0) true else null }
        val plan = UsbTouchPlanner.press(1.0, 1.0, 100, identity)!!
        assertEquals(UsbTouchOutcome.NO_REPLY, UsbTouchRunner(link, clock).run(plan) { false })
        assertEquals(1, link.releases)
    }

    @Test
    fun runnerReleasesConservativelyWhenDownIsRefused() {
        val clock = FakeClock()
        val link = FakeLink(clock) { _, _ -> false }
        val plan = UsbTouchPlanner.press(1.0, 1.0, 100, identity)!!
        assertEquals(UsbTouchOutcome.FAILED, UsbTouchRunner(link, clock).run(plan) { false })
        // DOWN 已出队即视为可能按下：保守补发一次 UP（板端空闲时 UP 幂等）。
        assertEquals(1, link.releases)
    }

    @Test
    fun runnerCancelsDuringWaitAndReleases() {
        val clock = FakeClock()
        val link = FakeLink(clock) { _, _ -> true }
        val plan = UsbTouchPlanner.press(1.0, 1.0, 2_000, identity)!!
        val outcome = UsbTouchRunner(link, clock).run(plan) { clock.now >= 1_500 }
        assertEquals(UsbTouchOutcome.CANCELLED, outcome)
        assertEquals(listOf<UsbTouchCommand>(UsbTouchCommand.Down(AxisPoint(1, 1))), link.sent.map { it.second })
        assertEquals(1, link.releases)
    }

    @Test
    fun runnerTreatsNoReplyAfterCancelAsCancelled() {
        val clock = FakeClock()
        var cancelled = false
        val link = FakeLink(clock) { index, _ -> if (index == 1) { cancelled = true; null } else true }
        val plan = UsbTouchPlanner.press(1.0, 1.0, 1_500, identity)!!
        assertEquals(UsbTouchOutcome.CANCELLED, UsbTouchRunner(link, clock).run(plan) { cancelled })
        assertEquals(1, link.releases)
    }

    @Test
    fun runnerRejectsPlansBeyondCapacity() {
        val clock = FakeClock()
        val link = FakeLink(clock) { _, _ -> true }
        val plan = List(65) { ScheduledCommand(0, UsbTouchCommand.Up) }
        assertEquals(UsbTouchOutcome.REJECTED, UsbTouchRunner(link, clock).run(plan) { false })
        assertTrue(link.sent.isEmpty())
        assertEquals(UsbTouchOutcome.REJECTED, UsbTouchRunner(link, clock).run(emptyList()) { false })
    }
}
