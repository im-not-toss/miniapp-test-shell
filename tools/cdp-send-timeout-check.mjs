#!/usr/bin/env node
// cdp-send-timeout-check.mjs — cdp-lib.mjs send() 타임아웃·onclose 검증 (실기기 없이).
// 가짜 adb + 로컬 HTTP(/json/list) + 최소 WebSocket 서버를 띄워 connectCdp를
// 실제 모듈 그대로 돌린다. adb는 PATH 맨 앞에 둔 가짜 스크립트로 대신한다.
// 검증:
//  A. 응답이 안 오면 send()가 30초 뒤 'cdp send timed out'으로 거부된다.
//  B. 소켓이 닫히면 남은 pending이 즉시 'cdp websocket closed'로 거부된다.
//  C. 응답이 오면 send()가 그대로 resolve된다 (리팩터 회귀 방지).
//
// 사용: node tools/cdp-send-timeout-check.mjs
// 성공하면 "CDP SEND TIMEOUT OK"를 찍고 0으로 끝나고,
// 실패하면 첫 실패를 stderr에 찍고 1로 끝난다.

import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import http from 'node:http';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

// 가짜 adb: pidof는 가짜 pid, forward는 성공만 한다.
const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'cdp-test-'));
fs.writeFileSync(path.join(tmpDir, 'adb'), '#!/bin/sh\n'
  + 'if [ "$3" = "shell" ]; then echo 1234; exit 0; fi\n'
  + 'exit 0\n');
fs.chmodSync(path.join(tmpDir, 'adb'), 0o755);
process.env.PATH = `${tmpDir}:${process.env.PATH}`;

const { connectCdp, sleep } = await import('./cdp-lib.mjs');

let failures = 0;
function check(name, cond, detail = '') {
  if (cond) console.log('  ok ' + name);
  else { failures++; console.error('  FAIL ' + name + (detail ? ' — ' + detail : '')); }
}

// 최소 WebSocket 서버: upgrade 수락, 클라이언트 텍스트 프레임 파싱,
// respond 콜백이 정한 대로 답하거나(없으면 무응답) 소켓을 끊는다.
function startWsServer(port, onMessage) {
  const sockets = new Set();
  const server = http.createServer((req, res) => {
    if (req.url === '/json/list') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify([{ type: 'page', url: 'http://127.0.0.1/index.html',
        webSocketDebuggerUrl: `ws://127.0.0.1:${port}/devtools/page/1` }]));
      return;
    }
    res.writeHead(404);
    res.end();
  });
  server.on('upgrade', (req, socket) => {
    const key = req.headers['sec-websocket-key'] || '';
    const accept = crypto.createHash('sha1')
      .update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
    socket.write('HTTP/1.1 101 Switching Protocols\r\n'
      + 'Upgrade: websocket\r\nConnection: Upgrade\r\n'
      + `Sec-WebSocket-Accept: ${accept}\r\n\r\n`);
    sockets.add(socket);
    let buf = Buffer.alloc(0);
    socket.on('data', (chunk) => {
      buf = Buffer.concat([buf, chunk]);
      for (;;) {
        if (buf.length < 2) return;
        const opcode = buf[0] & 0x0f;
        const len0 = buf[1] & 0x7f;
        let off = 2;
        let len = len0;
        if (len0 === 126) {
          if (buf.length < 4) return;
          len = buf.readUInt16BE(2);
          off = 4;
        } else if (len0 === 127) {
          if (buf.length < 10) return;
          len = Number(buf.readBigUInt64BE(2));
          off = 10;
        }
        if (buf.length < off + 4 + len) return;
        const mask = buf.subarray(off, off + 4);
        const payload = buf.subarray(off + 4, off + 4 + len);
        buf = buf.subarray(off + 4 + len);
        // 텍스트 프레임만 처리한다. close 프레임에는 close로 답하고
        // 소켓을 닫는다 (안 그러면 클라이언트가 CLOSING에 머문다).
        if (opcode === 8) {
          socket.write(Buffer.from([0x88, 0x00]));
          socket.end();
          continue;
        }
        if (opcode !== 1) continue;
        const text = Buffer.from(payload.map((b, i) => b ^ mask[i % 4])).toString('utf8');
        onMessage(socket, JSON.parse(text));
      }
    });
    socket.on('close', () => sockets.delete(socket));
    socket.on('error', () => sockets.delete(socket));
  });
  return { server, sockets,
    sendText(socket, obj) {
      const payload = Buffer.from(JSON.stringify(obj), 'utf8');
      const header = payload.length < 126
        ? Buffer.from([0x81, payload.length])
        : Buffer.from([0x81, 126, (payload.length >> 8) & 0xff, payload.length & 0xff]);
      socket.write(Buffer.concat([header, payload]));
    } };
}

const PORT = 19099;
let mode = 'silent'; // silent | respond | (close는 소켓 직접 파괴)
const ws = startWsServer(PORT, (socket, msg) => {
  if (mode === 'respond') {
    ws.sendText(socket, { id: msg.id, result: { result: { type: 'number', value: 2 } } });
  }
  // silent: 응답 안 함 — send 타임아웃을 타게 한다.
});
await new Promise((r) => ws.server.listen(PORT, '127.0.0.1', r));

try {
  // A. 무응답 → 30초 타임아웃 거부
  mode = 'silent';
  const connA = await connectCdp('fake-device', PORT, 'index.html');
  const t0 = Date.now();
  let errA = null;
  try { await connA.send('Runtime.evaluate', { expression: '1+1' }); }
  catch (e) { errA = e; }
  const elapsedA = Date.now() - t0;
  check('A. no response -> send rejects after ~30s',
    errA && /timed out/.test(errA.message) && elapsedA >= 29000 && elapsedA < 40000,
    `err=${errA && errA.message} elapsed=${elapsedA}ms`);
  try { connA.ws.close(); } catch {}

  // B. 소켓 종료 → pending 즉시 거부
  mode = 'silent';
  const connB = await connectCdp('fake-device', PORT, 'index.html');
  const t1 = Date.now();
  const pB = connB.send('Runtime.evaluate', { expression: '1+1' });
  await sleep(500);
  for (const s of [...ws.sockets]) s.destroy();
  let errB = null;
  try { await pB; } catch (e) { errB = e; }
  const elapsedB = Date.now() - t1;
  check('B. socket close -> pending rejects immediately',
    errB && /closed/.test(errB.message) && elapsedB < 10000,
    `err=${errB && errB.message} elapsed=${elapsedB}ms`);
  try { connB.ws.close(); } catch {}

  // C. 응답 → resolve (리팩터 회귀 방지)
  mode = 'respond';
  const connC = await connectCdp('fake-device', PORT, 'index.html');
  const rC = await connC.send('Runtime.evaluate', { expression: '1+1' });
  check('C. response -> send resolves',
    rC && rC.result && rC.result.result && rC.result.result.value === 2,
    JSON.stringify(rC));
  const vC = await connC.evaluate('1+1');
  check('C. evaluate still works through send', vC === 2, `v=${vC}`);
  try { connC.ws.close(); } catch {}
} finally {
  for (const s of [...ws.sockets]) s.destroy();
  ws.server.close();
  fs.rmSync(tmpDir, { recursive: true, force: true });
}

if (failures) {
  console.error(`CDP SEND TIMEOUT FAIL (${failures} failure(s))`);
  process.exit(1);
}
console.log('CDP SEND TIMEOUT OK');
