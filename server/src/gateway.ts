import { randomUUID } from "node:crypto";
import type { IncomingMessage } from "node:http";
import type { Duplex } from "node:stream";
import { WebSocket, WebSocketServer, type RawData } from "ws";
import type { ServerConfig } from "./config.js";
import {
  errorResult,
  MAX_WS_PAYLOAD,
  parseHello,
  parseMessage,
  result,
  RpcErrorCode,
  type HelloParams,
  type JsonRpcId,
  type JsonRpcNotification,
  type JsonRpcRequest,
} from "./protocol.js";
import { DeviceStore, randomToken, type StoredDevice } from "./store.js";

export interface DeviceSnapshot {
  id: string;
  name: string;
  online: boolean;
  model?: string;
  appVersion?: string;
  androidSdk?: number;
  grants: string[];
  tags: string[];
  preset?: string;
  lastSeenAt?: number;
  connectedAt?: number;
  sessionId?: string;
}

export type DeviceCallResult =
  | { ok: true; result: unknown; elapsedMs: number; requestId?: string }
  | {
      ok: false;
      error: { code: string; message: string; retriable?: boolean };
      elapsedMs: number;
      requestId?: string;
    };

export interface DeviceEventSink {
  onDeviceOnline(snapshot: DeviceSnapshot): void;
  onDeviceOffline(deviceId: string): void;
  onDeviceEvent(deviceId: string, method: string, params: Record<string, unknown>): void;
  onDeviceBinary(deviceId: string, frame: Buffer): void;
}

interface PendingRequest {
  id: string;
  method: string;
  startedAt: number;
  resolve: (value: DeviceCallResult) => void;
  timer: NodeJS.Timeout;
}

export class DeviceGateway {
  private readonly wss = new WebSocketServer({
    noServer: true,
    maxPayload: MAX_WS_PAYLOAD,
  });
  private readonly connections = new Map<string, DeviceConnection>();

  constructor(
    private readonly store: DeviceStore,
    private readonly config: ServerConfig,
    private readonly sink: DeviceEventSink,
  ) {}

  handleUpgrade(request: IncomingMessage, socket: Duplex, head: Buffer): boolean {
    const url = new URL(request.url ?? "/", "http://localhost");
    if (url.pathname !== "/v1/device") return false;
    const secret = bearer(request.headers.authorization);
    const device = secret ? this.store.authenticate(secret) : null;
    if (!device) {
      rejectUpgrade(socket, 401, "Unauthorized");
      return true;
    }
    if (device.disabled) {
      // 协议 4403：设备被服务端禁用；设备端会把它当致命关闭码，不再重连。
      this.wss.handleUpgrade(request, socket, head, (ws) => {
        ws.on("error", () => {});
        try {
          ws.close(4403, "device disabled");
        } catch {
          // ignore
        }
      });
      return true;
    }
    this.wss.handleUpgrade(request, socket, head, (ws) => {
      const connection = new DeviceConnection(device, ws, this.store, this.config, this.sink, this);
      const existing = this.connections.get(device.id);
      // 先换表再关旧连接，旧连接的 close 回调就不会把新连接误判成离线。
      this.connections.set(device.id, connection);
      if (existing) existing.close(4404, "superseded");
    });
    return true;
  }

  request(
    deviceId: string,
    method: string,
    params: Record<string, unknown>,
    timeoutMs = 20_000,
  ): Promise<DeviceCallResult> {
    const connection = this.connections.get(deviceId);
    if (!connection) {
      return Promise.resolve({
        ok: false,
        error: { code: "offline", message: "设备不在线", retriable: true },
        elapsedMs: 0,
      });
    }
    return connection.request(method, params, timeoutMs);
  }

  isOnline(deviceId: string): boolean {
    return this.connections.get(deviceId)?.ready ?? false;
  }

  /** 主动断开设备；用于禁用、吊销密钥或删除设备。 */
  disconnectDevice(deviceId: string, code: number, reason: string): void {
    this.connections.get(deviceId)?.close(code, reason);
  }

  snapshots(): DeviceSnapshot[] {
    return this.store.list().map((device) => {
      const connection = this.connections.get(device.id);
      return {
        id: device.id,
        name: device.name,
        online: connection?.ready ?? false,
        model: device.model,
        appVersion: device.appVersion,
        androidSdk: device.androidSdk,
        grants: device.grants,
        tags: device.tags,
        preset: device.preset,
        lastSeenAt: device.lastSeenAt,
        connectedAt: connection?.connectedAt,
        sessionId: connection?.sessionId,
      };
    });
  }

