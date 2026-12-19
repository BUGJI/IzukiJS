package com.benton.izukijs.runtime

import android.content.Context
import android.content.SharedPreferences
import com.benton.izukijs.core.prefs.PrefsStateStore
import kotlinx.coroutines.flow.StateFlow

/**
 * 运行期开关。用于「设置」与「权限与能力」页里那些无法程序化开关、或需要在应用层再做一层
 * 显式开关的能力：
 *
 * - [keepAwake] / [wakeScreen]：脚本运行期间是否持有唤醒锁、是否顺带亮屏（WAKE_LOCK）。
 * - [appList]：是否允许脚本枚举已安装应用（QUERY_ALL_PACKAGES 是安装期权限，用它当开关）。
 * - [progressNotification]：是否允许脚本通过 `notify.progress` 更新运行通知的进度样式。
 * - [tileEnabled]：快捷磁贴是否响应点击。
 * - [scriptTimeoutMinutes]：单次脚本运行的超时分钟数，0 表示不限制。
 * - [busyPolicy]：已有脚本运行时，新启动请求的处理方式。
 * - [perfBaseline]：是否采集并定期输出性能基线（帧耗时、截图、找图找色、日志刷新等）。
 * - [floatingWindowMode]：脚本运行时日志悬浮条的显示方式。
 * - [overlayKeepVisible]：截图 / 触摸时保留悬浮窗不闪烁（截图中涂黑悬浮窗范围）；默认关闭。
 * - [volumeKeyStopEnabled] / [volumeKeyStopKey] / [volumeKeyStopGesture]：
 *   脚本运行期间用物理音量键快速停止当前脚本；默认关闭。
 */
data class RuntimeSettings(
    val keepAwake: Boolean = true,
    val wakeScreen: Boolean = false,
    val appList: Boolean = true,
    val progressNotification: Boolean = true,
    val tileEnabled: Boolean = true,
    val scriptTimeoutMinutes: Int = 0,
    val busyPolicy: RunBusyPolicy = RunBusyPolicy.REJECT,
    val perfBaseline: Boolean = false,
    val floatingWindowMode: FloatingWindowMode = FloatingWindowMode.EXPANDED,
    val overlayKeepVisible: Boolean = false,
    val volumeKeyStopEnabled: Boolean = false,
    val volumeKeyStopKey: QuickStopKey = QuickStopKey.VOLUME_DOWN,
    val volumeKeyStopGesture: QuickStopGesture = QuickStopGesture.SINGLE,
)

/** 音量键快速停止使用的物理按键。 */
enum class QuickStopKey(val key: String) {
    VOLUME_DOWN("volume_down"),
    VOLUME_UP("volume_up"),
    BOTH("both"),
    ;

    companion object {
        fun fromKey(key: String?): QuickStopKey =
            entries.firstOrNull { it.key == key } ?: VOLUME_DOWN
    }
}

/** 音量键快速停止的按压方式。 */
enum class QuickStopGesture(val key: String) {
    SINGLE("single"),
    DOUBLE("double"),
    LONG("long"),
    ;

    companion object {
        fun fromKey(key: String?): QuickStopGesture =
            entries.firstOrNull { it.key == key } ?: SINGLE
    }
}

/** 脚本运行时日志悬浮条的显示方式。 */
enum class FloatingWindowMode(val key: String) {
    OFF("off"),
    COLLAPSED("collapsed"),
    EXPANDED("expanded"),
    ;

    companion object {
        fun fromKey(key: String?): FloatingWindowMode =
            entries.firstOrNull { it.key == key } ?: EXPANDED
    }
}

