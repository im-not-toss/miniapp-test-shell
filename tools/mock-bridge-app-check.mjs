#!/usr/bin/env node
// mock-bridge-app-check.mjs — 모의 tossBridge 실기기 검증.
// 대상 앱 번들을 셸에서 돌려 S4/S5 로직 경로를 결과 시나리오별로 대조한다.
// 각 케이스: 프로필 주입 → eventLog 비우기 → 번들 푸시 → opened 횟수 0으로
// 되돌리기 → 카드 4회 탭(1~3회차는 상세 열기, 4회차에 게이트) →
// 광고 시청 버튼 탭 → ad_result eventLog + 토스트 + 상세 노출 + opened 횟수를 대조한다.
// 게이트는 opened 횟수가 탭 시점에 3의 배수일 때 열리므로(3회 열람 뒤 4번째 탭),
// 0부터 시작해야 4번째 탭에서 게이트가 열린다. sessionStorage는 번들 재푸시에도
// 유지되므로 케이스마다 0으로 되돌리고 새로고침한다.
// 마지막에 eventlog-eviction 케이스: eventLog 501건을 보내 상한 500건에서
// 오래된 1건(i=0)이 버려지고 최신 500건(i=1..500)이 순서대로 남는지 대조한다.
//
// 사용:
//   node tools/mock-bridge-app-check.mjs --ait <번들 경로> [--device <adb 주소>]
// 대상 앱의 sessionStorage 키·eventLog 이름이 기본값과 다르면
// MOCK_BRIDGE_OPENED_KEY, MOCK_BRIDGE_AD_LOG 환경변수로 지정한다.
// 성공하면 "MOCK BRIDGE APP OK (n/n)"를 찍고 0으로 끝나고,
// 실패하면 실패 케이스를 찍고 1로 끝난다. 실패해도 프로필은 기본값으로 되돌린다.

import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// adb 위치: ADB 환경변수 우선, 없으면 PATH의 adb를 쓴다.
if (!process.env.ADB) process.env.ADB = 'adb';

const { connectCdp, sleep } = await import('./cdp-lib.mjs');

const execFileAsync = promisify(execFile);
const { execFileSync } = await import('node:child_process');
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const SHELLCTL = path.join(ROOT, 'tools/shellctl.mjs');

const argv = process.argv.slice(2);
const opt = (name, def) => {
  const i = argv.indexOf(name);
  return i >= 0 && argv[i + 1] ? argv[i + 1] : def;
};
const DEVICE = opt('--device', '127.0.0.1:15672');
const AIT = opt('--ait', process.env.MOCK_BRIDGE_AIT || '');
const OPENED_KEY = process.env.MOCK_BRIDGE_OPENED_KEY || 'example:opened';
const AD_LOG = process.env.MOCK_BRIDGE_AD_LOG || 'example_ad_result';
if (!AIT) { console.error('usage: --ait <bundle path> (or MOCK_BRIDGE_AIT)'); process.exit(2); }
const CDP_PORT = 19002;

if (!fs.existsSync(AIT)) { console.error('ait not found: ' + AIT); process.exit(2); }

async function shellctl(...args) {
  const { stdout } = await execFileAsync('node',
    [SHELLCTL, ...args, '--device', DEVICE],
    { timeout: 120000, env: process.env });
  return JSON.parse(stdout);
}

// 셸 앱이 떠 있고 MCP가 응답하는 상태로 만든다. 설치 직후나 크래시 뒤에는
// 앱이 안 떠 있어 MCP 호출이 socket hang up으로 실패하므로, 케이스마다 먼저 부른다.
async function ensureRunning() {
  try { execFileSync(process.env.ADB, ['-s', DEVICE, 'shell', 'input', 'keyevent', '224']); } catch {}
  execFileSync(process.env.ADB, ['-s', DEVICE, 'shell', 'am', 'start',
    '-n', 'dev.miniappshell/.MainActivity']);
  await sleep(3000);
  for (let i = 0; i < 15; i++) {
    try { await shellctl('status'); return; }
    catch { await sleep(1000); }
  }
  throw new Error('shell app did not come up (MCP unreachable)');
}

let failures = 0;
function check(name, cond, detail = '') {
  if (cond) console.log('  ok ' + name);
  else { failures++; console.error('  FAIL ' + name + (detail ? ' — ' + detail : '')); }
}

async function waitFor(evalFn, pred, label, timeoutMs = 30000) {
  const t0 = Date.now();
  for (;;) {
    let v;
    try { v = await evalFn(); } catch { v = undefined; }
    if (pred(v)) return v;
    if (Date.now() - t0 > timeoutMs) throw new Error('timeout waiting for ' + label);
    await sleep(500);
  }
}

