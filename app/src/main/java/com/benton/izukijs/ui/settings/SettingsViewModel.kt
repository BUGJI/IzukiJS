package com.benton.izukijs.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.benton.izukijs.ai.AiConfig
import com.benton.izukijs.controller.ControllerSettings
import com.benton.izukijs.controller.record.RecordingEntry
import com.benton.izukijs.controller.record.RecordingIssue
import com.benton.izukijs.controller.record.RecordingReader
import com.benton.izukijs.controller.record.RecordingScriptExporter
import com.benton.izukijs.controller.record.RecordingValidation
import com.benton.izukijs.controller.record.RecordingValidator
import com.benton.izukijs.controller.usb.UsbOtgStatus
import com.benton.izukijs.data.AppearanceSettings
import com.benton.izukijs.data.EditorSettings
import com.benton.izukijs.data.UnlockSettings
import com.benton.izukijs.developer.DeveloperSettings
import com.benton.izukijs.di.AppContainer
import com.benton.izukijs.i18n.AppLanguage
import com.benton.izukijs.mcp.McpStatus
import com.benton.izukijs.mcp.core.McpConfig
import com.benton.izukijs.core.notification.NotificationSettings
import com.benton.izukijs.core.notification.NotifyChannel
import com.benton.izukijs.notification.NotifyReport
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import com.benton.izukijs.model.ScriptInfo
import com.benton.izukijs.data.ScriptStorageSettings
import com.benton.izukijs.data.ScriptStorageSwitchResult
import com.benton.izukijs.ocr.OcrConfig
import com.benton.izukijs.runtime.CacheImageStore
import com.benton.izukijs.runtime.LogSettings
import com.benton.izukijs.runtime.RuntimeSettings
import com.benton.izukijs.service.CaptureSettings
import com.benton.izukijs.service.UserRecordingService
import com.benton.izukijs.update.UpdateInfo
import com.benton.izukijs.update.UpdateSettings
import com.benton.izukijs.update.UpdateState
import com.benton.izukijs.virtualscreen.VirtualScreenSettings
import com.benton.izukijs.virtualscreen.VirtualScreenState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.benton.izukijs.ui.common.collectFrom
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置页的聚合状态。 */
data class SettingsUiState(
    val controllerSettings: ControllerSettings = ControllerSettings(),
    val readyModes: Set<ControlMode> = emptySet(),
    val usbOtgStatus: UsbOtgStatus = UsbOtgStatus.DISCONNECTED,
    val ocrConfig: OcrConfig = OcrConfig(),
    val captureSettings: CaptureSettings = CaptureSettings(),
    val logSettings: LogSettings = LogSettings(),
    val aiConfig: AiConfig = AiConfig(),
    val mcpStatus: McpStatus = McpStatus(),
    val mcpConfig: McpConfig = McpConfig(),
    val language: AppLanguage = AppLanguage.SYSTEM,
    val appearance: AppearanceSettings = AppearanceSettings(),
    val updateSettings: UpdateSettings = UpdateSettings(),
    val updateState: UpdateState = UpdateState.Idle,
    val updateAvailableInfo: UpdateInfo? = null,
    val updateLastCheckedAt: Long? = null,
    val globalEnv: Map<String, String> = emptyMap(),
    val virtualScreenSettings: VirtualScreenSettings = VirtualScreenSettings(),
    val virtualScreenState: VirtualScreenState = VirtualScreenState.Idle,
    val unlockSettings: UnlockSettings = UnlockSettings(),
    val runtimeSettings: RuntimeSettings = RuntimeSettings(),
    val notificationSettings: NotificationSettings = NotificationSettings(),
    val editorSettings: EditorSettings = EditorSettings(),
    val developerSettings: DeveloperSettings = DeveloperSettings(),
    val scriptStorage: ScriptStorageSettings = ScriptStorageSettings(),
    val scriptRunning: Boolean = false,
    val recordingActive: Boolean = false,
    val recordingKind: String = "script",
    val recordingInputSource: String = "",
    val recordingIssue: RecordingIssue? = null,
    val screenCaptureActive: Boolean = false,
)

