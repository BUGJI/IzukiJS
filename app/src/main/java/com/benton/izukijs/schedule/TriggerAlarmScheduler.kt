package com.benton.izukijs.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build

/**
 * AlarmManager 的统一封装。
 *
 * 定时任务与脚本编排共用这一份「精确闹钟 / 免打扰窗口 / 无权限回退」逻辑，
 * 避免 Android 版本策略只在其中一边修复。
 */
class TriggerAlarmScheduler(context: Context) {

    private val alarmManager: AlarmManager =
        context.applicationContext.getSystemService(AlarmManager::class.java)

    fun schedule(triggerAtMillis: Long, pendingIntent: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !alarmManager.canScheduleExactAlarms()
            ) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent,
                )
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent,
                )
            }
        } catch (_: SecurityException) {
            // 精确闹钟被系统策略拒绝时退回非精确闹钟，至少保证仍会触发。
            alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
    }

    fun cancel(pendingIntent: PendingIntent) {
        alarmManager.cancel(pendingIntent)
    }
}
