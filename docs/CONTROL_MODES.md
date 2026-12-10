# 控制模式与能力

本文是控制后端能力矩阵、授权方式、风险与限制的**唯一维护处**。
README、脚本 API 与工具说明在涉及这些内容时链接到本文。

## 能力矩阵

| 能力 | 无障碍 | Shizuku | 无线调试 | Root | HID（蓝牙 / USB 板） |
|---|---|---|---|---|---|
| 手势 / 绝对坐标 | ✅ | ✅ | ✅ | ✅ | ✅ |
| 复杂轨迹（曲线 / 多指 / 停顿） | ✅ | 降级 | 降级 | 降级 | v2+ 固件 ✅ |
| 键盘 / 文本 | 部分 | ✅ | ✅ | ✅ | ✅ |
| 读控件树（脚本 `selector.*`） | ✅ | ❌ | ❌ | ❌ | ❌ |
| 截图 | ✅（API 30+） | ✅ | ✅ | ✅ | ❌ |
| Shell | ❌ | ✅ | ✅ | ✅ | ❌ |
| 定向到虚拟屏 display | ❌ | ✅ | ✅ | ✅ | ❌ |

补充：

- 脚本侧「读控件树」只有无障碍后端支持。Shizuku / 无线调试 / Root 的
  `uiautomator dump` 仅用于 AI Agent / MCP 的读屏兜底（常见 0.4~3.5 秒、偶发失败），
  首次超时会自动放大预算重试并按本机实测耗时自适应；它仍不是脚本 `selector.*` 的一部分。
- 后台虚拟屏与 Shizuku 特权解锁依赖 Shizuku；无线调试只提供 Shell 级能力。
- 无线调试需要 Android 11+，并手动开启开发者选项与无线调试；重启后通常需重新开启。
  Android 17+ 首次使用还需允许「本地网络」权限，否则系统会弹出「选择要连接的设备」并中断配对。

## 后端与授权

蓝牙关闭时，HID 后台自动重连暂停，不要求 USB OTG 用户开启蓝牙，也不重复输出等待日志。
记忆设备仍保留；蓝牙重新开启且权限满足后自动重连恢复。手动连接蓝牙时仍提示缺少的条件。

USB OTG 的 CDC 控制和数据接口可能被 Android 内核的 CDC ACM 驱动自动绑定。
连接时只对这两个 CDC 接口使用允许解除驱动占用的接口申请；HID 触屏接口仍由系统管理。
连接失败可查看 `IzukiUsbOtg` 日志，依次核对接口申请、控制线设置、HELLO 回执和触屏枚举；
日志不包含设备序列号或握手内容。USB 就绪不等于实际点击成功。

