package com.benton.izukijs.runtime.api

import android.graphics.Bitmap
import android.webkit.JavascriptInterface
import com.benton.izukijs.service.CaptureHealth
import com.benton.izukijs.ocr.OcrFindBatch
import com.benton.izukijs.ocr.OcrLineSynthesis
import com.benton.izukijs.ocr.OcrMatcher
import com.benton.izukijs.ocr.OcrProcessor
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.service.FrameTime
import com.benton.izukijs.service.CapturedFrame
import com.benton.izukijs.service.FrameSeqTracker
import com.benton.izukijs.vision.Box
import com.benton.izukijs.vision.RectSpec
import com.benton.izukijs.vision.RoiResolver
import com.benton.izukijs.vision.RoiSpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * OCR 识别 API。挂在全局 `ocr` 命名空间，识别引擎（本地/在线）由设备配置决定。
 *
 * 每次识别 / 查找都会以 DEBUG 级别写入 [logBus]，记录尺寸、耗时、识别到的文字，
 * 便于在「日志」页回溯脚本实际的视觉识别过程。
 */
class OcrApi(
    private val ocrProcessor: OcrProcessor,
    private val screenshotProvider: () -> Bitmap?,
    private val logBus: LogBus,
    /**
     * 与 [screenshotProvider] 同源、附带帧序号的截图；结构化识别用它在结果里写 `frameSeq`。
     * 为 null 时退回 [screenshotProvider]，结果不含 `frameSeq`。
     */
    private val taggedScreenshotProvider: (() -> CapturedFrame?)? = null,
) {

    /** 预热本地 OCR 客户端；不执行识别，供脚本启动时降低首次调用延迟。 */
    fun prewarm() = ocrProcessor.prewarm()

    @JavascriptInterface
    fun recognize(): String? {
        val bitmap = screenshot() ?: run {
            logBus.warn("OCR 识别失败：无法获取屏幕截图")
            return null
        }
        return recognizeBitmap("屏幕", bitmap)
    }

    @JavascriptInterface
    fun recognizePath(path: String): String? {
        val bitmap = ImageDecode.decode(path, logBus, "OCR 识别", allowDownscale = true)
            ?: return null
        return recognizeBitmap(path, bitmap)
    }

    /**
     * 识别当前屏幕，返回结构化结果（JSON）：
     * `{"text":"全文","blocks":[{"text","x","y","w","h","conf"}]}`。
     * 坐标均为全分辨率屏幕像素（x/y 为包围盒中心），可直接用于点击。
     */
    @JavascriptInterface
    fun recognizeBlocksJson(): String? {
        val frame = taggedScreenshot() ?: run {
            logBus.warn("OCR 识别失败：无法获取屏幕截图")
            return null
        }
        return recognizeBlocksJson(frame.bitmap, JSONObject(), frame.seq, frame.timestampNs, frame.cacheAgeMs)
    }

    /** 识别指定图像（调用方转移所有权，本方法负责 recycle）。供 MCP 按 target 识别虚拟屏。 */
    fun recognizeBlocksJson(source: Bitmap): String? = recognizeBlocksJson(source, JSONObject())

    /**
     * 带 ROI 的结构化识别；[source] 由本方法负责 recycle。
     * [frameSeq] >= 0 时（位图来自持续录屏）在结果里写入 `frameSeq`；[frameTimestampNs] 有效时写入帧时间字段。
     */
    fun recognizeBlocksJson(
        source: Bitmap,
        options: JSONObject,
        frameSeq: Long = FrameSeqTracker.UNAVAILABLE,
        frameTimestampNs: Long = FrameTime.UNAVAILABLE,
        cacheAgeMs: Long? = null,
    ): String? {
        val bitmap = source
        return try {
            val roi = resolveRois(options, bitmap.width, bitmap.height)?.firstOrNull() ?: return null
            val crop = if (isFull(roi, bitmap)) {
                bitmap
            } else {
                Bitmap.createBitmap(bitmap, roi.left, roi.top, roi.width, roi.height)
            }
            try {
                val result = ocrProcessor.recognize(crop) ?: return null
                val uniform = bitmap.config != Bitmap.Config.HARDWARE &&
                    CaptureHealth.nearUniform(bitmap.width, bitmap.height, bitmap::getPixel)
                val blocks = JSONArray()
                result.blocks.forEach { block ->
                    blocks.put(
                        JSONObject().apply {
                            put("text", block.text)
                            put("x", roi.left + block.x)
                            put("y", roi.top + block.y)
                            put("w", block.width)
                            put("h", block.height)
                            put("left", roi.left + block.left)
                            put("top", roi.top + block.top)
                            put("right", roi.left + block.right)
                            put("bottom", roi.top + block.bottom)
                            if (block.suspicious) put("suspicious", true)
                            block.confidence?.let { put("conf", it) }
                        },
                    )
                }
                JSONObject().apply {
                    put("text", result.text)
                    put("image", JSONObject().put("w", bitmap.width).put("h", bitmap.height))
                    if (!isFull(roi, bitmap)) put("region", roi.toJson())
                    put("blocks", blocks)
                    put("frameUniform", uniform)
                    if (frameSeq >= 0L) put("frameSeq", frameSeq)
                    FrameTime.put(this, frameTimestampNs, cacheAgeMs)
                    if (blocks.length() == 0) {
                        put("empty", true)
                        put("reason", EMPTY_REASON)
                    }
                }.also {
                    val suspicious = result.blocks.count { block -> block.suspicious }
                    logBus.debug(
                        "OCR 结构化识别 → ${result.blocks.size} 块（${bitmap.width}×${bitmap.height}）" +
                            " roi=${roi.left},${roi.top},${roi.width}x${roi.height} uniform=$uniform" +
                            if (suspicious > 0) "，$suspicious 块坐标已裁剪" else "",
                    )
                    if (result.blocks.isEmpty()) logBus.warn("OCR 结构化识别：$EMPTY_REASON")
                }.toString()
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
        } catch (t: Throwable) {
            logBus.warn("OCR 结构化识别失败: ${t.message}")
            null
        } finally {
            bitmap.recycle()
        }
    }

    /** 带选项的查找：支持 roi、threshold、fuzzy。 */
    @JavascriptInterface
    fun findWithOptionsRaw(query: String, optionsJson: String): String? {
        val bitmap = screenshot() ?: run {
            logBus.warn("OCR 查找 \"$query\" 失败：无法获取屏幕截图")
            return null
        }
        return try {
            val options = if (optionsJson.isBlank()) JSONObject() else JSONObject(optionsJson)
            val rois = resolveRois(options, bitmap.width, bitmap.height) ?: return null
            val threshold = options.optDouble("threshold", 0.0)
            val fuzzy = options.optBoolean("fuzzy", true)
            for (roi in rois) {
                val crop = if (isFull(roi, bitmap)) {
                    bitmap
                } else {
                    Bitmap.createBitmap(bitmap, roi.left, roi.top, roi.width, roi.height)
                }
                try {
                    val result = ocrProcessor.recognize(crop) ?: continue
                    val lines = OcrLineSynthesis.synthesize(result.blocks)
                        .filter { it.confidence == null || it.confidence >= threshold }
                    val match = OcrMatcher.match(lines, query, fuzzy).firstOrNull() ?: continue
                    val line = match.line
                    logBus.debug("OCR 查找 \"$query\" → (${roi.left + line.x}, ${roi.top + line.y}) ✓")
                    return "${roi.left + line.x},${roi.top + line.y},${line.width},${line.height}"
                } finally {
                    if (crop !== bitmap) crop.recycle()
                }
            }
            logBus.debug("OCR 查找 \"$query\" → 未找到 ✗")
            null
        } catch (t: Throwable) {
            logBus.warn("OCR 查找失败: ${t.message}")
            null
        } finally {
            bitmap.recycle()
        }
    }

    /** 同帧查找多个关键词，按传入顺序返回中心坐标与尺寸，未命中位置为 null。 */
    @JavascriptInterface
    fun findBatchRaw(queriesJson: String, optionsJson: String): String? {
        return try {
            val options = if (optionsJson.isBlank()) JSONObject() else JSONObject(optionsJson)
            val batch = OcrFindBatch.parse(JSONArray(queriesJson), options) ?: return null
            val frame = taggedScreenshot() ?: return null
            val bitmap = frame.bitmap
            try {
                val roi = resolveRois(options, bitmap.width, bitmap.height)?.firstOrNull() ?: return null
                val result = batch.find(roi.left, roi.top) {
                    val crop = if (isFull(roi, bitmap)) bitmap else {
                        Bitmap.createBitmap(bitmap, roi.left, roi.top, roi.width, roi.height)
                    }
                    try {
                        ocrProcessor.recognize(crop)
                    } finally {
                        if (crop !== bitmap) crop.recycle()
                    }
                } ?: return null
                if (frame.seq >= 0L) result.put("frameSeq", frame.seq)
                FrameTime.put(result, frame.timestampNs, frame.cacheAgeMs)
                result.toString()
            } finally {
                bitmap.recycle()
            }
        } catch (e: Exception) {
            logBus.warn("OCR 批量查找失败：${e.javaClass.simpleName}")
            null
        }
    }

    /** 带 ROI 的结构化识别。 */
    @JavascriptInterface
    fun recognizeBlocksJsonWithOptions(optionsJson: String): String? {
        val frame = taggedScreenshot() ?: run {
            logBus.warn("OCR 识别失败：无法获取屏幕截图")
            return null
        }
        val options = runCatching {
            if (optionsJson.isBlank()) JSONObject() else JSONObject(optionsJson)
        }.getOrDefault(JSONObject())
        return recognizeBlocksJson(frame.bitmap, options, frame.seq, frame.timestampNs, frame.cacheAgeMs)
    }

    /**
     * 带 ROI 的行聚合识别：同一行的多个 OCR 块按阅读顺序合并。
     *
     * `options` 支持 `roi` / `maxGapY` / `maxGapX`，返回
     * `{"text","image","lines":[{"text","x","y","left","top","right","bottom","w","h","conf","blockCount"}]}`。
     */
    @JavascriptInterface
    fun recognizeLinesJsonWithOptions(optionsJson: String): String? {
        val frame = taggedScreenshot() ?: run {
            logBus.warn("OCR 行识别失败：无法获取屏幕截图")
            return null
        }
        val options = runCatching {
            if (optionsJson.isBlank()) JSONObject() else JSONObject(optionsJson)
        }.getOrDefault(JSONObject())
        return recognizeLinesJson(frame.bitmap, options, frame.seq, frame.timestampNs, frame.cacheAgeMs)
    }

    /** 识别指定图像（调用方转移所有权，本方法负责 recycle）。供 MCP 按 target 识别虚拟屏。 */
    fun recognizeLinesJson(
        source: Bitmap,
        options: JSONObject,
        frameSeq: Long = FrameSeqTracker.UNAVAILABLE,
        frameTimestampNs: Long = FrameTime.UNAVAILABLE,
        cacheAgeMs: Long? = null,
    ): String? {
        val bitmap = source
        return try {
            val roi = resolveRois(options, bitmap.width, bitmap.height)?.firstOrNull() ?: return null
            val crop = if (isFull(roi, bitmap)) {
                bitmap
            } else {
                Bitmap.createBitmap(bitmap, roi.left, roi.top, roi.width, roi.height)
            }
            try {
                val result = ocrProcessor.recognize(crop) ?: return null
                val lineOptions = OcrLineSynthesis.Options(
                    maxGapY = options.optIntOption("maxGapY", "max_gap_y"),
                    maxGapX = options.optIntOption("maxGapX", "max_gap_x"),
                )
                val lines = OcrLineSynthesis.synthesize(result.blocks, lineOptions)
                val array = JSONArray()
                lines.forEach { line ->
                    array.put(
                        JSONObject().apply {
                            put("text", line.text)
                            put("x", roi.left + line.x)
                            put("y", roi.top + line.y)
                            put("w", line.width)
                            put("h", line.height)
                            put("left", roi.left + line.left)
                            put("top", roi.top + line.top)
                            put("right", roi.left + line.right)
                            put("bottom", roi.top + line.bottom)
                            line.confidence?.let { put("conf", it) }
                            put("blockCount", line.blockCount)
                        },
                    )
                }
                JSONObject().apply {
                    put("text", result.text)
                    put("image", JSONObject().put("w", bitmap.width).put("h", bitmap.height))
                    if (!isFull(roi, bitmap)) put("region", roi.toJson())
                    put("lines", array)
                    if (frameSeq >= 0L) put("frameSeq", frameSeq)
                    FrameTime.put(this, frameTimestampNs, cacheAgeMs)
                    if (array.length() == 0) {
                        put("empty", true)
                        put("reason", EMPTY_REASON)
                    }
                }.toString()
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
        } catch (t: Throwable) {
            logBus.warn("OCR 行识别失败: ${t.message}")
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun JSONObject.optIntOption(vararg names: String): Int? =
        names.firstOrNull { has(it) }?.let { optInt(it, -1) }?.takeIf { it >= 0 }

    private fun resolveRois(options: JSONObject, width: Int, height: Int): List<Box>? {
        val roi = options.optJSONObject("roi") ?: return listOf(Box(0, 0, width, height))
        val spec = RoiSpec(
            rect = RectSpec(
                x = roi.optInt("x", 0),
                y = roi.optInt("y", 0),
                width = roi.optInt("width", roi.optInt("w", 0)),
                height = roi.optInt("height", roi.optInt("h", 0)),
            ),
        )
        val boxes = RoiResolver.resolve(spec, emptyMap(), width, height)
        return if (boxes.isEmpty()) null else boxes
    }

    private fun isFull(roi: Box, bitmap: Bitmap): Boolean =
        roi.left == 0 && roi.top == 0 && roi.width == bitmap.width && roi.height == bitmap.height

    /** ROI 是屏幕坐标空间的一部分；image 仍报告全屏尺寸，避免调用方误把块坐标当裁剪图坐标。 */
    private fun Box.toJson(): JSONObject = JSONObject().apply {
        put("x", left)
        put("y", top)
        put("w", width)
        put("h", height)
    }

    /** 查找包含指定文字的元素，返回 "x,y,width,height"（包围盒中心）。 */
    @JavascriptInterface
    fun findRaw(query: String): String? {
        val bitmap = screenshot() ?: run {
            logBus.warn("OCR 查找 \"$query\" 失败：无法获取屏幕截图")
            return null
        }
        val result = try {
            ocrProcessor.recognize(bitmap)
        } finally {
            bitmap.recycle()
        } ?: run {
            logBus.debug("OCR 查找 \"$query\" → 无识别结果 ✗")
            return null
        }

        // 先按行聚合再匹配：OCR 常把一句话切成多块，单块包含匹配会漏掉整句。
        val lines = OcrLineSynthesis.synthesize(result.blocks)
        val match = OcrMatcher.match(lines, query).firstOrNull()
        return if (match == null) {
            logBus.debug("OCR 查找 \"$query\" → 未找到（共 ${result.blocks.size} 块）✗")
            null
        } else {
            val line = match.line
            logBus.debug("OCR 查找 \"$query\" → (${line.x}, ${line.y}) ✓")
            "${line.x},${line.y},${line.width},${line.height}"
        }
    }

    private fun recognizeBitmap(label: String, bitmap: Bitmap): String? {
        val started = System.currentTimeMillis()
        return try {
            val result = ocrProcessor.recognize(bitmap)
            val text = result?.text
            val elapsed = System.currentTimeMillis() - started
            val head = "${bitmap.width}×${bitmap.height}"
            val summary = "${result?.blocks?.size ?: 0} 块 / ${text?.length ?: 0} 字 (${elapsed}ms)"
            logBus.debug(
                if (text.isNullOrBlank()) {
                    "OCR 识别 $label $head → $summary：无文字"
                } else {
                    "OCR 识别 $label $head → $summary：${text.preview()}"
                },
            )
            if (text.isNullOrBlank()) logBus.warn("OCR 识别 $label：$EMPTY_REASON")
            text
        } finally {
            bitmap.recycle()
        }
    }

    private fun screenshot(): Bitmap? = screenshotProvider()

    /** 优先取带帧序号的截图；未注入时用常规截图并标记序号不可用。 */
    private fun taggedScreenshot(): CapturedFrame? {
        val tagged = taggedScreenshotProvider
            ?: return screenshot()?.let { CapturedFrame(it, FrameSeqTracker.UNAVAILABLE) }
        return tagged()
    }

    private fun String.preview(max: Int = 120): String =
        if (length <= max) this else take(max) + "…"

    private companion object {
        const val EMPTY_REASON =
            "未识别到文字：画面可能为空白或尚未加载；虚拟屏没有 launcher，退到根后请用 app.launch 重新启动应用"
    }
}
