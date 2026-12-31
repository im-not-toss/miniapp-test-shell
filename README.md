# miniapp-test-shell

An unofficial Android test shell that reproduces, on a real device and without
the host app, the runtime environment that Apps in Toss mini apps
(`@apps-in-toss/web-framework` SDK) expect: the system WebView container, the
injected host objects, and the bridge wire protocol.

> **Unofficial project.** miniapp-test-shell is an independent project. It is
> not an official tool of, and is not affiliated with, Toss or Viva Republica.
> "Toss" and "Apps in Toss" are names of the platform this shell reproduces
> the *public contract* of; no endorsement is implied.

![Architecture: a host CLI or MCP client pushes a .ait bundle to the shell on a real Android device, which runs it in a WebView behind the bridge contract and returns logs and verdicts](docs/architecture.svg)

## Why

Without this shell, every on-device check of a mini app means uploading the
bundle to the host platform's console, waiting for it to process, and opening
it inside the host app by hand — a loop no agent can close. With the shell,
an agent pushes a bundle, runs it on a real device, and reads back JSON
verdicts from one CLI/MCP surface, so the build-run-judge loop closes in a
single command:

```sh
$ node tools/shellctl.mjs cases --device <adb-serial>
{"cases":[{"id":"probe","pass":true,"detail":"webView 159.0.8154.107 / Android 15"},{"id":"storage-roundtrip","pass":true,"detail":"set/get/remove roundtrip"},{"id":"clipboard-roundtrip","pass":true,"detail":"clipboard readback shell-selftest"},{"id":"network-status","pass":true,"detail":"WIFI"},{"id":"constants-declared-age","pass":true,"detail":"isGetDeclaredAgeRangeSupported=false"},{"id":"safe-area-insets","pass":true,"detail":"{\"top\":33,\"left\":0,\"right\":0,\"bottom\":15} (WindowInsets)"},{"id":"leaderboard-local","pass":true,"detail":"submit=SUCCESS bad=UNPARSABLE_SCORE bestDuring=12345 restored=true best=12345"},{"id":"track-viral-record","pass":true,"detail":"trackViral records=1"}]}
```

Real output from the built-in self-test cases on a physical device: 8/8 pass,
exit code 0.

## On a real device

Captured on a physical Android device running shell 0.8.0. Left: the
[`examples/hello-demo`](examples/hello-demo) bundle running in the shell —
each tap sends an `eventLog` bridge call and the run timeline below the
WebView records it. Middle: the review precheck tab, which checks a
submission against the platform's documented rejection rules locally.
Right: the console tab before account authorization.

| Demo bundle + bridge timeline | Review precheck | Console |
| --- | --- | --- |
| <img src="docs/assets/demo.gif" width="240" alt="hello-demo bundle running in the shell; taps increment a counter and eventLog entries appear in the run timeline"> | <img src="docs/assets/review-precheck.png" width="240" alt="Review precheck tab with app name, subtitle, category, keyword and image-size fields"> | <img src="docs/assets/console.png" width="240" alt="Console tab showing the not-connected state and the connect action"> |

A still of the same demo run, after three taps:
[`docs/assets/demo-run.png`](docs/assets/demo-run.png).

## Quick start

Requirements: JDK 17, Android SDK (platform 34, build-tools 34.0.0),
Node.js, and a test device with USB or wireless debugging. No Gradle.

```sh
cd android && ./build.sh                                   # build the APK
adb install -r android/miniapp-test-shell.apk              # install on the device
node tools/shellctl.mjs push your-app.ait --device <adb-serial>   # push + run a bundle
node tools/shellctl.mjs cases --device <adb-serial>        # built-in test cases, JSON verdicts
```

The bundle runs immediately on the device; the bridge log is on screen and
retrievable over the same CLI. Full instructions are in
[INSTALL.md](INSTALL.md).

## Relative-path APIs, data assertions, cold state

Mini apps commonly call their API with a relative path, expecting the host
origin to route it. The shell accepts that premise: a bundle is mounted
under `/<appName>/` (not the server root), and any request that is not a
bundle file is treated as a relative-path API call. Set `apiProxyBase` and
the shell proxies those requests (GET/POST, body and content type included)
to that origin:

```sh
node tools/shellctl.mjs profile-set apiProxyBase=https://example.com --device <adb-serial>
```

