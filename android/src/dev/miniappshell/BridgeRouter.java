package dev.miniappshell;

import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.location.LocationListener;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 브릿지 라우터 — 명세 2절 3번 구성 요소.
 *
 * 와이어 규약 (공개 SDK @apps-in-toss/web-framework 3.9.0 소스·타입 정의와
 * 우리 앱 실측이 정본):
 * - 페이지→셸: ReactNativeWebView.postMessage 로
 *   {type:"bridge", body:{method, eventId, args}, bridgeId} JSON 문자열.
 * - 셸→페이지 응답: 그 bridgeId의 emitter에 method + "-" + eventId 이벤트로
 *   (data, throwOccurred) 전달. 에러는 호스트 직렬화 형태
 *   {__instanceof:"Error", name, message} 로 보내면 SDK가 Error로 복원한다.
 * - 셸→페이지 이벤트: 같은 emitter의 "postMessage/appsInTossEvent" 채널로
 *   envelope {subscriptionId, kind:"event"|"error", payload} 전달.
 * - 구독은 __subscribeAppEvent / __unsubscribeAppEvent 브릿지 호출로 들어온다.
 *
 * 포팅 범위: 명세 3.1 순서 1 + 3.2 순서 2 (기기 로컬 실동작) + 3.3 순서 3
 * (서버·계정 목업). 목업 값은 전부 Profile (files/profile.json) 이 정본이다.
 */
public class BridgeRouter {

    public interface AlbumPickCallback {
        void onPicked(List<Uri> uris);
        void onCancelled();
    }

    public interface CameraCallback {
        void onCaptured(Uri uri);
        void onCancelled();
    }

    /** 시스템 연락처 피커 결과. 개인정보는 넘기지 않고 선택 개수만 돌려준다. 3-19용. */
    public interface ContactsPickCallback {
        void onPicked(int count);
        void onCancelled();
    }

    /** 단일 런타임 권한 요청의 결과 콜백. 3-24 알림 동의용. */
    public interface PermissionResultCallback {
        void onResult(boolean granted);
    }

    public interface Host {
        void emitToPage(String bridgeId, String eventName, String dataJson, boolean throwOccurred);

        /** 안드로이드 시스템 공유 시트(ACTION_SEND chooser)를 띄운다. 1-07·3-21 공용. */
        void showSharePanel(String message);

        /** 가짜 전면 광고를 띄운다. 닫히면 onClosed가 불린다. */
        void showFakeAd(String adGroupId, Runnable onClosed);

        void dismissFakeAd();

        void closeMiniappView();

        void toast(String msg);

        // ---- 2단계: 기기·화면 실동작 표면 ----
        void openExternalUrl(String url);

        /** 목업 패널 (리뷰 요청·리더보드 등). 닫히면 onClose. */
        void showMockPanel(String title, String body, Runnable onClose);

        /** PDF 뷰어. Base64 디코드된 PDF 바이트를 네이티브 PdfRenderer로 보여준다.
         * 닫히면 onClosed, 열 수 없으면 onError — 각각 'CLOSE' 응답 / Error 응답으로 잇는다. */
        interface PdfViewerCallback {
            void onClosed();
            void onError(String message);
        }

        void openPdfViewer(byte[] pdfData, String fileName, PdfViewerCallback cb);

        void pickAlbumItems(boolean allowVideo, AlbumPickCallback cb);

        /** 시스템 연락처 피커(ACTION_PICK). 선택 개수만 콜백으로 돌려준다. 3-19용. */
        void pickContacts(ContactsPickCallback cb);

        void captureCamera(CameraCallback cb);

        /** 런타임 권한 요청. 끝나면(승인·거부 무관) onDone. */
        void requestRuntimePermissions(String[] perms, Runnable onDone);

        /** 단일 런타임 권한 요청. 결과를 granted로 돌려준다. 3-24 알림 동의용. */
        void requestSinglePermission(String perm, PermissionResultCallback cb);

        /** Play Core 인앱 리뷰 실 플로우. 끝나면(표시·실패 무관) onDone. 3-23용.
         * 계약은 () => Promise&lt;void&gt;라 실패해도 onDone은 반드시 부른다. */
        void requestInAppReview(Runnable onDone);

        void openAppSettings();

        void applyNavOptions(JSONObject options);

        /** 액세서리 버튼 표시. id가 null이면 제거. */
        void setAccessoryButton(String id, String title);

        void setAwake(boolean enabled);

        void setSecure(boolean enabled);

        void setOrientation(String orientation);

        void evaluatePageJs(String js);

        /** {top,left,right,bottom} 숫자 인셋. */
        JSONObject safeAreaInsetsJson();
    }

    private static class Subscription {
        String id;
        String method;
        String bridgeId;
        JSONObject params;
        Runnable cleanup;
    }

    private final Context ctx;
    private final BridgeLog log;
    private final Profile profile;
    private final Host host;
    private final DeviceBridge device;
    private final Telemetry telemetry;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Subscription> subscriptions = new HashMap<>();
    private final AtomicInteger orderSeq = new AtomicInteger(0);
    // eventLog 인메모리 기록 (모의 tossBridge S5 대조용). 전송하지 않는다.
    private final List<JSONObject> eventLogRecords = new ArrayList<>();
    private static final int MAX_EVENT_LOG = 500;
    // IAP 목업 주문 상태: orderId -> 주문 JSON. 지급 전(pending)과 완료(completed)를 가른다.
    private final Map<String, JSONObject> pendingOrders = new HashMap<>();
    private final Map<String, JSONObject> completedOrders = new HashMap<>();
    private final Map<String, Boolean> admobLoaded = new HashMap<>();

    public BridgeRouter(Context ctx, BridgeLog log, Profile profile, Host host,
                        Telemetry telemetry) {
        this.ctx = ctx;
        this.log = log;
        this.profile = profile;
        this.host = host;
        this.device = new DeviceBridge(ctx);
        this.telemetry = telemetry;
    }

    public DeviceBridge device() {
        return device;
    }

    /** ReactNativeWebView.postMessage 로 들어온 원문 처리. */
    public void onMessage(String raw) {
        if (raw == null) return;
        try {
            JSONObject msg = new JSONObject(raw);
            String type = msg.optString("type", "");
            if ("bridge".equals(type)) {
                JSONObject body = msg.optJSONObject("body");
                if (body == null) return;
                String method = body.optString("method", "");
                String eventId = body.optString("eventId", "");
                String bridgeId = msg.optString("bridgeId", "");
                JSONArray args = body.optJSONArray("args");
                log.add("in", method, summarize(args));
                final JSONArray fArgs = args;
                handler.post(() -> dispatch(method, eventId, fArgs, bridgeId));
            } else if ("getBridgeState".equals(type)) {
                log.add("host", "getBridgeState", "bridgeId=" + msg.optString("bridgeId", ""));
            } else if ("shell-ads".equals(type)) {
                JSONObject body = msg.optJSONObject("body");
                String adsMethod = body != null ? body.optString("method", "ads") : "ads";
                if (telemetry != null) telemetry.record(adsMethod, true);
                log.add("in", body != null ? body.optString("method", "ads") : "ads",
                        body != null ? String.valueOf(body.opt("detail")) : "");
            } else {
                log.add("in", "unknown-type:" + type, raw.length() > 300 ? raw.substring(0, 300) : raw);
            }
        } catch (Exception e) {
            log.add("host", "parse-error", String.valueOf(e.getMessage()));
        }
    }

