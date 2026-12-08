package com.benton.izukijs.ui.settings

/**
 * 远程控制入口的可见性策略。
 *
 * 入口默认收拢到「设置 → 调试」，普通设置与搜索不再暴露；但远程已经启用时必须
 * 保留一个可管理的降级入口，否则导入备份、升级或远程被其他方式开启后，用户无法
 * 查看状态或关闭后台连接。
 */
internal object RemoteEntryVisibility {

    /** 解锁开发者选项后，入口只出现在调试页。 */
    fun showInDeveloperPage(unlocked: Boolean): Boolean = unlocked

    /** 开发者选项未解锁但远程已启用时，在设置主列表保留降级入口。 */
    fun showFallbackInSettings(unlocked: Boolean, remoteEnabled: Boolean): Boolean =
        remoteEnabled && !unlocked

    /** 搜索索引是否收录远程条目；与主列表一样，已启用时始终可搜到。 */
    fun isSearchable(unlocked: Boolean, remoteEnabled: Boolean): Boolean =
        unlocked || remoteEnabled
}
