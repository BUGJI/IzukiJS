package com.benton.izukijs.remote

import com.benton.izukijs.core.log.LogLevel
import com.benton.izukijs.data.ThemeMode
import com.benton.izukijs.model.ControlMode
import com.benton.izukijs.model.RunMode
import com.benton.izukijs.ocr.OcrMode
import com.benton.izukijs.ocr.OcrProvider
import com.benton.izukijs.runtime.FloatingWindowMode
import com.benton.izukijs.runtime.QuickStopGesture
import com.benton.izukijs.runtime.QuickStopKey
import com.benton.izukijs.runtime.RunBusyPolicy
import com.benton.izukijs.update.UpdateMethod
import org.json.JSONArray
import org.json.JSONObject

/**
 * 远程设置接口的字段元数据。
 *
 * 字段「有哪些」由 `ConfigSections` 派生，这里只维护风险、密钥、枚举与重启语义；
 * 新增配置项忘记补元数据时最坏退化为低风险普通字段，不会导致接口漂移。
 */
object RemoteSettingsMetadata {

    private val SECRET_PATTERN = Regex(
        "(token|secret|password|passwd|authorization|api[_-]?key|private[_-]?key|credential|headerValue)",
        RegexOption.IGNORE_CASE,
    )

    private val EXTRA_SECRET_KEYS = setOf(
        "ai.apiKey",
        "ai.extraHeaderValue",
        "ocr.apiKey",
        "ocr.secretKey",
        "ocr.headerValue",
        "mcp.token",
        "remote.deviceSecret",
    )

    private val CRITICAL = setOf(
        "mcp.allowDangerousShell",
        "mcp.token",
        "remote.enabled",
        "remote.serverUrl",
        "remote.deviceId",
        "remote.deviceSecret",
        "remote.grants",
    )

    private val HIGH = setOf(
        "ai.allowShell",
        "mcp.allowShell",
        "mcp.allowScripts",
        "mcp.allowUnlock",
        "mcp.allowRecording",
        "mcp.autoUnlock",
    )

    private val ENUM_VALUES: Map<String, List<String>> = mapOf(
        "controller.readMode" to ControlMode.entries.map { it.name },
        "controller.operateMode" to ControlMode.entries.map { it.name },
        "appearance.themeMode" to ThemeMode.entries.map { it.name },
        "ocr.mode" to OcrMode.entries.map { it.name },
        "ocr.provider" to OcrProvider.entries.map { it.name },
        "runtime.busyPolicy" to RunBusyPolicy.entries.map { it.key },
        "runtime.floatingWindowMode" to FloatingWindowMode.entries.map { it.key },
        "runtime.volumeKeyStopKey" to QuickStopKey.entries.map { it.key },
        "runtime.volumeKeyStopGesture" to QuickStopGesture.entries.map { it.key },
        "log.minLevel" to LogLevel.entries.map { it.name },
        "update.method" to UpdateMethod.entries.map { it.name },
        "virtualScreen.defaultMode" to RunMode.entries.map { it.name },
    )

    fun title(section: String): String = when (section) {
        "ai" -> "AI Agent"
        "ocr" -> "识别与 OCR"
        "controller" -> "控制后端"
        "capture" -> "截图"
        "log" -> "日志"
        "http" -> "脚本网络"
        "editor" -> "编辑器"
        "appearance" -> "外观"
        "update" -> "更新"
        "globalEnv" -> "全局环境变量"
        "virtualScreen" -> "虚拟屏"
        "notification" -> "通知"
        "runtime" -> "脚本运行"
        "language" -> "语言"
        "developer" -> "开发者选项"
        "mcp" -> "MCP 服务"
        "tile" -> "快捷磁贴"
        "remote" -> "远程控制"
        else -> section
    }

    fun risk(section: String, key: String): String {
        if (section == "remote") return "critical"
        if (section == "developer") return "high"
        val full = "$section.$key"
        return when {
            full in CRITICAL -> "critical"
            full in HIGH -> "high"
            section == "mcp" -> "medium"
            else -> "low"
        }
    }

    fun isSecret(key: String): Boolean =
        key in EXTRA_SECRET_KEYS || SECRET_PATTERN.containsMatchIn(key)

    fun requiresDangerous(section: String, key: String): Boolean =
        risk(section, key) != "low" && risk(section, key) != "medium"

    fun requiresConfirm(section: String, key: String): Boolean =
        risk(section, key) == "critical"

    fun restartRequired(section: String, key: String): Boolean = when ("$section.$key") {
        "mcp.port", "mcp.bindMode", "mcp.token", "language.value" -> true
        else -> false
    }

    /** `enum` 字段的候选值；没有登记时返回 null，schema 会退化为 string。 */
    fun enumValues(section: String, key: String): List<String>? =
        ENUM_VALUES["$section.$key"]

    fun typeOf(value: Any?): String = when (value) {
        is Boolean -> "bool"
        is Byte, is Short, is Int, is Long -> "int"
        is Float, is Double -> "number"
        is JSONObject -> "object"
        is JSONArray -> "array"
        else -> "string"
    }
}
