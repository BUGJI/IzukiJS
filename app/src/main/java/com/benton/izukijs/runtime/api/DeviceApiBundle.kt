package com.benton.izukijs.runtime.api

import android.content.Context
import android.graphics.Bitmap
import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.accessibility.AccessibilityController
import com.benton.izukijs.controller.record.RecordingHooks
import com.benton.izukijs.controller.usb.UsbOtgManager
import com.benton.izukijs.developer.DeveloperTuning
import com.benton.izukijs.model.Capability
import com.benton.izukijs.ocr.OcrProcessor
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.perf.PerfMetrics
import com.benton.izukijs.core.overlay.OverlayCoordinator
import com.benton.izukijs.service.ScreenCapture
import com.benton.izukijs.virtualscreen.ScreenTarget
import com.benton.izukijs.virtualscreen.VirtualScreenManager

/**
 * 设备能力 API 的组装结果。
 *
 * 脚本运行时（[com.benton.izukijs.runtime.JsEngine]）与 MCP 服务共用同一套 API 对象，
 * 保证「AI / MCP 操作设备」与脚本行为完全一致。截图统一走「持续录屏优先、控制后端兜底」
 * 的策略，并在截图前后经 [OverlayCoordinator] 临时隐藏悬浮层。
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
        selectorFactory = selectorFactory,
    )

    companion object {
        private val DEFAULT_CAPTURE_WAIT_MS: Long
            get() = DeveloperTuning.current.captureWaitMs.toLong()

        /** 页面切换后的动作补帧会等待新画面，最多等这么久。 */
        private const val FRESH_FRAME_WAIT_MS = 800L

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
            usbOtg: UsbOtgManager? = null,
            usbClickEnabled: () -> Boolean = { false },
        ): DeviceApiBundle {
            val mainScreenshotProvider: (fresh: Boolean) -> Bitmap? = { fresh ->
                OverlayCoordinator.withoutOverlay {
                    val projected = screenCapture.capture(
                        waitForNewFrame = fresh,
                        waitTimeoutMs = if (fresh) FRESH_FRAME_WAIT_MS else 0L,
                    )
                    if (projected != null) {
                        logBus.debug("捕获屏幕 ${projected.width}×${projected.height} → 持续录屏")
                        projected
                    } else {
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
                        shot
                    }
                }
            }
            val rawCaptureProvider: (ScreenTarget, Long, Boolean) -> Bitmap? = { source, waitMs, fresh ->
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
                            virtual
                        }
                    }

                    ScreenTarget.MAIN, ScreenTarget.AUTO -> mainScreenshotProvider(fresh)
                }
            }
            val captureInternal: (ScreenTarget, Long, Boolean) -> Bitmap? = { source, waitMs, fresh ->
                val startedWall = System.currentTimeMillis()
                val bitmap = rawCaptureProvider(source, waitMs, fresh)
                val elapsed = (System.currentTimeMillis() - startedWall).coerceAtLeast(0L)
                recordingHooks.captureObserver?.invoke(bitmap, startedWall, elapsed)
                bitmap
            }
            val captureProvider: (ScreenTarget, Long) -> Bitmap? = { source, waitMs ->
                captureInternal(source, waitMs, false)
            }
            val recordingCaptureProvider: (Boolean) -> Bitmap? = { fresh ->
                captureInternal(
                    ScreenTarget.AUTO,
                    if (fresh) FRESH_FRAME_WAIT_MS else DEFAULT_CAPTURE_WAIT_MS,
                    fresh,
                )
            }
            val screenshotProvider: () -> Bitmap? = {
                captureInternal(ScreenTarget.AUTO, DEFAULT_CAPTURE_WAIT_MS, false)
            }
            val mainOcrApi = OcrApi(
                ocrProcessor = ocrProcessor,
                screenshotProvider = {
                    captureInternal(ScreenTarget.MAIN, DEFAULT_CAPTURE_WAIT_MS, false)
                },
                logBus = logBus,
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
                inputApi = InputApi(controllers, logBus, virtualScreen, usbOtg, usbClickEnabled),
                deviceApi = DeviceApi(context, virtualScreen),
                appApi = AppApi(context, logBus, shellExec, appListEnabled, virtualScreen, recordingHooks),
                shellApi = ShellApi(controllers, logBus),
                ocrApi = OcrApi(ocrProcessor, screenshotProvider, logBus),
                mainOcrApi = mainOcrApi,
                ocrProcessor = ocrProcessor,
                selectorApi = selectorFactory(isExitRequested),
                notificationApi = NotificationApi(
                    context = context,
                    logBus = logBus,
                    progressSettingEnabled = progressNotificationEnabled,
                ),
                selectorFactory = selectorFactory,
            )
        }
    }
}
