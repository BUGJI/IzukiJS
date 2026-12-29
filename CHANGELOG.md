# 更新日志

本项目的所有重要变更都会记录在此文件。

格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，
版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [未发布]

### 新增

- 新增 `ocr.findBatch(queries, options?)`，同一帧的多个关键词共用一次截图、识别和行合并，按输入顺序返回命中或空值。

### 修复

- 修复关闭项目文件选择器或改选其他文件后，迟到的读取结果覆盖当前编辑区的问题。
- 修复自动保存未完成时撤销并返回仍留下旧内容的问题。连续返回只退出一次，写盘期间继续输入会留在当前编辑器。
- 修复编辑器页面重建时，原项目文件已丢失或项目入口已改变，导致草稿写入其他文件的问题。读取失败时保留草稿，可重试或另存为副本。
- 修复不同脚本共用版本历史，导致保存、重命名或删除一个脚本时影响另一个脚本的问题。归属不明的旧记录可单独查看。
- 历史版本恢复前如无法留档当前内容，编辑器会提示并终止恢复。时钟回拨时不会立即清理刚保留的备份。
- 修复项目入口重新打开后历史不一致的问题。改名失败时保留原历史，项目内改名遇到同名文件时不再覆盖目标。
- 编辑器从光标运行时支持单独回车和 Unicode 行分隔符，换行后不再提示上一行的 API 补全。补全后立刻输入可以单独撤销。
- 修复最新排队保存被取消后，较早的保存请求可能一直等待的问题。队列在写入完成后不再保留各文件的全文。
- 修复多笔画手势在可用无障碍后端存在时仍被 HID 顺序执行的问题。支持逐点命令的 Root、Shizuku 和无线调试可回放单指折返与停顿，分段执行失败会停止并返回 `false`。
- 修复蓝牙 HID 轨迹帧可能超过协商 MTU 的问题。蓝牙和 USB HID 在队列空间不足时整组拒绝，避免只排入前半段轨迹。
- 修复统一识别 `TemplateMatch` 在重复纹理挤满候选时可能漏掉独立目标的问题。多模板和多区域仍按全局分数去重。
- 修复重复纹理占满找图候选时 `findAllImages` 与多结果 `matchBatch` 漏掉独立目标的问题。
- 修复日志末尾的换行占用一条记录、读取最近一条时可能返回空串的问题，保留恰好落在读取窗口边界上的完整记录。
- 修复 Auto.js 兼容模式按图片找图、找色时忽略指定区域，以及颜色常量和像素整数被误解析的问题。文件找图与找色接口支持可选区域，仍返回原图坐标。

### 优化

- 版本历史预览只读取首行开头，自动留档在节流期内跳过上一版全文读取。
- 统一识别使用空间网格加速大量分散候选框的去重。组合识别 `And` / `Or` 在一次调用内复用相同区域和预处理的 OCR 行，保留各自的正则与阈值。
- 日志查询从末尾按需读取完整行，命中足够记录即停止。OCR 坐标校验直接复用合法文字块，仅在裁剪或丢弃时构建新列表。
- 持续录屏下的小区域找色可直接读取缓存帧中的区域像素，避免额外复制整屏。保留悬浮窗、脚本录制采样和虚拟屏继续使用常规截图。
- OCR 模糊查找对长行使用滚动数组计算最小编辑距离，减少子串与临时数组分配，保留精确匹配优先和短行整行比较规则。
- OCR 文字块合并时增量维护行边界，减少密集文字页面上的重复遍历。

## [1.2.8] - 2026-12-25

### 新增

- QuickJS 执行生命周期新增显式状态机 `JsLifecycle`（启动前停止直接跳过、结束 / 关闭后丢弃残留回调、幂等清理），补充 JVM 状态机单测与真机 `QuickJsInterruptInstrumentedTest`（无限循环中断、native 阻塞取消、失败加载后重建）。
- 脚本能力风险分级与运行时闸门：`ScriptCapabilityPolicy` 映射命名空间 / 方法到读取 / 操作 / 敏感 / 高危，`ScriptCapabilityGate` 在注册与 `QuickJsBridge` 每次调用前校验声明 / 授予 / run 存活，新增 `CAPABILITY_SECURITY.md`。
- `ScriptApiCatalog` 增加 `stability` / `availability` 元数据并补充 API 稳定与兼容策略、行为一致性测试（`ScriptApiCompatibilityTest`）。
- `ControllerManager` 显式后端状态与选择诊断（`diagnose` / `diagnostics`）、并发刷新版本校验、`shutdown`，补充权限丢失 / 重连 / 停用 / 并发测试；控制后端能力契约与共享一致性套件（`CAPABILITY_CONTRACT.md`、`BackendConformanceSuite`）。
- 新增真机兼容性矩阵、结果模板与最小冒烟流程（`DEVICE_MATRIX.md`）。
- 找图扩展选项新增 `preprocess: "color"`：按目标色 `color` ± `colorTolerance`（默认 40，或用 `colorSim` 换算）
  把模板与屏幕区域转成 0 / 255 掩码后再匹配（同 A01 序点 inRange）；模板变体缓存键包含目标色与容差。
- 脚本新增 `images.matchBatch(items, options?)`：一次截图上匹配最多 64 张模板，返回 `seq`、每项 `matches`
  与低于阈值也给出的 `best`；同区域同预处理只预处理一次（帧内缓存 64 MiB 预算），单项失败不影响其它项，
  脚本停止时在项与项之间提前结束（`STOPPED`）；一批模板多于模板缓存容量时临时抬高容量，避免每轮重新读盘。
  可用 `options.path` 在图片文件上匹配。
- 脚本新增 `device.fontScale()` 与 `device.densityDpi()`，便于脚本在启动时校验字体缩放和屏幕密度。
- 脚本新增 `performance.now()`：基于 `SystemClock.elapsedRealtimeNanos` 的单调毫秒时钟，以脚本启动为 0，不受改系统时间或网络校时影响。
- 脚本新增 `images.fingerprint(regions)` 与 `images.hammingDistance(a, b)`：一次截图为多个区域计算 64 位稀疏均值哈希，
  画面未变化时可跳过 OCR / 找图。
- `images.findImage` / `images.findAllImages` 新增可选 `options`：`preprocess`（raw / gray / binary）、`baseWidth`
  （按短边比例缩放模板并缓存）与 `coarse`（0.75 倍粗搜后全尺寸复核）；不传时行为不变。
- 脚本新增 `images.frameSeq()`：持续录屏帧序号（取帧计数 + `OnImageAvailable` 回调计数），不截图即可判断
  「自上次处理以来是否有新帧」；非持续录屏来源返回 `-1`。`images.fingerprint` 结果新增 `seq`，
  OCR 结构化结果（`recognizeBlocksJson` / `recognizeBlocks` / `lines`）在截图来自持续录屏时新增 `frameSeq`。
- `images.fingerprint` 在持续录屏来源下改走零拷贝读帧：新帧只转换一次并直接作为缓存帧，无新帧时直接读缓存帧，
  不再为每次调用复制整帧（1080×2400 约 10 MB/次）。
- 找图拒绝预处理后为纯色（零方差）的模板：此前 `TM_CCOEFF_NORMED` 会让这类模板在任意位置得 1.0 而误命中；
  现在 `findImage` 返回 `null` / `findAllImages` 返回 `[]` 并警告一次，`matchBatch` 该项返回 `TEMPLATE_CONSTANT`。
- Auto.js 6 兼容模式下 `images.findImage(path, threshold, region, options)` 不再丢弃第 4 个参数 `options`。
- 进程级模板缓存新增 128 MiB 字节上限（与条目数上限同时生效），大模板不再因条目数未满而长期驻留；
  模板未缓存时先读图片头，放不进查找区域的模板不再解码进缓存。
- `images.findImageInRaw` 与 `images.matchBatch({path})` 读取的图片文件改为反预乘 alpha 并视为不透明，
  与模板解码规则一致；此前半透明像素被预乘变暗，图片与自身匹配也可能失败。
- 蓝牙 HID：连接后读取板子的标准 Device Information 固件版本（GATT 0x2A26），在权限页
  「蓝牙 HID」卡片标题后以灰字显示（如 `1.0.0`）；未连接或固件不支持时不显示。
- 权限页「读取状态」「操作状态」后的状态块可点击，直接跳到对应的 Tab。
- 新增 [docs/REMOTE_API.md](docs/REMOTE_API.md)：设备主动外连的远程控制协议契约，
  覆盖配对鉴权、控制 / 脚本 / 配置 / 文件 / 投屏接口、批量控制与安全模型。
- 新增「设置 → 远程控制」基础框架：服务器地址 / 设备身份、授权预设、`wss` 长连接、
  指数退避重连与前台服务保活；控制面、文件与投屏方法仍在实现中。
- 新增「一键全部授权」：批量场景下快速授予全部远程能力；弹窗逐条列出高危项并要求
  勾选风险确认，服务器无法远程请求或提权，可一键收回全部授权。
- 远程配置新增 `remote` 备份段（不含设备密钥 / 恢复令牌）。
- 远程控制面接入：`tool.call` 直通 MCP 工具，新增 `observe.*` / `input.*` /
  `app.*` / `session.*` 原生方法；与 MCP 共用单线程设备队列，写操作支持 `op_id`
  幂等，超过同步窗口返回 `running + request_id`，并可订阅运行完成事件。
  文件、设置、电源与投屏方法仍在实现中。
- 远程设置管理接入：`settings.schema/get/set/reset/export/import/action` 从配置备份
  注册表派生，密钥只返回 `***`、回写掩码保持原值；高危设置需要 `settings.dangerous`，
  导入 / 重置 / 轮换令牌 / 清凭据等通过通知栏本地确认。远程不能修改远程连接自身配置。
- 远程文件管理接入：`file.*` 支持 app / scripts / projects / sdcard 作用域、
  目录浏览、读写、复制 / 移动 / 删除，以及 64 KiB 二进制分块上传下载与 ack 窗口；
  路径经 canonicalPath 防越界与符号链接逃逸，凭据 / 配置 / 审计文件默认拒绝。
  APK 安装 / 卸载通过 Shell 执行，需要 `app.dangerous`。
- 远程投屏接入：缩略图墙按 1~4 fps 抓帧并 JPEG 编码，走 `THUMBNAIL` 二进制帧；
  选中设备可按需开 H.264（默认 720p / 15fps / 2 Mbps），MediaCodec ByteBuffer 编码，
  不替换 MediaProjection 的 VirtualDisplay，因此流期间截图 / OCR / 虚拟屏仍可用。
  视频按 ack 窗口丢帧，支持主动请求关键帧。
