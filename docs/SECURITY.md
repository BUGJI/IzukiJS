# 安全模型与信任边界

本文汇总 MCP 服务、远程控制与本地脚本的信任假设、授权边界、令牌生命周期与审计规则。
协议细节见 [MCP.md](MCP.md) 与 [REMOTE_API.md](REMOTE_API.md)，控制后端能力见
[CONTROL_MODES.md](CONTROL_MODES.md)。

[返回文档索引](README.md)

## 信任假设

- **命令行 / 脚本中心里的本地脚本是可信的**：用户在本机编写或导入并手动运行。`@need`
  只决定哪些命名空间被注册，不是安全沙箱；脚本可以调用宿主暴露的 API。
- **MCP 访问令牌等同于设备控制权**：任何持有有效 Bearer Token 的客户端都能读屏、观察
  界面并执行已启用的工具。默认只在回环地址监听，切换到局域网需要显式操作。
- **远程控制服务器不是完全可信的**：设备侧通过 grant 限制服务器能做什么；`full` 预设
  只能由设备本地「一键全部授权」开启，远程无法自我提权或修改连接配置。
- **本机 Android 应用隔离与 Keystore** 是密钥保护的最后防线；备份默认不包含 MCP 令牌与
  远程 `device_secret`。

## 网络暴露默认值

| 入口 | 默认 | 风险控制 |
|---|---|---|
| MCP 服务 | 关闭；启用后默认 `LOCALHOST`（`127.0.0.1`） | 无令牌不启动；局域网模式需本地网络权限（Android 17+）并显式选择 |
| MCP 局域网 | 关闭 | 监听 `0.0.0.0`，仅在可信 Wi-Fi 使用；令牌不要放 query string |
| 远程控制 | 关闭 | 仅连接 `wss://`；`ws://` 仅 debug 构建或显式开启「不安全连接」 |
| 准入 / 配对 | 需设备本地确认 | `enroll_token` 短期、单次使用；`enroll_token` / 令牌不写入日志 |

## 令牌与凭证生命周期

### MCP 访问令牌

- **生成**：首次启用时由 `McpConfig.newToken()` 生成 24 字节随机数（Base64 URL 无填充，
  约 32 个字符），或在设置页手动填写。
- **存储**：`McpConfigRepository` 通过 `SecretCipher`（Android Keystore）加密落盘；配置备份
  包含凭据，导出文件需按机密对待。
- **校验**：`McpHttpHandler` 对每个 `/mcp` 请求做常量时间比较；`/health` 无需鉴权且不含
  凭证。校验先于任何会话查找，已有 `Mcp-Session-Id` 不能绕过 Token 校验。
- **轮换**：设置页「重新生成」需确认；保存后端口 / 令牌变化会重启监听。远程
  `settings.action` 的 `mcp.rotate_token` 需要 `settings.dangerous` 授权并经过设备本地
  确认。新监听器使用新令牌，旧令牌在下一次请求立即返回 `401`。
- **吊销**：没有单独的吊销列表；轮换令牌、关闭 MCP 服务或停用开关即可立即停止访问。
  会话 ID 只是查找键，不能作为独立凭证；已有会话在轮换后仍需新令牌。
- **会话结束**：`DELETE /mcp` 只移除一个 `Mcp-Session-Id`，不吊销令牌；会话表最多保留
  `mcpMaxSessions`（默认 256），超过阈值时按 `mcpSessionTtlMinutes`（默认 1440 分钟）清理
  空闲项。

### 远程控制凭证

- `device_secret` 为 32 字节随机数，经 `SecretCipher` 加密保存，**不写入配置备份**，
  也不出现在 `hello` 中。
- `enroll_token` 由控制器生成，短期且单次使用；`resume_token` 仅用于短断线恢复，有效期
  与轮换由服务端控制。
- 设备侧每次远程调用都按当前 `RemoteConfig.grants` 重新校验；在 UI 收回权限后会触发重新
  握手并向服务器同步新的 grant 列表。`Settings` 的远程导入 / 重置 / 轮换令牌等高危动作
  需要本地通知栏确认。

## 工具与能力授权

### MCP

- 默认只暴露读屏 / 控制类工具；`shell`、脚本管理、`unlock`、录制控制与高危 Shell 均在
  `McpConfig` 中默认关闭，需要在设置页显式开启。
- 工具目录在设备侧构建，未开启的高危工具不会注册，`batch` 内嵌动作复用同一目录与
  `ToolPolicy`，不能借批量参数绕过。
- `ShellGuard` 拦截破坏性命令；敏感应用黑名单对 `app(action=launch)` 生效；自动解锁默认
  关闭且只作用于部分主屏工具。

### 远程控制

