# Izuki JS

[简体中文](README.md) · [English](README_EN.md)

> The name Izuki comes from the Japanese「いづき」, meaning "to reside / to attach."<br>
> In the context of automation scripts it suggests a script that clings to the system like a shadow, executing tasks quietly, continuously and reliably.<br>
> The `-js` suffix keeps scripts written in JavaScript and makes the same script more portable.

An Android automation script runtime built with Kotlin / Jetpack Compose. Write scripts in
JavaScript (QuickJS) and drive the device by combining multiple control backends —
**Accessibility / Shizuku / Wireless debugging / Root / Bluetooth HID / USB HID** — with built-in
image matching, color finding, OCR and AI-Agent recovery.

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/BUGJI/IzukiJS?sort=semver&label=Release)](https://github.com/BUGJI/IzukiJS/releases)
![Platform](https://img.shields.io/badge/Platform-Android%2028%2B-green.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-purple.svg)

[Features](#features) · [Getting Started](#getting-started) · [Documentation](#documentation) · [Feedback and Community](#feedback-and-community)

## Screenshots

<p align="center">
  <img src="docs/images/run.png" width="28%" alt="Run page" />
  <img src="docs/images/editor.png" width="28%" alt="Script editor" />
  <img src="docs/images/logs.png" width="28%" alt="Logs page" />
</p>

<p align="center">
  <sub>Run status &amp; capabilities / Script editor / Leveled logs</sub>
</p>

## Features

### Control & Input

- **Multiple control backends with capability negotiation and fallback**: Accessibility, Shizuku,
  Wireless debugging, Root, Bluetooth HID and USB HID are unified behind a `Capability`
  abstraction; set a global or per-capability priority and the runtime picks the backend that is
  actually available.
- **Hybrid control**: the recommended setup is "read the view tree via Accessibility + inject input
  via HID / Shizuku / Wireless debugging" — each backend does what it does best.
- **Bluetooth HID injection**: drives the device with real hardware events through an external HID
  device (e.g. an ESP32 digitizer dongle, firmware at
  [IzukiJS_HID](https://github.com/BUGJI/IzukiJS_HID)) for scenarios that need hardware-level input.
- **USB HID injection**: connects a USB HID board running compatible firmware over a cable
  (firmware at [IzukiJS_USB](https://github.com/jokezc/IzukiJS_USB)); supports both the legacy OTG
  firmware and the generic HID firmware for taps / long-presses / swipes, with keys and text input
  on the generic HID firmware.
- **Continuous screen capture**: authorize once and keep it resident, providing unlimited screen
  frames for capture / image matching / OCR and bypassing the Accessibility screenshot limits.
- **Background virtual display & PiP**: run the target app on a virtual display created by a Shizuku
  privileged process while the main screen stays usable; the resolution is configurable and pressing
  Home on the Run page shrinks the preview into system picture-in-picture. The Run status page shows
  the live preview and supports tap / long-press / swipe input. Scripts use it via
  `// @need virtualscreen` and `virtualScreen.*`, with `target` / `capture` to explicitly switch
  capture and input between the virtual and main displays. A script destroys the virtual display it
  started by default; disable "Destroy after the script finishes" to keep it across scripts.

### Scripting & Vision

- **JavaScript script runtime**: based on QuickJS with an isolated runtime per script; exposes input
  and the `device` / `app` / `selector` / `shell` / `images` / `ocr` / `notify` / `push` / `fs` /
  `http` / `clipboard` / `permissions` / `sensors` / `storages` / `dialogs` / `ai` interfaces, with
  `// @need` to expose only what a script uses.
- **Auto.js legacy compatibility**: add `// @compat autojs6` on the first line to load an additive
  facade for classic v6 AutoX / AutoJs6 / Auto.js scripts (selector chains, `UiObject`, `setTimeout`,
  `files` / `images` / `storages` / `dialogs` / `auto.*` and more). Blockers such as `"ui";`, E4X
  and Java interop fail with an explicit error. A `tools/autojs-compat` CLI provides `analyze`,
  `lint` and `import`.
- **Multi-file projects**: `projects/<id>/` directories and ZIP import, with `require` resolution
  for relative paths, `index.js`, JSON modules and `package.json` `main`; the editor switches between
  entry and project files and can export the whole project.
- **Configurable script directory**: use the app-private directory by default or switch to shared
  storage; scripts and projects live under `scripts/` and `projects/`, with an optional copy of
  existing scripts (never overwriting same-name files) and no switching while a script is running.
- **Vision**: OpenCV image / color / feature matching with a unified `images.recognize()`
  parameter model (ROI, green mask, HSV, ordering, And/Or chaining), local MLKit Chinese OCR or
  online OCR (Baidu / Google Vision / custom), with automatic fallback to local when online fails;
  optional ONNX Runtime local classification and YOLOv8/v11 object detection.
- **AI Agent recovery**: when a script gets stuck, hand the screen to an OpenAI-compatible model to
  observe and operate the device; native function calling is used when supported, otherwise it falls
  back to a prompt protocol.

### Automation & Extensions

- **MCP server**: exposes the device's screen-reading and control abilities to external AI clients
  (Claude Desktop / Cursor / Cline) over Model Context Protocol, with LAN / local-only listening,
  token auth and per-tool toggles; includes script execution, log reading, a screenshot resource
  and a redacted audit log.
- **Notification system**: scripts send with `push.send()`, and manual / scheduled / flow / MCP run
  results are notified automatically; supports local system notifications, Webhook, Bark, Telegram,
  ntfy, DingTalk group/enterprise robots, WeCom group robots, Feishu group robots, ServerChan,
  PushPlus and Gotify channels with level filtering. Failures only by default, and flows send one
  summary by default.
- **System capability extensions**: opt-in notification listening (`notify.*` read / wait for new /
  clear / click / delete), Toast reading (`notify.toasts()`, via Accessibility), usage access
  (`app.foreground()` and usage records), app list (`app.list()` to enumerate installed apps), full
  file access (`fs.*` to read/write shared storage), script network access (`http.*`, off by
  default with an optional domain allowlist) and modifying system settings.
- **Runtime helpers & quick controls**: script progress notifications (`notify.progress`; Android
  16+ supports segments, points, colors and live updates, with automatic fallback on older
  versions); scripts can hold a wake lock while running (optionally waking the screen); with
  Shizuku / Root they can auto-unlock a locked device using swipe, PIN or a lock-screen recorded
  pattern / gesture (Wireless debugging offers a Shell fallback with lower reliability than
  Shizuku); a Quick Settings tile can run a pinned script with one tap.
- **Debugging & tools**: a layout inspector that generates selector code, a draggable debug overlay
  (layout / OCR coordinate overlay), a floating control bar, scheduled tasks (cron / charging /
  Wi-Fi / unlock triggers, condition filters, retries), the Quick Settings tile, per-file log
  storage with automatic cleanup; the editor supports API completion, tags, version history,
  run-from-cursor and variable/state inspection, plus run timeouts and dead-loop interruption.

### Interface & Data

- **Bilingual UI**: ships with Simplified Chinese and English, switching automatically with the
  system language.
- **Config backup**: one-tap export / import of AI / OCR / control / screenshot / script network /
  log / runtime / language / developer / MCP / tile / notification and editor preferences; sensitive
  keys are encrypted with the Android Keystore. The exported file contains plaintext keys and excludes
  scripts and recordings. Because the Keystore key cannot migrate across devices, system-level auto
  backup excludes configs that contain ciphertext — **use the in-app export / import when switching
  devices**.
- **Recording management**: view recording usage from Settings and delete one or clear all
  recordings.

## Usage & Disclaimer

Izuki JS is an experimental runtime for personal-device automation and accessibility scenarios. Its
multiple control backends are intended for writing automation scripts on devices you own or are
explicitly authorized to use.

Please use it only for lawful purposes and comply with local laws and the terms of service of any
third-party apps. This project is provided "as is" under GPL-3.0, with no guarantee of stability or
fitness; users assume all consequences of use.

> HID injection and the AI Agent may conflict with third-party terms of service. Use them only on
> devices and in scenarios you are authorized to operate.

## Project Status

The project is at an early experimental stage. The script API and backend behavior may change at any
time, and it is not recommended for critical tasks or production environments. Feedback via issues
is welcome.

## Control Modes & Capabilities

Accessibility / Shizuku / Wireless debugging / Root / Bluetooth HID / USB HID are negotiated
**per capability**, so they can be mixed (for example, read the view tree with Accessibility and
inject input with HID / Shizuku / Wireless debugging).

The full capability matrix, authorization, risks and gesture / key limitations are maintained in
[`docs/CONTROL_MODES.md`](docs/CONTROL_MODES.md) (Chinese).

> Script-level `selector.*` view-tree reading is only supported by Accessibility; the
> `uiautomator dump` fallback on Shizuku / Wireless debugging / Root is used by the AI Agent and MCP
> only. Wireless debugging requires Android 11+ and provides Shell-level capabilities; the
> background virtual display and Shizuku privileged unlock still depend on Shizuku.

Besides the control backends, the "Permissions & Capabilities" page also centralizes notification
permission, overlay, notification listening (`notify.*`), usage access (`app.foreground()` etc.),
app list (`app.list()`), full file access (`fs.*`), Bluetooth, local network, exact alarms, install
unknown apps, modify system settings and background keep-alive. Keep-awake / wake screen, automatic
lock-screen unlock and the Quick Settings tile remain under "Settings" (see
[`docs/TOOLS.md`](docs/TOOLS.md)).

Scripts can query readiness with `permissions.*`; see [`docs/SCRIPT_API.md`](docs/SCRIPT_API.md).

## Getting Started

### Option 1: Download (recommended)

Download the APK from [Releases](https://github.com/BUGJI/IzukiJS/releases/latest). Most users can
install the universal build directly, with no need to pick an architecture:

**[izukijs-universal-release.apk](https://github.com/BUGJI/IzukiJS/releases/latest/download/izukijs-universal-release.apk)**

To keep the download smaller, you can instead pick one per architecture from the same release page:

| File | Device |
|---|---|
| `izukijs-arm64-v8a-release.apk` | Most modern phones |
| `izukijs-armeabi-v7a-release.apk` | Older 32-bit devices |
| `izukijs-x86_64-release.apk` | Emulators / x86 tablets |

If installs are blocked as "unknown source", allow that source in system settings. This app uses
high-privilege features such as Accessibility / Shizuku / Wireless debugging / Root, so only install
packages from a trusted source.

> `assembleRelease` fails when no release signing is configured; it never falls back to the debug
> signature. Configure `keystore.properties` as described below to build a release yourself.

### Option 2: Build from source

#### Requirements

- Android 9 (API 28) or above
- Build: JDK 17 (required by Gradle; source and target compatibility are Java 17), Android SDK
  (`compileSdk 37.1`), Android NDK `27.1.12297006` and CMake `3.22.1` (for the JNI shim that
  exposes QuickJS interrupt callbacks)

#### Build

```bash
# Clone
git clone https://github.com/BUGJI/IzukiJS.git
cd IzukiJS

# Build debug
./gradlew :app:assembleDebug

# Build release (requires release signing; fails otherwise)
./gradlew :app:assembleRelease
```

For proper signing, copy `keystore.properties.example` to `keystore.properties` and fill in your key
details (the file is ignored by `.gitignore` and never committed).

Artifacts include a universal package plus the per-ABI splits (local file names are
`app-universal-release.apk` and `app-<abi>-release.apk`); they are published under the `izukijs-*`
name, with an extra `app-<abi>-release.apk` copy so clients on 1.2.0 and earlier can still use the
in-app updater.

### First Run

1. Open the app and, under "Run → Permissions & Capabilities", enable the backends you need within
   the "Read / Operate / Extra capabilities" groups:
   - **Accessibility**: jump to the system accessibility settings and enable it (view tree,
     API30+ screenshots, basic gestures).
   - **Shizuku**: install and start Shizuku first, then authorize in the app (input injection,
     screenshots, Shell).
   - **Wireless debugging**: Android 11+; enable Developer options → Wireless debugging; on
     Android 17+ allow the local network permission first, then tap "Start pairing (notification
     input)" and enter the pairing code shown by the system in the notification shade (no Shizuku
     app required).
   - **Root**: detect Root and authorize through `su`.
   - **Bluetooth HID**: scan for and connect an external HID dongle (firmware at
     [IzukiJS_HID](https://github.com/BUGJI/IzukiJS_HID)).
   - **USB HID**: connect a compatible USB HID board to the phone over USB (USB host mode required;
     firmware at [IzukiJS_USB](https://github.com/jokezc/IzukiJS_USB)), then tap "Connect USB" on the
     "USB HID" card under "Permissions & Capabilities → Operate" and allow USB access.
   - **Extra capabilities**: split into system permissions (notification permission, overlay,
     Bluetooth, local network, exact alarms, install unknown apps, modify system settings,
     background keep-alive) and script capabilities (app list, script network).
   - Runtime timeout, keep-awake, Quick Settings tile and automatic unlock are configured under
     "Settings"; notification permission and overlay can also be authorized on this page.

2. For unlimited screenshots, authorize "Screen capture" once under "Permissions & Capabilities" and
   start it.
3. Create a script on the "Scripts" page, edit it and run it; the editor supports JS syntax
   highlighting, find & replace, undo/redo, API completion and version history. Scripts support
   tags and can be searched by name or tag. You can pin frequently used scripts to the Quick
   Settings tile or add them to scheduled tasks.

> Tip: while a script runs you can revoke unnecessary permissions and keep only the modes that
> script actually needs, reducing unnecessary permission exposure.

## Script Example

```js
// Launch an app → wait for the login button → click
app.launch("com.example.app");
sleep(1500);

var hit = ocr.find("登录");
if (hit) {
  click(hit.x, hit.y);
  log("Clicked login @ " + hit.x + "," + hit.y);
} else {
  toast("Login button not found");
}

// Click via the view tree
if (selector.existsById("com.example.app:id/confirm")) {
  selector.clickById("com.example.app:id/confirm");
}

// Hand off to the AI when stuck
if (ai.available()) {
  ai.run("Close the ad popup and return home. Screen text: " + ocr.recognize(), {
    maxSteps: 6,
    onTool: function (name, args) { log("→ " + name + " " + args); }
  });
}
```

For the full API see [`docs/SCRIPT_API.md`](docs/SCRIPT_API.md).

## Documentation

> The developer documentation (including `CONTRIBUTING.md`, `AGENTS.md` and the files under
> `docs/`) is currently Chinese-only. See [`docs/README.md`](docs/README.md) for the full index
> and task-based navigation.

### Usage & scripting

| Document | Contents |
|---|---|
| [`docs/AGENT_OVERVIEW.md`](docs/AGENT_OVERVIEW.md) | Feature and switch overview for AI Agents: UI layout, each switch and its effects |
| [`docs/SCRIPT_API.md`](docs/SCRIPT_API.md) | Script API reference: global functions, input, selectors, image matching, OCR, AI, and more |
| [`docs/LEGACY_COMPAT.md`](docs/LEGACY_COMPAT.md) | Migrating AutoX / AutoJs6 / Auto.js scripts: compatibility mode, supported surface and diagnostics CLI |
| [`docs/TOOLS.md`](docs/TOOLS.md) | Tools and permissions: control modes, continuous capture, debug overlay, scheduled tasks, logs |
| [`docs/CONTROL_MODES.md`](docs/CONTROL_MODES.md) | Capability matrix, authorization risks, gesture / key limitations |
| [`docs/CAPABILITY_SECURITY.md`](docs/CAPABILITY_SECURITY.md) | Script capability risk levels, sensitive API mapping, runtime gates and revoke / deny semantics |
| [`docs/MCP.md`](docs/MCP.md) | MCP server: enabling, client setup, tools and resources, security notes |
| [`docs/BLE_HID_PROTOCOL.md`](docs/BLE_HID_PROTOCOL.md) | Bluetooth HID control protocol: GATT services, frame format, coordinate mapping, connection flow |

### Development & maintenance

| Document | Contents |
|---|---|
| [`CONTRIBUTING.md`](CONTRIBUTING.md) | Environment, build, tests, code style, commits and PRs |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Layers, package responsibilities, script run chain, data and threading |
| [`docs/EXTENDING.md`](docs/EXTENDING.md) | Adding a control backend, script API, MCP tool, or pipeline recognition / action |
| [`docs/CAPABILITY_CONTRACT.md`](docs/CAPABILITY_CONTRACT.md) | Transport-agnostic control backend capability contract, discovery / failure semantics and conformance suite |
| [`docs/TESTING.md`](docs/TESTING.md) | Test layers, current coverage, recording replay, device matrix |
| [`docs/DEVICE_MATRIX.md`](docs/DEVICE_MATRIX.md) | Real-device compatibility matrix, scenario checklist, result template and minimum smoke flow |
| [`docs/RELEASING.md`](docs/RELEASING.md) | Versioning, signing, CI and release process |
| [`docs/PERF.md`](docs/PERF.md) | Performance baseline: metrics, toggle, comparison scenarios, and adb usage |
| [`CHANGELOG.md`](CHANGELOG.md) | Release history |

## Project Structure

```
app/src/main/java/com/benton/izukijs/
├── ai/            # AI Agent: config, client, tool calls, prompts
├── mcp/           # MCP server: JSON-RPC protocol, HTTP transport, tools & resources
├── controller/    # Control abstraction layer and backend implementations
│   ├── accessibility/  # Accessibility
│   ├── adb/            # Wireless debugging
│   ├── shizuku/        # Shizuku
│   ├── root/           # Root
│   ├── hid/            # Bluetooth HID (protocol / GATT client / controller)
│   ├── usb/            # USB HID (compatible firmware at IzukiJS_USB)
│   ├── record/         # Action recording / replay
│   └── shell/          # Command backend
├── runtime/       # QuickJS runtime and script API bindings (runtime/api)
├── pipeline/      # MaaFramework-style declarative pipelines
├── virtualscreen/ # Background virtual display: settings, frames, preview and lifecycle
├── privileged/    # Shizuku UserService, AIDL, privileged display / unlock
├── ocr/           # Local MLKit / online OCR engines
├── vision/        # Unified recognition: template / color / feature / OCR postprocess / And-Or / ONNX
├── service/       # Foreground services: scripts, overlay, debug overlay, capture, notification listener, Quick Settings tile
├── schedule/      # Scheduled tasks and boot re-registration
├── flow/          # Multi-script orchestration
├── subscription/  # Script subscription sync
├── notification/  # Local notifications and remote push channels
├── update/        # In-app updates
├── data/          # Script repository, history, env vars, editor settings
├── developer/     # Developer options and runtime debug parameters
├── backup/        # Config export / import / reset
├── security/      # Key encryption
├── di/            # Koin dependency injection and container modules
├── i18n/          # Chinese / English localization and language switching
├── core/          # Logging, performance, network, permissions, storage
├── ui/            # Compose UI (run / scripts / editor / settings / ...)
└── model/         # ControlMode / Capability, etc.

app/src/main/cpp/  # JNI shim for QuickJS interrupt callbacks
app/src/main/assets/runtime/prelude.js  # Script facade layer
```

The repository root also contains `tools/autojs-compat/` (Auto.js migration diagnostics CLI) and
`scripts/` (version and documentation check scripts).

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for package responsibilities, key chains and
persistence locations (Chinese).

## Tech Stack

- Kotlin 2.5.0 · Jetpack Compose (Material 3) · Navigation Compose
- [QuickJS-Android](https://github.com/taoweiji/quickjs-android) (`com.github.hjhrq1991:quickjs-android`,
  using a 16KB-page-size-compatible fork distributed via JitPack)
- [Shizuku](https://shizuku.rikka.app/) · OpenCV · MLKit Chinese text recognition
- Kotlin Coroutines · Timber

## Security

- **Generated on-device, encrypted locally**: the MCP access token is generated locally on the
  device and stored encrypted with the Android Keystore (`SecretCipher`); it is never uploaded to any
  server, and can be rotated via "Regenerate" on the settings page.
- **Network listening**: MCP listens on localhost only by default (used with `adb forward`),
  and can be switched to the LAN (reachable by devices on the same Wi-Fi). Anyone holding the token
  can read the screen and control the device, so use it only on trusted networks.
- **Least privilege by default**: `shell` and script execution are off by default and must be
  explicitly enabled on the settings page; high-risk commands are blocked by default. See
  [`docs/MCP.md`](docs/MCP.md) for details.
- **Lock-screen credentials**: automatic-unlock PINs and lock-screen recordings are encrypted with
  Android Keystore, stored only on-device, never written to logs, and excluded from system backup
  and config export.

## Feedback and Community

- Found a bug or have a feature request? Open an [issue](https://github.com/BUGJI/IzukiJS/issues).
- Join the QQ group [1081037168](https://qm.qq.com/q/88YNoznH5m) for discussion.
- Want to contribute? Start with [`CONTRIBUTING.md`](CONTRIBUTING.md) and
  [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## License

This project is released under the [GNU General Public License v3.0](LICENSE).

```
Copyright (C) 2026 BUGJI

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.
```
