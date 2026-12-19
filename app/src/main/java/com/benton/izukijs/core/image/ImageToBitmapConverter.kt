package com.benton.izukijs.core.image

import android.graphics.Bitmap
import android.media.Image
import java.nio.ByteBuffer

/**
 * 把 [ImageReader] 产出的 RGBA_8888 [Image] 转成 [Bitmap]。
 *
 * 处理 `rowStride` 行填充：逐行按字节拷进复用的紧凑缓冲再 `copyPixelsFromBuffer`，
 * 避免「先建 padding 整图、再裁剪」造成的一次额外整图分配与拷贝。
 * 必须按字节拷贝：若按 int 读 RGBA 字节再 `setPixels`（期望 ARGB 色值），
 * 小端序下红蓝通道会互换。
 * 实例内部复用缓冲，仅适用于单线程调用方（截图线程 / 帧源监听线程）。
 */
class ImageToBitmapConverter {

    private var scratch: ByteBuffer? = null

    @Synchronized
    fun toBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val buffer = plane.buffer

        if (pixelStride == 4 && rowStride % 4 == 0) {
            buffer.rewind()
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            if (rowStride == width * 4) {
                bitmap.copyPixelsFromBuffer(buffer)
            } else {
                val needed = width * 4 * height
                val packed = scratch?.takeIf { it.capacity() >= needed }
                    ?: ByteBuffer.allocateDirect(needed).also { scratch = it }
                packRows(buffer, width, height, rowStride, packed)
                bitmap.copyPixelsFromBuffer(packed)
            }
            return bitmap
        }

        // 非标准格式兜底：保留原有的 padding 整图 + 裁剪路径。
        buffer.rewind()
        val widthWithPadding = rowStride / pixelStride
        val padded = Bitmap.createBitmap(widthWithPadding, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        if (widthWithPadding == width) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
        padded.recycle()
        return cropped
    }

    companion object {
        /**
         * 把每行 [rowStride] 字节（含行尾填充）的 RGBA 数据按原字节顺序紧凑拷进 [dst]，
         * 结束时 [dst] 的 position 回到 0，可直接交给 `copyPixelsFromBuffer`。
         */
        internal fun packRows(src: ByteBuffer, width: Int, height: Int, rowStride: Int, dst: ByteBuffer) {
            val rowBytes = width * 4
            require(rowStride >= rowBytes) { "rowStride $rowStride < row bytes $rowBytes" }
            require(dst.capacity() >= rowBytes * height) { "dst too small" }
            val source = src.duplicate()
            dst.clear()
            for (y in 0 until height) {
                val start = y * rowStride
                source.clear()
                source.position(start)
                source.limit(start + rowBytes)
                dst.put(source)
            }
            dst.rewind()
        }
    }

    /** 释放复用缓冲，供停止截图 / 关闭帧源时调用。 */
    @Synchronized
    fun clear() {
        scratch = null
    }
}