With no `apiProxyBase` set, such a request returns a 404 JSON body that
explains the setting instead of failing silently. Absolute asset paths
(`/assets/...`) keep working when the file exists in the bundle. Pages can
also read `window.__SHELL_MOUNT_PATH__` and
`window.__SHELL_API_PROXY_BASE__` if they want the values explicitly.

Built-in cases only prove the shell works. To prove the app loaded data,
assert against the running page:

```sh
node tools/shellctl.mjs assert --device <adb-serial> \
  --selector '.card' --min-count 3 --absent-text 'failed to load'
node tools/shellctl.mjs assert --device <adb-serial> --video --wait-ms 15000
```

`assert` polls over CDP until every assertion passes or the timeout hits,
prints per-assertion JSON verdicts, and exits 1 on failure. For cold-state
(first-run) verification, clear WebView cache, localStorage, and cookies
first with `node tools/shellctl.mjs clear --device <adb-serial>`.
`push` and `run` also print the bundle age and warn when it is older than
24 hours, so a stale bundle is not mistaken for the current build.

## Documentation

- [INSTALL.md](INSTALL.md) — build, install, load a bundle, verify the
  environment.
- [docs/CATALOG.md](docs/CATALOG.md) — the full 97-item feature inventory:
  each item's public source, contract, and implementation status
  (real / mock / log-only).
- [docs/TELEMETRY.md](docs/TELEMETRY.md) — the anonymous usage metrics
  batch schema and how to turn collection off.
- [CONTRIBUTING.md](CONTRIBUTING.md) — the clean-room rule, how to report
  a bridge-contract mismatch, and the pull request checklist.

## Clean-room basis

Every contract reproduced here comes only from public sources:

- the type definitions and bundle of the public npm package
  `@apps-in-toss/web-framework` (`dist/index.d.ts`, `dist/index.js`),
- public documentation and a public harness repository,
- measurements taken on our own devices with our own mini app bundles.

No internal implementation of any host app was copied or reverse-engineered
from a binary. The full feature inventory, each item's public source, its
contract, and the shell's implementation status are listed in
[docs/CATALOG.md](docs/CATALOG.md). Features that are not in the catalog are
not implemented — that is a deliberate clean-room rule, not an omission.

Current status (counted from the code, see the catalog): all 97 inventory
items are implemented — 58 with real on-device behavior, 37 as
contract-shaped mocks for server/account features (with closest-real local
behavior where the device can provide it: a real contacts picker, a local
leaderboard best score, in-memory analytics records), and 2 log-only items
where a no-op is the contract answer (an iOS-only API, an await-only signing
call). Mocks never claim server effects: no real ad serving, payment, login,
or reward delivery happens in the shell. Methods outside the catalog are
logged and answered with the contract-shaped error response.

## Design principles

### 1. Bundle delivery is a one-line CLI push

The main path is: one CLI command pushes a bundle (`.ait`) to the device and
the shell runs it automatically. A folder watch mode re-delivers and re-runs
the bundle whenever the build output changes. Picking a file on the device or
scanning a QR code exists only as a fallback for when no host machine is
attached.

### 2. Agent-friendly control surface first, human UI second

The control surface is the product: bundle delivery, execution, state
queries, log retrieval, and test execution are reachable from the CLI and a
local HTTP API without touching the screen. Inputs and outputs are JSON, and
verdicts are exit codes. The agent loop — push a bundle, run it, judge test
cases, collect the results — closes in a single command. The on-device UI
(bundle tiles, a detail card, a run timeline) is a minimal surface on top of
that control plane, for a human who happens to be holding the device.

## What is in the shell

- System WebView container that loads a mini app bundle (`.ait`: a zip with
  `bundle.json`, `project-package.json`, and `sources/`).
- Host injection before page load: `window.ReactNativeWebView`,
  `window.__appsInToss`, `window.__appsInTossConstants`, the response channel
  (`method + "-" + eventId` emitter events), and the event channel
  (`postMessage/appsInTossEvent` envelopes).
- A bridge router that answers the wire methods listed as implemented in the
  catalog: analytics logging, real file saving (`saveBase64Data`), share
  link/panel mocks, banner and full-screen ad mocks with contract-ordered
  callbacks, hardware back/home events, `closeView`, environment constants,
  and app globals.
