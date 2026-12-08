# 远程控制器参考实现（Node / TypeScript）

本目录（仓库 `server/`）提供一个可运行的远程控制器参考实现：设备主动 `wss` 连入，
控制器通过 REST / WebSocket 下发命令、批量控制、接收投屏与运行事件。设备侧协议见
[REMOTE_API.md](REMOTE_API.md)。

> 这是**参考实现**，不是多租户生产网关。单进程内存状态、没有 RBAC、没有离线队列；
> 生产部署请放在 Caddy/Nginx 之后，并自行补充限流、监控与持久化。

## 1. 快速开始

```bash
cd server
npm ci
cp .env.example .env
# 必填 IZUKI_ADMIN_TOKEN；本地调试 IZUKI_WS_URL=ws://127.0.0.1:8787/v1/device
npm run dev
```

生产：

```bash
npm run build
npm start
# 或
docker compose up -d --build
```

健康检查：

```bash
curl http://127.0.0.1:8787/health
```

## 2. 环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `IZUKI_ADMIN_TOKEN` | 必填 | 控制器 API / WS 管理令牌；不要给设备 |
| `PORT` | `8787` | HTTP / WebSocket 监听端口 |
| `IZUKI_WS_URL` | 空 | 返回给设备的 WS 地址；生产必须是 `wss://.../v1/device` |
| `IZUKI_DATA_DIR` | `./data` | 设备、配对令牌、审计 JSON 文件目录 |
| `IZUKI_ENROLL_TTL_SECONDS` | `600` | 配对令牌有效期，30~3600 秒 |
| `IZUKI_HEARTBEAT_MS` | `15000` | 设备心跳间隔 |
| `IZUKI_MAX_BATCH_DEVICES` | `100` | 单次批量上限 |
| `IZUKI_MAX_INFLIGHT` | `4` | 下发给设备的并发窗口建议值 |
| `IZUKI_MAX_STREAMS_PER_DEVICE` | `8` | 单设备同时允许的缩略图 + 视频流数量 |
| `IZUKI_MAX_CONTROLLER_BUFFER_BYTES` | `2097152` | 控制器发送缓冲上限；超过后丢帧并补关键帧 |
| `IZUKI_CONTROLLER_HEARTBEAT_MS` | `30000` | 控制器 WS ping 间隔 |
| `IZUKI_MDNS_ENABLED` | `true` | 是否注册 `_izukijs._tcp` |
| `IZUKI_MDNS_NAME` | `Izuki Controller` | mDNS 展示名 |
| `IZUKI_MDNS_PORT` | `PORT` | mDNS 宣告端口（反代时通常是 443） |
| `IZUKI_MDNS_TLS` | 跟随 `IZUKI_WS_URL` | 告知设备使用 `wss` |
| `IZUKI_CORS_ORIGIN` | `*` | 控制器 REST 的 CORS 来源；生产改成具体域名 |

## 3. 配对

### 3.1 创建一次性配对令牌

```bash
curl -sS -X POST http://127.0.0.1:8787/api/v1/enroll-tokens \
  -H "Authorization: Bearer $IZUKI_ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"preset":"standard","name":"Pixel 8","ttl_seconds":600}'
```

```json
{
  "ok": true,
  "token": "<短期令牌>",
  "expires_at": 1764720000000,
  "ws_url": "wss://control.example.com/v1/device",
  "pairing_code": "IZUKI1:...",
  "deep_link": "izukijs://pair?code=IZUKI1..."
}
```

把 `pairing_code` 粘贴到设备，或生成二维码；设备扫码后会弹出本地确认，再调用
`POST /api/v1/devices/enroll` 换取设备密钥。

### 3.2 离线批量：预发设备密钥

```bash
curl -sS -X POST http://127.0.0.1:8787/api/v1/devices \
  -H "Authorization: Bearer $IZUKI_ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"name":"机架 01","preset":"full","tags":["rack-a"]}'
```

返回的 `device_secret` 只出现一次；`pairing_code` 已包含 `secret` + `device_id`。
设备端会显示“长期密钥”风险提示并要求确认。不要把这类响应写日志或工单。

### 3.3 设备端 enroll

```http
POST /api/v1/devices/enroll
Authorization: Bearer <enroll_token>
Content-Type: application/json
```

