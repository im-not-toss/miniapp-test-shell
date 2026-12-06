# Anonymous usage metrics: schema and rules

The shell aggregates feature usage on the device and periodically sends one
batch to a configurable endpoint. This document is the full contract.

## Batch schema (v1)

Sent as `POST <endpoint>` with `Content-Type: application/json`:

```json
{
  "v": 1,
  "installId": "fabb5940-f471-4fb4-b642-2554092bad58",
  "appVersion": "0.3.0",
  "webViewMajor": 138,
  "androidMajor": 9,
  "sentAt": 1796536956340,
  "events": [
    { "feature": "app_launch", "count": 1, "ok": 1, "fail": 0 },
    { "feature": "bridge.eventLog", "count": 3, "ok": 3, "fail": 0 }
  ]
}
```

| Field | Meaning |
|---|---|
| `v` | Schema version, currently `1`. |
| `installId` | Random UUID created on the device. Omitted when the user deleted it. Regenerable and deletable in Settings → Advanced → Data collection. Never a hardware or advertising identifier. |
| `appVersion` | Shell app version name (e.g. `0.3.0`). |
| `webViewMajor` | WebView major version only (e.g. `138`). `0` when unknown. |
| `androidMajor` | Android major version (e.g. `9`, `15`). |
| `sentAt` | Device wall-clock time of the send, epoch milliseconds. |
| `events[].feature` | Feature name from the fixed list below. |
| `events[].count` | Total uses in the batch window. Always equals `ok + fail`. |
| `events[].ok` / `events[].fail` | Success / failure split. |

## Feature names

Shell features: `app_launch`, `bundle_run`, `bundle_push`, `probe_dump`,
`probe_open`, `test_cases`, `status_query`, `log_fetch`, `log_copy`,
`url_load`, `console_auth_start`, `console_auth_clear`, `console_call`.

Bridge calls are recorded as `bridge.<method>` using the method name only
(for example `bridge.eventLog`, `bridge.ads.initialize`). Argument values are
never read for metrics.

## Rules

- Aggregation happens on the device. Individual events are never sent.
- A batch is sent on app start and whenever 20 unsent counts accumulate.
  A failed send drops the batch. There is no retry loop and no background
  scheduler.
- No endpoint configured means no sending (the queue still aggregates
  locally so `telemetry_status` stays meaningful).
- Turning collection off (app settings, MCP `telemetry_set_enabled`, or
  `shellctl telemetry off`) stops recording and sending immediately and
  deletes the local queue file.
- The endpoint is configuration, not code: profile field `telemetryEndpoint`
  wins over the compiled-in `DEFAULT_ENDPOINT`. Forks set their own or leave
  it empty.
- The reference receiver in `telemetry-server/` stores only long-term
  aggregates keyed by app version and feature. Raw batches are kept at most
  7 days for debugging and then expire.

## Never collected

Bundle contents, bundle file names, app names, deployment IDs, bridge
argument values, URLs loaded, log contents, device identifiers, advertising
ID, IP-based identity (the reference receiver does not store request IPs),
accounts, or console credentials.
