package com.benton.izukijs.ui.remote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.benton.izukijs.R
import com.benton.izukijs.remote.RemoteConfig
import com.benton.izukijs.remote.RemoteGrant
import com.benton.izukijs.remote.RemoteGrantPreset
import com.benton.izukijs.remote.RemoteLinkState
import com.benton.izukijs.remote.RemoteLinkStatus
import com.benton.izukijs.service.RemoteLinkService
import com.benton.izukijs.ui.common.IzukiPageScaffold
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.PageColumn
import com.benton.izukijs.ui.common.SectionCard
import com.benton.izukijs.ui.common.SectionGap
import com.benton.izukijs.ui.common.SwitchRow
import com.benton.izukijs.ui.rememberAppContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 远程控制概览。
 *
 * 这里只保留「当前状态 + 下一步入口」：连接与配对、授权各自独立成页，避免安装 / 联调 /
 * 日常维护三种场景的控件堆在同一屏。设备身份在本页只读展示，密钥不再出现在概览。
 */
@Composable
fun RemoteOverviewScreen(
    onBack: () -> Unit,
    onOpenConnection: () -> Unit,
    onOpenGrants: () -> Unit,
) {
    val container = rememberAppContainer()
    val context = LocalContext.current
    val resources = LocalResources.current
    val config by container.remoteConfigRepository.config.collectAsStateWithLifecycle()
    val status by container.remoteLinkManager.status.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbarController.current
    val scope = rememberCoroutineScope()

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

    fun copyDeviceId() {
        val id = config.deviceId.ifBlank { return }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("device_id", id))
        scope.launch { snackbar.show(resources.getString(R.string.remote_device_id_copied)) }
    }

    val statusColor: Color = when (status.state) {
        RemoteLinkState.CONNECTED -> MaterialTheme.colorScheme.primary
        RemoteLinkState.CONNECTING -> MaterialTheme.colorScheme.tertiary
        RemoteLinkState.ERROR -> MaterialTheme.colorScheme.error
        RemoteLinkState.IDLE,
        RemoteLinkState.DISABLED,
        -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val connectedForMs by produceState(
        initialValue = 0L,
        key1 = status.state,
        key2 = status.connectedAt,
    ) {
        while (status.state == RemoteLinkState.CONNECTED) {
            value = (System.currentTimeMillis() - status.connectedAt).coerceAtLeast(0L)
            delay(30_000L)
        }
    }

    val presetLabel = when (config.preset) {
        RemoteGrantPreset.OBSERVE -> stringResource(R.string.remote_preset_observe)
        RemoteGrantPreset.STANDARD -> stringResource(R.string.remote_preset_standard)
        RemoteGrantPreset.FULL -> stringResource(R.string.remote_preset_full)
        null -> stringResource(R.string.remote_preset_custom)
    }
    val grantsSummary = stringResource(
        R.string.remote_grants_summary,
        presetLabel,
        config.grants.size,
        RemoteGrant.entries.size,
        config.grants.count { it.dangerous },
    )
    val connectionSummary = if (config.isConfigured) {
        stringResource(R.string.remote_connection_summary_paired, config.serverUrl)
    } else {
        stringResource(R.string.remote_connection_summary_unpaired)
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

            SectionCard(title = stringResource(R.string.remote_status_title)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(statusColor, CircleShape),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        remoteStatusText(status),
                        style = MaterialTheme.typography.titleMedium,
                        color = statusColor,
                    )
                }
                if (status.state == RemoteLinkState.CONNECTED) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(
                            R.string.remote_connected_for,
                            connectedDurationText(connectedForMs),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val serverUrl = status.serverUrl.ifBlank { config.serverUrl }
                if (serverUrl.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        serverUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                SwitchRow(
                    label = stringResource(R.string.remote_enable),
                    checked = config.enabled,
                    description = stringResource(R.string.remote_enable_desc),
                ) { enabled ->
                    if (enabled) startLink() else stopLink()
                }
                if (config.enabled && status.state == RemoteLinkState.ERROR) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { RemoteLinkService.start(context) }) {
                        Text(stringResource(R.string.remote_retry))
                    }
                }
            }

            Spacer(Modifier.height(SectionGap))
            SectionCard {
                RemoteNavRow(
                    title = stringResource(R.string.remote_connection_page_title),
                    summary = connectionSummary,
                    onClick = onOpenConnection,
                )
                HorizontalDivider()
                RemoteNavRow(
                    title = stringResource(R.string.remote_grants_page_title),
                    summary = grantsSummary,
                    onClick = onOpenGrants,
                )
            }

            Spacer(Modifier.height(SectionGap))
            SectionCard(title = stringResource(R.string.remote_identity_title)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.remote_device_id),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = config.deviceId.isNotBlank(),
                        onClick = { copyDeviceId() },
                    ) { Text(stringResource(R.string.remote_device_id_copy)) }
                }
                Text(
                    config.deviceId.ifBlank { "—" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.remote_identity_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(SectionGap))
            var securityOpen by rememberSaveable { mutableStateOf(false) }
            SectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { securityOpen = !securityOpen }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.remote_security_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (securityOpen) {
                            Icons.Filled.KeyboardArrowUp
                        } else {
                            Icons.Filled.KeyboardArrowDown
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AnimatedVisibility(securityOpen) {
                    Column {
                        Spacer(Modifier.height(8.dp))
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
            }
        }
    }
}

@Composable
private fun remoteStatusText(status: RemoteLinkStatus): String = when (status.state) {
    RemoteLinkState.CONNECTED -> stringResource(R.string.remote_status_connected)
    RemoteLinkState.CONNECTING -> stringResource(R.string.remote_status_connecting)
    RemoteLinkState.ERROR -> stringResource(
        R.string.remote_status_error,
        status.lastError.orEmpty(),
    )

    RemoteLinkState.IDLE -> stringResource(R.string.remote_status_idle)
    RemoteLinkState.DISABLED -> stringResource(R.string.remote_status_disabled)
}

@Composable
private fun connectedDurationText(ms: Long): String {
    val minutes = (ms / 60_000L).toInt()
    val hours = minutes / 60
    val days = hours / 24
    return when {
        days > 0 -> stringResource(R.string.remote_duration_days, days, hours % 24)
        hours > 0 -> stringResource(R.string.remote_duration_hours, hours, minutes % 60)
        else -> stringResource(R.string.remote_duration_minutes, minutes)
    }
}

@Composable
private fun RemoteNavRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
