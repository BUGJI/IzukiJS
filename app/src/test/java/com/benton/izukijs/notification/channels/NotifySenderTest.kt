package com.benton.izukijs.notification.channels

import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyChannelType
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.core.notification.NotifyKind
import com.benton.izukijs.core.notification.NotifyLevel
import com.benton.izukijs.core.notification.NotifySource
import com.benton.izukijs.notification.HttpTransport
import com.benton.izukijs.notification.NotifySendException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifySenderTest {

    private fun event() = NotifyEvent(
        level = NotifyLevel.INFO,
        kind = NotifyKind.SCRIPT,
        title = "构建完成",
        text = "耗时 3s",
        source = NotifySource.SCRIPT,
        scriptName = "demo",
    )

    private fun channel(
        type: NotifyChannelType,
        block: NotifyChannel.() -> NotifyChannel,
    ): NotifyChannel = NotifyChannel(id = "c1", type = type).block()

    @Test
    fun webhookSendsTemplateAndHeaders() {
        val transport = FakeNotifyTransport()
        val channel = channel(NotifyChannelType.WEBHOOK) {
            copy(
                url = "https://example.test/hook",
                headers = "X-Test: 1",
                bodyTemplate = """{"title":"[title]","text":"[content]"}""",
            )
        }

        WebhookSender(transport).send(channel, event())

        val request = transport.requests.single()
        assertEquals("https://example.test/hook", request.url)
        assertEquals("POST", request.method)
        assertEquals("1", request.headers["X-Test"])
        assertEquals("application/json", request.headers["Content-Type"])
        assertTrue(request.body!!.contains("构建完成"))
    }

    @Test
    fun webhookChecksExpectedResponseKeyword() {
        val transport = FakeNotifyTransport { HttpTransport.Result(200, "not-ok") }
        val channel = channel(NotifyChannelType.WEBHOOK) {
            copy(url = "https://example.test/hook", config = mapOf("response" to "success"))
        }

        assertThrows(NotifySendException::class.java) {
            WebhookSender(transport).send(channel, event())
        }
    }

    @Test
    fun barkBuildsPushPayload() {
        val transport = FakeNotifyTransport()
        val channel = channel(NotifyChannelType.BARK) {
            copy(deviceKey = "dev-key", group = "ci")
        }

        BarkSender(transport).send(channel, event())

        val request = transport.requests.single()
        assertEquals("https://api.day.app/push", request.url)
        val body = JSONObject(request.body!!)
        assertEquals("dev-key", body.getString("device_key"))
        assertEquals("构建完成", body.getString("title"))
        assertEquals("ci", body.getString("group"))
    }

    @Test
    fun telegramUsesBotTokenAndChatId() {
        val transport = FakeNotifyTransport()
        val channel = channel(NotifyChannelType.TELEGRAM) {
            copy(botToken = "bot-token", chatId = "42")
        }

        TelegramSender(transport).send(channel, event())

        val request = transport.requests.single()
        assertEquals("https://api.telegram.org/botbot-token/sendMessage", request.url)
        assertEquals("42", JSONObject(request.body!!).getString("chat_id"))
    }

    @Test
    fun dingtalkReportsBusinessError() {
        val transport = FakeNotifyTransport {
            HttpTransport.Result(200, """{"errcode":310000,"errmsg":"invalid token"}""")
        }
        val channel = channel(NotifyChannelType.DINGTALK_GROUP) {
            copy(config = mapOf("token" to "abc"))
        }

        val error = assertThrows(NotifySendException::class.java) {
            DingtalkSender(transport).send(channel, event())
        }
        assertTrue(error.message!!.contains("errcode=310000"))
    }

    @Test
    fun feishuSignsAndSendsText() {
        val transport = FakeNotifyTransport { HttpTransport.Result(200, """{"code":0}""") }
        val channel = channel(NotifyChannelType.FEISHU_ROBOT) {
            copy(config = mapOf("webhook" to "https://feishu.test/hook", "secret" to "s"))
        }

        FeishuSender(transport).send(channel, event())

        val body = JSONObject(transport.requests.single().body!!)
        assertEquals("text", body.getString("msg_type"))
        assertTrue(body.has("sign"))
    }

    @Test
    fun gotifyRequiresResponseId() {
        val transport = FakeNotifyTransport { HttpTransport.Result(200, """{"id":1}""") }
        val channel = channel(NotifyChannelType.GOTIFY) {
            copy(config = mapOf("webServer" to "https://gotify.test", "token" to "tk"))
        }

        GotifySender(transport).send(channel, event())

        assertTrue(transport.requests.single().url.contains("token=tk"))
    }

    @Test
    fun registryRejectsLocalChannel() {
        val registry = NotifySenderRegistry(FakeNotifyTransport())
        assertThrows(NotifySendException::class.java) {
            registry.send(NotifyChannel(id = "local", type = NotifyChannelType.LOCAL), event())
        }
    }
}
