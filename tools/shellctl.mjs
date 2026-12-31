#!/usr/bin/env node
// shellctl - thin CLI wrapper over the miniapp test shell's embedded MCP server.
// No external dependencies; Node.js built-ins only.
//
// The control plane of the shell is MCP (Streamable HTTP) on the device:
//   POST http://<device>:8977/mcp   (JSON-RPC, header `X-Shell-Token: <token>`)
// Tools: push_bundle, run_bundle, get_status, get_bridge_log, get_probe_dump,
//        run_test_cases, get_event_log, clear_event_log, clear_web_data, set_profile,
//        console_auth_start, console_auth_status,
//        console_auth_clear, console_call, telemetry_status, telemetry_set_enabled,
//        get_rankings, push_kimchi_report.
// This CLI maps subcommands onto those tools 1:1 and prints the tool result
// JSON on stdout; exit code 0 = success, 1 = failure (error JSON on stderr).

import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const execFileAsync = promisify(execFile);

const DEVICE_PORT = 8977;
const DEFAULT_FORWARD_PORT = 18977;
const PACKAGE_NAME = 'dev.miniappshell';

const HELP = `Usage: shellctl <command> [arguments] [options]

Thin CLI wrapper over the shell's embedded MCP server (device port ${DEVICE_PORT}).

Commands:
  push <file.ait>        Send a .ait bundle to the shell (loads and runs immediately)
  watch <dir>            Watch a directory; push the newest/changed .ait automatically (debounce 500ms)
  status                 Shell status (MCP get_status)
  log [--tail N]         Bridge call log (MCP get_bridge_log)
  event-log [--tail N] [--name <log_name>]
                         In-memory eventLog records (MCP get_event_log)
  event-log-clear        Clear in-memory eventLog records (MCP clear_event_log)
  profile-set <k=v ...>  Ad-mock profile patch (MCP set_profile).
                         Keys: adLoadOutcome=loaded|failed|1005,
                         adShowOutcome=shown|failed|1005,
                         adLoadSupported/adShowSupported=true|false,
                         adLoadDelayMs/adShowDurationMs=<ms>, adReward=true|false,
                         rankingServerUrl=<url>, rankingAppSignature=<sha256>,
                         apiProxyBase=<url> (relative-path API proxy target; empty disables)
  rankings [--surface top100]
                         Current mini-app rankings (MCP get_rankings): pinned apps
                         plus the TOP list, with captured_at; stale=true when offline
  kimchi-push <report.json>
                         Send a host-made kimchi-test report JSON to the shell
                         (MCP push_kimchi_report); shown in the console 김치 tab
  probe                  Probe dump: device, WebView, screen, safe-area insets (MCP get_probe_dump)
  cases [name ...]       Run built-in test cases on the shell (MCP run_test_cases)
  run [--path <path>]    Run a bundle already on the device (no --path re-runs the last bundle)
  clear                  Clear WebView cache/localStorage/cookies (MCP clear_web_data);
                         run before a bundle for cold-state (first-run) verification
  assert [options]       Data assertions against the running page via CDP (needs --device).
                         At least one assertion is required; exit 1 when any fails.
                           --selector <css> --min-count <n>   element count >= n (default 1)
                           --video                            a <video> has readyState>=2 and currentTime>0
                           --present-text <text>              page text contains text
                           --absent-text <text>               page text does not contain text
                           --timeout-ms <n>                   poll until pass or timeout (default 10000)
                           --wait-ms <n>                      alias budget for --video polling
                           --cdp-port <port>                  local CDP forward port (default 19222)
  console status         Console MCP (ait-console) authorization status
  console start          Start console OAuth in the shell app (opens the authorize page)
  console clear          Disconnect the console authorization (deletes stored tokens)
  console call <tool> [json-args]
                         Call an ait-console tool through the shell (upload, test push,
                         review request, metrics; final release is web-console only)
  telemetry status       Anonymous usage-metrics state (enabled, endpoint, queued counts)
  telemetry on           Enable anonymous usage metrics
  telemetry off          Disable anonymous usage metrics (stops sending, clears the local queue)
  help, --help, -h       Show this help

Connection options (all commands):
  --device <adb-serial>  Connect via adb: sets up 'adb forward tcp:<port> tcp:${DEVICE_PORT}',
                         reads the token from the shell profile via run-as, and
                         removes the forward when done
  --host <ip>            Connect directly to http://<host>:${DEVICE_PORT} (requires --token)
  --token <t>            Control token (required with --host; optional override with --device)
  --port <port>          Local adb forward port (default: ${DEFAULT_FORWARD_PORT})

Environment:
  ADB                    Path to the adb executable (default: 'adb' from PATH)

Output:
  On success the tool result JSON is printed on stdout, exit code 0.
  On failure an error JSON object {"ok":false,"error":"..."} goes to stderr, exit code 1.
  In watch mode, event logs go to stderr and the process runs until Ctrl+C.
`;

