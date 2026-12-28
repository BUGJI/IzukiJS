package com.benton.izukijs.ocr

/**
 * 由同一行的多个 OCR 块合成的「行」。
 *
 * OCR 引擎经常把一句话切成多块（`Read` / `timed` / `out`），按单块匹配会导致整句失配。
 * [text] 用空格连接块文本，[left]/[top]/[right]/[bottom] 为整行包围盒。
 */
data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Double? = null,
    val blockCount: Int = 1,
) {
    val x: Int get() = (left + right) / 2

    val y: Int get() = (top + bottom) / 2

    val width: Int get() = (right - left).coerceAtLeast(0)

    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/** 行文本匹配结果；[fuzzy] 为 true 表示精确匹配失败后按编辑距离命中。 */
data class OcrLineMatch(
    val line: OcrLine,
    val fuzzy: Boolean = false,
    val similarity: Double = 1.0,
)

/**
 * 把单块 OCR 结果按行聚合。
 *
 * 判定规则：
 * - 垂直中心差不超过较高块高度的一半，视为同一行；
 * - 同一行内按 x 排序，水平间距超过行高的一定倍数时拆段，避免把左右两栏拼成一句。
 */
object OcrLineSynthesis {

    /** 文字块只追加。随行维护上下边界，避免每次判断归属都重新遍历整行。 */
    private class Row(first: OcrBlock) {
        val blocks = mutableListOf(first)
        var top = first.top
            private set
        var bottom = first.bottom
            private set

        fun add(block: OcrBlock) {
            blocks.add(block)
            top = minOf(top, block.top)
            bottom = maxOf(bottom, block.bottom)
        }
    }

    /**
     * 行聚合参数。默认值保持原有自适应行为；显式指定时用于脚本 / MCP 的稳定输出。
     *
     * [maxGapY] 为同一行的最大垂直中心差（像素），[maxGapX] 为同行拆段的最大水平间距。
     */
    data class Options(
        val maxGapY: Int? = null,
        val maxGapX: Int? = null,
    )

    fun synthesize(blocks: List<OcrBlock>, options: Options = Options()): List<OcrLine> {
        if (blocks.isEmpty()) return emptyList()
        val sorted = blocks.sortedWith(compareBy({ it.y }, { it.left }))
        val rows = ArrayList<Row>()
        for (block in sorted) {
            val row = rows.firstOrNull { sameRow(it, block, options.maxGapY) }
            if (row == null) {
                rows.add(Row(block))
            } else {
                row.add(block)
            }
        }
        val out = ArrayList<OcrLine>(rows.size)
        rows.forEach { row -> out.addAll(splitIntoSegments(row, options.maxGapX)) }
        return out.sortedWith(compareBy({ it.top }, { it.left }))
    }

    private fun sameRow(
        row: Row,
        block: OcrBlock,
        maxGapY: Int?,
    ): Boolean {
        val rowTop = row.top
        val rowBottom = row.bottom
        val rowHeight = (rowBottom - rowTop).coerceAtLeast(1)
        val overlap = minOf(rowBottom, block.bottom) - maxOf(rowTop, block.top)
        if (overlap > 0 && overlap >= minOf(rowHeight, block.height).coerceAtLeast(1) / 2) {
            return true
        }
        val center = (rowTop + rowBottom) / 2
        val limit = maxGapY ?: (maxOf(rowHeight, block.height) / 2)
        return kotlin.math.abs(center - block.y) <= limit
    }

    private fun splitIntoSegments(row: Row, maxGapX: Int?): List<OcrLine> {
        val ordered = row.blocks.sortedBy { it.left }
        val lineHeight = (row.bottom - row.top).coerceAtLeast(1)
        val maxGap = maxGapX ?: maxOf(MIN_JOIN_GAP_PX, (lineHeight * JOIN_GAP_FACTOR).toInt())
        val segments = ArrayList<MutableList<OcrBlock>>()
        var current = mutableListOf(ordered.first())
        segments.add(current)
        var previous = ordered.first()
        for (index in 1 until ordered.size) {
            val block = ordered[index]
            val gap = block.left - previous.right
            if (gap > maxGap) {
                current = mutableListOf(block)
                segments.add(current)
            } else {
                current.add(block)
            }
            previous = block
        }
        return segments.map { segment -> toLine(segment) }
    }

    private fun toLine(blocks: List<OcrBlock>): OcrLine {
        val confidences = blocks.mapNotNull { it.confidence }
        return OcrLine(
            text = blocks.map { it.text }.filter { it.isNotBlank() }.joinToString(" "),
            left = blocks.minOf { it.left },
            top = blocks.minOf { it.top },
            right = blocks.maxOf { it.right },
            bottom = blocks.maxOf { it.bottom },
            confidence = confidences.takeIf { it.isNotEmpty() }?.average(),
            blockCount = blocks.size,
        )
    }

    private const val JOIN_GAP_FACTOR = 2.0
    private const val MIN_JOIN_GAP_PX = 24
}

/**
 * OCR 文本匹配：先做空白归一化的精确包含匹配，再按编辑距离做保守模糊匹配。
 *
 * 模糊匹配只在精确匹配为空时使用，并在结果里标记，调用方可自行决定是否信任。
 */
object OcrMatcher {

    fun match(
        lines: List<OcrLine>,
        query: String,
        fuzzy: Boolean = true,
        minConfidence: Double = 0.0,
    ): List<OcrLineMatch> {
        val normalizedQuery = normalize(query)
        if (normalizedQuery.isEmpty()) return emptyList()
        val candidates = lines.filter { line ->
            val confidence = line.confidence
            confidence == null || confidence >= minConfidence
        }
        val exact = candidates.filter { normalize(it.text).contains(normalizedQuery) }
        if (exact.isNotEmpty()) {
            return exact.map { OcrLineMatch(it) }
        }
        if (!fuzzy) return emptyList()
        val fuzzyMatches = ArrayList<OcrLineMatch>()
        for (line in candidates) {
            fuzzyMatch(normalizedQuery, line, normalize(line.text))?.let { fuzzyMatches.add(it) }
        }
        return fuzzyMatches
    }

    /** 每行只归一化一次。各词独立执行精确优先、按阅读顺序取首个匹配的规则。 */
    internal fun findFirstBatch(
        lines: List<OcrLine>,
        queries: List<String>,
        fuzzy: Boolean = true,
        minConfidence: Double = 0.0,
    ): List<OcrLineMatch?> {
        val eligible = lines.filter { it.confidence == null || it.confidence >= minConfidence }
        val texts = eligible.map { normalize(it.text) }
        val keys = queries.map { normalize(it) }
        // 包括未命中的词也只算一次，最后按原始位置展开。
        val hits = keys.distinct().associateWith { key ->
            if (key.isEmpty()) return@associateWith null
            val exact = texts.indexOfFirst { it.contains(key) }
            when {
                exact >= 0 -> OcrLineMatch(eligible[exact])
                !fuzzy -> null
                else -> texts.indices.firstNotNullOfOrNull { i -> fuzzyMatch(key, eligible[i], texts[i]) }
            }
        }
        return keys.map { hits[it] }
    }

    private fun fuzzyMatch(query: String, line: OcrLine, text: String): OcrLineMatch? {
        val best = bestDistance(query, text) ?: return null
        if (best > maxDistance(query.length)) return null
        return OcrLineMatch(line, fuzzy = true, similarity = 1.0 - best.toDouble() / query.length)
    }

    fun normalize(text: String): String = text
        .lowercase()
        .replace(WHITESPACE, "")

    private fun maxDistance(length: Int): Int = when {
        length <= 1 -> 0
        length <= 3 -> 1
        length <= 6 -> 1
        length <= 12 -> 2
        else -> maxOf(2, length / 6)
    }

    /**
     * 短行沿用整行距离。长行允许从任意位置开始匹配，逐列更新编辑距离。
     * 距离不超过 k 的片段长度一定在 query.length ± k 之间，因此无需枚举窗口。
     */
    private fun bestDistance(query: String, text: String): Int? {
        if (text.isEmpty()) return null
        val m = query.length
        val limit = maxDistance(m)
        if (text.length <= m) {
            return if (m - text.length > limit) null else distance(query, text)
        }
        // 精确包含已在 match 中检查，单字查询到此不会再命中。
        if (limit == 0) return null
        val cost = IntArray(m + 1) { it }
        var best = m
        for (ch in text) {
            // cost[0] 始终为 0，跳过任意长度的前缀都不产生编辑代价。
            var diagonal = 0
            for (j in 1..m) {
                val previous = cost[j]
                val mismatch = if (query[j - 1] == ch) 0 else 1
                cost[j] = minOf(previous + 1, cost[j - 1] + 1, diagonal + mismatch)
                diagonal = previous
            }
            best = minOf(best, cost[m])
            if (best == 1) return 1
        }
        return best.takeIf { it <= limit }
    }

    private fun distance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + cost,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    private val WHITESPACE = Regex("\\s+")
}
