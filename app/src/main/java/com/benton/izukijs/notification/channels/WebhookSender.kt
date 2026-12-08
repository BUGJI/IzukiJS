package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.core.notification.NotifyTemplate
import com.benton.izukijs.notification.HttpTransport
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifySigning
import com.benton.izukijs.notification.NotifyTransport

/** 通用 Webhook：支持模板、签名、GET/HEAD 查询串与响应关键字校验。 */
internal class WebhookSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        val url = channel.url.trim()
        if (url.isEmpty()) throw NotifySendException("missing webhook url")
        val headers = HttpTransport.parseHeaders(channel.headers).toMutableMap()
        if (channel.contentType.isNotBlank()) headers["Content-Type"] = channel.contentType

        val timestamp = System.currentTimeMillis()
        val secret = channel.configValue("secret")
        val sign = if (secret.isNotEmpty()) {
            NotifySigning.urlEncode(
                NotifySigning.hmacSha256Base64(secret, "$timestamp\n$secret"),
            )
        } else {
            ""
        }
        val body = channel.bodyTemplate.takeIf { it.isNotBlank() }
            ?.let { renderWebhookTemplate(it, event, timestamp, sign) }
            ?: defaultWebhookBody(event, timestamp, sign)

        val method = channel.method.trim().uppercase().ifEmpty { "POST" }
        val noBodyMethod = method == "GET" || method == "HEAD"
        // GET / HEAD 无法携带请求体：把 `a=1&b=2` 形式追加到 URL。
        val requestUrl = if (noBodyMethod && body.isNotBlank() &&
            !body.startsWith("{") && !body.startsWith("[")
        ) {
            url + (if (url.contains('?')) "&" else "?") + body
        } else {
            url
        }
        val result = transport.request(
            url = requestUrl,
            method = method,
            headers = headers,
            body = body.takeIf { !noBodyMethod },
            timeoutMs = channel.timeoutMs,
        )
        requireOk(result)
        val expected = channel.configValue("response")
        if (expected.isNotEmpty() && !result.body.contains(expected)) {
            throw NotifySendException("response mismatch: ${result.body.take(120)}")
        }
    }

    private fun renderWebhookTemplate(
        template: String,
        event: NotifyEvent,
        timestamp: Long,
        sign: String,
    ): String = NotifyTemplate.render(template, event)
        .replace("{{timestamp}}", timestamp.toString())
        .replace("{{sign}}", sign)
        .replace("[timestamp]", timestamp.toString())
        .replace("[sign]", sign)
        .replace("[title]", event.title)
        .replace("[content]", event.text)
        .replace("[msg]", event.text)
        .replace("[from]", event.scriptName.orEmpty())
}