class ShellError extends Error {}

function fail(message) {
  throw new ShellError(message);
}

function printErrorAndExit(error) {
  const message = error instanceof Error ? error.message : String(error);
  process.stderr.write(JSON.stringify({ ok: false, error: message }) + '\n');
  process.exit(1);
}

function printJson(value) {
  process.stdout.write(JSON.stringify(value) + '\n');
}

// ---------- argument parsing ----------

const VALUE_OPTIONS = new Set(['device', 'host', 'token', 'port', 'tail', 'path', 'name', 'surface',
  'selector', 'min-count', 'absent-text', 'present-text', 'timeout-ms', 'wait-ms', 'cdp-port']);
const FLAG_OPTIONS = new Set(['video']);

function parseArgs(argv) {
  const positional = [];
  const opts = {};
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg.startsWith('--')) {
      const eq = arg.indexOf('=');
      const name = eq >= 0 ? arg.slice(2, eq) : arg.slice(2);
      if (FLAG_OPTIONS.has(name)) {
        if (eq >= 0) fail(`option --${name} takes no value`);
        opts[name] = true;
        continue;
      }
      if (!VALUE_OPTIONS.has(name)) fail(`unknown option: --${name}`);
      let value;
      if (eq >= 0) {
        value = arg.slice(eq + 1);
      } else {
        if (i + 1 >= argv.length) fail(`option --${name} requires a value`);
        value = argv[++i];
      }
      if (value === '') fail(`option --${name} requires a value`);
      opts[name] = value;
    } else if (arg.startsWith('-') && arg !== '-') {
      fail(`unknown option: ${arg}`);
    } else {
      positional.push(arg);
    }
  }
  return { positional, opts };
}

function parsePort(raw, label) {
  if (raw === undefined) return undefined;
  const n = Number(raw);
  if (!Number.isInteger(n) || n < 1 || n > 65535) fail(`${label} must be an integer between 1 and 65535: ${raw}`);
  return n;
}

// ---------- adb ----------

function resolveAdb() {
  if (process.env.ADB) return process.env.ADB;
  return 'adb';
}

async function runAdb(adbArgs, context) {
  const adb = resolveAdb();
  try {
    const { stdout } = await execFileAsync(adb, adbArgs, { timeout: 30000, maxBuffer: 10 * 1024 * 1024 });
    return stdout;
  } catch (e) {
    const detail = (e.stderr && String(e.stderr).trim()) || e.message;
    fail(`adb ${context} failed: ${detail}`);
  }
}

// ---------- connection setup ----------

