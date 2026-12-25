package com.benton.izukijs.mcp.core

/**
 * 审计日志 / 参数摘要共用的敏感键识别。
 *
 * 与 `RemoteSettingsMetadata` 的脱敏范围保持接近，额外覆盖解锁 PIN 等设备凭据；
 * 独立成对象是为了让 MCP 审计与日志摘要不会各自漏掉某个键。
 */
internal object McpSensitiveKeys {

    private val CONTAINS = listOf(
        "token",
        "password",
        "passwd",
        "secret",
        "apikey",
        "api_key",
        "authorization",
        "credential",
        "private_key",
        "privatekey",
    )

    private val EXACT = setOf("pin", "pincode", "pin_code", "passcode")

    fun isSensitive(key: String): Boolean {
        val lower = key.trim().lowercase()
        return lower in EXACT || CONTAINS.any { lower.contains(it) }
    }
}
