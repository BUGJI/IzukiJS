package com.benton.izukijs.ui.remote

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.benton.izukijs.BuildConfig
import com.benton.izukijs.R
import com.benton.izukijs.core.fileProviderAuthority
import com.benton.izukijs.core.permission.LocalNetworkPermission
import com.benton.izukijs.remote.RemoteConfig
import com.benton.izukijs.remote.RemoteEnrollClient
import com.benton.izukijs.remote.RemoteProvisioning
import com.benton.izukijs.remote.RemoteProvisioningCodec
import com.benton.izukijs.remote.RemoteProtocol
import com.benton.izukijs.remote.RemoteServerDiscovery
import com.benton.izukijs.service.RemoteLinkService
import com.benton.izukijs.ui.common.ActionButtons
import com.benton.izukijs.ui.common.IzukiPageScaffold
import com.benton.izukijs.ui.common.LabeledField
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.PageColumn
import com.benton.izukijs.ui.common.SectionCard
import com.benton.izukijs.ui.common.SectionGap
import com.benton.izukijs.ui.common.SecretField
import com.benton.izukijs.ui.common.StatusRow
import com.benton.izukijs.ui.rememberAppContainer
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 连接与配对。
 *
 * 统一承载三条入口：扫码 / 粘贴配置、局域网发现、手动 `wss` 地址 + enroll 令牌。
 * 手动设备密钥收进「高级（调试）」折叠区，避免日常页面暴露长期凭据。
 */
