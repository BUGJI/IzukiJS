package com.benton.izukijs.vision

import org.json.JSONArray
import org.json.JSONObject

/** `images.matchBatch` 单项的查找区域原始值；宽高为 null 时取截图宽高（与 `findImage` 的 region 一致）。 */
data class BatchRegion(val x: Int, val y: Int, val width: Int?, val height: Int?)

/**
 * `images.matchBatch` 的一项。[failure] 非空时该项不参与匹配，直接按原因返回 `ok:false`，
 * 其余字段此时没有意义。
 */
data class BatchItem(
    val id: String,
    val path: String,
    val threshold: Double,
    val region: BatchRegion?,
    val limit: Int,
    val options: TemplateMatchOptions,
    val failure: String? = null,
    /** 解析失败的细节，只用于日志。 */
    val detail: String? = null,
)

/** 整批解析结果：整体参数错误时为 [Invalid]，单项错误放在 [BatchItem.failure] 里。 */
sealed class BatchParse {
    data class Valid(val items: List<BatchItem>) : BatchParse()
    data class Invalid(val reason: String, val message: String) : BatchParse()
}

/** `images.matchBatch` 的纯逻辑：参数解析、区域裁剪、区域预处理缓存键。不依赖 OpenCV / android.*。 */
object MatchBatchPlan {

    /** 一批最多的模板数；超出时整批拒绝，而不是悄悄截断导致结果与 items 错位。 */
    const val MAX_ITEMS = 64

    const val DEFAULT_THRESHOLD = 0.8

    const val REASON_TEMPLATE_MISSING = "TEMPLATE_MISSING"
    const val REASON_REGION_INVALID = "REGION_INVALID"
    const val REASON_TEMPLATE_LARGER_THAN_REGION = "TEMPLATE_LARGER_THAN_REGION"
    const val REASON_OPTIONS_INVALID = "OPTIONS_INVALID"
    const val REASON_MATCH_FAILED = "MATCH_FAILED"
    const val REASON_ITEMS_INVALID = "ITEMS_INVALID"
    const val REASON_TOO_MANY_ITEMS = "TOO_MANY_ITEMS"
    const val REASON_CAPTURE_FAILED = "CAPTURE_FAILED"
    const val REASON_IMAGE_UNREADABLE = "IMAGE_UNREADABLE"
    const val REASON_OPENCV_UNAVAILABLE = "OPENCV_UNAVAILABLE"

    /**
     * 解析 items JSON 数组。[maxMatches] 为单项 `limit` 上限（开发者选项「找图最大结果数」）。
     * 单项字段错误不影响其它项；只有 items 本身不是非空数组或超过 [MAX_ITEMS] 时整体无效。
     */
    fun parseItems(json: String, maxMatches: Int): BatchParse {
        val array = try {
            JSONArray(json)
        } catch (t: Throwable) {
            return BatchParse.Invalid(REASON_ITEMS_INVALID, "批量找图参数解析失败: ${t.message}")
        }
        if (array.length() == 0) {
            return BatchParse.Invalid(REASON_ITEMS_INVALID, "批量找图失败：items 为空")
        }
        if (array.length() > MAX_ITEMS) {
            return BatchParse.Invalid(
                REASON_TOO_MANY_ITEMS,
                "批量找图失败：items 共 ${array.length()} 项，超过上限 $MAX_ITEMS",
            )
        }
        val cap = maxMatches.coerceAtLeast(1)
        return BatchParse.Valid(List(array.length()) { index -> parseItem(array.opt(index), index, cap) })
    }

    private fun parseItem(value: Any?, index: Int, maxMatches: Int): BatchItem {
        val obj = value as? JSONObject
        val id = obj?.takeIf { it.has("id") && !it.isNull("id") }?.optString("id") ?: index.toString()
        fun fail(reason: String, detail: String) = BatchItem(
            id = id,
            path = "",
            threshold = DEFAULT_THRESHOLD,
            region = null,
            limit = 1,
            options = TemplateMatchOptions.DEFAULT,
            failure = reason,
            detail = detail,
        )
        if (obj == null) return fail(REASON_OPTIONS_INVALID, "第 ${index + 1} 项不是对象")
        val path = if (obj.isNull("path")) "" else obj.optString("path", "").trim()
        if (path.isEmpty()) return fail(REASON_TEMPLATE_MISSING, "第 ${index + 1} 项缺少 path")
        // 给了但解析不出数字时判无效，而不是悄悄换成默认阈值。
        val threshold = if (obj.isNull("threshold")) {
            DEFAULT_THRESHOLD
        } else {
            obj.optDouble("threshold", Double.NaN)
        }
        if (!threshold.isFinite()) return fail(REASON_OPTIONS_INVALID, "第 ${index + 1} 项 threshold 无效")
        val region = if (obj.isNull("region")) {
            null
        } else {
            val raw = obj.opt("region") as? JSONObject
                ?: return fail(REASON_REGION_INVALID, "第 ${index + 1} 项 region 不是对象")
            parseRegion(raw)
        }
        val limit = if (obj.isNull("limit")) 1 else obj.optInt("limit", 1)
        val options = when (val parsed = TemplateMatchOptionsParser.parse(obj)) {
            is TemplateOptionsParse.Valid -> parsed.options
            is TemplateOptionsParse.Invalid -> return fail(REASON_OPTIONS_INVALID, parsed.message)
        }
        return BatchItem(
            id = id,
            path = path,
            threshold = threshold,
            region = region,
            limit = limit.coerceIn(1, maxMatches),
            options = options,
        )
    }

    private fun parseRegion(obj: JSONObject): BatchRegion {
        fun dim(primary: String, alias: String): Int? = when {
            obj.has(primary) && !obj.isNull(primary) -> obj.optInt(primary, 0)
            obj.has(alias) && !obj.isNull(alias) -> obj.optInt(alias, 0)
            else -> null
        }
        return BatchRegion(
            x = obj.optInt("x", 0),
            y = obj.optInt("y", 0),
            width = dim("width", "w"),
            height = dim("height", "h"),
        )
    }

    /**
     * 把区域裁剪到截图内，规则与 `findImage` 的 region 相同：宽高非正或与截图无交集时返回 null，
     * 部分越界时取交集。[region] 为 null 表示整屏。
     */
    fun clampRegion(region: BatchRegion?, screenWidth: Int, screenHeight: Int): MatchWindow? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        if (region == null) return MatchWindow(0, 0, screenWidth, screenHeight)
        val width = region.width ?: screenWidth
        val height = region.height ?: screenHeight
        if (width <= 0 || height <= 0) return null
        val left = maxOf(region.x.toLong(), 0L)
        val top = maxOf(region.y.toLong(), 0L)
        val right = minOf(region.x.toLong() + width, screenWidth.toLong())
        val bottom = minOf(region.y.toLong() + height, screenHeight.toLong())
        if (right <= left || bottom <= top) return null
        return MatchWindow(left.toInt(), top.toInt(), (right - left).toInt(), (bottom - top).toInt())
    }

    /** 区域预处理缓存键：同一区域 + 同一预处理只做一次（例如 10 张数字模板共用一块倒计时区域）。 */
    fun regionKey(window: MatchWindow, options: TemplateMatchOptions): String =
        "${window.x},${window.y},${window.width}x${window.height}|${TemplateMatchPlan.preprocessKey(options)}"
}
