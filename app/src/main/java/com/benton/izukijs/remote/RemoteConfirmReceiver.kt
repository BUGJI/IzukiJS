package com.benton.izukijs.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.benton.izukijs.di.appContainer

/** 通知栏「允许 / 拒绝」按钮的入口；只做结果回传，不在这里执行设备操作。 */
class RemoteConfirmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID)?.takeIf { it.isNotBlank() } ?: return
        val manager = context.appContainer.remote.confirmationManager
        when (intent.action) {
            ACTION_APPROVE -> manager.approve(id)
            ACTION_DENY -> manager.deny(id)
        }
    }

    companion object {
        const val EXTRA_ID = "com.benton.izukijs.extra.REMOTE_CONFIRM_ID"
        const val ACTION_APPROVE = "com.benton.izukijs.action.REMOTE_CONFIRM_APPROVE"
        const val ACTION_DENY = "com.benton.izukijs.action.REMOTE_CONFIRM_DENY"
    }
}
