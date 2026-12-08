import crypto, { randomUUID } from "node:crypto";
import type { IncomingMessage } from "node:http";
import type { Duplex } from "node:stream";
import { WebSocket, WebSocketServer, type RawData } from "ws";
import type { ServerConfig } from "./config.js";
import { DeviceGateway, type DeviceSnapshot } from "./gateway.js";
import {
  encodeControllerBinary,
  errorResult,
  isObject,
  MAX_WS_PAYLOAD,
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
  /** 设备侧请求 id；超时后可用 system.get_result 查询。 */
  request_id?: string;
  /** 写操作自动注入的幂等键；调用方重试时应原样复用。 */
  op_id?: string;
}

export interface BatchResult {
  ok: boolean;
  requested: number;
  responded: number;
  failed: number;
  results: CommandResult[];
}

interface TrackedStream {
  key: string;
  owner: ControllerClient;
  deviceId: string;
  streamId: number;
  kind: "video" | "thumbnail";
  stopMethod: string;
  startedAt: number;
}

interface StreamAck {
  deviceId: string;
  channel: number;
  latestSeq: number;
  sentSeq: number;
  updatedAt: number;
}

interface ThumbnailShare {
  key: string;
  deviceId: string;
  streamId: number;
  result: unknown;
  clients: Set<ControllerClient>;
  startedAt: number;
}

interface PendingKeyframe {
  deviceId: string;
  channel: number;
}

const VIDEO_CONFIG = 0x01;
const VIDEO_FRAME = 0x02;
const THUMBNAIL = 0x03;
const KEYFRAME_FLAG = 0x01;
const ACK_INTERVAL_MS = 500;
const ACK_WINDOW = 8;
/** 写操作在没有 op_id 时自动补一个，便于超时后按 request_id / op_id 去重查询。 */
const WRITE_METHOD = /^(input\.|app\.|power\.|session\.|settings?\.|files?\.|record\.)/;

export class ControllerHub {
  private readonly wss = new WebSocketServer({
    noServer: true,
    maxPayload: MAX_WS_PAYLOAD,
  });
  private readonly clients = new Set<ControllerClient>();
  private readonly streams = new Map<ControllerClient, Map<string, TrackedStream>>();
  private readonly thumbnailShares = new Map<string, ThumbnailShare>();
  private readonly acks = new Map<string, StreamAck>();
  private readonly ackTimer: NodeJS.Timeout;

  constructor(
    private readonly config: ServerConfig,
    private readonly store: DeviceStore,
    private readonly gateway: DeviceGateway,
  ) {
    this.ackTimer = setInterval(() => this.flushAcks(), ACK_INTERVAL_MS);
    this.ackTimer.unref();
  }

  get controllerHeartbeatMs(): number {
    return this.config.controllerHeartbeatMs;
  }

  get maxControllerBufferBytes(): number {
    return this.config.maxControllerBufferBytes;
  }