// Returns { baseUrl, token, cleanup } where cleanup removes any adb forward.
async function connect(opts) {
  const forwardPort = parsePort(opts.port, '--port') ?? DEFAULT_FORWARD_PORT;
  let cleanup = async () => {};

  if (opts.host) {
    if (!opts.token) fail('--token is required when --host is used');
    let host = opts.host;
    let port = DEVICE_PORT;
    const colon = host.lastIndexOf(':');
    if (colon > 0 && /^\d+$/.test(host.slice(colon + 1))) {
      port = Number(host.slice(colon + 1));
      host = host.slice(0, colon);
    }
    return { baseUrl: `http://${host}:${port}`, token: opts.token, cleanup };
  }

  if (opts.device) {
    const serial = opts.device;
    await runAdb(['-s', serial, 'forward', `tcp:${forwardPort}`, `tcp:${DEVICE_PORT}`], 'forward');
    let forwardActive = true;
    cleanup = async () => {
      if (!forwardActive) return;
      forwardActive = false;
      try {
        await execFileAsync(resolveAdb(), ['-s', serial, 'forward', '--remove', `tcp:${forwardPort}`], { timeout: 10000 });
      } catch {
        // Best effort: the forward may already be gone.
      }
    };

    let token = opts.token;
    if (!token) {
      const raw = await runAdb(
        ['-s', serial, 'shell', 'run-as', PACKAGE_NAME, 'cat', 'files/profile.json'],
        'read profile'
      ).catch(async (e) => { await cleanup(); throw e; });
      let profile;
      try {
        profile = JSON.parse(raw);
      } catch {
        await cleanup();
        fail('could not parse shell profile.json as JSON');
      }
      token = profile.controlToken;
      if (!token) {
        await cleanup();
        fail('controlToken not found in shell profile.json');
      }
    }
    return { baseUrl: `http://127.0.0.1:${forwardPort}`, token, cleanup };
  }

  // Neither --host nor --device: talk to the fixed device port on localhost
  // directly (e.g. a forward was already set up, or a local test server).
  return { baseUrl: `http://127.0.0.1:${DEVICE_PORT}`, token: opts.token || '', cleanup };
}

// ---------- MCP client ----------

function httpPost(conn, bodyText) {
  return new Promise((resolve, reject) => {
    const url = new URL(conn.baseUrl + '/mcp');
    const headers = { 'Content-Type': 'application/json', 'Accept': 'application/json' };
    if (conn.token) headers['X-Shell-Token'] = conn.token;
    headers['Content-Length'] = Buffer.byteLength(bodyText);
    const req = http.request(
      { hostname: url.hostname, port: url.port, path: url.pathname, method: 'POST', headers, timeout: 120000 },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => resolve({ status: res.statusCode, text: Buffer.concat(chunks).toString('utf8') }));
      }
    );
    req.on('timeout', () => req.destroy(new Error('request timed out')));
    req.on('error', (e) => reject(new ShellError(`request to ${url.href} failed: ${e.message}`)));
    req.write(bodyText);
    req.end();
  });
}

let rpcId = 0;

// Calls one MCP tool and returns the parsed JSON payload of its text content.
// Throws ShellError on transport, protocol, or tool errors.
async function callTool(conn, name, args = {}) {
  const init = await httpPost(conn, JSON.stringify({
    jsonrpc: '2.0', id: ++rpcId, method: 'initialize',
    params: { protocolVersion: '2025-03-26', capabilities: {}, clientInfo: { name: 'shellctl', version: '0.3.0' } },
  }));
  if (init.status === 401) fail('unauthorized: control token rejected by the shell');
  if (init.status < 200 || init.status >= 300) fail(`MCP initialize failed: HTTP ${init.status}`);

  const res = await httpPost(conn, JSON.stringify({
    jsonrpc: '2.0', id: ++rpcId, method: 'tools/call', params: { name, arguments: args },
  }));
  if (res.status < 200 || res.status >= 300) fail(`MCP tools/call ${name} failed: HTTP ${res.status}: ${res.text.slice(0, 300)}`);
  let rpc;
  try { rpc = JSON.parse(res.text); } catch { fail(`MCP response is not JSON: ${res.text.slice(0, 200)}`); }
  if (rpc.error) fail(`MCP error ${rpc.error.code}: ${rpc.error.message}`);
  const result = rpc.result || {};
  const textPart = (result.content || []).find((c) => c.type === 'text');
  if (!textPart) fail(`MCP tool ${name} returned no text content`);
  let payload;
  try { payload = JSON.parse(textPart.text); } catch { payload = { text: textPart.text }; }
  if (result.isError) fail(payload && payload.error ? String(payload.error) : `tool ${name} failed`);
  return payload;
}