```json
{
  "device_name": "Pixel 8",
  "device_id": "dev_7f3a9c2e",
  "app_version": "1.2.7",
  "android_sdk": 37,
  "model": "Pixel 8"
}
```

```json
{
  "device_id": "dev_7f3a9c2e",
  "device_secret": "<长期密钥>",
  "ws_url": "wss://control.example.com/v1/device",
  "server_time_ms": 1764720000000
}
```

- 令牌单次使用、过期或已用返回 401/409。
- `device_id` 可由设备生成并上报；服务端只保存密钥哈希。
- 设备随后连接 `ws_url`，头 `Authorization: Bearer <device_secret>`。

## 4. REST API

除 `/health` 与设备 enroll 外，都需要 `Authorization: Bearer <IZUKI_ADMIN_TOKEN>`。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health` | 健康检查；未登录只返回状态，管理员令牌可看设备数量 |
| POST | `/api/v1/enroll-tokens` | 创建短期配对令牌 + 配对串 |
| POST | `/api/v1/devices` | 预发设备密钥（返回一次） |
| POST | `/api/v1/devices/enroll` | 设备用 enroll 令牌换取密钥 |
| GET | `/api/v1/devices` | 设备列表、在线状态、授权快照 |
| GET | `/api/v1/devices/{id}` | 单台设备快照 |
| PATCH | `/api/v1/devices/{id}` | 启用 / 禁用设备（`{"disabled":true}`） |
| DELETE | `/api/v1/devices/{id}` | 删除设备并断开当前连接 |
| POST | `/api/v1/devices/{id}/rotate-secret` | 轮换设备密钥并返回新配对码 |
| POST | `/api/v1/devices/{id}/command` | 下发一条 JSON-RPC 方法 |
| POST | `/api/v1/devices/{id}/tags` | 设置设备标签 |
| POST | `/api/v1/batch` | 批量下发并聚合结果 |
| GET | `/api/v1/audit?limit=100` | 审计日志尾部（已脱敏） |

### 4.1 单条命令

```bash
curl -sS -X POST http://127.0.0.1:8787/api/v1/devices/dev_123/command \
  -H "Authorization: Bearer $IZUKI_ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"method":"input.tap","params":{"x":0.5,"y":0.8,"normalized":true,"op_id":"op_1"}}'
```

返回：

```json
{
  "ok": true,
  "device_id": "dev_123",
  "result": {"ok": true, "elapsed_ms": 21},
  "elapsed_ms": 25,
  "request_id": "srv_12",
  "op_id": "op_..."
}
```

设备返回 `running + request_id` 时，原样透传；控制器可用 `system.get_result` 继续查询。
写方法没有带 `op_id` 时服务端会自动补一个，并在响应里返回，重试时应原样复用。

### 4.2 批量

```bash
curl -sS -X POST http://127.0.0.1:8787/api/v1/batch \
  -H "Authorization: Bearer $IZUKI_ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "device_ids": ["dev_1", "dev_2"],
    "method": "session.run",
    "params": {"source": "toast(\"hello\")", "name": "batch-hello"},
    "execute_at_ms": 1764720000000
  }'
