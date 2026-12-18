package dev.miniappshell;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 순위 조회 클라이언트 — 콘솔 화면 순위 탭과 MCP 도구 get_rankings 공용.
 *
 * 서버 계약 (순위 서버 Phase 1):
 * 1) POST /v1/auth/token {app_signature_sha256, client_id} → {token, expires_at}
 * 2) GET /v1/rankings/current?surface=top100 헤더:
 *    Authorization: Bearer <token>, X-Timestamp(초), X-Nonce,
 *    X-Signature = hex(HMAC-SHA256(key=token,
 *      msg="GET\n<pathname+search>\n<timestamp>\n<nonce>"))
 * 응답은 captured_at + source "observed" + entries + pinned(고정 앱)를 담는다.
 *
 * 접속 설정은 프로필이 정본이다. rankingServerUrl이 비어 있으면 내장
 * 기본 서버(DEFAULT_SERVER_URL)를 쓰고, 프로필에 값이 있으면 그 값이
 * 우선한다. rankingAppSignature가 비어 있으면 앱 자기 서명 지문을
 * 런타임에 계산해 보낸다. 지문은 공개 정보이며 접근 통제가 아니라
 * 남용 방지·레이트리밋 식별용이다. 서버 주소는 https를 강제한다
 * (http는 루프백 로컬 개발만 예외 — 토큰 평문 전송 방지).
 *
 * 오프라인 폴백: 마지막 성공 응답을 files/rankings-cache-<surface>.json에
 * tmp+rename 원자 교체로 남기고, 조회 실패 시 그 데이터 + 기준 시각을
 * stale 표시와 함께 돌려준다.
 * 순위 조회는 텔레메트리에 포함하지 않는다.
 */
public class RankingClient {

    // 내장 기본 순위 서버. 프로필 rankingServerUrl이 비어 있으면 이 주소를
    // 쓰고, 프로필에 값이 있으면 그 값이 우선한다. 주소는 공개 정보이고
    // 비밀은 들어가지 않는다 (인증은 앱 서명 지문 + 단기 토큰).
    public static final String DEFAULT_SERVER_URL =
            "https://toss-ranking-server.k45414254.workers.dev";

    private final Context ctx;
    private final Profile profile;
    private String token = "";
    private long tokenExpiresAtSec = 0;

    public RankingClient(Context ctx, Profile profile) {
        this.ctx = ctx.getApplicationContext();
        this.profile = profile;
    }

    public boolean isConfigured() {
        return !serverUrl().isEmpty();
    }

    private String serverUrl() {
        String u = profile.rankingServerUrl == null ? "" : profile.rankingServerUrl.trim();
        if (u.isEmpty()) u = DEFAULT_SERVER_URL;
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /**
     * 현재 순위를 돌려준다. 서버 응답 원본에 stale(캐시 여부)·fetched_at(ms)을
     * 붙인다. 조회 실패 + 캐시 있음이면 캐시를 stale=true로, 캐시도 없으면 예외.
     */
    public synchronized JSONObject fetchOrCache(String surface) throws Exception {
        String s = (surface == null || surface.isEmpty()) ? "top100" : surface;
        try {
            JSONObject data = fetchCurrent(s);
            long now = System.currentTimeMillis();
            saveCache(s, data, now);
            data.put("stale", false);
            data.put("fetched_at", now);
            return data;
        } catch (Exception e) {
            JSONObject cached = loadCache(s);
            if (cached == null) throw e;
            JSONObject data = cached.getJSONObject("data");
            data.put("stale", true);
            data.put("fetched_at", cached.optLong("fetchedAt", 0));
            data.put("stale_reason", String.valueOf(e.getMessage()));
            return data;
        }
    }

    private JSONObject fetchCurrent(String surface) throws Exception {
        String base = serverUrl();
        if (base.isEmpty()) {
            throw new Exception("순위 서버가 설정되지 않았어요 (프로필 rankingServerUrl)");
        }
        requireSecureBase(base);
        String path = "/v1/rankings/current?surface=" + URLEncoder.encode(surface, "UTF-8");
        try {
            return signedGet(base, path);
        } catch (HttpError e) {
            if (e.code != 401) throw e;
            // 토큰 만료·무효면 한 번만 새로 받아 재시도한다.
            token = "";
            tokenExpiresAtSec = 0;
            return signedGet(base, path);
        }
    }

    /**
     * 토큰이 평문으로 나가지 않게 스킴을 강제한다. https만 허용하고,
     * http는 로컬 개발용 루프백(127.0.0.1·localhost·::1)만 예외다.
     */
    private static void requireSecureBase(String base) throws Exception {
        URL url;
        try {
            url = new URL(base);
        } catch (Exception e) {
            throw new Exception("순위 서버 주소 형식이 잘못됐어요: " + base);
        }
        String scheme = url.getProtocol();
        if ("https".equalsIgnoreCase(scheme)) return;
        String host = url.getHost() == null ? "" : url.getHost();
        boolean loopback = "127.0.0.1".equals(host)
                || "localhost".equalsIgnoreCase(host)
                || "::1".equals(host);
        if ("http".equalsIgnoreCase(scheme) && loopback) return;
        throw new Exception("순위 서버 주소는 https여야 해요"
                + " (http는 루프백만 허용): " + base);
    }

    private JSONObject signedGet(String base, String path) throws Exception {
        String t = validToken(base);
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = hex(randomBytes(12));
        String msg = "GET\n" + path + "\n" + ts + "\n" + nonce;
        HttpURLConnection c = open(base + path);
        c.setRequestMethod("GET");
        c.setRequestProperty("Authorization", "Bearer " + t);
        c.setRequestProperty("X-Timestamp", ts);
        c.setRequestProperty("X-Nonce", nonce);
        c.setRequestProperty("X-Signature", hmacHex(t, msg));
        return readJson(c);
    }

    private String validToken(String base) throws Exception {
        long nowSec = System.currentTimeMillis() / 1000;
        if (!token.isEmpty() && nowSec < tokenExpiresAtSec - 60) return token;
        JSONObject body = new JSONObject();
        body.put("app_signature_sha256", appSignature());
        body.put("client_id", "miniapp-test-shell");
        HttpURLConnection c = open(base + "/v1/auth/token");
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = c.getOutputStream()) {
            os.write(bytes);
        }
        JSONObject res = readJson(c);
        token = res.optString("token", "");
        tokenExpiresAtSec = res.optLong("expires_at", nowSec + 3600);
        if (token.isEmpty()) throw new Exception("토큰 응답이 비었어요");
        return token;
    }

