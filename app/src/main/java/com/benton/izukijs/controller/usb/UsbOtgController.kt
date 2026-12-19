package com.benton.izukijs.controller.usb

import com.benton.izukijs.controller.DeviceController
import com.benton.izukijs.controller.InputCancellation
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode

/** 老 OTG 固件板子能做的触摸操作；[UsbOtgManager] 实现，测试可替换。 */
interface UsbOtgTouch {
    /** 会话有效、主屏是亮着的默认竖屏、手机上有板子的触摸设备。 */
    fun canTap(): Boolean

    fun tap(x: Double, y: Double, stillSelected: () -> Boolean): Boolean

    fun press(x: Double, y: Double, durationMs: Long, stillSelected: () -> Boolean): UsbOtgMotionResult

    fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, durationMs: Long, stillSelected: () -> Boolean): UsbOtgMotionResult
}

/**
 * 「USB HID」控制后端之老 OTG 固件（`303a:4003`，ASCII 协议）：点击、长按、滑动。
 *
 * 每条命令等板端回执（阻塞调用线程，主线程上直接返回失败）。不支持带时间戳的轨迹：
 * `gesture()` 按项目既有规则降级为点击 / 长按 / 滑动。脚本请求停止时（[InputCancellation]），
 * 进行中的滑动和保活方式的长按中途抬起；板子计时的长按由板子按完后自己抬起。
 */
class UsbOtgController(
    private val board: UsbOtgTouch,
    private val logBus: LogBus,
    private val stopRequested: () -> Boolean = InputCancellation::requested,
) : DeviceController {

    override val mode: ControlMode = ControlMode.USB_HID

    override fun isReady(): Boolean = board.canTap()

    override fun capabilities(): Set<Capability> = CAPABILITIES

    override fun click(x: Float, y: Float): Boolean {
        val ok = board.tap(x.toDouble(), y.toDouble(), stillSelected())
        if (!ok) logBus.debug("USB HID 点击：未确认发送（板子无回执、已停止或不在竖屏主屏）")
        return ok
    }

    override fun longClick(x: Float, y: Float, durationMs: Long): Boolean =
        report("长按", durationMs) { board.press(x.toDouble(), y.toDouble(), durationMs, stillSelected()) }

    override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        report("滑动", durationMs) {
            board.swipe(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble(), durationMs, stillSelected())
        }

    /** 发送过程中持续成立的条件：当前脚本未请求停止（会话有效性由板子管理器自己检查）。 */
    private fun stillSelected(): () -> Boolean = { !stopRequested() }

    private fun report(label: String, durationMs: Long, send: () -> UsbOtgMotionResult): Boolean {
        val result = if (durationMs < 0) UsbOtgMotionResult.INVALID else send()
        when (result) {
            UsbOtgMotionResult.SENT -> Unit
            UsbOtgMotionResult.UNSUPPORTED_FIRMWARE ->
                logBus.warn("USB HID $label：板端固件只支持点击（缺少协议 v2 的 DOWN/MOVE/UP），请更新固件")
            UsbOtgMotionResult.INVALID -> logBus.warn("USB HID $label：坐标越界或时长无效（0~60000 ms），未发送")
            UsbOtgMotionResult.BUSY -> logBus.debug("USB HID $label：另一条 USB 指令执行中，未发送")
            UsbOtgMotionResult.NOT_READY -> logBus.debug("USB HID $label：USB 未就绪或不在默认竖屏主屏")
            UsbOtgMotionResult.FAILED -> logBus.debug("USB HID $label：未确认完成或已被停止，已尝试抬起")
        }
        return result == UsbOtgMotionResult.SENT
    }

    internal companion object {
        val CAPABILITIES: Set<Capability> = setOf(Capability.GESTURE, Capability.ABSOLUTE_POINTER)
    }
}
