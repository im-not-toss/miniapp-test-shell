// 미니앱 테스트 셸 실기기 검증 — CDP(WebView DevTools)로 프로브 덤프와
// 브릿지 왕복을 확인한다. 사용법: node verify-device.mjs <adbSerial> <label> <cdpPort>
// 예: node verify-device.mjs <adb-serial> mydevice 9311
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

const ADB = process.env.ADB || 'adb';
const [serial, label, port] = process.argv.slice(2);
if (!serial || !label || !port) {
  console.error('usage: node verify-device.mjs <serial> <label> <port>');
  process.exit(2);
}
// Run evidence is local only: .artifacts/ is git-ignored (see .gitignore) and
// the scrub gate refuses it if it is ever added by force.
const outDir = new URL('../.artifacts/', import.meta.url).pathname;
mkdirSync(outDir, { recursive: true });

function adb(...args) {
  return execFileSync(ADB, ['-s', serial, ...args], { encoding: 'utf8', timeout: 30000 }).trim();
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// 기기 깨우기 (테스트 기기 전용 동작)
try { adb('shell', 'input', 'keyevent', '224'); } catch {}
await sleep(600);

try { adb('shell', 'am', 'force-stop', 'dev.miniappshell'); } catch {}
await sleep(400);
adb('shell', 'am', 'start', '-n', 'dev.miniappshell/.MainActivity', '--es', 'autoload', 'probe');
await sleep(2500);

const pid = adb('shell', 'pidof', 'dev.miniappshell');
adb('forward', `tcp:${port}`, `localabstract:webview_devtools_remote_${pid}`);

const targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page = targets.find((t) => t.type === 'page');
if (!page) throw new Error('no page target: ' + JSON.stringify(targets).slice(0, 300));

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
let seq = 0;
const pending = new Map();
ws.onmessage = (ev) => {
  const msg = JSON.parse(ev.data);
  if (msg.id && pending.has(msg.id)) {
    pending.get(msg.id)(msg);
    pending.delete(msg.id);
  }
};
function send(method, params = {}) {
  const id = ++seq;
  return new Promise((res) => { pending.set(id, res); ws.send(JSON.stringify({ id, method, params })); });
}
async function evalJs(expression, awaitPromise = false) {
  const r = await send('Runtime.evaluate', {
    expression, awaitPromise, returnByValue: true, timeout: 15000,
  });
  const result = r.result && r.result.result;
  if (result && result.exceptionDetails) {
    return { __error: JSON.stringify(result.exceptionDetails).slice(0, 400) };
  }
  return result ? result.value : undefined;
}

await send('Runtime.enable');
await sleep(1000);

const report = { label, serial, at: new Date().toISOString(), checks: {} };

// 1) 호스트 주입 표면 존재
report.checks.injection = await evalJs(`JSON.stringify({
  rnv: typeof window.ReactNativeWebView,
  rnvPost: !!(window.ReactNativeWebView && window.ReactNativeWebView.postMessage),
  constants: typeof window.__appsInTossConstants,
  deploymentId: window.__appsInTossConstants && window.__appsInTossConstants.deploymentId,
  env: window.__appsInTossConstants && window.__appsInTossConstants.operationalEnvironment,
  globals: window.__appsInTossConstants && window.__appsInTossConstants.appsInTossGlobals,
  ads: !!(window.__appsInToss && window.__appsInToss.ads),
  adsInitSupported: !!(window.__appsInToss && window.__appsInToss.ads
    && window.__appsInToss.ads.initialize.isSupported
    && window.__appsInToss.ads.initialize.isSupported())
})`);
report.checks.injection = JSON.parse(report.checks.injection);

// 2) 프로브 덤프 수집 (완료까지 폴링)
let dumpText = '';
for (let i = 0; i < 20; i++) {
  const done = await evalJs(`!!(window.R && window.R.collectedAt)`);
  const status = await evalJs(`(document.getElementById('status')||{}).textContent || ''`);
  report.checks.probeStatus = status;
  if (done) {
    dumpText = await evalJs(`document.getElementById('out').textContent`);
    break;
  }
  await sleep(1000);
}
if (dumpText) {
  const fname = `dump-shell-${label}-${new Date().toISOString().slice(0, 10).replaceAll('-', '')}.json`;
  writeFileSync(outDir + fname, dumpText);
  report.checks.dumpFile = fname;
  try {
    const dump = JSON.parse(dumpText);
    report.checks.dumpSections = Object.keys(dump);
    report.checks.dumpBridge = dump.bridge;
    report.checks.dumpNavigatorUA = dump.navigator && dump.navigator.userAgent;
    report.checks.dumpOrigin = dump.location && dump.location.origin;
  } catch (e) {
    report.checks.dumpParseError = String(e).slice(0, 200);
  }
} else {
  report.checks.dumpFile = null;
}

// 3) 브릿지 왕복 (앱들의 tossBridgeCall과 같은 배선)
await evalJs(`
window.__shellTest = (function () {
  var events = {};
  var emitter = {
    on: function (ev, cb) {
      (events[ev] = events[ev] || []).push(cb);
      return function () {};
    },
    emit: function (ev) {
      var a = Array.prototype.slice.call(arguments, 1);
      (events[ev] || []).slice().forEach(function (cb) { cb.apply(null, a); });
    }
  };
  var bridgeId = 'shelltest' + Date.now().toString(36);
  window.nativeEmitterMap = window.nativeEmitterMap || {};
  window.nativeEmitterMap[bridgeId] = emitter;
  if (!window.nativeEmitter) window.nativeEmitter = emitter;
  function call(method, args) {
    return new Promise(function (resolve, reject) {
      var eventId = Math.random().toString(36).slice(2) + Date.now().toString(36);
      var done = false;
      var t = setTimeout(function () { if (!done) { done = true; resolve('TIMEOUT'); } }, 5000);
      emitter.on(method + '-' + eventId, function (data, thr) {
        if (done) return;
        done = true;
        clearTimeout(t);
        if (thr) reject(new Error('bridge error')); else resolve(data);
      });
      window.ReactNativeWebView.postMessage(JSON.stringify({
        type: 'bridge', body: { method: method, eventId: eventId, args: args }, bridgeId: bridgeId
      }));
    });
  }
  return { call: call, emitter: emitter, bridgeId: bridgeId, events: [] };
})(); 'ready';
`);
report.checks.eventLog = await evalJs(
  `window.__shellTest.call('eventLog', [{ log_name: 'shell_verify', log_type: 'event', params: { from: 'verify-device' } }]).then(function (v) { return 'resolved:' + JSON.stringify(v); }).catch(function (e) { return 'rejected:' + e.message; });`,
  true);
report.checks.shareLink = await evalJs(
  `window.__shellTest.call('getTossShareLink', [{ url: 'intoss://daily-fortune', ogImageUrl: '' }]).then(function (v) { return 'resolved:' + JSON.stringify(v); }).catch(function (e) { return 'rejected:' + e.message; });`,
  true);
report.checks.networkStatus = await evalJs(
  `window.__shellTest.call('getNetworkStatus', []).then(function (v) { return 'resolved:' + JSON.stringify(v); }).catch(function (e) { return 'rejected:' + e.message; });`,
  true);

// 구독 이벤트: loadFullScreenAd → loaded
await evalJs(`
window.__shellTest.emitter.on('postMessage/appsInTossEvent', function (env) {
  window.__shellTest.events.push(env);
});
window.__shellTest.call('__subscribeAppEvent', [{ method: 'loadFullScreenAd', subscriptionId: 'verify-sub-1', params: { adGroupId: 'verify' } }]).then(function () { return 1; });
`);
await sleep(1800);
report.checks.adLoadedEvent = await evalJs(`JSON.stringify(window.__shellTest.events)`);

// 상수 정직성: iOS 전용 API 지원 상수는 false, safeAreaInsets는 숫자 4방향
report.checks.constants = await evalJs(`JSON.stringify({
  isGetDeclaredAgeRangeSupported:
    window.__appsInTossConstants.isGetDeclaredAgeRangeSupported,
  safeAreaInsets: window.__appsInTossConstants.safeAreaInsets
})`);
report.checks.constants = JSON.parse(report.checks.constants);

// trackViral 왕복 (기록은 get_event_log로 대조)
report.checks.trackViral = await evalJs(
  `window.__shellTest.call('trackViral', [{ eventName: 'shell_verify' }]).then(function (v) { return 'resolved:' + JSON.stringify(v); }).catch(function (e) { return 'rejected:' + e.message; });`,
  true);

// 구독 이벤트: showFullScreenAd → requested가 첫 이벤트여야 한다
const eventsBeforeShow = await evalJs(`window.__shellTest.events.length`);
await evalJs(`
window.__shellTest.call('__subscribeAppEvent', [{ method: 'showFullScreenAd', subscriptionId: 'verify-sub-2', params: { adGroupId: 'verify' } }]).then(function () { return 1; });
`);
await sleep(2800);
report.checks.adShowEvents = await evalJs(
  `JSON.stringify(window.__shellTest.events.slice(${eventsBeforeShow}).map(function (e) { return e.payload && e.payload.type; }))`);
report.checks.adShowEvents = JSON.parse(report.checks.adShowEvents);
report.checks.adShowRequestedFirst = report.checks.adShowEvents[0] === 'requested';

// 4) closeView 왕복 (마지막 — 페이지가 셸 홈으로 바뀐다)
report.checks.closeView = await evalJs(
  `window.__shellTest.call('closeView', []).then(function (v) { return 'resolved:' + JSON.stringify(v); }).catch(function (e) { return 'rejected:' + e.message; });`,
  true);
await sleep(1200);
report.checks.afterCloseUrl = await evalJs(`location.href`);

writeFileSync(outDir + `verify-${label}.json`, JSON.stringify(report, null, 2));
console.log(JSON.stringify(report, null, 2));
ws.close();
try { adb('forward', '--remove', `tcp:${port}`); } catch {}
