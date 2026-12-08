package com.benton.izukijs.di

import android.app.Application
import com.benton.izukijs.BuildConfig
import com.benton.izukijs.mcp.core.McpConfig
import com.benton.izukijs.mcp.tools.McpToolRegistry
import com.benton.izukijs.mcp.tools.OperationRegistry
import com.benton.izukijs.remote.RemoteAuditLog
import com.benton.izukijs.remote.RemoteConfirmationManager
import com.benton.izukijs.remote.RemoteDispatcher
import com.benton.izukijs.remote.RemoteFileService
import com.benton.izukijs.remote.RemoteGrant
import com.benton.izukijs.remote.RemoteLinkManager
import com.benton.izukijs.remote.RemoteSettingsService
import com.benton.izukijs.remote.RemoteStreamService
import com.benton.izukijs.service.McpServerService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 远程控制图。
 *
 * 只依赖 [CoreContainer] / [ControlContainer] / [RuntimeContainer] / [McpContainer]，
 * 不反向依赖 UI。控制面复用 MCP 工具目录与共享设备队列，保证「远程 / MCP / AI」语义一致。
 */
class RemoteContainer(
    application: Application,
    core: CoreContainer,
    control: ControlContainer,
    runtime: RuntimeContainer,
    mcp: McpContainer,
) {

    private val operations = OperationRegistry()

    private val auditLog = RemoteAuditLog(application)

    val confirmationManager = RemoteConfirmationManager(application, core.appScope)

    private val toolRegistry = McpToolRegistry(
        bundle = runtime.deviceApiBundle,
        nodeTreeProvider = runtime.nodeTreeProvider,
        mainNodeTreeProvider = runtime.mainNodeTreeProvider,
        scriptRepository = core.scriptRepository,
        executionManager = runtime.scriptExecutionManager,
        operations = operations,
        logFileStore = core.logFileStore,
        configProvider = { remoteMcpConfig(core, mcp) },
        virtualScreen = control.virtualScreenManager,
        screenUnlock = control.screenUnlockController,
        // 远程录制暂不开放；录制控制需要单独的授权与前台服务，放到后续阶段。
        recordingSession = null,
        docs = null,
    )

    val linkManager = RemoteLinkManager(
        context = application,
        configRepository = core.remoteConfigRepository,
        logBus = core.logBus,
        scope = core.appScope,
        appVersion = BuildConfig.VERSION_NAME,
        capabilitiesProvider = {
            val ready = control.controllerManager.readyModes.value
            control.controllerManager.capabilitiesByMode()
                .filterKeys { it in ready }
                .values
                .flatten()
                .map { it.name }
                .distinct()
                .sorted()
        },
        backendsProvider = {
            control.controllerManager.readyModes.value.map { it.name }.sorted()
        },
        allowInsecure = BuildConfig.DEBUG,
    )

    val fileService = RemoteFileService(
        context = application,
        scriptStorage = core.scriptStorageRepository,
        shellApi = runtime.deviceApiBundle.shellApi,
        grantsProvider = { core.remoteConfigRepository.current().grants },
        sendBinary = { bytes -> linkManager.sendBinary(bytes) },
        notifySink = { event -> linkManager.sendEvent(event) },
        scope = core.appScope,
    )

    val streamService = RemoteStreamService(
        bundle = runtime.deviceApiBundle,
        sendBinary = { bytes -> linkManager.sendBinary(bytes) },
        scope = core.appScope,
    )

    val settingsService = RemoteSettingsService(
        backup = mcp.configBackupManager,
        grantsProvider = { core.remoteConfigRepository.current().grants },
        confirmations = confirmationManager,
        mcpConfigRepository = mcp.configRepository,
        unlockRepository = core.unlockSettingsRepository,
        logFileStore = core.logFileStore,
        logBus = core.logBus,
        restartMcp = {
            runCatching {
                val config = mcp.configRepository.current()
                if (config.enabled && config.isConfigured) {
                    McpServerService.restart(application)
                } else {
                    McpServerService.stop(application)
                }
            }
        },
        disconnectRemote = {
            // 先让本次响应写回，再断开连接；否则服务器只能看到超时。
            core.appScope.launch {
                delay(250)
                linkManager.stop()
            }
        },
    )

    val dispatcher = RemoteDispatcher(
        bundle = runtime.deviceApiBundle,
        controllers = control.controllerManager,
        configRepository = core.remoteConfigRepository,
        catalog = toolRegistry,
        operations = operations,
        audit = auditLog,
        scriptRepository = core.scriptRepository,
        executionManager = runtime.scriptExecutionManager,
        runHistory = core.runHistoryRepository,
        logFileStore = core.logFileStore,
        virtualScreen = control.virtualScreenManager,
        settings = settingsService,
        confirmations = confirmationManager,
        files = fileService,
        streams = streamService,
        deviceQueue = core.deviceOperationQueue,
        scope = core.appScope,
        eventSink = { event -> linkManager.sendEvent(event) },
    )

    init {
        linkManager.attachDispatcher(dispatcher)
    }

    private fun remoteMcpConfig(
        core: CoreContainer,
        mcp: McpContainer,
    ): McpConfig {
        val config = core.remoteConfigRepository.current()
        return McpConfig(
            enabled = true,
            // 不使用 MCP 令牌；这里只需要一个非空值让工具目录通过 isConfigured 检查。
            token = "remote-control",
            allowShell = RemoteGrant.SHELL in config.grants,
            allowScripts = RemoteGrant.SCRIPTS in config.grants,
            allowUnlock = RemoteGrant.UNLOCK in config.grants,
            allowRecording = false,
            autoUnlock = false,
            // 高危 Shell 属于风险设置：只有 settings.dangerous 才放行，已由 ShellGuard 兜底。
            allowDangerousShell = RemoteGrant.SETTINGS_DANGEROUS in config.grants,
            blockedPackages = mcp.configRepository.current().blockedPackages,
        )
    }
}
