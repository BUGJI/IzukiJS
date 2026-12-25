# 脚本能力风险分级与权限边界

本文定义脚本能力的风险分层、运行时执行点与拒绝语义，对应 issue #41。
能力矩阵与后端限制仍以 [CONTROL_MODES.md](CONTROL_MODES.md) 为准；MCP / 远程 / 令牌的
信任边界见 [SECURITY.md](SECURITY.md)。

[返回文档索引](README.md)

## 1. 威胁模型与信任假设

| 来源 | 信任级别 | 说明 |
|---|---|---|
| 本地脚本（手动 / 磁贴 / 定时 / 编排 / MCP / 远程触发） | 可信本地 | 脚本文件由设备本机持有，运行入口只决定触发方式；持有 MCP 令牌或远程 `scripts` 授权的一方本来就能控制设备 |
| 未来导入 / 远程下发 / 第三方包的脚本 | 不可信（预留） | 必须显式声明 `@need`，不能走「不写 `@need` 即全部开放」的兼容路径；运行时以 `trustedLocal = false` 构造能力闸门 |

必须明确：**QuickJS 不是安全沙箱**。脚本与宿主共享进程权限，`eval` / `new Function` 仍是
完整的 JS 执行能力。本模型保护的是「哪些宿主能力可被脚本调用」，不是「脚本代码不会在
当前进程执行任意逻辑」。Android 应用隔离、Keystore 与运行时权限仍是最后防线。

## 2. 风险分级

策略单一事实源：`app/src/main/java/com/benton/izukijs/runtime/api/ScriptCapabilityPolicy.kt`
中的 `ScriptCapabilityPolicy` 与 `ScriptApiCatalog`（命名空间 / `@need` / 稳定性元数据）。
新增命名空间时，`ScriptCapabilityPolicyTest` 会检查是否补齐风险分级。

| 分级 | 含义 | 命名空间 |
|---|---|---|
| `OBSERVE` 读取 | 只读观察或本地查询 | `global`、`console`、`device`、`permissions`、`env`、`state`、`modules`、`sensors`、`images`、`ocr` |
| `INTERACT` 操作 | 普通设备交互或布局操作 | `input`、`selector`、`floaty`、`pipeline`、`record`、`dialogs` |
| `SENSITIVE` 敏感 | 文件、网络、剪贴板、通知、存储、应用管理、AI 外部请求 | `app`、`events`、`notify`、`push`、`clipboard`、`storages`、`fs`、`http`、`ai` |
| `PRIVILEGED` 高危 | Shell / 特权显示 / 破坏性操作 | `shell`、`virtualScreen`；方法级覆盖：`input.lockScreen`、`fs.delete` |

说明：

- 命名空间内的部分方法风险更高，使用 `ScriptCapabilityPolicy.riskTier(namespace, method)`
  查询，例如 `input` 基础为 `INTERACT`，`input.lockScreen` 为 `PRIVILEGED`。
- 未声明 `SENSITIVE` / `PRIVILEGED` 能力的脚本在可信边界被拒绝；`OBSERVE` / `INTERACT`
  中 always-on 的核心命名空间（`device`、`input` 等）仍按目录始终注册，但底层设备 / 权限
  校验继续在各 API 内生效。
- 风险分级不等于强制弹窗：当前脚本中心没有逐脚本授权 UI，用户授权仍由
  「权限与能力」页的后端 / 开关控制；本分级统一了策略、文档与可信边界检查。

## 3. 敏感 API → 所需能力映射

`@need` 键名与目录 `need` 字段完全一致（由 `ScriptApiCatalog` 派生）：

| 命名空间 | `@need` 声明 | 典型敏感操作 | 底层仍校验 |
|---|---|---|---|
| `shell` | `shell` | `exec` / `execResult` / `exitCode` | `ControllerManager.controllerFor(SHELL)` 就绪 |
| `virtualScreen` | `virtualscreen` | 启动 / 停止 / 捕获虚拟屏 | Shizuku 授权、Android 10+、运行模式 |
| `fs` | `fs` | 任意路径读写 / 删除 / 移动 | 系统文件权限（受限路径失败返回 `null` / `false`） |
| `http` | `http` | 任意 HTTP(S) 请求 | 「脚本网络」开关、域名白名单、响应截断 |
| `ai` | `ai` | 外部模型 / Agent 执行 | 配置是否完整、工具调用策略 |
| `app` | `app` | 启动应用 / 查询用量 / 安装信息 | 包可见性、敏感应用黑名单（MCP / 远程路径） |
| `notify` / `push` | `notify` / `push` | 读取通知 / 发送通知 | 通知使用权、通知系统开关 |
| `events` | `events` | 读取无障碍事件 | 无障碍服务是否连接 |
| `clipboard` | `clipboard` | 读取 / 写入剪贴板 | 系统剪贴板限制 |
| `record` | `record` | 启停操作录制 | 录制权限与归属 runId |
| `sensors` | `sensors` | 注册传感器监听 | 传感器可用性 |
| `floaty` | `floaty` | 显示悬浮窗 | 悬浮窗权限、窗口归属 runId |
| `selector` | `selector` | 控件树查询与点击 | 无障碍就绪；虚拟屏目标不可用 |
| `storages` / `dialogs` | `storages` / `dialogs` | 兼容模式命名存储 / 对话框 | 兼容模式兼容路径 |