- 新增 `server/` Node/TypeScript 控制器参考实现：设备主动 WS 网关、enroll 配对、
  控制器 REST/WebSocket、批量命令、mDNS 发现、配对码生成与审计；附带 Dockerfile、
  Compose 和冒烟脚本。部署与接口见 [docs/REMOTE_SERVER.md](docs/REMOTE_SERVER.md)。
- 远程配对增强：支持 JSON / `IZUKI1:` 压缩串 / `izukijs://pair` 深链导入、相机扫码、
  enroll 短期令牌换取设备密钥，以及局域网 mDNS 发现控制器。高危 / 全量授权仍需本地
  勾选确认；网络切换时取消退避立即重连。
- `RemoteLinkManager` 注册默认网络回调：网络断开关闭旧 socket，新网络可用时立即重连。
- 「权限与能力 → 操作」在蓝牙 HID 下方新增 USB OTG 连接、授权和状态；「设置 → 控制后端」在操作优先级下方提供独立的「点击方式」及原生触屏自测。默认沿用操作优先级；选择仅 USB OTG 后坐标点击仅走 USB，
  限亮屏的默认竖屏主屏，不回退其他后端；复杂手势和蓝牙 HID 不变。
- 脚本新增 `permissions.usbOtg()` 查询实际可用性；普通 `click(x, y)` 的 USB 板端发送回执不等于 Android 已收到触摸。
- USB OTG 协议 v2：板端新增单触点 `DOWN` / `MOVE` / `UP`（逐条回执、3 秒无指令或主机断开自动抬起），
  握手时以 `IZUKI-CAPS` 声明能力，`TAP` 保持兼容。开启「仅 USB OTG」后 `longClick` / `swipe` 也仅走 USB：
  单在途有界队列、约 40 ms 一步插值、失败即抬起；旧固件返回 `false` 并提示更新，不用点击模拟。
- USB HID 长按由板子计时（固件 1.2.0 起）：20~3000 ms 的 `longClick` 发一条带时长的 `IZUKI-TAP`，
  板子按住到时自己抬起，只需一次往返；握手时从 `IZUKI-INFO` 的 `hold=` 读取上限，更长的长按和旧固件
  仍用 `DOWN` / 保活 `MOVE` / `UP`。
- USB HID 运行日志新增「板端状态」：连接成功及点击 / 长按 / 滑动失败时读一次板端 `IZUKI-STATUS`
  （固件 1.1.0 起），记录阶段、送达报告数、失败、看门狗抬起和丢弃输入计数。

### 变更

- 「设置 → 悬浮窗与虚拟屏 → 悬浮控制条」新增「截图时保留悬浮窗（不闪烁）」开关（默认关闭，
  纳入配置备份 `runtime.overlayKeepVisible`）：开启后截图不再隐藏日志悬浮条 / 调试面板 /
  `floaty` 窗口，而是在截图中把悬浮窗区域涂黑后再交给 OCR / 找图等，悬浮窗正下方内容
  无法识别；点击 / 滑动 / 手势只有命中悬浮窗时才临时隐藏。高频轮询脚本不再闪烁，也不再
  因隐藏 / 恢复产生额外画面帧。脚本可用 `floaty.keepVisibleOnCapture()` 只读查询。
- USB HID：脚本停止导致的点击 / 长按等不到回执不再判定为断线、作废连接；确实无回执才按断线处理。
- 远程控制页拆分为「概览 / 连接与配对 / 远程授权」三页：概览只保留连接状态、设备身份与
  入口；扫码 / 粘贴 / 局域网发现与手动 `wss` 地址、enroll 令牌集中到连接页，发布版对
  mDNS 发现的明文 `ws://` 直接标注并禁用；授权按能力分组、高危组默认折叠。
- 新增 OkHttp 依赖，用于远程控制的 `wss` 连接、TLS 与心跳，避免手写安全敏感的
  WebSocket 协议栈。
- 远程控制入口收拢到「设置 → 调试」：普通设置与搜索不再显示，需先解锁开发者选项；
  远程已启用但开发者选项未解锁时，仍在扩展分组保留降级入口，避免无法查看状态或关闭
  后台连接。
- 远程协议文档标注 `power.*` 与 `session.env.set` 为当前版本未实现，并新增文档与
  `RemoteMethodSupport` 的一致性测试；`session.env.set` 按文档补充 `settings` 授权。
- CI 新增 Node 测试任务（`server/` 与 `tools/autojs-compat/`），dependabot 覆盖
  `server/` 的 npm 依赖。
- 通知渠道发送实现拆分为独立 sender，并通过 `NotifyTransport` 注入传输层；
  新增 `NotifySenderTest` 覆盖 Webhook / Bark / Telegram / 钉钉 / 飞书 / Gotify。

- 构建：`compileSdk` 升到 37.1（Compose 1.13 / BOM 2026.11.01 的 AAR 元数据要求），
  CI 与构建文档同步改用 `platforms;android-37.1`。

### 修复

- 修复持续录屏取图失败后可能返回旧图的问题。结构化 OCR 增加画面均匀度提示。
- 修复屏幕截图带行填充时 RGBA 字节序错位、红蓝通道互换的问题。
- 远程连接在旧 socket 的 `onClosed` / `onFailure` 回调中增加 generation 校验，避免被
  服务器以 `4404` 取代的旧连接把已经建立的新连接置为 `desired=false` 并取消新投屏流。
- ADB 配对页与远程连接页的端口 / 配对码 / enroll 令牌改用可保存状态，旋转或分屏重建后
  不再丢失输入。
- 内置脚本首次释放失败时不再写入「已释放」标记，下次启动会重试，避免磁盘或权限问题
  导致内置脚本永久缺失。
- 脚本运行结束回调统一走同一处日志与异常保护，正常结束、回滚和取消排队不再各自维护
  一份重复逻辑。
- 蓝牙 HID：蓝牙关闭时暂停后台自动重连，避免每三秒刷出等待重连日志；保留设备记忆、手动连接提示及蓝牙重新开启后的自动重连。
- 修复远程控制授权校验：每个远程方法 / `tool.call`（含 `batch` 内嵌动作）按当前
  `RemoteConfig.grants` 求差集判断，缺少授权才返回 `grant_required`；补齐
  `notification_action` 的 `input` 授权映射。
- MCP 与远程审计脱敏补齐 `pin` / `pincode` / `passcode` / `credential` / `private_key`
  等键，并统一工具日志摘要与审计日志的敏感键识别；新增 `McpHttpHandlerTest` 固化令牌
  校验与轮换行为。
- 新增 [docs/SECURITY.md](docs/SECURITY.md)，整理 MCP / 远程 / 脚本的信任边界、网络暴露
  默认值、令牌轮换与吊销、限流评估及审计脱敏规则。

- USB OTG：连接时仅对 CDC 控制和数据接口允许解除内核驱动占用，修复自动绑定 CDC ACM 的手机上接口申请失败；不接管 HID 触屏接口。新增不含设备标识或协议内容的分阶段连接日志。

## [1.2.7] - 2026-11-20

### 新增

- 新增可配置脚本根目录：默认仍为应用私有目录，可在「设置 → 存储 → 脚本目录」切换到
  共享存储并在其下使用 `scripts/` 与 `projects/`；外部目录需要「全部文件访问」。
  切换时可选择复制现有脚本，逐文件不覆盖；脚本历史仍留在应用私有目录。
- 新增 Auto.js / AutoX / AutoJs6 经典 v6 脚本的兼容模式：脚本首行 `// @compat autojs6`
  后加载加法式门面，支持 `device.width` 属性写法、`toastLog`、`click(text)`、
  `press(x,y,duration)`、`files.*`、`http` 响应对象、`auto.waitFor()` 等。
- 兼容模式补齐 `text/desc/id/className/packageName` 选择器链与 `UiObject` 基本属性 /
  动作，`setTimeout` / `setInterval` 在 `sleep` 与脚本收尾阶段协作执行；`setText`
  替换、`input` 追加焦点输入框。
- 兼容模式新增 `Image` 对象（read/save/pixel/getSize/clip/resize/captureScreen）、
  `storages.create` 命名存储、`dialogs.alert/confirm/prompt/select/multiChoice`、
  `events.on/once` 轮询桥。
- 兼容模式补齐 `auto.service` / `auto.windows`（窗口门面）、`auto.dump`
  （`json` / `text` / `xml`，支持 `maxDepth` / `maxNodes` / `visibleOnly` / `properties`）、
  `files.getSdcardPath()` 与 `automator.captureScreen()`。
- 兼容模式继续补齐常用门面：`auto.explain` / `auto.isRunning`、`colors.rgba` / `toInt` /
  `toHex`（`argb` 支持单参数）、`files.createWithDirs` / `removeDir`、
  `dialogs.singleChoice` / `rawInput` / `input`、`events.onKeyDown(key, cb)` /
  `onKeyUp(key, cb)` 按键过滤，以及 `images.requestScreenCaptureAsync`。
- `device` 新增媒体 / 通知 / 闹钟音量、屏幕亮度与模式、`vibrate` / `cancelVibration`。
- 新增 `sensors` 命名空间（`// @need sensors`）：`registerRaw` / `pollRaw` /
  `unregisterRaw` / `unregisterAllRaw` / `listRaw`，兼容层提供
  `sensors.register(...).on('change')` 轮询桥接与 `sensors.delay`。
- 「权限与能力」页新增「修改系统设置」卡片，用于授权 `device.setBrightness`。
- 新增多文件项目：ZIP 导入到应用私有目录，按 `izuki.project.json` / `project.json`
  识别入口，支持相对 `require`、`index.js`、JSON 模块与 `package.json` main；
  编辑器「项目文件」可切换入口与模块，批量导出包含完整项目目录。
- 编辑器检测 Auto.js 风格写法并提示启用兼容层；`"ui";` UI 模式与 Node 引擎指令会
  明确拒绝，避免静默失败。
- 新增 `tools/autojs-compat` 诊断 CLI：`analyze` 生成兼容性报告，`lint` 用于 CI，
  `import` 把目录导入为项目并写入 `izuki.project.json`。
- 新增 [docs/LEGACY_COMPAT.md](docs/LEGACY_COMPAT.md)，记录支持范围、已知差异与路线图。

### 变更

