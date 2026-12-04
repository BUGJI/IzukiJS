import crypto from "node:crypto";
import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import { loadConfig } from "./config.js";
import { ControllerHub } from "./controller.js";
import { DeviceGateway } from "./gateway.js";
import { advertiseMdns } from "./mdns.js";
import { encodeDeepLink, encodePairingCode } from "./pairing.js";
import { sanitizeForAudit } from "./protocol.js";
import { DeviceStore } from "./store.js";

class HttpError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

const config = loadConfig();
const store = new DeviceStore(config.dataDir);
let hub!: ControllerHub;
const gateway = new DeviceGateway(store, config, {
  onDeviceOnline(snapshot) {
    hub.onDeviceOnline(snapshot);
  },
  onDeviceOffline(deviceId) {
    hub.onDeviceOffline(deviceId);
  },
  onDeviceEvent(deviceId, method, params) {
    hub.onDeviceEvent(deviceId, method, params);
  },
  onDeviceBinary(deviceId, frame) {
    hub.onDeviceBinary(deviceId, frame);
  },
});
hub = new ControllerHub(config, store, gateway);
const mdns = advertiseMdns(config);

const server = createServer((request, response) => {
  void handleHttp(request, response).catch((error: unknown) => {
    const status = error instanceof HttpError ? error.status : 500;
    const message =
      error instanceof HttpError
        ? error.message
        : error instanceof Error
          ? error.message
          : "internal error";
    sendJson(response, status, { ok: false, error: message });
  });
});

server.on("upgrade", (request, socket, head) => {
  if (gateway.handleUpgrade(request, socket, head)) return;
  if (hub.handleUpgrade(request, socket, head)) return;
  socket.destroy();
});

server.listen(config.port, () => {
  console.log(`[izuki] controller listening on :${config.port}`);
  console.log(`[izuki] device ws: ${config.wsUrl ?? `ws://127.0.0.1:${config.port}/v1/device`}`);
  if (!config.wsUrl || !config.wsUrl.startsWith("wss://")) {
    console.warn("[izuki] IZUKI_WS_URL 不是 wss://，仅适合本地调试；生产请使用 TLS 反向代理");
  }
});

for (const signal of ["SIGINT", "SIGTERM"] as const) {
  process.on(signal, () => shutdown());
}

let shuttingDown = false;
function shutdown(): void {
  if (shuttingDown) return;
  shuttingDown = true;
  console.log("[izuki] shutting down");
  mdns?.stop();
  hub.close();
  gateway.close();
  store.flush();
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 2_000).unref();
}

