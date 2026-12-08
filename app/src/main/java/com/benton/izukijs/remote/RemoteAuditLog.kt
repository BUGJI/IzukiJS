package com.benton.izukijs.remote

import android.content.Context
import com.benton.izukijs.mcp.core.McpAuditSanitizer
import java.io.File
import org.json.JSONObject

/**
 * 远程调用审计日志。
 *
 * 与 MCP 审计分开落盘（`remote_audit.jsonl`），便于设备本地区分「AI 客户端」与
 * 「远程控制器」；参数复用 MCP 的脱敏实现，令牌 / 密码 / PIN 不会写入文件。
 */
class RemoteAuditLog internal constructor(private val file: File) {

    constructor(context: Context) : this(File(context.filesDir, FILE_NAME))

    private val lock = Any()

    fun record(
        method: String,
        arguments: JSONObject,
        ok: Boolean,
        message: String? = null,
    ) {
        val entry = JSONObject().apply {
            put("time", System.currentTimeMillis())
            put("method", method)
            put("ok", ok)
            put("args", McpAuditSanitizer.sanitize(arguments, 0))
            message?.takeIf { it.isNotBlank() }?.let { put("message", it.take(500)) }
        }
        synchronized(lock) {
            runCatching {
                if (entry.toString().length > MAX_ENTRY_CHARS) {
                    entry.put("args", "…")
                }
                file.appendText(entry.toString() + "\n")
                trimLocked()
            }
        }
    }

    fun tail(maxLines: Int = 100): String = synchronized(lock) {
        runCatching {
            if (!file.exists()) return ""
            file.readLines().takeLast(maxLines.coerceIn(1, MAX_LINES)).joinToString("\n")
        }.getOrDefault("")
    }

    private fun trimLocked() {
        if (file.length() <= MAX_BYTES) return
        runCatching {
            val lines = file.readLines().takeLast(MAX_LINES)
            file.writeText(lines.joinToString("\n", postfix = "\n"))
        }
    }

    private companion object {
        const val FILE_NAME = "remote_audit.jsonl"
        const val MAX_BYTES = 512L * 1024L
        const val MAX_LINES = 1000
        const val MAX_ENTRY_CHARS = 4000
    }
}
