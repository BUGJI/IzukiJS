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
import com.benton.izukijs.core.log.LogBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class UsbOtgStatus {
    UNSUPPORTED, DISCONNECTED, MULTIPLE, PERMISSION_REQUIRED, PERMISSION_PENDING, CONNECTING, READY, ERROR,
}

/** 滑动 / 长按经 USB 下发的结果；除 [SENT] 外都不回退其他后端。 */
enum class UsbOtgMotionResult {
    /** 每条 DOWN / MOVE / UP 都收到板端 SENT（仍不等于 Android 已处理）。 */
    SENT,

    /** 未连接、无触屏输入、非默认竖屏主屏或开关已关闭。 */
    NOT_READY,

    /** 已连接但板端固件只声明 v1 TAP，无法表达按下 / 移动 / 抬起。 */
    UNSUPPORTED_FIRMWARE,

    /** 坐标越界、时长非法或超过上限。 */
    INVALID,

    /** 另一条 USB 指令正在执行。 */
    BUSY,

    /** 板端失败、无回执或执行中被取消；已尽力补发 UP。 */
    FAILED,
}

class UsbOtgManager(private val context: Context, private val logBus: LogBus? = null) : UsbOtgTouch {
    private val usb = context.getSystemService(UsbManager::class.java)
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val inputManager = context.getSystemService(InputManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val transfer = ReentrantLock()
    private val _status = MutableStateFlow(UsbOtgStatus.DISCONNECTED)
    val status = _status.asStateFlow()

    /** 已连接板子上报的固件版本（如 `1.0.0`）；未连接或旧固件未上报时为 null。 */
    private val _firmwareVersion = MutableStateFlow<String?>(null)
    val firmwareVersion = _firmwareVersion.asStateFlow()

    @Volatile private var generation = 0L
    @Volatile private var session: Session? = null
    private var selected: UsbDevice? = null
    private var permission: PendingIntent? = null
    private val permissionAction = "${context.packageName}.USB_OTG_PERMISSION"
    private val permissionTimeout = Runnable {
        if (_status.value == UsbOtgStatus.PERMISSION_PENDING) {
            log { warn("USB HID：等待 USB 授权超时，请重新点击连接") }
            reset(UsbOtgStatus.PERMISSION_REQUIRED)
        }
    }

    init {
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val device = deviceFrom(intent) ?: return
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> if (selected == device) {
                        log { warn("USB HID：板子已拔出") }
                        reset()
                    } else {
                        refreshIdle()
                    }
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
                    log { info("USB HID：已获得 USB 权限，正在握手…") }
                    open(device, generation)
                } else {
                    log { warn("USB HID：USB 权限被拒绝") }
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
            val available = ports()
            val port = available.singleOrNull() ?: run {
                log {
                    if (available.isEmpty()) {
                        warn("USB HID：没有找到板子，请检查数据线和 OTG 转接头")
                    } else {
                        warn("USB HID：插了 ${available.size} 块板子，只能连接一块")
                    }
                }
                refreshIdle()
                return@post
            }
            selected = port.device
            val attempt = ++generation
            if (usb?.hasPermission(port.device) == true) {
                log { info("USB HID：找到板子，正在握手…") }
                open(port.device, attempt)
            } else {
                log { info("USB HID：找到板子，申请 USB 权限…") }
                val intent = Intent(permissionAction).setPackage(context.packageName).putExtra(EXTRA_GENERATION, attempt)
                val flags = PendingIntent.FLAG_ONE_SHOT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                _status.value = UsbOtgStatus.PERMISSION_PENDING
                runCatching {
                    val request = PendingIntent.getBroadcast(context, attempt.toInt(), intent, flags)
                    permission = request
                    usb?.requestPermission(port.device, request)
                    main.postDelayed(permissionTimeout, 45_000L)
                }.onFailure {
                    log { error("USB HID：申请 USB 权限失败：${it.javaClass.simpleName}") }
                    reset(UsbOtgStatus.ERROR)
                }
            }
        }
    }

