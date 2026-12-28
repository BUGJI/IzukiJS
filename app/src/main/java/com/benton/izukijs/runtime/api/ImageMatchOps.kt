package com.benton.izukijs.runtime.api

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.perf.PerfMetrics
import com.benton.izukijs.developer.DeveloperTuning
import com.benton.izukijs.service.FrameTime
import com.benton.izukijs.service.CapturedFrame
import com.benton.izukijs.service.FrameSeqTracker
import com.benton.izukijs.vision.BatchItem
import com.benton.izukijs.vision.BatchParse
import com.benton.izukijs.vision.FrameCacheBudget
import com.benton.izukijs.vision.MatchBatchPlan
import com.benton.izukijs.vision.MatchWindow
import com.benton.izukijs.vision.ResizeInterpolation
import com.benton.izukijs.vision.TemplateColorFilter
import com.benton.izukijs.vision.TemplateImageCache
import com.benton.izukijs.vision.TemplateMatchOptions
import com.benton.izukijs.vision.TemplateMatchOptionsParser
import com.benton.izukijs.vision.TemplateOptionsParse
import com.benton.izukijs.vision.TemplateMatchPlan
import com.benton.izukijs.vision.TemplatePreprocess
import java.io.Closeable
import java.io.File
import java.util.PriorityQueue
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** `images` 找图相关实现（模板匹配、多结果 NMS、进程级模板缓存）。 */
internal class ImageMatchOps(
    private val screenshotProvider: () -> Bitmap?,
    private val logBus: LogBus,
    /** 脚本是否已请求停止；批量找图在项与项之间检查，避免一次桥调用跑完全部模板才响应停止。 */
    private val isExitRequested: () -> Boolean = { false },
) {

    data class Match(val x: Int, val y: Int, val confidence: Double)

    private data class Candidate(val x: Int, val y: Int, val confidence: Double)

    fun findImageRaw(templatePath: String, threshold: Double): String? =
        findImageRegionRaw(templatePath, threshold, "")

    fun findImageRegionRaw(
        templatePath: String,
        threshold: Double,
        regionJson: String,
    ): String? = findImageRegion(templatePath, threshold, regionJson, TemplateMatchOptions.DEFAULT)

    /** 带扩展选项的找图（预处理 / 分辨率缩放 / 粗搜）；选项为空时与 [findImageRegionRaw] 等价。 */
    fun findImageExRaw(
        templatePath: String,
        threshold: Double,
        regionJson: String,
        optionsJson: String,
    ): String? {
        val options = parseTemplateOptions(optionsJson) ?: return null
        return findImageRegion(templatePath, threshold, regionJson, options)
    }

    private fun findImageRegion(
        templatePath: String,
        threshold: Double,
        regionJson: String,
        options: TemplateMatchOptions,
    ): String? {
        val screen = screenshotProvider() ?: run {
            logBus.warn("找图失败：无法获取屏幕截图")
            return null
        }
        return try {
            val region = parseImageRegion(regionJson, screen.width, screen.height, "找图", logBus)
                ?: return null
            val match = PerfMetrics.measure("image.findImage") {
                matchTemplate(screen, templatePath, threshold, region, 1, options).firstOrNull()
            }
            if (match == null) {
                PerfMetrics.count("image.findImage.miss")
                logBus.debugThrottled("image.findImage", "找图 ${File(templatePath).name} → 未命中 ✗")
                null
            } else {
                PerfMetrics.count("image.findImage.hit")
                logBus.debugThrottled(
                    "image.findImage",
                    "找图 ${File(templatePath).name} → (${match.x}, ${match.y}) " +
                        "置信度 ${match.confidence.confidenceText()} ✓",
                )
                "${match.x},${match.y},${match.confidence}"
            }
        } finally {
            screen.recycle()
        }
    }

    fun findAllImagesRaw(
        templatePath: String,
        threshold: Double,
        regionJson: String,
        limit: Int,
    ): String = findAllImages(templatePath, threshold, regionJson, limit, TemplateMatchOptions.DEFAULT)

    /** 带扩展选项的多结果找图；`coarse` 只对单结果生效，多结果时忽略。 */
    fun findAllImagesExRaw(
        templatePath: String,
        threshold: Double,
        regionJson: String,
        limit: Int,
        optionsJson: String,
    ): String {
        val options = parseTemplateOptions(optionsJson) ?: return "[]"
        return findAllImages(templatePath, threshold, regionJson, limit, options)
    }

    private fun findAllImages(
        templatePath: String,
        threshold: Double,
        regionJson: String,
        limit: Int,
        options: TemplateMatchOptions,
    ): String {
        val screen = screenshotProvider() ?: run {
            logBus.warn("找图失败：无法获取屏幕截图")
            return "[]"
        }
        return try {
            val region = parseImageRegion(regionJson, screen.width, screen.height, "找图", logBus)
                ?: return "[]"
            val matches = PerfMetrics.measure("image.findImage") {
                matchTemplate(screen, templatePath, threshold, region, limit, options)
            }
            logBus.debugThrottled(
                "image.findImage",
                "找图 ${File(templatePath).name} → ${matches.size} 个结果",
            )
            val array = JSONArray()
            matches.forEach { match ->
                array.put(
                    JSONObject().apply {
                        put("x", match.x)
                        put("y", match.y)
                        put("confidence", match.confidence)
                    },
                )
            }
            array.toString()
        } finally {
            screen.recycle()
        }
    }

    fun findImageInRaw(
        screenPath: String,
        templatePath: String,
        threshold: Double,
        regionJson: String = "",
    ): String? {
        val screen = ImageDecode.decode(screenPath, logBus, "找图") ?: return null
        return try {
            val region = parseImageRegion(regionJson, screen.width, screen.height, "找图", logBus)
                ?: return null
            val match = matchTemplate(
                screen,
                templatePath,
                threshold,
                region,
                1,
                fileSource = true,
            ).firstOrNull()
            if (match == null) {
                PerfMetrics.count("image.findImage.miss")
                return null
            }
            PerfMetrics.count("image.findImage.hit")
            "${match.x},${match.y},${match.confidence}"
        } finally {
            screen.recycle()
        }
    }

    // ---- 批量找图：一次截图匹配多张模板 ----

    /**
     * `images.matchBatch(items, options)`：只截一次图、只转换一次 Mat，逐项匹配。
     *
     * 倒计时数字识别之类的场景原本要为每张数字模板各截一次图，既慢又可能读到不同帧；
     * 这里同一区域 + 同一预处理只预处理一次（见 [MatchFrame]）。单项失败只影响该项，
     * 整体失败（参数 / 截图 / OpenCV）返回 `{ok:false, reason}`，从不抛异常给脚本。
     * [capture] 由 [ImageApi] 提供，走与其它截图路径相同的 OverlayCoordinator 隐藏逻辑。
     */
    fun matchBatchRaw(itemsJson: String, optionsJson: String, capture: () -> CapturedFrame?): String {
        val started = System.nanoTime()
        val sourcePath = try {
            if (optionsJson.isBlank()) {
                ""
            } else {
                JSONObject(optionsJson).let { if (it.isNull("path")) "" else it.optString("path", "").trim() }
            }
        } catch (t: Throwable) {
            logBus.warn("批量找图选项解析失败: ${t.message}")
            return batchFailure(MatchBatchPlan.REASON_OPTIONS_INVALID)
        }
        val items = when (val parsed = MatchBatchPlan.parseItems(itemsJson, DeveloperTuning.current.maxImageMatches)) {
            is BatchParse.Valid -> parsed.items
            is BatchParse.Invalid -> {
                logBus.warn(parsed.message)
                return batchFailure(parsed.reason)
            }
        }
        if (!ImageOpenCv.ensure(logBus)) return batchFailure(MatchBatchPlan.REASON_OPENCV_UNAVAILABLE)
        val frame = if (sourcePath.isNotBlank()) {
            ImageDecode.decode(sourcePath, logBus, "批量找图")?.let { CapturedFrame(it, FrameSeqTracker.UNAVAILABLE) }
                ?: return batchFailure(MatchBatchPlan.REASON_IMAGE_UNREADABLE)
        } else {
            val captured = try {
                capture()
            } catch (t: Throwable) {
                logBus.warn("批量找图截图失败: ${t.message}")
                null
            }
            captured ?: run {
                logBus.warn("批量找图失败：无法获取屏幕截图")
                return batchFailure(MatchBatchPlan.REASON_CAPTURE_FAILED)
            }
        }
        val screen = frame.bitmap
        // 本批模板数超过模板缓存容量时临时抬高下限，否则 10 张数字模板每轮都互相挤出缓存、重新读盘。
        TemplateImageCache.reserve(MatchBatchPlan.templateCacheEntries(items))
        return try {
            val results = JSONArray()
            var hits = 0
            var stopped = false
            PerfMetrics.measure("image.matchBatch") {
                MatchFrame.of(
                    screen,
                    MatchBatchPlan.FRAME_CACHE_BUDGET_BYTES,
                    fileSource = sourcePath.isNotBlank(),
                ).use { matchFrame ->
                    for (item in items) {
                        if (isExitRequested()) {
                            stopped = true
                            break
                        }
                        val outcome = matchBatchItem(matchFrame, item)
                        if (outcome.matches.isNotEmpty()) hits++
                        results.put(batchItemJson(item, outcome))
                        // 只在项与项之间淘汰：此时没有任何区域 Mat 正在被使用。
                        matchFrame.trimToBudget()
                    }
                }
            }
            if (stopped) {
                logBus.debug("批量找图：脚本已请求停止，提前结束（完成 ${results.length()}/${items.size} 项）")
                return batchFailure(MatchBatchPlan.REASON_STOPPED)
            }
            PerfMetrics.count("image.matchBatch.items", items.size.toLong())
            PerfMetrics.count("image.matchBatch.hit", hits.toLong())
            PerfMetrics.count("image.matchBatch.miss", (items.size - hits).toLong())
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            logBus.debugThrottled(
                "image.matchBatch",
                "批量找图 ${items.size} 项 → 命中 $hits 项，耗时 ${elapsedMs}ms",
            )
            JSONObject().apply {
                put("ok", true)
                put("seq", frame.seq)
                FrameTime.put(this, frame.timestampNs, frame.cacheAgeMs)
                put("elapsedMs", elapsedMs)
                put("width", screen.width)
                put("height", screen.height)
                put("results", results)
            }.toString()
        } catch (t: Throwable) {
            logBus.error("批量找图失败: ${t.message}")
            batchFailure(MatchBatchPlan.REASON_MATCH_FAILED)
        } finally {
            screen.recycle()
        }
    }

    private fun matchBatchItem(frame: MatchFrame, item: BatchItem): Outcome {
        item.failure?.let { reason ->
            // 只记下标、字段名与固定原因码：id / 字段值来自脚本，可能是任意对象，不进日志。
            logBus.warn("批量找图第 ${item.index + 1} 项：$reason${item.field?.let { "（字段 $it）" } ?: ""}")
            return Outcome.failed(reason)
        }
        val window = MatchBatchPlan.clampRegion(item.region, frame.width, frame.height) ?: run {
            logBus.warn("批量找图第 ${item.index + 1} 项：${MatchBatchPlan.REASON_REGION_INVALID}（与截图无交集或宽高非正）")
            return Outcome.failed(MatchBatchPlan.REASON_REGION_INVALID)
        }
        val rect = Rect(window.x, window.y, window.x + window.width, window.y + window.height)
        return PerfMetrics.measure("image.matchTemplate") {
            matchOn(frame, item.path, item.threshold, rect, item.limit, item.options)
        }
    }

    private fun batchItemJson(item: BatchItem, outcome: Outcome): JSONObject = JSONObject().apply {
        put("id", item.id)
        val failure = outcome.failure
        if (failure != null) {
            put("ok", false)
            put("reason", failure)
            return@apply
        }
        put("ok", true)
        put("matches", JSONArray().also { array -> outcome.matches.forEach { array.put(it.toJson()) } })
        put("best", outcome.best?.toJson() ?: JSONObject.NULL)
    }

    private fun Match.toJson(): JSONObject = JSONObject().apply {
        put("x", x)
        put("y", y)
        put("confidence", confidence)
    }

    private fun batchFailure(reason: String): String =
        JSONObject().put("ok", false).put("reason", reason).toString()

    /**
     * 单次找图入口：把位图包装成 [MatchFrame]（首次真正需要像素时才转换成 Mat）后交给 [matchOn]。
     * 模板缺失 / 大于区域时不会做整图转换。
     */
    private fun matchTemplate(
        screen: Bitmap,
        templatePath: String,
        threshold: Double,
        region: Rect,
        limit: Int,
        options: TemplateMatchOptions = TemplateMatchOptions.DEFAULT,
        fileSource: Boolean = false,
    ): List<Match> = PerfMetrics.measure("image.matchTemplate") {
        if (!ImageOpenCv.ensure(logBus)) return emptyList()
        MatchFrame.of(screen, fileSource = fileSource).use { frame ->
            matchOn(frame, templatePath, threshold, region, limit, options).matches
        }
    }

    /**
     * 在已截好的一帧上匹配一张模板；`findImage*` 与 `images.matchBatch` 共用。
     *
     * 默认选项走 RGBA 原图匹配；扩展选项时模板的缩放与预处理结果按「路径 + 比例 + 预处理」进入
     * 进程级缓存，屏幕区域的预处理结果缓存在 [frame] 内（同一帧多模板只做一次）。
     * 分数统一使用 TM_CCOEFF_NORMED。返回的 [Outcome.best] 即便低于阈值也会给出。
     */
    internal fun matchOn(
        frame: MatchFrame,
        templatePath: String,
        threshold: Double,
        region: Rect,
        limit: Int,
        options: TemplateMatchOptions,
    ): Outcome {
        val scale = if (options.isDefault) {
            1.0
        } else {
            TemplateMatchPlan.templateScale(frame.width, frame.height, options.baseWidth)
        }
        val variant = if (options.isDefault) "" else TemplateMatchPlan.variantKey(scale, options)
        precheckTemplate(templatePath, variant, scale, region)?.let { return Outcome.failed(it) }
        val lease = if (variant.isEmpty()) {
            TemplateImageCache.acquire(listOf(templatePath), logBus, "找图")
        } else {
            TemplateImageCache.acquireVariant(templatePath, variant, logBus, "找图") { base ->
                deriveTemplate(base, scale, options)
            }
        }
        val template = lease.mats.firstOrNull()
        if (template == null) {
            TemplateImageCache.release(lease)
            return Outcome.failed(MatchBatchPlan.REASON_TEMPLATE_MISSING)
        }
        try {
            if (template.cols() > region.width() || template.rows() > region.height()) {
                logBus.debug("找图 ${File(templatePath).name} → 跳过：模板大于查找区域 ✗")
                return Outcome.failed(MatchBatchPlan.REASON_TEMPLATE_LARGER_THAN_REGION)
            }
            if (isConstant(lease, template, templatePath, options)) {
                return Outcome.failed(MatchBatchPlan.REASON_TEMPLATE_CONSTANT)
            }
            val useCoarse = options.coarse &&
                limit <= 1 &&
                TemplateMatchPlan.coarseUsable(template.cols(), template.rows(), region.width(), region.height())
            return if (useCoarse) {
                coarseMatch(frame, templatePath, variant, scale, template, region, threshold, options)
            } else {
                preparedMatch(frame.prepared(region, options), template, region, threshold, limit)
            }
        } catch (t: Throwable) {
            logBus.error("图像匹配失败: ${t.message}")
            return Outcome.failed(MatchBatchPlan.REASON_MATCH_FAILED)
        } finally {
            TemplateImageCache.release(lease)
        }
    }

    private fun collectMatches(
        result: Mat,
        region: Rect,
        templateWidth: Int,
        templateHeight: Int,
        threshold: Double,
        limit: Int,
    ): List<Match> = runCatching {
        collectMatchesSinglePass(
            result,
            region,
            templateWidth,
            templateHeight,
            threshold,
            limit,
        )
    }.getOrElse {
        logBus.warn("找图多结果扫描失败，回退到逐次匹配: ${it.message}")
        collectMatchesLegacy(
            result,
            region,
            templateWidth,
            templateHeight,
            threshold,
            limit,
        )
    }

    /**
     * 单次扫描匹配矩阵，收集局部极大值后做 NMS。
     *
     * 逐行读取 CV_32F 匹配矩阵，避免为每个结果重复调用 [Core.minMaxLoc] 全图扫描。
     */
    private fun collectMatchesSinglePass(
        result: Mat,
        region: Rect,
        templateWidth: Int,
        templateHeight: Int,
        threshold: Double,
        limit: Int,
    ): List<Match> {
        val resultWidth = result.cols()
        val resultHeight = result.rows()
        if (resultWidth <= 0 || resultHeight <= 0) return emptyList()
        // 按行读取匹配矩阵（CV_32F），只扫描一遍；每行只拷贝一次到小型缓冲。
        val rows = Array(3) { FloatArray(resultWidth) }
        result.get(0, 0, rows[0])
        if (resultHeight > 1) result.get(1, 0, rows[1])
        val maxCandidates = (limit * 4).coerceAtLeast(16)
        val candidates = PriorityQueue<Candidate>(maxCandidates + 1, compareBy { it.confidence })
        for (y in 0 until resultHeight) {
            val current = rows[y % 3]
            val previous = if (y > 0) rows[(y - 1) % 3] else null
            val next = if (y + 1 < resultHeight) rows[(y + 1) % 3] else null
            for (x in 0 until resultWidth) {
                val value = current[x]
                if (!value.isFinite() || value < threshold) continue
                // 只保留局部极大值：左 / 上相等或右 / 下更大时跳过，避免平坦区域产生大量候选。
                if (x > 0 && current[x - 1] >= value) continue
                if (previous != null && previous[x] >= value) continue
                if (x + 1 < resultWidth && current[x + 1] > value) continue
                if (next != null && next[x] > value) continue
                candidates.add(Candidate(x, y, value.toDouble()))
                if (candidates.size > maxCandidates) candidates.poll()
            }
            if (y + 2 < resultHeight) result.get(y + 2, 0, rows[(y + 2) % 3])
        }
        if (candidates.isEmpty()) return emptyList()
        val matches = ArrayList<Match>(limit)
        for (candidate in candidates.sortedByDescending { it.confidence }) {
            if (matches.size >= limit) break
            val centerX = region.left + candidate.x + templateWidth / 2
            val centerY = region.top + candidate.y + templateHeight / 2
            val overlaps = matches.any { existing ->
                abs(existing.x - centerX) < templateWidth &&
                    abs(existing.y - centerY) < templateHeight
            }
            if (!overlaps) {
                matches.add(Match(centerX, centerY, candidate.confidence))
            }
        }
        return matches
    }

    /** 单次扫描失败时的兜底：沿用逐个 minMaxLoc + 区域抑制。 */
    private fun collectMatchesLegacy(
        result: Mat,
        region: Rect,
        templateWidth: Int,
        templateHeight: Int,
        threshold: Double,
        limit: Int,
    ): List<Match> {
        val resultWidth = result.cols()
        val resultHeight = result.rows()
        val matches = ArrayList<Match>(limit)
        while (matches.size < limit) {
            val mm = Core.minMaxLoc(result)
            if (mm.maxVal < threshold) break
            matches.add(
                Match(
                    x = region.left + mm.maxLoc.x.toInt() + templateWidth / 2,
                    y = region.top + mm.maxLoc.y.toInt() + templateHeight / 2,
                    confidence = mm.maxVal,
                ),
            )
            val left = (mm.maxLoc.x - templateWidth / 2).toInt().coerceIn(0, resultWidth - 1)
            val top = (mm.maxLoc.y - templateHeight / 2).toInt().coerceIn(0, resultHeight - 1)
            val right = (mm.maxLoc.x + templateWidth / 2).toInt().coerceIn(0, resultWidth - 1)
            val bottom = (mm.maxLoc.y + templateHeight / 2).toInt().coerceIn(0, resultHeight - 1)
            Imgproc.rectangle(
                result,
                Point(left.toDouble(), top.toDouble()),
                Point(right.toDouble(), bottom.toDouble()),
                Scalar(0.0),
                -1,
            )
        }
        return matches
    }

    // ---- 扩展选项：预处理 / 分辨率缩放 / 粗搜 ----

    private fun parseTemplateOptions(json: String): TemplateMatchOptions? {
        if (json.isBlank()) return TemplateMatchOptions.DEFAULT
        return try {
            when (val parsed = TemplateMatchOptionsParser.parse(JSONObject(json))) {
                is TemplateOptionsParse.Valid -> parsed.options
                is TemplateOptionsParse.Invalid -> {
                    logBus.warn(parsed.message)
                    null
                }
            }
        } catch (t: Throwable) {
            logBus.warn("找图选项解析失败: ${t.message}")
            null
        }
    }

    /**
     * 在已预处理的 [prepared]（坐标原点为 [offset] 左上角）上用同样预处理过的 [template] 做一次完整匹配。
     * 最佳位置始终作为 [Outcome.best] 返回；非有限分数（纯色模板 / 区域）视为没有最佳位置。
     */
    private fun preparedMatch(
        prepared: Mat,
        template: Mat,
        offset: Rect,
        threshold: Double,
        limit: Int,
    ): Outcome {
        val result = Mat()
        try {
            Imgproc.matchTemplate(prepared, template, result, Imgproc.TM_CCOEFF_NORMED)
            // 先用一次 native minMaxLoc 拿到最佳位置；单结果时直接返回。
            val first = Core.minMaxLoc(result)
            if (!first.maxVal.isFinite()) return Outcome.EMPTY
            val best = Match(
                x = offset.left + first.maxLoc.x.toInt() + template.cols() / 2,
                y = offset.top + first.maxLoc.y.toInt() + template.rows() / 2,
                confidence = first.maxVal,
            )
            if (first.maxVal < threshold) return Outcome(emptyList(), best)
            val max = limit.coerceIn(1, DeveloperTuning.current.maxImageMatches)
            if (max == 1) return Outcome(listOf(best), best)
            // 多结果时只扫描一遍匹配矩阵，再做 NMS；避免每个结果都重扫整张图。
            return Outcome(collectMatches(result, offset, template.cols(), template.rows(), threshold, max), best)
        } finally {
            result.release()
        }
    }

    /**
     * 粗搜 + 复核：先在 [TemplateMatchPlan.COARSE_SCALE] 缩小图上找最佳位置，粗搜分数低于
     * 「阈值 - coarseMargin」直接判未命中（此时没有 best）；否则只在候选附近的小窗口内按原尺寸复核，
     * 最终分数与阈值比较的始终是全尺寸结果。缩小后的预处理区域缓存在 [frame] 内。
     */
    private fun coarseMatch(
        frame: MatchFrame,
        templatePath: String,
        variant: String,
        scale: Double,
        template: Mat,
        region: Rect,
        threshold: Double,
        options: TemplateMatchOptions,
    ): Outcome {
        val coarseScale = TemplateMatchPlan.COARSE_SCALE
        val coarseLease = TemplateImageCache.acquireVariant(
            templatePath,
            "$variant|coarse=$coarseScale",
            logBus,
            "找图",
        ) { base -> deriveTemplate(base, scale * coarseScale, options) }
        val coarseTemplate = coarseLease.mats.firstOrNull()
        var result: Mat? = null
        var window: Mat? = null
        var windowPrepared: Mat? = null
        try {
            // 粗搜模板缩小后可能退化成纯色（细线条被平均掉），此时粗搜结果全是 1.0 / NaN，改走全尺寸匹配。
            if (coarseTemplate == null ||
                isConstant(coarseLease, coarseTemplate, templatePath, options, coarse = true)
            ) {
                return preparedMatch(frame.prepared(region, options), template, region, threshold, 1)
            }
            val smallPrepared = frame.coarsePrepared(region, options, coarseScale)
            if (coarseTemplate.cols() > smallPrepared.cols() || coarseTemplate.rows() > smallPrepared.rows()) {
                return preparedMatch(frame.prepared(region, options), template, region, threshold, 1)
            }
            result = Mat()
            Imgproc.matchTemplate(smallPrepared, coarseTemplate, result, Imgproc.TM_CCOEFF_NORMED)
            val best = Core.minMaxLoc(result)
            val gate = TemplateMatchPlan.coarseThreshold(threshold, options.coarseMargin)
            if (!best.maxVal.isFinite() || best.maxVal < gate) {
                PerfMetrics.count("image.findImage.coarseReject")
                return Outcome.EMPTY
            }
            val win: MatchWindow = TemplateMatchPlan.verifyWindow(
                coarseX = best.maxLoc.x.toInt(),
                coarseY = best.maxLoc.y.toInt(),
                coarseScale = coarseScale,
                templateWidth = template.cols(),
                templateHeight = template.rows(),
                regionWidth = region.width(),
                regionHeight = region.height(),
            ) ?: return Outcome.EMPTY
            // 预处理都是逐像素运算，对窗口单独预处理与「整块预处理后取窗口」结果相同，且只处理小窗口。
            window = frame.region(region).submat(org.opencv.core.Rect(win.x, win.y, win.width, win.height))
            windowPrepared = preprocessMat(window, options)
            val offset = Rect(
                region.left + win.x,
                region.top + win.y,
                region.left + win.x + win.width,
                region.top + win.y + win.height,
            )
            return preparedMatch(windowPrepared, template, offset, threshold, 1)
        } finally {
            if (windowPrepared !== window) windowPrepared?.release()
            window?.release()
            result?.release()
            TemplateImageCache.release(coarseLease)
        }
    }

    /** 由缓存中的 RGBA 原模板生成「缩放 + 预处理」后的新 Mat（不会返回 [base] 本身）。 */
    private fun deriveTemplate(base: Mat, scale: Double, options: TemplateMatchOptions): Mat {
        val resized = resizeMat(base, scale)
        val prepared = preprocessMat(resized, options)
        if (resized !== base && prepared !== resized) resized.release()
        return if (prepared === base) base.clone() else prepared
    }

    /**
     * 模板尚未进缓存时先只读图片头：读不出尺寸、或缩放后无论哪个方向都放不进区域时直接失败，
     * 不解码、不派生，避免这些注定跳过的模板（可能是整屏大图）占满进程级缓存。
     * 已缓存时跳过（解码后的精确检查仍在 [matchOn] 中）。
     */
    private fun precheckTemplate(path: String, variant: String, scale: Double, region: Rect): String? {
        if (TemplateImageCache.isCached(path, variant)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(path, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            // BitmapFactory 读不出头时交给 OpenCV 再试一次（格式支持并不完全一致），由缓存负责报缺失。
            return null
        }
        val fits = TemplateMatchPlan.templateMayFit(
            bounds.outWidth,
            bounds.outHeight,
            scale,
            region.width(),
            region.height(),
        )
        if (!fits) {
            logBus.debug("找图 ${File(path).name} → 跳过：模板大于查找区域（未解码）✗")
            return MatchBatchPlan.REASON_TEMPLATE_LARGER_THAN_REGION
        }
        return null
    }

    /**
     * 模板是否为纯色（所有通道零方差）。结果记在缓存条目上，每张模板 / 变体只算一次、只警告一次。
     * 适用于所有预处理：二值化同样可能得到全黑 / 全白模板，RAW 纯色模板也一样会在 TM_CCOEFF_NORMED 下处处「命中」。
     */
    private fun isConstant(
        lease: TemplateImageCache.Lease,
        template: Mat,
        templatePath: String,
        options: TemplateMatchOptions,
        coarse: Boolean = false,
    ): Boolean {
        val entry = lease.entries.firstOrNull()
        entry?.constant?.let { return it }
        val mean = MatOfDouble()
        val stdDev = MatOfDouble()
        val constant = try {
            Core.meanStdDev(template, mean, stdDev)
            TemplateMatchPlan.isConstantTemplate(stdDev.toArray())
        } finally {
            mean.release()
            stdDev.release()
        }
        entry?.constant = constant
        if (constant && !coarse) {
            val hint = when (options.preprocess) {
                TemplatePreprocess.COLOR -> "请检查 color / colorTolerance"
                TemplatePreprocess.BINARY -> "请检查 binaryThreshold"
                else -> "纯色模板无法用相关系数匹配，可改用 images.findColor"
            }
            logBus.warn(
                "找图 ${File(templatePath).name}：${options.preprocess.key} 预处理后模板为纯色，已拒绝匹配" +
                    "（否则任意位置都会命中）；$hint",
            )
        }
        return constant
    }

    /** 一次匹配的结果：[matches] 为达到阈值的命中，[best] 为全局最佳位置（可能低于阈值）。 */
    internal data class Outcome(
        val matches: List<Match>,
        val best: Match?,
        val failure: String? = null,
    ) {
        companion object {
            val EMPTY = Outcome(emptyList(), null)

            fun failed(reason: String) = Outcome(emptyList(), null, reason)
        }
    }

    /**
     * 一帧截图的 Mat 视图与区域预处理缓存。
     *
     * 整图转换延迟到第一次真正读像素时进行；区域 ROI、预处理结果、粗搜缩小图按键缓存，
     * 同一帧上的多张模板（`images.matchBatch`）共享。只在单线程内使用；[close] 统一释放。
     */
    internal class MatchFrame private constructor(
        val width: Int,
        val height: Int,
        budgetBytes: Long,
        private val convert: () -> Mat,
    ) : Closeable {
        private var screen: Mat? = null
        private val cache = LinkedHashMap<String, Mat>()
        private val budget = FrameCacheBudget(budgetBytes)

        val mat: Mat
            get() = screen ?: convert().also { screen = it }

        /** RGBA 原始区域；整屏时直接返回整图，否则是共享数据的 ROI。 */
        fun region(rect: Rect): Mat {
            val full = rect.left == 0 && rect.top == 0 && rect.width() == width && rect.height() == height
            if (full) return mat
            return cached("raw|${key(rect)}") {
                // 用 Mat ROI 代替先裁剪 Bitmap：省掉一次整图/区域位图分配与拷贝。
                mat.submat(org.opencv.core.Rect(rect.left, rect.top, rect.width(), rect.height()))
            }
        }

        /** 按 [options] 预处理后的区域；RAW 时就是 [region]。 */
        fun prepared(rect: Rect, options: TemplateMatchOptions): Mat {
            if (options.preprocess == TemplatePreprocess.RAW) return region(rect)
            return cached(MatchBatchPlan.regionKey(window(rect), options)) { preprocessMat(region(rect), options) }
        }

        /** 粗搜用的缩小 + 预处理区域。 */
        fun coarsePrepared(rect: Rect, options: TemplateMatchOptions, coarseScale: Double): Mat =
            cached("coarse=$coarseScale|${MatchBatchPlan.regionKey(window(rect), options)}") {
                val raw = region(rect)
                val small = resizeMat(raw, coarseScale)
                val prepared = preprocessMat(small, options)
                if (prepared !== small && small !== raw) small.release()
                prepared
            }

        private fun cached(key: String, create: () -> Mat): Mat {
            val mat = cache[key] ?: create().also { cache[key] = it }
            // ROI 与整图共享数据，不占额外内存；派生 Mat（预处理 / 缩小图）按实际字节记账。
            budget.touch(key, if (mat.isSubmatrix) 0L else mat.total() * mat.elemSize())
            return mat
        }

        /**
         * 把派生 Mat 的总字节数压回预算以内（最久未用的先释放）。只能在两次匹配之间调用：
         * 调用方此前拿到的区域 Mat 之后都不应再使用。被淘汰的条目下次需要时重新生成，结果不变。
         */
        fun trimToBudget() {
            for (key in budget.evictOverBudget()) {
                val mat = cache.remove(key) ?: continue
                if (mat === screen || cache.values.any { it === mat }) continue
                runCatching { mat.release() }
            }
        }

        private fun window(rect: Rect) = MatchWindow(rect.left, rect.top, rect.width(), rect.height())

        private fun key(rect: Rect) = "${rect.left},${rect.top},${rect.width()}x${rect.height()}"

        override fun close() {
            // ROI 与整图共享数据：先按插入的逆序释放派生 Mat，最后释放整图；同一 Mat 只释放一次。
            val released = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Mat, Boolean>())
            screen?.let { released.add(it) }
            for (value in cache.values.reversed()) {
                if (released.add(value)) runCatching { value.release() }
            }
            cache.clear()
            budget.clear()
            screen?.let { runCatching { it.release() } }
            screen = null
        }

        companion object {
            /**
             * [bitmap] 必须在 [close] 之前保持有效（延迟转换时才读取像素）。
             *
             * [fileSource] 为 true（来自图片文件，经 BitmapFactory 解码，像素为预乘 alpha）时，
             * 按模板的解码规则对齐：模板由 OpenCV `imread(IMREAD_COLOR)` 读入，得到未预乘的 RGB 且丢弃 alpha
             * （再补成不透明 RGBA）。因此这里先反预乘、再把 alpha 置为 255；否则半透明白色字形
             * 在文件里是 (255,255,255,a)，预乘后变暗，与模板自身匹配也会失败。
             * 实时截图是不透明画面（alpha 恒为 255，预乘与否相同），跳过这两次转换。
             */
            fun of(bitmap: Bitmap, budgetBytes: Long = Long.MAX_VALUE, fileSource: Boolean = false): MatchFrame =
                MatchFrame(bitmap.width, bitmap.height, budgetBytes) {
                    if (fileSource && bitmap.hasAlpha()) {
                        fileBitmapToOpaqueMat(bitmap)
                    } else {
                        Mat().also { Utils.bitmapToMat(bitmap, it) }
                    }
                }

            private fun fileBitmapToOpaqueMat(bitmap: Bitmap): Mat {
                val rgba = Mat()
                val rgb = Mat()
                try {
                    Utils.bitmapToMat(bitmap, rgba, true)
                    Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
                    Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
                } catch (t: Throwable) {
                    rgba.release()
                    throw t
                } finally {
                    rgb.release()
                }
                return rgba
            }
        }
    }
}

