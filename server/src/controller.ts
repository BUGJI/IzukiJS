import crypto from "node:crypto";
import type { IncomingMessage } from "node:http";
import type { Duplex } from "node:stream";
import { WebSocket, WebSocketServer, type RawData } from "ws";
import type { ServerConfig } from "./config.js";
import { DeviceGateway, type DeviceSnapshot } from "./gateway.js";
import {
  encodeControllerBinary,
  errorResult,
  isObject,
  parseMessage,
  result,
  RpcErrorCode,
  type JsonRpcId,
} from "./protocol.js";
import type { DeviceStore } from "./store.js";

export interface CommandResult {
  ok: boolean;
  device_id: string;
  result?: unknown;
  error?: { code: string; message: string; retriable?: boolean };
  elapsed_ms: number;
}

export interface BatchResult {
  ok: boolean;
  requested: number;
  responded: number;
  failed: number;
  results: CommandResult[];
}

export class ControllerHub {
  private readonly wss = new WebSocketServer({ noServer: true });
  private readonly clients = new Set<ControllerClient>();

  constructor(
    private readonly config: ServerConfig,
    private readonly store: DeviceStore,
    private readonly gateway: DeviceGateway,
  ) {}

  handleUpgrade(request: IncomingMessage, socket: Duplex, head: Buffer): boolean {
    const url = new URL(request.url ?? "/", "http://localhost");
    if (url.pathname !== "/v1/controller") return false;
    const token = bearer(request.headers.authorization);
    if (!token || !secureEqual(token, this.config.adminToken)) {
      rejectUpgrade(socket, 401, "Unauthorized");
      return true;
    }
    this.wss.handleUpgrade(request, socket, head, (ws) => {
      const client = new ControllerClient(ws, this);
      this.clients.add(client);
      ws.on("close", () => this.clients.delete(client));
      client.sendJson({
        jsonrpc: "2.0",
        method: "controller.ready",
        params: {
          server_time_ms: Date.now(),
          devices: this.gateway.snapshots(),
          limits: { max_batch_devices: this.config.maxBatchDevices },
        },
      });
    });
    return true;
  }

  listDevices(): DeviceSnapshot[] {
    return this.gateway.snapshots();
  }

  snapshot(deviceId: string): DeviceSnapshot | undefined {
    return this.gateway.snapshot(deviceId);
  }

  async command(
    deviceId: string,
    method: string,
    params: Record<string, unknown>,
    timeoutMs = 20_000,
  ): Promise<CommandResult> {
    const response = await this.gateway.request(deviceId, method, params, timeoutMs);
    return {
      ok: response.ok,
      device_id: deviceId,
      result: response.ok ? response.result : undefined,
      error: response.ok ? undefined : response.error,
      elapsed_ms: response.elapsedMs,
    };
  }

  async batch(input: {
    deviceIds: string[];
    method: string;
    params: Record<string, unknown>;
    timeoutMs?: number;
    executeAtMs?: number;
  }): Promise<BatchResult> {
    const deviceIds = [...new Set(input.deviceIds.filter(Boolean))].slice(
      0,
      this.config.maxBatchDevices,
    );
    const params = { ...input.params };
    if (typeof input.executeAtMs === "number" && input.executeAtMs > 0) {
      params.execute_at_ms = input.executeAtMs;
    }
    const results = await Promise.all(
      deviceIds.map((deviceId) =>
        this.command(deviceId, input.method, params, input.timeoutMs ?? 20_000),
      ),
    );
    const failed = results.filter((item) => !item.ok).length;
    return {
      ok: failed === 0,
      requested: deviceIds.length,
      responded: results.length,
      failed,
      results,
    };
  }

  onDeviceOnline(snapshot: DeviceSnapshot): void {
    this.broadcast({
      jsonrpc: "2.0",
      method: "device.status",
      params: { online: true, device: snapshot },
    });
  }

  onDeviceOffline(deviceId: string): void {
    this.broadcast({
      jsonrpc: "2.0",
      method: "device.status",
      params: { online: false, device_id: deviceId },
    });
  }

  onDeviceEvent(deviceId: string, method: string, params: Record<string, unknown>): void {
    this.broadcast({
      jsonrpc: "2.0",
      method: "device.event",
      params: { device_id: deviceId, event: method, params },
    });
  }

  onDeviceBinary(deviceId: string, frame: Buffer): void {
    let envelope: Buffer;
    try {
      envelope = encodeControllerBinary(deviceId, frame);
    } catch {
      return;
    }
    for (const client of this.clients) {
      if (client.isSubscribed(deviceId)) client.sendBinary(envelope);
    }
  }

