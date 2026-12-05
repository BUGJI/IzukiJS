package com.benton.izukijs.ui.settings

import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.benton.izukijs.R
import com.benton.izukijs.controller.ControllerSettings
import com.benton.izukijs.controller.usb.UsbOtgManager.Companion.USB_OTG_PID
import com.benton.izukijs.controller.usb.UsbOtgManager.Companion.USB_OTG_VID
import com.benton.izukijs.controller.usb.UsbOtgStatus
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.CapabilityGroup
import com.benton.izukijs.model.ControlMode
import com.benton.izukijs.ui.common.ChipFlow
import com.benton.izukijs.ui.common.SectionCard
import com.benton.izukijs.ui.common.SectionGap
import com.benton.izukijs.ui.common.UsbOtgConnectionStatus
import com.benton.izukijs.ui.common.localizedName
import com.benton.izukijs.ui.appViewModel

@Composable
internal fun ControlSettings(onOpenSetup: () -> Unit = {}) {
    val viewModel: SettingsViewModel = appViewModel { SettingsViewModel(it) }
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val controllerSettings = ui.controllerSettings
    val readyModes = ui.readyModes

    fun saveController(new: ControllerSettings) = viewModel.saveController(new)

    val capabilitiesByMode = viewModel.capabilitiesByMode()
    val disabledModes = controllerSettings.disabledModes
    val readModes = ControlMode.entries.filter { mode ->
        mode in readyModes &&
            mode !in disabledModes &&
            capabilitiesByMode[mode].orEmpty().any { it.group == CapabilityGroup.READ }
    }
    val operateModes = ControlMode.entries.filter { mode ->
        mode in readyModes &&
            mode !in disabledModes &&
            capabilitiesByMode[mode].orEmpty().any { it.group == CapabilityGroup.OPERATE }
    }

    PriorityCard(
        title = stringResource(R.string.ctrl_read_priority_title),
        description = stringResource(R.string.ctrl_read_priority_desc),
        effective = viewModel.controllerMode(Capability.SCREENSHOT)?.localizedName(),
        availableModes = readModes,
        selectedMode = controllerSettings.readMode,
        onSelect = { saveController(controllerSettings.copy(readMode = it)) },
    )

    Spacer(Modifier.height(SectionGap))
    PriorityCard(
        title = stringResource(R.string.ctrl_operate_priority_title),
        description = stringResource(R.string.ctrl_operate_priority_desc),
        effective = viewModel.controllerMode(Capability.GESTURE)?.localizedName(),
        availableModes = operateModes,
        selectedMode = controllerSettings.operateMode,
        onSelect = { saveController(controllerSettings.copy(operateMode = it)) },
    )

    Spacer(Modifier.height(SectionGap))
    ClickRoutingCard(
        status = ui.usbOtgStatus,
        clickEnabled = controllerSettings.usbOtgClick,
        onClickEnabledChange = viewModel::setUsbOtgClick,
        onOpenSetup = onOpenSetup,
    )

    val choiceCapabilities = Capability.entries.filter { capability ->
        ControlMode.entries.count { mode ->
            mode in readyModes &&
                mode !in disabledModes &&
                capability in (capabilitiesByMode[mode] ?: emptySet())
        } >= 2
    }

    if (choiceCapabilities.isNotEmpty()) {
        Spacer(Modifier.height(SectionGap))
        SectionCard(stringResource(R.string.ctrl_cap_priority_title)) {
            Text(
                stringResource(R.string.ctrl_cap_priority_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            CapabilityPreferenceBlock(
                title = stringResource(R.string.perm_group_read),
                capabilities = choiceCapabilities.filter { it.group == CapabilityGroup.READ },
                readyModes = readyModes,
                disabledModes = disabledModes,
                capabilitiesByMode = capabilitiesByMode,
                preferences = controllerSettings.capabilityPreferences,
            ) { capability, mode ->
                saveController(
                    controllerSettings.copy(
                        capabilityPreferences = withCapabilityPreference(
                            controllerSettings.capabilityPreferences,
                            capability,
                            mode,
                        ),
                    ),
                )
            }
            CapabilityPreferenceBlock(
                title = stringResource(R.string.perm_group_operate),
                capabilities = choiceCapabilities.filter { it.group == CapabilityGroup.OPERATE },
                readyModes = readyModes,
                disabledModes = disabledModes,
                capabilitiesByMode = capabilitiesByMode,
                preferences = controllerSettings.capabilityPreferences,
            ) { capability, mode ->
                saveController(
                    controllerSettings.copy(
                        capabilityPreferences = withCapabilityPreference(
                            controllerSettings.capabilityPreferences,
                            capability,
                            mode,
                        ),
                    ),
                )
            }
        }
    }

    Spacer(Modifier.height(SectionGap))
    SectionCard(stringResource(R.string.ctrl_backends_title)) {
        Text(
            stringResource(R.string.ctrl_backends_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ControlMode.entries.forEach { mode ->
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(mode.localizedName())
                    Text(
                        stringResource(if (mode in readyModes) R.string.common_ready else R.string.common_not_ready),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = mode !in controllerSettings.disabledModes,
                    onCheckedChange = { enabled ->
                        val disabled = if (enabled) {
                            controllerSettings.disabledModes - mode
                        } else {
                            controllerSettings.disabledModes + mode
                        }
                        // 只记录停用状态，保留用户已经配置的优先级；
                        // 后端恢复后原偏好继续生效，不会因一次临时停用被永久清空。
                        saveController(controllerSettings.copy(disabledModes = disabled))
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onOpenSetup) {
            Text(stringResource(R.string.ctrl_open_permissions))
        }
    }

}

@Composable
private fun ClickRoutingCard(
    status: UsbOtgStatus,
    clickEnabled: Boolean,
    onClickEnabledChange: (Boolean) -> Unit,
    onOpenSetup: () -> Unit,
) {
    SectionCard(stringResource(R.string.ctrl_click_routing_title)) {
        ChipFlow {
            FilterChip(
                selected = !clickEnabled,
                onClick = { onClickEnabledChange(false) },
                label = { Text(stringResource(R.string.ctrl_click_routing_follow)) },
            )
            FilterChip(
                selected = clickEnabled,
                onClick = { onClickEnabledChange(true) },
                label = { Text(stringResource(R.string.ctrl_click_routing_usb_only)) },
            )
        }
        UsbOtgConnectionStatus(status)
        if (clickEnabled && status == UsbOtgStatus.READY) {
            Spacer(Modifier.height(8.dp))
            UsbOtgTouchTarget()
        }
        TextButton(onClick = onOpenSetup) {
            Text(stringResource(R.string.ctrl_usb_otg_manage))
        }
        Text(
            stringResource(R.string.ctrl_usb_otg_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun UsbOtgTouchTarget() {
    var touchCount by remember { mutableIntStateOf(0) }
    var targetSize by remember { mutableStateOf(IntSize.Zero) }
    var activeTouch by remember { mutableStateOf<Pair<Int, Long>?>(null) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.medium)
            .onSizeChanged { targetSize = it }
            .pointerInteropFilter { event ->
                val device = event.device
                val canceled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    (event.flags and MotionEvent.FLAG_CANCELED) != 0
                val validTouch = !canceled && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
                    device?.vendorId == USB_OTG_VID && device.productId == USB_OTG_PID &&
                    event.pointerCount == 1 && event.x >= 0f && event.x < targetSize.width &&
                    event.y >= 0f && event.y < targetSize.height
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        activeTouch = if (validTouch) event.deviceId to event.downTime else null
                        validTouch
                    }
                    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                        val started = activeTouch
                        val matches = validTouch && started != null &&
                            started.first == event.deviceId && started.second == event.downTime
                        if (event.actionMasked == MotionEvent.ACTION_UP && matches) touchCount++
                        if (!matches || event.actionMasked == MotionEvent.ACTION_UP) activeTouch = null
                        true
                    }
                    else -> {
                        activeTouch = null
                        true
                    }
                }
            }
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.ctrl_usb_otg_target),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
    Spacer(Modifier.height(4.dp))
    Text(
        stringResource(R.string.ctrl_usb_otg_touch_count, touchCount),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 全局优先级卡片：以 ChipFlow 呈现「自动 + 各可用后端」，并在下方标注当前实际生效的后端。
 * 仅列出该分组下已就绪的后端，避免选中用不了的后端。
 */
@Composable
private fun PriorityCard(
    title: String,
    description: String,
    effective: String?,
    availableModes: List<ControlMode>,
    selectedMode: ControlMode?,
    onSelect: (ControlMode?) -> Unit,
) {
    SectionCard(title) {
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        if (availableModes.isEmpty()) {
            Text(
                stringResource(R.string.ctrl_priority_no_backend),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@SectionCard
        }
        ChipFlow {
            FilterChip(
                selected = selectedMode == null,
                onClick = { onSelect(null) },
                label = { Text(stringResource(R.string.common_auto)) },
            )
            availableModes.forEach { mode ->
                FilterChip(
                    selected = selectedMode == mode,
                    onClick = { onSelect(mode) },
                    label = { Text(mode.localizedName()) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(
                R.string.ctrl_effective,
                effective ?: stringResource(R.string.common_none),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 单项能力的优先模式选择块。无候选能力时不渲染，便于「读取 / 操作」两段按需显隐。
 */
@Composable
private fun CapabilityPreferenceBlock(
    title: String,
    capabilities: List<Capability>,
    readyModes: Set<ControlMode>,
    disabledModes: Set<ControlMode>,
    capabilitiesByMode: Map<ControlMode, Set<Capability>>,
    preferences: Map<Capability, ControlMode>,
    onSelect: (Capability, ControlMode?) -> Unit,
) {
    if (capabilities.isEmpty()) return
    Spacer(Modifier.height(SectionGap))
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
    capabilities.forEach { capability ->
        Spacer(Modifier.height(8.dp))
        Text(capability.localizedName(), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        ChipFlow {
            FilterChip(
                selected = preferences[capability] == null,
                onClick = { onSelect(capability, null) },
                label = { Text(stringResource(R.string.ctrl_follow_global)) },
            )
            ControlMode.entries
                .filter { mode ->
                    mode in readyModes &&
                        mode !in disabledModes &&
                        capability in (capabilitiesByMode[mode] ?: emptySet())
                }
                .forEach { mode ->
                    FilterChip(
                        selected = preferences[capability] == mode,
                        onClick = { onSelect(capability, mode) },
                        label = { Text(mode.localizedName()) },
                    )
                }
        }
    }
}

/** 为某项能力设置 / 清除优先后端：mode 为空表示跟随全局。 */
private fun withCapabilityPreference(
    preferences: Map<Capability, ControlMode>,
    capability: Capability,
    mode: ControlMode?,
): Map<Capability, ControlMode> =
    if (mode == null) preferences - capability else preferences + (capability to mode)