// ---------- commands ----------

async function doPush(conn, file) {
  let data;
  try {
    data = await fs.promises.readFile(file);
  } catch (e) {
    fail(`cannot read bundle file ${file}: ${e.message}`);
  }
  // The shell loads and runs the bundle as soon as the tool call lands,
  // so a successful push_bundle is the full push+run.
  return callTool(conn, 'push_bundle', {
    name: path.basename(file),
    contentBase64: data.toString('base64'),
  });
}

async function withConn(opts, fn) {
  const conn = await connect(opts);
  try {
    return await fn(conn);
  } finally {
    await conn.cleanup();
  }
}

// Bundle freshness: age in hours from mtime; warn past 24h so a stale
// bundle is never mistaken for the current build.
function bundleAge(mtimeMs) {
  if (!mtimeMs) return {};
  const ageHours = Math.round(((Date.now() - mtimeMs) / 3600000) * 10) / 10;
  const stale = ageHours > 24;
  process.stderr.write(
    `bundle age: ${ageHours}h${stale ? ' (warning: older than 24h, may be a stale bundle)' : ''}\n`);
  return { bundleAgeHours: ageHours, bundleStale: stale };
}

async function cmdPush(opts, positional) {
  if (positional.length !== 1) fail('push requires exactly one <file.ait> argument');
  const file = positional[0];
  if (!fs.existsSync(file)) fail(`file not found: ${file}`);
  const mtimeMs = fs.statSync(file).mtimeMs;
  const result = await withConn(opts, (conn) => doPush(conn, file));
  printJson({ ...result, ...bundleAge(mtimeMs) });
}

async function cmdKimchiPush(opts, positional) {
  if (positional.length !== 1) fail('kimchi-push requires exactly one <report.json> argument');
  let report;
  try {
    report = JSON.parse(await fs.promises.readFile(positional[0], 'utf8'));
  } catch (e) {
    fail(`cannot read report JSON ${positional[0]}: ${e.message}`);
  }
  printJson(await withConn(opts, (conn) =>
    callTool(conn, 'push_kimchi_report', { report })));
}

async function cmdStatus(opts, positional) {
  if (positional.length !== 0) fail('status takes no positional arguments');
  printJson(await withConn(opts, (conn) => callTool(conn, 'get_status')));
}

async function cmdLog(opts, positional) {
  if (positional.length !== 0) fail('log takes no positional arguments');
  let tail;
  if (opts.tail !== undefined) {
    tail = Number(opts.tail);
    if (!Number.isInteger(tail) || tail < 1) fail(`--tail must be a positive integer: ${opts.tail}`);
  }
  printJson(await withConn(opts, (conn) => callTool(conn, 'get_bridge_log', tail ? { tail } : {})));
}

async function cmdProbe(opts, positional) {
  if (positional.length !== 0) fail('probe takes no positional arguments');
  printJson(await withConn(opts, (conn) => callTool(conn, 'get_probe_dump')));
}

const PROFILE_SET_KEYS = new Set([
  'adLoadOutcome', 'adShowOutcome',
  'adLoadSupported', 'adShowSupported', 'adReward',
  'adLoadDelayMs', 'adShowDurationMs',
  'rankingServerUrl', 'rankingAppSignature', 'apiProxyBase',
]);
const PROFILE_SET_BOOL = new Set(['adLoadSupported', 'adShowSupported', 'adReward']);
const PROFILE_SET_INT = new Set(['adLoadDelayMs', 'adShowDurationMs']);

