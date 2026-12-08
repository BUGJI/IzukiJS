# Izuki Remote Controller（参考实现）

Node.js 22 + TypeScript 的远程控制器参考实现：设备主动 `wss` 连入，支持 enroll 配对、
批量命令、控制器 WebSocket、mDNS 发现和配对码/二维码。完整协议与部署说明见
[`../docs/REMOTE_SERVER.md`](../docs/REMOTE_SERVER.md)。

## 快速开始

```bash
cd server
npm ci
cp .env.example .env
# 修改 .env 中的 IZUKI_ADMIN_TOKEN / IZUKI_WS_URL
npm run dev
```

或构建后运行：

```bash
npm run build
npm start
```

创建配对令牌：

```bash
curl -sS -X POST http://127.0.0.1:8787/api/v1/enroll-tokens \
  -H "Authorization: Bearer $IZUKI_ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"preset":"standard","name":"Pixel 8"}'
```

把返回的 `pairing_code`（`IZUKI1:...`）粘贴到设备，或生成二维码让设备扫描。
生产环境必须通过 Caddy/Nginx 终止 TLS 并设置 `IZUKI_WS_URL=wss://.../v1/device`。

## 验证

```bash
npm test
npm run build
# 另开终端启动服务端后：
IZUKI_ADMIN_TOKEN=test-admin BASE=http://127.0.0.1:8787 npm run smoke
```
