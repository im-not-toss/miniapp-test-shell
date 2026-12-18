#!/usr/bin/env node
// mock-bridge-check.mjs — 모의 tossBridge 노드 검증 (실기기 없이).
// 세 단계:
//  A. 심 계약: android/assets/mock-toss-bridge.js를 vm에서 돌려
//     tossBridgeCall 왕복·에러 복원·구독 라우팅을 대조한다.
//  B. 앱 분기: 실제 대상 앱 dist 스크립트를 가짜 DOM + 모의 브릿지 +
//     BridgeRouter와 같은 결과 분기를 내는 스크립트 호스트 위에서 돌려
//     S4/S5 로직 경로(광고 결과별 fail-open·토스트·eventLog)를 대조한다.
//  C. eventLog 상한: BridgeRouter(MAX_EVENT_LOG=500)와 같은
//     오래된 것부터 버리는 상한을 스크립트 호스트 거울에 적용해
//     501건 중 처음 1건이 버려지고 최신 500건만 남는지 대조한다.
//     (실 Java 검증은 tools/mock-bridge-app-check.mjs의
//     eventlog-eviction 케이스가 실기기에서 한다.)
//
// 사용: MOCK_BRIDGE_DIST=<앱 dist index.html> node tools/mock-bridge-check.mjs
//   대상 앱의 sessionStorage 키·eventLog 이름이 기본값과 다르면
//   MOCK_BRIDGE_OPENED_KEY, MOCK_BRIDGE_AD_LOG로 지정한다.
//   MOCK_BRIDGE_DIST가 없으면 B는 건너뛰고 A·C만 검증한다.
// 성공하면 "MOCK BRIDGE OK (A n/n, B n/n)"를 찍고 0으로 끝나고,
// 실패하면 첫 실패를 stderr에 찍고 1로 끝난다.

import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const SHIM = fs.readFileSync(path.join(ROOT, 'android/assets/mock-toss-bridge.js'), 'utf8');
const DIST_PATH = process.env.MOCK_BRIDGE_DIST || '';
const DIST = DIST_PATH ? fs.readFileSync(DIST_PATH, 'utf8') : null;
const OPENED_KEY = process.env.MOCK_BRIDGE_OPENED_KEY || 'example:opened';
const AD_LOG = process.env.MOCK_BRIDGE_AD_LOG || 'example_ad_result';