async function cmdEventLog(opts, positional) {
  if (positional.length !== 0) fail('event-log takes no positional arguments');
  let tail;
  if (opts.tail !== undefined) {
    tail = Number(opts.tail);
    if (!Number.isInteger(tail) || tail < 1) fail(`--tail must be a positive integer: ${opts.tail}`);
  }
  const args = {};
  if (tail) args.tail = tail;
  if (opts.name !== undefined) args.log_name = opts.name;
  printJson(await withConn(opts, (conn) => callTool(conn, 'get_event_log', args)));
}

async function cmdEventLogClear(opts, positional) {
  if (positional.length !== 0) fail('event-log-clear takes no positional arguments');
  printJson(await withConn(opts, (conn) => callTool(conn, 'clear_event_log')));
}

async function cmdProfileSet(opts, positional) {
  if (positional.length === 0) fail('profile-set requires at least one <key=value> argument');
  const patch = {};
  for (const kv of positional) {
    const eq = kv.indexOf('=');
    if (eq <= 0) fail(`profile-set argument must be <key=value>: ${kv}`);
    const key = kv.slice(0, eq);
    const raw = kv.slice(eq + 1);
    if (!PROFILE_SET_KEYS.has(key)) fail(`unknown profile key: ${key}`);
    if (PROFILE_SET_BOOL.has(key)) {
      if (raw !== 'true' && raw !== 'false') fail(`${key} must be true or false: ${raw}`);
      patch[key] = raw === 'true';
    } else if (PROFILE_SET_INT.has(key)) {
      const n = Number(raw);
      if (!Number.isInteger(n) || n < 0) fail(`${key} must be a non-negative integer: ${raw}`);
      patch[key] = n;
    } else {
      patch[key] = raw;
    }
  }
  printJson(await withConn(opts, (conn) => callTool(conn, 'set_profile', { patch })));
}

async function cmdRankings(opts, positional) {
  if (positional.length !== 0) fail('rankings takes no positional arguments');
  printJson(await withConn(opts, (conn) => callTool(conn, 'get_rankings',
    opts.surface ? { surface: opts.surface } : {})));
}

async function cmdCases(opts, positional) {
  printJson(await withConn(opts, (conn) => callTool(conn, 'run_test_cases',
    positional.length ? { cases: positional } : {})));
}

async function cmdRun(opts, positional) {
  if (positional.length !== 0) fail('run takes no positional arguments');
  const result = await withConn(opts, async (conn) => {
    const r = await callTool(conn, 'run_bundle', opts.path ? { path: opts.path } : {});
    const status = await callTool(conn, 'get_status').catch(() => ({}));
    return { ...r, bundleMtimeMs: status.bundleMtimeMs || 0 };
  });
  printJson({ ...result, ...bundleAge(result.bundleMtimeMs) });
}

async function cmdClear(opts, positional) {
  if (positional.length !== 0) fail('clear takes no positional arguments');
  printJson(await withConn(opts, (conn) => callTool(conn, 'clear_web_data')));
}

