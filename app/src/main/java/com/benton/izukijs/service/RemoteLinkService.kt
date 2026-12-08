package com.benton.izukijs.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.benton.izukijs.R
import com.benton.izukijs.di.appContainer
import com.benton.izukijs.notification.NotificationIntents
import com.benton.izukijs.remote.RemoteLinkState
import com.benton.izukijs.remote.RemoteLinkStatus
import com.benton.izukijs.core.navigation.AppRoutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 远程控制前台服务：保持设备外连与重连逻辑存活，并常驻显示当前状态与断开入口。
 *
 * 与 MCP 服务一样使用 `specialUse` 前台服务；区别是这里只维护一条出站 WebSocket，
 * 不监听端口，因此不需要局域网权限。
 */
class RemoteLinkService : Service() {

    private val manager get() = applicationContext.appContainer.remoteLinkManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 配置读取、连接建立与关闭都放后台，避免在 onStartCommand 主线程做磁盘 / 网络初始化。 */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var statusJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onDestroy() {
        statusJob?.cancel()
        statusJob = null
        // stop() 只取消协程并关闭 socket，不做阻塞 IO；直接执行可确保服务销毁后不再重连。
        runCatching { manager.stop() }
        scope.cancel()
        ioScope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            manager.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundInternal()
        ioScope.launch { manager.start() }
        observeStatus()
        return START_STICKY
    }

    private fun observeStatus() {
        if (statusJob != null) return
        statusJob = scope.launch {
            manager.status.collectLatest { status ->
                updateNotification(status)
            }
        }
    }

    private fun startForegroundInternal() {
        val notification = buildNotification(manager.status.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(status: RemoteLinkStatus) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(status)) }
    }

    private fun buildNotification(status: RemoteLinkStatus): Notification {
        val text = when (status.state) {
            RemoteLinkState.CONNECTED -> getString(
                R.string.remote_notif_connected,
                status.serverUrl,
            )

            RemoteLinkState.CONNECTING -> getString(R.string.remote_notif_connecting)
            RemoteLinkState.ERROR -> status.lastError ?: getString(R.string.remote_notif_error)
            RemoteLinkState.IDLE,
            RemoteLinkState.DISABLED,
            -> getString(R.string.remote_notif_starting)
        }
        val contentIntent = NotificationIntents.contentIntent(
            context = this,
            route = AppRoutes.REMOTE,
            requestCode = 11,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RemoteLinkService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_script)
            .setContentTitle(getString(R.string.remote_notif_title))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.remote_disconnect), stopIntent)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.remote_notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.remote_notif_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "izuki_remote_link"
        private const val NOTIFICATION_ID = NotificationIds.REMOTE_LINK

        const val ACTION_START = "com.benton.izukijs.action.START_REMOTE"
        const val ACTION_STOP = "com.benton.izukijs.action.STOP_REMOTE"
        const val ACTION_RESTART = "com.benton.izukijs.action.RESTART_REMOTE"

        fun start(context: Context) = send(context, ACTION_START)

        fun stop(context: Context) = send(context, ACTION_STOP)

        fun restart(context: Context) = send(context, ACTION_RESTART)

        private fun send(context: Context, action: String) {
            val intent = Intent(context, RemoteLinkService::class.java).setAction(action)
            runCatching {
                if (action == ACTION_STOP) {
                    context.startService(intent)
                } else {
                    context.startForegroundService(intent)
                }
            }
        }
    }
}
