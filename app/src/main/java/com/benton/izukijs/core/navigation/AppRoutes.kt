package com.benton.izukijs.core.navigation

import com.benton.izukijs.core.notification.NotificationRoutes

/**
 * 深链 / 通知落点常量。
 *
 * 放在 `core` 而不是 `ui.navigation`，让 service / remote / notification 不必反向依赖 UI；
 * `ui.navigation.Routes` 复用这里的值，避免两处字面量漂移。
 */
object AppRoutes {
    const val MAIN = "main"

    const val TAB_RUN = "tab:run"
    const val TAB_SCRIPTS = "tab:scripts"
    const val TAB_LOGS = NotificationRoutes.LOGS
    const val TAB_SETTINGS = "tab:settings"

    const val SETUP = "setup"
    const val SCHEDULE = "schedule"
    const val FLOWS = "flows"
    const val HID = "hid"
    const val ADB = "adb"
    const val AI = "ai"
    const val MCP = NotificationRoutes.MCP
    const val REMOTE = "remote"
    const val VIRTUAL_SCREEN = "virtual_screen"
}