    /** 프로필 지정값이 있으면 그 값, 없으면 앱 자기 서명 인증서 SHA-256 지문. */
    private String appSignature() throws Exception {
        String configured = profile.rankingAppSignature == null
                ? "" : profile.rankingAppSignature.trim();
        if (!configured.isEmpty()) return configured;
        PackageManager pm = ctx.getPackageManager();
        Signature[] sigs;
        if (Build.VERSION.SDK_INT >= 28) {
            PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            sigs = pi.signingInfo != null ? pi.signingInfo.getApkContentsSigners() : null;
        } else {
            @SuppressWarnings("deprecation")
            PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(),
                    PackageManager.GET_SIGNATURES);
            @SuppressWarnings("deprecation")
            Signature[] legacy = pi.signatures;
            sigs = legacy;
        }
        if (sigs == null || sigs.length == 0) throw new Exception("앱 서명을 읽지 못했어요");
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
        return hex(digest).toUpperCase(Locale.US);
    }

    // ------------------------------------------------------------- 캐시

    private File cacheFile(String surface) {
        String safe = surface.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(ctx.getFilesDir(), "rankings-cache-" + safe + ".json");
    }

    private void saveCache(String surface, JSONObject data, long fetchedAt) {
        File tmp = null;
        try {
            JSONObject o = new JSONObject();
            o.put("fetchedAt", fetchedAt);
            o.put("data", data);
            File target = cacheFile(surface);
            // tmp에 다 쓰고 rename으로 교체한다. 쓰기 중 프로세스가 죽어도
            // 기존 캐시가 반쯤 덮인 파일로 깨지지 않는다.
            tmp = new File(target.getParentFile(), target.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(o.toString().getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
            }
        } catch (Exception ignored) {
            if (tmp != null) tmp.delete();
            // 캐시 저장 실패는 조회 결과를 막지 않는다.
        }
    }

    private JSONObject loadCache(String surface) {
        try {
            File f = cacheFile(surface);
            if (!f.exists()) return null;
            byte[] buf = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int off = 0;
                while (off < buf.length) {
                    int n = fis.read(buf, off, buf.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            JSONObject o = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            return o.optJSONObject("data") != null ? o : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------- HTTP

    private static class HttpError extends Exception {
        final int code;

        HttpError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        return c;
    }

    private static JSONObject readJson(HttpURLConnection c) throws Exception {
        int code = c.getResponseCode();
        java.io.InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
        }
        String text = sb.toString().trim();
        if (code >= 400) {
            String detail = text;
            try {
                JSONObject o = new JSONObject(text);
                detail = o.optString("detail", o.optString("error", text));
            } catch (Exception ignored) {
            }
            throw new HttpError(code, "HTTP " + code + ": " + detail);
        }
        if (text.isEmpty()) throw new Exception("빈 응답");
        return new JSONObject(text);
    }

    private static String hmacHex(String key, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return hex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }
}
