package com.benton.izukijs.controller

import com.benton.izukijs.controller.accessibility.AccessibilityController
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.CapabilityGroup
import com.benton.izukijs.model.ControlMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 控制模式注册中心。按「能力」而非整体选择后端，支持混合模式。
 *
 * 例如：读取控件树走无障碍，而绝对坐标点击走已连接的 HID 数位板。
 *
 * 状态机约定（详见 docs/CONTROL_MODES.md）：
 * - 注册 / 反注册 / 停用 / 刷新是显式转换，全部在 [lock] 内更新版本号；
 * - 就绪判断可能触发后端 IPC，不持 [lock] 执行；发布结果前校验版本号，
 *   避免并发 refresh 把旧就绪集合写回；
 * - 能力选择只读取一次性快照，结果通过 [diagnose] 给出被跳过后端的结构化原因。
 */
class ControllerManager {

    /** 不可变注册表快照；所有变更在 [lock] 内替换引用。 */
    @Volatile
    private var controllers: List<DeviceController> = emptyList()

    private val lock = Any()

    /** 注册表 / 停用 / 偏好配置的版本号，用于拒绝过期 refresh 发布。 */
    private var version = 0L

    private val _readyModes = MutableStateFlow<Set<ControlMode>>(emptySet())
    val readyModes: StateFlow<Set<ControlMode>> = _readyModes.asStateFlow()

    /** 扣除用户主动停用后端后的就绪集合，供权限 / 运行页展示真实可用状态。 */
    private val _effectiveReadyModes = MutableStateFlow<Set<ControlMode>>(emptySet())
    val effectiveReadyModes: StateFlow<Set<ControlMode>> = _effectiveReadyModes.asStateFlow()

    @Volatile
    private var _readMode: ControlMode? = null

    /** 读取能力（截图 / 控件树）全局优先使用的模式；为空时按注册顺序。 */
    var readMode: ControlMode?
        get() = _readMode
        set(value) {
            synchronized(lock) { _readMode = value }
        }

    @Volatile
    private var _operateMode: ControlMode? = null

    /** 操作能力（输入 / Shell 等）全局优先使用的模式；为空时按注册顺序。 */
    var operateMode: ControlMode?
        get() = _operateMode
        set(value) {
            synchronized(lock) { _operateMode = value }
        }

    /** 按能力单独指定的优先模式，优先级高于读取 / 操作全局设置。 */
    @Volatile
    private var capabilityPreferences: Map<Capability, ControlMode> = emptyMap()

    /** 被停用的后端，不参与能力协商（服务连接本身不受影响）。 */
    @Volatile
    private var disabledModes: Set<ControlMode> = emptySet()

    @Volatile
    private var _targetDisplayId: Int? = null

    /**
     * 后台虚拟屏的 displayId。非空时只选择支持 display 定向的后端，
     * 避免无障碍 / HID 把输入打到主屏。
     */
    var targetDisplayId: Int?
        get() = _targetDisplayId
        set(value) {
            val changed = synchronized(lock) {
                if (_targetDisplayId == value) {
                    false
                } else {
                    _targetDisplayId = value
                    true
                }
            }
            if (changed) refresh()
        }

    /** 用持久化的偏好覆盖当前内存状态（在 App 启动与设置变更时调用）。 */
    fun setCapabilityPreferences(preferences: Map<Capability, ControlMode>) {
        synchronized(lock) {
            capabilityPreferences = preferences.toMap()
            version++
        }
    }

    fun setDisabledModes(modes: Set<ControlMode>) {
        synchronized(lock) {
            disabledModes = modes.toSet()
            version++
            publishEffectiveReadyLocked()
        }
    }

    fun isDisabled(mode: ControlMode): Boolean = mode in disabledModes

    /** 某项能力实际生效的优先模式：能力级偏好优先，其次按分组取全局读取 / 操作偏好。 */
    fun preferredFor(capability: Capability): ControlMode? = synchronized(lock) {
        capabilityPreferences[capability] ?: when (capability.group) {
            CapabilityGroup.READ -> _readMode
            CapabilityGroup.OPERATE -> _operateMode
        }
    }

