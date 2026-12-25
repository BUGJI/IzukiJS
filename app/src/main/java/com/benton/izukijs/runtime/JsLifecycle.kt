package com.benton.izukijs.runtime

/**
 * 一次脚本执行的生命周期状态机（与 Android / QuickJS 无关，可在 JVM 单测）。
 *
 * 状态转换：
 * ```
 * NEW ──begin()──▶ RUNNING ──finish()──▶ FINISHED ──close()──▶ CLOSED
 *  │                  │                                          ▲
 *  ├─requestStop()─┐  └────────────requestStop()──────────────┐  │
 *  ▼               ▼                                          ▼  │
 * STOPPING ──finish()──▶ FINISHED ──────────────────────────────┘
 *  │                                                             ▲
 *  └────────────────────────close()──────────────────────────────┘
 * ```
 *
 * 约束：
 * - 开始执行前收到停止请求时 [begin] 返回 false，调用方不得再创建运行时 /
 *   执行脚本；请求本身保留在 [stopRequested] 中供上层判断停止原因。
 * - [finish] 表示脚本执行阶段结束（无论成功、异常、超时或停止），此后
 *   JS→Kotlin 回调必须被丢弃；[close] 才表示资源释放阶段。
 * - 所有转换幂等；重复 [requestStop] / [finish] / [close] 不改变已进入的终态。
 */
internal class JsLifecycle(val runId: String? = null) {

    enum class State {
        /** 引擎已创建，尚未开始执行。 */
        NEW,

        /** 正在执行 prelude / 脚本。 */
        RUNNING,

        /** 已收到停止或超时请求，等待 QuickJS 中断退出。 */
        STOPPING,

        /** 执行阶段已结束，等待资源关闭。 */
        FINISHED,

        /** 资源关闭完成，不再接受任何回调。 */
        CLOSED,
    }

    private val lock = Any()

    @Volatile
    private var current: State = State.NEW

    @Volatile
    private var stopRequestedFlag = false

    val state: State get() = current

    /** 是否收到过停止请求；进入 [State.CLOSED] 后恒为 true。 */
    val stopRequested: Boolean get() = stopRequestedFlag

    /**
     * 开始执行。只有 [State.NEW] 允许进入 [State.RUNNING]；
     * 启动前已被请求停止（[State.STOPPING]）或已关闭时返回 false。
     */
    fun begin(): Boolean = synchronized(lock) {
        if (current != State.NEW) return false
        current = State.RUNNING
        true
    }

    /**
     * 请求停止执行。返回本次调用是否首次使状态进入 [State.STOPPING]；
     * 已完成、已关闭或重复调用返回 false。
     */
    fun requestStop(): Boolean = synchronized(lock) {
        when (current) {
            State.NEW, State.RUNNING -> {
                stopRequestedFlag = true
                current = State.STOPPING
                true
            }
            State.STOPPING, State.FINISHED, State.CLOSED -> false
        }
    }

    /** 标记执行阶段结束，进入 [State.FINISHED]；幂等。 */
    fun finish(): Boolean = synchronized(lock) {
        when (current) {
            State.NEW, State.RUNNING, State.STOPPING -> {
                current = State.FINISHED
                true
            }
            State.FINISHED, State.CLOSED -> false
        }
    }

    /** 关闭资源，进入终态 [State.CLOSED]；幂等。 */
    fun close(): Boolean = synchronized(lock) {
        if (current == State.CLOSED) return false
        stopRequestedFlag = true
        current = State.CLOSED
        true
    }

    /**
     * 当前是否仍应接受 JS→Kotlin 回调或 run 级副作用。
     *
     * 停止请求、执行结束、关闭之后一律拒绝，防止被终止的旧 run 通过残留句柄
     * 更新通知 / 悬浮窗 / 虚拟屏等共享状态。
     */
    fun acceptsCallbacks(): Boolean = synchronized(lock) {
        current == State.RUNNING && !stopRequestedFlag
    }

    /**
     * 仅在仍接受回调时执行 [block]；返回是否执行。
     *
     * 检查与执行之间不持锁，避免回调内部再次请求停止时长时间占用生命周期锁；
     * 调用方仍需用 runId 归属保护设备资源。
     */
    fun runIfAccepting(block: () -> Unit): Boolean {
        if (!acceptsCallbacks()) return false
        block()
        return true
    }
}
