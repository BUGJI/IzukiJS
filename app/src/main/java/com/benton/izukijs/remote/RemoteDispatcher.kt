package com.benton.izukijs.remote

import android.os.Build
import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.core.concurrent.DeviceOperationQueue
import com.benton.izukijs.core.config.RuntimeLimits
import com.benton.izukijs.data.RunHistoryRepository
import com.benton.izukijs.data.ScriptRepository
import com.benton.izukijs.mcp.protocol.McpToolCatalog
import com.benton.izukijs.mcp.tools.McpToolResult
import com.benton.izukijs.mcp.tools.OperationRegistry
import com.benton.izukijs.mcp.tools.OperationStatus
import com.benton.izukijs.model.RunMode
import com.benton.izukijs.runtime.LogFileStore
import com.benton.izukijs.runtime.RunCompletion
import com.benton.izukijs.runtime.RunOverrides
import com.benton.izukijs.runtime.RunStartResult
import com.benton.izukijs.runtime.RunTrigger
import com.benton.izukijs.runtime.ScriptExecutionManager
import com.benton.izukijs.runtime.api.DeviceApiBundle
import com.benton.izukijs.virtualscreen.VirtualScreenManager
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * `izuki-remote/1` 的控制面路由器。
 *
 * - 设备操作统一提交到 [DeviceOperationQueue]，与 MCP 串行执行；
 * - 超过同步窗口返回 `running + request_id`，结果登记到 [OperationRegistry]；
 * - 所有写操作带 `op_id` 时做 60 秒幂等；
 * - `tool.call` 复用 MCP 工具目录，原生方法只做参数映射，不另写一套设备语义。
 */
