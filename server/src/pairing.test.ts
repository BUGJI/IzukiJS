import assert from "node:assert/strict";
import test from "node:test";
import { decodePairingCode, encodeDeepLink, encodePairingCode } from "./pairing.js";

test("配对串可以往返", () => {
  const code = encodePairingCode({
    server: "wss://control.example.com/v1/device",
    enroll: "short-lived",
    preset: "standard",
    name: "Pixel 8",
  });
  assert.match(code, /^IZUKI1:/);
  const decoded = decodePairingCode(code);
  assert.equal(decoded.server, "wss://control.example.com/v1/device");
  assert.equal(decoded.enroll, "short-lived");
  assert.equal(decoded.preset, "standard");
  assert.equal(decoded.name, "Pixel 8");
});

test("预发密钥保留 device_id", () => {
  const code = encodePairingCode({
    server: "wss://control.example.com/v1/device",
    secret: "long-term",
    device_id: "dev_123",
    grants: ["observe", "input"],
  });
  const decoded = decodePairingCode(code);
  assert.equal(decoded.secret, "long-term");
  assert.equal(decoded.device_id, "dev_123");
  assert.deepEqual(decoded.grants, ["observe", "input"]);
});

test("深链接包含 URL 编码后的配对串", () => {
  const code = encodePairingCode({ server: "ws://127.0.0.1:8787/v1/device", enroll: "t" });
  const link = encodeDeepLink(code);
  assert.match(link, /^izukijs:\/\/pair\?code=/);
  assert.equal(decodeURIComponent(link.split("code=")[1]), code);
});
