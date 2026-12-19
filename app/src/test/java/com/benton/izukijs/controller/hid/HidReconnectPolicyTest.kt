package com.benton.izukijs.controller.hid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HidReconnectPolicyTest {
    @Test fun pausesWhileRadioIsOffAndResumesWhenEnabled() {
        repeat(20) { assertFalse(HidReconnectPolicy.canRetry(true, false, true, false)) }
        assertTrue(HidReconnectPolicy.canRetry(true, false, true, true))
    }

    @Test fun respectsExplicitDisconnectScanningAndPermission() {
        assertFalse(HidReconnectPolicy.canRetry(false, false, true, true))
        assertFalse(HidReconnectPolicy.canRetry(true, true, true, true))
        assertFalse(HidReconnectPolicy.canRetry(true, false, false, true))
    }
}