async function handleHttp(request: IncomingMessage, response: ServerResponse): Promise<void> {
  setCors(response);
  if (request.method === "OPTIONS") {
    response.writeHead(204);
    response.end();
    return;
  }
  const url = new URL(request.url ?? "/", `http://${request.headers.host ?? "localhost"}`);
  const parts = url.pathname.split("/").filter(Boolean);

  if (request.method === "GET" && url.pathname === "/health") {
    if (!isAdminRequest(request)) {
      sendJson(response, 200, { ok: true, status: "ok", server_time_ms: Date.now() });
      return;
    }
    sendJson(response, 200, {
      ok: true,
      status: "ok",
      server_time_ms: Date.now(),
      devices: store.list().length,
      online: gateway.snapshots().filter((device) => device.online).length,
    });
    return;
  }

  if (request.method === "POST" && url.pathname === "/api/v1/devices/enroll") {
    await handleEnroll(request, response);
    return;
  }

  requireAdmin(request);

  if (request.method === "POST" && url.pathname === "/api/v1/enroll-tokens") {
    await handleCreateEnrollToken(request, response);
    return;
  }

  if (request.method === "POST" && url.pathname === "/api/v1/devices") {
    await handleCreateDevice(request, response);
    return;
  }

  if (request.method === "GET" && url.pathname === "/api/v1/devices") {
    sendJson(response, 200, { ok: true, devices: hub.listDevices() });
    return;
  }

  if (request.method === "GET" && parts.length === 4 && parts[0] === "api" && parts[1] === "v1" && parts[2] === "devices") {
    const device = hub.snapshot(parts[3]);
    if (!device) throw new HttpError(404, "设备不存在");
    sendJson(response, 200, { ok: true, device });
    return;
  }

  if (
    request.method === "POST" &&
    parts.length === 5 &&
    parts[0] === "api" &&
    parts[1] === "v1" &&
    parts[2] === "devices" &&
    parts[4] === "command"
  ) {
    await handleCommand(request, response, parts[3]);
    return;
  }

  if (
    request.method === "POST" &&
    parts.length === 5 &&
    parts[0] === "api" &&
    parts[1] === "v1" &&
    parts[2] === "devices" &&
    parts[4] === "tags"
  ) {
    await handleTags(request, response, parts[3]);
    return;
  }

  if (
    parts.length === 4 &&
    parts[0] === "api" &&
    parts[1] === "v1" &&
    parts[2] === "devices"
  ) {
    if (request.method === "PATCH" || request.method === "PUT") {
      await handleUpdateDevice(request, response, parts[3]);
      return;
    }
    if (request.method === "DELETE") {
      handleDeleteDevice(response, parts[3]);
      return;
    }
  }

  if (
    request.method === "POST" &&
    parts.length === 5 &&
    parts[0] === "api" &&
    parts[1] === "v1" &&
    parts[2] === "devices" &&
    parts[4] === "rotate-secret"
  ) {
    handleRotateSecret(request, response, parts[3]);
    return;
  }

  if (request.method === "POST" && url.pathname === "/api/v1/batch") {
    await handleBatch(request, response);
    return;
  }

  if (request.method === "GET" && url.pathname === "/api/v1/audit") {
    const limit = Number.parseInt(url.searchParams.get("limit") ?? "100", 10) || 100;
    sendJson(response, 200, {
      ok: true,
      entries: store.auditTail(Math.min(1000, Math.max(1, limit))).map((line) => {
        try {
          return JSON.parse(line);
        } catch {
          return line;
        }
      }),
    });
    return;
  }

  throw new HttpError(404, "Not Found");
}

async function handleEnroll(request: IncomingMessage, response: ServerResponse): Promise<void> {
  const token = bearer(request.headers.authorization);
  if (!token) throw new HttpError(401, "缺少 enroll 令牌");
  const consumed = store.consumeEnrollToken(token);
  if (!consumed.ok) {
    throw new HttpError(consumed.reason === "used" ? 409 : 401, `配对令牌不可用：${consumed.reason}`);
  }
  const body = await readJson(request);
  const record = asObject(body);
  const name = stringValue(record.device_name) || stringValue(record.model) || "Izuki device";
  const preferredId = stringValue(record.device_id) || undefined;
  let created;
  try {
    created = store.createDevice({
      id: preferredId,
      name,
      model: stringValue(record.model) || undefined,
      appVersion: stringValue(record.app_version) || undefined,
      androidSdk: numberValue(record.android_sdk),
      preset: consumed.preset,
    });
  } catch (error) {
    throw new HttpError(409, error instanceof Error ? error.message : "设备已存在");
  }
  store.appendAudit({
    action: "enroll",
    deviceId: created.device.id,
    ok: true,
    args: { name, model: record.model, android_sdk: record.android_sdk },
  });
  sendJson(response, 200, {
    device_id: created.device.id,
    device_secret: created.secret,
    ws_url: resolveWsUrl(request),
    server_time_ms: Date.now(),
  });
}

async function handleCreateEnrollToken(
  request: IncomingMessage,
  response: ServerResponse,
): Promise<void> {
  const body = asObject(await readJson(request));
  const ttl = numberValue(body.ttl_seconds) ?? config.enrollTtlSeconds;
  const preset = normalizePreset(stringValue(body.preset));
  const name = stringValue(body.name) || undefined;
  const { token, expiresAt } = store.createEnrollToken({
    ttlSeconds: Math.min(3600, Math.max(30, ttl)),
    preset,
    name,
  });
  const wsUrl = resolveWsUrl(request);
  const code = encodePairingCode({ server: wsUrl, enroll: token, preset, name });
  store.appendAudit({ action: "enroll_token.create", ok: true, args: { preset, name } });
  sendJson(response, 200, {
    ok: true,
    token,
    expires_at: expiresAt,
    ws_url: wsUrl,
    pairing_code: code,
    deep_link: encodeDeepLink(code),
  });
}

