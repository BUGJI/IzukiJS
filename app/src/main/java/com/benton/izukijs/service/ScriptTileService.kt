package com.benton.izukijs.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.benton.izukijs.R
import com.benton.izukijs.di.appContainer
import com.benton.izukijs.runtime.RunTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 快捷设置磁贴：一键运行 / 停止「钉到磁贴」的固定脚本。
 *
 * 点击行为：脚本运行中 → 停止；空闲 → 运行绑定脚本。未绑定脚本或磁贴在设置页被关闭时置为不可用。
 */
class ScriptTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var observeJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        observeJob?.cancel()
        observeJob = scope.launch {
            appContainer.scriptExecutionManager.running.collect { updateTile() }
        }
    }

    override fun onStopListening() {
        observeJob?.cancel()
        observeJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val container = appContainer
        if (!container.runtimeSettingsRepository.current().tileEnabled) {
            updateTile()
            return
        }
        // 只有当前运行的正是钉选脚本时，点击才是停止；
        // 其他脚本在跑时按忙时策略再次启动，避免无条件打断别人的运行。
        val pinnedId = container.tileSettingsRepository.current()
        if (pinnedId == null) {
            updateTile()
            return
        }
        if (container.scriptExecutionManager.runningScriptId.value == pinnedId) {
            container.scriptExecutionManager.requestStop()
            updateTile()
        } else {
            // 读取脚本是磁盘 I/O，放到后台后回到主线程启动。
            scope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    runCatching {
                        val script = container.scriptRepository.find(pinnedId)
                        script?.let { it to container.scriptRepository.read(it) }
                    }.getOrNull()
                }
                if (loaded != null) {
                    container.scriptExecutionManager.run(
                        loaded.first.id,
                        loaded.first.name,
                        loaded.second,
                        trigger = RunTrigger.TILE,
                    )
                }
                updateTile()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun updateTile() {
        val container = appContainer
        val enabled = container.runtimeSettingsRepository.current().tileEnabled
        val running = container.scriptExecutionManager.running.value
        scope.launch {
            val scriptName = withContext(Dispatchers.IO) {
                runCatching {
                    container.tileSettingsRepository.current()?.let { id ->
                        container.scriptRepository.find(id)?.name
                    }
                }.getOrNull()
            }
            val tile = qsTile ?: return@launch
            tile.state = when {
                !enabled || scriptName == null -> Tile.STATE_UNAVAILABLE
                running -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            tile.label = scriptName?.let { getString(R.string.tile_script_named, it) }
                ?: getString(R.string.tile_script)
            tile.updateTile()
        }
    }
}