const CASES = [
  { name: 'shown', patch: ['adLoadOutcome=loaded', 'adShowOutcome=shown',
      'adLoadSupported=true', 'adShowSupported=true'],
    expect: { result: 'shown', toast: 0, opened: '4' } },
  { name: 'load-failed', patch: ['adLoadOutcome=failed', 'adShowOutcome=shown',
      'adLoadSupported=true', 'adShowSupported=true'],
    expect: { result: 'failed', toast: 1, opened: '3' } },
  { name: 'load-1005', patch: ['adLoadOutcome=1005', 'adShowOutcome=shown',
      'adLoadSupported=true', 'adShowSupported=true'],
    expect: { result: '1005', toast: 0, opened: '4' } },
  { name: 'show-failed', patch: ['adLoadOutcome=loaded', 'adShowOutcome=failed',
      'adLoadSupported=true', 'adShowSupported=true'],
    expect: { result: 'failed', toast: 1, opened: '3' } },
  { name: 'show-1005', patch: ['adLoadOutcome=loaded', 'adShowOutcome=1005',
      'adLoadSupported=true', 'adShowSupported=true'],
    expect: { result: '1005', toast: 0, opened: '4' } },
  { name: 'unsupported', patch: ['adLoadOutcome=loaded', 'adShowOutcome=shown',
      'adLoadSupported=false', 'adShowSupported=false'],
    expect: { result: 'unsupported', toast: 1, opened: '3' } },
];

async function runCase(c) {
  console.log('case: ' + c.name);
  await ensureRunning();
  await shellctl('profile-set', ...c.patch);
  await shellctl('event-log-clear');
  // 번들은 MCP push로 기기에 올려 바로 실행한다 (launchBundle의 aitPath는
  // 기기 내 경로라 호스트 경로를 넘기면 번들이 안 뜬다).
  await shellctl('push', AIT);
  // 번들 로드 완료를 기다렸다가 CDP를 붙인다 (홈 화면에 붙는 것을 막는다).
  for (let i = 0; i < 30; i++) {
    const st = await shellctl('status');
    if (st.bundleLoaded) break;
    if (i === 29) throw new Error('bundle did not load (status.bundleLoaded=false)');
    await sleep(1000);
  }
  const { ws: ws1, evaluate: eval1 } = await connectCdp(DEVICE, CDP_PORT, 'index.html');
  let ws = ws1;
  let evaluate = eval1;
  try {
    // 모의 브릿지 주입 확인 (실웹뷰)
    const mock = await evaluate(`({ mock: window.__shellMockBridge === true,
      tossBridge: typeof window.tossBridge, tossBridgeCall: typeof window.tossBridgeCall,
      loadSupported: window.__appsInTossConstants && window.__appsInTossConstants.isLoadFullScreenAdSupported,
      showSupported: window.__appsInTossConstants && window.__appsInTossConstants.isShowFullScreenAdSupported })`);
    check(c.name + ' — mock bridge injected in WebView',
      mock && mock.mock === true && mock.tossBridge === 'function' && mock.tossBridgeCall === 'function',
      JSON.stringify(mock));
    if (c.name === 'unsupported') {
      check(c.name + ' — constants false', mock.loadSupported === false && mock.showSupported === false,
        JSON.stringify(mock));
    }
    // opened 횟수를 0으로 되돌린다. 앱은 부팅 때 sessionStorage를 한 번만 읽어
    // 메모리에 두므로, 값을 바꾼 뒤 페이지를 새로고침해 다시 읽게 한다.
    await evaluate(`sessionStorage.setItem(${JSON.stringify(OPENED_KEY)}, '0');
      setTimeout(function () { location.reload(); }, 300);`);
    await sleep(2500);
    try { ws.close(); } catch {}
    ({ ws, evaluate } = await connectCdp(DEVICE, CDP_PORT, 'index.html'));
    // 피드 렌더 대기
    await waitFor(
      () => evaluate(`document.querySelectorAll('.card').length`),
      (n) => n > 0, 'feed cards');
    // 카드 4회 탭: 1~3회차는 상세 열기(opened 0→1→2→3), 4회차에 게이트
    for (let i = 0; i < 4; i++) {
      await evaluate(`document.querySelectorAll('.card')[0].click()`);
      await sleep(900);
      if (i < 3) {
        await evaluate(`history.back()`);
        await sleep(600);
      }
    }
    const gateOpen = await evaluate(`!document.getElementById('gate').hidden`);
    check(c.name + ' — gate opens on 4th tap', gateOpen === true, `gateOpen=${gateOpen}`);
    await evaluate(`document.getElementById('gate-watch').click()`);
    await sleep(3500);
    const state = await evaluate(`({ toast: document.getElementById('toast').textContent,
      toastHidden: document.getElementById('toast').hidden,
      detailHidden: document.getElementById('view-detail').hidden,
      gateHidden: document.getElementById('gate').hidden,
      opened: sessionStorage.getItem(${JSON.stringify(OPENED_KEY)}) })`);
    const logs = await shellctl('event-log', '--name', AD_LOG);
    const results = (logs.events || []).map((e) => e.params && e.params.result);
    check(c.name + ` — ad_result=${c.expect.result}`,
      results.length === 1 && results[0] === c.expect.result, JSON.stringify(results));
    check(c.name + ` — toast shown ${c.expect.toast} time(s)`,
      c.expect.toast === 0 ? state.toast === '' : state.toast.length > 0,
      `toast=${JSON.stringify(state.toast)}`);
    check(c.name + ' — detail visible, gate closed',
      state.detailHidden === false && state.gateHidden === true, JSON.stringify(state));
    check(c.name + ` — opened count ${c.expect.opened}`,
      state.opened === c.expect.opened, `opened=${state.opened}`);
  } finally {
    try { ws.close(); } catch {}
  }
}