/**
 * 设置页的状态持有者：聚合各配置仓库与控制器状态，并集中保存动作。
 *
 * 设置标签与所有二级页共享 Activity 作用域的同一实例，避免每个页面各订阅一遍配置。
 */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        container.controllerSettingsRepository.settings.collectInto { state, value ->
            state.copy(controllerSettings = value)
        }
        container.controllerManager.effectiveReadyModes.collectInto { state, value ->
            state.copy(readyModes = value)
        }
        container.control.usbOtg.status.collectInto { state, value ->
            state.copy(usbOtgStatus = value)
        }
        container.ocrConfigRepository.config.collectInto { state, value ->
            state.copy(ocrConfig = value)
        }
        container.captureSettingsRepository.settings.collectInto { state, value ->
            state.copy(captureSettings = value)
        }
        container.logSettingsRepository.settings.collectInto { state, value ->
            state.copy(logSettings = value)
        }
        container.aiConfigRepository.config.collectInto { state, value ->
            state.copy(aiConfig = value)
        }
        container.mcpServerController.status.collectInto { state, value ->
            state.copy(mcpStatus = value)
        }
        container.mcpConfigRepository.config.collectInto { state, value ->
            state.copy(mcpConfig = value)
        }
        container.languageRepository.language.collectInto { state, value ->
            state.copy(language = value)
        }
        container.appearanceRepository.settings.collectInto { state, value ->
            state.copy(appearance = value)
        }
        container.updateSettingsRepository.settings.collectInto { state, value ->
            state.copy(updateSettings = value)
        }
        container.updateManager.state.collectInto { state, value ->
            state.copy(updateState = value)
        }
        container.updateManager.availableInfo.collectInto { state, value ->
            state.copy(updateAvailableInfo = value)
        }
        container.updateManager.lastCheckedAt.collectInto { state, value ->
            state.copy(updateLastCheckedAt = value)
        }
        container.globalEnvRepository.values.collectInto { state, value ->
            state.copy(globalEnv = value)
        }
        container.virtualScreenSettingsRepository.settings.collectInto { state, value ->
            state.copy(virtualScreenSettings = value)
        }
        container.virtualScreenManager.state.collectInto { state, value ->
            state.copy(virtualScreenState = value)
        }
        container.unlockSettingsRepository.settings.collectInto { state, value ->
            state.copy(unlockSettings = value)
        }
        container.runtimeSettingsRepository.settings.collectInto { state, value ->
            state.copy(runtimeSettings = value)
        }
        container.notificationSettingsRepository.settings.collectInto { state, value ->
            state.copy(notificationSettings = value)
        }
        container.editorSettingsRepository.settings.collectInto { state, value ->
            state.copy(editorSettings = value)
        }
        container.developerSettingsRepository.settings.collectInto { state, value ->
            state.copy(developerSettings = value)
        }
        container.scriptStorageRepository.settings.collectInto { state, value ->
            state.copy(scriptStorage = value)
        }
        container.scriptExecutionManager.running.collectInto { state, value ->
            state.copy(scriptRunning = value)
        }
        container.recordingSession.active.collectInto { state, value ->
            state.copy(recordingActive = value)
        }
        container.recordingSession.activeKind.collectInto { state, value ->
            state.copy(recordingKind = value)
        }
        container.recordingSession.inputSource.collectInto { state, value ->
            state.copy(recordingInputSource = value)
        }
        container.recordingSession.issue.collectInto { state, value ->
            state.copy(recordingIssue = value)
        }
        container.screenCapture.active.collectInto { state, value ->
            state.copy(screenCaptureActive = value)
        }
    }

    fun saveAppearance(value: AppearanceSettings) = container.appearanceRepository.save(value)

    fun saveController(value: ControllerSettings) = container.controllerSettingsRepository.save(value)

    fun setUsbOtgClick(enabled: Boolean) {
        val repository = container.controllerSettingsRepository
        saveController(repository.current().copy(usbOtgClick = enabled))
    }

    fun saveOcr(value: OcrConfig) = container.ocrConfigRepository.save(value)

    fun saveCapture(value: CaptureSettings) = container.captureSettingsRepository.save(value)

    fun saveVirtualScreen(value: VirtualScreenSettings) =
        container.virtualScreenSettingsRepository.save(value)

    fun saveUnlock(value: UnlockSettings) = container.unlockSettingsRepository.save(value)

    /** 基于仓库最新值做局部更新，避免页面快照覆盖刚提交的 PIN 等字段。 */
    fun updateUnlock(transform: (UnlockSettings) -> UnlockSettings) {
        val repository = container.unlockSettingsRepository
        repository.save(transform(repository.current()))
    }

    fun setUnlockPin(pin: String) = container.unlockSettingsRepository.setPin(pin)

    fun clearUnlockPattern() = container.unlockSettingsRepository.setPattern(null)

    fun saveRuntimeSettings(value: RuntimeSettings) = container.runtimeSettingsRepository.save(value)

    fun saveNotificationSettings(value: NotificationSettings) =
        container.notificationSettingsRepository.save(value)

    suspend fun sendNotificationTest(channelId: String): NotifyReport = withContext(Dispatchers.IO) {
        container.notificationDispatcher.sendTest(channelId)
    }

    suspend fun sendNotificationTest(channel: NotifyChannel): NotifyReport =
        withContext(Dispatchers.IO) {
            container.notificationDispatcher.sendTest(channel)
        }

    fun notificationChannel(id: String): NotifyChannel? =
        container.notificationSettingsRepository.channel(id)

    fun saveLanguage(value: AppLanguage) = container.languageRepository.save(value)

    fun saveEditorSettings(value: EditorSettings) = container.editorSettingsRepository.save(value)

    fun currentScriptStorageRoot(): File = container.scriptStorageRepository.root()

    /** 运行中拒绝切换，避免编辑器 / 订阅 / 定时任务在切换瞬间拿到不同目录。 */
    suspend fun switchScriptStorage(
        newRootPath: String?,
        copyExisting: Boolean,
    ): ScriptStorageSwitchResult = withContext(Dispatchers.IO) {
        // 运行状态在仓库的文件锁内复核，避免检查后立刻有新脚本启动。
        container.scriptRepository.switchStorageRoot(
            newRootPath = newRootPath,
            copyExisting = copyExisting,
            isRunning = { container.scriptExecutionManager.running.value },
        )
    }

    fun saveDeveloperSettings(value: DeveloperSettings) =
        container.developerSettingsRepository.save(value)

    fun setDeveloperUnlocked(unlocked: Boolean) {
        val current = container.developerSettingsRepository.current()
        container.developerSettingsRepository.save(current.copy(unlocked = unlocked))
    }

    /** 恢复参数默认值，但保留当前解锁状态，避免页面入口突然消失。 */
    fun resetDeveloperSettings() {
        val unlocked = container.developerSettingsRepository.current().unlocked
        container.developerSettingsRepository.save(DeveloperSettings(unlocked = unlocked))
    }

    fun saveLogSettings(value: LogSettings) = container.logSettingsRepository.save(value)

    fun saveUpdateSettings(value: UpdateSettings) = container.updateSettingsRepository.save(value)

    fun checkForUpdates() = container.updateManager.checkManually()

    fun downloadAndInstallUpdate() = container.updateManager.downloadAndInstall()

    fun openUpdateOnGitHub() = container.updateManager.openOnGitHub()

    fun installDownloadedUpdate() = container.updateManager.installDownloaded()

    fun cancelUpdateDownload() = container.updateManager.cancelDownload()

    fun retryUpdate() = container.updateManager.retry()

    fun openInstallPermissionSettings() = container.updateManager.openInstallPermissionSettings()

    fun retryInstallAfterPermission() = container.updateManager.retryInstallAfterPermission()

    suspend fun logFileSizeBytes(): Long =
        withContext(Dispatchers.IO) { container.logFileStore.sizeBytes() }

    suspend fun exportLogs(file: File): Boolean =
        withContext(Dispatchers.IO) { container.logFileStore.exportTo(file) }

    suspend fun trimLogs() = withContext(Dispatchers.IO) { container.logFileStore.trim() }

    suspend fun clearLogs() = withContext(Dispatchers.IO) {
        container.logBus.clear()
        container.logFileStore.clear()
    }

    suspend fun cacheImageStats(): CacheImageStore.Stats =
        withContext(Dispatchers.IO) { container.cacheImageStore.stats() }

    suspend fun clearCacheImages(): CacheImageStore.Stats =
        withContext(Dispatchers.IO) {
            val stats = container.cacheImageStore.clear()
            if (stats.count > 0) {
                container.logBus.info("清理缓存图片 ${stats.count} 个（${stats.bytes} bytes）")
            }
            stats
        }

    suspend fun loadRecordings(): List<RecordingEntry> =
        withContext(Dispatchers.IO) { container.recordingSession.store.entries() }

    suspend fun loadRecording(id: String): RecordingReader? =
        withContext(Dispatchers.IO) { container.recordingSession.store.load(id) }

    suspend fun validateRecording(id: String): RecordingValidation? = withContext(Dispatchers.IO) {
        val reader = container.recordingSession.store.load(id) ?: return@withContext null
        try {
            RecordingValidator.validate(reader)
        } finally {
            reader.clearFrameCache()
        }
    }

    suspend fun createScriptFromRecording(id: String, name: String): ScriptInfo? =
        withContext(Dispatchers.IO) {
            val reader = container.recordingSession.store.load(id) ?: return@withContext null
            try {
                container.scriptRepository.create(name, RecordingScriptExporter.build(reader))
            } finally {
                reader.clearFrameCache()
            }
        }

    fun currentRecordingId(): String? = container.recordingSession.currentRecordingId()

    fun isUserRecording(): Boolean = container.recordingSession.isUserRecording()

    fun canCaptureUserInput(): Boolean = container.recordingSession.canCaptureUserInput()

    fun clearRecordingIssue() = container.recordingSession.clearIssue()

    fun isScreenCaptureActive(): Boolean = container.screenCapture.isActive

    fun startUserRecording(
        name: String,
        captureScreenshots: Boolean,
        sampleIntervalMs: Long,
        captureContext: Boolean,
    ) {
        runCatching {
            UserRecordingService.start(
                context = container.application,
                name = name.trim().ifBlank { "user-recording" },
                captureScreenshots = captureScreenshots,
                sampleIntervalMs = sampleIntervalMs,
                captureContext = captureContext,
            )
        }.onFailure {
            container.recordingSession.reportIssue(RecordingIssue.START_FAILED)
        }
    }

    fun stopUserRecording() {
        runCatching {
            UserRecordingService.stop(container.application)
        }.onFailure {
            container.recordingSession.reportIssue(RecordingIssue.STOP_FAILED)
        }
    }

    suspend fun renameRecording(id: String, name: String): Boolean = withContext(Dispatchers.IO) {
        // 进行中的录制由 RecordingWriter 持续重写 meta.json，重命名会被覆盖，直接拒绝。
        if (id == container.recordingSession.currentRecordingId()) {
            false
        } else {
            container.recordingSession.store.rename(id, name)
        }
    }

    suspend fun deleteRecording(id: String): Boolean = withContext(Dispatchers.IO) {
        if (id == container.recordingSession.currentRecordingId()) {
            false
        } else {
            container.recordingSession.store.delete(id)
        }
    }

    suspend fun clearRecordings(): Int = withContext(Dispatchers.IO) {
        if (container.recordingSession.isRecording()) {
            -1
        } else {
            container.recordingSession.store.deleteAll()
        }
    }

    suspend fun exportConfig(file: File): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            file.writeText(container.configBackupManager.exportJson())
            true
        }.getOrDefault(false)
    }

    suspend fun importConfig(json: String) = withContext(Dispatchers.IO) {
        container.configBackupManager.importJson(json)
    }

    suspend fun resetConfig() = withContext(Dispatchers.IO) {
        container.configBackupManager.resetAll()
    }

    fun capabilitiesByMode(): Map<ControlMode, Set<Capability>> =
        container.controllerManager.capabilitiesByMode()

    fun controllerMode(capability: Capability): ControlMode? =
        container.controllerManager.controllerFor(capability)?.mode

    fun virtualScreenAvailable(): Boolean = container.virtualScreenManager.available()

    private fun <T> Flow<T>.collectInto(update: (SettingsUiState, T) -> SettingsUiState) {
        _uiState.collectFrom(viewModelScope, this, update)
    }
}
