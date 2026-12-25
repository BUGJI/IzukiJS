# Izuki JS

[简体中文](README.md) · [English](README_EN.md)

> Izuki 源自日语「いづき」（居付き），意为“常驻、附着”。<br>
> 在自动化脚本的语境下，它代表脚本像影子一样附着在系统之上，安静、持续、可靠地执行任务。<br>
> 后缀 -js 表明它仍可以用 JavaScript 编写脚本，并且让同一份脚本更通用

基于 Kotlin / Jetpack Compose 的 Android 自动化脚本运行环境。用 JavaScript（QuickJS）编写脚本，
组合**无障碍 / Shizuku / 无线调试 / Root / 蓝牙 HID / USB HID** 多种控制后端驱动设备，内置找图找色、OCR 与 AI Agent 脱困能力。

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/BUGJI/IzukiJS?sort=semver&label=Release)](https://github.com/BUGJI/IzukiJS/releases)
![Platform](https://img.shields.io/badge/Platform-Android%2028%2B-green.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-purple.svg)
[![Group](https://img.shields.io/badge/交流群-1081037168-red)](https://qm.qq.com/q/88YNoznH5m)

[特性](#特性) · [快速开始](#快速开始) · [文档](#文档) · [反馈与交流](#反馈与交流)

## 界面预览

<p align="center">
  <img src="docs/images/run.png" width="28%" alt="运行页" />
  <img src="docs/images/editor.png" width="28%" alt="脚本编辑器" />
  <img src="docs/images/logs.png" width="28%" alt="日志页" />
</p>

<p align="center">
  <sub>运行状态与能力 / 脚本编辑器 / 分级日志</sub>
</p>

## 特性

### 控制与输入

- **多控制后端，能力协商与降级**：无障碍、Shizuku、无线调试、Root、蓝牙 HID 与 USB HID 统一抽象为
  `Capability`，可全局或按能力指定优先级，自动选择当前真正可用的后端。
- **混合控制**：推荐「无障碍读控件树 + HID / Shizuku / 无线调试 注入输入」——读界面与发指令各取所长。
- **蓝牙 HID 注入**：通过外部 HID 硬件（如 ESP32 数位板狗，固件见
  [IzukiJS_HID](https://github.com/BUGJI/IzukiJS_HID)）以真实硬件事件控制设备，适用于需要硬件级输入的场景。
- **USB HID 注入**：通过数据线连接兼容固件的 USB HID 板（固件见
  [IzukiJS_USB](https://github.com/jokezc/IzukiJS_USB)），兼容老 OTG 固件与通用 HID 固件，
  支持点击 / 长按 / 滑动，通用 HID 固件还支持按键与文本注入。
- **持续录屏截图**：一次授权常驻，为截图 / 找图 / OCR 提供无限屏幕帧，绕开无障碍截图限制。
- **后台虚拟屏与画中画**：在 Shizuku 特权进程创建的虚拟屏上运行目标应用，主屏可正常使用；
  分辨率可在设置中自定义，后台运行中停在运行页按 Home 可缩为系统画中画预览；「运行状态」页
  可查看虚拟屏状态、实时预览并直接点击 / 长按 / 滑动操作。脚本通过
  `// @need virtualscreen` / `virtualScreen.*` 使用，并可用 `target` / `capture` 在
  虚拟屏与主屏之间显式切换捕获和输入目标。脚本结束默认销毁本次启动的虚拟屏，也可关闭
  「脚本运行结束后自动销毁」以跨脚本保留。

### 脚本与识别

- **JavaScript 脚本运行时**：基于 QuickJS，每个脚本独立运行时；提供输入、`device` / `app` /
  `selector` / `shell` / `images` / `ocr` / `notify` / `push` / `fs` / `http` / `clipboard` /
  `permissions` / `sensors` / `storages` / `dialogs` / `ai` 等接口，并支持用 `// @need` 只暴露脚本真正需要的能力。
- **Auto.js 旧脚本兼容**：在脚本首行加 `// @compat autojs6`，即可为 AutoX / AutoJs6 / Auto.js
  经典 v6 脚本加载加法式门面（选择器链、`UiObject`、`setTimeout`、`files` / `images` /
  `storages` / `dialogs` / `auto.*` 等）；`"ui";`、E4X 与 Java 互操作等阻断项会明确报错；
  另含 `tools/autojs-compat` 诊断 CLI，支持 `analyze` / `lint` / `import`。
- **多文件项目**：支持 `projects/<id>/` 目录与 ZIP 导入，按相对路径、`index.js`、JSON 模块与
  `package.json` 的 `main` 解析 `require`；编辑器可切换入口与项目文件，并支持整体导出。
- **可配置脚本目录**：默认使用应用私有目录，也可切换到共享存储；脚本与项目分别位于
  `scripts/` 与 `projects/` 子目录，切换时可选复制现有脚本（不覆盖同名文件），运行中禁止切换。
- **视觉能力**：OpenCV 找图 / 找色 / 特征匹配，统一 `images.recognize()` 参数模型支持
  ROI、绿色掩码、HSV、排序与 And/Or 链式识别；本地 MLKit 中文 OCR 或在线 OCR
  （百度 / Google Vision / 自定义），在线失败自动回退本地；可选 ONNX Runtime 本地分类与
  YOLOv8/v11 目标检测。
- **AI Agent 脱困**：脚本卡住时交给 OpenAI 兼容模型观察屏幕并操作设备；支持原生 function calling，
  不支持时自动降级为提示词协议。

### 自动化与扩展

- **MCP 服务器**：把设备读屏与控制能力以 Model Context Protocol 暴露给外部 AI 客户端
  （Claude Desktop / Cursor / Cline），支持局域网 / 仅本机监听、令牌鉴权与工具级开关；
  提供运行脚本、读日志、截图资源与脱敏审计日志。
- **通知系统**：脚本用 `push.send()` 主动发送，手动 / 定时 / 编排 / MCP 运行结果自动通知；
  支持本地系统通知、Webhook、Bark、Telegram、ntfy，以及钉钉群/企业机器人、企微群机器人、
  飞书群机器人、Server酱、PushPlus、Gotify 多渠道与分级过滤，默认仅失败提醒，编排默认只发汇总。
- **系统能力扩展**：按需开启通知监听（`notify.*` 读取 / 等待新通知 / 清除 / 点击 / 删除）、
  Toast 读取（`notify.toasts()`，走无障碍）、使用情况访问（`app.foreground()` 等前台与使用记录）、
  应用列表（`app.list()` 枚举已安装应用）、全部文件访问（`fs.*` 读写共享存储）、脚本网络
  （`http.*`，默认关闭，可配域名白名单）与修改系统设置。
- **运行辅助与快捷控制**：脚本运行进度通知（`notify.progress`，Android 16+ 支持分段、节点、颜色与
  实时更新，低版本自动降级）；脚本运行期可保持唤醒（可选点亮屏幕）；Shizuku / Root 下可选用
  滑动、PIN 或锁屏录制的图案 / 手势自主解锁设备（无线调试提供 Shell 回退，可靠性低于 Shizuku）；
  并支持快捷磁贴一键运行固定脚本。
- **调试与工具**：布局分析器生成选择器代码、可拖动调试悬浮窗（布局 / OCR 坐标叠加）、
  悬浮控制条、定时任务（Cron / 充电 / Wi-Fi / 解锁触发、条件过滤、失败重试）、快捷磁贴、
  日志分文件存储与自动清理；脚本编辑器支持 API 补全、标签、版本历史、从光标处运行与
  变量 / 状态查看，运行支持超时与死循环中断。

### 界面与数据

- **中英双语界面**：内置简体中文与英文，跟随系统语言自动切换。
- **配置备份**：AI / OCR / 控制 / 截图 / 脚本网络 / 日志 / 运行时 / 语言 / 开发者 / MCP / 磁贴 /
  通知与编辑器偏好一键导出导入，敏感密钥经 Android Keystore 加密。导出文件含明文密钥，不含脚本与录制文件。
  由于 Keystore 密钥无法跨设备迁移，系统级自动备份已排除含密文的配置；**换机请使用应用内导出 / 导入**。
- **录制管理**：设置页可查看脚本录制占用、删除单条或清空全部录制。

## 用途与免责声明

Izuki JS 是一个面向个人设备自动化与无障碍场景的实验性运行时，提供的多种控制后端
旨在让你在自己拥有或明确获授权的设备上编写自动化脚本。

请仅用于合规用途，并遵守当地法律法规及第三方应用的服务条款。本项目按 GPL-3.0
「按原样」提供，不保证稳定性与适用性，使用者需自行承担使用后果。

> HID 注入与 AI Agent 可能触及第三方应用的使用条款，请仅在你有权操作的设备与场景中使用。

## 项目状态

项目处于早期实验阶段，脚本 API 与各后端行为可能随时变更，不建议用于关键任务或生产环境。
欢迎通过 issue 反馈。

## 控制模式与能力

无障碍 / Shizuku / 无线调试 / Root / 蓝牙 HID / USB HID 统一按**能力**协商，可混合使用：
例如无障碍读控件树，HID / Shizuku / 无线调试注入输入。

完整能力矩阵、授权方式、风险、手势 / 按键限制与截图来源见
[`docs/CONTROL_MODES.md`](docs/CONTROL_MODES.md)。

> 脚本侧 `selector.*` 读控件树只有无障碍支持；Shizuku / 无线调试 / Root 的
> `uiautomator dump` 仅用于 AI Agent / MCP 读屏兜底。无线调试需要 Android 11+，
> 只提供 Shell 级能力，后台虚拟屏与 Shizuku 特权解锁仍依赖 Shizuku。

除控制后端外，「权限与能力」页还集中了通知权限、悬浮窗、通知监听（`notify.*`）、
使用情况访问（`app.foreground()` 等）、应用列表（`app.list()`）、全部文件访问（`fs.*`）、
蓝牙、本地网络、精确闹钟、安装未知应用、修改系统设置与后台保活；保持唤醒 / 点亮屏幕、
锁屏自主解锁与快捷磁贴仍在「设置」页（详见 [`docs/TOOLS.md`](docs/TOOLS.md)）。

脚本内可用 `permissions.*` 查询就绪状态，详见 [`docs/SCRIPT_API.md`](docs/SCRIPT_API.md)。

## 快速开始

### 方式一：下载安装（推荐）

从 [Releases](https://github.com/BUGJI/IzukiJS/releases/latest) 下载 APK。绝大多数用户直接装通用版即可，
无需区分架构：

**[izukijs-universal-release.apk](https://github.com/BUGJI/IzukiJS/releases/latest/download/izukijs-universal-release.apk)**

若想减小下载体积，也可在同一 Release 页按设备架构选择：

| 文件 | 适用设备 |
|---|---|
| `izukijs-arm64-v8a-release.apk` | 绝大多数现代手机 |
| `izukijs-armeabi-v7a-release.apk` | 较老的 32 位设备 |
| `izukijs-x86_64-release.apk` | 模拟器 / x86 平板 |

安装时若提示「未知来源」，需在系统设置中允许该来源。本 App 会用到无障碍 / Shizuku / 无线调试 / Root
等较高权限，请只安装可信来源的包。

> 未配置正式签名时 `assembleRelease` 会直接失败，不会回退为 debug 签名；
> 自行构建 Release 请按下文配置 `keystore.properties`。

### 方式二：从源码构建

#### 环境要求

- Android 9（API 28）及以上
- 构建：JDK 17（运行 Gradle 与源码 / 目标兼容级别均为 Java 17）、Android SDK（`compileSdk 37.1`）、
  Android NDK `27.1.12297006`、CMake `3.22.1`（用于 QuickJS 中断回调的 JNI 垫片）

#### 构建

```bash
# 克隆
git clone https://github.com/BUGJI/IzukiJS.git
cd IzukiJS

# 构建 Debug
./gradlew :app:assembleDebug

# 构建 Release（必须先配置正式签名，否则直接失败）
./gradlew :app:assembleRelease
```

正式签名：复制 `keystore.properties.example` 为 `keystore.properties` 并填入密钥信息
（该文件已被 `.gitignore` 忽略，不会提交）。

产物包含通用包与按 ABI 拆分包（本地文件名为 `app-universal-release.apk` 与
`app-<abi>-release.apk`）；发布到 Release 时以 `izukijs-*` 为正式名称，并额外保留一份
`app-<abi>-release.apk` 副本，供 1.2.0 及更早版本的客户端应用内更新使用。

### 首次使用

1. 打开 App，在「运行 → 权限与能力」按「读取 / 操作 / 附加能力」分组按需开启：
   - **无障碍**：跳转系统无障碍设置开启（读控件树、API30+ 截图、基础手势）。
   - **Shizuku**：先安装并启动 Shizuku，再在 App 内授权（输入注入、截图、Shell）。
   - **无线调试**：Android 11+，开启开发者选项 → 无线调试；Android 17+ 先允许本地网络权限，
     再点「开始配对（通知输入）」并在通知栏输入系统显示的配对码（无需安装 Shizuku）。
   - **Root**：检测 Root 并通过 `su` 授权。
   - **蓝牙 HID**：扫描并连接外部 HID 数位板狗（固件见
     [IzukiJS_HID](https://github.com/BUGJI/IzukiJS_HID)）。
   - **USB HID**：将兼容固件的 USB HID 板用数据线连接到手机（需支持 USB 主机模式；固件见
     [IzukiJS_USB](https://github.com/jokezc/IzukiJS_USB)），在「权限与能力 → 操作」的
     「USB HID」卡片点「连接 USB」并在系统弹窗中允许访问。
   - **附加能力**：分为系统权限（通知权限、悬浮窗、蓝牙、本地网络、精确闹钟、安装未知应用、
     修改系统设置、后台保活）与脚本能力（应用列表、脚本网络）。
   - 运行超时、保持唤醒、快捷磁贴与自主解锁请到「设置」页配置；通知权限与悬浮窗也可在本页授权。

2. 需要无限截图时，在「权限与能力」中授权「屏幕捕获」一次并开始。
3. 在「脚本」页新建脚本，编辑并运行；编辑器支持 JS 语法高亮、查找替换、撤销重做、
   API 补全与版本历史，脚本支持标签与按名称 / 标签搜索。
   可在脚本中心将常用脚本「钉到磁贴」或加入定时任务。

> 提示：脚本运行时可以收回非必要权限，只保留当前脚本真正需要的模式，减少不必要的权限占用。

## 脚本示例

```js
// 打开应用 → 等待登录按钮 → 点击
app.launch("com.example.app");
sleep(1500);

var hit = ocr.find("登录");
if (hit) {
  click(hit.x, hit.y);
  log("已点击登录 @ " + hit.x + "," + hit.y);
} else {
  toast("未找到登录按钮");
}

// 读控件树点击
if (selector.existsById("com.example.app:id/confirm")) {
  selector.clickById("com.example.app:id/confirm");
}

// 卡住时交给 AI 脱困
if (ai.available()) {
  ai.run("关闭广告弹窗并回到首页。屏幕文字：" + ocr.recognize(), {
    maxSteps: 6,
    onTool: function (name, args) { log("→ " + name + " " + args); }
  });
}
```

完整 API 见 [`docs/SCRIPT_API.md`](docs/SCRIPT_API.md)。

## 文档

完整索引与「按任务查找」见 [`docs/README.md`](docs/README.md)。所有开发文档为简体中文。

### 使用与脚本

| 文档 | 内容 |
|---|---|
| [`docs/AGENT_OVERVIEW.md`](docs/AGENT_OVERVIEW.md) | 面向 AI Agent 的功能与开关总览：界面布局、各开关作用与影响 |
| [`docs/SCRIPT_API.md`](docs/SCRIPT_API.md) | 脚本 API 速查：全局函数、输入、选择器、找图、OCR、AI 等 |
| [`docs/LEGACY_COMPAT.md`](docs/LEGACY_COMPAT.md) | AutoX / AutoJs6 / Auto.js 旧脚本迁移：兼容模式、支持范围与诊断 CLI |
| [`docs/TOOLS.md`](docs/TOOLS.md) | 工具与权限说明：控制模式、持续录屏、调试悬浮窗、定时任务、日志 |
| [`docs/CONTROL_MODES.md`](docs/CONTROL_MODES.md) | 控制模式能力矩阵、授权风险、手势 / 按键限制 |
| [`docs/CAPABILITY_SECURITY.md`](docs/CAPABILITY_SECURITY.md) | 脚本能力风险分级、敏感 API 映射、运行时闸门与撤销 / 拒绝语义 |
| [`docs/MCP.md`](docs/MCP.md) | MCP 服务器：启用、客户端配置、工具与资源、安全说明 |
| [`docs/BLE_HID_PROTOCOL.md`](docs/BLE_HID_PROTOCOL.md) | 蓝牙 HID 控制协议：GATT 服务、帧格式、坐标映射、连接流程 |

### 开发与维护

| 文档 | 内容 |
|---|---|
| [`CONTRIBUTING.md`](CONTRIBUTING.md) | 环境、构建、测试、代码风格、提交与 PR |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | 分层、包职责、脚本运行链路、数据与线程模型 |
| [`docs/EXTENDING.md`](docs/EXTENDING.md) | 新增控制后端、脚本 API、MCP 工具、pipeline 识别 / 动作 |
| [`docs/CAPABILITY_CONTRACT.md`](docs/CAPABILITY_CONTRACT.md) | 传输无关的控制后端能力契约、发现 / 失败语义与一致性套件 |
| [`docs/TESTING.md`](docs/TESTING.md) | 测试分层、现有覆盖、录制回放回归、设备矩阵 |
| [`docs/DEVICE_MATRIX.md`](docs/DEVICE_MATRIX.md) | 真机兼容性矩阵、场景清单、结果模板与最小冒烟流程 |
| [`docs/RELEASING.md`](docs/RELEASING.md) | 版本号、签名、CI、Release 流程 |
| [`docs/PERF.md`](docs/PERF.md) | 性能基线：指标含义、采集开关、对比场景与 adb 查看方式 |
| [`CHANGELOG.md`](CHANGELOG.md) | 版本变更记录 |

## 项目结构

```
app/src/main/java/com/benton/izukijs/
├── ai/            # AI Agent：配置、客户端、工具调用、提示词
├── mcp/           # MCP 服务器：JSON-RPC 协议、HTTP 传输、工具与资源
├── controller/    # 控制抽象层与各后端实现
│   ├── accessibility/  # 无障碍
│   ├── adb/            # 无线调试
│   ├── shizuku/        # Shizuku
│   ├── root/           # Root
│   ├── hid/            # 蓝牙 HID（协议 / GATT 客户端 / 控制器）
│   ├── usb/            # USB HID（兼容固件见 IzukiJS_USB）
│   ├── record/         # 操作录制 / 回放
│   └── shell/          # 命令后端
├── runtime/       # QuickJS 运行时与脚本 API 绑定（runtime/api）
├── pipeline/      # MaaFramework 风格声明式流水线
├── virtualscreen/ # 后台虚拟屏：设置、帧源、预览渲染与生命周期
├── privileged/    # Shizuku UserService、AIDL、虚拟屏 / 解锁特权实现
├── ocr/           # 本地 MLKit / 在线 OCR 引擎
├── vision/        # 统一识别：找图 / 找色 / 特征 / OCR 后处理 / And-Or / ONNX
├── service/       # 前台服务：脚本、悬浮窗、调试叠加、录屏、通知监听、快捷磁贴
├── schedule/      # 定时任务与开机重注册
├── flow/          # 多脚本串行编排
├── subscription/  # 脚本订阅同步
├── notification/  # 本地通知与远程推送渠道
├── update/        # 应用内更新
├── data/          # 脚本仓库、历史、环境变量、编辑器设置
├── developer/     # 开发者选项与运行时调试参数
├── backup/        # 配置导出 / 导入 / 重置
├── security/      # 密钥加密
├── di/            # Koin 依赖注入与容器模块
├── i18n/          # 中英文本地化与语言切换
├── core/          # 日志、性能、网络、权限、存储等基础设施
├── ui/            # Compose 界面（run / scripts / editor / settings / pip / ...）
└── model/         # ControlMode / Capability 等

app/src/main/cpp/  # QuickJS 中断回调 JNI 垫片
app/src/main/assets/runtime/prelude.js  # 脚本门面层
```

仓库根目录还包含 `tools/autojs-compat/`（Auto.js 旧脚本诊断 CLI）与 `scripts/`（版本与文档检查脚本）。

完整包职责、关键链路与持久化位置见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)。

## 技术栈

- Kotlin 2.5.0 · Jetpack Compose（Material 3）· Navigation Compose
- [QuickJS-Android](https://github.com/taoweiji/quickjs-android)（`com.github.hjhrq1991:quickjs-android`，采用 16KB 页大小兼容的修复分支，经 JitPack 分发）
- [Shizuku](https://shizuku.rikka.app/) · OpenCV · MLKit 中文文字识别
- Kotlin Coroutines · Timber

## 安全

- **本机生成、本地加密**：MCP 访问令牌在设备本地生成，经 Android Keystore（`SecretCipher`）
  加密存储，不会上传到任何服务器；可在设置页「重新生成」以轮换。
- **网络监听**：MCP 默认「仅本机」（配合 `adb forward`），也可切换为局域网
  （同一 Wi-Fi 下的设备可访问）。任何持有令牌者都可读屏并控制设备，请仅在可信网络中使用。
- **默认最小权限**：`shell` 与脚本执行默认关闭，需在设置页显式开启；高危命令默认拦截。
  完整说明见 [`docs/MCP.md`](docs/MCP.md)。
- **锁屏凭据**：自主解锁的 PIN 与锁屏录制结果使用 Android Keystore 加密，仅保存在本机，
  不写入日志，也不参与系统自动备份或配置导出。

## 反馈与交流

- 遇到问题或有新功能建议，欢迎提交 [Issue](https://github.com/BUGJI/IzukiJS/issues)。
- 欢迎加入交流群 [1081037168](https://qm.qq.com/q/88YNoznH5m) 一起讨论。
- 想参与贡献请先阅读 [`CONTRIBUTING.md`](CONTRIBUTING.md) 与 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)。

## 许可证

本项目基于 [GNU General Public License v3.0](LICENSE) 发布。

```
Copyright (C) 2026 BUGJI

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.
```
