package com.benton.izukijs.vision

/** 进程级模板缓存的容量判定（纯逻辑，供 [TemplateImageCache] 使用并做 JVM 单测）。 */
object TemplateCacheLimits {

    /** [TemplateImageCache.reserve] 设置的临时下限是否仍有效；用差值比较以兼容 nanoTime 溢出。 */
    fun reserveActive(reserved: Int, reservedUntilNanos: Long, nowNanos: Long): Boolean =
        reserved > 0 && reservedUntilNanos - nowNanos > 0

    /** 条目数上限：开发者选项（至少 1）与仍有效的临时下限取大。 */
    fun effectiveMaxEntries(setting: Int, reserved: Int, reservedUntilNanos: Long, nowNanos: Long): Int {
        val base = setting.coerceAtLeast(1)
        return if (reserveActive(reserved, reservedUntilNanos, nowNanos)) maxOf(base, reserved) else base
    }

    /** 条目数或字节数任一超限即需要淘汰。 */
    fun overLimit(entries: Int, bytes: Long, maxEntries: Int, maxBytes: Long): Boolean =
        entries > maxEntries || bytes > maxBytes
}
