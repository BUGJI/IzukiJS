package com.benton.izukijs.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class JsLifecycleTest {

    @Test
    fun normalRunTransitionsThroughRunningFinishedClosed() {
        val lifecycle = JsLifecycle("run-1")

        assertEquals(JsLifecycle.State.NEW, lifecycle.state)
        assertFalse(lifecycle.acceptsCallbacks())

        assertTrue(lifecycle.begin())
        assertEquals(JsLifecycle.State.RUNNING, lifecycle.state)
        assertTrue(lifecycle.acceptsCallbacks())
        assertFalse(lifecycle.stopRequested)

        assertTrue(lifecycle.finish())
        assertEquals(JsLifecycle.State.FINISHED, lifecycle.state)
        assertFalse(lifecycle.acceptsCallbacks())
        assertFalse(lifecycle.stopRequested)

        assertTrue(lifecycle.close())
        assertEquals(JsLifecycle.State.CLOSED, lifecycle.state)
        assertTrue(lifecycle.stopRequested)
        assertFalse(lifecycle.acceptsCallbacks())
    }

    @Test
    fun stopBeforeBeginPreventsExecution() {
        val lifecycle = JsLifecycle("run-1")

        assertTrue(lifecycle.requestStop())
        assertEquals(JsLifecycle.State.STOPPING, lifecycle.state)
        assertTrue(lifecycle.stopRequested)

        assertFalse(lifecycle.begin())
        assertEquals(JsLifecycle.State.STOPPING, lifecycle.state)
        assertFalse(lifecycle.acceptsCallbacks())
    }

    @Test
    fun stopDuringRunRejectsCallbacksUntilFinished() {
        val lifecycle = JsLifecycle("run-1")
        lifecycle.begin()

        assertTrue(lifecycle.requestStop())
        assertEquals(JsLifecycle.State.STOPPING, lifecycle.state)
        assertTrue(lifecycle.stopRequested)
        assertFalse(lifecycle.acceptsCallbacks())

        // 停止后执行阶段收尾仍保持 stopRequested，供上层区分用户停止 / 超时。
        assertTrue(lifecycle.finish())
        assertEquals(JsLifecycle.State.FINISHED, lifecycle.state)
        assertTrue(lifecycle.stopRequested)
        assertFalse(lifecycle.requestStop())
    }

    @Test
    fun requestStopAndCloseAreIdempotent() {
        val lifecycle = JsLifecycle("run-1")
        lifecycle.begin()

        assertTrue(lifecycle.requestStop())
        assertFalse(lifecycle.requestStop())
        assertTrue(lifecycle.finish())
        assertFalse(lifecycle.finish())

        assertTrue(lifecycle.close())
        assertFalse(lifecycle.close())
        assertFalse(lifecycle.requestStop())
        assertFalse(lifecycle.finish())
        assertFalse(lifecycle.begin())
    }

    @Test
    fun finishWithoutBeginAllowsClose() {
        val lifecycle = JsLifecycle("run-1")

        assertTrue(lifecycle.finish())
        assertEquals(JsLifecycle.State.FINISHED, lifecycle.state)
        assertTrue(lifecycle.close())
        assertFalse(lifecycle.begin())
    }

    @Test
    fun staleCallbackAfterStopOrFinishIsDropped() {
        val lifecycle = JsLifecycle("run-1")
        val invocations = AtomicInteger(0)

        lifecycle.begin()
        assertTrue(lifecycle.runIfAccepting { invocations.incrementAndGet() })
        assertEquals(1, invocations.get())

        lifecycle.requestStop()
        assertFalse(lifecycle.runIfAccepting { invocations.incrementAndGet() })
        assertEquals(1, invocations.get())

        // 已结束 / 已关闭的旧 run 回调同样不得执行。
        lifecycle.finish()
        assertFalse(lifecycle.runIfAccepting { invocations.incrementAndGet() })
        lifecycle.close()
        assertFalse(lifecycle.runIfAccepting { invocations.incrementAndGet() })
        assertEquals(1, invocations.get())
    }

    @Test
    fun concurrentStopAndCallbackOnlyOneWins() {
        val threads = 16
        val lifecycle = JsLifecycle("run-1")
        lifecycle.begin()
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val callbacks = AtomicInteger(0)
        val stops = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { index ->
                pool.execute {
                    ready.countDown()
                    go.await()
                    if (index == 0) {
                        if (lifecycle.requestStop()) stops.incrementAndGet()
                    } else {
                        lifecycle.runIfAccepting { callbacks.incrementAndGet() }
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        }

        assertEquals(1, stops.get())
        // 并发窗口内已进入回调的调用允许完成，但停止后的重复调用必须全部被拒绝。
        val before = callbacks.get()
        repeat(8) {
            assertFalse(lifecycle.runIfAccepting { callbacks.incrementAndGet() })
        }
        assertEquals(before, callbacks.get())
        assertFalse(lifecycle.acceptsCallbacks())
    }
}
