package com.benton.izukijs.controller

import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import com.benton.izukijs.testing.FakeDeviceController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerManagerTest {

    private fun controller(
        mode: ControlMode,
        capabilities: Set<Capability>,
        ready: Boolean = true,
        displayTarget: Boolean = false,
    ) = FakeDeviceController(mode, ready = ready, capabilities = capabilities, displayTarget = displayTarget)

    @Test
    fun registeringReadyControllerPublishesReadyMode() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))

        manager.register(accessibility)

        assertEquals(setOf(ControlMode.ACCESSIBILITY), manager.readyModes.value)
        assertEquals(setOf(ControlMode.ACCESSIBILITY), manager.effectiveReadyModes.value)
    }

    @Test
    fun unregisterRemovesMode() {
        val manager = ControllerManager()
        manager.register(controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE)))

        manager.unregister(ControlMode.ACCESSIBILITY)

        assertTrue(manager.all().isEmpty())
        assertFalse(manager.anyReady())
    }

    @Test
    fun reRegisteringSameModeReplacesOldController() {
        val manager = ControllerManager()
        val old = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        val replacement = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        manager.register(old)

        manager.register(replacement)

        assertEquals(1, manager.all().size)
        assertSame(replacement, manager.all().single())
    }

    @Test
    fun controllerForRequiresDeclaredCapability() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        manager.register(accessibility)

        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))
        assertNull(manager.controllerFor(Capability.SHELL))
    }

    @Test
    fun controllerForSkipsNotReadyBackend() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), ready = false)
        manager.register(accessibility)

        assertNull(manager.controllerFor(Capability.GESTURE))

        accessibility.setReady(true)
        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun disabledModeIsExcludedButStillRegistered() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        manager.register(accessibility)

        manager.setDisabledModes(setOf(ControlMode.ACCESSIBILITY))

        assertNull(manager.controllerFor(Capability.GESTURE))
        assertFalse(manager.anyReady())
        assertEquals(emptySet<ControlMode>(), manager.effectiveReadyModes.value)
        assertEquals(setOf(ControlMode.ACCESSIBILITY), manager.readyModes.value)
        assertEquals(1, manager.all().size)
    }

    @Test
    fun groupPreferenceAppliesToReadAndOperateCapabilities() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE, Capability.SCREENSHOT))
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE, Capability.SCREENSHOT))
        manager.register(accessibility)
        manager.register(shizuku)

        manager.operateMode = ControlMode.SHIZUKU
        manager.readMode = ControlMode.ACCESSIBILITY

        assertSame(shizuku, manager.controllerFor(Capability.GESTURE))
        assertSame(accessibility, manager.controllerFor(Capability.SCREENSHOT))
        assertEquals(ControlMode.SHIZUKU, manager.preferredFor(Capability.GESTURE))
        assertEquals(ControlMode.ACCESSIBILITY, manager.preferredFor(Capability.SCREENSHOT))
    }

    @Test
    fun capabilityPreferenceOverridesGroupPreference() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE))
        manager.register(accessibility)
        manager.register(shizuku)
        manager.operateMode = ControlMode.SHIZUKU
        manager.setCapabilityPreferences(mapOf(Capability.GESTURE to ControlMode.ACCESSIBILITY))

        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun clearingCapabilityPreferencesFallsBackToGroupPreference() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE))
        manager.register(accessibility)
        manager.register(shizuku)
        manager.operateMode = ControlMode.SHIZUKU
        manager.setCapabilityPreferences(mapOf(Capability.GESTURE to ControlMode.ACCESSIBILITY))

        manager.setCapabilityPreferences(emptyMap())

        assertSame(shizuku, manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun preservesRegistrationOrderWithoutPreference() {
        val manager = ControllerManager()
        val first = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        val second = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE))
        manager.register(first)
        manager.register(second)

        assertSame(first, manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun preferredBackendWithoutCapabilityFallsBack() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        val shizuku = controller(ControlMode.SHIZUKU, emptySet())
        manager.register(accessibility)
        manager.register(shizuku)
        manager.operateMode = ControlMode.SHIZUKU

        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun displayTargetOnlySelectsSupportingBackend() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), displayTarget = false)
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE), displayTarget = true)
        manager.register(accessibility)
        manager.register(shizuku)

        manager.targetDisplayId = 2

        assertSame(shizuku, manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun displayTargetWithoutSupportingBackendReturnsNull() {
        val manager = ControllerManager()
        manager.register(
            controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), displayTarget = false),
        )

        manager.targetDisplayId = 2

        assertNull(manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun clearingDisplayTargetRestoresPrimarySelection() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), displayTarget = false)
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE), displayTarget = true)
        manager.register(accessibility)
        manager.register(shizuku)
        manager.targetDisplayId = 2
        assertSame(shizuku, manager.controllerFor(Capability.GESTURE))

        manager.targetDisplayId = null

        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))
    }

    @Test
    fun controllerForMainIgnoresDisplayTargetFilter() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), displayTarget = false)
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE), displayTarget = true)
        manager.register(accessibility)
        manager.register(shizuku)
        manager.targetDisplayId = 2

        // 虚拟屏激活时普通查询只保留可定向后端；主屏专用查询仍可选无障碍。
        assertSame(shizuku, manager.controllerFor(Capability.GESTURE))
        assertSame(accessibility, manager.controllerForMain(Capability.GESTURE))
    }

    @Test
    fun controllerForMainStillRequiresCapabilityReadyAndEnabled() {
        val manager = ControllerManager()
        val accessibility = controller(
            ControlMode.ACCESSIBILITY,
            setOf(Capability.SCREENSHOT),
            ready = false,
            displayTarget = false,
        )
        manager.register(accessibility)
        manager.targetDisplayId = 2

        assertNull(manager.controllerForMain(Capability.GESTURE))

        accessibility.setCapabilities(setOf(Capability.GESTURE))
        assertNull(manager.controllerForMain(Capability.GESTURE))

        accessibility.setReady(true)
        assertSame(accessibility, manager.controllerForMain(Capability.GESTURE))

        manager.setDisabledModes(setOf(ControlMode.ACCESSIBILITY))
        assertNull(manager.controllerForMain(Capability.GESTURE))
    }


    @Test
    fun capabilitiesByModeReflectsDeclaredCapabilities() {
        val manager = ControllerManager()
        manager.register(controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE)))
        manager.register(controller(ControlMode.SHIZUKU, setOf(Capability.SHELL, Capability.SCREENSHOT)))

        val byMode = manager.capabilitiesByMode()

        assertEquals(setOf(Capability.GESTURE), byMode[ControlMode.ACCESSIBILITY])
        assertEquals(setOf(Capability.SHELL, Capability.SCREENSHOT), byMode[ControlMode.SHIZUKU])
    }

    @Test
    fun refreshPublishesReadinessChanges() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), ready = true)
        manager.register(accessibility)

        accessibility.setReady(false)

        assertEquals(setOf(ControlMode.ACCESSIBILITY), manager.readyModes.value)
        manager.refresh()
        assertEquals(emptySet<ControlMode>(), manager.readyModes.value)
    }

    @Test
    fun diagnosticsReportsExplicitBackendStates() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), ready = false)
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.SHELL), ready = true)
        manager.register(accessibility)
        manager.register(shizuku)
        manager.setDisabledModes(setOf(ControlMode.SHIZUKU))

        var states = manager.diagnostics().backendStates
        assertEquals(BackendLifecycleState.NOT_READY, states[ControlMode.ACCESSIBILITY])
        assertEquals(BackendLifecycleState.DISABLED, states[ControlMode.SHIZUKU])

        accessibility.setReady(true)
        manager.refresh()
        states = manager.diagnostics().backendStates
        assertEquals(BackendLifecycleState.READY, states[ControlMode.ACCESSIBILITY])

        manager.setDisabledModes(emptySet())
        states = manager.diagnostics().backendStates
        assertEquals(BackendLifecycleState.READY, states[ControlMode.SHIZUKU])

        manager.unregister(ControlMode.SHIZUKU)
        assertNull(manager.diagnostics().backendStates[ControlMode.SHIZUKU])
    }

    @Test
    fun diagnoseExplainsEveryRejectionReason() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE), ready = false)
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.SHELL), ready = true)
        val adb = controller(
            ControlMode.ADB,
            setOf(Capability.GESTURE),
            ready = true,
            displayTarget = false,
        )
        val root = controller(
            ControlMode.ROOT,
            setOf(Capability.GESTURE),
            ready = true,
            displayTarget = true,
        )
        manager.register(accessibility)
        manager.register(shizuku)
        manager.register(adb)
        manager.register(root)
        manager.setDisabledModes(setOf(ControlMode.ROOT))
        manager.targetDisplayId = 2

        val diagnostics = manager.diagnose(Capability.GESTURE)

        assertNull(diagnostics.chosenMode)
        assertEquals(2, diagnostics.targetDisplayId)
        val reasons = diagnostics.rejected.associate { it.mode to it.reason }
        assertEquals(SelectionRejectionReason.NOT_READY, reasons[ControlMode.ACCESSIBILITY])
        assertEquals(SelectionRejectionReason.CAPABILITY_MISSING, reasons[ControlMode.SHIZUKU])
        assertEquals(SelectionRejectionReason.DISPLAY_TARGET_UNSUPPORTED, reasons[ControlMode.ADB])
        assertEquals(SelectionRejectionReason.DISABLED, reasons[ControlMode.ROOT])
    }

    @Test
    fun permissionLossFallsBackAndReconnectRestoresByRegistrationOrder() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE))
        manager.register(accessibility)
        manager.register(shizuku)

        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))

        // 模拟无障碍服务被系统关闭：未就绪后由 Shizuku 接管。
        accessibility.setReady(false)
        manager.refresh()
        assertSame(shizuku, manager.controllerFor(Capability.GESTURE))
        assertEquals(setOf(ControlMode.SHIZUKU), manager.effectiveReadyModes.value)

        // 重新连接后回到注册顺序优先的无障碍。
        accessibility.setReady(true)
        manager.refresh()
        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))
        assertEquals(
            setOf(ControlMode.ACCESSIBILITY, ControlMode.SHIZUKU),
            manager.effectiveReadyModes.value,
        )
    }

    @Test
    fun shutdownClearsRegistryAndReadinessButKeepsPreferences() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        manager.register(accessibility)
        manager.operateMode = ControlMode.ACCESSIBILITY
        manager.setCapabilityPreferences(mapOf(Capability.GESTURE to ControlMode.ACCESSIBILITY))

        manager.shutdown()

        assertTrue(manager.all().isEmpty())
        assertEquals(emptySet<ControlMode>(), manager.readyModes.value)
        assertEquals(emptySet<ControlMode>(), manager.effectiveReadyModes.value)
        assertNull(manager.controllerFor(Capability.GESTURE))
        assertEquals(ControlMode.ACCESSIBILITY, manager.operateMode)
        assertEquals(ControlMode.ACCESSIBILITY, manager.preferredFor(Capability.GESTURE))
        manager.shutdown()
        assertTrue(manager.all().isEmpty())
    }

    @Test
    fun concurrentRegistrationAndSelectionStayConsistent() {
        val manager = ControllerManager()
        val accessibility = controller(ControlMode.ACCESSIBILITY, setOf(Capability.GESTURE))
        val shizuku = controller(ControlMode.SHIZUKU, setOf(Capability.GESTURE))
        manager.register(accessibility)
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val threads = listOf(
            Thread {
                repeat(200) { index ->
                    runCatching {
                        if (index % 2 == 0) {
                            manager.register(shizuku)
                            manager.refresh()
                        } else {
                            manager.unregister(ControlMode.SHIZUKU)
                        }
                    }.onFailure { failures += it }
                }
            },
            Thread {
                repeat(500) {
                    runCatching {
                        val selected = manager.controllerFor(Capability.GESTURE)
                        require(selected === accessibility || selected === shizuku)
                    }.onFailure { failures += it }
                }
            },
            Thread {
                repeat(500) {
                    runCatching {
                        val diagnostics = manager.diagnose(Capability.GESTURE)
                        val rejected = diagnostics.rejected.map { it.mode }.toSet()
                        diagnostics.chosenMode?.let { require(it !in rejected) }
                    }.onFailure { failures += it }
                }
            },
        )
        threads.forEach { it.start() }
        threads.forEach { it.join(10_000) }

        assertTrue("并发选择出现异常: ${failures.firstOrNull()}", failures.isEmpty())
        assertSame(accessibility, manager.controllerFor(Capability.GESTURE))
    }
}
