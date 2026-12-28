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
    /** 在 items 中的下标；日志只记下标，不记调用方的 id。 */
    val index: Int,
    /** 原样返回给脚本的 id：给出时保留 JSON 类型（字符串 / 数字等），未给时为下标（数字）。 */
    val id: Any,
    val path: String,
    val threshold: Double,
    val region: BatchRegion?,
    val limit: Int,
    val options: TemplateMatchOptions,
    val failure: String? = null,
    /** 解析失败时出问题的字段名，只用于日志（不含字段值）。 */
    val field: String? = null,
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
    const val REASON_TEMPLATE_CONSTANT = "TEMPLATE_CONSTANT"
    const val REASON_STOPPED = "STOPPED"

    /** 一帧内区域预处理缓存的字节预算；超出时在项与项之间淘汰最久未用的条目。 */
    const val FRAME_CACHE_BUDGET_BYTES = 64L * 1024 * 1024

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
        // 保留原始 JSON 类型：脚本传数字 7 就拿回数字 7，便于直接当下标 / 数字使用。
        // 小数在 Android 的 org.json 是 Double、JVM 版可能是 BigDecimal，统一成 Double，两端行为一致。
        val id: Any = when (val raw = obj?.takeIf { it.has("id") && !it.isNull("id") }?.opt("id")) {
            null -> index
            is Int, is Long -> raw
            is Number -> raw.toDouble()
            else -> raw
        }
        fun fail(reason: String, field: String) = BatchItem(
            index = index,
            id = id,
            path = "",
            threshold = DEFAULT_THRESHOLD,
            region = null,
            limit = 1,
            options = TemplateMatchOptions.DEFAULT,
            failure = reason,
            field = field,
        )
        if (obj == null) return fail(REASON_OPTIONS_INVALID, "item")
        val path = if (obj.isNull("path")) "" else obj.optString("path", "").trim()
        if (path.isEmpty()) return fail(REASON_TEMPLATE_MISSING, "path")
        // 给了但解析不出数字时判无效，而不是悄悄换成默认阈值。
        val threshold = if (obj.isNull("threshold")) {
            DEFAULT_THRESHOLD
        } else {
            obj.optDouble("threshold", Double.NaN)
        }
        if (!threshold.isFinite()) return fail(REASON_OPTIONS_INVALID, "threshold")
        val region = if (obj.isNull("region")) {
            null
        } else {
            val raw = obj.opt("region") as? JSONObject
                ?: return fail(REASON_REGION_INVALID, "region")
            parseRegion(raw)
        }
        val limit = if (obj.isNull("limit")) 1 else obj.optInt("limit", 1)
        val options = when (val parsed = TemplateMatchOptionsParser.parse(obj)) {
            is TemplateOptionsParse.Valid -> parsed.options
            is TemplateOptionsParse.Invalid -> return fail(REASON_OPTIONS_INVALID, parsed.field)
        }
        return BatchItem(
            index = index,
            id = id,
            path = path,
            threshold = threshold,
            region = region,
            limit = limit.coerceIn(1, maxMatches),
            options = options,
        )
    }

    internal fun parseRegion(obj: JSONObject): BatchRegion {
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

    /**
     * 本批需要同时留在进程级模板缓存里的条目数估计：每个不同的「路径 + 预处理 + baseWidth」一格，
     * 单结果粗搜再加一格粗搜模板。失败项不计。用于 [TemplateImageCache.reserve]，避免默认 8 格容量下
     * 十张数字模板每轮互相挤出缓存。
     */
    fun templateCacheEntries(items: List<BatchItem>): Int {
        val keys = HashSet<String>()
        for (item in items) {
            if (item.failure != null) continue
            val options = item.options
            val base = if (options.isDefault) {
                item.path
            } else {
                "${item.path}|${TemplateMatchPlan.preprocessKey(options)}|w=${options.baseWidth}"
            }
            keys.add(base)
            if (options.coarse && item.limit <= 1) keys.add("$base|coarse")
        }
        return keys.size
    }
}

/**
 * 按字节预算的 LRU 记账（不持有 Mat，只记键与字节数），供 `images.matchBatch` 的帧内区域缓存使用。
 *
 * 淘汰只在调用方显式 [evictOverBudget] 时发生（批量匹配在两项之间调用），保证正在使用的 Mat
 * 不会在一项匹配中途被释放。单项本身超过预算时照常完成，下一次淘汰再回收。
 */
class FrameCacheBudget(private val budgetBytes: Long) {
    private val sizes = LinkedHashMap<String, Long>(16, 0.75f, true)

    var totalBytes: Long = 0L
        private set

    /** 记录一次使用；新键加入时累加字节数。 */
    fun touch(key: String, bytes: Long) {
        val existing = sizes[key]
        if (existing == null) {
            val size = bytes.coerceAtLeast(0L)
            sizes[key] = size
            totalBytes += size
        }
    }

    /** 超出预算时按最久未用顺序返回要淘汰的键（已从记账中移除）。 */
    fun evictOverBudget(): List<String> {
        if (totalBytes <= budgetBytes) return emptyList()
        val evicted = ArrayList<String>()
        val iterator = sizes.entries.iterator()
        while (totalBytes > budgetBytes && iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            totalBytes -= entry.value
            evicted.add(entry.key)
        }
        return evicted
    }

    fun remove(key: String) {
        sizes.remove(key)?.let { totalBytes -= it }
    }

    fun clear() {
        sizes.clear()
        totalBytes = 0L
    }
}
