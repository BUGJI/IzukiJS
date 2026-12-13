package com.benton.izukijs.runtime.api

import android.os.Build
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.DeviceController
import com.benton.izukijs.controller.GesturePoint
import com.benton.izukijs.controller.GestureStroke
import com.benton.izukijs.controller.ImeStateProbe
import com.benton.izukijs.controller.TextInputMethod
import com.benton.izukijs.controller.record.RecordingSuppression
import com.benton.izukijs.controller.usb.UsbBoards
import com.benton.izukijs.controller.usb.UsbOtgManager
import com.benton.izukijs.controller.usb.UsbOtgMotionResult
import com.benton.izukijs.developer.DeveloperTuning
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.runtime.VolumeKeyQuickStop
import com.benton.izukijs.core.overlay.OverlayCoordinator
import com.benton.izukijs.virtualscreen.VirtualScreenManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * 输入 API：click / swipe / gesture / press / back / home / recents / input。
 * 通过能力选择背后的控制模式，脚本层无需关心底层是无障碍、Shizuku 还是 HID。
 *
 * 每个指令都会以 DEBUG 级别写入 [logBus]，便于在「日志」页回溯脚本实际发出的操作。
 */
class InputApi(
    private val controllers: ControllerManager,
    private val logBus: LogBus,
    private val virtualScreen: VirtualScreenManager? = null,
    /** 「USB HID」入口（老 OTG 固件 / 通用 HID 固件）。连上哪块板子，脚本输入就走哪块。 */
    private val usbBoards: UsbBoards? = null,
) {

    private val usbOtg: UsbOtgManager? get() = usbBoards?.otg

    /**
     * 通用 HID 固件的 USB 板连着时，这次输入交给它：点击、长按、滑动、手势、按键、文字都走 USB，
     * 失败返回 false，不回退其他后端。USB 板只能触摸主屏：虚拟屏是目标时普通输入仍走虚拟屏注入，
     * 显式 `target=main`（[mainTarget]）才不受虚拟屏影响。
     */
    private fun usbHid(mainTarget: Boolean = false): DeviceController? =
        if (mainTarget || controllers.targetDisplayId == null) usbBoards?.activeHid() else null

    /** USB HID 板执行一次输入并记日志；不回退其他后端。 */
    private fun usbHidInput(label: String, block: () -> Boolean): Boolean {
        val ok = OverlayCoordinator.withoutOverlay(block)
        logBus.debug("$label → USB HID ${if (ok) "✓" else "✗（不回退其他后端）"}")
        return ok
    }

    private fun gestureController(): DeviceController? =
        controllers.controllerFor(Capability.GESTURE)

    /**
     * 触摸注入前先隐藏悬浮层，避免点击落在悬浮条上而非目标应用。
     *
     * 输入打到虚拟屏时不会与主屏悬浮窗重叠，直接执行，避免无谓闪烁。
     */
    private fun <T> withoutOverlayOnMainDisplay(block: () -> T): T =
        if (controllers.targetDisplayId != null) block() else OverlayCoordinator.withoutOverlay(block)

    /**
     * 当前脚本线程的「已请求停止」判断，由 [bindExitCheck] 在脚本线程绑定。
     * 本对象由脚本与 MCP 共享，按线程隔离，避免某次脚本的停止标记误伤 MCP 调用。
     */
    private val runExitCheck = ThreadLocal<() -> Boolean>()

    /** 在脚本线程上调用：之后该线程发起的 USB 长按 / 滑动会在脚本停止时中途取消并抬起。 */
    internal fun bindExitCheck(check: () -> Boolean) {
        runExitCheck.set(check)
    }

    /** 连续 back 次数；虚拟屏没有 launcher，连续返回后可能停在空白页，用于给出提示。 */
    private var consecutiveBacks = 0

    /**
     * 清空跨 run 的输入统计。
     *
     * [InputApi] 由脚本与 MCP 共享，不能把上一个脚本的连续返回次数带进下一次运行。
     */
    internal fun resetRunState() {
        consecutiveBacks = 0
    }

    @JavascriptInterface
    fun click(x: Double, y: Double): Boolean {
        consecutiveBacks = 0
        usbHid()?.let { hid ->
            return usbHidInput("点击 (${x.toInt()}, ${y.toInt()})") { hid.click(x.toFloat(), y.toFloat()) }
        }
        if (usbRouted(mainTarget = false)) return usbClick(x, y, mainTarget = false)
        val controller = gestureController()
        val ok = controller?.let {
            withoutOverlayOnMainDisplay { it.click(x.toFloat(), y.toFloat()) }
        } ?: false
        logBus.debug("点击 (${x.toInt()}, ${y.toInt()})${controller.resultTag(ok)}")
        return ok
    }

    /** 显式点击主屏；用于虚拟屏目标激活时的 `target=main`。 */
    fun clickOnMainDisplay(x: Double, y: Double): Boolean {
        consecutiveBacks = 0
        usbHid(mainTarget = true)?.let { hid ->
            return usbHidInput("点击主屏 (${x.toInt()}, ${y.toInt()})") { hid.click(x.toFloat(), y.toFloat()) }
        }
        if (usbRouted(mainTarget = true)) return usbClick(x, y, mainTarget = true)
        val controller = mainDisplayController()
        val ok = controller?.let {
            OverlayCoordinator.withoutOverlay { injectOnMainDisplay(it, x.toFloat(), y.toFloat()) }
        } ?: false
        logBus.debug("点击主屏 (${x.toInt()}, ${y.toInt()})${controller.resultTag(ok)}")
        return ok
    }

    /**
     * 老 OTG 固件的 USB 板连着时，点击 / 长按 / 滑动交给它（手势、按键、文字它做不了，走原有后端）。
     * USB 板只能触摸主屏：虚拟屏是目标时普通输入仍走原有的虚拟屏注入；显式 `target=main`
     * （[mainTarget]）才不受虚拟屏影响。
     */
    private fun usbRouted(mainTarget: Boolean): Boolean =
        usbBoards?.otgConnected() == true && (mainTarget || controllers.targetDisplayId == null)

    /** USB 板连着且现在能执行输入（脚本 `permissions.usbOtg()`）。 */
    internal fun isUsbOtgReady(): Boolean = usbHid() != null || usbReady(mainTarget = false)

    /** 有 USB 板连着：此时主屏点击 / 长按 / 滑动只走 USB（`permissions.canControl()` 只看 USB 板）。 */
    internal fun isUsbOnly(): Boolean = usbBoards?.connected() == true

    private fun usbReady(mainTarget: Boolean): Boolean = usbRouted(mainTarget) && usbOtg?.canTap() == true

    /** 发送过程中持续成立的条件：仍选中 USB 路由，且当前脚本未请求停止。 */
    private fun usbStillSelected(mainTarget: Boolean): () -> Boolean {
        val exitCheck = runExitCheck.get()
        return { usbRouted(mainTarget) && exitCheck?.invoke() != true }
    }

    private fun usbClick(x: Double, y: Double, mainTarget: Boolean): Boolean {
        val ok = if (usbReady(mainTarget)) {
            val stillSelected = usbStillSelected(mainTarget)
            OverlayCoordinator.withoutOverlay {
                usbOtg?.tap(x, y, stillSelected) == true
            }
        } else false
        logBus.debug(if (ok) "USB HID 点击：板端已发送" else "USB HID 点击：未确认发送，不回退其他后端")
        return ok
    }

    /**
     * 「仅 USB OTG」开启时的长按 / 滑动：需要声明 DOWN / MOVE / UP 的 v2 固件。
     * 旧固件、未就绪或失败都返回 false，不用点击模拟，也不回退其他后端。
     */
    private fun usbMotion(
        label: String,
        mainTarget: Boolean,
        durationMillis: Double,
        send: (UsbOtgManager, Long, () -> Boolean) -> UsbOtgMotionResult,
    ): Boolean {
        val manager = usbOtg
        val result = when {
            !durationMillis.isFinite() || durationMillis < 0 -> UsbOtgMotionResult.INVALID
            manager == null || !usbReady(mainTarget) -> UsbOtgMotionResult.NOT_READY
            else -> {
                val stillSelected = usbStillSelected(mainTarget)
                OverlayCoordinator.withoutOverlay {
                    send(manager, durationMillis.toLong(), stillSelected)
                }
            }
        }
        when (result) {
            UsbOtgMotionResult.SENT -> logBus.debug("USB HID $label：板端已发送")
            UsbOtgMotionResult.UNSUPPORTED_FIRMWARE ->
                logBus.warn("USB HID $label：板端固件只支持点击（缺少协议 v2 的 DOWN/MOVE/UP），请更新固件；不回退其他后端")
            UsbOtgMotionResult.INVALID ->
                logBus.warn("USB HID $label：坐标越界或时长无效（0~60000 ms），未发送")
            UsbOtgMotionResult.BUSY -> logBus.debug("USB HID $label：另一条 USB 指令执行中，未发送")
            UsbOtgMotionResult.NOT_READY -> logBus.debug("USB HID $label：USB 未就绪或非默认竖屏主屏，不回退其他后端")
            UsbOtgMotionResult.FAILED -> logBus.debug("USB HID $label：未确认完成或已被停止，已尝试抬起，不回退其他后端")
        }
        return result == UsbOtgMotionResult.SENT
    }

    @JavascriptInterface
    fun longClick(x: Double, y: Double, durationMillis: Double): Boolean {
        consecutiveBacks = 0
        usbHid()?.let { hid ->
            return usbHidInput("长按 (${x.toInt()}, ${y.toInt()}) ${durationMillis.toLong()}ms") {
                hid.longClick(x.toFloat(), y.toFloat(), durationMillis.toLong())
            }
        }
        if (usbRouted(mainTarget = false)) {
            return usbMotion("长按", false, durationMillis) { usb, ms, selected -> usb.press(x, y, ms, selected) }
        }
        val controller = gestureController()
        val ok = controller?.let {
            withoutOverlayOnMainDisplay {
                it.longClick(x.toFloat(), y.toFloat(), durationMillis.toLong())
            }
        } ?: false
        logBus.debug(
            "长按 (${x.toInt()}, ${y.toInt()}) ${durationMillis.toLong()}ms${controller.resultTag(ok)}",
        )
        return ok
    }

    /** 显式长按主屏；用于虚拟屏目标激活时的 `target=main`。 */
    fun longClickOnMainDisplay(x: Double, y: Double, durationMillis: Double): Boolean {
        consecutiveBacks = 0
        usbHid(mainTarget = true)?.let { hid ->
            return usbHidInput("长按主屏 (${x.toInt()}, ${y.toInt()}) ${durationMillis.toLong()}ms") {
                hid.longClick(x.toFloat(), y.toFloat(), durationMillis.toLong())
            }
        }
        if (usbRouted(mainTarget = true)) {
            return usbMotion("长按", true, durationMillis) { usb, ms, selected -> usb.press(x, y, ms, selected) }
        }
        val controller = mainDisplayController()
        val ok = controller?.let {
            OverlayCoordinator.withoutOverlay {
                injectOnMainDisplay(it, x.toFloat(), y.toFloat(), durationMillis.toLong())
            }
        } ?: false
        logBus.debug(
            "长按主屏 (${x.toInt()}, ${y.toInt()}) ${durationMillis.toLong()}ms" +
                controller.resultTag(ok),
        )
        return ok
    }

    /**
     * 主屏输入后端：走主屏专用查询，忽略「虚拟屏 display 定向」过滤。
     *
     * 虚拟屏激活时不能用 `controllerFor(GESTURE)`：它只保留 `supportsDisplayTarget()`
     * 的后端；但无障碍 / HID 的输入本来就落在主屏，只是不能定向到任意 display。
     */
    private fun mainDisplayController(): DeviceController? =
        controllers.controllerForMain(Capability.GESTURE)

    @JavascriptInterface
    fun swipe(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        durationMillis: Double,
    ): Boolean {
        consecutiveBacks = 0
        usbHid()?.let { hid ->
            return usbHidInput(
                "滑动 (${x1.toInt()}, ${y1.toInt()})→(${x2.toInt()}, ${y2.toInt()}) ${durationMillis.toLong()}ms",
            ) { hid.swipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), durationMillis.toLong()) }
        }
        if (usbRouted(mainTarget = false)) {
            return usbMotion("滑动", false, durationMillis) { usb, ms, selected -> usb.swipe(x1, y1, x2, y2, ms, selected) }
        }
        val controller = gestureController()
        val ok = controller?.let {
            withoutOverlayOnMainDisplay {
                it.swipe(
                    x1.toFloat(),
                    y1.toFloat(),
                    x2.toFloat(),
                    y2.toFloat(),
                    durationMillis.toLong(),
                )
            }
        } ?: false
        logBus.debug(
            "滑动 (${x1.toInt()}, ${y1.toInt()})→(${x2.toInt()}, ${y2.toInt()}) " +
                "${durationMillis.toLong()}ms${controller.resultTag(ok)}",
        )
        return ok
    }

    /**
     * 复杂手势轨迹（曲线 / 多段 / 多指 / 按住停顿）。
     *
     * QuickJS 无法直接传对象数组，prelude 中把 JS 数组 `JSON.stringify` 后经 [gestureRaw] 传入。
     * 无障碍与 v2 及以上固件的蓝牙 HID 支持带时间戳的完整轨迹；Shizuku / Root 无法表达
     * 曲线与中间点，会降级执行：每个笔画的连续移动段合并为一次 [DeviceController.swipe]，
     * 同点段按点击 / 长按下发。降级会丢失轨迹信息时用 warn 提示。
     */
    @JavascriptInterface
    fun gestureRaw(strokesJson: String): Boolean {
        val strokes = parseStrokes(strokesJson)
        if (strokes == null) {
            logBus.warn("gesture 解析失败，原始数据：${strokesJson.preview(GESTURE_JSON_PREVIEW)}")
            return false
        }
        if (strokes.isEmpty()) {
            logBus.warn("gesture 无有效轨迹点，原始数据：${strokesJson.preview(GESTURE_JSON_PREVIEW)}")
            return false
        }
        val summary = "手势 ${strokes.size} 段 / ${strokes.sumOf { it.points.size }} 点" +
            " [起点 ${strokes.first().points.first().let { "(${it.x.toInt()}, ${it.y.toInt()})" }}]"
        usbHid()?.let { hid ->
            return usbHidInput(summary) { hid.gesture(strokes) }
        }
        // 先尊重能力协商结果（例如把「手势」固定到 HID / 无障碍）；只要它支持复杂
        // 轨迹就直接执行。否则找其它支持复杂轨迹的后端兜底，避免曲线与停顿被降级
        // 成分段直线而失真。
        val preferred = gestureController()
        val capable = gestureCapableController(preferred)
        val executed = withoutOverlayOnMainDisplay {
            if (preferred != null && preferred.supportsGesture() && preferred.gesture(strokes)) {
                logBus.debug("$summary${preferred.resultTag(true)}")
                true
            } else if (capable != null && capable.gesture(strokes)) {
                logBus.debug("$summary${capable.resultTag(true)}")
                true
            } else {
                false
            }
        }
        if (executed) return true
        // 全部失败，才退回能力协商选出的后端做降级执行。
        val fallback = preferred ?: capable ?: run {
            logBus.debug("$summary → 无可用后端 ✗")
            return false
        }
        val result = withoutOverlayOnMainDisplay { applyGestureFallback(fallback, strokes) }
        val operations = "滑动 ${result.swipes} 次 / 点击 ${result.taps} 次 / 长按 ${result.holds} 次"
        if (result.droppedPoints > 0 || strokes.size > 1) {
            logBus.warn(
                "$summary 降级执行：${strokes.sumOf { it.points.size }} 个点变为 $operations，" +
                    "中间点 / 曲线 / 多指同时性已丢失（该后端无法表达）；" +
                    "只需一次直线滑动请直接用 swipe()${fallback.resultTag(result.ok)}",
            )
        } else {
            logBus.debug("$summary 降级执行：$operations${fallback.resultTag(result.ok)}")
        }
        return result.ok
    }

    private fun gestureCapableController(exclude: DeviceController?): DeviceController? {
        val targetDisplay = controllers.targetDisplayId
        return controllers.all().firstOrNull {
            it !== exclude &&
                !controllers.isDisabled(it.mode) &&
                it.isReady() &&
                it.supportsGesture() &&
                (targetDisplay == null || it.supportsDisplayTarget())
        }
    }

    // ---- 轨迹解析 ----

    private fun parseStrokes(json: String): List<GestureStroke>? = runCatching {
        val root = JSONArray(json)
        if (root.length() == 0) return emptyList()
        if (isPoint(root.opt(0))) {
            // 单指单笔画简写：直接传点数组
            listOfNotNull(parseStroke(root))
        } else {
            (0 until root.length()).mapNotNull { i ->
                (root.opt(i) as? JSONArray)?.let { parseStroke(it) }
            }
        }
    }.getOrNull()

    private fun parseStroke(array: JSONArray): GestureStroke? {
        val points = ArrayList<GesturePoint>(array.length())
        var autoTime = 0L
        for (i in 0 until array.length()) {
            val point = parsePoint(array.opt(i), autoTime) ?: continue
            points.add(point)
            autoTime = point.timeMs + DeveloperTuning.current.inputDefaultStepMs.toLong()
        }
        return if (points.isEmpty()) null else GestureStroke(points)
    }

    private fun parsePoint(value: Any?, autoTime: Long): GesturePoint? {
        val xRaw: Any?
        val yRaw: Any?
        val timeRaw: Any?
        when (value) {
            is JSONObject -> {
                if (!value.has("x") || !value.has("y")) {
                    logBus.warn("gesture 点缺少 x/y：$value")
                    return null
                }
                xRaw = value.opt("x")
                yRaw = value.opt("y")
                timeRaw = when {
                    value.has("t") -> value.opt("t")
                    value.has("timeMs") -> value.opt("timeMs")
                    else -> null
                }
            }
            is JSONArray -> {
                if (value.length() < 2) {
                    logBus.warn("gesture 点数组元素不足：$value")
                    return null
                }
                xRaw = value.opt(0)
                yRaw = value.opt(1)
                timeRaw = if (value.length() >= 3) value.opt(2) else null
            }
            else -> {
                logBus.warn("gesture 点格式无法识别：$value")
                return null
            }
        }
        // JSON.stringify 会把 undefined / NaN 写成 null；此时坐标必须是 null 而不是被静默当成 0。
        val x = xRaw.toCoordinate()
        val y = yRaw.toCoordinate()
        if (x == null || y == null) {
            logBus.warn(
                "gesture 坐标无效（x=${xRaw ?: "null"}, y=${yRaw ?: "null"}）已跳过该点，" +
                    "请检查变量是否未定义或非数字",
            )
            return null
        }
        val explicitTime = timeRaw.toCoordinate()?.toLong()
        return GesturePoint(x.toFloat(), y.toFloat(), explicitTime ?: autoTime)
    }

    /** 数字或可解析为数字的字符串 → Double；null / NaN / Infinity / 其它 → null。 */
    private fun Any?.toCoordinate(): Double? {
        val value = when (this) {
            is Number -> toDouble()
            is String -> toDoubleOrNull()
            else -> null
        }
        return value?.takeIf { it.isFinite() }
    }

    /** 点可写成 `{x,y,t}` 或 `[x,y,t]`；其余形态视为「笔画」。 */
    private fun isPoint(value: Any?): Boolean = when (value) {
        is JSONObject -> value.has("x") && value.has("y")
        is JSONArray -> value.length() >= 2 &&
            value.opt(0) is Number &&
            value.opt(1) is Number
        else -> false
    }

    @JavascriptInterface
    fun press(keyCode: Int): Boolean {
        VolumeKeyQuickStop.noteInjectedKey(keyCode)
        if (keyCode == KeyEvent.KEYCODE_HOME && controllers.targetDisplayId != null) {
            logBus.warn("虚拟屏没有 launcher，home 键不会生效；请改用 back 或 app.launch")
            return false
        }
        val controller = usbHid() ?: controllers.controllerFor(Capability.KEY)
        val ok = controller?.pressKey(keyCode) ?: false
        logBus.debug("按键 keyCode=$keyCode${controller.resultTag(ok)}")
        return ok
    }

    @JavascriptInterface
    fun input(text: String): Boolean = input(text, TextInputMethod.AUTO)

    /** 指定输入方式：auto / input / clipboard / broadcast。 */
    @JavascriptInterface
    fun inputWithMethod(text: String, method: String): Boolean =
        input(text, TextInputMethod.from(method))

    /**
     * 结构化输入结果。`verify=true` 时尽量确认焦点与画面是否真的变化：
     * - 无障碍后端可直接读取输入焦点；
     * - 虚拟屏通过输入前后帧比较判断画面是否变化（没有焦点时通常不会变）；
     * - Shell 主屏读不到控件树时 `focused=null`，不臆测成功或失败。
     */
    @JavascriptInterface
    fun inputInfoRaw(text: String, method: String, optionsJson: String): String {
        val options = runCatching {
            if (optionsJson.isBlank()) JSONObject() else JSONObject(optionsJson)
        }.getOrDefault(JSONObject())
        val methodValue = TextInputMethod.from(method)
        val verify = options.optBoolean("verify", false)
        val timeoutMs = options.optInt("timeoutMs", options.optInt("timeout_ms", DEFAULT_VERIFY_TIMEOUT_MS))
            .coerceIn(0, MAX_VERIFY_TIMEOUT_MS)
            .toLong()

        val controller = textController()
        val virtual = virtualScreen?.takeIf { it.isActive() }
        val focused = controller?.hasEditableFocus()
        val beforeSeq = if (verify && virtual != null) virtual.frameSeq() else null
        val before = if (verify && virtual != null) virtual.capture(0L) else null

        val delivered = controller?.inputText(text, methodValue) ?: false

        var screenChanged: Boolean? = null
        var frameSeq: Long? = null
        if (verify && virtual != null) {
            if (delivered) virtual.awaitFrameAfter(beforeSeq ?: 0L, timeoutMs)
            val after = virtual.capture(0L)
            screenChanged = when {
                before == null || after == null -> null
                else -> !before.sameAs(after)
            }
            if (before != null && after != null) {
                after.recycle()
            }
            before?.recycle()
            frameSeq = virtual.frameSeq()
        }

        val ok = delivered && focused != false && screenChanged != false
        val clipboardRestored = controller?.lastClipboardRestored()
        if (focused == false) {
            logBus.warn("输入文本 \"${text.preview()}\"：当前没有可编辑焦点，请先点击输入框")
        } else if (screenChanged == false) {
            logBus.warn("输入文本 \"${text.preview()}\"：输入后画面未变化，可能没有输入焦点")
        }
        logBus.debug(
            "输入文本 \"${text.preview()}\" [${methodValue.name.lowercase()}]" +
                "${controller.resultTag(delivered)}" +
                (focused?.let { " 焦点=${if (it) "有" else "无"}" } ?: "") +
                (screenChanged?.let { " 画面变化=${if (it) "是" else "否"}" } ?: ""),
        )
        return JSONObject().apply {
            put("delivered", delivered)
            put("ok", ok)
            put("focused", focused ?: JSONObject.NULL)
            put("method", methodValue.name.lowercase())
            put("screenChanged", screenChanged ?: JSONObject.NULL)
            frameSeq?.let { put("frameSeq", it) }
            put("clipboardRestored", clipboardRestored ?: JSONObject.NULL)
            if (!delivered) put("message", "输入命令未成功下发")
            else if (focused == false) put("message", "没有输入焦点，请先点击输入框")
            else if (screenChanged == false) put("message", "输入后画面未变化，可能没有输入焦点")
        }.toString()
    }

    private fun input(text: String, method: TextInputMethod): Boolean {
        consecutiveBacks = 0
        val controller = textController()
        val ok = controller?.inputText(text, method) ?: false
        logBus.debug("输入文本 \"${text.preview()}\" [${method.name.lowercase()}]${controller.resultTag(ok)}")
        return ok
    }

    /** 最近一次输入是否走剪贴板、以及原剪贴板是否恢复；null 表示未走剪贴板后端。 */
    fun lastClipboardRestored(): Boolean? =
        textController()?.lastClipboardRestored()

    /** 文字输入后端：通用 HID 固件的 USB 板连着时用它，否则按能力协商。 */
    private fun textController(): DeviceController? = usbHid() ?: controllers.controllerFor(Capability.TEXT)

    /**
     * 收起软键盘并校验结果。
     *
     * ESC 对多数输入框有效，但 Compose / 部分输入法会吞掉该键；此时回退到 back，
     * 再读 `dumpsys input_method` 确认。无法校验（无 Shell 后端 / 输出不可解析）时
     * 返回 false，避免像过去那样「按了就报成功」。
     */
    fun dismissIme(): Boolean {
        if (!press(KeyEvent.KEYCODE_ESCAPE)) return false
        val shownAfterEscape = imeShown() ?: return false
        if (!shownAfterEscape) return true
        if (!back()) return false
        return imeShown()?.let { !it } ?: false
    }

    private fun imeShown(): Boolean? {
        val shell = controllers.controllerFor(Capability.SHELL) ?: return null
        val result = RecordingSuppression.withoutRecording { shell.shell("dumpsys input_method") }
        return ImeStateProbe.isImeShown(result?.stdout)
    }

    @JavascriptInterface
    fun back(): Boolean {
        val ok = globalAction(GLOBAL_BACK, "返回")
        if (ok) {
            consecutiveBacks++
            if (controllers.targetDisplayId != null && consecutiveBacks >= 2) {
                logBus.info("已连续返回 $consecutiveBacks 次：虚拟屏没有 launcher，退到根后会停在空白页")
            }
        }
        return ok
    }

    @JavascriptInterface
    fun home(): Boolean {
        if (controllers.targetDisplayId != null) {
            logBus.warn("虚拟屏没有 launcher，home 键不会生效；请改用 back 或 app.launch")
            return false
        }
        return globalAction(GLOBAL_HOME, "主页")
    }

    @JavascriptInterface
    fun recents(): Boolean = globalAction(GLOBAL_RECENTS, "最近任务")

    /** 展开通知栏。 */
    @JavascriptInterface
    fun notifications(): Boolean = globalAction(GLOBAL_NOTIFICATIONS, "通知栏")

    /** 展开快捷设置。 */
    @JavascriptInterface
    fun quickSettings(): Boolean = globalAction(GLOBAL_QUICK_SETTINGS, "快捷设置")

    /** 打开电源菜单。 */
    @JavascriptInterface
    fun powerDialog(): Boolean = globalAction(GLOBAL_POWER_DIALOG, "电源菜单")

    /** 进入分屏（Android 7+）。 */
    @JavascriptInterface
    fun splitScreen(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return globalAction(GLOBAL_SPLIT_SCREEN, "分屏")
    }

    /** 锁定屏幕（Android 9+，需要无障碍服务）。 */
    @JavascriptInterface
    fun lockScreen(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return globalAction(GLOBAL_LOCK_SCREEN, "锁屏")
    }

    /** 收起通知栏（Android 12+）。 */
    @JavascriptInterface
    fun dismissNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return globalAction(GLOBAL_DISMISS_NOTIFICATION_SHADE, "收起通知栏")
    }

    private fun globalAction(action: Int, label: String): Boolean {
        val controller = controllers.controllerFor(Capability.GLOBAL_ACTION)
        val ok = controller?.globalAction(action) ?: false
        logBus.debug("全局动作 $label${controller.resultTag(ok)}")
        return ok
    }

    private fun DeviceController?.resultTag(ok: Boolean): String {
        val mode: ControlMode? = this?.mode
        val target = when {
            this != null && this === usbBoards?.activeHid() -> "USB HID"
            else -> mode?.displayName ?: "无可用后端"
        }
        return " → $target ${if (ok) "✓" else "✗"}"
    }

    private fun String.preview(max: Int = 80): String =
        if (length <= max) this else take(max) + "…"

    private companion object {
        /** 解析失败时回显原始 JSON 的最大长度。 */
        const val GESTURE_JSON_PREVIEW = 300

        const val GLOBAL_BACK = 1 // AccessibilityService.GLOBAL_ACTION_BACK
        const val GLOBAL_HOME = 2 // AccessibilityService.GLOBAL_ACTION_HOME
        const val GLOBAL_RECENTS = 3 // AccessibilityService.GLOBAL_ACTION_RECENTS
        const val GLOBAL_NOTIFICATIONS = 4
        const val GLOBAL_QUICK_SETTINGS = 5
        const val GLOBAL_POWER_DIALOG = 6
        const val GLOBAL_SPLIT_SCREEN = 7
        const val GLOBAL_LOCK_SCREEN = 8
        const val GLOBAL_DISMISS_NOTIFICATION_SHADE = 12

        /** 输入后等待画面重绘的默认/最大时长。 */
        const val DEFAULT_VERIFY_TIMEOUT_MS = 800
        const val MAX_VERIFY_TIMEOUT_MS = 5_000
    }
}

