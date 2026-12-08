package com.benton.izukijs.remote

import com.benton.izukijs.backup.ConfigBackupManager
import com.benton.izukijs.backup.ConfigSection
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.data.UnlockSettingsRepository
import com.benton.izukijs.mcp.McpConfigRepository
import com.benton.izukijs.mcp.core.McpConfig
import com.benton.izukijs.runtime.LogFileStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 远程设置管理。
 *
 * 字段清单来自 [ConfigBackupManager] 的 section 注册表；密钥只返回 `***`，
 * 回写 `***` 表示保持原值。高危字段要求 `settings.dangerous`，
 * `critical` 字段还必须在设备本地点「允许」。
 */
class RemoteSettingsService(
    private val backup: ConfigBackupManager,
    private val grantsProvider: () -> Set<RemoteGrant>,
    private val confirmations: RemoteConfirmationManager,
    private val mcpConfigRepository: McpConfigRepository,
    private val unlockRepository: UnlockSettingsRepository,
    private val logFileStore: LogFileStore,
    private val logBus: LogBus,
    private val restartMcp: () -> Unit,
    private val disconnectRemote: () -> Unit,
) {

    fun handle(method: String, params: JSONObject): JSONObject = when (method) {
        "settings.schema" -> schema(params)
        "settings.get" -> get(params)
        "settings.set" -> set(params)
        "settings.reset" -> reset(params)
        "settings.export" -> export(params)
        "settings.import" -> importConfig(params)
        "settings.action" -> action(params)
        else -> errorResult("unsupported", "未知设置方法：$method")
    }

    private fun schema(params: JSONObject): JSONObject {
        val filter = params.optString("section", "").trim()
        val selected = backup.sections().filter { filter.isEmpty() || it.key == filter }
        if (selected.isEmpty()) return errorResult("not_found", "未知配置段：$filter")
        val sections = JSONArray()
        selected.forEach { section ->
            val current = section.export()
            val fields = JSONArray()
            current.keys().forEach { key ->
                val value = current.opt(key)
                val secret = RemoteSettingsMetadata.isSecret(key)
                val enumValues = if (secret) {
                    null
                } else {
                    RemoteSettingsMetadata.enumValues(section.key, key)
                }
                fields.put(
                    JSONObject().apply {
                        put("key", key)
                        put(
                            "type",
                            if (secret) {
                                "secret"
                            } else {
                                enumValues?.let { "enum" }
                                    ?: RemoteSettingsMetadata.typeOf(value)
                            },
                        )
                        enumValues?.let { put("values", JSONArray(it)) }
                        put("risk", RemoteSettingsMetadata.risk(section.key, key))
                        put("secret", secret)
                        put("restart", RemoteSettingsMetadata.restartRequired(section.key, key))
                    },
                )
            }
            sections.put(
                JSONObject()
                    .put("key", section.key)
                    .put("title", RemoteSettingsMetadata.title(section.key))
                    .put("risk", sectionRisk(section.key, current))
                    .put("fields", fields),
            )
        }
        return ok().put("sections", sections)
    }

    private fun get(params: JSONObject): JSONObject {
        val filter = params.optString("section", "").trim()
        val selected = backup.sections().filter { filter.isEmpty() || it.key == filter }
        if (selected.isEmpty()) return errorResult("not_found", "未知配置段：$filter")
        val sections = JSONObject()
        selected.forEach { section ->
            sections.put(section.key, RemoteSettingsJson.maskObject(section.export()))
        }
        return ok().put("sections", sections)
    }

    private fun set(params: JSONObject): JSONObject {
        val sectionKey = params.optString("section", "").trim()
        if (sectionKey.isEmpty()) return errorResult("invalid_argument", "缺少 section")
        if (sectionKey == "remote") {
            return errorResult("blocked", "远程不能修改远程连接自身配置")
        }
        val section = backup.section(sectionKey)
            ?: return errorResult("not_found", "未知配置段：$sectionKey")
        val raw = params.optJSONObject("values")
            ?: return errorResult("invalid_argument", "缺少 values")
        val current = section.export()
        val merged = RemoteSettingsJson.mergeMaskedObject(raw, current)
        val values = RemoteSettingsJson.changedFields(merged, current)
        if (values.length() == 0) {
            return ok().put("applied", true).put("restart_required", false)
        }
        val allowed = current
        if (sectionKey != "globalEnv") {
            values.keysList().forEach { key ->
                if (!allowed.has(key)) {
                    return errorResult("invalid_argument", "未知字段：$sectionKey.$key")
                }
            }
        }
        val risks = values.keysList().map { RemoteSettingsMetadata.risk(sectionKey, it) }
        if (risks.any { it == "high" || it == "critical" } &&
            RemoteGrant.SETTINGS_DANGEROUS !in grantsProvider()
        ) {
            return errorResult("grant_required", "修改该设置需要 settings.dangerous 授权")
        }
        val action = { applySet(sectionKey, values) }
        return if (risks.any { it == "critical" }) {
            confirmOrApply(
                params = params,
                title = "远程请求修改高危设置",
                message = "配置段：$sectionKey；字段：${values.keysList().joinToString(", ")}",
                action = action,
            )
        } else {
            action()
        }
    }

    private fun applySet(sectionKey: String, values: JSONObject): JSONObject {
        return runCatching {
            val fields = values.keysList()
            // globalEnv 是键值映射：只改一个键时不能把其它全局变量覆盖掉。
            val toApply = if (sectionKey == "globalEnv") {
                JSONObject(backup.section(sectionKey)?.export()?.toString() ?: "{}").apply {
                    values.keysList().forEach { key -> put(key, values.opt(key)) }
                }
            } else {
                values
            }
            // 单字段修改不触发全量 onApplied；只对确实需要重建监听的 MCP 字段做联动。
            backup.importSection(sectionKey, toApply, notify = false)
            if (sectionKey == "mcp" && fields.any { it in MCP_RESTART_FIELDS }) {
                restartMcp()
            }
            ok()
                .put("applied", true)
                .put(
                    "restart_required",
                    fields.any { RemoteSettingsMetadata.restartRequired(sectionKey, it) },
                )
        }.getOrElse { t ->
            errorResult("internal", "应用设置失败：${t.message}", retriable = true)
        }
    }

    private fun reset(params: JSONObject): JSONObject {
        if (RemoteGrant.SETTINGS_DANGEROUS !in grantsProvider()) {
            return errorResult("grant_required", "重置设置需要 settings.dangerous 授权")
        }
        val sectionKey = params.optString("section", "").trim()
        if (sectionKey == "remote") {
            return errorResult("blocked", "远程不能重置远程连接自身配置")
        }
        if (sectionKey.isNotEmpty() && backup.section(sectionKey) == null) {
            return errorResult("not_found", "未知配置段：$sectionKey")
        }
        val action = {
            runCatching {
                if (sectionKey.isEmpty()) {
                    // 远程连接配置不参与远程重置，避免一次调用把自己踢下线。
                    backup.resetAll(exclude = setOf("remote"))
                } else {
                    backup.resetSection(sectionKey)
                }
                ok().put("applied", true)
            }.getOrElse { t ->
                errorResult("internal", "重置设置失败：${t.message}", retriable = true)
            }
        }
        return confirmOrApply(
            params = params,
            title = "远程请求重置配置",
            message = if (sectionKey.isEmpty()) {
                "全部配置（远程连接配置除外）"
            } else {
                "配置段：$sectionKey"
            },
            action = action,
        )
    }

    private fun export(params: JSONObject): JSONObject {
        val selected = selectedSections(params)
        if (selected.isEmpty()) return errorResult("not_found", "没有可导出的配置段")
        val root = JSONObject()
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
        selected.forEach { section ->
            root.put(section.key, RemoteSettingsJson.maskObject(section.export()))
        }
        return ok().put("config", root)
    }

    private fun importConfig(params: JSONObject): JSONObject {
        val config = params.optJSONObject("config")
            ?: params.optString("config", "").takeIf { it.isNotBlank() }
                ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return errorResult("invalid_argument", "缺少 config")
        val filtered = JSONObject(config.toString())
        // 远程连接自身配置不允许通过导入覆盖。
        filtered.remove("remote")
        val selected = selectedSections(params).map { it.key }.toSet()
        if (selected.isNotEmpty()) {
            filtered.keys().forEach { key ->
                if (key !in selected) filtered.remove(key)
            }
        }
        val validKeys = filtered.keysList().filter { backup.section(it) != null }
        if (validKeys.isEmpty()) {
            return errorResult("invalid_argument", "没有可导入的配置段")
        }
        if (params.optBoolean("dry_run", false)) {
            return ok().put("dry_run", true).put("sections", JSONArray(validKeys))
        }
        if (RemoteGrant.SETTINGS_DANGEROUS !in grantsProvider()) {
            return errorResult("grant_required", "导入配置需要 settings.dangerous 授权")
        }
        val action = {
            runCatching {
                // 把导出里的 *** 合并回本机当前密钥，避免导入后把密钥清空。
                val mergedConfig = JSONObject()
                filtered.keysList().forEach { key ->
                    val section = backup.section(key) ?: return@forEach
                    val incoming = filtered.optJSONObject(key) ?: return@forEach
                    mergedConfig.put(
                        key,
                        RemoteSettingsJson.mergeMaskedObject(incoming, section.export()),
                    )
                }
                backup.importJson(mergedConfig.toString())
                ok().put("applied", true).put("sections", JSONArray(validKeys))
            }.getOrElse { t ->
                errorResult("internal", "导入配置失败：${t.message}", retriable = true)
            }
        }
        return confirmOrApply(
            params = params,
            title = "远程请求导入配置",
            message = "将覆盖配置段：${validKeys.joinToString(", ")}",
            action = action,
        )
    }

    private fun action(params: JSONObject): JSONObject {
        val action = params.optString("action", "").trim()
        if (action == "remote.disconnect") {
            disconnectRemote()
            return ok().put("disconnected", true)
        }
        if (RemoteGrant.SETTINGS_DANGEROUS !in grantsProvider()) {
            return errorResult("grant_required", "该操作需要 settings.dangerous 授权")
        }
        val runnable: () -> JSONObject = when (action) {
            "mcp.rotate_token" -> {
                {
                    val token = McpConfig.newToken()
                    mcpConfigRepository.save(mcpConfigRepository.current().copy(token = token))
                    restartMcp()
                    ok().put("token", token)
                }
            }

            "unlock.clear" -> {
                {
                    unlockRepository.clear()
                    ok().put("cleared", true)
                }
            }

            "log.clear" -> {
                {
                    logFileStore.clear()
                    logBus.clear()
                    ok().put("cleared", true)
                }
            }

            else -> return errorResult("unsupported", "未知设置动作：$action")
        }
        return confirmOrApply(
            params = params,
            title = "远程请求执行高危操作",
            message = action,
            action = runnable,
        )
    }

    private fun confirmOrApply(
        params: JSONObject,
        title: String,
        message: String,
        action: () -> JSONObject,
    ): JSONObject {
        val confirmId = params.optString("confirm_id", "").trim()
        if (confirmId.isNotEmpty()) {
            val snapshot = confirmations.snapshot(confirmId)
            if (snapshot != null) {
                return when (snapshot.state) {
                    RemoteConfirmationManager.State.PENDING -> confirmRequired(snapshot.id, title)
                    RemoteConfirmationManager.State.APPROVED -> snapshot.result
                        ?: ok().put("status", "running").put("confirm_id", snapshot.id)

                    RemoteConfirmationManager.State.DENIED ->
                        errorResult("cancelled", "设备本地已拒绝该操作", retriable = false)
                            .put("confirm_id", snapshot.id)

                    RemoteConfirmationManager.State.EXPIRED ->
                        errorResult("expired", "设备本地确认已过期", retriable = false)
                            .put("confirm_id", snapshot.id)
                }
            }
        }
        val created = confirmations.request(title, message) { action() }
        return confirmRequired(created.id, title)
    }

    private fun confirmRequired(confirmId: String, title: String): JSONObject =
        JSONObject().put("ok", false)
            .put("confirm_id", confirmId)
            .put(
                "error",
                JSONObject()
                    .put("code", "confirm_required")
                    .put("message", "$title，请在设备通知栏允许")
                    .put("retriable", false),
            )

    private fun selectedSections(params: JSONObject): List<ConfigSection> {
        val keys = params.optJSONArray("sections")
            ?.let { array ->
                buildSet {
                    for (index in 0 until array.length()) {
                        array.optString(index, "").trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                    }
                }
            }
            .orEmpty()
        return backup.sections().filter { keys.isEmpty() || it.key in keys }
    }

    private fun sectionRisk(section: String, current: JSONObject): String {
        var rank = 0
        current.keys().forEach { key ->
            rank = maxOf(rank, riskRank(RemoteSettingsMetadata.risk(section, key)))
        }
        return when (rank) {
            3 -> "critical"
            2 -> "high"
            1 -> "medium"
            else -> "low"
        }
    }

    private fun riskRank(risk: String): Int = when (risk) {
        "critical" -> 3
        "high" -> 2
        "medium" -> 1
        else -> 0
    }

    private fun JSONObject.keysList(): List<String> = buildList { keys().forEach { add(it) } }

    private fun ok(): JSONObject = JSONObject().put("ok", true)

    private companion object {
        val MCP_RESTART_FIELDS = setOf("enabled", "port", "bindMode", "token")
    }

    private fun errorResult(
        code: String,
        message: String,
        retriable: Boolean = false,
    ): JSONObject = JSONObject().put("ok", false).put(
        "error",
        JSONObject().put("code", code).put("message", message).put("retriable", retriable),
    )
}
