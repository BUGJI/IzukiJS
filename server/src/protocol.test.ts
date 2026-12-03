import assert from "node:assert/strict";
import test from "node:test";
import {
  encodeControllerBinary,
  RpcErrorCode,
  result,
  sanitizeForAudit,
} from "./protocol.js";

test("控制器二进制信封包含设备 id 与原始帧", () => {
  const frame = Buffer.from([1, 2, 3, 4]);
  const envelope = encodeControllerBinary("dev_123", frame);
  assert.equal(envelope.readUInt8(0), 1);
  const idLength = envelope.readUInt16BE(1);
  assert.equal(envelope.subarray(3, 3 + idLength).toString("utf8"), "dev_123");
  assert.deepEqual([...envelope.subarray(3 + idLength)], [1, 2, 3, 4]);
});

test("审计脱敏覆盖常见密钥键", () => {
  const sanitized = sanitizeForAudit({
    token: "a",
    device_secret: "b",
    nested: { apiKey: "c", value: "ok" },
  }) as Record<string, unknown>;
  assert.equal(sanitized.token, "***");
  assert.equal(sanitized.device_secret, "***");
  assert.deepEqual(sanitized.nested, { apiKey: "***", value: "ok" });
});

test("JSON-RPC 结果结构", () => {
  const response = result(1, { ok: true });
  assert.equal(response.jsonrpc, "2.0");
  assert.equal(response.id, 1);
  assert.deepEqual(response.result, { ok: true });
  assert.equal(RpcErrorCode.UNAUTHORIZED, -32001);
});
