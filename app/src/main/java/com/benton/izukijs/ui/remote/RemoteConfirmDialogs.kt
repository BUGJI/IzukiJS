package com.benton.izukijs.ui.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.benton.izukijs.R
import com.benton.izukijs.remote.RemoteGrant
import com.benton.izukijs.remote.RemoteProvisioning

/**
 * 授予高危能力的统一确认框。
 *
 * 全部授权与单个高危 grant 共用同一套逐条警示，避免概览 / 连接 / 授权三个页面
 * 各写一份文案后逐渐漂移。调用方负责在确认前把 [grants] 与现有授权合并好。
 */
@Composable
fun RemoteGrantConfirmDialog(
    grants: Set<RemoteGrant>,
    acknowledged: Boolean,
    onAcknowledgedChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dangerous = grants.filter { it.dangerous }.sortedBy { it.ordinal }
    val isFull = grants.containsAll(RemoteGrant.entries)
    AlertDialog(
        onDismissRequest = onDismiss,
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
                            remoteGrantLabel(grant),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = acknowledged,
                        onCheckedChange = onAcknowledgedChange,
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
                onClick = onConfirm,
            ) { Text(stringResource(R.string.remote_grant_all_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

/**
 * 配对配置确认框：除高危 grant 外，长期设备密钥也需要额外勾选确认。
 */
@Composable
fun RemoteProvisionConfirmDialog(
    provisioning: RemoteProvisioning,
    acknowledged: Boolean,
    onAcknowledgedChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dangerous = provisioning.effectiveGrants
        .filter { it.dangerous }
        .sortedBy { it.ordinal }
    val needAck = dangerous.isNotEmpty() || provisioning.hasLongTermSecret
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remote_provision_confirm_title)) },
        text = {
            Column {
                Text(
                    stringResource(
                        R.string.remote_provision_confirm_body,
                        provisioning.serverUrl,
                        provisioning.effectiveGrants
                            .sortedBy { it.ordinal }
                            .joinToString(", ") { it.wireName },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (provisioning.name.isNotBlank()) {
                    Text(provisioning.name, style = MaterialTheme.typography.bodySmall)
                }
                if (provisioning.hasLongTermSecret) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.remote_provision_long_term_secret),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (dangerous.isNotEmpty()) {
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
                }
                if (needAck) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = acknowledged,
                            onCheckedChange = onAcknowledgedChange,
                        )
                        Text(
                            stringResource(R.string.remote_provision_ack),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !needAck || acknowledged,
                onClick = onConfirm,
            ) { Text(stringResource(R.string.remote_provision_apply)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