- 设备侧 `RemoteGrantPolicy` 把每个方法和 `tool.call` 映射为所需 `RemoteGrant`，再与当前
  已授 grants 求差集；缺少任一 grant 即返回 `grant_required`。`batch` 取子动作 grant 的
  并集，安装 / 卸载同时要求 `app.dangerous` 与 `shell`。
- 工具的开关（如 `shell`、脚本工具、`unlock`）同时受 `RemoteContainer` 中的 grant
  映射与工具目录过滤约束，形成双重检查。
- 远程审计只读资源可远程读取，但不能远程删除。

### 本地脚本与统一执行的现状

- 脚本侧 `@need` 控制命名空间注册；各 API 在运行时仍按控制后端能力 / 权限做检查。
- 统一风险分级与运行时能力闸门已落地，详见 [CAPABILITY_SECURITY.md](CAPABILITY_SECURITY.md)：
  - `ScriptCapabilityPolicy` 把每个命名空间映射到读取 / 操作 / 敏感 / 高危四级，并标注
    `input.lockScreen`、`fs.delete` 等方法级高危覆盖；
  - `ScriptCapabilityGate` 在 `ScriptApiEnvironment.bind` 注册阶段和 `QuickJsBridge`
    每次 JS→Kotlin 调用前（`JsCallGuard`）做可信边界检查，直接调用 `*Raw` 或残留回调
    都不能绕过；
  - 拒绝返回结构化原因（`not_declared` / `not_granted` / `run_inactive` 等）并降级为
    默认返回值，日志只记 `namespace.method -> code`，不记录参数值；
  - 撤销 / 运行结束后的行为与测试见该文档。**`@need` 仍不是安全沙箱**：QuickJS 与宿主
    共享进程，`eval` / `new Function` 不是隔离边界。
- MCP 与脚本共用 `DeviceApiBundle` / `AgentTools` / `ControllerManager` 等底层设备操作和
  能力协商；MCP 继续叠加 `McpConfig` 开关与 `ToolPolicy`，远程继续由 `RemoteGrantPolicy`
  按方法 / 子动作做授权校验，形成多层防线。

## 滥用与限流评估

- **MCP 现有控制**：
  - HTTP 工作线程上限 `mcpMaxClientThreads`（默认 32），超出并发的新连接直接被拒绝；
  - 请求体上限 2 MiB；keep-alive 空闲超时 `mcpIdleTimeoutMs`（默认 120 秒）；
  - 会话数量上限与空闲清理（见上）；设备操作统一进入单线程队列，超过约 20 秒返回
    异步句柄，避免长时间占用 HTTP 线程；
  - 未实现按令牌 / IP 的请求速率限制。局域网模式下持有有效令牌的客户端可产生持续请求；
    当前建议仅在可信网络开启，并依靠令牌轮换与关闭服务止损。若暴露范围扩大，优先在
    `McpHttpHandler` 前增加按令牌的令牌桶限流与 `429`。
- **远程控制**：协议建议控制类 20 req/s、单设备 4 个在途请求；参考服务器
  （`server/`）使用 `IZUKI_MAX_INFLIGHT` 限制并发并在超限时拒绝。文件分块 64 KiB、单设备
  2 个传输、流 1 路视频 + 1 路缩略图。设备侧另外以单线程设备队列串行执行并限制同步等待
  窗口。
- **认证滥用**：Token 为高熵随机值，不做可枚举的用户名密码登录；如未来支持短令牌 / 手工
  弱令牌，应增加尝试次数限制与告警。

## 审计与脱敏

- MCP 审计写入应用私有 `mcp_audit.jsonl`（通过 `izuki://audit` 读取）；远程审计写入
  `remote_audit.jsonl`（远程可读、不可远程删除）。
- 参数落盘前经 `McpAuditSanitizer` 递归脱敏：键名包含 `token`、`password`、`passwd`、
  `secret`、`api_key` / `apikey`、`authorization`、`credential`、`private_key`，或等于
  `pin` / `pincode` / `passcode` 的值替换为 `***`；字符串截断，数组与嵌套深度有上限，
  超大条目替换为占位符。
- 应用日志与 MCP 工具调用日志经 `McpArgumentSummarizer` 做同样的键脱敏，脚本正文与内容
  字段只记录长度 / 哈希；`/mcp` 访问日志只记录会话 ID 前缀与耗时，不记录令牌。
- **已知边界**：脱敏按 JSON 键名工作，不解析自由文本内容（例如 `shell` 命令参数、
  脚本源码中的字符串或工具错误消息）。不要通过工具参数传递明文密钥；错误消息截断到
  500 字符，但若工具把密钥拼进 message 仍可能落盘。