  snapshot(deviceId: string): DeviceSnapshot | undefined {
    const device = this.store.find(deviceId);
    if (!device) return undefined;
    const connection = this.connections.get(deviceId);
    return {
      id: device.id,
      name: device.name,
      online: connection?.ready ?? false,
      model: device.model,
      appVersion: device.appVersion,
      androidSdk: device.androidSdk,
      grants: device.grants,
      tags: device.tags,
      preset: device.preset,
      lastSeenAt: device.lastSeenAt,
      connectedAt: connection?.connectedAt,
      sessionId: connection?.sessionId,
    };
  }

  close(): void {
    for (const connection of this.connections.values()) connection.close(4405, "server shutdown");
    this.connections.clear();
    this.wss.close();
  }

  onConnectionClosed(deviceId: string, connection: DeviceConnection): void {
    if (this.connections.get(deviceId) === connection) {
      this.connections.delete(deviceId);
      this.sink.onDeviceOffline(deviceId);
    }
  }
}

class DeviceConnection {
  readonly sessionId = randomUUID();
  readonly connectedAt = Date.now();
  ready = false;
  hello?: HelloParams;

  private readonly pending = new Map<string, PendingRequest>();
  private sequence = 0;
  private helloTimer: NodeJS.Timeout;
  private heartbeatTimer?: NodeJS.Timeout;
  private lastPongAt = Date.now();
  private missedPings = 0;
  private closed = false;

  constructor(
    private readonly device: StoredDevice,
    private readonly ws: WebSocket,
    private readonly store: DeviceStore,
    private readonly config: ServerConfig,
    private readonly sink: DeviceEventSink,
    private readonly gateway: DeviceGateway,
  ) {
    this.helloTimer = setTimeout(() => this.close(4401, "hello timeout"), 5000);
    ws.on("message", (data, isBinary) => this.onMessage(data, isBinary));
    ws.on("close", () => this.onClose());
    ws.on("error", () => this.close(1011, "socket error"));
  }