- 兼容层新增 `colors.*`（32 位有符号 ARGB）；`images.pixel` 与 Auto.js 一样返回有符号整数。
- 兼容层 `requestScreenCapture()` 明确只查询是否已授权，不会主动弹出录屏授权框。
- `threads` / `engines`、E4X、Java 互操作等阻断项改为启动时明确拒绝，与诊断 CLI 保持一致。
- 批量导出改为按原始字节打包项目目录，包含图片等非脚本资源。
- 兼容脚本即使声明了 `@need`，也会自动注册兼容门面依赖的命名空间（`images` /
  `storages` / `dialogs` / `sensors` / `fs` / `selector` 等），避免门面静默消失。

### 修复

- ZIP 项目导入时自动给入口补 `// @compat autojs6`，与 CLI 导入保持一致；解压增加单条目
  字节预算并在移动前加文件锁。
- 项目重命名会同步 `izuki.project.json` 的 `name`；项目内文件重命名不再移动到扁平脚本目录。
- `require` 初始化失败会清理模块缓存，避免后续拿到空 `exports`。
- 模块解析不再每次 `require` 全量扫描脚本与项目目录。
- 兼容定时器按下一个到期时间休眠，停止请求立即唤醒，避免 16ms 空转。
- 编辑器兼容性分析改为防抖并离开主线程，避免大文件输入卡顿。
- 图片像素读取缓存最近解码结果；裁剪整图时不再重复 `recycle`，裁剪 / 缩放临时文件改为唯一命名。
- 修正模板字符串 `${...}` 内的 API 调用未被兼容性分析识别的问题。
- 修正比较表达式 `i < list.length` 被误判为 E4X XML 的问题（运行时与诊断 CLI 同步）。
- 修正兼容层 `device` 方法门面丢弃参数的问题（`setMusicVolume(5)` 等现在能正确转发）。
- 修复脚本根目录切到共享存储后，ZIP 导入因暂存目录与目标不在同一文件系统而失败的问题
  （改为复制后删除暂存）。
- 编辑器检测到 `"ui";` 等阻断指令时禁用「启用兼容」按钮，避免写入标记后仍被运行时拒绝。
- 切换脚本目录的运行中检查移入仓库文件锁内，避免检查通过后立刻有新脚本启动。
- 补充选择器诊断摘要中的新增条件（`idContains` / `checked` / `bounds` 等），并下调
  `auto.dump` 单次节点硬上限。

## [1.2.6] - 2026-11-18

### 新增

- 设置「脚本运行」新增「音量键快速停止」：脚本运行期间可按音量加 / 减快速停止，
  支持单击、双击、长按与按键选择。无障碍服务连接时拦截按键且不改变系统音量；
  未连接时由前台服务监听音量变化作为单击降级，双击 / 长按会提示先开启无障碍。
  脚本通过 `press()` 注入的音量键不会触发。
- 配置备份包含音量键快速停止的开关、按键与触发方式。

### 变更

- 依赖注入改为 Koin + `Core / Control / Runtime / Mcp` 四张具名图，`AppContainer`
  只保留兼容属性名；新增单例不再往门面里堆。
- 移除未使用的 Timber、Conscrypt 与 Compose Preview 依赖；lint 的 error 级问题
  现在会阻断构建。
- 本地 `assembleRelease` 在缺少正式签名时直接失败，不再静默回退 debug 签名；
  确需本地验证时显式使用 `-Pizuki.allowDebugReleaseSignature=true`。
- 脚本编辑页的保存 / 改名 / 订阅删除与编辑器撤销重做改由 ViewModel 承载；
  保存流程的仓库写入在 IO 线程执行。
- 虚拟屏控制台拆分为页面 / 预览 / 舞台 / 卡片 / 浮层文件；弹窗、键盘草稿与
  前台应用状态迁入 `VirtualScreenViewModel`。
- 停止用户触摸录制时先等待输入采集协程退出，再补写特权侧剩余事件，避免停止前
  最后几次点击与 drain 并发导致乱序或重复。
- 脚本列表读取与 SAF 导入 / 导出迁入 `ScriptsViewModel`，6 个内联对话框抽到
  `ScriptsDialogs.kt`；仓库与流操作统一在 IO 线程执行。
- 导航图按设置 / 编辑器 / 自动化 / 连接 / 开发者拆分；共享轴过渡与
  Activity 作用域 ViewModelStore 包装改为复用同一份实现。

### 修复

- 终止超时被新脚本顶替时，旧脚本不再误报成功 / 超时，也不会再补发一条结果通知；
  被顶替的运行统一按「已停止」记入历史。
- 持续录屏在授权被系统撤销或启动失败时自动结束后台服务，避免通知栏残留「录屏中」。
- Shell 控制后端按语义映射全局动作（快捷设置 / 电源菜单 / 锁屏 / 收起通知栏），
  未支持的动作返回失败，不再把动作编号直接当作按键码下发。
- 补齐 `selector.longClickByDesc()`，与脚本 API 目录和文档保持一致。
- 并发截图 / 点击会等待同一轮悬浮层隐藏完成，避免截到正在隐藏的悬浮窗；
  有操作在途时也不会提前恢复悬浮层。
- 录制期间的选择器查询、调试布局与图案解锁会自动解包录制代理，不再静默失败。
- 编辑器确认运行、全局环境保存、扫码导入与虚拟屏启动不再在主线程读写磁盘 /
  解析应用信息。
- 脚本运行前清空共享的连续返回计数与前台包名缓存，避免上一次运行的状态影响下一次。

## [1.2.5] - 2026-11-16

### 新增

- 脚本 `notify` 命名空间新增 Toast 读取：`notify.toasts()` / `notify.latestToast()` /
  `notify.toastStatus()` / `notify.clearToasts()`。Toast 从无障碍
  `TYPE_NOTIFICATION_STATE_CHANGED` 事件解析，只需无障碍服务，不需要通知使用权；
  支持按包名与文本包含等待，最多保留最近 50 条，阻塞等待会响应脚本停止。
- MCP `notifications` 工具新增 `action=toast_list` / `toast_latest`，与脚本共用同一份
  Toast 缓冲。
- 选择器可靠性：点击 / 长按会自动向上寻找可点击祖先，新增
  `selector.scrollForward` / `scrollBackward`（优先最大可滚动祖先）。
- 通知动作：`notify.click(key)` / `notify.delete(key)`；MCP 新增写操作工具
  `notification_action`，与只读的 `notifications` 分开。
- 无障碍截图在系统限流时自动重试；`input` 新增通知栏、快捷设置、电源菜单、分屏、
  锁屏与收起通知栏动作。
- 新增 `events` 命名空间：窗口 / 内容变化 / 滚动 / 通知 / Toast / 按键事件，
  支持 `list` / `wait` / `waitIdle` / `currentWindow`；按键只观察不拦截。选择器
  `waitFor` / `waitGone` 改为事件唤醒，静态页面不再空转轮询。
- 新增 `floaty` 脚本悬浮窗：JSON 内容与文字 / 按钮 / 开关 / 进度 / 图片 / 容器，
  按钮与开关动作通过 `actions` / `waitAction` 队列消费；窗口按 runId 归属，
  脚本停止或新 run 启动时自动清理，并接入截图 / 注入前的悬浮层隐藏。
- 选择器新增字符串 DSL（`text=登录 clickable=true`、`text~=登`、`text=/.../i`）、
  `selector.parse` / `explain` / `codegen`；MCP `find` 未命中附带解释，UI 命中附带
  `selector_dsl` / `selector_js`，`ui_dump` 支持 `selector` / `dsl` 并附带 `explain` / `codegen`。
- 内置自检脚本 `self_test.js` 补全回归项：`events` 状态 / 列表 / 等待超时、`floaty`
  创建 / 更新 / 关闭与「更新开关不产生自造 change」、`selector.parse` / `explain` /
  `codegen` / 滚动接口、Toast 读取、`notify.status` 与不存在 key 的 click/delete 失败返回；
  `@need` 同步声明 `events` / `floaty`。

### 修复

- MCP `target=main` 在虚拟屏激活时恢复可用：`ui_dump` / `find` / `ocr` / `click` /
  `wait` 可显式读取或操作主屏，只有 `target=virtual` 才拒绝控件树。
- `click` 在无障碍不可用时回退控件树坐标点击，`by=text` 再回退 OCR；控件树成功但
  0 命中时二次取树，并返回 `tree_nodes` / `dump_ms` / `tree_error` 等诊断。
- `click(hit=true)` 改为返回最深可点击祖先；只命中根节点时返回 `hit=null` +
  `hit_reason`，不再拿根 FrameLayout 冒充命中。
- QuickJS 桥接层按方法形参个数适配实参，`log("x", i, y)` 等多参数调用不再把整个
  脚本运行时打崩。
- `ui_dump` 自适应预算增加 4.5s 硬上限并加快向下收敛；`wait(for=idle)` 在单次
  dump 预算不小于 `timeout_ms` 时直接降级为固定等待。
- 通知监听在权限已授予但服务未绑定时主动 `requestRebind` 并有限等待，列表结果
  返回 `listener_connected` / `rebind_attempted` / `empty_reason`。
- `ocr` 的 ROI 结果新增 `region`，并明确 `image` 与块坐标始终是全屏空间。
- `run_script` 新增 `run_mode` / `wake` / `unlock` / `reuse_virtual_screen` 覆盖项；
  复用已有虚拟屏时不再接管归属或自动停止。
- `click` / `longClick` 的 `target=main` 在只有无障碍 / HID 后端时恢复可用：这类输入
  天然落在主屏，不再要求后端支持 display 定向。
- 悬浮窗创建 / 更新 / 关闭统一投递主线程，修复 QuickJS 线程直接操作 `WindowManager`
  的崩溃；`floaty.update` 更新开关不再产生自造的 `change` 动作。
- `events.clear()` 不再复位事件序号，避免已持有 `afterSeq` 的脚本 / 选择器永远等不到
  新事件；无障碍事件记录过滤密码框的文本变化，只保留「发生过输入」这一事实。
- `notify.status()` / `notify.toastStatus()` 门面返回对象而非 JSON 字符串，并补进脚本
  补全目录；MCP `ui_dump` 移除无实际作用的 `explain` 参数（传 `selector` / `dsl` 即
  返回 `explain` 与 `codegen`），`events.waitIdle` 文档默认超时与实现对齐。

## [1.2.4] - 2026-11-15

### 新增

- 设置「AI Agent」页补齐「默认最大步数」与「允许 Shell（Agent）」开关（此前只存在于配置与
  备份中，界面无法修改）；允许 Shell 时显示 Shizuku / Root 后端就绪状态与授权入口，开启前
  二次确认。新增 OpenAI / DeepSeek / 通义千问 / Ollama 服务商预设，点选填充 Base URL 与模型
  （不改 API Key，覆盖自定义地址前会确认）。
