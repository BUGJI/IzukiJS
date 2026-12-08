package com.benton.izukijs.di

import android.app.Application
import com.benton.izukijs.BuildConfig
import com.benton.izukijs.backup.ConfigBackupManager
import com.benton.izukijs.backup.ConfigSections
import com.benton.izukijs.core.permission.LocalNetworkPermission
import com.benton.izukijs.mcp.McpConfigRepository
import com.benton.izukijs.mcp.McpServerController
import com.benton.izukijs.mcp.core.McpAuditLog
import com.benton.izukijs.mcp.resources.McpDocCatalog
import com.benton.izukijs.mcp.resources.McpResources
import com.benton.izukijs.mcp.tools.McpToolRegistry
import com.benton.izukijs.service.McpServerService
import com.benton.izukijs.service.RemoteLinkService
import com.benton.izukijs.service.UserRecordingService

/**
 * MCP 服务相关的构造集中在这里。
 *
 * 只读取 [CoreContainer] / [ControlContainer] / [RuntimeContainer] 的公开依赖，
 * 不再逐个传 12 个参数，也避免反向依赖 UI 或服务实现。
 */
class McpContainer(
    private val application: Application,
    private val core: CoreContainer,
    private val control: ControlContainer,
    private val runtime: RuntimeContainer,
) {

    val configRepository = McpConfigRepository(application)

    val auditLog = McpAuditLog(application)

    /**
     * 配置备份 / 导入 / 重置的唯一注册表。
     *
     * 放在这里而不是 AppContainer：MCP 与远程控制都要在配置变更后重启 / 停止服务，
     * 由同一个容器持有可避免 AppContainer 与 RemoteContainer 各建一份 sections 漂移。
     */
    val configBackupManager = ConfigBackupManager(
        sections = ConfigSections.all(
            ai = core.aiConfigRepository,
            ocr = core.ocrConfigRepository,
            controller = core.controllerSettingsRepository,
            capture = core.captureSettingsRepository,
            log = core.logSettingsRepository,
            http = core.httpSettingsRepository,
            editor = core.editorSettingsRepository,
            appearance = core.appearanceRepository,
            update = core.updateSettingsRepository,
            globalEnv = core.globalEnvRepository,
            virtualScreen = core.virtualScreenSettingsRepository,
            notification = core.notificationSettingsRepository,
            runtime = core.runtimeSettingsRepository,
            language = core.languageRepository,
            developer = core.developerSettingsRepository,
            mcp = configRepository,
            tile = core.tileSettingsRepository,
            remote = core.remoteConfigRepository,
        ),
        resetOnly = listOf(core.unlockSettingsRepository::clear),
        onApplied = {
            val mcpConfig = configRepository.current()
            runCatching {
                if (mcpConfig.enabled && mcpConfig.isConfigured) {
                    McpServerService.restart(application)
                } else {
                    McpServerService.stop(application)
                }
            }
            val remoteConfig = core.remoteConfigRepository.current()
            runCatching {
                if (remoteConfig.enabled && remoteConfig.isConfigured) {
                    RemoteLinkService.restart(application)
                } else {
                    RemoteLinkService.stop(application)
                }
            }
        },
    )

    /**
     * 仓库 docs/ 在构建期被复制到 assets/docs（见 app/build.gradle.kts），
     * 这里只负责按名字读取；索引与分页由 [McpDocCatalog] 处理。
     */
    private val docsCatalog = McpDocCatalog(
        assetNames = {
            runCatching { application.assets.list(DOCS_ASSET_DIR)?.toList() }
                .getOrNull()
                .orEmpty()
        },
        assetReader = { name ->
            runCatching {
                application.assets.open("$DOCS_ASSET_DIR/$name")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
            }.getOrNull()
        },
    )

    val serverController = McpServerController(
        context = application,
        logBus = core.logBus,
        auditLog = auditLog,
        configProvider = { configRepository.current() },
        registryFactory = { operations ->
            McpToolRegistry(
                bundle = runtime.deviceApiBundle,
                nodeTreeProvider = runtime.nodeTreeProvider,
                mainNodeTreeProvider = runtime.mainNodeTreeProvider,
                scriptRepository = core.scriptRepository,
                executionManager = runtime.scriptExecutionManager,
                operations = operations,
                logFileStore = core.logFileStore,
                configProvider = { configRepository.current() },
                virtualScreen = control.virtualScreenManager,
                screenUnlock = control.screenUnlockController,
                recordingSession = runtime.recordingSession,
                userRecordingStarter = { options ->
                    // 与设置页共用前台服务，避免 MCP 启动的录制在后台被系统回收。
                    runCatching {
                        UserRecordingService.start(
                            context = application,
                            name = options.name,
                            captureScreenshots = options.captureScreenshots,
                            sampleIntervalMs = options.sampleIntervalMs,
                            captureContext = options.captureContext,
                        )
                        true
                    }.getOrDefault(false)
                },
                userRecordingStopper = {
                    runCatching { UserRecordingService.stop(application) }
                },
                docs = docsCatalog,
            )
        },
        deviceQueue = core.deviceOperationQueue,
        resourcesFactory = {
            McpResources(
                bundle = runtime.deviceApiBundle,
                controllers = control.controllerManager,
                scriptRepository = core.scriptRepository,
                executionManager = runtime.scriptExecutionManager,
                logFileStore = core.logFileStore,
                auditLog = auditLog,
                docs = docsCatalog,
            )
        },
        serverVersion = BuildConfig.VERSION_NAME,
        localNetworkPermissionGranted = { LocalNetworkPermission.isGranted(application) },
    )

    private companion object {
        const val DOCS_ASSET_DIR = "docs"
    }
}
