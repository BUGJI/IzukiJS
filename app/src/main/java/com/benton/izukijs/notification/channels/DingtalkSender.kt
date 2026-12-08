package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifySigning
import com.benton.izukijs.notification.NotifyTransport
import org.json.JSONArray
import org.json.JSONObject

internal class DingtalkSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        val token = channel.configValue("token")
        if (token.isEmpty()) throw NotifySendException("missing DingTalk token")
        var url = if (token.startsWith("http", ignoreCase = true)) {
            token
        } else {
            "https://oapi.dingtalk.com/robot/send?access_token=$token"
        }
        val secret = channel.configValue("secret")
        if (secret.isNotEmpty()) {
            val timestamp = System.currentTimeMillis()
            val sign = NotifySigning.urlEncode(
                NotifySigning.hmacSha256Base64(secret, "$timestamp\n$secret"),
            )
            url += (if (url.contains('?')) "&" else "?") + "timestamp=$timestamp&sign=$sign"
        }
        val markdown = channel.configValue("msgtype").equals("markdown", ignoreCase = true)
        val body = JSONObject().apply {
            if (markdown) {
                put("msgtype", "markdown")
                put(
                    "markdown",
                    JSONObject().apply {
                        put("title", channel.renderTitle(event))
                        put("text", joinTitleText(event))
                    },
                )
            } else {
                put("msgtype", "text")
                put("text", JSONObject().put("content", joinTitleText(event)))
            }
            put(
                "at",
                JSONObject().apply {
                    put("isAtAll", channel.configValue("atAll").toBoolean())
                    channel.configValue("atMobiles").splitList().takeIf { it.isNotEmpty() }
                        ?.let { put("atMobiles", JSONArray(it)) }
                    channel.configValue("atDingtalkIds").splitList().takeIf { it.isNotEmpty() }
                        ?.let { put("atDingtalkIds", JSONArray(it)) }
                },
            )
        }
        requireJsonField(
            transport.request(
                url = url,
                contentType = "application/json",
                body = body.toString(),
                timeoutMs = channel.timeoutMs,
            ),
            "errcode",
            0,
        )
    }
}
