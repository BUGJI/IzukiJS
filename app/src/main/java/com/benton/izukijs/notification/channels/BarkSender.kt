package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.core.notification.NotifyLevel
import com.benton.izukijs.core.notification.NotifyTemplate
import com.benton.izukijs.notification.NotifyCodeDetection
import com.benton.izukijs.notification.NotifyCrypto
import com.benton.izukijs.notification.NotifySendException
import com.benton.izukijs.notification.NotifySigning
import com.benton.izukijs.notification.NotifyTransport
import org.json.JSONObject

/** Bark：支持分组 / 图标 / 自动复制验证码，以及可选的 AES / GCM 加密推送。 */
internal class BarkSender(private val transport: NotifyTransport) : NotifySender {

    override fun send(channel: NotifyChannel, event: NotifyEvent) {
        if (channel.deviceKey.isBlank()) throw NotifySendException("missing Bark device key")
        val base = channel.url.trim().ifBlank { "https://api.day.app" }.trimEnd('/')
        val barkTitle = channel.configValue("title")
            .takeIf { it.isNotEmpty() }
            ?.let { NotifyTemplate.render(it, event) }
            ?.ifBlank { null }
            ?: event.title
        val body = JSONObject().apply {
            put("device_key", channel.deviceKey)
            put("title", barkTitle)
            put("body", event.text)
            put("isArchive", 1)
            if (channel.group.isNotBlank()) put("group", channel.group)
            if (channel.icon.isNotBlank()) put("icon", channel.icon)
            if (channel.sound.isNotBlank()) put("sound", channel.sound)
            channel.configValue("badge").takeIf { it.isNotEmpty() }?.let { put("badge", it) }
            val configuredLevel = channel.configValue("level")
            put(
                "level",
                if (configuredLevel.isNotEmpty()) {
                    configuredLevel
                } else {
                    when (event.level) {
                        NotifyLevel.INFO -> "passive"
                        else -> "active"
                    }
                },
            )
            channel.configValue("urlAction").takeIf { it.isNotEmpty() }?.let {
                put("url", NotifyTemplate.render(it, event))
            }
            channel.configValue("call").takeIf { it.isNotEmpty() }?.let { put("call", it) }

            val autoCopy = channel.configValue("autoCopy")
            if (autoCopy.isNotEmpty()) {
                put("copy", NotifyTemplate.render(autoCopy, event))
                put("autoCopy", 1)
            } else {
                NotifyCodeDetection.detect(event.text)?.let {
                    put("copy", it)
                    put("autoCopy", 1)
                }
            }
        }

        val transformation = channel.configValue("transformation")
        val encryptionKey = channel.configValue("key")
        val encrypted = transformation.isNotEmpty() &&
            !transformation.equals("none", ignoreCase = true) &&
            encryptionKey.isNotEmpty()
        if (!encrypted) {
            requireOk(
                transport.request(
                    url = "$base/push",
                    contentType = "application/json",
                    body = body.toString(),
                    timeoutMs = channel.timeoutMs,
                ),
            )
            return
        }
        val ivLength = if (transformation.contains("GCM", ignoreCase = true)) 12 else 16
        val iv = channel.configValue("iv").ifBlank { NotifyCrypto.randomAlphaNum(ivLength) }
        val cipherText = NotifyCrypto.encryptBase64(
            plain = body.toString(),
            transformation = transformation,
            key = encryptionKey,
            iv = iv,
        )
        requireOk(
            transport.request(
                url = "$base/${channel.deviceKey.trim('/')}",
                contentType = "application/x-www-form-urlencoded",
                body = NotifySigning.formBody(mapOf("iv" to iv, "ciphertext" to cipherText)),
                timeoutMs = channel.timeoutMs,
            ),
        )
    }
}
