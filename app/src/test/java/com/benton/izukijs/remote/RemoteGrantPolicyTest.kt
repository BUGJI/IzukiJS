package com.benton.izukijs.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteGrantPolicyTest {

    private fun call(name: String, args: JSONObject = JSONObject()): JSONObject =
        JSONObject().put("name", name).put("arguments", args)

    @Test
    fun observeMethodsRequireObserve() {
        assertEquals(
            setOf(RemoteGrant.OBSERVE),
            RemoteGrantPolicy.required("observe.screenshot", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.OBSERVE),
            RemoteGrantPolicy.required("observe.ocr", JSONObject()),
        )
    }

    @Test
    fun inputMethodsRequireInput() {
        assertEquals(
            setOf(RemoteGrant.INPUT),
            RemoteGrantPolicy.required("input.tap", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.INPUT),
            RemoteGrantPolicy.required("input.gesture", JSONObject()),
        )
    }

    @Test
    fun appStopRequiresAppAndShell() {
        assertEquals(
            setOf(RemoteGrant.APP, RemoteGrant.SHELL),
            RemoteGrantPolicy.required("app.stop", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.APP),
            RemoteGrantPolicy.required("app.launch", JSONObject()),
        )
    }

    @Test
    fun fileMethodsMapToReadWriteGrants() {
        assertEquals(
            setOf(RemoteGrant.FILES_READ),
            RemoteGrantPolicy.required("file.list", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.FILES_READ),
            RemoteGrantPolicy.required("file.download.init", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.FILES_WRITE),
            RemoteGrantPolicy.required("file.write", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.FILES_WRITE),
            RemoteGrantPolicy.required("file.upload.init", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.FILES_WRITE),
            RemoteGrantPolicy.required("file.delete", JSONObject()),
        )
        assertTrue(RemoteGrantPolicy.required("file.ack", JSONObject()).isEmpty())
    }

    @Test
    fun appInstallNeedsDangerousAndShell() {
        assertEquals(
            setOf(RemoteGrant.APP_DANGEROUS, RemoteGrant.SHELL),
            RemoteGrantPolicy.required("app.install", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.APP_DANGEROUS, RemoteGrant.SHELL),
            RemoteGrantPolicy.required("app.uninstall", JSONObject()),
        )
    }

    @Test
    fun streamMethodsRequireStreamGrant() {
        assertEquals(
            setOf(RemoteGrant.STREAM),
            RemoteGrantPolicy.required("stream.thumbnail.start", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.STREAM),
            RemoteGrantPolicy.required("stream.video.start", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.STREAM),
            RemoteGrantPolicy.required("stream.ack", JSONObject()),
        )
    }

    @Test
    fun settingsRequireSettingsGrant() {
        assertEquals(
            setOf(RemoteGrant.SETTINGS),
            RemoteGrantPolicy.required("settings.get", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.SETTINGS),
            RemoteGrantPolicy.required("settings.import", JSONObject()),
        )
    }

    @Test
    fun sessionRequiresScripts() {
        assertEquals(
            setOf(RemoteGrant.SCRIPTS),
            RemoteGrantPolicy.required("session.run", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.SCRIPTS),
            RemoteGrantPolicy.required("session.stop", JSONObject()),
        )
        // 写环境变量同时修改脚本目录与设置，按文档要求双重授权。
        assertEquals(
            setOf(RemoteGrant.SCRIPTS, RemoteGrant.SETTINGS),
            RemoteGrantPolicy.required("session.env.set", JSONObject()),
        )
    }

    @Test
    fun toolCallUsesUnderlyingToolGrant() {
        assertEquals(
            setOf(RemoteGrant.INPUT),
            RemoteGrantPolicy.required("tool.call", call("click")),
        )
        assertEquals(
            setOf(RemoteGrant.OBSERVE),
            RemoteGrantPolicy.required("tool.call", call("screenshot")),
        )
        assertEquals(
            setOf(RemoteGrant.SHELL),
            RemoteGrantPolicy.required("tool.call", call("shell")),
        )
        assertEquals(
            setOf(RemoteGrant.SCRIPTS),
            RemoteGrantPolicy.required("tool.call", call("run_script")),
        )
    }

    @Test
    fun batchUnionsNestedGrants() {
        val actions = JSONObject(
            """
            {"actions": [
              {"tool": "click"},
              {"tool": "screenshot"},
              {"tool": "app", "arguments": {"action": "launch"}}
            ]}
            """.trimIndent(),
        )
        assertEquals(
            setOf(RemoteGrant.INPUT, RemoteGrant.OBSERVE, RemoteGrant.APP),
            RemoteGrantPolicy.required("tool.call", call("batch", actions)),
        )
    }

    @Test
    fun virtualScreenUsesStreamAndInputGrants() {
        assertEquals(
            setOf(RemoteGrant.STREAM),
            RemoteGrantPolicy.forTool("virtual_screen", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.INPUT),
            RemoteGrantPolicy.forTool("virtual_screen_input", JSONObject()),
        )
        assertEquals(
            setOf(RemoteGrant.INPUT),
            RemoteGrantPolicy.forTool("notification_action", JSONObject()),
        )
    }

    @Test
    fun missingDeductsCurrentlyGrantedCapabilities() {
        val standard = RemoteGrantPreset.STANDARD.grants

        assertTrue(
            RemoteGrantPolicy.missing("observe.screenshot", JSONObject(), standard).isEmpty(),
        )
        assertTrue(
            RemoteGrantPolicy.missing("input.tap", JSONObject(), standard).isEmpty(),
        )
        assertTrue(
            RemoteGrantPolicy.missing("tool.call", call("click"), standard).isEmpty(),
        )
        // 不得因为所需 grant 非空就把已授权的方法一律拒绝。
        assertTrue(
            RemoteGrantPolicy.missing("session.run", JSONObject(), setOf(RemoteGrant.SCRIPTS)).isEmpty(),
        )
    }

    @Test
    fun highRiskOperationsRejectPartialGrants() {
        val standard = RemoteGrantPreset.STANDARD.grants

        assertEquals(
            setOf(RemoteGrant.SHELL),
            RemoteGrantPolicy.missing("tool.call", call("shell"), standard),
        )
        assertEquals(
            setOf(RemoteGrant.UNLOCK),
            RemoteGrantPolicy.missing("tool.call", call("unlock"), standard),
        )
        assertEquals(
            setOf(RemoteGrant.APP_DANGEROUS),
            RemoteGrantPolicy.missing(
                "app.install",
                JSONObject(),
                standard + RemoteGrant.SHELL,
            ),
        )
        assertEquals(
            setOf(RemoteGrant.INPUT, RemoteGrant.SHELL),
            RemoteGrantPolicy.missing(
                "tool.call",
                call(
                    "batch",
                    JSONObject(
                        """{"actions":[{"tool":"screenshot"},{"tool":"click"},{"tool":"shell"}]}""",
                    ),
                ),
                setOf(RemoteGrant.OBSERVE),
            ),
        )
    }

    @Test
    fun readOnlySystemMethodsNeedNoGrant() {
        val methods = listOf(
            "system.info",
            "system.capabilities",
            "system.clock.sync",
            "system.logs.tail",
            "system.get_result",
            "system.list_operations",
        )
        methods.forEach { method ->
            assertTrue(
                "unexpected grant for $method: ${RemoteGrantPolicy.required(method, JSONObject())}",
                RemoteGrantPolicy.required(method, JSONObject()).isEmpty(),
            )
        }
    }

    @Test
    fun unknownToolNeedsNoGrant() {
        assertTrue(RemoteGrantPolicy.forTool("not_a_tool", JSONObject()).isEmpty())
    }
}
