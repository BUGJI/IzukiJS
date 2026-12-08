package com.benton.izukijs.notification

import android.content.Context
import com.benton.izukijs.R
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.core.notification.NotifyChannelType
import com.benton.izukijs.core.notification.NotifyEvent
import com.benton.izukijs.core.notification.NotifyFilters
import com.benton.izukijs.core.notification.NotifyKind
import com.benton.izukijs.core.notification.NotifyLevel
import com.benton.izukijs.core.notification.NotifySource
import com.benton.izukijs.core.notification.NotificationSettings
import com.benton.izukijs.notification.channels.NotifySenderRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** 单个渠道的发送结果。 */
data class NotifyDelivery(
    val channelId: String,
    val channelName: String,
    val ok: Boolean,
    val error: String? = null,
)

/** 一次分发的汇总结果。 */
data class NotifyReport(
    val delivered: List<NotifyDelivery> = emptyList(),
    val failed: List<NotifyDelivery> = emptyList(),
    val skipped: Boolean = false,
    val noChannel: Boolean = false,
) {
    val ok: Boolean get() = delivered.isNotEmpty() && failed.isEmpty()

    fun toJson(): String = JSONObject().apply {
        put("ok", ok)
        put(
            "delivered",
            JSONArray().apply { delivered.forEach { put(it.channelId) } },
        )
        put(
            "failed",
            JSONArray().apply {
                failed.forEach { item ->
                    put(
                        JSONObject().apply {
                            put("channel", item.channelId)
                            put("error", item.error.orEmpty())
                        },
                    )
                }
            },
        )
        if (skipped) put("skipped", true)
        if (noChannel) put("noChannel", true)
    }.toString()
}

/**
 * 通知分发器：按全局开关与渠道过滤，把事件并行投递到本地与远程渠道。
 *
 * 发送是阻塞式的（[HttpURLConnection]），[dispatch] 会丢到 IO 线程；
 * 脚本 API 需要同步结果时直接调用 [dispatchBlocking]。
 */
class NotificationDispatcher internal constructor(
    context: Context,
    private val settingsRepository: NotificationSettingsRepository,
    private val logBus: LogBus,
    private val transport: NotifyTransport,
) {

    /** 生产入口：默认走真实 HTTP；测试使用 internal 构造注入假 transport。 */
    constructor(
        context: Context,
        settingsRepository: NotificationSettingsRepository,
        logBus: LogBus,
    ) : this(context, settingsRepository, logBus, HttpNotifyTransport)

    private val appContext = context.applicationContext
    private val localNotifier = LocalNotifier(appContext, logBus)
    private val remoteSenders = NotifySenderRegistry(transport)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rateWindows = HashMap<String, ArrayDeque<Long>>()
    private val rateLock = Any()

    fun currentSettings(): NotificationSettings = settingsRepository.current()

    fun dispatch(event: NotifyEvent) {
        scope.launch { runCatching { dispatchBlocking(event) } }
    }

    fun dispatchBlocking(
        event: NotifyEvent,
        targetChannelIds: Set<String>? = null,
    ): NotifyReport {
        val settings = settingsRepository.current()
        if (!NotifyFilters.eventAllowed(settings, event)) {
            return NotifyReport(skipped = true)
        }
        val channels = settings.channels
            .asSequence()
            .filter { targetChannelIds == null || it.id in targetChannelIds }
            .filter { NotifyFilters.channelAccepts(it, event) }
            .toList()
        if (channels.isEmpty()) return NotifyReport(noChannel = true)

        val enriched = enrich(event, settings)
        val delivered = mutableListOf<NotifyDelivery>()
        val failed = mutableListOf<NotifyDelivery>()
        channels.forEach { channel ->
            val result = sendWithRetry(channel, enriched, settings)
            if (result.ok) delivered += result else failed += result
        }
        return NotifyReport(delivered, failed)
    }

    /** 发送测试消息；跳过全局开关与级别过滤，直接投递到指定渠道。 */
    fun sendTest(channelId: String): NotifyReport {
        val settings = settingsRepository.current()
        val channel = settings.channels.firstOrNull { it.id == channelId }
            ?: return NotifyReport(failed = emptyList(), noChannel = true)
        return sendTest(channel)
    }

    /** 发送测试消息到未保存的草稿渠道，便于新建时先验证配置。 */
    fun sendTest(channel: NotifyChannel): NotifyReport {
        val settings = settingsRepository.current()
        val now = System.currentTimeMillis()
        val event = NotifyEvent(
            level = NotifyLevel.INFO,
            kind = NotifyKind.SCRIPT,
            title = "Izuki JS",
            text = appContext.getString(R.string.notif_test_text),
            source = NotifySource.SCRIPT,
            timestamp = now,
        )
        val result = sendWithRetry(channel, event, settings, enforceRateLimit = false)
        return if (result.ok) {
            NotifyReport(delivered = listOf(result))
        } else {
            NotifyReport(failed = listOf(result))
        }
    }

    private fun enrich(event: NotifyEvent, settings: NotificationSettings): NotifyEvent {
        if (!settings.includeErrorTail) return event.copy(errorTail = null)
        val tail = event.errorTail
            ?.takeLast(settings.errorTailChars.coerceAtLeast(0))
            ?.takeIf { it.isNotBlank() }
            ?: return event
        return event.copy(
            errorTail = tail,
            text = listOf(event.text, tail).filter { it.isNotBlank() }.joinToString("\n"),
        )
    }

    private fun sendWithRetry(
        channel: NotifyChannel,
        event: NotifyEvent,
        settings: NotificationSettings,
        enforceRateLimit: Boolean = true,
    ): NotifyDelivery {
        if (enforceRateLimit && !rateAllowed(channel, settings.rateLimitPerMinute)) {
            logBus.warn("通知已限流: ${channel.label}")
            return NotifyDelivery(channel.id, channel.label, false, "rate limited")
        }
        val attempts = channel.retries.coerceIn(0, 5) + 1
        var last: NotifySendException? = null
        for (attempt in 0 until attempts) {
            try {
                sendOnce(channel, event)
                logBus.debug("通知已发送: ${channel.label} (${event.kind.key})")
                return NotifyDelivery(channel.id, channel.label, true)
            } catch (t: NotifySendException) {
                last = t
            } catch (t: Throwable) {
                last = NotifySendException(t.message ?: t.javaClass.simpleName, t)
            }
            if (attempt < attempts - 1) {
                runCatching { Thread.sleep((500L shl attempt).coerceAtMost(5_000L)) }
            }
        }
        val message = last?.message ?: "unknown error"
        logBus.warn("通知发送失败: ${channel.label} - ${message.take(120)}")
        return NotifyDelivery(channel.id, channel.label, false, message.take(200))
    }

    private fun rateAllowed(channel: NotifyChannel, perMinute: Int): Boolean {
        if (perMinute <= 0) return true
        val now = System.currentTimeMillis()
        synchronized(rateLock) {
            val window = rateWindows.getOrPut(channel.id) { ArrayDeque() }
            while (window.isNotEmpty() && now - window.first() > 60_000L) {
                window.removeFirst()
            }
            if (window.size >= perMinute) return false
            window.addLast(now)
            return true
        }
    }

    private fun sendOnce(channel: NotifyChannel, event: NotifyEvent) {
        if (channel.type == NotifyChannelType.LOCAL) {
            localNotifier.notify(event)
        } else {
            remoteSenders.send(channel, event)
        }
    }
}
