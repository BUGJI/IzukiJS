package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifySigning
import com.benton.izukijs.notification.NotifyTransport

internal class ServerChanSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        val sendKey = channel.configValue("sendKey")
        if (sendKey.isEmpty()) throw NotifySendException("missing ServerChan send key")
        val digits = Regex("^sctp(\\d+)t").find(sendKey)?.groupValues?.getOrNull(1)
        val url = if (digits != null) {
            "https://$digits.push.ft07.com/send/$sendKey.send"
        } else {
            "https://sctapi.ftqq.com/$sendKey.send"
        }
        val form = NotifySigning.formBody(
            mapOf(
                "title" to channel.renderTitle(event),
                "desp" to event.text,
                "channel" to channel.configValue("channel"),
                "group" to channel.configValue("openid"),
            ),
        )
        requireJsonField(
            transport.request(
                url = url,
                contentType = "application/x-www-form-urlencoded",
                body = form,
                timeoutMs = channel.timeoutMs,
            ),
            "code",
            0,
        )
    }
}
