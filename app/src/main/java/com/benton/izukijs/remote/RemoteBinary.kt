package com.benton.izukijs.remote

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * `izuki-remote/1` 的二进制帧。
 *
 * 16 字节大端头：type / flags / channel / seq / pts_ms / payload length。
 * 文件块与投屏共用同一套头，按 type 分流。
 */
object RemoteBinary {

    const val HEADER_SIZE = 16
    const val MAX_PAYLOAD = 1024 * 1024

    const val TYPE_VIDEO_CONFIG = 0x01
    const val TYPE_VIDEO_FRAME = 0x02
    const val TYPE_THUMBNAIL = 0x03
    const val TYPE_AUDIO = 0x04
    const val TYPE_FILE_CHUNK = 0x10
    const val TYPE_CLIPBOARD = 0x11

    const val FLAG_KEYFRAME = 0x01
    const val FLAG_CONFIG = 0x02
    const val FLAG_LAST = 0x04
    const val FLAG_RETRANSMIT = 0x08
    const val FLAG_ROTATED = 0x10

    data class Frame(
        val type: Int,
        val flags: Int,
        val channel: Int,
        val seq: Int,
        val ptsMs: Int,
        val payload: ByteArray,
    )

    fun build(
        type: Int,
        flags: Int = 0,
        channel: Int,
        seq: Int,
        ptsMs: Int = 0,
        payload: ByteArray,
    ): ByteArray {
        require(channel in 0..0xFFFF) { "channel 越界" }
        require(seq >= 0) { "seq 不能为负" }
        require(payload.size <= MAX_PAYLOAD) { "payload 过大" }
        val buffer = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(type.toByte())
        buffer.put(flags.toByte())
        buffer.putShort(channel.toShort())
        buffer.putInt(seq)
        buffer.putInt(ptsMs)
        buffer.putInt(payload.size)
        buffer.put(payload)
        return buffer.array()
    }

    /** 结构不完整 / 长度不一致时返回 null，调用方应忽略该帧而不是断开连接。 */
    fun parse(data: ByteArray): Frame? {
        if (data.size < HEADER_SIZE) return null
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val type = buffer.get().toInt() and 0xFF
        val flags = buffer.get().toInt() and 0xFF
        val channel = buffer.short.toInt() and 0xFFFF
        val seq = buffer.int
        val ptsMs = buffer.int
        val length = buffer.int
        if (length < 0 || length > MAX_PAYLOAD) return null
        if (data.size != HEADER_SIZE + length) return null
        val payload = ByteArray(length)
        buffer.get(payload)
        return Frame(type, flags, channel, seq, ptsMs, payload)
    }
}
