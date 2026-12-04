package com.benton.izukijs.ui.remote

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.benton.izukijs.BuildConfig
import com.benton.izukijs.R
import com.benton.izukijs.core.fileProviderAuthority
import com.benton.izukijs.core.permission.LocalNetworkPermission
import com.benton.izukijs.remote.RemoteConfig
import com.benton.izukijs.remote.RemoteEnrollClient
import com.benton.izukijs.remote.RemoteGrant
import com.benton.izukijs.remote.RemoteProvisioning
import com.benton.izukijs.remote.RemoteProvisioningCodec
import com.benton.izukijs.remote.RemoteServerDiscovery
import com.benton.izukijs.ui.common.ActionButtons
import com.benton.izukijs.ui.common.SectionCard
import com.benton.izukijs.ui.common.SecretField
import com.benton.izukijs.ui.common.StatusRow
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 配对与导入。
 *
 * 支持三种入口：
 * 1. 粘贴 JSON / `IZUKI1:` 压缩串 / `izukijs://pair` 链接；
 * 2. 扫码（相机拍二维码，MLKit 解码）；
 * 3. 局域网 mDNS 发现控制器地址，再填 enroll 令牌。
 *
 * 二维码里如果带 `full` 或高危 grant，仍会逐条列出并要求勾选确认。
 */