  request(
    method: string,
    params: Record<string, unknown>,
    timeoutMs: number,
  ): Promise<DeviceCallResult> {
    if (!this.ready || this.closed || this.ws.readyState !== WebSocket.OPEN) {
      return Promise.resolve({
        ok: false,
        error: { code: "offline", message: "设备连接未就绪", retriable: true },
        elapsedMs: 0,
      });
    }
    // 心跳与停止流不计入并发窗口：满负载时也要能探活和释放编码器。
    const exempt = method === "system.ping" || method.endsWith(".stop");
    if (!exempt && this.pending.size >= this.config.maxInflight) {
      return Promise.resolve({
        ok: false,
        error: {
          code: "busy",
          message: `设备未完成请求已达上限（${this.config.maxInflight}）`,
          retriable: true,
        },
        elapsedMs: 0,
      });
    }
    const id = `srv_${++this.sequence}`;
    const startedAt = Date.now();
    return new Promise<DeviceCallResult>((resolve) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        resolve({
          ok: false,
          error: {
            code: "timeout",
            message: "设备响应超时；操作可能已执行，请用 request_id 查询",
            retriable: true,
          },
          elapsedMs: Date.now() - startedAt,
          requestId: id,
        });
      }, Math.min(120_000, Math.max(1_000, timeoutMs)));
      this.pending.set(id, {
        id,
        method,
        startedAt,
        resolve: (value) => resolve(value),
        timer,
      });
      this.sendJson({ jsonrpc: "2.0", id, method, params });
    });
  }

  close(code: number, reason: string): void {
    if (this.closed) return;
    this.closed = true;
    clearTimeout(this.helloTimer);
    if (this.heartbeatTimer) clearInterval(this.heartbeatTimer);
    for (const pending of this.pending.values()) {
      clearTimeout(pending.timer);
      pending.resolve({
        ok: false,
        error: { code: "offline", message: "设备连接已关闭", retriable: true },
        elapsedMs: Date.now() - pending.startedAt,
        requestId: pending.id,
      });
    }
    this.pending.clear();
    try {
      this.ws.close(code, reason);
    } catch {
      // ignore
    }
  }

  private onMessage(data: RawData, isBinary: boolean): void {
    if (this.closed) return;
    if (isBinary) {
      if (this.ready) {
        const frame = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
        this.sink.onDeviceBinary(this.device.id, frame);
      }
      return;
    }
    const text = Buffer.isBuffer(data) ? data.toString("utf8") : data.toString();
    const message = parseMessage(text);
    if (!message) {
      this.sendJson(errorResult(null, RpcErrorCode.PARSE, "JSON 解析失败"));
      return;
    }
    if (isRequest(message)) {
      if (!this.ready && message.method === "hello") {
        this.handleHello(message.id, message.params);
      } else if (!this.ready) {
        this.close(4401, "hello required");
      } else {
        this.sendJson(
          errorResult(message.id, RpcErrorCode.METHOD_NOT_FOUND, `未知方法：${message.method}`),
        );
      }
      return;
    }
    if (isNotification(message)) {
      if (this.ready) {
        this.sink.onDeviceEvent(
          this.device.id,
          message.method,
          message.params ?? {},
        );
      }
      return;
    }
    // 响应
    if (message.id !== null) {
      const pending = this.pending.get(String(message.id));
      if (!pending) return;
      clearTimeout(pending.timer);
      this.pending.delete(String(message.id));
      const elapsedMs = Date.now() - pending.startedAt;
      if (message.error) {
        pending.resolve({
          ok: false,
          error: {
            code: String(message.error.code),
            message: message.error.message,
            retriable: false,
          },
          elapsedMs,
          requestId: pending.id,
        });
      } else {
        pending.resolve({
          ok: true,
          result: message.result,
          elapsedMs,
          requestId: pending.id,
        });
      }
    }
  }

  private handleHello(id: JsonRpcId, params: Record<string, unknown> | undefined): void {
    let hello: HelloParams;
    try {
      hello = parseHello(params);
    } catch (error) {
      this.close(4402, error instanceof Error ? error.message : "hello 参数错误");
      return;
    }
    if (hello.device_id !== this.device.id) {
      this.close(4401, "device_id 与凭据不匹配");
      return;
    }
    clearTimeout(this.helloTimer);
    this.hello = hello;
    this.ready = true;
    this.store.updatePresence(this.device.id, {
      model: hello.model,
      appVersion: hello.app_version,
      androidSdk: hello.android_sdk,
      grants: hello.grants,
    });
    this.sendJson(
      result(id, {
        ok: true,
        session_id: this.sessionId,
        server_time_ms: Date.now(),
        heartbeat_ms: this.config.heartbeatMs,
        max_inflight: this.config.maxInflight,
        granted: hello.grants,
        resume_ok: false,
        resume_token: randomToken(16),
        limits: {
          max_file_bytes: 2 * 1024 * 1024 * 1024,
          chunk_bytes: 65_536,
          thumbnail_fps: 4,
          max_streams: 2,
        },
      }),
    );
    this.startHeartbeat();
    this.sink.onDeviceOnline(this.gateway.snapshot(this.device.id) ?? {
      id: this.device.id,
      name: this.device.name,
      online: true,
      grants: hello.grants,
      tags: this.device.tags,
      connectedAt: this.connectedAt,
      sessionId: this.sessionId,
    });
  }

  private startHeartbeat(): void {
    if (this.heartbeatTimer) clearInterval(this.heartbeatTimer);
    this.heartbeatTimer = setInterval(() => {
      if (!this.ready || this.closed) return;
      if (Date.now() - this.lastPongAt > this.config.heartbeatMs * 3) {
        this.close(4406, "heartbeat timeout");
        return;
      }
      void this.request("system.ping", { t_ms: Date.now() }, 5_000).then((response) => {
        if (response.ok) {
          this.lastPongAt = Date.now();
          this.missedPings = 0;
        } else {
          this.missedPings += 1;
          if (this.missedPings >= 3) this.close(4406, "heartbeat timeout");
        }
      });
    }, this.config.heartbeatMs);
  }

  private onClose(): void {
    this.closed = true;
    clearTimeout(this.helloTimer);
    if (this.heartbeatTimer) clearInterval(this.heartbeatTimer);
    for (const pending of this.pending.values()) {
      clearTimeout(pending.timer);
      pending.resolve({
        ok: false,
        error: { code: "offline", message: "设备连接已断开", retriable: true },
        elapsedMs: Date.now() - pending.startedAt,
        requestId: pending.id,
      });
    }
    this.pending.clear();
    this.gateway.onConnectionClosed(this.device.id, this);
  }

  private sendJson(value: unknown): void {
    if (this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(value));
    }
  }
}

function isRequest(message: ReturnType<typeof parseMessage>): message is JsonRpcRequest {
  return !!message && "method" in message && "id" in message;
}

function isNotification(
  message: ReturnType<typeof parseMessage>,
): message is JsonRpcNotification {
  return !!message && "method" in message && !("id" in message);
}

function bearer(value: string | undefined): string | null {
  if (!value) return null;
  const prefix = "Bearer ";
  return value.toLowerCase().startsWith(prefix.toLowerCase())
    ? value.slice(prefix.length).trim()
    : null;
}

function rejectUpgrade(socket: Duplex, status: number, message: string): void {
  const body = `${message}\n`;
  const response =
    `HTTP/1.1 ${status} ${message}\r\n` +
    "Connection: close\r\n" +
    "Content-Type: text/plain; charset=utf-8\r\n" +
    `Content-Length: ${Buffer.byteLength(body)}\r\n\r\n` +
    body;
  try {
    socket.write(response);
  } finally {
    socket.destroy();
  }
}