    private String summarize(JSONArray args) {
        if (args == null) return "";
        String s = args.toString();
        return s.length() > 400 ? s.substring(0, 400) + "…" : s;
    }

    // ------------------------------------------------------------- 응답

    private void respond(String bridgeId, String method, String eventId,
                         String dataJson, boolean throwOccurred) {
        // 익명 지표: 메서드 이름과 성공/실패만 집계한다. 인자 값은 넣지 않는다.
        if (telemetry != null) telemetry.record("bridge." + method, !throwOccurred);
        log.add(throwOccurred ? "err" : "out", method, dataJson == null ? "null" : dataJson);
        host.emitToPage(bridgeId, method + "-" + eventId,
                dataJson == null ? "null" : dataJson, throwOccurred);
    }

    /** 값을 계약 형태 JSON으로 직렬화해 응답한다. String은 문자열 값으로 인용한다. */
    private void respondValue(String bridgeId, String method, String eventId, Object value) {
        String json;
        if (value == null || value == JSONObject.NULL) json = "null";
        else if (value instanceof String) json = JSONObject.quote((String) value);
        else json = value.toString();
        respond(bridgeId, method, eventId, json, false);
    }

    private void respondError(String bridgeId, String method, String eventId, String message) {
        respondErrorNamed(bridgeId, method, eventId, "Error", message);
    }

    private void respondErrorNamed(String bridgeId, String method, String eventId,
                                   String name, String message) {
        try {
            JSONObject err = new JSONObject();
            err.put("__instanceof", "Error");
            err.put("name", name);
            err.put("message", message);
            respond(bridgeId, method, eventId, err.toString(), true);
        } catch (Exception e) {
            respond(bridgeId, method, eventId, "null", true);
        }
    }

    /**
     * 2-14 서버 시각 실측: HTTPS HEAD 응답의 Date 헤더를 읽는다.
     * Date는 응답 생성 시각이라 왕복 시간의 절반을 더해 현재 서버 시각으로 보정한다.
     * 1차(google.com) 실패 시 2차(cloudflare.com)를 시도하고, 둘 다 실패하면
     * 기기 시계로 폴백한다. 새 외부 의존 라이브러리는 쓰지 않는다.
     */
    private long fetchServerTimeMs() {
        String[] urls = {"https://www.google.com/", "https://www.cloudflare.com/"};
        for (String u : urls) {
            HttpURLConnection c = null;
            try {
                long t0 = System.currentTimeMillis();
                c = (HttpURLConnection) new URL(u).openConnection();
                c.setRequestMethod("HEAD");
                c.setConnectTimeout(3000);
                c.setReadTimeout(3000);
                c.setInstanceFollowRedirects(true);
                c.connect();
                long dateMs = c.getHeaderFieldDate("Date", 0);
                long t1 = System.currentTimeMillis();
                if (dateMs > 0) {
                    long serverTime = dateMs + (t1 - t0) / 2;
                    log.add("host", "serverTime", u + " Date → " + serverTime);
                    return serverTime;
                }
                log.add("host", "serverTime", u + " 응답에 Date 헤더 없음");
            } catch (Exception e) {
                log.add("host", "serverTime", u + " 조회 실패: " + e.getMessage());
            } finally {
                if (c != null) c.disconnect();
            }
        }
        log.add("host", "serverTime", "조회 실패 — 기기 시계 폴백");
        return System.currentTimeMillis();
    }