    fun disconnect() {
        main.post {
            if (session != null) log { info("USB HID 已断开") }
            reset()
        }
    }

    override fun canTap(): Boolean = session?.valid == true && portraitDisplay() != null && hasTouchInput()

    /** 当前会话的板端是否声明了 DOWN / MOVE / UP（协议 v2）；未连接为 null。 */
    fun supportsContact(): Boolean? = session?.takeIf { it.valid }?.caps?.supportsContact

    override fun swipe(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        durationMs: Long,
        stillSelected: () -> Boolean,
    ): UsbOtgMotionResult = runMotion(stillSelected) { toAxis ->
        UsbTouchPlanner.swipe(x1, y1, x2, y2, durationMs, toAxis)
    }

    /**
     * 长按：板端声明了计时上限（固件 1.2.0 起）且时长在上限内时，发一条带时长的 TAP，由板子计时；
     * 否则（老固件、超出上限）按 DOWN / 保活 MOVE / UP 发送。
     */
    override fun press(x: Double, y: Double, durationMs: Long, stillSelected: () -> Boolean): UsbOtgMotionResult {
        val holdMax = session?.takeIf { it.valid }?.holdMaxMs
        if (UsbOtgProtocol.useBoardHold(durationMs, holdMax)) return heldTap(x, y, durationMs, stillSelected)
        return runMotion(stillSelected) { toAxis -> UsbTouchPlanner.press(x, y, durationMs, toAxis) }
    }

    /** 板端计时的长按：一条 `IZUKI-TAP … <时长>`，等它的 SENT / FAILED（最多 时长 + 700 ms）。 */
    private fun heldTap(x: Double, y: Double, durationMs: Long, stillSelected: () -> Boolean): UsbOtgMotionResult {
        if (Looper.myLooper() == Looper.getMainLooper()) return UsbOtgMotionResult.NOT_READY
        if (!transfer.tryLock()) return UsbOtgMotionResult.BUSY
        try {
            val current = session ?: return UsbOtgMotionResult.NOT_READY
            // 会话可能在加锁前换成了别的板子：以加锁后的会话为准。
            if (!current.valid || !hasTouchInput() || !UsbOtgProtocol.useBoardHold(durationMs, current.holdMaxMs)) {
                return UsbOtgMotionResult.NOT_READY
            }
            val display = portraitDisplay() ?: return UsbOtgMotionResult.NOT_READY
            val metrics = displayMetrics(display)
            val axisX = UsbOtgProtocol.axis(x, metrics.widthPixels) ?: return UsbOtgMotionResult.INVALID
            val axisY = UsbOtgProtocol.axis(y, metrics.heightPixels) ?: return UsbOtgMotionResult.INVALID
            val selected = { session === current && generation == current.generation && current.valid && stillSelected() }
            if (Thread.currentThread().isInterrupted || !selected()) return UsbOtgMotionResult.NOT_READY
            val nonce = nonce()
            val reply = runCatching {
                current.exchange(
                    UsbOtgProtocol.tap(nonce, axisX, axisY, durationMs.toInt()),
                    UsbOtgProtocol.Reader(nonce),
                    timeoutMs = durationMs + UsbOtgProtocol.REPLY_TIMEOUT_MS,
                    valid = selected,
                )
            }.getOrNull()
            return when (reply) {
                UsbOtgProtocol.Reply.SENT -> if (session === current) UsbOtgMotionResult.SENT else UsbOtgMotionResult.FAILED
                UsbOtgProtocol.Reply.FAILED -> {
                    logBoardState(current, "长按失败")
                    UsbOtgMotionResult.FAILED
                }
                else -> {
                    if (cancelled(stillSelected)) {
                        // 板子会按完剩下的时长（最多 3 秒）再自己抬起；迟到的回执按 nonce 被后续命令忽略。
                        log { info("USB HID 长按：脚本已停止，板子按完剩余时长后自动抬起") }
                    } else {
                        invalidate(current, "USB HID：长按指令无回复，已断开，请重新连接")
                    }
                    UsbOtgMotionResult.FAILED
                }
            }
        } finally {
            transfer.unlock()
        }
    }

