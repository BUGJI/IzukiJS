# 测试指南

项目以 **JVM 单元测试**为主，设备相关能力通过少量 instrumentation 测试和手动矩阵验证。
本文说明测试分层、常用写法、现有覆盖范围与回归方式。

## 测试分层

| 层 | 位置 | 运行环境 | 适合测什么 |
|---|---|---|---|
| JVM 单元测试 | `app/src/test/java/` | 本机 JVM，无 Android 运行时 | 解析器、协议、状态机、纯函数、JSON / 文本处理、录制回放 |
| Instrumentation | `app/src/androidTest/java/` | 真机 / 模拟器 | 需要 `Context`、系统服务、Binder 的集成验证；目前仅少量原型 |
| 旧脚本兼容 CLI | `tools/autojs-compat/test/` | Node.js | 兼容性分析、`autojs6-core.js` 门面、项目导入；与 `CompatSignalCorpusTest` 共享 `corpus/signals.json` |
| 手动矩阵 | 真机 | 多版本 / 多后端 | 无障碍、Shizuku、无线调试、Root、HID、虚拟屏、PiP、权限流程 |
| 性能基线 | 真机 | 见 [PERF.md](PERF.md) | 帧耗时、截图 / 找图 / OCR 热路径、日志与悬浮窗开销 |

原则：**能做成纯函数的，不要依赖 Android 框架**。`PipelineRunner`、`RecordingReplay`、
`CronExpression`、`EnvText`、`AdbShellProtocol` 等都是这样保持可测的。

## 运行命令

```bash
# 全部 JVM 单元测试
./gradlew testDebugUnitTest

# 单个类
./gradlew testDebugUnitTest --tests "com.benton.izukijs.pipeline.PipelineRunnerTest"

# 单个方法
./gradlew testDebugUnitTest --tests "com.benton.izukijs.pipeline.PipelineRunnerTest.runsEntryAndFollowsNext"

# Lint
./gradlew lintDebug

# 构建
./gradlew assembleDebug

# 旧脚本兼容 CLI 与 JS 门面自检
npm --prefix tools/autojs-compat test
```

Windows 使用 `gradlew.bat`。测试报告在 `app/build/reports/tests/testDebugUnitTest/index.html`。

Instrumentation 测试需要连接设备：

```bash
./gradlew connectedDebugAndroidTest
```

`AdbPrototypeTest` 是手动原型，需要配对参数，按类注释中的 `adb shell am instrument` 命令运行。

## 现有覆盖范围

`app/src/test/java/` 下约 104 个测试文件（不含 `testing/` 下的共享替身），主要覆盖：

