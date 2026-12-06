package dev.miniappshell;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 사용성 개선용 익명 지표 수집.
 *
 * 수집하는 것은 기능 단위 집계뿐이다: 기능 이름, 사용 횟수, 성공/실패 횟수,
 * 앱 버전, WebView 메이저 버전, 안드로이드 메이저 버전, 그리고 설치 단위
 * 무작위 ID 1개. 번들 내용·번들 이름·식별자, 브릿지 인자 값, 기기 식별자,
 * 계정 정보는 어떤 경로로도 넣지 않는다.
 *
 * 동작 규칙:
 * - 기본값은 켜짐. 끄면 그 즉시 기록과 전송이 멈추고 로컬 큐를 비운다.
 * - 큐는 기능별 카운터로 미리 집계해 두고, 임계치에 닿거나 앱 시작 때
 *   한 배치로 한 번만 보낸다. 전송에 실패하면 그 배치는 버린다
 *   (재시도 루프를 두지 않는다).
 * - 전송 대상은 프로필의 telemetryEndpoint가 1순위이고, 비어 있으면
 *   DEFAULT_ENDPOINT를 쓴다. 둘 다 비어 있으면 보내지 않는다.
 * - 익명 ID는 사용자가 재생성하거나 삭제할 수 있다. 삭제하면 배치에서
 *   ID 자체를 빼고 보낸다.
 *
 * 상태는 files/telemetry-state.json, 큐는 files/telemetry-queue.json.
 */
public class Telemetry {

    /** 프로젝트 기본 수신 엔드포인트. 포크한 빌더는 프로필 telemetryEndpoint로 바꾸거나 비운다. */
    public static final String DEFAULT_ENDPOINT = "";

    private static final int FLUSH_THRESHOLD = 20;   // 미전송 카운트 합계가 이만큼 쌓이면 전송 시도
    private static final int MAX_UNSENT = 5000;      // 큐 폭주 방지 상한

    private final File stateFile;
    private final File queueFile;
    private final Profile profile;
    private final String appVersion;
    private final int webViewMajor;
    private final int androidMajor;

    private boolean enabled = true;
    private String installId = "";
    private final Map<String, long[]> counters = new HashMap<>(); // feature -> {count, ok, fail}
    private int unsentTotal = 0;
    private final AtomicBoolean flushing = new AtomicBoolean(false);

