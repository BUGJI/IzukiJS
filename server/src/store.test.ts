import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { DeviceStore } from "./store.js";

function tempStore(now: () => number = () => Date.now()): {
  store: DeviceStore;
  cleanup: () => void;
} {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "izuki-store-"));
  return {
    store: new DeviceStore(dir, now),
    cleanup: () => fs.rmSync(dir, { recursive: true, force: true }),
  };
}

test("enroll 令牌只能使用一次", () => {
  const { store, cleanup } = tempStore();
  try {
    const { token } = store.createEnrollToken({ ttlSeconds: 60, preset: "standard" });
    const first = store.consumeEnrollToken(token);
    assert.equal(first.ok, true);
    if (first.ok) assert.equal(first.preset, "standard");
    const second = store.consumeEnrollToken(token);
    assert.deepEqual(second, { ok: false, reason: "used" });
  } finally {
    cleanup();
  }
});

test("过期 enroll 令牌被拒绝", () => {
  let now = 1_000_000;
  const { store, cleanup } = tempStore(() => now);
  try {
    const { token } = store.createEnrollToken({ ttlSeconds: 60 });
    now += 61_000;
    assert.deepEqual(store.consumeEnrollToken(token), { ok: false, reason: "expired" });
  } finally {
    cleanup();
  }
});

test("设备密钥只保存哈希并可鉴权", () => {
  const { store, cleanup } = tempStore();
  try {
    const { device, secret } = store.createDevice({
      id: "dev_test",
      name: "Pixel",
      model: "Pixel 8",
    });
    assert.equal(device.id, "dev_test");
    assert.equal(store.authenticate(secret)?.id, "dev_test");
    assert.equal(store.authenticate("wrong"), null);
    const raw = fs.readFileSync(
      path.join((store as unknown as { dataDir: string }).dataDir, "devices.json"),
      "utf8",
    );
    assert.equal(raw.includes(secret), false);
  } finally {
    cleanup();
  }
});

test("重复 device_id 被拒绝", () => {
  const { store, cleanup } = tempStore();
  try {
    store.createDevice({ id: "dev_test", name: "A" });
    assert.throws(() => store.createDevice({ id: "dev_test", name: "B" }));
  } finally {
    cleanup();
  }
});

test("设备可禁用、轮换密钥并删除", () => {
  const { store, cleanup } = tempStore();
  try {
    const created = store.createDevice({ id: "dev_test", name: "A" });
    assert.equal(store.setDisabled("dev_test", true)?.disabled, true);
    assert.equal(store.find("dev_test")?.disabled, true);

    const rotated = store.rotateSecret("dev_test");
    assert.ok(rotated);
    assert.notEqual(rotated?.secret, created.secret);
    assert.equal(store.authenticate(created.secret), null);
    assert.equal(store.authenticate(rotated!.secret)?.id, "dev_test");

    assert.equal(store.deleteDevice("dev_test"), true);
    assert.equal(store.find("dev_test"), undefined);
    assert.equal(store.authenticate(rotated!.secret), null);
    assert.equal(store.deleteDevice("dev_test"), false);
  } finally {
    cleanup();
  }
});

test("审计先缓冲，读取时再落盘", () => {
  const { store, cleanup } = tempStore();
  try {
    store.appendAudit({ action: "command", ok: true, args: { secret: "abc" } });
    const lines = store.auditTail(10);
    assert.equal(lines.length, 1);
    assert.equal(lines[0]?.includes("abc"), false);
    assert.equal(lines[0]?.includes("***"), true);
  } finally {
    cleanup();
  }
});