  close(): void {
    for (const client of this.clients) client.close();
    this.clients.clear();
    this.wss.close();
  }

  private broadcast(message: unknown): void {
    for (const client of this.clients) client.sendJson(message);
  }
}

class ControllerClient {
  private subscribed: Set<string> | null = null;

  constructor(
    private readonly ws: WebSocket,
    private readonly hub: ControllerHub,
  ) {
    ws.on("message", (data, isBinary) => this.onMessage(data, isBinary));
    ws.on("close", () => (this.subscribed = new Set()));
    ws.on("error", () => this.close());
  }

  isSubscribed(deviceId: string): boolean {
    return this.subscribed === null || this.subscribed.has(deviceId);
  }

  sendJson(value: unknown): void {
    if (this.ws.readyState === WebSocket.OPEN) this.ws.send(JSON.stringify(value));
  }

  sendBinary(value: Buffer): void {
    if (this.ws.readyState === WebSocket.OPEN) this.ws.send(value, { binary: true });
  }

  close(): void {
    try {
      this.ws.close(1000, "controller closed");
    } catch {
      // ignore
    }
  }

  private onMessage(data: RawData, isBinary: boolean): void {
    if (isBinary) return;
    const text = Buffer.isBuffer(data) ? data.toString("utf8") : data.toString();
    const message = parseMessage(text);
    if (!message || !("method" in message) || !("id" in message)) {
      this.sendJson(errorResult(null, RpcErrorCode.INVALID_REQUEST, "控制器请求格式错误"));
      return;
    }
    const params = message.params ?? {};
    const id = message.id;
    switch (message.method) {
      case "controller.ping":
        this.sendJson(result(id, { ok: true, time_ms: Date.now() }));
        break;
      case "controller.devices":
        this.sendJson(result(id, { ok: true, devices: this.hub.listDevices() }));
        break;
      case "controller.subscribe": {
        const ids = Array.isArray(params.device_ids)
          ? params.device_ids.filter((item): item is string => typeof item === "string")
          : null;
        this.subscribed = ids && ids.length > 0 ? new Set(ids) : null;
        this.sendJson(
          result(id, {
            ok: true,
            subscribed: this.subscribed ? [...this.subscribed] : "all",
          }),
        );
        break;
      }
      case "controller.command":
        void this.handleCommand(id, params);
        break;
      case "controller.batch":
        void this.handleBatch(id, params);
        break;
      default:
        this.sendJson(errorResult(id, RpcErrorCode.METHOD_NOT_FOUND, `未知方法：${message.method}`));
    }
  }

  private async handleCommand(id: JsonRpcId, params: Record<string, unknown>): Promise<void> {
    const deviceId = stringParam(params.device_id);
    const method = stringParam(params.method);
    if (!deviceId || !method) {
      this.sendJson(errorResult(id, RpcErrorCode.INVALID_PARAMS, "需要 device_id 与 method"));
      return;
    }
    const commandParams = isObject(params.params) ? params.params : {};
    const timeoutMs = typeof params.timeout_ms === "number" ? params.timeout_ms : 20_000;
    const response = await this.hub.command(deviceId, method, commandParams, timeoutMs);
    this.sendJson(result(id, response));
  }

  private async handleBatch(id: JsonRpcId, params: Record<string, unknown>): Promise<void> {
    const deviceIds = Array.isArray(params.device_ids)
      ? params.device_ids.filter((item): item is string => typeof item === "string")
      : [];
    const method = stringParam(params.method);
    if (deviceIds.length === 0 || !method) {
      this.sendJson(
        errorResult(id, RpcErrorCode.INVALID_PARAMS, "需要 device_ids 与 method"),
      );
      return;
    }
    const response = await this.hub.batch({
      deviceIds,
      method,
      params: isObject(params.params) ? params.params : {},
      timeoutMs: typeof params.timeout_ms === "number" ? params.timeout_ms : 20_000,
      executeAtMs: typeof params.execute_at_ms === "number" ? params.execute_at_ms : undefined,
    });
    this.sendJson(result(id, response));
  }
}

function stringParam(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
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

function rejectUpgrade(socket: Duplex, status: number, message: string): void {
  const body = `${message}\n`;
  socket.write(
    `HTTP/1.1 ${status} ${message}\r\n` +
      "Connection: close\r\n" +
      "Content-Type: text/plain; charset=utf-8\r\n" +
      `Content-Length: ${Buffer.byteLength(body)}\r\n\r\n` +
      body,
  );
  socket.destroy();
}