- A mock tossBridge shim (`android/assets/mock-toss-bridge.js`) injected
  into the page bootstrap: bundle mode inserts it as the first script in
  `<head>`, so it runs before page scripts; URL direct-load mode injects it
  best-effort on page start, so it can race page scripts. It adds
  `window.tossBridge()` / `window.tossBridgeCall()` on top of the bridge
  channel, so pages that call the host bridge directly (instead of the
  web-framework SDK) can run in the shell. It is a mock: no real ad is
  served, no event log is uploaded.
  Ad load/show outcomes (`loaded`/`failed`/`1005`, `shown`/`failed`/`1005`)
  and the `isLoad/isShowFullScreenAdSupported` constants are driven by the
  mock profile, and `eventLog` calls are recorded in memory (cap 500) for
  test comparison via `get_event_log`.
- A mock profile (`profile.json` in the app data directory): device/group
  ids, host app version, ad timing/reward behaviour, and the share-link
  prefix are data, not code.
- A full bridge log (on-screen timeline plus `files/bridge-log.jsonl`).
- An embedded MCP server (see below) — the control plane.
- An optional builder-authorized connection to the official console MCP
  (`ait-console`): the shell app itself runs the OAuth flow in a Custom Tab
  and stores the resulting tokens in app-private storage, so console tools
  (bundle upload, test push, review request, metrics) can be called through
  the shell. Final release is a web-console-only action and is out of scope
  for this connection by design.

## Control plane: embedded MCP server

The shell embeds an MCP (Model Context Protocol) server, Streamable HTTP
transport, so an MCP client on the same network (Claude, Cursor, or the
bundled CLI) drives the phone directly — no middleware, no screen scraping.

- Endpoint: `POST http://<device-ip>:8977/mcp`
- Auth: every request needs the header `X-Shell-Token: <controlToken>`.
  The token is generated per install and stored in the app-private
  `files/profile.json` (`controlToken` field). It is shown in the app
  under Settings → About, with a copy button, so no adb is needed to
  read it; `adb shell run-as <package> cat files/profile.json` also
  works.
- Tools:

  | Tool | What it does |
  |---|---|
  | `push_bundle` | Send a `.ait` (base64) — the shell loads and runs it immediately |
  | `run_bundle` | Run a bundle already on the device (or re-run the last one) |
  | `get_status` | Shell state: loaded bundle, bridge call count, server origin |
  | `get_bridge_log` | Bridge call log tail (JSON lines) |
  | `get_event_log` | In-memory `eventLog` records (tail, optional `log_name` filter) — the mock tossBridge record, not the real host log |
  | `clear_event_log` | Clear the in-memory `eventLog` records |
  | `set_profile` | Patch the mock profile (`adLoadOutcome`, `adShowOutcome`, `adLoadSupported`, `adShowSupported`, `adLoadDelayMs`, `adShowDurationMs`, `adReward`, `rankingServerUrl`, `rankingAppSignature`); applies to the next ad subscription, constants to the next page load |
  | `get_probe_dump` | Device/WebView/screen/safe-area probe dump |
  | `run_test_cases` | Run built-in cases (probe, storage/clipboard round-trips, network status, constants, safe-area insets, local leaderboard, trackViral record) and return pass/fail per case |
  | `console_auth_start` | Start the console OAuth flow in the app (Custom Tab) |
  | `console_auth_status` | Console connection state (never returns token values) |
  | `console_auth_clear` | Disconnect: deletes the stored console tokens |
  | `console_call` | Call an `ait-console` tool through the stored authorization |
  | `get_rankings` | Current mini-app rankings from the configured ranking server (pinned apps + TOP list, `captured_at`, `stale` flag when offline) |
  | `push_kimchi_report` | Store a host-made kimchi-test report JSON for the console 김치 tab (display only; input stays on the host CLI) |

- CLI: `tools/shellctl.mjs` is a thin wrapper over this MCP server
  (zero dependencies, Node.js):

  ```sh
  node tools/shellctl.mjs push your-app.ait --device <adb-serial>   # push + run
  node tools/shellctl.mjs watch ./dist --device <adb-serial>        # re-push on rebuild
  node tools/shellctl.mjs cases --device <adb-serial>               # test cases, JSON verdicts
  node tools/shellctl.mjs log --tail 50 --device <adb-serial>
  node tools/shellctl.mjs console status --device <adb-serial>
  ```

  With `--device`, shellctl sets up `adb forward` and reads the token from
  the app profile automatically. With `--host <ip>` it connects directly
  (then `--token` is required). Success prints one JSON object on stdout and
  exits 0; failure prints an error JSON on stderr and exits 1.

