import path from "node:path";

export interface ServerConfig {
  port: number;
  adminToken: string;
  /** 对外 WebSocket 地址；反代部署时必须显式配置为 wss://。 */
  wsUrl?: string;
  dataDir: string;
  enrollTtlSeconds: number;
  heartbeatMs: number;
  maxBatchDevices: number;
  maxInflight: number;
  mdnsEnabled: boolean;
  mdnsName: string;
  mdnsPort: number;
  mdnsTls: boolean;
  corsOrigin: string;
  maxBodyBytes: number;
}

function intEnv(value: string | undefined, fallback: number): number {
  if (!value) return fallback;
  const parsed = Number.parseInt(value, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback;
}

function boolEnv(value: string | undefined, fallback: boolean): boolean {
  if (!value) return fallback;
  return ["1", "true", "yes", "on"].includes(value.trim().toLowerCase());
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): ServerConfig {
  const adminToken = env.IZUKI_ADMIN_TOKEN?.trim();
  if (!adminToken) {
    throw new Error("缺少 IZUKI_ADMIN_TOKEN；请参考 server/.env.example 配置管理令牌");
  }
  const port = intEnv(env.PORT, 8787);
  const wsUrl = env.IZUKI_WS_URL?.trim() || undefined;
  const mdnsTlsDefault = wsUrl?.startsWith("wss://") ?? false;
  return {
    port,
    adminToken,
    wsUrl,
    dataDir: path.resolve(env.IZUKI_DATA_DIR?.trim() || "./data"),
    enrollTtlSeconds: intEnv(env.IZUKI_ENROLL_TTL_SECONDS, 600),
    heartbeatMs: intEnv(env.IZUKI_HEARTBEAT_MS, 15_000),
    maxBatchDevices: intEnv(env.IZUKI_MAX_BATCH_DEVICES, 100),
    maxInflight: intEnv(env.IZUKI_MAX_INFLIGHT, 4),
    mdnsEnabled: boolEnv(env.IZUKI_MDNS_ENABLED, true),
    mdnsName: env.IZUKI_MDNS_NAME?.trim() || "Izuki Controller",
    mdnsPort: intEnv(env.IZUKI_MDNS_PORT, port),
    mdnsTls: boolEnv(env.IZUKI_MDNS_TLS, mdnsTlsDefault),
    corsOrigin: env.IZUKI_CORS_ORIGIN?.trim() || "*",
    maxBodyBytes: intEnv(env.IZUKI_MAX_BODY_BYTES, 1_048_576),
  };
}