async function handleCreateDevice(
  request: IncomingMessage,
  response: ServerResponse,
): Promise<void> {
  const body = asObject(await readJson(request));
  const name = stringValue(body.name);
  const preset = normalizePreset(stringValue(body.preset));
  let created;
  try {
    created = store.createDevice({
      name: name || "Izuki device",
      model: stringValue(body.model) || undefined,
      preset,
      tags: stringList(body.tags),
    });
  } catch (error) {
    throw new HttpError(409, error instanceof Error ? error.message : "设备已存在");
  }
  const wsUrl = resolveWsUrl(request);
  const code = encodePairingCode({
    server: wsUrl,
    secret: created.secret,
    device_id: created.device.id,
    preset,
    name: created.device.name,
  });
  store.appendAudit({ action: "device.create", deviceId: created.device.id, ok: true });
  sendJson(response, 200, {
    ok: true,
    device: store.toPublic(created.device, false),
    // 长期密钥只返回这一次；请立即写入设备或安全存储。
    device_secret: created.secret,
    pairing_code: code,
    deep_link: encodeDeepLink(code),
  });
}

async function handleCommand(
  request: IncomingMessage,
  response: ServerResponse,
  deviceId: string,
): Promise<void> {
  const body = asObject(await readJson(request));
  const method = stringValue(body.method);
  if (!method) throw new HttpError(400, "缺少 method");
  const params = isObject(body.params) ? body.params : {};
  const timeout = numberValue(body.timeout_ms) ?? 20_000;
  const started = Date.now();
  const result = await hub.command(deviceId, method, params, timeout);
  store.appendAudit({
    action: "command",
    deviceId,
    method,
    ok: result.ok,
    durationMs: Date.now() - started,
    args: params,
  });
  sendJson(response, 200, result);
}

async function handleBatch(request: IncomingMessage, response: ServerResponse): Promise<void> {
  const body = asObject(await readJson(request));
  const ids = stringList(body.device_ids);
  const method = stringValue(body.method);
  if (ids.length === 0 || !method) throw new HttpError(400, "需要 device_ids 与 method");
  const params = isObject(body.params) ? body.params : {};
  const started = Date.now();
  const result = await hub.batch({
    deviceIds: ids,
    method,
    params,
    timeoutMs: numberValue(body.timeout_ms) ?? 20_000,
    executeAtMs: numberValue(body.execute_at_ms),
  });
  store.appendAudit({
    action: "batch",
    method,
    ok: result.ok,
    durationMs: Date.now() - started,
    args: { device_ids: ids, params: sanitizeForAudit(params) },
  });
  sendJson(response, 200, result);
}

async function handleTags(
  request: IncomingMessage,
  response: ServerResponse,
  deviceId: string,
): Promise<void> {
  const body = asObject(await readJson(request));
  const device = store.setTags(deviceId, stringList(body.tags));
  if (!device) throw new HttpError(404, "设备不存在");
  hub.notify("device.status", {
    online: gateway.isOnline(deviceId),
    device: store.toPublic(device, gateway.isOnline(deviceId)),
  });
  sendJson(response, 200, { ok: true, device: store.toPublic(device, gateway.isOnline(deviceId)) });
}

async function handleUpdateDevice(
  request: IncomingMessage,
  response: ServerResponse,
  deviceId: string,
): Promise<void> {
  const body = asObject(await readJson(request));
  if (typeof body.disabled !== "boolean") {
    throw new HttpError(400, "目前只支持 disabled 字段");
  }
  const device = store.setDisabled(deviceId, body.disabled);
  if (!device) throw new HttpError(404, "设备不存在");
  if (body.disabled) {
    // 4403 是设备端的致命关闭码：禁用后不会立即无限重试。
    gateway.disconnectDevice(deviceId, 4403, "device disabled");
  }
  store.appendAudit({
    action: body.disabled ? "device.disable" : "device.enable",
    deviceId,
    ok: true,
  });
  const online = body.disabled ? false : gateway.isOnline(deviceId);
  hub.notify("device.status", {
    online,
    device: store.toPublic(device, online),
  });
  sendJson(response, 200, { ok: true, device: store.toPublic(device, online) });
}

