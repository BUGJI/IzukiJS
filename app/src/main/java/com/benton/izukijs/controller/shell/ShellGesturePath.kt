package com.benton.izukijs.controller.shell

import com.benton.izukijs.controller.GestureStroke
import com.benton.izukijs.controller.ShellResult

/** 已授权的命令后端只尝试单指轨迹。坐标和屏幕编号始终由数值构造。 */
internal object ShellGesturePath {
    private val motionCommand = Regex("""\bmotionevent\b""", RegexOption.IGNORE_CASE)

    fun advertised(help: ShellResult?): Boolean =
        help != null && help.exitCode == 0 && motionCommand.containsMatchIn(help.stdout)

    fun play(
        stroke: GestureStroke,
        displayId: Int?,
        run: (String) -> ShellResult?,
        now: () -> Long,
        sleep: (Long) -> Unit,
        cancelled: () -> Boolean,
    ): Boolean {
        val points = stroke.points
        if (points.size < 2 || points.last().timeMs !in 0L..60_000L) return false
        var previous = 0L
        for (p in points) {
            if (!p.x.isFinite() || !p.y.isFinite() || p.timeMs < previous) return false
            previous = p.timeMs
        }
        // 整条笔画固定在首次选定的屏幕，包含失败后的抬手。
        val target = if (displayId == null) "" else "-d $displayId "
        fun emit(action: String, index: Int): Boolean {
            val p = points[index]
            return run("cmd input ${target}motionevent $action ${p.x.toInt()} ${p.y.toInt()}")?.exitCode == 0
        }
        val started = now()
        var down = false
        var current = 0
        var interrupted = false
        return try {
            for ((index, point) in points.withIndex()) {
                // 按绝对时间追赶，不能把每条命令的进程开销再叠加到点间等待上。
                while (true) {
                    if (cancelled() || now() - started > 60_000L) return false
                    val remaining = point.timeMs - (now() - started)
                    if (remaining <= 0) break
                    sleep(minOf(remaining, 25L))
                }
                if (index == 0) {
                    if (!emit("DOWN", 0)) return false
                    down = true
                } else if (point.x != points[current].x || point.y != points[current].y) {
                    if (!emit("MOVE", index)) return false
                    current = index
                }
            }
            val released = emit("UP", current)
            down = !released
            released
        } catch (_: InterruptedException) {
            interrupted = true
            false
        } catch (_: Exception) {
            false
        } finally {
            if (down) {
                try {
                    emit("UP", current)
                } catch (_: Exception) {
                    // 连接可能已断开，清理失败也不能重放整条轨迹。
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