/** SharedPreferences 持久化 + 内存缓存。 */
class RuntimeSettingsRepository(context: Context) : PrefsStateStore<RuntimeSettings>(
    context = context,
    prefsName = PREFS,
    defaultValue = RuntimeSettings(),
) {

    val settings: StateFlow<RuntimeSettings> get() = state

    override fun read(): RuntimeSettings = RuntimeSettings(
        keepAwake = prefs.getBoolean(KEY_KEEP_AWAKE, true),
        wakeScreen = prefs.getBoolean(KEY_WAKE_SCREEN, false),
        appList = prefs.getBoolean(KEY_APP_LIST, true),
        progressNotification = prefs.getBoolean(KEY_PROGRESS_NOTIFICATION, true),
        tileEnabled = prefs.getBoolean(KEY_TILE, true),
        scriptTimeoutMinutes = prefs.getInt(KEY_SCRIPT_TIMEOUT, 0).coerceAtLeast(0),
        busyPolicy = RunBusyPolicy.fromKey(prefs.getString(KEY_BUSY_POLICY, null)),
        perfBaseline = prefs.getBoolean(KEY_PERF_BASELINE, false),
        floatingWindowMode = FloatingWindowMode.fromKey(
            prefs.getString(KEY_FLOATING_WINDOW_MODE, null),
        ),
        overlayKeepVisible = prefs.getBoolean(KEY_OVERLAY_KEEP_VISIBLE, false),
        volumeKeyStopEnabled = prefs.getBoolean(KEY_VOLUME_KEY_STOP_ENABLED, false),
        volumeKeyStopKey = QuickStopKey.fromKey(
            prefs.getString(KEY_VOLUME_KEY_STOP_KEY, null),
        ),
        volumeKeyStopGesture = QuickStopGesture.fromKey(
            prefs.getString(KEY_VOLUME_KEY_STOP_GESTURE, null),
        ),
    )

    override fun write(editor: SharedPreferences.Editor, value: RuntimeSettings) {
        editor
            .putBoolean(KEY_KEEP_AWAKE, value.keepAwake)
            .putBoolean(KEY_WAKE_SCREEN, value.wakeScreen)
            .putBoolean(KEY_APP_LIST, value.appList)
            .putBoolean(KEY_PROGRESS_NOTIFICATION, value.progressNotification)
            .putBoolean(KEY_TILE, value.tileEnabled)
            .putInt(KEY_SCRIPT_TIMEOUT, value.scriptTimeoutMinutes)
            .putString(KEY_BUSY_POLICY, value.busyPolicy.key)
            .putBoolean(KEY_PERF_BASELINE, value.perfBaseline)
            .putString(KEY_FLOATING_WINDOW_MODE, value.floatingWindowMode.key)
            .putBoolean(KEY_OVERLAY_KEEP_VISIBLE, value.overlayKeepVisible)
            .putBoolean(KEY_VOLUME_KEY_STOP_ENABLED, value.volumeKeyStopEnabled)
            .putString(KEY_VOLUME_KEY_STOP_KEY, value.volumeKeyStopKey.key)
            .putString(KEY_VOLUME_KEY_STOP_GESTURE, value.volumeKeyStopGesture.key)
    }

    private companion object {
        const val PREFS = "izukijs_runtime"
        const val KEY_KEEP_AWAKE = "keep_awake"
        const val KEY_WAKE_SCREEN = "wake_screen"
        const val KEY_APP_LIST = "app_list"
        const val KEY_PROGRESS_NOTIFICATION = "progress_notification"
        const val KEY_TILE = "tile_enabled"
        const val KEY_SCRIPT_TIMEOUT = "script_timeout_minutes"
        const val KEY_BUSY_POLICY = "busy_policy"
        const val KEY_PERF_BASELINE = "perf_baseline"
        const val KEY_FLOATING_WINDOW_MODE = "floating_window_mode"
        const val KEY_OVERLAY_KEEP_VISIBLE = "overlay_keep_visible"
        const val KEY_VOLUME_KEY_STOP_ENABLED = "volume_key_stop_enabled"
        const val KEY_VOLUME_KEY_STOP_KEY = "volume_key_stop_key"
        const val KEY_VOLUME_KEY_STOP_GESTURE = "volume_key_stop_gesture"
    }
}
