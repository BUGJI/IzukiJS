package com.benton.izukijs.ocr

import org.json.JSONArray
import org.json.JSONObject

/** 一批关键词共用一次识别。只在本次调用内复用，不缓存屏幕文字或跨帧坐标。 */
internal class OcrFindBatch private constructor(
    private val queries: List<String>,
    private val fuzzy: Boolean,
    private val threshold: Double,
) {
    fun find(left: Int, top: Int, recognize: () -> OcrResult?): JSONObject? {
        val result = recognize() ?: return null
        val lines = OcrLineSynthesis.synthesize(result.blocks)
        val hits = OcrMatcher.findFirstBatch(lines, queries, fuzzy, threshold)
        val results = JSONArray()
        for (hit in hits) {
            val line = hit?.line
            if (line == null) {
                results.put(JSONObject.NULL)
            } else {
                results.put(
                    JSONObject().put("x", left + line.x).put("y", top + line.y)
                        .put("width", line.width).put("height", line.height),
                )
            }
        }
        return JSONObject().put("results", results)
    }

    companion object {
        private const val MAX_ITEMS = 64
        private const val MAX_LENGTH = 256

        /** 先校验再截图，避免无效请求触发在线识别。 */
        fun parse(items: JSONArray, options: JSONObject): OcrFindBatch? {
            if (items.length() !in 1..MAX_ITEMS) return null
            val queries = ArrayList<String>(items.length())
            for (i in 0 until items.length()) {
                val text = items.opt(i) as? String ?: return null
                if (text.isBlank() || text.length > MAX_LENGTH) return null
                queries.add(text)
            }
            if (options.has("roi")) {
                val roi = options.optJSONObject("roi") ?: return null
                for (field in listOf("x", "y", "w", "h", "width", "height")) {
                    if (!roi.has(field)) continue
                    // 避免小数宽高截断为 0 后，意外扩展到屏幕边缘。
                    val value = (roi.opt(field) as? Number)?.toDouble() ?: return null
                    if (value != value.toInt().toDouble()) return null
                }
            }
            val threshold = options.optDouble("threshold", 0.0)
            if (options.has("threshold") && options.opt("threshold") !is Number) return null
            if (threshold !in 0.0..1.0) return null
            if (options.has("fuzzy") && options.opt("fuzzy") !is Boolean) return null
            return OcrFindBatch(queries, options.optBoolean("fuzzy", true), threshold)
        }
    }
}
