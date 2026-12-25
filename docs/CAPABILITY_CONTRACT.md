# 控制后端能力契约

本文定义传输无关的自动化后端契约，面向现有 Android 控制后端与未来 PC / ADB 宿主等
适配器，对应 issue #39。具体能力矩阵与平台限制见 [CONTROL_MODES.md](CONTROL_MODES.md)；
扩展步骤见 [EXTENDING.md](EXTENDING.md)。

[返回文档索引](README.md)

## 1. 能力模型

后端以 `controller/DeviceController` 暴露操作，以 `model/Capability` 声明当前可提供的能力。
能力集合是**当前快照**，不是静态宣传：

| 分类 | 能力 / 接口 | 说明 |
|---|---|---|
| 基础 | `GESTURE`（点击 / 长按 / 滑动 / 轨迹）、`KEY`、`TEXT`、`GLOBAL_ACTION` | 普通输入与全局动作；不声明时对应方法必须返回 `false` |
| 读取 | `SCREENSHOT`、`NODE_TREE` | 截图与控件树；不可用返回 `null` |
| 可选 | `SHELL`、`ABSOLUTE_POINTER`、`RELATIVE_POINTER`、`ROOT` | Shell 命令、硬件指针、Root 能力 |
| 附加查询 | `supportsDisplayTarget()`、`clickForDisplay` / `longClickForDisplay` / `swipeForDisplay`、`screenshotForDisplay`、`gesture`、`hasEditableFocus()`、`lastClipboardRestored()` | 不放进 `Capability` 枚举的可选语义；不支持的默认实现返回 `false` / `null` / 回退到主屏方法 |

传输无关的含义：能力名称与失败语义不绑定 Shizuku / 无线调试 / 无障碍 / HID；一个后端可以用
Binder、本地无障碍 API、USB 串口、ADB 或其他传输实现。平台语义差异（例如 HID 不读控件树、
Shell 后端 `input text` 不保证真正进入输入框）必须在文档中显式说明，不承诺行为完全一致。

## 2. 发现与选择

运行时通过 `ControllerManager` 查询：

- `readyModes`：已注册且 `isReady()` 的后端模式集合；
- `effectiveReadyModes`：再扣除用户主动停用的后端，供权限 / 运行页展示；
- `capabilitiesByMode()`：每个模式当前声明的能力；
- `controllerFor(capability)` / `controllerForMain(capability)`：按能力协商具体后端；
- `diagnose(capability)`：返回 `SelectionDiagnostics`，包含最终选择的模式与每个被跳过
  后端的结构化原因（`DISABLED` / `NOT_READY` / `CAPABILITY_MISSING` /
  `DISPLAY_TARGET_UNSUPPORTED`）；
- `diagnostics()`：当前状态机快照（每个后端 `READY` / `NOT_READY` / `DISABLED` 等）。

选择规则（按优先级）：

1. 能力级偏好 `capabilityPreferences[capability]`；
2. 读取 / 操作分组全局偏好（`readMode` / `operateMode`）；
3. 注册顺序；
4. 过滤条件：未停用、`isReady()`、声明了该能力、且虚拟屏目标激活时需支持
   `supportsDisplayTarget()`（主屏专用查询忽略最后一条）。

## 3. 不可用与权限失败

统一约定（不向脚本 / MCP 客户端抛异常）：

- 操作型方法返回 `Boolean`，失败返回 `false`；
- 读取型方法返回可空对象，失败返回 `null`；
- 需要结构化结果的方法返回 JSON `{ok:false, error?}` / `ok:false`，不抛异常到边界外；
- 选择层找不到后端返回 `null`，原因通过 `diagnose()` 或 API 内部日志给出；
- 权限被撤销 / 服务断开后，管理器在下一次 `refresh()` 发布新的 `readyModes`，选择自动回退
  到其它可用后端；没有可用后端时明确失败，不假装成功。

失败语义不依赖具体后端：Shell 无后端时 `execResult` 返回 `{ok:false, exit_code:-1, stderr:"无可用 Shell 后端"}`；
Http 关闭 / 域名拒绝时返回 `{ok:false, status:0, error}`。

## 4. 适配器接入（未来 PC / ADB 宿主）

适配器只需实现：

1. `DeviceController`（`mode`、`isReady()`、`capabilities()` 与所需的能力接口）；
2. 不支持的方法保留默认实现，失败返回 `false` / `null`，不抛异常；
3. 通过 `ControllerManager.register/unregister`（或桥接实现同等的选择器）暴露；
4. 运行共享一致性套件 `BackendConformanceSuite`（`app/src/test/java/com/benton/izukijs/testing/BackendConformanceSuite.kt`）；
5. 在 `docs/CONTROL_MODES.md` 记录平台差异与限制。

PC / ADB 宿主的边界：

- 屏幕 / 输入能力由宿主到设备的 ADB 通道提供，`Capability` 语义保持一致；
- `NODE_TREE` 与 `SHELL` 是否可用、`TEXT` 语义差异（ADB `input text` 仅 ASCII）需作为
  能力 / 文档差异暴露，不改变已有脚本约定；
- 平台不具备的能力（Root、虚拟屏定向、HID 固件特性）声明为不可用，由上层降级或报错。

## 5. 一致性套件

`BackendConformanceSuite` 验证：

- 所有设备操作入口不抛异常，未声明能力返回默认失败值；
- 声明能力在就绪时可被 `ControllerManager` 选中，未声明 / 未就绪不可选中；
- 停用后不被选中且不出现在 `effectiveReadyModes`；
- 不支持 `supportsDisplayTarget()` 的后端在虚拟屏目标下不被选中。

当前以 `FakeDeviceController` 的无障碍 / Shizuku / HID / 未就绪代表配置执行该套件
（`BackendConformanceTest`）；真实后端的真机行为由 [DEVICE_MATRIX.md](DEVICE_MATRIX.md)
矩阵补足。
