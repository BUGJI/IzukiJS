# Izuki JS · MCP 服务

把手机包装成一个 **MCP（Model Context Protocol）服务器**：外部 AI 客户端（Claude Desktop /
Cursor / Cline 等）可以通过标准 MCP 工具读取屏幕并控制设备。工具实现与脚本、AI Agent 完全一致，
复用同一套能力协商（无障碍 / Shizuku / 无线调试 / Root / 蓝牙 HID）。

[返回文档索引](README.md) · 控制能力见 [CONTROL_MODES.md](CONTROL_MODES.md) ·
实现说明见 [ARCHITECTURE.md](ARCHITECTURE.md#mcp-服务)

## 目录

- [快速开始](#快速开始)
- [端点](#端点)
- [客户端配置](#客户端配置)
  - [支持 Streamable HTTP 的客户端](#支持-streamable-http-的客户端)
  - [仅支持 stdio 的客户端（如 Claude Desktop）](#仅支持-stdio-的客户端如-claude-desktop)
  - [仅本机模式（adb forward）](#仅本机模式adb-forward)
- [工具](#工具)
- [脚本增量编辑](#脚本增量编辑)
- [坐标与截图](#坐标与截图)
- [批量动作](#批量动作)
- [超时语义](#超时语义)
- [后台保活](#后台保活)
- [安全护栏](#安全护栏)
- [资源](#资源)
- [开发文档](#开发文档)
- [实现说明](#实现说明)
- [排障](#排障)
- [用户操作录制](#用户操作录制)

## 快速开始

1. 设置 → 「MCP 服务」。
2. 打开「启用 MCP 服务」。首次启用会自动生成访问令牌。
3. 选择「监听范围」：
   - **仅本机**（默认）：只监听 `127.0.0.1`，需配合 `adb forward`。
   - **局域网**：监听所有网卡，同一 Wi-Fi 下的电脑可访问。
4. 记录「连接地址」，例如 `http://127.0.0.1:8765/mcp`（局域网模式为
   `http://192.168.1.20:8765/mcp`）与访问令牌。
5. 需要 Shell / 运行脚本时，在「工具开关」中显式开启（默认关闭）。

> 安全提示：任何持有令牌的设备都能读屏并控制本机。请仅在可信网络使用，令牌等同于设备控制权。

## 端点

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/mcp` | JSON-RPC 2.0（Streamable HTTP 的 JSON 响应模式），需 `Authorization: Bearer <token>` |
| GET | `/mcp` | 返回 `405`，表示不提供服务器主动推送流 |
| DELETE | `/mcp` | 结束会话（携带 `Mcp-Session-Id`） |
| GET | `/health` | 健康检查，无需鉴权 |

- 协议版本：`2025-06-18`（兼容协商 `2025-03-26` / `2024-11-05`）。
- 会话：`initialize` 响应会下发 `Mcp-Session-Id`，客户端后续请求需回传该头。
- 所有设备操作在单线程串行执行，避免手势 / OCR 互相打断。

## 客户端配置

### 支持 Streamable HTTP 的客户端

```json
{
  "mcpServers": {
    "izuki": {
      "url": "http://192.168.1.20:8765/mcp",
      "headers": { "Authorization": "Bearer <令牌>" }
    }
  }
}
```

### 仅支持 stdio 的客户端（如 Claude Desktop）

用 [`mcp-remote`](https://www.npmjs.com/package/mcp-remote) 桥接：

```json
{
  "mcpServers": {
    "izuki": {
      "command": "npx",
      "args": [
        "-y",
        "mcp-remote",
        "http://192.168.1.20:8765/mcp",
        "--header",
        "Authorization: Bearer <令牌>"
      ]
    }
  }
}
```

### 仅本机模式（adb forward）

```bash
adb forward tcp:8765 tcp:8765
# 然后客户端连接 http://127.0.0.1:8765/mcp
```

## 工具

读屏 / 控制类工具经过聚合（同类操作合并为单工具 + 判别参数），降低模型选错概率。
每个 `tools/call` 的 JSON 结果都会附带 `elapsed_ms`（本次调用耗时，含设备队列等待）：

| 工具 | 说明 |
|---|---|
| `virtual_screen` | 后台虚拟屏：`action=start\|stop\|status\|capture\|launch`。`start` 可传 `width` / `height` / `dpi`，`capture` 返回虚拟屏图像块（可传 `wait_next_frame` + `after_frame` 等待新帧，或 `wait_stable` + `stable_ms` 等待过渡帧结束），文本 meta 含当前 `frameSeq`；`launch` 按 `package` 拉起应用；`status` 含 `lastStopReason` / `lastStopAt`。每次调用自带 target，不改变脚本的全局操作目标 |
| `virtual_screen_input` | 在虚拟屏上输入：`action=tap\|long_press\|swipe\|key`；坐标使用相对虚拟屏的 0~1 归一化值。输入成功后默认等待画面重绘（`wait_frame=true`，`frame_timeout_ms` 默认 600），响应含 `frameSeq` / `frameAdvanced`。`key` 支持 back / recents / enter / esc 或键码；虚拟屏无 launcher，`home` 会返回明确错误 |
| `screenshot` | 截图，返回图像块及 `{image_size, screen_size}`（带 region 时附 `region`）；可用 `scale` / `quality` / `region=[l,t,r,b]` / `format=jpeg\|webp` 控制体积，`target=auto\|main\|virtual` 选择目标屏（默认 auto） |
| `ocr` | 识别整屏文字，返回结构化文本块（含中心 x/y、宽高、真实 `left/top/right/bottom`、置信度与 `image` 尺寸）。x/y 是**中心**，越界判断请用四边而非 `x+w`；越界块会被裁剪并标 `suspicious`。本地 OCR 有精度边界：`0/O`、`I/l`、简繁、生僻字形易混，置信度常为 0.5~0.8，**不要**用其文本做精确匹配或关键分支，优先用 `ui_dump` / `find(source=ui)` 的控件文本交叉验证。`lines=true` 时按行聚合（同行多块合并，按阅读顺序），可配 `max_gap_y` / `max_gap_x`；`roi` 非全屏时额外返回 `region`，但 `image` 与坐标仍是全屏空间。`target=virtual` 可识别后台虚拟屏，`target=main` 固定识别主屏 |
| `ui_dump` | 控件树（无障碍优先；Shizuku / 无线调试 / Root 下走 `uiautomator dump` 兜底）。返回 JSON（`tree` 字段为缩进文本）；dump 前会用两帧差快速识别持续动画并调整预算，首次预算默认 1.5s，超时自动放大重试一次并按本机实测耗时自适应，硬上限 4.5s 且向下快速收敛。`selector` / `dsl` 传入选择器 DSL 或条件对象时额外返回 `explain` 与 `codegen`；`target=main` 在虚拟屏激活时仍读取主屏，只有 `target=virtual` 会明确返回「虚拟屏不支持控件树」 |
| `find` | 查找元素并返回匹配项（中心坐标 + 边界）。`text` 会先按 OCR 行聚合（同一行多个块拼接）再匹配，精确失败后按编辑距离容错（`fuzzy` 默认 true，可用 `min_conf` 过滤低置信块），或 `by=id\|desc` + `value`。`source=auto`（默认，先 OCR 未命中再回退控件树）\| `ocr`（最快）\| `ui`（较慢但精确）\| `both`（双源交叉验证）。控件树成功但 0 命中时会二次取树；失败结果附带 `tree_nodes` / `dump_ms` / `tree_attempts` / `tree_error`。未命中时附带 `explain`（逐条件命中数 / firstEmpty / nearMisses）；UI 命中时附带 `selector_dsl` 与 `selector_js`。`target=main` 固定查主屏，`target=virtual` 暂不支持，请改用 `ocr(target=virtual)` + 坐标输入 |
| `click` | 点击 / 长按。`by=coord`（默认，x/y 像素）、`normalized=true`（0~1，推荐）或 `by=text\|id\|desc`；支持 `long` / `settle` / `dry_run` / `hit` / `target=main`。坐标点击默认不做命中校验（返回 `hit_checked=false`），传 `hit=true` 才返回命中元素并置 `hit_checked=true`；命中测试优先取最深可点击祖先，只命中根节点时返回 `hit=null` + `hit_reason`。`by=text/id/desc` 在无障碍不可用时回退控件树坐标点击，`by=text` 再回退 OCR 行匹配；失败结果附带 `tree_nodes` / `dump_ms` / `tree_error`。`target=virtual` 请改用 `virtual_screen_input` |
| `swipe` | 滑动（支持 `normalized`） |
| `gesture` | 复杂轨迹（曲线 / 多段 / 多指 / 停顿）。Root / Shizuku 等不支持完整轨迹的后端会降级：连续移动段合并为一次滑动，中间点 / 曲线 / 多指同时性丢失；只需直线滑动请用 `swipe` |
| `text` | 输入文本；`by=id` + `value` 时给指定控件设值；`method` 选 `auto`/`input`/`clipboard`/`broadcast`（无障碍优先，Shizuku/无线调试/Root 下用控件树定位并聚焦后输入）；`dismiss_ime=true` 输入后收起软键盘 |
| `press` | 按键：`key` 为 back / home / recents / enter / esc，或 Android KeyEvent 键码；收软键盘用 esc（`back` 通常收不掉） |
| `wait` | 等待：`for=text` 等文字出现，`for=idle` 等界面稳定。`ok` 表示是否等到；`for=idle` 无控件树、或单次 dump 预算已不小于 `timeout_ms` 时返回 `ok=false, degraded=true` + `message`。总耗时受 `timeout_ms` 硬约束。`target=main` 固定等待主屏 |
| `info` | 设备信息：`what=device\|battery\|current_app\|foreground\|usage`；`target=auto\|main\|virtual` 指定前台包名的屏幕，auto 在虚拟屏激活时同时返回虚拟屏与主屏包名 |
| `notifications` | `action=list` 支持 `package` / `limit`（默认 20）/ `since_ms` / `exclude_ongoing` / `detail`；`action=latest` 等待指定应用的新通知。返回 `listener_connected` / `rebind_attempted` / `empty_reason`，权限已授予但服务未绑定时会请求一次重绑并有限等待。`action=toast_list` / `toast_latest` 读取或等待 Toast，支持 `package` / `contains` / `limit` / `timeout_ms`；Toast 走无障碍服务，不需要通知使用权 |
| `notification_action` | 通知写操作：`action=click` 触发 contentIntent，`action=delete` 优先触发应用 deleteIntent；需要 `key`（由 `notifications(detail=true)` 返回）。该工具不是只读工具 |
| `events` | 读取无障碍事件：`action=list`（新的在前）/ `wait` / `idle` / `window` / `status`；支持 `type` / `types` / `package` / `text_contains` / `since_seq` / `timeout_ms` / `quiet_ms`。`wait` 与 `idle` 会阻塞，超时返回失败 JSON |
| `app` | `action=launch`（package；命中黑名单则拒绝）或 `action=open_url`（url） |
| `batch` | 一次调用顺序执行多个动作：`actions=[{tool,arguments}]`；默认失败即停并回传每步结果（含 `elapsed_ms`） |
| `get_result` / `list_operations` | 查询异步操作结果 / 列出最近操作 |
| `read_logs` | 从应用日志末尾 256 KiB 内按 `level` / `since_ms` / `grep` 筛选完整记录，返回最近 `lines` 条（1~2000，默认 200），按写入顺序排列。传 `run_id` 可读取某次脚本运行的配对日志 |
| `get_run_log` | 按 `run_id` 读取一次脚本运行的状态、耗时、错误与日志尾部 |
| `docs` | 读取打包在应用内的开发文档（仓库 `docs/` 镜像）：`action=list` 返回索引，`action=read` + `name` 读取正文；大文档用 `offset` / `max_chars`（默认 8000，范围 1000~40000）分页，返回 `next_offset`。文档可能滞后于当前版本 |

需显式开启后可用：

| 工具 | 开关 | 说明 |
|---|---|---|
| `shell` | 允许 Shell | 执行 Shell 命令（需 Shizuku / 无线调试 / Root），返回 `{ok, stdout, stderr, exit_code, elapsed_ms}`；高危命令默认拦截 |
| `list_scripts` / `read_script` / `run_script` / `stop_script` / `running_script` | 允许运行脚本 | 脚本管理；`read_script` 支持 `offset` / `limit` / `line_numbers` / `meta` 分页读取并返回 `sha256`；`run_script` 立即启动时返回 `run_id`，按忙时策略排队 / 终止时返回 `queued` / `terminating` 且暂无 `run_id`，用 `get_run_log` 取回配对输出；可选 `run_mode=auto\|foreground\|background`、`wake`、`unlock`、`reuse_virtual_screen`（默认 true）覆盖本次运行的点亮屏幕 / 自动解锁 / 虚拟屏归属；`stop_script` 同时取消排队项 |
| `script_write` | 允许运行脚本 | 新建或覆盖脚本源码（上限 1 MiB）；覆盖前旧内容进入历史，返回真实脚本 id |
| `script_edit` | 允许运行脚本 | 增量编辑：按顺序用 `newText` 精确替换 `oldText`，支持多编辑原子应用、`dry_run` 预演与 `expectedSha256` 并发校验；失败返回 `reason` 与候选行 |
| `script_search` | 允许运行脚本 | 在单个或全部脚本中搜索文本（`literal` / `regex`），返回行号、列号与上下文；建议先搜索定位再编辑 |
| `delete_script` / `rename_script` | 允许运行脚本 | 删除（含历史）/ 重命名脚本；运行中的脚本拒绝操作 |
| `unlock` | 允许解锁工具 | 触发一次锁屏自主解锁，复用「设置 → 安全解锁」中保存的凭据；不会主动锁屏。需同时开启该页的总开关 |
| `recording` | 默认可用（读取）；控制需「允许录制控制」 | 读取用户操作录制：`action=list\|info\|timeline\|events\|frame\|validate\|export_script`；`start\|stop\|delete` 需在「工具开关」中开启「允许录制控制」。`timeline` 返回紧凑动作时间线（点击 / 滑动 / 手势 / 多指滑动 / 截图 / 命中控件 / 前台包名），`frame` 返回图像块并可用 `annotate=true` 标出点击位置，`validate` 校验录制结构，`export_script` 生成 JS 脚本骨架 |

## 脚本增量编辑

修改脚本不需要重新生成整份源码。推荐流程是「搜索定位 → 分页读取 → 增量编辑」：

```json
// 1) 先定位，避免整文件读取
{ "tool": "script_search", "arguments": { "id": "demo", "pattern": "click(" } }

// 2) 读取目标附近的行，并拿到 sha256
{ "tool": "read_script", "arguments": { "id": "demo", "offset": 20, "limit": 40, "meta": true } }

// 3) 预演（可选），只返回 diff 不写盘
{ "tool": "script_edit", "arguments": {
  "id": "demo",
  "dry_run": true,
  "edits": [
    { "oldText": "click(540, 1200)", "newText": "click(540, 1600)" }
  ]
} }

// 4) 落盘
{ "tool": "script_edit", "arguments": {
  "id": "demo",
  "expectedSha256": "<上一步 read_script 返回的 sha256>",
  "edits": [
    { "oldText": "click(540, 1200)", "newText": "click(540, 1600)" },
    { "oldText": "swipe(540, 1600, 540, 600, 300)", "newText": "swipe(540, 1600, 540, 600, 400)" }
  ]
} }
```

- `oldText` 必须与原文**完全一致**（含缩进、空行与换行）；`read_script` 的行号前缀只用于阅读，
  不要复制进 `oldText`。
- 多条 `edits` 按顺序应用，后一条看到前一条的结果；任一条失败则整批不落盘。
  一次调用只产生一个历史版本，方便回滚。
- `oldText` 命中多处时默认报错并返回候选行；确认要全部替换时传 `replaceAll=true`。
- `expectedSha256` 可防止覆盖编辑器或其他客户端在此期间做的修改；不匹配时返回 `reason=stale`
  和当前 `actual_sha256`，重新读取后再试即可。
- 失败结果包含 `reason`（`invalid` / `not_found` / `ambiguous` / `stale`）、`edit_index` 与
  `occurrences`，可直接据此修正。
- 允许编辑正在运行的脚本；已启动的实例继续使用启动时的源码，下次运行才生效。

## 坐标与截图

- 截图的图像尺寸可能小于真实屏幕（受 `scale` 或 GPU 限制）。响应同时给出 `image_size`
  与 `screen_size`；`click` 使用 `screen_size` 坐标系。
- 推荐直接使用 `click` 的 `normalized=true`（0~1）：等比缩放下归一化坐标不变，永不缩放错。
- `region=[l,t,r,b]` 只截局部以省 token；此时图像是屏幕的子区域，请改用屏幕像素坐标
  （`x = region.left + 图内 x`），不要再配合 `normalized`。`format=webp` 在 API 30+ 生效，
  低版本自动回退 JPEG。
- `ocr` / `ui_dump` / `find` 返回的均为全分辨率屏幕像素。

## 批量动作

`batch` 用于把一串确定的操作合并为一次调用，减少往返与中间截图回传：

```json
{ "actions": [
  { "tool": "press", "arguments": { "key": "home" } },
  { "tool": "wait",  "arguments": { "for": "text", "text": "应用商店" } },
  { "tool": "click", "arguments": { "normalized": true, "x": 0.5, "y": 0.9 } }
] }
```

- 默认 **失败即停**，返回 `{ok, executed, stopped_early, steps:[{index,tool,ok,result}]}`；
  传 `continue_on_error=true` 可继续执行后续动作。
- MCP 的 `batch` 按工具注册表派发，可以调用 `virtual_screen_input` / `virtual_screen` 等任意已注册工具；
  图像结果在批内记为 `[image]`，避免大块 base64 回传。
- 建议只放点击 / 按键 / 等待等轻量动作；`ocr` / `ui_dump` 输出大，单独调用更好。
- **界面会跳转的连续操作要显式 `settle`**：批内前一步若触发页面切换 / 过渡动画，后一步很可能在界面
  尚未稳定时落空。给相关 `click` 传 `settle=true`（等待控件树稳定后再返回）通常即可；必要时在两步
  之间插入 `wait(for=text/idle)`。
- 不支持嵌套 `batch`；动作数上限 20，超出的部分会被截断并标注 `truncated`。
- 整批仍走单线程设备队列，超过同步窗口同样会返回 `request_id` 转异步。

## 超时语义

- 设备操作在单线程串行执行。若一次调用超过约 20s 未返回，服务器会先回
  `{"status":"running","request_id":"..."}`——这表示**操作已提交、结果未知**，
  并**不代表失败**，请勿直接重试（可能造成重复点击）。
- 用 `get_result(request_id=...)` 查询最终结果；`list_operations` 查看近期操作。
- `get_result` / `list_operations` 在请求线程直接执行，不会被卡住的任务堵塞。

## 后台保活

- MCP 由前台服务 `McpServerService` 常驻，通知栏显示访问地址与停止入口。
- 建议在「权限与能力 → 附加能力 → 后台保活」将本应用加入「电池优化白名单」，否则部分 ROM 在切后台 / 锁屏后会回收进程，
  表现为客户端 `ECONNREFUSED` 或 `Read timed out`（该设置对脚本运行同样生效）。

## 安全护栏

- **预演 `dry_run`**：`click` / `swipe` / `text` / `press` / `gesture` / `app` 支持 `dry_run=true`，
  只回显将要执行的操作而不真正执行；`click` 的 `by=text|id|desc` 还会解析出目标元素，便于执行前自校验。
- **高危 Shell 拦截**：`shell` 工具会拦截 `rm -rf /`、`mkfs`、`dd` 写块设备、`pm uninstall/clear`、
  `settings put`、`mount remount`、`reboot` 等破坏性命令；确需放行时在设置页开启「允许高危 Shell」。
- **敏感 App 黑名单**：设置页可填写包名列表，`app(action=launch)` 命中即拒绝；支持结尾 `*` 前缀通配。
- **解锁能力**：`unlock` 工具与「操作前自动解锁」默认关闭，需在 MCP 工具开关中显式开启，并且
  「设置 → 安全解锁」已启用、已配置有效凭据。「设置 → 安全解锁」底部会汇总这两项状态，并提供
  跳转到 MCP 服务设置的入口。自动解锁只作用于主屏读屏 / 控制类工具（`screenshot`、
  `ocr`、`ui_dump`、`find`、`click`、`swipe`、`gesture`、`text`、`press`、`wait`、`app`、`batch`），
  虚拟屏、脚本与查询类工具不会触发；解锁失败会阻止本次操作并返回原因，不会继续在锁屏上执行。
- **审计日志**：所有 Shell 调用都会以 `🛡️ shell` 前缀写入应用日志（含退出码）；每次 MCP 工具调用
  （工具名、脱敏参数、成功 / 失败、耗时）都会写入 `izuki://audit` 资源对应的 JSONL 文件，并在应用
  日志中记录 `🔌 MCP <tool>(<args>) <ms>`；超过 1s 的慢调用升为 WARN。
  `token` / `password` / `secret` / `authorization` / `pin` / `private_key` 等敏感键在落盘前
  替换为 `***`。完整的信任模型、令牌轮换 / 吊销、限流评估与 MCP / 脚本权限边界见
  [SECURITY.md](SECURITY.md)。

## 资源

| URI | 内容 |
|---|---|
| `izuki://device` | 屏幕尺寸、机型、Android 版本、电量（JSON） |
| `izuki://status` | 就绪的控制后端、当前运行脚本（JSON） |
| `izuki://scripts` | 脚本列表（JSON） |
| `izuki://scripts/{id}` | 指定脚本源码 |
| `izuki://logs` | 应用日志末尾 64 KiB 内最近 200 条完整记录，末尾换行不占条数 |
| `izuki://audit` | MCP 工具调用审计日志（JSONL，敏感参数脱敏） |
| `izuki://screenshot` | 当前屏幕截图（`blob`，JPEG Base64，75% 缩放） |
| `izuki://docs` | 开发文档索引（JSON，含文件名、标题、字节数、说明） |
| `izuki://docs/{name}` | 开发文档全文（`text/markdown`，`name` 可省略 `.md`；分页请用 `docs` 工具） |

## 开发文档

应用内打包了仓库 `docs/` 下的全部 Markdown（不含 `docs/images` 等图片），
外部 AI 客户端无需访问仓库即可读取脚本 API、架构、控制能力矩阵等说明：

```json
// 1) 先看有哪些文档
{ "tool": "docs", "arguments": { "action": "list" } }

// 2) 读取一篇（默认返回前 8000 字符）
{ "tool": "docs", "arguments": { "action": "read", "name": "SCRIPT_API" } }

// 3) 用 next_offset 续读大文档
{ "tool": "docs", "arguments": {
  "action": "read", "name": "SCRIPT_API", "offset": 8000, "max_chars": 8000
} }
```

- `name` 为索引里的 `id`（文件名去掉 `.md`），大小写不敏感，也可直接传 `SCRIPT_API.md`。
- 返回 `{ok, id, title, total_chars, offset, returned_chars, has_more, next_offset, text}`；
  `ok=false` 时附 `available` 列表，便于换用正确的名字。
- 等价资源：`izuki://docs` 是索引，`izuki://docs/{name}` 是全文（资源不带分页参数，
  大文档建议走 `docs` 工具）。
- **文档是仓库镜像，可能滞后于当前版本**；行为以实际工具返回与代码为准。
- 文档清单来自 APK 内 `assets/docs`，由构建期从 `docs/*.md` 复制，新增文档无需改代码。

## 实现说明

- 无三方依赖：`java.net.ServerSocket` 实现极简 HTTP/1.1（支持 `Content-Length` 与 `chunked`），
  `org.json` 处理 JSON-RPC。
- 前台服务 `McpServerService` 保活进程，通知栏常驻访问地址与「停止」入口；应用再次启动时
  若此前已启用会自动恢复运行。
- 令牌经 Android Keystore（`SecretCipher`）加密存储；请在设置页「重新生成」以轮换令牌。
- 开发文档由 `app/build.gradle.kts` 的 `copyDocsAssets` 在构建期从仓库 `docs/` 复制到
  `assets/docs`，仓库仍是唯一事实源；索引标题取每篇首个一级标题，缺失时回退文件名。
- 截图统一走「持续录屏优先、控制后端兜底」，并会自动隐藏悬浮层以免被截入画面；MCP 截图
  不再复用「保存截图」的压缩设置，避免图像被缩放而坐标未缩放。
- 控件树读取：无障碍优先；当无障碍未开启但 Shizuku / 无线调试 / Root 就绪时，回退到 Shell 执行
  `uiautomator dump` 并解析控件树。`uiautomator dump` 依赖界面 idle，持续动画时永远等不到；
  因此 dump 前会先用两帧差识别动画并调整预算。首次预算默认 1.5s，超时后终止进程并按 ×2.5
  放大重试一次（最多 10s）；成功后会记录本机实际耗时，后续按 `实测 × 1.6` 自适应，避免慢机型
  每次都在默认预算上失败。仍未成功时返回的 `message` 会区分「界面持续动画」与普通超时，并指出
  可调整的开发者选项 `agent_tree_probe_budget_ms` / `agent_hit_probe_budget_ms`。
  `find` 的 `source=auto` 在控件树失败时会自动走 OCR 快路径。
- 文本输入：无障碍优先（`ACTION_SET_TEXT`）。Shizuku / 无线调试 / Root 下的 `text.method`：
  - `auto`（默认）：ASCII 走 `input text`，非 ASCII 优先「剪贴板 + 粘贴」（无需额外 App），
    失败再退回 ADBKeyboard 广播；
  - `input`：仅 `input text`（只支持 ASCII）；
  - `clipboard`：写入系统剪贴板后发送 `KEYCODE_PASTE`，兼容性最好，但会改写当前剪贴板；
  - `broadcast`：ADBKeyboard 的 `ADB_INPUT_B64` / `ADB_INPUT_TEXT`（需安装并启用该输入法）。
- 剪贴板方式依赖焦点已在可编辑控件上；`by=id` 只用于定位，用 `by=id` 时框架会先点击聚焦再输入。
- `text` 的 `by=id` 在无障碍不可用时，会用控件树定位控件、点击聚焦后再输入，因此仍可用于设值。

## 排障

- **连接被拒绝**：确认服务已启用、地址 / 端口正确、手机与电脑在同一网段；局域网模式下留意
  路由器的 AP 隔离。
- **401 Unauthorized**：令牌错误或缺少 `Authorization: Bearer <token>`；重新生成令牌后需更新客户端。
- **404 Session not found**：客户端回传了未知的 `Mcp-Session-Id`；重新 `initialize` 或重启服务。
- **工具返回失败**：确认对应的控制后端已就绪（见「权限与能力」页）；`shell` / 脚本工具需在
  「工具开关」中开启。
- **Claude Desktop 无响应**：该客户端仅支持 stdio，请使用上面的 `mcp-remote` 配置。

## 用户操作录制

「设置 → 录制管理 → 开始录制用户操作」会把你在其他应用中的真实点击、滑动、手势、
多指滑动、截图、命中控件与前台包名写入本地录制（`filesDir/recordings/<id>/`）。
需要 Shizuku / Root 或无线调试读取触摸；截图需要屏幕录制授权。
Shizuku 路径支持多指轨迹；Shell `getevent` 回退目前只保证单指，并会在录制元信息中标记 `inputSource=shell`。
MCP `start` / `stop` 会通过录制前台服务启动与停止，避免录制在后台被系统回收；元信息中的
`complete=false` 表示录制未正常结束，`truncated=true` 或帧事件 `stale=true` 表示后续画面复用了旧帧。

MCP 的 `recording` 工具用于让 AI 分析这些操作并辅助写脚本：

```json
{"tool":"recording","arguments":{"action":"list"}}
{"tool":"recording","arguments":{"action":"timeline","id":"<id>","types":["tap","swipe","gesture","multi_swipe"]}}
{"tool":"recording","arguments":{"action":"frame","id":"<id>","frame":"frames/frame_00012.jpg","annotate":true}}
{"tool":"recording","arguments":{"action":"validate","id":"<id>"}}
{"tool":"recording","arguments":{"action":"export_script","id":"<id>"}}
```

`timeline` 默认只返回动作与页面切换（`app`），不会让每 700ms 一条的周期截图淹没长录制；
动作行包含录制内时间 `t`、来源 `source`（user / script / mcp）、动作类型、像素与归一化坐标、
前台包名 `package`、命中控件 `target`（text / id / desc / bounds）、多指手势的
`pointerCount`，以及动作前 / 后截图 `before_frame` / `after_frame`（`frame` 保持为动作前帧）。
需要周期截图时传 `include_frames=true`，或用 `types` 显式包含 `screenshot`（兼容名）/
`screencap`。响应带 `has_more` 与 `next_offset`，长录制应继续翻页；`events` 同样分页。

`frame` 默认在图上画出最近动作的位置，便于模型对照界面理解点击目标。命中控件通过异步
`context` 事件补全，不阻塞触摸采集；Shizuku 采集按批返回，积压时客户端会连续拉取，
停止录制前会 drain 剩余动作，避免丢尾部步骤。

隐私提示：录制会保存屏幕内容与控件文本，可能包含密码或聊天内容；录制文件仅保存在本机，
可在「录制管理」中逐条删除或清空。
