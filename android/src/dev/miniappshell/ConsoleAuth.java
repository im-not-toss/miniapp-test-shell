package dev.miniappshell;

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Iterator;

/**
 * 토스 비즈니스 계정 OAuth 인가 — 콘솔 MCP(ait-console) 연결 전용.
 *
 * 공개 출처 (2026-12-06 직접 확인):
 * - 콘솔 MCP 주소와 OAuth 클라이언트 ID는 공개 레포 toss/apps-in-toss-harness의
 *   플러그인 매니페스트(packages/agent-plugin/.claude-plugin/plugin.json)가 정본이다.
 *   ait-console = https://mcp.toss.im/adapters/apps-in-toss-console/mcp,
 *   oauth.clientId = "mcp-gateway" (동적 클라이언트 등록 없음 — 메타데이터에
 *   registration_endpoint가 없다).
 * - 인가 서버 메타데이터(https://mcp.toss.im/.well-known/oauth-authorization-server)
 *   실측: authorization_endpoint=https://business-accounts.toss.im/oauth2/authorize,
 *   token_endpoint=https://business-accounts.toss.im/oauth2/token,
 *   grant는 authorization_code·refresh_token, PKCE S256 지원, 토큰 엔드포인트
 *   인증 방식 "none"(공개 클라이언트) 허용, scope는 openid.
 *
 * 원칙:
 * - 인가 주체는 빌더 본인 계정이다. 이 클래스는 계정·토큰을 대행 수령하지 않고,
 *   브라우저에서 본인이 로그인·동의한 결과(인가 코드)만 기기 안에서 교환한다.
 * - 토큰은 앱 전용 내부 저장소(files/console-auth.json)에만 보관한다.
 *   프로필(profile.json)·브릿지 로그·번들 어디에도 쓰지 않는다.
 * - 이 인가로 닿는 범위는 공식 콘솔 MCP 도구까지다 (하네스 문서 대조,
 *   2026-12-16: 업로드 miniapp_create/bundle_upload/bundle_upload_complete,
 *   테스트 푸시 bundle_test_push(privateLink 반환), 검토 신청
 *   bundle_submit_review, 상태 조회 miniapp_get_status/bundle_list 등,
 *   지표 조회 core_metric_details. 지표 등록·수정은 콘솔 웹 전용이라
 *   MCP 도구로 하지 않는다. 최종 출시 같은 웹 전용 행위는 이 연결의
 *   범위에 넣지 않는다. 라이브 도구 목록 실측은 인가 토큰이 필요해
 *   이 코드에서는 하지 않았다 — tools/list는 무인가 401을 돌려준다.)
 */
public class ConsoleAuth {

    public static final String MCP_URL = "https://mcp.toss.im/adapters/apps-in-toss-console/mcp";
    public static final String CLIENT_ID = "mcp-gateway";
    public static final String AUTHORIZE_ENDPOINT = "https://business-accounts.toss.im/oauth2/authorize";
    public static final String TOKEN_ENDPOINT = "https://business-accounts.toss.im/oauth2/token";
    public static final String LOOPBACK_REDIRECT = "http://127.0.0.1:" + ControlServer.PORT + "/oauth/callback";
    public static final String SCHEME_REDIRECT = "miniapp-test-shell://oauth/callback";

    private final File tokenFile;
    private final File pendingFile;

    private String accessToken = "";
    private String refreshToken = "";
    private long expiresAtMs = 0;
    private long authorizedAtMs = 0;
    private String scope = "";

    public ConsoleAuth(Context ctx) {
        tokenFile = new File(ctx.getFilesDir(), "console-auth.json");
        pendingFile = new File(ctx.getFilesDir(), "console-auth-pending.json");
        load();
    }

    public synchronized boolean isConnected() {
        return !accessToken.isEmpty();
    }

    /** UI·제어면 표시용 상태. 토큰 값은 절대 포함하지 않는다. */
    public synchronized JSONObject statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("connected", isConnected());
            o.put("mcpUrl", MCP_URL);
            o.put("clientId", CLIENT_ID);
            o.put("authorizedAt", authorizedAtMs);
            o.put("expiresAt", expiresAtMs);
            o.put("scope", scope);
            o.put("expired", isConnected() && System.currentTimeMillis() > expiresAtMs);
            o.put("scopeNote", "공식 콘솔 MCP 도구(업로드·테스트 푸시(bundle_test_push)·"
                    + "검토 신청(bundle_submit_review)·상태 조회·지표 조회(core_metric_details))까지. "
                    + "지표 등록·수정은 콘솔 웹 전용이고, 최종 출시도 웹 콘솔 전용이라 이 연결의 범위 밖이다.");
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    // ------------------------------------------------------------- 인가 시작

