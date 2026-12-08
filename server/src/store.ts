import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { sanitizeForAudit } from "./protocol.js";

export interface StoredDevice {
  id: string;
  name: string;
  secretHash: string;
  createdAt: number;
  lastSeenAt?: number;
  model?: string;
  appVersion?: string;
  androidSdk?: number;
  grants: string[];
  tags: string[];
  preset?: string;
  disabled?: boolean;
}

export interface EnrollTokenRecord {
  hash: string;
  createdAt: number;
  expiresAt: number;
  usedAt?: number;
  preset?: string;
  name?: string;
}

export interface PublicDevice extends Omit<StoredDevice, "secretHash"> {
  online: boolean;
}

export type ConsumeTokenResult =
  | { ok: true; preset?: string; name?: string }
  | { ok: false; reason: "invalid" | "expired" | "used" };

export interface CreateDeviceInput {
  id?: string;
  name: string;
  model?: string;
  appVersion?: string;
  androidSdk?: number;
  preset?: string;
  tags?: string[];
}

export interface CreateDeviceResult {
  device: StoredDevice;
  secret: string;
}

export class DeviceStore {
  private readonly devices = new Map<string, StoredDevice>();
  private readonly hashIndex = new Map<string, string>();
  private readonly tokens = new Map<string, EnrollTokenRecord>();
  private readonly devicesFile: string;
  private readonly tokensFile: string;
  private readonly auditFile: string;
  private devicesDirty = false;
  private devicesTimer?: NodeJS.Timeout;
  private readonly auditPending: string[] = [];
  private auditTimer?: NodeJS.Timeout;
  private auditWrites = 0;

  constructor(
    private readonly dataDir: string,
    private readonly now: () => number = () => Date.now(),
  ) {
    fs.mkdirSync(dataDir, { recursive: true });
    this.devicesFile = path.join(dataDir, "devices.json");
    this.tokensFile = path.join(dataDir, "enroll-tokens.json");
    this.auditFile = path.join(dataDir, "audit.jsonl");
    this.load();
  }

  createEnrollToken(options: {
    ttlSeconds: number;
    preset?: string;
    name?: string;
  }): { token: string; expiresAt: number } {
    this.pruneTokens();
    const token = randomToken(24);
    const createdAt = this.now();
    const expiresAt = createdAt + Math.max(30, options.ttlSeconds) * 1000;
    this.tokens.set(hashSecret(token), {
      hash: hashSecret(token),
      createdAt,
      expiresAt,
      preset: options.preset,
      name: options.name,
    });
    this.persistTokens();
    return { token, expiresAt };
  }

  consumeEnrollToken(token: string): ConsumeTokenResult {
    const hash = hashSecret(token.trim());
    const record = this.tokens.get(hash);
    if (!record) {
      this.pruneTokens();
      return { ok: false, reason: "invalid" };
    }
    if (record.usedAt) return { ok: false, reason: "used" };
    if (record.expiresAt <= this.now()) {
      this.tokens.delete(hash);
      this.persistTokens();
      return { ok: false, reason: "expired" };
    }
    record.usedAt = this.now();
    this.persistTokens();
    return { ok: true, preset: record.preset, name: record.name };
  }

  createDevice(input: CreateDeviceInput): CreateDeviceResult {
    const id = input.id?.trim() || `dev_${crypto.randomBytes(8).toString("hex")}`;
    if (this.devices.has(id)) throw new Error(`device_id 已存在：${id}`);
    const secret = randomToken(32);
    const device: StoredDevice = {
      id,
      name: input.name.trim() || input.model?.trim() || id,
      secretHash: hashSecret(secret),
      createdAt: this.now(),
      model: input.model,
      appVersion: input.appVersion,
      androidSdk: input.androidSdk,
      grants: [],
      tags: input.tags ?? [],
      preset: input.preset,
    };
    this.devices.set(id, device);
    this.hashIndex.set(device.secretHash, id);
    this.persistDevices();
    return { device, secret };
  }

  authenticate(secret: string): StoredDevice | null {
    if (!secret) return null;
    const id = this.hashIndex.get(hashSecret(secret));
    return id ? this.devices.get(id) ?? null : null;
  }

  find(id: string): StoredDevice | undefined {
    return this.devices.get(id);
  }

  list(): StoredDevice[] {
    return [...this.devices.values()].sort((a, b) => a.name.localeCompare(b.name));
  }

  updatePresence(
    id: string,
    info: {
      model?: string;
      appVersion?: string;
      androidSdk?: number;
      grants?: string[];
    },
  ): StoredDevice | undefined {
    const device = this.devices.get(id);
    if (!device) return undefined;
    device.lastSeenAt = this.now();
    if (info.model) device.model = info.model;
    if (info.appVersion) device.appVersion = info.appVersion;
    if (typeof info.androidSdk === "number") device.androidSdk = info.androidSdk;
    if (info.grants) device.grants = [...info.grants].sort();
    // 设备重连风暴时不必每次都同步落盘；合并短时间内的 presence 更新。
    this.devicesDirty = true;
    this.schedulePersistDevices();
    return device;
  }

  setDisabled(id: string, disabled: boolean): StoredDevice | undefined {
    const device = this.devices.get(id);
    if (!device) return undefined;
    device.disabled = disabled || undefined;
    this.persistDevices();
    return device;
  }

  deleteDevice(id: string): boolean {
    const device = this.devices.get(id);
    if (!device) return false;
    this.devices.delete(id);
    this.hashIndex.delete(device.secretHash);
    this.persistDevices();
    return true;
  }

