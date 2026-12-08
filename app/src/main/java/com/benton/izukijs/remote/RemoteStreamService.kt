package com.benton.izukijs.remote

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import com.benton.izukijs.runtime.api.DeviceApiBundle
import com.benton.izukijs.virtualscreen.ScreenTarget
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 投屏服务。
 *
 * - 缩略图墙：按 fps 抓帧、缩放、JPEG 编码后走 `THUMBNAIL` 二进制帧；
 * - 按需 H.264：复用现有截图帧，缩放成 I420 后喂给 MediaCodec ByteBuffer 编码。
 *
 * 没有直接占用 MediaProjection 的 VirtualDisplay：Android 14+ 同一个 token 只能有一个
 * VirtualDisplay，直接换 Surface 会让截图 / OCR 同时失效。ByteBuffer 编码 CPU 略高，
 * 但能保证 `/proc` 之外的截图、OCR、虚拟屏仍然可用。
 */
class RemoteStreamService(
    private val bundle: DeviceApiBundle,
    private val sendBinary: (ByteArray) -> Boolean,
    private val scope: CoroutineScope,
) {

    private data class ThumbState(
        val streamId: Int,
        val channelId: Int,
        val target: ScreenTarget,
        val fps: Int,
        val maxWidth: Int,
        val quality: Int,
        var seq: Int = 0,
        var job: Job? = null,
        var frames: Long = 0,
        var dropped: Long = 0,
        var bytes: Long = 0,
    )

    private data class VideoState(
        val streamId: Int,
        val channelId: Int,
        val target: ScreenTarget,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Int,
        val rotation: Int,
        val codec: MediaCodec,
        var seq: Int = 0,
        @Volatile var lastAckSeq: Int = -1,
        var frames: Long = 0,
        var dropped: Long = 0,
        var bytes: Long = 0,
        var configSent: Boolean = false,
        var job: Job? = null,
    )

    private val thumbs = ConcurrentHashMap<Int, ThumbState>()
    private val videos = ConcurrentHashMap<Int, VideoState>()
    private val nextId = AtomicInteger(1)

    fun handle(method: String, params: JSONObject): JSONObject = when (method) {
        "stream.thumbnail.start" -> thumbnailStart(params)
        "stream.thumbnail.stop" -> thumbnailStop(params)
        "stream.video.start" -> videoStart(params)
        "stream.video.stop" -> videoStop(params)
        "stream.request_keyframe" -> requestKeyframe(params)
        "stream.stats" -> stats(params)
        "stream.ack" -> ack(params)
        else -> errorResult("unsupported", "未知投屏方法：$method")
    }

    fun cancelAll() {
        thumbs.values.forEach { it.job?.cancel() }
        videos.values.forEach { state ->
            state.job?.cancel()
            runCatching { state.codec.stop() }
            runCatching { state.codec.release() }
        }
        thumbs.clear()
        videos.clear()
    }

    // ---- 缩略图 ----

    private fun thumbnailStart(params: JSONObject): JSONObject {
        val target = ScreenTarget.from(params.optString("target")) ?: ScreenTarget.AUTO
        val fps = params.optInt("fps", 2).coerceIn(1, 4)
        val maxWidth = params.optInt("max_width", 360).coerceIn(120, 720)
        val quality = params.optInt("quality", 55).coerceIn(20, 90)
        val id = newStreamId()
        val state = ThumbState(id, id, target, fps, maxWidth, quality)
        thumbs[id] = state
        state.job = scope.launch(Dispatchers.Default) { thumbnailLoop(state) }
        val sourceWidth = if (target == ScreenTarget.MAIN) {
            bundle.deviceApi.mainScreenWidth()
        } else {
            bundle.deviceApi.width()
        }
        val sourceHeight = if (target == ScreenTarget.MAIN) {
            bundle.deviceApi.mainScreenHeight()
        } else {
            bundle.deviceApi.height()
        }
        val preview = fitEven(sourceWidth, sourceHeight, maxWidth, maxWidth * 3)
        return ok()
            .put("stream_id", id)
            .put("channel_id", id)
            .put(
                "config",
                JSONObject()
                    .put("fps", fps)
                    .put("max_width", maxWidth)
                    .put("width", preview.first)
                    .put("height", preview.second)
                    .put("format", "jpeg"),
            )
    }

    private suspend fun thumbnailLoop(state: ThumbState) {
        // 让 start 的 JSON 响应先写回，避免首帧先于 stream_id 到达服务端。
        delay(200)
        val interval = 1000L / state.fps
        while (scope.isActive && thumbs.containsKey(state.streamId)) {
            val started = System.currentTimeMillis()
            val bitmap = bundle.captureProvider(state.target, CAPTURE_WAIT_MS)
            if (bitmap != null) {
                val scaled = scaleToWidth(bitmap, state.maxWidth)
                val jpeg = compressJpeg(scaled, state.quality)
                val header = thumbnailHeader(
                    width = scaled.width,
                    height = scaled.height,
                    rotation = bundle.deviceApi.rotation(),
                    format = FORMAT_JPEG,
                )
                val payload = ByteArray(header.size + jpeg.size)
                System.arraycopy(header, 0, payload, 0, header.size)
                System.arraycopy(jpeg, 0, payload, header.size, jpeg.size)
                val frame = RemoteBinary.build(
                    type = RemoteBinary.TYPE_THUMBNAIL,
                    channel = state.channelId,
                    seq = state.seq,
                    payload = payload,
                )
                if (sendBinary(frame)) {
                    state.seq++
                    state.frames++
                    state.bytes += jpeg.size
                } else {
                    state.dropped++
                }
                if (scaled !== bitmap) bitmap.recycle()
                scaled.recycle()
            }
            val elapsed = System.currentTimeMillis() - started
            delay(max(0L, interval - elapsed))
        }
    }

    private fun thumbnailStop(params: JSONObject): JSONObject {
        val id = params.optInt("stream_id", -1)
        val state = thumbs.remove(id) ?: return errorResult("not_found", "缩略图流不存在")
        state.job?.cancel()
        return ok().put("stream_id", id)
    }

    // ---- H.264 ----

    private fun videoStart(params: JSONObject): JSONObject {
        val target = ScreenTarget.from(params.optString("target")) ?: ScreenTarget.AUTO
        val source = if (target == ScreenTarget.MAIN) {
            bundle.deviceApi.mainScreenWidth() to bundle.deviceApi.mainScreenHeight()
        } else {
            bundle.deviceApi.width() to bundle.deviceApi.height()
        }
        val requestedWidth = params.optInt("width", 0)
        val requestedHeight = params.optInt("height", 0)
        val (width, height) = when {
            requestedWidth > 0 && requestedHeight > 0 ->
                requestedWidth.coerceIn(2, 2400) / 2 * 2 to requestedHeight.coerceIn(2, 2400) / 2 * 2

            requestedWidth > 0 -> {
                val w = requestedWidth.coerceIn(2, 2400) / 2 * 2
                val h = (w.toDouble() * source.second / source.first).roundToInt() / 2 * 2
                w to max(2, h)
            }

            requestedHeight > 0 -> {
                val h = requestedHeight.coerceIn(2, 2400) / 2 * 2
                val w = (h.toDouble() * source.first / source.second).roundToInt() / 2 * 2
                max(2, w) to h
            }

            else -> fitEven(source.first, source.second, MAX_VIDEO_WIDTH, MAX_VIDEO_HEIGHT)
        }
        val fps = params.optInt("fps", 15).coerceIn(1, 30)
        val bitrate = params.optInt("bitrate", 2_000_000).coerceIn(200_000, 12_000_000)
        val rotation = bundle.deviceApi.rotation()
        val codec = runCatching {
            MediaCodec.createEncoderByType(MIME_AVC).apply {
                val format = MediaFormat.createVideoFormat(MIME_AVC, width, height).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    runCatching { setInteger(MediaFormat.KEY_LATENCY, 1) }
                }
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
        }.getOrElse {
            return errorResult("unavailable", "H.264 编码器不可用：${it.message}")
        }
        val id = newStreamId()
        val state = VideoState(
            streamId = id,
            channelId = id,
            target = target,
            width = width,
            height = height,
            fps = fps,
            bitrate = bitrate,
            rotation = rotation,
            codec = codec,
        )
        videos[id] = state
        state.job = scope.launch(Dispatchers.Default) { videoLoop(state) }
        return ok()
            .put("stream_id", id)
            .put("channel_id", id)
            .put("codec", "h264")
            .put("width", width)
            .put("height", height)
            .put("rotation", rotation)
            .put("fps", fps)
            .put("bitrate", bitrate)
            // 编码器通常要等第一帧后才输出 csd；以随后的 VIDEO_CONFIG 帧为准。
            .put("sps", "")
            .put("pps", "")
    }

    @Suppress("DEPRECATION")
    private suspend fun videoLoop(state: VideoState) {
        val codec = state.codec
        val info = MediaCodec.BufferInfo()
        val intervalMs = 1000L / state.fps
        var ptsUs = 0L
        // 让 start 的 JSON 响应先写回；编码器随后会推送 VIDEO_CONFIG。
        delay(200)
        try {
            while (scope.isActive && videos.containsKey(state.streamId)) {
                val started = System.currentTimeMillis()
                val bitmap = bundle.captureProvider(state.target, CAPTURE_WAIT_MS)
                if (bitmap != null) {
                    if (state.lastAckSeq >= 0 && state.seq - state.lastAckSeq > VIDEO_WINDOW) {
                        state.dropped++
                        bitmap.recycle()
                    } else {
                        val scaled = Bitmap.createScaledBitmap(bitmap, state.width, state.height, true)
                        val i420 = bitmapToI420(scaled)
                        if (scaled !== bitmap) bitmap.recycle()
                        scaled.recycle()
                        val inputIndex = codec.dequeueInputBuffer(10_000)
                        if (inputIndex >= 0) {
                            val image = runCatching { codec.getInputImage(inputIndex) }.getOrNull()
                            if (image != null) {
                                fillImage(image, i420, state.width, state.height)
                                codec.queueInputBuffer(inputIndex, 0, i420.size, ptsUs, 0)
                            } else {
                                val buffer = codec.getInputBuffer(inputIndex)
                                if (buffer != null) {
                                    buffer.clear()
                                    buffer.put(i420)
                                    codec.queueInputBuffer(inputIndex, 0, i420.size, ptsUs, 0)
                                } else {
                                    codec.queueInputBuffer(inputIndex, 0, 0, ptsUs, 0)
                                }
                            }
                            ptsUs += 1_000_000L / state.fps
                        }
                    }
                }
                drain(codec, state, info)
                val elapsed = System.currentTimeMillis() - started
                delay(max(0L, intervalMs - elapsed))
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            videos.remove(state.streamId)
        }
    }

    private fun drain(codec: MediaCodec, state: VideoState, info: MediaCodec.BufferInfo) {
        while (true) {
            when (val index = codec.dequeueOutputBuffer(info, 0)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    sendConfig(codec.outputFormat, state)
                }

                MediaCodec.INFO_TRY_AGAIN_LATER -> break
                else -> {
                    if (index >= 0) {
                        if (info.size > 0) {
                            val buffer = codec.getOutputBuffer(index)
                            if (buffer != null) {
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                val data = ByteArray(info.size)
                                buffer.get(data)
                                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                    sendConfigBytes(data, state)
                                } else {
                                    sendVideoFrame(data, info, state)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(index, false)
                    } else {
                        break
                    }
                }
            }
        }
    }

    private fun sendConfig(format: MediaFormat, state: VideoState) {
        val sps = format.getByteBuffer("csd-0")?.let { buffer -> readAll(buffer) }
        val pps = format.getByteBuffer("csd-1")?.let { buffer -> readAll(buffer) }
        val payload = when {
            sps != null && pps != null -> sps + pps
            sps != null -> sps
            pps != null -> pps
            else -> return
        }
        sendConfigBytes(payload, state)
    }

    private fun sendConfigBytes(data: ByteArray, state: VideoState) {
        if (data.isEmpty()) return
        val frame = runCatching {
            RemoteBinary.build(
                type = RemoteBinary.TYPE_VIDEO_CONFIG,
                flags = RemoteBinary.FLAG_CONFIG,
                channel = state.channelId,
                seq = 0,
                payload = data,
            )
        }.getOrNull() ?: run {
            state.dropped++
            return
        }
        if (sendBinary(frame)) {
            state.configSent = true
        } else {
            state.dropped++
        }
    }

    private fun sendVideoFrame(data: ByteArray, info: MediaCodec.BufferInfo, state: VideoState) {
        if (data.isEmpty()) return
        val flags = if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) {
            RemoteBinary.FLAG_KEYFRAME
        } else {
            0
        }
        val frame = runCatching {
            RemoteBinary.build(
                type = RemoteBinary.TYPE_VIDEO_FRAME,
                flags = flags,
                channel = state.channelId,
                seq = state.seq,
                ptsMs = (info.presentationTimeUs / 1000L).toInt(),
                payload = data,
            )
        }.getOrNull() ?: run {
            state.dropped++
            return
        }
        if (sendBinary(frame)) {
            state.seq++
            state.frames++
            state.bytes += data.size
        } else {
            state.dropped++
        }
    }

    private fun videoStop(params: JSONObject): JSONObject {
        val id = params.optInt("stream_id", -1)
        val state = videos.remove(id) ?: return errorResult("not_found", "视频流不存在")
        state.job?.cancel()
        runCatching { state.codec.stop() }
        runCatching { state.codec.release() }
        return ok().put("stream_id", id)
    }

    private fun requestKeyframe(params: JSONObject): JSONObject {
        val id = params.optInt("stream_id", -1)
        val state = videos[id] ?: return errorResult("not_found", "视频流不存在")
        val result = runCatching {
            state.codec.setParameters(
                Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) },
            )
        }
        return if (result.isSuccess) ok().put("requested", true) else {
            errorResult("unavailable", "当前编码器不支持主动关键帧")
        }
    }

    private fun ack(params: JSONObject): JSONObject {
        val id = params.optInt("stream_id", -1)
        val seq = params.optInt("seq", -1)
        videos[id]?.let { state ->
            if (seq > state.lastAckSeq) state.lastAckSeq = seq
            return ok().put("stream_id", id).put("ack_seq", seq)
        }
        return ok().put("ignored", true)
    }

    private fun stats(params: JSONObject): JSONObject {
        val filter = params.optInt("stream_id", -1)
        val array = JSONArray()
        thumbs.values.filter { filter < 0 || it.streamId == filter }.forEach { state ->
            array.put(
                JSONObject()
                    .put("stream_id", state.streamId)
                    .put("type", "thumbnail")
                    .put("frames", state.frames)
                    .put("dropped", state.dropped)
                    .put("bytes", state.bytes),
            )
        }
        videos.values.filter { filter < 0 || it.streamId == filter }.forEach { state ->
            array.put(
                JSONObject()
                    .put("stream_id", state.streamId)
                    .put("type", "video")
                    .put("width", state.width)
                    .put("height", state.height)
                    .put("fps", state.fps)
                    .put("frames", state.frames)
                    .put("dropped", state.dropped)
                    .put("bytes", state.bytes)
                    .put("ack_seq", state.lastAckSeq)
                    .put("config_sent", state.configSent),
            )
        }
        return ok().put("streams", array)
    }

    // ---- 编码工具 ----

    private fun fillImage(image: android.media.Image, i420: ByteArray, width: Int, height: Int) {
        val ySize = width * height
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        for (row in 0 until height) {
            for (col in 0 until width) {
                yPlane.buffer.put(
                    row * yPlane.rowStride + col * yPlane.pixelStride,
                    i420[row * width + col],
                )
            }
        }
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                uPlane.buffer.put(
                    row * uPlane.rowStride + col * uPlane.pixelStride,
                    i420[ySize + row * uvWidth + col],
                )
                vPlane.buffer.put(
                    row * vPlane.rowStride + col * vPlane.pixelStride,
                    i420[ySize + uvWidth * uvHeight + row * uvWidth + col],
                )
            }
        }
    }

    /**
     * ARGB -> I420。对 2x2 块求 RGB 平均后做 BT.601 转换；
     * 720p@15fps 的 CPU 开销可接受，换来的是不动 MediaProjection 的 VirtualDisplay。
     */
    private fun bitmapToI420(bitmap: Bitmap): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val ySize = width * height
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        val out = ByteArray(ySize + uvWidth * uvHeight * 2)
        for (index in 0 until ySize) {
            val color = pixels[index]
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            out[index] = clamp(((66 * r + 129 * g + 25 * b + 128) shr 8) + 16)
        }
        var uvIndex = ySize
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                var r = 0
                var g = 0
                var b = 0
                var count = 0
                val startX = col * 2
                val startY = row * 2
                for (dy in 0..1) {
                    for (dx in 0..1) {
                        val x = startX + dx
                        val y = startY + dy
                        if (x >= width || y >= height) continue
                        val color = pixels[y * width + x]
                        r += (color shr 16) and 0xFF
                        g += (color shr 8) and 0xFF
                        b += color and 0xFF
                        count++
                    }
                }
                if (count == 0) continue
                r /= count
                g /= count
                b /= count
                out[uvIndex++] = clamp(((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128)
                out[uvIndex++] = clamp(((112 * r - 94 * g - 18 * b + 128) shr 8) + 128)
            }
        }
        return out
    }

    private fun clamp(value: Int): Byte = value.coerceIn(0, 255).toByte()

    private fun scaleToWidth(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (bitmap.width <= maxWidth) return bitmap
        val height = (maxWidth.toDouble() * bitmap.height / bitmap.width).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
    }

    private fun compressJpeg(bitmap: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }

    private fun thumbnailHeader(
        width: Int,
        height: Int,
        rotation: Int,
        format: Int,
    ): ByteArray = ByteBuffer.allocate(8).apply {
        putShort(width.coerceIn(0, 0xFFFF).toShort())
        putShort(height.coerceIn(0, 0xFFFF).toShort())
        put(rotation.coerceIn(0, 3).toByte())
        put(format.toByte())
        putShort(0)
    }.array()

    private fun readAll(buffer: ByteBuffer): ByteArray {
        val copy = buffer.duplicate()
        val data = ByteArray(copy.remaining())
        copy.get(data)
        return data
    }

    private fun fitEven(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 2 to 2
        val scale = minOf(1.0, maxWidth.toDouble() / width, maxHeight.toDouble() / height)
        val w = max(2, (width * scale).roundToInt() / 2 * 2)
        val h = max(2, (height * scale).roundToInt() / 2 * 2)
        return w to h
    }

    private fun newStreamId(): Int {
        while (true) {
            val id = nextId.getAndIncrement()
            if (id <= 0 || id > 0xFFFF) {
                nextId.set(1)
                continue
            }
            if (!thumbs.containsKey(id) && !videos.containsKey(id)) return id
        }
    }

    private fun ok(): JSONObject = JSONObject().put("ok", true)

    private fun errorResult(code: String, message: String): JSONObject =
        JSONObject().put("ok", false).put(
            "error",
            JSONObject().put("code", code).put("message", message).put("retriable", false),
        )

    private companion object {
        const val MIME_AVC = "video/avc"
        const val CAPTURE_WAIT_MS = 800L
        const val MAX_VIDEO_WIDTH = 720
        const val MAX_VIDEO_HEIGHT = 1280
        const val VIDEO_WINDOW = 8
        const val FORMAT_JPEG = 1
    }
}
