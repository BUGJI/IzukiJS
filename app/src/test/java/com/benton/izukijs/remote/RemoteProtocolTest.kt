package com.benton.izukijs.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteProtocolTest {

    private val config = RemoteConfig(
        enabled = true,
        serverUrl = "wss://control.example.com/v1/device",
        deviceId = "dev_test",
        deviceSecret = "super-secret",
        grants = RemoteGrantPreset.STANDARD.grants,
    )

    @Test
    fun helloCarriesProtocolIdentityAndGrants() {
        val hello = RemoteProtocol.buildHello(
            id = 1,
            config = config,
            appVersion = "1.2.7",
            androidSdk = 37,
            model = "Pixel 8",
            locale = "zh-CN",
            capabilities = listOf("GESTURE", "SCREENSHOT"),
            backends = listOf("ACCESSIBILITY"),
            timeMs = 1_764_720_000_000,
        )

        assertEquals("2.0", hello.getString("jsonrpc"))
        assertEquals("hello", hello.getString("method"))
        assertEquals(1L, hello.getLong("id"))
        val params = hello.getJSONObject("params")
        assertEquals(RemoteProtocol.VERSION, params.getString("protocol"))
        assertEquals("dev_test", params.getString("device_id"))
        assertEquals(1_764_720_000_000, params.getLong("time_ms"))
        // org.json 的 JSONArray 不保证值相等语义，比较序列化结果。
        assertEquals(
            JSONArray(config.wireGrants).toString(),
            params.getJSONArray("grants").toString(),
        )
        assertEquals(
            JSONArray(listOf("GESTURE", "SCREENSHOT")).toString(),
            params.getJSONArray("capabilities").toString(),
        )
        assertEquals(
            JSONArray(listOf("ACCESSIBILITY")).toString(),
            params.getJSONArray("backends").toString(),
        )
    }

    @Test
    fun helloNeverContainsDeviceSecret() {
        val hello = RemoteProtocol.buildHello(
            id = 1,
            config = config,
            appVersion = "1.2.7",
            androidSdk = 37,
            model = "Pixel 8",
            locale = "zh-CN",
            capabilities = emptyList(),
            backends = emptyList(),
            timeMs = 0,
        )

        assertFalse(hello.toString().contains("super-secret"))
        assertFalse(hello.getJSONObject("params").has("device_secret"))
    }

    @Test
    fun resumeTokenIsOptional() {
        val hello = RemoteProtocol.buildHello(
            id = 1,
            config = config,
            appVersion = "1.2.7",
            androidSdk = 37,
            model = "Pixel 8",
            locale = "zh-CN",
            capabilities = emptyList(),
            backends = emptyList(),
            timeMs = 0,
        )
        assertFalse(hello.getJSONObject("params").has("resume_token"))

        val resumed = RemoteProtocol.buildHello(
            id = 1,
            config = config.copy(resumeToken = "rt_1"),
            appVersion = "1.2.7",
            androidSdk = 37,
            model = "Pixel 8",
            locale = "zh-CN",
            capabilities = emptyList(),
            backends = emptyList(),
            timeMs = 0,
        )
        assertEquals("rt_1", resumed.getJSONObject("params").getString("resume_token"))
    }

    @Test
    fun parseWelcomeReadsLimitsAndGrants() {
        val message = JSONObject(
            """
            {
              "jsonrpc": "2.0",
              "id": 1,
              "result": {
                "ok": true,
                "session_id": "sess_1",
                "server_time_ms": 1764720000456,
                "heartbeat_ms": 15000,
                "max_inflight": 4,
                "granted": ["observe", "input"],
                "resume_token": "rt_2"
              }
            }
            """.trimIndent(),
        )

        val welcome = RemoteProtocol.parseWelcome(message)!!
        assertEquals("sess_1", welcome.sessionId)
        assertEquals(15_000L, welcome.heartbeatMs)
        assertEquals(4, welcome.maxInflight)
        assertEquals(setOf("observe", "input"), welcome.granted)
        assertEquals("rt_2", welcome.resumeToken)
    }

    @Test
    fun heartbeatIsClampedToSafeRange() {
        val message = JSONObject(
            """{"result":{"ok":true,"heartbeat_ms":1,"session_id":"s"}}""",
        )
        assertEquals(5_000L, RemoteProtocol.parseWelcome(message)!!.heartbeatMs)

        val tooLong = JSONObject(
            """{"result":{"ok":true,"heartbeat_ms":9999999,"session_id":"s"}}""",
        )
        assertEquals(60_000L, RemoteProtocol.parseWelcome(tooLong)!!.heartbeatMs)
    }

    @Test
    fun parseWelcomeRejectsFailedResult() {
        assertNull(
            RemoteProtocol.parseWelcome(
                JSONObject("""{"result":{"ok":false,"error":{"message":"no"}}}"""),
            ),
        )
    }

    @Test
    fun errorMessagePrefersProtocolErrorThenBusinessError() {
        assertEquals(
            "bad（-32602）",
            RemoteProtocol.errorMessage(
                JSONObject("""{"error":{"code":-32602,"message":"bad"}}"""),
            ),
        )
        assertEquals(
            "grant_required",
            RemoteProtocol.errorMessage(
                JSONObject("""{"result":{"ok":false,"error":{"message":"grant_required"}}}"""),
            ),
        )
        assertNull(RemoteProtocol.errorMessage(JSONObject("""{"result":{"ok":true}}""")))
    }

    @Test
    fun backoffGrowsAndCaps() {
        val middle = { 0.5 }
        assertEquals(1_000L, RemoteProtocol.backoffDelayMs(1, random = middle))
        assertEquals(2_000L, RemoteProtocol.backoffDelayMs(2, random = middle))
        assertEquals(4_000L, RemoteProtocol.backoffDelayMs(3, random = middle))
        assertEquals(60_000L, RemoteProtocol.backoffDelayMs(10, random = middle))
        assertEquals(60_000L, RemoteProtocol.backoffDelayMs(99, random = middle))
    }

    @Test
    fun backoffStaysWithinJitterBounds() {
        assertEquals(800L, RemoteProtocol.backoffDelayMs(1, random = { 0.0 }))
        assertEquals(1_200L, RemoteProtocol.backoffDelayMs(1, random = { 1.0 }))
    }

    @Test
    fun onlyWssIsAllowedUnlessInsecureIsExplicitlyEnabled() {
        assertTrue(RemoteProtocol.isAllowedServerUrl("wss://example.com/v1/device", false))
        assertFalse(RemoteProtocol.isAllowedServerUrl("ws://example.com/v1/device", false))
        assertTrue(RemoteProtocol.isAllowedServerUrl("ws://example.com/v1/device", true))
        assertFalse(RemoteProtocol.isAllowedServerUrl("https://example.com/v1/device", false))
        assertFalse(RemoteProtocol.isAllowedServerUrl("", true))
    }
}