/** 缩小用 INTER_AREA，放大用 INTER_CUBIC；比例约等于 1 时返回 [source] 本身。 */
private fun resizeMat(source: Mat, scale: Double): Mat {
    val interpolation = when (TemplateMatchPlan.interpolation(scale)) {
        ResizeInterpolation.NONE -> return source
        ResizeInterpolation.AREA -> Imgproc.INTER_AREA
        ResizeInterpolation.CUBIC -> Imgproc.INTER_CUBIC
    }
    val (width, height) = TemplateMatchPlan.scaledSize(source.cols(), source.rows(), scale)
    val target = Mat()
    Imgproc.resize(source, target, Size(width.toDouble(), height.toDouble()), 0.0, 0.0, interpolation)
    return target
}

/** RGBA 输入；RAW 返回 [source] 本身，其余返回新分配的单通道 8 位 Mat。 */
private fun preprocessMat(source: Mat, options: TemplateMatchOptions): Mat {
    when (options.preprocess) {
        TemplatePreprocess.RAW -> return source
        TemplatePreprocess.COLOR -> {
            // 直接在 RGBA 上 inRange：alpha 通道放宽到 0..255，省掉一次 RGBA→RGB 转换。
            val (lower, upper) = TemplateColorFilter.bounds(options.color, options.colorTolerance)
            val mask = Mat()
            Core.inRange(
                source,
                Scalar(lower[0].toDouble(), lower[1].toDouble(), lower[2].toDouble(), 0.0),
                Scalar(upper[0].toDouble(), upper[1].toDouble(), upper[2].toDouble(), 255.0),
                mask,
            )
            return mask
        }
        TemplatePreprocess.GRAY, TemplatePreprocess.BINARY -> {
            val gray = Mat()
            Imgproc.cvtColor(source, gray, Imgproc.COLOR_RGBA2GRAY)
            if (options.preprocess == TemplatePreprocess.BINARY) {
                Imgproc.threshold(gray, gray, options.binaryThreshold.toDouble(), 255.0, Imgproc.THRESH_BINARY)
            }
            return gray
        }
    }
}
