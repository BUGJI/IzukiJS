package com.benton.izukijs.notification

/**
 * 通知渠道的 HTTP 发送端口。
 *
 * 默认实现直接走 [HttpTransport]；测试可注入假实现，避免真实网络与超时。
 * 渠道 sender 只依赖这个接口，不再直接引用静态对象。
 */
internal interface NotifyTransport {
    fun request(
        url: String,
        method: String = "POST",
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        timeoutMs: Int = 10_000,
    ): HttpTransport.Result
}

internal object HttpNotifyTransport : NotifyTransport {
    override fun request(
        url: String,
        method: String,
        contentType: String?,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Int,
    ): HttpTransport.Result =
        HttpTransport.request(url, method, contentType, headers, body, timeoutMs)
}
