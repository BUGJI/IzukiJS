package com.benton.izukijs.remote

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.benton.izukijs.core.prefs.PrefsStateStore
import com.benton.izukijs.security.SecretCipher
import java.security.SecureRandom
import kotlinx.coroutines.flow.StateFlow

/**
 * 远程连接配置持久化。
 *
 * [RemoteConfig.deviceSecret] 经 [SecretCipher] 加密后落盘，并且**不参与配置备份**；
 * 服务器地址 / 设备 id / grant 可以导出，便于换机后快速重新配对。
 */
class RemoteConfigRepository(context: Context) : PrefsStateStore<RemoteConfig>(
    context = context,
    prefsName = PREFS,
    defaultValue = RemoteConfig(),
) {

    val config: StateFlow<RemoteConfig> get() = state

    override fun read(): RemoteConfig {
        val grants = if (prefs.contains(KEY_GRANTS)) {
            RemoteGrant.parseWireNames(prefs.getString(KEY_GRANTS, "").orEmpty())
        } else {
            RemoteGrantPreset.STANDARD.grants
        }
        return RemoteConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            serverUrl = prefs.getString(KEY_SERVER_URL, "").orEmpty(),
            deviceId = prefs.getString(KEY_DEVICE_ID, "").orEmpty(),
            deviceSecret = SecretCipher.decrypt(prefs.getString(KEY_DEVICE_SECRET, "").orEmpty()),
            grants = grants,
            resumeToken = SecretCipher.decrypt(prefs.getString(KEY_RESUME_TOKEN, "").orEmpty()),
        )
    }

    override fun write(editor: SharedPreferences.Editor, value: RemoteConfig) {
        editor
            .putBoolean(KEY_ENABLED, value.enabled)
            .putString(KEY_SERVER_URL, value.serverUrl)
            .putString(KEY_DEVICE_ID, value.deviceId)
            .putString(KEY_DEVICE_SECRET, SecretCipher.encrypt(value.deviceSecret))
            .putString(KEY_RESUME_TOKEN, SecretCipher.encrypt(value.resumeToken))
            .putString(KEY_GRANTS, value.grants.joinToString(",") { it.wireName })
    }

    override fun normalize(value: RemoteConfig): RemoteConfig {
        val next = value.normalized()
        // 设备身份只生成一次；之后即使页面清空输入也不悄悄换 id，避免服务器出现幽灵设备。
        if (next.deviceId.isBlank() || next.deviceSecret.isBlank()) {
            return next.copy(
                deviceId = next.deviceId.ifBlank { newDeviceId() },
                deviceSecret = next.deviceSecret.ifBlank { newDeviceSecret() },
            )
        }
        return next
    }

    /** 首次进入页面或连接前调用，确保 hello 能拿到稳定身份。 */
    fun ensureIdentity(): RemoteConfig {
        val current = current()
        if (current.deviceId.isNotBlank() && current.deviceSecret.isNotBlank()) return current
        val next = current.copy(
            deviceId = newDeviceId(),
            deviceSecret = newDeviceSecret(),
        )
        save(next)
        return next
    }

    companion object {
        private const val PREFS = "izukijs_remote"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_SECRET = "device_secret"
        private const val KEY_RESUME_TOKEN = "resume_token"
        private const val KEY_GRANTS = "grants"

        /** 8 字节随机十六进制，带 `dev_` 前缀；不使用硬件序列号。 */
        fun newDeviceId(): String {
            val bytes = ByteArray(8)
            SecureRandom().nextBytes(bytes)
            return "dev_" + bytes.joinToString("") { "%02x".format(it) }
        }

        /** 32 字节随机、Base64URL 无填充，与 MCP 令牌同级别的设备凭据。 */
        fun newDeviceSecret(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return Base64.encodeToString(
                bytes,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )
        }
    }
}
