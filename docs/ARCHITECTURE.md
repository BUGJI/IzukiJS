# 架构说明

本文面向需要修改代码的贡献者，说明项目的分层、包职责、关键对象与运行链路。
用户视角的功能说明见 [TOOLS.md](TOOLS.md)，脚本接口见 [SCRIPT_API.md](SCRIPT_API.md)。

## 总览

Izuki JS 是**单模块 Android 应用**（`:app`），使用 Kotlin + Jetpack Compose，运行时通过
QuickJS 执行 JavaScript 脚本。整体不是严格 Clean Architecture，而是按「UI / 执行 / 能力 /
数据」分层，关键边界用接口和 Koin 依赖图隔开：

```text
┌──────────────────────────────────────────────────────────────┐
│ ui/                     Compose 页面、导航、ViewModel          │
├──────────────────────────────────────────────────────────────┤
│ service/ schedule/ flow/ subscription/ update/               │
│   前台服务、无障碍服务、录屏、悬浮窗、定时 / 编排 / 订阅 / 更新  │
├──────────────────────────────────────────────────────────────┤
│ runtime/               脚本执行状态机、RunPreparer、JsEngine   │
│   runtime/api/         脚本 API 门面与 QuickJS 桥接             │
├──────────────────────────────────────────────────────────────┤
│ controller/            能力协商与各控制后端                     │
│ vision/ ocr/ pipeline/ 识别、OCR、声明式流水线                 │
├──────────────────────────────────────────────────────────────┤
│ virtualscreen/ privileged/  后台虚拟屏与 Shizuku UserService   │
├──────────────────────────────────────────────────────────────┤
│ ai/ mcp/ remote/ notification/  AI Agent、MCP、远程控制、通知   │
├──────────────────────────────────────────────────────────────┤
│ data/ core/ model/ security/ backup/ developer/ i18n/         │
│   仓库、日志、性能、权限、偏好、加密、备份、开发者调优          │
└──────────────────────────────────────────────────────────────┘
```

依赖方向总体向下；少数跨层协作出现在：

- `ui` 通过 `AppContainer` 拿到仓库与执行器，不直接持有 `DeviceController`；
- `service` 通过 `RunControl` 端口控制脚本，避免反向依赖 `runtime` 实现；
- `mcp` 与脚本运行时共用 `DeviceApiBundle`，保证外部 AI 与脚本操作语义一致；
- `virtualscreen` 同时依赖 `controller` 与 `privileged`，对上层暴露统一目标。

## 包职责

路径均相对 `app/src/main/java/com/benton/izukijs/`。

