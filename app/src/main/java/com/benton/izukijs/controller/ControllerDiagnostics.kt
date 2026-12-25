package com.benton.izukijs.controller

import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode

/**
 * 单个控制后端的显式生命周期状态。
 *
 * 注册 / 就绪 / 停用原本是三个独立字段的隐式组合；这里收敛成可观测状态，
 * 供诊断与测试使用。停用优先于就绪状态展示，便于解释「为什么没有被选中」。
 */
enum class BackendLifecycleState {
    /** 未注册到当前 [ControllerManager]。 */
    UNREGISTERED,

    /** 已注册但当前不就绪（权限未授予、服务断开、硬件未连接等）。 */
    NOT_READY,

    /** 已注册且就绪，并且未被用户停用。 */
    READY,

    /** 已注册且就绪，但被用户主动停用，不参与能力协商。 */
    DISABLED,
}

/** 能力选择时某个后端被跳过的原因。 */
enum class SelectionRejectionReason {
    DISABLED,
    NOT_READY,
    CAPABILITY_MISSING,
    DISPLAY_TARGET_UNSUPPORTED,
}

data class SelectionRejection(
    val mode: ControlMode,
    val reason: SelectionRejectionReason,
)

/**
 * 一次能力选择的完整结构化诊断。
 *
 * [chosenMode] 为 null 时，[rejected] 解释每个已注册后端为何不可用；
 * 例如虚拟屏激活时无障碍因 [SelectionRejectionReason.DISPLAY_TARGET_UNSUPPORTED] 被排除。
 */
data class SelectionDiagnostics(
    val capability: Capability,
    val preferredMode: ControlMode?,
    val targetDisplayId: Int?,
    val ignoreDisplayTarget: Boolean,
    val chosenMode: ControlMode?,
    val rejected: List<SelectionRejection>,
)

/** 控制器注册表当前快照，供设置页 / 诊断读取，不触发任何设备操作。 */
data class ControllerDiagnostics(
    val backendStates: Map<ControlMode, BackendLifecycleState>,
    val readyModes: Set<ControlMode>,
    val effectiveReadyModes: Set<ControlMode>,
    val disabledModes: Set<ControlMode>,
    val readMode: ControlMode?,
    val operateMode: ControlMode?,
    val targetDisplayId: Int?,
    val capabilityPreferences: Map<Capability, ControlMode>,
)