- 「权限与能力 → 附加能力」集中通知权限、悬浮窗、蓝牙、本地网络、精确闹钟、安装未知应用与
  后台保活，并分为「系统权限 / 脚本能力」两组；每项显示实时授权状态并提供对应系统授权入口，
  减少在设置页之间来回跳转。
- MCP 客户端可直接读取开发文档：构建期把仓库 `docs/` 下的 Markdown 复制进
  `assets/docs`，通过 `docs` 工具（`action=list|read`，`offset` / `max_chars` 分页）与
  `izuki://docs`、`izuki://docs/{name}` 资源暴露；索引标题取一级标题，正文按白名单读取，
  不拼接调用方传入的路径。文档为仓库镜像，可能滞后于当前版本。
- 脚本中心新增行内运行按钮：无需进入编辑器即可启动脚本；带 `@env` 的脚本复用运行参数
  对话框，运行中可直接停止。
- 「关于与更新」页重构：新增上次检查时间、更新说明、安装包大小与构建信息，以及开源仓库 /
  问题反馈 / 更新日志 / 文档 / GPL-3.0 许可入口；长按版本号可复制版本信息。
- 新增「仅 Wi-Fi 下载」开关（默认开），移动网络下不再自动下载安装包。
- 后台虚拟屏控制台新增键盘输入：在应用内输入弹窗中键入文本后，通过 `input -d` / 临时剪贴板
  发送到虚拟屏，解决虚拟屏无法弹出系统输入法的问题；文本内容不写入日志。
- 新增「设置 → 脚本运行 → 第二个脚本启动时」策略：拒绝 / 排队 / 终止当前。排队只保留一个
  待执行项（后到覆盖，运行页可取消）；终止会中断当前脚本，15 秒未退出则放弃等待并启动新
  脚本。策略统一作用于手动、磁贴、定时、编排与 MCP；终止后通过 runId 归属隔离通知、虚拟屏、
  前台服务与脚本录制，避免旧 run 收尾破坏新 run。

### 优化

- 后台虚拟屏页面重排：操作栏精简为应用 / 返回 / 键盘 / 截图 / OCR，应用选择并入操作栏并在
  启动后显示当前应用图标；操作栏在横屏 / 16:9 预览时自动两列，停止虚拟屏与停止脚本合并为
  预览底部入口；显示与诊断卡片默认折叠，空闲 / 启动 / 失败占位更紧凑；宽屏改为左预览 /
  右控制两栏。
- `permissions.notifications()` 改为综合应用通知总开关与 Android 13+ 运行时权限，结果更接近
  通知是否实际显示；同时新增 `permissions.localNetwork()` / `exactAlarm()` /
  `installUnknownApps()`。
- 后台虚拟屏页面改为控制台：预览置顶并支持全屏操作，新增应用搜索启动、截图保存与分享、
  文字识别复制、分辨率快捷切换与横竖互换、运行诊断与空闲引导。脚本运行中页面保持只读；
  应用列表受「权限与能力 → 应用列表」开关控制。
- 「运行状态」日志页与编辑器控制台改用单行工具条（搜索 / 级别 / 换行 / 跟随 / 更多），
  日志行高降至 32dp 且仅级别标签着色，关闭换行时可横向查看完整内容；复制改为
  「复制当前结果」，与筛选后的可见列表一致。
- 虚拟屏页面的前台应用查询只在前台时轮询并移出主线程，应用列表改为打开选择器时加载，
  图标跨行复用；关于页图标改为异步解码；日志控制台不再为换行模式创建横向滚动状态。
- 更新下载失败复用检查更新的 HTTP 分类（404 / 429 / 5xx），不再一律显示未知错误。

### 修复

- AI Agent 连接测试不再要求先启用总开关；连接参数变化后旧测试结论会自动清除。
- AI Agent 的 Base URL / 模型 / 自定义 Header 名改为失焦后写入，避免逐字符触发
  SharedPreferences 落盘；系统提示词恢复默认后给出提示。
- 应用内更新在缺少「安装未知应用」权限时不再误报「无法启动安装程序」，改为引导授权并在
  返回后自动重试。
- 下载完成的安装包会校验大小，截断包会被删除并要求重新下载。
- 更新检查 / 下载失败改为按网络、限流、服务器错误等分类的本地化文案，不再直接展示底层
  异常文本。
- 配置备份包含「仅 Wi-Fi 下载」开关，恢复后不再回退为默认值。
- 失焦提交的输入框在编辑期间遇到外部更新（如点选 AI 服务商预设）时以外部值为准，
  不再在失焦或离开页面时把旧草稿写回。
- 终止超时后的旧 run 不能再停止新 run 的虚拟屏、改写新 run 的运行通知；无主启动
  （页面 / MCP）也不会清掉脚本的虚拟屏归属。
- 脚本中心的行内运行按钮不再因为其他脚本正在运行而禁用，改为统一遵循忙时策略。

## [1.2.3] - 2026-11-14

### 升级须知

- 1.2.3 起发布签名证书轮换，旧版本无法覆盖安装：请先在旧版导出配置与脚本，
  卸载后再安装新版本，并重新授予 Shizuku / 无障碍 / 通知等权限。

### 新增

- 脚本中心支持长按进入多选：可批量置顶 / 取消置顶、批量添加或移除标签、导出为单个
  zip、批量删除；删除后一次撤销即恢复全部脚本及其标签、置顶、运行参数、订阅、定时任务
  与编排引用。批量删除只触发一次列表刷新，撤销时脚本以新 id 重建。

### 修复

- 修复 Shizuku 以 Root 运行时后台虚拟屏创建失败
  （`SecurityException: packageName must match the calling uid`）：虚拟屏特权服务在建屏前把
  调用身份从 root 降级到 shell（uid 2000），并按 uid 校验 `packageName`；切换失败时返回
  可操作提示并回退前台，不再直接暴露底层异常。`IVirtualScreenService` 服务版本号 +1，
  Shizuku 会重建仍在运行的旧服务进程。
- 身份切换失败提示改为稳定错误码 + 本地化文案，英文界面不再混入中文原因；非 Root 的
  包名校验失败也不再误报为 Root 身份问题。
- 删除脚本时若文件删除失败，会保留原有标签 / 置顶 / 运行参数并提示失败，撤销时也不会
  生成同名副本；批量删除支持部分成功提示。
- 修复批量删除可能误删无关空编排的问题；批量导出的待导出列表在页面重建后仍可恢复。
- 修复长录制后段页面内容丢失：默认帧上限 800 → 1600，并默认把最长边限制到 960px、
  JPEG 质量降到 82（长录制占用反而下降）；达到上限后继续写 `stale` 截图事件，但不再把
  上限前的旧帧挂到新动作的 `beforeFrame`。页面切换后清空采样索引并强制写新帧，避免
  “新页面显示成上一页”。
- 修复 MCP `recording timeline` 在长录制中只看到前 200 条、且被周期截图淹没的问题：
  默认只返回动作与页面切换，动作行新增 `before_frame` / `after_frame`，并返回
  `has_more` / `next_offset`；`events` 同样补充分页。需要截图行时传 `include_frames=true`。
- 修复停止用户录制时丢失最后几步动作：停止前 drain 特权侧尚未 poll 的触摸，Shizuku
  采集改为单批最多 200 条并返回 `remaining` / `dropped`，积压时连续拉取；控件上下文
  队列改为等待落盘后再关闭。用户录制停止后再导出脚本不再缺步骤。
- 用户录制在页面切换 / 自动跳转时会主动补一张新画面，并等待截图后端产出新帧，
  减少把缓存旧页写进录制。

## [1.2.2] - 2026-11-14
### 修复

- 修复 1.2.1 上所有脚本启动即失败的问题：`VirtualScreenStartHint` 的正则未转义 `}`
  在 Android 的 ICU 实现下抛 `PatternSyntaxException`，导致类初始化失败、每次运行直接报错。
- 脚本运行失败时日志会附带根因（`cause` 链），`ExceptionInInitializerError` 等 message 为空的
  异常不再只显示 `运行出错: null`。
- 修复慢机型上 `ui_dump` / `find(source=ui)` / `click(hit=true)` / `wait(for=idle)` 默认持续失败：
  `uiautomator dump` 首次超时后自动放大到 ×2.5 重试一次，成功后按本机实测耗时（`×1.6`）
  自适应后续预算；超时提示不再一律归因于「界面持续动画」，并会指出可调整的开发者选项。
  `find` 在控件树失败时会返回 `tree_error` 说明原因。

### 测试

- 新增控制后端能力协商、运行互斥 / 停止竞态、运行状态归类与失败根因文案的单元测试；
  控件树预算放大重试逻辑抽成可测的 `TreeProbe` 并补齐超时、deadline 与预算边界用例。
- 补齐 HID 协议编解码、触摸流解析（协议 A/B / 单点）、解锁轨迹归一化、通知签名、
  `@env` 解析、JS 结果构造、时间格式化、正则缓存与密钥降级的纯函数测试。
- 新增 MCP 协议链路测试：JSON-RPC 解析 / 批量 / 通知、版本协商、同步工具绕队列、
  超时转异步句柄、资源读取、参数脱敏与审计落盘；协议层改为依赖
  `McpToolCatalog` / `McpResourceProvider` / `McpAuditSink` / `McpLogSink` 接口。
- 新增编排 / 定时链路测试：步骤顺序、失败继续、缺失脚本、无效 / 停止 / 忙状态、
  手动执行不改调度、条件跳过、事件去抖、停止活动编排、结果通知失败降级。
  执行器改为依赖 `ScriptRunner` / `RunConditions` / `RunUnlocker` / `RunLogSink`
  与轻量仓储接口，并抽出 `RunPreparation` 合并运行参数。
- 新增配置备份 / 重置回滚、脚本名 URL 推断、版本比较、日志总线（容量 / 级别 / 节流 /
  清理）与性能指标环形缓冲 / 分位数的纯函数测试；`LogBus` 抽出可注入时钟、logcat 输出、
  emit 作用域与合并窗口，`PerfMetrics` 的指标累计抽成 `MetricAccumulator`。
- 测试依赖新增 `kotlinx-coroutines-test`，并加入 `FakeDeviceController` / `FakeClock` /
  `FakeMcpCatalog` / `FakeMcpResources` / `FakeAuditSink` / `FakeMcpLogSink` /
  `FakeScriptRunner` / `FakeFlowStore` / `FakeScheduleStore` 共享替身。

## [1.2.1] - 2026-11-14
### 新增

- 通知渠道新增 6 种 HTTP 推送：钉钉群机器人、企微群机器人、飞书群机器人、Server酱、PushPlus、Gotify，
  支持各自的签名、@ 成员与模板参数；渠道配置新增通用 `config` 映射，敏感字段仍经 Keystore 加密。
