package com.benton.izukijs.remote

/**
 * 远程连接配置。
 *
 * [deviceSecret] 只在设备本地保存（经 Keystore 加密），不写入配置备份、
 * 不写入日志、不会通过任何接口回传。服务器地址与设备 id 可以备份，
 * 换机后重新配对即可。
 */
data class RemoteConfig(
    val enabled: Boolean = false,
    val serverUrl: String = "",
    val deviceId: String = "",
    val deviceSecret: String = "",
    val grants: Set<RemoteGrant> = RemoteGrantPreset.STANDARD.grants,
    /** 服务端下发的短期恢复令牌；不参与备份。 */
    val resumeToken: String = "",
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && deviceId.isNotBlank() && deviceSecret.isNotBlank()

    val preset: RemoteGrantPreset?
        get() = RemoteGrantPreset.matching(grants)

    val wireGrants: List<String>
        get() = grants.map { it.wireName }.sorted()

    fun normalized(): RemoteConfig = copy(
        serverUrl = serverUrl.trim().trimEnd('/'),
        deviceId = deviceId.trim(),
        grants = grants.toSet(),
    )
}
