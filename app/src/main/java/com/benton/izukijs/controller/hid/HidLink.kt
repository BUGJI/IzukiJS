package com.benton.izukijs.controller.hid

/**
 * 把协议 v3 控制帧送到 HID 板的一条链路：蓝牙 [HidGattClient] 或 USB [UsbHidLink]。
 *
 * 两种板子执行同一套命令（固件输入层同源），[HidController] 只管生成帧、选链路。
 */
interface HidLink {
    /** 链路可用：已握手，且板子报告 HID 通道就绪。 */
    val isReady: Boolean

    /** 入队一帧控制数据。返回 true 表示已接受（并不代表板子已执行）。 */
    fun send(payload: ByteArray): Boolean

    /** 板子是否支持 CMD_GESTURE（按握手回报的协议版本）。 */
    fun supportsGesture(): Boolean
}
