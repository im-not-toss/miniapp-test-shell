// miniapp-test-shell telemetry receiver.
//
// Accepts anonymous usage-metric batches from the shell app, validates them
// against the fixed schema, folds them into per-feature aggregates in KV,
// and keeps the raw batch only briefly (KV TTL) for debugging.
//
// Schema (v1) — anything outside this shape is rejected with 400:
// {
//   "v": 1,
//   "installId": "<random per-install UUID, optional>",
//   "appVersion": "0.3.0",
//   "webViewMajor": 138,
//   "androidMajor": 15,
//   "sentAt": 1765000000000,
//   "events": [ { "feature": "bundle_run", "count": 2, "ok": 2, "fail": 0 } ]
// }
//
// The batch deliberately contains no bundle names or ids, no bridge
// argument values, no device identifiers, and no account data. Aggregation
// keys are appVersion + feature only, so aggregates never carry installId.
//
// Endpoints:
//   POST /collect  — ingest one batch
//   GET  /stats    — read aggregates (requires header X-Stats-Token when the
//                    STATS_TOKEN secret is configured)

const RAW_TTL_SECONDS = 7 * 24 * 3600; // raw batches are debugging material: 7 days
const MAX_EVENTS = 200;
const FEATURE_RE = /^[A-Za-z0-9_.:-]{1,80}$/;

function isInt(n) {
  return typeof n === "number" && Number.isInteger(n);
}

function validateBatch(b) {
  if (b === null || typeof b !== "object" || Array.isArray(b)) return "body must be an object";
  if (b.v !== 1) return "v must be 1";
  if (b.installId !== undefined) {
    if (typeof b.installId !== "string" || b.installId.length > 64) return "installId invalid";
  }
  if (typeof b.appVersion !== "string" || b.appVersion.length === 0 || b.appVersion.length > 20) {
    return "appVersion invalid";
  }
  if (!isInt(b.webViewMajor) || b.webViewMajor < 0 || b.webViewMajor > 999) return "webViewMajor invalid";
  if (!isInt(b.androidMajor) || b.androidMajor < 0 || b.androidMajor > 99) return "androidMajor invalid";
  if (!isInt(b.sentAt) || b.sentAt <= 0) return "sentAt invalid";
  if (!Array.isArray(b.events) || b.events.length === 0 || b.events.length > MAX_EVENTS) {
    return "events invalid";
  }
  for (const ev of b.events) {
    if (ev === null || typeof ev !== "object" || Array.isArray(ev)) return "event must be an object";
    if (typeof ev.feature !== "string" || !FEATURE_RE.test(ev.feature)) return "feature invalid";
    if (!isInt(ev.count) || ev.count < 1 || ev.count > 100000) return "count invalid";
    if (!isInt(ev.ok) || ev.ok < 0 || ev.ok > ev.count) return "ok invalid";
    if (!isInt(ev.fail) || ev.fail < 0 || ev.fail > ev.count) return "fail invalid";
    if (ev.ok + ev.fail !== ev.count) return "ok + fail must equal count";
  }
  return null;
}

function sanitizeBatch(b) {
  const out = {
    v: 1,
    appVersion: b.appVersion,
    webViewMajor: b.webViewMajor,
    androidMajor: b.androidMajor,
    sentAt: b.sentAt,
    events: b.events.map((ev) => ({
      feature: ev.feature, count: ev.count, ok: ev.ok, fail: ev.fail,
    })),
  };
  if (b.installId !== undefined) out.installId = b.installId;
  return out;
}

async function handleCollect(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return Response.json({ ok: false, error: "body is not JSON" }, { status: 400 });
  }
  const problem = validateBatch(body);
  if (problem) return Response.json({ ok: false, error: problem }, { status: 400 });

  const batch = sanitizeBatch(body);
  const now = Date.now();

  // Raw batch: short retention only, then KV expires it on its own.
  const rawKey = `raw|${batch.sentAt}|${Math.random().toString(36).slice(2, 10)}`;
  await env.AGG.put(rawKey, JSON.stringify(batch), { expirationTtl: RAW_TTL_SECONDS });

  // Aggregates: accumulate per appVersion + feature. No installId anywhere.
  for (const ev of batch.events) {
    const key = `agg|${batch.appVersion}|${ev.feature}`;
    let current = { count: 0, ok: 0, fail: 0, updatedAt: 0 };
    const existing = await env.AGG.get(key);
    if (existing) {
      try { current = JSON.parse(existing); } catch { /* start over on corrupt value */ }
    }
    current.count += ev.count;
    current.ok += ev.ok;
    current.fail += ev.fail;
    current.updatedAt = now;
    await env.AGG.put(key, JSON.stringify(current));
  }

  return Response.json({ ok: true, accepted: batch.events.length });
}

async function handleStats(request, env) {
  if (env.STATS_TOKEN) {
    if (request.headers.get("x-stats-token") !== env.STATS_TOKEN) {
      return Response.json({ ok: false, error: "unauthorized" }, { status: 401 });
    }
  }
  const features = {};
  let cursor;
  do {
    const page = await env.AGG.list({ prefix: "agg|", cursor, limit: 1000 });
    for (const key of page.keys) {
      const raw = await env.AGG.get(key.name);
      if (!raw) continue;
      features[key.name.slice("agg|".length)] = JSON.parse(raw);
    }
    cursor = page.list_complete ? undefined : page.cursor;
  } while (cursor);
  return Response.json({ ok: true, features });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "POST" && url.pathname === "/collect") {
      return handleCollect(request, env);
    }
    if (request.method === "GET" && url.pathname === "/stats") {
      return handleStats(request, env);
    }
    return Response.json({ ok: false, error: "not found" }, { status: 404 });
  },
};
