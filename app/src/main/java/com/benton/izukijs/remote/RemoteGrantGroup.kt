package com.benton.izukijs.remote

/**
 * 授权页的展示分组。
 *
 * 只影响 UI 的分组顺序，不改变 `wireName`、预设或风险判定；真正的协议事实源仍是
 * [RemoteGrant]。所有分组必须覆盖 [RemoteGrant.entries] 且不重复，由单元测试保证。
 */
enum class RemoteGrantGroup(val grants: List<RemoteGrant>) {
    OBSERVE(
        listOf(
            RemoteGrant.OBSERVE,
            RemoteGrant.FILES_READ,
        ),
    ),
    INTERACT(
        listOf(
            RemoteGrant.INPUT,
            RemoteGrant.APP,
            RemoteGrant.STREAM,
        ),
    ),
    APP_SCRIPTS(
        listOf(
            RemoteGrant.APP_DANGEROUS,
            RemoteGrant.SCRIPTS,
            RemoteGrant.SHELL,
        ),
    ),
    FILES(
        listOf(
            RemoteGrant.FILES_WRITE,
            RemoteGrant.FILES_ROOT,
        ),
    ),
    SYSTEM(
        listOf(
            RemoteGrant.SETTINGS,
            RemoteGrant.SETTINGS_DANGEROUS,
        ),
    ),
    DEVICE(
        listOf(
            RemoteGrant.UNLOCK,
            RemoteGrant.POWER,
            RemoteGrant.POWER_DANGEROUS,
        ),
    ),
    ;

    companion object {
        /** 默认展开与高频修改的分组；高危组默认折叠，减少误触。 */
        val DEFAULT_EXPANDED: Set<RemoteGrantGroup> = setOf(OBSERVE, INTERACT)
    }
}
