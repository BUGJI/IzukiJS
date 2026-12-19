package com.benton.izukijs.controller.usb

/**
 * USB OTG 单触点手势的纯逻辑：规划 DOWN / MOVE / UP 时间表、单在途发送队列与执行器。
 *
 * 不依赖 `android.*`，以便 JVM 单测；真实传输与时钟由 [UsbOtgManager] 注入。
 */

/** HID 逻辑坐标（0..[UsbOtgProtocol.AXIS_MAX]）。 */
internal data class AxisPoint(val x: Int, val y: Int)

internal sealed interface UsbTouchCommand {
    data class Down(val point: AxisPoint) : UsbTouchCommand
    data class Move(val point: AxisPoint) : UsbTouchCommand
    data object Up : UsbTouchCommand
}

/** [atMs] 是相对手势起点的计划发送时间；前一条未回执时会顺延，不会并发。 */
internal data class ScheduledCommand(val atMs: Long, val command: UsbTouchCommand)

internal object UsbTouchPlanner {
    const val STEP_MS = 40L
    const val MIN_STEPS = 2L
    const val MAX_STEPS = 40L

    /** 长按期间的保活 MOVE 间隔，须明显小于板端 3000 ms 触点看门狗。 */
    const val KEEPALIVE_MS = 1_000L

    /** 单次手势上限：保证插值步长与保活条数都落在队列容量和看门狗之内。 */
    const val MAX_DURATION_MS = 60_000L

    fun swipeSteps(durationMs: Long): Int = (durationMs / STEP_MS).coerceIn(MIN_STEPS, MAX_STEPS).toInt()

    /**
     * 直线滑动：DOWN 起点，均分 [swipeSteps] 个 MOVE（最后一个精确落在终点），随后 UP。
     * 时长不能整除时，余数逐毫秒分给前几个间隔，总时长保持不变。
     * 任一点无法换算（越界 / 非有限值）则整段拒绝，不发送半截手势。
     */
    fun swipe(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        durationMs: Long,
        toAxis: (Double, Double) -> AxisPoint?,
    ): List<ScheduledCommand>? {
        if (durationMs !in 0..MAX_DURATION_MS) return null
        val start = toAxis(x1, y1) ?: return null
        val steps = swipeSteps(durationMs)
        val base = durationMs / steps
        val remainder = durationMs % steps
        val plan = ArrayList<ScheduledCommand>(steps + 2)
        plan += ScheduledCommand(0, UsbTouchCommand.Down(start))
        var at = 0L
        for (step in 1..steps) {
            at += base + if (step <= remainder) 1 else 0
            val point = if (step == steps) {
                toAxis(x2, y2)
            } else {
                val fraction = step.toDouble() / steps
                toAxis(x1 + (x2 - x1) * fraction, y1 + (y2 - y1) * fraction)
            } ?: return null
            plan += ScheduledCommand(at, UsbTouchCommand.Move(point))
        }
        plan += ScheduledCommand(durationMs, UsbTouchCommand.Up)
        return plan
    }

    /** 长按：DOWN，按 [KEEPALIVE_MS] 原地 MOVE 保活，到时 UP。 */
    fun press(x: Double, y: Double, durationMs: Long, toAxis: (Double, Double) -> AxisPoint?): List<ScheduledCommand>? {
        if (durationMs !in 0..MAX_DURATION_MS) return null
        val point = toAxis(x, y) ?: return null
        val plan = ArrayList<ScheduledCommand>()
        plan += ScheduledCommand(0, UsbTouchCommand.Down(point))
        var at = KEEPALIVE_MS
        while (at < durationMs) {
            plan += ScheduledCommand(at, UsbTouchCommand.Move(point))
            at += KEEPALIVE_MS
        }
        plan += ScheduledCommand(durationMs, UsbTouchCommand.Up)
        return plan
    }
}

