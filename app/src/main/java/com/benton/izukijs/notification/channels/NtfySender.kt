package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifyTransport

internal class NtfySender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        if (channel.topic.isBlank()) throw NotifySendException("missing ntfy topic")
        val base = channel.url.trim().ifBlank { "https://ntfy.sh" }.trimEnd('/')
        val headers = mutableMapOf("Title" to event.title.replace('\n', ' '))
        if (channel.priority.isNotBlank()) headers["Priority"] = channel.priority
        if (event.tags.isNotEmpty()) headers["Tags"] = event.tags.joinToString(",")
        if (channel.token.isNotBlank()) headers["Authorization"] = "Bearer ${channel.token}"
        requireOk(
            transport.request(
                url = "$base/${channel.topic.trim('/')}",
                contentType = "text/plain; charset=utf-8",
                headers = headers,
                body = event.text,
                timeoutMs = channel.timeoutMs,
            ),
        )
    }
}