    /** PKCE 쌍과 state를 만들어 pending에 저장하고 인가 URL을 돌려준다. */
    public synchronized String beginAuth(String redirectUri) throws Exception {
        String verifier = base64Url(randomBytes(32));
        String challenge = base64Url(sha256(verifier));
        String state = base64Url(randomBytes(16));
        JSONObject p = new JSONObject();
        p.put("state", state);
        p.put("verifier", verifier);
        p.put("redirectUri", redirectUri);
        p.put("createdAt", System.currentTimeMillis());
        writeFile(pendingFile, p.toString());
        return AUTHORIZE_ENDPOINT
                + "?response_type=code"
                + "&client_id=" + enc(CLIENT_ID)
                + "&redirect_uri=" + enc(redirectUri)
                + "&scope=openid"
                + "&state=" + enc(state)
                + "&code_challenge=" + enc(challenge)
                + "&code_challenge_method=S256";
    }

    /**
     * 콜백(루프백 HTTP 또는 앱 스킴 인텐트)에서 받은 code·state를 처리한다.
     * 성공하면 토큰을 교환·저장하고 true를 돌려준다.
     */
    public synchronized boolean handleCallback(String code, String state, String error)
            throws Exception {
        if (error != null && !error.isEmpty()) {
            throw new Exception("authorization failed: " + error);
        }
        if (code == null || code.isEmpty()) throw new Exception("missing code");
        JSONObject p = readFile(pendingFile);
        if (p == null) throw new Exception("no pending authorization");
        if (!p.optString("state", "").equals(state)) throw new Exception("state mismatch");
        if (System.currentTimeMillis() - p.optLong("createdAt", 0) > 10 * 60 * 1000) {
            throw new Exception("authorization request expired");
        }
        String form = "grant_type=authorization_code"
                + "&code=" + enc(code)
                + "&redirect_uri=" + enc(p.optString("redirectUri", ""))
                + "&client_id=" + enc(CLIENT_ID)
                + "&code_verifier=" + enc(p.optString("verifier", ""));
        JSONObject res = postForm(TOKEN_ENDPOINT, form);
        applyTokenResponse(res);
        pendingFile.delete();
        return true;
    }

    public synchronized void clear() {
        accessToken = "";
        refreshToken = "";
        expiresAtMs = 0;
        authorizedAtMs = 0;
        scope = "";
        tokenFile.delete();
        pendingFile.delete();
    }

    // ------------------------------------------------------------- 토큰 사용

    /** 유효한 액세스 토큰. 만료가 가까우면 refresh를 시도한다. 없으면 null. */
    public synchronized String validAccessToken() throws Exception {
        if (accessToken.isEmpty()) return null;
        if (System.currentTimeMillis() < expiresAtMs - 60_000) return accessToken;
        if (refreshToken.isEmpty()) return accessToken;
        String form = "grant_type=refresh_token"
                + "&refresh_token=" + enc(refreshToken)
                + "&client_id=" + enc(CLIENT_ID);
        JSONObject res = postForm(TOKEN_ENDPOINT, form);
        applyTokenResponse(res);
        return accessToken;
    }

    /**
     * 콘솔 MCP 도구 호출 프록시. initialize 핸드셰이크 후 tools/call을 보낸다.
     * 도구 이름은 공식 콘솔 MCP가 정본이다 (예: bundle_upload, miniapp_get_status).
     */
    public JSONObject callConsoleTool(String name, JSONObject arguments) throws Exception {
        String token = validAccessToken();
        if (token == null) throw new Exception("console not authorized");
        JSONObject init = new JSONObject();
        init.put("jsonrpc", "2.0");
        init.put("id", 1);
        init.put("method", "initialize");
        JSONObject ip = new JSONObject();
        ip.put("protocolVersion", "2025-03-26");
        ip.put("capabilities", new JSONObject());
        JSONObject ci = new JSONObject();
        ci.put("name", "miniapp-test-shell");
        ci.put("version", "0.2.0");
        ip.put("clientInfo", ci);
        init.put("params", ip);
        postJson(MCP_URL, init, token); // 핸드셰이크 (결과는 세션 유지가 없어도 무해)
        JSONObject call = new JSONObject();
        call.put("jsonrpc", "2.0");
        call.put("id", 2);
        call.put("method", "tools/call");
        JSONObject cp = new JSONObject();
        cp.put("name", name);
        cp.put("arguments", arguments != null ? arguments : new JSONObject());
        call.put("params", cp);
        return postJson(MCP_URL, call, token);
    }

