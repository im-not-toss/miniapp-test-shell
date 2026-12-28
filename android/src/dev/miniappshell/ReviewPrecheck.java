package dev.miniappshell;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 미니앱 심사 반려 사전 점검 규칙 엔진 (순수 Java, Android 의존성 없음).
 *
 * 실측 반려 사유·콘솔 규격(R1~R10)을 입력 메타데이터·HTML·체크리스트에 적용해
 * 통과/주의/위험 항목과 일반화된 실측 근거 한 줄을 돌려준다.
 */
public final class ReviewPrecheck {

    public enum Level {
        DANGER("위험"),
        WARN("주의"),
        PASS("통과");

        public final String label;

        Level(String label) {
            this.label = label;
        }
    }

    public static final class Input {
        public String appName = "";
        public String subtitle = "";
        public String category = "";
        public String keywords = "";
        public int logoWidth = 0;
        public int logoHeight = 0;
        public int screenshotCount = 0;
        public int screenshotWidth = 0;
        public int screenshotHeight = 0;
        public String html = "";
        public boolean hasSimilarApp = false;
        public boolean policyCategory = false;
        public boolean medicalHealthAd = false;
        public boolean gachaWithoutRealPrize = false;
        public boolean termsReady = false;
        public boolean firstScreenBackExitImplemented = false;
    }

    public static final class CheckItem {
        public final String ruleId;
        public final String title;
        public final Level level;
        public final String detail;
        public final String basis;

        public CheckItem(String ruleId, String title, Level level,
                String detail, String basis) {
            this.ruleId = ruleId;
            this.title = title;
            this.level = level;
            this.detail = detail;
            this.basis = basis;
        }
    }

    public static final class Result {
        public final List<CheckItem> items;
        public final int dangerCount;
        public final int warnCount;
        public final int passCount;

        Result(List<CheckItem> items, int dangerCount, int warnCount, int passCount) {
            this.items = Collections.unmodifiableList(items);
            this.dangerCount = dangerCount;
            this.warnCount = warnCount;
            this.passCount = passCount;
        }

        public String summary() {
            return "위험 " + dangerCount + "건 · 주의 " + warnCount
                    + "건 · 통과 " + passCount + "건";
        }

        public CheckItem find(String ruleId) {
            for (CheckItem item : items) {
                if (item.ruleId.equals(ruleId)) return item;
            }
            return null;
        }

        public String formatReport(Input input) {
            StringBuilder sb = new StringBuilder();
            sb.append("[미니앱 심사 사전 점검 결과]\n");
            if (input != null) {
                String name = safeTrim(input.appName);
                String cat = safeTrim(input.category);
                if (!name.isEmpty()) {
                    sb.append("앱 이름: ").append(name);
                    if (!cat.isEmpty()) sb.append(" (").append(cat).append(')');
                    sb.append('\n');
                } else if (!cat.isEmpty()) {
                    sb.append("카테고리: ").append(cat).append('\n');
                }
            }
            sb.append("요약: ").append(summary()).append("\n\n");
            for (CheckItem item : items) {
                sb.append('[').append(item.level.label).append("] ")
                        .append(item.title).append(" (").append(item.ruleId).append(")\n");
                sb.append("  - ").append(item.detail).append('\n');
                sb.append("  - 근거: ").append(item.basis).append('\n');
            }
            return sb.toString().trim();
        }
    }

