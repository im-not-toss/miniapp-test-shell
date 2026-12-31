// 공용 CDP 헬퍼 — verify-device.mjs와 같은 연결 방식을 쓴다.
import { execFileSync } from 'node:child_process';
const ADB = process.env.ADB || 'adb';
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export function adb(serial, ...args) {
  return execFileSync(ADB, ['-s', serial, ...args], { encoding: 'utf8', timeout: 30000 }).trim();
}
export async function connectCdp(serial, port, urlMatch) {
  const pid = adb(serial, 'shell', 'pidof', 'dev.miniappshell');
  adb(serial, 'forward', `tcp:${port}`, `localabstract:webview_devtools_remote_${pid}`);
  let targets = [];
  for (let i = 0; i < 20; i++) {
    try {
      const res = await fetch(`http://127.0.0.1:${port}/json/list`);
      targets = await res.json();
      if (targets.some((t) => t.type === 'page')) break;
    } catch {}
    await sleep(500);
  }
  const page = targets.find((t) => t.type === 'page' && (!urlMatch || (t.url || '').includes(urlMatch)))
    || targets.find((t) => t.type === 'page');
  if (!page) throw new Error('no page target: ' + JSON.stringify(targets.map(t => t.url)));
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  // 무제한 대기를 막는다: 열리지 않으면 15초 뒤 실패로 끝낸다.
  await new Promise((res, rej) => {
    const timer = setTimeout(() => rej(new Error('cdp websocket open timed out')), 15000);
    ws.onopen = () => { clearTimeout(timer); res(); };
    ws.onerror = (e) => { clearTimeout(timer); rej(e); };
  });
  let seq = 0;
  const pending = new Map();
  const events = [];
  // send() 타임아웃: 응답이 안 오면 30초 뒤 거부한다 (evaluate의
  // 크롬 쪽 20초 타임아웃보다 여유를 둔다). 소켓이 죽으면 onclose가
  // 남은 pending을 전부 거부한다 — 무제한 대기를 막는다.
  const SEND_TIMEOUT_MS = 30000;
  ws.onmessage = (m) => {
    const msg = JSON.parse(m.data);
    if (msg.id && pending.has(msg.id)) {
      const p = pending.get(msg.id);
      pending.delete(msg.id);
      clearTimeout(p.timer);
      p.resolve(msg);
    }
    else if (msg.method) events.push(msg);
  };
  ws.onclose = () => {
    for (const p of pending.values()) {
      clearTimeout(p.timer);
      p.reject(new Error('cdp websocket closed'));
    }
    pending.clear();
  };
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++seq;
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(new Error('cdp send timed out: ' + method));
    }, SEND_TIMEOUT_MS);
    pending.set(id, { resolve, reject, timer });
    ws.send(JSON.stringify({ id, method, params }));
  });
  const evaluate = async (expr) => {
    const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true, timeout: 20000 });
    if (r.result?.exceptionDetails) {
      throw new Error('eval failed: ' + JSON.stringify(r.result.exceptionDetails).slice(0, 300));
    }
    return r.result?.result?.value;
  };
  return { ws, send, evaluate, events, page };
}
export async function launchBundle(serial, aitPath) {
  try { adb(serial, 'shell', 'input', 'keyevent', '224'); } catch {}
  await sleep(500);
  try { adb(serial, 'shell', 'am', 'force-stop', 'dev.miniappshell'); } catch {}
  await sleep(400);
  adb(serial, 'shell', 'am', 'start', '-n', 'dev.miniappshell/.MainActivity', '--es', 'aitPath', aitPath);
  await sleep(3000);
}
