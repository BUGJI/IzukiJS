package com.benton.izukijs.controller

import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode

/** 只在当前允许的屏幕和已启用的控制后端中选择。保留录制代理。 */
internal object GestureRouting {
    fun candidates(
        preferred: DeviceController?,
        registered: List<DeviceController>,
        disabled: (ControlMode) -> Boolean,
        targetDisplay: Int?,
        multiple: Boolean,
    ): List<DeviceController> {
        val ordered = if (preferred == null) registered else listOf(preferred) + registered.filter { it !== preferred }
        val available = ordered.filter {
            !disabled(it.mode) && (targetDisplay == null || it.supportsDisplayTarget()) &&
                Capability.GESTURE in it.capabilities() && it.supportsGesture() && it.isReady()
        }
        return if (multiple) available.sortedByDescending { it.supportsMultiTouch() } else available
    }

    /** 两点直线继续使用原生 swipe。只有中间点、折返或停顿需要逐点执行。 */
    fun needsMotionEvents(strokes: List<GestureStroke>): Boolean {
        val points = strokes.singleOrNull()?.points ?: return false
        if (points.size <= 2) return false
        val first = points.first()
        return points.any { it.x != first.x || it.y != first.y }
    }
}
