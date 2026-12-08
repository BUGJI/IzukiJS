package com.benton.izukijs.remote

import org.json.JSONObject

/**
 * 远程写操作的短期去重表。
 *
 * 服务器在弱网 / 重连后可能重发同一条 `op_id`；60 秒内返回第一次的结果，
 * 避免批量场景里重复点击。只保存响应快照，不保存设备状态。
 */
class RemoteIdempotency(
    private val ttlMs: Long = 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = 128,
) {

    private data class Entry(val at: Long, val response: JSONObject)

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun get(opId: String): JSONObject? {
        prune()
        val entry = entries[opId] ?: return null
        return JSONObject(entry.response.toString())
    }

    @Synchronized
    fun put(opId: String, response: JSONObject) {
        prune()
        entries[opId] = Entry(now(), JSONObject(response.toString()))
        while (entries.size > maxEntries) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }

    private fun prune() {
        val cutoff = now() - ttlMs
        entries.entries.removeIf { it.value.at < cutoff }
    }
}
