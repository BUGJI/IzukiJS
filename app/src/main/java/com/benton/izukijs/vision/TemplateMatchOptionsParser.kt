package com.benton.izukijs.vision

import kotlin.math.roundToInt
import org.json.JSONObject

/** 颜色过滤预处理（`preprocess: "color"`）的纯逻辑：颜色解析、容差换算、通道上下界。 */
object TemplateColorFilter {

    /** 默认每通道容差；与 A01 序点 inRange 常用的 ±40 一致。 */
    const val DEFAULT_TOLERANCE = 40

    /**
     * 解析目标色为 0xRRGGBB。
     *
     * 接受 `"#RRGGBB"` / `"0xRRGGBB"` / 裸十六进制，8 位时按 AARRGGBB 丢弃 alpha；
     * 整数（含 JS 位运算得到的负数 ARGB）只取低 24 位。其它类型、小数与非法字符返回 null。
     */
    fun parseColor(value: Any?): Int? = when (value) {
        null, JSONObject.NULL, is Boolean -> null
        is Int -> value and 0xFFFFFF
        is Long -> (value and 0xFFFFFFL).toInt()
        is Number -> {
            val d = value.toDouble()
            // JSON 里 0xFFFF0000 这类大数可能以 Double / BigDecimal 到达；只接受整数值。
            if (!d.isFinite() || d != Math.floor(d) || Math.abs(d) > 0xFFFFFFFFL.toDouble()) {
                null
            } else {
                (d.toLong() and 0xFFFFFFL).toInt()
            }
        }
        is String -> parseColorString(value)
        else -> null
    }

    private fun parseColorString(text: String): Int? {
        val trimmed = text.trim()
        val hex = when {
            trimmed.startsWith("#") -> trimmed.substring(1)
            trimmed.startsWith("0x", ignoreCase = true) -> trimmed.substring(2)
            else -> trimmed
        }
        if (hex.length != 6 && hex.length != 8) return null
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return (hex.toLong(16) and 0xFFFFFFL).toInt()
    }

    /** 相似度 0..1 换算为每通道容差：`round((1 - sim) * 255)`；非有限值返回 null。 */
    fun toleranceFromSim(sim: Double): Int? {
        if (!sim.isFinite()) return null
        // 写成 255 - sim*255 而不是 (1 - sim)*255：后者 0.9 会因 1-0.9=0.0999… 被舍成 25 而不是 26。
        return (255.0 - sim.coerceIn(0.0, 1.0) * 255.0).roundToInt()
    }

    /** 目标色 ± 容差后的每通道上下界（R, G, B），裁剪到 0..255。 */
    fun bounds(color: Int, tolerance: Int): Pair<IntArray, IntArray> {
        val tol = tolerance.coerceIn(0, 255)
        val channels = intArrayOf((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF)
        val lower = IntArray(3) { (channels[it] - tol).coerceAtLeast(0) }
        val upper = IntArray(3) { (channels[it] + tol).coerceAtMost(255) }
        return lower to upper
    }
}

/**
 * 扩展选项解析结果。[Invalid.message] 直接用于警告日志，只含字段名与期望格式，
 * 不回显调用方传入的值（脚本参数可能是任意对象，日志会落盘）。
 */
sealed class TemplateOptionsParse {
    data class Valid(val options: TemplateMatchOptions) : TemplateOptionsParse()
    data class Invalid(val field: String, val message: String) : TemplateOptionsParse()
}

/**
 * 找图扩展选项解析。`images.findImage` / `findAllImages` 的 options 与 `images.matchBatch` 的每一项
 * 共用这一份规则，保证两条路径对同一组字段的解读完全一致。
 */
object TemplateMatchOptionsParser {

    const val VALID_PREPROCESS = "raw / gray / binary / color"

    fun parse(obj: JSONObject): TemplateOptionsParse {
        val preprocessName = if (obj.isNull("preprocess")) "" else obj.optString("preprocess", "")
        val preprocess = TemplatePreprocess.parse(preprocessName)
            ?: return TemplateOptionsParse.Invalid(
                "preprocess",
                "找图选项无效：preprocess 不是可识别的名称（可选 $VALID_PREPROCESS）",
            )
        var color = 0
        var tolerance = TemplateColorFilter.DEFAULT_TOLERANCE
        if (preprocess == TemplatePreprocess.COLOR) {
            color = TemplateColorFilter.parseColor(obj.opt("color"))
                ?: return TemplateOptionsParse.Invalid(
                    "color",
                    "找图选项无效：preprocess=color 需要有效的 color（\"#RRGGBB\" / \"0xRRGGBB\" / 整数）",
                )
            tolerance = when {
                // colorTolerance 与 colorSim 同时给出时以显式容差为准。
                obj.has("colorTolerance") && !obj.isNull("colorTolerance") -> {
                    val raw = obj.optDouble("colorTolerance", Double.NaN)
                    if (!raw.isFinite()) {
                        return TemplateOptionsParse.Invalid(
                            "colorTolerance",
                            "找图选项无效：colorTolerance 应为 0..255 的数字",
                        )
                    }
                    raw.roundToInt().coerceIn(0, 255)
                }
                obj.has("colorSim") && !obj.isNull("colorSim") ->
                    TemplateColorFilter.toleranceFromSim(obj.optDouble("colorSim", Double.NaN))
                        ?: return TemplateOptionsParse.Invalid(
                            "colorSim",
                            "找图选项无效：colorSim 应为 0..1 的数字",
                        )
                else -> TemplateColorFilter.DEFAULT_TOLERANCE
            }
        }
        val margin = obj.optDouble("coarseMargin", TemplateMatchOptions.DEFAULT_COARSE_MARGIN)
        return TemplateOptionsParse.Valid(
            TemplateMatchOptions(
                preprocess = preprocess,
                binaryThreshold = obj.optInt("binaryThreshold", TemplateMatchOptions.DEFAULT_BINARY_THRESHOLD)
                    .coerceIn(0, 255),
                baseWidth = obj.optInt("baseWidth", 0).coerceAtLeast(0),
                coarse = obj.optBoolean("coarse", false),
                coarseMargin = if (margin.isFinite()) margin else TemplateMatchOptions.DEFAULT_COARSE_MARGIN,
                color = color,
                colorTolerance = tolerance,
            ),
        )
    }
}
