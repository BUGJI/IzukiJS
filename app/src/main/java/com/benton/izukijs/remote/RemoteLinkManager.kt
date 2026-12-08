package com.benton.izukijs.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.SystemClock
import com.benton.izukijs.BuildConfig
import com.benton.izukijs.core.log.LogBus
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

/**
 * 设备主动外连的连接管理器。
 *
 * 只负责传输层：连接、`hello` / `welcome`、心跳、断线退避、配置变更后重新握手。
 * 业务方法（input / settings / file / stream）由后续的 dispatcher 接入，不放进这里。
 *
 * 并发约定：所有连接状态迁移都在本对象锁内完成；OkHttp 回调线程只负责把结果交回，
 * 不在回调里做长耗时工作。
 */
class RemoteLinkManager(
    private val context: Context,
    private val configRepository: RemoteConfigRepository,
    private val logBus: LogBus,
    private val scope: CoroutineScope,
    private val appVersion: String,
    private val capabilitiesProvider: () -> List<String>,
    private val backendsProvider: () -> List<String>,
    private val allowInsecure: Boolean = BuildConfig.DEBUG,
) {

    private val _status = MutableStateFlow(RemoteLinkStatus())
    val status: StateFlow<RemoteLinkStatus> = _status.asStateFlow()

    private val client = OkHttpClient.Builder()
        // 传输层心跳由 OkHttp 处理；业务层 system.ping 另算。WS 不设读超时，避免长连接被误杀。
        .pingInterval(15, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val generation = AtomicLong(0)

    @Volatile
    private var desired = false

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var configJob: Job? = null

    @Volatile
    private var welcomeJob: Job? = null

    @Volatile
    private var lastConfig: RemoteConfig? = null

    @Volatile
    private var reconnectAttempt = 0

    @Volatile
    private var dispatcher: RemoteDispatcher? = null

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    @Volatile
    private var networkCallbackRegistered = false

    /**
     * Wi-Fi ↔ 蜂窝切换时立即重连，而不是等满退避。旧网络的 socket 由 onLost 关闭，
     * 新网络 onAvailable 会取消待执行的重连并直接握手。
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!desired) return
            synchronized(this@RemoteLinkManager) {
                if (socket != null && _status.value.state in ACTIVE_STATES) return
                reconnectJob?.cancel()
                reconnectJob = null
                reconnectAttempt = 0
                connect(configRepository.current())
            }
        }

        override fun onLost(network: Network) {
            if (!desired) return
            runCatching { socket?.close(CLOSE_NORMAL, "network lost") }
        }
    }

    /** 由 DI 组装时注入；连接层不直接构造业务分发器，避免反向依赖。 */
    fun attachDispatcher(dispatcher: RemoteDispatcher?) {
        this.dispatcher = dispatcher
    }

    /** 供 dispatcher 推送 `event.*` / `file.*` 通知；socket 已关闭时静默丢弃。 */
    fun sendEvent(event: JSONObject) {
        socket?.send(event.toString())
    }

    /** 供文件 / 投屏发送二进制帧；socket 已关闭或发送队列拒绝时返回 false。 */
    fun sendBinary(bytes: ByteArray): Boolean =
        socket?.send(ByteString.of(*bytes)) == true

    @Synchronized
    fun start() {
        desired = true
        registerNetworkCallback()
        val config = configRepository.ensureIdentity()
        lastConfig = config
        observeConfig()
        if (!config.enabled) {
            publish(RemoteLinkState.DISABLED)
            return
        }
        if (!config.isConfigured) {
            publish(RemoteLinkState.ERROR, error = "请先填写服务器地址与设备密钥")
            return
        }
        // 服务可能因重复 start / 通知栏操作被再次拉起；已有活动连接时不要开第二条。
        if (socket != null && _status.value.state in ACTIVE_STATES) return
        connect(config)
    }

    @Synchronized
    fun stop() {
        desired = false
        unregisterNetworkCallback()
        generation.incrementAndGet()
        reconnectJob?.cancel()
        reconnectJob = null
        welcomeJob?.cancel()
        welcomeJob = null
        runCatching { socket?.close(CLOSE_NORMAL, "user stop") }
        socket = null
        dispatcher?.onDisconnected()
        publish(RemoteLinkState.DISABLED, sessionId = null)
    }

    /** 配置变更后由 UI 主动触发；内部也会监听配置自动重连。 */
    @Synchronized
    fun restart() {
        stop()
        start()
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        networkCallbackRegistered = runCatching {
            connectivity?.registerDefaultNetworkCallback(networkCallback)
            true
        }.getOrDefault(false)
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        networkCallbackRegistered = false
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
    }

    private fun observeConfig() {
        if (configJob != null) return
        configJob = scope.launch {
            configRepository.state.collect { config ->
                val previous = lastConfig
                lastConfig = config
                if (!desired || previous == null) return@collect
                if (!config.enabled) {
                    stop()
                    return@collect
                }
                if (!previous.enabled) {
                    // 服务已在运行、用户只把开关打开：没有身份 / grant 变化也要发起连接。
                    connect(config)
                    return@collect
                }
                val identityChanged = previous.serverUrl != config.serverUrl ||
                    previous.deviceId != config.deviceId ||
                    previous.deviceSecret != config.deviceSecret
                val grantsChanged = previous.grants != config.grants
                if (identityChanged || grantsChanged) {
                    // grant 只在 hello 中上报；变更后必须重新握手，服务器才能立即收紧 / 放开权限。
                    logBus.info("🔗 远程连接配置已变更，重新握手")
                    generation.incrementAndGet()
                    runCatching { socket?.close(CLOSE_NORMAL, "config changed") }
                    socket = null
                    dispatcher?.onDisconnected()
                    connect(config)
                }
            }
        }
    }

    @Synchronized
    private fun connect(config: RemoteConfig) {
        if (!desired) return
        if (!RemoteProtocol.isAllowedServerUrl(config.serverUrl, allowInsecure)) {
            publish(
                RemoteLinkState.ERROR,
                sessionId = null,
                error = if (allowInsecure) {
                    "服务器地址必须以 wss:// 或 ws:// 开头"
                } else {
                    "服务器地址必须以 wss:// 开头"
                },
            )
            return
        }
        // 网络切换 / 手动重连可能走到这里；先关闭旧 socket，避免同一设备出现两条连接。
        if (socket != null) {
            runCatching { socket?.close(CLOSE_NORMAL, "reconnect") }
            socket = null
            dispatcher?.onDisconnected()
        }
        val gen = generation.incrementAndGet()
        reconnectJob?.cancel()
        reconnectJob = null
        welcomeJob?.cancel()
        welcomeJob = null
        publish(RemoteLinkState.CONNECTING, serverUrl = config.serverUrl, sessionId = null)
        logBus.info("🔗 正在连接远程控制器：${config.serverUrl}")
        val request = Request.Builder()
            .url(config.serverUrl)
            .header("Authorization", "Bearer ${config.deviceSecret}")
            .header("X-Izuki-Protocol", "1")
            .build()
        socket = client.newWebSocket(request, Listener(gen))
    }

    /**
     * 从 `onOpen` 开始计时，避免把 TLS 握手与代理连接时间算进 welcome 超时；
     * 慢网络下 5 秒仍然足够完成一次本地 JSON 往返。
     */
    private fun startWelcomeTimeout(gen: Long) {
        welcomeJob?.cancel()
        welcomeJob = scope.launch {
            delay(WELCOME_TIMEOUT_MS)
            if (generation.get() == gen && _status.value.state == RemoteLinkState.CONNECTING) {
                logBus.warn("🔗 远程连接握手超时")
                runCatching { socket?.close(CLOSE_HANDSHAKE_TIMEOUT, "hello timeout") }
                socket = null
                // 不能先自增 generation，否则 handleDisconnect 的 gen 校验会直接 return，
                // 状态会永久停在 CONNECTING 且不会重连。
                handleDisconnect("握手超时：服务器未返回 welcome", gen)
            }
        }
    }

    private fun sendHello(webSocket: WebSocket, gen: Long) {
        val config = configRepository.current()
        val hello = RemoteProtocol.buildHello(
            id = HELLO_ID,
            config = config,
            appVersion = appVersion,
            androidSdk = Build.VERSION.SDK_INT,
            model = Build.MODEL.orEmpty(),
            locale = Locale.getDefault().toLanguageTag(),
            capabilities = capabilitiesProvider(),
            backends = backendsProvider(),
            timeMs = System.currentTimeMillis(),
        )
        if (!webSocket.send(hello.toString())) {
            handleDisconnect("hello 发送失败", gen)
        }
    }

    @Synchronized
    private fun handleDisconnect(reason: String, gen: Long) {
        if (gen != generation.get()) return
        socket = null
        welcomeJob?.cancel()
        welcomeJob = null
        if (!desired) {
            publish(RemoteLinkState.DISABLED)
            return
        }
        dispatcher?.onDisconnected()
        publish(RemoteLinkState.ERROR, sessionId = null, error = reason)
        logBus.warn("🔗 远程连接断开：$reason")
        scheduleReconnect()
    }

    @Synchronized
    private fun scheduleReconnect() {
        if (!desired || reconnectJob?.isActive == true) return
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(MAX_ATTEMPT)
        val delayMs = RemoteProtocol.backoffDelayMs(reconnectAttempt)
        logBus.info("🔗 ${delayMs}ms 后重试远程连接（第 $reconnectAttempt 次）")
        reconnectJob = scope.launch {
            delay(delayMs)
            // 先清空句柄再连接：connect() 会取消待执行的重连任务，不能把当前协程自己取消掉。
            synchronized(this@RemoteLinkManager) { reconnectJob = null }
            connect(configRepository.current())
        }
    }

    private fun publish(
        state: RemoteLinkState,
        serverUrl: String = _status.value.serverUrl,
        sessionId: String? = _status.value.sessionId,
        error: String? = null,
        heartbeatMs: Long = _status.value.heartbeatMs,
    ) {
        _status.value = RemoteLinkStatus(
            state = state,
            serverUrl = serverUrl,
            sessionId = sessionId,
            lastError = error,
            connectedAt = if (state == RemoteLinkState.CONNECTED) {
                _status.value.connectedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
            } else {
                0L
            },
            heartbeatMs = heartbeatMs,
        )
    }

    private inner class Listener(private val gen: Long) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (generation.get() != gen) return
            startWelcomeTimeout(gen)
            sendHello(webSocket, gen)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (generation.get() != gen) return
            val message = runCatching { JSONObject(text) }.getOrNull()
            if (message == null) {
                logBus.warn("🔗 远程消息不是合法 JSON，已忽略")
                return
            }
            when {
                message.optLong("id", -1L) == HELLO_ID && message.has("result") -> onWelcome(message)
                message.optString("method") == "system.ping" -> onPing(webSocket, message)
                message.optString("method") == "system.disconnect" -> {
                    logBus.info("🔗 服务器要求断开远程连接")
                    stop()
                }
                else -> dispatcher?.onRequest(message) { response ->
                    webSocket.send(response.toString())
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (generation.get() != gen) return
            dispatcher?.onBinary(bytes.toByteArray())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // 旧 socket 的失败回调可能晚于新连接建立，不能影响当前 generation。
            if (generation.get() != gen) return
            handleDisconnect(t.message ?: "连接失败", gen)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            // 旧 socket 被服务器以 4404 取代时，新连接可能已经建立；
            // 没有 generation 校验会把新连接一起置为 desired=false 并取消新流。
            if (generation.get() != gen) return
            if (!desired) return
            if (code in FATAL_CLOSE_CODES) {
                // 协议不兼容 / 被禁用 / 被新连接取代：继续重连只会和服务器互相踢下线。
                desired = false
                socket = null
                dispatcher?.onDisconnected()
                publish(RemoteLinkState.ERROR, sessionId = null, error = "服务器拒绝连接（$code）")
                return
            }
            handleDisconnect("连接关闭（$code）", gen)
        }

        private fun onWelcome(message: JSONObject) {
            val welcome = RemoteProtocol.parseWelcome(message)
            if (welcome == null) {
                handleDisconnect(
                    RemoteProtocol.errorMessage(message) ?: "welcome 解析失败",
                    gen,
                )
                return
            }
            reconnectAttempt = 0
            generation.set(gen)
            welcomeJob?.cancel()
            welcomeJob = null
            _status.value = RemoteLinkStatus(
                state = RemoteLinkState.CONNECTED,
                serverUrl = _status.value.serverUrl,
                sessionId = welcome.sessionId,
                lastError = null,
                connectedAt = System.currentTimeMillis(),
                heartbeatMs = welcome.heartbeatMs,
            )
            // 会话恢复令牌下次重连时带上；只保存在设备本地，不参与备份。
            if (welcome.resumeToken.isNotBlank() &&
                welcome.resumeToken != configRepository.current().resumeToken
            ) {
                configRepository.save(
                    configRepository.current().copy(resumeToken = welcome.resumeToken),
                )
            }
            logBus.success("🔗 远程控制器已连接：${welcome.sessionId}")
            runCatching {
                socket?.send(
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("method", "system.ready")
                        .put(
                            "params",
                            JSONObject()
                                .put("device_id", configRepository.current().deviceId)
                                .put("resumed", false),
                        )
                        .toString(),
                )
            }
        }

        private fun onPing(webSocket: WebSocket, message: JSONObject) {
            val params = message.optJSONObject("params") ?: JSONObject()
            val pong = RemoteProtocol.buildPong(
                id = message.opt("id") ?: 0,
                requestTimeMs = params.optLong("t_ms", 0L),
                nowMs = System.currentTimeMillis(),
                uptimeMs = SystemClock.elapsedRealtime(),
            )
            webSocket.send(pong.toString())
        }
    }

    private companion object {
        val ACTIVE_STATES = setOf(RemoteLinkState.CONNECTING, RemoteLinkState.CONNECTED)
        val FATAL_CLOSE_CODES = setOf(4402, 4403, 4404)
        const val HELLO_ID = 1L
        const val WELCOME_TIMEOUT_MS = 5_000L
        const val MAX_ATTEMPT = 10
        const val CLOSE_NORMAL = 1000
        const val CLOSE_HANDSHAKE_TIMEOUT = 4401
    }
}
