package com.benton.izukijs.vision

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** 找图前对屏幕区域与模板做的同一种预处理。 */
enum class TemplatePreprocess(val key: String) {
    RAW("raw"),
    GRAY("gray"),
    BINARY("binary"),

    /** 按目标颜色 ± 容差生成 0 / 255 掩码（类似 OpenCV inRange），适合固定配色的文字 / 数字。 */
    COLOR("color"),
    ;

    companion object {
        fun parse(value: String?): TemplatePreprocess? {
            if (value.isNullOrBlank()) return RAW
            return entries.firstOrNull { it.key.equals(value.trim(), ignoreCase = true) }
        }
    }
}

/** 缩放插值方式；由 Android 侧映射到 OpenCV 常量。 */
enum class ResizeInterpolation { NONE, AREA, CUBIC }

/**
 * `images.findImage(..., options)` 的扩展选项。全部为默认值时走原有匹配路径，行为不变。
 *
 * - [baseWidth]：模板制作时的屏幕短边像素；> 0 时按当前短边 / baseWidth 缩放模板一次并缓存；
 * - [coarse]：先在 [TemplateMatchPlan.COARSE_SCALE] 缩小图上粗搜，再在候选附近按原尺寸复核；
 * - [coarseMargin]：粗搜得分允许低于阈值的幅度（缩小后细节损失会拉低得分）；
 * - [color] / [colorTolerance]：仅 [TemplatePreprocess.COLOR] 使用，目标色 0xRRGGBB 与每通道容差。
 */
data class TemplateMatchOptions(
    val preprocess: TemplatePreprocess = TemplatePreprocess.RAW,
    val binaryThreshold: Int = DEFAULT_BINARY_THRESHOLD,
    val baseWidth: Int = 0,
    val coarse: Boolean = false,
    val coarseMargin: Double = DEFAULT_COARSE_MARGIN,
    val color: Int = 0,
    val colorTolerance: Int = TemplateColorFilter.DEFAULT_TOLERANCE,
) {
    val isDefault: Boolean
        get() = preprocess == TemplatePreprocess.RAW && baseWidth <= 0 && !coarse

    companion object {
        const val DEFAULT_BINARY_THRESHOLD = 128
        const val DEFAULT_COARSE_MARGIN = 0.1
        val DEFAULT = TemplateMatchOptions()
    }
}

/** 区域内的整数矩形（相对查找区域左上角）。 */
data class MatchWindow(val x: Int, val y: Int, val width: Int, val height: Int)

/** 找图扩展选项的纯决策逻辑（缩放比例、插值、复核窗口、缓存键），不依赖 OpenCV。 */
object TemplateMatchPlan {

    /** 粗搜缩放比例。 */
    const val COARSE_SCALE = 0.75

    /** 缩放比例与 1 的差小于该值时视为不缩放，避免 1080 / 1080.5 之类的无意义重采样。 */
    private const val SCALE_EPSILON = 0.005

    /** 粗搜时模板短边至少保留的像素；更小时细节不足，直接走全尺寸匹配。 */
    const val COARSE_MIN_TEMPLATE_SIDE = 8

    /** 当前截图短边相对 [baseWidth] 的模板缩放比例；未设置或非法时为 1。 */
    fun templateScale(screenWidth: Int, screenHeight: Int, baseWidth: Int): Double {
        if (baseWidth <= 0 || screenWidth <= 0 || screenHeight <= 0) return 1.0
        val scale = minOf(screenWidth, screenHeight).toDouble() / baseWidth
        return if (abs(scale - 1.0) < SCALE_EPSILON) 1.0 else scale
    }