    /** 当前已注册后端各自声明提供的能力，供设置界面展示可选项。 */
    fun capabilitiesByMode(): Map<ControlMode, Set<Capability>> =
        controllers.associate { it.mode to it.capabilities() }

    /** 显式注册（同 mode 替换旧实例并排到注册末尾）；返回被替换的旧实例。 */
    fun register(controller: DeviceController): DeviceController? {
        val replaced: DeviceController?
        synchronized(lock) {
            val current = controllers
            replaced = current.firstOrNull { it.mode == controller.mode }
            controllers = current.filterNot { it.mode == controller.mode } + controller
            version++
        }
        refresh()
        return replaced
    }

    /** 反注册指定实例；已不在注册表时无操作。 */
    fun unregister(controller: DeviceController) {
        val changed = synchronized(lock) {
            val current = controllers
            if (current.none { it == controller }) return@synchronized false
            controllers = current.filterNot { it == controller }
            version++
            true
        }
        if (changed) refresh()
    }

    /** 反注册指定模式；不存在时无操作。 */
    fun unregister(mode: ControlMode) {
        val changed = synchronized(lock) {
            val current = controllers
            if (current.none { it.mode == mode }) return@synchronized false
            controllers = current.filterNot { it.mode == mode }
            version++
            true
        }
        if (changed) refresh()
    }

    /**
     * 关闭 / 清空所有后端注册（进程退出或测试清理用）。
     *
     * 只解除编排状态，不主动断开后端连接；偏好与停用配置保留。
     */
    fun shutdown() {
        synchronized(lock) {
            version++
            controllers = emptyList()
            _readyModes.value = emptySet()
            _effectiveReadyModes.value = emptySet()
        }
    }

    fun refresh() {
        while (true) {
            val captured: Triple<List<DeviceController>, Set<ControlMode>, Long> =
                synchronized(lock) { Triple(controllers, disabledModes, version) }
            val (list, disabled, capturedVersion) = captured
            // isReady 可能触发 Shizuku / HID 等后端查询，放在锁外避免阻塞注册与选择。
            val ready = list.filter { it.isReady() }.map { it.mode }.toSet()
            val published = synchronized(lock) {
                if (version != capturedVersion) return@synchronized false
                _readyModes.value = ready
                _effectiveReadyModes.value = ready - disabled
                true
            }
            if (published) return
            // 期间注册表或停用配置发生变化，按最新快照重新评估。
        }
    }

    /** 必须在持有 [lock] 时调用。 */
    private fun publishEffectiveReadyLocked() {
        if (controllers.isEmpty()) {
            _readyModes.value = emptySet()
        }
        _effectiveReadyModes.value = _readyModes.value - disabledModes
    }

    fun all(): List<DeviceController> = controllers

    /**
     * 为某项能力选择一个已就绪的控制后端，优先使用该能力的偏好模式，其次全局偏好。
     */
    fun controllerFor(capability: Capability): DeviceController? {
        val target = _targetDisplayId
        return select(capability, ignoreDisplayTarget = target == null).first
    }

    /**
     * 主屏专用查询：忽略虚拟屏 display 定向过滤。
     *
     * 虚拟屏激活时 `controllerFor(NODE_TREE)` 会刻意排除无障碍，但主屏控件树 /
     * 主屏截图仍然是可用且必要的；这里提供显式主屏路径，避免把「当前操作目标是
     * 虚拟屏」误判成「主屏读取能力不可用」。
     */
    fun controllerForMain(capability: Capability): DeviceController? =
        select(capability, ignoreDisplayTarget = true).first

    /** 返回一次选择的结构化诊断，不改变任何状态。 */
    fun diagnose(capability: Capability, ignoreDisplayTarget: Boolean = false): SelectionDiagnostics =
        select(capability, ignoreDisplayTarget).second

