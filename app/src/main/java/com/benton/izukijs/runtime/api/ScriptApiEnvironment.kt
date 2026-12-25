package com.benton.izukijs.runtime.api

import android.content.Context
import com.benton.izukijs.ai.AiApi
import com.benton.izukijs.ai.AiConfigRepository
import com.benton.izukijs.controller.ControllerManager
import com.benton.izukijs.controller.NodeTreeResult
import com.benton.izukijs.controller.record.RecordingSession
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.data.ScriptEnvSession
import com.benton.izukijs.data.ScriptModuleResolver
import com.benton.izukijs.model.RunMode
import com.benton.izukijs.notification.NotificationDispatcher
import com.benton.izukijs.runtime.HttpSettingsRepository
import com.benton.izukijs.runtime.ScriptNeeds
import com.benton.izukijs.runtime.QuickJsBridge
import com.benton.izukijs.runtime.RuntimeSettingsRepository
import com.benton.izukijs.service.CaptureSettingsRepository
import com.benton.izukijs.service.ScreenCapture
import com.benton.izukijs.service.ScriptOverlayManager
import com.benton.izukijs.virtualscreen.VirtualScreenManager
import com.quickjs.JSContext
import java.io.Closeable

/**
 * 一次脚本运行的 API 装配。
 *
 * 命名空间的门控来自 [ScriptApiCatalog]：`@need` 只决定是否注册，不改变 API 行为。
 * 可变状态的 API（`SelectorApi` / `PipelineApi` / `RecordApi` / `ImageApi`）按运行创建，
 * 避免前台与后台脚本共享识别缓存或录制状态。
 */
