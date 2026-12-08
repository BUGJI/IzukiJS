package com.benton.izukijs.remote

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.benton.izukijs.R
import com.benton.izukijs.core.navigation.AppRoutes
import com.benton.izukijs.notification.NotificationIntents

/**
 * 远程高危操作的本地确认通知。
 *
 * 通知只包含操作摘要，不包含脚本正文、令牌或文件内容；用户点按后由
 * [RemoteConfirmReceiver] 把结果交回 [RemoteConfirmationManager]。
 */
internal class RemoteConfirmNotifier(private val context: Context) {

    init {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.remote_confirm_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.remote_confirm_channel_desc)
            },
        )
    }

    fun show(id: String, title: String, message: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val approve = PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            Intent(context, RemoteConfirmReceiver::class.java)
                .setAction(RemoteConfirmReceiver.ACTION_APPROVE)
                .putExtra(RemoteConfirmReceiver.EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val deny = PendingIntent.getBroadcast(
            context,
            id.hashCode() xor 0x5A5A,
            Intent(context, RemoteConfirmReceiver::class.java)
                .setAction(RemoteConfirmReceiver.ACTION_DENY)
                .putExtra(RemoteConfirmReceiver.EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val contentIntent = NotificationIntents.contentIntent(
            context = context,
            route = AppRoutes.REMOTE,
            requestCode = 12,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_script)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(contentIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(false)
            .setOngoing(true)
            .addAction(0, context.getString(R.string.remote_confirm_approve), approve)
            .addAction(0, context.getString(R.string.remote_confirm_deny), deny)
            .build()
        runCatching { manager.notify(notificationId(id), notification) }
    }

    fun cancel(id: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(notificationId(id)) }
    }

    private fun notificationId(id: String): Int = NOTIFICATION_BASE + (id.hashCode() and 0x3FF)

    private companion object {
        const val CHANNEL_ID = "izuki_remote_confirm"
        const val NOTIFICATION_BASE = 10_000
    }
}
