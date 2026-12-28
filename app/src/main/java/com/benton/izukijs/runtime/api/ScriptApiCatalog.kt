package com.benton.izukijs.runtime.api

/** 公共脚本 API 的稳定性等级（策略见 docs/SCRIPT_API.md「API 稳定性与兼容策略」）。 */
enum class ApiStability(val displayName: String) {
    /** 稳定接口：遵循语义化版本，破坏性变更需主版本演进与迁移说明。 */
    STABLE("稳定"),

    /** 实验接口：可能随版本调整参数或语义，脚本应探测能力并容忍变化。 */
    EXPERIMENTAL("实验"),

    /** 已弃用接口：仍可用但会记录弃用说明，后续主版本可能移除。 */
    DEPRECATED("已弃用"),
}

/** 公共脚本 API 的可移植性 / 可选性分类。 */
enum class ApiAvailability(val displayName: String) {
    /** 核心接口：始终暴露，不依赖 `@need`；底层仍可能受后端能力限制。 */
    CORE("核心"),

    /** 可选接口：由 `@need` 声明后在运行时暴露；后端不可用时按约定降级。 */
    OPTIONAL("可选"),

    /** 兼容接口：保留给旧脚本 / 兼容适配器，新脚本优先使用替代 API。 */
    COMPAT("兼容"),
}

/**
 * 脚本 API 的单一事实源。
 *
 * 命名空间是否注册、`@need` 能声明哪些名字、编辑器给哪些补全，都从这里派生。
 * 新增 API 时优先改这里，再补 Kotlin 桥接与 `prelude.js` 包装，避免多处手写清单漂移。
 *
 * 约定：
 * - [Kind.GLOBAL] 是挂在全局对象上的函数（`log` / `click` / `waitUntil` 等）；
 * - [Kind.NAMESPACE] 是 `ctx.addJavascriptInterface(obj, name)` 暴露的对象；
 * - 复合参数 / 返回值的底层方法统一以 `Raw` 结尾，由 `prelude.js` 包装成易用门面；
 *   `Raw` 接口同样对脚本开放，属于“低级接口”，文档中单独列出。
 */
object ScriptApiCatalog {

    enum class Kind { GLOBAL, NAMESPACE }

    data class Entry(
        val name: String,
        val kind: Kind,
        val need: String? = null,
        val suggestions: List<String> = emptyList(),
        val docHeading: String = name,
        val stability: ApiStability = ApiStability.STABLE,
        val availability: ApiAvailability =
            if (need == null) ApiAvailability.CORE else ApiAvailability.OPTIONAL,
        /** [stability] 为 [ApiStability.DEPRECATED] 时必填的弃用 / 迁移说明。 */
        val deprecationNote: String? = null,
    ) {
        val alwaysOn: Boolean get() = need == null
    }

    val globals: List<Entry> = listOf(
        Entry(
            name = "global",
            kind = Kind.GLOBAL,
            suggestions = listOf(
                "log(", "debug(", "warn(", "error(", "toast(", "sleep(",
                "waitUntil(", "waitUntilGone(", "waitForPackage(", "waitForActivity(",
                "captureScreen(", "require(", "exit(", "performance.now(",
            ),
        ),
        Entry(
            name = "input",
            kind = Kind.GLOBAL,
            suggestions = listOf(
                "click(", "longClick(", "swipe(", "gesture(", "press(",
                "input(", "inputWithMethod(", "inputInfo(", "back(", "home(", "recents(",
                "notifications(", "quickSettings(", "powerDialog(", "splitScreen(",
                "lockScreen(", "dismissNotifications(",
            ),
        ),
    )

