package com.benton.izukijs.vision

import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.developer.DeveloperTuning
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.core.Rect as CvRect

/**
 * 模板匹配（找图）。
 *
 * 参考 MaaFramework `TemplateMatcher`：多模板、每模板阈值、可配置 method、绿色掩码、
 * 局部极大值 + 按候选框覆盖率去重。分数统一为「越高越好」。
 */
internal class TemplateMatcher(
    private val logBus: LogBus,
) {

    fun match(
        screen: Mat,
        rois: List<Box>,
        spec: TemplateMatchSpec,
        templates: List<Mat>,
    ): List<VisionResult> {
        if (screen.empty() || templates.isEmpty()) return emptyList()

        val peaks = TemplatePeaks(DeveloperTuning.current.maxImageMatches)
        val retained = ArrayList<Mat>()
        var remainingBytes = SCORE_CACHE_BYTES
        val method = normalizeMethod(spec.method)
        try {
            for ((index, template) in templates.withIndex()) {
                if (template.empty()) continue
                val threshold = spec.thresholds.getOrElse(index) { spec.thresholds.last() }
                val width = template.cols()
                val height = template.rows()
                val mask = if (spec.greenMask) createGreenMask(template) else null
                try {
                    for (roi in rois) {
                        if (width > roi.width || height > roi.height) continue
                        var cached: Mat? = null
                        peaks.add { kept ->
                            // 首次读取时复用本模板的掩码。超出预算的补查仍在同一帧执行，不能引用已释放的掩码。
                            val retryMask = if (kept.isNotEmpty() && cached == null && spec.greenMask) {
                                createGreenMask(template)
                            } else null
                            val scores = cached ?: Mat()
                            try {
                                if (cached == null) {
                                    val activeMask = if (kept.isEmpty()) mask else retryMask
                                    computeScores(screen, roi, template, method, activeMask, scores)
                                }
                                val page = peaks.scan(roi, width, height, threshold, kept) { y, row ->
                                    scores.get(y, 0, row)
                                }
                                if (kept.isEmpty() && page.overflow) {
                                    val bytes = scores.total() * scores.elemSize()
                                    if (bytes <= remainingBytes || (templates.size == 1 && rois.size == 1)) {
                                        retained.add(scores)
                                        cached = scores
                                        remainingBytes -= bytes
                                    }
                                }
                                page
                            } finally {
                                retryMask?.release()
                                if (scores !== cached) scores.release()
                            }
                        }
                    }
                } finally {
                    mask?.release()
                }
            }
            return peaks.finish()
        } finally {
            retained.forEach { it.release() }
        }
    }

    private fun computeScores(screen: Mat, roi: Box, template: Mat, method: Int, mask: Mat?, result: Mat) {
        val region = screen.submat(CvRect(roi.left, roi.top, roi.width, roi.height))
        try {
            if (mask != null && !mask.empty()) {
                try {
                    Imgproc.matchTemplate(region, template, result, method, mask)
                } catch (t: Throwable) {
                    logBus.warn("模板掩码匹配失败，回退为无掩码: ${t.message}")
                    Imgproc.matchTemplate(region, template, result, method)
                }
            } else {
                Imgproc.matchTemplate(region, template, result, method)
            }
            // SQDIFF 系列分数越低越好，先归一化到 0..1，再翻转为越高越好。
            if (method == Imgproc.TM_SQDIFF || method == Imgproc.TM_SQDIFF_NORMED) {
                if (method == Imgproc.TM_SQDIFF) {
                    val scale = 1.0 / (template.cols().toDouble() * template.rows() * 255.0 * 255.0)
                    Core.multiply(result, Scalar(scale), result)
                }
                val ones = Mat.ones(Size(result.cols().toDouble(), result.rows().toDouble()), CvType.CV_32F)
                try {
                    Core.subtract(ones, result, result)
                } finally {
                    ones.release()
                }
            }
        } finally {
            region.release()
        }
    }

    private fun createGreenMask(template: Mat): Mat? {
        if (template.channels() < 3) return null
        val mask = Mat()
        val green = if (template.channels() == 4) {
            Scalar(0.0, 255.0, 0.0, 255.0)
        } else {
            Scalar(0.0, 255.0, 0.0)
        }
        Core.inRange(template, green, green, mask)
        Core.bitwise_not(mask, mask)
        if (Core.countNonZero(mask) == mask.rows() * mask.cols()) {
            mask.release()
            return null
        }
        return mask
    }

    private fun normalizeMethod(method: Int): Int = when (method) {
        in 10000..19999 -> method - 10000
        0 -> 1
        else -> method
    }

    private companion object {
        /** 多来源只暂存溢出的分数矩阵，单来源直接复用原矩阵。 */
        const val SCORE_CACHE_BYTES = 16L * 1024 * 1024
    }
}
