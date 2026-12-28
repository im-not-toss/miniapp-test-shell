import dev.miniappshell.ReviewPrecheck;
import dev.miniappshell.ReviewPrecheck.CheckItem;
import dev.miniappshell.ReviewPrecheck.Input;
import dev.miniappshell.ReviewPrecheck.Level;
import dev.miniappshell.ReviewPrecheck.Result;

/**
 * ReviewPrecheck 규칙 엔진(R1~R10) 단위 테스트.
 * tools/review-precheck-test.sh로 컴파일·실행한다.
 */
public final class ReviewPrecheckTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean cond, String detail) {
        if (cond) {
            passed++;
            System.out.println("  ok   " + name);
        } else {
            failed++;
            System.err.println("  FAIL " + name + (detail == null ? "" : " — " + detail));
        }
    }

    private static void expectLevel(String name, Result res, String ruleId, Level want) {
        CheckItem item = res.find(ruleId);
        if (item == null) {
            check(name, false, "missing ruleId=" + ruleId);
            return;
        }
        check(name, item.level == want,
                "ruleId=" + ruleId + " want=" + want + " got=" + item.level
                        + " (" + item.detail + ")");
        check(name + " has basis", item.basis != null && !item.basis.trim().isEmpty(),
                "empty basis for " + ruleId);
    }

    private static Input cleanInput() {
        Input in = new Input();
        in.appName = "초간단 가계부"; // 공백 제외 6자
        in.subtitle = "매일 소비를 빠르게 기록해요"; // 14자, 하이픈 없음
        in.category = "금융 > 가계부";
        in.keywords = "가계부, 지출 기록, 예산 관리";
        in.logoWidth = 600;
        in.logoHeight = 600;
        in.screenshotCount = 3;
        in.screenshotWidth = 636;
        in.screenshotHeight = 1048;
        in.html = "<!doctype html><html><head>"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "</head><body class=\"background-white\">"
                + "<main><h2>오늘 기록</h2><p>항목을 등록해 주세요</p></main>"
                + "</body></html>";
        in.hasSimilarApp = false;
        in.policyCategory = false;
        in.medicalHealthAd = false;
        in.gachaWithoutRealPrize = false;
        in.termsReady = true;
        in.firstScreenBackExitImplemented = true;
        return in;
    }

    public static void main(String[] args) {
        // 1. 정상 입력 전체 통과
        {
            Input in = cleanInput();
            Result r = ReviewPrecheck.evaluate(in);
            check("clean input has 0 dangers", r.dangerCount == 0,
                    "got danger=" + r.dangerCount + " summary=" + r.summary());
            check("clean input has 0 warns", r.warnCount == 0,
                    "got warn=" + r.warnCount + " summary=" + r.summary());
            check("clean input report contains summary",
                    r.formatReport(in).contains(r.summary()), r.formatReport(in));
        }

        // 2. R8 이름: 공백 제외 10자 경계 + 영문 15자·TitleCase
        {
            Input in = cleanInput();
            in.appName = "가나다라 마바사아 자차"; // 공백 제외 10자 -> PASS
            expectLevel("name exact 10 chars (excluding spaces)",
                    ReviewPrecheck.evaluate(in), "R8-name", Level.PASS);

            in.appName = "가나다라 마바사아 자차카"; // 공백 제외 11자 -> DANGER
            expectLevel("name 11 chars exceeds 10",
                    ReviewPrecheck.evaluate(in), "R8-name", Level.DANGER);

            in.appName = "Quick Note"; // 영문 9자 TitleCase -> PASS
            expectLevel("english title case <=10",
                    ReviewPrecheck.evaluate(in), "R8-name", Level.PASS);

            in.appName = "quick note"; // 영문 소문자 -> WARN
            expectLevel("english lowercase warns",
                    ReviewPrecheck.evaluate(in), "R8-name", Level.WARN);

            in.appName = "VeryLongEnglishFeatureName"; // 영문 >15자 -> DANGER
            expectLevel("english >15 chars danger",
                    ReviewPrecheck.evaluate(in), "R8-name", Level.DANGER);
        }

        // 3. R8 부제: 20자 초과, 하이픈
        {
            Input in = cleanInput();
            in.subtitle = "12345678901234567890"; // 20자 -> PASS
            expectLevel("subtitle exact 20 chars",
                    ReviewPrecheck.evaluate(in), "R8-subtitle", Level.PASS);

            in.subtitle = "123456789012345678901"; // 21자 -> DANGER
            expectLevel("subtitle 21 chars danger",
                    ReviewPrecheck.evaluate(in), "R8-subtitle", Level.DANGER);

            in.subtitle = "빠른 기록 - 간편 메모"; // 하이픈 -> DANGER
            expectLevel("subtitle hyphen danger",
                    ReviewPrecheck.evaluate(in), "R8-subtitle", Level.DANGER);
        }

        // 4. R8 키워드: 0개, 11개, 20자 초과, 특수문자, 중복
        {
            Input in = cleanInput();
            in.keywords = "";
            expectLevel("keywords empty danger",
                    ReviewPrecheck.evaluate(in), "R8-keywords", Level.DANGER);

            in.keywords = "하나, 둘, 셋, 넷, 다섯, 여섯, 일곱, 여덟, 아홉, 열, 열하나";
            expectLevel("keywords >10 danger",
                    ReviewPrecheck.evaluate(in), "R8-keywords", Level.DANGER);

            in.keywords = "스무글자를초과하는매우긴키워드입력테스트입니다";
            expectLevel("keyword >20 chars danger",
                    ReviewPrecheck.evaluate(in), "R8-keywords", Level.DANGER);

            in.keywords = "가계부, #할인";
            expectLevel("keyword special char danger",
                    ReviewPrecheck.evaluate(in), "R8-keywords", Level.DANGER);

            in.keywords = "메모, 기록, 메모";
            expectLevel("keyword duplicate danger",
                    ReviewPrecheck.evaluate(in), "R8-keywords", Level.DANGER);

            in.keywords = "Note, note";
            expectLevel("keyword case-insensitive duplicate danger",
                    ReviewPrecheck.evaluate(in), "R8-keywords", Level.DANGER);

            in.keywords = "가계부, Budget 2026, 하루 지출";
            expectLevel("keywords valid mix",
                    ReviewPrecheck.evaluate(in), "R8-keywords", Level.PASS);
        }

        // 5. R8 로고: 600x600
        {
            Input in = cleanInput();
            in.logoWidth = 512;
            in.logoHeight = 512;
            expectLevel("logo 512x512 danger",
                    ReviewPrecheck.evaluate(in), "R8-logo", Level.DANGER);

            in.logoWidth = 0;
            in.logoHeight = 0;
            expectLevel("logo missing warns",
                    ReviewPrecheck.evaluate(in), "R8-logo", Level.WARN);
        }

        // 6. R8 스크린샷: 3장 미만, 636x1048 / 1504x741 외 크기
        {
            Input in = cleanInput();
            in.screenshotCount = 2;
            expectLevel("screenshots <3 danger",
                    ReviewPrecheck.evaluate(in), "R8-screenshot", Level.DANGER);

            in.screenshotCount = 4;
            in.screenshotWidth = 1080;
            in.screenshotHeight = 1920;
            expectLevel("screenshots wrong size danger",
                    ReviewPrecheck.evaluate(in), "R8-screenshot", Level.DANGER);

            in.screenshotCount = 3;
            in.screenshotWidth = 1504;
            in.screenshotHeight = 741;
            expectLevel("screenshots landscape 1504x741 pass",
                    ReviewPrecheck.evaluate(in), "R8-screenshot", Level.PASS);
        }

        // 7. R1 & R6 HTML 스캔: 뒤로가기, 루트 h1, maximum-scale, 빈 상태 문구, background 오탐 방지
        {
            Input in = cleanInput();
            in.html = "";
            expectLevel("empty html warns",
                    ReviewPrecheck.evaluate(in), "R1-html", Level.WARN);

            in.html = "<html><body><button>뒤로가기</button></body></html>";
            expectLevel("html back text danger",
                    ReviewPrecheck.evaluate(in), "R1-back", Level.DANGER);

            in.html = "<html><body><button>←</button></body></html>";
            expectLevel("html left arrow danger",
                    ReviewPrecheck.evaluate(in), "R1-back", Level.DANGER);

            in.html = "<html><body><span>‹ 홈</span></body></html>";
            expectLevel("html angle arrow danger",
                    ReviewPrecheck.evaluate(in), "R1-back", Level.DANGER);

            in.html = "<html><body><button class=\"nav-back-btn\">이전</button></body></html>";
            expectLevel("html back class danger",
                    ReviewPrecheck.evaluate(in), "R1-back", Level.DANGER);

            in.html = "<html><body><div class=\"background feedback callback\">OK</div></body></html>";
            expectLevel("html background/callback does not false-positive",
                    ReviewPrecheck.evaluate(in), "R1-back", Level.PASS);

            in.html = "<html><body><h1>앱 제목</h1></body></html>";
            expectLevel("html standalone h1 warns",
                    ReviewPrecheck.evaluate(in), "R1-h1", Level.WARN);

            in.html = "<html><body><header><h1>앱 제목</h1></header></body></html>";
            expectLevel("html header h1 danger",
                    ReviewPrecheck.evaluate(in), "R1-h1", Level.DANGER);

            in.html = "<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1.0\"></head></html>";
            expectLevel("html maximum-scale warns",
                    ReviewPrecheck.evaluate(in), "R1-viewport", Level.WARN);

            in.html = "<html><body><p>항목을 선택해 주세요</p></body></html>";
            expectLevel("html empty state copy warns (R6)",
                    ReviewPrecheck.evaluate(in), "R6-empty", Level.WARN);
        }

        // 8. 키워드 신호: 부동산·청약·복비 / 뽑기·가챠·경품 / 타이머·뽀모도로 / 물·건강·의료
        {
            Input in = cleanInput();
            in.keywords = "청약 가점, 복비 계산";
            expectLevel("policy keyword signal danger (R4)",
                    ReviewPrecheck.evaluate(in), "R4-policy", Level.DANGER);

            in = cleanInput();
            in.keywords = "크리스마스 선물, 랜덤 뽑기";
            Result gachaRes = ReviewPrecheck.evaluate(in);
            expectLevel("gacha keyword warns (R2)", gachaRes, "R2-gacha", Level.WARN);
            expectLevel("gift word does not false-positive water (R2)",
                    gachaRes, "R2-water-health", Level.PASS);

            in.gachaWithoutRealPrize = true;
            expectLevel("gacha without real prize checkbox danger (R2)",
                    ReviewPrecheck.evaluate(in), "R2-gacha", Level.DANGER);

            in = cleanInput();
            in.keywords = "집중 뽀모도로, 공부 타이머";
            in.category = "도구 > 메모";
            expectLevel("timer keyword category mismatch warns (R2)",
                    ReviewPrecheck.evaluate(in), "R2-timer", Level.WARN);

            in.category = "도구 > 일정·할 일 > 집중·타이머";
            expectLevel("timer keyword category match pass (R2)",
                    ReviewPrecheck.evaluate(in), "R2-timer", Level.PASS);

            in = cleanInput();
            in.keywords = "물 섭취, 수분 기록";
            in.category = "생활 > 유틸리티";
            Result waterRes = ReviewPrecheck.evaluate(in);
            expectLevel("water keyword warns category (R2)",
                    waterRes, "R2-water-health", Level.WARN);
            expectLevel("water keyword warns ad gate (R9)",
                    waterRes, "R9-ad-gate", Level.WARN);

            in = cleanInput();
            in.keywords = "건강 기록, 의료 상담";
            Result medRes = ReviewPrecheck.evaluate(in);
            expectLevel("health/medical keyword warns (R2)",
                    medRes, "R2-water-health", Level.WARN);
            expectLevel("health/medical keyword warns ad gate (R9)",
                    medRes, "R9-ad-gate", Level.WARN);
        }

        // 9. 체크박스 경고: 유사 앱 / 정책 카테고리 / 약관 미준비 / 뒤로가기 종료 미구현 / 의료 광고 / 만 19세
        {
            Input in = cleanInput();
            in.hasSimilarApp = true;
            in.policyCategory = true;
            in.medicalHealthAd = true;
            in.termsReady = false;
            in.firstScreenBackExitImplemented = false;
            in.keywords = "어린이 공부";
            Result r = ReviewPrecheck.evaluate(in);
            expectLevel("similar app danger (R3)", r, "R3-similar", Level.DANGER);
            expectLevel("policy checkbox danger (R4)", r, "R4-policy", Level.DANGER);
            expectLevel("back exit unimplemented danger (R5)", r, "R5-back-exit", Level.DANGER);
            expectLevel("terms not ready danger (R7)", r, "R7-terms", Level.DANGER);
            expectLevel("medical ad danger (R9)", r, "R9-ad-gate", Level.DANGER);
            expectLevel("minor keyword age warning (R10)", r, "R10-age", Level.WARN);

            // 정렬 검증: DANGER가 WARN/PASS보다 먼저 나온다.
            boolean seenNonDanger = false;
            boolean orderOk = true;
            for (CheckItem item : r.items) {
                if (item.level != Level.DANGER) seenNonDanger = true;
                else if (seenNonDanger) orderOk = false;
            }
            check("items sorted danger-first", orderOk, "danger appeared after non-danger");
        }

        System.out.println("review-precheck-test: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