let failures = 0;
function check(name, cond, detail = '') {
  if (cond) console.log('  ok ' + name);
  else { failures++; console.error('  FAIL ' + name + (detail ? ' — ' + detail : '')); }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// ---------------------------------------------------------------- A. 심 계약

async function partA() {
  console.log('A. mock bridge shim contract');
  const posted = [];
  const sandbox = {
    console,
    window: null,
    ReactNativeWebView: { postMessage: (s) => { posted.push(JSON.parse(s)); } },
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(SHIM, sandbox, { filename: 'mock-toss-bridge.js' });

  check('marks itself mock', sandbox.__shellMockBridge === true);
  check('defines tossBridge + tossBridgeCall',
    typeof sandbox.tossBridge === 'function' && typeof sandbox.tossBridgeCall === 'function');
  check('defines nativeEmitter', !!sandbox.nativeEmitter
    && typeof sandbox.nativeEmitter.on === 'function'
    && typeof sandbox.nativeEmitter.emit === 'function');

  // 가짜 호스트: BridgeRouter 와이어 규약대로 응답한다.
  function hostRespond(call) {
    const body = call.body;
    const data = body.method === 'eventLog' ? null : null;
    sandbox.nativeEmitter.emit(body.method + '-' + body.eventId, data, false);
  }
  // 1) eventLog 왕복
  posted.length = 0;
  const p1 = sandbox.tossBridgeCall('eventLog', [{ log_name: 'x', log_type: 'event', params: {} }]);
  check('posts bridge envelope', posted.length === 1
    && posted[0].type === 'bridge' && posted[0].body.method === 'eventLog'
    && posted[0].bridgeId === 'shell-mock-bridge'
    && Array.isArray(posted[0].body.args));
  hostRespond(posted[0]);
  check('tossBridgeCall resolves', (await p1) === null);

  // 2) 에러 복원
  posted.length = 0;
  const p2 = sandbox.tossBridgeCall('__subscribeAppEvent', [{ method: 'm', subscriptionId: 's1' }]);
  sandbox.nativeEmitter.emit('__subscribeAppEvent-' + posted[0].body.eventId,
    { __instanceof: 'Error', name: 'NoSuchMethod', message: 'boom' }, true);
  let err = null;
  try { await p2; } catch (e) { err = e; }
  // vm 경계를 넘으면 instanceof Error가 거짓이 될 수 있어 name/message로 판정한다.
  check('tossBridgeCall rejects with reconstructed Error',
    err && err.name === 'NoSuchMethod' && err.message === 'boom',
    err ? String(err) : 'resolved');

  // 3) 구독 라우팅: subscriptionId가 다른 이벤트는 받지 않는다
  let gotA = 0, gotB = 0;
  const b = sandbox.tossBridge();
  b.emitter.on('postMessage/appsInTossEvent', (env) => {
    if (env.subscriptionId === 'sub-a') gotA++;
    if (env.subscriptionId === 'sub-b') gotB++;
  });
  sandbox.nativeEmitter.emit('postMessage/appsInTossEvent',
    { subscriptionId: 'sub-b', kind: 'event', payload: { type: 'loaded' } }, false);
  check('event envelope routes by subscriptionId', gotA === 0 && gotB === 1, `a=${gotA} b=${gotB}`);

  // 4) 가드: 실호스트가 이미 정의했으면 건드리지 않는다
  const sandbox2 = {
    console,
    window: null,
    ReactNativeWebView: { postMessage: () => {} },
    tossBridge: () => 'real-host',
    tossBridgeCall: () => Promise.resolve('real-host'),
  };
  sandbox2.window = sandbox2;
  sandbox2.globalThis = sandbox2;
  vm.createContext(sandbox2);
  vm.runInContext(SHIM, sandbox2, { filename: 'mock-toss-bridge.js' });
  check('does not override a real host bridge',
    sandbox2.__shellMockBridge === undefined
    && sandbox2.tossBridge() === 'real-host');
}

// ---------------------------------------------------------------- B. 앱 분기

function makeDom() {
  const elements = new Map();
  const created = [];
  function makeEl(tag) {
    const el = {
      tagName: (tag || 'div').toUpperCase(),
      id: '', className: '', textContent: '', hidden: false,
      _html: '', _handlers: {},
      style: {}, dataset: {},
      classList: { add() {}, remove() {}, contains() { return false; } },
      set innerHTML(v) { this._html = String(v); },
      get innerHTML() { return this._html; },
      addEventListener(type, fn) { (this._handlers[type] = this._handlers[type] || []).push(fn); },
      removeEventListener() {},
      appendChild(c) { (this._children = this._children || []).push(c); return c; },
      setAttribute() {}, getAttribute() { return null; },
      getBoundingClientRect() { return { width: 100, height: 100 }; },
      click() { (this._handlers.click || []).forEach((fn) => fn({ preventDefault() {} })); },
      focus() {},
    };
    created.push(el);
    return el;
  }
  const documentStub = {
    getElementById(id) {
      if (!elements.has(id)) { const el = makeEl('div'); el.id = id; elements.set(id, el); }
      return elements.get(id);
    },
    createElement(tag) { return makeEl(tag); },
    querySelectorAll() { return []; },
    querySelector() { return null; },
    addEventListener() {},
    body: makeEl('body'),
  };
  return { document: documentStub, elements, created };
}

function makeStorage(seed = {}) {
  const m = new Map(Object.entries(seed));
  return {
    getItem: (k) => (m.has(k) ? m.get(k) : null),
    setItem: (k, v) => { m.set(String(k), String(v)); },
    removeItem: (k) => { m.delete(k); },
    _map: m,
  };
}

// BridgeRouter 결과 분기와 같은 시나리오를 내는 스크립트 호스트.
// loadOutcome: loaded | failed | 1005 ; showOutcome: shown | failed | 1005
function makeScriptedHost(sandbox, profile) {
  const subs = new Map(); // subId -> { method, timers: [] }
  const calls = []; // { method, args }
  const eventLogs = []; // { log_name, log_type, params }
  function fire(subId, kind, payload) {
    sandbox.nativeEmitter.emit('postMessage/appsInTossEvent',
      { subscriptionId: subId, kind, payload }, false);
  }
  function fireEvent(subId, payload) { fire(subId, 'event', payload); }
  function fireError(subId, message) {
    fire(subId, 'error', { message, code: 'AD_LOAD_FAILED' });
  }
  function scheduleLoad(subId) {
    const t = setTimeout(() => {
      if (!subs.has(subId)) return;
      if (profile.loadOutcome === 'failed') fireError(subId, 'shell mock: load failed');
      else if (profile.loadOutcome === '1005') fireEvent(subId, { type: 'failed', code: '1005' });
      else fireEvent(subId, { type: 'loaded' });
    }, 0);
    subs.get(subId).timers.push(t);
  }
  function scheduleShow(subId) {
    const t = setTimeout(() => {
      if (!subs.has(subId)) return;
      if (profile.showOutcome === 'failed') { fireEvent(subId, { type: 'failedToShow' }); return; }
      if (profile.showOutcome === '1005') { fireEvent(subId, { type: 'failed', code: '1005' }); return; }
      fireEvent(subId, { type: 'show' });
      fireEvent(subId, { type: 'impression' });
      const t2 = setTimeout(() => {
        if (!subs.has(subId)) return;
        fireEvent(subId, { type: 'dismissed' });
      }, 0);
      subs.get(subId).timers.push(t2);
    }, 0);
    subs.get(subId).timers.push(t);
  }
  sandbox.ReactNativeWebView = {
    postMessage(s) {
      const msg = JSON.parse(s);
      if (msg.type !== 'bridge') return;
      const { method, eventId, args } = msg.body;
      calls.push({ method, args });
      const respond = (data, throwOccurred) =>
        sandbox.nativeEmitter.emit(method + '-' + eventId, data, !!throwOccurred);
      if (method === 'eventLog') {
        const a = (args && args[0]) || {};
        eventLogs.push({ log_name: a.log_name, log_type: a.log_type, params: a.params || {} });
        // BridgeRouter 거울: MAX_EVENT_LOG=500, 넘으면 오래된 것부터 버린다
        // (BridgeRouter.java eventLog 분기). Part B 케이스는 몇 건만 보내서
        // 상한에 안 닿고, Part C가 501건으로 검증한다.
        while (eventLogs.length > 500) eventLogs.shift();
        respond(null, false);
        return;
      }
      if (method === '__subscribeAppEvent') {
        const p = (args && args[0]) || {};
        subs.set(p.subscriptionId, { method: p.method, timers: [] });
        respond(null, false);
        if (p.method === 'loadFullScreenAd') scheduleLoad(p.subscriptionId);
        if (p.method === 'showFullScreenAd') scheduleShow(p.subscriptionId);
        return;
      }
      if (method === '__unsubscribeAppEvent') {
        const p = (args && args[0]) || {};
        const sub = subs.get(p.subscriptionId);
        if (sub) sub.timers.forEach(clearTimeout);
        subs.delete(p.subscriptionId);
        respond(null, false);
        return;
      }
      respond(null, false);
    },
  };
  return { calls, eventLogs, subs };
}

function extractAppScript(html) {
  const marker = '<script>\n(function () {';
  const start = html.indexOf(marker);
  if (start < 0) throw new Error('app script not found in dist');
  const bodyStart = html.indexOf('\n', start) + 1;
  const end = html.indexOf('</script>', bodyStart);
  return html.slice(bodyStart, end);
}

const FEED = {
  version: 2,
  generated_at: '2026-12-16T06:00:00.000Z',
  items: [1, 2, 3, 4].map((n) => ({
    id: 'it' + n, title: '테스트 글 ' + n, community: 'dc_silbe',
    views: 1000 + n, comments: 50 + n, published_at: '2026-12-16T05:00:00.000Z',
    capture_url: 'https://example.invalid/cap' + n + '.jpg',
    source_url: 'https://example.invalid/post' + n,
    thumbnail_url: '', first_line: '첫 줄 ' + n,
  })),
};

async function runAppCase(c) {
  const dom = makeDom();
  const localStorage = makeStorage();
  const sessionStorage = makeStorage({ [OPENED_KEY]: '3' });
  const toastEl = dom.document.getElementById('toast');
  let toastShows = 0;
  Object.defineProperty(toastEl, 'textContent', {
    get() { return this._text || ''; },
    set(v) { this._text = String(v); if (v) toastShows++; },
  });
  const sandbox = {
    console,
    window: null,
    document: dom.document,
    localStorage, sessionStorage,
    location: { search: '', href: 'http://127.0.0.1/index.html' },
    history: {
      pushState() {}, replaceState() {}, back() {},
      get scrollRestoration() { return 'manual'; },
      set scrollRestoration(v) {},
    },
    navigator: { userAgent: 'node-harness' },
    fetch: (url) => {
      if (String(url).includes('/api/config')) {
        return Promise.resolve({ ok: true, json: async () => ({ ads_enabled: c.adsEnabled }) });
      }
      if (String(url).includes('/api/feed')) {
        return Promise.resolve({ ok: true, json: async () => FEED });
      }
      return Promise.reject(new Error('unexpected fetch ' + url));
    },
    setTimeout, clearTimeout, setInterval, clearInterval,
    getComputedStyle: () => ({ visibility: 'visible', display: 'block', opacity: '1' }),
    scrollTo() {},
    addEventListener() {},
    removeEventListener() {},
    __appsInTossConstants: c.supported === false
      ? { isLoadFullScreenAdSupported: false, isShowFullScreenAdSupported: false }
      : { isLoadFullScreenAdSupported: true, isShowFullScreenAdSupported: true },
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(SHIM, sandbox, { filename: 'mock-toss-bridge.js' });
  const host = makeScriptedHost(sandbox, { loadOutcome: c.load, showOutcome: c.show });
  vm.runInContext(extractAppScript(DIST), sandbox, { filename: 'app-dist.js' });
  await sleep(120); // config + feed 로드, preloadAd
  const cards = dom.created.filter((el) => el.className === 'card');
  if (cards.length === 0) throw new Error('no feed cards rendered');
  cards[0].click(); // onTapItem -> openedCount 3이면 게이트
  await sleep(30);
  const gate = dom.document.getElementById('gate');
  if (c.adsEnabled && gate.hidden !== false) throw new Error('gate did not open');
  if (!c.adsEnabled) {
    return { host, toastShows, detailHidden: dom.document.getElementById('view-detail').hidden,
      opened: sessionStorage.getItem(OPENED_KEY),
      adResults: host.eventLogs.filter((e) => e.log_name === AD_LOG) };
  }
  dom.document.getElementById('gate-watch').click(); // runAd
  await sleep(120);
  return {
    host,
    toastShows,
    toastText: toastEl.textContent,
    detailHidden: dom.document.getElementById('view-detail').hidden,
    gateHidden: gate.hidden,
    opened: sessionStorage.getItem(OPENED_KEY),
    adResults: host.eventLogs.filter((e) => e.log_name === AD_LOG),
  };
}

async function partB() {
  if (!DIST) {
    console.log('B. skipped (MOCK_BRIDGE_DIST not set)');
    return;
  }
  console.log('B. app ad-gate branches (real dist script + mock bridge)');
  const cases = [
    { name: 'shown: load loaded + show shown',
      load: 'loaded', show: 'shown', adsEnabled: true,
      expect: { result: 'shown', toast: 0, opened: '4' } },
    { name: 'failed: load error envelope -> fail-open',
      load: 'failed', show: 'shown', adsEnabled: true,
      expect: { result: 'failed', toast: 1, opened: '3' } },
    { name: '1005: load code 1005 -> gate pass',
      load: '1005', show: 'shown', adsEnabled: true,
      expect: { result: '1005', toast: 0, opened: '4' } },
    { name: 'failed: show failedToShow -> fail-open',
      load: 'loaded', show: 'failed', adsEnabled: true,
      expect: { result: 'failed', toast: 1, opened: '3' } },
    { name: '1005: show code 1005 -> gate pass',
      load: 'loaded', show: '1005', adsEnabled: true,
      expect: { result: '1005', toast: 0, opened: '4' } },
    { name: 'unsupported: constants false -> no bridge calls',
      load: 'loaded', show: 'shown', adsEnabled: true, supported: false,
      expect: { result: 'unsupported', toast: 1, opened: '3' } },
    { name: 'ads off: no gate, detail directly',
      load: 'loaded', show: 'shown', adsEnabled: false,
      expect: { result: null, toast: 0, opened: '4' } },
  ];
  for (const c of cases) {
    const r = await runAppCase(c);
    const prefix = c.name;
    if (c.expect.result === null) {
      check(prefix + ' — detail opens without gate',
        r.detailHidden === false && r.adResults.length === 0 && r.opened === '4',
        JSON.stringify({ detailHidden: r.detailHidden, adResults: r.adResults.length, opened: r.opened }));
      continue;
    }
    check(prefix + ' — ad_result=' + c.expect.result,
      r.adResults.length === 1 && r.adResults[0].params.result === c.expect.result,
      JSON.stringify(r.adResults.map((e) => e.params)));
    check(prefix + ' — toast shown ' + c.expect.toast + ' time(s)',
      r.toastShows === c.expect.toast, `toastShows=${r.toastShows} text=${r.toastText}`);
    check(prefix + ' — detail visible (fail-open / pass)',
      r.detailHidden === false && r.gateHidden === true,
      `detailHidden=${r.detailHidden} gateHidden=${r.gateHidden}`);
    check(prefix + ' — opened count ' + c.expect.opened,
      r.opened === c.expect.opened, `opened=${r.opened}`);
    if (c.supported === false) {
      const adCalls = r.host.calls.filter((x) =>
        x.method === '__subscribeAppEvent'
        && ['loadFullScreenAd', 'showFullScreenAd'].includes(x.args?.[0]?.method));
      check(prefix + ' — zero ad bridge calls', adCalls.length === 0, `calls=${adCalls.length}`);
    }
  }
}

async function partC() {
  console.log('C. eventLog cap 500 eviction (BridgeRouter mirror)');
  const sandbox = {
    console,
    window: null,
    ReactNativeWebView: { postMessage: () => {} },
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(SHIM, sandbox, { filename: 'mock-toss-bridge.js' });
  const host = makeScriptedHost(sandbox, { loadOutcome: 'loaded', showOutcome: 'shown' });
  for (let i = 0; i <= 500; i++) {
    await sandbox.tossBridgeCall('eventLog',
      [{ log_name: 'evict', log_type: 'event', params: { i } }]);
  }
  const idx = host.eventLogs.map((e) => e.params.i);
  check('501 eventLogs -> 500 kept', host.eventLogs.length === 500,
    `len=${host.eventLogs.length}`);
  check('oldest (i=0) evicted', idx[0] === 1, `first=${idx[0]}`);
  check('newest (i=500) kept, order kept',
    idx[499] === 500 && idx.every((v, k) => v === k + 1), `last=${idx[499]}`);
}

await partA();
await partB();
await partC();
if (failures) {
  console.error(`MOCK BRIDGE FAIL (${failures} failure(s))`);
  process.exit(1);
}
console.log('MOCK BRIDGE OK');
