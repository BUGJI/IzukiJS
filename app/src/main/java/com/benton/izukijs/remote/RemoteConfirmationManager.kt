package com.benton.izukijs.remote

import android.content.Context
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 设备本地确认。
 *
 * 高危 / 不可逆的远程操作（导入、重置、轮换令牌、清凭据等）不会直接执行：
 * 先在通知栏要求本机用户点「允许 / 拒绝」，远程只能轮询状态。
 * 这是防止服务器被攻破后直接清空设备配置的最后一道闸。
 */
class RemoteConfirmationManager(
    context: Context,
    private val scope: CoroutineScope,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {

    enum class State {
        PENDING,
        APPROVED,
        DENIED,
        EXPIRED,
    }

    data class Snapshot(
        val id: String,
        val state: State,
        val result: JSONObject? = null,
        val message: String? = null,
    )

    private data class Item(
        val id: String,
        val title: String,
        val message: String,
        val createdAt: Long,
        val action: () -> JSONObject,
        var state: State = State.PENDING,
        var result: JSONObject? = null,
    )

    private val items = ConcurrentHashMap<String, Item>()

    private val notifier = RemoteConfirmNotifier(context)

    fun request(title: String, message: String, action: () -> JSONObject): Snapshot {
        prune()
        val id = UUID.randomUUID().toString()
        val item = Item(
            id = id,
            title = title,
            message = message,
            createdAt = System.currentTimeMillis(),
            action = action,
        )
        items[id] = item
        notifier.show(item.id, item.title, item.message)
        scope.launch {
            delay(ttlMs)
            expire(id)
        }
        return snapshot(id) ?: Snapshot(id, State.EXPIRED)
    }

    fun snapshot(id: String): Snapshot? {
        val item = items[id] ?: return null
        synchronized(item) {
            return Snapshot(
                id = item.id,
                state = item.state,
                result = item.result?.let { JSONObject(it.toString()) },
                message = item.message,
            )
        }
    }

    fun approve(id: String) {
        val item = items[id] ?: return
        synchronized(item) {
            if (item.state != State.PENDING) return
            item.state = State.APPROVED
        }
        notifier.cancel(id)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { item.action() }.getOrElse { t ->
                    JSONObject().put("ok", false).put(
                        "error",
                        JSONObject()
                            .put("code", "internal")
                            .put("message", t.message ?: "本地执行失败")
                            .put("retriable", true),
                    )
                }
            }
            synchronized(item) { item.result = result }
        }
    }

    fun deny(id: String) {
        val item = items[id] ?: return
        synchronized(item) {
            if (item.state != State.PENDING) return
            item.state = State.DENIED
        }
        notifier.cancel(id)
    }

    private fun expire(id: String) {
        val item = items[id] ?: return
        synchronized(item) {
            if (item.state != State.PENDING) return
            item.state = State.EXPIRED
        }
        notifier.cancel(id)
    }

    /** 清理超过 TTL 的已完成项，避免长连接运行期间无界增长。 */
    private fun prune() {
        val cutoff = System.currentTimeMillis() - ttlMs * 2
        items.entries.removeIf { it.value.createdAt < cutoff }
    }

    private companion object {
        const val DEFAULT_TTL_MS = 60_000L
    }
}