  rotateSecret(id: string): { device: StoredDevice; secret: string } | null {
    const device = this.devices.get(id);
    if (!device) return null;
    this.hashIndex.delete(device.secretHash);
    const secret = randomToken(32);
    device.secretHash = hashSecret(secret);
    this.hashIndex.set(device.secretHash, id);
    this.persistDevices();
    return { device, secret };
  }

  setTags(id: string, tags: string[]): StoredDevice | undefined {
    const device = this.devices.get(id);
    if (!device) return undefined;
    device.tags = [...new Set(tags.map((tag) => tag.trim()).filter(Boolean))].sort();
    this.persistDevices();
    return device;
  }

  appendAudit(entry: {
    action: string;
    deviceId?: string;
    method?: string;
    ok: boolean;
    durationMs?: number;
    args?: unknown;
  }): void {
    const line = JSON.stringify({
      time: this.now(),
      ...entry,
      args: entry.args === undefined ? undefined : sanitizeForAudit(entry.args),
    });
    this.auditPending.push(`${line}\n`);
    // 缓冲过大时立即落盘，避免长时间不写或内存无限增长。
    if (this.auditPending.length >= 200) {
      this.flushAudit();
      return;
    }
    this.scheduleAuditFlush();
  }

  auditTail(limit: number): string[] {
    this.flushAudit();
    try {
      if (!fs.existsSync(this.auditFile)) return [];
      return fs.readFileSync(this.auditFile, "utf8").trimEnd().split("\n").slice(-Math.max(1, limit));
    } catch {
      return [];
    }
  }

  /** 进程退出前把缓冲写入磁盘。 */
  flush(): void {
    this.flushAudit();
    if (this.devicesDirty) {
      try {
        this.persistDevices();
      } catch {
        // 退出阶段落盘失败不再抛出。
      }
    }
  }

  toPublic(device: StoredDevice, online: boolean): PublicDevice {
    const { secretHash: _secretHash, ...rest } = device;
    return { ...rest, online };
  }

  private load(): void {
    const devices = readJson<StoredDevice[]>(this.devicesFile, []);
    for (const device of devices) {
      if (!device?.id || !device.secretHash) continue;
      this.devices.set(device.id, device);
      this.hashIndex.set(device.secretHash, device.id);
    }
    const tokens = readJson<EnrollTokenRecord[]>(this.tokensFile, []);
    for (const token of tokens) {
      if (token?.hash) this.tokens.set(token.hash, token);
    }
  }

  private pruneTokens(): void {
    const now = this.now();
    let changed = false;
    for (const [hash, token] of this.tokens) {
      if (token.expiresAt <= now || (token.usedAt && token.usedAt < now - 24 * 60 * 60 * 1000)) {
        this.tokens.delete(hash);
        changed = true;
      }
    }
    if (changed) this.persistTokens();
  }

  private persistDevices(): void {
    if (this.devicesTimer) {
      clearTimeout(this.devicesTimer);
      this.devicesTimer = undefined;
    }
    writeJsonAtomic(this.devicesFile, [...this.devices.values()]);
    this.devicesDirty = false;
  }

  private schedulePersistDevices(): void {
    if (this.devicesTimer) return;
    this.devicesTimer = setTimeout(() => {
      this.devicesTimer = undefined;
      if (!this.devicesDirty) return;
      try {
        this.persistDevices();
      } catch {
        // 落盘失败不阻断控制面；下次 presence 更新会重试。
      }
    }, 200);
    this.devicesTimer.unref();
  }

  private scheduleAuditFlush(): void {
    if (this.auditTimer) return;
    this.auditTimer = setTimeout(() => {
      this.auditTimer = undefined;
      this.flushAudit();
    }, 250);
    this.auditTimer.unref();
  }

  private flushAudit(): void {
    if (this.auditPending.length === 0) return;
    if (this.auditTimer) {
      clearTimeout(this.auditTimer);
      this.auditTimer = undefined;
    }
    const payload = this.auditPending.join("");
    this.auditPending.length = 0;
    try {
      fs.appendFileSync(this.auditFile, payload, "utf8");
      this.auditWrites += 1;
      // 每 40 次追加检查一次大小，避免每次命令都 stat + 可能全量重写。
      if (this.auditWrites % 40 === 0) {
        const stat = fs.statSync(this.auditFile);
        if (stat.size > 512 * 1024) {
          const lines = fs
            .readFileSync(this.auditFile, "utf8")
            .trimEnd()
            .split("\n")
            .slice(-1000);
          fs.writeFileSync(this.auditFile, `${lines.join("\n")}\n`, "utf8");
        }
      }
    } catch {
      // 审计失败不阻断控制面。
    }
  }

  private persistTokens(): void {
    writeJsonAtomic(this.tokensFile, [...this.tokens.values()]);
  }
}

export function hashSecret(secret: string): string {
  return crypto.createHash("sha256").update(secret, "utf8").digest("hex");
}

export function randomToken(bytes: number): string {
  return crypto.randomBytes(bytes).toString("base64url");
}

function readJson<T>(file: string, fallback: T): T {
  try {
    if (!fs.existsSync(file)) return fallback;
    return JSON.parse(fs.readFileSync(file, "utf8")) as T;
  } catch {
    return fallback;
  }
}

function writeJsonAtomic(file: string, value: unknown): void {
  const temp = `${file}.tmp`;
  fs.writeFileSync(temp, JSON.stringify(value, null, 2), "utf8");
  fs.renameSync(temp, file);
}