  get maxStreamsPerDevice(): number {
    return this.config.maxStreamsPerDevice;
  }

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
      ws.on("close", () => {
        this.clients.delete(client);
        client.dispose();
      });
      ws.on("error", () => client.close());
      client.sendJson({
        jsonrpc: "2.0",
        method: "controller.ready",
        params: {
          server_time_ms: Date.now(),
          devices: this.gateway.snapshots(),
          limits: {
            max_batch_devices: this.config.maxBatchDevices,
            max_streams_per_device: this.config.maxStreamsPerDevice,
          },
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

  /** 广播一条 JSON-RPC 通知给所有控制台连接。 */
  notify(method: string, params: Record<string, unknown>): void {
    this.broadcast({ jsonrpc: "2.0", method, params });
  }

  async command(
    deviceId: string,
    method: string,
    params: Record<string, unknown>,
    timeoutMs = 20_000,
  ): Promise<CommandResult> {
    const commandParams = { ...params };
    if (WRITE_METHOD.test(method) && commandParams.op_id === undefined) {
      commandParams.op_id = `op_${randomUUID()}`;
    }
    const response = await this.gateway.request(
      deviceId,
      method,
      commandParams,
      Math.min(120_000, Math.max(1_000, timeoutMs)),
    );
    return {
      ok: response.ok,
      device_id: deviceId,
      result: response.ok ? response.result : undefined,
      error: response.ok ? undefined : response.error,
      elapsed_ms: response.elapsedMs,
      request_id: response.requestId,
      op_id: typeof commandParams.op_id === "string" ? commandParams.op_id : undefined,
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

  /**
   * 同一台设备最多同时保留 maxStreamsPerDevice 路流；超出时停掉最旧的，
   * 避免工作台 + 预览 + 多标签页把设备编码器拖垮。
   */
  async ensureStreamSlot(deviceId: string): Promise<void> {
    const list = this.listStreams(deviceId).sort((a, b) => a.startedAt - b.startedAt);
    const overflow = list.length - this.config.maxStreamsPerDevice + 1;
    if (overflow <= 0) return;
    for (const item of list.slice(0, overflow)) {
      await this.command(item.deviceId, item.stopMethod, { stream_id: item.streamId }, 5_000);
      const share =
        item.kind === "thumbnail" ? this.findThumbnailShare(item.deviceId, item.streamId) : undefined;
      if (share) {
        this.thumbnailShares.delete(share.key);
        this.removeTrackedStream(item.deviceId, item.streamId);
      } else {
        this.removeTracked(item);
      }
    }
  }

  trackStream(
    client: ControllerClient,
    deviceId: string,
    method: string,
    params: Record<string, unknown>,
    resultValue: unknown,
  ): void {
    const info = streamMethodInfo(method);
    if (!info || !method.endsWith(".start")) return;
    const streamId = streamIdFrom(resultValue, params);
    if (streamId === null) return;
    const item: TrackedStream = {
      key: trackedKey(info.kind, deviceId, streamId),
      owner: client,
      deviceId,
      streamId,
      kind: info.kind,
      stopMethod: info.stopMethod,
      startedAt: Date.now(),
    };
    let owned = this.streams.get(client);
    if (!owned) {
      owned = new Map();
      this.streams.set(client, owned);
    }
    owned.set(item.key, item);
  }

  releaseStream(
    client: ControllerClient,
    deviceId: string,
    method: string,
    params: Record<string, unknown>,
    resultValue: unknown,
  ): void {
    const info = streamMethodInfo(method);
    if (!info || !method.endsWith(".stop")) return;
    const streamId = streamIdFrom(resultValue, params);
    if (streamId === null) return;
    const owned = this.streams.get(client);
    owned?.delete(trackedKey(info.kind, deviceId, streamId));
    if (owned && owned.size === 0) this.streams.delete(client);
  }

  /** 第二个控制端复用同一路缩略图流，避免每开一个标签页就多编码一路。 */
  joinThumbnail(
    client: ControllerClient,
    deviceId: string,
    params: Record<string, unknown>,
  ): CommandResult | null {
    const key = thumbnailKey(deviceId, params);
    if (!key) return null;
    const share = this.thumbnailShares.get(key);
    if (!share) return null;
    share.clients.add(client);
    this.trackStream(client, deviceId, "stream.thumbnail.start", params, share.result);
    return {
      ok: true,
      device_id: deviceId,
      result: share.result,
      elapsed_ms: 0,
    };
  }

  registerThumbnail(
    client: ControllerClient,
    deviceId: string,
    params: Record<string, unknown>,
    resultValue: unknown,
  ): void {
    const key = thumbnailKey(deviceId, params);
    const streamId = streamIdFrom(resultValue, params);
    if (!key || streamId === null) return;
    const existing = this.thumbnailShares.get(key);
    if (existing) {
      existing.clients.add(client);
      this.trackStream(client, deviceId, "stream.thumbnail.start", params, existing.result);
      if (existing.streamId !== streamId) {
        // 两个控制端几乎同时启动时只保留先到的一路。
        void this.command(deviceId, "stream.thumbnail.stop", { stream_id: streamId }, 5_000).catch(
          () => {},
        );
      }
      return;
    }
    this.thumbnailShares.set(key, {
      key,
      deviceId,
      streamId,
      result: resultValue,
      clients: new Set([client]),
      startedAt: Date.now(),
    });
  }

  /**
   * 控制端停止缩略图：还有其它订阅者时只解除自己的引用；
   * 最后一个订阅者离开时才真正停止设备端编码器。
   */
  async leaveThumbnail(
    client: ControllerClient,
    deviceId: string,
    params: Record<string, unknown>,
  ): Promise<CommandResult | null> {
    const streamId = streamIdFrom(undefined, params);
    if (streamId === null) return null;
    const share = this.findThumbnailShare(deviceId, streamId);
    if (!share) return null;
    share.clients.delete(client);
    this.releaseStream(client, deviceId, "stream.thumbnail.stop", params, { stream_id: streamId });
    if (share.clients.size > 0) {
      return {
        ok: true,
        device_id: deviceId,
        result: { ok: true, stream_id: streamId },
        elapsed_ms: 0,
      };
    }
    this.thumbnailShares.delete(share.key);
    return this.command(deviceId, "stream.thumbnail.stop", { stream_id: streamId }, 5_000);
  }

  private findThumbnailShare(deviceId: string, streamId: number): ThumbnailShare | undefined {
    for (const share of this.thumbnailShares.values()) {
      if (share.deviceId === deviceId && share.streamId === streamId) return share;
    }
    return undefined;
  }

  /** 控制端断开时释放它启动的所有流，避免设备端编码器泄漏。 */
  stopClientStreams(client: ControllerClient): void {
    const owned = this.streams.get(client);
    if (!owned) return;
    this.streams.delete(client);
    for (const item of owned.values()) {
      if (item.kind === "thumbnail") {
        const share = this.findThumbnailShare(item.deviceId, item.streamId);
        if (share) {
          share.clients.delete(client);
          if (share.clients.size === 0) {
            this.thumbnailShares.delete(share.key);
            void this.command(item.deviceId, item.stopMethod, { stream_id: item.streamId }, 5_000).catch(
              () => {},
            );
          }
          continue;
        }
      }
      void this.command(item.deviceId, item.stopMethod, { stream_id: item.streamId }, 5_000).catch(
        () => {},
      );
    }
  }

  private listStreams(deviceId: string): TrackedStream[] {
    const out: TrackedStream[] = [];
    const seen = new Set<string>();
    for (const owned of this.streams.values()) {
      for (const item of owned.values()) {
        if (item.deviceId !== deviceId) continue;
        // 缩略图可能被多个控制端共享，按 streamId 去重后再计算配额。
        const key = `${item.deviceId}\0${item.streamId}`;
        if (seen.has(key)) continue;
        seen.add(key);
        out.push(item);
      }
    }
    return out;
  }

  private removeTracked(item: TrackedStream): void {
    const owned = this.streams.get(item.owner);
    owned?.delete(item.key);
    if (owned && owned.size === 0) this.streams.delete(item.owner);
  }

  private removeTrackedStream(deviceId: string, streamId: number): void {
    for (const [client, owned] of this.streams) {
      for (const [key, item] of owned) {
        if (item.deviceId === deviceId && item.streamId === streamId) owned.delete(key);
      }
      if (owned.size === 0) this.streams.delete(client);
    }
  }

  private forgetDeviceStreams(deviceId: string): void {
    for (const owned of this.streams.values()) {
      for (const [key, item] of owned) {
        if (item.deviceId === deviceId) owned.delete(key);
      }
    }
    for (const [key, share] of this.thumbnailShares) {
      if (share.deviceId === deviceId) this.thumbnailShares.delete(key);
    }
    for (const [key, ack] of this.acks) {
      if (ack.deviceId === deviceId) this.acks.delete(key);
    }
    for (const client of this.clients) client.forgetDevice(deviceId);
  }

  onDeviceOnline(snapshot: DeviceSnapshot): void {
    this.broadcast({
      jsonrpc: "2.0",
      method: "device.status",
      params: { online: true, device: snapshot },
    });
  }

  onDeviceOffline(deviceId: string): void {
    this.forgetDeviceStreams(deviceId);
    this.broadcast({
      jsonrpc: "2.0",
      method: "device.status",
      params: { online: false, device_id: deviceId },
    });
  }

  onDeviceRemoved(deviceId: string): void {
    this.forgetDeviceStreams(deviceId);
    this.broadcast({
      jsonrpc: "2.0",
      method: "device.removed",
      params: { device_id: deviceId },
    });
  }

  onDeviceEvent(deviceId: string, method: string, params: Record<string, unknown>): void {
    const payload = JSON.stringify({
      jsonrpc: "2.0",
      method: "device.event",
      params: { device_id: deviceId, event: method, params },
    });
    // 日志 / 运行事件可能很大，只发给显式订阅该设备的控制端；缓冲过高时直接丢弃，
    // 关键结果仍可通过任务历史 / system.logs.tail 补齐。
    for (const client of this.clients) {
      if (client.isSubscribed(deviceId)) client.sendRawJson(payload, true);
    }
  }

  onDeviceBinary(deviceId: string, frame: Buffer): void {
    if (frame.length < 16) return;
    let envelope: Buffer;
    try {
      envelope = encodeControllerBinary(deviceId, frame);
    } catch {
      return;
    }
    const type = frame.readUInt8(0);
    const flags = frame.readUInt8(1);
    const channel = frame.readUInt16BE(2);
    const seq = frame.readUInt32BE(4);
    // 只把帧发给真正拥有该流的控制端；找不到归属时（例如通过 REST 启动的流）
    // 再退回按设备订阅广播。
    const owners = this.streamOwners(deviceId, channel);
    const targets =
      owners.length > 0
        ? owners
        : [...this.clients].filter((client) => client.isSubscribed(deviceId));
    for (const client of targets) {
      const delivered = client.sendFrame(deviceId, envelope, type, flags, channel);
      // 只有真正进入控制端发送缓冲的视频帧才推进 ack；被丢弃时 ack 停住，
      // 设备端超过窗口后会主动丢帧，形成端到端背压。
      if (delivered && type === VIDEO_FRAME) this.noteAck(deviceId, channel, seq);
    }
  }

  private streamOwners(deviceId: string, streamId: number): ControllerClient[] {
    const owners: ControllerClient[] = [];
    for (const [client, owned] of this.streams) {
      for (const item of owned.values()) {
        if (item.deviceId === deviceId && item.streamId === streamId) {
          owners.push(client);
          break;
        }
      }
    }
    return owners;
  }

  close(): void {
    clearInterval(this.ackTimer);
    for (const client of this.clients) {
      client.dispose();
      client.close();
    }
    this.clients.clear();
    this.streams.clear();
    this.thumbnailShares.clear();
    this.acks.clear();
    this.wss.close();
  }

  private noteAck(deviceId: string, channel: number, seq: number): void {
    const key = `${deviceId}\0${channel}`;
    const ack = this.acks.get(key);
    if (ack) {
      if (seq > ack.latestSeq) ack.latestSeq = seq;
      ack.updatedAt = Date.now();
      return;
    }
    this.acks.set(key, {
      deviceId,
      channel,
      latestSeq: seq,
      sentSeq: -1,
      updatedAt: Date.now(),
    });
  }

  private flushAcks(): void {
    const now = Date.now();
    for (const [key, ack] of this.acks) {
      if (now - ack.updatedAt > 60_000) {
        this.acks.delete(key);
        continue;
      }
      if (ack.latestSeq <= ack.sentSeq) continue;
      const seq = ack.latestSeq;
      ack.sentSeq = seq;
      void this.gateway
        .request(ack.deviceId, "stream.ack", { stream_id: ack.channel, seq, window: ACK_WINDOW }, 5_000)
        .then((response) => {
          if (!response.ok) ack.sentSeq = -1;
        });
    }
    for (const client of this.clients) client.maybeRequestKeyframe();
  }

  private broadcast(message: unknown): void {
    const payload = JSON.stringify(message);
    for (const client of this.clients) client.sendRawJson(payload);
  }
}

class ControllerClient {
  private subscribed: Set<string> | null = null;
  private disposed = false;
  private alive = true;
  private readonly heartbeat: NodeJS.Timeout;
  /** 因发送缓冲过高被丢弃的视频帧，等缓冲恢复后补一个关键帧。 */
  private readonly pendingKeyframes = new Map<string, PendingKeyframe>();

  constructor(
    private readonly ws: WebSocket,
    private readonly hub: ControllerHub,
  ) {
    ws.on("message", (data, isBinary) => this.onMessage(data, isBinary));
    ws.on("pong", () => {
      this.alive = true;
    });
    this.heartbeat = setInterval(() => {
      if (this.disposed || this.ws.readyState !== WebSocket.OPEN) return;
      if (!this.alive) {
        this.ws.terminate();
        return;
      }
      this.alive = false;
      try {
        this.ws.ping();
      } catch {
        // close 事件会统一清理。
      }
    }, this.hub.controllerHeartbeatMs);
    this.heartbeat.unref();
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    clearInterval(this.heartbeat);
    this.pendingKeyframes.clear();
    this.hub.stopClientStreams(this);
  }

  forgetDevice(deviceId: string): void {
    for (const [key, item] of this.pendingKeyframes) {
      if (item.deviceId === deviceId) this.pendingKeyframes.delete(key);
    }
  }

  isSubscribed(deviceId: string): boolean {
    return this.subscribed === null || this.subscribed.has(deviceId);
  }

  sendJson(value: unknown): void {
    this.sendRawJson(JSON.stringify(value));
  }

  sendRawJson(payload: string, droppable = false): void {
    if (this.disposed || this.ws.readyState !== WebSocket.OPEN) return;
    if (droppable && this.ws.bufferedAmount > this.hub.maxControllerBufferBytes) return;
    this.ws.send(payload);
  }

  sendFrame(
    deviceId: string,
    envelope: Buffer,
    type: number,
    flags: number,
    channel: number,
  ): boolean {
    if (this.disposed || this.ws.readyState !== WebSocket.OPEN) return false;
    const buffered = this.ws.bufferedAmount;
    const overBudget = buffered > this.hub.maxControllerBufferBytes;
    if (overBudget && type === VIDEO_FRAME) {
      // 关键帧也允许在极端缓冲下丢弃；恢复后统一补关键帧。
      this.pendingKeyframes.set(`${deviceId}\0${channel}`, { deviceId, channel });
      if ((flags & KEYFRAME_FLAG) === 0 || buffered > this.hub.maxControllerBufferBytes * 2) {
        return false;
      }
    } else if (overBudget && type === THUMBNAIL) {
      // 缩略图下一帧很快会来，慢控制端直接跳过。
      return false;
    } else if (
      overBudget &&
      type !== VIDEO_CONFIG &&
      buffered > this.hub.maxControllerBufferBytes * 2
    ) {
      return false;
    }
    this.ws.send(envelope, { binary: true });
    if (type === VIDEO_FRAME && (flags & KEYFRAME_FLAG) !== 0) {
      this.pendingKeyframes.delete(`${deviceId}\0${channel}`);
    }
    return true;
  }

  maybeRequestKeyframe(): void {
    if (this.disposed || this.pendingKeyframes.size === 0) return;
    if (this.ws.bufferedAmount > this.hub.maxControllerBufferBytes / 2) return;
    for (const [key, item] of this.pendingKeyframes) {
      this.pendingKeyframes.delete(key);
      void this.hub
        .command(item.deviceId, "stream.request_keyframe", { stream_id: item.channel }, 5_000)
        .catch(() => {});
    }
  }

  close(): void {
    try {
      this.ws.close(1000, "controller closed");
    } catch {
      // ignore
    }
  }

  private onMessage(data: RawData, isBinary: boolean): void {
    if (this.disposed || isBinary) return;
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
    if (method === "stream.thumbnail.start") {
      const shared = this.hub.joinThumbnail(this, deviceId, commandParams);
      if (shared) {
        this.sendJson(result(id, shared));
        return;
      }
    }
    if (method === "stream.thumbnail.stop") {
      const shared = await this.hub.leaveThumbnail(this, deviceId, commandParams);
      if (shared) {
        this.sendJson(result(id, shared));
        return;
      }
    }
    const stream = streamMethodInfo(method);
    if (stream && method.endsWith(".start")) {
      await this.hub.ensureStreamSlot(deviceId);
    }
    const response = await this.hub.command(deviceId, method, commandParams, timeoutMs);
    if (method === "stream.thumbnail.start" && response.ok) {
      this.hub.registerThumbnail(this, deviceId, commandParams, response.result);
    } else if (stream) {
      if (method.endsWith(".start") && response.ok) {
        this.hub.trackStream(this, deviceId, method, commandParams, response.result);
      } else if (method.endsWith(".stop")) {
        this.hub.releaseStream(this, deviceId, method, commandParams, response.result);
      }
    }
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

function streamMethodInfo(method: string): { kind: "video" | "thumbnail"; stopMethod: string } | null {
  if (method.startsWith("stream.video.")) {
    return { kind: "video", stopMethod: "stream.video.stop" };
  }
  if (method.startsWith("stream.thumbnail.")) {
    return { kind: "thumbnail", stopMethod: "stream.thumbnail.stop" };
  }
  return null;
}

/** 只有参数完全一致的缩略图请求才共享同一路设备编码。 */
function thumbnailKey(deviceId: string, params: Record<string, unknown>): string {
  const target = typeof params.target === "string" ? params.target : "main";
  const fps = typeof params.fps === "number" ? params.fps : 1;
  const maxWidth = typeof params.max_width === "number" ? params.max_width : 240;
  const quality = typeof params.quality === "number" ? params.quality : 50;
  return `thumb\0${deviceId}\0${target}\0${fps}\0${maxWidth}\0${quality}`;
}

function streamIdFrom(resultValue: unknown, params: Record<string, unknown>): number | null {
  const raw =
    isObject(resultValue) && resultValue.stream_id !== undefined
      ? resultValue.stream_id
      : params.stream_id;
  const streamId = Number(raw);
  return Number.isFinite(streamId) && streamId > 0 ? Math.floor(streamId) : null;
}

function trackedKey(kind: string, deviceId: string, streamId: number): string {
  return `${kind}\0${deviceId}\0${streamId}`;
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
