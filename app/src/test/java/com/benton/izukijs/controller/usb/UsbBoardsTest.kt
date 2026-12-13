package com.benton.izukijs.controller.usb

import com.benton.izukijs.controller.hid.UsbHidStatus
import org.junit.Assert.assertEquals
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
}
