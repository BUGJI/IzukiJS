package com.benton.izukijs.controller.usb

import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.DeviceController
import com.benton.izukijs.controller.hid.HidController
import com.benton.izukijs.controller.hid.UsbHidLink
import com.benton.izukijs.controller.hid.UsbHidStatus
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.model.ControlMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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
 * 「USB HID」入口：两种固件的板子都在这里连，并把连上的那块注册为「USB HID」控制后端
 * （[ControlMode.USB_HID]），和其他后端一样按能力 / 操作优先级 / 注册先后参与选择。
 *
 * - 插的是通用 HID 固件就连 [hid]，否则连老 OTG 固件 [otg]；
 * - 通用 HID 固件：[HidController]（与蓝牙板共用命令生成，链路换成 USB）；老 OTG 固件：[UsbOtgController]；
 * - 状态沿用 [UsbOtgStatus]，界面只需一套展示。
 */
class UsbBoards(
    val otg: UsbOtgManager,
    val hid: UsbHidLink,
    private val controllers: ControllerManager,
    logBus: LogBus,
    scope: CoroutineScope,
) {
    private val hidController = HidController(hid, logBus, ControlMode.USB_HID)
    private val otgController = UsbOtgController(otg, logBus)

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

    init {
        scope.launch {
            combine(otg.status, hid.status, hid.hidReady, hid.touchPresent) { otgStatus, hidStatus, _, _ ->
                registeredController(otgStatus, hidStatus)
            }.collect { target -> updateRegistration(target) }
        }
    }

    /** 插着通用 HID 固件的板子就连它，否则按老 OTG 固件找板子。 */
    fun connect() {
        if (hid.boardCount() > 0) hid.connect() else otg.connect()
    }

    fun disconnect() {
        hid.disconnect()
        otg.disconnect()
    }

    private fun registeredController(otgStatus: UsbOtgStatus, hidStatus: UsbHidStatus): DeviceController? =
        when (registeredKind(otgStatus, hidStatus)) {
            UsbBoardKind.HID -> hidController
            UsbBoardKind.OTG -> otgController
            null -> null
        }

    /**
     * 连上的板子注册为「USB HID」后端；同一个控制器已注册时不重复注册（重复注册会把它挪到
     * 注册顺序末尾，改变「自动」时的先后）。是否可用由控制器的 isReady() 实时判断
     * （通用固件要求手机已出现触摸设备，老固件要求默认竖屏主屏）。
     */
    private fun updateRegistration(target: DeviceController?) {
        val current = controllers.all().firstOrNull { it.mode == ControlMode.USB_HID }
        when {
            target == null -> if (current != null) controllers.unregister(ControlMode.USB_HID)
            current !== target -> controllers.register(target)
        }
        controllers.refresh()
    }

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

        /** 哪块板子该注册为后端：会话已建立（READY）的那块；通用固件优先。 */
        fun registeredKind(otg: UsbOtgStatus, hid: UsbHidStatus): UsbBoardKind? = when {
            hid == UsbHidStatus.READY -> UsbBoardKind.HID
            otg == UsbOtgStatus.READY -> UsbBoardKind.OTG
            else -> null
        }

        fun boardKind(otg: UsbOtgStatus, hid: UsbHidStatus): UsbBoardKind? = when {
            hid != UsbHidStatus.DISCONNECTED && hid != UsbHidStatus.UNSUPPORTED -> UsbBoardKind.HID
            otg != UsbOtgStatus.DISCONNECTED && otg != UsbOtgStatus.UNSUPPORTED -> UsbBoardKind.OTG
            else -> null
        }
    }
}
