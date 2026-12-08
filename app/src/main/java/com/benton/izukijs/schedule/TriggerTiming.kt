package com.benton.izukijs.schedule

/**
 * 触发时间的纯计算逻辑。
 *
 * 定时任务与脚本编排共用，保证「Cron 无效 / 时间已过期 / 事件触发」的归一化
 * 语义一致；计算保持无 Android 依赖，便于 JVM 单测。
 */
object TriggerTiming {

    /** 保存时至少留出 1 秒，避免刚写入就被 AlarmManager 立即触发。 */
    private const val MIN_FUTURE_DELAY_MS = 1_000L

    /**
     * 把用户配置的触发时间归一化到可调度的未来时间。
     *
     * @return `null` 表示 Cron 表达式无效，调用方应拒绝保存。
     */
    fun normalize(
        kind: ScheduleKind,
        cron: String,
        triggerAtMillis: Long,
        now: Long,
    ): Long? = when (kind) {
        ScheduleKind.CRON -> CronExpression.parse(cron)?.nextAfter(now)
        ScheduleKind.EVENT -> triggerAtMillis
        ScheduleKind.TIME, ScheduleKind.INTERVAL ->
            triggerAtMillis.coerceAtLeast(now + MIN_FUTURE_DELAY_MS)
    }
}
