package com.benton.izukijs.runtime.api

import android.content.Context
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.accessibility.AccessibilityController
import com.benton.izukijs.controller.record.RecordingHooks
import com.benton.izukijs.developer.DeveloperTuning
import com.benton.izukijs.model.Capability
import com.benton.izukijs.ocr.OcrProcessor
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.perf.PerfMetrics
import com.benton.izukijs.core.overlay.OverlayCoordinator
import com.benton.izukijs.service.FrameTime
import com.benton.izukijs.service.CapturedFrame
import com.benton.izukijs.service.FrameRead
import com.benton.izukijs.service.FrameSeqTracker
import com.benton.izukijs.service.ScreenCapture
import com.benton.izukijs.virtualscreen.ScreenTarget
import com.benton.izukijs.virtualscreen.VirtualScreenManager

/**
 * 设备能力 API 的组装结果。
 *
 * 脚本运行时（[com.benton.izukijs.runtime.JsEngine]）与 MCP 服务共用同一套 API 对象，
 * 保证「AI / MCP 操作设备」与脚本行为完全一致。截图统一走「持续录屏优先、控制后端兜底」
 * 的策略，并在截图前后经 [OverlayCoordinator] 临时隐藏悬浮层（开启「截图时保留悬浮窗」
 * 时改为在截图上涂黑悬浮层范围）。
 */