class ScriptApiEnvironment(
    private val context: Context,
    private val controllers: ControllerManager,
    private val screenCapture: ScreenCapture,
    private val bundle: DeviceApiBundle,
    private val nodeTreeProvider: (timeoutMs: Long) -> NodeTreeResult,
    private val logBus: LogBus,
    private val aiConfigRepository: AiConfigRepository,
    private val captureSettingsRepository: CaptureSettingsRepository,
    private val scriptEnv: ScriptEnvSession,
    private val runtimeSettings: RuntimeSettingsRepository,
    private val httpSettingsRepository: HttpSettingsRepository,
    private val moduleResolver: ScriptModuleResolver,
    private val virtualScreen: VirtualScreenManager?,
    private val runMode: RunMode,
    private val scriptId: String,
    private val scriptName: String,
    private val runId: String? = null,
    private val pushDispatcher: NotificationDispatcher?,
    private val recordingSession: RecordingSession?,
    private val exitRequested: () -> Boolean,
    private val onExit: () -> Unit,
    /** 当前 run 是否仍持有运行位；用于虚拟屏归属与通知写入。 */
    private val isRunActive: () -> Boolean = { true },
    /** 当前 run 引擎是否仍接受 JS→Kotlin 回调（停止 / 结束 / 关闭后为 false）。 */
    private val isAcceptingCallbacks: () -> Boolean = { true },
    /** 当前运行已授予的能力集合；默认全部已知能力，供上层动态撤销。 */
    private val capabilityGrants: () -> Set<String> = { ScriptNeeds.KNOWN },
) : Closeable {

    private val bridge = QuickJsBridge(logBus)

    /** bind 阶段创建的能力闸门；在注册和每次桥接调用前校验。 */
    private var capabilityGate: ScriptCapabilityGate? = null

    private val screenshotStore = ScreenshotStore(
        context = context,
        settingsProvider = { captureSettingsRepository.current() },
        logBus = logBus,
    )

    private val runBundle: DeviceApiBundle by lazy {
        bundle.withExitRequested { exitRequested() }
    }

    private val imageApiDelegate = lazy {
        ImageApi(
            context,
            runBundle.screenshotProvider,
            logBus,
            runBundle.ocrProcessor,
            screenFrames = runBundle.screenFrames,
            isExitRequested = { exitRequested() },
        )
    }
    private val imageApi by imageApiDelegate

    private val globalApi: GlobalApi by lazy {
        GlobalApi(
            context = context,
            logBus = logBus,
            captureProvider = runBundle.captureProvider,
            screenshotStore = screenshotStore,
            onExit = onExit,
            isExitRequested = exitRequested,
        )
    }

    private var recordApi: RecordApi? = null
    private var sensorsApi: SensorsApi? = null

    fun bind(ctx: JSContext, needs: Set<String>?) {
        capabilityGate = ScriptCapabilityGate(
            declaredNeeds = needs,
            grantedNeeds = capabilityGrants,
            trustedLocal = true,
            isAlive = isAcceptingCallbacks,
        )
        val inputApi = runBundle.inputApi
        val deviceApi = runBundle.deviceApi
        val appApi = runBundle.appApi
        val shellApi = runBundle.shellApi
        val ocrApi = runBundle.ocrApi
        val selectorApi = runBundle.selectorApi

        // bundle 由脚本与 MCP 共享；每次 run 绑定新环境时清空跨 run 的输入 / 前台缓存。
        inputApi.resetRunState()
        appApi.resetRunState()
        // bind 在脚本线程上执行：让本线程的 USB 长按 / 滑动跟随本次 run 的停止请求。
        inputApi.bindExitCheck(exitRequested)

        bridge.appendGlobal(ctx, globalApi, guardFor("global"))
        bridge.appendGlobal(ctx, inputApi, guardFor("input"))
        registerNamespace(ctx, deviceApi, "device")
        registerNamespace(ctx, ConsoleApi(logBus, runId), "console")
        registerNamespace(
            ctx,
            PermissionsApi(
                context,
                controllers,
                screenCapture,
                { runtimeSettings.current().appList },
                { httpSettingsRepository.current().enabled },
                virtualScreen,
                { runMode },
            ),
            "permissions",
        )
        registerNamespace(ctx, EnvApi(scriptEnv), "env")
        registerNamespace(ctx, StateApi(scriptEnv), "state")
        if (allowed(needs, "storages")) {
            registerNamespace(ctx, StorageApi(context), "storages")
        }
        if (allowed(needs, "dialogs")) {
            registerNamespace(ctx, DialogApi(context, exitRequested), "dialogs")
        }
        registerNamespace(ctx, ModuleApi(moduleResolver, scriptId), "modules")

        if (allowed(needs, "virtualScreen") && virtualScreen != null) {
            registerNamespace(
                ctx,
                VirtualScreenApi(
                    manager = virtualScreen,
                    runModeProvider = { runMode },
                    captureProvider = runBundle.captureProvider,
                    screenshotStore = screenshotStore,
                    logBus = logBus,
                    ownerRunId = runId,
                    isRequesterCurrent = isRunActive,
                ),
                "virtualScreen",
            )
        }
        if (allowed(needs, "app")) registerNamespace(ctx, appApi, "app")
        if (allowed(needs, "shell")) registerNamespace(ctx, shellApi, "shell")
        if (allowed(needs, "images")) {
            registerNamespace(ctx, imageApi, "images")
        }
        if (allowed(needs, "ocr")) registerNamespace(ctx, ocrApi, "ocr")
        if (allowed(needs, "pipeline")) {
            registerNamespace(
                ctx,
                PipelineApi(
                    screenshotProvider = runBundle.screenshotProvider,
                    screenSizeProvider = { deviceApi.width() to deviceApi.height() },
                    inputApi = inputApi,
                    appApi = appApi,
                    shellApi = shellApi,
                    visionEngine = imageApi.visionEngine(),
                    logBus = logBus,
                    isExitRequested = exitRequested,
                    recordingStore = recordingSession?.store,
                ),
                "pipeline",
            )
        }
        if (allowed(needs, "record") && recordingSession != null) {
            val api = RecordApi(recordingSession, logBus)
            recordApi = api
            registerNamespace(ctx, api, "record")
        }
        if (allowed(needs, "notify")) {
            registerNamespace(
                ctx,
                runBundle.notificationApi.forRun(runId, exitRequested),
                "notify",
            )
        }
        if (allowed(needs, "events")) {
            registerNamespace(ctx, EventsApi(exitRequested), "events")
        }
        if (allowed(needs, "sensors")) {
            runCatching { sensorsApi?.close() }
            val api = SensorsApi(context, logBus)
            sensorsApi = api
            registerNamespace(ctx, api, "sensors")
        }
        if (allowed(needs, "floaty")) {
            registerNamespace(ctx, FloatyApi(runId, exitRequested), "floaty")
        }
        if (allowed(needs, "push") && pushDispatcher != null) {
            registerNamespace(
                ctx,
                PushApi(
                    dispatcher = pushDispatcher,
                    logBus = logBus,
                    scriptId = scriptId,
                    scriptName = scriptName,
                ),
                "push",
            )
        }
        if (allowed(needs, "fs")) registerNamespace(ctx, FileApi(logBus), "fs")
        if (allowed(needs, "selector")) registerNamespace(ctx, selectorApi, "selector")
        if (allowed(needs, "clipboard")) {
            registerNamespace(ctx, ClipboardApi(context, logBus), "clipboard")
        }
        if (allowed(needs, "http")) {
            registerNamespace(
                ctx,
                HttpApi(logBus) { httpSettingsRepository.current() },
                "http",
            )
        }
        if (allowed(needs, "ai")) {
            registerNamespace(
                ctx,
                AiApi(
                    configRepository = aiConfigRepository,
                    inputApi = inputApi,
                    selectorApi = selectorApi,
                    ocrApi = ocrApi,
                    appApi = appApi,
                    shellApi = shellApi,
                    deviceApi = deviceApi,
                    notificationApi = runBundle.notificationApi,
                    screenshotPathProvider = { globalApi.captureScreen("") },
                    nodeTreeProvider = nodeTreeProvider,
                    logBus = logBus,
                    isExitRequested = exitRequested,
                ),
                "ai",
            )
        }
    }

    override fun close() {
        runCatching { ScriptOverlayManager.closeAll(runId) }
        runCatching { recordApi?.close() }
        recordApi = null
        runCatching { sensorsApi?.close() }
        sensorsApi = null
        if (imageApiDelegate.isInitialized()) runCatching { imageApi.close() }
    }

    /**
     * 注册脚本命名空间。
     *
     * 目录是单一事实源：未登记到 [ScriptApiCatalog] 的命名空间一律视为漏改，
     * 直接失败而不是悄悄暴露给脚本。
     */
    private fun registerNamespace(ctx: JSContext, target: Any, name: String) {
        require(ScriptApiCatalog.findNamespace(name) != null) {
            "脚本命名空间未登记到 ScriptApiCatalog: $name"
        }
        bridge.addNamespace(ctx, target, name, guardFor(name))
    }

    private var denialLogged: MutableSet<String> = mutableSetOf()

    private fun guardFor(namespace: String): QuickJsBridge.JsCallGuard? {
        val gate = capabilityGate ?: return null
        return QuickJsBridge.JsCallGuard { method ->
            val denial = gate.check(namespace, method)
            if (denial != null) {
                // 每个 (namespace, reason) 只记一次，避免脚本循环调用刷屏；不记录参数值。
                synchronized(denialLogged) {
                    val key = "$namespace:${denial.code}"
                    if (denialLogged.add(key)) {
                        logBus.warn("脚本能力被拒绝: $namespace().$method -> ${denial.code}")
                    }
                }
                false
            } else {
                true
            }
        }
    }

    private fun allowed(needs: Set<String>?, namespace: String): Boolean {
        if (needs == null) {
            // 旧脚本未写 @need：保持全部暴露，但仍经过运行时闸门（撤销 / run 存活）。
            return capabilityGate?.allows(namespace) ?: true
        }
        // 注册前已由 registerNamespace 校验存在；这里再失败关闭，避免目录被误删后
        // 把命名空间当作 always-on 继续暴露。
        val need = ScriptApiCatalog.findNamespace(namespace)?.need ?: return false
        return need in needs && (capabilityGate?.allows(namespace) ?: true)
    }
}
