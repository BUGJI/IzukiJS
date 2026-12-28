package com.benton.izukijs.controller.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.benton.izukijs.controller.DeviceController
import com.benton.izukijs.controller.GestureStroke
import com.benton.izukijs.controller.InputCancellation
import com.benton.izukijs.controller.ShellResult
import com.benton.izukijs.controller.TextInputMethod
import com.benton.izukijs.model.Capability
import com.benton.izukijs.core.log.LogBus

/**
 * 基于 Shell 命令的控制后端。通过 `input` / `screencap` 等命令实现手势、按键、文本与截图，
 * 避免直接反射隐藏 API，跨 Android 版本更稳。
 *
 * Shizuku 与 Root 都复用本类，仅 [ShellRunner] 不同。每条实际下发的命令都会以
 * DEBUG 级别写入 [logBus]。
 */
abstract class CommandDeviceController(
    protected val context: Context,
    protected val shell: ShellRunner,
    protected val logBus: LogBus,
    /** 非空时所有输入 / 截图命令都会带上 `-d <displayId>`。 */
    private val displayIdProvider: () -> Int? = { null },
) : DeviceController {

    /** ADBKeyboard 安装状态的缓存，null 表示尚未探测。 */
    @Volatile
    private var adbKeyboardInstalled: Boolean? = null

    /** 最近一次用剪贴板输入后是否成功恢复原内容；null 表示未走剪贴板。 */
    @Volatile
    private var clipboardRestored: Boolean? = null

    protected open val supportedCapabilities: Set<Capability> = setOf(
        Capability.GESTURE,
        Capability.KEY,
        Capability.TEXT,
        Capability.SCREENSHOT,
        Capability.SHELL,
        Capability.GLOBAL_ACTION,
    )

    override fun capabilities(): Set<Capability> = supportedCapabilities

    override fun isReady(): Boolean = shell.isAvailable()

    @Volatile private var motionEventsAvailable: Boolean? = null

    override fun supportsMotionEvents(): Boolean {
        motionEventsAvailable?.let { return it }
        val help = runCatching { shell.run("cmd input help") }.getOrNull() ?: return false
        if (help.exitCode != 0 || help.stdout.isBlank()) return false
        return ShellGesturePath.advertised(help).also { motionEventsAvailable = it }
    }

    override fun gesture(strokes: List<GestureStroke>): Boolean {
        val stroke = strokes.singleOrNull() ?: return false
        val display = displayIdProvider()
        if (!isReady() || !supportsMotionEvents()) return false
        return ShellGesturePath.play(
            stroke, display, shell::run, android.os.SystemClock::uptimeMillis, Thread::sleep,
        ) { InputCancellation.requested() || displayIdProvider() != display }
    }

    override fun supportsDisplayTarget(): Boolean =
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q

    override fun click(x: Float, y: Float): Boolean =
        clickForDisplay(x, y, displayIdProvider() ?: NO_DISPLAY)

    override fun clickForDisplay(x: Float, y: Float, displayId: Int): Boolean =
        exec("input ${displayOption(displayId)}tap ${x.toInt()} ${y.toInt()}")

    override fun longClick(x: Float, y: Float, durationMs: Long): Boolean =
        longClickForDisplay(x, y, durationMs, displayIdProvider() ?: NO_DISPLAY)

    override fun longClickForDisplay(
        x: Float,
        y: Float,
        durationMs: Long,
        displayId: Int,
    ): Boolean {
        val ix = x.toInt()
        val iy = y.toInt()
        return exec(
            "input ${displayOption(displayId)}swipe $ix $iy $ix $iy " +
                "${durationMs.coerceAtLeast(400L)}",
        )
    }

    override fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
    ): Boolean = swipeForDisplay(x1, y1, x2, y2, durationMs, displayIdProvider() ?: NO_DISPLAY)

    override fun swipeForDisplay(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        displayId: Int,
    ): Boolean = exec(
        "input ${displayOption(displayId)}swipe ${x1.toInt()} ${y1.toInt()} " +
            "${x2.toInt()} ${y2.toInt()} ${durationMs.coerceAtLeast(1L)}",
    )

    override fun pressKey(keyCode: Int): Boolean =
        exec("input ${displayOption()}keyevent $keyCode")

    /**
     * 文本输入。Shizuku / Root 下 `input text` 只支持 ASCII，且对中文会静默失败；
     * [TextInputMethod.AUTO] 对 ASCII 用 `input text`，非 ASCII 优先「剪贴板 + 粘贴」
     * （无需额外 App），其次 ADBKeyboard 广播；也可用 [method] 显式指定方式。
     */
    override fun inputText(text: String): Boolean = inputText(text, TextInputMethod.AUTO)

    override fun inputText(text: String, method: TextInputMethod): Boolean {
        // 每次输入先清空状态，保证调用方读到的是本次操作的真实结果。
        clipboardRestored = null
        return when (method) {
            TextInputMethod.INPUT -> inputTextViaInput(text)
            TextInputMethod.CLIPBOARD -> pasteText(text)
            TextInputMethod.BROADCAST -> broadcastText(text)
            TextInputMethod.AUTO -> autoInput(text)
        }
    }

    private fun autoInput(text: String): Boolean {
        val asciiOnly = text.all { it.code in ASCII_PRINTABLE }
        return if (asciiOnly) {
            inputTextViaInput(text) || pasteText(text)
        } else {
            pasteText(text) || broadcastText(text)
        }
    }

    private fun inputTextViaInput(text: String): Boolean =
        exec("input ${displayOption()}text ${escapeForInputText(text)}")

    /**
     * 写入系统剪贴板后发送粘贴键（KEYCODE_PASTE），依赖当前焦点在可编辑控件上。
     *
     * 写入前快照原剪贴板并在粘贴完成后恢复，避免破坏用户正在粘贴的内容。
     * Android 10+ 后台读取剪贴板可能被系统拦截，此时拿不到快照，按约定不恢复
     * （恢复为空同样会清掉用户数据），并通过 [lastClipboardRestored] 报告 false。
     */
    private fun pasteText(text: String): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        clipboardRestored = null
        val previous = runCatching { clipboard.primaryClip }.getOrNull()
        val written = runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(CLIPBOARD_LABEL, text))
        }.isSuccess
        if (!written) {
            logBus.warn("${mode.displayName} 写入剪贴板失败")
            return false
        }
        val pasted = exec("input ${displayOption()}keyevent $KEYCODE_PASTE")
        if (previous == null) {
            clipboardRestored = false
            logBus.debug("原剪贴板不可读（后台读取受限），跳过恢复")
        } else {
            // 让目标应用先消化 PASTE 事件，再恢复剪贴板。
            runCatching { Thread.sleep(CLIPBOARD_RESTORE_DELAY_MS) }
            clipboardRestored = runCatching { clipboard.setPrimaryClip(previous) }.isSuccess
            if (clipboardRestored != true) logBus.warn("${mode.displayName} 恢复剪贴板失败")
        }
        return pasted
    }

    override fun lastClipboardRestored(): Boolean? = clipboardRestored

    /** 通过 ADBKeyboard 广播输入任意 Unicode 文本。 */
    private fun broadcastText(text: String): Boolean {
        if (!hasAdbKeyboard()) {
            logBus.warn("${mode.displayName} 未安装 ADBKeyboard，无法使用广播输入")
            return false
        }
        if (displayIdProvider() != null) {
            logBus.warn("ADBKeyboard 广播无法定向到虚拟屏，可能输入到主屏；建议使用剪贴板输入")
        }
        val base64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return exec("am broadcast -a ADB_INPUT_B64 --es msg $base64") ||
            exec("am broadcast -a ADB_INPUT_TEXT --es msg ${escapeForInputText(text)}")
    }

    /** 是否安装了 ADBKeyboard（缓存结果，避免每次输入都查询）。 */
    private fun hasAdbKeyboard(): Boolean {
        adbKeyboardInstalled?.let { return it }
        val installed = shell.run("pm list packages $ADB_KEYBOARD_PACKAGE")
            ?.stdout?.contains(ADB_KEYBOARD_PACKAGE) == true
        adbKeyboardInstalled = installed
        return installed
    }

    override fun globalAction(action: Int): Boolean {
        if (action == ShellGlobalActions.NOTIFICATIONS && displayIdProvider() != null) {
            logBus.warn("展开通知栏不支持 display 定向，将在主屏执行")
        }
        val command = ShellGlobalActions.commandFor(action, displayOption()) ?: run {
            logBus.warn("全局动作 $action 在当前 Shell 后端不受支持")
            return false
        }
        return exec(command)
    }

    override fun screenshot(): Bitmap? = screenshotForDisplay(displayIdProvider())

    override fun screenshotForDisplay(displayId: Int?): Bitmap? {
        val bytes = shell.screenshotPng(displayId) ?: return null
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
    }

    override fun shell(cmd: String): ShellResult? = shell.run(cmd)

    protected fun exec(command: String): Boolean {
        val result = shell.run(command)
        if (result == null) {
            logBus.debug("${mode.displayName}> $command (未执行) ✗")
            return false
        }
        logBus.debug("${mode.displayName}> $command (exit=${result.exitCode})")
        return result.exitCode == 0
    }

    /** `input -d <id> ...` / `screencap -d <id>` 的 display 参数；无目标屏时为空串。 */
    private fun displayOption(): String =
        displayIdProvider()?.takeIf { it >= 0 }?.let { "-d $it " } ?: ""

    /** 显式 display 覆盖；[NO_DISPLAY] 表示沿用全局目标屏。 */
    private fun displayOption(displayId: Int): String =
        if (displayId == NO_DISPLAY) displayOption() else "-d $displayId "

    private fun escapeForInputText(text: String): String {
        val replaced = text.replace(" ", "%s")
        return "'" + replaced.replace("'", "'\\''") + "'"
    }

    protected companion object {
        /** `input text` 可处理的可见 ASCII 范围。 */
        val ASCII_PRINTABLE = 0x20..0x7E

        const val ADB_KEYBOARD_PACKAGE = "com.android.adbkeyboard"

        /** KEYCODE_PASTE：触发当前焦点控件粘贴。 */
        const val KEYCODE_PASTE = 279

        const val CLIPBOARD_LABEL = "izuki"

        /** 显式 display 覆盖时表示「不覆盖」，沿用 displayIdProvider。 */
        const val NO_DISPLAY = Int.MIN_VALUE

        /** 粘贴事件投递后等待目标应用读取剪贴板的时长，随后恢复原内容。 */
        const val CLIPBOARD_RESTORE_DELAY_MS = 250L
    }
}
