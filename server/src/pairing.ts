import { deflateRawSync, inflateRawSync } from "node:zlib";

export interface PairingConfig {
  server: string;
  enroll?: string;
  secret?: string;
  device_id?: string;
  preset?: string;
  grants?: string[];
  name?: string;
}

export function encodePairingCode(value: PairingConfig): string {
  const json = JSON.stringify({
    v: 1,
    server: value.server,
    ...(value.enroll ? { enroll: value.enroll } : {}),
    ...(value.secret ? { secret: value.secret } : {}),
    ...(value.device_id ? { device_id: value.device_id } : {}),
    ...(value.preset ? { preset: value.preset } : {}),
    ...(value.grants ? { grants: value.grants } : {}),
    ...(value.name ? { name: value.name } : {}),
  });
  return `IZUKI1:${deflateRawSync(Buffer.from(json, "utf8")).toString("base64url")}`;
}

export function decodePairingCode(code: string): PairingConfig {
  const text = code.trim();
  if (!text.startsWith("IZUKI1:")) throw new Error("不是 IZUKI1 配对串");
  const json = inflateRawSync(Buffer.from(text.slice("IZUKI1:".length), "base64url")).toString("utf8");
  const value: unknown = JSON.parse(json);
  if (typeof value !== "object" || value === null) throw new Error("配对配置不是对象");
  const record = value as Record<string, unknown>;
  if (record.v !== 1) throw new Error(`不支持的配对配置版本：${String(record.v)}`);
  if (typeof record.server !== "string" || !record.server.trim()) throw new Error("缺少 server");
  return {
    server: record.server,
    enroll: typeof record.enroll === "string" ? record.enroll : undefined,
    secret: typeof record.secret === "string" ? record.secret : undefined,
    device_id: typeof record.device_id === "string" ? record.device_id : undefined,
    preset: typeof record.preset === "string" ? record.preset : undefined,
    grants: Array.isArray(record.grants)
      ? record.grants.filter((item): item is string => typeof item === "string")
      : undefined,
    name: typeof record.name === "string" ? record.name : undefined,
  };
}

export function encodeDeepLink(code: string): string {
  return `izukijs://pair?code=${encodeURIComponent(code)}`;
}
