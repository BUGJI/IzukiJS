package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifyTransport
import org.json.JSONObject

internal class TelegramSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        if (channel.botToken.isBlank()) throw NotifySendException("missing Telegram bot token")
        if (channel.chatId.isBlank()) throw NotifySendException("missing Telegram chat id")
        val text = listOf(event.title, event.text)
            .filter { it.isNotBlank() }
            .joinToString("\n")
        val body = JSONObject().apply {
            put("chat_id", channel.chatId)
            put("text", text)
            put("disable_web_page_preview", true)
        }
        requireOk(
            transport.request(
                url = "https://api.telegram.org/bot${channel.botToken}/sendMessage",
                contentType = "application/json",
                body = body.toString(),
                timeoutMs = channel.timeoutMs,
            ),
        )
    }
}