| 包 | 职责 | 关键类 |
|---|---|---|
| `ai/` | OpenAI 兼容客户端、无状态 Agent 循环、AI 可用工具与安全策略 | `AiAgent`、`AiClient`、`AgentTools`、`ToolPolicy`、`ShellGuard`、`AiPrompts` |
| `backup/` | 配置导出 / 导入 / 重置，按 section 注册 | `ConfigBackupManager`、`ConfigSections` |
| `controller/` | 控制抽象、能力协商、控件树 / 胶囊 / Root / HID / ADB 后端、操作录制 | `DeviceController`、`ControllerManager`、`UiautomatorDumper` |
| `controller/record/` | 脚本 / 用户操作录制、回放、标注、导出脚本 | `RecordingSession`、`RecordingStore`、`RecordingReplay` |
| `core/` | 跨模块基础设施 | `LogBus`、`PerfMetrics`、`RunControl`、`AtomicFile`、`ScriptExitException`、`HttpSettings`、`OverlayCoordinator`、`AppRoutes` |
| `data/` | 脚本仓库、历史版本、环境变量、运行历史、编辑器 / 磁贴 / 解锁偏好 | `ScriptRepository`、`ScriptHistoryRepository`、`ScriptEnvRepository` |
| `developer/` | 开发者选项与运行时阈值（超时、日志上限、录制帧数等） | `DeveloperSettings`、`DeveloperTuning` |
| `di/` | Koin 依赖图与兼容门面 | `AppContainer`、`CoreContainer`、`ControlContainer`、`RuntimeContainer`、`McpContainer`、`appModules` |
| `flow/` | 多脚本串行编排 | `FlowRunner`、`FlowPlanner`、`FlowManager` |
| `i18n/` | 中英文语言切换与 Context 包装 | `LanguagePreferences`、`LanguageRepository` |
| `mcp/` | MCP 服务生命周期、HTTP 传输、JSON-RPC、资源与工具 | `McpServerController`、`McpHttpHandler`、`McpProtocolHandler`、`McpToolRegistry` |
| `remote/` | 设备主动外连、授权预设、握手与重连状态机、远程日志 | `RemoteLinkManager`、`RemoteGrant`、`RemoteConfigRepository`、`RemoteProtocol` |
| `model/` | 纯数据模型与枚举 | `ControlMode`、`Capability`、`RunMode`、`EnvText` |
| `notification/` | 本地通知与远程推送渠道、签名、加密 | `NotificationDispatcher`、`NotifySenderRegistry`、`NotifyCrypto`、`HttpTransport` |
| `ocr/` | 本地 MLKit 与在线 OCR 路由、行聚合 | `OcrProcessor`、`LocalOcrEngine`、`OnlineOcrEngine` |
| `pipeline/` | MaaFramework 风格 Pipeline 的解析、校验、执行、回放 | `PipelineParser`、`PipelineRunner`、`DevicePipelineActions` |
| `privileged/` | Shizuku UserService、AIDL、隐藏 API、解锁 / 虚拟屏协议 | `VirtualScreenUserService`、`UnlockUserService`、`VirtualScreenServiceClient` |
| `runtime/` | 脚本执行状态机、准备阶段、QuickJS 封装、日志文件 | `ScriptExecutionManager`、`RunPreparer`、`JsEngine`、`ScriptNeeds` |
| `runtime/api/` | 挂到 QuickJS 的 API 门面与底层 `Raw` 方法 | `ScriptApiCatalog`、`ScriptApiEnvironment`、`DeviceApiBundle`、`InputApi`、`EventsApi`、`FloatyApi` |
| `schedule/` | 定时 / 间隔 / Cron / 事件触发、条件、重试、开机重注册 | `ScheduleManager`、`ScheduleRunner`、`CronExpression` |
| `security/` | Android Keystore AES-GCM 字符串加密 | `SecretCipher` |
| `service/` | 前台服务、无障碍服务、持续录屏、悬浮窗、调试叠加、快捷磁贴、事件 / Toast 缓冲 | `ScriptForegroundService`、`IzukiAccessibilityService`、`ScreenCapture`、`ScriptOverlayManager`、`AccessibilityEventStore`、`ToastObserver` |
| `subscription/` | 脚本远程订阅与定时同步 | `SubscriptionManager`、`SubscriptionSync` |
| `ui/` | Compose 页面、导航、主题、PiP、编辑器 | `IzukiNavHost`、`EditorScreen`、`SettingsScreen` |
| `update/` | GitHub Release 检查、下载、安装 | `UpdateManager`、`UpdateChecker`、`ApkInstaller` |
| `virtualscreen/` | 后台虚拟屏生命周期、帧源、输入、预览、目标切换 | `VirtualScreenManager`、`VirtualScreenSettings` |

`app/src/main/cpp/` 是 QuickJS 中断回调的 JNI 垫片；`app/src/main/assets/runtime/prelude.js`
是脚本门面层；`app/src/main/assets/scripts/` 是首次安装时释放到脚本中心的内置脚本。

## 启动与依赖组装

1. `IzukiApp` 启动 Koin（`appModules`）并注入 `AppContainer`，`AppContainer.init()` 完成一次性初始化：
   - 日志落盘、性能采集回调、开发者调优阈值；
   - 释放内置脚本；
   - 初始化 Shizuku / Root / HID / ADB 管理器，它们按就绪状态向 `ControllerManager` 注册 / 注销；
   - 启动定时、编排、订阅重注册与自动更新检查；
   - 把持久化的控制偏好实时同步到 `ControllerManager`。
2. `MainActivity` 负责 Compose 入口、主题、语言包装、PiP 和 MCP 前台服务恢复。
3. 依赖图按方向拆成五张：`CoreContainer`（作用域 / 日志 / 仓库）→ `ControlContainer`
   （控制后端 / 截图 / 解锁 / 虚拟屏）→ `RuntimeContainer`（执行 / 录制 / 定时 / 流程 / 订阅）
   → `McpContainer` / `RemoteContainer`。`AppContainer` 只保留兼容属性名，新代码优先使用
   `container.core` / `container.control` / `container.runtime` / `container.remote`。