@Composable
fun RemoteProvisioningSection(
    config: RemoteConfig,
    onApply: (RemoteConfig) -> Unit,
    onServerUrl: (String) -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val enrollClient = remember { RemoteEnrollClient() }

    var pasteOpen by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<RemoteProvisioning?>(null) }
    var acknowledged by remember { mutableStateOf(false) }
    var enrolling by remember { mutableStateOf(false) }
    var enrollToken by remember { mutableStateOf("") }

    val discovery = remember { RemoteServerDiscovery(context) }
    val discovered by discovery.servers.collectAsStateWithLifecycle()
    var discovering by remember { mutableStateOf(false) }
    // 已配置时默认收起配对区，让状态与授权留在首屏；未配置时默认展开引导配对。
    var expanded by remember(config.isConfigured) { mutableStateOf(!config.isConfigured) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            discovering = discovery.start()
            if (!discovering) onMessage(resources.getString(R.string.remote_provision_discovery_failed))
        } else {
            onMessage(resources.getString(R.string.remote_provision_local_network))
        }
    }

    DisposableEffect(Unit) {
        onDispose { discovery.stop() }
    }

    fun handleRaw(raw: String) {
        when (val result = RemoteProvisioningCodec.decode(raw)) {
            is RemoteProvisioningCodec.Result.Ok -> {
                val value = result.provisioning
                if (value.deviceSecret.isNotBlank() && value.deviceId.isBlank()) {
                    onMessage(resources.getString(R.string.remote_provision_invalid, "预发密钥缺少 device_id"))
                    return
                }
                pending = value
                acknowledged = false
            }

            is RemoteProvisioningCodec.Result.Error ->
                onMessage(resources.getString(R.string.remote_provision_invalid, result.message))
        }
    }

    fun applyProvisioning(value: RemoteProvisioning) {
        if (value.deviceSecret.isNotBlank()) {
            onApply(
                RemoteConfig(
                    enabled = true,
                    serverUrl = value.serverUrl,
                    deviceId = value.deviceId,
                    deviceSecret = value.deviceSecret,
                    grants = value.effectiveGrants,
                    resumeToken = "",
                ),
            )
            enrollToken = ""
            onMessage(resources.getString(R.string.remote_provision_applied))
            return
        }
        scope.launch {
            enrolling = true
            val result = enrollClient.enroll(
                provisioning = value,
                appVersion = BuildConfig.VERSION_NAME,
                androidSdk = Build.VERSION.SDK_INT,
                model = Build.MODEL.orEmpty(),
            )
            enrolling = false
            when (result) {
                is RemoteEnrollClient.Result.Success -> {
                    onApply(
                        RemoteConfig(
                            enabled = true,
                            serverUrl = result.serverUrl,
                            deviceId = result.deviceId,
                            deviceSecret = result.deviceSecret,
                            grants = value.effectiveGrants,
                            resumeToken = "",
                        ),
                    )
                    enrollToken = ""
                    onMessage(resources.getString(R.string.remote_provision_applied))
                }

                is RemoteEnrollClient.Result.Error ->
                    onMessage(resources.getString(R.string.remote_provision_enroll_failed, result.message))
            }
        }
    }

    var pendingScanFile by remember { mutableStateOf<File?>(null) }
    val scanLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { success ->
        val file = pendingScanFile
        pendingScanFile = null
        if (!success || file == null) {
            file?.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val uri = FileProvider.getUriForFile(context, fileProviderAuthority(context), file)
            val raw = decodeQrCode(context, uri)
            file.delete()
            if (raw.isNullOrBlank()) {
                onMessage(resources.getString(R.string.remote_provision_no_qr))
            } else {
                handleRaw(raw)
            }
        }
    }

    fun startScan() {
        runCatching {
            val dir = File(context.cacheDir, "captures").apply { mkdirs() }
            val file = File.createTempFile("pair_", ".jpg", dir)
            pendingScanFile = file
            val uri = FileProvider.getUriForFile(context, fileProviderAuthority(context), file)
            scanLauncher.launch(uri)
        }.onFailure {
            pendingScanFile?.delete()
            pendingScanFile = null
            onMessage(resources.getString(R.string.remote_provision_scan_failed))
        }
    }

    fun startDiscovery() {
        if (!discovery.isLocalNetworkGranted() && LocalNetworkPermission.isRequired()) {
            permissionLauncher.launch(LocalNetworkPermission.permission)
            return
        }
        discovering = discovery.start()
        if (!discovering) {
            onMessage(resources.getString(R.string.remote_provision_discovery_failed))
        }
    }

    fun stopDiscovery() {
        discovery.stop()
        discovering = false
    }

    SectionCard(
        title = stringResource(R.string.remote_provision_title),
        trailing = {
            TextButton(onClick = {
                // 折叠时一并停止局域网发现，避免不可见的后台搜索。
                if (expanded) stopDiscovery()
                expanded = !expanded
            }) {
                Text(
                    stringResource(
                        if (expanded) R.string.common_collapse else R.string.common_expand,
                    ),
                )
            }
        },
    ) {
        if (expanded) {
            Text(
                stringResource(R.string.remote_provision_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            ActionButtons {
                Button(onClick = {
                    val clipboard =
                        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    pasteText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    pasteOpen = true
                }) {
                    Text(stringResource(R.string.remote_provision_paste))
                }
                OutlinedButton(onClick = { startScan() }) {
                    Text(stringResource(R.string.remote_provision_scan))
                }
                OutlinedButton(onClick = {
                    if (discovering) stopDiscovery() else startDiscovery()
                }) {
                    Text(
                        stringResource(
                            if (discovering) {
                                R.string.remote_provision_stop_discovery
                            } else {
                                R.string.remote_provision_discover
                            },
                        ),
                    )
                }
            }
            if (discovering) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.remote_provision_discovering),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            discovered.forEach { server ->
                OutlinedButton(
                    onClick = {
                        onServerUrl(server.url)
                        stopDiscovery()
                    },
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    Column {
                        Text(server.name)
                        Text(
                            server.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // 服务器地址只在「连接」卡片维护，这里只展示配对将使用哪个地址，避免两处输入互相覆盖。
            StatusRow(
                label = stringResource(R.string.remote_provision_server_hint),
                value = config.serverUrl.ifBlank { "—" },
            )
            Text(
                stringResource(R.string.remote_provision_server_uses_connection),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SecretField(
                label = stringResource(R.string.remote_provision_enroll_token),
                value = enrollToken,
            ) { value -> enrollToken = value }
            Spacer(Modifier.height(4.dp))
            ActionButtons {
                Button(
                    enabled = config.serverUrl.isNotBlank() &&
                        enrollToken.isNotBlank() &&
                        !enrolling,
                    onClick = {
                        applyProvisioning(
                            RemoteProvisioning(
                                serverUrl = config.serverUrl,
                                enrollToken = enrollToken,
                                grants = config.grants,
                            ),
                        )
                    },
                ) {
                    if (enrolling) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = LocalContentColor.current,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(
                        stringResource(
                            if (enrolling) {
                                R.string.remote_provision_enrolling
                            } else {
                                R.string.remote_provision_enroll_start
                            },
                        ),
                    )
                }
            }
        } else {
            Text(
                stringResource(R.string.remote_provision_collapsed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (pasteOpen) {
        AlertDialog(
            onDismissRequest = { pasteOpen = false },
            title = { Text(stringResource(R.string.remote_provision_paste_title)) },
            text = {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it },
                    minLines = 4,
                    maxLines = 10,
                    placeholder = { Text(stringResource(R.string.remote_provision_paste_hint)) },
                    modifier = Modifier.padding(top = 4.dp),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = pasteText.isNotBlank(),
                    onClick = {
                        pasteOpen = false
                        handleRaw(pasteText)
                    },
                ) { Text(stringResource(R.string.remote_provision_import)) }
            },
            dismissButton = {
                TextButton(onClick = { pasteOpen = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    val provisioning = pending
    if (provisioning != null) {
        val dangerous = provisioning.effectiveGrants
            .filter { it.dangerous }
            .sortedBy { it.ordinal }
        val needAck = dangerous.isNotEmpty() || provisioning.hasLongTermSecret
        AlertDialog(
            onDismissRequest = {
                pending = null
                acknowledged = false
            },
            title = { Text(stringResource(R.string.remote_provision_confirm_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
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
                    onClick = {
                        pending = null
                        acknowledged = false
                        applyProvisioning(provisioning)
                    },
                ) { Text(stringResource(R.string.remote_provision_apply)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pending = null
                        acknowledged = false
                    },
                ) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

private suspend fun decodeQrCode(context: Context, uri: Uri): String? {
    val image = runCatching { InputImage.fromFilePath(context, uri) }.getOrNull() ?: return null
    val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build(),
    )
    return try {
        suspendCancellableCoroutine { continuation ->
            scanner.process(image)
                .addOnSuccessListener { barcodes ->
                    if (continuation.isActive) {
                        continuation.resume(barcodes.firstNotNullOfOrNull { it.rawValue })
                    }
                }
                .addOnFailureListener {
                    if (continuation.isActive) continuation.resume(null)
                }
        }
    } finally {
        scanner.close()
    }
}
