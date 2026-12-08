package com.benton.izukijs.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.benton.izukijs.core.permission.LocalNetworkPermission
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 局域网控制器发现（mDNS / DNS-SD）。
 *
 * 服务端只需注册 `_izukijs._tcp`，TXT 可选 `path`（默认 `/v1/device`）与 `tls=1`。
 * 发现只提供服务器地址，仍然需要 enroll 令牌或设备密钥才能连接。
 */
class RemoteServerDiscovery(context: Context) {

    data class Server(
        val name: String,
        val url: String,
    )

    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(NsdManager::class.java)

    private val _servers = MutableStateFlow<List<Server>>(emptyList())
    val servers: StateFlow<List<Server>> = _servers.asStateFlow()

    private val foundNames = ConcurrentHashMap.newKeySet<String>()
    private val resolving = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var listener: NsdManager.DiscoveryListener? = null

    fun isLocalNetworkGranted(): Boolean = LocalNetworkPermission.isGranted(appContext)

    /** 返回是否真正开始发现；缺少本地网络权限或系统不支持时返回 false。 */
    fun start(): Boolean {
        if (nsd == null) return false
        if (!isLocalNetworkGranted()) return false
        if (listener != null) return true
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                listener = null
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                listener = null
            }

            override fun onDiscoveryStopped(serviceType: String) {
                listener = null
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.startsWith(SERVICE_TYPE.trimEnd('.'))) return
                if (!foundNames.add(serviceInfo.serviceName)) return
                if (!resolving.add(serviceInfo.serviceName)) return
                runCatching {
                    nsd.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                resolving.remove(serviceInfo.serviceName)
                            }

                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                resolving.remove(serviceInfo.serviceName)
                                val host = serviceInfo.host?.hostAddress ?: return
                                val port = serviceInfo.port
                                if (port <= 0) return
                                val attributes = serviceInfo.attributes.orEmpty()
                                val path = attributes["path"]
                                    ?.toString(Charsets.UTF_8)
                                    ?.trim()
                                    ?.takeIf { it.startsWith("/") }
                                    ?: "/v1/device"
                                val tls = attributes["tls"]
                                    ?.toString(Charsets.UTF_8)
                                    ?.trim()
                                    ?.let { it == "1" || it.equals("true", ignoreCase = true) }
                                    ?: false
                                val scheme = if (tls) "wss" else "ws"
                                val url = "$scheme://$host:$port$path"
                                _servers.value = (_servers.value.filterNot {
                                    it.name == serviceInfo.serviceName
                                } + Server(serviceInfo.serviceName, url)).sortedBy { it.name }
                            }
                        },
                    )
                }.onFailure {
                    resolving.remove(serviceInfo.serviceName)
                    foundNames.remove(serviceInfo.serviceName)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                foundNames.remove(serviceInfo.serviceName)
                resolving.remove(serviceInfo.serviceName)
                _servers.value = _servers.value.filterNot { it.name == serviceInfo.serviceName }
            }
        }
        listener = discovery
        return runCatching {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
            true
        }.getOrElse {
            listener = null
            false
        }
    }

    fun stop() {
        listener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        listener = null
        resolving.clear()
        foundNames.clear()
        _servers.value = emptyList()
    }

    private companion object {
        const val SERVICE_TYPE = "_izukijs._tcp."
    }
}