新增全局单例时放入对应具名图：仓库与设置进 `CoreContainer`，控制能力进
`ControlContainer`，执行链路进 `RuntimeContainer`，仅 MCP 使用的进 `McpContainer`，
仅远程连接使用的进 `RemoteContainer`；`AppContainer` 不再新增字段。

## 控制抽象与能力协商

核心模型：

- `model/ControlMode.kt`：`ACCESSIBILITY` / `SHIZUKU` / `ADB` / `HID` / `USB_HID` / `ROOT`。
- `model/Capability.kt`：`GESTURE`、`ABSOLUTE_POINTER`、`RELATIVE_POINTER`、`KEY`、`TEXT`、
  `SCREENSHOT`、`NODE_TREE`、`SHELL`、`GLOBAL_ACTION`、`ROOT`，并分为 `READ` / `OPERATE` 两组。
- `controller/DeviceController.kt`：把能力拆成 `PointerController` / `GestureController` /
  `KeyController` / `TextController` / `ScreenshotController` / `NodeTreeController` /
  `ShellController`，每个方法都有安全默认值。
- `controller/ControllerManager.kt`：注册中心。上层按**能力**而不是整体后端取实现：

```kotlin
controllers.controllerFor(Capability.SCREENSHOT)
controllers.controllerFor(Capability.SHELL)
```

选择顺序：

1. `capabilityPreferences[capability]`（按能力指定）；
2. 能力的 `group` 对应的全局 `readMode` / `operateMode`；
3. 注册顺序。

过滤条件：未被 `disabledModes` 停用、`isReady()` 为真、声明包含该能力；当
`targetDisplayId != null`（虚拟屏激活）时，还要求 `supportsDisplayTarget()`，避免无障碍 / HID
把输入打到主屏。

### 控制器编排状态机

`BackendLifecycleState` 把每个后端显式表示为 `UNREGISTERED` / `NOT_READY` / `READY` /
`DISABLED`。转换由 `ControllerManager` 的显式操作驱动，全部在内部锁内递增版本号：

| 事件 | 转换 / 行为 |
|---|---|
| `register(controller)` | 同 mode 替换旧实例并排到末尾；刷新就绪集合 |
| `unregister(controller/mode)` | 幂等移除；不存在时无转换 |
| 权限 / 服务丢失（`isReady() == false`） | `refresh()` 重新发布快照；选择自动回退其它就绪后端 |
| 重新授权 / 重连（`isReady() == true`） | `refresh()` 恢复就绪；按偏好与注册顺序重新可选 |
| `setDisabledModes` | 只影响协商（`effectiveReadyModes` 与 `isDisabled`），保留注册与连接；注册连接事件可能触发 `register` 替换或不触发则重新启用后恢复可用 |
| 偏好 / `readMode` / `operateMode` / `targetDisplayId` | 下次选择按新快照生效，不修改就绪集合 |
| `shutdown()` | 清空注册并发布空就绪集合（幂等）；保留偏好配置 |

- 就绪探测（可能触发 Shizuku / HID IPC）在锁外执行；发布前校验版本号，过期的 `refresh()`
  结果被丢弃并重试，避免并发注册 / 停用时发布旧快照。
- 一次 `controllerFor` / `controllerForMain` / `diagnose` 读取一致性快照；`diagnose()`
  返回 `SelectionDiagnostics`，列出选中模式与每个被跳过后端的原因
  （`DISABLED` / `NOT_READY` / `CAPABILITY_MISSING` / `DISPLAY_TARGET_UNSUPPORTED`），
  供日志与测试解释「为什么选了 / 没选某个后端」。
- 能力模型与选择机制解耦：`Capability` 不依赖 `ControlMode`，契约见
  [CAPABILITY_CONTRACT.md](CAPABILITY_CONTRACT.md)。

后端的注册时机：

| 后端 | 注册者 | 就绪条件 |
|---|---|---|
| 无障碍 | `IzukiAccessibilityService` 连接时创建 `AccessibilityController` | 服务实例非空 |
| Shizuku | `ShizukuManager` 监听授权 / 进程状态 | 已授权且后端可用 |
| 无线调试 | `AdbManager` 监听连接状态 | 配对身份存在且连接成功 |
| Root | `RootManager` 异步探测 `su` | `su` 可用 |
| 蓝牙 HID | `HidManager` 监听 GATT 连接 | 设备已连接 |
| USB HID | `UsbBoards` 监听两种 USB 板的会话：通用 HID 固件注册 `HidController(mode = USB_HID)`，老 OTG 固件注册 `UsbOtgController` | 会话已建立且手机已出现板子的触摸设备（老 OTG 固件还要求默认竖屏主屏） |