    /** 缩放后的尺寸，至少 1 像素。 */
    fun scaledSize(width: Int, height: Int, scale: Double): Pair<Int, Int> =
        max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())

    /** 缩小用 AREA（抗锯齿），放大用 CUBIC，比例为 1 时不重采样。 */
    fun interpolation(scale: Double): ResizeInterpolation = when {
        abs(scale - 1.0) < SCALE_EPSILON -> ResizeInterpolation.NONE
        scale < 1.0 -> ResizeInterpolation.AREA
        else -> ResizeInterpolation.CUBIC
    }

    /** 粗搜是否值得：模板缩小后仍有足够细节，且缩小后的区域能容纳模板。 */
    fun coarseUsable(templateWidth: Int, templateHeight: Int, regionWidth: Int, regionHeight: Int): Boolean {
        val (tw, th) = scaledSize(templateWidth, templateHeight, COARSE_SCALE)
        val (rw, rh) = scaledSize(regionWidth, regionHeight, COARSE_SCALE)
        return minOf(tw, th) >= COARSE_MIN_TEMPLATE_SIDE && tw <= rw && th <= rh
    }

    /** 粗搜得分门槛：阈值减去容差，且不低于 0。 */
    fun coarseThreshold(threshold: Double, margin: Double): Double =
        (threshold - margin.coerceIn(0.0, 1.0)).coerceAtLeast(0.0)

    /**
     * 由粗搜命中位置（缩小图中模板左上角）推算全尺寸复核窗口。
     *
     * 窗口至少容纳一个模板，并向四周扩出 [margin]（默认按缩放取整误差估算），
     * 最终裁剪到查找区域内。区域本身不能容纳模板时返回 null。
     */
    fun verifyWindow(
        coarseX: Int,
        coarseY: Int,
        coarseScale: Double,
        templateWidth: Int,
        templateHeight: Int,
        regionWidth: Int,
        regionHeight: Int,
        margin: Int = defaultVerifyMargin(coarseScale),
    ): MatchWindow? {
        if (templateWidth > regionWidth || templateHeight > regionHeight || coarseScale <= 0.0) return null
        val fx = (coarseX / coarseScale).roundToInt()
        val fy = (coarseY / coarseScale).roundToInt()
        val pad = margin.coerceAtLeast(0)
        val left = (fx - pad).coerceIn(0, regionWidth - templateWidth)
        val top = (fy - pad).coerceIn(0, regionHeight - templateHeight)
        val right = (fx + templateWidth + pad).coerceIn(left + templateWidth, regionWidth)
        val bottom = (fy + templateHeight + pad).coerceIn(top + templateHeight, regionHeight)
        return MatchWindow(left, top, right - left, bottom - top)
    }

    /** 缩小图中 1 像素对应全尺寸约 1/scale 像素；再加 2 像素容纳插值偏移。 */
    fun defaultVerifyMargin(coarseScale: Double): Int =
        if (coarseScale <= 0.0) 4 else max(4, ceil(1.0 / coarseScale).toInt() + 2)

    /**
     * 只凭图片头尺寸预判模板缩放后能否放进区域。OpenCV imread 会按 EXIF 方向旋转 JPEG，
     * 头里的宽高可能与解码结果对调，所以两个方向都放不下才判「放不下」；放得下时仍以解码后的检查为准。
     */
    fun templateMayFit(width: Int, height: Int, scale: Double, regionWidth: Int, regionHeight: Int): Boolean {
        val (w, h) = scaledSize(width, height, scale)
        return (w <= regionWidth && h <= regionHeight) || (h <= regionWidth && w <= regionHeight)
    }

    /** 标准差低于该值视为该通道无变化。 */
    private const val CONSTANT_STDDEV_EPSILON = 1e-6

    /**
     * 模板是否为纯色（每个通道标准差都约为 0）。TM_CCOEFF_NORMED 对零方差模板会把整张结果矩阵
     * 填成 1.0（或 NaN），任意位置都「命中」，所以这类模板必须在匹配前拒绝。
     * 反过来，纯色屏幕区域 + 非纯色模板得到的是 0 / NaN，不会误命中，无需特殊处理。
     */
    fun isConstantTemplate(channelStdDevs: DoubleArray): Boolean =
        channelStdDevs.isNotEmpty() && channelStdDevs.all { !it.isFinite() || it < CONSTANT_STDDEV_EPSILON }

    /** 派生模板（缩放 + 预处理）的缓存变体键；不含路径，路径与文件 mtime 由缓存负责。 */
    fun variantKey(scale: Double, options: TemplateMatchOptions): String =
        "s=${String.format(Locale.US, "%.4f", scale)}|p=${preprocessKey(options)}"

    /**
     * 预处理本身的键：同键的两次预处理对同一输入结果完全相同。
     * 模板变体缓存与 `images.matchBatch` 的区域预处理缓存共用，颜色过滤必须带上目标色与容差，
     * 否则不同颜色的模板会互相串用。
     */
    fun preprocessKey(options: TemplateMatchOptions): String = when (options.preprocess) {
        TemplatePreprocess.BINARY -> "binary:${options.binaryThreshold}"
        TemplatePreprocess.COLOR ->
            "color:${String.format(Locale.US, "%06X", options.color and 0xFFFFFF)}:${options.colorTolerance}"
        else -> options.preprocess.key
    }
}
