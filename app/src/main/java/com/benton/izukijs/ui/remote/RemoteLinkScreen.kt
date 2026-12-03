package com.benton.izukijs.ui.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.benton.izukijs.R
import com.benton.izukijs.remote.RemoteConfig
import com.benton.izukijs.remote.RemoteGrant
import com.benton.izukijs.remote.RemoteGrantPreset
import com.benton.izukijs.remote.RemoteLinkState
import com.benton.izukijs.service.RemoteLinkService
import com.benton.izukijs.ui.common.ActionButtons
import com.benton.izukijs.ui.common.ChipFlow
import com.benton.izukijs.ui.common.IzukiPageScaffold
import com.benton.izukijs.ui.common.LabeledField
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.PageColumn
import com.benton.izukijs.ui.common.SecretField
import com.benton.izukijs.ui.common.SectionCard
import com.benton.izukijs.ui.common.StatusRow
import com.benton.izukijs.ui.common.SwitchRow
import com.benton.izukijs.ui.rememberAppContainer
import kotlinx.coroutines.launch

/**
 * 远程控制设置页。
 *
 * 批量场景的核心是「快速配置 + 明确风险」：预设一键切换，全部授权需要逐条查看高危能力并勾选确认；
 * 授权本身只在本机修改，服务器无法远程提权。
 */
