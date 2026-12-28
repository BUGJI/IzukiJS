package com.benton.izukijs.runtime

import com.benton.izukijs.core.log.LogLevel
import java.io.File
import java.io.RandomAccessFile

/** 从文件末尾按完整记录倒读，命中足够行后立即停止，返回时恢复写入顺序。 */
internal object LogTail {
    fun read(file: File, maxBytes: Long, limit: Int, accept: (String) -> Boolean = { true }): String {
        if (limit <= 0 || maxBytes <= 0) return ""
        val hits = ArrayList<String>()
        RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            val window = minOf(length, maxBytes).toInt()
            if (window == 0) return ""
            // 常见的少量查询只读最后 8 KiB。跨过首块时才扩展到完整窗口，保留未解码的半行。
            var bytes = ByteArray(minOf(window, 8192))
            var start = length - bytes.size
            input.seek(start)
            input.readFully(bytes)
            var end = bytes.size
            var i = end - 1
            while (true) {
                while (i >= 0 && bytes[i] != '\n'.code.toByte()) i--
                if (i < 0 && bytes.size < window) {
                    val extra = window - bytes.size
                    val expanded = ByteArray(window)
                    bytes.copyInto(expanded, extra, 0, end)
                    bytes = expanded
                    start -= extra
                    input.seek(start)
                    input.readFully(bytes, 0, extra)
                    end += extra
                    i = extra - 1
                    continue
                }
                if (i < 0 && start > 0) {
                    // 只探测窗口前一字节，区分首行恰好完整与被截断（含 UTF-8 多字节字符）。
                    input.seek(start - 1)
                    if (input.read() != '\n'.code) break
                }
                if (end > i + 1) {
                    val line = String(bytes, i + 1, end - i - 1, Charsets.UTF_8)
                    if (accept(line)) hits.add(line)
                }
                if (i < 0 || hits.size >= limit) break
                end = i
                i--
            }
        }
        return hits.asReversed().joinToString("\n")
    }

    /** 保持对畸形行、日志级别、时间戳和仅搜索消息正文的原有处理。 */
    fun filter(level: String?, since: Long, grep: String?): (String) -> Boolean {
        val name = level?.trim()
        val minLevel = LogLevel.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
        val keyword = grep?.takeIf { it.isNotBlank() }
        return accept@{ line ->
            val first = line.indexOf('|')
            if (first <= 0) return@accept false
            val second = line.indexOf('|', first + 1)
            if (second <= first + 1) return@accept false
            val time = line.substring(0, first).toLongOrNull() ?: return@accept false
            if (since > 0L && time < since) return@accept false
            val length = second - first - 1
            val severity = LogLevel.entries.firstOrNull {
                it.name.length == length && line.regionMatches(first + 1, it.name, 0, length, ignoreCase = true)
            } ?: return@accept false
            (minLevel == null || severity >= minLevel) &&
                (keyword == null || line.indexOf(keyword, second + 1, ignoreCase = true) >= 0)
        }
    }
}