// Data assertions against the running page. Built-in cases only prove the
// shell works; these prove the app actually loaded data (cards rendered,
// video playing, no failure text). Polls via CDP until all pass or timeout.
async function cmdAssert(opts, positional) {
  if (positional.length !== 0) fail('assert takes no positional arguments');
  if (!opts.device) fail('assert requires --device <adb-serial> (CDP attach)');
  const assertions = [];
  if (opts.selector !== undefined) {
    const min = opts['min-count'] === undefined ? 1 : Number(opts['min-count']);
    if (!Number.isInteger(min) || min < 1) fail(`--min-count must be a positive integer: ${opts['min-count']}`);
    assertions.push({ id: 'selector-count', selector: opts.selector, minCount: min });
  }
  if (opts.video) assertions.push({ id: 'video-playing' });
  if (opts['present-text'] !== undefined) assertions.push({ id: 'present-text', text: opts['present-text'] });
  if (opts['absent-text'] !== undefined) assertions.push({ id: 'absent-text', text: opts['absent-text'] });
  if (assertions.length === 0) {
    fail('assert requires at least one of --selector, --video, --present-text, --absent-text');
  }
  const timeoutRaw = opts['timeout-ms'] ?? opts['wait-ms'] ?? '10000';
  const timeoutMs = Number(timeoutRaw);
  if (!Number.isInteger(timeoutMs) || timeoutMs < 0) fail(`--timeout-ms must be a non-negative integer: ${timeoutRaw}`);
  const cdpPort = parsePort(opts['cdp-port'], '--cdp-port') ?? 19222;

  const { connectCdp, sleep } = await import('./cdp-lib.mjs');
  const cdp = await connectCdp(opts.device, cdpPort);
  const checkExpr = `(() => {
    const spec = ${JSON.stringify(assertions)};
    const text = document.body ? document.body.innerText : '';
    return spec.map((a) => {
      if (a.id === 'selector-count') {
        const n = document.querySelectorAll(a.selector).length;
        return { id: a.id, pass: n >= a.minCount, detail: a.selector + ' count=' + n + ' min=' + a.minCount };
      }
      if (a.id === 'video-playing') {
        const vs = [...document.querySelectorAll('video')];
        const v = vs.find((x) => x.readyState >= 2 && x.currentTime > 0);
        const desc = vs.map((x) => 'readyState=' + x.readyState + ' currentTime=' + x.currentTime.toFixed(2)).join(', ');
        return { id: a.id, pass: !!v, detail: vs.length ? desc : 'no video element' };
      }
      if (a.id === 'present-text') {
        return { id: a.id, pass: text.includes(a.text), detail: 'text ' + JSON.stringify(a.text) };
      }
      return { id: a.id, pass: !text.includes(a.text), detail: 'text ' + JSON.stringify(a.text) };
    });
  })()`;
  try {
    const deadline = Date.now() + timeoutMs;
    let results = await cdp.evaluate(checkExpr);
    while (!results.every((r) => r.pass) && Date.now() < deadline) {
      await sleep(500);
      results = await cdp.evaluate(checkExpr);
    }
    const ok = results.every((r) => r.pass);
    printJson({ ok, assertions: results });
    if (!ok) process.exitCode = 1;
  } finally {
    try { cdp.ws.close(); } catch {}
  }
}

async function cmdConsole(opts, positional) {
  const sub = positional[0];
  if (sub === 'status') {
    printJson(await withConn(opts, (conn) => callTool(conn, 'console_auth_status')));
  } else if (sub === 'start') {
    printJson(await withConn(opts, (conn) => callTool(conn, 'console_auth_start')));
  } else if (sub === 'clear') {
    printJson(await withConn(opts, (conn) => callTool(conn, 'console_auth_clear')));
  } else if (sub === 'call') {
    const tool = positional[1];
    if (!tool) fail('console call requires a tool name');
    let args = {};
    if (positional[2]) {
      try { args = JSON.parse(positional[2]); } catch { fail('console call arguments must be a JSON object string'); }
    }
    printJson(await withConn(opts, (conn) => callTool(conn, 'console_call', { name: tool, arguments: args })));
  } else {
    fail('console requires one of: status | start | clear | call <tool> [json-args]');
  }
}

async function cmdTelemetry(opts, positional) {
  const sub = positional[0];
  if (sub === 'status') {
    printJson(await withConn(opts, (conn) => callTool(conn, 'telemetry_status')));
  } else if (sub === 'on') {
    printJson(await withConn(opts, (conn) => callTool(conn, 'telemetry_set_enabled', { enabled: true })));
  } else if (sub === 'off') {
    printJson(await withConn(opts, (conn) => callTool(conn, 'telemetry_set_enabled', { enabled: false })));
  } else {
    fail('telemetry requires one of: status | on | off');
  }
}

