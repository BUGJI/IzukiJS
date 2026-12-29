package com.benton.izukijs.ui.editor

import com.benton.izukijs.model.ScriptInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 仅用于编辑器落盘和归档，不改变项目内脚本的运行 id 或参数归属。 */
internal fun ScriptInfo.editorDocument(entry: ScriptInfo?): ScriptInfo =
    if (entry?.isProjectEntry == true && entry.file == file) entry else this

/** 一次保存请求的最终结果；被更新版本取代时返回最终版本的成败。 */
sealed interface PersistOutcome {
    data class Saved(val content: String) : PersistOutcome

    data class Conflict(val actualSha256: String) : PersistOutcome

    data class Failed(val message: String? = null) : PersistOutcome
}

/**
 * 同一文件还在排队的请求共用一个结果，只有最后一个请求写盘。
 * 开始写盘时移除队列项，后续请求独立排队，也不会长期保留已保存文件的全文。
 */
class EditorPersistQueue {
    private class Request(val result: CompletableDeferred<PersistOutcome>)

    private val lock = Any()
    private val writeMutex = Mutex()
    private val pending = mutableMapOf<String, Request>()

    suspend fun run(key: String, write: suspend () -> PersistOutcome): PersistOutcome {
        val request = synchronized(lock) {
            Request(pending[key]?.result ?: CompletableDeferred()).also { pending[key] = it }
        }
        var writing = false
        var outcome: PersistOutcome? = null
        try {
            outcome = writeMutex.withLock {
                writing = synchronized(lock) { pending.remove(key, request) }
                if (!writing) return@withLock null
                try {
                    write()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    PersistOutcome.Failed(e.message)
                }
            }
            return outcome ?: request.result.await()
        } finally {
            // 最新请求在等锁时取消，也要释放前面的等待者；已被取代的请求不能代发结果。
            if (writing || synchronized(lock) { pending.remove(key, request) }) {
                request.result.complete(outcome ?: PersistOutcome.Failed())
            }
        }
    }
}