| 模块 | 示例 |
|---|---|
| pipeline | `PipelineParserTest`、`PipelineValidatorTest`、`PipelineRunnerTest`、`PipelineDumperTest`、`ReplayPipelineActionsTest` |
| 录制 | `RecordingStoreTest`、`RecordingReplayTest`、`RecordingScriptExporterTest`、`RecordingSuppressionTest`、`RecordingUserActionTest`、`RecordTypesTest` |
| 控制协议 / 能力协商 | `ControllerManagerTest`、`BackendConformanceTest`、`HidProtocolTest`、`HidProtocolGestureTest`、`AdbShellProtocolTest`、`NodeCriteriaMatchTest`、`ScreenAnimationProbeTest`、`ImeStateProbeTest` |
| 触摸 / 解锁轨迹 | `TouchStreamParserTest`、`UnlockGestureCodecTest`、`TouchCoordMapperTest`、`MultiTouchParserTest` |
| 脚本编辑器 | `EditorTextOpsTest`、`ApiSuggestionsTest`、`EditorHistoryTest`、`EditorPersistQueueTest`、`ScriptHistoryRepositoryTest` |
| 运行状态机 | `RunGateTest`、`JsLifecycleTest`、`RunStatusResolverTest`、`RunFailureTextTest`、`UiautomatorDumpBudgetTest` |
| API 契约 / 能力闸门 | `ScriptApiCatalogTest`、`ScriptApiCompatibilityTest`、`ScriptCapabilityGateTest`、`ScriptNeedsTest` |
| QuickJS 真机中断 | `QuickJsInterruptInstrumentedTest`（`connectedDebugAndroidTest` 运行，需设备 / 模拟器） |
| MCP 协议链路 | `McpProtocolHandlerTest`、`McpHttpHandlerTest`、`McpArgumentSummarizerTest`、`McpAuditLogTest`、`McpAuditSanitizerTest`、`OperationRegistryTest` |
| 编排 / 定时链路 | `FlowRunnerTest`、`FlowPlannerTest`、`ScheduleRunnerTest`、`TriggerConditionsTest`、`CronExpressionTest` |
| 运行准备 | `RunPreparationTest`、`RunModeResolverTest`、`ScriptEnvSpecTest`、`EnvTextTest` |
| 日志 / 性能 / 备份 | `LogBusTest`、`MetricAccumulatorTest`、`PerfReportFormatterTest`、`ConfigBackupManagerTest` |
| 导入 / 更新 | `ScriptImporterTest`、`UpdateCheckerTest` |
| AI 探针 | `TreeProbeTest` |
| 文本 / 参数 / 时间 | `ScriptEnvSpecTest`、`EnvTextTest`、`JsJsonTest`、`TimeFormatTest` |
| 通知 / 安全 | `NotifySigningTest`、`NotifyCryptoTest`、`SecretCipherTest` |
| 视觉缓存 | `RegexCacheTest`、`RoiResolverTest`、`VisionSpecParserTest` |
| 运行时 / API | `ColorRegionAccumulatorTest`、`GestureFallbackTest`、`InputApiMainDisplayTest`、`HttpAllowlistTest`、`EventsApiTest`、`EventsOptionsTest`、`SelectorApiWithTreeTest`、`SelectorDslTest`、`SelectorExplainTest`、`HitChainTest`、`A11yEventSanitizerTest`、`AccessibilityEventStoreTest`、`ToastObserverTest` |
| OCR | `OcrGeometryTest`、`OcrLineSynthesisTest` |
| MCP | `McpConfigTest`、`HttpServerTest`、`OperationRegistryTest`、`ScriptEditEngineTest`、`ScriptTextDiffTest` |
| 通知 | `NotifyCryptoTest`、`NotifyModelsTest`、`ScriptNotificationOptionsTest` |
| 数据 / 安全 | `AtomicFileTest`、`ScriptNameResolverTest`、`ConfigBackupManagerTest`、`EnvTextTest`、`UnlockRecordingParserTest` |
| AI | `BatchRunnerTest`、`ShellGuardTest`、`ToolPolicyTest`、`EventsOptionsTest` |
| 特权 / 录制解析 | `InputEventReaderTest`、`MultiTouchParserTest`、`TouchCoordMapperTest`、`DisplayPackageResolverTest` |
| 定时 / 编排 | `CronExpressionTest`、`FlowPlannerTest` |

## 写单元测试

### 依赖

JVM 测试可用 JUnit 4、`org.json` 与 `kotlinx-coroutines-test`：

```kotlin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
```

没有 Robolectric、MockK、Truth。需要 Android 类时，优先把逻辑抽成不依赖 Android 的
纯函数，或用接口 / lambda 注入。`kotlinx-coroutines-test` 只用于需要确定性调度 /
虚拟时间的异步状态机测试，不要用它替代纯函数拆分。

共享替身放在 `app/src/test/java/com/benton/izukijs/testing/`：
`FakeDeviceController`（控制后端能力协商）、`FakeClock`（可推进时钟）、
`FakeMcpCatalog` / `FakeMcpResources` / `FakeAuditSink`（MCP 协议链路）、
`FakeScriptRunner` / `FakeScriptSource` / `FakeFlowStore` / `FakeScheduleStore`
（编排与定时链路）。新增链路测试优先复用这些替身，避免每个用例重复手写。

编排 / 定时执行器通过 `ScriptRunner`、`RunConditions`、`RunUnlocker`、`RunLogSink`
等接口注入依赖；测试用 `CoroutineScope(Dispatchers.Unconfined)` 让串行步骤同步完成，
需要验证停止 / 并发时用 `CompletableDeferred` 门控，不依赖真实 sleep。

