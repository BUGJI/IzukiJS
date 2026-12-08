package com.benton.izukijs.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotifyCodeDetectionTest {

    @Test
    fun detectsCodeNextToKeyword() {
        assertEquals("123456", NotifyCodeDetection.detect("您的验证码是 123456，5 分钟内有效"))
        assertEquals("5678", NotifyCodeDetection.detect("Verification code: 5678"))
    }

    @Test
    fun ignoresTextWithoutKeyword() {
        assertNull(NotifyCodeDetection.detect("订单 123456 已发货"))
    }

    @Test
    fun enforcesFourToEightDigits() {
        assertNull(NotifyCodeDetection.detect("验证码 123"))
        assertNull(NotifyCodeDetection.detect("验证码 123456789"))
    }
}
