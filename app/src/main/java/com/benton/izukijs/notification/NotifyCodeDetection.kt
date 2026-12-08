package com.benton.izukijs.notification

/**
 * 从通知正文里提取验证码 / 动态码。
 *
 * 只用于 Bark 渠道的自动复制；抽成纯函数便于单测，避免关键词或边界调整时
 * 只能靠真机验证。
 */
internal object NotifyCodeDetection {

    private val keyword = Regex(
        "验证码|授权码|校验码|检验码|确认码|激活码|动态码|安全码|验证代码|code|verification",
        RegexOption.IGNORE_CASE,
    )

    /** 4~8 位连续数字，且左右不能紧邻其它数字。 */
    private val digits = Regex("(?<!\\d)(\\d{4,8})(?!\\d)")

    fun detect(text: String): String? {
        if (!keyword.containsMatchIn(text)) return null
        return digits.find(text)?.groupValues?.getOrNull(1)
    }
}
