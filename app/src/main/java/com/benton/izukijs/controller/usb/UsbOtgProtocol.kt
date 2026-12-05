package com.benton.izukijs.controller.usb

import kotlin.math.roundToInt

internal object UsbOtgProtocol {
    private const val AXIS_MAX = 32767

    fun hello(nonce: String): ByteArray = "IZUKI-HELLO $nonce\n".toByteArray(Charsets.US_ASCII)

    fun tap(nonce: String, x: Int, y: Int): ByteArray =
        "IZUKI-TAP $nonce ${x.toString(16).padStart(4, '0')} ${y.toString(16).padStart(4, '0')}\n"
            .toByteArray(Charsets.US_ASCII)

    fun axis(pixel: Double, size: Int): Int? {
        if (size < 2 || !pixel.isFinite() || pixel < 0.0 || pixel >= size) return null
        return (pixel * AXIS_MAX / (size - 1)).roundToInt().coerceAtMost(AXIS_MAX)
    }

    enum class Reply { READY, SENT, FAILED }

    class Reader(private val nonce: String) {
        private val line = StringBuilder()
        private var overflow = false

        fun offer(value: Int): Reply? {
            if (value != '\n'.code) {
                if (line.length < 64 && value in 32..126) line.append(value.toChar()) else overflow = true
                return null
            }
            val reply = if (overflow) null else when (line.toString()) {
                "IZUKI-READY $nonce" -> Reply.READY
                "IZUKI-TAP-SENT $nonce" -> Reply.SENT
                "IZUKI-TAP-FAILED $nonce" -> Reply.FAILED
                else -> null
            }
            line.setLength(0)
            overflow = false
            return reply
        }
    }
}