class RemoteDispatcher(
    private val bundle: DeviceApiBundle,
    private val controllers: ControllerManager,
    private val configRepository: RemoteConfigRepository,
    private val catalog: McpToolCatalog,
    private val operations: OperationRegistry,
    private val audit: RemoteAuditLog,
    private val scriptRepository: ScriptRepository,
    private val executionManager: ScriptExecutionManager,
    private val runHistory: RunHistoryRepository,
    private val logFileStore: LogFileStore,
    private val virtualScreen: VirtualScreenManager?,
    private val settings: RemoteSettingsService,
    private val confirmations: RemoteConfirmationManager,
    private val files: RemoteFileService,
    private val streams: RemoteStreamService,
    private val deviceQueue: DeviceOperationQueue,
    private val scope: CoroutineScope,
    private val eventSink: (JSONObject) -> Unit,
    private val syncWaitMs: Long = DEFAULT_SYNC_WAIT_MS,
) {

    private val idempotency = RemoteIdempotency()

    private val subscriptions: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun onRequest(request: JSONObject, send: (JSONObject) -> Unit) {
        if (!request.has("id")) return // 设备只处理服务端请求；通知无需响应。
        val id = request.opt("id")
        val method = request.optString("method", "").trim()
        if (method.isEmpty()) {
            send(failure(id, INVALID_REQUEST, "缺少 method"))
            return
        }
        val params = request.optJSONObject("params") ?: JSONObject()

        if (method in FAST_METHODS) {
            val result = runCatching { execute(method, params) }
                .getOrElse { internalError(it) }
            send(response(id, result))
            return
        }

        val opId = params.optString("op_id", "").trim().takeIf { it.isNotEmpty() }
        if (opId != null) {
            idempotency.get(opId)?.let { cached ->
                send(response(id, JSONObject(cached.toString()).put("deduplicated", true)))
                return
            }
        }

        scope.launch {
            val executeAt = params.optLong("execute_at_ms", 0L)
            if (executeAt > 0L) {
                val waitMs = (executeAt - System.currentTimeMillis())
                    .coerceIn(0L, MAX_SCHEDULE_MS)
                if (waitMs > 0L) delay(waitMs)
            }
            val startedAt = System.currentTimeMillis()
            val requestId = operations.create(method)
            val future = try {
                deviceQueue.submit<JSONObject> {
                    runTask(method, params, requestId, startedAt)
                }
            } catch (t: Throwable) {
                operations.fail(requestId, t.message ?: "调度失败")
                send(failure(id, INTERNAL_ERROR, "工具执行异常：${t.message}"))
                return@launch
            }
            val result = try {
                withContext(Dispatchers.IO) {
                    future.get(syncWaitMs, TimeUnit.MILLISECONDS)
                }
            } catch (_: TimeoutException) {
                null
            } catch (t: Throwable) {
                internalError(t.cause ?: t)
            }
            val final = result ?: JSONObject()
                .put("ok", true)
                .put("status", "running")
                .put("request_id", requestId)
                .put("elapsed_ms", System.currentTimeMillis() - startedAt)
            opId?.let { idempotency.put(it, final) }
            send(response(id, final))
        }
    }

    fun onBinary(data: ByteArray) {
        val frame = RemoteBinary.parse(data) ?: return
        files.onBinary(frame)
    }

    fun onDisconnected() {
        files.cancelAll("disconnected")
        streams.cancelAll()
    }

    private fun runTask(
        method: String,
        params: JSONObject,
        requestId: String,
        startedAt: Long,
    ): JSONObject {
        val result = runCatching { execute(method, params) }
            .getOrElse { internalError(it) }
        val withElapsed = JSONObject(result.toString())
            .put("elapsed_ms", System.currentTimeMillis() - startedAt)
        val ok = withElapsed.optBoolean("ok", false)
        if (ok) {
            operations.succeed(requestId, McpToolResult.text(withElapsed.toString()))
        } else {
            operations.fail(requestId, errorMessage(withElapsed) ?: "执行失败")
        }
        audit.record(method, auditParams(params), ok, if (ok) null else errorMessage(withElapsed))
        return withElapsed
    }

    /** 审计只保留源码长度与哈希，避免把脚本正文 / 环境变量值写进日志。 */
    private fun auditParams(params: JSONObject): JSONObject {
        val copy = JSONObject(params.toString())
        copy.optString("source", "").takeIf { it.isNotEmpty() }?.let { source ->
            copy.put("source", "<${source.length} chars, sha256=${sha256(source).take(12)}>")
        }
        copy.optJSONObject("values")?.let { values ->
            copy.put("values", JSONArray().apply { values.keys().forEach { put(it) } })
        }
        return copy
    }

    private fun execute(method: String, params: JSONObject): JSONObject {
        val missing = RemoteGrantPolicy.missing(
            method = method,
            params = params,
            granted = configRepository.current().grants,
        )
        if (missing.isNotEmpty()) {
            return errorResult(
                "grant_required",
                "缺少授权：${missing.map { it.wireName }.sorted().joinToString(", ")}",
            )
        }
        // 未实现方法集中由 RemoteMethodSupport 声明，避免分支里散落 stub 文本。
        if (RemoteMethodSupport.isUnimplemented(method)) {
            return errorResult("unsupported", RemoteMethodSupport.reason(method))
        }
        return when (method) {
            "tool.call" -> callTool(params)
            "system.info" -> info()
            "system.capabilities" -> capabilities()
            "system.clock.sync" -> clockSync(params)
            "system.logs.tail" -> logsTail(params)
            "system.audit.tail" -> auditTail(params)
            "system.get_result" -> getResult(params)
            "system.list_operations" -> listOperations()
            "system.subscribe" -> subscribe(params)
            "system.unsubscribe" -> unsubscribe(params)
            "system.confirm.status" -> confirmStatus(params)

            "observe.screenshot" -> toolJson("screenshot", params)
            "observe.ocr" -> toolJson("ocr", params)
            "observe.ui.dump" -> toolJson("ui_dump", params)
            "observe.find" -> toolJson("find", params)
            "observe.wait" -> toolJson("wait", params)
            "observe.events" -> toolJson("events", params)
            "observe.notifications" -> toolJson("notifications", params)

            "input.tap" -> toolJson("click", params)
            "input.longpress" -> toolJson("click", JSONObject(params.toString()).put("long", true))
            "input.swipe" -> toolJson("swipe", params)
            "input.gesture" -> toolJson("gesture", params)
            "input.key" -> toolJson("press", params)
            "input.text" -> toolJson("text", params)
            "input.scroll" -> scroll(params)

            "app.launch" -> toolJson(
                "app",
                JSONObject().put("action", "launch").put("package", params.optString("package")),
            )

            "app.open_url" -> toolJson(
                "app",
                JSONObject().put("action", "open_url").put("url", params.optString("url")),
            )

            "app.info" -> appInfo(params)
            "app.list" -> appList(params)
            "app.stop" -> appStop(params)
            "app.install", "app.uninstall" -> files.handle(method, params)

            "session.run" -> runScript(params)
            "session.stop" -> stopScript(params)
            "session.status" -> scriptStatus(params)
            "session.list" -> listRuns()

            else -> when {
                method.startsWith("settings.") -> settings.handle(method, params)
                method.startsWith("file.") -> files.handle(method, params)
                method.startsWith("stream.") -> streams.handle(method, params)
                else -> errorResult("unsupported", "未知方法：$method")
            }
        }
    }

    // ---- tool.call / 原生控制 ----

    private fun callTool(params: JSONObject): JSONObject {
        val name = params.optString("name", "").trim()
        if (name.isEmpty()) return errorResult("invalid_argument", "缺少工具名 name")
        val arguments = params.optJSONObject("arguments") ?: JSONObject()
        return toolJson(name, arguments)
    }

    private fun toolJson(name: String, arguments: JSONObject): JSONObject {
        val tool = catalog.find(name)
            ?: return errorResult("unsupported", "工具不可用：$name")
        return toToolJson(tool.call(clean(arguments)))
    }

    private fun toToolJson(result: McpToolResult): JSONObject {
        val image = result.content.firstOrNull { it.type == "image" }
        val text = result.content.firstOrNull { it.type == "text" }?.text
        val meta = text?.trim()
            ?.takeIf { it.startsWith("{") }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (image != null) {
            val json = JSONObject()
                .put("ok", !result.isError)
                .put("image", image.data.orEmpty())
                .put("mime_type", image.mimeType ?: "image/jpeg")
            meta?.keys()?.forEach { key -> json.put(key, meta.opt(key)) }
            return json
        }
        if (result.isError) {
            val json = JSONObject().put("ok", false)
            if (meta != null) {
                meta.keys().forEach { key -> json.put(key, meta.opt(key)) }
                if (!json.has("error")) {
                    json.put(
                        "error",
                        JSONObject().put("code", "tool_error").put("message", text),
                    )
                }
            } else {
                json.put(
                    "error",
                    JSONObject().put("code", "tool_error").put("message", text ?: "工具执行失败"),
                )
            }
            return json
        }
        if (meta != null) {
            return if (meta.has("ok")) meta else JSONObject().put("ok", true).put("data", meta)
        }
        return JSONObject().put("ok", true).put("text", text ?: "")
    }

    private fun scroll(params: JSONObject): JSONObject {
        val dx = params.optDouble("dx", 0.0)
        val dy = params.optDouble("dy", 0.0)
        if (dx == 0.0 && dy == 0.0) {
            return errorResult("invalid_argument", "scroll 需要非零 dx / dy")
        }
        val target = params.optString("target", "auto")
        val width = if (target.equals("main", ignoreCase = true)) {
            bundle.deviceApi.mainScreenWidth()
        } else {
            bundle.deviceApi.width()
        }
        val height = if (target.equals("main", ignoreCase = true)) {
            bundle.deviceApi.mainScreenHeight()
        } else {
            bundle.deviceApi.height()
        }
        val normalized = params.optBoolean("normalized", true)
        val scaleX = if (normalized) width.toDouble() else 1.0
        val scaleY = if (normalized) height.toDouble() else 1.0
        val centerX = width / 2.0
        val centerY = height / 2.0
        val endX = (centerX - dx * scaleX).coerceIn(0.0, width.toDouble())
        val endY = (centerY - dy * scaleY).coerceIn(0.0, height.toDouble())
        return toolJson(
            "swipe",
            JSONObject()
                .put("x1", centerX)
                .put("y1", centerY)
                .put("x2", endX)
                .put("y2", endY)
                .put("duration_ms", 300)
                .put("target", target),
        )
    }

    private fun appInfo(params: JSONObject): JSONObject {
        val pkg = params.optString("package", "").trim()
        if (pkg.isEmpty()) return errorResult("invalid_argument", "缺少 package")
        val text = bundle.appApi.info(pkg)
            ?: return errorResult("not_found", "应用不存在：$pkg")
        val json = runCatching { JSONObject(text) }.getOrNull()
            ?: return errorResult("internal", "应用信息解析失败", retriable = true)
        return json.put("ok", true)
    }

    private fun appList(params: JSONObject): JSONObject {
        val includeSystem = params.optBoolean("include_system", false)
        val raw = bundle.appApi.listRaw()
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        if (!includeSystem) {
            val filtered = JSONArray()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                if (!item.optBoolean("system", false)) filtered.put(item)
            }
            return JSONObject().put("ok", true).put("apps", filtered)
        }
        return JSONObject().put("ok", true).put("apps", array)
    }

    private fun appStop(params: JSONObject): JSONObject {
        val pkg = params.optString("package", "").trim()
        if (!PACKAGE_REGEX.matches(pkg)) {
            return errorResult("invalid_argument", "非法包名：$pkg")
        }
        if (catalog.find("shell") == null) {
            return errorResult("unavailable", "强制停止需要 Shell 后端与 shell 授权")
        }
        return toolJson("shell", JSONObject().put("command", "am force-stop $pkg"))
    }

    // ---- 脚本会话 ----

    private fun runScript(params: JSONObject): JSONObject {
        val requestedId = params.optString("script_id", "").trim()
        val source: String
        val scriptId: String
        val scriptName: String
        if (requestedId.isNotEmpty()) {
            val info = scriptRepository.find(requestedId)
                ?: return errorResult("not_found", "脚本不存在：$requestedId")
            source = runCatching { scriptRepository.read(info) }.getOrNull()
                ?: return errorResult("internal", "读取脚本失败", retriable = true)
            scriptId = info.id
            scriptName = params.optString("name", "").ifBlank { info.name }
        } else {
            source = params.optString("source", "")
            if (source.isBlank()) {
                return errorResult("invalid_argument", "需要 script_id 或 source")
            }
            scriptId = "remote_" + sha256(source).take(12)
            scriptName = params.optString("name", "").ifBlank { "远程脚本" }
        }
        if (source.toByteArray(Charsets.UTF_8).size > RuntimeLimits.maxScriptBytes) {
            return errorResult("too_large", "脚本超过大小上限")
        }
        val expectedSha = params.optString("source_sha256", "").trim().lowercase()
        if (expectedSha.isNotEmpty() && sha256(source) != expectedSha) {
            return errorResult("stale", "source_sha256 与设备收到的源码不一致")
        }
        val runModeRaw = params.optString("run_mode", "")
        val runMode = if (runModeRaw.isBlank() || runModeRaw.equals("auto", ignoreCase = true)) {
            null
        } else {
            RunMode.from(runModeRaw) ?: return errorResult("invalid_argument", "未知 run_mode")
        }
        val overrides = RunOverrides(
            wakeScreen = if (params.has("wake")) params.optBoolean("wake") else null,
            autoUnlock = if (params.has("unlock")) params.optBoolean("unlock") else null,
            reuseVirtualScreen = params.optBoolean("reuse_virtual_screen", true),
            runMode = runMode,
            // 只下发源码的批量任务不写入脚本中心 / 运行历史。
            ephemeral = requestedId.isEmpty(),
        )
        val values = buildMap {
            val obj = params.optJSONObject("values") ?: return@buildMap
            obj.keys().forEach { key ->
                put(key, obj.optString(key, obj.opt(key)?.toString().orEmpty()))
            }
        }
        val started = executionManager.run(
            scriptId = scriptId,
            scriptName = scriptName,
            source = source,
            values = values,
            trigger = RunTrigger.REMOTE,
            overrides = overrides,
            onCompletion = { completion -> emitRunFinished(scriptId, completion) },
        )
        return when (started) {
            RunStartResult.Started -> {
                val runId = executionManager.runningRunId.value.orEmpty()
                if (runId.isNotEmpty()) {
                    emitEvent(
                        "run",
                        JSONObject()
                            .put("action", "started")
                            .put("run_id", runId)
                            .put("script_id", scriptId),
                    )
                }
                JSONObject().put("ok", true).put("run_id", runId)
            }

            RunStartResult.Queued -> JSONObject().put("ok", true).put("queued", true)
            is RunStartResult.Terminating -> JSONObject()
                .put("ok", true)
                .put("terminating", true)
                .put("current_script", started.currentScript ?: JSONObject.NULL)

            is RunStartResult.Rejected -> errorResult(
                "busy",
                "当前有脚本运行：${started.currentScript ?: "未知"}",
                retriable = true,
            )
        }
    }

    private fun stopScript(params: JSONObject): JSONObject {
        val requested = params.optString("run_id", "").trim()
        val current = executionManager.runningRunId.value.orEmpty()
        if (requested.isNotEmpty() && requested != current) {
            return JSONObject().put("ok", true).put("stopped", false)
        }
        executionManager.requestStop()
        return JSONObject().put("ok", true).put("stopped", true)
    }

    private fun scriptStatus(params: JSONObject): JSONObject {
        val requested = params.optString("run_id", "").trim()
        val current = executionManager.runningRunId.value.orEmpty()
        if (requested.isEmpty() && current.isEmpty()) {
            return JSONObject().put("ok", true).put("state", "idle")
        }
        val runId = requested.ifEmpty { current }
        if (runId == current) {
            return JSONObject().put("ok", true)
                .put("state", "running")
                .put("run_id", runId)
                .put("script_id", executionManager.runningScriptId.value ?: JSONObject.NULL)
                .put("script_name", executionManager.runningScript.value ?: JSONObject.NULL)
        }
        val tool = catalog.find("get_run_log")
            ?: return errorResult("unavailable", "运行日志工具不可用")
        return toToolJson(tool.call(JSONObject().put("run_id", runId)))
    }

    private fun listRuns(): JSONObject {
        val runs = JSONArray()
        runHistory.recent.value.forEach { recent ->
            runs.put(
                JSONObject()
                    .put("script_id", recent.id)
                    .put("name", recent.name)
                    .put("at", recent.at),
            )
        }
        val current = executionManager.runningRunId.value?.let { runId ->
            JSONObject()
                .put("run_id", runId)
                .put("script_id", executionManager.runningScriptId.value ?: JSONObject.NULL)
                .put("script_name", executionManager.runningScript.value ?: JSONObject.NULL)
        } ?: JSONObject.NULL
        return JSONObject().put("ok", true).put("current", current).put("runs", runs)
    }

    private fun emitRunFinished(scriptId: String, completion: RunCompletion) {
        if (completion.runId.isBlank()) return
        emitEvent(
            "run",
            JSONObject()
                .put("action", "finished")
                .put("run_id", completion.runId)
                .put("script_id", scriptId)
                .put("status", completion.status.name.lowercase())
                .put("success", completion.success)
                .put("stopped", completion.stopped)
                .put("cancelled_before_start", completion.cancelledBeforeStart),
        )
    }

    // ---- 系统方法 ----

    private fun info(): JSONObject {
        val device = bundle.deviceApi
        val ready = controllers.readyModes.value
        val screen = JSONObject()
            .put("width", device.screenWidth())
            .put("height", device.screenHeight())
            .put("rotation", device.rotation())
        val foreground = JSONObject()
        foreground.put("package", bundle.appApi.currentPackage() ?: JSONObject.NULL)
        if (bundle.appApi.virtualScreenActive()) {
            foreground.put("virtual_package", bundle.appApi.virtualPackage() ?: JSONObject.NULL)
            foreground.put("main_package", bundle.appApi.mainPackage() ?: JSONObject.NULL)
        }
        val virtual = virtualScreen?.let { vs ->
            JSONObject()
                .put("active", vs.isActive())
                .put("mode", vs.resolvedTarget().name.lowercase())
                .put("width", vs.size()?.width ?: 0)
                .put("height", vs.size()?.height ?: 0)
                .put("dpi", vs.size()?.dpi ?: 0)
        } ?: JSONObject.NULL
        val running = executionManager.runningRunId.value?.let { runId ->
            JSONObject()
                .put("run_id", runId)
                .put("script_id", executionManager.runningScriptId.value ?: JSONObject.NULL)
                .put("script_name", executionManager.runningScript.value ?: JSONObject.NULL)
        } ?: JSONObject.NULL
        return JSONObject().put("ok", true)
            .put(
                "device",
                JSONObject()
                    .put("model", device.model())
                    .put("android_sdk", Build.VERSION.SDK_INT)
                    .put("screen", screen),
            )
            .put("battery", JSONObject().put("level", device.batteryLevel()))
            .put("foreground", foreground)
            .put("backends", JSONObject().apply {
                ready.forEach { put(it.name, true) }
            })
            .put("virtual_screen", virtual)
            .put("running_script", running)
    }

    private fun capabilities(): JSONObject {
        val ready = controllers.readyModes.value
        val caps = controllers.capabilitiesByMode()
            .filterKeys { it in ready }
            .values
            .flatten()
            .map { it.name }
            .distinct()
            .sorted()
        return JSONObject().put("ok", true)
            .put("grants", JSONArray(configRepository.current().wireGrants))
            .put("capabilities", JSONArray(caps))
            .put("backends", JSONArray(ready.map { it.name }.sorted()))
            .put(
                "limits",
                JSONObject()
                    .put("max_file_bytes", 2L * 1024 * 1024 * 1024)
                    .put("chunk_bytes", 64 * 1024)
                    .put("thumbnail_fps", 4)
                    .put("max_streams", 2),
            )
    }

    private fun clockSync(params: JSONObject): JSONObject {
        val t2 = System.currentTimeMillis()
        val t3 = System.currentTimeMillis()
        return JSONObject().put("ok", true)
            .put("t2_ms", t2)
            .put("t3_ms", t3)
            .put("t1_ms", params.optLong("t1_ms", 0L))
    }

    private fun logsTail(params: JSONObject): JSONObject {
        val lines = params.optInt("lines", 200).coerceIn(1, 2000)
        val raw = logFileStore.tail(lines)
        val grep = params.optString("grep", "").trim()
        val filtered = raw.lineSequence()
            .filter { it.isNotEmpty() }
            .filter { grep.isEmpty() || it.contains(grep, ignoreCase = true) }
            .toList()
        return JSONObject().put("ok", true).put("lines", JSONArray(filtered))
    }

    private fun auditTail(params: JSONObject): JSONObject {
        val limit = params.optInt("limit", 100).coerceIn(1, 1000)
        val entries = JSONArray()
        audit.tail(limit).lineSequence()
            .filter { it.isNotBlank() }
            .forEach { line ->
                runCatching { entries.put(JSONObject(line)) }
            }
        return JSONObject().put("ok", true).put("entries", entries)
    }

    private fun getResult(params: JSONObject): JSONObject {
        val requestId = params.optString("request_id", "").trim()
        if (requestId.isEmpty()) return errorResult("invalid_argument", "缺少 request_id")
        val op = operations.get(requestId)
            ?: return errorResult("not_found", "操作不存在或已过期")
        return when (op.status) {
            OperationStatus.RUNNING -> JSONObject().put("ok", true)
                .put("status", "running")
                .put("request_id", requestId)
                .put("elapsed_ms", op.elapsedMs)

            OperationStatus.FAILED -> errorResult(
                "internal",
                op.error ?: "执行失败",
                retriable = true,
            )

            OperationStatus.DONE -> {
                val text = op.result?.content?.firstOrNull()?.text
                val parsed = text?.let { runCatching { JSONObject(it) }.getOrNull() }
                parsed ?: JSONObject().put("ok", true).put("text", text ?: "")
            }
        }
    }

    private fun listOperations(): JSONObject {
        val array = JSONArray()
        operations.list().forEach { op ->
            array.put(
                JSONObject()
                    .put("request_id", op.id)
                    .put("method", op.tool)
                    .put("status", op.status.name.lowercase())
                    .put("elapsed_ms", op.elapsedMs),
            )
        }
        return JSONObject().put("ok", true).put("operations", array)
    }

    private fun confirmStatus(params: JSONObject): JSONObject {
        val confirmId = params.optString("confirm_id", "").trim()
        if (confirmId.isEmpty()) return errorResult("invalid_argument", "缺少 confirm_id")
        val snapshot = confirmations.snapshot(confirmId)
            ?: return JSONObject().put("ok", true).put("state", "expired")
        val result = JSONObject()
            .put("ok", true)
            .put("state", snapshot.state.name.lowercase())
            .put("confirm_id", snapshot.id)
        snapshot.result?.let { result.put("result", it) }
        return result
    }

    private fun subscribe(params: JSONObject): JSONObject {
        val events = params.optJSONArray("events") ?: JSONArray()
        for (index in 0 until events.length()) {
            events.optString(index, "").takeIf { it.isNotBlank() }?.let { subscriptions.add(it) }
        }
        return JSONObject().put("ok", true)
            .put("subscribed", JSONArray(subscriptions.sorted()))
    }

    private fun unsubscribe(params: JSONObject): JSONObject {
        val events = params.optJSONArray("events") ?: JSONArray()
        for (index in 0 until events.length()) {
            subscriptions.remove(events.optString(index, ""))
        }
        return JSONObject().put("ok", true)
            .put("subscribed", JSONArray(subscriptions.sorted()))
    }

    private fun emitEvent(kind: String, params: JSONObject) {
        if (kind !in subscriptions) return
        eventSink(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", "event.$kind")
                .put("params", params),
        )
    }

    // ---- 结果 ----

    private fun clean(params: JSONObject): JSONObject = JSONObject(params.toString()).apply {
        remove("op_id")
        remove("execute_at_ms")
    }

    private fun response(id: Any?, result: JSONObject): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result)

    private fun failure(id: Any?, code: Int, message: String): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message))

    private fun errorResult(
        code: String,
        message: String,
        retriable: Boolean = false,
    ): JSONObject = JSONObject().put("ok", false).put(
        "error",
        JSONObject().put("code", code).put("message", message).put("retriable", retriable),
    )

    private fun internalError(t: Throwable): JSONObject =
        errorResult("internal", t.message ?: t.javaClass.simpleName, retriable = true)

    private fun errorMessage(result: JSONObject): String? =
        result.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: result.optString("message").takeIf { it.isNotBlank() }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val DEFAULT_SYNC_WAIT_MS = 20_000L
        const val MAX_SCHEDULE_MS = 24L * 60L * 60L * 1000L
        const val INVALID_REQUEST = -32600
        const val INTERNAL_ERROR = -32603
        val PACKAGE_REGEX = Regex("^[A-Za-z0-9_][A-Za-z0-9_.]*$")
        val FAST_METHODS = setOf(
            "system.clock.sync",
            "system.capabilities",
            "system.logs.tail",
            "system.audit.tail",
            "system.get_result",
            "system.list_operations",
            "system.subscribe",
            "system.unsubscribe",
            "system.confirm.status",
            "file.ack",
            "stream.ack",
            "stream.stats",
            "stream.request_keyframe",
        )
    }
}