/**
 * 把点击 / 长按下发到主屏。
 *
 * 能定向 display 的后端（Shizuku / Root / 无线调试）显式传主屏 id；不能定向的
 * 后端（无障碍 / HID）直接走普通点击，它的默认目标就是主屏。
 *
 * 抽成顶层函数以便脱离 Android 做单元测试（与 [applyGestureFallback] 一致）。
 */
internal fun injectOnMainDisplay(
    controller: DeviceController,
    x: Float,
    y: Float,
    durationMs: Long? = null,
    displayId: Int = 0,
): Boolean = if (controller.supportsDisplayTarget()) {
    if (durationMs == null) {
        controller.clickForDisplay(x, y, displayId)
    } else {
        controller.longClickForDisplay(x, y, durationMs, displayId)
    }
} else {
    if (durationMs == null) controller.click(x, y) else controller.longClick(x, y, durationMs)
}

/** 降级执行的手势统计，用于日志告知脚本作者轨迹是否被压缩失真。 */
internal data class GestureFallbackResult(
    val ok: Boolean,
    val swipes: Int,
    val taps: Int,
    val holds: Int,
    /** 连续移动段中被丢弃的中间点数量（曲线 / 折返被拉直）。 */
    val droppedPoints: Int,
)

/**
 * 不支持复杂轨迹的后端（Shizuku / Root / 旧固件 HID）的降级执行。
 *
 * - 连续移动段合并为**一次** [DeviceController.swipe]（起点 → 终点，时长求和）：中间点在
 *   这些后端上无法表达，若逐段下发，一次手势会变成 N-1 次独立 swipe，对分页型 UI 就会
 *   一次滑动翻多页。
 * - 同点段且时长不超过点击上限：视为**点击**，下发一段最短~最长点击时长的同点短按压
 *   （用同点 swipe 而非 longClick，才能控制按压时长；直接 longClick 会被后端抬到长按阈值）。
 * - 同点段且时长更长：视为**按住停顿**，走 [DeviceController.longClick]。
 *
 * 抽成顶层函数以便脱离 Android / JSON 做单元测试。
 */