/**
 * 有界、单在途的命令队列。
 *
 * 只有在途命令被 [complete] 后 [poll] 才会给出下一条；任何失败走 [abort]：清空队列，
 * 并告诉调用方是否需要补发 UP（DOWN / MOVE 已出队即视为触点可能按下，宁可多发一次 UP）。
 */
internal class UsbCommandQueue(val capacity: Int = DEFAULT_CAPACITY) {
    private val pending = ArrayDeque<ScheduledCommand>()

    var inFlight: ScheduledCommand? = null
        private set

    var contactMayBeDown = false
        private set

    val size: Int get() = pending.size

    /** 整批入队；超出容量时整批拒绝，不留下半截手势。 */
    fun offer(commands: List<ScheduledCommand>): Boolean {
        if (pending.size + commands.size > capacity) return false
        pending.addAll(commands)
        return true
    }

    fun poll(): ScheduledCommand? {
        if (inFlight != null) return null
        val next = pending.removeFirstOrNull() ?: return null
        inFlight = next
        if (next.command !is UsbTouchCommand.Up) contactMayBeDown = true
        return next
    }

    /** 在途命令收到回执；失败时等价于 [abort] 并返回是否需要释放。 */
    fun complete(sent: Boolean): Boolean {
        val done = checkNotNull(inFlight) { "no command in flight" }
        if (!sent) return abort()
        inFlight = null
        if (done.command is UsbTouchCommand.Up) contactMayBeDown = false
        return false
    }

    /** 清空排队与在途状态；返回 true 表示调用方应补发一次 UP（release-all）。 */
    fun abort(): Boolean {
        pending.clear()
        inFlight = null
        val release = contactMayBeDown
        contactMayBeDown = false
        return release
    }

    companion object {
        const val DEFAULT_CAPACITY = 64
    }
}

internal interface UsbTouchLink {
    /** true = 板端 SENT，false = FAILED，null = 无回执（超时 / IO / 取消）。 */
    fun send(command: UsbTouchCommand): Boolean?

    /** 失败后的尽力释放；实现须忽略脚本中断，否则取消时触点会留在屏幕上直到看门狗。 */
    fun release(): Boolean?
}

internal interface UsbTouchClock {
    fun nowMs(): Long
    fun sleepMs(ms: Long)
}

internal enum class UsbTouchOutcome {
    /** 每条命令都收到 SENT。 */
    SENT,

    /** 板端明确回 FAILED。 */
    FAILED,

    /** 无回执：连接可能已失效。 */
    NO_REPLY,

    /** 脚本停止、开关关闭或屏幕状态变化。 */
    CANCELLED,

    /** 计划为空或超出队列容量。 */
    REJECTED,
}

internal class UsbTouchRunner(
    private val link: UsbTouchLink,
    private val clock: UsbTouchClock,
    private val queue: UsbCommandQueue = UsbCommandQueue(),
) {
    fun run(plan: List<ScheduledCommand>, cancelled: () -> Boolean): UsbTouchOutcome {
        if (plan.isEmpty() || !queue.offer(plan)) return UsbTouchOutcome.REJECTED
        val start = clock.nowMs()
        while (true) {
            val next = queue.poll() ?: return UsbTouchOutcome.SENT
            val due = start + next.atMs
            while (true) {
                if (cancelled()) return finish(UsbTouchOutcome.CANCELLED)
                val left = due - clock.nowMs()
                if (left <= 0) break
                clock.sleepMs(minOf(left, WAIT_SLICE_MS))
            }
            when (link.send(next.command)) {
                true -> queue.complete(true)
                false -> return finish(UsbTouchOutcome.FAILED)
                null -> return finish(if (cancelled()) UsbTouchOutcome.CANCELLED else UsbTouchOutcome.NO_REPLY)
            }
        }
    }

    private fun finish(outcome: UsbTouchOutcome): UsbTouchOutcome {
        if (queue.abort()) link.release()
        return outcome
    }

    private companion object {
        /** 等待期间检查取消的粒度。 */
        const val WAIT_SLICE_MS = 20L
    }
}