    /** 等不到回执时，区分「脚本停止 / 开关关闭」和真的断线：前者不作废连接。 */
    private fun cancelled(stillSelected: () -> Boolean): Boolean =
        Thread.currentThread().isInterrupted || !stillSelected()

    private fun invalidate(current: Session, message: String) {
        current.valid = false
        main.post {
            if (session === current) {
                log { error(message) }
                reset(UsbOtgStatus.ERROR)
            }
        }
    }

    /**
     * 读一次板端 STATUS 写进运行日志（固件 1.1.0 起）。调用方持有 [transfer] 锁；
     * 读不到就跳过，不影响触摸结果。
     */
    private fun logBoardState(current: Session, reason: String) {
        if (!current.valid || !UsbOtgProtocol.supportsStatus(current.firmwareVersion)) return
        val nonce = nonce()
        val reader = UsbOtgProtocol.Reader(nonce)
        val reply = runCatching { current.exchange(UsbOtgProtocol.status(nonce), reader) { current.valid } }.getOrNull()
        val state = reader.state.takeIf { reply == UsbOtgProtocol.Reply.STATE } ?: return
        log { info("USB HID 板端状态（$reason）：${state.describe()}") }
    }

    /**
     * 单触点手势：持有 [transfer] 锁按计划逐条发送，每条等回执后才发下一条。
     * 失败、无回执或取消时补发 UP；板端另有 3000 ms 看门狗与 DTR 断开释放兜底。
     */
    private fun runMotion(
        stillSelected: () -> Boolean,
        plan: ((Double, Double) -> AxisPoint?) -> List<ScheduledCommand>?,
    ): UsbOtgMotionResult {
        if (Looper.myLooper() == Looper.getMainLooper()) return UsbOtgMotionResult.NOT_READY
        if (!transfer.tryLock()) return UsbOtgMotionResult.BUSY
        try {
            val current = session ?: return UsbOtgMotionResult.NOT_READY
            if (!current.valid || !hasTouchInput()) return UsbOtgMotionResult.NOT_READY
            if (!current.caps.supportsContact) return UsbOtgMotionResult.UNSUPPORTED_FIRMWARE
            val display = portraitDisplay() ?: return UsbOtgMotionResult.NOT_READY
            val metrics = displayMetrics(display)
            val width = metrics.widthPixels
            val height = metrics.heightPixels
            val commands = plan { x, y ->
                val axisX = UsbOtgProtocol.axis(x, width)
                val axisY = UsbOtgProtocol.axis(y, height)
                if (axisX == null || axisY == null) null else AxisPoint(axisX, axisY)
            } ?: return UsbOtgMotionResult.INVALID
            val selected = { session === current && generation == current.generation && current.valid && stillSelected() }
            val samePortrait = {
                portraitDisplay()?.let { displayMetrics(it) }?.let { it.widthPixels == width && it.heightPixels == height } == true
            }
            if (Thread.currentThread().isInterrupted || !selected()) return UsbOtgMotionResult.NOT_READY
            val outcome = runCatching {
                UsbTouchRunner(SessionLink(current, selected), SystemTouchClock).run(commands) {
                    Thread.currentThread().isInterrupted || !selected() || !samePortrait()
                }
            }.getOrDefault(UsbTouchOutcome.NO_REPLY)
            if (outcome == UsbTouchOutcome.NO_REPLY) {
                invalidate(current, "USB HID：滑动 / 长按指令无回复，已断开，请重新连接")
            }
            if (outcome == UsbTouchOutcome.FAILED) logBoardState(current, "滑动 / 长按失败")
            return when (outcome) {
                UsbTouchOutcome.SENT -> if (session === current) UsbOtgMotionResult.SENT else UsbOtgMotionResult.FAILED
                UsbTouchOutcome.REJECTED -> UsbOtgMotionResult.INVALID
                else -> UsbOtgMotionResult.FAILED
            }
        } finally {
            transfer.unlock()
        }
    }