```

```json
{
  "ok": true,
  "requested": 2,
  "responded": 2,
  "failed": 0,
  "results": [
    {"ok": true, "device_id": "dev_1", "result": {"ok": true, "run_id": "run_1"}, "elapsed_ms": 31},
    {"ok": false, "device_id": "dev_2", "error": {"code": "offline", "message": "设备不在线"}, "elapsed_ms": 0}
  ]
}
```

- 设备离线不阻塞其它设备；`failed > 0` 时总 `ok=false`。
- `execute_at_ms` 原样放进设备参数，由设备按同步后的时钟调度。
- 批量结果只代表**下发时**的状态；脚本完成应订阅 `device.event` 的 `event.run.finished`。

## 5. 控制器 WebSocket

连接：

```text
wss://control.example.com/v1/controller
Authorization: Bearer <IZUKI_ADMIN_TOKEN>
```

连接后服务器推送：

```json
{"jsonrpc":"2.0","method":"controller.ready","params":{"server_time_ms":1764720000000,"devices":[...],"limits":{"max_batch_devices":100}}}
```

请求方法：

| 方法 | 参数 | 说明 |
|---|---|---|
| `controller.devices` | — | 设备快照 |
| `controller.subscribe` | `device_ids?` | 只接收这些设备的二进制帧 / 事件；省略或空表示全部 |
| `controller.command` | `device_id` `method` `params` `timeout_ms?` | 单条命令 |
| `controller.batch` | `device_ids` `method` `params` `execute_at_ms?` `timeout_ms?` | 批量 |
| `controller.ping` | — | 心跳 |

服务器推送通知：

```json
{"jsonrpc":"2.0","method":"device.status","params":{"online":true,"device":{...}}}
```

```json
{"jsonrpc":"2.0","method":"device.event","params":{
  "device_id":"dev_123",
  "event":"event.run.finished",
  "params":{"run_id":"run_1","status":"success","success":true}
}}
```

### 5.1 二进制信封

设备发来的缩略图 / H.264 / 文件块会以二进制帧转发给控制器。因为一条控制器连接可能
订阅多台设备，服务端在原始 16 字节帧前加了设备标识：

```text
u8 version=1
u16 deviceIdLength
deviceId UTF-8
原始帧：u8 type + u8 flags + u16 channel + u32 seq + u32 pts_ms + u32 len + payload
```

控制器解析出 `device_id` 后，再按 [REMOTE_API.md](REMOTE_API.md#9-二进制帧) 解析
`THUMBNAIL` / `VIDEO_CONFIG` / `VIDEO_FRAME` / `FILE_CHUNK`。

## 6. mDNS 发现

服务端启动时注册：

- 服务类型：`_izukijs._tcp`
- TXT：`path=/v1/device`、`tls=1|0`
- 端口：`IZUKI_MDNS_PORT`

设备「搜索局域网控制器」会列出服务名与地址，点击后填入服务器地址；仍然需要
enroll 令牌或设备密钥才能连接。Android 17+ 需要设备端「本地网络」权限。

反代部署时 `IZUKI_MDNS_PORT` 通常填 443，`IZUKI_MDNS_TLS=true`。

## 7. TLS 与部署

生产必须使用 TLS。最简 Caddy：

```caddyfile
control.example.com {
    reverse_proxy 127.0.0.1:8787
}
```

环境变量：

```bash
IZUKI_WS_URL=wss://control.example.com/v1/device
IZUKI_MDNS_PORT=443
IZUKI_MDNS_TLS=true
IZUKI_CORS_ORIGIN=https://control.example.com
```

WebSocket 的 `Authorization` 头会原样透传到上游 Node，Caddy 默认保留请求头。

### Docker

```bash
cd server
cp .env.example .env
docker compose up -d --build
```

`./data` 挂载到容器 `/app/data`，包含 `devices.json`、`enroll-tokens.json`、
`audit.jsonl`。请限制该目录权限并纳入备份。

## 8. 安全模型

- `IZUKI_ADMIN_TOKEN` 只用于控制器 API / WS；设备使用独立的 `device_secret`。
- 设备密钥只保存 SHA-256 哈希；enroll 令牌单次使用、默认 10 分钟过期。
- 设备端授权（grant）由设备本地确认，服务端只能读取快照，不能提权。
- 审计记录方法、设备、耗时与脱敏参数；`token` / `secret` / `password` 等键替换为 `***`。
- 请求体上限默认 1 MiB；批量上限默认 100 台。
- 生产建议在反向代理层加 IP 限流、WAF 与访问日志脱敏；不要在 URL query 里放令牌。

## 9. 已知限制

- 单进程内存状态；多副本部署需要粘性会话 + Redis/数据库，当前未实现。
- 没有用户体系 / RBAC；一个管理员令牌管理全部设备。
- 没有离线命令队列；设备离线时批量项直接返回 `offline`。
- 运行完成、文件 ack、投屏帧依赖设备主动推送；重连期间可能丢失短事件。
- `execute_at_ms` 是尽力而为，公网 / 省电模式下精度不保证。
- 参考实现未内置自动更新、TLS 证书管理、录像归档和缩略图落盘。

## 10. 测试

```bash
cd server
npm test
npm run build
# 启动服务端后
IZUKI_ADMIN_TOKEN=test-admin BASE=http://127.0.0.1:8787 npm run smoke
```

设备侧测试步骤见 [TESTING.md](TESTING.md) 与 [REMOTE_API.md](REMOTE_API.md)。
