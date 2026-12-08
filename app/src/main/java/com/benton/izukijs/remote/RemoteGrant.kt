package com.benton.izukijs.remote

/**
 * 远程控制授权。
 *
 * [wireName] 必须与 `docs/REMOTE_API.md` 的 grant 名称保持一致；
 * 协议只认这些字符串，不要在 UI 或持久化层另写一套。
 */
enum class RemoteGrant(val wireName: String) {
    OBSERVE("observe"),
    INPUT("input"),
    APP("app"),
    APP_DANGEROUS("app.dangerous"),
    SCRIPTS("scripts"),
    SHELL("shell"),
    STREAM("stream"),
    FILES_READ("files.read"),
    FILES_WRITE("files.write"),
    FILES_ROOT("files.root"),
    SETTINGS("settings"),
    SETTINGS_DANGEROUS("settings.dangerous"),
    UNLOCK("unlock"),
    POWER("power"),
    POWER_DANGEROUS("power.dangerous"),
    ;

    /** 是否属于「一键全部授权」需要逐条警示的高危能力。 */
    val dangerous: Boolean get() = this in DANGEROUS

    companion object {
        /**
         * 高危能力。UI 的一键授权弹窗必须逐条列出这些项，不能只写「全部权限」。
         * `settings` 只覆盖普通配置，真正的风险项在 `settings.dangerous`。
         */
        val DANGEROUS: Set<RemoteGrant> = setOf(
            APP_DANGEROUS,
            SCRIPTS,
            SHELL,
            FILES_WRITE,
            FILES_ROOT,
            SETTINGS_DANGEROUS,
            UNLOCK,
            POWER_DANGEROUS,
        )

        fun fromWire(name: String): RemoteGrant? =
            entries.firstOrNull { it.wireName.equals(name.trim(), ignoreCase = true) }

        fun parseWireNames(raw: String): Set<RemoteGrant> =
            raw.split(',', '\n')
                .mapNotNull { fromWire(it) }
                .toSet()
    }
}

/** 设备本地预设；`FULL` 只能通过「一键全部授权」显式确认后启用。 */
enum class RemoteGrantPreset(val grants: Set<RemoteGrant>) {
    OBSERVE(setOf(RemoteGrant.OBSERVE, RemoteGrant.FILES_READ)),
    STANDARD(
        setOf(
            RemoteGrant.OBSERVE,
            RemoteGrant.INPUT,
            RemoteGrant.APP,
            RemoteGrant.STREAM,
            RemoteGrant.FILES_READ,
        ),
    ),
    FULL(RemoteGrant.entries.toSet()),
    ;

    companion object {
        fun matching(grants: Set<RemoteGrant>): RemoteGrantPreset? =
            entries.firstOrNull { it.grants == grants }
    }
}
