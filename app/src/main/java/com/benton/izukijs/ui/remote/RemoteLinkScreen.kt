package com.benton.izukijs.ui.remote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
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
import com.benton.izukijs.ui.common.ConfirmDialog
import com.benton.izukijs.ui.common.IzukiPageScaffold
import com.benton.izukijs.ui.common.LabeledField
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.PageColumn
import com.benton.izukijs.ui.common.SecretField
import com.benton.izukijs.ui.common.SectionCard
import com.benton.izukijs.ui.common.SectionGap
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
    var confirmRevoke by remember { mutableStateOf(false) }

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

    fun copyDeviceId() {
        val id = config.deviceId
        if (id.isBlank()) return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("device_id", id))
        scope.launch { snackbar.show(resources.getString(R.string.common_copied)) }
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
            Spacer(Modifier.height(SectionGap))

            SectionCard(stringResource(R.string.remote_connection_title)) {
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
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.remote_identity_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(4.dp))
                StatusRow(
                    label = stringResource(R.string.remote_device_id),
                    value = config.deviceId.ifBlank { "—" },
                    trailing = {
                        if (config.deviceId.isNotBlank()) {
                            IconButton(onClick = { copyDeviceId() }) {
                                Icon(
                                    Icons.Filled.ContentCopy,
                                    contentDescription = stringResource(R.string.common_copy),
                                )
                            }
                        }
                    },
                )
                Text(
                    stringResource(R.string.remote_identity_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // 启停统一由上方开关负责；仅在连接失败且已配置时给一个手动重试入口。
                if (status.state == RemoteLinkState.ERROR && config.isConfigured) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { startLink() }) {
                        Text(stringResource(R.string.common_retry))
                    }
                }
            }

            Spacer(Modifier.height(SectionGap))
            SectionCard(
                title = stringResource(R.string.remote_grants_title),
                trailing = {
                    Text(
                        stringResource(
                            R.string.remote_grants_count,
                            config.grants.size,
                            RemoteGrant.entries.size,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            ) {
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
                }
                Spacer(Modifier.height(8.dp))
                ActionButtons {
                    Button(onClick = { requestGrants(RemoteGrantPreset.FULL.grants) }) {
                        Text(stringResource(R.string.remote_grant_all))
                    }
                    OutlinedButton(onClick = { confirmRevoke = true }) {
                        Text(stringResource(R.string.remote_revoke_all))
                    }
                }
                Spacer(Modifier.height(8.dp))
                remoteGrantGroups.forEachIndexed { index, group ->
                    if (index > 0) Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(group.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    group.grants.forEach { grant ->
                        SwitchRow(
                            label = remoteGrantLabel(grant),
                            checked = grant in config.grants,
                            trailing = if (grant.dangerous) {
                                { GrantDangerBadge() }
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
            }

            Spacer(Modifier.height(SectionGap))
            RemoteProvisioningSection(
                config = config,
                onApply = { next ->
                    apply(next)
                    RemoteLinkService.start(context)
                },
                onServerUrl = { url ->
                    if (url != config.serverUrl) apply(config.copy(serverUrl = url))
                },
                onMessage = { message -> scope.launch { snackbar.show(message) } },
            )

            Spacer(Modifier.height(SectionGap))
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
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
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
                                remoteGrantLabel(grant),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.toggleable(
                            value = acknowledged,
                            role = Role.Checkbox,
                            onValueChange = { acknowledged = it },
                        ),
                    ) {
                        Checkbox(checked = acknowledged, onCheckedChange = null)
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

    if (confirmRevoke) {
        ConfirmDialog(
            title = stringResource(R.string.remote_revoke_all),
            message = stringResource(R.string.remote_revoke_all_confirm),
            confirmLabel = stringResource(R.string.remote_revoke_all),
            destructive = true,
            onConfirm = {
                confirmRevoke = false
                revokeAll()
            },
            onDismiss = { confirmRevoke = false },
        )
    }
}

/** 授权列表里的高危标记，替代每行重复一句风险说明。 */
@Composable
private fun GrantDangerBadge() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Text(
            stringResource(R.string.remote_grant_dangerous_badge),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