- `HttpTransport` 支持 URL 内 Basic 认证与 `PATCH` 方法（反射兜底）。
- Bark 渠道增强：支持加密算法（AES-CBC/ECB/GCM）、角标、通知级别、消息链接、持续提醒与验证码自动复制。
- Webhook 渠道增强：支持 `PATCH`、HMAC 签名（`{{timestamp}}` / `{{sign}}` 与 `[timestamp]` / `[sign]`）、
  响应关键字校验，以及 `[title]` / `[content]` / `[from]` 兼容占位符。
- 新增 `inputInfo(text, {verify})`：返回 `{delivered, ok, focused, method, screenChanged, frameSeq, clipboardRestored}`。
  无障碍后端可直接判断可编辑焦点，虚拟屏通过输入前后帧比较辅助判断，避免 `input text` 仅凭 exit code
  就把“没有焦点”报成成功。
- 新增 `ocr.lines()` 行聚合与 `ocr.dedupeLines()` 跨屏去重；`lines` 按阅读顺序合并同一行的多个块，
  支持 `maxGapY` / `maxGapX`。MCP `ocr` 同步支持 `lines=true`。
- 虚拟屏新增 `frameSeq()` / `awaitChange()` / `awaitStable()`；`captureScreen()` 与 `virtualScreen.capture()`
  支持 `{waitNextFrame, afterFrame, waitStable, stableMs, timeoutMs}`，用于等待点击后的新帧或过渡帧结束。
- MCP `virtual_screen action=capture` 支持 `wait_stable` / `stable_ms`，返回 meta 含 `frameSeq`。
- 脚本新增 `device.rotation()`，返回 0 / 1 / 2 / 3，便于在运行中感知横竖屏切换并重算坐标。

### 修复

- 后台模式预创建虚拟屏时会读取脚本中字面量 `virtualScreen.start({...})` 的宽高 / dpi，避免先按设置
  建一次、再被脚本重建；动态参数仍回退设置。
- 虚拟屏分辨率重建日志补充“当前 / 目标”标签。
- MCP `batch` 改为按工具注册表派发，批内可调用 `virtual_screen_input`、`virtual_screen` 等工具；
  仍禁止嵌套 batch。
- 虚拟屏连续 `back()` 后会提示没有 launcher 可能停在空白页；OCR 空结果返回 `empty` / `reason` 并记录警告。
- 脚本 `console.*` 输出现在会进入 `get_run_log` / `read_logs(run_id=...)`：runId 显式注入
  QuickJS bridge，活跃 run 兜底仅在运行中生效，收尾输出仍可补记。
- `text` 使用剪贴板输入后会快照并恢复原剪贴板；后台读取受限无法快照时返回
  `clipboard_restored=false`，不误清用户内容。
- `text(dismiss_ime=true)` 会在 ESC 后校验 IME 状态，失败回退 `back`，不再只凭按键未抛异常就报成功。
- 动画探测阈值改为 `max(16, 采样数/24)`；检测到动画时仍以 2.5s 预算尝试 `uiautomator dump`，
  并区分「动画中 dump 超时」与普通失败。
- `virtual_screen action=start` 启动失败改为返回工具错误（带 `state` / `lastStopReason` / `retryable`），
  不再以 `state=idle` 伪装成功；MCP 增加请求耗时的调试日志。
- `click(by=text)` 的 OCR 兜底路径补齐 `hit_checked` / `hit_reason`，与坐标点击语义一致。
- 持续录屏在横竖屏切换时先等旋转动画稳定，再调整虚拟显示器；稳定窗口内截图自动回退到
  无障碍 / Shell，修复录制帧只占一角、其余全黑或画面不在中心的问题。
- 录制帧标注按横纵两轴分别缩放，并在动作方向与帧不一致时跳过标注，避免标记漂出画面。
- 用户录制在反射读取显示信息失败时改用真实屏幕尺寸与 rotation 回退，横屏触摸不再按竖屏换算。
- 蓝牙 HID 在旋转后重新下发 `SET_RESOLUTION`，绝对坐标点击不再整体偏移。
- 调试悬浮窗 / 悬浮控制条在旋转后重新贴合屏幕并限制拖动范围，避免拖到屏幕外找不回来。
- 设置页「设备」分辨率档位在旋转后重新读取；示例脚本每轮刷新屏幕宽高。

### 文档

- 新增开发者文档：`CONTRIBUTING.md`、`AGENTS.md`、`docs/ARCHITECTURE.md`、
  `docs/EXTENDING.md`、`docs/TESTING.md`、`docs/RELEASING.md`、`docs/README.md`。
- 新增 `docs/CONTROL_MODES.md`，集中维护控制模式能力矩阵、授权风险与手势 / 按键限制；
  README、脚本 API 与工具说明改为链接，减少多处重复漂移。
- `docs/SCRIPT_API.md`、`docs/TOOLS.md`、`docs/MCP.md` 增加目录导航。
- 新增 `scripts/check_docs.py` 并在 CI 中检查相对链接与锚点。

## [1.2.0] - 2026-11-13
### 新增

- 新增统一识别入口 `images.recognize()` / `images.recognizeAll()` / `images.recognizeIn()` /
  `images.recognizeAllIn()`，参数模型对齐 MaaFramework Pipeline：支持 `roi` 负坐标与
  `roiOffset`、`orderBy`、Python 式负 `index`。
- 找图新增 `method`（`5` / `3` / `10001`）、`greenMask`、多模板多阈值与 IoU NMS；
  找色新增 RGB/HSV/GRAY、多区间、`count`、`connected`；新增 `images.compare()` 画面比对。
- 新增 `FeatureMatch` 特征匹配（当前 OpenCV 5 Android 构建支持 SIFT / ORB，抗缩放、旋转、透视）。
- OCR 新增 `expected` 正则、`replace`、`threshold`、`colorFilter`、`orderBy`；
  `ocr.find()` 支持 `{roi, threshold, fuzzy}`，新增 `ocr.recognizeBlocks(options?)`。
- 新增 `And` / `Or` 组合识别与 `subName` 链式 ROI。
- 新增 ONNX Runtime 本地推理：`NeuralNetworkClassify` 固定 ROI 分类与
  `NeuralNetworkDetect` YOLOv8/v11 检测，支持 `labels` / `expected` / `threshold` 与模型缓存。
- `docs/SCRIPT_API.md` 补充统一识别参数、示例与 OpenCV 5 检测器限制说明。
- 新增声明式任务流水线 `pipeline.*`：节点图、`next` / `on_error`、`timeout` / `rate_limit`、
  `jump_back` / `anchor` / `max_hit`、`wait_freezes` 与 MaaFramework 风格识别/动作参数；
  `pipeline.validate()` / `pipeline.dump()` 可用于编辑与调试。
- 新增控制操作录制与回放：`record.start()` / `record.stop()` / `record.list()` 录制操作与截图，
  `pipeline.replay()` 使用录制帧离线运行流水线并校验动作差异。
- 录制格式升级到 v2：事件带 `seq` / `atMs` / `elapsedMs` / `ok`，`screencap` 与 `context`
  成为独立事件；`pipeline.replay()` 支持严格顺序消费截图与动作，并返回结构化
  `mismatchDetails` / `replay` 报告；新增 `record.validate()` 与 MCP `recording validate`。
- 用户录制支持多指手势 / 多指滑动（Shizuku 路径），控件上下文改为异步补全，避免阻塞触摸采集；
  Shell 回退按命令启动时间校准事件时间戳。
- 设置 → 数据新增「录制管理」：查看录制时间、帧数与占用，支持删除单条或清空全部；录制中禁止删除。
- 录制管理支持自定义名称与重命名，详情页可逐页加载更多事件，并为脚本动作显示动作前缩略图。
- 录制详情按缩略图尺寸采样解码，避免长录制打开详情时因全尺寸帧占用过多内存。
- 录制帧数达到上限后不再谎报新画面：后续 `screencap` 标记 `stale`，采样线程停止抓帧，`record.validate` 会给出提示。
- 录制元信息新增 `complete` 标记；进程被杀后列表/详情会按事件文件自动重建统计，不再一直显示 0。
- 导出的脚本骨架只按动作事件计算 `sleep`，补齐 `back()` / `home()` / `recents()` / `press()` 与控件 id 选择器。
- 开发者选项新增「录制截图最长边」，可在保存前缩放录制帧以降低占用。
- MCP 启动/停止用户录制改走录制前台服务，避免后台被系统回收并清理常驻通知。
- 开发者选项新增视觉缓存、流水线默认步数/超时/嵌套深度、录制最大帧数与 JPEG 质量。
- 配置备份补全运行时、语言、开发者参数、MCP 与磁贴设置；开发者 `unlocked` 不参与导出。

### 修复

- 录制目录拒绝 `.` / `..` 与目录逃逸路径；正在录制的条目不可删除，避免误删应用私有目录。
- Pipeline 单文档现在正确解析顶层 `Default` 与识别 / 动作类型默认块，不再把它们当成节点。
- 修复用户录制切换前台应用时 `switch` 事件使用当前时刻、导致时间戳倒退并被 `record.validate` 误报的问题。
- 修复脚本录制的 `framesAvailable` 始终为 true、`frames/` 文件名受系统区域设置影响，以及内部命令黑名单误吞脚本 Shell 动作的问题。
- 修复低阈值找图 / 检测结果在 NMS 阶段被固定 `0.1` 下限丢弃的问题。
- 统一视觉引擎生命周期：脚本结束时释放模板 Mat、ONNX 会话与特征检测器；`pipeline` 复用同一引擎。
- OpenCV 未完成预热时，`images.recognize*` / `compare` / `pipeline` 会同步等待初始化而不是直接失败。
- `record.delete()` 拒绝删除正在录制的目录；录制写入改为单线程队列，避免 JPEG 压缩阻塞脚本。
- 修正 `LongPressKey` / `KeyDown` / `KeyUp` 被静默当成普通按键的问题，明确报告暂不支持。
- MCP 访问令牌不再写入配置备份，导入时保留本机令牌。

### 优化

