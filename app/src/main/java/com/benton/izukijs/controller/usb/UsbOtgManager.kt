package com.benton.izukijs.controller.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.view.Surface
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class UsbOtgStatus {
    UNSUPPORTED, DISCONNECTED, MULTIPLE, PERMISSION_REQUIRED, PERMISSION_PENDING, CONNECTING, READY, ERROR,
}

class UsbOtgManager(private val context: Context) {
    private val usb = context.getSystemService(UsbManager::class.java)
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val inputManager = context.getSystemService(InputManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val transfer = ReentrantLock()
    private val _status = MutableStateFlow(UsbOtgStatus.DISCONNECTED)
    val status = _status.asStateFlow()

    @Volatile private var generation = 0L
    @Volatile private var session: Session? = null
    private var selected: UsbDevice? = null
    private var permission: PendingIntent? = null
    private val permissionAction = "${context.packageName}.USB_OTG_PERMISSION"
    private val permissionTimeout = Runnable {
        if (_status.value == UsbOtgStatus.PERMISSION_PENDING) reset(UsbOtgStatus.PERMISSION_REQUIRED)
    }

    init {
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val device = deviceFrom(intent) ?: return
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> if (selected == device) reset() else refreshIdle()
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        if (selected != null && ports().size != 1) reset() else refreshIdle()
                    }
                }
            }
        }, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != permissionAction || _status.value != UsbOtgStatus.PERMISSION_PENDING) return
                if (intent.getLongExtra(EXTRA_GENERATION, -1) != generation) return
                val device = selected ?: return
                if (deviceFrom(intent) != device) return
                cancelPermission()
                if (usb?.hasPermission(device) == true && ports().singleOrNull()?.device == device) {
                    open(device, generation)
                } else {
                    reset()
                }
            }
        }, IntentFilter(permissionAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        inputManager?.registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = refreshIdle()
            override fun onInputDeviceChanged(deviceId: Int) = refreshInput()
            override fun onInputDeviceRemoved(deviceId: Int) = refreshInput()
        }, main)
        main.post { refreshIdle() }
    }

    fun connect() {
        main.post {
            if (_status.value in setOf(UsbOtgStatus.PERMISSION_PENDING, UsbOtgStatus.CONNECTING, UsbOtgStatus.READY)) return@post
            val port = ports().singleOrNull() ?: run {
                refreshIdle()
                return@post
            }
            selected = port.device
            val attempt = ++generation
            if (usb?.hasPermission(port.device) == true) {
                open(port.device, attempt)
            } else {
                val intent = Intent(permissionAction).setPackage(context.packageName).putExtra(EXTRA_GENERATION, attempt)
                val flags = PendingIntent.FLAG_ONE_SHOT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                _status.value = UsbOtgStatus.PERMISSION_PENDING
                runCatching {
                    val request = PendingIntent.getBroadcast(context, attempt.toInt(), intent, flags)
                    permission = request
                    usb?.requestPermission(port.device, request)
                    main.postDelayed(permissionTimeout, 45_000L)
                }.onFailure { reset(UsbOtgStatus.ERROR) }
            }
        }
    }

    fun disconnect() {
        main.post { reset() }
    }

    fun canTap(): Boolean = session?.valid == true && portraitDisplay() != null && hasTouchInput()

    fun tap(x: Double, y: Double, stillSelected: () -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper() || !transfer.tryLock()) return false
        try {
            val current = session ?: return false
            val display = portraitDisplay() ?: return false
            val metrics = displayMetrics(display)
            val axisX = UsbOtgProtocol.axis(x, metrics.widthPixels) ?: return false
            val axisY = UsbOtgProtocol.axis(y, metrics.heightPixels) ?: return false
            val latestDisplay = portraitDisplay() ?: return false
            val latestMetrics = displayMetrics(latestDisplay)
            if (metrics.widthPixels != latestMetrics.widthPixels || metrics.heightPixels != latestMetrics.heightPixels ||
                !hasTouchInput() || Thread.currentThread().isInterrupted || !stillSelected() ||
                session !== current || generation != current.generation || !current.valid
            ) return false
            val nonce = nonce()
            val reply = runCatching {
                current.exchange(UsbOtgProtocol.tap(nonce, axisX, axisY), nonce) { session === current && stillSelected() }
            }.getOrNull()
            if (reply == null || reply == UsbOtgProtocol.Reply.READY) {
                current.valid = false
                main.post { if (session === current) reset(UsbOtgStatus.ERROR) }
            }
            return session === current && reply == UsbOtgProtocol.Reply.SENT
        } finally {
            transfer.unlock()
        }
    }

    private fun open(device: UsbDevice, attempt: Long) {
        _status.value = UsbOtgStatus.CONNECTING
        io.execute {
            val candidate = transfer.withLock {
                runCatching { openSession(device, attempt) }.onFailure {
                    Log.w("IzukiUsbOtg", "openSession exception: ${it.javaClass.simpleName}")
                }.getOrNull()
            }
            main.post {
                if (generation != attempt || selected != device) {
                    retire(candidate)
                } else if (candidate == null) {
                    reset(UsbOtgStatus.ERROR)
                } else {
                    session = candidate
                    _status.value = UsbOtgStatus.READY
                }
            }
        }
    }

    private fun openSession(device: UsbDevice, attempt: Long): Session? {
        if (generation != attempt) return null
        val port = findPort(device) ?: return null
        val connection = usb?.openDevice(device) ?: return null
        val opening = Session(connection, port, attempt)
        var success = false
        try {
            // 部分 Android 内核自动绑定 CDC ACM；仅接管 CDC，不能解绑 HID 触屏接口。
            val controlClaimed = connection.claimInterface(port.control, true)
            Log.i("IzukiUsbOtg", "claim control (force=true): $controlClaimed")
            if (!controlClaimed) return null
            opening.controlClaimed = true
            val dataClaimed = connection.claimInterface(port.data, true)
            Log.i("IzukiUsbOtg", "claim data (force=true): $dataClaimed")
            if (!dataClaimed) return null
            opening.dataClaimed = true
            val controlResult = connection.controlTransfer(0x21, 0x22, 3, port.control.id, null, 0, 300)
            Log.i("IzukiUsbOtg", "set control lines: $controlResult")
            if (controlResult != 0) return null
            val nonce = nonce()
            val helloReply = opening.exchange(UsbOtgProtocol.hello(nonce), nonce) { generation == attempt }
            Log.i("IzukiUsbOtg", "hello reply: $helloReply")
            if (helloReply != UsbOtgProtocol.Reply.READY) {
                return null
            }
            val inputDeadline = SystemClock.elapsedRealtime() + 500
            while (generation == attempt && !hasTouchInput() && SystemClock.elapsedRealtime() < inputDeadline) {
                Thread.sleep(25)
            }
            success = generation == attempt && hasTouchInput()
            Log.i("IzukiUsbOtg", "touch input ready: $success")
            return opening.takeIf { success }
        } finally {
            if (!success) opening.close()
        }
    }

    private fun refreshIdle() {
        if (selected != null) return
        val available = ports()
        _status.value = when {
            usb == null || !context.packageManager.hasSystemFeature("android.hardware.usb.host") -> UsbOtgStatus.UNSUPPORTED
            available.size > 1 -> UsbOtgStatus.MULTIPLE
            available.isEmpty() -> UsbOtgStatus.DISCONNECTED
            usb.hasPermission(available.single().device) -> UsbOtgStatus.DISCONNECTED
            else -> UsbOtgStatus.PERMISSION_REQUIRED
        }
    }

    private fun refreshInput() {
        if (session != null && !hasTouchInput()) reset() else refreshIdle()
    }

    private fun cancelPermission() {
        main.removeCallbacks(permissionTimeout)
        permission?.cancel()
        permission = null
    }

    private fun reset(outcome: UsbOtgStatus? = null) {
        generation++
        cancelPermission()
        val previous = session
        session = null
        selected = null
        retire(previous)
        if (outcome != null) _status.value = outcome else refreshIdle()
    }

    private fun retire(previous: Session?) {
        if (previous != null) io.execute { transfer.withLock { previous.close() } }
    }

    private fun ports(): List<Port> = runCatching { usb?.deviceList?.values.orEmpty().mapNotNull(::findPort) }
        .getOrDefault(emptyList())

    private fun portraitDisplay(): Display? = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        ?.takeIf {
            if (it.rotation != Surface.ROTATION_0 || it.state != Display.STATE_ON) return@takeIf false
            val metrics = displayMetrics(it)
            metrics.widthPixels < metrics.heightPixels
        }

    @Suppress("DEPRECATION")
    private fun displayMetrics(display: Display): DisplayMetrics = DisplayMetrics().also(display::getRealMetrics)

    private fun hasTouchInput(): Boolean = runCatching {
        inputManager?.inputDeviceIds?.any { id ->
            val device = inputManager.getInputDevice(id)
            device != null && device.vendorId == USB_OTG_VID && device.productId == USB_OTG_PID &&
                device.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)
        } == true
    }.getOrDefault(false)

    private class Session(val connection: UsbDeviceConnection, val port: Port, val generation: Long) {
        @Volatile var valid = true
        var dataClaimed = false
        var controlClaimed = false

        fun exchange(bytes: ByteArray, nonce: String, valid: () -> Boolean): UsbOtgProtocol.Reply? {
            if (!valid() || connection.bulkTransfer(port.output, bytes, bytes.size, 300) != bytes.size) return null
            val reader = UsbOtgProtocol.Reader(nonce)
            val buffer = ByteArray(64)
            val until = SystemClock.elapsedRealtime() + 700
            while (valid() && !Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() < until) {
                val count = connection.bulkTransfer(port.input, buffer, buffer.size, 80)
                for (index in 0 until count) reader.offer(buffer[index].toInt() and 0xff)?.let { return it }
            }
            return null
        }

        fun close() {
            if (controlClaimed) runCatching {
                connection.controlTransfer(0x21, 0x22, 0, port.control.id, null, 0, 200)
            }
            if (dataClaimed) runCatching { connection.releaseInterface(port.data) }
            if (controlClaimed) runCatching { connection.releaseInterface(port.control) }
            runCatching { connection.close() }
        }
    }

    private data class Port(
        val device: UsbDevice,
        val control: UsbInterface,
        val data: UsbInterface,
        val input: UsbEndpoint,
        val output: UsbEndpoint,
    )

    companion object {
        private const val EXTRA_GENERATION = "com.benton.izukijs.usb.OTG_GENERATION"
        internal const val USB_OTG_VID = 0x303a
        internal const val USB_OTG_PID = 0x4003

        private fun nonce(): String = UUID.randomUUID().toString().replace("-", "").take(16)

        private fun deviceFrom(intent: Intent): UsbDevice? =
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

        private fun findPort(device: UsbDevice): Port? {
            if (device.vendorId != USB_OTG_VID || device.productId != USB_OTG_PID ||
                device.productName != "Izuki USB OTG HID"
            ) return null
            val interfaces = (0 until device.interfaceCount).map(device::getInterface)
            if (interfaces.count { it.interfaceClass == UsbConstants.USB_CLASS_HID } != 1) return null
            val control = interfaces.singleOrNull {
                it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == 2
            } ?: return null
            val data = interfaces.singleOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA } ?: return null
            val endpoints = (0 until data.endpointCount).map(data::getEndpoint)
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val input = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
            val output = endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
            return Port(device, control, data, input, output)
        }
    }
}