能力矩阵、降级规则和按键 / 手势限制见 [CONTROL_MODES.md](CONTROL_MODES.md)。

## 脚本运行链路

入口可能来自：运行页、脚本中心、快捷磁贴、定时任务、编排、MCP。最终都收敛到
`runtime/ScriptExecutionManager.run()`。

```text
调用方
  └─ ScriptExecutionManager.run(scriptId, name, source, values, trigger)
       ├─ ScriptNeeds.parse(source)                 // 解析 // @need
       ├─ 忙时策略（拒绝 / 排队 / 终止）在同一把决策锁内判断
       ├─ 空闲：同步占用运行位（同一时间只有一个活动 run）
       ├─ 忙碌：拒绝，或写入单槽队列，或中断当前 run
       ├─ 后台协程 → RunPreparer.prepare(...)
       │    ├─ 解析 @env 默认值并合并全局 / 脚本 / 本次输入
       │    ├─ 决定 RunMode（前台 / 后台虚拟屏）
       │    ├─ 写运行历史、打印参数键名（不打印值）
       │    ├─ 启动 ScriptForegroundService 与日志悬浮窗
       │    └─ 返回 ScriptEnvSession / 虚拟屏设置
       └─ executeRun(...)
            ├─ 自动解锁（可选）
            ├─ WakeLock / 点亮屏幕（可选）
            ├─ 后台模式：启动虚拟屏（可读取脚本字面量分辨率）
            ├─ 预热 OpenCV / OCR
            ├─ 创建 JsEngine
            ├─ 发布引擎并处理「启动期间已请求停止」
            ├─ execute(source, timeout, needs)
            └─ finally：销毁本次虚拟屏、落运行状态、发通知、释放 WakeLock、
                        停止前台服务、重置运行标记
```

关键并发点：

- `RunGate` 仍保护 `engine` / `activeRunId` / `stopRequested` 的状态转换，避免停止请求
  丢失和 ABA 问题；旧 run 的收尾不会清掉新 run 的状态。
- `decisionLock` 是启动决策的单一入口：判断运行位、入队、出队、提升排队项与强制放弃都在
  同一把锁内完成；锁顺序固定为 `decisionLock -> RunGate` 内部锁。
- 单槽队列后到覆盖；被覆盖 / 被取消的排队项必须回调 `onFinished(false)` 与
  `onCompletion(cancelledBeforeStart=true)`，否则编排 / 定时任务会永久等待。收尾提升排队项
  时用 `replaceActive` 原子转交运行位，不在 `reset` 与 `tryStart` 之间留空窗。
- `TERMINATE` 先走 QuickJS 中断；15 秒未退出则用 `replaceActive` 原子转交运行位并启动
  新脚本。强制放弃只解除运行位，不跨线程关闭 QuickJS；旧 run 在阻塞调用返回后自行退出。
- 终止后的隔离依赖 run 归属：通知中心 `begin/update/reset/clear(runId)`、虚拟屏
  `start` 拒绝跨 run 抢占且 `stopIfOwned(runId)` 只允许启动者停止、前台服务
  `stop(runId)`、录制 `RecordApi` 的 `ownedRecordingId`。旧 run 收尾不得清理新 run 的资源。
- 用户停止与脚本 `exit()` 都置退出标志，但只有 `stopRequested` / `abandoned` 表示停止，
  因此编排不会把用户停止或强制终止当成成功继续下一步。
- 准备阶段抛异常会走 `rollbackStart`，防止 `_running` 永久卡在 `true`。

## QuickJS 与脚本 API 桥接

- `runtime/JsEngine.kt`：每个脚本一个 `QuickJS` runtime + context；安装中断回调、
  加载 `prelude.js`、执行脚本源码，并由看门狗线程处理运行超时。