    /** 当前注册 / 就绪 / 停用 / 偏好的快照，用于排障与测试。 */
    fun diagnostics(): ControllerDiagnostics {
        data class Snapshot(
            val controllers: List<DeviceController>,
            val disabled: Set<ControlMode>,
            val ready: Set<ControlMode>,
            val effective: Set<ControlMode>,
            val read: ControlMode?,
            val operate: ControlMode?,
            val target: Int?,
            val preferences: Map<Capability, ControlMode>,
        )
        val snapshot = synchronized(lock) {
            Snapshot(
                controllers = controllers,
                disabled = disabledModes,
                ready = _readyModes.value,
                effective = _effectiveReadyModes.value,
                read = _readMode,
                operate = _operateMode,
                target = _targetDisplayId,
                preferences = capabilityPreferences,
            )
        }
        return ControllerDiagnostics(
            backendStates = snapshot.controllers.associate { controller ->
                controller.mode to when {
                    controller.mode in snapshot.disabled -> BackendLifecycleState.DISABLED
                    controller.isReady() -> BackendLifecycleState.READY
                    else -> BackendLifecycleState.NOT_READY
                }
            },
            readyModes = snapshot.ready,
            effectiveReadyModes = snapshot.effective,
            disabledModes = snapshot.disabled,
            readMode = snapshot.read,
            operateMode = snapshot.operate,
            targetDisplayId = snapshot.target,
            capabilityPreferences = snapshot.preferences,
        )
    }

    /**
     * 选择可用的无障碍查询后端，并去掉录制代理包装。
     *
     * 选择器、调试布局与图案解锁需要 [AccessibilityController] 的节点查询能力，
     * 录制期间注册的是代理；直接 `as? AccessibilityController` 会静默失败。
     * 主屏查询不受 [targetDisplayId] 限制，因为虚拟屏激活时主屏仍可读。
     */
    fun accessibilityController(): AccessibilityController? {
        val (list, disabled) = synchronized(lock) { controllers to disabledModes }
        return list
            .asSequence()
            .filter { it.mode !in disabled && it.isReady() }
            .map { it.underlying() }
            .filterIsInstance<AccessibilityController>()
            .firstOrNull()
    }

    /**
     * 按当前配置快照执行能力选择。
     *
     * 返回 `Pair(controller, diagnostics)`；控制器上的 [DeviceController.isReady] 与
     * `capabilities()` 在锁外调用，避免后端实现反向访问管理器时死锁。
     */
    private fun select(
        capability: Capability,
        ignoreDisplayTarget: Boolean,
    ): Pair<DeviceController?, SelectionDiagnostics> {
        data class Snapshot(
            val controllers: List<DeviceController>,
            val disabled: Set<ControlMode>,
            val preferred: ControlMode?,
            val target: Int?,
        )
        val snapshot = synchronized(lock) {
            Snapshot(
                controllers = controllers,
                disabled = disabledModes,
                preferred = capabilityPreferences[capability] ?: when (capability.group) {
                    CapabilityGroup.READ -> _readMode
                    CapabilityGroup.OPERATE -> _operateMode
                },
                target = _targetDisplayId,
            )
        }
        val list = snapshot.controllers
        val disabled = snapshot.disabled
        val preferred = snapshot.preferred
        val target = snapshot.target
        val ordered = if (preferred == null) list else list.sortedBy { if (it.mode == preferred) 0 else 1 }

        val rejected = mutableListOf<SelectionRejection>()
        var chosen: DeviceController? = null
        for (controller in ordered) {
            if (chosen != null) break
            val reason = when {
                controller.mode in disabled -> SelectionRejectionReason.DISABLED
                !controller.isReady() -> SelectionRejectionReason.NOT_READY
                capability !in controller.capabilities() -> SelectionRejectionReason.CAPABILITY_MISSING
                !ignoreDisplayTarget && target != null && !controller.supportsDisplayTarget() ->
                    SelectionRejectionReason.DISPLAY_TARGET_UNSUPPORTED
                else -> null
            }
            if (reason == null) chosen = controller else rejected += SelectionRejection(controller.mode, reason)
        }
        val diagnostics = SelectionDiagnostics(
            capability = capability,
            preferredMode = preferred,
            targetDisplayId = target,
            ignoreDisplayTarget = ignoreDisplayTarget,
            chosenMode = chosen?.mode,
            rejected = rejected,
        )
        return chosen to diagnostics
    }

    /** 只要有一个（未被停用的）后端就绪即视为可用。 */
    fun anyReady(): Boolean = controllers.any { !isDisabled(it.mode) && it.isReady() }
}
