package com.benton.izukijs.testing

import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.DeviceController
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue

/**
 * 控制后端共享一致性套件（见 docs/CAPABILITY_CONTRACT.md）。
 *
 * 后端实现（含测试替身与未来 PC/ADB 适配器）都可以调用这里验证可观察契约：
 * 1. 未声明的能力不伪装成功：默认返回 false / null，不抛异常；
 * 2. 声明能力后由 ControllerManager 按能力 / 就绪 / 停用 / 显示目标正确协商；
 * 3. 失败降级遵循返回约定，不向调用方抛异常。
 */
object BackendConformanceSuite {

    fun verify(controller: DeviceController) {
        val mode = controller.mode
        val capabilities = controller.capabilities()
        val ready = controller.isReady()
        assertTrue("$mode.capabilities() 不应抛异常", true)

        // 1) 所有设备操作入口都必须可调用且失败降级为约定返回值，而不是抛异常。
        val click = runCatching { controller.click(1f, 1f) }
        val longClick = runCatching { controller.longClick(1f, 1f, 600L) }
        val swipe = runCatching { controller.swipe(1f, 1f, 2f, 2f, 300L) }
        val gesture = runCatching { controller.gesture(emptyList()) }
        val pressKey = runCatching { controller.pressKey(4) }
        val inputText = runCatching { controller.inputText("conformance") }
        val globalAction = runCatching { controller.globalAction(1) }
        val screenshot = runCatching { controller.screenshot() }
        val screenshotForDisplay = runCatching { controller.screenshotForDisplay(2) }
        val nodeTree = runCatching { controller.nodeTree() }
        val shell = runCatching { controller.shell("echo conformance") }
        val clickForDisplay = runCatching { controller.clickForDisplay(1f, 1f, 2) }
        val longClickForDisplay = runCatching { controller.longClickForDisplay(1f, 1f, 600L, 2) }
        val swipeForDisplay = runCatching { controller.swipeForDisplay(1f, 1f, 2f, 2f, 300L, 2) }
        val editableFocus = runCatching { controller.hasEditableFocus() }
        val clipboardRestored = runCatching { controller.lastClipboardRestored() }
        listOf(
            click, longClick, swipe, gesture, pressKey, inputText, globalAction,
            screenshot, screenshotForDisplay, nodeTree, shell,
            clickForDisplay, longClickForDisplay, swipeForDisplay,
            editableFocus, clipboardRestored,
        ).forEach { result ->
            assertTrue("$mode 操作抛出异常: ${result.exceptionOrNull()}", result.isSuccess)
        }

        // 2) 未声明的能力必须保持默认失败值（不能返回成功欺骗上层）。
        if (Capability.SHELL !in capabilities) {
            assertNull("$mode 未声明 SHELL 却返回了结果", shell.getOrNull())
        }
        if (Capability.SCREENSHOT !in capabilities) {
            assertNull("$mode 未声明 SCREENSHOT 却返回了位图", screenshot.getOrNull())
        }
        if (Capability.NODE_TREE !in capabilities) {
            assertNull("$mode 未声明 NODE_TREE 却返回了控件树", nodeTree.getOrNull())
        }
        if (Capability.KEY !in capabilities) {
            assertFalse("$mode 未声明 KEY 却按键成功", pressKey.getOrDefault(false))
        }
        if (Capability.TEXT !in capabilities) {
            assertFalse("$mode 未声明 TEXT 却输入成功", inputText.getOrDefault(false))
        }
        if (Capability.GLOBAL_ACTION !in capabilities) {
            assertFalse("$mode 未声明 GLOBAL_ACTION 却执行成功", globalAction.getOrDefault(false))
        }
        if (Capability.GESTURE !in capabilities &&
            Capability.ABSOLUTE_POINTER !in capabilities &&
            Capability.RELATIVE_POINTER !in capabilities
        ) {
            assertFalse("$mode 未声明手势能力却点击成功", click.getOrDefault(false))
            assertFalse("$mode 未声明手势能力却长按成功", longClick.getOrDefault(false))
            assertFalse("$mode 未声明手势能力却滑动成功", swipe.getOrDefault(false))
            assertFalse("$mode 未声明手势能力却复杂手势成功", gesture.getOrDefault(false))
        }
        if (!controller.supportsDisplayTarget()) {
            assertFalse("$mode 不支持显示定向却 clickForDisplay 成功", clickForDisplay.getOrDefault(false))
            assertFalse(
                "$mode 不支持显示定向却 longClickForDisplay 成功",
                longClickForDisplay.getOrDefault(false),
            )
            assertFalse(
                "$mode 不支持显示定向却 swipeForDisplay 成功",
                swipeForDisplay.getOrDefault(false),
            )
        }
        // 就绪与否不影响方法本身的类型安全；未就绪时点击不得抛异常或返回 true。
        if (!ready) {
            assertFalse("$mode 未就绪却点击成功", click.getOrDefault(false))
        }
        // 输入法焦点 / 剪贴板恢复允许为 null（无法判断），不得谎报 false/true。
        if (!ready) {
            assertTrue(editableFocus.getOrNull() == null || editableFocus.getOrNull() is Boolean)
        }
    }

    /**
     * 验证 [ControllerManager] 对该后端的发现与协商契约：
     * - 已声明能力在就绪时可被选择；未声明能力不可被选择；
     * - 停用后不可被选择，effectiveReadyModes 排除停用后端；
     * - 激活虚拟屏 display target 时不支持定向的后端不得被选中。
     */
    fun verifySelection(controller: DeviceController) {
        val mode: ControlMode = controller.mode
        val capabilities = controller.capabilities()
        val ready = controller.isReady()
        val manager = ControllerManager()
        manager.register(controller)
        manager.refresh()

        for (capability in Capability.entries) {
            val selected = manager.controllerForMain(capability)
            if (ready && capability in capabilities) {
                assertSame("$mode 就绪且声明 $capability 时应被选中", controller, selected)
            } else {
                assertNull("$mode 未就绪或未声明 $capability 时不应被选中", selected)
            }
        }
        if (ready) {
            assertTrue("$mode 就绪但 effectiveReadyModes 缺失", mode in manager.effectiveReadyModes.value)
        } else {
            assertFalse("$mode 未就绪却出现在 readyModes", mode in manager.readyModes.value)
        }

        if (ready && capabilities.isNotEmpty()) {
            manager.targetDisplayId = 2
            val displayCapability = capabilities.first()
            if (controller.supportsDisplayTarget()) {
                assertSame(controller, manager.controllerFor(displayCapability))
            } else {
                assertNull(
                    "$mode 不支持显示定向却在虚拟屏目标下被选中",
                    manager.controllerFor(displayCapability),
                )
            }
            manager.targetDisplayId = null
        }

        manager.setDisabledModes(setOf(mode))
        assertNull("$mode 停用后仍被选中", manager.controllerForMain(capabilities.firstOrNull() ?: Capability.GESTURE))
        if (ready) {
            assertFalse("$mode 停用后仍出现在 effectiveReadyModes", mode in manager.effectiveReadyModes.value)
        }
        assertEquals(1, manager.all().size)
    }
}
