package com.benton.izukijs.notification.channels

import com.benton.izukijs.notification.HttpTransport
import com.benton.izukijs.notification.NotifyTransport

/** 记录请求并按需返回固定响应的假传输层，用于渠道 sender 单测。 */
internal class FakeNotifyTransport(
    private val responder: (Request) -> HttpTransport.Result = { HttpTransport.Result(200, "{}") },
) : NotifyTransport {

    data class Request(
        val url: String,
        val method: String,
        val contentType: String?,
        val headers: Map<String, String>,
        val body: String?,
        val timeoutMs: Int,
    )

    val requests = mutableListOf<Request>()

    override fun request(
        url: String,
        method: String,
        contentType: String?,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Int,
    ): HttpTransport.Result {
        val request = Request(url, method, contentType, headers, body, timeoutMs)
        requests += request
        return responder(request)
    }
}
