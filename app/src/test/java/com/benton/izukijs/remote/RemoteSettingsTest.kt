package com.benton.izukijs.remote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSettingsTest {

    @Test
    fun masksSecretsRecursively() {
        val source = JSONObject(
            """
            {
              "apiKey": "secret",
              "plain": "visible",
              "emptySecret": "",
              "nested": {"token": "nested-secret", "name": "n"},
              "channels": [{"token": "channel-secret", "name": "channel"}]
            }
            """.trimIndent(),
        )

        val masked = RemoteSettingsJson.maskObject(source)
        assertEquals("***", masked.getString("apiKey"))
        assertEquals("visible", masked.getString("plain"))
        assertEquals("", masked.getString("emptySecret"))
        assertEquals("***", masked.getJSONObject("nested").getString("token"))
        assertEquals("n", masked.getJSONObject("nested").getString("name"))
        val channel = masked.getJSONArray("channels").getJSONObject(0)
        assertEquals("***", channel.getString("token"))
        assertEquals("channel", channel.getString("name"))
    }

    @Test
    fun maskedWriteKeepsCurrentSecretAndOnlyReportsRealChanges() {
        val current = JSONObject(
            """
            {
              "apiKey": "real-key",
              "plain": "old",
              "nested": {"token": "nested-real", "name": "old"},
              "channels": [{"token": "channel-real", "name": "old"}]
            }
            """.trimIndent(),
        )
        val incoming = JSONObject(
            """
            {
              "apiKey": "***",
              "plain": "changed",
              "nested": {"token": "***", "name": "new"},
              "channels": [{"token": "***", "name": "new"}]
            }
            """.trimIndent(),
        )

        val merged = RemoteSettingsJson.mergeMaskedObject(incoming, current)
        assertEquals("real-key", merged.getString("apiKey"))
        assertEquals("changed", merged.getString("plain"))
        assertEquals("nested-real", merged.getJSONObject("nested").getString("token"))
        assertEquals("channel-real", merged.getJSONArray("channels").getJSONObject(0).getString("token"))

        val changed = RemoteSettingsJson.changedFields(merged, current)
        assertFalse(changed.has("apiKey"))
        assertEquals("changed", changed.getString("plain"))
        assertEquals("new", changed.getJSONObject("nested").getString("name"))
        assertEquals("new", changed.getJSONArray("channels").getJSONObject(0).getString("name"))
    }

    @Test
    fun maskedOnlyWriteIsNotTreatedAsAChange() {
        val current = JSONObject("""{"apiKey":"real-key","plain":"same"}""")
        val incoming = JSONObject("""{"apiKey":"***"}""")
        val merged = RemoteSettingsJson.mergeMaskedObject(incoming, current)
        val changed = RemoteSettingsJson.changedFields(merged, current)
        assertEquals(0, changed.length())
    }

    @Test
    fun secretDetectionCoversCommonFieldNames() {
        assertTrue(RemoteSettingsMetadata.isSecret("token"))
        assertTrue(RemoteSettingsMetadata.isSecret("mcpToken"))
        assertTrue(RemoteSettingsMetadata.isSecret("apiKey"))
        assertTrue(RemoteSettingsMetadata.isSecret("secretKey"))
        assertTrue(RemoteSettingsMetadata.isSecret("headerValue"))
        assertTrue(RemoteSettingsMetadata.isSecret("password"))
        assertFalse(RemoteSettingsMetadata.isSecret("readMode"))
        assertFalse(RemoteSettingsMetadata.isSecret("pipOnHome"))
        assertFalse(RemoteSettingsMetadata.isSecret("volumeKeyStopKey"))
    }

    @Test
    fun riskLevelsMatchDocumentedPolicy() {
        assertEquals("critical", RemoteSettingsMetadata.risk("mcp", "allowDangerousShell"))
        assertEquals("critical", RemoteSettingsMetadata.risk("mcp", "token"))
        assertEquals("critical", RemoteSettingsMetadata.risk("remote", "serverUrl"))
        assertEquals("high", RemoteSettingsMetadata.risk("developer", "agentClickMs"))
        assertEquals("high", RemoteSettingsMetadata.risk("mcp", "allowShell"))
        assertEquals("medium", RemoteSettingsMetadata.risk("mcp", "port"))
        assertEquals("low", RemoteSettingsMetadata.risk("controller", "readMode"))
    }

    @Test
    fun schemaHintsCoverEnumsAndRestart() {
        assertTrue(
            RemoteSettingsMetadata.enumValues("controller", "readMode")
                ?.contains("ACCESSIBILITY") == true,
        )
        assertTrue(RemoteSettingsMetadata.restartRequired("mcp", "port"))
        assertFalse(RemoteSettingsMetadata.restartRequired("mcp", "allowShell"))
        assertEquals("bool", RemoteSettingsMetadata.typeOf(true))
        assertEquals("int", RemoteSettingsMetadata.typeOf(1))
        assertEquals("number", RemoteSettingsMetadata.typeOf(1.5))
        assertEquals("object", RemoteSettingsMetadata.typeOf(JSONObject()))
        assertEquals("array", RemoteSettingsMetadata.typeOf(JSONArray()))
        assertEquals("string", RemoteSettingsMetadata.typeOf("x"))
    }
}