@Composable
fun RemoteLinkScreen(onBack: () -> Unit) {
    val container = rememberAppContainer()
    val context = LocalContext.current
    val resources = LocalResources.current
    val config by container.remoteConfigRepository.config.collectAsStateWithLifecycle()
    val status by container.remoteLinkManager.status.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbarController.current
    val scope = rememberCoroutineScope()

    var pendingGrants by remember { mutableStateOf<Set<RemoteGrant>?>(null) }
    var acknowledged by remember { mutableStateOf(false) }

    // 首次进入页面就生成稳定设备身份，避免「先填地址、后开开关」时 hello 缺 id。
    LaunchedEffect(Unit) { container.remoteConfigRepository.ensureIdentity() }

    fun apply(next: RemoteConfig) {
        container.remoteConfigRepository.save(next)
    }

    fun startLink() {
        val latest = container.remoteConfigRepository.ensureIdentity()
        if (!latest.isConfigured) {
            scope.launch { snackbar.show(resources.getString(R.string.remote_not_configured)) }
            return
        }
        if (!latest.enabled) apply(latest.copy(enabled = true))
        RemoteLinkService.start(context)
    }

    fun stopLink() {
        apply(container.remoteConfigRepository.current().copy(enabled = false))
        RemoteLinkService.stop(context)
    }

    fun requestGrants(grants: Set<RemoteGrant>) {
        val dangerous = grants.filter { it.dangerous }
        if (dangerous.isEmpty()) {
            apply(container.remoteConfigRepository.current().copy(grants = grants))
            return
        }
        pendingGrants = grants
        acknowledged = false
    }

    fun confirmPendingGrants() {
        val pending = pendingGrants ?: return
        val next = container.remoteConfigRepository.current()
        apply(next.copy(grants = next.grants + pending))
        pendingGrants = null
        acknowledged = false
        val isFull = (next.grants + pending).containsAll(RemoteGrant.entries)
        container.logBus.success(
            if (isFull) "🛡️ 远程控制：已一键授予全部权限" else "🛡️ 远程控制：已授予高危权限",
        )
        scope.launch {
            snackbar.show(
                resources.getString(
                    if (isFull) R.string.remote_grant_all_done else R.string.remote_grant_done,
                ),
            )
        }
    }

    fun revokeAll() {
        apply(container.remoteConfigRepository.current().copy(grants = emptySet()))
        container.logBus.info("🛡️ 远程控制：已收回全部权限")
        scope.launch { snackbar.show(resources.getString(R.string.remote_revoke_all_done)) }
    }

    val statusText = when (status.state) {
        RemoteLinkState.CONNECTED -> stringResource(R.string.remote_status_connected)
        RemoteLinkState.CONNECTING -> stringResource(R.string.remote_status_connecting)
        RemoteLinkState.ERROR -> stringResource(
            R.string.remote_status_error,
            status.lastError.orEmpty(),
        )

        RemoteLinkState.IDLE -> stringResource(R.string.remote_status_idle)
        RemoteLinkState.DISABLED -> stringResource(R.string.remote_status_disabled)
    }

    IzukiPageScaffold(
        title = { Text(stringResource(R.string.remote_title)) },
        onBack = onBack,
    ) { padding ->
        PageColumn(modifier = Modifier.padding(padding).padding(16.dp)) {
            Text(
                stringResource(R.string.remote_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))

            SectionCard(stringResource(R.string.remote_connection_title)) {
                SwitchRow(
                    label = stringResource(R.string.remote_enable),
                    checked = config.enabled,
                    description = stringResource(R.string.remote_enable_desc),
                ) { enabled ->
                    if (!enabled) {
                        stopLink()
                    } else {
                        startLink()
                    }
                }
                Spacer(Modifier.height(8.dp))
                LabeledField(
                    label = stringResource(R.string.remote_server_url),
                    value = config.serverUrl,
                    placeholder = "wss://control.example.com/v1/device",
                    commitOnBlur = true,
                ) { value ->
                    if (value != config.serverUrl) apply(config.copy(serverUrl = value))
                }
                Text(
                    stringResource(R.string.remote_server_url_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                SecretField(
                    label = stringResource(R.string.remote_device_secret),
                    value = config.deviceSecret,
                    commitOnBlur = true,
                ) { value ->
                    if (value != config.deviceSecret) {
                        apply(config.copy(deviceSecret = value.trim()))
                    }
                }
                Text(
                    stringResource(R.string.remote_device_secret_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.remote_manual_secret_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.remote_identity_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(4.dp))
                StatusRow(
                    label = stringResource(R.string.remote_device_id),
                    value = config.deviceId.ifBlank { "—" },
                )
                Text(
                    stringResource(R.string.remote_identity_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                StatusRow(
                    label = stringResource(R.string.remote_status_title),
                    value = statusText,
                    valueColor = if (status.state == RemoteLinkState.ERROR) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (status.serverUrl.isNotBlank()) {
                    Text(
                        status.serverUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                ActionButtons {
                    Button(
                        enabled = config.isConfigured && !status.isConnected,
                        onClick = { startLink() },
                    ) { Text(stringResource(R.string.remote_connect)) }
                    OutlinedButton(
                        enabled = config.enabled || status.isConnected,
                        onClick = { stopLink() },
                    ) { Text(stringResource(R.string.remote_disconnect)) }
                }
            }

            Spacer(Modifier.height(12.dp))
            SectionCard(stringResource(R.string.remote_grants_title)) {
                Text(
                    stringResource(R.string.remote_grants_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                ChipFlow {
                    FilterChip(
                        selected = config.preset == RemoteGrantPreset.OBSERVE,
                        onClick = { requestGrants(RemoteGrantPreset.OBSERVE.grants) },
                        label = { Text(stringResource(R.string.remote_preset_observe)) },
                    )
                    FilterChip(
                        selected = config.preset == RemoteGrantPreset.STANDARD,
                        onClick = { requestGrants(RemoteGrantPreset.STANDARD.grants) },
                        label = { Text(stringResource(R.string.remote_preset_standard)) },
                    )
                    FilterChip(
                        selected = config.preset == RemoteGrantPreset.FULL,
                        onClick = { requestGrants(RemoteGrantPreset.FULL.grants) },
                        label = { Text(stringResource(R.string.remote_preset_full)) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                ActionButtons {
                    Button(onClick = { requestGrants(RemoteGrantPreset.FULL.grants) }) {
                        Text(stringResource(R.string.remote_grant_all))
                    }
                    OutlinedButton(onClick = { revokeAll() }) {
                        Text(stringResource(R.string.remote_revoke_all))
                    }
                }
                Spacer(Modifier.height(8.dp))
                RemoteGrant.entries.forEach { grant ->
                    SwitchRow(
                        label = grantLabel(grant),
                        checked = grant in config.grants,
                        description = if (grant.dangerous) {
                            stringResource(R.string.remote_grant_dangerous_hint)
                        } else {
                            null
                        },
                    ) { enabled ->
                        val next = if (enabled) {
                            config.grants + grant
                        } else {
                            config.grants - grant
                        }
                        if (enabled && grant.dangerous) {
                            requestGrants(setOf(grant))
                        } else {
                            apply(config.copy(grants = next))
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.remote_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.remote_audit_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    val pending = pendingGrants
    if (pending != null) {
        val combined = config.grants + pending
        val dangerous = combined.filter { it.dangerous }
            .sortedBy { it.ordinal }
        val isFull = combined.containsAll(RemoteGrant.entries)
        AlertDialog(
            onDismissRequest = {
                pendingGrants = null
                acknowledged = false
            },
            title = {
                Text(
                    stringResource(
                        if (isFull) {
                            R.string.remote_grant_all_warning_title
                        } else {
                            R.string.remote_grant_dangerous_title
                        },
                    ),
                )
            },
            text = {
                Column {
                    Text(stringResource(R.string.remote_grant_all_warning))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.remote_grant_all_list_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    dangerous.forEach { grant ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("•", style = MaterialTheme.typography.bodySmall)
                            Text(
                                grantLabel(grant),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = acknowledged,
                            onCheckedChange = { acknowledged = it },
                        )
                        Text(
                            stringResource(R.string.remote_grant_all_ack),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = acknowledged,
                    onClick = { confirmPendingGrants() },
                ) { Text(stringResource(R.string.remote_grant_all_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingGrants = null
                        acknowledged = false
                    },
                ) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun grantLabel(grant: RemoteGrant): String = stringResource(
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
