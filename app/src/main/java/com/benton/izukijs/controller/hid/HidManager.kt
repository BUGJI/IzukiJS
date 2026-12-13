package com.benton.izukijs.controller.hid

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.model.ControlMode
import com.benton.izukijs.core.log.LogBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * HID 生命周期管理（蓝牙板 + USB 板）。任一链路就绪时注册 HidController，并给各自的板子同步数位板分辨率。
 */
class HidManager(
    private val context: Context,
    private val controllers: ControllerManager,
    private val logBus: LogBus,
    private val scope: CoroutineScope,
) {

    val client = HidGattClient(context, logBus)

    /** USB 版 HID 板（IzukiJS_USB 固件）。插着且就绪时优先于蓝牙。 */
    val usb = UsbHidLink(context, logBus)

    private val controller = HidController(client, logBus, usb)

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 最近一次下发到固件的分辨率，避免每次旋转回调重复写入。 */
    @Volatile
    private var lastResolution: Pair<Int, Int>? = null

    /** USB 板每次握手后固件都按新会话处理，分辨率要重新下发，所以单独记。 */
    @Volatile
    private var lastUsbResolution: Pair<Int, Int>? = null

    fun init() {
        val lastAddress = prefs.getString(KEY_LAST_ADDRESS, null)
        if (lastAddress != null) client.setLastAddress(lastAddress)

        scope.launch {
            client.state.collectLatest { state ->
                if (state == HidConnectionState.READY) {
                    // 分辨率要等链路加密后再发：Control 特征要求 WRITE_ENC，
                    // 刚发现服务时的写入会被拒绝，导致固件屏幕尺寸仍为 0（坐标全挤到左上角）。
                    if (client.hidReady.value) syncResolution()
                } else {
                    // 重新连接后固件会丢失分辨率设置，下次就绪必须重新下发。
                    lastResolution = null
                }
                updateRegistration()
            }
        }

        // USB 板：握手成功（IO 线程）后立即下发分辨率；状态 / 就绪 / 触摸设备变化时重新评估注册。
        usb.onHandshake = {
            lastUsbResolution = null
            syncUsbResolution()
        }
        usb.onTouchChanged = { updateRegistration() }
        scope.launch { usb.status.collect { updateRegistration() } }
        scope.launch { usb.hidReady.collect { updateRegistration() } }

        // hidReady 依赖加密 + 系统 HID 主机订阅报表，比 state==READY 晚置位。
        // 它变化时必须主动 refresh，否则设置页 / 运行页一直显示「未就绪」。
        scope.launch {
            client.hidReady.collect { ready ->
                controllers.refresh()
                if (ready) {
                    syncResolution()
                    // 握手帧也可能在加密前被拒，就绪后补发一次，拿回固件版本。
                    client.send(HidProtocol.handshake())
                }
            }
        }

        // 看门狗：狗刚通电 / 回调丢失时，主动重连，保证「其他流程」能用上 HID。
        scope.launch {
            while (true) {
                delay(WATCHDOG_INTERVAL_MS)
                client.ensureConnected()
            }
        }

        if (lastAddress != null && client.hasPermissions()) {
            scope.launch(Dispatchers.IO) { runCatching { client.reconnectIfNeeded() } }
        }

        // 横竖屏切换后坐标系跟着变化，必须把新分辨率重新下发给固件，
        // 否则固件仍按旧宽高映射绝对坐标，点击会整体偏移。
        context.registerComponentCallbacks(
            object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    syncResolution()
                    syncUsbResolution()
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun onLowMemory() = Unit
            },
        )
    }

    fun connect(address: String) {
        prefs.edit().putString(KEY_LAST_ADDRESS, address).apply()
        client.setLastAddress(address)
        client.connect(address)
    }

    fun disconnect() {
        lastResolution = null
        client.disconnect()
    }

    /** 撤回 HID：断开并清除记忆的设备。 */
    fun revoke() {
        lastResolution = null
        prefs.edit().remove(KEY_LAST_ADDRESS).apply()
        client.disconnect()
    }

    fun startScan() = client.startScan()

    fun stopScan() = client.stopScan()

    /** 蓝牙或 USB 任一链路处于连接状态就注册后端；是否可用由 [HidController.isReady] 实时判断。 */
    private fun updateRegistration() {
        val usbConnected = usb.status.value == UsbHidStatus.READY
        if (client.state.value == HidConnectionState.READY || usbConnected) {
            controllers.register(controller)
        } else {
            controllers.unregister(ControlMode.HID)
        }
        controllers.refresh()
    }

    fun connectUsb() = usb.connect()

    fun disconnectUsb() {
        lastUsbResolution = null
        usb.disconnect()
    }

    /** 只在 USB 会话存在时发得出去（握手回调时状态还没切到 READY，但会话已挂上）。 */
    fun syncUsbResolution() {
        val resolution = screenResolution()
        if (resolution == lastUsbResolution) return
        if (usb.send(HidProtocol.setResolution(resolution.first, resolution.second))) lastUsbResolution = resolution
    }

    fun syncResolution() {
        val resolution = screenResolution()
        if (resolution == lastResolution) return
        lastResolution = resolution
        client.send(HidProtocol.setResolution(resolution.first, resolution.second))
    }

    private fun screenResolution(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        val display = runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        } else {
            metrics.setTo(context.resources.displayMetrics)
        }
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        return width to height
    }

    private companion object {
        const val PREFS = "izukijs_hid"
        const val KEY_LAST_ADDRESS = "last_address"
        const val WATCHDOG_INTERVAL_MS = 3000L
    }
}
