package com.benton.izukijs.controller.hid

/**
 * USB HID 板的串口分帧（与固件 IzukiJS_USB `main/izuki_frame.h` 一致）。
 *
 * 蓝牙 GATT 每次写入天然是一帧；USB 串口是字节流，所以每帧外面包一层：
 * `0xA5 | 长度 u16 小端（1..260） | 负载 | CRC-8`。CRC-8 为 CRC-8/SMBUS
 * （多项式 0x07、初值 0、不反转），覆盖两个长度字节和负载。
 * 长度越界、CRC 错，或一帧中途停顿超过 [GAP_MS]，整帧丢弃并从下一个 0xA5 重新找帧头。
 */
object UsbHidFraming {
    const val SOF = 0xA5
    const val OVERHEAD = 4
    const val MAX_PAYLOAD = 260
    const val GAP_MS = 100L

    fun crc8(data: ByteArray, from: Int = 0, to: Int = data.size, seed: Int = 0): Int {
        var crc = seed and 0xFF
        for (i in from until to) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    /** 给一帧控制数据加帧头和 CRC；空帧或超过 [MAX_PAYLOAD] 返回 null。 */
    fun encode(payload: ByteArray): ByteArray? {
        if (payload.isEmpty() || payload.size > MAX_PAYLOAD) return null
        val out = ByteArray(payload.size + OVERHEAD)
        out[0] = SOF.toByte()
        out[1] = (payload.size and 0xFF).toByte()
        out[2] = (payload.size shr 8).toByte()
        payload.copyInto(out, 3)
        out[out.size - 1] = crc8(out, 1, out.size - 1).toByte()
        return out
    }

    /** 解帧结果。[Frame] 带出一帧完整负载，其余为丢弃原因。 */
    sealed interface Result {
        class Frame(val payload: ByteArray) : Result
        data object BadLength : Result
        data object BadCrc : Result
        data object Timeout : Result
    }

    /** 逐字节解帧；非线程安全，只在读线程里用。 */
    class Decoder {
        private var state = SEEK
        private var length = 0
        private var got = 0
        private var lastMs = 0L
        private var payload = ByteArray(0)

        var skippedBytes = 0L
            private set

        fun reset() {
            state = SEEK
            length = 0
            got = 0
        }

        /**
         * 喂一个字节。返回 null 表示还要更多字节。返回 [Result.Timeout] 时，
         * 被丢弃的是这个字节之前的半帧，这个字节本身已按新帧头处理。
         */
        fun feed(byte: Int, nowMs: Long): Result? {
            var result: Result? = null
            if (state != SEEK && nowMs - lastMs > GAP_MS) {
                reset()
                result = Result.Timeout
            }
            lastMs = nowMs
            val value = byte and 0xFF
            when (state) {
                SEEK -> if (value == SOF) state = LEN0 else skippedBytes++
                LEN0 -> {
                    length = value
                    state = LEN1
                }
                LEN1 -> {
                    length = length or (value shl 8)
                    if (length == 0 || length > MAX_PAYLOAD) {
                        reset()
                        return Result.BadLength
                    }
                    payload = ByteArray(length)
                    got = 0
                    state = DATA
                }
                DATA -> {
                    payload[got++] = value.toByte()
                    if (got == length) state = CRC
                }
                CRC -> {
                    state = SEEK
                    val header = byteArrayOf((length and 0xFF).toByte(), (length shr 8).toByte())
                    val crc = crc8(payload, seed = crc8(header))
                    return if (crc == value) Result.Frame(payload) else Result.BadCrc
                }
            }
            return result
        }

        private companion object {
            const val SEEK = 0
            const val LEN0 = 1
            const val LEN1 = 2
            const val DATA = 3
            const val CRC = 4
        }
    }
}
