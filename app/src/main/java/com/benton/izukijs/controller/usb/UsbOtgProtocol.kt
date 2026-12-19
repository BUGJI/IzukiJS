package com.benton.izukijs.controller.usb

import kotlin.math.roundToInt

/**
 * USB OTG 板端 ASCII 行协议；与 `firmware/usb_otg_hid/izuki_otg_core.h` 一一对应。
 *
 * v1 只有 `IZUKI-TAP`；v2 在 HELLO 回执的 `IZUKI-READY` 之前多发一行 `IZUKI-CAPS`，
 * 声明 `DOWN` / `MOVE` / `UP`。v1 App 会忽略这行未知回执，因此新固件对旧 App 兼容；
 * 新 App 收不到 CAPS 时按 v1 处理，只用 TAP。
 *
 * 固件 1.1.0 起有只读的 `IZUKI-STATUS`；1.2.0 起 INFO 行带 `hold=<上限>`，`IZUKI-TAP` 可多带
 * 一个按住时长，由板子计时。两者都不在 CAPS 里声明：CAPS 行已接近板端 64 字节发送缓冲。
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

    /** 板端计时的长按：按住 [holdMs] 后抬起，范围 [HOLD_MIN_MS]..[HOLD_LIMIT_MS]（板端上限另由 INFO 给出）。 */
    fun tap(nonce: String, x: Int, y: Int, holdMs: Int): ByteArray {
        require(holdMs in HOLD_MIN_MS..HOLD_LIMIT_MS) { "hold" }
        val frame = command(Verb.TAP, nonce, x, y).decodeToString().trimEnd('\n')
        return "$frame ${hex4(holdMs)}\n".toByteArray(Charsets.US_ASCII)
    }

    fun status(nonce: String): ByteArray {
        require(nonce.length == 16 && nonce.all { it in '0'..'9' || it in 'a'..'f' }) { "nonce" }
        return "IZUKI-STATUS $nonce\n".toByteArray(Charsets.US_ASCII)
    }

    /** 板端计时长按的最短时长，与普通 TAP 的 20 ms 相同。 */
    const val HOLD_MIN_MS = 20

    /** 4 位十六进制能表达的上限；实际可用上限以板端 INFO 的 `hold=` 为准（1.2.0 为 3000）。 */
    const val HOLD_LIMIT_MS = 0xffff

    /** 等板端计时长按回执的额外时间，与其他命令的等待时间相同。 */
    const val REPLY_TIMEOUT_MS = 700L

    /** 该长按是否交给板端计时：板端声明了上限，且时长在 [HOLD_MIN_MS]..上限之内。 */
    fun useBoardHold(durationMs: Long, holdMaxMs: Int?): Boolean =
        holdMaxMs != null && durationMs in HOLD_MIN_MS.toLong()..holdMaxMs.toLong()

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

    /**
     * 解析 INFO 行的 `hold=<4 位十六进制>`：板端计时长按的上限毫秒数。
     * 没有这个键（1.2.0 之前的固件）或格式不对返回 null，App 照旧用 DOWN / MOVE / UP。
     */
    fun parseHoldMax(line: String, nonce: String): Int? {
        val parts = line.split(' ')
        if (parts.size < 3 || parts[0] != "IZUKI-INFO" || parts[1] != nonce) return null
        val text = parts.drop(2).firstOrNull { it.startsWith("hold=") }?.removePrefix("hold=") ?: return null
        if (text.length != 4 || !text.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return text.toInt(16).takeIf { it >= HOLD_MIN_MS }
    }

    /** 板端 STATUS 回报的阶段与计数，见 `izuki_otg_core.h` 的 `IZUKI-STATE`。 */
    data class BoardState(val phase: Int, val reports: Long, val failed: Int, val watchdog: Int, val dropped: Int) {
        /** 写进运行日志的一行。 */
        fun describe(): String =
            "阶段 $phase（${PHASE_NAMES.getOrElse(phase) { "未知" }}），已送达报告 $reports，" +
                "失败 $failed，看门狗抬起 $watchdog，丢弃输入 $dropped"

        private companion object {
            val PHASE_NAMES = listOf(
                "空闲", "点击按下中", "点击按住", "点击抬起中", "按下中", "按住", "移动中", "抬起中", "待释放", "释放中",
            )
        }
    }

    /** 解析 `IZUKI-STATE <nonce> <p> <r8> <f4> <w4> <d4>`；字段数、宽度或十六进制不对返回 null。 */
    fun parseState(line: String, nonce: String): BoardState? {
        val parts = line.split(' ')
        if (parts.size < 7 || parts[0] != "IZUKI-STATE" || parts[1] != nonce) return null
        val widths = listOf(1, 8, 4, 4, 4)
        val values = parts.subList(2, 7).zip(widths).map { (text, width) ->
            if (text.length != width || !text.all { it in '0'..'9' || it in 'a'..'f' }) return null
            text.toLong(16)
        }
        return BoardState(values[0].toInt(), values[1], values[2].toInt(), values[3].toInt(), values[4].toInt())
    }

    /** STATUS 从固件 1.1.0 起才有；更老的固件不回复，发了只会白等。 */
    fun supportsStatus(firmwareVersion: String?): Boolean {
        val parts = firmwareVersion?.split('.')?.map { it.toIntOrNull() ?: return false } ?: return false
        if (parts.size < 2) return false
        return parts[0] > 1 || (parts[0] == 1 && parts[1] >= 1)
    }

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

    enum class Reply { READY, SENT, FAILED, STATE }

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

        /** INFO 行的 `hold=`：板端计时长按的上限；1.2.0 之前的固件为 null。 */
        var holdMaxMs: Int? = null
            private set

        /** 本次 [nonce] 的 STATUS 回报（[Reply.STATE]）。 */
        var state: BoardState? = null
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
                else -> when {
                    text.startsWith("IZUKI-STATE ") -> parseState(text, nonce)?.let {
                        state = it
                        Reply.STATE
                    }
                    else -> {
                        if (text.startsWith("IZUKI-CAPS ")) parseCaps(text, nonce)?.let { caps = it }
                        if (text.startsWith("IZUKI-INFO ")) {
                            parseFirmwareVersion(text, nonce)?.let { firmwareVersion = it }
                            parseHoldMax(text, nonce)?.let { holdMaxMs = it }
                        }
                        null
                    }
                }
            }
            line.setLength(0)
            overflow = false
            return reply
        }
    }
}