MCP 工具与远程控制入口复用同一组底层操作（`DeviceApiBundle` / `AgentTools` /
`ControllerManager`），并继续叠加各自的授权检查：

- MCP：`McpConfig` 开关 + `ToolPolicy` + `ShellGuard` + 敏感应用黑名单；
- 远程：`RemoteGrantPolicy` 按方法 / `tool.call` / `batch` 子动作求所需 `RemoteGrant`。

## 4. 运行时执行点

策略不是只在 UI 或 `prelude.js` 包装层检查，而是在 Kotlin 可信边界执行：

1. **注册阶段**（`ScriptApiEnvironment.bind`）
   - 通过 `ScriptCapabilityGate.check(namespace)` 决定可选命名空间是否绑定；
   - `prelude.js` 未参与判断，直接调用底层 `*Raw` 方法不会绕过。
2. **桥接调用阶段**（`QuickJsBridge` + `JsCallGuard`）
   - 每个挂到 JS 的 `@JavascriptInterface` 方法在反射调用前检查同一闸门；
   - 即使命名空间被意外注册或回调来自旧句柄，也会在进入 Kotlin 方法前被拒绝；
   - 被拒绝时返回该方法的默认值（`false` / `null`），并在日志记录一次
     `namespace.method -> denial.code`（不记录参数值）。
3. **各 API 内部**
   - 运行时开关 / 权限 / 后端就绪检查仍保留，例如 `HttpApi` 检查「脚本网络」与白名单、
     `ShellApi` 检查 Shell 后端、`VirtualScreenApi` 检查授权与归属；
   - 这些检查负责把不可用原因转成脚本可读的 `false` / `null` / `{ok:false}` JSON。

## 5. 拒绝与撤销语义

| 拒绝码 | 触发条件 | 结果 |
|---|---|---|
| `unknown_namespace` | 目录未登记命名空间 | 不注册；调用被拒绝 |
| `declaration_required` | 非可信脚本未写 `@need` 尝试调用可选能力 | 调用被拒绝（返回默认值） |
| `not_declared` | 可信脚本写了 `@need` 但缺少该能力 | 命名空间不注册；桥接再次拒绝 |
| `not_granted` | 能力未授予或被撤销 | 后续调用立即被拒绝 |
| `run_inactive` | 脚本已停止、执行结束或引擎已关闭 | 拒绝残留回调，防止旧 run 操作设备 |

撤销行为：

- `ScriptCapabilityGate` 每次调用都读取 `grantedNeeds` 动态集合；把某个 `@need` 从集合移除
  后，**下一次调用立即返回 `NOT_GRANTED`**，不需要重启脚本。
- 当前生产路径的运行时授予集合默认为全部已知能力；各 API 自身的开关 / 权限仍是真正的
  用户撤销点。后续如增加逐脚本授权 UI，只需把授予集合接到 `ScriptApiEnvironment`
  的 `capabilityGrants` 参数，无需改动调用方 API。
- 脚本停止 / 超时 / 新 run 顶替后，`JsLifecycle` 先进入 `STOPPING` / `FINISHED` /
  `CLOSED`，桥接层对所有后续调用返回默认值（`run_inactive`），与 `runId` 归属清理叠加
  形成双重保护。

## 6. 测试

- `ScriptCapabilityGateTest`：策略覆盖目录全部命名空间、声明限制、未授权 / 撤销、非可信
  脚本必须显式声明、停止后拒绝、方法级高危覆盖。
- `ScriptApiCompatibilityTest`：目录元数据与 API 失败返回契约。
- `QuickJsInterruptInstrumentedTest`（真机）：纯 JS 死循环中断、native 阻塞返回后不再执行
  后续语句、失败加载后的资源清理。
