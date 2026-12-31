package dev.miniappshell;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.UUID;

/**
 * 목업 프로필 — 명세 2절 4번 구성 요소.
 * 목업 응답값(환경 상수, 광고 콜백 시퀀스, 계정·결제 목업 등)은 코드에 박지 않고
 * files/profile.json 이 정본이다. 파일이 없으면 기본값으로 만든다.
 * 기기에서 파일을 고치면 다음 번들 로드부터 반영된다.
 *
 * 2단계 확장: 순서 3(서버·계정 목업) 필드와 제어면(MCP/REST) 토큰을 추가했다.
 * 필드를 추가할 때는 load/save 양쪽에 같은 키로 넣는다.
 */
public class Profile {
    // 환경 상수
    public String deviceId = "shell-device-0001";
    public String groupId = "shell-group";
    public String tossAppVersion = "5.261.0";
    public String locale = "ko-KR";
    public String brandDisplayName = "";   // 비어 있으면 번들의 appName을 쓴다.
    public String brandPrimaryColor = "";  // 비어 있으면 번들의 brand.primaryColor를 쓴다.
    // 광고 목업
    public long adLoadDelayMs = 600;
    public long adShowDurationMs = 1500;
    public boolean adReward = true;
    // 광고 결과 주입 (모의 tossBridge 시나리오용). 값은 아래 주석의 허용 집합만 쓴다.
    // load: loaded | failed | 1005 — failed는 에러 envelope(onError),
    // 1005는 code 1005 이벤트로 앱의 1005 분기를 탄다. SDK 타입 정본
    // (LoadFullScreenAdEvent)에는 loaded만 있고 로드 실패는 onError 경로다.
    public String adLoadOutcome = "loaded";
    // show: shown | failed | 1005 — failed는 failedToShow 이벤트,
    // 1005는 code 1005 이벤트. ShowFullScreenAdEvent 유니온 정본.
    public String adShowOutcome = "shown";
    // 전면 광고 지원 상수 주입. false면 __appsInTossConstants가 false를
    // 내보내 앱이 브릿지 호출 없이 unsupported 분기로 떨어진다.
    public boolean adLoadSupported = true;
    public boolean adShowSupported = true;
    public String shareLinkPrefix = "https://tossminiapp.com/s/shell";
    // 제어면 (MCP 서버·REST 공용 토큰. 없으면 최초 실행 때 생성해 저장한다)
    public String controlToken = "";
    // 계정 목업 (순서 3)
    public boolean loginIntegrated = true;
    public String userHash = "shell-anon-hash-0001";
    public JSONObject consentedData = new JSONObject(); // ConsentedUserDataKey -> 값
    // 결제 목업: success | fail
    public String payOutcome = "success";
    // IAP 목업: purchased | cancelled
    public String iapOutcome = "purchased";
    public JSONArray iapProducts = defaultProducts();
    // 알림 동의 목업: newAgreement | alreadyAgreed | agreementRejected
    public String notificationAgreement = "newAgreement";
    // 게임 목업
    public boolean gameProfileFound = true;
    public String gameNickname = "shell-tester";
    // 권한 강제 거부 목록 ("name:access" CSV). 비어 있으면 실제 기기 권한 상태를 따른다.
    public String permissionDenied = "";
    // 바이럴 캠페인 목업 (getViralCampaign 응답 원본 JSON 문자열)
    public String viralCampaignJson = "";
    // 콘솔 OAuth 리다이렉트 방식: loopback(기본, 제어 서버 콜백) | scheme(앱 스킴 콜백)
    public String consoleRedirectMode = "loopback";
    // 익명 지표 전송 대상. 비어 있으면 Telemetry.DEFAULT_ENDPOINT를 쓴다.
    // 포크한 빌더가 자기 엔드포인트로 바꾸거나, 기본값까지 비우면 전송하지 않는다.
    public String telemetryEndpoint = "";
    // 순위 조회 서버 주소. 비어 있으면 내장 기본 서버
    // (RankingClient.DEFAULT_SERVER_URL)를 쓰고, 값이 있으면 그 값이
    // 우선한다 (로컬 개발 서버로 바꿀 때 쓴다).
    public String rankingServerUrl = "";
    // 순위 서버 토큰 발급용 앱 서명 지문 지정값. 비어 있으면 앱 자기 서명
    // 지문을 런타임에 계산해 쓴다.
    public String rankingAppSignature = "";
    // 상대 경로 API 프록시 대상. 미니앱이 상대 경로로 API를 호출하는 전제를
    // 셸이 받아주기 위한 값이다. 비어 있으면 프록시 끔 — 번들 파일이 아닌
    // 요청은 설정 안내가 담긴 404 JSON을 돌려준다. 예: "https://example.com"
    public String apiProxyBase = "";

    private final File file;

    public Profile(Context ctx) {
        file = new File(ctx.getFilesDir(), "profile.json");
        load();
        if (controlToken == null || controlToken.isEmpty()) {
            controlToken = UUID.randomUUID().toString();
            save();
        }
    }

