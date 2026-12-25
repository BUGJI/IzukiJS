package com.benton.izukijs.remote

import org.json.JSONArray
import org.json.JSONObject

/**
 * 远程方法 -> 所需 grant 的映射。
 *
 * 与 [RemoteDispatcher] 分开，保证授权判断是纯逻辑、可单测；
 * 新增远程方法时只改这里和 `docs/REMOTE_API.md` 的授权表。
 */
object RemoteGrantPolicy {

    fun required(method: String, params: JSONObject): Set<RemoteGrant> = when {
        method.startsWith("observe.") -> setOf(RemoteGrant.OBSERVE)
        method.startsWith("input.") -> setOf(RemoteGrant.INPUT)
        method == "app.stop" -> setOf(RemoteGrant.APP, RemoteGrant.SHELL)
        method == "app.install" || method == "app.uninstall" ->
            setOf(RemoteGrant.APP_DANGEROUS, RemoteGrant.SHELL)

        method.startsWith("app.") -> setOf(RemoteGrant.APP)
        // 写脚本环境变量同时触碰脚本目录与设置，按文档要求双重授权。
        method == "session.env.set" -> setOf(RemoteGrant.SCRIPTS, RemoteGrant.SETTINGS)
        method.startsWith("session.") -> setOf(RemoteGrant.SCRIPTS)
        method.startsWith("settings.") -> setOf(RemoteGrant.SETTINGS)
        method == "file.ack" || method == "file.cancel" -> emptySet()
        method.startsWith("file.upload") -> setOf(RemoteGrant.FILES_WRITE)
        method.startsWith("file.download") -> setOf(RemoteGrant.FILES_READ)

        method == "file.write" || method == "file.mkdir" || method == "file.rename" ||
            method == "file.copy" || method == "file.move" || method == "file.delete" ->
            setOf(RemoteGrant.FILES_WRITE)

        method.startsWith("file.") -> setOf(RemoteGrant.FILES_READ)
        method.startsWith("stream.") -> setOf(RemoteGrant.STREAM)
        method == "tool.call" -> forTool(
            params.optString("name", "").trim(),
            params.optJSONObject("arguments") ?: JSONObject(),
        )

        else -> emptySet()
    }

    /** 返回当前授权下缺少的 grant；空集合表示可以执行。 */
    fun missing(method: String, params: JSONObject, granted: Set<RemoteGrant>): Set<RemoteGrant> =
        required(method, params) - granted

    fun forTool(name: String, args: JSONObject): Set<RemoteGrant> = when (name) {
        "screenshot", "ocr", "ui_dump", "find", "wait", "events", "notifications", "info",
        "read_logs", "get_run_log",
        -> setOf(RemoteGrant.OBSERVE)

        "click", "swipe", "gesture", "text", "press", "notification_action" -> setOf(RemoteGrant.INPUT)
        "app" -> setOf(RemoteGrant.APP)
        "shell" -> setOf(RemoteGrant.SHELL)
        "unlock" -> setOf(RemoteGrant.UNLOCK)
        "virtual_screen" -> setOf(RemoteGrant.STREAM)
        "virtual_screen_input" -> setOf(RemoteGrant.INPUT)
        "batch" -> {
            val actions = args.optJSONArray("actions") ?: JSONArray()
            buildSet {
                for (index in 0 until actions.length()) {
                    val action = actions.optJSONObject(index) ?: continue
                    addAll(
                        forTool(
                            action.optString("tool", "").trim(),
                            action.optJSONObject("arguments") ?: JSONObject(),
                        ),
                    )
                }
            }
        }

        "list_scripts", "read_script", "run_script", "stop_script", "running_script",
        "script_write", "script_edit", "script_search", "delete_script", "rename_script",
        -> setOf(RemoteGrant.SCRIPTS)

        else -> emptySet()
    }
}
