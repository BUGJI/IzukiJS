package com.benton.izukijs.runtime.api

import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.DeviceController
import com.benton.izukijs.controller.ShellResult
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.log.LogLevel
import com.benton.izukijs.core.net.HttpSettings
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 公共脚本 API 的元数据与可观察行为一致性测试。
 *
 * 只验证稳定契约（参数、返回结构、失败降级），不依赖真机或网络。
 */
class ScriptApiCompatibilityTest {

    private fun logBus(): LogBus = LogBus(
        clock = { 0L },
        elapsed = { 0L },
        logcat = { _: LogLevel, _: String -> },
        emitIntervalMs = 0L,
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    private class TestShellController(
        private val result: ShellResult?,
    ) : DeviceController {
        override val mode: ControlMode = ControlMode.SHIZUKU
        override fun capabilities(): Set<Capability> = setOf(Capability.SHELL)
        override fun isReady(): Boolean = true
        override fun shell(cmd: String): ShellResult? = result
    }

    @Test
    fun catalogMetadataMatchesAvailabilityAndStabilityPolicy() {
        for (entry in ScriptApiCatalog.all) {
            if (entry.need == null) {
                assertEquals("${entry.name} 无 @need 应为 CORE", ApiAvailability.CORE, entry.availability)
            } else {
                assertTrue(
                    "${entry.name} 有 @need 应为 OPTIONAL / COMPAT",
                    entry.availability == ApiAvailability.OPTIONAL ||
                        entry.availability == ApiAvailability.COMPAT,
                )
            }
            if (entry.stability == ApiStability.DEPRECATED) {
                assertFalse("${entry.name} 弃用必须写 deprecationNote", entry.deprecationNote.isNullOrBlank())
            }
            assertNotNull("${entry.name} 缺失风险分级", ScriptCapabilityPolicy.policyFor(entry.name))
        }
        assertEquals(ApiAvailability.COMPAT, ScriptApiCatalog.findEntry("storages")?.availability)
        assertEquals(ApiAvailability.COMPAT, ScriptApiCatalog.findEntry("dialogs")?.availability)
        assertEquals(ApiStability.EXPERIMENTAL, ScriptApiCatalog.findEntry("ai")?.stability)
        assertTrue(
            ScriptApiCatalog.needKeys.all { need ->
                ScriptApiCatalog.namespaces.any { it.need == need }
            },
        )
    }

    @Test
    fun shellApiWithoutBackendReturnsStructuredFailure() {
        val manager = ControllerManager()
        val api = ShellApi(manager, logBus())

        assertFalse(api.available())
        assertFalse(api.isRoot())
        val result = JSONObject(api.execResult("echo hi"))
        assertFalse(result.getBoolean("ok"))
        assertEquals("", result.getString("stdout"))
        assertEquals(-1, result.getInt("exit_code"))
        assertTrue(result.getString("stderr").isNotBlank())
        assertNull(api.exec("echo hi"))
        assertEquals(-1, api.exitCode("echo hi"))
    }

    @Test
    fun shellApiWithBackendReturnsDocumentedExitContract() {
        val manager = ControllerManager()
        manager.register(
            TestShellController(ShellResult(stdout = "hi\n", stderr = "", exitCode = 0)),
        )
        val successApi = ShellApi(manager, logBus())
        assertTrue(successApi.available())
        val ok = JSONObject(successApi.execResult("echo hi"))
        assertTrue(ok.getBoolean("ok"))
        assertEquals("hi\n", ok.getString("stdout"))
        assertEquals(0, ok.getInt("exit_code"))
        assertEquals("hi\n", successApi.exec("echo hi"))
        assertEquals(0, successApi.exitCode("echo hi"))

        val failingManager = ControllerManager()
        failingManager.register(
            TestShellController(ShellResult(stdout = "", stderr = "boom", exitCode = 2)),
        )
        val failureApi = ShellApi(failingManager, logBus())
        val failed = JSONObject(failureApi.execResult("false"))
        assertFalse(failed.getBoolean("ok"))
        assertEquals(2, failed.getInt("exit_code"))
        assertEquals("boom", failed.getString("stderr"))
    }

    @Test
    fun httpApiDisabledAndDeniedHostFollowJsonErrorContract() {
        val disabled = HttpApi(logBus()) { HttpSettings(enabled = false, allowlist = "") }
        assertFalse(disabled.available())
        assertFalse(disabled.isAllowed("https://example.com/"))
        val disabledResult = JSONObject(
            disabled.requestRaw("""{"url":"https://example.com/"}"""),
        )
        assertFalse(disabledResult.getBoolean("ok"))
        assertEquals(0, disabledResult.getInt("status"))
        assertTrue(disabledResult.getString("error").contains("未启用"))

        val allowlisted = HttpApi(logBus()) {
            HttpSettings(enabled = true, allowlist = "allowed.example")
        }
        assertTrue(allowlisted.isAllowed("https://api.allowed.example/v1"))
        assertFalse(allowlisted.isAllowed("https://blocked.example/"))
        // 命中白名单拒绝时不发起任何网络连接，直接返回结构化错误。
        val deniedResult = JSONObject(
            allowlisted.requestRaw("""{"url":"https://blocked.example/"}"""),
        )
        assertFalse(deniedResult.getBoolean("ok"))
        assertEquals(0, deniedResult.getInt("status"))
        assertTrue(deniedResult.getString("error").contains("白名单"))
        // 非法 JSON / 缺 url 同样是 ok:false JSON，而不是抛异常。
        val missingUrl = JSONObject(allowlisted.requestRaw("{}"))
        assertFalse(missingUrl.getBoolean("ok"))
        assertTrue(missingUrl.getString("error").isNotBlank())
    }
}
