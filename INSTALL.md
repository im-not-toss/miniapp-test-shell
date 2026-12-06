# Install and use

## Requirements

- JDK 17 and the Android SDK (platform 34, build-tools 34.0.0) on the host.
- A test device with USB or wireless debugging (system WebView is the
  runtime; its version is whatever the device ships).
- Node.js on the host for the tools in `tools/`.

## Build

No Gradle — `android/build.sh` drives aapt2 + javac + d8 directly.

```sh
cd android && ./build.sh        # produces android/miniapp-test-shell.apk
```

## Install

```sh
adb -s <device-serial> install -r android/miniapp-test-shell.apk
```

The app is `miniapp-test-shell`, package `dev.miniappshell`.

## Load a bundle

Three ways, in the order the shell is designed around:

1. **CLI / MCP push (the main path).** With the shell running:

   ```sh
   node tools/shellctl.mjs push your-app.ait --device <device-serial>
   ```

   The bundle is uploaded to the shell's embedded MCP server and runs
   immediately. `shellctl watch <dir>` re-pushes whenever the newest `.ait`
   in the directory changes.

2. **Bundles folder.** Put `.ait` files in `/sdcard/miniapp-shell/` (or the
   app-specific external folder
   `/sdcard/Android/data/dev.miniappshell/files/bundles/`), open the shell,
   and tap a tile (tap = run, `•••` = details). You can also start a bundle
   directly:

   ```sh
   adb -s <device-serial> shell am start -n dev.miniappshell/.MainActivity \
     --es aitPath /sdcard/miniapp-shell/your-app.ait
   ```

3. **File picker / QR (fallback).** From the shell home, the open-from-file
   action picks a bundle from device storage.

## Verify the environment

The built-in probe page dumps the shell's host fingerprint (constants,
injected objects, WebView settings):

```sh
adb -s <device-serial> shell am start -n dev.miniappshell/.MainActivity --es autoload probe
node tools/verify-device.mjs <device-serial> mydevice 9311
```

## Control plane quick reference

- MCP endpoint: `POST http://<device-ip>:8977/mcp`, header
  `X-Shell-Token: <controlToken>` (the token is in the app-private
  `files/profile.json`; with `--device`, shellctl reads it via `run-as`
  automatically).
- Tools: `push_bundle`, `run_bundle`, `get_status`, `get_bridge_log`,
  `get_probe_dump`, `run_test_cases`, `console_auth_start`,
  `console_auth_status`, `console_auth_clear`, `console_call`.
- The bridge log is also on screen (run timeline) and in
  `files/bridge-log.jsonl` in the app data directory.

See `README.md` for the design principles and `docs/CATALOG.md` for the
full feature inventory and contracts.