`LogBus` 的时钟、logcat 输出、emit 协程作用域与合并窗口均可注入；测试把窗口设为 0
并使用 `Dispatchers.Unconfined`，即可同步断言缓冲区与节流行为。

### 用 Fake 替代设备

`PipelineRunnerTest` 是典型写法：runner 只依赖 `PipelineVision` / `PipelineActions`，
测试用 `FakeVision` / `FakeActions` 控制识别结果与动作记录。

```kotlin
private class FakeActions(
    private val onExecute: ((PipelineNode, Box?) -> PipelineActionResult)? = null,
) : PipelineActions {
    val executed = mutableListOf<String>()

    override fun execute(node: PipelineNode, box: Box?, resolveTarget: (TargetSpec, Box?) -> Box?): PipelineActionResult {
        executed += node.name
        return onExecute?.invoke(node, box) ?: PipelineActionResult(true)
    }

    override fun sleep(millis: Long) = Unit
    override fun isStopRequested() = false
}
```

### JSON 测试夹具

`pipeline/JsonTestUtils.kt` 提供 JSON 构造辅助；测试内也可以直接写多行 JSON 字符串，
保持输入与真实脚本一致，便于复制到 Issue。

### 时间与调度

不要依赖真实时间。`PipelineRunner` 接受 `now: () -> Long`，`ReplayClock` 可手动推进；
`CronExpression` 测试直接构造时间点。

### 录制回放

录制回放是设备行为的回归手段：

1. 在真机上用 `record.start` / MCP `recording` 录制目标流程；
2. 用 `record.validate` 检查结构；
3. 用 `pipeline.replay(recordingId, spec, entry, {strict:true})` 回放并比对动作；
4. 纯解析 / 匹配逻辑补 `RecordingReplayTest` 风格的 JVM 测试。

回放不是 UI 自动化替代品：它验证「同样的截图顺序与动作序列下，识别与决策是否一致」，
不验证真实触摸是否落到目标控件。

## 新增功能时该写什么

| 改动 | 最低测试 |
|---|---|
| 新解析器 / 协议帧 / 坐标映射 | 纯函数单元测试，覆盖正常、边界、错误输入 |
| 新 pipeline 识别 / 动作 | parser + validator + runner；可回放时补 replay |
| 新脚本 API | 参数解析、`@need` 门控、失败返回结构；必要时用纯逻辑抽出 |
| 新 MCP 工具 | schema / 参数解析 / 配置开关；`OperationRegistry` 异步语义 |
| 新控制后端 | 协议编解码单测 + 真机手动矩阵 |
| 新通知渠道 | 参数构造、签名 / 加密、过滤逻辑 |
| 修改运行状态机 | 尽量抽出可测的状态转换；真机验证停止 / 超时 / 虚拟屏销毁 |
| 修改持久化 | `AtomicFile`、导入导出、版本兼容、失败回滚 |

## 手动验证矩阵

没有条件跑全部设备时，至少覆盖与你改动相关的组合。完整的代表性设备 / Android 版本 /
后端组合、场景清单、结果模板与最小冒烟流程见 [DEVICE_MATRIX.md](DEVICE_MATRIX.md)；
下表是快速参考：

| 维度 | 建议 |
|---|---|
| Android 版本 | 28（最低）、30、33、34、37（`targetSdk`） |
| 控制后端 | 无障碍、Shizuku、无线调试、Root、HID 中至少两种 |
| 屏幕 | 竖屏 / 横屏 / 折叠或分屏（涉及坐标、截图、悬浮窗时必测） |
| 运行模式 | 前台、后台虚拟屏、PiP |
| 触发方式 | 手动、快捷磁贴、定时、编排、MCP |
| 忙时策略 | 拒绝 / 排队 / 终止；覆盖手动、磁贴、定时、编排、MCP；停止时清空排队、后到覆盖 |
| 音量键快速停止 | 无障碍开 / 关；音量加 / 减 / 任一 × 单击 / 双击 / 长按；脚本 `press()` 注入不触发；音量最小 / 最大；息屏 / 锁屏 |
| 权限 | 首次授权、已授权、撤销后重进、未授权降级 |
| 脚本目录 | 默认 / 共享存储（需全部文件访问）；切换时复制 / 不复制；同名冲突、只读目录、运行中切换 |

