package com.benton.izukijs.mcp

import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.log.LogLevel
import com.benton.izukijs.mcp.net.HttpRequest
import com.benton.izukijs.mcp.net.HttpResponse
import com.benton.izukijs.mcp.protocol.McpProtocolHandler
import com.benton.izukijs.mcp.tools.McpTool
import com.benton.izukijs.mcp.tools.McpToolResult
import com.benton.izukijs.mcp.tools.OperationRegistry
import com.benton.izukijs.testing.FakeAuditSink
import com.benton.izukijs.testing.FakeMcpCatalog
import com.benton.izukijs.testing.FakeMcpLogSink
import com.benton.izukijs.testing.FakeMcpResources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** MCP HTTP 入口的鉴权、会话与 Token 轮换测试。 */
class McpHttpHandlerTest {

    private lateinit var dispatcher: ExecutorService
    private lateinit var logBus: LogBus
    private val logs = CopyOnWriteArrayList<Pair<LogLevel, String>>()
    private val sessions = ConcurrentHashMap<String, Long>()

    private val catalog = FakeMcpCatalog(
        listOf(
            McpTool("ping_tool", "测试工具", JSONObject(), synchronous = true) {
                McpToolResult.text("""{"ok":true}""")
            },
        ),
    )

    private val protocol: McpProtocolHandler by lazy {
        McpProtocolHandler(
            registry = catalog,
            resources = FakeMcpResources(),
            operations = OperationRegistry(),
            auditLog = FakeAuditSink(),
            logBus = FakeMcpLogSink(),
            toolDispatcher = dispatcher,
            serverVersion = "test",
        )
    }

    @Before
    fun setUp() {
        dispatcher = Executors.newSingleThreadExecutor()
        logBus = LogBus(
            clock = { 1_000L },
            elapsed = { 0L },
            logcat = { level, message -> logs += level to message },
            emitIntervalMs = 0L,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        dispatcher.shutdownNow()
        dispatcher.awaitTermination(2, TimeUnit.SECONDS)
    }

    private fun handler(token: String): McpHttpHandler =
        McpHttpHandler(protocol = protocol, token = token, logBus = logBus, sessions = sessions)

    private fun request(
        method: String,
        path: String = "/mcp",
        token: String? = null,
        sessionId: String? = null,
        body: String = "",
    ): HttpRequest {
        val headers = buildMap {
            token?.let { put("authorization", "Bearer $it") }
            sessionId?.let { put("mcp-session-id", it) }
        }
        return HttpRequest(method = method, path = path, headers = headers, body = body.toByteArray())
    }

    private fun rpcBody(method: String, params: JSONObject = JSONObject()): String =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", method)
            .put("params", params)
            .toString()

    private fun initialize(token: String, handler: McpHttpHandler): String {
        val body = rpcBody("initialize", JSONObject().put("protocolVersion", "2025-06-18"))
        val response = handler.handle(request("POST", token = token, body = body))
        assertEquals(200, response.status)
        val sessionId = response.headers["Mcp-Session-Id"]
        assertNotNull(sessionId)
        return sessionId!!
    }

    private fun text(response: HttpResponse): String =
        String(response.body, Charsets.UTF_8)

    @Test
    fun rejectsMissingOrWrongBearerToken() {
        val handler = handler("s3cret")

        assertEquals(401, handler.handle(request("POST", body = rpcBody("ping"))).status)
        assertEquals(401, handler.handle(request("POST", token = "wrong", body = rpcBody("ping"))).status)
        assertEquals(
            401,
            handler.handle(
                HttpRequest(
                    method = "POST",
                    path = "/mcp",
                    headers = mapOf("authorization" to "Basic s3cret"),
                    body = rpcBody("ping").toByteArray(),
                ),
            ).status,
        )
        assertTrue(logs.any { it.first == LogLevel.WARN && it.second.contains("未授权") })
    }

    @Test
    fun blankTokenNeverAuthorizes() {
        val response = handler("").handle(request("POST", token = "", body = rpcBody("ping")))

        assertEquals(401, response.status)
        assertFalse(sessions.isNotEmpty())
    }

    @Test
    fun healthIsPublicAndContainsNoCredentials() {
        val response = handler("s3cret").handle(request("GET", path = "/health"))

        assertEquals(200, response.status)
        val body = JSONObject(text(response))
        assertEquals("ok", body.getString("status"))
        assertFalse(text(response).contains("s3cret"))
    }

    @Test
    fun validTokenCreatesSessionAndAcceptsFollowUp() {
        val handler = handler("s3cret")
        val sessionId = initialize("s3cret", handler)

        val followUp = handler.handle(
            request("POST", token = "s3cret", sessionId = sessionId, body = rpcBody("ping")),
        )

        assertEquals(200, followUp.status)
        assertTrue(JSONObject(text(followUp)).has("result"))
        assertEquals(1, handler.sessionCount)
    }

    @Test
    fun unknownSessionIsRejected() {
        val response = handler("s3cret").handle(
            request("POST", token = "s3cret", sessionId = "missing-session", body = rpcBody("ping")),
        )

        assertEquals(404, response.status)
        assertEquals("Session not found", text(response))
    }

    @Test
    fun deleteEndsSessionAndNextRequestGets404() {
        val handler = handler("s3cret")
        val sessionId = initialize("s3cret", handler)

        assertEquals(
            200,
            handler.handle(request("DELETE", token = "s3cret", sessionId = sessionId)).status,
        )
        assertEquals(
            404,
            handler.handle(
                request("POST", token = "s3cret", sessionId = sessionId, body = rpcBody("ping")),
            ).status,
        )
    }

    @Test
    fun rotationRejectsOldTokenAndRequiresNewTokenEvenForExistingSession() {
        val sessionId = initialize("old-token", handler("old-token"))
        val rotated = handler("new-token")

        assertEquals(
            401,
            rotated.handle(
                request("POST", token = "old-token", sessionId = sessionId, body = rpcBody("ping")),
            ).status,
        )
        assertEquals(
            401,
            rotated.handle(
                request("POST", token = "old-token", body = rpcBody("ping")),
            ).status,
        )
        val withNewToken = rotated.handle(
            request("POST", token = "new-token", sessionId = sessionId, body = rpcBody("ping")),
        )
        assertEquals(200, withNewToken.status)
    }

    @Test
    fun accessTokenIsNeverWrittenToLogs() {
        val handler = handler("top-secret-token")
        handler.handle(request("POST", body = rpcBody("ping")))
        val sessionId = initialize("top-secret-token", handler)
        handler.handle(
            request("POST", token = "top-secret-token", sessionId = sessionId, body = rpcBody("ping")),
        )

        assertTrue(logs.isNotEmpty())
        assertFalse(logs.any { (_, line) -> line.contains("top-secret-token") })
    }
}
