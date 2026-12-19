package com.benton.izukijs.vision

/** 指纹区域（屏幕坐标，已裁剪到图像内）。 */
data class FingerprintRegion(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

/** 单个区域的指纹：64 位稀疏均值哈希 + 区域平均亮度。 */
data class RegionHash(
    val region: FingerprintRegion,
    val hash: Long,
    val mean: Double,
) {
    /** 固定 16 位小写十六进制，便于脚本直接比较字符串。 */
    val hex: String get() = toHex(hash)

    companion object {
        fun toHex(hash: Long): String = java.lang.Long.toHexString(hash).padStart(16, '0')
    }
}

/**
 * 区域指纹：每帧只为关心的区域算一个廉价 64 位哈希，用来在内容未变化时跳过 OCR / 找图。
 *
 * 算法（均值哈希变体）：
 * - 区域切成 8×8 个格子，每格取 2×2 个均匀子采样点的亮度平均，总共只读 16 行、每行 16 个点；
 * - 格子亮度高于全部格子平均值 + [DEAD_BAND] 时该位为 1，否则为 0。
 *
 * 死区的作用：纯色背景上的传感器 / 压缩噪声会让格子在均值附近来回跳，普通均值哈希在
 * 这种区域会随机翻转大量位；加死区后近似纯色区域稳定为全 0，而文字 / 按钮变化带来的
 * 亮度差远大于死区，仍会翻转多位。
 *
 * 纯 JVM 逻辑：只依赖 [RowSource]，不依赖 `android.graphics.Bitmap`，以便单测。
 */
object RegionFingerprint {

    const val GRID = 8
    private const val SUB = 2
    private const val SAMPLES = GRID * SUB

    /** 亮度死区（0..255 量级），见类注释。 */
    const val DEAD_BAND = 4.0

    /** 按行读取 ARGB 像素；实现方只需把 `[left, left + count)` 写入 [out] 前 count 个元素。 */
    fun interface RowSource {
        fun readRow(y: Int, left: Int, count: Int, out: IntArray)
    }

    /**
     * 校验并裁剪区域：宽高必须为正，且与图像有交集；部分越界时裁剪到图像内。
     * 返回 null 表示区域无效，调用方负责记录警告。
     */
    fun validate(x: Int, y: Int, width: Int, height: Int, imageWidth: Int, imageHeight: Int): FingerprintRegion? {
        if (imageWidth <= 0 || imageHeight <= 0 || width <= 0 || height <= 0) return null
        val left = x.coerceAtLeast(0)
        val top = y.coerceAtLeast(0)
        // 用 Long 计算右下角，避免脚本传入超大宽高时整数溢出。
        val right = minOf(x.toLong() + width, imageWidth.toLong()).toInt()
        val bottom = minOf(y.toLong() + height, imageHeight.toLong()).toInt()
        if (right <= left || bottom <= top) return null
        return FingerprintRegion(left, top, right - left, bottom - top)
    }

    /** 区域内第 [index] 个子采样点相对区域起点的偏移（取 [SAMPLES] 等分的中点）。 */
    internal fun sampleOffset(index: Int, length: Int): Int =
        (((2L * index + 1) * length) / (2L * SAMPLES)).toInt().coerceIn(0, length - 1)

    /** ITU-R BT.601 整数近似亮度。 */
    internal fun luma(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    /** 对已校验的区域计算指纹；[rowBuffer] 可复用，长度不足时内部重新分配。 */
    fun compute(source: RowSource, region: FingerprintRegion, rowBuffer: IntArray? = null): RegionHash {
        val buffer = if (rowBuffer != null && rowBuffer.size >= region.width) rowBuffer else IntArray(region.width)
        val xs = IntArray(SAMPLES) { sampleOffset(it, region.width) }
        val sums = IntArray(GRID * GRID)
        for (sy in 0 until SAMPLES) {
            source.readRow(region.y + sampleOffset(sy, region.height), region.x, region.width, buffer)
            val cellRow = sy / SUB
            for (sx in 0 until SAMPLES) {
                sums[cellRow * GRID + sx / SUB] += luma(buffer[xs[sx]])
            }
        }
        val perCell = (SUB * SUB).toDouble()
        var total = 0.0
        for (sum in sums) total += sum
        val mean = total / perCell / sums.size
        var hash = 0L
        for (i in sums.indices) {
            if (sums[i] / perCell > mean + DEAD_BAND) hash = hash or (1L shl (63 - i))
        }
        return RegionHash(region, hash, mean)
    }

    /** 便捷入口：整幅 ARGB 像素数组（行主序，步长 = [imageWidth]）。 */
    fun compute(pixels: IntArray, imageWidth: Int, region: FingerprintRegion): RegionHash =
        compute(
            RowSource { y, left, count, out -> System.arraycopy(pixels, y * imageWidth + left, out, 0, count) },
            region,
        )

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}
