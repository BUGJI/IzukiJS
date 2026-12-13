package com.benton.izukijs.controller.usb

import com.benton.izukijs.controller.hid.UsbHidStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class UsbBoardsTest {

    @Test
    fun genericBoardStatusWinsWhileItIsInUse() {
        assertEquals(UsbOtgStatus.READY, UsbBoards.combinedStatus(UsbOtgStatus.DISCONNECTED, UsbHidStatus.READY, hidUsable = true))
        // 握手成功但手机还没出现触摸设备：显示连接中，不算就绪。
        assertEquals(UsbOtgStatus.CONNECTING, UsbBoards.combinedStatus(UsbOtgStatus.DISCONNECTED, UsbHidStatus.READY, hidUsable = false))
        assertEquals(UsbOtgStatus.PERMISSION_PENDING, UsbBoards.combinedStatus(UsbOtgStatus.DISCONNECTED, UsbHidStatus.PERMISSION_PENDING, false))
        assertEquals(UsbOtgStatus.PERMISSION_REQUIRED, UsbBoards.combinedStatus(UsbOtgStatus.DISCONNECTED, UsbHidStatus.PERMISSION_REQUIRED, false))
        assertEquals(UsbOtgStatus.ERROR, UsbBoards.combinedStatus(UsbOtgStatus.DISCONNECTED, UsbHidStatus.ERROR, false))
    }

    @Test
    fun otgBoardStatusShowsWhenNoGenericBoard() {
        assertEquals(UsbOtgStatus.READY, UsbBoards.combinedStatus(UsbOtgStatus.READY, UsbHidStatus.DISCONNECTED, false))
        assertEquals(UsbOtgStatus.PERMISSION_REQUIRED, UsbBoards.combinedStatus(UsbOtgStatus.PERMISSION_REQUIRED, UsbHidStatus.DISCONNECTED, false))
        assertEquals(UsbOtgStatus.UNSUPPORTED, UsbBoards.combinedStatus(UsbOtgStatus.UNSUPPORTED, UsbHidStatus.UNSUPPORTED, false))
        assertEquals(UsbOtgStatus.DISCONNECTED, UsbBoards.combinedStatus(UsbOtgStatus.DISCONNECTED, UsbHidStatus.DISCONNECTED, false))
        // 老板子已连上时，通用固件那边的待授权不盖住它。
        assertEquals(UsbOtgStatus.READY, UsbBoards.combinedStatus(UsbOtgStatus.READY, UsbHidStatus.PERMISSION_REQUIRED, false))
    }

    @Test
    fun boardKindFollowsWhatIsPlugged() {
        assertEquals(UsbBoardKind.HID, UsbBoards.boardKind(UsbOtgStatus.DISCONNECTED, UsbHidStatus.PERMISSION_REQUIRED))
        assertEquals(UsbBoardKind.HID, UsbBoards.boardKind(UsbOtgStatus.DISCONNECTED, UsbHidStatus.READY))
        assertEquals(UsbBoardKind.OTG, UsbBoards.boardKind(UsbOtgStatus.READY, UsbHidStatus.DISCONNECTED))
        assertNull(UsbBoards.boardKind(UsbOtgStatus.DISCONNECTED, UsbHidStatus.DISCONNECTED))
        assertNull(UsbBoards.boardKind(UsbOtgStatus.UNSUPPORTED, UsbHidStatus.UNSUPPORTED))
    }

    @Test
    fun registersTheBoardWhoseSessionIsUp() {
        assertEquals(UsbBoardKind.HID, UsbBoards.registeredKind(UsbOtgStatus.DISCONNECTED, UsbHidStatus.READY))
        assertEquals(UsbBoardKind.OTG, UsbBoards.registeredKind(UsbOtgStatus.READY, UsbHidStatus.DISCONNECTED))
        // 通用固件会话已建立时优先注册它（两块同时插的极端情况）。
        assertEquals(UsbBoardKind.HID, UsbBoards.registeredKind(UsbOtgStatus.READY, UsbHidStatus.READY))
        // 只是插着、还在授权 / 连接中：不注册。
        assertNull(UsbBoards.registeredKind(UsbOtgStatus.PERMISSION_REQUIRED, UsbHidStatus.PERMISSION_REQUIRED))
        assertNull(UsbBoards.registeredKind(UsbOtgStatus.DISCONNECTED, UsbHidStatus.CONNECTING))
    }

    @Test
    fun otgBoardIsFoundBeforeUsbPermission() {
        assertTrue(UsbOtgManager.matchesBoard(0x303a, 0x4003, "Izuki USB OTG HID"))
        // 未授权时部分系统读不到产品名：按 VID/PID 放行。
        assertTrue(UsbOtgManager.matchesBoard(0x303a, 0x4003, null))
        assertFalse(UsbOtgManager.matchesBoard(0x303a, 0x4003, "Izuki USB HID"))
        assertFalse(UsbOtgManager.matchesBoard(0x303a, 0x4004, null))
    }
}
