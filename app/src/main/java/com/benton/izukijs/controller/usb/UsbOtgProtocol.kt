package com.benton.izukijs.controller.usb

import kotlin.math.roundToInt

/**
 * USB OTG 板端 ASCII 行协议；与 `firmware/usb_otg_hid/izuki_otg_core.h` 一一对应。
 *
 * v1 只有 `IZUKI-TAP`；v2 在 HELLO 回执的 `IZUKI-READY` 之前多发一行 `IZUKI-CAPS`，
 * 声明 `DOWN` / `MOVE` / `UP`。v1 App 会忽略这行未知回执，因此新固件对旧 App 兼容；
 * 新 App 收不到 CAPS 时按 v1 处理，只用 TAP。
 */
internal object UsbOtgProtocol {
    const val AXIS_MAX = 32767
    /** 留足余量：CAPS 行随固件新增动词变长，超长行会被整行丢弃并退回 v1。 */
    private const val MAX_LINE = 160

    enum class Verb(val wire: String, val hasCoordinates: Boolean) {
        TAP("TAP", true),
        DOWN("DOWN", true),
        MOVE("MOVE", true),
        UP("UP", false),
    }

    /** 板端声明的协议版本与动词；收不到 CAPS 行时为 [LEGACY]。 */
    data class Caps(val version: Int, val verbs: Set<Verb>) {
        /** 是否可用 DOWN / MOVE / UP 表达滑动与长按。 */
        val supportsContact: Boolean
            get() = version >= 2 && verbs.containsAll(listOf(Verb.DOWN, Verb.MOVE, Verb.UP))

        companion object {
            val LEGACY = Caps(1, setOf(Verb.TAP))
        }
    }

    fun hello(nonce: String): ByteArray = "IZUKI-HELLO $nonce\n".toByteArray(Charsets.US_ASCII)

    fun tap(nonce: String, x: Int, y: Int): ByteArray = command(Verb.TAP, nonce, x, y)

    fun down(nonce: String, x: Int, y: Int): ByteArray = command(Verb.DOWN, nonce, x, y)

    fun move(nonce: String, x: Int, y: Int): ByteArray = command(Verb.MOVE, nonce, x, y)

    fun up(nonce: String): ByteArray = command(Verb.UP, nonce)

    /** 固定宽度小写十六进制；越界坐标在这里拒绝，板端也会再次丢弃。 */
    fun command(verb: Verb, nonce: String, x: Int = 0, y: Int = 0): ByteArray {
        require(nonce.length == 16 && nonce.all { it in '0'..'9' || it in 'a'..'f' }) { "nonce" }
        val text = if (verb.hasCoordinates) {
            require(x in 0..AXIS_MAX && y in 0..AXIS_MAX) { "axis" }
            "IZUKI-${verb.wire} $nonce ${hex4(x)} ${hex4(y)}\n"
        } else {
            "IZUKI-${verb.wire} $nonce\n"
        }
        return text.toByteArray(Charsets.US_ASCII)
    }

    private fun hex4(value: Int) = value.toString(16).padStart(4, '0')

    fun axis(pixel: Double, size: Int): Int? {
        if (size < 2 || !pixel.isFinite() || pixel < 0.0 || pixel >= size) return null
        return (pixel * AXIS_MAX / (size - 1)).roundToInt().coerceAtMost(AXIS_MAX)
    }

    /**
     * 解析 `IZUKI-CAPS <nonce> v<版本> <动词...>`；未知动词忽略以便向前兼容，
     * 版本号或格式不合法返回 null。
     */
    fun parseCaps(line: String, nonce: String): Caps? {
        val parts = line.split(' ')
        if (parts.size < 3 || parts[0] != "IZUKI-CAPS" || parts[1] != nonce) return null
        val versionText = parts[2]
        if (versionText.length !in 2..4 || versionText[0] != 'v' || !versionText.drop(1).all { it in '0'..'9' }) return null
        val version = versionText.drop(1).toInt()
        if (version < 1) return null
        val verbs = parts.drop(3).mapNotNull { token -> Verb.entries.firstOrNull { it.wire == token } }.toSet()
        return Caps(version, verbs + Verb.TAP)
    }

    /**
     * 解析 `IZUKI-INFO <nonce> fw=<版本> ...`，返回固件版本（如 `1.0.0`）。
     * 只接受短的数字 / 字母 / 点号版本串，其他键忽略；格式不对返回 null。
     */
    fun parseFirmwareVersion(line: String, nonce: String): String? {
        val parts = line.split(' ')
        if (parts.size < 3 || parts[0] != "IZUKI-INFO" || parts[1] != nonce) return null
        val version = parts.drop(2).firstOrNull { it.startsWith("fw=") }?.removePrefix("fw=") ?: return null
        return version.takeIf { it.length in 1..20 && it.all { c -> c.isLetterOrDigit() || c in ".-+" } }
    }

    enum class Reply { READY, SENT, FAILED }

    /**
     * 按字节拼行并只接受本次 [nonce] 的回执；[verb] 决定匹配 `IZUKI-<verb>-SENT/FAILED`。
     * HELLO 期间出现的 CAPS / INFO 行记入 [caps] / [firmwareVersion]，本身不作为回执返回。
     */
    class Reader(private val nonce: String, private val verb: Verb = Verb.TAP) {
        private val line = StringBuilder()
        private var overflow = false

        var caps: Caps? = null
            private set

        /** 板端上报的固件版本；1.0.0 之前的固件不发 INFO 行，为 null。 */
        var firmwareVersion: String? = null
            private set

        fun offer(value: Int): Reply? {
            if (value != '\n'.code) {
                if (line.length < MAX_LINE && value in 32..126) line.append(value.toChar()) else overflow = true
                return null
            }
            val text = line.toString()
            val reply = if (overflow) null else when (text) {
                "IZUKI-READY $nonce" -> Reply.READY
                "IZUKI-${verb.wire}-SENT $nonce" -> Reply.SENT
                "IZUKI-${verb.wire}-FAILED $nonce" -> Reply.FAILED
                else -> {
                    if (text.startsWith("IZUKI-CAPS ")) parseCaps(text, nonce)?.let { caps = it }
                    if (text.startsWith("IZUKI-INFO ")) parseFirmwareVersion(text, nonce)?.let { firmwareVersion = it }
                    null
                }
            }
            line.setLength(0)
            overflow = false
            return reply
        }
    }
}
