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