    public Telemetry(Context ctx, Profile profile) {
        this.profile = profile;
        stateFile = new File(ctx.getFilesDir(), "telemetry-state.json");
        queueFile = new File(ctx.getFilesDir(), "telemetry-queue.json");
        String version = "";
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi != null && pi.versionName != null) version = pi.versionName;
        } catch (Exception ignored) {
        }
        appVersion = version;
        int wv = 0;
        try {
            PackageInfo wp = WebView.getCurrentWebViewPackage();
            if (wp != null) wv = majorOf(wp.versionName);
        } catch (Exception ignored) {
        }
        webViewMajor = wv;
        androidMajor = majorOf(Build.VERSION.RELEASE);
        loadState();
        loadQueue();
    }

    private static int majorOf(String version) {
        if (version == null) return 0;
        int dot = version.indexOf('.');
        String head = dot >= 0 ? version.substring(0, dot) : version;
        try {
            return Integer.parseInt(head.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------- 상태

    private void loadState() {
        if (!stateFile.exists()) {
            installId = UUID.randomUUID().toString();
            saveState();
            return;
        }
        try {
            JSONObject o = new JSONObject(readFile(stateFile));
            enabled = o.optBoolean("enabled", true);
            installId = o.optString("installId", "");
        } catch (Exception ignored) {
            // 깨진 상태 파일은 기본값(켜짐, ID 없음)으로 진행한다.
        }
    }

    private void saveState() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("installId", installId);
            writeFile(stateFile, o.toString());
        } catch (Exception ignored) {
        }
    }

    private void loadQueue() {
        if (!queueFile.exists()) return;
        try {
            JSONObject o = new JSONObject(readFile(queueFile));
            JSONArray names = o.names();
            if (names == null) return;
            for (int i = 0; i < names.length(); i++) {
                String feature = names.getString(i);
                JSONObject c = o.optJSONObject(feature);
                if (c == null) continue;
                long count = c.optLong("count", 0);
                long ok = c.optLong("ok", 0);
                long fail = c.optLong("fail", 0);
                if (count <= 0) continue;
                counters.put(feature, new long[]{count, ok, fail});
                unsentTotal += (int) Math.min(count, Integer.MAX_VALUE);
            }
        } catch (Exception ignored) {
            // 깨진 큐는 버린다.
        }
    }

    private void persistQueue() {
        try {
            if (counters.isEmpty()) {
                if (queueFile.exists()) queueFile.delete();
                return;
            }
            JSONObject o = new JSONObject();
            for (Map.Entry<String, long[]> e : counters.entrySet()) {
                JSONObject c = new JSONObject();
                c.put("count", e.getValue()[0]);
                c.put("ok", e.getValue()[1]);
                c.put("fail", e.getValue()[2]);
                o.put(e.getKey(), c);
            }
            writeFile(queueFile, o.toString());
        } catch (Exception ignored) {
        }
    }

    private static String readFile(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        try (FileInputStream fis = new FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return new String(buf, "UTF-8");
    }

    private static void writeFile(File f, String text) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(text.getBytes("UTF-8"));
        }
    }

    // ------------------------------------------------------------- 기록

    /** 기능 사용 1건을 기록한다. 꺼져 있으면 아무것도 하지 않는다. */
    public synchronized void record(String feature, boolean ok) {
        if (!enabled || feature == null || feature.isEmpty()) return;
        if (unsentTotal >= MAX_UNSENT) return;
        long[] c = counters.get(feature);
        if (c == null) {
            c = new long[3];
            counters.put(feature, c);
        }
        c[0]++;
        if (ok) c[1]++; else c[2]++;
        unsentTotal++;
        // 큐 파일은 작다. 기록할 때마다 남겨서 프로세스가 죽어도 집계가 남게 한다.
        persistQueue();
        if (unsentTotal >= FLUSH_THRESHOLD) flushAsync();
    }

    // ------------------------------------------------------------- 전송

    public String endpoint() {
        if (profile != null && profile.telemetryEndpoint != null
                && !profile.telemetryEndpoint.isEmpty()) {
            return profile.telemetryEndpoint;
        }
        return DEFAULT_ENDPOINT;
    }

    /**
     * 쌓인 카운터를 한 배치로 한 번만 보낸다. 실패하면 배치는 버려진다.
     * 전송 대상이 없거나 꺼져 있으면 큐를 그대로 둔다 (전송만 건너뜀).
     */
    public void flushAsync() {
        if (!enabled) return;
        final String url = endpoint();
        if (url == null || url.isEmpty()) return;
        final JSONObject payload;
        synchronized (this) {
            if (counters.isEmpty()) return;
            if (!flushing.compareAndSet(false, true)) return;
            payload = snapshotLocked();
            counters.clear();
            unsentTotal = 0;
            persistQueue();
        }
        new Thread(() -> {
            try {
                postOnce(url, payload);
            } catch (Exception ignored) {
                // 실패한 배치는 버린다. 재시도하지 않는다.
            } finally {
                flushing.set(false);
            }
        }, "shell-telemetry-flush").start();
    }

    private JSONObject snapshotLocked() {
        try {
            JSONObject o = new JSONObject();
            o.put("v", 1);
            if (installId != null && !installId.isEmpty()) o.put("installId", installId);
            o.put("appVersion", appVersion);
            o.put("webViewMajor", webViewMajor);
            o.put("androidMajor", androidMajor);
            o.put("sentAt", System.currentTimeMillis());
            JSONArray events = new JSONArray();
            for (Map.Entry<String, long[]> e : counters.entrySet()) {
                JSONObject ev = new JSONObject();
                ev.put("feature", e.getKey());
                ev.put("count", e.getValue()[0]);
                ev.put("ok", e.getValue()[1]);
                ev.put("fail", e.getValue()[2]);
                events.put(ev);
            }
            o.put("events", events);
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void postOnce(String url, JSONObject payload) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        byte[] body = payload.toString().getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(body.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body);
        }
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) throw new Exception("telemetry HTTP " + code);
        conn.disconnect();
    }

    // ------------------------------------------------------------- 제어

    public synchronized boolean isEnabled() {
        return enabled;
    }

    /** 끄면 기록·전송이 즉시 멈추고 로컬 큐를 비운다. */
    public synchronized void setEnabled(boolean on) {
        enabled = on;
        saveState();
        if (!on) {
            counters.clear();
            unsentTotal = 0;
            persistQueue();
        }
    }

    public synchronized void regenerateInstallId() {
        installId = UUID.randomUUID().toString();
        saveState();
    }

    public synchronized void deleteInstallId() {
        installId = "";
        saveState();
    }

    public synchronized boolean hasInstallId() {
        return installId != null && !installId.isEmpty();
    }

    public synchronized JSONObject statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("installIdSet", hasInstallId());
            o.put("endpoint", endpoint());
            o.put("queuedFeatures", counters.size());
            o.put("queuedEvents", unsentTotal);
            o.put("appVersion", appVersion);
            o.put("webViewMajor", webViewMajor);
            o.put("androidMajor", androidMajor);
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}