    /** 콘솔 MCP 도구 목록 (연결 확인·워크스페이스 표시에 쓴다). */
    public JSONObject listConsoleTools() throws Exception {
        String token = validAccessToken();
        if (token == null) throw new Exception("console not authorized");
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", 1);
        req.put("method", "tools/list");
        req.put("params", new JSONObject());
        return postJson(MCP_URL, req, token);
    }

    // ------------------------------------------------------------- 내부

    private void applyTokenResponse(JSONObject res) throws Exception {
        String at = res.optString("access_token", "");
        if (at.isEmpty()) {
            throw new Exception("token response missing access_token: "
                    + res.optString("error", "unknown"));
        }
        accessToken = at;
        String rt = res.optString("refresh_token", "");
        if (!rt.isEmpty()) refreshToken = rt;
        long expiresIn = res.optLong("expires_in", 3600);
        expiresAtMs = System.currentTimeMillis() + expiresIn * 1000;
        authorizedAtMs = System.currentTimeMillis();
        scope = res.optString("scope", "openid");
        save();
    }

    private void save() {
        try {
            JSONObject o = new JSONObject();
            o.put("accessToken", accessToken);
            o.put("refreshToken", refreshToken);
            o.put("expiresAt", expiresAtMs);
            o.put("authorizedAt", authorizedAtMs);
            o.put("scope", scope);
            writeFile(tokenFile, o.toString());
        } catch (Exception ignored) {
        }
    }

    private void load() {
        JSONObject o = readFile(tokenFile);
        if (o == null) return;
        accessToken = o.optString("accessToken", "");
        refreshToken = o.optString("refreshToken", "");
        expiresAtMs = o.optLong("expiresAt", 0);
        authorizedAtMs = o.optLong("authorizedAt", 0);
        scope = o.optString("scope", "");
    }

    private static JSONObject postForm(String url, String form) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        byte[] body = form.getBytes("UTF-8");
        try (OutputStream os = c.getOutputStream()) {
            os.write(body);
        }
        return readJsonResponse(c);
    }

    private static JSONObject postJson(String url, JSONObject payload, String bearer)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept", "application/json, text/event-stream");
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
        byte[] body = payload.toString().getBytes("UTF-8");
        try (OutputStream os = c.getOutputStream()) {
            os.write(body);
        }
        return readJsonResponse(c);
    }

    private static JSONObject readJsonResponse(HttpURLConnection c) throws Exception {
        int code = c.getResponseCode();
        java.io.InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
        }
        String text = sb.toString().trim();
        // Streamable HTTP는 SSE로 답할 수도 있다 — data: 줄의 JSON을 뽑는다.
        if (text.startsWith("event:") || text.contains("\ndata:")) {
            for (String line : text.split("\n")) {
                if (line.startsWith("data:")) {
                    String json = line.substring(5).trim();
                    if (json.startsWith("{")) return new JSONObject(json);
                }
            }
        }
        if (text.isEmpty()) {
            if (code >= 400) throw new Exception("HTTP " + code + " (empty body)");
            return new JSONObject();
        }
        JSONObject o = new JSONObject(text);
        if (code >= 400) {
            String err = o.optString("error", "");
            if (err.isEmpty()) {
                JSONObject e = o.optJSONObject("error");
                if (e != null) err = e.optString("message", e.toString());
            }
            throw new Exception("HTTP " + code + ": " + err);
        }
        return o;
    }

    private static void writeFile(File f, String content) throws Exception {
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes("UTF-8"));
        }
    }

    private static JSONObject readFile(File f) {
        if (f == null || !f.exists()) return null;
        try {
            byte[] buf = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int off = 0;
                while (off < buf.length) {
                    int n = fis.read(buf, off, buf.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            return new JSONObject(new String(buf, "UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static byte[] sha256(String s) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));
    }

    private static String base64Url(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    /** 디버그용 — 토큰 파일에 남은 키 이름만 (값은 내보내지 않는다). */
    public synchronized String debugKeyNames() {
        JSONObject o = readFile(tokenFile);
        if (o == null) return "(none)";
        StringBuilder sb = new StringBuilder();
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(it.next());
        }
        return sb.toString();
    }
}
