import assert from "node:assert/strict";
import test from "node:test";
import { loadConfig } from "./config.js";

test("心跳配置被夹紧到安全范围", () => {
  const config = loadConfig({
    IZUKI_ADMIN_TOKEN: "test",
    IZUKI_HEARTBEAT_MS: "100",
    IZUKI_CONTROLLER_HEARTBEAT_MS: "1",
  } as NodeJS.ProcessEnv);
  assert.equal(config.heartbeatMs, 5_000);
  assert.equal(config.controllerHeartbeatMs, 10_000);
  assert.equal(config.maxStreamsPerDevice, 8);
  assert.equal(config.maxControllerBufferBytes, 2 * 1024 * 1024);
});

test("心跳配置过大时回落到上限", () => {
  const config = loadConfig({
    IZUKI_ADMIN_TOKEN: "test",
    IZUKI_HEARTBEAT_MS: "999999",
    IZUKI_CONTROLLER_HEARTBEAT_MS: "999999",
  } as NodeJS.ProcessEnv);
  assert.equal(config.heartbeatMs, 60_000);
  assert.equal(config.controllerHeartbeatMs, 120_000);
});
