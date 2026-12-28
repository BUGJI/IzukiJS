package com.benton.izukijs.controller.hid

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.InputDevice
import androidx.core.content.ContextCompat
import com.benton.izukijs.core.log.LogBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class UsbHidStatus { UNSUPPORTED, DISCONNECTED, PERMISSION_REQUIRED, PERMISSION_PENDING, CONNECTING, READY, ERROR }

/**
 * USB 版 HID 板（固件 IzukiJS_USB，`303a:4004`「Izuki USB HID」）的控制链路。
 *
 * 板子是 CDC 串口 + HID 触摸屏 / 键盘的复合设备。App 只接管串口：拉高 DTR，
 * 用 [UsbHidFraming] 收发和蓝牙相同的协议 v3 帧；触摸 / 按键由 Android 的 HID 驱动直接收。
 * 关闭时先放下 DTR，板子据此取消当前动作并抬起触点。
 */
class UsbHidLink(
    private val context: Context,
    private val logBus: LogBus,
) : HidLink {
    private val usb: UsbManager? = context.getSystemService(UsbManager::class.java)
    private val inputManager: InputManager? = context.getSystemService(InputManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "izuki-usb-hid-io") }
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "izuki-usb-hid-tx") }
    private val pendingWrites = AtomicInteger()

    private val _status = MutableStateFlow(UsbHidStatus.DISCONNECTED)
    val status: StateFlow<UsbHidStatus> = _status.asStateFlow()

    /** 板子 EVT_STATUS 报告的 HID 就绪（USB 已被手机配置）。 */
    private val _hidReady = MutableStateFlow(false)
    val hidReady: StateFlow<Boolean> = _hidReady.asStateFlow()

    /** 固件版本，取自串口接口名 `Izuki Control fw=<版本>`；未连接为 null。 */
    private val _firmwareVersion = MutableStateFlow<String?>(null)
    val firmwareVersion: StateFlow<String?> = _firmwareVersion.asStateFlow()

    /** 握手应答里的数位板逻辑范围（宽, 高）。 */
    private val _boardResolution = MutableStateFlow<Pair<Int, Int>?>(null)
    val boardResolution: StateFlow<Pair<Int, Int>?> = _boardResolution.asStateFlow()

    /** 手机上是否已出现这块板子的触摸屏输入设备。 */
    private val _touchPresent = MutableStateFlow(false)
    val touchPresent: StateFlow<Boolean> = _touchPresent.asStateFlow()

    @Volatile private var session: Session? = null
    @Volatile private var generation = 0L
    private var permission: PendingIntent? = null
    private val permissionAction = "${context.packageName}.USB_HID_PERMISSION"

    /** 触摸设备出现 / 消失时回调（主线程），供 USB 入口刷新状态。 */
    @Volatile var onTouchChanged: (() -> Unit)? = null

    override val isReady: Boolean
        get() = _status.value == UsbHidStatus.READY && _hidReady.value && _touchPresent.value

    override fun supportsGesture(): Boolean =
        (session?.protocolVersion ?: 0) >= HidProtocol.MIN_GESTURE_VERSION

    override fun send(payload: ByteArray): Boolean = enqueue(listOf(payload))

    override fun sendGesture(frames: List<ByteArray>): Boolean {
        if (!isReady || !supportsGesture()) return false
        return enqueue(frames)
    }

    private fun enqueue(frames: List<ByteArray>): Boolean {
        val current = session ?: return false
        if (!current.open || frames.isEmpty() || frames.size > MAX_PENDING_WRITES) return false
        val encoded = frames.map { UsbHidFraming.encode(it) ?: return false }
        if (pendingWrites.addAndGet(encoded.size) > MAX_PENDING_WRITES) {
            pendingWrites.addAndGet(-encoded.size)
            logBus.warn("USB HID 发送队列空间不足，未入队 ${encoded.size} 帧")
            return false
        }
        writer.execute {
            try {
                for (framed in encoded) {
                    if (!current.open) break
                    if (!current.write(framed)) {
                        Log.w(TAG, "write failed (${framed.size} bytes)")
                        break
                    }
                }
            } finally {
                pendingWrites.addAndGet(-encoded.size)
            }
        }
        return true
    }

    init {
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val device = deviceFrom(intent) ?: return
                if (!isBoard(device)) return
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> if (session?.device == device || _status.value != UsbHidStatus.DISCONNECTED) {
                        if (session != null) logBus.warn("USB HID：板子已拔出")
                        close(UsbHidStatus.DISCONNECTED)
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        // 已授权（例如勾选过「默认使用」）就直接连；否则等用户在卡片上点连接。
                        if (usb?.hasPermission(device) == true) connect() else refreshIdle()
                    }
                }
            }
        }, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != permissionAction) return
                if (intent.getLongExtra(EXTRA_GENERATION, -1) != generation) return
                val device = deviceFrom(intent) ?: return
                cancelPermission()
                if (usb?.hasPermission(device) == true) {
                    logBus.info("USB HID：已获得 USB 权限，正在握手…")
                    open(device, generation)
                } else {
                    logBus.warn("USB HID：USB 权限被拒绝")
                    _status.value = UsbHidStatus.PERMISSION_REQUIRED
                }
            }
        }, IntentFilter(permissionAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        inputManager?.registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = refreshTouch()
            override fun onInputDeviceChanged(deviceId: Int) = refreshTouch()
            override fun onInputDeviceRemoved(deviceId: Int) = refreshTouch()
        }, main)
        // 横竖屏切换后坐标系变化，把新分辨率下发给板子，否则绝对坐标整体偏移。
        context.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                if (session != null) syncResolution()
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onLowMemory() = Unit
        })
        main.post {
            refreshTouch()
            val board = boards().singleOrNull()
            if (board != null && usb?.hasPermission(board) == true) connect() else refreshIdle()
        }
    }

    /** 找板子、必要时申请 USB 权限、打开串口并握手。 */
    fun connect() {
        main.post {
            if (_status.value in setOf(UsbHidStatus.PERMISSION_PENDING, UsbHidStatus.CONNECTING, UsbHidStatus.READY)) return@post
            val found = boards()
            val device = found.singleOrNull() ?: run {
                if (found.isEmpty()) {
                    logBus.warn("USB HID：没有找到板子，请检查数据线和 OTG 转接头")
                } else {
                    logBus.warn("USB HID：插了 ${found.size} 块板子，只能连接一块")
                }
                refreshIdle()
                return@post
            }
            val attempt = ++generation
            if (usb?.hasPermission(device) == true) {
                open(device, attempt)
                return@post
            }
            logBus.info("USB HID：找到板子，申请 USB 权限…")
            val intent = Intent(permissionAction).setPackage(context.packageName).putExtra(EXTRA_GENERATION, attempt)
            val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            runCatching {
                val request = PendingIntent.getBroadcast(context, attempt.toInt(), intent, flags)
                permission = request
                _status.value = UsbHidStatus.PERMISSION_PENDING
                usb?.requestPermission(device, request)
            }.onFailure {
                logBus.error("USB HID：申请 USB 权限失败：${it.javaClass.simpleName}")
                _status.value = UsbHidStatus.ERROR
            }
        }
    }

    fun disconnect() {
        main.post {
            if (session != null) logBus.info("USB HID 已断开")
            close(null)
        }
    }

    private fun open(device: UsbDevice, attempt: Long) {
        _status.value = UsbHidStatus.CONNECTING
        io.execute {
            val opened = runCatching { openSession(device, attempt) }.onFailure {
                Log.w(TAG, "openSession", it)
                logBus.error("USB HID：连接出错：${it.javaClass.simpleName}，请重新插拔")
            }.getOrNull()
            main.post {
                if (generation != attempt) {
                    if (session === opened) session = null
                    if (opened != null) io.execute { opened.close() }
                    return@post
                }
                if (opened == null) {
                    _status.value = UsbHidStatus.ERROR
                    return@post
                }
                session = opened
                _firmwareVersion.value = opened.firmwareVersion
                _status.value = UsbHidStatus.READY
                if (!_touchPresent.value) logBus.warn("USB HID：握手成功，但手机上还没出现板子的触摸设备")
            }
        }
    }

    private fun openSession(device: UsbDevice, attempt: Long): Session? {
        val port = findPort(device) ?: run {
            logBus.error("USB HID：板子的串口接口不完整，可能不是 Izuki USB HID 固件")
            return null
        }
        val connection = usb?.openDevice(device) ?: run {
            logBus.error("USB HID：无法打开 USB 设备，请重新插拔")
            return null
        }
        val opening = Session(device, connection, port, firmwareVersion(port.control))
        var success = false
        try {
            // 部分内核自动绑定 cdc_acm：强制接管串口两个接口；HID 接口留给系统输入驱动。
            if (!connection.claimInterface(port.control, true) || !connection.claimInterface(port.data, true)) {
                logBus.error("USB HID：无法接管串口（可能被其他应用占用），请重新插拔")
                return null
            }
            opening.claimed = true
            if (connection.controlTransfer(0x21, SET_CONTROL_LINE_STATE, DTR_RTS, port.control.id, null, 0, 300) < 0) {
                logBus.error("USB HID：设置串口失败，请重新插拔")
                return null
            }
            opening.startReader()
            for (round in 1..HANDSHAKE_ATTEMPTS) {
                if (generation != attempt) return null
                val ack = opening.handshake()
                if (ack != null && generation == attempt) {
                    logBus.info(boardSummary(opening.firmwareVersion, ack))
                    // 先挂上会话再下发分辨率：send() 只认当前会话。固件每次握手都当新会话，分辨率要重发。
                    session = opening
                    syncResolution()
                    success = true
                    return opening
                }
                if (round < HANDSHAKE_ATTEMPTS) logBus.warn("USB HID：握手无回复，重试（${round + 1}/$HANDSHAKE_ATTEMPTS）")
            }
            logBus.error("USB HID：板子不回应握手，可能固件不对或仍在下载模式，请重新插拔")
            return null
        } finally {
            if (!success) {
                if (session === opening) session = null
                opening.close()
            }
        }
    }

    /** 把当前屏幕像素尺寸下发给板子（CMD_SET_RESOLUTION），板子按它把坐标映射到数位板范围。 */
    private fun syncResolution() {
        val metrics = DisplayMetrics()
        val display = runCatching {
            context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        } else {
            metrics.setTo(context.resources.displayMetrics)
        }
        send(HidProtocol.setResolution(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1)))
    }

    /** 插着的 USB HID 板（新通用固件）数量，供 USB 入口决定连哪种板子。 */
    fun boardCount(): Int = boards().size

    private fun close(outcome: UsbHidStatus?) {
        generation++
        cancelPermission()
        val previous = session
        session = null
        _hidReady.value = false
        _firmwareVersion.value = null
        _boardResolution.value = null
        if (previous != null) io.execute { previous.close() }
        if (outcome != null) _status.value = outcome else refreshIdle()
    }

    private fun refreshIdle() {
        if (session != null || _status.value in setOf(UsbHidStatus.PERMISSION_PENDING, UsbHidStatus.CONNECTING)) return
        val found = boards()
        _status.value = when {
            usb == null || !context.packageManager.hasSystemFeature("android.hardware.usb.host") -> UsbHidStatus.UNSUPPORTED
            found.isEmpty() -> UsbHidStatus.DISCONNECTED
            found.size == 1 && usb.hasPermission(found.single()) -> UsbHidStatus.DISCONNECTED
            else -> UsbHidStatus.PERMISSION_REQUIRED
        }
    }

    private fun refreshTouch() {
        _touchPresent.value = runCatching {
            inputManager?.inputDeviceIds?.any { id ->
                val device = inputManager.getInputDevice(id)
                device != null && device.vendorId == VID && device.productId == PID &&
                    device.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)
            } == true
        }.getOrDefault(false)
        // 触摸设备出现 / 消失都要让 ControllerManager 重新评估就绪。
        onTouchChanged?.invoke()
    }

    private fun cancelPermission() {
        permission?.cancel()
        permission = null
    }

    private fun boards(): List<UsbDevice> =
        runCatching { usb?.deviceList?.values.orEmpty().filter(::isBoard) }.getOrDefault(emptyList())

    private inner class Session(
        val device: UsbDevice,
        val connection: UsbDeviceConnection,
        val port: Port,
        val firmwareVersion: String?,
    ) {
        @Volatile var open = true
        @Volatile var protocolVersion = 0
        var claimed = false
        private var reader: Thread? = null
        @Volatile private var ackLatch: CountDownLatch? = null
        @Volatile private var ack: HidProtocol.HandshakeAck? = null

        fun write(framed: ByteArray): Boolean = synchronized(this) {
            open && connection.bulkTransfer(port.output, framed, framed.size, WRITE_TIMEOUT_MS) == framed.size
        }

        fun handshake(): HidProtocol.HandshakeAck? {
            val latch = CountDownLatch(1)
            ack = null
            ackLatch = latch
            val frame = UsbHidFraming.encode(HidProtocol.handshake()) ?: return null
            if (!write(frame)) return null
            latch.await(HANDSHAKE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return ack
        }

        fun startReader() {
            reader = Thread({ readLoop() }, "izuki-usb-hid-rx").apply {
                isDaemon = true
                start()
            }
        }

        private fun readLoop() {
            val decoder = UsbHidFraming.Decoder()
            val buffer = ByteArray(64)
            while (open) {
                val started = SystemClock.elapsedRealtime()
                val count = connection.bulkTransfer(port.input, buffer, buffer.size, READ_TIMEOUT_MS)
                if (count <= 0) {
                    // 拔出后读会立即返回 -1：别空转占满 CPU，拔出广播会关闭会话。
                    if (SystemClock.elapsedRealtime() - started < 10) SystemClock.sleep(10)
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                for (i in 0 until count) {
                    when (val result = decoder.feed(buffer[i].toInt(), now)) {
                        is UsbHidFraming.Result.Frame -> onEvent(result.payload)
                        null -> Unit
                        else -> Log.w(TAG, "event frame dropped: $result")
                    }
                }
            }
        }

        private fun onEvent(data: ByteArray) {
            when (HidProtocol.kind(data)) {
                HidProtocol.EVT_HANDSHAKE_ACK -> HidProtocol.parseHandshakeAck(data)?.let {
                    protocolVersion = it.version
                    _boardResolution.value = it.width to it.height
                    ack = it
                    ackLatch?.countDown()
                }
                HidProtocol.EVT_STATUS -> HidProtocol.parseStatus(data)?.let {
                    if (open) _hidReady.value = it.hidReady
                }
                HidProtocol.EVT_ERROR -> HidProtocol.parseError(data)?.let {
                    logBus.warn("USB HID 板报错：${HidProtocol.errorText(it)}")
                }
                else -> Unit
            }
        }

        fun close() {
            open = false
            synchronized(this) {
                // 先放下 DTR：板子据此取消当前动作并抬起触点 / 松开按键。
                if (claimed) runCatching { connection.controlTransfer(0x21, SET_CONTROL_LINE_STATE, 0, port.control.id, null, 0, 200) }
                if (claimed) {
                    runCatching { connection.releaseInterface(port.data) }
                    runCatching { connection.releaseInterface(port.control) }
                }
                runCatching { connection.close() }
            }
            reader?.join(READ_TIMEOUT_MS.toLong() + 200)
        }
    }

    private data class Port(
        val control: UsbInterface,
        val data: UsbInterface,
        val input: UsbEndpoint,
        val output: UsbEndpoint,
    )

    companion object {
        private const val TAG = "IzukiUsbHid"
        private const val EXTRA_GENERATION = "com.benton.izukijs.usb.HID_GENERATION"

        internal const val VID = 0x303a
        internal const val PID = 0x4004

        /** 与固件 `izuki_usb.c` 的 IZUKI_USB_PRODUCT 逐字一致，App 按它认板子。 */
        internal const val PRODUCT_NAME = "Izuki USB HID"

        private const val SET_CONTROL_LINE_STATE = 0x22
        private const val DTR_RTS = 0x03
        private const val HANDSHAKE_ATTEMPTS = 3
        private const val HANDSHAKE_TIMEOUT_MS = 800L
        private const val READ_TIMEOUT_MS = 100
        private const val WRITE_TIMEOUT_MS = 300
        private const val MAX_PENDING_WRITES = 256

        internal fun isBoard(device: UsbDevice): Boolean {
            val name = runCatching { device.productName }.getOrNull()
            val match = matchesBoard(device.vendorId, device.productId, name)
            if (!match && device.vendorId == VID && device.productId == PID) {
                Log.w(TAG, "303a:4004 rejected: productName=$name")
            }
            return match
        }

        /**
         * 认板子：VID/PID 必须对上；产品名在拿到 USB 权限前可能读不到（部分系统返回 null），
         * 读不到时先放行，读到了就必须逐字一致（打开时再按接口结构核对一遍）。
         */
        internal fun matchesBoard(vendorId: Int, productId: Int, productName: String?): Boolean =
            vendorId == VID && productId == PID && (productName == null || productName == PRODUCT_NAME)

        /** `Izuki Control fw=0.1.0` → `0.1.0`；没有或格式不对返回 null。 */
        internal fun parseFirmwareVersion(interfaceName: String?): String? =
            interfaceName?.let { Regex("""\bfw=([0-9A-Za-z.+-]{1,20})$""").find(it.trim()) }?.groupValues?.get(1)

        private fun firmwareVersion(control: UsbInterface): String? = parseFirmwareVersion(control.name)

        /** 握手成功日志，例如 `USB HID 板 v0.1.0，协议 v3，数位板 32767x32767`。 */
        internal fun boardSummary(firmwareVersion: String?, ack: HidProtocol.HandshakeAck): String {
            val board = if (firmwareVersion != null) "USB HID 板 v$firmwareVersion" else "USB HID 板（版本未知）"
            return "$board，协议 v${ack.version}，数位板 ${ack.width}x${ack.height}"
        }

        private fun deviceFrom(intent: Intent): UsbDevice? =
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

        private fun findPort(device: UsbDevice): Port? {
            if (!isBoard(device)) return null
            val interfaces = (0 until device.interfaceCount).map(device::getInterface)
            if (interfaces.none { it.interfaceClass == UsbConstants.USB_CLASS_HID }) return null
            val control = interfaces.singleOrNull {
                it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == 2
            } ?: return null
            val data = interfaces.singleOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA } ?: return null
            val endpoints = (0 until data.endpointCount).map(data::getEndpoint)
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val input = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
            val output = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
            return Port(control, data, input, output)
        }
    }
}
