// Local test for the telemetry worker: in-memory KV stub, no wrangler needed.
// Run: node test.mjs
import worker from './worker.js';

class KvStub {
  constructor() {
    this.map = new Map();
    this.puts = [];
  }
  async get(key) {
    return this.map.has(key) ? this.map.get(key) : null;
  }
  async put(key, value, opts = {}) {
    this.map.set(key, value);
    this.puts.push({ key, value, opts });
  }
  async list({ prefix = '', cursor, limit = 1000 } = {}) {
    const names = [...this.map.keys()].filter((k) => k.startsWith(prefix)).sort();
    const keys = names.slice(0, limit).map((name) => ({ name }));
    return { keys, list_complete: true, cursor: undefined };
  }
}

let failures = 0;
function check(name, cond) {
  if (cond) {
    console.log(`ok - ${name}`);
  } else {
    failures++;
    console.error(`FAIL - ${name}`);
  }
}

const kv = new KvStub();
const env = { AGG: kv, STATS_TOKEN: 'test-token' };
const base = 'http://local';

function post(path, body, headers = {}) {
  return worker.fetch(new Request(base + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...headers },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  }), env);
}
function get(path, headers = {}) {
  return worker.fetch(new Request(base + path, { method: 'GET', headers }), env);
}

const batch = {
  v: 1,
  installId: '11111111-2222-3333-4444-555555555555',
  appVersion: '0.3.0',
  webViewMajor: 138,
  androidMajor: 15,
  sentAt: 1765000000000,
  events: [
    { feature: 'bundle_run', count: 2, ok: 2, fail: 0 },
    { feature: 'bridge.getStorageItem', count: 5, ok: 4, fail: 1 },
  ],
};

// 1. valid batch accepted, aggregates accumulate
let res = await post('/collect', batch);
check('valid batch -> 200', res.status === 200);
let agg = JSON.parse(kv.map.get('agg|0.3.0|bundle_run'));
check('aggregate bundle_run', agg && agg.count === 2 && agg.ok === 2 && agg.fail === 0);
res = await post('/collect', batch);
agg = JSON.parse(kv.map.get('agg|0.3.0|bundle_run'));
check('aggregate accumulates', agg.count === 4 && agg.ok === 4);
const storage = JSON.parse(kv.map.get('agg|0.3.0|bridge.getStorageItem'));
check('aggregate storage', storage.count === 10 && storage.ok === 8 && storage.fail === 2);

// 2. raw batch stored with 7-day TTL, aggregates carry no installId
const rawPut = kv.puts.find((p) => p.key.startsWith('raw|'));
check('raw stored', !!rawPut);
check('raw TTL 7d', rawPut && rawPut.opts.expirationTtl === 7 * 24 * 3600);
check('no installId in agg keys', ![...kv.map.keys()].some((k) => k.startsWith('agg|') && k.includes('11111111')));

// 3. schema violations rejected
const bad = [
  ['wrong v', { ...batch, v: 2 }],
  ['missing appVersion', { ...batch, appVersion: '' }],
  ['ok+fail != count', { ...batch, events: [{ feature: 'x', count: 3, ok: 1, fail: 1 }] }],
  ['bad feature chars', { ...batch, events: [{ feature: 'a b!', count: 1, ok: 1, fail: 0 }] }],
  ['empty events', { ...batch, events: [] }],
  ['count 0', { ...batch, events: [{ feature: 'x', count: 0, ok: 0, fail: 0 }] }],
  ['webViewMajor too big', { ...batch, webViewMajor: 10000 }],
];
for (const [name, body] of bad) {
  const r = await post('/collect', body);
  check(`reject: ${name}`, r.status === 400);
}
res = await post('/collect', 'not json');
check('reject: non-JSON body', res.status === 400);

// 4. batch without installId is fine
const noId = { ...batch };
delete noId.installId;
res = await post('/collect', noId);
check('batch without installId -> 200', res.status === 200);

// 5. stats endpoint: token gate + payload
res = await get('/stats');
check('stats without token -> 401', res.status === 401);
res = await get('/stats', { 'X-Stats-Token': 'test-token' });
const stats = await res.json();
check('stats with token -> 200', res.status === 200 && stats.ok === true);
check('stats has feature', !!stats.features['0.3.0|bundle_run']);

// 6. unknown path
res = await get('/nope');
check('unknown path -> 404', res.status === 404);

if (failures > 0) {
  console.error(`${failures} check(s) failed`);
  process.exit(1);
}
console.log('all telemetry worker checks passed');
