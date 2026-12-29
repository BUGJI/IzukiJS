package com.benton.izukijs.ui.editor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPersistQueueTest {

    @Test
    fun serializesWritesInSubmissionOrder() = runBlocking {
        val queue = EditorPersistQueue()
        val order = mutableListOf<String>()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()

        val first = async {
            queue.run("script") {
                firstStarted.complete(Unit)
                releaseFirst.await()
                order += "first"
                PersistOutcome.Saved("first")
            }
        }
        firstStarted.await()

        val second = async {
            queue.run("script") {
                order += "second"
                PersistOutcome.Saved("second")
            }
        }

        releaseFirst.complete(Unit)
        assertEquals(PersistOutcome.Saved("first"), first.await())
        assertEquals(PersistOutcome.Saved("second"), second.await())
        assertEquals(listOf("first", "second"), order)
    }

    @Test
    fun convertsWriteExceptionToFailedOutcome() = runBlocking {
        val queue = EditorPersistQueue()
        val outcome = queue.run("script") {
            throw IllegalStateException("disk full")
        }

        assertTrue(outcome is PersistOutcome.Failed)
        assertEquals("disk full", (outcome as PersistOutcome.Failed).message)
    }

    @Test
    fun differentScriptsDoNotShareVersionState() = runBlocking {
        val queue = EditorPersistQueue()
        val first = queue.run("a") { PersistOutcome.Saved("a") }
        val second = queue.run("b") { PersistOutcome.Saved("b") }

        assertEquals(PersistOutcome.Saved("a"), first)
        assertEquals(PersistOutcome.Saved("b"), second)
    }

    @Test
    fun cancelledLatestDoesNotStrandSupersededSaveOrWriteStaleText() = runBlocking {
        val queue = EditorPersistQueue()
        val release = CompletableDeferred<Unit>()
        val blocker = async(start = CoroutineStart.UNDISPATCHED) {
            queue.run("s") {
                release.await()
                PersistOutcome.Saved("first")
            }
        }
        var staleWritten = false
        val stale = async(start = CoroutineStart.UNDISPATCHED) {
            queue.run("s") {
                staleWritten = true
                PersistOutcome.Saved("stale")
            }
        }
        val latest = async(start = CoroutineStart.UNDISPATCHED) {
            queue.run("s") { PersistOutcome.Saved("latest") }
        }
        latest.cancelAndJoin()
        release.complete(Unit)

        assertEquals(PersistOutcome.Saved("first"), blocker.await())
        assertTrue(withTimeout(2_000) { stale.await() } is PersistOutcome.Failed)
        assertFalse(staleWritten)
        assertEquals(PersistOutcome.Saved("retry"), queue.run("s") { PersistOutcome.Saved("retry") })
    }

    @Test
    fun cancelledMiddleSaveDoesNotBreakWaitingForFinalConflict() = runBlocking {
        val queue = EditorPersistQueue()
        val release = CompletableDeferred<Unit>()
        val blocker = async(start = CoroutineStart.UNDISPATCHED) {
            queue.run("other") {
                release.await()
                PersistOutcome.Saved("other")
            }
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            queue.run("s") { PersistOutcome.Saved("stale") }
        }
        val middle = async(start = CoroutineStart.UNDISPATCHED) {
            queue.run("s") { PersistOutcome.Saved("unused") }
        }
        val conflict = PersistOutcome.Conflict("changed")
        val last = async(start = CoroutineStart.UNDISPATCHED) {
            queue.run("s") { conflict }
        }
        middle.cancelAndJoin()
        release.complete(Unit)

        assertEquals(PersistOutcome.Saved("other"), blocker.await())
        assertEquals(conflict, withTimeout(2_000) { first.await() })
        assertEquals(conflict, last.await())
    }

    @Test
    fun writeCancellationPropagatesAndNextSaveStartsFresh() = runBlocking {
        val queue = EditorPersistQueue()
        val cancelled = async {
            queue.run("s") { throw CancellationException("cancelled") }
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(PersistOutcome.Saved("ok"), queue.run("s") { PersistOutcome.Saved("ok") })
    }
}