    private static final Pattern KEYWORD_ALLOWED =
            Pattern.compile("^[가-힣A-Za-z0-9 ]+$");
    private static final Pattern HTML_BACK_TEXT =
            Pattern.compile("뒤로\\s*가기");
    private static final Pattern HTML_BACK_ARROW =
            Pattern.compile("[←‹]|&larr;|&lsaquo;|&#8592;|&#8249;", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_BACK_CLASS_OR_ID =
            Pattern.compile(
                    "<(?:button|a|div|span|header|nav|img|svg)\\b[^>]*\\b(?:class|id)\\s*=\\s*[\"'][^\"']*(?<![A-Za-z0-9])back(?![A-Za-z0-9])[^\"']*[\"']",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_BACK_ARIA =
            Pattern.compile(
                    "\\baria-label\\s*=\\s*[\"'][^\"']*(?:뒤로|(?<![A-Za-z0-9])back(?![A-Za-z0-9]))[^\"']*[\"']",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_HEADER_H1 =
            Pattern.compile("<header\\b[^>]*>[\\s\\S]{0,600}?<h1\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_H1 =
            Pattern.compile("<h1\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_MAX_SCALE =
            Pattern.compile("maximum-scale\\s*=\\s*[0-9.]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_EMPTY_SELECT =
            Pattern.compile("선택\\s*해\\s*주세요");
    private static final Pattern WATER_STANDALONE =
            Pattern.compile("(?:^|[\\s,·/|<>()\\[\\]])물(?:$|[\\s,·/|<>()\\[\\]]|섭취|마시)");

    private ReviewPrecheck() {}

    public static Result evaluate(Input input) {
        Input in = input != null ? input : new Input();
        List<CheckItem> raw = new ArrayList<>();

        // R8: 콘솔 메타데이터·이미지 규격
        raw.add(checkAppName(in));
        raw.add(checkSubtitle(in));
        raw.add(checkKeywords(in));
        raw.add(checkLogo(in));
        raw.add(checkScreenshots(in));

        // R1 & R6: 번들 HTML 스캔
        String html = in.html == null ? "" : in.html;
        if (html.trim().isEmpty()) {
            raw.add(new CheckItem(
                    "R1-html",
                    "번들 HTML 스캔",
                    Level.WARN,
                    "HTML이 입력되지 않았어요 (붙여넣기 또는 셸 번들 선택으로 스캔 가능)",
                    "자체 뒤로가기·중복 헤더는 실측 최다 반려 사유이므로 번들 HTML 사전 스캔을 권장합니다."
            ));
        } else {
            raw.add(checkHtmlBackButton(html));
            raw.add(checkHtmlRootH1(html));
            raw.add(checkHtmlMaximumScale(html));
            raw.add(checkHtmlEmptyStateCopy(html));
        }

        // 키워드·텍스트 기반 신호용 결합 문자열
        String signalText = combineSignalText(in);
        List<String> waterMatches = matchWaterSignals(signalText);
        List<String> healthMatches = matchTokens(signalText,
                new String[]{"건강", "의료", "병원", "진료", "예방접종"});
        boolean hasHealthSignal = !waterMatches.isEmpty() || !healthMatches.isEmpty();

        // R4, R2, R3, R5, R7, R9, R10
        raw.add(checkPolicyCategory(in, signalText));
        raw.add(checkGachaSignal(in, signalText));
        raw.add(checkTimerSignal(in, signalText));
        raw.add(checkWaterHealthSignal(in, waterMatches, healthMatches));
        raw.add(checkSimilarApp(in));
        raw.add(checkFirstScreenBackExit(in));
        raw.add(checkTermsReady(in));
        raw.add(checkAdGate(in, hasHealthSignal));
        raw.add(checkAgePolicy(signalText));

        // 심각도 순(위험 → 주의 → 통과)으로 정렬하되 같은 등급 내 규칙 순서는 유지한다.
        List<CheckItem> sorted = new ArrayList<>(raw.size());
        int danger = 0, warn = 0, pass = 0;
        for (CheckItem item : raw) {
            if (item.level == Level.DANGER) {
                sorted.add(item);
                danger++;
            }
        }
        for (CheckItem item : raw) {
            if (item.level == Level.WARN) {
                sorted.add(item);
                warn++;
            }
        }
        for (CheckItem item : raw) {
            if (item.level == Level.PASS) {
                sorted.add(item);
                pass++;
            }
        }
        return new Result(sorted, danger, warn, pass);
    }

    // ------------------------------------------------------------- R8 규격

    private static CheckItem checkAppName(Input in) {
        String basis = "콘솔 실측 규격: 한국어 앱 이름 10자(공백 제외), 영문 기능 이름 15자·단어 첫 글자만 대문자.";
        String trimmed = safeTrim(in.appName);
        if (trimmed.isEmpty()) {
            return new CheckItem("R8-name", "앱 이름 규격", Level.WARN,
                    "앱 이름이 입력되지 않았어요", basis);
        }
        int noSpaceLen = trimmed.replaceAll("\\s+", "").length();
        boolean asciiEnglish = isAsciiEnglish(trimmed);
        if (asciiEnglish) {
            if (noSpaceLen > 15) {
                return new CheckItem("R8-name", "앱 이름 규격", Level.DANGER,
                        "공백 제외 " + noSpaceLen + "자로 영문 기능 이름 15자 상한을 초과했어요", basis);
            }
            if (!isTitleCase(trimmed)) {
                return new CheckItem("R8-name", "앱 이름 규격", Level.WARN,
                        "영문 기능 이름은 각 단어 첫 글자만 대문자여야 해요 (공백 제외 " + noSpaceLen + "자)", basis);
            }
            if (noSpaceLen > 10) {
                return new CheckItem("R8-name", "앱 이름 규격", Level.WARN,
                        "공백 제외 " + noSpaceLen + "자 — 영문 기준(15자) 이내이나 한국어 기준(10자)을 초과해요", basis);
            }
            return new CheckItem("R8-name", "앱 이름 규격", Level.PASS,
                    "공백 제외 " + noSpaceLen + "자, 영문 대소문자 규격 충족", basis);
        }
        if (noSpaceLen > 10) {
            return new CheckItem("R8-name", "앱 이름 규격", Level.DANGER,
                    "공백 제외 " + noSpaceLen + "자로 10자 상한을 초과했어요", basis);
        }
        return new CheckItem("R8-name", "앱 이름 규격", Level.PASS,
                "공백 제외 " + noSpaceLen + "자 (10자 이내)", basis);
    }

    private static CheckItem checkSubtitle(Input in) {
        String basis = "콘솔 실측 규격: 부제는 20자 이하이며 하이픈(-) 포함 시 등록이 반려됩니다.";
        String trimmed = safeTrim(in.subtitle);
        if (trimmed.isEmpty()) {
            return new CheckItem("R8-subtitle", "부제 규격", Level.WARN,
                    "부제가 입력되지 않았어요", basis);
        }
        int len = trimmed.length();
        boolean tooLong = len > 20;
        boolean hasHyphen = trimmed.indexOf('-') >= 0
                || trimmed.indexOf('\u2013') >= 0
                || trimmed.indexOf('\u2014') >= 0;
        if (tooLong && hasHyphen) {
            return new CheckItem("R8-subtitle", "부제 규격", Level.DANGER,
                    len + "자(20자 초과)이며 하이픈(-)이 포함되어 있어요", basis);
        }
        if (tooLong) {
            return new CheckItem("R8-subtitle", "부제 규격", Level.DANGER,
                    len + "자로 20자 상한을 초과했어요", basis);
        }
        if (hasHyphen) {
            return new CheckItem("R8-subtitle", "부제 규격", Level.DANGER,
                    "하이픈(-)이 포함되어 있어요 (부제에 하이픈 사용 불가)", basis);
        }
        return new CheckItem("R8-subtitle", "부제 규격", Level.PASS,
                len + "자, 하이픈 없음", basis);
    }

    private static CheckItem checkKeywords(Input in) {
        String basis = "콘솔 실측 규격: 키워드 1~10개, 각 20자 이하, 한글·영문·숫자·공백만 허용, 중복 금지.";
        String raw = safeTrim(in.keywords);
        List<String> tokens = new ArrayList<>();
        if (!raw.isEmpty()) {
            String[] parts = raw.split(",");
            for (String p : parts) {
                String t = p.trim();
                if (!t.isEmpty()) tokens.add(t);
            }
        }
        if (tokens.isEmpty()) {
            return new CheckItem("R8-keywords", "키워드 규격", Level.DANGER,
                    "키워드가 없어요 (1~10개 필수)", basis);
        }
        List<String> issues = new ArrayList<>();
        if (tokens.size() > 10) {
            issues.add("총 " + tokens.size() + "개 (10개 초과)");
        }
        List<String> tooLong = new ArrayList<>();
        List<String> invalidChars = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<String> dups = new ArrayList<>();
        for (String t : tokens) {
            if (t.length() > 20) {
                tooLong.add(t + "(" + t.length() + "자)");
            }
            if (!KEYWORD_ALLOWED.matcher(t).matches()) {
                invalidChars.add(t);
            }
            String norm = t.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            if (!seen.add(norm)) {
                dups.add(t);
            }
        }
        if (!tooLong.isEmpty()) {
            issues.add("20자 초과: " + join(tooLong, ", "));
        }
        if (!invalidChars.isEmpty()) {
            issues.add("허용 외 문자(한글·영문·숫자·공백만 가능): " + join(invalidChars, ", "));
        }
        if (!dups.isEmpty()) {
            issues.add("중복 키워드: " + join(dups, ", "));
        }
        if (!issues.isEmpty()) {
            return new CheckItem("R8-keywords", "키워드 규격", Level.DANGER,
                    join(issues, " / "), basis);
        }
        return new CheckItem("R8-keywords", "키워드 규격", Level.PASS,
                tokens.size() + "개, 길이·문자·중복 규격 충족", basis);
    }

    private static CheckItem checkLogo(Input in) {
        String basis = "콘솔 실측 규격: 앱 로고는 600×600px 고정입니다.";
        if (in.logoWidth <= 0 && in.logoHeight <= 0) {
            return new CheckItem("R8-logo", "로고 크기 (600×600)", Level.WARN,
                    "로고 크기가 입력되지 않았어요 (600×600px 필요)", basis);
        }
        if (in.logoWidth == 600 && in.logoHeight == 600) {
            return new CheckItem("R8-logo", "로고 크기 (600×600)", Level.PASS,
                    "600×600px 규격 충족", basis);
        }
        return new CheckItem("R8-logo", "로고 크기 (600×600)", Level.DANGER,
                in.logoWidth + "×" + in.logoHeight + "px — 600×600px 정사각형이 아니에요", basis);
    }

    private static CheckItem checkScreenshots(Input in) {
        String basis = "콘솔 실측 규격: 스크린샷은 세로 636×1048 또는 가로 1504×741 규격으로 최소 3장 필요합니다.";
        if (in.screenshotCount <= 0 && in.screenshotWidth <= 0 && in.screenshotHeight <= 0) {
            return new CheckItem("R8-screenshot", "스크린샷 개수·크기", Level.WARN,
                    "스크린샷 정보가 입력되지 않았어요 (최소 3장, 636×1048 또는 1504×741)", basis);
        }
        boolean countOk = in.screenshotCount >= 3;
        boolean sizeEntered = in.screenshotWidth > 0 || in.screenshotHeight > 0;
        boolean sizeOk = (in.screenshotWidth == 636 && in.screenshotHeight == 1048)
                || (in.screenshotWidth == 1504 && in.screenshotHeight == 741);

        List<String> errors = new ArrayList<>();
        if (!countOk) {
            errors.add(in.screenshotCount + "장 (최소 3장 미만)");
        }
        if (sizeEntered && !sizeOk) {
            errors.add(in.screenshotWidth + "×" + in.screenshotHeight
                    + "px (636×1048 또는 1504×741 외 크기)");
        }
        if (!errors.isEmpty()) {
            return new CheckItem("R8-screenshot", "스크린샷 개수·크기", Level.DANGER,
                    join(errors, " / "), basis);
        }
        if (!sizeEntered) {
            return new CheckItem("R8-screenshot", "스크린샷 개수·크기", Level.WARN,
                    in.screenshotCount + "장 확인됨, 해상도 미입력 (636×1048 또는 1504×741 확인 필요)", basis);
        }
        return new CheckItem("R8-screenshot", "스크린샷 개수·크기", Level.PASS,
                in.screenshotCount + "장 · " + in.screenshotWidth + "×"
                        + in.screenshotHeight + "px 규격 충족", basis);
    }

    // ------------------------------------------------------------- R1·R6 HTML 스캔

    private static CheckItem checkHtmlBackButton(String html) {
        String basis = "자체 뒤로가기·헤더가 플랫폼 내비게이션 바와 중복되는 문제는 실측 최다 빈도 반려 사유입니다.";
        List<String> hits = new ArrayList<>();
        if (HTML_BACK_TEXT.matcher(html).find()) hits.add("'뒤로가기' 텍스트");
        if (HTML_BACK_ARROW.matcher(html).find()) hits.add("←/‹ 화살표 기호");
        if (HTML_BACK_CLASS_OR_ID.matcher(html).find()) hits.add("back 클래스/ID 버튼");
        if (HTML_BACK_ARIA.matcher(html).find()) hits.add("back aria-label");
        if (!hits.isEmpty()) {
            return new CheckItem("R1-back", "HTML 자체 뒤로가기 패턴", Level.DANGER,
                    "감지됨: " + join(hits, ", "), basis);
        }
        return new CheckItem("R1-back", "HTML 자체 뒤로가기 패턴", Level.PASS,
                "자체 뒤로가기 버튼 패턴이 감지되지 않았어요", basis);
    }

    private static CheckItem checkHtmlRootH1(String html) {
        String basis = "상단 자체 헤더가 플랫폼 내비게이션 바 제목과 중복되면 UI 중복 반려 사유가 됩니다.";
        if (HTML_HEADER_H1.matcher(html).find()) {
            return new CheckItem("R1-h1", "HTML 루트 h1 헤더", Level.DANGER,
                    "<header> 내부 <h1> 헤더가 감지되었어요 — 내비게이션 바 제목 중복 위험이 높아요", basis);
        }
        if (HTML_H1.matcher(html).find()) {
            return new CheckItem("R1-h1", "HTML 루트 h1 헤더", Level.WARN,
                    "<h1> 헤더 태그가 감지되었어요 — 플랫폼 내비게이션 바 제목과 중복되지 않는지 확인하세요", basis);
        }
        return new CheckItem("R1-h1", "HTML 루트 h1 헤더", Level.PASS,
                "루트 <h1> 헤더가 감지되지 않았어요", basis);
    }

    private static CheckItem checkHtmlMaximumScale(String html) {
        String basis = "viewport의 maximum-scale 제한은 확대·접근성 및 레이아웃 검수 지적 대상이 될 수 있습니다.";
        Matcher m = HTML_MAX_SCALE.matcher(html);
        if (m.find()) {
            return new CheckItem("R1-viewport", "HTML viewport maximum-scale", Level.WARN,
                    "viewport에 " + m.group() + " 설정이 감지되었어요 — 확대 제한 필요성을 확인하세요", basis);
        }
        return new CheckItem("R1-viewport", "HTML viewport maximum-scale", Level.PASS,
                "viewport에 maximum-scale 설정이 감지되지 않았어요", basis);
    }

    private static CheckItem checkHtmlEmptyStateCopy(String html) {
        String basis = "빈 상태 문구가 '선택해 주세요'처럼 행동을 안내하지 않으면 '등록해 주세요' 등으로 수정을 요구받습니다.";
        if (HTML_EMPTY_SELECT.matcher(html).find()) {
            return new CheckItem("R6-empty", "HTML 빈 상태 안내 문구", Level.WARN,
                    "'선택해 주세요' 문구 감지 — 데이터가 비어 있을 때 구체적 행동('등록해 주세요' 등)을 안내하는지 확인하세요", basis);
        }
        return new CheckItem("R6-empty", "HTML 빈 상태 안내 문구", Level.PASS,
                "모호한 빈 상태 문구('선택해 주세요')가 감지되지 않았어요", basis);
    }

    // ------------------------------------------------------------- R2·R4 키워드 신호

    private static CheckItem checkPolicyCategory(Input in, String signalText) {
        String basis = "부동산(청약·복비 등) 등 정책 검토 중 카테고리는 입점이 어렵다는 사유로 반려된 실측 사례가 있습니다.";
        List<String> hits = matchTokens(signalText, new String[]{"부동산", "청약", "복비"});
        if (in.policyCategory || !hits.isEmpty()) {
            List<String> reasons = new ArrayList<>();
            if (in.policyCategory) reasons.add("부동산·금융 정책 카테고리 체크됨");
            if (!hits.isEmpty()) reasons.add("감지 키워드: " + join(hits, ", "));
            return new CheckItem("R4-policy", "정책 검토 중 카테고리", Level.DANGER,
                    join(reasons, " / ") + " — 입점 보류·반려 위험이 높아요", basis);
        }
        return new CheckItem("R4-policy", "정책 검토 중 카테고리", Level.PASS,
                "부동산·금융 정책 제한 신호가 없어요", basis);
    }

    private static CheckItem checkGachaSignal(Input in, String signalText) {
        String basis = "뽑기·가챠 형태나 경품 표현은 카테고리 불일치 및 변경 권고로 반려된 실측 사례가 있습니다.";
        List<String> hits = matchTokens(signalText, new String[]{"뽑기", "가챠", "경품"});
        if (in.gachaWithoutRealPrize) {
            String extra = hits.isEmpty() ? "" : " · 감지 키워드: " + join(hits, ", ");
            return new CheckItem("R2-gacha", "뽑기·가챠·경품 카테고리 신호", Level.DANGER,
                    "실제 경품 없는 뽑기 체크됨" + extra + " — 카테고리 불일치·변경 권고 위험이 높아요", basis);
        }
        if (!hits.isEmpty()) {
            return new CheckItem("R2-gacha", "뽑기·가챠·경품 카테고리 신호", Level.WARN,
                    "감지 키워드: " + join(hits, ", ") + " — 뽑기/가챠·경품 오해 및 카테고리 변경 권고 가능성을 확인하세요", basis);
        }
        return new CheckItem("R2-gacha", "뽑기·가챠·경품 카테고리 신호", Level.PASS,
                "뽑기·가챠·경품 관련 신호가 없어요", basis);
    }

    private static CheckItem checkTimerSignal(Input in, String signalText) {
        String basis = "타이머·집중 도구는 '도구 > 일정·할 일 > 집중·타이머'로 카테고리 변경이 권고된 실측 사례가 있습니다.";
        List<String> hits = matchTokens(signalText, new String[]{"타이머", "뽀모도로", "포모도로"});
        if (!hits.isEmpty()) {
            String cat = safeTrim(in.category);
            if (cat.contains("집중") && cat.contains("타이머")) {
                return new CheckItem("R2-timer", "타이머·뽀모도로 카테고리", Level.PASS,
                        "감지 키워드(" + join(hits, ", ") + ")와 권장 카테고리가 일치해요", basis);
            }
            return new CheckItem("R2-timer", "타이머·뽀모도로 카테고리", Level.WARN,
                    "감지 키워드: " + join(hits, ", ") + " — 카테고리를 '도구 > 일정·할 일 > 집중·타이머'로 맞추세요", basis);
        }
        return new CheckItem("R2-timer", "타이머·뽀모도로 카테고리", Level.PASS,
                "타이머·뽀모도로 카테고리 변경 신호가 없어요", basis);
    }

    private static CheckItem checkWaterHealthSignal(Input in,
            List<String> waterMatches, List<String> healthMatches) {
        String basis = "물 섭취·건강 서비스는 '건강 > 식습관 > 수분·카페인 관리' 카테고리 변경 권고 및 의료 광고 제한 사례가 있습니다.";
        if (!waterMatches.isEmpty()) {
            String cat = safeTrim(in.category);
            List<String> all = new ArrayList<>(waterMatches);
            all.addAll(healthMatches);
            if (cat.contains("수분") && healthMatches.isEmpty()) {
                return new CheckItem("R2-water-health", "물·건강·의료 카테고리/광고 신호", Level.PASS,
                        "수분 섭취 권장 카테고리(건강 > 식습관 > 수분·카페인 관리)와 일치해요", basis);
            }
            return new CheckItem("R2-water-health", "물·건강·의료 카테고리/광고 신호", Level.WARN,
                    "감지 신호: " + join(all, ", ")
                            + " — '건강 > 식습관 > 수분·카페인 관리' 카테고리 일치와 광고 정책을 확인하세요",
                    basis);
        }
        if (!healthMatches.isEmpty()) {
            return new CheckItem("R2-water-health", "물·건강·의료 카테고리/광고 신호", Level.WARN,
                    "건강·의료 키워드 감지: " + join(healthMatches, ", ")
                            + " — 카테고리 적합성 및 의료 광고 정책을 재확인하세요",
                    basis);
        }
        return new CheckItem("R2-water-health", "물·건강·의료 카테고리/광고 신호", Level.PASS,
                "물·건강·의료 관련 주의 신호가 없어요", basis);
    }

    // ------------------------------------------------------------- R3·R5·R7·R9·R10 체크박스·정책

    private static CheckItem checkSimilarApp(Input in) {
        String basis = "동일 워크스페이스에 유사 기능·주제의 앱이 있으면 앱정보 심사에서 반려된 실측 사례가 있습니다.";
        if (in.hasSimilarApp) {
            return new CheckItem("R3-similar", "동일 워크스페이스 유사 앱", Level.DANGER,
                    "같은 워크스페이스에 유사 앱 있음 — 차별화 근거 없이는 앱정보 반려 위험이 높아요", basis);
        }
        return new CheckItem("R3-similar", "동일 워크스페이스 유사 앱", Level.PASS,
                "동일 워크스페이스 유사 앱 없음", basis);
    }

    private static CheckItem checkFirstScreenBackExit(Input in) {
        String basis = "최초 진입 화면에서 뒤로가기 시 앱 종료가 동작하지 않으면 기능 심사에서 반려된 실측 사례가 있습니다.";
        if (!in.firstScreenBackExitImplemented) {
            return new CheckItem("R5-back-exit", "최초 화면 뒤로가기 종료", Level.DANGER,
                    "최초 화면 뒤로가기 종료 미구현 — 심사 반려 사유예요", basis);
        }
        return new CheckItem("R5-back-exit", "최초 화면 뒤로가기 종료", Level.PASS,
                "최초 화면 뒤로가기 종료 구현됨", basis);
    }

    private static CheckItem checkTermsReady(Input in) {
        String basis = "이용약관이 누락되면 앱정보가 반려되며, 채널톡으로 약관 전달 후 승인된 실측 사례가 있습니다.";
        if (!in.termsReady) {
            return new CheckItem("R7-terms", "이용약관 준비", Level.DANGER,
                    "이용약관 미준비 — 제출 전 약관 준비 및 채널톡 전달 준비가 필요해요", basis);
        }
        return new CheckItem("R7-terms", "이용약관 준비", Level.PASS,
                "이용약관 준비됨", basis);
    }

    private static CheckItem checkAdGate(Input in, boolean hasHealthSignal) {
        String basis = "누적 자연 유입 500명 미달 시 광고 노출이 제한되며, 의료 광고는 정책 재확인 전 활성화하면 안 됩니다.";
        if (in.medicalHealthAd) {
            return new CheckItem("R9-ad-gate", "광고 500명 게이트·의료 광고", Level.DANGER,
                    "의료·건강 광고 예정 체크됨 — 정책 재확인 전 광고를 비활성화하고, 누적 자연 유입 500명 게이트를 확인하세요",
                    basis);
        }
        if (hasHealthSignal) {
            return new CheckItem("R9-ad-gate", "광고 500명 게이트·의료 광고", Level.WARN,
                    "물·건강·의료 신호 감지 — 광고 도입 시 의료 광고 정책 재확인 및 누적 자연 유입 500명 미달 노출 제한을 확인하세요",
                    basis);
        }
        return new CheckItem("R9-ad-gate", "광고 500명 게이트·의료 광고", Level.PASS,
                "의료·건강 광고 미예정 (참고: 광고 노출은 누적 자연 유입 500명 도달 전 제한됨)", basis);
    }

    private static CheckItem checkAgePolicy(String signalText) {
        String basis = "플랫폼 연령 등급은 만 19세 이상 고정으로 운영됩니다.";
        List<String> minorHits = matchTokens(signalText,
                new String[]{"어린이", "유아", "키즈", "초등", "중등", "고등", "청소년", "미성년"});
        if (!minorHits.isEmpty()) {
            return new CheckItem("R10-age", "연령 정책 (만 19세 고정)", Level.WARN,
                    "미성년 대상 신호 감지(" + join(minorHits, ", ")
                            + ") — 플랫폼은 만 19세 이상 고정이라 대상 기획을 확인하세요",
                    basis);
        }
        return new CheckItem("R10-age", "연령 정책 (만 19세 고정)", Level.PASS,
                "플랫폼 연령 만 19세 이상 고정 확인 (별도 전 연령 설정 불가)", basis);
    }

    // ------------------------------------------------------------- 유틸

    private static String combineSignalText(Input in) {
        return safeTrim(in.appName) + " " + safeTrim(in.subtitle) + " "
                + safeTrim(in.category) + " " + safeTrim(in.keywords);
    }

    private static List<String> matchTokens(String text, String[] tokens) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        String lower = text.toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (lower.contains(token.toLowerCase(Locale.ROOT))) {
                out.add(token);
            }
        }
        return out;
    }

    private static List<String> matchWaterSignals(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        if (WATER_STANDALONE.matcher(text).find()) out.add("물");
        if (text.contains("수분")) out.add("수분");
        return out;
    }

    private static boolean isAsciiEnglish(String s) {
        boolean hasLetter = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 128) return false;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) hasLetter = true;
        }
        return hasLetter;
    }

    private static boolean isTitleCase(String s) {
        String[] words = s.trim().split("\\s+");
        for (String w : words) {
            if (w.isEmpty()) continue;
            boolean firstLetterSeen = false;
            for (int i = 0; i < w.length(); i++) {
                char c = w.charAt(i);
                if (Character.isLetter(c)) {
                    if (!firstLetterSeen) {
                        if (!Character.isUpperCase(c)) return false;
                        firstLetterSeen = true;
                    } else {
                        if (!Character.isLowerCase(c)) return false;
                    }
                }
            }
        }
        return true;
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String join(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }
}