class DeviceApiBundle(
    val screenshotProvider: () -> Bitmap?,
    /** 录制采样专用：true 时要求等待一帧更新画面，避免页面切换瞬间拿到缓存旧页。 */
    val recordingCaptureProvider: (fresh: Boolean) -> Bitmap?,
    val captureProvider: (ScreenTarget, Long) -> Bitmap?,
    val inputApi: InputApi,
    val deviceApi: DeviceApi,
    val appApi: AppApi,
    val shellApi: ShellApi,
    val ocrApi: OcrApi,
    /** 固定识别主屏的 OCR 实例，供 MCP target=main 使用。 */
    val mainOcrApi: OcrApi,
    val ocrProcessor: OcrProcessor,
    val selectorApi: SelectorApi,
    val notificationApi: NotificationApi,
    /** 与 [screenshotProvider] 同源的零拷贝读帧 / 帧序号入口，供 `images.fingerprint` 等使用。 */
    val screenFrames: ScreenFrames = ScreenFrames.NONE,
    private val selectorFactory: (isExitRequested: () -> Boolean) -> SelectorApi,
) {

    /**
     * 复用电量/截图/输入等重对象，只替换 [SelectorApi] 的退出回调。
     *
     * 脚本每次运行都需要独立的「是否请求退出」判断，因此不必每次重新组装整个 bundle。
     * 仍被共享的 [InputApi] / [AppApi] 带有跨调用缓存，由每次 run 绑定时显式 reset。
     */
    fun withExitRequested(isExitRequested: () -> Boolean): DeviceApiBundle = DeviceApiBundle(
        screenshotProvider = screenshotProvider,
        recordingCaptureProvider = recordingCaptureProvider,
        captureProvider = captureProvider,
        inputApi = inputApi,
        deviceApi = deviceApi,
        appApi = appApi,
        shellApi = shellApi,
        ocrApi = ocrApi,
        mainOcrApi = mainOcrApi,
        ocrProcessor = ocrProcessor,
        selectorApi = selectorFactory(isExitRequested),
        notificationApi = notificationApi,
        screenFrames = screenFrames,
        selectorFactory = selectorFactory,
    )

    companion object {
        private val DEFAULT_CAPTURE_WAIT_MS: Long
            get() = DeveloperTuning.current.captureWaitMs.toLong()

        /** 页面切换后的动作补帧会等待新画面，最多等这么久。 */
        private const val FRESH_FRAME_WAIT_MS = 800L

        /** 主屏物理尺寸（含状态栏 / 导航栏，跟随当前方向），用于把悬浮窗范围换算到截图坐标。 */
        private fun mainDisplaySize(context: Context): Pair<Int, Int>? = runCatching {
            val display = context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
                ?: return@runCatching null
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }.getOrNull()

        fun create(
            context: Context,
            controllers: ControllerManager,
            screenCapture: ScreenCapture,
            ocrProcessor: OcrProcessor,
            logBus: LogBus,
            appListEnabled: () -> Boolean = { true },
            progressNotificationEnabled: () -> Boolean = { true },
            virtualScreen: VirtualScreenManager? = null,
            isExitRequested: () -> Boolean = { false },
            recordingHooks: RecordingHooks = RecordingHooks(),
        ): DeviceApiBundle {
            // 主屏一帧：优先持续录屏（带帧序号），失败时回退到可截图的控制后端。
            fun captureMainFrame(fresh: Boolean): CapturedFrame? {
                val projected = screenCapture.captureTagged(
                    waitForNewFrame = fresh,
                    waitTimeoutMs = if (fresh) FRESH_FRAME_WAIT_MS else 0L,
                )
                if (projected != null) {
                    val bitmap = projected.bitmap
                    logBus.debug("捕获屏幕 ${bitmap.width}×${bitmap.height} → 持续录屏 seq=${projected.seq} cacheMs=${projected.cacheAgeMs}")
                    return projected
                }
                PerfMetrics.count("capture.screen.fallback")
                // 主屏捕获不受虚拟屏 display 定向限制，必要时绕过 controllerFor 的过滤。
                val controller = controllers.controllerFor(Capability.SCREENSHOT)
                    ?: controllers.all().firstOrNull {
                        !controllers.isDisabled(it.mode) &&
                            it.isReady() &&
                            Capability.SCREENSHOT in it.capabilities()
                    }
                val shot = controller?.screenshotForDisplay(null)
                if (shot != null) {
                    logBus.debug("捕获屏幕 ${shot.width}×${shot.height} → ${controller.mode.displayName}")
                } else {
                    logBus.warn("捕获屏幕失败：无可用截图后端")
                }
                // 非持续录屏来源没有帧序号。
                return shot?.let { CapturedFrame(it, FrameSeqTracker.UNAVAILABLE) }
            }
            val mainScreenshotProvider: (fresh: Boolean) -> CapturedFrame? = { fresh ->
                // 保留悬浮窗模式下可能退回隐藏重截，帧序号与帧时间取最后一次实际捕获的那一帧。
                var seq = FrameSeqTracker.UNAVAILABLE
                var ts = FrameTime.UNAVAILABLE
                var cacheAgeMs: Long? = null
                OverlayCoordinator.captureAvoidingOverlay(
                    screenSize = { mainDisplaySize(context) },
                ) { forceFresh ->
                    val frame = captureMainFrame(fresh || forceFresh)
                    seq = frame?.seq ?: FrameSeqTracker.UNAVAILABLE
                    ts = frame?.timestampNs ?: FrameTime.UNAVAILABLE
                    cacheAgeMs = frame?.cacheAgeMs
                    frame?.bitmap
                }?.let { CapturedFrame(it, seq, ts, cacheAgeMs) }
            }
            val rawCaptureProvider: (ScreenTarget, Long, Boolean) -> CapturedFrame? = { source, waitMs, fresh ->
                val resolved = when (source) {
                    ScreenTarget.AUTO -> virtualScreen?.resolvedTarget() ?: ScreenTarget.MAIN
                    ScreenTarget.VIRTUAL -> ScreenTarget.VIRTUAL
                    ScreenTarget.MAIN -> ScreenTarget.MAIN
                }
                when (resolved) {
                    ScreenTarget.VIRTUAL -> {
                        val activeVirtual = virtualScreen?.takeIf { it.isActive() }
                        if (activeVirtual == null) {
                            logBus.warn("请求捕获虚拟屏，但虚拟屏未运行")
                            null
                        } else {
                            val virtual = activeVirtual.capture(waitMs)
                            if (virtual != null) {
                                logBus.debug("捕获虚拟屏 ${virtual.width}×${virtual.height}")
                            } else {
                                logBus.warn(
                                    "虚拟屏暂无可用的画面帧；虚拟屏可能刚启动或尚未启动应用",
                                )
                            }
                            virtual?.let { CapturedFrame(it, FrameSeqTracker.UNAVAILABLE) }
                        }
                    }

                    ScreenTarget.MAIN, ScreenTarget.AUTO -> mainScreenshotProvider(fresh)
                }
            }
            val captureInternal: (ScreenTarget, Long, Boolean) -> CapturedFrame? = { source, waitMs, fresh ->
                val startedWall = System.currentTimeMillis()
                val frame = rawCaptureProvider(source, waitMs, fresh)
                val elapsed = (System.currentTimeMillis() - startedWall).coerceAtLeast(0L)
                recordingHooks.captureObserver?.invoke(frame?.bitmap, startedWall, elapsed)
                frame
            }
            val captureProvider: (ScreenTarget, Long) -> Bitmap? = { source, waitMs ->
                captureInternal(source, waitMs, false)?.bitmap
            }
            val recordingCaptureProvider: (Boolean) -> Bitmap? = { fresh ->
                captureInternal(
                    ScreenTarget.AUTO,
                    if (fresh) FRESH_FRAME_WAIT_MS else DEFAULT_CAPTURE_WAIT_MS,
                    fresh,
                )?.bitmap
            }
            val taggedScreenshotProvider: () -> CapturedFrame? = {
                captureInternal(ScreenTarget.AUTO, DEFAULT_CAPTURE_WAIT_MS, false)
            }
            val screenshotProvider: () -> Bitmap? = { taggedScreenshotProvider()?.bitmap }
            val mainTaggedProvider: () -> CapturedFrame? = {
                captureInternal(ScreenTarget.MAIN, DEFAULT_CAPTURE_WAIT_MS, false)
            }
            val mainOcrApi = OcrApi(
                ocrProcessor = ocrProcessor,
                screenshotProvider = { mainTaggedProvider()?.bitmap },
                logBus = logBus,
                taggedScreenshotProvider = mainTaggedProvider,
            )
            val screenFrames = ProjectionScreenFrames(
                screenCapture = screenCapture,
                virtualScreen = virtualScreen,
                recordingHooks = recordingHooks,
                taggedProvider = taggedScreenshotProvider,
            )
            val shellExec: (String) -> String? = { cmd ->
                controllers.controllerFor(Capability.SHELL)?.shell(cmd)?.stdout
            }
            val controllerProvider: () -> AccessibilityController? = {
                controllers.accessibilityController()
            }
            val selectorFactory: (() -> Boolean) -> SelectorApi = { exitRequested ->
                SelectorApi(
                    logBus = logBus,
                    controllerProvider = controllerProvider,
                    isExitRequested = exitRequested,
                )
            }
            return DeviceApiBundle(
                screenshotProvider = screenshotProvider,
                recordingCaptureProvider = recordingCaptureProvider,
                captureProvider = captureProvider,
                inputApi = InputApi(controllers, logBus, virtualScreen),
                deviceApi = DeviceApi(context, virtualScreen),
                appApi = AppApi(context, logBus, shellExec, appListEnabled, virtualScreen, recordingHooks),
                shellApi = ShellApi(controllers, logBus),
                ocrApi = OcrApi(ocrProcessor, screenshotProvider, logBus, taggedScreenshotProvider),
                mainOcrApi = mainOcrApi,
                ocrProcessor = ocrProcessor,
                selectorApi = selectorFactory(isExitRequested),
                notificationApi = NotificationApi(
                    context = context,
                    logBus = logBus,
                    progressSettingEnabled = progressNotificationEnabled,
                ),
                screenFrames = screenFrames,
                selectorFactory = selectorFactory,
            )
        }
    }
}