| 模式 | 开启方式 | 「撤销权限」行为 | 风控风险 |
|---|---|---|---|
| 蓝牙 HID | 「去连接」→ 扫描并连接数位板狗（[固件仓库](https://github.com/BUGJI/IzukiJS_HID)） | 断开并清除记忆设备 | 极低 |
| USB HID 板 | 数据线插上 USB 板（IzukiJS_USB 固件，`303a:4004`）→ HID 页「连接 USB 板」→ 允许 USB 访问 | 断开（放下 DTR，板子抬起触点） | 极低 |
| 无障碍 | 跳转系统无障碍设置开启 | 程序化 `disableSelf()` 关闭 | 高 |
| Shizuku | 「去授权」→ Shizuku 弹窗授权 | 断开后端并跳转 Shizuku 应用 | 中 |
| 无线调试 | 「去连接」→「开始配对（通知输入）」→ 在通知栏输入配对码 | 断开后端或在设置页「忘记配对」删除本地身份 | 中 |
| Root | 「检测 Root」→ `su` 授权 | 撤回后端（彻底撤销去 Magisk） | 中 |

授权页按「读取 / 操作 / 附加能力」分组，并标注精准度、风控风险与授权成本。
运行时可收回非必要权限，只保留当前脚本真正需要的模式，以降低被风控识别的风险。

## 优先级与混合控制

控制后端按**能力**而不是整体选择，因此可以混合：

- 全局读取 / 操作优先模式：`ControllerManager.readMode` / `operateMode`；
- 按能力指定：`capabilityPreferences[Capability]`，优先级高于全局；
- 未指定时按后端注册顺序。

推荐组合：**无障碍读控件树 + HID / Shizuku / 无线调试 注入输入**。
在「设置 → 控制后端 → 读取 / 操作优先级」中指定即可。

### USB OTG 点击

USB OTG 是独立的坐标点击选项，不参与上面的能力优先级。它使用支持 USB 主机模式的
Android 设备和一块运行兼容固件的板子；App 通过 USB 串口发指令，板子以 USB HID
触屏向 Android 报告按下和抬起。普通 USB 串口或蓝牙 HID 固件不能替代该固件。

插入一块兼容板，在「运行 → 权限与能力 → 操作」打开蓝牙 HID 下方的「USB OTG 点击」卡片，
点「连接 USB」并在系统弹窗中授权。「设置 → 控制后端」的「操作优先级」下方，可在
「点击方式」选择「沿用操作优先级」或「仅 USB OTG」，并查看连接状态和自测靶点。
「仅 USB OTG」与权限页的「仅通过 USB OTG 点击」是同一设置。默认沿用现有后端；选择 USB 后，坐标点击只走 USB；
未就绪、虚拟屏目标、非默认方向的竖屏主屏（包括旋转后的屏幕）或传输失败都不会回退到其他后端，
需要恢复原点击路径时请关闭开关。它不改变长按、滑动、复杂手势、键盘或蓝牙 HID 的行为。

开关开启且连接就绪时，卡片顶部附近显示 `IZUKIOTGTARGET`。测试时保持该页在前台
且主屏亮屏、处于默认竖屏方向，使用普通坐标 `click(x, y)` 点击识别到的标签中心。
只有在目标框内完成的 Android 触屏 `DOWN` / `UP` 事件，且输入设备的 VID 为 `0x303a`、
PID 为 `0x4003`，才增加触摸计数；手机手指触摸和单独的板端回执都不会增加计数。
板端报告「已发送」不等于 Android 收到触摸，更不代表其他目标 App 已处理输入。

## 手势与轨迹

无障碍后端支持带时间戳的多段 / 多指手势，曲线、折返、滑动后按住停顿都可以表达。
蓝牙 HID **v2 及以上固件**也支持曲线与停顿。

两者都不可用时（Root / Shizuku / 旧固件 HID）会降级：

- 无法表达带时间戳的中间点与曲线；
- 单个笔画的连续移动段合并为一次滑动（只保留首尾，时长求和）；
- 同点段时长 ≤ 180ms 视为点击（按 70~180ms 下发按压），更长视为按住停顿（长按）；
- 出现中间点丢弃或多笔画时输出 warn 提示。

其他限制：

- 只需要一次直线滑动时直接用 `swipe()`，不要用多点 `gesture()`；
- HID 仅支持单指，多笔画会顺序执行；
- 无障碍单次手势的 Stroke 数量与总时长受系统限制，过长轨迹可能被拒绝。

`gesture(strokes)` 的参数格式与示例见 [SCRIPT_API.md](SCRIPT_API.md#gesturestrokes-复杂轨迹)。

## 按键限制

`press(keyCode)` 的实际支持范围取决于后端：

- 无障碍：仅 `BACK` / `HOME` / `APP_SWITCH` 有效（映射为全局动作）；
- Shizuku / 无线调试 / Root：通过 `input keyevent` 支持绝大部分键码；
- 蓝牙 HID：仅映射字母、数字、Enter / Esc / Backspace / Tab / Space / Delete、方向键。

pipeline 的 `LongPressKey` / `KeyDown` / `KeyUp` 因底层只提供离散按键暂未支持。

## 截图与屏幕目标

`captureScreen()` / `images.*` / `ocr.*` 的帧来源顺序：

1. **虚拟屏帧源**：虚拟屏激活且当前目标为虚拟屏，最多等待 1 秒首帧；
2. **持续录屏**：`ScreenCapture` 已授权并运行；
3. **控制后端截图**：无障碍 API 30+ / Shizuku / 无线调试 / Root。

`captureScreen(path, source)` / `virtualScreen.capture(path, source)` 的 `source` 支持
`auto` / `virtual` / `main`，可一次性覆盖当前目标。

虚拟屏激活后：

- `click` / `swipe` / `input` / `press` 与截图 / 找图 / OCR 默认定向到虚拟屏；开启 USB OTG 点击时，虚拟屏上的 `click` 直接返回 `false`；
- 只有支持 `supportsDisplayTarget()` 的后端（Shizuku / 无线调试 / Root）参与协商，
  避免无障碍 / HID 把输入打到主屏；
- `virtualScreen.target("main")` 可临时切回主屏；
- 虚拟屏上不支持 `selector.*` / 无障碍控件树，请改用截图 / OCR / 坐标输入。

Shizuku 以 Root 运行时，虚拟屏特权服务会在建屏前把调用身份从 root 降到 shell
（uid 2000）再创建 `VirtualDisplay`；切换失败时返回明确提示并回退前台，不阻断脚本。

## 选择建议

| 场景 | 建议 |
|---|---|
| 需要读控件树 | 必须开启无障碍 |
| 需要 Shell / 虚拟屏 | Shizuku 或 Root；无线调试只提供 Shell |
| 需要硬件级输入 | 蓝牙 HID（单指、需外部硬件） |
| 低风控要求 | HID > 持续录屏 + 坐标输入 > Shizuku > 无障碍 |
| 低授权成本 | 持续录屏 / 无障碍 > 无线调试 > Shizuku > Root > HID |
| 混合精度 | 无障碍读 + HID / Shizuku / 无线调试 写 |

## 相关文档

- 权限与能力页、录屏、悬浮窗、定时任务：[TOOLS.md](TOOLS.md)
- 脚本接口与 `permissions.*`：[SCRIPT_API.md](SCRIPT_API.md)
- 架构与能力协商实现：[ARCHITECTURE.md](ARCHITECTURE.md#控制抽象与能力协商)
- 蓝牙 HID 协议：[BLE_HID_PROTOCOL.md](BLE_HID_PROTOCOL.md)
- USB HID 板：命令与事件和蓝牙协议 v3 完全相同，经 CDC 串口传输，每帧外加
  `0xA5 | 长度 u16 小端 | 负载 | CRC-8/SMBUS`（见 `UsbHidFraming.kt`）。USB 板插着且就绪
  （板子报告 HID 就绪、手机已出现它的触摸设备）时，HID 后端优先走 USB，否则走蓝牙；
  一次多帧动作（手势、按键按下/抬起、分段文字）只用同一条链路。
