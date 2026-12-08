package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.core.notification.NotifyTemplate
import com.benton.izukijs.notification.HttpTransport
import com.benton.izukijs.notification.NotifySendException
import org.json.JSONArray
import org.json.JSONObject

/**
 * 各远程通知渠道共用的配置读取、模板渲染与响应校验。
 *
 * 与具体渠道解耦后，sender 只描述「请求长什么样」，错误文案和 JSON 结构保持一致。
 */
internal fun NotifyChannel.configValue(key: String): String = config[key].orEmpty().trim()

internal fun NotifyChannel.renderTitle(event: NotifyEvent): String {
    val template = configValue("titleTemplate")
    val base = if (template.isNotEmpty()) NotifyTemplate.render(template, event) else event.title
    return base.ifBlank { event.title }.ifBlank { "Izuki JS" }
}

internal fun joinTitleText(event: NotifyEvent): String =
    listOf(event.title, event.text).filter { it.isNotBlank() }.joinToString("\n")

internal fun String.splitList(): List<String> =
    split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }

internal fun chipText(channel: NotifyChannel, event: NotifyEvent): String {
    val prefix = buildString {
        if (channel.configValue("atAll").toBoolean()) append("<at user_id=\"all\"></at> ")
        channel.configValue("atOpenIds").splitList().forEach {
            append("<at user_id=\"$it\"></at> ")
        }
    }
    return prefix + joinTitleText(event)
}

internal fun feishuCard(channel: NotifyChannel, event: NotifyEvent): JSONObject {
    val custom = channel.configValue("messageCard")
    if (custom.isNotEmpty()) {
        runCatching { JSONObject(NotifyTemplate.render(custom, event)) }.getOrNull()?.let { return it }
    }
    return JSONObject().apply {
        put("config", JSONObject().put("wide_screen_mode", true))
        put(
            "header",
            JSONObject().put(
                "title",
                JSONObject().apply {
                    put("tag", "plain_text")
                    put("content", channel.renderTitle(event))
                },
            ),
        )
        put(
            "elements",
            JSONArray().put(
                JSONObject().apply {
                    put("tag", "div")
                    put(
                        "text",
                        JSONObject().apply {
                            put("tag", "lark_md")
                            put("content", event.text)
                        },
                    )
                },
            ),
        )
    }
}

internal fun requireJsonField(result: HttpTransport.Result, field: String, expected: Int) {
    if (!result.ok) throw NotifySendException("HTTP ${result.status}: ${result.body.take(160)}")
    val json = runCatching { JSONObject(result.body) }.getOrNull()
        ?: throw NotifySendException("invalid response: ${result.body.take(120)}")
    val code = json.optInt(field, Int.MIN_VALUE)
    if (code != expected) {
        val detail = json.optString("errmsg").ifBlank { json.optString("msg") }.take(120)
        throw NotifySendException("$field=$code $detail".trim())
    }
}

internal fun requireFeishu(result: HttpTransport.Result) {
    if (!result.ok) throw NotifySendException("HTTP ${result.status}: ${result.body.take(160)}")
    val json = runCatching { JSONObject(result.body) }.getOrNull()
        ?: throw NotifySendException("invalid response: ${result.body.take(120)}")
    val code = when {
        json.has("code") -> json.optInt("code", -1)
        json.has("StatusCode") -> json.optInt("StatusCode", -1)
        else -> 0
    }
    if (code != 0) {
        val detail = json.optString("msg")
            .ifBlank { json.optString("StatusMessage") }
            .take(120)
        throw NotifySendException("code=$code $detail".trim())
    }
}

internal fun defaultWebhookBody(
    event: NotifyEvent,
    timestamp: Long,
    sign: String,
): String = JSONObject().apply {
    put("title", event.title)
    put("text", event.text)
    put("level", event.level.key)
    put("kind", event.kind.key)
    put("source", event.source.key)
    put("script", event.scriptName.orEmpty())
    put("status", event.runStatus.orEmpty())
    put("durationMs", event.durationMs)
    put("time", event.timestamp)
    put("timestamp", timestamp)
    if (sign.isNotEmpty()) put("sign", sign)
    if (!event.errorTail.isNullOrBlank()) put("error", event.errorTail)
    if (event.tags.isNotEmpty()) {
        put("tags", JSONArray().apply { event.tags.forEach { put(it) } })
    }
}.toString()

internal fun requireOk(result: HttpTransport.Result) {
    if (!result.ok) {
        throw NotifySendException("HTTP ${result.status}: ${result.body.take(160)}")
    }
}
