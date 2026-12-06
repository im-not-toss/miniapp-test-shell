# telemetry-server

A small Cloudflare Worker that receives the shell's anonymous usage-metric
batches. It stores **aggregates only** in the long run: per app version and
feature name it accumulates `count`, `ok`, and `fail`. Raw batches are kept
in KV with a 7-day TTL purely for debugging and expire on their own.

## What a batch contains (schema v1)

```json
{
  "v": 1,
  "installId": "random per-install UUID (optional, user-deletable)",
  "appVersion": "0.3.0",
  "webViewMajor": 138,
  "androidMajor": 15,
  "sentAt": 1765000000000,
  "events": [
    { "feature": "bundle_run", "count": 2, "ok": 2, "fail": 0 },
    { "feature": "bridge.getStorageItem", "count": 5, "ok": 5, "fail": 0 }
  ]
}
```

Anything outside this shape is rejected with HTTP 400. Aggregate keys never
include the install id. There is no field for bundle names or ids, bridge
argument values, device identifiers, or account data — the client never
sends them and the server would reject unknown shapes anyway.

## Deploy

```sh
cd telemetry-server
wrangler kv namespace create AGG   # put the printed id in wrangler.toml
wrangler secret put STATS_TOKEN    # optional, protects GET /stats
wrangler deploy
```

Then point shells at it, either per device (profile `telemetryEndpoint`) or
as the build default (`Telemetry.DEFAULT_ENDPOINT` in the Android source).
The endpoint value is the full URL including `/collect`.

## Read the aggregates

```sh
curl https://<your-worker-host>/stats -H "X-Stats-Token: <token>"
```

Response: `{ "ok": true, "features": { "<appVersion>|<feature>": {count, ok, fail, updatedAt} } }`.

## Test

```sh
node test.mjs   # runs the worker against an in-memory KV stub
```
