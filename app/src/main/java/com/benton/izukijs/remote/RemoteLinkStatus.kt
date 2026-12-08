package com.benton.izukijs.remote

/** 远程连接状态；UI 与前台通知都只读这一份快照。 */
enum class RemoteLinkState {
    DISABLED,
    IDLE,
    CONNECTING,
    CONNECTED,
    ERROR,
}

data class RemoteLinkStatus(
    val state: RemoteLinkState = RemoteLinkState.DISABLED,
    val serverUrl: String = "",
    val sessionId: String? = null,
    val lastError: String? = null,
    val connectedAt: Long = 0L,
    val heartbeatMs: Long = 15_000L,
) {
    val isConnected: Boolean get() = state == RemoteLinkState.CONNECTED
}