function handleDeleteDevice(response: ServerResponse, deviceId: string): void {
  gateway.disconnectDevice(deviceId, 4401, "device deleted");
  if (!store.deleteDevice(deviceId)) throw new HttpError(404, "设备不存在");
  store.appendAudit({ action: "device.delete", deviceId, ok: true });
  hub.onDeviceRemoved(deviceId);
  sendJson(response, 200, { ok: true });
}

function handleRotateSecret(
  request: IncomingMessage,
  response: ServerResponse,
  deviceId: string,
): void {
  const rotated = store.rotateSecret(deviceId);
  if (!rotated) throw new HttpError(404, "设备不存在");
  gateway.disconnectDevice(deviceId, 4401, "device secret rotated");
  const wsUrl = resolveWsUrl(request);
  const code = encodePairingCode({
    server: wsUrl,
    secret: rotated.secret,
    device_id: rotated.device.id,
    preset: rotated.device.preset,
    name: rotated.device.name,
  });
  store.appendAudit({ action: "device.rotate_secret", deviceId, ok: true });
  sendJson(response, 200, {
    ok: true,
    device_id: rotated.device.id,
    // 新密钥只返回这一次；设备需要重新配对。
    device_secret: rotated.secret,
    ws_url: wsUrl,
    pairing_code: code,
    deep_link: encodeDeepLink(code),
  });
}

function requireAdmin(request: IncomingMessage): void {
  if (!isAdminRequest(request)) throw new HttpError(401, "Unauthorized");
}

function isAdminRequest(request: IncomingMessage): boolean {
  const token = bearer(request.headers.authorization);
  return Boolean(token && secureEqual(token, config.adminToken));
}

async function readJson(request: IncomingMessage): Promise<unknown> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of request) {
    const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
    size += buffer.length;
    if (size > config.maxBodyBytes) throw new HttpError(413, "请求体过大");
    chunks.push(buffer);
  }
  if (chunks.length === 0) return {};
  try {
    return JSON.parse(Buffer.concat(chunks).toString("utf8"));
  } catch {
    throw new HttpError(400, "JSON 解析失败");
  }
}

function resolveWsUrl(request: IncomingMessage): string {
  if (config.wsUrl) return config.wsUrl;
  const forwarded = request.headers["x-forwarded-proto"];
  const secure = typeof forwarded === "string" && forwarded.split(",")[0].trim() === "https";
  const rawHost = request.headers.host;
  // 只接受常规 host:port，避免把伪造的 Host 头写进配对码。
  const host =
    rawHost && /^[A-Za-z0-9.:\-\[\]]+$/.test(rawHost)
      ? rawHost
      : `127.0.0.1:${config.port}`;
  return `${secure ? "wss" : "ws"}://${host}/v1/device`;
}

function sendJson(response: ServerResponse, status: number, body: unknown): void {
  const payload = JSON.stringify(body);
  response.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(payload),
  });
  response.end(payload);
}

function setCors(response: ServerResponse): void {
  response.setHeader("Access-Control-Allow-Origin", config.corsOrigin);
  response.setHeader("Access-Control-Allow-Headers", "Authorization, Content-Type");
  response.setHeader("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
}

function bearer(value: string | undefined): string | null {
  if (!value) return null;
  const prefix = "Bearer ";
  return value.toLowerCase().startsWith(prefix.toLowerCase())
    ? value.slice(prefix.length).trim()
    : null;
}

function secureEqual(left: string, right: string): boolean {
  const a = Buffer.from(left);
  const b = Buffer.from(right);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function asObject(value: unknown): Record<string, unknown> {
  if (!isObject(value)) throw new HttpError(400, "请求体必须是 JSON 对象");
  return value;
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function stringValue(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

function numberValue(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function stringList(value: unknown): string[] {
  return Array.isArray(value)
    ? value.filter((item): item is string => typeof item === "string").map((item) => item.trim()).filter(Boolean)
    : [];
}

function normalizePreset(value: string): string {
  const preset = value || "standard";
  if (!["observe", "standard", "full"].includes(preset)) {
    throw new HttpError(400, `未知 preset：${preset}`);
  }
  return preset;
}
