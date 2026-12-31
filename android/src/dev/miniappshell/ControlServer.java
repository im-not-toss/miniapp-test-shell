package dev.miniappshell;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 제어면 서버 — 에이전트 친화가 본체다 (설계 승인).
 *
 * 같은 네트워크의 MCP 클라이언트(Claude·Cursor 등)와 CLI가 화면 조작 없이
 * 셸을 조작하는 단일 진입점이다. 전송은 로컬 네트워크 HTTP.
 *
 * - MCP (Streamable HTTP): POST /mcp — JSON-RPC initialize / tools/list /
 *   tools/call / ping. 도구는 push_bundle, run_bundle, get_status,
 *   get_bridge_log, get_probe_dump, run_test_cases.
 * - REST (CLI 폴백·디버깅): GET /__shell/api/status, GET /__shell/api/log,
 *   POST /__shell/api/bundles (본문=.ait 바이트), POST /__shell/api/run.
 *
 * 인증: 전 요청에 X-Shell-Token 헤더 (값은 files/profile.json의 controlToken).
 * 바인딩은 0.0.0.0:8977 — 같은 네트워크에서만 쓰는 개발 도구 전제이며,
 * 토큰이 없으면 어떤 요청도 받지 않는다.
 */
public class ControlServer {

    public static final int PORT = 8977;

    public interface Handler {
        JSONObject statusJson() throws Exception;

        JSONArray logLines(int tail) throws Exception;

        /** .ait 바이트를 받아 로드·실행하고 {ok, appName, deploymentId, sdkVersion}을 돌려준다. */
        JSONObject pushBundle(byte[] bytes, String fileName) throws Exception;

        /** 기기 내 .ait 경로(없으면 마지막 번들)를 실행한다. */
        JSONObject runBundle(String path) throws Exception;

        JSONObject probeDump() throws Exception;

        /** 인메모리 eventLog 기록을 돌려준다 (tail·log_name 필터). */
        JSONArray eventLogLines(int tail, String logName) throws Exception;

        /** 인메모리 eventLog 기록을 비운다. */
        JSONObject clearEventLog() throws Exception;

        /** WebView 캐시·localStorage·쿠키를 비운다 (콜드 상태 검증용). */
        JSONObject clearWebData() throws Exception;

        /** 광고 목업 프로필 패치 (허용 키만 받는다). */
        JSONObject setProfilePatch(JSONObject patch) throws Exception;

        /** 내장 케이스를 실행해 {cases:[{id, pass, detail}]}를 돌려준다. */
        JSONObject runTestCases(JSONArray caseIds) throws Exception;

        /** OAuth 루프백 콜백 (브라우저 리다이렉트 — 토큰 헤더 없이 들어온다). 결과 HTML을 돌려준다. */
        String oauthCallback(String query) throws Exception;

        /** 콘솔 OAuth 인가를 기기에서 시작한다. {started, authorizeUrl, redirectUri}를 돌려준다. */
        JSONObject consoleAuthStart() throws Exception;

        JSONObject consoleAuthStatus() throws Exception;

        JSONObject consoleAuthClear() throws Exception;

        /** 공식 콘솔 MCP 도구 프록시 호출. */
        JSONObject consoleCall(String name, JSONObject arguments) throws Exception;

        /** 익명 지표 상태 (켜짐 여부·ID 설정 여부·전송 대상·큐 크기). ID 값은 포함하지 않는다. */
        JSONObject telemetryStatus() throws Exception;

        /** 익명 지표 켜기/끄기. 끄면 로컬 큐를 비운다. */
        JSONObject telemetrySetEnabled(boolean enabled) throws Exception;

        /** 현재 순위 조회 (surface 기본 top100). 오프라인이면 캐시에 stale 표시. */
        JSONObject getRankings(String surface) throws Exception;

        /** 호스트에서 만든 김치 테스트 보고서 JSON을 받아 기기에 보관한다.
         *  push_bundle(.ait 즉시 로드·실행)과 의미가 달라 전용 도구로 둔다. */
        JSONObject pushKimchiReport(JSONObject report) throws Exception;
    }

    private final String token;
    private final Handler handler;
    private ServerSocket serverSocket;
    private Thread thread;
    private volatile boolean running;

