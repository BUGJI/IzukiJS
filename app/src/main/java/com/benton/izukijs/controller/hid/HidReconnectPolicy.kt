package com.benton.izukijs.controller.hid

/** 蓝牙关闭时暂停自动重连；不清除记忆设备，也不影响 USB 或用户主动连接。 */
internal object HidReconnectPolicy {
    fun canRetry(enabled: Boolean, scanning: Boolean, permitted: Boolean, bluetoothOn: Boolean): Boolean =
        enabled && !scanning && permitted && bluetoothOn
}