async function runEviction() {
  console.log('case: eventlog-eviction');
  await ensureRunning();
  await shellctl('event-log-clear');
  await shellctl('push', AIT);
  for (let i = 0; i < 30; i++) {
    const st = await shellctl('status');
    if (st.bundleLoaded) break;
    if (i === 29) throw new Error('bundle did not load (status.bundleLoaded=false)');
    await sleep(1000);
  }
  const { ws, evaluate } = await connectCdp(DEVICE, CDP_PORT, 'index.html');
  try {
    const mock = await evaluate(`window.__shellMockBridge === true`);
    check('eventlog-eviction — mock bridge injected in WebView', mock === true,
      `mock=${mock}`);
    // 501건 eventLog를 10건씩 끊어 순차 await로 보낸다.
    // 실측(테스트 기기): eventLog 왕복이 건당 약 0.4~0.9초라
    // 100건 병렬은 브릿지 경합으로 30초를 넘겨 타임아웃된다.
    // 10건씩 순차면 청크당 약 4~9초로 evaluate 20초·send 30초 안에 든다.
    // 51회 evaluate로 약 4~5분 걸린다.
    for (let base = 0; base <= 500; base += 10) {
      const end = Math.min(base + 10, 501);
      await evaluate(`(async () => {
        for (let i = ${base}; i < ${end}; i++) {
          await window.tossBridgeCall('eventLog',
            [{ log_name: 'evict-test', log_type: 'event', params: { i } }]);
        }
        return 'done';
      })()`);
    }
    const logs = await shellctl('event-log', '--name', 'evict-test');
    const events = logs.events || [];
    const idx = events.map((e) => e.params && e.params.i);
    check('eventlog-eviction — 500 records kept', events.length === 500,
      `len=${events.length}`);
    check('eventlog-eviction — oldest (i=0) evicted', idx[0] === 1, `first=${idx[0]}`);
    check('eventlog-eviction — newest (i=500) kept, order kept',
      idx[499] === 500 && idx.every((v, k) => v === k + 1), `last=${idx[499]}`);
  } finally {
    try { ws.close(); } catch {}
  }
}

try {
  for (const c of CASES) {
    try { await runCase(c); }
    catch (e) { failures++; console.error(`  FAIL ${c.name} — ${e.message}`); }
  }
  try { await runEviction(); }
  catch (e) { failures++; console.error(`  FAIL eventlog-eviction — ${e.message}`); }
} finally {
  // 프로필을 기본값으로 되돌린다 (다음 실행·수동 테스트 오염 방지).
  try {
    await ensureRunning();
    await shellctl('profile-set', 'adLoadOutcome=loaded', 'adShowOutcome=shown',
      'adLoadSupported=true', 'adShowSupported=true');
    await shellctl('event-log-clear');
    console.log('profile reset to defaults');
  } catch (e) { console.error('profile reset failed: ' + e.message); }
}

if (failures) {
  console.error(`MOCK BRIDGE APP FAIL (${failures} failure(s))`);
  process.exit(1);
}
console.log(`MOCK BRIDGE APP OK (${CASES.length + 1}/${CASES.length + 1} cases)`);