    private static JSONArray defaultProducts() {
        try {
            JSONArray a = new JSONArray();
            JSONObject p1 = new JSONObject();
            p1.put("sku", "shell-coin-100");
            p1.put("displayName", "셸 코인 100개");
            p1.put("displayAmount", "1,100원");
            p1.put("iconUrl", "");
            p1.put("description", "테스트용 목업 상품이에요");
            p1.put("type", "CONSUMABLE");
            a.put(p1);
            JSONObject p2 = new JSONObject();
            p2.put("sku", "shell-premium-monthly");
            p2.put("displayName", "셸 프리미엄 월 구독");
            p2.put("displayAmount", "4,900원");
            p2.put("iconUrl", "");
            p2.put("description", "테스트용 목업 구독 상품이에요");
            p2.put("type", "SUBSCRIPTION");
            p2.put("renewalCycle", "MONTHLY");
            a.put(p2);
            return a;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public JSONObject findProduct(String sku) {
        if (sku == null) return null;
        for (int i = 0; i < iapProducts.length(); i++) {
            JSONObject p = iapProducts.optJSONObject(i);
            if (p != null && sku.equals(p.optString("sku", ""))) return p;
        }
        return null;
    }

    private void load() {
        if (!file.exists()) {
            save();
            return;
        }
        try {
            byte[] buf = new byte[(int) file.length()];
            try (FileInputStream fis = new FileInputStream(file)) {
                int read = fis.read(buf);
                if (read <= 0) return;
            }
            JSONObject o = new JSONObject(new String(buf, "UTF-8"));
            deviceId = o.optString("deviceId", deviceId);
            groupId = o.optString("groupId", groupId);
            tossAppVersion = o.optString("tossAppVersion", tossAppVersion);
            locale = o.optString("locale", locale);
            brandDisplayName = o.optString("brandDisplayName", brandDisplayName);
            brandPrimaryColor = o.optString("brandPrimaryColor", brandPrimaryColor);
            adLoadDelayMs = o.optLong("adLoadDelayMs", adLoadDelayMs);
            adShowDurationMs = o.optLong("adShowDurationMs", adShowDurationMs);
            adReward = o.optBoolean("adReward", adReward);
            adLoadOutcome = o.optString("adLoadOutcome", adLoadOutcome);
            adShowOutcome = o.optString("adShowOutcome", adShowOutcome);
            adLoadSupported = o.optBoolean("adLoadSupported", adLoadSupported);
            adShowSupported = o.optBoolean("adShowSupported", adShowSupported);
            shareLinkPrefix = o.optString("shareLinkPrefix", shareLinkPrefix);
            controlToken = o.optString("controlToken", controlToken);
            loginIntegrated = o.optBoolean("loginIntegrated", loginIntegrated);
            userHash = o.optString("userHash", userHash);
            JSONObject cd = o.optJSONObject("consentedData");
            if (cd != null) consentedData = cd;
            payOutcome = o.optString("payOutcome", payOutcome);
            iapOutcome = o.optString("iapOutcome", iapOutcome);
            JSONArray ip = o.optJSONArray("iapProducts");
            if (ip != null) iapProducts = ip;
            notificationAgreement = o.optString("notificationAgreement", notificationAgreement);
            gameProfileFound = o.optBoolean("gameProfileFound", gameProfileFound);
            gameNickname = o.optString("gameNickname", gameNickname);
            permissionDenied = o.optString("permissionDenied", permissionDenied);
            viralCampaignJson = o.optString("viralCampaignJson", viralCampaignJson);
            consoleRedirectMode = o.optString("consoleRedirectMode", consoleRedirectMode);
            telemetryEndpoint = o.optString("telemetryEndpoint", telemetryEndpoint);
            rankingServerUrl = o.optString("rankingServerUrl", rankingServerUrl);
            rankingAppSignature = o.optString("rankingAppSignature", rankingAppSignature);
            apiProxyBase = o.optString("apiProxyBase", apiProxyBase);
        } catch (Exception ignored) {
            // 깨진 프로필은 기본값으로 진행하고, 원본은 덮지 않는다.
        }
    }

    public void save() {
        try {
            JSONObject o = new JSONObject();
            o.put("deviceId", deviceId);
            o.put("groupId", groupId);
            o.put("tossAppVersion", tossAppVersion);
            o.put("locale", locale);
            o.put("brandDisplayName", brandDisplayName);
            o.put("brandPrimaryColor", brandPrimaryColor);
            o.put("adLoadDelayMs", adLoadDelayMs);
            o.put("adShowDurationMs", adShowDurationMs);
            o.put("adReward", adReward);
            o.put("adLoadOutcome", adLoadOutcome);
            o.put("adShowOutcome", adShowOutcome);
            o.put("adLoadSupported", adLoadSupported);
            o.put("adShowSupported", adShowSupported);
            o.put("shareLinkPrefix", shareLinkPrefix);
            o.put("controlToken", controlToken);
            o.put("loginIntegrated", loginIntegrated);
            o.put("userHash", userHash);
            o.put("consentedData", consentedData);
            o.put("payOutcome", payOutcome);
            o.put("iapOutcome", iapOutcome);
            o.put("iapProducts", iapProducts);
            o.put("notificationAgreement", notificationAgreement);
            o.put("gameProfileFound", gameProfileFound);
            o.put("gameNickname", gameNickname);
            o.put("permissionDenied", permissionDenied);
            o.put("viralCampaignJson", viralCampaignJson);
            o.put("consoleRedirectMode", consoleRedirectMode);
            o.put("telemetryEndpoint", telemetryEndpoint);
            o.put("rankingServerUrl", rankingServerUrl);
            o.put("rankingAppSignature", rankingAppSignature);
            o.put("apiProxyBase", apiProxyBase);
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(o.toString(2).getBytes("UTF-8"));
            }
        } catch (Exception ignored) {
        }
    }

    public File file() {
        return file;
    }
}