/**
 * 脚本识别 API 的帧访问入口：持续录屏为当前截图来源时提供零拷贝读帧与帧序号，
 * 其它来源（虚拟屏、无障碍 / Shell 截图、录制采样中）一律回退到常规截图。
 */
interface ScreenFrames {
    /**
     * 对最新一帧执行只读 [block]；位图归缓存所有，不得 recycle / 修改 / 外泄。
     * 返回 null 表示快路径不适用，调用方应改用 [capture] 或常规截图提供者。
     */
    fun <T> read(block: (Bitmap) -> T): FrameRead<T>?

    /** 识别只能读到不含悬浮层的画面。需要涂黑、录制或切换来源时走常规截图。 */
    fun <T> readForRecognition(block: (Bitmap) -> T): FrameRead<T>? = null

    /** 当前截图来源的帧序号；来源不是持续录屏时返回 -1。语义见 `ScreenCapture.frameSeq`。 */
    fun frameSeq(): Long

    /** 与 `screenshotProvider` 同源的截图，附带帧序号（非持续录屏来源为 -1）；调用方 recycle。 */
    fun capture(): CapturedFrame?

    companion object {
        /** 无持续录屏：只能走常规截图，没有帧序号。 */
        val NONE: ScreenFrames = object : ScreenFrames {
            override fun <T> read(block: (Bitmap) -> T): FrameRead<T>? = null

            override fun frameSeq(): Long = FrameSeqTracker.UNAVAILABLE

            override fun capture(): CapturedFrame? = null
        }
    }
}

/** 以 [ScreenCapture] 为快路径的 [ScreenFrames]；判定条件与 `rawCaptureProvider` 的 AUTO 解析一致。 */
private class ProjectionScreenFrames(
    private val screenCapture: ScreenCapture,
    private val virtualScreen: VirtualScreenManager?,
    private val recordingHooks: RecordingHooks,
    private val taggedProvider: () -> CapturedFrame?,
) : ScreenFrames {

    private fun projectionIsSource(): Boolean =
        screenCapture.isActive &&
            (virtualScreen?.resolvedTarget() ?: ScreenTarget.MAIN) == ScreenTarget.MAIN

    override fun <T> read(block: (Bitmap) -> T): FrameRead<T>? = readFrame(true, block)

    override fun <T> readForRecognition(block: (Bitmap) -> T): FrameRead<T>? = readFrame(false, block)

    private fun <T> readFrame(allowOverlay: Boolean, block: (Bitmap) -> T): FrameRead<T>? {
        // 录制会话需要观察每次截图（captureObserver），快路径不产生可交出的位图，因此回退。
        if (recordingHooks.captureObserver != null) return null
        if (!projectionIsSource()) return null
        // 「截图时保留悬浮窗」开启时不隐藏：快路径只读像素（指纹），悬浮窗变化至多多触发一次识别，
        // 而识别走的截图会涂黑悬浮窗区域，不会读到悬浮窗内容。
        val read = if (OverlayCoordinator.keepVisible) {
            if (!allowOverlay) return null
            screenCapture.readLatestFrame(block)
        } else {
            OverlayCoordinator.withoutOverlay { screenCapture.readLatestFrame(block) }
        }
        return read.also { if (it == null) PerfMetrics.count("capture.screen.read.fallback") }
    }

    override fun frameSeq(): Long =
        if (projectionIsSource()) screenCapture.frameSeq() else FrameSeqTracker.UNAVAILABLE

    override fun capture(): CapturedFrame? = taggedProvider()
}