    public ControlServer(String token, Handler handler) {
        this.token = token;
        this.handler = handler;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(PORT, 50, InetAddress.getByName("0.0.0.0"));
        running = true;
        thread = new Thread(() -> {
            while (running) {
                try {
                    Socket s = serverSocket.accept();
                    new Thread(() -> handle(s)).start();
                } catch (IOException e) {
                    if (running) e.printStackTrace();
                }
            }
        }, "shell-control");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------- HTTP

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null) return;
            Map<String, String> headers = new HashMap<>();
            String line;
            int contentLength = 0;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase();
                    String v = line.substring(colon + 1).trim();
                    headers.put(k, v);
                    if ("content-length".equals(k)) {
                        try {
                            contentLength = Integer.parseInt(v);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            byte[] body = contentLength > 0 ? readN(in, contentLength) : new byte[0];
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendJson(s, 400, errJson("bad request"));
                return;
            }
            String method = parts[0];
            String rawPath = parts[1];
            String query = "";
            int q = rawPath.indexOf('?');
            if (q >= 0) {
                query = rawPath.substring(q + 1);
                rawPath = rawPath.substring(0, q);
            }

            // OAuth 루프백 콜백은 브라우저가 여는 경로라 토큰 헤더가 없다.
            // 인가 코드 자체가 1회용이고 state 대조를 핸들러가 한다.
            if ("/oauth/callback".equals(rawPath) && "GET".equals(method)) {
                sendRaw(s, 200, handler.oauthCallback(query), "text/html; charset=utf-8");
                return;
            }

            String given = headers.get("x-shell-token");
            if (token == null || token.isEmpty() || !token.equals(given)) {
                sendJson(s, 401, errJson("bad token"));
                return;
            }

            if ("/mcp".equals(rawPath)) {
                if (!"POST".equals(method)) {
                    sendJson(s, 405, errJson("method not allowed"));
                    return;
                }
                handleMcp(s, body);
                return;
            }
            if ("/__shell/api/status".equals(rawPath) && "GET".equals(method)) {
                sendJson(s, 200, handler.statusJson());
                return;
            }
            if ("/__shell/api/log".equals(rawPath) && "GET".equals(method)) {
                JSONObject o = new JSONObject();
                o.put("lines", handler.logLines(parseTail(query)));
                sendJson(s, 200, o);
                return;
            }
            if ("/__shell/api/bundles".equals(rawPath) && "POST".equals(method)) {
                String name = headers.getOrDefault("x-file-name", "pushed.ait");
                sendJson(s, 200, handler.pushBundle(body, name));
                return;
            }
            if ("/__shell/api/run".equals(rawPath) && "POST".equals(method)) {
                String path = null;
                if (body.length > 0) {
                    JSONObject o = new JSONObject(new String(body, StandardCharsets.UTF_8));
                    path = o.optString("path", null);
                }
                sendJson(s, 200, handler.runBundle(path));
                return;
            }
            sendJson(s, 404, errJson("not found: " + rawPath));
        } catch (Exception e) {
            try {
                sendJson(socket, 500, errJson(String.valueOf(e.getMessage())));
            } catch (Exception ignored) {
            }
        }
    }

    private int parseTail(String query) {
        if (query == null) return 0;
        for (String kv : query.split("&")) {
            String[] p = kv.split("=", 2);
            if (p.length == 2 && "tail".equals(p[0])) {
                try {
                    return Integer.parseInt(p[1]);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return 0;
    }

    // ------------------------------------------------------------- MCP

    private void handleMcp(Socket s, byte[] body) throws Exception {
        JSONObject req = new JSONObject(new String(body, StandardCharsets.UTF_8));
        Object id = req.opt("id");
        String method = req.optString("method", "");
        if (id == null || id == JSONObject.NULL) {
            // 알림 (notifications/initialized 등) — 본문 없는 202.
            sendRaw(s, 202, "", "text/plain");
            return;
        }
        JSONObject res = new JSONObject();
        res.put("jsonrpc", "2.0");
        res.put("id", id);
        try {
            Object result;
            switch (method) {
                case "initialize": {
                    JSONObject params = req.optJSONObject("params");
                    String pv = params != null
                            ? params.optString("protocolVersion", "2025-03-26") : "2025-03-26";
                    JSONObject o = new JSONObject();
                    o.put("protocolVersion", pv);
                    JSONObject caps = new JSONObject();
                    caps.put("tools", new JSONObject());
                    o.put("capabilities", caps);
                    JSONObject info = new JSONObject();
                    info.put("name", "miniapp-test-shell");
                    info.put("version", "0.3.0");
                    o.put("serverInfo", info);
                    result = o;
                    break;
                }
                case "ping":
                    result = new JSONObject();
                    break;
                case "tools/list": {
                    JSONObject o = new JSONObject();
                    o.put("tools", toolList());
                    result = o;
                    break;
                }
                case "tools/call": {
                    JSONObject params = req.optJSONObject("params");
                    String name = params != null ? params.optString("name", "") : "";
                    JSONObject arguments = params != null
                            ? params.optJSONObject("arguments") : null;
                    result = callTool(name, arguments != null ? arguments : new JSONObject());
                    break;
                }
                default: {
                    JSONObject err = new JSONObject();
                    err.put("code", -32601);
                    err.put("message", "method not found: " + method);
                    res.put("error", err);
                    sendJson(s, 200, res);
                    return;
                }
            }
            res.put("result", result);
        } catch (ToolException te) {
            JSONObject content = new JSONObject();
            content.put("type", "text");
            content.put("text", te.getMessage());
            JSONObject r = new JSONObject();
            r.put("content", new JSONArray().put(content));
            r.put("isError", true);
            res.put("result", r);
        } catch (Exception e) {
            JSONObject err = new JSONObject();
            err.put("code", -32603);
            err.put("message", String.valueOf(e.getMessage()));
            res.put("error", err);
        }
        sendJson(s, 200, res);
    }

    private static class ToolException extends Exception {
        ToolException(String m) {
            super(m);
        }
    }

    private JSONArray toolList() throws Exception {
        JSONArray tools = new JSONArray();
        tools.put(tool("push_bundle",
                "번들(.ait) 바이트를 셸에 전달하고 즉시 로드·실행한다. 빌드 직후 폰에서 바로 띄우는 본체 경로.",
                new JSONObject()
                        .put("contentBase64", strProp(".ait 파일 전체의 base64"))
                        .put("fileName", strProp("파일 이름 (선택)")),
                new String[]{"contentBase64"}));
        tools.put(tool("run_bundle",
                "기기 안의 .ait 경로를 실행한다. path를 비우면 마지막으로 로드한 번들을 다시 실행한다.",
                new JSONObject().put("path", strProp("기기 내 .ait 경로 (선택)")),
                new String[]{}));
        tools.put(tool("get_status",
                "셸 상태(로드된 번들·deploymentId·SDK 버전·브릿지 호출 수)를 JSON으로 돌려준다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("get_bridge_log",
                "브릿지 로그(호출·응답·이벤트)를 회수한다. tail로 마지막 N줄만 받을 수 있다.",
                new JSONObject().put("tail", new JSONObject()
                        .put("type", "integer").put("description", "마지막 N줄 (선택)")),
                new String[]{}));
        tools.put(tool("get_event_log",
                "인메모리 eventLog 기록을 회수한다. S5 대조용: 앱이 보낸 eventLog"
                        + " 페이로드를 log_name으로 거를 수 있다. 전송은 하지 않는다.",
                new JSONObject()
                        .put("tail", new JSONObject()
                                .put("type", "integer").put("description", "마지막 N건 (선택)"))
                        .put("log_name", strProp("log_name 필터 (선택)")),
                new String[]{}));
        tools.put(tool("clear_event_log",
                "인메모리 eventLog 기록을 비운다. 브릿지 로그 파일은 지우지 않는다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("clear_web_data",
                "WebView 캐시·localStorage·쿠키를 비운다. 콜드 상태(첫 실행) 검증 전에 쓴다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("set_profile",
                "광고 목업 프로필을 바꾼다. 허용 키: adLoadOutcome(loaded|failed|1005),"
                        + " adShowOutcome(shown|failed|1005), adLoadSupported/adShowSupported"
                        + " (boolean), adLoadDelayMs/adShowDurationMs (ms), adReward (boolean),"
                        + " apiProxyBase (상대 경로 API 프록시 대상 URL, 빈 값이면 끔)."
                        + " 다음 구독부터 적용되고 profile.json에 저장된다.",
                new JSONObject().put("patch", new JSONObject()
                        .put("type", "object").put("description", "바꿀 광고 목업 필드")),
                new String[]{"patch"}));
        tools.put(tool("get_probe_dump",
                "기기·웹뷰 환경 지문(모델·OS·WebView 버전·화면·SafeArea·UA)을 JSON으로 돌려준다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("run_test_cases",
                "셸 내장 케이스(probe, storage-roundtrip, clipboard-roundtrip, network-status, "
                        + "constants-declared-age, safe-area-insets, leaderboard-local, "
                        + "track-viral-record)를 "
                        + "실행하고 케이스별 pass/detail 판정을 돌려준다. cases를 비우면 전부 실행.",
                new JSONObject().put("cases", new JSONObject()
                        .put("type", "array")
                        .put("items", new JSONObject().put("type", "string"))
                        .put("description", "케이스 id 배열 (선택)")),
                new String[]{}));
        tools.put(tool("console_auth_start",
                "토스 비즈니스 계정 OAuth 인가를 기기에서 시작한다 (앱 내 브라우저로 인가 화면을 열고 "
                        + "콜백은 셸이 받는다). 인가 주체는 빌더 본인 계정이어야 한다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("console_auth_status",
                "콘솔 MCP 연결 상태(연결 여부·인가 시각·만료·범위)를 돌려준다. 토큰 값은 포함하지 않는다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("console_auth_clear",
                "콘솔 연결을 해제하고 기기에 보관된 토큰을 지운다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("console_call",
                "공식 콘솔 MCP(ait-console) 도구를 저장된 인가로 프록시 호출한다. "
                        + "범위: 업로드(bundle_upload 등)·테스트 푸시(bundle_test_push, privateLink 반환)·"
                        + "검토 신청(bundle_submit_review)·상태 조회·지표 조회(core_metric_details)까지. "
                        + "지표 등록·수정은 콘솔 웹 전용이다. "
                        + "최종 출시는 웹 콘솔 전용이라 이 도구로 하지 않는다.",
                new JSONObject()
                        .put("name", strProp("콘솔 MCP 도구 이름"))
                        .put("arguments", new JSONObject().put("type", "object")
                                .put("description", "도구 인자 객체")),
                new String[]{"name"}));
        tools.put(tool("telemetry_status",
                "익명 사용성 지표 수집 상태(켜짐 여부·익명 ID 설정 여부·전송 대상·쌓인 큐)를 "
                        + "돌려준다. 익명 ID 값 자체는 포함하지 않는다.",
                new JSONObject(), new String[]{}));
        tools.put(tool("telemetry_set_enabled",
                "익명 사용성 지표 수집을 켜거나 끈다. 끄면 전송이 즉시 멈추고 로컬 큐를 비운다.",
                new JSONObject().put("enabled", new JSONObject()
                        .put("type", "boolean").put("description", "true=켜기, false=끄기")),
                new String[]{"enabled"}));
        tools.put(tool("get_rankings",
                "미니앱 현재 순위를 순위 서버에서 조회해 JSON으로 돌려준다. "
                        + "surface 기본 top100 (category:<카테고리명>도 가능). 응답에 "
                        + "captured_at·source(observed)·entries(순위·변동·카테고리)·"
                        + "pinned(고정 앱, 순위권 밖 표기 포함)가 들어간다. 오프라인이면 "
                        + "마지막 성공 데이터에 stale=true가 붙는다. 서버는 내장 기본 "
                        + "서버를 쓰며 프로필 rankingServerUrl로 바꿀 수 있다.",
                new JSONObject().put("surface", strProp("조회 표면 (선택, 기본 top100)")),
                new String[]{}));
        tools.put(tool("push_kimchi_report",
                "호스트 김치 테스트 엔진이 만든 보고서 JSON을 셸에 넣는다. "
                        + "콘솔 화면 김치 탭에 주의 신호 첫 줄, D1 점수 후보와 1점 취지, "
                        + "D1과 분리된 경쟁 참고 지표 순으로 표시된다. 입력은 호스트 CLI에서만 "
                        + "받고 셸에 입력 폼은 없다. 보고서 내용은 텔레메트리에 포함하지 않는다.",
                new JSONObject().put("report", new JSONObject()
                        .put("type", "object")
                        .put("description", "김치 테스트 보고서 JSON (idea·warnings·d1 필수)")),
                new String[]{"report"}));
        return tools;
    }

    private JSONObject strProp(String desc) throws Exception {
        return new JSONObject().put("type", "string").put("description", desc);
    }

    private JSONObject tool(String name, String desc, JSONObject props, String[] required)
            throws Exception {
        JSONObject schema = new JSONObject();
        schema.put("type", "object");
        schema.put("properties", props);
        JSONArray req = new JSONArray();
        for (String r : required) req.put(r);
        schema.put("required", req);
        JSONObject t = new JSONObject();
        t.put("name", name);
        t.put("description", desc);
        t.put("inputSchema", schema);
        return t;
    }

    private JSONObject callTool(String name, JSONObject args) throws Exception {
        Object payload;
        switch (name) {
            case "push_bundle": {
                String b64 = args.optString("contentBase64", "");
                if (b64.isEmpty()) throw new ToolException("contentBase64 is required");
                byte[] bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
                payload = handler.pushBundle(bytes, args.optString("fileName", "pushed.ait"));
                break;
            }
            case "run_bundle": {
                String path = args.optString("path", "");
                payload = handler.runBundle(path.isEmpty() ? null : path);
                break;
            }
            case "get_status":
                payload = handler.statusJson();
                break;
            case "get_bridge_log": {
                JSONObject o = new JSONObject();
                o.put("lines", handler.logLines(args.optInt("tail", 0)));
                payload = o;
                break;
            }
            case "get_probe_dump":
                payload = handler.probeDump();
                break;
            case "get_event_log": {
                JSONObject o = new JSONObject();
                o.put("events", handler.eventLogLines(args.optInt("tail", 0),
                        args.optString("log_name", "")));
                payload = o;
                break;
            }
            case "clear_event_log":
                payload = handler.clearEventLog();
                break;
            case "clear_web_data":
                payload = handler.clearWebData();
                break;
            case "set_profile": {
                JSONObject patch = args.optJSONObject("patch");
                if (patch == null) throw new ToolException("patch is required");
                payload = handler.setProfilePatch(patch);
                break;
            }
            case "run_test_cases": {
                JSONArray ids = args.optJSONArray("cases");
                payload = handler.runTestCases(ids != null ? ids : new JSONArray());
                break;
            }
            case "console_auth_start":
                payload = handler.consoleAuthStart();
                break;
            case "console_auth_status":
                payload = handler.consoleAuthStatus();
                break;
            case "console_auth_clear":
                payload = handler.consoleAuthClear();
                break;
            case "console_call": {
                String toolName = args.optString("name", "");
                if (toolName.isEmpty()) throw new ToolException("name is required");
                JSONObject toolArgs = args.optJSONObject("arguments");
                payload = handler.consoleCall(toolName,
                        toolArgs != null ? toolArgs : new JSONObject());
                break;
            }
            case "telemetry_status":
                payload = handler.telemetryStatus();
                break;
            case "telemetry_set_enabled": {
                if (!args.has("enabled")) throw new ToolException("enabled is required");
                payload = handler.telemetrySetEnabled(args.optBoolean("enabled", true));
                break;
            }
            case "get_rankings":
                payload = handler.getRankings(args.optString("surface", "top100"));
                break;
            case "push_kimchi_report": {
                JSONObject report = args.optJSONObject("report");
                if (report == null) throw new ToolException("report is required");
                payload = handler.pushKimchiReport(report);
                break;
            }
            default:
                throw new ToolException("unknown tool: " + name);
        }
        JSONObject content = new JSONObject();
        content.put("type", "text");
        content.put("text", payload == null ? "null" : payload.toString());
        JSONObject r = new JSONObject();
        r.put("content", new JSONArray().put(content));
        r.put("isError", false);
        return r;
    }

    // ------------------------------------------------------------- IO

    private JSONObject errJson(String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", msg);
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void sendJson(Socket s, int code, JSONObject body) throws IOException {
        sendRaw(s, code, body.toString(), "application/json; charset=utf-8");
    }

    private void sendRaw(Socket s, int code, String body, String type) throws IOException {
        OutputStream out = s.getOutputStream();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 202: return "Accepted";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            default: return "Error";
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) != -1) {
            any = true;
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
        }
        if (!any && bos.size() == 0) return null;
        return bos.toString("UTF-8");
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) break;
            off += r;
        }
        return buf;
    }
}
