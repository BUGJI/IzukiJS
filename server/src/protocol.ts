export const PROTOCOL = "izuki-remote/1";

/** 与 REMOTE_API 4.1 对齐：单条 Text / Binary 帧最大 1 MiB，额外留出信封空间。 */
export const MAX_WS_PAYLOAD = 1_048_576 + 65_536;

export type JsonRpcId = string | number;

export interface JsonRpcRequest {
  jsonrpc: "2.0";
  id: JsonRpcId;
  method: string;
  params?: Record<string, unknown>;
}

export interface JsonRpcResponse {
  jsonrpc: "2.0";
  id: JsonRpcId | null;
  result?: unknown;
  error?: { code: number; message: string; data?: unknown };
}

export interface JsonRpcNotification {
  jsonrpc: "2.0";
  method: string;
  params?: Record<string, unknown>;
}

export interface HelloParams {
  protocol: string;
  device_id: string;
  device_name?: string;
  app_version?: string;
  android_sdk?: number;
  model?: string;
  locale?: string;
  features: string[];
  grants: string[];
  capabilities: string[];
  backends: string[];
  time_ms?: number;
}

export const RpcErrorCode = {
  PARSE: -32700,
  INVALID_REQUEST: -32600,
  METHOD_NOT_FOUND: -32601,
  INVALID_PARAMS: -32602,
  INTERNAL: -32603,
  UNAUTHORIZED: -32001,
  PROTOCOL: -32002,
  DEVICE_DISABLED: -32003,
  SUPERSEDED: -32004,
  RATE_LIMIT: -32005,
  PAYLOAD_TOO_LARGE: -32006,
} as const;

export function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function parseMessage(text: string): JsonRpcRequest | JsonRpcResponse | JsonRpcNotification | null {
  let value: unknown;
  try {
    value = JSON.parse(text);
  } catch {
    return null;
  }
  if (!isObject(value) || value.jsonrpc !== "2.0") return null;
  if (typeof value.method === "string") {
    const hasId = typeof value.id === "string" || typeof value.id === "number";
    if (hasId) {
      return {
        jsonrpc: "2.0",
        id: value.id as JsonRpcId,
        method: value.method,
        params: isObject(value.params) ? value.params : undefined,
      };
    }
    return {
      jsonrpc: "2.0",
      method: value.method,
      params: isObject(value.params) ? value.params : undefined,
    };
  }
  if ("result" in value || "error" in value) {
    return {
      jsonrpc: "2.0",
      id: (value.id as JsonRpcId | null | undefined) ?? null,
      result: value.result,
      error: isObject(value.error)
        ? {
            code: Number(value.error.code) || RpcErrorCode.INTERNAL,
            message: String(value.error.message || "error"),
            data: value.error.data,
          }
        : undefined,
    };
  }
  return null;
}

export function result(id: JsonRpcId, payload: unknown): JsonRpcResponse {
  return { jsonrpc: "2.0", id, result: payload };
}

export function errorResult(
  id: JsonRpcId | null,
  code: number,
  message: string,
  data?: unknown,
): JsonRpcResponse {
  return { jsonrpc: "2.0", id, error: { code, message, data } };
}

export function notification(method: string, params?: Record<string, unknown>): JsonRpcNotification {
  return { jsonrpc: "2.0", method, params };
}

export function parseHello(params: Record<string, unknown> | undefined): HelloParams {
  if (!params) throw new Error("缺少 hello 参数");
  if (params.protocol !== PROTOCOL) throw new Error(`协议不兼容：${String(params.protocol)}`);
  const deviceId = typeof params.device_id === "string" ? params.device_id.trim() : "";
  if (!deviceId) throw new Error("缺少 device_id");
  return {
    protocol: PROTOCOL,
    device_id: deviceId,
    device_name: typeof params.device_name === "string" ? params.device_name : undefined,
    app_version: typeof params.app_version === "string" ? params.app_version : undefined,
    android_sdk: typeof params.android_sdk === "number" ? params.android_sdk : undefined,
    model: typeof params.model === "string" ? params.model : undefined,
    locale: typeof params.locale === "string" ? params.locale : undefined,
    features: stringList(params.features),
    grants: stringList(params.grants),
    capabilities: stringList(params.capabilities),
    backends: stringList(params.backends),
    time_ms: typeof params.time_ms === "number" ? params.time_ms : undefined,
  };
}

function stringList(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return value.filter((item): item is string => typeof item === "string");
}

/**
 * 服务端到控制器的二进制信封：
 * [version u8][deviceId 长度 u16][deviceId UTF-8][原始 16 字节帧]
 *
 * 这样一条控制器连接可以同时订阅多台设备的缩略图 / 视频。
 */
export function encodeControllerBinary(deviceId: string, frame: Buffer): Buffer {
  const id = Buffer.from(deviceId, "utf8");
  if (id.length > 0xffff) throw new Error("device_id 过长");
  const out = Buffer.allocUnsafe(3 + id.length + frame.length);
  out.writeUInt8(1, 0);
  out.writeUInt16BE(id.length, 1);
  id.copy(out, 3);
  frame.copy(out, 3 + id.length);
  return out;
}

const SENSITIVE = /token|secret|password|passwd|authorization|api[_-]?key|private[_-]?key|credential/i;

/** 审计落盘前的递归脱敏；与 Android 端 MCP/远程审计的键名规则保持一致。 */
export function sanitizeForAudit(value: unknown, depth = 0): unknown {
  if (depth > 4) return "…";
  if (typeof value === "string") return value.length > 500 ? `${value.slice(0, 500)}…` : value;
  if (Array.isArray(value)) {
    return value.slice(0, 50).map((item) => sanitizeForAudit(item, depth + 1));
  }
  if (isObject(value)) {
    const out: Record<string, unknown> = {};
    for (const [key, child] of Object.entries(value)) {
      out[key] = SENSITIVE.test(key) ? "***" : sanitizeForAudit(child, depth + 1);
    }
    return out;
  }
  return value;
}

export function summarizeArgs(value: unknown, max = 200): string {
  try {
    const text = JSON.stringify(sanitizeForAudit(value));
    return text.length > max ? `${text.slice(0, max)}…` : text;
  } catch {
    return "<unserializable>";
  }
}
