package com.benton.izukijs.controller

import android.content.Context
import android.content.SharedPreferences
import com.benton.izukijs.core.prefs.PrefsStateStore
import com.benton.izukijs.model.Capability
import com.benton.izukijs.model.ControlMode
import kotlinx.coroutines.flow.StateFlow

/**
 * 控制后端偏好。按「读取 / 操作」两档分别设置全局优先模式，并可为单项能力单独指定，
 * 例如「读控件树走无障碍、点击走 HID」的混合模式。
 */
data class ControllerSettings(
    val readMode: ControlMode? = null,
    val operateMode: ControlMode? = null,
    val capabilityPreferences: Map<Capability, ControlMode> = emptyMap(),
    /** 被停用的后端不参与能力协商（服务连接本身不受影响）。 */
    val disabledModes: Set<ControlMode> = emptySet(),
    /** 已不用：USB 板连上即走 USB（2026-12-13 去掉「仅通过 USB HID 操作」开关）。保留字段只为兼容旧备份。 */
    val usbOtgClick: Boolean = false,
)

/** SharedPreferences 持久化 + 内存缓存，作为控制偏好的唯一数据源。 */
class ControllerSettingsRepository(context: Context) : PrefsStateStore<ControllerSettings>(
    context = context,
    prefsName = PREFS,
    defaultValue = ControllerSettings(),
) {

    val settings: StateFlow<ControllerSettings> get() = state

    override fun read(): ControllerSettings {
        // 兼容旧版本：旧的单一 preferred_mode 同时用作读取 / 操作两档的初始值。
        val legacy = prefs.getString(KEY_LEGACY_PREFERRED, null)?.toControlMode()
        val read = prefs.getString(KEY_READ, null)?.toControlMode() ?: legacy
        val operate = prefs.getString(KEY_OPERATE, null)?.toControlMode() ?: legacy
        val preferences = buildMap {
            Capability.entries.forEach { capability ->
                prefs.getString(capabilityKey(capability), null)?.toControlMode()?.let {
                    put(capability, it)
                }
            }
        }
        val disabled = prefs.getStringSet(KEY_DISABLED, emptySet())
            .orEmpty()
            .mapNotNull { name -> runCatching { ControlMode.valueOf(name) }.getOrNull() }
            .toSet()
        return ControllerSettings(
            readMode = read,
            operateMode = operate,
            capabilityPreferences = preferences,
            disabledModes = disabled,
            usbOtgClick = prefs.getBoolean(KEY_USB_OTG_CLICK, false),
        )
    }

    override fun write(editor: SharedPreferences.Editor, value: ControllerSettings) {
        if (value.readMode == null) {
            editor.remove(KEY_READ)
        } else {
            editor.putString(KEY_READ, value.readMode.name)
        }
        if (value.operateMode == null) {
            editor.remove(KEY_OPERATE)
        } else {
            editor.putString(KEY_OPERATE, value.operateMode.name)
        }
        // 旧的单一全局优先模式已被读取 / 操作两档取代，保存时清理。
        editor.remove(KEY_LEGACY_PREFERRED)
        Capability.entries.forEach { capability ->
            val key = capabilityKey(capability)
            val mode = value.capabilityPreferences[capability]
            if (mode == null) editor.remove(key) else editor.putString(key, mode.name)
        }
        editor.putStringSet(KEY_DISABLED, value.disabledModes.map { it.name }.toSet())
        editor.putBoolean(KEY_USB_OTG_CLICK, value.usbOtgClick)
    }

    private fun String.toControlMode(): ControlMode? =
        runCatching { ControlMode.valueOf(this) }.getOrNull()

    private companion object {
        const val PREFS = "izukijs_controller"
        const val KEY_LEGACY_PREFERRED = "preferred_mode"
        const val KEY_READ = "read_mode"
        const val KEY_OPERATE = "operate_mode"
        const val KEY_DISABLED = "disabled_modes"
        const val KEY_USB_OTG_CLICK = "usb_otg_click"

        fun capabilityKey(capability: Capability) = "cap_${capability.name}"
    }
}