async function cmdWatch(opts, positional) {
  if (positional.length !== 1) fail('watch requires exactly one <dir> argument');
  const dir = positional[0];
  if (!fs.existsSync(dir) || !fs.statSync(dir).isDirectory()) fail(`not a directory: ${dir}`);
  const conn = await connect(opts);
  const logEvent = (obj) => process.stderr.write(JSON.stringify(obj) + '\n');
  let pushing = false;
  let pending = null;
  let timer = null;

  const newestAit = async () => {
    const names = (await fs.promises.readdir(dir)).filter((n) => n.endsWith('.ait'));
    let best = null;
    for (const n of names) {
      const st = await fs.promises.stat(path.join(dir, n));
      if (st.isFile() && (!best || st.mtimeMs > best.mtimeMs)) best = { file: path.join(dir, n), mtimeMs: st.mtimeMs };
    }
    return best;
  };

  const pushFile = async (file) => {
    if (pushing) { pending = file; return; }
    pushing = true;
    try {
      const result = await doPush(conn, file);
      logEvent({ event: 'pushed', file, result });
    } catch (e) {
      logEvent({ event: 'push_failed', file, error: e.message });
    } finally {
      pushing = false;
      if (pending) { const next = pending; pending = null; pushFile(next); }
    }
  };

  const schedule = (file) => {
    if (timer) clearTimeout(timer);
    timer = setTimeout(() => pushFile(file), 500);
  };

  const initial = await newestAit();
  if (initial) await pushFile(initial.file);
  logEvent({ event: 'watching', dir });

  const watcher = fs.watch(dir, (eventType, filename) => {
    if (filename && filename.endsWith('.ait')) schedule(path.join(dir, filename));
  });
  // fs.watch can miss changes on some filesystems; poll mtimes as a backstop.
  let lastMtime = initial ? initial.mtimeMs : 0;
  const poller = setInterval(async () => {
    const newest = await newestAit().catch(() => null);
    if (newest && newest.mtimeMs > lastMtime) { lastMtime = newest.mtimeMs; schedule(newest.file); }
  }, 1000);

  const shutdown = async () => {
    watcher.close();
    clearInterval(poller);
    await conn.cleanup();
    process.exit(0);
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);
}

// ---------- main ----------

async function main() {
  const argv = process.argv.slice(2);
  const command = argv[0];
  if (!command || command === 'help' || command === '--help' || command === '-h') {
    process.stdout.write(HELP);
    return;
  }
  const { positional, opts } = parseArgs(argv.slice(1));
  switch (command) {
    case 'push': await cmdPush(opts, positional); break;
    case 'watch': await cmdWatch(opts, positional); break;
    case 'status': await cmdStatus(opts, positional); break;
    case 'log': await cmdLog(opts, positional); break;
    case 'event-log': await cmdEventLog(opts, positional); break;
    case 'event-log-clear': await cmdEventLogClear(opts, positional); break;
    case 'profile-set': await cmdProfileSet(opts, positional); break;
    case 'rankings': await cmdRankings(opts, positional); break;
    case 'kimchi-push': await cmdKimchiPush(opts, positional); break;
    case 'probe': await cmdProbe(opts, positional); break;
    case 'cases': await cmdCases(opts, positional); break;
    case 'run': await cmdRun(opts, positional); break;
    case 'clear': await cmdClear(opts, positional); break;
    case 'assert': await cmdAssert(opts, positional); break;
    case 'console': await cmdConsole(opts, positional); break;
    case 'telemetry': await cmdTelemetry(opts, positional); break;
    default: fail(`unknown command: ${command}`);
  }
}

main().catch(printErrorAndExit);
