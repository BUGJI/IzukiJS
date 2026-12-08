package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifySigning
import com.benton.izukijs.notification.NotifyTransport
import org.json.JSONObject

internal class GotifySender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        val webServer = channel.configValue("webServer")
        val token = channel.configValue("token")
        if (webServer.isEmpty()) throw NotifySendException("missing Gotify server")
        if (token.isEmpty()) throw NotifySendException("missing Gotify token")
        val url = "${webServer.trimEnd('/')}/message?token=$token"
        val form = NotifySigning.formBody(
            mapOf(
                "title" to channel.renderTitle(event),
                "message" to event.text,
                "priority" to channel.configValue("priority"),
            ),
        )
        val result = transport.request(
            url = url,
            contentType = "application/x-www-form-urlencoded",
            body = form,
            timeoutMs = channel.timeoutMs,
        )
        if (!result.ok) {
            throw NotifySendException("HTTP ${result.status}: ${result.body.take(160)}")
        }
        val json = runCatching { JSONObject(result.body) }.getOrNull()
        if (json == null || !json.has("id")) {
            throw NotifySendException("invalid Gotify response: ${result.body.take(120)}")
        }
    }
}