    /** 调用方已持有 [transfer] 锁，[Session.close] 不会与之并发。 */
    private class SessionLink(private val session: Session, private val selected: () -> Boolean) : UsbTouchLink {
        override fun send(command: UsbTouchCommand): Boolean? {
            val nonce = nonce()
            val (bytes, verb) = when (command) {
                is UsbTouchCommand.Down -> UsbOtgProtocol.down(nonce, command.point.x, command.point.y) to UsbOtgProtocol.Verb.DOWN
                is UsbTouchCommand.Move -> UsbOtgProtocol.move(nonce, command.point.x, command.point.y) to UsbOtgProtocol.Verb.MOVE
                UsbTouchCommand.Up -> UsbOtgProtocol.up(nonce) to UsbOtgProtocol.Verb.UP
            }
            return reply(session.exchange(bytes, UsbOtgProtocol.Reader(nonce, verb), valid = selected))
        }

        override fun release(): Boolean? {
            // 脚本停止会中断线程；先清掉中断标记保证 UP 真正发出，再恢复。
            val interrupted = Thread.interrupted()
            try {
                val nonce = nonce()
                return reply(runCatching {
                    session.exchange(UsbOtgProtocol.up(nonce), UsbOtgProtocol.Reader(nonce, UsbOtgProtocol.Verb.UP)) { true }
                }.getOrNull())
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }

        private fun reply(value: UsbOtgProtocol.Reply?): Boolean? = when (value) {
            UsbOtgProtocol.Reply.SENT -> true
            UsbOtgProtocol.Reply.FAILED -> false
            else -> null
        }
    }

    private object SystemTouchClock : UsbTouchClock {
        override fun nowMs(): Long = SystemClock.elapsedRealtime()

        override fun sleepMs(ms: Long) {
            try {
                Thread.sleep(ms)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun tap(x: Double, y: Double, stillSelected: () -> Boolean): Boolean {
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
                current.exchange(UsbOtgProtocol.tap(nonce, axisX, axisY), UsbOtgProtocol.Reader(nonce)) {
                    session === current && stillSelected()
                }
            }.getOrNull()
            // 脚本停止导致的等不到回执不算断线；READY 说明板子被重置过，按断线处理。
            if ((reply == null && !cancelled(stillSelected)) || reply == UsbOtgProtocol.Reply.READY) {
                invalidate(current, "USB HID：点击指令无回复，已断开，请重新连接")
            }
            if (reply == UsbOtgProtocol.Reply.FAILED) logBoardState(current, "点击失败")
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
                    if (generation == attempt) log { error("USB HID：连接出错：${it.javaClass.simpleName}，请重新插拔") }
                }.getOrNull()
            }
            main.post {
                if (generation != attempt || selected != device) {
                    retire(candidate)
                } else if (candidate == null) {
                    reset(UsbOtgStatus.ERROR)
                } else {
                    session = candidate
                    _firmwareVersion.value = candidate.firmwareVersion
                    _status.value = UsbOtgStatus.READY
                    val screen = portraitDisplay()?.let { displayMetrics(it) }
                    log {
                        info(
                            if (screen != null) {
                                "USB HID 已就绪，屏幕 ${screen.widthPixels}x${screen.heightPixels}"
                            } else {
                                "USB HID 已就绪（当前不是竖屏，点击需回到竖屏主屏）"
                            },
                        )
                    }
                }
            }
        }
    }

