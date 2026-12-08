package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyChannelType
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifyTransport

/** 单个远程渠道的发送器；不持有全局状态，便于用假 transport 单测。 */
internal interface NotifySender {
    fun send(channel: NotifyChannel, event: NotifyEvent)
}

/**
 * 渠道类型到 sender 的注册表。
 *
 * 本地通知仍由 [com.benton.izukijs.notification.NotificationDispatcher] 处理，
 * 这里只覆盖走 HTTP 的远程渠道。使用 `when` 而不是 Map：新增 `NotifyChannelType`
 * 时编译器会强制补上分支，避免运行期才抛 unsupported。
 */
internal class NotifySenderRegistry(transport: NotifyTransport) {

    private val webhook = WebhookSender(transport)
    private val bark = BarkSender(transport)
    private val telegram = TelegramSender(transport)
    private val ntfy = NtfySender(transport)
    private val dingtalk = DingtalkSender(transport)
    private val wework = WeworkSender(transport)
    private val feishu = FeishuSender(transport)
    private val serverChan = ServerChanSender(transport)
    private val pushPlus = PushPlusSender(transport)
    private val gotify = GotifySender(transport)

    fun send(channel: NotifyChannel, event: NotifyEvent) {
        val sender = when (channel.type) {
            NotifyChannelType.LOCAL -> throw NotifySendException("local channel handled by dispatcher")
            NotifyChannelType.WEBHOOK -> webhook
            NotifyChannelType.BARK -> bark
            NotifyChannelType.TELEGRAM -> telegram
            NotifyChannelType.NTFY -> ntfy
            NotifyChannelType.DINGTALK_GROUP -> dingtalk
            NotifyChannelType.WEWORK_ROBOT -> wework
            NotifyChannelType.FEISHU_ROBOT -> feishu
            NotifyChannelType.SERVERCHAN -> serverChan
            NotifyChannelType.PUSHPLUS -> pushPlus
            NotifyChannelType.GOTIFY -> gotify
        }
        sender.send(channel, event)
    }
}
