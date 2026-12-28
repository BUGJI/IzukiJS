# 远程控制协议 · izuki-remote/1

本文是 Izuki JS **主动连接（设备外连）** 的接口契约，用于批量控制、集中配置与文件管理。
设备通过 `wss` 主动连接远程控制器，服务器不需要能反向访问设备，因此适合蜂窝网络、
NAT / CGNAT 与多网点场景。

> 状态：**v1 协议契约（实现中）**。`system` / `session` / `observe` / `input` / `app`
> 的启动 / 查询 / 停止、`tool.call`、`settings`（高危设置需设备通知栏确认）、
> `file`（app / scripts / projects / sdcard、分块上传下载、APK 安装卸载）与
> `stream`（缩略图 + 按需 H.264）已实现；`power` 只冻结协议，代码在后续阶段实现。
> 行为最终以实际版本为准。

相关文档：

- 控制能力与授权：[CONTROL_MODES.md](CONTROL_MODES.md)
- 现有 MCP 工具语义：[MCP.md](MCP.md)
- 架构与线程模型：[ARCHITECTURE.md](ARCHITECTURE.md)
- 扩展约定：[EXTENDING.md](EXTENDING.md)

## 目录

- [1. 设计目标](#1-设计目标)
- [2. 角色与连接模型](#2-角色与连接模型)
- [3. 配对与鉴权](#3-配对与鉴权)
- [4. 传输与消息格式](#4-传输与消息格式)
- [5. 连接生命周期](#5-连接生命周期)
- [6. 通用语义](#6-通用语义)
- [7. 方法总览](#7-方法总览)
- [8. 方法与参数](#8-方法与参数)
- [9. 二进制帧](#9-二进制帧)
- [10. 文件传输](#10-文件传输)
- [11. 设置管理](#11-设置管理)
- [12. 投屏协议](#12-投屏协议)
- [13. 批量控制建议](#13-批量控制建议)
- [14. 安全模型](#14-安全模型)
- [15. 错误码](#15-错误码)
- [16. 版本与兼容](#16-版本与兼容)
- [17. 服务端实现建议（Node / TypeScript）](#17-服务端实现建议node--typescript)
- [18. 已知限制](#18-已知限制)

## 1. 设计目标

| 目标 | 说明 |
|---|---|
| 设备外连 | 设备主动建立并维持 `wss`，服务器无需公网暴露设备端口 |
| 批量控制 | 服务器可把同一指令下发到多台设备，设备侧保持无群组、无任务状态 |
| 能力对齐 | 读屏、输入、脚本、虚拟屏等复用 MCP / `DeviceApiBundle` 语义，避免两套行为 |
| 全量配置 | 通过 `settings` 管理应用全部可导出配置，含风险项，但需分级授权 |
| 文件管理 | 目录浏览、上传、下载、重命名、删除、APK 安装 |
| 投屏 | 批量缩略图墙 + 选中设备按需 H.264，输入复用控制面 |
| 安全默认 | 最小授权、密钥不出设备、危险操作需设备本地确认、全量审计 |

**不在 v1 范围**：跨设备文件同步、设备间直接通信、远程控制服务器自身配置、
解锁凭据明文导出、云端录像转码。

## 2. 角色与连接模型

```text
控制器（Web / 桌面）
   │  HTTPS / WSS（控制器 API）
   ▼
远程控制器服务端（Node / TypeScript）
   │  wss /v1/device（设备主动连入）
   ▼
Izuki JS（Android）
   RemoteLinkService（前台服务）
     └─ RemoteLinkManager → RemoteTransport → RemoteDispatcher
```

- 一条设备连接上复用：JSON-RPC 控制面、服务端推送事件、二进制媒体 / 文件帧。
- **服务器是请求发起方**；设备只回响应，并主动发送事件通知（运行状态、日志、帧）。
- 设备不保存设备组、任务、重试策略；这些全部在服务端。
- 同一 `device_id` 只允许一条活动连接；新连接会把旧连接以 `4404` 关闭。

## 3. 配对与鉴权

### 3.1 配对（一次性，HTTPS）

1. 控制器生成短期 `enroll_token`（建议 10 分钟、单次使用）。
2. 用户在设备上填写服务器地址与配对码，设备弹出本地确认。
3. 设备调用：

```http
POST /api/v1/devices/enroll
Authorization: Bearer <enroll_token>
Content-Type: application/json
```

```json
{
  "device_name": "Pixel 8",
  "app_version": "1.2.7",
  "android_sdk": 37,
  "model": "Pixel 8",
  "public_key": "<可选，Ed25519 公钥>"
}
```

```json
{
  "device_id": "dev_7f3a9c2e",
  "device_secret": "<32 字节随机，Base64URL>",
  "ws_url": "wss://control.example.com/v1/device",
  "server_time_ms": 1764720000000
}
```

- `device_secret` 经 Android Keystore（`SecretCipher`）加密存储，不写入日志、不参与配置备份。
- 服务器只保存 `device_secret` 的哈希（如 Argon2id / SHA-256 + 盐），不保存明文。
- 设备端生成稳定的随机 `device_id`，不使用硬件序列号；允许用户在设备上重置。

### 3.2 WebSocket 鉴权

```http
GET /v1/device HTTP/1.1
Host: control.example.com
Upgrade: websocket
Authorization: Bearer <device_secret>
X-Izuki-Protocol: 1
```

- 只接受 `wss://`；`ws://` 仅允许 debug 构建或用户在设备上显式开启“不安全连接”。
- 令牌禁止放在 query string（会进代理日志）。
- 连接建立后 5 秒内必须发送 `hello`，否则服务器以 `4401` 关闭。
- 支持自建 CA / 证书指纹固定；证书校验失败必须明确报错，不回退明文。

### 3.3 授权预设与「一键全部授权」

批量场景下逐项勾选成本太高，设备端提供三个本地预设：

| 预设 | grants | 适用 |
|---|---|---|
| `observe` | `observe` `files.read` | 只看画面 / 日志 |
| `standard` | `observe` `input` `app` `stream` `files.read` | 日常批量控制 |
| `full` | 全部 grants | 自有设备、封闭测试网、无人值守机架 |

`full` 通过设备本地的「一键全部授权」按钮启用，规则：

1. 弹出确认框，逐条列出将开放的敏感能力（`shell`、`settings.dangerous`、`unlock`、
   `power.dangerous`、`files.write`、`app.dangerous`），并显示警示文案：
   **“获得授权的服务器可完全控制本机，包括读取文件、安装应用、执行 Shell。
   只应授予你自建或完全信任的服务器。”**
2. 需要勾选“我了解风险”并确认；建议同时要求设备已解锁。
3. 写入审计 `remote.grant_all`（含 `preset=full`、操作者=本地 UI），并触发
   `event.permission` 通知，服务器可感知授权变化。
4. 通知栏常驻远程状态，提供「一键收回全部授权」与「断开连接」。
5. 该按钮**只在设备本地 UI 可用**，不暴露为远程方法；服务器不能请求、触发或代确认
   `full`。远程也不能修改已有 grant。

快速配对时，二维码 / 配对串可携带 `server_url` + `enroll_token` + 推荐 `preset`，
设备仍会展示本地确认框并把推荐预设置顶，确认一次即可完成配对与授权。
不要在配对串里携带任何长期密钥。

### 3.4 一次性配对配置（JSON / 压缩文本 / 二维码）

控制器可以把配对信息生成 JSON，或编码成更短的二维码文本：

```json
{
  "v": 1,
  "server": "wss://control.example.com/v1/device",
  "enroll": "<短期、单次 enroll 令牌>",
  "preset": "standard",
  "name": "Pixel 8"
}
```

- `enroll` 与 `secret` 至少有一个；`secret` 是预发长期设备密钥，必须同时带 `device_id`。
- `preset`：`observe` / `standard` / `full`；也可用 `grants` 显式列出能力。
- 二维码文本：`IZUKI1:<Base64URL(deflate(JSON))>`；也接受原始 JSON 和
  `izukijs://pair?code=<IZUKI1...>` 深链接。
- 设备导入后仍会展示服务器、将授予的能力和风险提示；`full` 或任何高危 grant 需要
  再勾选一次来源确认，不会被二维码静默授予。
- 配对串含密钥，控制器不要写入日志；设备端剪贴板 / 扫码结果不落盘。

### 3.5 局域网发现与自动重连

- 控制器可在局域网注册 mDNS 服务 `_izukijs._tcp`，TXT 可选：
  `path=/v1/device`、`tls=1`。设备「搜索局域网控制器」只发现地址，不代替 enroll。
- Android 17+ 发现需要「本地网络」权限；没有权限时系统可能接管为设备选择器。
- 设备使用默认网络回调：网络断开时关闭旧 socket，新网络可用时取消退避并立即重新握手。
- 应用重启 / 服务恢复时，若远程连接已启用且配置完整，会自动连接上次服务器。
- `resume_token` 用于短断线恢复；超过有效期后服务器应以 `hello` 的完整状态重新同步。

## 4. 传输与消息格式

### 4.1 帧类型

| WebSocket 帧 | 内容 |
|---|---|
| Text | JSON-RPC 2.0（UTF-8） |
| Binary | 媒体 / 文件帧，见[第 9 节](#9-二进制帧) |
| Ping / Pong | RFC 6455 传输层心跳，由客户端库处理 |

- 单条 Text 帧上限 **1 MiB**；单条 Binary 帧上限 **1 MiB**，文件分块建议 64 KiB。
- 不启用 `permessage-deflate`：视频与已压缩文件再压缩收益低，反而增加延迟。
- 二进制帧与 JSON 请求通过 `channel_id` / `seq` 关联，不依赖帧顺序之外的隐式状态。

### 4.2 JSON-RPC 2.0

```json
{"jsonrpc":"2.0","id":17,"method":"input.tap","params":{"x":0.5,"y":0.8,"normalized":true,"op_id":"op_01"}}
```

```json
{"jsonrpc":"2.0","id":17,"result":{"ok":true,"elapsed_ms":23}}
```

- `id`：由服务器生成，字符串或整数，连接内唯一；设备响应原样回传。
- 设备主动事件使用**通知**（无 `id`）：

```json
{"jsonrpc":"2.0","method":"event.run.finished","params":{"run_id":"run_42","status":"success","duration_ms":8123}}
```

- 业务失败不使用 JSON-RPC `error`，而是返回 `result.ok=false`：

```json
{
  "jsonrpc": "2.0",
  "id": 18,
  "result": {
    "ok": false,
    "error": {"code": "grant_required", "message": "缺少 files.write 授权", "retriable": false},
    "elapsed_ms": 4
  }
}
```

- 协议 / 鉴权 / 参数结构错误才使用 JSON-RPC `error`。

## 5. 连接生命周期

```text
设备                                  服务器
 │  HTTPS enroll（一次性）              │
 │ ───────────────────────────────────▶ │
 │ ◀─────────────────────────────────── │ device_id + device_secret + ws_url
 │                                      │
 │  wss /v1/device + Bearer             │
 │ ───────────────────────────────────▶ │
 │  hello（协议、能力、授权、resume）    │
 │ ───────────────────────────────────▶ │
 │ ◀─────────────────────────────────── │ welcome（session、心跳、限额）
 │  system.ready（通知）                 │
 │ ───────────────────────────────────▶ │
 │  ◀──── system.ping / 业务请求 ────── │
 │  ───── 响应 / 事件通知 ────────────▶ │
```

### 5.1 `hello`（设备 → 服务器）

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "hello",
  "params": {
    "protocol": "izuki-remote/1",
    "device_id": "dev_7f3a9c2e",
    "device_name": "Pixel 8",
    "app_version": "1.2.7",
    "android_sdk": 37,
    "model": "Pixel 8",
    "locale": "zh-CN",
    "features": ["settings.schema.v1", "file.chunk.v1", "stream.thumbnail.v1"],
    "grants": ["observe", "input", "app", "stream", "files.read"],
    "capabilities": ["GESTURE", "KEY", "TEXT", "SCREENSHOT", "NODE_TREE", "SHELL"],
    "backends": ["ACCESSIBILITY", "SHIZUKU"],
    "stream": {"codecs": ["h264"], "max_width": 1080, "max_height": 2400, "max_fps": 30},
    "resume_token": "<上次 welcome 下发，可为空>",
    "last_ack_seq": 128,
    "time_ms": 1764720000123
  }
}
```

### 5.2 `welcome`（服务器 → 设备）

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "ok": true,
    "session_id": "sess_01J8Z3",
    "server_time_ms": 1764720000456,
    "heartbeat_ms": 15000,
    "resume_ok": false,
    "max_inflight": 4,
    "granted": ["observe", "input", "app", "stream", "files.read"],
    "limits": {
      "max_file_bytes": 2147483648,
      "chunk_bytes": 65536,
      "thumbnail_fps": 4,
      "max_streams": 2
    },
    "resume_token": "rt_..."
  }
}
```

- `granted` 必须小于等于设备 `grants`，服务器不能提权。
- `max_inflight` 是服务器允许的未完成请求数；设备侧队列满时返回 `busy`。
- `heartbeat_ms` 建议 10~30 秒；设备连续 3 次未响应 `system.ping`，服务器可关闭连接。

### 5.3 `system.ready`（设备 → 服务器，通知）

设备完成订阅恢复、虚拟屏状态同步后发送：

```json
{"jsonrpc":"2.0","method":"system.ready","params":{"device_id":"dev_7f3a9c2e","resumed":false}}
```

### 5.4 心跳

```json
{"jsonrpc":"2.0","id":"hb-1","method":"system.ping","params":{"t_ms":1764720015000}}
```

```json
{"jsonrpc":"2.0","id":"hb-1","result":{"ok":true,"t_ms":1764720015000,"uptime_ms":3600000,"time_ms":1764720015004}}
```

### 5.5 重连与恢复

- 设备使用指数退避重连：1s、2s、4s……上限 60s，叠加 ±20% 抖动。
- 网络切换（Wi-Fi ↔ 蜂窝）立即重连，不等待退避。
- `resume_token` 有效期建议 5 分钟；服务器可返回 `resume_ok=true` 并补发未确认的响应。
- 超过有效期则 `resume_ok=false`，服务器应通过 `system.info` / `session.status` 重新同步状态。
- 设备必须在断开期间停止推送帧与文件块，避免重连后积压。

### 5.6 关闭码

| 码 | 含义 |
|---|---|
| `1000` | 正常关闭 |
| `4401` | 鉴权失败或 `hello` 超时 |
| `4402` | 协议版本不兼容 |
| `4403` | 设备被服务端禁用 |
| `4404` | 同一 `device_id` 被新连接取代 |
| `4405` | 服务器排空 / 重启 |
| `4406` | 心跳超时 / 速率限制 / 资源不足 |

## 6. 通用语义

### 6.1 坐标与目标屏

- `target`：`auto`（默认，跟随当前脚本目标） / `main` / `virtual`。
- `normalized=true` 时坐标为 0~1；否则为 `target` 屏幕像素。
- 输入、截图、OCR 的目标屏必须一致；响应返回 `screen {width,height,rotation}` 便于校验。
- 虚拟屏不支持控件树与 `observe.find` 的 `source=ui`，请改用截图 + OCR + 坐标输入。

### 6.2 幂等

- 所有会改变设备状态的请求必须带 `op_id`（建议 ULID / UUID）。
- 设备保留 60 秒去重窗口；重复 `op_id` 返回原结果并附 `"deduplicated":true`。
- 无 `op_id` 的写操作，服务器不得自动重试。

### 6.3 长任务

- 超过约 20 秒未完成时返回：

```json
{"ok":true,"status":"running","request_id":"op_9f2","elapsed_ms":20104}
```

- 这表示**已提交、结果未知**，不代表失败；用 `system.get_result` 查询，不要直接重试。
- `system.get_result` / `system.list_operations` 不会被设备队列阻塞。

### 6.4 时钟同步

服务器发起：

```json
{"jsonrpc":"2.0","id":"cs-1","method":"system.clock.sync","params":{"t1_ms":1764720100000}}
```

设备返回：

```json
{"jsonrpc":"2.0","id":"cs-1","result":{"ok":true,"t2_ms":1764720100012,"t3_ms":1764720100013}}
```

服务器计算 `offset ≈ ((t2-t1)+(t3-t4))/2`，`rtt = (t4-t1)-(t3-t2)`。
批量“同时执行”使用 `execute_at_ms`（设备时钟换算后调度），局域网精度约 5~20ms，
公网或省电模式下不保证。

### 6.5 订阅事件

```json
{"jsonrpc":"2.0","id":"sub-1","method":"system.subscribe",
 "params":{"events":["run","log","status"],"throttle_ms":500}}
```

- 事件：`run`（开始 / 结束）、`log`（应用日志尾部）、`status`（电量 / 前台包名 / 后端变化）、
  `permission`（授权变化）、`stream`（流状态）。
- 取消订阅：`system.unsubscribe {events:[...]}`。
- 事件是通知，不保证持久化；关键结果仍以 `session.status` / 日志接口为准。

## 7. 方法总览

| 命名空间 | 方法 | 授权 |
|---|---|---|
| `system` | `ping` `info` `capabilities` `clock.sync` `logs.tail` `audit.tail` `get_result` `list_operations` `subscribe` `unsubscribe` `disconnect` `confirm.status` | 无（`disconnect` 仅服务端） |
| `session` | `list` `run` `stop` `status` `env.set` | `scripts` |
| `observe` | `screenshot` `ocr` `ui.dump` `find` `wait` `events` `notifications` | `observe` |
| `input` | `tap` `longpress` `swipe` `gesture` `key` `text` `scroll` | `input` |
| `app` | `list` `launch` `stop` `open_url` `info` `install` `uninstall` | `app`；安装 / 卸载需 `app.dangerous` |
| `file` | `list` `stat` `read` `write` `mkdir` `rename` `copy` `move` `delete` `upload.*` `download.*` `ack` `cancel` | `files.read` / `files.write` |
| `settings` | `schema` `get` `set` `reset` `export` `import` `action` | `settings`；风险项需 `settings.dangerous` |
| `power` | `wake` `lock` `unlock` `reboot` | `unlock` / `power.dangerous` |
| `tool.call` | 直通任意 MCP 工具 | 跟随该工具原有开关 + 对应 grant |
| `stream` | `thumbnail.start` `thumbnail.stop` `video.start` `video.stop` `request_keyframe` `stats` | `stream` |

## 8. 方法与参数

> 下表只列关键参数；未列出的参数沿用 MCP 同名工具的语义与默认值。所有返回统一带
> `ok`、`elapsed_ms`，失败带 `error.code` / `error.message` / `error.retriable`。

### 8.1 `system`

| 方法 | 参数 | 返回 |
|---|---|---|
| `system.ping` | `t_ms` | `t_ms` `time_ms` `uptime_ms` |
| `system.info` | — | `device`（型号 / Android / 分辨率 / 旋转）、`battery`、`foreground`、`backends`、`virtual_screen`、`running_script` |
| `system.capabilities` | — | `capabilities` `backends` `grants` `limits` |
| `system.clock.sync` | `t1_ms` | `t2_ms` `t3_ms` |
| `system.logs.tail` | `lines`(1~2000，默认 200) `grep` | `lines`，先取末尾 64 KiB 内最近的完整记录，再按整行过滤。按级别、时间或运行 ID 查询可使用 MCP 的 `read_logs` |
| `system.audit.tail` | `limit` `since_ms` | `entries`（已脱敏） |
| `system.get_result` | `request_id` | 原操作结果 / `running` / `not_found` |
| `system.list_operations` | `limit` | `operations[]` |
| `system.subscribe` | `events[]` `throttle_ms` | `subscribed[]` |
| `system.unsubscribe` | `events[]` | `subscribed[]` |
| `system.disconnect` | `reason` | `closing:true`（设备随后关闭连接） |
| `system.confirm.status` | `confirm_id` | `pending` / `approved` / `denied` / `expired` |

`system.info` 示例：

```json
{
  "ok": true,
  "device": {"model":"Pixel 8","android_sdk":37,"screen":{"width":1080,"height":2400,"rotation":0}},
  "battery": {"level":86,"charging":true},
  "foreground": {"package":"com.android.settings","main_package":"com.android.settings","virtual_package":null},
  "backends": {"ACCESSIBILITY":true,"SHIZUKU":true,"ADB":false,"ROOT":false,"HID":false},
  "virtual_screen": {"active":false,"mode":"foreground","width":0,"height":0,"dpi":0},
  "running_script": null,
  "elapsed_ms": 18
}
```

### 8.2 `session`

| 方法 | 参数 | 返回 |
|---|---|---|
| `session.list` | — | `runs[]`（最近运行 + 当前运行） |
| `session.run` | `script_id` 或 `source`；`name` `values` `run_mode` `wake` `unlock` `reuse_virtual_screen` `source_sha256` `trigger` | `run_id`；忙时 `queued` / `terminating` |
| `session.stop` | `run_id`（可省略，表示当前） | `stopped` / `not_running` |
| `session.status` | `run_id`（可省略） | `state` `duration_ms` `error` `log_tail` |
| `session.env.set` | `script_id` `key` `value` | `ok`（需 `scripts` + `settings`；当前版本未实现） |

- `source` 用于批量下发临时脚本，不写入脚本中心；运行历史只记录 `name` 与哈希。
- `source` 与 `source_sha256` 同时提供时，设备校验哈希，不一致返回 `stale`。
- 忙时策略沿用「设置 → 脚本运行」中的拒绝 / 排队 / 终止配置。

### 8.3 `observe`

| 方法 | 参数 | 返回 |
|---|---|---|
| `observe.screenshot` | `target` `region=[l,t,r,b]` `scale` `quality` `format=jpeg\|webp` | `image`(Base64) `image_size` `screen_size` `frame_seq` |
| `observe.ocr` | `target` `roi` `lines` `max_gap_x` `max_gap_y` | 文本块（中心 x/y、四边、置信度） |
| `observe.ui.dump` | `target` `selector` `dsl` `max_chars` | `tree` `explain` `codegen` |
| `observe.find` | `text` 或 `by`+`value`；`source=auto\|ocr\|ui\|both` `fuzzy` `min_conf` `target` | 匹配项（中心坐标 + bounds） |
| `observe.wait` | `for=text\|idle` `text` `timeout_ms` `target` | `ok` `degraded` `message` |
| `observe.events` | `action=list\|wait\|idle\|window\|status` `type` `package` `text_contains` `since_seq` `timeout_ms` | 事件 / 状态 |
| `observe.notifications` | `action=list\|latest\|toast_list\|toast_latest` `package` `limit` `since_ms` `detail` `timeout_ms` | 通知 / Toast |

截图建议：批量缩略图走 `stream.thumbnail`；单张调试用 `observe.screenshot`。
`ui.dump` / `find` 在虚拟屏上返回明确错误，不回退到主屏。

### 8.4 `input`

| 方法 | 参数 | 说明 |
|---|---|---|
| `input.tap` | `x` `y` `normalized` `long` `duration_ms` `settle` `target` `op_id` | 点击 / 长按 |
| `input.longpress` | 同 `input.tap`，`long=true` | 显式长按 |
| `input.swipe` | `x1` `y1` `x2` `y2` `duration_ms` `normalized` `settle` `op_id` | 直线滑动 |
| `input.gesture` | `strokes[]` `normalized` `settle` `op_id` | 曲线 / 多指 / 停顿；不支持的后端降级 |
| `input.key` | `key`（名称或 KeyEvent 码） `meta` `op_id` | 按键 |
| `input.text` | `text` `method=auto\|input\|clipboard\|broadcast` `dismiss_ime` `op_id` | 文本输入 |
| `input.scroll` | `dx` `dy` `normalized` `op_id` | 滚动（按后端映射为滑动） |

- `input.text` 的 `by=id` 语义不开放；需要先 `observe.find` 再 `input.tap` 聚焦。
- 命中校验、`dry_run` 通过 `tool.call` 调用 MCP 的 `click` 获得，v1 原生输入接口不重复实现。

### 8.5 `app`

| 方法 | 参数 | 说明 |
|---|---|---|
| `app.list` | `include_system` | 受「应用列表」开关限制 |
| `app.launch` | `package` `op_id` | 命中敏感应用黑名单返回 `blocked` |
| `app.stop` | `package` `op_id` | 需要 Shell 后端；强制停止 |
| `app.open_url` | `url` `op_id` | 浏览器打开 |
| `app.info` | `package` | 版本、安装时间、是否系统应用 |
| `app.install` | `path` `op_id` | 需 `app.dangerous` + 安装未知应用权限 |
| `app.uninstall` | `package` `op_id` | 需 `app.dangerous`，默认需本地确认 |

### 8.6 `power`

| 方法 | 参数 | 授权 | 状态 |
|---|---|---|---|
| `power.wake` | `op_id` | `power` | 未实现 |
| `power.lock` | `op_id` | `power` | 未实现 |
| `power.unlock` | `op_id` | `unlock`；复用设备上已配置的自主解锁 | 未实现 |
| `power.reboot` | `op_id` `confirm_id` | `power.dangerous` + 本地确认 | 未实现 |

`power.unlock` 不会回传凭据；失败只返回原因（无凭据 / 后端不可用 / 解锁失败）。

### 8.7 `tool.call`

```json
{"jsonrpc":"2.0","id":31,"method":"tool.call",
 "params":{"name":"click","arguments":{"by":"text","text":"确定","dry_run":true},"op_id":"op_77"}}
```

- 返回与 MCP `tools/call` 相同的结果字符串。
- 仍受 `ToolPolicy`、MCP 工具开关、敏感应用黑名单与 Shell 护栏约束。
- 这是长尾能力的兜底；高频、需要稳定契约的操作优先使用原生方法。

## 9. 二进制帧

固定 16 字节头（大端）：

```text
偏移  长度  字段
0     1     type
1     1     flags
2     2     channel_id（流 / 传输句柄，1~65535）
4     4     seq（帧序号，从 0 递增）
8     4     pts_ms（设备单调时钟；文件块填 0）
12    4     payload length
16    ...   payload
```

| type | 名称 | payload |
|---|---|---|
| `0x01` | `VIDEO_CONFIG` | SPS + PPS（Annex-B） |
| `0x02` | `VIDEO_FRAME` | 一个访问单元（Annex-B） |
| `0x03` | `THUMBNAIL` | 子头 + JPEG/WebP |
| `0x04` | `AUDIO` | AAC 帧（可选） |
| `0x10` | `FILE_CHUNK` | 原始字节 |
| `0x11` | `CLIPBOARD` | UTF-8 文本 |

`flags` 位定义：

| 位 | 含义 |
|---|---|
| `0x01` | 关键帧 |
| `0x02` | 配置帧 |
| `0x04` | 最后一个分块 / 最后一帧 |
| `0x08` | 重传 |
| `0x10` | 画面发生旋转或尺寸变化 |

缩略图子头（`THUMBNAIL` payload 前 8 字节）：

```text
u16 width, u16 height, u8 rotation(0/1/2/3，×90°), u8 format(1=jpeg,2=webp), u16 reserved
```

## 10. 文件传输

### 10.1 路径与作用域

| 作用域 | 根路径 | 前置条件 |
|---|---|---|
| `app` | 应用私有目录 | 默认可用 |
| `scripts` | 脚本根目录 `scripts/` | 默认可用（写需 `files.write`） |
| `projects` | 脚本根目录 `projects/` | 默认可用 |
| `sdcard` | `/sdcard` 或 `Environment.getExternalStorageDirectory()` | 需「全部文件访问」或 Shizuku / Root |
| `root` | `/` | 仅 Root 后端就绪且 `files.root` 授权（当前版本暂未开放） |

方法参数统一使用 `scope` + 相对 `path`；不传 `scope` 时默认 `app`。也接受绝对路径，
但必须落在对应 scope 根目录内。`scripts` / `projects` 的写操作额外要求 `scripts` 授权，
避免 `files.write` 绕过脚本权限；通过 `app` scope 访问这两个目录会被拒绝。

安全规则：

- 所有路径先 `canonicalPath` 再校验是否位于作用域根目录内；拒绝 `..`、符号链接逃逸、
  空字节与超长路径。
- 默认拒绝列表：`shared_prefs/`、`databases/`、`izuki_remote*`、`adb_identity.enc`、
  `unlock*`、`*.key`、`*.p12`。
- 单文件上限由 `welcome.limits.max_file_bytes` 下发；分块大小默认 64 KiB。
- 删除目录必须显式 `recursive=true`；非空目录默认拒绝。

### 10.2 小文件接口

| 方法 | 参数 | 说明 |
|---|---|---|
| `file.list` | `path` | `entries[{name,path,dir,size,mtime}]` |
| `file.stat` | `path` | `size` `mtime` `sha256`（可选） `dir` |
| `file.read` | `path` `offset` `length` `encoding=base64\|utf8` | 单次上限 512 KiB（base64 后仍低于 1 MiB 文本帧） |
| `file.write` | `path` `data` `encoding` `append` `expected_sha256` | 单次上限 512 KiB |
| `file.mkdir` | `path` | 递归创建 |
| `file.rename` | `from` `to` | 同作用域内 |
| `file.copy` | `from` `to` `overwrite` | 大文件建议走上传 / 下载 |
| `file.move` | `from` `to` `overwrite` | 跨作用域需两次授权 |
| `file.delete` | `path` `recursive` | 需 `files.write` |

### 10.3 上传（服务器 → 设备）

```text
file.upload.init  {path, size, sha256, overwrite}
                  → {transfer_id, channel_id, chunk_size, offset}
  ◀─ FILE_CHUNK (channel_id, seq, flags)
file.ack          {transfer_id, ack_seq, window}
file.upload.commit{transfer_id}
                  → {ok, size, sha256}
file.cancel       {transfer_id, direction:"upload"}
```

- `offset` 非 0 表示断点续传，从该偏移继续发送。
- 设备按 `ack_seq + window` 接收；超出窗口的分块丢弃并返回 `busy` 事件。
- `commit` 必须校验总大小与 `sha256`，不一致返回 `stale` 并删除临时文件。
- 临时文件写入同目录的 `.izuki-upload-<id>.part`，提交后原子重命名。
- 设备按 `UPLOAD_ACK_EVERY=16` 个分块回 `file.ack(direction=upload)`；服务端可据此限流。
- 上传临时文件与 `sha256` 不匹配时会直接清理，不能继续 commit。

### 10.4 下载（设备 → 服务器）

```text
file.download.init {path, offset}
                   → {transfer_id, channel_id, size, sha256, chunk_size}
  ─ FILE_CHUNK (channel_id, seq, flags) ▶
file.ack           {transfer_id, ack_seq, window}
file.download.done {transfer_id}（设备通知）
file.cancel        {transfer_id, direction:"download"}
```

- 设备按窗口（默认 8 个分块）发送，未收到 `ack` 时会暂停；服务器用 `file.ack` 放行后续分块。
- 服务器校验 `sha256` 后再落盘；失败可请求重传指定 `seq`（当前实现由服务端重新发起下载）。
- 下载完成时设备发送 `file.download.done` 通知，携带 `transfer_id` / `size` / `sha256`。

## 11. 设置管理

### 11.1 `settings.schema`

```json
{
  "jsonrpc": "2.0",
  "id": 40,
  "method": "settings.schema",
  "params": {"section": "controller"}
}
```

```json
{
  "ok": true,
  "sections": [
    {
      "key": "controller",
      "title": "控制后端",
      "risk": "low",
      "fields": [
        {"key": "readMode", "type": "enum", "values": ["ACCESSIBILITY", "SHIZUKU", "ADB", "HID", "ROOT"], "nullable": true, "default": null, "risk": "low", "restart": false},
        {"key": "operateMode", "type": "enum", "values": ["ACCESSIBILITY", "SHIZUKU", "ADB", "HID", "ROOT"], "nullable": true, "default": null, "risk": "low", "restart": false},
        {"key": "capabilityPreferences", "type": "object", "risk": "low", "restart": false},
        {"key": "disabledModes", "type": "array", "risk": "low", "restart": false}
      ]
    }
  ],
  "elapsed_ms": 9
}
```

- section 与字段从 `backup/ConfigSections.kt` 派生，不另写一份清单。
- `type`：`bool` `int` `string` `enum` `object` `array` `secret`。
- `risk`：`low` `medium` `high` `critical`；`high` / `critical` 需要 `settings.dangerous`，
  `critical` 还需要设备通知栏本地确认。设备返回 `error.code=confirm_required` 与
  `confirm_id`，服务器用 `system.confirm.status` 轮询；允许后 `result` 字段带回执行结果。
- `restart` 表示设置生效后是否需要重建服务 / Activity。
- `secret` 字段永不返回明文，只返回 `"***"` 与 `secret_set`。

### 11.2 `settings.get` / `settings.set`

```json
{"jsonrpc":"2.0","id":41,"method":"settings.get","params":{"section":"runtime"}}
```

```json
{"jsonrpc":"2.0","id":42,"method":"settings.set",
 "params":{"section":"runtime","values":{"keepAwake":true,"busyPolicy":"queue"},"op_id":"op_88"}}
```

```json
{"ok": true, "applied": true, "restart_required": false, "warnings": [], "elapsed_ms": 12}
```

- `values` 采用与 `ConfigSections` 导出相同的字段名；未知字段返回 `invalid_argument`。
- 部分写入成功时返回 `applied:false` + `applied_fields`，不做静默部分成功。
- 需要重启的配置返回 `restart_required:true`，由服务器决定何时重启。
- `settings.set` 不会触发配置备份，也不会清理凭据。
- 单个字段修改只做必要的运行时联动；改 MCP 端口 / 令牌 / 绑定时会重启监听，
  改 OCR / 截图等参数不会断开远程连接。
- 设备通知权限被关闭时，`critical` 操作无法弹出本地确认，最终会返回 `expired`。

### 11.3 `settings.reset` / `export` / `import`

| 方法 | 参数 | 说明 |
|---|---|---|
| `settings.reset` | `section`（可省略表示全部） | `critical`，需本地确认；不删除脚本、录制、远程凭据 |
| `settings.export` | `sections` | 返回脱敏配置；`secret` 字段只含 `secret_set` |
| `settings.import` | `config` `sections` `dry_run` | `critical`；`dry_run=true` 只返回将覆盖的段，不需要 `settings.dangerous` |

### 11.4 `settings.action`

用于无法用普通字段表达的高危动作：

| action | 说明 | 授权 |
|---|---|---|
| `mcp.rotate_token` | 重新生成 MCP 访问令牌，返回值仅本次可见 | `settings.dangerous` + 本地确认 |
| `unlock.clear` | 清除自主解锁凭据 | `settings.dangerous` + 本地确认 |
| `log.clear` | 清空应用日志 | `settings.dangerous` + 本地确认 |
| `remote.disconnect` | 断开当前远程连接（本地 UI 也可操作） | `settings` |

远程**不能**修改：远程服务器地址、`device_secret`、grant 列表、审计保留策略。
这些只能在设备本地修改，避免服务器被攻破后永久失守。

## 12. 投屏协议

> 默认策略：批量缩略图墙 + 选中设备按需 H.264。当前实现从现有截图帧取图：
> 缩略图走 JPEG；视频用 MediaCodec ByteBuffer 编码 I420，不替换 MediaProjection 的
> VirtualDisplay，因此开流期间截图 / OCR / 虚拟屏仍然可用。代价是视频编码会占用 CPU，
> 默认 720p / 15fps / 2 Mbps，可按设备性能下调。

### 12.1 缩略图

```json
{"jsonrpc":"2.0","id":50,"method":"stream.thumbnail.start",
 "params":{"target":"main","fps":2,"max_width":360,"quality":55}}
```

```json
{"ok":true,"stream_id":1,"channel_id":1,"config":{"fps":2,"width":360,"height":800,"format":"jpeg"}}
```

- 仅在被订阅时编码；画面未变化可跳帧，但至少每 5 秒发一帧心跳帧。
- `stream.thumbnail.stop {stream_id}` 停止并释放编码器。
- 批量墙建议：`fps=1~2`、`max_width=240~360`、`quality=45~60`。

### 12.2 H.264

```json
{"jsonrpc":"2.0","id":51,"method":"stream.video.start",
 "params":{"target":"main","codec":"h264","width":720,"height":1600,"fps":30,"bitrate":2000000}}
```

```json
{
  "ok": true,
  "stream_id": 2,
  "channel_id": 2,
  "codec": "h264",
  "width": 720,
  "height": 1600,
  "rotation": 0,
  "sps": "<Base64>",
  "pps": "<Base64>"
}
```

- 编码：MediaCodec H.264 ByteBuffer，`KEY_LATENCY=1`、`KEY_I_FRAME_INTERVAL=1s`；
  默认 `max_width=720` / `max_height=1280`，实际支持范围以设备能力为准。
- 已编码未 ack 的帧超过窗口（默认 8）时丢帧优先保证低延迟；服务器恢复 ack 后可请求关键帧。
- 编码器通常在首帧后才输出 SPS/PPS；`stream.video.start` 的 `sps` / `pps` 可能为空，
  应以随后的 `VIDEO_CONFIG` 二进制帧为准。
- 关键帧在开始、旋转 / 尺寸变化、丢包恢复时发送；服务器可主动
  `stream.request_keyframe {stream_id}`。
- `stream.ack {stream_id, seq, window}` 由服务器下发；设备未确认帧数超过窗口时丢帧，
  优先保证低延迟而不是完整画面。
- 服务器可随时降级：`stream.video.start` 重新协商，或 `stream.stats` 观察码率 / 丢帧。
- 旋转：`VIDEO_CONFIG` 与关键帧的 `flags` 置 `0x10`，子头或 `system.info` 提供新尺寸；
  服务器更新输入坐标映射。

### 12.3 音频（可选）

- 来源：`AudioPlaybackCapture`（Android 10+），AAC 编码；DRM / 受保护内容会被系统静音。
- 方法：`stream.audio.start` / `stream.audio.stop`，二进制帧 type `0x04`。
- 默认关闭；麦克风采集不属于 v1。

## 13. 批量控制建议

服务端负责：

1. **设备组**：按标签 / 网点 / 型号分组，组内设备只存 `device_id`。
2. **扇出**：为每台设备生成独立 `op_id`，并行下发；记录每台设备的 `ok / error / elapsed_ms`。
3. **屏障**：`session.run` 后等待 `event.run.finished`，全部到齐再进入下一步；
   设置超时与“部分失败是否继续”策略。
4. **时钟同步**：对需要同时动作的步骤，先 `system.clock.sync`，再下发 `execute_at_ms`。
5. **重试**：只重试 `retriable:true` 且带 `op_id` 的操作；`busy` 退避重试，`blocked` 不重试。
6. **一致性**：批量脚本用 `session.run {source, source_sha256}` 下发同一份源码，
   避免各设备脚本版本漂移。
7. **结果聚合**：以 `event.run.finished` + `system.logs.tail` 为准，不要只依赖 HTTP 响应。

设备端不做：

- 不维护设备组、任务 ID、重试计数、跨设备屏障；
- 不缓存其他设备的凭据或地址；
- 不在断线期间排队写操作（只保留最多一个待发送结果，避免重连后补点）。

## 14. 安全模型

完整的 MCP / 远程 / 脚本信任边界与审计限流评估见 [SECURITY.md](SECURITY.md)。

### 14.1 威胁模型

| 威胁 | 缓解 |
|---|---|
| 服务器被攻破 | 设备侧 grant 上限、`settings.dangerous` 不可远程自授、远程不能改连接配置、本地确认、可随时断开 |
| 设备丢失 | 服务器可禁用设备；`device_secret` 可轮换；本地通知常驻显示远程状态 |
| 中间人 | 仅 `wss`，系统信任锚 + 可选证书指纹固定；自建 CA 需用户显式导入 |
| 重放 | TLS + 连接级 Bearer + `op_id` 去重；高风险操作需 `confirm_id` |
| 误操作 | `dry_run`（`tool.call`）、`settle`、幂等、批量屏障、审计 |
| 数据外泄 | `settings.get` 脱敏、文件路径拒绝列表、审计脱敏、远程凭据不参与备份 |

### 14.2 授权（grant）

| grant | 覆盖 |
|---|---|
| `observe` | 截图、OCR、控件树、查找、等待、事件、通知读取 |
| `input` | 点击、滑动、手势、按键、文本、滚动 |
| `app` | 应用列表、启动、打开链接、查询 |
| `app.dangerous` | 安装、卸载、强制停止 |
| `scripts` | 脚本运行、停止、临时源码、脚本环境变量 |
| `shell` | `tool.call shell`；仍受 `ShellGuard` 与高危开关限制 |
| `stream` | 缩略图与视频流 |
| `files.read` | 文件浏览、读取、下载 |
| `files.write` | 写入、上传、重命名、删除 |
| `files.root` | Root 作用域 |
| `settings` | 普通配置读写 |
| `settings.dangerous` | 高危配置、导入 / 重置、轮换 MCP 令牌、清凭据 |
| `unlock` | 解锁 |
| `power` | 点亮 / 锁屏 |
| `power.dangerous` | 重启 |

默认建议：`observe`、`input`、`app`、`stream`、`files.read` 开；其余关（即 `standard` 预设）。
设备 UI 必须显示当前 grant，并支持一键收回全部授权、一键断开连接。
`full` 预设只能由设备本地「一键全部授权」开启，服务器无法远程申请或提权。

### 14.3 本地确认

- 触发：`settings.dangerous` 中的 `critical` 操作、`power.reboot`、`app.uninstall`、
  清除解锁凭据、导入配置。
- 方式：通知栏确认（可选音量键 / 生物识别），60 秒有效。
- 返回：`error.code=confirm_required` + `confirm_id`；服务器用 `system.confirm.status` 轮询。
- 用户拒绝或超时后操作不执行，返回 `cancelled` / `expired`。

### 14.4 审计与限流

- 每次远程调用写入 `remote_audit.jsonl`：方法、脱敏参数、结果、耗时、`op_id`、`session_id`。
- `token` / `password` / `secret` / `authorization` / `pin` 等键在落盘前替换为 `***`。
- 远程可读审计（`system.audit.tail`），但**不能删除**；删除只在设备本地执行。
- 建议限流：控制类 20 req/s、4 个在途；文件 64 KiB 分块、单设备 2 个传输；
  流：1 路视频 + 1 路缩略图。

## 15. 错误码

### 15.1 JSON-RPC 协议错误

| code | 含义 |
|---|---|
| `-32700` | JSON 解析失败 |
| `-32600` | 非法请求 |
| `-32601` | 方法不存在 |
| `-32602` | 参数结构错误 |
| `-32603` | 设备内部错误 |
| `-32001` | 未鉴权 |
| `-32002` | 协议版本不兼容 |
| `-32003` | 设备被禁用 |
| `-32004` | 连接被新会话取代 |
| `-32005` | 速率限制 |
| `-32006` | 载荷过大 |

### 15.2 业务错误（`result.error.code`）

| code | 可重试 | 含义 |
|---|---|---|
| `grant_required` | 否 | 缺少对应 grant |
| `confirm_required` | 否 | 需要设备本地确认，附 `confirm_id` |
| `unsupported` | 否 | 当前后端 / 版本不支持 |
| `unavailable` | 是 | 后端未就绪、虚拟屏未启动、录屏未授权 |
| `blocked` | 否 | 命中敏感应用黑名单或安全策略 |
| `busy` | 是 | 设备队列已满或已有运行中的互斥操作 |
| `not_found` | 否 | 脚本、文件、操作 ID 不存在 |
| `invalid_argument` | 否 | 参数非法 |
| `path_denied` | 否 | 路径越界或命中拒绝列表 |
| `too_large` | 否 | 超过单次 / 单文件上限 |
| `timeout` | 是 | 操作超时，结果可能未知 |
| `cancelled` | 是 | 被用户或服务器取消 |
| `stale` | 否 | 哈希 / 版本不匹配，需要重新读取 |
| `internal` | 是 | 未归类错误 |

## 16. 版本与兼容

- 路径版本：`/v1/device`；握手字段 `protocol: "izuki-remote/1"`。
- 只做加法兼容：新增方法、字段、错误码不升主版本；删除 / 改语义才升 `v2`。
- `hello.features` 用于声明可选能力，例如 `settings.schema.v1`、`file.chunk.v1`、
  `stream.thumbnail.v1`；服务器必须按 features 降级。上面的 `hello` 示例是完整目标，
  当前实现只声明已经可用的项（`grant.presets.v1`、`control.v1`、`session.v1`、
  `settings.schema.v1`、`settings.confirm.v1`、`file.chunk.v1`、
  `stream.thumbnail.v1`、`stream.video.v1`、`pairing.enroll.v1`、
  `discovery.mdns.v1`），未实现的方法不会被声明。
- 未知方法返回 `-32601`；未知字段忽略，不报错。
- 设备侧保留最近 2 个主版本的兼容分支，具体以发布说明为准。

## 17. 服务端实现建议（Node / TypeScript）

仓库内已提供可运行的参考实现：[REMOTE_SERVER.md](REMOTE_SERVER.md) 与 `server/`。
下面是协议层最小要点；部署、enroll、mDNS、控制器 WS 与 Docker 见该文档。

推荐最小栈：

| 层 | 选型 |
|---|---|
| HTTP / 控制器 API | Fastify 或 Hono |
| 设备 WS 网关 | `ws` |
| 校验 / 类型 | `zod` |
| 存储 | SQLite（`better-sqlite3`），可迁移 Postgres |
| 部署 | Docker Compose + Caddy（自动 TLS） |

握手骨架：

```ts
import { WebSocketServer } from "ws";
import { z } from "zod";

const Hello = z.object({
  protocol: z.literal("izuki-remote/1"),
  device_id: z.string().min(1),
  features: z.array(z.string()).default([]),
  grants: z.array(z.string()).default([]),
  time_ms: z.number(),
});

const wss = new WebSocketServer({ noServer: true });

server.on("upgrade", (req, socket, head) => {
  // 校验 Authorization: Bearer <device_secret>，失败直接 401 并销毁 socket
  wss.handleUpgrade(req, socket, head, (ws) => wss.emit("connection", ws, req));
});

wss.on("connection", (ws, req) => {
  const timer = setTimeout(() => ws.close(4401, "hello timeout"), 5000);
  ws.once("message", (raw) => {
    clearTimeout(timer);
    const msg = JSON.parse(raw.toString());
    if (msg.method !== "hello") return ws.close(4402, "hello required");
    const hello = Hello.parse(msg.params);
    ws.send(JSON.stringify({
      jsonrpc: "2.0",
      id: msg.id,
      result: {
        ok: true,
        session_id: crypto.randomUUID(),
        server_time_ms: Date.now(),
        heartbeat_ms: 15000,
        max_inflight: 4,
        granted: hello.grants, // 只能取交集
        limits: { max_file_bytes: 2 * 1024 ** 3, chunk_bytes: 65536, thumbnail_fps: 4, max_streams: 2 },
        resume_token: crypto.randomUUID(),
      },
    }));
  });
});
```

服务端模块建议：

```text
server/
  gateway/     连接、hello、心跳、resume、关闭码
  registry/    设备表、分组、在线状态
  jobs/        扇出、屏障、重试、execute_at 调度
  control/     控制器 REST / WS
  storage/     审计、缩略图、文件索引
  protocol/    zod schema 与版本兼容
```

## 18. 已知限制

- **录屏授权**：`MediaProjection` 授权在重启后失效，远程投屏必须由用户重新确认；
  远程无法绕过系统弹窗。
- **单投影单虚拟屏**：Android 14+ 同一个 projection token 不能创建第二个
  `VirtualDisplay`。主屏开流时需把帧 sink 从 `ImageReader` 切到 `MediaCodec` Surface，
  流期间截图回退到控制后端。
- **虚拟屏控件树**：虚拟屏不支持 `selector.*` / `observe.ui.dump`，只能用截图 + OCR + 坐标。
- **后台保活**：需要前台服务与电池优化白名单；部分 ROM 仍可能在锁屏后回收进程。
- **局域网权限**：Android 17+ 连接局域网自建服务器时需要「本地网络」权限；
  公网服务器不受此限制。
- **批量同步精度**：`execute_at_ms` 为尽力而为，公网、省电模式、低端机可能超过 50ms。
- **明文连接**：`ws://` 仅用于调试；正式部署必须 `wss://`。
- **设置热更新**：端口、令牌、语言等少数配置需要重启服务或重建 Activity，
  以 `settings.set` 返回的 `restart_required` 为准。
- **当前版本未实现**：`power.*`（唤醒 / 锁屏 / 解锁 / 重启）、`session.env.set`、
  音频、Root 作用域文件、远程多用户权限。