- 执行生命周期由 `runtime/JsLifecycle.kt` 显式管理：
  `NEW → RUNNING → STOPPING → FINISHED → CLOSED`
  - 启动前收到停止请求时 `begin()` 返回 false，直接跳过执行；
  - 成功 / 异常 / 超时 / 停止都进入 `FINISHED`，之后的 JS→Kotlin 回调一律丢弃；
  - `close()` 幂等，清理顺序固定为：封口生命周期 → 停看门狗 → 关闭 API 环境（录制 /
    传感器 / 图片缓存）→ 卸载中断垫片 → 关闭 context → 关闭 runtime；
  - 取消发生在阻塞 native 调用中时，停止标志立即置位，native 返回后 QuickJS 在中断点
    退出，不跨线程关闭正在执行的 QuickJS。
- `runtime/QuickJsInterrupt.kt` + `cpp/izuki_quickjs_shim.cpp`：让纯计算死循环也能被停止。
  原生库不可用时退化为在 `sleep` / 等待 / 原生调用返回时停止。
- `runtime/api/ScriptApiCatalog.kt`：**脚本 API 的单一事实源**。命名空间是否注册、
  `@need` 可声明哪些名字、编辑器补全、稳定性 `stability` 与 `availability` 都从这里派生。
- `runtime/api/ScriptApiEnvironment.kt`：按本次运行创建 API 对象并绑定到 JS context。
  - 无状态 API（`DeviceApi`、`AppApi`、`ShellApi` 等）复用 `DeviceApiBundle`；
  - 有状态 API（`SelectorApi`、`PipelineApi`、`RecordApi`、`ImageApi`、`EventsApi`、`FloatyApi`）按运行创建；
  - 悬浮窗按 `runId` 归属，创建 / 更新 / 关闭统一投递主线程；脚本停止或新 run 启动时清理旧窗口；
  - `@need` 决定是否注册，绑定与每次桥接调用还经过 `ScriptCapabilityGate`
    风险分级闸门（见 [CAPABILITY_SECURITY.md](CAPABILITY_SECURITY.md)）。
- `assets/runtime/prelude.js`：把 `*Raw` 底层方法包装成好用的 JS 门面（如
  `images.findImage` 包装 `findImageRegionRaw`），并实现 `require()` 模块系统。
- `runtime/ScriptNeeds.kt`：解析 `// @need`，未知能力直接拒绝运行；可声明名字来自
  `ScriptApiCatalog.needKeys`。

