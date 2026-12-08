package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifyTransport
import org.json.JSONObject

internal class PushPlusSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        val token = channel.configValue("token")
        if (token.isEmpty()) throw NotifySendException("missing PushPlus token")
        val website = channel.configValue("website").ifBlank { "www.pushplus.plus" }
        val body = JSONObject().apply {
            put("token", token)
            put("title", channel.renderTitle(event))
            put("content", event.text)
            channel.configValue("template").takeIf { it.isNotEmpty() }?.let { put("template", it) }
            channel.configValue("topic").takeIf { it.isNotEmpty() }?.let { put("topic", it) }
            if (website == "www.pushplus.plus") {
                channel.configValue("channel").takeIf { it.isNotEmpty() }?.let { put("channel", it) }
                channel.configValue("webhook").takeIf { it.isNotEmpty() }?.let { put("webhook", it) }
                channel.configValue("callbackUrl").takeIf { it.isNotEmpty() }
                    ?.let { put("callbackUrl", it) }
                channel.configValue("validTime").toLongOrNull()?.let {
                    put("timestamp", System.currentTimeMillis() + it * 1000L)
                }
            }
        }
        requireJsonField(
            transport.request(
                url = "https://$website/send",
                contentType = "application/json",
                body = body.toString(),
                timeoutMs = channel.timeoutMs,
            ),
            "code",
            200,
        )
    }
}