- 模板缓存改为进程级 LRU，`images.findImage*` 与统一识别共用，容量读取开发者选项。
- `FeatureMatch` 场景特征按 ROI 只计算一次，并复用 SIFT / ORB 检测器与匹配器。
- Pipeline 静态识别参数预编译缓存，减少每轮轮询的 JSON 复制与解析。
- 录制回放增加帧 LRU 缓存；`app.foreground()` 增加短 TTL 缓存，减少重复 usage 扫描。
- 模板缓存改为批量租约 + 引用计数，避免多模板匹配时缓存淘汰释放正在使用的 `Mat`。
- 录制写入拆分为帧锁 / 事件锁，JPEG 压缩不再阻塞事件入队与停止流程。
- OCR 正则按 pattern 缓存，Pipeline 轮询不再每帧重复编译；ONNX 输入张量与 YOLO 后处理减少分配。
- 外部图片解码先读尺寸并按最大边采样，降低超大截图导致 OOM 的风险。
- 修正文档中的 `compareRaw` 返回值、低级找色接口与 Pipeline 动作支持范围。

## [1.1.12] - 2026-11-10
### 新增

- 日志设置页（设置 → 数据 → 日志 → 性能基线）新增性能基线开关与「立即输出」；报告接入应用内日志：
  每次统计写「1 条 `[perf]` 汇总 + 1 条多行明细」，可在日志页筛选、
  导出，MCP `read_logs` 也可读取；logcat（`adb logcat -s IzukiPerf`）输出保留。新增帧分解
  （layout / draw / sync / gpu 等）、内存 / GC / 线程 / FD、日志丢弃与落盘体积、找图找色命中率、
  脚本运行状态等指标，详见 [`docs/PERF.md`](docs/PERF.md)。
- 新增「设置 → 悬浮窗与虚拟屏 → 悬浮控制条」显示模式：不弹出 / 折叠显示 / 展开显示（默认）。
  折叠时只保留标题栏与停止按钮；关闭自动弹出不影响脚本保活与通知栏控制。
- 新增通知系统：设置 → 通知 支持本地系统通知、Webhook、Bark、Telegram、ntfy 多渠道；
  脚本可用 `// @need push` + `push.send()` 主动发送；手动 / 定时 / 编排 / MCP 运行结果
  按级别与来源统一通知（默认仅失败），编排默认只发汇总。渠道密钥经 Keystore 加密并纳入配置备份。
- 脚本新增图色区域识别：`images.findColorRegions()` / `images.findColorRegionsInRaw()` 按连通域返回
  `{x,y,w,h,pixels,cx,cy}`，支持 `minPixels` / `maxRegions` / `region` 过滤；新增
  `images.findColorInRaw()`，可复用指定截图找色。`docs/SCRIPT_API.md` 同步补充
  `ocr.recognizeBlocksJson()` 与原始截图找图/找色接口（#24）。

### 变更

- 设置页整理：性能基线只保留「设置 → 数据 → 日志」入口，首页新增分组图标与「权限与能力」直达项；
  运行、通用、悬浮窗页改为页面级收集状态，减少重复订阅；存储与备份的操作按钮在窄屏自动换行；
  颜色输入框支持回车提交。

### 修复

- 设置页修复：停用控制后端后不再出现在优先级选项中，并同步清除指向它的读取 / 操作 / 单项能力偏好；
  自定义虚拟屏分辨率改为失焦保存，编辑时不再被外部状态回写；环境变量页在备份导入或重置后自动刷新；
  「保持唤醒」标题重复与「悬浮窗与虚拟屏」摘要缺空格一并修正。
- Root / Shizuku 等不支持完整轨迹的后端，`gesture()` 多点轨迹不再被拆成多次独立滑动。
  单个笔画的连续移动段会合并为一次滑动（只保留首尾），避免分页型应用「加个中间点就翻两页」；
  降级丢失中间点或多笔画时改为 warn 提示，并建议直线滑动使用 `swipe()`（#22）。

## [1.1.11] - 2026-11-08

### 新增

- 新增「设置 → 运行 → 性能基线」：采集主窗口帧耗时、截图、找图找色、OCR、日志刷新等指标，
  每 30 秒输出到 logcat（`adb logcat -s IzukiPerf`），用于对比优化前后的运行速度与流畅性；
  详见 [`docs/PERF.md`](docs/PERF.md)。

### 变更

- 高频日志输出更平滑：LogBus 合并窗口由 16ms 放宽到 50ms；悬浮窗日志最多每 250ms 重绘一次，
  折叠或截图临时隐藏时跳过；日志页不在前台时不再订阅日志流。
- 持续截图增加最近帧缓存：画面静止时直接复用上一帧，避免反复重试和回退到较慢的截图后端。
- 找色只读取目标区域像素，局部找色不再复制整屏；找图多结果改为单次扫描匹配矩阵 + NMS，
  不再为每个结果重复全图 `minMaxLoc`。
- 截图前隐藏悬浮层的等待改为等待两帧绘制完成，通常比固定 80ms 更快；虚拟屏预览在没有新帧时
  跳过整帧拷贝与绘制。
- 脚本启动的参数解析、运行历史写入、通知 / 悬浮窗拉起移到后台线程，减少从界面点「运行」时
  的主线程卡顿；脚本启动时按需后台预热 OpenCV 与本地 OCR 客户端。
- 找图 / 找色的内部 DEBUG 日志按类别每 500ms 采样一次，避免高频循环刷屏并降低 logcat / 落盘开销；
  脚本自己的 `console.log` 不受影响。
- 后台虚拟屏新增「设备」分辨率档位并作为默认值：按当前设备方向读取真实宽高与密度，
  长边超过 1920 时等比缩小并同步缩放 dpi，保持逻辑 dp 尺寸不变，改善默认 720P 在
  高分屏上内容拥挤的问题。已保存过宽高 / dpi 的用户保持原设置。

## [1.1.10] - 2026-11-05

### 新增

- 新增「无线调试」控制后端：Android 11+ 可通过系统无线调试配对码与本机 adbd 配对，
  无需安装 Shizuku 即可获得手势 / 按键 / 文本 / 截图 / Shell 能力；支持 mDNS 自动重连
  与手动端口回退。由于部分系统在切换 App 后会关闭系统配对对话框，配对码通过通知栏
  内联回复输入。配对身份保存在 `noBackupFilesDir` 并加密。后台虚拟屏与 Shizuku
  特权解锁仍需 Shizuku。
- MCP 新增自主解锁集成：「允许解锁工具」暴露 `unlock` 工具，可触发一次锁屏解锁；
  「操作前自动解锁」会在主屏读屏 / 控制类工具执行前，若设备锁屏或息屏则先尝试解锁。
  两项均默认关闭，且要求「设置 → 安全解锁」已启用并配置有效凭据。
- 脚本 API 新增 `shell.execResult(cmd)`，返回结构化的 stdout / stderr / exit_code。
- 「设置 → 运行与虚拟屏」新增「尝试显示系统栏」开关（实验性，默认关闭），通过隐藏 flag
  `VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS` 尝试恢复状态栏 / 导航栏 insets。

### 变更

- 设置页补充跨功能入口：安全解锁页汇总 MCP 解锁工具 / 操作前自动解锁状态并可跳转；
  控制后端页、运行设置的虚拟屏开关、MCP 的 Shell 开关在未就绪时可直达「权限与能力」。

### 修复

- `ui_dump` 在持续动画界面上不再固定等待 6s：dump 前用两帧差快速识别动画并直接降级，单次预算降到
  1.5s；`click(hit=true)` 在控件树不可用时返回 `hit_checked=false` + `hit_reason`。
- `find` / `click(by=text)` 会先把同一行的 OCR 块聚合成整行再匹配，`Read timed out` 这类跨块短语
  不再失配；并新增保守的编辑距离容错（`fuzzy`）与 `min_conf` 过滤。
- `shell` 工具返回结构化 `{ok, stdout, stderr, exit_code, elapsed_ms}`，不再丢失 stderr / 退出码；
  Shizuku / Root 后端改为并发排空 stdout/stderr，避免管道写满阻塞。
- `find` / `click` / `wait` 的 `ok` 改为业务成功语义并补充 `matched` / `executed` / `degraded`；
  `wait(for=idle)` 使用硬 deadline，单次 dump 预算不会突破外层超时。
- `notifications list` 支持 `package` / `limit` / `since_ms` / `exclude_ongoing` / `detail`，默认返回
  精简字段，避免一次返回全量通知吃满上下文。
- `run_script` 返回 `run_id`；新增 `get_run_log`，`read_logs` 支持 `level` / `since_ms` / `grep` /
  `run_id`，脚本运行输出可与本次运行配对。
- 新增 `delete_script` / `rename_script`；运行中的脚本拒绝删除或改名。
- MCP 返回统一补充 `elapsed_ms`；工具日志记录脱敏参数与耗时（慢调用 >1s 升 WARN）；HTTP 500 与工具
  异常改为紧凑 JSON，不再向客户端抛 Kotlin 堆栈。
- MCP 服务启动时预热工具目录，降低冷启动首批请求读超时的概率。
- Android 17（API 37）补充 `ACCESS_LOCAL_NETWORK` 权限申请：避免无线调试 mDNS 被系统
  `NsdPickerActivity`（「选择要连接的设备」）拦截并中断配对；MCP 局域网模式缺少权限时不再静默失败。
- 虚拟屏 OCR 结构化结果补充真实 `left/top/right/bottom` 与 `image` 尺寸，越界包围盒会裁剪并标记
  `suspicious`；明确 `x/y` 为包围盒中心，避免被误当成左上角。
- `virtual_screen_input` 输入成功后等待画面重绘再返回，并提供 `frameSeq` / `frameAdvanced`，
  修复输入后立刻截图仍拿到上一帧的问题；`virtual_screen capture` 也支持 `wait_next_frame`。
- 虚拟屏状态新增 `lastStopReason` / `lastStopAt`，实际分辨率会写回设置；激活期间每 30 秒向特权
  服务发送一次心跳，降低后端被空闲回收的概率。
- `info(foreground)` 支持 `target=auto|main|virtual`，虚拟屏激活时不再把主屏应用误报为虚拟屏前台。
- `virtual_screen_input` 的 `home` 键改为返回明确错误（虚拟屏无 launcher）；空屏截图补充启动应用引导。
- 修正虚拟屏控件树报错与文档中误写的 `images`，统一改为 `capture`。

## [1.1.9] - 2026-11-05

### 新增

- MCP 新增 `virtual_screen` 与 `virtual_screen_input` 工具：支持启动 / 停止 / 查询状态 / 截图 /
  启动应用，并在后台虚拟屏上点击、滑动、按键，调用不会改变脚本的全局操作目标。
- MCP 的截图、OCR 与点击支持 `target=auto|main|virtual`，可按需截取并识别后台虚拟屏；
  虚拟屏不支持控件树时明确提示改用 `ocr` / 坐标输入。
- 虚拟屏新增按键输入能力。

### 修复