### 内置自检脚本

`app/src/main/assets/scripts/self_test.js` 在授权后按能力一次性回归设备信息、截图、
OCR / OpenCV、控件树、事件、通知 / Toast、悬浮窗、虚拟屏与文件读写等链路，并把
PASS / FAIL / WARN / SKIP 写入应用日志。`ROUNDS` 控制截图 / 识别重复次数，
`RESTORE=0` 可跳过恢复原前台应用；`@need` 已声明全部可选命名空间。

重点回归：

- 脚本停止 / 超时 / 异常后，前台服务、WakeLock、悬浮窗、虚拟屏是否正确清理；
- 旋转后截图、点击坐标、悬浮窗位置、HID 分辨率是否同步；
- 虚拟屏与主屏目标切换后，`click` / `ocr` / `captureScreen` 是否打到正确屏幕；
- 撤销权限后，能力协商是否回退到可用后端，而不是继续报成功；
- 切换脚本目录后，脚本列表、`require`、定时任务 / 编排 / 订阅是否仍按 id 找到脚本；
  外部修改文件后返回列表是否自动刷新，编辑器保存是否触发内容冲突提示；
- 在脚本中心分别修改两个等长中文名脚本并保存，确认菜单「版本历史」各自只列出自己的内容。
  重命名或删除其中一个后检查另一个的历史。旧版共享记录仅在单独入口显示并标明来源可能不同；
  `EditorVersionHistoryTest` 从编辑器菜单验证恢复、撤销、项目切换和备份失败保护，并检查改名失败的历史归属。
  另用内容相同的入口与子文件模拟文件移除，再重建 Compose 保存状态，验证不会把草稿写到其他文件。
  模拟项目文件读取延迟，在关闭选择器后继续输入并返回，确认新内容只保存到原文件。
  在旧内容正在留档时撤销并连续返回，验证最终内容和退出次数。返回保存期间继续输入时，新文字仍应保留在编辑区。
  核对返回确认、另存副本、恢复原文件后重试，以及文件列表过期和冲突重载失败时的编辑区内容。可在专用测试设备上执行
  `./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.benton.izukijs.ui.editor.EditorVersionHistoryTest`；
- 终止策略下旧脚本 15 秒未退出时，新脚本启动后通知、虚拟屏、前台服务与脚本录制是否归新 run
  所有；旧脚本恢复后是否按「停止」收尾且不再操作设备。

## CI 行为

`.github/workflows/android.yml` 在 push / PR 时执行：

1. `python3 scripts/check_versions.py`
2. `python3 scripts/check_docs.py`
3. `./gradlew testDebugUnitTest --stacktrace`
4. `./gradlew lintDebug --stacktrace`
5. `./gradlew assembleDebug --stacktrace`
6. 上传 lint 报告（即使失败也上传）

`app/build.gradle.kts` 中 `lint.abortOnError = true`，lint 出现 error 级问题会直接让
CI 失败（`lintDebug` 任务失败），不会静默出包；lint 报告会通过 artifact 保留，便于定位。
新增告警应及时修复，不要依赖放宽配置长期堆积。

## 排查

| 现象 | 处理 |
|---|---|
| 单元测试找不到 Android 类 | 逻辑依赖了 `android.*`；抽纯函数或改用 instrumentation |
| `org.json` 行为与设备不同 | JVM 使用 `org.json:json`，设备使用系统实现；避免依赖未定义行为 |
| 测试受时区 / 语言影响 | 固定 Locale / 时区，或只断言与它们无关的部分 |
| 回放 mismatch 太多 | 先 `record.validate`，再确认截图帧、动作顺序与 `strict` 设置 |
| CI 通过但真机失败 | 补手动矩阵；设备相关逻辑不能只靠 JVM 测试 |
