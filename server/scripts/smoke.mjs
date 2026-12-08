// 需要先启动服务端：
//   IZUKI_ADMIN_TOKEN=test-admin PORT=8799 IZUKI_MDNS_ENABLED=false npm start
// 然后：
//   IZUKI_ADMIN_TOKEN=test-admin BASE=http://127.0.0.1:8799 npm run smoke
import WebSocket from "ws";

const base = process.env.BASE ?? "http://127.0.0.1:8799";
const admin = process.env.IZUKI_ADMIN_TOKEN ?? "test-admin";

async function http(path, { method = "GET", token, body } = {}) {
  const response = await fetch(`${base}${path}`, {
    method,
    headers: {
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(body ? { "Content-Type": "application/json" } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await response.text();
  if (!response.ok) throw new Error(`${method} ${path} -> ${response.status} ${text}`);
  return text ? JSON.parse(text) : {};
}

const enrollToken = await http("/api/v1/enroll-tokens", {
  method: "POST",
  token: admin,
  body: { preset: "standard", name: "smoke" },
});
if (!enrollToken.pairing_code?.startsWith("IZUKI1:")) throw new Error("missing pairing code");

const enrolled = await http("/api/v1/devices/enroll", {
  method: "POST",
  token: enrollToken.token,
  body: {
    device_name: "Smoke Pixel",
    model: "Pixel",
    app_version: "0.0.1",
    android_sdk: 37,
  },
});

const device = new WebSocket(`${base.replace("http", "ws")}/v1/device`, {
  headers: { Authorization: `Bearer ${enrolled.device_secret}` },
});

let welcome;
device.on("message", (raw) => {
  const message = JSON.parse(raw.toString());
  if (message.method === "system.ping" && message.id !== undefined) {
    device.send(JSON.stringify({ jsonrpc: "2.0", id: message.id, result: { ok: true } }));
    return;
  }
  if (message.id === 1 && message.result) welcome = message.result;
});

await new Promise((resolve, reject) => {
  device.once("open", resolve);
  device.once("error", reject);
});
device.send(
  JSON.stringify({
    jsonrpc: "2.0",
    id: 1,
    method: "hello",
    params: {
      protocol: "izuki-remote/1",
      device_id: enrolled.device_id,
      device_name: "Smoke Pixel",
      app_version: "0.0.1",
      android_sdk: 37,
      model: "Pixel",
      features: ["control.v1"],
      grants: ["observe"],
      capabilities: ["SCREENSHOT"],
      backends: ["ACCESSIBILITY"],
      time_ms: Date.now(),
    },
  }),
);
for (let index = 0; index < 50 && !welcome; index += 1) {
  await new Promise((resolve) => setTimeout(resolve, 50));
}
if (!welcome?.ok) throw new Error("no welcome");

const controller = new WebSocket(`${base.replace("http", "ws")}/v1/controller`, {
  headers: { Authorization: `Bearer ${admin}` },
});
let ready;
controller.on("message", (raw) => {
  const message = JSON.parse(raw.toString());
  if (message.method === "controller.ready") ready = message.params;
});
await new Promise((resolve, reject) => {
  controller.once("open", resolve);
  controller.once("error", reject);
});
for (let index = 0; index < 50 && !ready; index += 1) {
  await new Promise((resolve) => setTimeout(resolve, 50));
}
if (!ready?.devices?.some((item) => item.id === enrolled.device_id && item.online)) {
  throw new Error("device not online in controller snapshot");
}

const commandResult = await new Promise((resolve, reject) => {
  const timer = setTimeout(() => reject(new Error("command timeout")), 5000);
  const onMessage = (raw) => {
    const message = JSON.parse(raw.toString());
    if (message.id !== 2) return;
    clearTimeout(timer);
    controller.off("message", onMessage);
    resolve(message.result);
  };
  controller.on("message", onMessage);
  controller.send(
    JSON.stringify({
      jsonrpc: "2.0",
      id: 2,
      method: "controller.command",
      params: {
        device_id: enrolled.device_id,
        method: "system.ping",
        params: { t_ms: Date.now() },
      },
    }),
  );
});
if (!commandResult?.ok) throw new Error(`command failed: ${JSON.stringify(commandResult)}`);

const devices = await http("/api/v1/devices", { token: admin });
if (!devices.devices?.some((item) => item.id === enrolled.device_id)) {
  throw new Error("REST device list missing device");
}
const batch = await http("/api/v1/batch", {
  method: "POST",
  token: admin,
  body: { device_ids: [enrolled.device_id], method: "system.ping", params: {} },
});
if (!batch.ok || batch.failed !== 0) throw new Error(`batch failed: ${JSON.stringify(batch)}`);

device.close();
controller.close();
console.log("SMOKE OK", {
  device_id: enrolled.device_id,
  pairing_code_prefix: enrollToken.pairing_code.slice(0, 8),
  batch_ok: batch.ok,
});
process.exit(0);