- 修复脚本 `virtualScreen.awaitFrame` 因 JS 层函数重名而递归调用自身的问题。
- 虚拟屏创建失败时透传底层真实原因，并补充 flag 组合与 DisplayManager 包名 / uid 解析，
  提升 Shizuku 下发虚拟屏在部分 ROM 上的创建成功率。

## [1.1.8] - 2026-11-04

### 新增

- 「设置 → 运行与虚拟屏 → 通知」新增「启用进度通知」开关；脚本可通过 `notify.progress` 更新运行通知的
  标题、文本、阶段、进度、分段、节点、颜色与内置图标。Android 16+ 使用完整
  `Notification.ProgressStyle`（含 `shortCriticalText` / promoted ongoing），低版本自动降级为
  普通进度条。
- 新增 `notify.update` / `notify.reset` / `notify.progressEnabled` 脚本 API。
- 「设置 → 安全解锁」新增「允许设备在锁定时自主解锁」开关（权限与能力页提供状态入口）；在 Shizuku / Root
  下支持滑动、PIN 与锁屏真实触摸录制（图案 / 连续手势 / 多次点击），手动运行与定时任务触发
  前自动尝试解锁。测试解锁会先主动锁屏再走完整链路。PIN 与录制结果均使用 Android Keystore
  加密，并排除系统自动备份。
- 新增「设置 → 运行与虚拟屏 → 后台虚拟屏」：可允许后台虚拟屏、设置默认运行模式与后台分辨率
  （720P / 1080P / 自定义宽高 dpi），后台运行中停在运行页按 Home 可进入系统画中画预览。
  虚拟屏由 Shizuku 特权服务创建，目标应用已在主屏运行时先强停再迁移；脚本可通过
  `// @need virtualscreen`、全局 `virtualScreen.*` 或 `require("virtualScreen")` 使用，
  `@env RUN_MODE=background` 可指定后台运行。虚拟屏上的输入 / 截图会自动定向到对应 display。
- 虚拟屏新增显式目标与捕获 API：`virtualScreen.target('auto'|'virtual'|'main')`、
  `virtualScreen.awaitFrame()`、`virtualScreen.capture(path, source)`，并支持
  `captureScreen(path, 'virtual'|'main')` 一次性指定来源。虚拟屏截图会等待首帧，
  避免刚启动时返回空图；`device.width/height` 与 `app.currentPackage` / `app.openUrl`
  也会跟随虚拟屏目标。
- 原「日志」页升级为「运行状态」页，新增虚拟屏二级页：可查看状态、当前前台应用、实时预览，
  并支持启动 / 停止虚拟屏、停止当前脚本，以及在预览上点击 / 长按 / 滑动操作虚拟屏。
- 后台虚拟屏新增「脚本运行结束后自动销毁」设置（默认开启）。关闭后脚本结束会保留虚拟屏，
  由脚本调用 `virtualScreen.stop()` 或运行状态页手动停止；自动销毁只作用于本次脚本启动 /
  重建的虚拟屏，不会误杀之前保留的实例。
- 脚本默认操作目标按运行模式重置：后台脚本指向虚拟屏，前台脚本指向主屏，避免保留下来的
  虚拟屏把下一次前台脚本的输入带走；脚本显式调用 `virtualScreen.target()` 时不再自动覆盖。

### 变更

- 锁屏录制与自动解锁优先使用 Shizuku UserService 特权进程：直接读取 `/dev/input`
  二进制触摸事件，并通过 `InputManager.injectInputEvent` 回放，避免 Shell `getevent`
  文本格式、`sendevent` 逐事件慢和锁屏状态错位的问题。Shizuku 不可用时仍回退 Shell。
  Android 14+ 建议以 root 启动 Shizuku，否则图形 / PIN 注入可能被系统拒绝。

### 修复

- 运行通知的「停止」按钮现在会同时请求停止脚本，而不只是移除前台服务通知。

## [1.1.7] - 2026-11-02

### 新增

- MCP 新增 `script_write` 工具：可新建或覆盖脚本源码，覆盖前旧内容写入历史版本；单次源码上限
  1 MiB，返回真实脚本 id，补齐「探索 → 写脚本 → 运行」链路。
- 「权限与能力 → 其他」的快捷磁贴支持在 Android 13+ 直接请求添加快捷设置磁贴。
- 定时任务支持点击列表项编辑已有任务。

### 变更

- 各页面统一使用公共页面骨架、确认弹窗与空状态组件；设置页开关行改用统一 `SwitchRow`。
- 色板、HID 操作按钮在窄屏自动换行；设置类页面统一处理键盘遮挡；脚本 / 定时 / HID 列表在宽屏下限制最大宽度。
- 编辑器查找匹配、只读弹窗文案与返回保存行为优化；撤销 / 重做移入「更多」菜单。
- 系统授予类权限改为「状态 + 前往设置」入口，避免开关回弹造成误解。
- 全局环境变量、MCP 黑名单、AI 提示词草稿在旋转后保留；密钥输入统一失焦提交。
- 日志页新增导出入口；运行历史改按脚本 id 关联，重命名后不再丢失。
- 移除未使用的字符串资源，补齐中英文文案。

### 修复

- 修复脚本运行时使用脚本名当 id 读取环境变量 / 运行状态的问题，运行参数与状态现在按脚本 id 正确读写。
- 修复强制亮 / 暗主题下编辑器语法高亮与系统栏图标不跟随应用主题的问题。
- 修复窄屏下自定义主题色色板、HID 操作按钮溢出，以及键盘遮挡底部输入框的问题。
- 修复编辑器加载 / 脚本不存在时缺少返回入口、内容绘制到状态栏下方的问题。
- 修复快捷磁贴、运行超时卡片状态圆点与文案不一致的问题。
- 修复备份导入、AI 提示词重置缺少二次确认的问题。

## [1.1.6] - 2026-10-27

### 新增

- 新增脚本订阅：脚本编辑页「订阅」标签可填写下载链接与同步间隔（最短 15 分钟，0 表示
  仅手动同步），支持立即同步、启用 / 停用与失败原因展示；同步使用 ETag / Last-Modified
  条件请求与内容哈希，远端未变化时不覆盖本地，删除 / 重命名脚本时同步迁移或清理订阅。
- 新增全局环境变量：「设置 → 环境变量」可定义所有脚本共享的变量；脚本编辑页「环境变量」
  标签可单独配置脚本级变量并选择是否合并全局变量，合并顺序为 `@env` 默认值 < 全局变量 <
  脚本变量 < 运行输入。备份导出 / 恢复同样包含全局变量。
- 新增独立脚本编辑页：可修改名称、环境变量与订阅；重命名时自动迁移标签、置顶、磁贴、
  定时任务与订阅。脚本中心右上角新增扫码导入按钮，支持扫描二维码链接导入脚本。
- 脚本中心支持按标签分组：右上角菜单可在「不分组 / 按标签分组」之间切换；分组视图按
  标签名排序，多标签脚本会出现在每个标签组中，无标签脚本归入最后的「未分类」组。
- 原生库启用 16 KB 弹性页大小（`ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES`），适配
  Android 15+ 的 16 KB 页设备。

### 变更

- 运行参数日志只记录变量名，不再输出变量值，避免密钥等敏感信息写入日志。
- 脚本链接导入与订阅共用 URL 校验与文件名解析逻辑。

### 移除

- 移除布局检查器（Layout Inspector）页面及其入口。

### 测试

- 新增环境变量解析、订阅同步与脚本分组单元测试。

## [1.1.5] - 2026-10-23

### 新增

- **死循环可停止 / 运行超时**：通过 JNI 垫片接入 QuickJS 的 `JS_SetInterruptHandler`，
  手动「停止」与运行超时都能打断 `while (true) {}` 这类纯计算死循环；「权限与能力 → 其他」
  新增「运行超时」（不限制 / 10 / 30 / 60 / 120 分钟，默认不限制）。中断回调不可用时自动
  退化为原有检查点停止。
- 新增通用等待：`waitUntil(condition, timeoutMs, intervalMs)` 与 `waitUntilGone(...)`。
- `selector` 新增条件查询与等待：`find` / `findAll` / `nth` / `exists` / `count` /
  `click` / `longClick` / `waitFor` / `waitGone` / `scrollIntoView`，支持 `id`、精确文本、
  包含、正则、描述、类名、`clickable` / `editable`、包名等条件组合，并补充
  `findByTextContains` / `findByTextRegex` / `waitForText` / `waitForId` 等便捷方法。
- 新增脚本网络 `http.*`：支持 GET / POST / PUT / PATCH / DELETE / HEAD、自定义 Header 与
  请求体、超时、重定向开关；全局开关默认关闭，可配置域名白名单。
- 新增剪贴板 `clipboard.get()` / `set()` / `clear()`。
- 图像能力增强：找图 / 找色支持区域参数，新增 `findAllImages`、`findAllColors` 与
  `saveTemplate`（从屏幕裁剪模板）。
- 新增脚本能力声明 `// @need shell, fs`：声明后只注册列出的命名空间，未声明的
  `shell` / `fs` / `notify` / `http` / `clipboard` / `ai` / `app` / `selector` /
  `images` / `ocr` 不再暴露；未知能力会拒绝运行。
- 编辑器新增 API 补全：输入命名空间或函数前缀时在底部显示候选，点击插入。
- 脚本中心支持标签：条目菜单可编辑标签，搜索同时匹配名称与标签，重命名 / 删除时同步处理。
- 编辑器新增版本历史：保存前自动留档旧内容（10 分钟节流、每个脚本最多 20 个版本），
  支持查看时间 / 首行预览并一键恢复。
- 定时任务新增 Cron（五段式，支持 `@daily` 等别名）、事件触发（充电 / Wi-Fi / 解锁）、
  条件过滤（充电 / Wi-Fi / 已解锁 / 指定前台应用）与失败重试（次数 + 间隔）。
- 编辑器新增「从光标处运行」与「变量与状态」面板。
- MCP 新增 `read_logs` 工具、`izuki://audit` 审计日志资源与 `izuki://screenshot` 截图资源；
  工具调用的脱敏审计记录写入私有 JSONL。

## [1.1.4] - 2026-10-16

### 新增

