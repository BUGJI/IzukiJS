package com.benton.izukijs.remote

import org.json.JSONArray
import org.json.JSONObject

/** 服务器 `welcome` 响应中设备真正关心的字段。 */
data class RemoteWelcome(
    val sessionId: String,
    val serverTimeMs: Long,
    val heartbeatMs: Long,
    val maxInflight: Int,
    val granted: Set<String>,
    val resumeToken: String,
)

/**
 * `izuki-remote/1` 的纯协议编解码。
 *
 * 这里只做 JSON 组装 / 解析，不依赖 Android，便于 JVM 单测；
 * 传输、重连与状态机在 [RemoteLinkManager]。
 */
object RemoteProtocol {

    const val VERSION = "izuki-remote/1"

    /**
     * 已实现的可选能力。设置 / 文件 / 投屏方法落地后再逐个加入，
     * 避免服务端按 feature 下发尚未支持的方法。
     */
    val FEATURES = listOf(
        "grant.presets.v1",
        "control.v1",
        "session.v1",
        "settings.schema.v1",
        "settings.confirm.v1",
        "file.chunk.v1",
        "stream.thumbnail.v1",
        "stream.video.v1",
        "pairing.enroll.v1",
        "discovery.mdns.v1",
    )

    fun buildHello(
        id: Long,
        config: RemoteConfig,
        appVersion: String,
        androidSdk: Int,
        model: String,
        locale: String,
        capabilities: List<String>,
        backends: List<String>,
        timeMs: Long,
    ): JSONObject {
        val params = JSONObject()
            .put("protocol", VERSION)
            .put("device_id", config.deviceId)
            .put("device_name", model)
            .put("app_version", appVersion)
            .put("android_sdk", androidSdk)
            .put("model", model)
            .put("locale", locale)
            .put("features", JSONArray(FEATURES))
            .put("grants", JSONArray(config.wireGrants))
            .put("capabilities", JSONArray(capabilities))
            .put("backends", JSONArray(backends))
            .put(
                "stream",
                JSONObject()
                    .put("codecs", JSONArray(listOf("h264")))
                    .put("max_width", 1080)
                    .put("max_height", 2400)
                    .put("max_fps", 30),
            )
            .put("last_ack_seq", 0)
            .put("time_ms", timeMs)
        if (config.resumeToken.isNotBlank()) {
            params.put("resume_token", config.resumeToken)
        }
        return JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", "hello")
            .put("params", params)
    }

    /** 解析 `welcome`；`result.ok` 为 false 或结构不完整时返回 null。 */
    fun parseWelcome(message: JSONObject): RemoteWelcome? {
        val result = message.optJSONObject("result") ?: return null
        if (!result.optBoolean("ok", false)) return null
        val granted = buildSet {
            val array = result.optJSONArray("granted") ?: return@buildSet
            for (index in 0 until array.length()) {
                array.optString(index, "").takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
        return RemoteWelcome(
            sessionId = result.optString("session_id", ""),
            serverTimeMs = result.optLong("server_time_ms", 0L),
            heartbeatMs = result.optLong("heartbeat_ms", DEFAULT_HEARTBEAT_MS)
                .coerceIn(MIN_HEARTBEAT_MS, MAX_HEARTBEAT_MS),
            maxInflight = result.optInt("max_inflight", 4).coerceIn(1, 32),
            granted = granted,
            resumeToken = result.optString("resume_token", ""),
        )
    }

    fun buildPong(id: Any, requestTimeMs: Long, nowMs: Long, uptimeMs: Long): JSONObject =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put(
                "result",
                JSONObject()
                    .put("ok", true)
                    .put("t_ms", requestTimeMs)
                    .put("time_ms", nowMs)
                    .put("uptime_ms", uptimeMs),
            )

    /** 从响应中提取可读错误；协议层没有错误时返回 null。 */
    fun errorMessage(message: JSONObject): String? {
        message.optJSONObject("error")?.let { error ->
            val text = error.optString("message", "").ifBlank { "协议错误" }
            val code = error.optInt("code", 0)
            return if (code == 0) text else "$text（$code）"
        }
        val result = message.optJSONObject("result") ?: return null
        if (result.optBoolean("ok", true)) return null
        return result.optJSONObject("error")?.optString("message", "")
            ?.takeIf { it.isNotBlank() }
            ?: "远程请求失败"
    }

    /**
     * 指数退避：1s、2s、4s……上限 60s，叠加 ±[jitter] 抖动。
     * 传固定 [random] 可让单测得到确定值。
     */
    fun backoffDelayMs(
        attempt: Int,
        jitter: Double = 0.2,
        random: () -> Double = { Math.random() },
    ): Long {
        val exponent = attempt.coerceIn(1, 10)
        val base = (BASE_DELAY_MS shl (exponent - 1)).coerceAtMost(MAX_DELAY_MS)
        val factor = 1.0 - jitter + 2 * jitter * random().coerceIn(0.0, 1.0)
        return (base * factor).toLong().coerceAtLeast(MIN_DELAY_MS)
    }

    fun isAllowedServerUrl(url: String, allowInsecure: Boolean): Boolean {
        val trimmed = url.trim()
        return when {
            trimmed.startsWith("wss://", ignoreCase = true) -> true
            trimmed.startsWith("ws://", ignoreCase = true) -> allowInsecure
            else -> false
        }
    }

    private const val DEFAULT_HEARTBEAT_MS = 15_000L
    private const val MIN_HEARTBEAT_MS = 5_000L
    private const val MAX_HEARTBEAT_MS = 60_000L
    private const val BASE_DELAY_MS = 1_000L
    private const val MIN_DELAY_MS = 250L
    private const val MAX_DELAY_MS = 60_000L
}