新增 API 的完整步骤见 [EXTENDING.md](EXTENDING.md#新增脚本-api)。注意不要在多处手写
命名空间清单，否则容易出现「注册了但补全没有」「@need 能写但不生效」的漂移。

## 截图、识别与虚拟屏

`runtime/api/DeviceApiBundle.kt` 是脚本与 MCP 共用的设备 API 装配：

- `captureProvider(source, waitMs)`：按 `ScreenTarget` 解析到主屏或虚拟屏；
- 主屏截图优先 `ScreenCapture`（MediaProjection 持续录屏），失败才回退到控制后端；
- 截图前后经 `OverlayCoordinator` 临时隐藏悬浮层，避免把悬浮窗截进画面（开启「截图时保留
  悬浮窗」后改为按 `Listener.overlayBounds()` 在截图上涂黑悬浮层范围，触摸仅在命中悬浮层时隐藏）；
- 截图观察点 `RecordingHooks` 供录制复用一个实例。

虚拟屏：

- `virtualscreen/VirtualScreenManager.kt` 负责生命周期、帧源、目标切换、输入、预览、心跳；
- 特权侧 `privileged/VirtualScreenUserService.kt` 通过 AIDL
  `IVirtualScreenService` 在 Shizuku UserService 进程中创建 `VirtualDisplay` 并拉起应用；
  Shizuku 以 root 运行时由 `DisplayIdentity` 在建屏前把调用身份降到 shell（uid 2000），
  避免 `packageName must match the calling uid`；
- 画面采集与 PiP 预览在 App 进程内完成，特权进程只做创建 / 销毁 / 前台包名查询；
- 虚拟屏激活时 `ControllerManager.targetDisplayId` 非空，只选择支持 display 定向的后端。

识别：

- `vision/VisionEngine.kt` 统一解析 ROI、加载模板、分派 `TemplateMatch` / `ColorMatch` /
  `FeatureMatch` / `OCR` / 神经网络 / `And` / `Or`；
- `ocr/OcrProcessor.kt` 按设置路由本地 MLKit 或在线服务，在线失败回退本地；
- `pipeline/` 在识别之上提供节点图执行与录制回放，`PipelineRunner` 依赖抽象的
  `PipelineVision` / `PipelineActions`，便于纯 JVM 测试。

## MCP 服务

```text
McpServerService（前台服务保活）
  └─ McpServerController（生命周期、状态、会话表、异步操作表）
       └─ HttpServer（loopback / LAN）
            └─ McpHttpHandler（Bearer 鉴权、会话、CORS/端点）
                 └─ McpProtocolHandler（initialize / tools / resources）
                      ├─ McpToolRegistry → McpTool / AgentTools
                      └─ McpResources
```

- `McpToolRegistry` 根据 `McpConfig` 动态构建工具目录；配置变化后缓存失效。
- 设备类工具优先复用 `ai/AgentTools`，保证 AI Agent 与 MCP 的点击 / OCR / Shell 行为一致；
  MCP 额外提供截图、虚拟屏、日志、运行结果、解锁、录制、脚本、批量等工具。
- 工具在单线程设备队列执行；`synchronous = true` 的工具用于查询异步结果，避免被长任务堵死。
- 安全护栏在 `AgentTools.dispatch()` 统一处理，`batch` 内嵌动作也无法绕过。
- 协议、工具清单、客户端配置与排障见 [MCP.md](MCP.md)。

## 远程控制（主动外连）

```text
RemoteLinkService（前台服务保活）
  └─ RemoteLinkManager（状态机、退避重连、配置变更重连）
       └─ OkHttp WebSocket（wss，设备主动连出）
            ├─ hello / welcome / system.ping
            ├─ 事件通知（运行结果、日志、授权变化）
            └─ 二进制帧（投屏 / 文件，后续阶段）
```

- 设备只保存服务器地址、设备 id、加密后的 `device_secret` 与 grant；不保存设备组、任务、
  重试策略，批量编排全部在服务端。
- grant 只在 `hello` 中上报；本地授权变化后主动断线重连，确保服务器立即看到收紧 / 放开。
- **一键全部授权** 是设备本地动作：列出高危能力、勾选风险确认后才写入 `full` 预设；
  远程协议没有对应方法，服务器不能请求或提权。
- 配置持久化在 `izukijs_remote`，`deviceSecret` / `resumeToken` 不参与配置备份。
- 连接失败按 1s→60s 指数退避；`4401` 握手超时、`4403` 禁用、`4404` 被取代等关闭码
  在 `docs/REMOTE_API.md` 中定义。
- 传输层使用 OkHttp（TLS + WebSocket + 心跳）；`RemoteDispatcher` 复用
  `DeviceApiBundle` / `McpToolRegistry` / `AgentTools`，不另写一套设备语义。
- MCP 与远程共用 `core/DeviceOperationQueue` 的单线程队列；停止 MCP 不会关闭队列。
- 控制面支持 `tool.call`、`observe.*`、`input.*`、`app.launch/open_url/info/list/stop`、
  `session.*`；超过 20 秒返回 `running + request_id`，结果登记在 `OperationRegistry`，
  写操作按 `op_id` 做 60 秒幂等。
- 设置面 `RemoteSettingsService` 从 `McpContainer.configBackupManager` 的 section 注册表
  派生 schema / get / set / reset / export / import；密钥统一返回 `***`，回写 `***` 表示
  保持原值。`high` / `critical` 要求 `settings.dangerous`，`critical` 通过
  `RemoteConfirmationManager` 发通知，由 `RemoteConfirmReceiver` 回传允许 / 拒绝。
  远程连接自身配置（`remote` section）禁止远程修改。
- 文件面 `RemoteFileService` 支持 `app/scripts/projects/sdcard` 作用域：小文件走
  JSON/base64，大文件走 64 KiB 二进制分块（上传设备 ack、下载服务端 ack 窗口）。
  `RemotePathGuard` 用 canonicalPath 阻止 `..` / 符号链接逃逸，并拒绝凭据、配置、
  审计文件；`files.write` 写入 `scripts/projects` 还要求 `scripts` 授权。
  APK 安装 / 卸载通过 Shell（`pm install` / `pm uninstall`）执行，要求 `app.dangerous`。
- 配对：`RemoteProvisioningCodec` 支持 JSON / `IZUKI1:` 压缩串 / `izukijs://pair` 深链接；
  `RemoteEnrollClient` 走 HTTPS enroll 换取设备密钥；`RemoteServerDiscovery` 用 NSD
  发现 `_izukijs._tcp`。`RemoteLinkManager` 注册默认网络回调，网络切换时取消退避并
  立即重连。
- 投屏面 `RemoteStreamService`：缩略图按 fps 调 `captureProvider` 抓帧、缩放 JPEG 后走
  `THUMBNAIL` 二进制帧；H.264 用 MediaCodec ByteBuffer 把 Bitmap 转 I420 编码，
  不替换 `MediaProjection` 的 VirtualDisplay，因此流期间截图 / OCR / 虚拟屏仍可用。
  视频未 ack 超过窗口会丢帧，`stream.ack` 在读取线程处理。
- 电源仍待接入。

## 自动化与通知

| 模块 | 说明 |
|---|---|
| `schedule/` | `AlarmManager` 注册定时 / 间隔 / Cron，事件触发有 60 秒去抖，开机重注册；`ScheduleRunner` 检查条件后交给 `ScriptExecutionManager` |
| `flow/` | 多脚本串行编排，`runToCompletion` 等一步结束再启动下一步；可被定时任务触发 |
| `subscription/` | 从远程 URL 定时同步脚本，失败保留旧内容 |
| `service/ScriptTileService` | 快捷磁贴：运行中 → 停止，空闲 → 运行钉选脚本 |
| `notification/` | `ScriptExecutionManager` 把运行结果转成 `NotifyEvent`，`NotificationDispatcher` 按渠道、级别、事件、标签过滤后投递；密钥经 `SecretCipher` 加密 |
| `update/` | 检查 GitHub Release、下载 APK、交给 `ApkInstaller` |

## 数据与持久化

脚本根目录可通过「设置 → 存储 → 脚本目录」配置，默认是 `Context.filesDir`；根目录下固定使用
`scripts/` 与 `projects/` 两个子目录。外部目录需要「全部文件访问」权限。下表除特别说明外，
均以默认根目录为例；脚本历史始终留在应用私有目录。

应用私有目录（`Context.filesDir`）：

| 路径 | 内容 |
|---|---|
| `scripts/*.js` | 用户脚本；文件名即脚本 id（可被脚本根目录重定向） |
| `projects/<id>/` | 多文件项目；根目录同样可被重定向 |
| `script_history/<key>/<timestamp>.js` | 版本历史（10 分钟节流，最多 20 个）。无歧义的短 ASCII id 沿用原目录，其他 id 使用 `~` 加完整 id 的 SHA-256。旧版含下划线的目录仅供单独查看和恢复 |
| `logs/app.log` | 运行日志，格式 `时间戳|级别|内容` |
| `recordings/<id>/` | 操作录制：`meta.json` + `events.jsonl` + 帧文件 |
| `global_env.json` | 全局环境变量 |
| `script_env.json` | 脚本级环境变量与运行输入 |
| `schedules.json` | 定时任务 |
| `flows.json` | 脚本编排 |
| `subscriptions.json` | 脚本订阅 |
| `mcp_audit.jsonl` | MCP 脱敏审计日志 |
| `adb_identity.enc` | 无线调试本地身份（加密） |

`Context.cacheDir`：`screenshot_*` / `template_*` / `izuki_shot.png` 等临时图片，
由 `CacheImageStore` 统计和清理。

SharedPreferences（名称即文件）：

| 名称 | 内容 |
|---|---|
| `izukijs_controller` | 控制后端优先级、启停、按能力偏好 |
| `izukijs_capture` | 截图缩放 / JPEG 质量 |
| `izukijs_runtime` | 保持唤醒、超时、磁贴、应用列表、性能基线等 |
| `izukijs_log` | 日志级别、自动清理、体积 / 天数 |
| `izukijs_ai` | AI 接口与系统提示词 |
| `izukijs_ocr` | OCR 路由与在线服务商 |
| `izukijs_http` | 脚本网络开关与域名白名单 |
| `izukijs_mcp` | MCP 端口、绑定、令牌、工具开关 |
| `izukijs_remote` | 远程服务器地址、设备 id、加密设备密钥、grant 预设 |
| `izukijs_notification` | 通知渠道与过滤 |
| `izukijs_unlock` | 解锁方式与凭据（值经 Keystore 加密） |
| `izukijs_virtual_screen` | 运行模式与虚拟屏分辨率 |
| `izukijs_editor` / `izukijs_appearance` / `izukijs_language` | 编辑器、外观、语言 |
| `izukijs_developer` | 开发者选项 |
| `izukijs_update` / `izukijs_tile` / `izukijs_run_history` / `izukijs_script_list` / `izukijs_scripts` / `izukijs_hid` | 其余偏好 |
| `izukijs_script_storage` | 脚本根目录（为空表示 `filesDir`） |

加密：`security/SecretCipher.kt` 使用 Android Keystore 的 AES-GCM 密钥
（别名 `izuki_secret_v1`），密文格式 `v1:<base64(iv+ciphertext)>`。Keystore 异常时
加密降级为明文、解密返回空串，保证功能不中断。该密钥无法跨设备迁移，因此含密文的配置
不参与系统自动备份，换机需应用内导出 / 导入。

配置备份：`backup/ConfigSections.kt` 是注册表；新增配置项应在对应仓库实现
`ConfigSection` 并注册，导出 / 导入 / 重置会自动包含。锁屏 PIN / 图案只在重置时清理，
不参与导出。

## 线程与并发

- UI：`CoreContainer.uiScope`（经 `AppContainer` 暴露）为 `Dispatchers.Main.immediate`；Compose 状态通过
  `StateFlow.collectAsStateWithLifecycle()` 订阅。
- 脚本执行：`ScriptExecutionManager` 使用 `SupervisorJob + Dispatchers.Default`，
  准备阶段不阻塞主线程。
- 日志落盘：`LogFileStore` 单线程调度器串行写入，窗口聚合减少 IO。
- MCP：工具在单线程设备队列执行；HTTP / 服务启停在自己的 IO 作用域。
- 远程连接：OkHttp 负责网络线程与 WebSocket 帧；`RemoteLinkManager` 只在锁内做状态迁移，
  重连与通知投递走应用作用域，不在 OkHttp 回调里做设备操作。
- 录制：写入器后台串行；截图 / 事件按时序落盘。
- 无障碍事件 / Toast：`AccessibilityEventStore` 与 `ToastObserver` 用锁保护环形缓冲，
  等待方按序号唤醒；`clear()` 不清序号，避免已持有 `sinceSeq` 的等待永久挂起。
- 悬浮窗：`ScriptOverlayManager` 的 `WindowManager` 操作全部切到主线程并带等待上限，
  QuickJS 线程不直接触碰窗口。
- 控制后端：大部分操作是同步的 Binder / 进程调用，调用方需避免在主线程直接执行长操作。
- 脚本停止：`runLock` + QuickJS 中断回调；不依赖协作式检查也能打断纯计算循环。

修改并发相关代码时，优先保持「同一把锁内完成判断 + 更新」，并在注释里写清竞态场景。

## 失败与降级语义

- 控制能力不可用时：`controllerFor()` 返回 `null`，上层记录警告或返回 `false` / `null`，
  不抛出到脚本之外。
- 截图：持续录屏 → 控制后端；虚拟屏目标不存在时返回 `null` 并记录警告。
- 控件树：无障碍优先；AI / MCP 在 Shell 后端下用 `uiautomator dump` 兜底，但脚本
  `selector.*` 仍只支持无障碍。
- 后台虚拟屏启动失败：本次回退前台模式并记录警告，不阻断脚本。
- 在线 OCR 失败：自动回退本地。
- AI 服务不支持工具调用：自动切换提示词协议。
- MCP 局域网模式缺少本地网络权限：服务不启动，状态里标记需要授权。
- 远程连接失败 / 断网：按指数退避重连，UI 显示最后一次错误；配置或授权变化会触发重新握手。
- Keystore 不可用：加密降级，功能继续。

## 相关文档

- [CONTROL_MODES.md](CONTROL_MODES.md)：能力矩阵、风险、限制
- [CAPABILITY_CONTRACT.md](CAPABILITY_CONTRACT.md)：控制后端能力契约与一致性套件
- [CAPABILITY_SECURITY.md](CAPABILITY_SECURITY.md)：脚本风险分级、运行时能力闸门与拒绝语义
- [EXTENDING.md](EXTENDING.md)：扩展点与步骤
- [TESTING.md](TESTING.md)：测试分层与回归方式
- [DEVICE_MATRIX.md](DEVICE_MATRIX.md)：真机兼容性矩阵与冒烟流程
- [RELEASING.md](RELEASING.md)：构建、签名、CI
- [PERF.md](PERF.md)：性能采集与对比