- 「权限与能力」页新增多项能力，均为开关式：
  - **通知监听**（只读 + 清除）：脚本经 `notify.*` 读取通知标题 / 内容 / 包名，支持等待某应用
    的新通知（抓验证码 / 消息触发）与清除通知。
  - **使用情况访问**：脚本经 `app.currentPackage()` / `app.foreground()` / `app.lastUsed()` /
    `app.usageStats()` 读取前台应用与使用记录。
  - **应用列表**：脚本经 `app.list()` / `app.info()` / `app.isInstalled()` 枚举已安装应用
    （需 `QUERY_ALL_PACKAGES`，可在本页开关）。
  - **全部文件访问**：让 `fs.*` 与 `captureScreen(path)` / `images.findImage(path)` 能读写
    共享存储中的任意路径（新增 `fs` 命名空间：读写文本 / 二进制、列目录、复制移动删除等）。
  - **保持唤醒 / 点亮屏幕**：脚本运行期间持有 `WAKE_LOCK`，可选同时唤醒屏幕。
  - **快捷磁贴**：下拉快捷设置一键运行 / 停止「钉到磁贴」的固定脚本（脚本中心菜单可钉选）。
- AI Agent 与 MCP 新增只读 `notifications` 工具，`info` 工具新增 `foreground` / `usage` 查询。
- 首页权限概览卡片下方新增「设备信息」卡片：逐行展示设备型号（手机图标）与安卓版本（安卓 LOGO
  图标），每行为「图标 + 标题 + 内容」。

### 变更

- 重新评估「权限与能力」页核心权限的风险等级：屏幕捕获 风控 低→中（录屏状态会暴露给被录制应用）、
  无障碍 中→高（应用可枚举已启用的无障碍服务）、Root 高→中（能 Root 的用户通常可自行处理检测环境，
  仍保留「门槛高」限制）；HID 去掉「不支持截图与控件树」，并给屏幕捕获补齐优缺点。
- 上述权限的简介与优缺点统一改为能力陈述式文案，去除口语化表述。
- 首页「权限与能力」简化为顶部的权限概览大卡片：标题显示整体授权状态（完整 / 缺少读取 / 缺少操作 /
  未授权），中部展示软件版本，底部以一行文字列出已授权的权限（如「屏幕录制, 蓝牙 HID」），右侧在未
  配置时提示「点击此卡片进入配置」、已配置时显示状态图标；整卡可点击进入配置页，文字始终为白色，背景
  随授权状态变化（未配置为卡片默认底色、缺少能力为黄色、读取与操作均就绪为绿色）。
- 首页顶栏标题由「运行」改为软件昵称（`app_name`，即「Izuki JS」）。
- 设置页重组：主页按「通用 / 控制与扩展 / 数据 / 关于」分组并加分组标题；原「常规」更名「通用」，
  并将「编辑器」并入该页（字号 / 自动保存随之迁移），不再单列入口。
- 「后台保活（电池优化白名单）」从「MCP 服务」迁至「权限与能力 → 其他」，与「保持唤醒」相邻，
  文案改为通用表述（脚本与 MCP 服务均受影响）；此前仅 MCP 用户可见，而脚本在后台同样可能被回收。
- 「控制与视觉」将单一「控制模式优先级」拆分为「读取优先级」与「操作优先级」两档：读取 = 截图 /
  控件树，操作 = 手势 / 指针 / 按键 / 文本 / Shell / 全局动作 / Root，可按「读取走无障碍、操作走
  HID」等方式混合配置。优先级由竖排单选改为 Chip，仅列出已就绪后端，并在卡片下方显示「当前生效」
  后端；「按能力指定优先模式」保留并按读取 / 操作两段展示。设置主页摘要同步为「读取 X · 操作 Y ·
  录屏 Z · OCR W」。
- 控制偏好的持久化与配置备份改为「读取 / 操作」两个字段，并兼容旧数据与旧备份中的单一
  `preferredMode`（加载时自动迁移到两档）。

### 修复

- 修复高版本安卓（Android 14+）授权录屏时启动失败并报「需要先注册 callback」的问题：
  此前在 `MediaProjection` 上先创建虚拟显示器、后注册回调，Android 14 起强制要求先注册
  `Callback` 再开始捕获，否则抛 `IllegalStateException`。现改为先 `registerCallback` 再
  `createVirtualDisplay`。
- 修复详情页「预测性返回」手势动画与返回按钮不一致：手势拖拽时详情页缩成圆角小卡片（
  navigation-compose 对预测性返回的默认过渡为 `scaleOut(0.7f)`），而点返回按钮是横向平移。
  现为 `NavHost` 显式配置 `predictivePopEnterTransition` / `predictivePopExitTransition`，
  与 pop 过渡保持同一套共享轴平移，拖拽过程中当前页随手势横移。

## [1.1.3] - 2026-10-16

### 新增

- 外观新增自定义主题色：从预设色板或 `#RRGGBB` 输入任选一个种子色，自动派生整套亮 / 暗
  Material 3 配色（与「动态取色」互斥，开启动态取色时不可用）。
- 外观新增「纯黑背景（AMOLED）」开关：深色主题下背景与基础表面使用纯黑，更省电。
- 自定义主题色与纯黑背景偏好一并纳入配置备份与恢复。
- 版本检查与可选自动更新：启动时在后台检查 GitHub Releases，发现新版本弹窗提示；
  「设置 → 关于」可手动检查，并可在「应用内更新（下载安装包后调起系统安装）」与
  「跳转 GitHub 下载」之间选择更新方式。自动检查默认开启，更新偏好一并纳入配置备份。

### 变更

- 「权限与能力」页改为「读取 / 操作 / 其他」分组标签，支持左右滑动切换并配切换动画；
  顶部展示读取与操作的整体授权状态，每项权限的说明 / 维度 / 优缺点收进卡片右上角「?」
  的底部弹层，卡片本身只保留状态与操作按钮。同一权限若同时属于多组，会在多个分组下展示，
  授权状态自动同步。
- 底部导航改为可滑动标签（运行 / 脚本 / 日志 / 设置）：左右滑动或点击底栏切换，
  切换详情页时各标签保持组合、状态不丢失，并沿用共享轴滑入动画。

### 修复

- 修复蓝牙 HID 断线后反复刷「HID 连接超时，重新连接」日志：自动重连照常持续，但一轮
  掉线周期内只告警一次，后续重试降级为 DEBUG；重连期间 HID 页面显示「重连中…」并提供
  「断开」按钮，点击即断开并清除记忆的设备（重启也不再自动重连）。另在蓝牙未开启时不再
  反复发起连接，并在 `connectGatt` 抛异常时清理残留实例、置为错误态以避免 GATT 泄漏。
- 修复 Shizuku / Root 下手势降级把「点击」变成「长按」：`gesture` 的降级路径此前把同点段
  一律当长按、又被后端钳到 400ms，脚本用 `gesture` 表达的点击 / 双击（如短视频点赞）会
  全变成长按。现同点段 ≤180ms 判为点击并下发 70~180ms 短按压，更长才按长按处理。

## [1.1.1] - 2026-10-12

### 新增

- 脚本中心支持扫码导入：识别二维码链接并下载脚本。
- MCP 工程化完善：坐标处理、超时控制、连接保活、读屏兜底与工具聚合。

### 修复

- MCP `find` 支持 `source=auto|ocr|ui|both`，纯文字查找默认先走 OCR 快路径（约 0.6~1s），
  未命中再回退控件树，避免在动画界面上白等一次 `uiautomator dump`。
- MCP `click` 坐标点击返回 `hit_checked` 明确标识是否做过命中校验；`docs/MCP.md` 与工具描述同步。
- MCP `text` 支持 `dismiss_ime`，`press` 支持 `esc`，输入后可收起软键盘（`back` 通常无效）。
- MCP 工具调用结果附带 `elapsed_ms`，无需再额外查询 `list_operations`。
- `uiautomator dump` 增加 6s 超时并主动放弃：界面持续动画时不再空转 11s+，超时即终止进程
  并返回失败（`find` 的 `source=auto` 会自然回退到 OCR 快路径）。
- MCP 服务重启改为有界优雅关闭：给在途请求 1s 宽限期完成并写回响应，减少「改配置瞬间
  掐断正在进行的调用」。
- 文档补充本地 OCR 精度边界（`0/O`、`I/l`、简繁易混，勿用于精确匹配）与 `batch` 连续
  UI 操作需显式 `settle` 的提示。

### 构建 / CI

- 修复 Compose 新增的 `LocalContextGetResourceValueCall` lint 报错：界面读字符串资源
  统一改用 `LocalResources.current`，恢复 Android CI 的 `lintDebug` 通过。

## [1.1.0] - 2026-10-08

### 新增

- 新增 MCP 服务器，向外部 Agent 开放设备读屏与控制能力。

### 构建 / CI

- 新增 tag（`v*`）触发的 Release 在线构建与自动发包。
- 修复 `setup-android` 因 tools 包移除导致的安装失败。

## [1.0.0] - 2026-10-08

首个公开版本。

### 新增

- JS 运行时（QuickJS）与脚本中心，支持脚本的导入、编辑与运行。
- 多控制模式与能力协商：无障碍 / Shizuku / Root / 蓝牙 HID。
- 脚本运行参数与状态（`env` / `state` / `module`）。
- 增强 HID / 输入 API，重构权限与导航界面。
- 中英文本地化与界面交互优化。

### 修复

- 修复停止脚本崩溃，并优化悬浮窗与视觉日志。
- 降低编辑器重组，消除脚本列表加载闪烁。

### 其他

- 恢复界面动效并优化设置页布局。
- 交互体验优化与 Android 16 兼容性修复。

[1.2.4]: https://github.com/BUGJI/IzukiJS/compare/v1.2.3...v1.2.4
[1.2.3]: https://github.com/BUGJI/IzukiJS/compare/v1.2.2...v1.2.3
[1.2.2]: https://github.com/BUGJI/IzukiJS/compare/v1.2.1...v1.2.2
[1.2.1]: https://github.com/BUGJI/IzukiJS/compare/v1.2.0...v1.2.1
[1.2.0]: https://github.com/BUGJI/IzukiJS/compare/v1.1.12...v1.2.0
[1.1.12]: https://github.com/BUGJI/IzukiJS/compare/v1.1.11...v1.1.12
[1.1.11]: https://github.com/BUGJI/IzukiJS/compare/v1.1.10...v1.1.11
[1.1.10]: https://github.com/BUGJI/IzukiJS/compare/v1.1.9...v1.1.10
[1.1.9]: https://github.com/BUGJI/IzukiJS/compare/v1.1.8...v1.1.9
[1.1.8]: https://github.com/BUGJI/IzukiJS/compare/v1.1.7...v1.1.8
[1.1.3]: https://github.com/BUGJI/IzukiJS/compare/v1.1.1...v1.1.3
[1.1.1]: https://github.com/BUGJI/IzukiJS/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/BUGJI/IzukiJS/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/BUGJI/IzukiJS/releases/tag/v1.0.0
