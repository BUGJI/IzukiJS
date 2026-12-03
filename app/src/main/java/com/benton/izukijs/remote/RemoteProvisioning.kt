package com.benton.izukijs.remote

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一次性配对配置。
 *
 * 可以由控制器生成 JSON，或编码成二维码文本：
 * `IZUKI1:<Base64URL(deflate(JSON))>`。也接受 `izukijs://pair?code=...`。
 *
 * [enrollToken] 是短期、单次令牌；[deviceSecret] 是预发的长期设备密钥，二者至少有一个。
 * 设备会先本地确认再写入，不会因为扫到二维码就静默获得全部权限。
 */
data class RemoteProvisioning(
    val serverUrl: String,
    val enrollToken: String = "",
    val deviceSecret: String = "",
    val deviceId: String = "",
    val preset: RemoteGrantPreset? = null,
    val grants: Set<RemoteGrant>? = null,
    val name: String = "",
) {
    val effectiveGrants: Set<RemoteGrant>
        get() = grants ?: preset?.grants ?: RemoteGrantPreset.STANDARD.grants

    val hasLongTermSecret: Boolean get() = deviceSecret.isNotBlank()
}

object RemoteProvisioningCodec {

    private const val PREFIX = "IZUKI1:"
    private const val DEEP_LINK = "izukijs"

    sealed interface Result {
        data class Ok(val provisioning: RemoteProvisioning) : Result
        data class Error(val message: String) : Result
    }

    fun encodeJson(provisioning: RemoteProvisioning): String = toJson(provisioning).toString()

    /** 生成二维码 / 粘贴串；压缩后的 JSON 通常只有 100~200 字节。 */
    fun encode(provisioning: RemoteProvisioning): String {
        val json = encodeJson(provisioning).toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        DeflaterOutputStream(
            output,
            Deflater(Deflater.BEST_COMPRESSION, true),
        ).use { it.write(json) }
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(output.toByteArray())
    }

    /** 也生成一个可被浏览器 / 聊天工具直接打开应用的深链接。 */
    fun encodeDeepLink(provisioning: RemoteProvisioning): String =
        "$DEEP_LINK://pair?code=${java.net.URLEncoder.encode(encode(provisioning), "UTF-8")}"

    fun decode(raw: String): Result {
        val text = raw.trim()
        if (text.isEmpty()) return Result.Error("配置为空")
        return runCatching {
            val payload = extractPayload(text)
            val json = if (payload.startsWith(PREFIX)) {
                inflate(payload.substring(PREFIX.length))
            } else {
                payload
            }
            parseJson(JSONObject(json))
        }.getOrElse { Result.Error("配置解析失败：${it.message}") }
    }

    private fun extractPayload(text: String): String {
        if (text.startsWith(PREFIX) || text.startsWith("{")) return text
        if (text.startsWith("$DEEP_LINK://", ignoreCase = true)) {
            val uri = URI(text)
            val code = uri.rawQuery
                ?.split('&')
                ?.firstOrNull { it.startsWith("code=", ignoreCase = true) }
                ?.substringAfter('=')
                ?: return text
            return URLDecoder.decode(code, "UTF-8")
        }
        return text
    }

    private fun inflate(payload: String): String {
        val compressed = Base64.getUrlDecoder().decode(payload)
        return InflaterInputStream(ByteArrayInputStream(compressed), Inflater(true)).use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun toJson(value: RemoteProvisioning): JSONObject = JSONObject().apply {
        put("v", 1)
        put("server", value.serverUrl)
        if (value.enrollToken.isNotBlank()) put("enroll", value.enrollToken)
        if (value.deviceSecret.isNotBlank()) put("secret", value.deviceSecret)
        if (value.deviceId.isNotBlank()) put("device_id", value.deviceId)
        value.preset?.let { put("preset", it.name.lowercase()) }
        value.grants?.let { grants ->
            put("grants", JSONArray().apply { grants.forEach { put(it.wireName) } })
        }
        if (value.name.isNotBlank()) put("name", value.name)
    }

    private fun parseJson(json: JSONObject): Result {
        val version = json.optInt("v", 1)
        if (version != 1) return Result.Error("不支持的配置版本：$version")
        val server = json.optString("server", "").trim()
        if (server.isEmpty()) return Result.Error("缺少 server")
        val enroll = json.optString("enroll", "").trim()
        val secret = json.optString("secret", "").trim()
        if (enroll.isEmpty() && secret.isEmpty()) {
            return Result.Error("配置需要 enroll 令牌或 device_secret")
        }
        val deviceId = json.optString("device_id", "").trim()
        if (secret.isNotEmpty() && deviceId.isEmpty()) {
            return Result.Error("预发 device_secret 需要同时提供 device_id")
        }
        val preset = json.optString("preset", "").trim().takeIf { it.isNotEmpty() }?.let { raw ->
            RemoteGrantPreset.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: return Result.Error("未知 preset：$raw")
        }
        val grants = json.optJSONArray("grants")?.let { array ->
            buildSet {
                for (index in 0 until array.length()) {
                    val grant = RemoteGrant.fromWire(array.optString(index, ""))
                        ?: return Result.Error("未知 grant：${array.optString(index)}")
                    add(grant)
                }
            }
        }
        return Result.Ok(
            RemoteProvisioning(
                serverUrl = server,
                enrollToken = enroll,
                deviceSecret = secret,
                deviceId = deviceId,
                preset = preset,
                grants = grants,
                name = json.optString("name", "").trim(),
            ),
        )
    }
}
