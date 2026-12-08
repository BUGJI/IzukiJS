package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifySigning
import com.benton.izukijs.notification.NotifyTransport
import org.json.JSONObject

internal class FeishuSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        val webHook = channel.configValue("webhook")
        if (webHook.isEmpty()) throw NotifySendException("missing Feishu webhook")
        val timestamp = System.currentTimeMillis() / 1000
        val body = JSONObject().apply { put("timestamp", timestamp) }
        val secret = channel.configValue("secret")
        if (secret.isNotEmpty()) {
            val stringToSign = "$timestamp\n$secret"
            body.put("sign", NotifySigning.hmacSha256Base64(stringToSign, ""))
        }
        val text = chipText(channel, event)
        if (channel.configValue("msgType").equals("interactive", ignoreCase = true)) {
            body.put("msg_type", "interactive")
            body.put("card", feishuCard(channel, event))
        } else {
            body.put("msg_type", "text")
            body.put("content", JSONObject().put("text", text))
        }
        requireFeishu(
            transport.request(
                url = webHook,
                contentType = "application/json",
                body = body.toString(),
                timeoutMs = channel.timeoutMs,
            ),
        )
    }
}