### Console authorization (builder's own account only)

`console_auth_start` (or the "콘솔 연결" button in the app) opens the
official authorize page in a Custom Tab. The builder signs in with **their
own** business account — the shell never receives, proxies, or stores anyone
else's credentials. The authorization code returns to the shell (loopback
redirect `http://127.0.0.1:8977/oauth/callback` by default, or the app-scheme
redirect `miniapp-test-shell://oauth/callback` when the profile sets
`consoleRedirectMode` to `scheme`), is exchanged with PKCE, and the tokens
are kept only in app-private storage (`files/console-auth.json`). The app UI
shows the connection state and token expiry. Scope of this connection: the
official console MCP tools — bundle upload, test push, review request,
metrics. Final release and other web-only actions are out of scope.

Once connected, the home screen lists the registered apps
(`workspace_list`). Tapping an app opens its version list
(`bundle_list`, with the live version marked via
`bundle_get_live_version`); tapping "최신 테스트" (latest test) jumps
straight to testing the newest build in the shell. The official console
tools have no bundle download — `bundle_list` and
`bundle_get_live_version` return metadata only — so in-shell run/test
works for bundles already on the device (matched by deployment ID).
When the bundle is not on the device, the shell says so instead of
pretending to fetch it. "테스트 푸시 (실토스)" is different: it calls
`bundle_test_push`, which returns a private link for the real host app,
not a bundle the shell can run.

## 순위 표면 (rankings surface)

The console screen has four tabs: 앱 (console MCP, above), 순위
(rankings), 김치 (kimchi-test report, below), and 심사 점검 (review
precheck, below). The rankings tab is a native shell surface, not a bridge
method, so it is not part of the bridge catalog
([docs/CATALOG.md](docs/CATALOG.md) covers the wire protocol only).

- It queries a ranking server over HTTPS (the client enforces this: plain
  HTTP is accepted only for a loopback address, for local development, so
  the token never travels in the clear): `POST /v1/auth/token` with the
  app's own signing-certificate SHA-256 fingerprint (public information,
  used for abuse prevention and rate-limit identification, not access
  control) returns a short-lived token; `GET /v1/rankings/current`
  carries that token plus a per-request HMAC signature, timestamp, and
  nonce.
- The response is an observed ranking snapshot: `captured_at`, a fixed
  `source: "observed"` marker, the TOP list (rank, movement delta,
  category), and a pinned set of apps that is always present — with an
  explicit out-of-rank marker and category rank when a pinned app is
  outside the list. The tab shows the pinned apps first, then the TOP
  list, with the capture time on screen. Rankings are observations of
  displayed order, not an official chart.
- A default ranking server ships in the shell, so the tab works out of
  the box. The profile can point it elsewhere (`rankingServerUrl` —
  empty means the built-in default; `rankingAppSignature` can pin a
  fingerprint, otherwise the app computes its own). No ranking data or
  secret ships in this repository or the APK — only the server address,
  which is public information.
- Offline fallback: the last successful response is cached in
  app-private storage; when a refresh fails, the tab (and the
  `get_rankings` MCP tool, also `shellctl rankings`) returns that data
  with its capture time and a `stale` marker — never a blank screen.
- Ranking lookups are never included in the anonymous usage metrics:
  which apps were looked up and their ranks are treated like typed
  input (see "Never collected" below).

## 김치 표면 (kimchi-test report surface)

The console screen's 김치 tab displays one kimchi-test report. The engine
runs on the host (it needs API keys that never enter this repository or the
APK); the shell only displays the report JSON pushed over MCP
(`push_kimchi_report`, also `shellctl kimchi-push <report.json>`). There is
no input form in the shell — ideas are entered on the host CLI only.

Display follows the engine's report rules: the warning signals come first,
the D1 score candidate carries its fixed caveat (1 point means the parent
signal is enough for the 1-point band, not that demand is confirmed),
competition figures sit in their own section physically separated from D1,
no strength labels are printed, a low-band result carries a hold
recommendation, and an abstention shows the sample-anchor comparison.
Unmeasured items (trend, competition) are shown as 미측정, never estimated.
Report contents are never included in the anonymous usage metrics.

## 심사 점검 표면 (review precheck surface)

The console screen's 심사 점검 tab is a pre-submission checklist for the
Apps in Toss review: it checks the console registration values and the
bundle HTML against known rejection reasons and console size rules
before you submit. It runs entirely on the device — no console
connection, network, or telemetry is involved, so the tab works before
you ever sign in.