@Composable
fun RemoteConnectionScreen(onBack: () -> Unit) {
    val container = rememberAppContainer()
    val context = LocalContext.current
    val resources = LocalResources.current
    val config by container.remoteConfigRepository.config.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbarController.current
    val scope = rememberCoroutineScope()
    val enrollClient = remember { RemoteEnrollClient() }

    var pasteOpen by remember { mutableStateOf(false) }
    var pasteText by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<RemoteProvisioning?>(null) }
    var acknowledged by remember { mutableStateOf(false) }
    var enrolling by remember { mutableStateOf(false) }
    var enrollToken by rememberSaveable { mutableStateOf("") }
    var serverUrlDraft by rememberSaveable { mutableStateOf(config.serverUrl) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }

    // 首次进入页面确保设备身份已生成，手动密钥联调时也能看到稳定 ID。
    LaunchedEffect(Unit) { container.remoteConfigRepository.ensureIdentity() }
    LaunchedEffect(config.serverUrl) { serverUrlDraft = config.serverUrl }

    val discovery = remember { RemoteServerDiscovery(context) }
    val discovered by discovery.servers.collectAsStateWithLifecycle()
    var discovering by remember { mutableStateOf(false) }
    var discoveryAttempted by remember { mutableStateOf(false) }

    fun apply(next: RemoteConfig) {
        container.remoteConfigRepository.save(next)
    }

    /** 提示走 uiScope，页面成功回退后 snackbar 不会被页面协程取消。 */
    fun message(text: String) {
        container.uiScope.launch { snackbar.show(text) }
    }

    fun finishApplied() {
        RemoteLinkService.start(context)
        onBack()
        message(resources.getString(R.string.remote_provision_applied))
    }

    fun applyProvisioning(value: RemoteProvisioning) {
        if (!RemoteProtocol.isAllowedServerUrl(value.serverUrl, BuildConfig.DEBUG)) {
            message(resources.getString(R.string.remote_server_url_invalid))
            return
        }
        if (value.deviceSecret.isNotBlank()) {
            apply(
                RemoteConfig(
                    enabled = true,
                    serverUrl = value.serverUrl,
                    deviceId = value.deviceId,
                    deviceSecret = value.deviceSecret,
                    grants = value.effectiveGrants,
                    resumeToken = "",
                ),
            )
            finishApplied()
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
                    if (!RemoteProtocol.isAllowedServerUrl(result.serverUrl, BuildConfig.DEBUG)) {
                        message(resources.getString(R.string.remote_server_url_invalid))
                        return@launch
                    }
                    apply(
                        RemoteConfig(
                            enabled = true,
                            serverUrl = result.serverUrl,
                            deviceId = result.deviceId,
                            deviceSecret = result.deviceSecret,
                            grants = value.effectiveGrants,
                            resumeToken = "",
                        ),
                    )
                    finishApplied()
                }

                is RemoteEnrollClient.Result.Error ->
                    message(resources.getString(R.string.remote_provision_enroll_failed, result.message))
            }
        }
    }

    fun handleRaw(raw: String) {
        when (val result = RemoteProvisioningCodec.decode(raw)) {
            is RemoteProvisioningCodec.Result.Ok -> {
                val value = result.provisioning
                if (value.deviceSecret.isNotBlank() && value.deviceId.isBlank()) {
                    message(resources.getString(R.string.remote_provision_invalid, "预发密钥缺少 device_id"))
                    return
                }
                if (!RemoteProtocol.isAllowedServerUrl(value.serverUrl, BuildConfig.DEBUG)) {
                    message(resources.getString(R.string.remote_server_url_invalid))
                    return
                }
                pending = value
                acknowledged = false
            }

            is RemoteProvisioningCodec.Result.Error ->
                message(resources.getString(R.string.remote_provision_invalid, result.message))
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
                message(resources.getString(R.string.remote_provision_no_qr))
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
            message(resources.getString(R.string.remote_provision_scan_failed))
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val raw = decodeQrCode(context, uri)
            if (raw.isNullOrBlank()) {
                message(resources.getString(R.string.remote_provision_no_qr))
            } else {
                handleRaw(raw)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            discoveryAttempted = true
            discovering = discovery.start()
            if (!discovering) message(resources.getString(R.string.remote_provision_discovery_failed))
        } else {
            message(resources.getString(R.string.remote_provision_local_network))
        }
    }

    DisposableEffect(Unit) {
        onDispose { discovery.stop() }
    }

    fun startDiscovery() {
        if (!discovery.isLocalNetworkGranted() && LocalNetworkPermission.isRequired()) {
            permissionLauncher.launch(LocalNetworkPermission.permission)
            return
        }
        discoveryAttempted = true
        discovering = discovery.start()
        if (!discovering) message(resources.getString(R.string.remote_provision_discovery_failed))
    }

    fun stopDiscovery() {
        discovery.stop()
        discovering = false
    }

    IzukiPageScaffold(
        title = { Text(stringResource(R.string.remote_connection_page_title)) },
        onBack = onBack,
    ) { padding ->
        PageColumn(modifier = Modifier.padding(padding).padding(16.dp)) {
            if (config.isConfigured) {
                SectionCard(title = stringResource(R.string.remote_connection_current_title)) {
                    StatusRow(
                        label = stringResource(R.string.remote_server_url),
                        value = config.serverUrl,
                    )
                    Spacer(Modifier.height(4.dp))
                    StatusRow(
                        label = stringResource(R.string.remote_device_id),
                        value = config.deviceId.ifBlank { "—" },
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.remote_connection_current_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(SectionGap))
            }

            SectionCard(title = stringResource(R.string.remote_provision_title)) {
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
                    OutlinedButton(onClick = { galleryLauncher.launch("image/*") }) {
                        Text(stringResource(R.string.remote_provision_gallery))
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
                    // 发布版只接受 wss；mDNS 未声明 tls=1 时给出明确提示，避免点完才报错。
                    val allowed = RemoteProtocol.isAllowedServerUrl(server.url, BuildConfig.DEBUG)
                    OutlinedButton(
                        enabled = allowed,
                        onClick = {
                            serverUrlDraft = server.url
                            if (server.url != config.serverUrl) {
                                apply(config.copy(serverUrl = server.url))
                            }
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
                            if (!allowed) {
                                Text(
                                    stringResource(R.string.remote_provision_discovered_insecure),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
                if (discoveryAttempted && !discovering && discovered.isEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.remote_provision_no_discovery),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                LabeledField(
                    label = stringResource(R.string.remote_provision_server_hint),
                    value = serverUrlDraft,
                    placeholder = "wss://control.example.com/v1/device",
                    commitOnBlur = true,
                    onDraftChange = { serverUrlDraft = it },
                ) { value ->
                    serverUrlDraft = value
                    if (value.trim() != config.serverUrl) {
                        apply(config.copy(serverUrl = value))
                    }
                }
                Text(
                    stringResource(R.string.remote_server_url_desc),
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
                        enabled = serverUrlDraft.isNotBlank() &&
                            enrollToken.isNotBlank() &&
                            !enrolling,
                        onClick = {
                            val url = serverUrlDraft.trim()
                            if (!RemoteProtocol.isAllowedServerUrl(url, BuildConfig.DEBUG)) {
                                message(resources.getString(R.string.remote_server_url_invalid))
                            } else {
                                if (url != config.serverUrl) {
                                    apply(config.copy(serverUrl = url))
                                }
                                applyProvisioning(
                                    RemoteProvisioning(
                                        serverUrl = url,
                                        enrollToken = enrollToken,
                                        grants = config.grants,
                                    ),
                                )
                            }
                        },
                    ) {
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
            }

            Spacer(Modifier.height(SectionGap))
            SectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedOpen = !advancedOpen }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.remote_advanced_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (advancedOpen) {
                            Icons.Filled.KeyboardArrowUp
                        } else {
                            Icons.Filled.KeyboardArrowDown
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AnimatedVisibility(advancedOpen) {
                    Column {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.remote_manual_secret_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        StatusRow(
                            label = stringResource(R.string.remote_device_id),
                            value = config.deviceId.ifBlank { "—" },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        SecretField(
                            label = stringResource(R.string.remote_device_secret),
                            value = config.deviceSecret,
                            commitOnBlur = true,
                        ) { value ->
                            val trimmed = value.trim()
                            if (trimmed != config.deviceSecret) {
                                apply(config.copy(deviceSecret = trimmed))
                            }
                        }
                        Text(
                            stringResource(R.string.remote_device_secret_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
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
        RemoteProvisionConfirmDialog(
            provisioning = provisioning,
            acknowledged = acknowledged,
            onAcknowledgedChange = { acknowledged = it },
            onConfirm = {
                pending = null
                acknowledged = false
                applyProvisioning(provisioning)
            },
            onDismiss = {
                pending = null
                acknowledged = false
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
