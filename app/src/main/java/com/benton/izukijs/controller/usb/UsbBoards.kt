package com.benton.izukijs.controller.usb

import com.benton.izukijs.controller.hid.HidController
import com.benton.izukijs.controller.hid.UsbHidLink
import com.benton.izukijs.controller.hid.UsbHidStatus
import com.benton.izukijs.core.log.LogBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** 当前连着的 USB 板用的是哪种固件。 */
enum class UsbBoardKind {
    /** 老 OTG 固件（`303a:4003`，ASCII 协议）：点击、长按、滑动。 */
    OTG,

    /** 通用 HID 固件（IzukiJS_USB，`303a:4004`，蓝牙协议 v3）：点击、长按、滑动、手势、按键、文字。 */
    HID,
}

/**
 * 「USB HID」唯一入口：两种固件的板子都在这里连，连上哪块就用哪块。
 *
 * - 插的是通用 HID 固件就连 [hid]，否则连老 OTG 固件 [otg]；
 * - 脚本输入：板子连着时走 USB，失败返回 false，不回退其他后端（见 InputApi）；
 * - 状态沿用 [UsbOtgStatus]，界面只需一套展示。
 */
class UsbBoards(
    val otg: UsbOtgManager,
    val hid: UsbHidLink,
    logBus: LogBus,
    scope: CoroutineScope,
) {
    /** 通用 HID 固件板子的输入后端：与蓝牙板共用同一套命令生成逻辑，只是链路换成 USB。 */
    private val hidController = HidController(hid, logBus)

    val status: StateFlow<UsbOtgStatus> =
        combine(otg.status, hid.status, hid.hidReady, hid.touchPresent) { otgStatus, hidStatus, hidReady, touch ->
            combinedStatus(otgStatus, hidStatus, hidReady && touch)
        }.stateIn(scope, SharingStarted.Eagerly, otg.status.value)

    val kind: StateFlow<UsbBoardKind?> =
        combine(otg.status, hid.status) { otgStatus, hidStatus -> boardKind(otgStatus, hidStatus) }
            .stateIn(scope, SharingStarted.Eagerly, null)

    val firmwareVersion: StateFlow<String?> =
        combine(kind, otg.firmwareVersion, hid.firmwareVersion) { k, otgVersion, hidVersion ->
            if (k == UsbBoardKind.HID) hidVersion else otgVersion
        }.stateIn(scope, SharingStarted.Eagerly, null)

    /** 插着通用 HID 固件的板子就连它，否则按老 OTG 固件找板子。 */
    fun connect() {
        if (hid.boardCount() > 0) hid.connect() else otg.connect()
    }

    fun disconnect() {
        hid.disconnect()
        otg.disconnect()
    }

    /** 通用 HID 固件的板子已连上且手机已出现它的触摸设备时，返回它的输入后端。 */
    fun activeHid(): HidController? = hidController.takeIf { hid.isReady }

    /** 老 OTG 固件的板子已连上。 */
    fun otgConnected(): Boolean = otg.status.value == UsbOtgStatus.READY

    /** 有任一 USB 板连上：脚本输入此时走 USB。 */
    fun connected(): Boolean = activeHid() != null || otgConnected()

    internal companion object {
        /**
         * 两块板子的状态合成一个：连上的优先；通用固件正在授权 / 连接 / 出错时显示它的；
         * 都没插时显示老 OTG 管理器的（它负责判断「不支持 USB 主机」「插了多块」）。
         */
        fun combinedStatus(otg: UsbOtgStatus, hid: UsbHidStatus, hidUsable: Boolean): UsbOtgStatus = when {
            hid == UsbHidStatus.READY -> if (hidUsable) UsbOtgStatus.READY else UsbOtgStatus.CONNECTING
            otg == UsbOtgStatus.READY -> UsbOtgStatus.READY
            hid == UsbHidStatus.PERMISSION_PENDING -> UsbOtgStatus.PERMISSION_PENDING
            hid == UsbHidStatus.CONNECTING -> UsbOtgStatus.CONNECTING
            hid == UsbHidStatus.ERROR -> UsbOtgStatus.ERROR
            hid == UsbHidStatus.PERMISSION_REQUIRED && otg == UsbOtgStatus.DISCONNECTED -> UsbOtgStatus.PERMISSION_REQUIRED
            else -> otg
        }

        fun boardKind(otg: UsbOtgStatus, hid: UsbHidStatus): UsbBoardKind? = when {
            hid != UsbHidStatus.DISCONNECTED && hid != UsbHidStatus.UNSUPPORTED -> UsbBoardKind.HID
            otg != UsbOtgStatus.DISCONNECTED && otg != UsbOtgStatus.UNSUPPORTED -> UsbBoardKind.OTG
            else -> null
        }
    }
}
