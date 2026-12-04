package com.benton.izukijs.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.benton.izukijs.R
import com.benton.izukijs.remote.RemoteConfig
import com.benton.izukijs.remote.RemoteGrant
import com.benton.izukijs.remote.RemoteGrantGroup
import com.benton.izukijs.remote.RemoteGrantPreset
import com.benton.izukijs.ui.common.ActionButtons
import com.benton.izukijs.ui.common.ChipFlow
import com.benton.izukijs.ui.common.IzukiPageScaffold
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.PageColumn
import com.benton.izukijs.ui.common.SectionCard
import com.benton.izukijs.ui.common.SectionGap
import com.benton.izukijs.ui.common.SwitchRow
import com.benton.izukijs.ui.rememberAppContainer
import kotlinx.coroutines.launch

/**
 * 远程授权。
 *
 * 15 项能力按风险 / 用途分组，高危组默认折叠；预设仍然排在最前，批量场景可以先选预设，
 * 再用「一键全部授权」补齐。所有修改只在本机生效，服务器无法远程申请或提权。
 */
@Composable
fun RemoteGrantsScreen(onBack: () -> Unit) {
    val container = rememberAppContainer()
    val resources = LocalResources.current
    val config by container.remoteConfigRepository.config.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbarController.current
    val scope = rememberCoroutineScope()

    var pendingTarget by remember { mutableStateOf<Set<RemoteGrant>?>(null) }
    var pendingReplace by remember { mutableStateOf(true) }
    var acknowledged by remember { mutableStateOf(false) }

    fun apply(next: RemoteConfig) {
        container.remoteConfigRepository.save(next)
    }

    /**
     * [replace] 为 true 用于预设（整体替换），false 用于单个高危开关（并入现有授权）。
     * 高危项一律先弹确认框，确认后再落盘。
     */
    fun requestGrants(target: Set<RemoteGrant>, replace: Boolean) {
        val dangerous = target.filter { it.dangerous }
        if (dangerous.isEmpty()) {
            val next = container.remoteConfigRepository.current()
            apply(next.copy(grants = if (replace) target else next.grants + target))
            return
        }
        pendingTarget = target
        pendingReplace = replace
        acknowledged = false
    }

    fun confirmPendingGrants() {
        val target = pendingTarget ?: return
        val next = container.remoteConfigRepository.current()
        val grants = if (pendingReplace) target else next.grants + target
        apply(next.copy(grants = grants))
        val isFull = grants.containsAll(RemoteGrant.entries)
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
        pendingTarget = null
        acknowledged = false
    }

    fun revokeAll() {
        apply(container.remoteConfigRepository.current().copy(grants = emptySet()))
        container.logBus.info("🛡️ 远程控制：已收回全部权限")
        scope.launch { snackbar.show(resources.getString(R.string.remote_revoke_all_done)) }
    }

    val enabledCount = config.grants.size
    val dangerousCount = config.grants.count { it.dangerous }

    IzukiPageScaffold(
        title = { Text(stringResource(R.string.remote_grants_page_title)) },
        onBack = onBack,
    ) { padding ->
        PageColumn(modifier = Modifier.padding(padding).padding(16.dp)) {
            SectionCard(title = stringResource(R.string.remote_grants_title)) {
                Text(
                    stringResource(R.string.remote_grants_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                ChipFlow {
                    FilterChip(
                        selected = config.preset == RemoteGrantPreset.OBSERVE,
                        onClick = { requestGrants(RemoteGrantPreset.OBSERVE.grants, replace = true) },
                        label = { Text(stringResource(R.string.remote_preset_observe)) },
                    )
                    FilterChip(
                        selected = config.preset == RemoteGrantPreset.STANDARD,
                        onClick = {
                            requestGrants(RemoteGrantPreset.STANDARD.grants, replace = true)
                        },
                        label = { Text(stringResource(R.string.remote_preset_standard)) },
                    )
                    FilterChip(
                        selected = config.preset == RemoteGrantPreset.FULL,
                        onClick = { requestGrants(RemoteGrantPreset.FULL.grants, replace = true) },
                        label = { Text(stringResource(R.string.remote_preset_full)) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(
                        R.string.remote_grants_summary_line,
                        enabledCount,
                        RemoteGrant.entries.size,
                        dangerousCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                ActionButtons {
                    Button(onClick = {
                        requestGrants(RemoteGrantPreset.FULL.grants, replace = true)
                    }) {
                        Text(stringResource(R.string.remote_grant_all))
                    }
                    OutlinedButton(onClick = { revokeAll() }) {
                        Text(stringResource(R.string.remote_revoke_all))
                    }
                }
            }

            RemoteGrantGroup.entries.forEach { group ->
                Spacer(Modifier.height(SectionGap))
                var expanded by rememberSaveable(group.name) {
                    mutableStateOf(group in RemoteGrantGroup.DEFAULT_EXPANDED)
                }
                val groupEnabled = group.grants.count { it in config.grants }
                SectionCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded = !expanded }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                remoteGrantGroupLabel(group),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                stringResource(
                                    R.string.remote_grant_group_count,
                                    groupEnabled,
                                    group.grants.size,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            if (expanded) {
                                Icons.Filled.KeyboardArrowUp
                            } else {
                                Icons.Filled.KeyboardArrowDown
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    AnimatedVisibility(expanded) {
                        Column {
                            group.grants.forEach { grant ->
                                SwitchRow(
                                    label = remoteGrantLabel(grant),
                                    checked = grant in config.grants,
                                    description = if (grant.dangerous) {
                                        stringResource(R.string.remote_grant_dangerous_hint)
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.padding(vertical = 2.dp),
                                ) { enabled ->
                                    if (enabled) {
                                        requestGrants(setOf(grant), replace = false)
                                    } else {
                                        apply(
                                            config.copy(grants = config.grants - grant),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(SectionGap))
            Text(
                stringResource(R.string.remote_audit_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    val target = pendingTarget
    if (target != null) {
        RemoteGrantConfirmDialog(
            grants = if (pendingReplace) target else config.grants + target,
            acknowledged = acknowledged,
            onAcknowledgedChange = { acknowledged = it },
            onConfirm = { confirmPendingGrants() },
            onDismiss = {
                pendingTarget = null
                acknowledged = false
            },
        )
    }
}
