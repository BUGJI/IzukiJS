package com.benton.izukijs.vision

import com.benton.izukijs.ocr.OcrLine

/** 只属于一次组合识别。只存行，不存位图，也不缓存各子条件的匹配结果。 */
internal class OcrFrameCache {
    data class Key(
        val roi: Box,
        val onlyRec: Boolean,
        val method: Int?,
        val ranges: List<Pair<List<Int>, List<Int>>>,
    )

    private val entries = HashMap<Key, List<OcrLine>>()
    private var remainingLines = 1024
    private var remainingChars = 65_536

    fun key(roi: Box, spec: OcrSpec): Key? {
        val filter = spec.colorFilter
        // IntArray 的默认相等判断只比较引用。按值保存实际预处理参数，过大的配置直接跳过复用。
        val ranges = filter?.ranges.orEmpty()
        if (ranges.size > 32 || ranges.any { it.first.size > 4 || it.second.size > 4 }) return null
        return Key(roi, spec.onlyRec, filter?.method, ranges.map { it.first.toList() to it.second.toList() })
    }

    operator fun get(key: Key): List<OcrLine>? = entries[key]

    fun put(key: Key, lines: List<OcrLine>) {
        if (entries.size >= 8 || lines.size > remainingLines || entries.containsKey(key)) return
        val chars = lines.sumOf { it.text.length.toLong() }
        if (chars > remainingChars) return
        entries[key] = lines
        remainingLines -= lines.size
        remainingChars -= chars.toInt()
    }
}
