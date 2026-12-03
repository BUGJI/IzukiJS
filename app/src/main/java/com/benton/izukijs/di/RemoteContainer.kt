package com.benton.izukijs.di

import com.benton.izukijs.BuildConfig
import com.benton.izukijs.remote.RemoteLinkManager

/**
 * 远程控制图。
 *
 * 只依赖 [CoreContainer]（配置 / 日志 / 作用域）与 [ControlContainer]（能力与后端状态），
 * 不反向依赖 UI 或 MCP。后续的 dispatcher / 文件 / 投屏实现也挂在这里，
 * 避免继续膨胀 [AppContainer] 门面。
 */
class RemoteContainer(
    core: CoreContainer,
    control: ControlContainer,
) {

    val linkManager = RemoteLinkManager(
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
}
