package com.benton.izukijs.ui.editor

/**
 * 编辑器的纯文本操作。
 *
 * 不依赖 Compose，便于 JVM 单测；屏幕层只负责把状态传进来、把结果写回。
 */
internal object EditorTextOps {

    /** 从光标所在行的行首到文末，用于「运行到光标」。 */
    fun codeFromCursor(text: String, cursor: Int): String {
        val safe = cursor.coerceIn(0, text.length)
        val lineStart = if (safe <= 0) {
            0
        } else {
            text.lastIndexOf('\n', safe - 1).let { if (it < 0) 0 else it + 1 }
        }
        return text.substring(lineStart)
    }

    /** 查找栏的下一个匹配；[current] 为 -1 表示尚未定位。 */
    fun nextMatch(current: Int, count: Int): Int = when {
        count <= 0 -> -1
        current < 0 -> 0
        else -> (current + 1) % count
    }

    /** 查找栏的上一个匹配；[current] 为 -1 时从末尾开始。 */
    fun previousMatch(current: Int, count: Int): Int = when {
        count <= 0 -> -1
        current < 0 -> count - 1
        else -> (current - 1 + count) % count
    }

    /** 替换单个匹配；[range] 使用闭区间，与 `findAllMatches` 一致。 */
    fun replaceRange(text: String, range: IntRange, replacement: String): String =
        text.replaceRange(range.first, range.last + 1, replacement)
}