internal fun applyGestureFallback(
    controller: DeviceController,
    strokes: List<GestureStroke>,
): GestureFallbackResult {
    var sent = false
    var swipes = 0
    var taps = 0
    var holds = 0
    var droppedPoints = 0
    val tapMinMs = DeveloperTuning.current.inputTapMinMs.toLong()
    val tapMaxMs = DeveloperTuning.current.inputTapMaxMs.toLong()
    for (stroke in strokes) {
        val points = stroke.points
        var i = 0
        while (i < points.size - 1) {
            val from = points[i]
            val to = points[i + 1]
            if (from.x != to.x || from.y != to.y) {
                var end = to
                var duration = to.timeMs - from.timeMs
                var j = i + 1
                while (j < points.size - 1) {
                    val nextFrom = points[j]
                    val nextTo = points[j + 1]
                    if (nextFrom.x == nextTo.x && nextFrom.y == nextTo.y) break
                    duration += nextTo.timeMs - nextFrom.timeMs
                    end = nextTo
                    j++
                }
                droppedPoints += (j - i - 1).coerceAtLeast(0)
                val ok = controller.swipe(from.x, from.y, end.x, end.y, duration.coerceAtLeast(1L))
                sent = sent || ok
                swipes++
                i = j
            } else {
                val duration = (to.timeMs - from.timeMs).coerceAtLeast(1L)
                val ok = if (duration <= tapMaxMs) {
                    controller.swipe(
                        from.x,
                        from.y,
                        from.x,
                        from.y,
                        duration.coerceIn(tapMinMs, tapMaxMs),
                    ).also { taps++ }
                } else {
                    controller.longClick(from.x, from.y, duration).also { holds++ }
                }
                sent = sent || ok
                i++
            }
        }
    }
    return GestureFallbackResult(sent, swipes, taps, holds, droppedPoints)
}