    /** API 24+ NotificationManager.areNotificationsEnabled() 래퍼.
     *  API 33 미만의 3-24 판정용. 매니저를 못 얻으면 허용으로 본다. */
    private boolean notificationsEnabled() {
        if (Build.VERSION.SDK_INT < 24) return true;
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm == null || nm.areNotificationsEnabled();
        } catch (Exception e) {
            return true;
        }
    }

    private void fireEvent(Subscription sub, JSONObject payload) {
        fireEventRaw(sub, payload == null ? "null" : payload.toString());
    }

    /** 인메모리 eventLog 기록을 돌려준다. logName이 비어 있지 않으면 그 이름만 거른다. */
    public JSONArray eventLogSnapshot(String logName) {
        JSONArray arr = new JSONArray();
        synchronized (eventLogRecords) {
            for (JSONObject rec : eventLogRecords) {
                if (logName != null && !logName.isEmpty()
                        && !logName.equals(rec.optString("log_name", ""))) continue;
                arr.put(rec);
            }
        }
        return arr;
    }

    /** 인메모리 eventLog 기록을 비운다. 브릿지 로그 파일은 지우지 않는다. */
    public void clearEventLog() {
        synchronized (eventLogRecords) {
            eventLogRecords.clear();
        }
    }

    /**
     * 3-22 trackViral 기록. 서버 추적은 없으므로 eventLog와 같은 인메모리
     * 스토어에 log_name="trackViral"로 적재한다 (get_event_log 대조 가능).
     */
    public void recordTrackViral(JSONObject arg0) {
        try {
            JSONObject rec = new JSONObject();
            rec.put("ts", System.currentTimeMillis());
            rec.put("log_name", "trackViral");
            rec.put("log_type", "viral");
            rec.put("params", arg0 == null ? new JSONObject() : arg0);
            synchronized (eventLogRecords) {
                eventLogRecords.add(rec);
                while (eventLogRecords.size() > MAX_EVENT_LOG) {
                    eventLogRecords.remove(0);
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------- 3-30 리더보드 로컬 기록
    // 서버 리더보드는 없다. 점수를 기기 로컬 최고기록으로 저장하고,
    // 파싱 불가 점수는 계약 상태코드 UNPARSABLE_SCORE로 돌려준다.

    private android.content.SharedPreferences gamePrefs() {
        return ctx.getSharedPreferences("shell-game", Context.MODE_PRIVATE);
    }

    /** 점수 제출. 계약 상태코드(SUCCESS|UNPARSABLE_SCORE)를 돌려준다. */
    public String submitLeaderboardScore(String scoreText) {
        double score;
        try {
            score = Double.parseDouble(scoreText == null ? "" : scoreText.trim());
        } catch (Exception e) {
            return "UNPARSABLE_SCORE";
        }
        if (Double.isNaN(score) || Double.isInfinite(score)) return "UNPARSABLE_SCORE";
        android.content.SharedPreferences p = gamePrefs();
        double best = Double.longBitsToDouble(
                p.getLong("leaderboardBestBits", Double.doubleToRawLongBits(Double.NaN)));
        android.content.SharedPreferences.Editor ed = p.edit();
        if (Double.isNaN(best) || score > best) {
            ed.putLong("leaderboardBestBits", Double.doubleToRawLongBits(score));
        }
        ed.putLong("leaderboardLastBits", Double.doubleToRawLongBits(score));
        ed.putInt("leaderboardSubmitCount", p.getInt("leaderboardSubmitCount", 0) + 1);
        ed.putLong("leaderboardUpdatedAt", System.currentTimeMillis());
        ed.apply();
        return "SUCCESS";
    }

    /** 로컬 최고기록. 제출 이력이 없으면 NaN. */
    public double leaderboardBest() {
        return Double.longBitsToDouble(gamePrefs().getLong(
                "leaderboardBestBits", Double.doubleToRawLongBits(Double.NaN)));
    }

    public int leaderboardSubmitCount() {
        return gamePrefs().getInt("leaderboardSubmitCount", 0);
    }

    /**
     * 내장 케이스용 자가 테스트. 실기록을 스냅샷했다가 테스트 제출 뒤
     * 그대로 복원해, 케이스 실행이 로컬 최고기록을 오염시키지 않는다.
     * 반환: {okStatus, badStatus, bestDuring, restoredBestBits}
     * restoredBestBits는 복원 뒤 최고기록의 raw bits (이력 없으면 NaN bits).
     */
    public JSONObject leaderboardSelfTest() throws Exception {
        android.content.SharedPreferences p = gamePrefs();
        String[] longKeys = {"leaderboardBestBits", "leaderboardLastBits",
                "leaderboardUpdatedAt"};
        java.util.Map<String, Long> savedLongs = new java.util.HashMap<>();
        for (String k : longKeys) {
            if (p.contains(k)) savedLongs.put(k, p.getLong(k, 0L));
        }
        boolean hadCount = p.contains("leaderboardSubmitCount");
        int savedCount = p.getInt("leaderboardSubmitCount", 0);
        try {
            String okStatus = submitLeaderboardScore("12345");
            String badStatus = submitLeaderboardScore("not-a-score");
            double bestDuring = leaderboardBest();
            JSONObject o = new JSONObject();
            o.put("okStatus", okStatus);
            o.put("badStatus", badStatus);
            o.put("bestDuringBits", Double.doubleToRawLongBits(bestDuring));
            return o;
        } finally {
            android.content.SharedPreferences.Editor ed = p.edit();
            for (String k : longKeys) {
                if (savedLongs.containsKey(k)) ed.putLong(k, savedLongs.get(k));
                else ed.remove(k);
            }
            if (hadCount) ed.putInt("leaderboardSubmitCount", savedCount);
            else ed.remove("leaderboardSubmitCount");
            ed.commit();
        }
    }

    static String formatScore(double v) {
        if (v == Math.floor(v) && !Double.isInfinite(v)) {
            return String.valueOf((long) v);
        }
        return String.valueOf(v);
    }

    private void fireEventRaw(Subscription sub, String payloadJson) {
        try {
            JSONObject env = new JSONObject();
            env.put("subscriptionId", sub.id);
            env.put("kind", "event");
            env.put("payload", new JSONObject("{\"v\":" + payloadJson + "}").opt("v"));
            log.add("event", sub.method, payloadJson);
            host.emitToPage(sub.bridgeId, "postMessage/appsInTossEvent", env.toString(), false);
        } catch (Exception e) {
            log.add("host", "fire-error", String.valueOf(e.getMessage()));
        }
    }

    // ------------------------------------------------------------- 디스패치

    private void dispatch(String method, String eventId, JSONArray args, String bridgeId) {
        JSONObject arg0 = args != null && args.length() > 0 ? args.optJSONObject(0) : null;
        Object raw0 = args != null && args.length() > 0 ? args.opt(0) : null;
        switch (method) {
            case "__subscribeAppEvent": {
                if (arg0 == null) {
                    respondError(bridgeId, method, eventId, "subscribe: missing params");
                    return;
                }
                Subscription sub = new Subscription();
                sub.id = arg0.optString("subscriptionId", "");
                sub.method = arg0.optString("method", "");
                sub.params = arg0.optJSONObject("params");
                sub.bridgeId = bridgeId;
                subscriptions.put(sub.id, sub);
                log.add("host", "subscribe", sub.method + " sub=" + sub.id);
                respond(bridgeId, method, eventId, "null", false);
                onSubscribed(sub);
                break;
            }
            case "__unsubscribeAppEvent": {
                if (arg0 != null) {
                    Subscription removed = subscriptions.remove(arg0.optString("subscriptionId", ""));
                    if (removed != null) {
                        log.add("host", "unsubscribe", removed.method);
                        if (removed.cleanup != null) removed.cleanup.run();
                    }
                }
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "eventLog": {
                // Analytics.log/screen/impression/click 4건이 전부 이 와이어로 온다.
                // sandbox 정본 거동대로 전송 없이 로그에만 적재한다 (명세 3.1).
                // S5 대조용으로 페이로드를 인메모리에도 기록한다 (get_event_log).
                if (arg0 != null) {
                    try {
                        JSONObject rec = new JSONObject();
                        rec.put("ts", System.currentTimeMillis());
                        rec.put("log_name", arg0.optString("log_name", ""));
                        rec.put("log_type", arg0.optString("log_type", ""));
                        JSONObject params = arg0.optJSONObject("params");
                        rec.put("params", params == null ? new JSONObject() : params);
                        synchronized (eventLogRecords) {
                            eventLogRecords.add(rec);
                            while (eventLogRecords.size() > MAX_EVENT_LOG) {
                                eventLogRecords.remove(0);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    log.add("in", "eventLog", arg0.toString());
                }
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "saveBase64Data": {
                if (arg0 == null) {
                    respondError(bridgeId, method, eventId, "saveBase64Data: missing params");
                    return;
                }
                final JSONObject a = arg0;
                new Thread(() -> {
                    try {
                        String path = saveBase64(
                                a.optString("data", ""),
                                a.optString("fileName", "file.bin"),
                                a.optString("mimeType", "application/octet-stream"));
                        log.add("host", "saved", path);
                        handler.post(() -> respond(bridgeId, method, eventId, "null", false));
                    } catch (Exception e) {
                        handler.post(() -> respondError(bridgeId, method, eventId,
                                "saveBase64Data failed: " + e.getMessage()));
                    }
                }, "shell-save").start();
                break;
            }
            case "share": {
                // SDK는 share(message: {message}) 또는 문자열을 넘긴다.
                String message = arg0 != null ? arg0.optString("message", "")
                        : (raw0 instanceof String ? (String) raw0 : "");
                host.showSharePanel(message);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "getTossShareLink": {
                String url = arg0 != null ? arg0.optString("url", "") : "";
                String link = profile.shareLinkPrefix + fakeLinkSuffix(url);
                try {
                    JSONObject data = new JSONObject();
                    data.put("shareLink", link);
                    respond(bridgeId, method, eventId, data.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "closeView":
                respond(bridgeId, method, eventId, "null", false);
                handler.post(host::closeMiniappView);
                break;

            // ================= 순서 2: 기기 로컬 실동작 =================
            case "getClipboardText":
                respondValue(bridgeId, method, eventId, device.clipboardGet());
                break;
            case "setClipboardText": {
                String text = arg0 != null ? arg0.optString("text", "") : "";
                device.clipboardSet(text);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "getStorageItem": {
                String key = arg0 != null ? arg0.optString("key", "") : "";
                String v = device.storageGet(key);
                respondValue(bridgeId, method, eventId, v == null ? null : v);
                break;
            }
            case "getStorageItems": {
                try {
                    JSONObject out = new JSONObject();
                    JSONArray keys = arg0 != null ? arg0.optJSONArray("keys") : null;
                    if (keys != null) {
                        for (int i = 0; i < keys.length(); i++) {
                            String k = keys.optString(i, "");
                            String v = device.storageGet(k);
                            out.put(k, v == null ? JSONObject.NULL : v);
                        }
                    }
                    respond(bridgeId, method, eventId, out.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "setStorageItem": {
                if (arg0 != null) {
                    device.storageSet(arg0.optString("key", ""), arg0.optString("value", ""));
                }
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "setStorageItems": {
                JSONObject items = arg0 != null ? arg0.optJSONObject("items") : null;
                if (items != null) {
                    Iterator<String> it = items.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        device.storageSet(k, items.optString(k, ""));
                    }
                }
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "removeStorageItem": {
                if (arg0 != null) device.storageRemove(arg0.optString("key", ""));
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "clearStorage":
                device.storageClear();
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "openURL": {
                String url = arg0 != null ? arg0.optString("url", "") : "";
                host.openExternalUrl(url);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "generateHapticFeedback": {
                String type = arg0 != null ? arg0.optString("type", "tap") : "tap";
                device.haptic(type);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "getNetworkStatus":
                respondValue(bridgeId, method, eventId, device.networkStatus());
                break;
            case "getServerTime": {
                // 2-14: 로컬 시계 + 프로필 오프셋을 버리고 HTTP Date 헤더로 실측한
                // 서버 시각을 돌려준다. 네트워크 조회는 워커 스레드에서 하고,
                // 조회 실패·오프라인이면 기기 시계로 폴백한다 (계약 number|undefined 허용 범위).
                final String fBridgeId = bridgeId;
                final String fMethod = method;
                final String fEventId = eventId;
                new Thread(() -> {
                    final long serverTime = fetchServerTimeMs();
                    handler.post(() -> {
                        try {
                            JSONObject o = new JSONObject();
                            o.put("serverTime", serverTime);
                            respond(fBridgeId, fMethod, fEventId, o.toString(), false);
                        } catch (Exception e) {
                            respondError(fBridgeId, fMethod, fEventId,
                                    String.valueOf(e.getMessage()));
                        }
                    });
                }, "shell-server-time").start();
                break;
            }
            case "openPDFViewer": {
                // 2-15: Base64 PDF 데이터를 디코드해 네이티브 뷰어로 연다.
                // 닫히면 'CLOSE', 열 수 없으면 Error를 응답한다.
                String data = arg0 != null ? arg0.optString("data", "") : "";
                String fileName = arg0 != null ? arg0.optString("filename", "document.pdf")
                        : "document.pdf";
                if (data == null || data.isEmpty()) {
                    respondError(bridgeId, method, eventId, "openPDFViewer: data is empty");
                    break;
                }
                // data: URL 접두(data:application/pdf;base64,...)도 허용한다.
                if (data.startsWith("data:")) {
                    int comma = data.indexOf(',');
                    if (comma >= 0) data = data.substring(comma + 1);
                }
                final byte[] pdf;
                try {
                    pdf = Base64.decode(data, Base64.DEFAULT);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId,
                            "openPDFViewer: data is not valid base64");
                    break;
                }
                final String fBridgeId = bridgeId;
                final String fMethod = method;
                final String fEventId = eventId;
                host.openPdfViewer(pdf, fileName, new Host.PdfViewerCallback() {
                    @Override public void onClosed() {
                        respondValue(fBridgeId, fMethod, fEventId, "CLOSE");
                    }

                    @Override public void onError(String message) {
                        respondError(fBridgeId, fMethod, fEventId, message);
                    }
                });
                break;
            }
            case "setScreenAwakeMode":
                host.setAwake(arg0 != null && arg0.optBoolean("enabled", false));
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "setSecureScreen":
                host.setSecure(arg0 != null && arg0.optBoolean("enabled", false));
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "setDeviceOrientation":
                host.setOrientation(arg0 != null ? arg0.optString("orientation", "") : "");
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "setIosSwipeGestureEnabled":
                // iOS 전용 — 안드로이드 셸에서는 미지원이 정답이다 (명세 3.2 로그만).
                log.add("host", "ios-only-noop", method);
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "setNavigationBarOptions":
                if (arg0 != null) host.applyNavOptions(arg0);
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "fetchAlbumPhotos": {
                final int maxCount = arg0 != null ? arg0.optInt("maxCount", 10) : 10;
                final int maxWidth = arg0 != null ? arg0.optInt("maxWidth", 1024) : 1024;
                final boolean base64 = arg0 != null && arg0.optBoolean("base64", false);
                new Thread(() -> {
                    try {
                        JSONArray arr = device.fetchAlbumPhotos(maxCount, maxWidth, base64);
                        handler.post(() -> respond(bridgeId, method, eventId, arr.toString(), false));
                    } catch (Exception e) {
                        handler.post(() -> respondError(bridgeId, method, eventId,
                                "fetchAlbumPhotos failed: " + e.getMessage()));
                    }
                }, "shell-photos").start();
                break;
            }
            case "fetchAlbumItems": {
                final JSONObject opts = arg0;
                host.pickAlbumItems(albumAllowsVideo(opts), new AlbumPickCallback() {
                    @Override public void onPicked(List<Uri> uris) {
                        new Thread(() -> {
                            try {
                                JSONArray arr = new JSONArray();
                                int maxWidth = opts != null ? opts.optInt("maxWidth", 1024) : 1024;
                                boolean base64 = opts == null || opts.optBoolean("base64", true);
                                for (Uri u : uris) {
                                    JSONObject item = device.imageResponse(u, maxWidth, base64, null);
                                    String mime = ctx.getContentResolver().getType(u);
                                    item.put("type", mime != null && mime.startsWith("video")
                                            ? "VIDEO" : "PHOTO");
                                    arr.put(item);
                                }
                                handler.post(() -> respond(bridgeId, method, eventId,
                                        arr.toString(), false));
                            } catch (Exception e) {
                                handler.post(() -> respondError(bridgeId, method, eventId,
                                        "fetchAlbumItems failed: " + e.getMessage()));
                            }
                        }, "shell-album").start();
                    }
                    @Override public void onCancelled() {
                        // 계약: 취소하면 빈 배열.
                        respond(bridgeId, method, eventId, "[]", false);
                    }
                });
                break;
            }
            case "openCamera": {
                final JSONObject opts = arg0;
                host.captureCamera(new CameraCallback() {
                    @Override public void onCaptured(Uri uri) {
                        new Thread(() -> {
                            try {
                                int maxWidth = opts != null ? opts.optInt("maxWidth", 1024) : 1024;
                                boolean base64 = opts != null && opts.optBoolean("base64", false);
                                JSONObject item = device.imageResponse(uri, maxWidth, base64, null);
                                handler.post(() -> respond(bridgeId, method, eventId,
                                        item.toString(), false));
                            } catch (Exception e) {
                                handler.post(() -> respondError(bridgeId, method, eventId,
                                        "openCamera failed: " + e.getMessage()));
                            }
                        }, "shell-camera").start();
                    }
                    @Override public void onCancelled() {
                        respondError(bridgeId, method, eventId, "openCamera cancelled");
                    }
                });
                break;
            }
            case "getCurrentLocation":
                device.currentLocation(new DeviceBridge.LocationCallback() {
                    @Override public void onLocation(JSONObject loc) {
                        respond(bridgeId, method, eventId,
                                loc == null ? "null" : loc.toString(), false);
                    }
                    @Override public void onError(String message) {
                        respondError(bridgeId, method, eventId, "getCurrentLocation: " + message);
                    }
                });
                break;
            case "fetchContacts": {
                final int size = arg0 != null ? arg0.optInt("size", 20) : 20;
                final int offset = arg0 != null ? arg0.optInt("offset", 0) : 0;
                final String contains = arg0 != null && arg0.optJSONObject("query") != null
                        ? arg0.optJSONObject("query").optString("contains", "") : "";
                new Thread(() -> {
                    try {
                        JSONObject out = device.fetchContacts(size, offset, contains);
                        handler.post(() -> respond(bridgeId, method, eventId,
                                out.toString(), false));
                    } catch (Exception e) {
                        handler.post(() -> respondError(bridgeId, method, eventId,
                                "fetchContacts failed: " + e.getMessage()));
                    }
                }, "shell-contacts").start();
                break;
            }
            case "getPermission": {
                String name = arg0 != null ? arg0.optString("name", "") : "";
                String access = arg0 != null ? arg0.optString("access", "") : "";
                respondValue(bridgeId, method, eventId,
                        device.permissionStatus(name, access, profile));
                break;
            }
            case "requestPermission": {
                final String name = arg0 != null ? arg0.optString("name", "") : "";
                final String access = arg0 != null ? arg0.optString("access", "") : "";
                String status = device.permissionStatus(name, access, profile);
                if ("allowed".equals(status)) {
                    respondValue(bridgeId, method, eventId, "allowed");
                    break;
                }
                String[] perms = DeviceBridge.androidPermissionsFor(name, access);
                if (perms.length == 0) {
                    // 기기 권한과 무관한 게이트는 프로필이 정본이다.
                    respondValue(bridgeId, method, eventId, status);
                    break;
                }
                device.markPermissionRequested(name, access);
                host.requestRuntimePermissions(perms, () ->
                        respondValue(bridgeId, method, eventId,
                                device.permissionStatus(name, access, profile)));
                break;
            }
            case "openPermissionDialog": {
                final String name = arg0 != null ? arg0.optString("name", "") : "";
                final String access = arg0 != null ? arg0.optString("access", "") : "";
                host.openAppSettings();
                String status = device.permissionStatus(name, access, profile);
                respondValue(bridgeId, method, eventId,
                        "allowed".equals(status) ? "allowed" : "denied");
                break;
            }
            case "requestWebStorageMigration": {
                String cbName = arg0 != null ? arg0.optString("callbackEventName", "") : "";
                if (!cbName.isEmpty()) {
                    host.evaluatePageJs(migrationJs(cbName));
                }
                respond(bridgeId, method, eventId, "null", false);
                break;
            }

            // ================= 순서 3: 서버·계정 목업 =================
            case "appLogin": {
                try {
                    JSONObject o = new JSONObject();
                    o.put("authorizationCode", "shell-auth-code-" + fakeLinkSuffix(profile.deviceId));
                    o.put("referrer", "SANDBOX");
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getIsTossLoginIntegratedService":
                respondValue(bridgeId, method, eventId, profile.loginIntegrated);
                break;
            case "appsInTossSignTossCert":
                // SDK는 반환값을 쓰지 않는다 (await만). 서명 자체는 목업이라 로그만 남긴다.
                log.add("host", "mock-sign", arg0 != null ? arg0.optString("txId", "") : "");
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "createAnonymousKeyAuthCode": {
                try {
                    JSONObject o = new JSONObject();
                    o.put("code", "shell-code-" + fakeLinkSuffix(profile.deviceId
                            + System.currentTimeMillis()));
                    o.put("expiresIn", 300);
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getAnonymousKey": {
                try {
                    JSONObject o = new JSONObject();
                    o.put("type", "HASH");
                    o.put("hash", getOrCreateAnonymousKey());
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getConsentedUserData": {
                String key = arg0 != null ? arg0.optString("consentedUserDataKey", "") : "";
                if (profile.consentedData.has(key)) {
                    try {
                        JSONObject o = new JSONObject();
                        o.put(key, profile.consentedData.optString(key, ""));
                        respond(bridgeId, method, eventId, o.toString(), false);
                    } catch (Exception e) {
                        respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                    }
                } else {
                    respondErrorNamed(bridgeId, method, eventId, "UNAVAILABLE",
                            "shell profile has no consented data for key: " + key);
                }
                break;
            }
            case "getDeclaredAgeRange": {
                // iOS 전용 표면 — 안드로이드 셸에서는 UNSUPPORTED_OS가 계약상 정답이다.
                try {
                    JSONObject o = new JSONObject();
                    o.put("status", "UNSUPPORTED_OS");
                    o.put("activeParentalControls", new JSONArray());
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "checkoutPayment":
            case "requestTossPayPaysBilling": {
                try {
                    JSONObject o = new JSONObject();
                    if ("success".equals(profile.payOutcome)) {
                        o.put("success", true);
                    } else {
                        o.put("success", false);
                        o.put("reason", "shell mock: payment not completed (profile payOutcome="
                                + profile.payOutcome + ")");
                    }
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "iapCreateOneTimePurchaseOrder": {
                String productId = arg0 != null ? arg0.optString("productId", "") : "";
                JSONObject order = createOrder(productId);
                if (order == null) {
                    respondError(bridgeId, method, eventId,
                            "iapCreateOneTimePurchaseOrder: unknown productId " + productId);
                    break;
                }
                respond(bridgeId, method, eventId, order.toString(), false);
                break;
            }
            case "iapGetProductItemList": {
                try {
                    JSONObject o = new JSONObject();
                    o.put("products", profile.iapProducts);
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getPendingOrders": {
                try {
                    JSONObject o = new JSONObject();
                    JSONArray arr = new JSONArray();
                    for (JSONObject ord : pendingOrders.values()) arr.put(pendingView(ord));
                    o.put("orders", arr);
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getCompletedOrRefundedOrders": {
                try {
                    JSONObject o = new JSONObject();
                    JSONArray arr = new JSONArray();
                    for (JSONObject ord : completedOrders.values()) arr.put(completedView(ord));
                    o.put("hasNext", false);
                    o.put("nextKey", JSONObject.NULL);
                    o.put("orders", arr);
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "completeProductGrant": {
                String orderId = arg0 != null ? arg0.optString("orderId", "") : "";
                boolean ok = completeOrder(orderId);
                respondValue(bridgeId, method, eventId, ok);
                break;
            }
            case "processProductGrant": {
                String orderId = arg0 != null ? arg0.optString("orderId", "") : "";
                boolean granted = arg0 != null && arg0.optBoolean("isProductGranted", false);
                if (granted) completeOrder(orderId);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "getSubscriptionInfo": {
                // 인자는 {params:{orderId}} 또는 {orderId} 양쪽을 받는다.
                try {
                    JSONObject sub = new JSONObject();
                    sub.put("catalogId", 1);
                    sub.put("status", "ACTIVE");
                    sub.put("expiresAt", "2099-12-31T00:00:00.000Z");
                    sub.put("isAutoRenew", true);
                    sub.put("gracePeriodExpiresAt", JSONObject.NULL);
                    sub.put("isAccessible", true);
                    JSONObject o = new JSONObject();
                    o.put("subscription", sub);
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "grantPromotionReward": {
                try {
                    JSONObject o = new JSONObject();
                    o.put("key", "shell-reward-" + fakeLinkSuffix(String.valueOf(
                            arg0 != null ? arg0.toString().hashCode() : 0)));
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getViralCampaign": {
                String campaignId = arg0 != null ? arg0.optString("campaignId", "") : "";
                respond(bridgeId, method, eventId, viralCampaign(campaignId).toString(), false);
                break;
            }
            case "shareViralCampaign": {
                String title = arg0 != null ? arg0.optString("title", "바이럴 캠페인") : "바이럴 캠페인";
                host.showSharePanel(title);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "trackViral":
                // 3-22: 서버 추적 없음. eventLog 스토어에 기록해 대조 가능하게 한다.
                recordTrackViral(arg0);
                log.add("in", "trackViral", arg0 == null ? "" : arg0.toString());
                respond(bridgeId, method, eventId, "null", false);
                break;
            case "requestMiniAppReview":
                // 3-23: 목업 패널 대신 Play Core 인앱 리뷰 실 플로우를 호출한다.
                // 계약 () => Promise<void>라 플로우 완료·실패 무관하게 void로 응답한다.
                // 실패 사유는 MainActivity가 브릿지 로그(review-*)에 남긴다.
                host.requestInAppReview(() ->
                        respond(bridgeId, method, eventId, "null", false));
                break;
            case "loadAppsInTossAdmob": {
                String adGroupId = arg0 != null ? arg0.optString("adGroupId", "") : "";
                admobLoaded.put(adGroupId, true);
                try {
                    JSONObject info = new JSONObject();
                    info.put("adNetworkInfoArray", new JSONArray());
                    info.put("loadedAdNetworkInfo", JSONObject.NULL);
                    info.put("responseId", "shell-admob-response");
                    JSONObject o = new JSONObject();
                    o.put("adGroupId", adGroupId);
                    o.put("adUnitId", "shell-admob-unit");
                    o.put("responseInfo", info);
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getCachedStatusAppsInTossAdmob": {
                String adGroupId = arg0 != null ? arg0.optString("adGroupId", "") : "";
                respondValue(bridgeId, method, eventId,
                        Boolean.TRUE.equals(admobLoaded.get(adGroupId)));
                break;
            }
            case "openGameCenterLeaderboard": {
                // 3-29: 서버 리더보드 없음. 로컬 최고기록(3-30)을 패널에 보여준다.
                double best = leaderboardBest();
                String body = Double.isNaN(best)
                        ? "셸 목업 리더보드예요. 아직 제출된 점수가 없어요."
                        : "셸 로컬 최고기록: " + formatScore(best)
                                + " (제출 " + leaderboardSubmitCount()
                                + "회, 서버 리더보드 아님)";
                host.showMockPanel("게임센터 리더보드", body,
                        this::fireGameInfoOverlayHidden);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "submitGameCenterLeaderBoardScore": {
                // 3-30: 서버 기록 대신 기기 로컬 최고기록으로 저장한다.
                // 파싱 불가 점수는 계약 상태코드 UNPARSABLE_SCORE.
                try {
                    String score = arg0 != null ? arg0.optString("score", "") : "";
                    JSONObject o = new JSONObject();
                    o.put("statusCode", submitLeaderboardScore(score));
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "getGameCenterGameProfile": {
                try {
                    JSONObject o = new JSONObject();
                    if (profile.gameProfileFound) {
                        o.put("statusCode", "SUCCESS");
                        o.put("nickname", profile.gameNickname);
                        o.put("profileImageUri", "");
                    } else {
                        o.put("statusCode", "PROFILE_NOT_FOUND");
                    }
                    respond(bridgeId, method, eventId, o.toString(), false);
                } catch (Exception e) {
                    respondError(bridgeId, method, eventId, String.valueOf(e.getMessage()));
                }
                break;
            }
            case "addAccessoryButton": {
                String id = arg0 != null ? arg0.optString("id", "") : "";
                String title = arg0 != null ? arg0.optString("title", "") : "";
                host.setAccessoryButton(id.isEmpty() ? null : id, title);
                respond(bridgeId, method, eventId, "null", false);
                break;
            }
            case "removeAccessoryButton":
                host.setAccessoryButton(null, "");
                respond(bridgeId, method, eventId, "null", false);
                break;
            default: {
                log.add("host", "UNIMPLEMENTED", method);
                respondError(bridgeId, method, eventId,
                        "shell: not implemented: " + method);
                break;
            }
        }
    }

    // ------------------------------------------------------------- 구독 이벤트

    private void onSubscribed(Subscription sub) {
        switch (sub.method) {
            case "loadFullScreenAd": {
                // 결과 주입 (프로필 adLoadOutcome):
                // failed → 에러 envelope (앱 onError → 로드 실패),
                // 1005 → code 1005 이벤트 (앱 1005 분기),
                // 그 외(loaded) → 기존 loaded 발화.
                final String outcome = profile.adLoadOutcome;
                if ("failed".equals(outcome)) {
                    handler.postDelayed(() -> {
                        if (!subscriptions.containsKey(sub.id)) return;
                        fireAdError(sub, "AD_LOAD_FAILED",
                                "shell mock: load failed (adLoadOutcome=failed)");
                    }, profile.adLoadDelayMs);
                    break;
                }
                if ("1005".equals(outcome)) {
                    handler.postDelayed(() -> {
                        if (!subscriptions.containsKey(sub.id)) return;
                        fireAdCodeEvent(sub, "1005");
                    }, profile.adLoadDelayMs);
                    break;
                }
                handler.postDelayed(() -> {
                    if (!subscriptions.containsKey(sub.id)) return;
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("type", "loaded");
                        fireEvent(sub, payload);
                    } catch (Exception ignored) {
                    }
                }, profile.adLoadDelayMs);
                break;
            }
            case "showFullScreenAd": {
                // 계약 이벤트 순서: requested가 먼저다 (ShowFullScreenAdEvent 유니온).
                // 결과 주입 (프로필 adShowOutcome):
                // failed → failedToShow 이벤트 (가짜 광고를 띄우지 않는다),
                // 1005 → code 1005 이벤트, 그 외(shown) → 기존 노출 흐름.
                handler.post(() -> fireAdEvent(sub, "requested"));
                if ("failed".equals(profile.adShowOutcome)) {
                    handler.post(() -> {
                        if (!subscriptions.containsKey(sub.id)) return;
                        fireAdEvent(sub, "failedToShow");
                    });
                    break;
                }
                if ("1005".equals(profile.adShowOutcome)) {
                    handler.post(() -> {
                        if (!subscriptions.containsKey(sub.id)) return;
                        fireAdCodeEvent(sub, "1005");
                    });
                    break;
                }
                String adGroupId = sub.params != null ? sub.params.optString("adGroupId", "") : "";
                handler.post(() -> {
                    fireAdEvent(sub, "show");
                    fireAdEvent(sub, "impression");
                    host.showFakeAd(adGroupId, () -> fireAdEvent(sub, "dismissed"));
                    if (profile.adReward) {
                        handler.postDelayed(() -> fireAdEvent(sub, "userEarnedReward"),
                                Math.max(200, profile.adShowDurationMs * 3 / 5));
                    }
                    handler.postDelayed(host::dismissFakeAd, profile.adShowDurationMs);
                });
                break;
            }
            case "showAppsInTossAdmob": {
                // 계약 이벤트 순서: requested가 먼저다 (ShowAppsInTossAdmobEvent 유니온).
                handler.post(() -> fireAdEvent(sub, "requested"));
                if ("failed".equals(profile.adShowOutcome)) {
                    handler.post(() -> {
                        if (!subscriptions.containsKey(sub.id)) return;
                        fireAdEvent(sub, "failedToShow");
                    });
                    break;
                }
                if ("1005".equals(profile.adShowOutcome)) {
                    handler.post(() -> {
                        if (!subscriptions.containsKey(sub.id)) return;
                        fireAdCodeEvent(sub, "1005");
                    });
                    break;
                }
                String adGroupId = sub.params != null ? sub.params.optString("adGroupId", "") : "";
                handler.post(() -> {
                    fireAdEvent(sub, "show");
                    fireAdEvent(sub, "impression");
                    host.showFakeAd(adGroupId, () -> fireAdEvent(sub, "dismissed"));
                    if (profile.adReward) {
                        handler.postDelayed(() -> fireAdEvent(sub, "userEarnedReward"),
                                Math.max(200, profile.adShowDurationMs * 3 / 5));
                    }
                    handler.postDelayed(host::dismissFakeAd, profile.adShowDurationMs);
                });
                break;
            }
            case "requestOneTimePurchase": {
                String sku = sub.params != null ? sub.params.optString("sku", "") : "";
                handler.postDelayed(() -> {
                    if (!subscriptions.containsKey(sub.id)) return;
                    try {
                        JSONObject payload = new JSONObject();
                        if ("purchased".equals(profile.iapOutcome)) {
                            JSONObject order = createOrder(sku);
                            if (order == null) {
                                payload.put("type", "failed");
                            } else {
                                payload.put("type", "purchased");
                                payload.put("data", order);
                            }
                        } else {
                            payload.put("type", "cancelled");
                        }
                        fireEvent(sub, payload);
                    } catch (Exception ignored) {
                    }
                }, 300);
                break;
            }
            case "requestSubscriptionPurchase": {
                String sku = sub.params != null ? sub.params.optString("sku", "") : "";
                handler.postDelayed(() -> {
                    if (!subscriptions.containsKey(sub.id)) return;
                    try {
                        JSONObject payload = new JSONObject();
                        if ("purchased".equals(profile.iapOutcome)) {
                            JSONObject order = createOrder(sku);
                            payload.put("type", "purchased");
                            JSONObject data = order != null ? order : new JSONObject();
                            data.put("subscriptionId", "shell-sub-" + orderSeq.get());
                            payload.put("data", data);
                        } else {
                            payload.put("type", "cancelled");
                        }
                        fireEvent(sub, payload);
                    } catch (Exception ignored) {
                    }
                }, 300);
                break;
            }
            case "requestNotificationAgreement": {
                // 3-24: 프로필 문자열 발화 대신 실제 알림 동의 상태를 발화한다.
                // 계약상 payload는 결과 문자열 자체다.
                if (Build.VERSION.SDK_INT < 33) {
                    // API 33 미만에는 POST_NOTIFICATIONS 런타임 권한이 없고
                    // 알림은 기본 허용이다. 설정에서 꺼둔 경우만 거부로 매핑한다.
                    boolean enabled = notificationsEnabled();
                    fireEventRaw(sub, JSONObject.quote(
                            enabled ? "alreadyAgreed" : "agreementRejected"));
                    break;
                }
                if (ctx.checkSelfPermission(
                        android.Manifest.permission.POST_NOTIFICATIONS)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    fireEventRaw(sub, JSONObject.quote("alreadyAgreed"));
                    break;
                }
                final Subscription fSub = sub;
                host.requestSinglePermission(
                        android.Manifest.permission.POST_NOTIFICATIONS,
                        granted -> {
                            if (!subscriptions.containsKey(fSub.id)) return;
                            fireEventRaw(fSub, JSONObject.quote(
                                    granted ? "newAgreement" : "agreementRejected"));
                        });
                break;
            }
            case "contactsViral": {
                // 3-19: 초대 발송 서버는 없다. 시스템 연락처 피커로 실선택을 받고
                // closeReason으로 분기한다. 취소=clickBackButton, 선택=noReward
                // (선택해도 보낸 보상은 0이라 sentRewardsCount는 정직하게 0).
                // 선택한 연락처 정보는 읽지 않고 개수만 브릿지 로그에 남긴다.
                final Subscription fSub = sub;
                host.pickContacts(new ContactsPickCallback() {
                    @Override public void onPicked(int count) {
                        log.add("host", "contacts-viral", "picked=" + count);
                        fireContactsViralClose(fSub, "noReward");
                    }

                    @Override public void onCancelled() {
                        log.add("host", "contacts-viral", "cancelled");
                        fireContactsViralClose(fSub, "clickBackButton");
                    }
                });
                break;
            }
            case "safeAreaInsetsChange": {
                handler.post(() -> {
                    if (!subscriptions.containsKey(sub.id)) return;
                    fireEvent(sub, host.safeAreaInsetsJson());
                });
                break;
            }
            case "startUpdateLocation": {
                long interval = sub.params != null ? sub.params.optLong("timeInterval", 5000) : 5000;
                LocationListener listener = device.subscribeLocation(interval,
                        new DeviceBridge.LocationCallback() {
                            @Override public void onLocation(JSONObject loc) {
                                if (loc != null) fireEvent(sub, loc);
                            }
                            @Override public void onError(String message) {
                                log.add("host", "location-error", message);
                            }
                        });
                if (listener != null) {
                    sub.cleanup = () -> device.unsubscribeLocation(listener);
                }
                break;
            }
            case "backEvent":
            case "homeEvent":
            case "gameInfoOverlayHidden":
            case "onVisibilityChangedByTransparentServiceWeb":
            case "navigationAccessoryEvent":
                // 호스트 사건이 생길 때 발화한다 (아래 fire* 메서드들). 구독만 기록한다.
                break;
            default:
                log.add("host", "subscribe-accept-only", sub.method);
                break;
        }
    }

    /** 3-19 contactsViral close 이벤트. 보낸 보상이 없으므로 sentRewardsCount=0. */
    private void fireContactsViralClose(Subscription sub, String closeReason) {
        handler.post(() -> {
            if (!subscriptions.containsKey(sub.id)) return;
            try {
                JSONObject data = new JSONObject();
                data.put("closeReason", closeReason);
                data.put("sentRewardsCount", 0);
                JSONObject payload = new JSONObject();
                payload.put("type", "close");
                payload.put("data", data);
                fireEvent(sub, payload);
            } catch (Exception ignored) {
            }
        });
    }

    private void fireAdEvent(Subscription sub, String type) {
        if (!subscriptions.containsKey(sub.id) && !"dismissed".equals(type)) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", type);
            if ("userEarnedReward".equals(type)) {
                JSONObject data = new JSONObject();
                data.put("unitType", "shell");
                data.put("unitAmount", 1);
                payload.put("data", data);
            }
            fireEvent(sub, payload);
        } catch (Exception ignored) {
        }
    }

    /** 에러 envelope 발화 — 구독의 onError 경로를 탄다. 로드 실패 주입용.
     * SDK 타입 정본(LoadFullScreenAdEvent)에는 loaded만 있고 로드 실패는
     * onError 경로라, 이벤트가 아니라 kind:"error"로 보낸다. */
    private void fireAdError(Subscription sub, String code, String message) {
        if (!subscriptions.containsKey(sub.id)) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("code", code);
            payload.put("message", message);
            JSONObject env = new JSONObject();
            env.put("subscriptionId", sub.id);
            env.put("kind", "error");
            env.put("payload", payload);
            log.add("event", sub.method, "error:" + code);
            host.emitToPage(sub.bridgeId, "postMessage/appsInTossEvent", env.toString(), false);
        } catch (Exception e) {
            log.add("host", "fire-error", String.valueOf(e.getMessage()));
        }
    }

    /** code를 단 이벤트 발화 — 앱의 adErrorCode 분기(1005) 주입용.
     * SDK 타입에는 1005 이벤트가 정의돼 있지 않아, 앱이 code 필드로
     * 1005를 읽는 형태 그대로 목업 이벤트를 보낸다. */
    private void fireAdCodeEvent(Subscription sub, String code) {
        if (!subscriptions.containsKey(sub.id)) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "failed");
            payload.put("code", code);
            fireEvent(sub, payload);
        } catch (Exception ignored) {
        }
    }

    /** 기기 뒤로가기 — backEvent 구독이 있으면 이벤트로 전달하고 true를 돌려준다. */
    public boolean fireBackEvent() {
        boolean fired = false;
        for (Subscription sub : new HashMap<>(subscriptions).values()) {
            if ("backEvent".equals(sub.method)) {
                fireEvent(sub, new JSONObject());
                fired = true;
            }
        }
        if (fired) log.add("host", "backEvent-fired", "");
        return fired;
    }

    public boolean fireHomeEvent() {
        boolean fired = false;
        for (Subscription sub : new HashMap<>(subscriptions).values()) {
            if ("homeEvent".equals(sub.method)) {
                fireEvent(sub, new JSONObject());
                fired = true;
            }
        }
        if (fired) log.add("host", "homeEvent-fired", "");
        return fired;
    }

    /** 게임 정보 오버레이가 닫힘 — gameInfoOverlayHidden 구독으로 발화한다 (인자 없음). */
    public void fireGameInfoOverlayHidden() {
        for (Subscription sub : new HashMap<>(subscriptions).values()) {
            if ("gameInfoOverlayHidden".equals(sub.method)) {
                fireEvent(sub, new JSONObject());
            }
        }
    }

    /** 투명 서비스 웹 가시성 변화 — 페이로드는 boolean 그대로다. */
    public void fireVisibilityChanged(boolean visible) {
        for (Subscription sub : new HashMap<>(subscriptions).values()) {
            if ("onVisibilityChangedByTransparentServiceWeb".equals(sub.method)) {
                fireEventRaw(sub, visible ? "true" : "false");
            }
        }
    }

    /** 안전 영역 인셋이 실제로 바뀌었을 때 재발화한다. */
    public void fireSafeAreaInsetsChanged() {
        for (Subscription sub : new HashMap<>(subscriptions).values()) {
            if ("safeAreaInsetsChange".equals(sub.method)) {
                fireEvent(sub, host.safeAreaInsetsJson());
            }
        }
    }

    /** 액세서리 버튼 클릭 — tdsEvent navigationAccessoryEvent 구독으로 {id}를 발화한다. */
    public void fireNavigationAccessory(String id) {
        for (Subscription sub : new HashMap<>(subscriptions).values()) {
            if ("navigationAccessoryEvent".equals(sub.method)) {
                try {
                    JSONObject payload = new JSONObject();
                    payload.put("id", id);
                    fireEvent(sub, payload);
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------- IAP 목업 상태

    private JSONObject createOrder(String sku) {
        JSONObject product = profile.findProduct(sku);
        try {
            String orderId = "shell-order-" + orderSeq.incrementAndGet();
            JSONObject order = new JSONObject();
            order.put("orderId", orderId);
            order.put("sku", sku);
            order.put("displayName", product != null ? product.optString("displayName", sku) : sku);
            order.put("displayAmount", product != null ? product.optString("displayAmount", "") : "");
            order.put("amount", 0);
            order.put("currency", "KRW");
            order.put("fraction", 0);
            order.put("miniAppIconUrl", JSONObject.NULL);
            order.put("paymentCompletedDate", "2026-01-01T00:00:00.000Z");
            pendingOrders.put(orderId, order);
            return order;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean completeOrder(String orderId) {
        JSONObject ord = pendingOrders.remove(orderId);
        if (ord == null) return completedOrders.containsKey(orderId);
        try {
            ord.put("status", "COMPLETED");
            ord.put("date", "2026-01-01T00:00:00.000Z");
        } catch (Exception ignored) {
        }
        completedOrders.put(orderId, ord);
        return true;
    }

    private JSONObject pendingView(JSONObject ord) {
        try {
            JSONObject o = new JSONObject();
            o.put("orderId", ord.optString("orderId", ""));
            o.put("sku", ord.optString("sku", ""));
            o.put("paymentCompletedDate", ord.optString("paymentCompletedDate", ""));
            return o;
        } catch (Exception e) {
            return ord;
        }
    }

    private JSONObject completedView(JSONObject ord) {
        try {
            JSONObject o = new JSONObject();
            o.put("orderId", ord.optString("orderId", ""));
            o.put("sku", ord.optString("sku", ""));
            o.put("status", ord.optString("status", "COMPLETED"));
            o.put("date", ord.optString("date", ""));
            return o;
        } catch (Exception e) {
            return ord;
        }
    }

    private JSONObject viralCampaign(String campaignId) {
        if (profile.viralCampaignJson != null && !profile.viralCampaignJson.isEmpty()) {
            try {
                return new JSONObject(profile.viralCampaignJson);
            } catch (Exception ignored) {
            }
        }
        try {
            JSONObject display = new JSONObject();
            display.put("title", "셸 목업 캠페인");
            display.put("benefitText", "목업 혜택");
            display.put("conditionText", JSONObject.NULL);
            display.put("ctaText", "참여하기");
            JSONObject o = new JSONObject();
            o.put("campaignId", campaignId);
            o.put("benefitName", "shell-mock-benefit");
            o.put("display", display);
            o.put("active", true);
            o.put("campaignStatus", "IN_PROGRESS");
            o.put("participationAvailable", true);
            o.put("participationUnavailableReason", JSONObject.NULL);
            o.put("rules", new JSONArray());
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private boolean albumAllowsVideo(JSONObject opts) {
        if (opts == null) return false;
        JSONArray types = opts.optJSONArray("types");
        if (types == null) return false;
        for (int i = 0; i < types.length(); i++) {
            if ("VIDEO".equals(types.optString(i, ""))) return true;
        }
        return false;
    }

    private String migrationJs(String callbackEventName) {
        // Migration.getOriginStorage 계약: callbackEventName 커스텀 이벤트로
        // {type:"success", previous, current} 덤프를 돌려준다.
        return "(function(){try{"
                + "var dump={origin:location.origin,localStorage:{},indexedDB:[],opfs:{files:[]}};"
                + "for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);"
                + "dump.localStorage[k]=localStorage.getItem(k);}"
                + "var ev=new CustomEvent(" + JSONObject.quote(callbackEventName)
                + ",{detail:{type:'success',previous:dump,current:dump}});"
                + "window.dispatchEvent(ev);}catch(e){}})();";
    }

    private String fakeLinkSuffix(String url) {
        if (url == null || url.isEmpty()) return "base";
        int h = url.hashCode();
        return Integer.toString(Math.abs(h), 36);
    }

    // 3-05 getAnonymousKey / 3-32 getUserKeyForGame (동일 와이어, SDK 별칭):
    // 프로필 고정 해시가 아니라 최초 1회 암호학적 난수로 만든 해시를
    // SharedPreferences에 저장하고, 이후 호출에서는 같은 값을 돌려준다.
    // 계약: GetAnonymousKeyResponse {hash, type: 'HASH'}.
    private String getOrCreateAnonymousKey() throws Exception {
        SharedPreferences prefs = ctx.getSharedPreferences(
                "shell-anon-key", Context.MODE_PRIVATE);
        String hash = prefs.getString("anonymousKeyHash", "");
        if (hash != null && !hash.isEmpty()) return hash;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(random);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        hash = sb.toString();
        // apply()가 아니라 commit()으로 동기 저장한다 — 응답 직후 앱이
        // 완전히 종료돼도 다음 실행에서 같은 키가 돌아와야 한다.
        prefs.edit().putString("anonymousKeyHash", hash).commit();
        return hash;
    }

    private String saveBase64(String data, String fileName, String mimeType) throws Exception {
        byte[] bytes = Base64.decode(data, Base64.DEFAULT);
        String safeName = fileName.replaceAll("[/\\\\]", "_");
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
            v.put(MediaStore.Downloads.MIME_TYPE, mimeType);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = ctx.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Exception("MediaStore insert failed");
            try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new Exception("MediaStore open failed");
                os.write(bytes);
            }
            return "Downloads/" + safeName;
        }
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = ctx.getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, safeName);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(bytes);
        }
        return out.getAbsolutePath();
    }
}
