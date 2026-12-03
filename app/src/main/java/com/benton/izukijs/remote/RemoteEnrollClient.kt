package com.benton.izukijs.remote

import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 设备配对（enroll）。
 *
 * 控制器生成短期 `enroll_token` 后，设备通过 HTTPS 换取设备 id / 长期密钥 / WS 地址。
 * 配置里如果已经带预发 `device_secret`，则跳过网络请求，适合离线批量烧录。
 */
class RemoteEnrollClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
) {

    sealed interface Result {
        data class Success(
            val serverUrl: String,
            val deviceId: String,
            val deviceSecret: String,
        ) : Result

        data class Error(val message: String, val retriable: Boolean = false) : Result
    }

    suspend fun enroll(
        provisioning: RemoteProvisioning,
        appVersion: String,
        androidSdk: Int,
        model: String,
    ): Result = withContext(Dispatchers.IO) {
        if (provisioning.deviceSecret.isNotBlank()) {
            if (provisioning.deviceId.isBlank()) {
                return@withContext Result.Error("预发密钥配置缺少 device_id")
            }
            return@withContext Result.Success(
                serverUrl = provisioning.serverUrl,
                deviceId = provisioning.deviceId,
                deviceSecret = provisioning.deviceSecret,
            )
        }
        val enrollToken = provisioning.enrollToken
        if (enrollToken.isBlank()) {
            return@withContext Result.Error("缺少 enroll 令牌")
        }
        val endpoint = runCatching { enrollEndpoint(provisioning.serverUrl) }.getOrNull()
            ?: return@withContext Result.Error("服务器地址不合法")
        val body = JSONObject()
            .put("device_name", model)
            .put("device_id", provisioning.deviceId)
            .put("app_version", appVersion)
            .put("android_sdk", androidSdk)
            .put("model", model)
            .toString()
            .toRequestBody(JSON)
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $enrollToken")
            .post(body)
            .build()
        runCatching {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use Result.Error(
                        "配对失败（HTTP ${response.code}）",
                        retriable = response.code >= 500 || response.code == 429,
                    )
                }
                val json = runCatching { JSONObject(text) }.getOrNull()
                    ?: return@use Result.Error("配对响应不是合法 JSON")
                val deviceId = json.optString("device_id", "").trim()
                val secret = json.optString("device_secret", "").trim()
                if (deviceId.isEmpty() || secret.isEmpty()) {
                    return@use Result.Error("配对响应缺少 device_id / device_secret")
                }
                Result.Success(
                    serverUrl = json.optString("ws_url", provisioning.serverUrl).trim()
                        .ifEmpty { provisioning.serverUrl },
                    deviceId = deviceId,
                    deviceSecret = secret,
                )
            }
        }.getOrElse { t ->
            Result.Error(t.message ?: "配对请求失败", retriable = true)
        }
    }

    private fun enrollEndpoint(serverUrl: String): String {
        val uri = URI(serverUrl.trim())
        val scheme = when (uri.scheme?.lowercase()) {
            "wss" -> "https"
            "ws" -> "http"
            "https", "http" -> uri.scheme.lowercase()
            else -> error("服务器地址必须以 wss:// 或 ws:// 开头")
        }
        val host = uri.host ?: error("服务器地址缺少 host")
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        return URI(scheme, null, host, port, "/api/v1/devices/enroll", null, null).toString()
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
