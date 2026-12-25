package com.benton.izukijs.controller

import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import com.benton.izukijs.testing.BackendConformanceSuite
import com.benton.izukijs.testing.FakeDeviceController
import org.junit.Test

/**
 * 用共享一致性套件验证代表性后端替身：
 * - 无障碍：读屏 + 控件树 + 输入（不支持显示定向）
 * - Shizuku：Shell + 截图 + 显示定向
 * - HID：纯输入硬件，不提供截图 / Shell / 控件树
 */
class BackendConformanceTest {

    @Test
    fun accessibilityLikeBackendMeetsContract() {
        val backend = FakeDeviceController(
            mode = ControlMode.ACCESSIBILITY,
            ready = true,
            capabilities = setOf(
                Capability.GESTURE,
                Capability.KEY,
                Capability.TEXT,
                Capability.GLOBAL_ACTION,
                Capability.SCREENSHOT,
                Capability.NODE_TREE,
            ),
        )
        BackendConformanceSuite.verify(backend)
        BackendConformanceSuite.verifySelection(backend)
    }

    @Test
    fun shizukuLikeBackendMeetsContract() {
        val backend = FakeDeviceController(
            mode = ControlMode.SHIZUKU,
            ready = true,
            capabilities = setOf(
                Capability.GESTURE,
                Capability.SHELL,
                Capability.SCREENSHOT,
                Capability.KEY,
                Capability.TEXT,
            ),
            displayTarget = true,
        )
        BackendConformanceSuite.verify(backend)
        BackendConformanceSuite.verifySelection(backend)
    }

    @Test
    fun hidLikeInputOnlyBackendMeetsContract() {
        val backend = FakeDeviceController(
            mode = ControlMode.HID,
            ready = true,
            capabilities = setOf(
                Capability.GESTURE,
                Capability.ABSOLUTE_POINTER,
                Capability.KEY,
                Capability.TEXT,
            ),
        )
        BackendConformanceSuite.verify(backend)
        BackendConformanceSuite.verifySelection(backend)
    }

    @Test
    fun notReadyBackendStillMeetsFailureContract() {
        val backend = FakeDeviceController(
            mode = ControlMode.ADB,
            ready = false,
            capabilities = setOf(Capability.GESTURE, Capability.SHELL),
            displayTarget = true,
        )
        BackendConformanceSuite.verify(backend)
        BackendConformanceSuite.verifySelection(backend)
    }
}
