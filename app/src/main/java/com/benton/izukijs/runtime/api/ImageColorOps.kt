package com.benton.izukijs.runtime.api

import android.graphics.Bitmap
import android.graphics.Rect
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.perf.PerfMetrics
import com.benton.izukijs.developer.DeveloperTuning
import com.benton.izukijs.vision.BatchRegion
import com.benton.izukijs.vision.MatchBatchPlan
import com.benton.izukijs.vision.MatchWindow
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

/** `images` 找色相关实现（像素扫描、连通域聚类）。 */
internal class ImageColorOps(
    private val screenshotProvider: () -> Bitmap?,
    private val logBus: LogBus,
    private val screenFrames: ScreenFrames,
) {
    private val buffer = ColorPixelBuffer()

    fun findColorRaw(color: String, threshold: Double): String? =
        findColorRegionRaw(color, threshold, "")

    fun findColorRegionRaw(
        color: String,
        threshold: Double,
        regionJson: String,
    ): String? {
        val target = parseImageColor(color) ?: run {
            logBus.warn("找色失败：颜色格式无效 \"$color\"")
            return null
        }
        return firstMatch(regionJson, target, threshold.toInt(), color)
    }

    fun findAllColorsRaw(
        color: String,
        threshold: Double,
        regionJson: String,
        limit: Int,
    ): String {
        val target = parseImageColor(color) ?: run {
            logBus.warn("找色失败：颜色格式无效 \"$color\"")
            return "[]"
        }
        val matches = findColorMatches(regionJson, target, threshold.toInt(), limit) ?: return "[]"
        logBus.debugThrottled(
            "image.findColor",
            "找色 $color (±${threshold.toInt()}) → ${matches.size} 个结果",
        )
        val array = JSONArray()
        matches.forEach { match ->
            array.put(JSONObject().apply {
                put("x", match.x)
                put("y", match.y)
            })
        }
        return array.toString()
    }

    /**
     * 在当前屏幕上按颜色做连通域聚类。
     * options: `{minPixels, maxRegions, region:{x,y,width,height}}`。
     */
    fun findColorRegionsRaw(
        color: String,
        threshold: Double,
        optionsJson: String,
    ): String {
        val bitmap = screenshotProvider() ?: run {
            logBus.warn("找色区域失败：无法获取屏幕截图")
            return "[]"
        }
        return try {
            findColorRegions(bitmap, color, threshold.toInt(), optionsJson)
        } finally {
            bitmap.recycle()
        }
    }

    /** 在指定截图上按颜色做连通域聚类，复用同一张截图做多种判断。 */
    fun findColorRegionsInRaw(
        screenPath: String,
        color: String,
        threshold: Double,
        optionsJson: String,
    ): String {
        val bitmap = ImageDecode.decode(screenPath, logBus, "找色区域") ?: return "[]"
        return try {
            findColorRegions(bitmap, color, threshold.toInt(), optionsJson)
        } finally {
            bitmap.recycle()
        }
    }

    /** 在指定截图上找色，返回首个命中点 "x,y"；与 `findImageInRaw` 对齐。 */
    fun findColorInRaw(
        screenPath: String,
        color: String,
        threshold: Double,
        regionJson: String = "",
    ): String? {
        val target = parseImageColor(color) ?: run {
            logBus.warn("找色失败：颜色格式无效 \"$color\"")
            return null
        }
        return firstMatch(regionJson, target, threshold.toInt(), color, screenPath)
    }

    private fun loadPixels(json: String, path: String? = null): MatchWindow? {
        val region = try {
            if (json.isBlank()) null else MatchBatchPlan.parseRegion(JSONObject(json))
        } catch (e: Exception) {
            logBus.warn("找色区域解析失败: ${e.message}")
            return null
        }
        if (path == null && screenFrames !== ScreenFrames.NONE && buffer.prepareDirectRead(region)) {
            val frame = screenFrames.readForRecognition { readPixels(it, region) }
            if (frame != null) {
                // 已取得帧但区域越界时不能再截一次图，否则可能读到下一帧的不同几何。
                if (frame.value == null) {
                    logBus.warn("找色区域无效: $json")
                } else {
                    PerfMetrics.count("image.findColor.direct")
                }
                return frame.value
            }
        }
        val bitmap = if (path != null) {
            ImageDecode.decode(path, logBus, "找色") ?: return null
        } else {
            screenshotProvider() ?: run {
                logBus.warn("找色失败：无法获取屏幕截图")
                return null
            }
        }
        return try {
            readPixels(bitmap, region).also { if (it == null) logBus.warn("找色区域无效: $json") }
        } finally {
            bitmap.recycle()
        }
    }

    private fun readPixels(bitmap: Bitmap, region: BatchRegion?): MatchWindow? =
        buffer.read(region, bitmap.width, bitmap.height) { win, pixels ->
            bitmap.getPixels(pixels, 0, win.width, win.x, win.y, win.width, win.height)
        }

    private fun firstMatch(json: String, target: Int, tolerance: Int, color: String, path: String? = null): String? {
        val matches = findColorMatches(json, target, tolerance, 1, path) ?: return null
        val match = matches.firstOrNull()
        val label = if (path == null) color else "$color @ $path"
        if (match == null) {
            PerfMetrics.count("image.findColor.miss")
            logBus.debugThrottled("image.findColor", "找色 $label (±$tolerance) → 未找到 ✗")
            return null
        }
        PerfMetrics.count("image.findColor.hit")
        logBus.debugThrottled("image.findColor", "找色 $label (±$tolerance) → (${match.x},${match.y}) ✓")
        return "${match.x},${match.y}"
    }

    private fun findColorMatches(
        json: String,
        target: Int,
        tolerance: Int,
        limit: Int,
        path: String? = null,
    ): List<ColorMatch>? = PerfMetrics.measure("image.findColor") {
        val region = loadPixels(json, path) ?: return@measure null
        val max = limit.coerceIn(1, DeveloperTuning.current.maxImageMatches)
        PerfMetrics.measure("image.findColorScan") { buffer.find(region, target, tolerance, max) }
    }

    private data class ColorRegionOptions(
        val minPixels: Int,
        val maxRegions: Int,
        val region: Rect,
    )

    private fun findColorRegions(
        bitmap: Bitmap,
        color: String,
        tolerance: Int,
        optionsJson: String,
    ): String {
        val target = parseImageColor(color) ?: run {
            logBus.warn("找色区域失败：颜色格式无效 \"$color\"")
            return "[]"
        }
        val options = parseColorRegionOptions(optionsJson, bitmap.width, bitmap.height) ?: return "[]"
        val regions = PerfMetrics.measure("image.findColorRegions") {
            detectColorRegions(bitmap, target, tolerance, options)
        }
        logBus.debugThrottled(
            "image.findColorRegions",
            "找色区域 $color (±${tolerance.coerceIn(0, 255)}) → ${regions.size} 个区域",
        )
        val array = JSONArray()
        regions.forEach { region ->
            array.put(
                JSONObject().apply {
                    put("x", region.x)
                    put("y", region.y)
                    put("w", region.w)
                    put("h", region.h)
                    put("pixels", region.pixels)
                    put("cx", region.cx)
                    put("cy", region.cy)
                },
            )
        }
        return array.toString()
    }

    private fun parseColorRegionOptions(
        json: String,
        width: Int,
        height: Int,
    ): ColorRegionOptions? {
        val obj = if (json.isBlank()) {
            JSONObject()
        } else {
            try {
                JSONObject(json)
            } catch (t: Throwable) {
                logBus.warn("找色区域 options 解析失败: ${t.message}")
                return null
            }
        }
        val regionJson = obj.optJSONObject("region")?.toString() ?: ""
        val region = parseImageRegion(regionJson, width, height, "找色区域", logBus) ?: return null
        return ColorRegionOptions(
            minPixels = obj.optInt("minPixels", 1).coerceAtLeast(1),
            maxRegions = obj.optInt(
                "maxRegions",
                DeveloperTuning.current.defaultMaxRegions,
            ).coerceIn(1, DeveloperTuning.current.maxImageMatches),
            region = region,
        )
    }

    private fun detectColorRegions(
        bitmap: Bitmap,
        target: Int,
        tolerance: Int,
        options: ColorRegionOptions,
    ): List<ColorRegion> {
        if (!ImageOpenCv.ensure(logBus)) return emptyList()
        val region = options.region
        val cropped = if (
            region.left == 0 &&
            region.top == 0 &&
            region.width() == bitmap.width &&
            region.height() == bitmap.height
        ) {
            bitmap
        } else {
            Bitmap.createBitmap(bitmap, region.left, region.top, region.width(), region.height())
        }
        var rgba: Mat? = null
        var mask: Mat? = null
        var labels: Mat? = null
        var stats: Mat? = null
        var centroids: Mat? = null
        return try {
            rgba = Mat()
            Utils.bitmapToMat(cropped, rgba)
            val tr = (target shr 16) and 0xFF
            val tg = (target shr 8) and 0xFF
            val tb = target and 0xFF
            val tol = tolerance.coerceIn(0, 255)
            val lower = Scalar(
                (tr - tol).coerceIn(0, 255).toDouble(),
                (tg - tol).coerceIn(0, 255).toDouble(),
                (tb - tol).coerceIn(0, 255).toDouble(),
                0.0,
            )
            val upper = Scalar(
                (tr + tol).coerceIn(0, 255).toDouble(),
                (tg + tol).coerceIn(0, 255).toDouble(),
                (tb + tol).coerceIn(0, 255).toDouble(),
                255.0,
            )
            mask = Mat()
            Core.inRange(rgba, lower, upper, mask)
            labels = Mat()
            stats = Mat()
            centroids = Mat()
            val count = Imgproc.connectedComponentsWithStats(
                mask,
                labels,
                stats,
                centroids,
                8,
                CvType.CV_32S,
            )
            val accumulator = ColorRegionAccumulator(options.minPixels, options.maxRegions)
            val statRow = IntArray(5)
            val centroidRow = DoubleArray(2)
            for (index in 1 until count) {
                stats.get(index, 0, statRow)
                val area = statRow[Imgproc.CC_STAT_AREA]
                if (area < options.minPixels) continue
                centroids.get(index, 0, centroidRow)
                accumulator.offer(
                    ColorRegion(
                        x = statRow[Imgproc.CC_STAT_LEFT] + region.left,
                        y = statRow[Imgproc.CC_STAT_TOP] + region.top,
                        w = statRow[Imgproc.CC_STAT_WIDTH],
                        h = statRow[Imgproc.CC_STAT_HEIGHT],
                        pixels = area,
                        cx = (centroidRow[0] + region.left).roundToInt(),
                        cy = (centroidRow[1] + region.top).roundToInt(),
                    ),
                )
            }
            accumulator.toList()
        } catch (t: Throwable) {
            logBus.error("找色区域失败: ${t.message}")
            emptyList()
        } finally {
            rgba?.release()
            mask?.release()
            labels?.release()
            stats?.release()
            centroids?.release()
            if (cropped !== bitmap) cropped.recycle()
        }
    }
}