    private fun openSession(device: UsbDevice, attempt: Long): Session? {
        if (generation != attempt) return null
        val port = findPort(device) ?: run {
            log { error("USB HID：板子的串口接口不完整，可能不是 Izuki OTG 固件") }
            return null
        }
        val connection = usb?.openDevice(device) ?: run {
            log { error("USB HID：无法打开 USB 设备，请重新插拔") }
            return null
        }
        val opening = Session(connection, port, attempt)
        var success = false
        try {
            // 部分 Android 内核自动绑定 CDC ACM；仅接管 CDC，不能解绑 HID 触屏接口。
            val controlClaimed = connection.claimInterface(port.control, true)
            Log.i("IzukiUsbOtg", "claim control (force=true): $controlClaimed")
            if (!controlClaimed) {
                log { error("USB HID：无法接管串口（可能被其他应用占用），请重新插拔") }
                return null
            }
            opening.controlClaimed = true
            val dataClaimed = connection.claimInterface(port.data, true)
            Log.i("IzukiUsbOtg", "claim data (force=true): $dataClaimed")
            if (!dataClaimed) {
                log { error("USB HID：无法接管串口（可能被其他应用占用），请重新插拔") }
                return null
            }
            opening.dataClaimed = true
            val controlResult = connection.controlTransfer(0x21, 0x22, 3, port.control.id, null, 0, 300)
            Log.i("IzukiUsbOtg", "set control lines: $controlResult")
            if (controlResult != 0) {
                log { error("USB HID：设置串口失败，请重新插拔") }
                return null
            }
            // 板端在 DTR 拉起时会清空缓冲、忙于释放上一次触点时不回执：HELLO 失败重试几次。
            var hello: UsbOtgProtocol.Reader? = null
            for (round in 1..HELLO_ATTEMPTS) {
                if (generation != attempt) return null
                val nonce = nonce()
                val reader = UsbOtgProtocol.Reader(nonce)
                val helloReply = opening.exchange(UsbOtgProtocol.hello(nonce), reader) { generation == attempt }
                Log.i("IzukiUsbOtg", "hello #$round reply: $helloReply caps: ${reader.caps}")
                if (helloReply == UsbOtgProtocol.Reply.READY) {
                    hello = reader
                    break
                }
                if (round < HELLO_ATTEMPTS && generation == attempt) {
                    log { warn("USB HID：握手无回复，重试（${round + 1}/$HELLO_ATTEMPTS）") }
                    Thread.sleep(HELLO_RETRY_DELAY_MS)
                }
            }
            if (hello == null) {
                if (generation == attempt) {
                    log { error("USB HID：板子不回应握手，可能固件不对或仍在下载模式，请重新插拔") }
                }
                return null
            }
            // 没有 CAPS 行的旧固件只支持 TAP；滑动 / 长按会明确失败而不是用点击模拟。
            opening.caps = hello.caps ?: UsbOtgProtocol.Caps.LEGACY
            opening.firmwareVersion = hello.firmwareVersion
            opening.holdMaxMs = hello.holdMaxMs
            log { info(boardSummary(hello.firmwareVersion, opening.caps, hello.holdMaxMs)) }
            val inputDeadline = SystemClock.elapsedRealtime() + 500
            while (generation == attempt && !hasTouchInput() && SystemClock.elapsedRealtime() < inputDeadline) {
                Thread.sleep(25)
            }
            success = generation == attempt && hasTouchInput()
            Log.i("IzukiUsbOtg", "touch input ready: $success")
            if (!success && generation == attempt) {
                log { error("USB HID：握手成功但手机没出现触摸设备，请重新插拔") }
            }
            if (success) logBoardState(opening, "已连接")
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
        if (session != null && !hasTouchInput()) {
            // 拔线时触摸设备移除可能先于 USB 拔出广播到达：板子已不在 USB 上就按「拔出」记。
            val unplugged = selected?.let { device -> ports().none { it.device == device } } == true
            log { warn(if (unplugged) "USB HID：板子已拔出" else "USB HID：手机上的触摸设备消失，已断开") }
            reset()
        } else {
            refreshIdle()
        }
    }

    private inline fun log(block: LogBus.() -> Unit) {
        logBus?.let { runCatching { it.block() } }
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
        _firmwareVersion.value = null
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
        @Volatile var caps: UsbOtgProtocol.Caps = UsbOtgProtocol.Caps.LEGACY
        @Volatile var firmwareVersion: String? = null

        /** 板端计时长按的上限（INFO 的 `hold=`）；老固件为 null。 */
        @Volatile var holdMaxMs: Int? = null
        var dataClaimed = false
        var controlClaimed = false

        /** [timeoutMs] 是写出后等回执的时间；板端计时长按要加上按住时长。 */
        fun exchange(
            bytes: ByteArray,
            reader: UsbOtgProtocol.Reader,
            timeoutMs: Long = UsbOtgProtocol.REPLY_TIMEOUT_MS,
            valid: () -> Boolean,
        ): UsbOtgProtocol.Reply? {
            if (!valid() || connection.bulkTransfer(port.output, bytes, bytes.size, 300) != bytes.size) return null
            val buffer = ByteArray(64)
            val until = SystemClock.elapsedRealtime() + timeoutMs
            while (valid() && !Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() < until) {
                val started = SystemClock.elapsedRealtime()
                val count = connection.bulkTransfer(port.input, buffer, buffer.size, 80)
                for (index in 0 until count) reader.offer(buffer[index].toInt() and 0xff)?.let { return it }
                // 拔出后读会立即返回 -1；不让循环在剩余时间里空转占满 CPU。
                if (count < 0 && SystemClock.elapsedRealtime() - started < 10) SystemClock.sleep(10)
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

        /**
         * 板子 USB 描述里的产品名，用来认板子。必须与固件 `firmware/usb_otg_hid/usb_otg_hid.ino`
         * 的 `USB.productName(...)` 逐字一致；界面改名（USB HID）不能改它，改了就识别不出板子。
         */
        internal const val USB_OTG_PRODUCT_NAME = "Izuki USB OTG HID"

        /**
         * 认板子：VID/PID 必须对上；部分系统在拿到 USB 权限前读不到产品名（返回 null），
         * 读不到时先放行（打开后再按接口结构和握手核对），读到了就必须逐字一致。
         */
        internal fun matchesBoard(vendorId: Int, productId: Int, productName: String?): Boolean =
            vendorId == USB_OTG_VID && productId == USB_OTG_PID &&
                (productName == null || productName == USB_OTG_PRODUCT_NAME)
        private const val HELLO_ATTEMPTS = 3

        /**
         * 握手成功后的一行摘要，例如 `USB HID 板 v1.2.0，协议 v2（点击 / 滑动 / 长按，长按 ≤ 3000 ms 由板子计时）`。
         */
        internal fun boardSummary(firmwareVersion: String?, caps: UsbOtgProtocol.Caps, holdMaxMs: Int? = null): String {
            val board = if (firmwareVersion != null) "USB HID 板 v$firmwareVersion" else "USB HID 板（版本未知，旧固件）"
            val abilities = if (caps.supportsContact) "点击 / 滑动 / 长按" else "仅点击"
            val hold = if (holdMaxMs != null) "，长按 ≤ $holdMaxMs ms 由板子计时" else ""
            return "$board，协议 v${caps.version}（$abilities$hold）"
        }
        private const val HELLO_RETRY_DELAY_MS = 150L

        private fun nonce(): String = UUID.randomUUID().toString().replace("-", "").take(16)

        private fun deviceFrom(intent: Intent): UsbDevice? =
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

        private fun findPort(device: UsbDevice): Port? {
            val name = runCatching { device.productName }.getOrNull()
            if (!matchesBoard(device.vendorId, device.productId, name)) return null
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