You enter the app name, subtitle, category, and keywords; the logo size
(600×600); and the screenshot count (at least 3) and size (636×1048 or
1504×741). For the HTML scan you can load `index.html` from a bundle
already in the shell or paste the code directly; loading a bundle also
fills in the app name when it is empty and re-runs the check right away.
Six checkboxes cover things the shell cannot see by itself: a similar
app in the same workspace, a real-estate/finance policy category,
medical/health ads, a draw with no real prize, terms of service ready,
and back-button exit on the first screen.

Running the check shows a 위험 / 주의 / 통과 (danger / warning / pass)
count summary and a checklist sorted by severity, each item with its
detail and 근거 (basis). "결과 복사" copies the full report as text.
The check is a local rule engine over what you typed and the HTML you
gave it — it flags likely rejection causes early, it does not submit
anything or guarantee approval. Inputs and results are never included
in the anonymous usage metrics.

## Build

No Gradle. Requirements: JDK 17 and the Android SDK (platform 34,
build-tools 34.0.0).

```sh
cd android && ./build.sh   # produces android/miniapp-test-shell.apk
```

`build.sh` runs aapt2 + javac + d8 directly. See `INSTALL.md` for device
installation and bundle loading.

## Install and use (overview)

1. Build the APK and install it on a test device (`adb install -r`).
2. Push a bundle and start the shell with it — one line:

   ```sh
   adb push your-app.ait /sdcard/Android/data/<package>/files/bundles/
   adb shell am start -n <package>/.MainActivity --es aitPath <path-to-bundle>
   ```

   Or open the shell and tap a bundle tile (tap = run, `•••` = details).
3. Read the bridge log on screen, copy it from the home screen, or read
   `files/bridge-log.jsonl` from the app data directory.

The built-in environment probe page dumps the shell's host fingerprint
(constants, injected objects, WebView settings) for comparison against a
reference environment.

## Anonymous usage metrics

The shell collects anonymous, aggregate usage metrics so the maintainers can
see which features are actually used and where they fail. This is on by
default and is deliberately narrow:

- **Collected, nothing else:** feature name, use count, success/failure
  split, shell app version, WebView major version, Android major version,
  plus one random per-install ID (a UUID generated on the device).
- **Never collected:** bundle contents, bundle names or IDs, bridge argument
  values, device identifiers, advertising ID, accounts, or anything typed
  into a bundle.
- **Sending:** counters are aggregated on the device and sent in one batch
  (on app start, or once 20 counts pile up). A failed send drops the batch;
  there is no retry loop. If no endpoint is configured, nothing is sent.
- **Turning it off (any of the three):** in the app under
  Settings → Advanced → Data collection; over MCP with
  `telemetry_set_enabled`; or with `shellctl telemetry off`. Turning it off
  stops sending immediately and deletes the local queue. The install ID can
  be regenerated or deleted in the same settings screen.
- **Endpoint:** builders who fork the shell point it at their own collector
  by setting `telemetryEndpoint` in the shell profile (or the
  `DEFAULT_ENDPOINT` constant), or leave it empty to disable sending. A
  small reference receiver (aggregate-only storage, raw batches expire after
  7 days) lives in [telemetry-server/](telemetry-server/). The full batch
  schema is in [docs/TELEMETRY.md](docs/TELEMETRY.md).

## Scope limits

- Receiving a host platform's console test push is out of scope by design:
  that delivery path belongs to the platform's servers and its own app.
- Server/account-backed features (login sessions, real ad delivery, real
  payments, real reward grants) are reproduced only up to the call contract
  and the app-side flow, as mocks. The catalog marks each one.
- The mock tossBridge covers only the app-side flow: a real ad is never
  served, `eventLog` is recorded in memory only and never uploaded, and the
  1005 case is injected as a code-bearing event (`{type:'failed',code:'1005'}`)
  whose shape against the real host is unverified. Real ad delivery, real
  event-log upload, and console test-push receipt still need the real host.

## Contributing

Bug reports that pin down a bridge-contract mismatch against a public
source are the most valuable contribution. Read
[CONTRIBUTING.md](CONTRIBUTING.md) first: the clean-room rule there is
binding, and `tools/scrub-check.sh` must pass before anything lands.

## License

MIT. See [LICENSE](LICENSE).
