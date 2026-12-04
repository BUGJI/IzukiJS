package com.benton.izukijs.ui.remote

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.benton.izukijs.R
import com.benton.izukijs.remote.RemoteGrant

@Composable
fun remoteGrantLabel(grant: RemoteGrant): String = stringResource(
    when (grant) {
        RemoteGrant.OBSERVE -> R.string.remote_grant_observe
        RemoteGrant.INPUT -> R.string.remote_grant_input
        RemoteGrant.APP -> R.string.remote_grant_app
        RemoteGrant.APP_DANGEROUS -> R.string.remote_grant_app_dangerous
        RemoteGrant.SCRIPTS -> R.string.remote_grant_scripts
        RemoteGrant.SHELL -> R.string.remote_grant_shell
        RemoteGrant.STREAM -> R.string.remote_grant_stream
        RemoteGrant.FILES_READ -> R.string.remote_grant_files_read
        RemoteGrant.FILES_WRITE -> R.string.remote_grant_files_write
        RemoteGrant.FILES_ROOT -> R.string.remote_grant_files_root
        RemoteGrant.SETTINGS -> R.string.remote_grant_settings
        RemoteGrant.SETTINGS_DANGEROUS -> R.string.remote_grant_settings_dangerous
        RemoteGrant.UNLOCK -> R.string.remote_grant_unlock
        RemoteGrant.POWER -> R.string.remote_grant_power
        RemoteGrant.POWER_DANGEROUS -> R.string.remote_grant_power_dangerous
    },
)

/** 授权列表分组；顺序即 UI 展示顺序，分组需覆盖全部 [RemoteGrant]。 */
data class RemoteGrantGroup(val titleRes: Int, val grants: List<RemoteGrant>)

val remoteGrantGroups: List<RemoteGrantGroup> = listOf(
    RemoteGrantGroup(
        R.string.remote_grant_group_observe,
        listOf(RemoteGrant.OBSERVE, RemoteGrant.STREAM),
    ),
    RemoteGrantGroup(
        R.string.remote_grant_group_input_app,
        listOf(RemoteGrant.INPUT, RemoteGrant.APP, RemoteGrant.APP_DANGEROUS),
    ),
    RemoteGrantGroup(
        R.string.remote_grant_group_files,
        listOf(RemoteGrant.FILES_READ, RemoteGrant.FILES_WRITE, RemoteGrant.FILES_ROOT),
    ),
    RemoteGrantGroup(
        R.string.remote_grant_group_scripts,
        listOf(RemoteGrant.SCRIPTS, RemoteGrant.SHELL),
    ),
    RemoteGrantGroup(
        R.string.remote_grant_group_system,
        listOf(
            RemoteGrant.SETTINGS,
            RemoteGrant.SETTINGS_DANGEROUS,
            RemoteGrant.UNLOCK,
            RemoteGrant.POWER,
            RemoteGrant.POWER_DANGEROUS,
        ),
    ),
)