    val namespaces: List<Entry> = listOf(
        Entry(
            name = "device",
            kind = Kind.NAMESPACE,
            suggestions = listOf(
                "width(", "height(", "screenWidth(", "screenHeight(", "rotation(",
                "model(", "brand(", "androidVersion(", "fontScale(", "densityDpi(", "batteryLevel(",
                "vibrate(", "cancelVibration(",
                "getMusicVolume(", "setMusicVolume(", "getMusicMaxVolume(",
                "getNotificationVolume(", "setNotificationVolume(", "getNotificationMaxVolume(",
                "getAlarmVolume(", "setAlarmVolume(", "getAlarmMaxVolume(",
                "getBrightness(", "setBrightness(", "getBrightnessMode(", "setBrightnessMode(",
            ),
        ),
        Entry(
            name = "console",
            kind = Kind.NAMESPACE,
            suggestions = listOf("log(", "info(", "debug(", "warn(", "error("),
        ),
        Entry(
            name = "permissions",
            kind = Kind.NAMESPACE,
            suggestions = listOf(
                "accessibility(", "shizuku(", "adb(", "root(", "hid(", "usbOtg(", "overlay(",
                "screenCapture(", "notifications(", "bluetooth(", "usageAccess(",
                "notificationListener(", "manageStorage(", "localNetwork(", "exactAlarm(",
                "installUnknownApps(", "appList(", "http(", "writeSettings(",
                "granted(", "all(", "has(", "canControl(", "canScreenshot(",
                "virtualScreen(", "runMode(",
            ),
        ),
        Entry(
            name = "env",
            kind = Kind.NAMESPACE,
            suggestions = listOf("get(", "has(", "mode(", "all("),
        ),
        Entry(
            name = "state",
            kind = Kind.NAMESPACE,
            suggestions = listOf("get(", "set(", "has(", "remove(", "clear(", "all("),
        ),
        Entry(
            name = "storages",
            kind = Kind.NAMESPACE,
            need = "storages",
            availability = ApiAvailability.COMPAT,
            suggestions = listOf(
                "create(", "getRaw(", "putRaw(", "removeRaw(", "containsRaw(",
                "clearRaw(", "keysRaw(",
            ),
        ),
        Entry(
            name = "dialogs",
            kind = Kind.NAMESPACE,
            need = "dialogs",
            availability = ApiAvailability.COMPAT,
            suggestions = listOf("showRaw("),
        ),
        Entry(
            name = "modules",
            kind = Kind.NAMESPACE,
            suggestions = listOf("source(", "sourceFrom(", "resolve("),
        ),
        Entry(
            name = "app",
            kind = Kind.NAMESPACE,
            need = "app",
            suggestions = listOf(
                "launch(", "openUrl(", "currentPackage(", "virtualPackage(", "mainPackage(",
                "virtualScreenActive(", "list(", "info(", "isInstalled(", "hasUsageAccess(",
                "foreground(", "lastUsed(", "usageStats(",
            ),
        ),
        Entry(
            name = "shell",
            kind = Kind.NAMESPACE,
            need = "shell",
            suggestions = listOf("available(", "isRoot(", "exec(", "execResult(", "exitCode("),
        ),
        Entry(
            name = "images",
            kind = Kind.NAMESPACE,
            need = "images",
            suggestions = listOf(
                "recognize(", "recognizeAll(", "recognizeIn(", "recognizeAllIn(", "compare(",
                "findImage(", "findAllImages(", "matchBatch(", "findColor(", "findAllColors(",
                "findColorRegions(", "findColorRegionsInRaw(", "findColorInRaw(",
                "saveTemplate(", "fingerprint(", "hammingDistance(", "frameSeq(", "available(",
            ),
        ),
        Entry(
            name = "ocr",
            kind = Kind.NAMESPACE,
            need = "ocr",
            suggestions = listOf(
                "recognize(", "recognizePath(", "recognizeBlocksJson(", "recognizeBlocks(",
                "lines(", "dedupeLines(", "find(", "findBatch(",
            ),
        ),
        Entry(
            name = "pipeline",
            kind = Kind.NAMESPACE,
            need = "pipeline",
            suggestions = listOf(
                "run(", "replay(", "validate(", "dump(", "registerRecognition(", "registerAction(",
            ),
        ),
        Entry(
            name = "record",
            kind = Kind.NAMESPACE,
            need = "record",
            suggestions = listOf("start(", "stop(", "active(", "list(", "info(", "delete(", "validate("),
        ),
        Entry(
            name = "notify",
            kind = Kind.NAMESPACE,
            need = "notify",
            suggestions = listOf(
                "available(", "status(", "list(", "latest(", "clear(", "click(", "delete(",
                "toastAvailable(", "toastStatus(", "toasts(", "latestToast(", "clearToasts(",
                "progress(", "update(", "reset(", "progressEnabled(",
            ),
        ),
        Entry(
            name = "events",
            kind = Kind.NAMESPACE,
            need = "events",
            suggestions = listOf(
                "available(", "status(", "list(", "wait(", "waitIdle(",
                "currentWindow(", "clear(",
            ),
        ),
        Entry(
            name = "sensors",
            kind = Kind.NAMESPACE,
            need = "sensors",
            suggestions = listOf(
                "registerRaw(", "pollRaw(", "unregisterRaw(", "unregisterAllRaw(", "listRaw(",
            ),
        ),
        Entry(
            name = "floaty",
            kind = Kind.NAMESPACE,
            need = "floaty",
            suggestions = listOf(
                "available(", "show(", "update(", "close(", "closeAll(",
                "actions(", "waitAction(", "status(", "keepVisibleOnCapture(",
            ),
        ),
        Entry(
            name = "push",
            kind = Kind.NAMESPACE,
            need = "push",
            suggestions = listOf("available(", "channels(", "send("),
        ),
        Entry(
            name = "fs",
            kind = Kind.NAMESPACE,
            need = "fs",
            suggestions = listOf(
                "readText(", "writeText(", "exists(", "isDirectory(", "list(", "size(",
                "mkdirs(", "delete(", "copy(", "move(", "readBase64(", "writeBase64(",
            ),
        ),
        Entry(
            name = "selector",
            kind = Kind.NAMESPACE,
            need = "selector",
            suggestions = listOf(
                "find(", "findAll(", "nth(", "exists(", "count(", "click(", "longClick(",
                "dumpRaw(", "windowsRaw(",
                "parse(", "explain(", "codegen(",
                "waitFor(", "waitGone(", "scrollIntoView(", "scrollForward(", "scrollBackward(",
                "findByText(", "findAllByText(",
                "findByTextContains(", "findByTextRegex(", "findByDesc(", "findByDescContains(",
                "findByDescRegex(", "waitForText(", "waitForTextContains(", "waitForTextRegex(",
                "waitForId(", "existsById(", "existsByText(", "existsByDesc(", "countByText(",
                "clickById(", "clickByText(", "clickByDesc(", "longClickById(", "longClickByText(",
                "longClickByDesc(", "setTextById(", "getTextById(", "getTextByText(", "boundsById(",
            ),
        ),
        Entry(
            name = "clipboard",
            kind = Kind.NAMESPACE,
            need = "clipboard",
            suggestions = listOf("get(", "set(", "clear("),
        ),
        Entry(
            name = "http",
            kind = Kind.NAMESPACE,
            need = "http",
            suggestions = listOf("request(", "get(", "post(", "postJson(", "available(", "isAllowed("),
        ),
        Entry(
            name = "ai",
            kind = Kind.NAMESPACE,
            need = "ai",
            stability = ApiStability.EXPERIMENTAL,
            suggestions = listOf("available(", "config(", "chat(", "run("),
        ),
        Entry(
            name = "virtualScreen",
            kind = Kind.NAMESPACE,
            need = "virtualscreen",
            suggestions = listOf(
                "available(", "active(", "mode(", "allowed(", "start(", "stop(",
                "launch(", "displayId(", "size(", "info(", "target(", "awaitFrame(", "capture(",
                "frameSeq(", "awaitChange(", "awaitStable(",
            ),
        ),
    )

    val all: List<Entry> = globals + namespaces

    /** `// @need` 允许声明的能力名。 */
    val needKeys: Set<String> = namespaces.mapNotNull { it.need }.toSet()

    fun findNamespace(name: String): Entry? = namespaces.firstOrNull { it.name == name }

    /** 同时查找全局函数与命名空间，供能力策略 / 桥接门控使用。 */
    fun findEntry(name: String): Entry? = all.firstOrNull { it.name == name }
}
