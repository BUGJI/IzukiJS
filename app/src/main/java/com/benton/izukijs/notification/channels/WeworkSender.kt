package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifyTransport
import org.json.JSONArray
import org.json.JSONObject

internal class WeworkSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        val webHook = channel.configValue("webHook")
        if (webHook.isEmpty()) throw NotifySendException("missing WeCom webhook")
        val markdown = channel.configValue("msgType").equals("markdown", ignoreCase = true)
        val body = JSONObject().apply {
            if (markdown) {
                put("msgtype", "markdown")
                put("markdown", JSONObject().put("content", joinTitleText(event)))
            } else {
                put("msgtype", "text")
                put(
                    "text",
                    JSONObject().apply {
                        put("content", joinTitleText(event))
                        channel.configValue("atUserIds").splitList().takeIf { it.isNotEmpty() }
                            ?.let { put("mentioned_list", JSONArray(it)) }
                        channel.configValue("atMobiles").splitList().takeIf { it.isNotEmpty() }
                            ?.let { put("mentioned_mobile_list", JSONArray(it)) }
                    },
                )
            }
        }
        requireJsonField(
            transport.request(
                url = webHook,
                contentType = "application/json",
                body = body.toString(),
                timeoutMs = channel.timeoutMs,
            ),
            "errcode",
            0,
        )
    }
}
