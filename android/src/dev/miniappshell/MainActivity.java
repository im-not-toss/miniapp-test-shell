package dev.miniappshell;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebStorage;
import android.webkit.WebViewClient;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.tasks.Task;
import com.google.android.play.core.review.ReviewException;
import com.google.android.play.core.review.ReviewInfo;
import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 미니앱 테스트 셸 — 명세(miniapp-test-shell-spec-2026-12-05) 구현.
 * 시스템 웹뷰 + 호스트 주입(__appsInTossConstants·__appsInToss·모의 tossBridge)
 * + 브릿지 라우터로 토스 미니앱 환경을 재현한다. 콘솔 테스트 푸시 수신은 범위 밖이다 (명세 0절).
 *
 * 화면은 단축어 문법으로
 * 구성한다: 홈 = 큰 제목 + 번들 타일 2열 그리드 (탭 = 바로 실행, ••• = 상세),
 * 상세 = 정보 카드 1개 + 브릿지 로그 타임라인, 실행 = 웹뷰 + 같은 타임라인이
 * 상태판. 기능(브릿지·서버·번들 로드)은 1단계와 동일하고 화면만 이 구조다.
 */
public class MainActivity extends Activity implements BridgeRouter.Host, ShellServer.BootstrapProvider {

    // 색 토큰 (정본 §4). 상태색은 흰 배경·BG 배경·흰 글자 배경 어느
    // 쪽으로 써도 대비 4.5:1 이상이 되게 잡았다 (2026-12-29 실측 계산:
    // BLUE 5.45/4.88, RED 5.75/5.15, GREEN 5.95/5.33, AMBER 5.59/5.01,
    // GRAY 5.07/4.54 — 흰/BG 순).
    private static final int BG = Color.rgb(242, 242, 247);
    private static final int INK = Color.rgb(28, 28, 30);
    private static final int GRAY = Color.rgb(110, 110, 115);
    private static final int HAIR = Color.rgb(198, 198, 200);
    private static final int CARD_HAIR = Color.rgb(229, 229, 234);
    private static final int BLUE = Color.rgb(0, 100, 220);
    private static final int RED = Color.rgb(200, 30, 20);
    private static final int GREEN = Color.rgb(25, 115, 45);
    private static final int AMBER = Color.rgb(150, 90, 0);

    private static final int SCREEN_HOME = 0;
    private static final int SCREEN_DETAIL = 1;
    private static final int SCREEN_RUN = 2;
    private static final int SCREEN_CONSOLE = 3;

    private static final int SESSION_NONE = 0;
    private static final int SESSION_APP = 1;
    private static final int SESSION_PROBE = 2;
    private static final int SESSION_URL = 3;

    private WebView webView;

    private LinearLayout homeScreen;
    private LinearLayout detailScreen;
    private LinearLayout runScreen;
    private LinearLayout consoleScreen;
    private ScrollView consoleScroll;
    private LinearLayout consoleList;
    private TextView consoleStatus;
    private TextView consoleBack;
    private TextView consoleTabApps;
    private TextView consoleTabRankings;
    private TextView consoleTabKimchi;
    private TextView consoleTabPrecheck;
    private int consoleTab = 0; // 0=앱, 1=순위, 2=김치, 3=심사 점검
    private final ReviewPrecheck.Input precheckInput = new ReviewPrecheck.Input();
    private String precheckLoadedBundleLabel = "";
    private ReviewPrecheck.Result precheckLastResult;
    // 콘솔 목록 렌더 세대. 탭·화면 전환마다 올리고, 비동기 콜백은 자기
    // 세대가 아직 현재일 때만 목록을 쓴다 (늦게 도착한 결과가 현재 탭을
    // 덮는 경합 방지).
    private int consoleRenderGen = 0;
    private long consoleWorkspaceId;
    private JSONObject consoleCurrentApp;
    private LinearLayout tilesContainer;
    private LinearLayout homeConsoleSection;
    // 홈 등록 앱 목록 캐시. 홈에 들어올 때마다 콘솔을 때리지 않게 60초
    // 안에는 캐시를 쓰고, 비동기 결과는 세대가 맞을 때만 반영한다.
    private JSONArray homeConsoleWorkspaces;
    private long homeConsoleFetchedAt;
    private boolean homeConsoleFetching;
    private TextView connLine;

    private TextView detailTitle;
    private LinearLayout detailCard;
    private LinearLayout detailTimeline;
    private ScrollView detailTimelineScroll;
    private TextView detailEmpty;
    private GlyphView detailPlay;

    private TextView runTitle;
    private TextView runDetailBtn;
    private TextView runCaption;
    private TextView runToggle;
    private LinearLayout runTimeline;
    private ScrollView runTimelineScroll;
    private ProgressLine progressLine;

    private int screen = SCREEN_HOME;
    private float density;

    private Profile profile;
    private BridgeLog bridgeLog;
    private BridgeRouter router;
    private ShellServer server;
    private BundleLoader bundleLoader;
    private BundleLoader.BundleInfo currentBundle;
    private int serverPort;
    private boolean urlMode;
    private Dialog fakeAdDialog;

    // 2-15 PDF 뷰어 상태. 렌더러·페이지는 닫힐 때 반드시 닫는다.
    private Dialog pdfDialog;
    private PdfRenderer pdfRenderer;
    private PdfRenderer.Page pdfPage;
    private Bitmap pdfBitmap;
    private int pdfPageIndex;
    private File pdfTempFile;

    private RunHistory runHistory;
    private List<AppCatalog.Entry> catalogEntries;
    private AppCatalog.Entry detailEntry;
    private boolean detailIsProbe;
    private AppCatalog.Entry currentEntry;
    private String sessionKey = "";
    private String sessionInitialUrl = "";
    private String lastInsetsJson = "";
    private TextView toastView;
    private final android.os.Handler uiHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private int sessionKind = SESSION_NONE;
    private String runLabel = "";
    private final TimelineModel timeline = new TimelineModel();
    private boolean timelineExpanded;

    private ValueCallback<Uri[]> fileChooserCallback;

    private static final int REQ_PICK_AIT = 41;
    private static final int REQ_WEB_FILE = 42;
    private static final int REQ_PERM = 43;
    private static final int REQ_CAMERA = 44;
    private static final int REQ_ALBUM = 45;
    private static final int REQ_NOTIF = 46;
    private static final int REQ_CONTACTS = 47;

    private ControlServer controlServer;
    private Telemetry telemetry;
    private volatile String cachedUserAgent = "";
    private ConsoleAuth consoleAuth;
    private RankingClient rankingClient;
    private TextView consoleLine;
    private BridgeRouter.AlbumPickCallback albumPickCallback;
    private BridgeRouter.CameraCallback cameraCallback;
    private BridgeRouter.ContactsPickCallback contactsPickCallback;
    /** 최근 적용된 WindowInsets (2-09 실측용). 인셋 리스너가 갱신한다. */
    private volatile WindowInsets lastWindowInsets;
    private Runnable permCallback;
    /** 3-24 알림 권한 요청의 대기 콜백들. 동시 요청이 겹쳐도 전부 결과를 받는다. */
    private final ArrayList<BridgeRouter.PermissionResultCallback> notifPermCallbacks =
            new ArrayList<>();
    private Uri cameraOutputUri;
    private TextView runBackBtn;
    private TextView accessoryBtn;
    private String accessoryId = "";

    /** 페이지의 ReactNativeWebView.postMessage 수신구 (호스트 표면 H1). */
    public class RNVInterface {
        @JavascriptInterface
        public void postMessage(String message) {
            if (router != null) router.onMessage(message);
        }
    }

    /** 실행 화면 상단의 헤어라인 진행선 — 두꺼운 진행 바를 쓰지 않는다. */
    private class ProgressLine extends View {
        private int progress = -1;
        private final Paint p = new Paint();

        ProgressLine(Context ctx) {
            super(ctx);
            p.setColor(BLUE);
        }

        void setProgress(int value) {
            progress = value;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (progress < 0 || progress >= 100) return;
            canvas.drawRect(0, 0, getWidth() * progress / 100f, getHeight(), p);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT <= 32
                && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, 7);
        }
        density = getResources().getDisplayMetrics().density;
        profile = new Profile(this);
        telemetry = new Telemetry(this, profile);
        consoleAuth = new ConsoleAuth(this);
        rankingClient = new RankingClient(this, profile);
        bridgeLog = new BridgeLog(this);
        router = new BridgeRouter(this, bridgeLog, profile, this, telemetry);
        bundleLoader = new BundleLoader(this);
        runHistory = new RunHistory(this);

        buildUi();
        setupWebView();
        prepareProbeFile();

        bridgeLog.setListener(line -> {
            timeline.feed(line);
            runOnUiThread(() -> {
                if (screen == SCREEN_RUN) renderRunTimeline();
                if (screen == SCREEN_DETAIL && detailIsLive()) renderDetailTimeline();
            });
        });

        server = new ShellServer();
        server.setProvider(this);
        server.setApiProxyBase(profile.apiProxyBase);
        server.setProbeFile(new File(getFilesDir(), "env-probe.html"));
        try {
            serverPort = server.start();
            bridgeLog.add("host", "server", "http://127.0.0.1:" + serverPort);
        } catch (Exception e) {
            toast("로컬 서버를 켜지 못했어요: " + e.getMessage());
        }

        // 제어면 (MCP + REST, 포트 8977). 에이전트·CLI가 붙는 본체 진입점이다.
        controlServer = new ControlServer(profile.controlToken, new ControlServer.Handler() {
            @Override public JSONObject statusJson() throws Exception {
                telemetry.record("status_query", true);
                return controlStatus();
            }
            @Override public JSONArray logLines(int tail) throws Exception {
                telemetry.record("log_fetch", true);
                List<String> all = bridgeLog.snapshot();
                JSONArray arr = new JSONArray();
                int from = tail > 0 ? Math.max(0, all.size() - tail) : 0;
                for (int i = from; i < all.size(); i++) arr.put(all.get(i));
                return arr;
            }
            @Override public JSONObject pushBundle(byte[] bytes, String fileName) throws Exception {
                return controlPushBundle(bytes, fileName);
            }
            @Override public JSONObject runBundle(String path) throws Exception {
                return controlRunBundle(path);
            }
            @Override public JSONObject probeDump() throws Exception {
                return controlProbeDump();
            }
            @Override public JSONObject runTestCases(JSONArray caseIds) throws Exception {
                return controlRunCases(caseIds);
            }
            @Override public String oauthCallback(String query) {
                return handleOauthCallbackQuery(query);
            }
            @Override public JSONObject consoleAuthStart() throws Exception {
                return startConsoleAuthFlow();
            }
            @Override public JSONObject consoleAuthStatus() {
                return consoleAuth.statusJson();
            }
            @Override public JSONObject consoleAuthClear() throws Exception {
                consoleAuth.clear();
                telemetry.record("console_auth_clear", true);
                runOnUiThread(() -> refreshConsoleLine());
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("connected", false);
                return o;
            }
            @Override public JSONObject consoleCall(String name, JSONObject arguments)
                    throws Exception {
                try {
                    JSONObject r = consoleAuth.callConsoleTool(name, arguments);
                    telemetry.record("console_call", true);
                    return r;
                } catch (Exception e) {
                    telemetry.record("console_call", false);
                    throw e;
                }
            }
            @Override public JSONObject telemetryStatus() {
                return telemetry.statusJson();
            }
            @Override public JSONObject telemetrySetEnabled(boolean enabled) {
                telemetry.setEnabled(enabled);
                return telemetry.statusJson();
            }
            @Override public JSONArray eventLogLines(int tail, String logName) throws Exception {
                JSONArray all = router.eventLogSnapshot(logName);
                JSONArray arr = new JSONArray();
                int from = tail > 0 ? Math.max(0, all.length() - tail) : 0;
                for (int i = from; i < all.length(); i++) arr.put(all.get(i));
                return arr;
            }
            @Override public JSONObject clearEventLog() throws Exception {
                router.clearEventLog();
                JSONObject o = new JSONObject();
                o.put("ok", true);
                return o;
            }
            @Override public JSONObject clearWebData() throws Exception {
                return controlClearWebData();
            }
            @Override public JSONObject setProfilePatch(JSONObject patch) throws Exception {
                return applyProfilePatch(patch);
            }
            @Override public JSONObject getRankings(String surface) throws Exception {
                // 순위 조회는 텔레메트리에 포함하지 않는다.
                return rankingClient.fetchOrCache(surface);
            }
            @Override public JSONObject pushKimchiReport(JSONObject report)
                    throws Exception {
                // 보고서 내용은 텔레메트리에 포함하지 않는다.
                return storeKimchiReport(report);
            }
        });
        try {
            controlServer.start();
            bridgeLog.add("host", "control-server",
                    "http://0.0.0.0:" + ControlServer.PORT + " (MCP /mcp)");
        } catch (Exception e) {
            bridgeLog.add("err", "control-server", String.valueOf(e.getMessage()));
        }

        boolean intentHandled = handleIntent(getIntent());
        if (!intentHandled) {
            showScreen(SCREEN_HOME);
        }
        updateInfo();
        telemetry.record("app_launch", true);
        telemetry.flushAsync();
    }

    // ------------------------------------------------------------- UI 구성

    private int dp(float v) {
        return (int) (v * density + 0.5f);
    }

    /**
     * 클릭 가능한 뷰를 스크린리더에 버튼 역할로 읽히게 한다. 이 앱의
     * 버튼은 대부분 TextView·컨테이너라 역할이 없으면 그냥 글자로 읽힌다.
     */
    private void markAsButton(View v) {
        v.setFocusable(true);
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host,
                    AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
    }

    private TextView textBtn(String label, int sp, int color, View.OnClickListener onClick) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setMinHeight(dp(44));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setOnClickListener(onClick);
        addPressTextDim(t, color);
        markAsButton(t);
        // 접근성 이름은 라벨을 따라간다. 라벨이 나중에 바뀌는 버튼
        // (뒤로가기, 펼치기/접기, 액세서리)도 이름이 어긋나지 않게
        // 텍스트 변경을 감시해 contentDescription을 같이 갱신한다.
        t.setContentDescription(label == null || label.isEmpty() ? null : label);
        t.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                t.setContentDescription(s.length() == 0 ? null : s.toString());
            }
        });
        return t;
    }

    /**
     * 눌림 상태 표시 — 누르는 동안만 딤을 걸고, 떼거나 취소되면 즉시 되돌린다.
     * 움직임(스케일·이동)은 쓰지 않는다: 눌렀다는 사실은 밝기 변화로만 전한다.
     * 터치 리스너는 false를 돌려 클릭과 부모 스크롤 가로채기를 그대로 둔다.
     */
    private void addPressDim(final View v, final float cornerDp, final boolean oval) {
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    GradientDrawable dim = new GradientDrawable();
                    if (oval) {
                        dim.setShape(GradientDrawable.OVAL);
                    } else {
                        dim.setCornerRadius(dp(cornerDp));
                    }
                    dim.setColor(Color.argb(46, 0, 0, 0));
                    view.setForeground(dim);
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.setForeground(null);
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    /** 텍스트만 있는 버튼은 글자색을 눌리는 동안 어둡게 바꿔 눌림을 전한다. */
    private void addPressTextDim(final TextView t, final int baseColor) {
        final int pressed = Color.rgb(
                (int) (Color.red(baseColor) * 0.5f),
                (int) (Color.green(baseColor) * 0.5f),
                (int) (Color.blue(baseColor) * 0.5f));
        t.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    t.setTextColor(pressed);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    t.setTextColor(baseColor);
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    private View hairline(int color) {
        View v = new View(this);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        buildHomeScreen();
        buildDetailScreen();
        buildRunScreen();
        buildConsoleScreen();
        root.addView(homeScreen);
        root.addView(detailScreen);
        root.addView(runScreen);
        root.addView(consoleScreen);

        toastView = new TextView(this);
        toastView.setTextSize(14);
        toastView.setTextColor(INK);
        toastView.setPadding(dp(16), dp(10), dp(16), dp(10));
        GradientDrawable toastBg = new GradientDrawable();
        toastBg.setColor(Color.WHITE);
        toastBg.setCornerRadius(dp(12));
        toastBg.setStroke(1, CARD_HAIR);
        toastView.setBackground(toastBg);
        toastView.setElevation(dp(6));
        toastView.setVisibility(View.GONE);
        FrameLayout.LayoutParams toastLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toastLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        toastLp.setMargins(dp(24), 0, dp(24), dp(96));
        root.addView(toastView, toastLp);

        lastInsetsJson = safeAreaInsetsJson().toString();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            lastWindowInsets = insets;
            v.post(() -> {
                String now = safeAreaInsetsJson().toString();
                if (!now.equals(lastInsetsJson)) {
                    lastInsetsJson = now;
                    if (router != null) router.fireSafeAreaInsetsChanged();
                }
            });
            return insets;
        });
        setContentView(root);
    }

    private void buildHomeScreen() {
        homeScreen = new LinearLayout(this);
        homeScreen.setOrientation(LinearLayout.VERTICAL);
        homeScreen.setBackgroundColor(BG);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(20), dp(16), dp(16));

        TextView title = new TextView(this);
        title.setText("미니앱 테스트 셸");
        title.setTextSize(34);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(INK);
        content.addView(title);

        tilesContainer = new LinearLayout(this);
        tilesContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tcp.topMargin = dp(20);
        content.addView(tilesContainer, tcp);

        homeConsoleSection = new LinearLayout(this);
        homeConsoleSection.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hcp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hcp.topMargin = dp(24);
        content.addView(homeConsoleSection, hcp);

        scroll.addView(content);
        homeScreen.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        homeScreen.addView(hairline(HAIR));

        connLine = new TextView(this);
        connLine.setTextSize(12);
        connLine.setTextColor(GRAY);
        connLine.setPadding(dp(16), dp(8), dp(16), dp(2));
        homeScreen.addView(connLine);

        consoleLine = new TextView(this);
        consoleLine.setTextSize(12);
        consoleLine.setTextColor(GRAY);
        consoleLine.setPadding(dp(16), 0, dp(16), dp(2));
        homeScreen.addView(consoleLine);

        LinearLayout devRow = new LinearLayout(this);
        devRow.setOrientation(LinearLayout.HORIZONTAL);
        devRow.setPadding(dp(16), 0, dp(16), dp(8));
        TextView pickBtn = textBtn("번들 열기", 13, BLUE, v -> pickAitFile());
        pickBtn.setPadding(0, dp(10), dp(22), dp(10));
        devRow.addView(pickBtn);
        TextView urlBtn = textBtn("URL 열기", 13, BLUE, v -> showUrlDialog());
        urlBtn.setPadding(0, dp(10), dp(22), dp(10));
        devRow.addView(urlBtn);
        TextView copyBtn = textBtn("로그 복사", 13, BLUE, v -> copyLog());
        copyBtn.setPadding(0, dp(10), dp(22), dp(10));
        devRow.addView(copyBtn);
        TextView consoleBtn = textBtn("콘솔", 13, BLUE, v -> showScreen(SCREEN_CONSOLE));
        consoleBtn.setPadding(0, dp(10), dp(22), dp(10));
        devRow.addView(consoleBtn);
        TextView settingsBtn = textBtn("설정", 13, GRAY, v -> showSettingsDialog());
        settingsBtn.setPadding(0, dp(10), dp(10), dp(10));
        devRow.addView(settingsBtn);
        homeScreen.addView(devRow);
    }

    private void buildDetailScreen() {
        detailScreen = new LinearLayout(this);
        detailScreen.setOrientation(LinearLayout.VERTICAL);
        detailScreen.setBackgroundColor(BG);
        detailScreen.setVisibility(View.GONE);

        TextView back = textBtn("‹ 홈", 15, BLUE, v -> showScreen(SCREEN_HOME));
        back.setPadding(dp(16), dp(12), dp(16), dp(4));
        detailScreen.addView(back);

        detailTitle = new TextView(this);
        detailTitle.setTextSize(22);
        detailTitle.setTypeface(Typeface.DEFAULT_BOLD);
        detailTitle.setTextColor(INK);
        detailTitle.setPadding(dp(16), dp(2), dp(16), dp(12));
        detailScreen.addView(detailTitle);

        detailCard = new LinearLayout(this);
        detailCard.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(10));
        detailCard.setBackground(cardBg);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.setMargins(dp(16), 0, dp(16), 0);
        detailScreen.addView(detailCard, cardParams);

        detailTimeline = new LinearLayout(this);
        detailTimeline.setOrientation(LinearLayout.VERTICAL);
        detailTimeline.setPadding(dp(16), dp(8), dp(16), dp(8));
        detailTimelineScroll = new ScrollView(this);
        detailTimelineScroll.addView(detailTimeline);
        LinearLayout.LayoutParams tsp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        tsp.topMargin = dp(8);
        detailScreen.addView(detailTimelineScroll, tsp);

        // 빈 상태 표시는 renderDetailTimeline이 타임라인 컨테이너 안에 넣는다.
        detailEmpty = new TextView(this);
        detailEmpty.setText("실행 기록 없음");
        detailEmpty.setTextSize(13);
        detailEmpty.setTextColor(GRAY);
        detailEmpty.setGravity(Gravity.CENTER);
        detailEmpty.setPadding(0, dp(24), 0, 0);
        detailEmpty.setVisibility(View.GONE);

        LinearLayout playWrap = new LinearLayout(this);
        playWrap.setGravity(Gravity.CENTER);
        playWrap.setPadding(0, dp(10), 0, dp(14));
        detailPlay = new GlyphView(this, GlyphView.PLAY);
        detailPlay.setContentDescription("실행");
        markAsButton(detailPlay);
        detailPlay.setOnClickListener(v -> playDetail());
        addPressDim(detailPlay, 0, true);
        playWrap.addView(detailPlay, new LinearLayout.LayoutParams(dp(56), dp(56)));
        detailScreen.addView(playWrap);
    }

    private void buildRunScreen() {
        runScreen = new LinearLayout(this);
        runScreen.setOrientation(LinearLayout.VERTICAL);
        runScreen.setBackgroundColor(BG);
        runScreen.setVisibility(View.GONE);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), 0, dp(8), 0);
        runBackBtn = textBtn("‹ 홈", 14, BLUE, v -> showScreen(SCREEN_HOME));
        runBackBtn.setPadding(dp(8), dp(10), dp(12), dp(10));
        topBar.addView(runBackBtn);
        runTitle = new TextView(this);
        runTitle.setTextSize(15);
        runTitle.setTypeface(Typeface.DEFAULT_BOLD);
        runTitle.setTextColor(INK);
        runTitle.setSingleLine(true);
        runTitle.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(runTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        runDetailBtn = textBtn("상세", 14, BLUE, v -> openDetailForCurrent());
        runDetailBtn.setPadding(dp(12), dp(10), dp(8), dp(10));
        topBar.addView(runDetailBtn);
        // partner.addAccessoryButton 이 붙는 자리. 평소에는 숨겨 둔다.
        accessoryBtn = textBtn("", 14, BLUE, v -> {
            if (router != null && !accessoryId.isEmpty()) {
                router.fireNavigationAccessory(accessoryId);
            }
        });
        accessoryBtn.setPadding(dp(12), dp(10), dp(8), dp(10));
        accessoryBtn.setVisibility(View.GONE);
        topBar.addView(accessoryBtn);
        runScreen.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        progressLine = new ProgressLine(this);
        runScreen.addView(progressLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        webView = new WebView(this);
        runScreen.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.WHITE);
        panel.addView(hairline(HAIR));
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(10), dp(16), dp(10));
        runCaption = new TextView(this);
        runCaption.setTextSize(12);
        runCaption.setTextColor(GRAY);
        header.addView(runCaption, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        runToggle = textBtn("펼치기", 12, BLUE, v -> toggleTimeline());
        header.addView(runToggle);
        panel.addView(header);

        runTimeline = new LinearLayout(this);
        runTimeline.setOrientation(LinearLayout.VERTICAL);
        runTimeline.setPadding(dp(16), dp(2), dp(16), dp(12));
        runTimelineScroll = new ScrollView(this);
        runTimelineScroll.addView(runTimeline);
        panel.addView(runTimelineScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(156)));
        runScreen.addView(panel);
    }

    // ------------------------------------------------------------- 화면 전환

    private void showScreen(int target) {
        int prev = screen;
        screen = target;
        homeScreen.setVisibility(target == SCREEN_HOME ? View.VISIBLE : View.GONE);
        detailScreen.setVisibility(target == SCREEN_DETAIL ? View.VISIBLE : View.GONE);
        runScreen.setVisibility(target == SCREEN_RUN ? View.VISIBLE : View.GONE);
        consoleScreen.setVisibility(target == SCREEN_CONSOLE ? View.VISIBLE : View.GONE);
        if (router != null && prev != target) {
            if (target == SCREEN_RUN) router.fireVisibilityChanged(true);
            else if (prev == SCREEN_RUN) router.fireVisibilityChanged(false);
        }
        if (target != SCREEN_RUN) bridgeLog.setCurrentApp("");
        if (target == SCREEN_HOME) refreshHome();
        if (target == SCREEN_RUN) renderRunTimeline();
        if (target == SCREEN_CONSOLE) {
            if (consoleTab == 1) renderRankings();
            else if (consoleTab == 2) renderKimchi();
            else if (consoleTab == 3) renderPrecheck();
            else renderConsoleApps();
        }
    }

    private void refreshHome() {
        catalogEntries = AppCatalog.scan(this);
        updateInfo();
        tilesContainer.removeAllViews();
        java.util.List<AppCatalog.Entry> tiles = new java.util.ArrayList<>(catalogEntries);
        AppCatalog.Entry probe = new AppCatalog.Entry("__probe", "환경 프로브");
        probe.gradTop = Color.rgb(164, 174, 192);
        probe.gradBottom = Color.rgb(216, 222, 233);
        probe.darkText = true;
        tiles.add(probe);
        for (int i = 0; i < tiles.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rp.topMargin = dp(12);
            row.addView(buildTile(tiles.get(i)), new LinearLayout.LayoutParams(
                    0, dp(148), 1f));
            if (i + 1 < tiles.size()) {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(
                        dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));
                row.addView(buildTile(tiles.get(i + 1)), new LinearLayout.LayoutParams(
                        0, dp(148), 1f));
            }
            tilesContainer.addView(row, rp);
        }
        renderHomeConsoleSection();
    }

    // ------------------------------------------------- 홈 등록 앱 섹션
    //
    // 콘솔에 등록된 앱을 홈(메인)에 바로 띄우는 입구다. 앱을 누르면
    // 버전 목록으로, "최신 테스트"를 누르면 최신 빌드를 쉘에서 바로
    // 테스트한다. 단, 공식 콘솔 MCP 도구에는 번들 다운로드가 없어서
    // (bundle_list·bundle_get_live_version은 메타데이터만) 쉘 실행은
    // 이 기기에 이미 있는 번들만 가능하다. 없으면 그 사실을 안내하고
    // 실토스용 테스트 푸시와 구분해 보여준다.

    private void renderHomeConsoleSection() {
        if (homeConsoleSection == null || consoleAuth == null) return;
        homeConsoleSection.removeAllViews();
        TextView label = new TextView(this);
        label.setText("등록된 앱");
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(GRAY);
        label.setPadding(dp(4), 0, dp(4), dp(6));
        homeConsoleSection.addView(label);

        if (!consoleAuth.isConnected()) {
            LinearLayout card = homeConsoleCard();
            homeConsoleRow(card, "콘솔 연결",
                    "토스 계정 인가하면 등록된 앱이 여기 표시돼요",
                    true, null, v -> startConsoleAuthFromUi());
            return;
        }
        if (homeConsoleWorkspaces != null) {
            showHomeConsoleApps(homeConsoleWorkspaces);
        } else {
            LinearLayout card = homeConsoleCard();
            homeConsoleRow(card, "앱 목록을 불러오는 중…", null, true, null, null);
        }
        long now = System.currentTimeMillis();
        if (homeConsoleFetching || now - homeConsoleFetchedAt < 60_000) return;
        homeConsoleFetching = true;
        new Thread(() -> {
            try {
                String text = consoleText(consoleAuth.callConsoleTool(
                        "workspace_list", new JSONObject()));
                JSONArray workspaces = new JSONArray(text);
                runOnUiThread(() -> {
                    homeConsoleFetching = false;
                    homeConsoleWorkspaces = workspaces;
                    homeConsoleFetchedAt = System.currentTimeMillis();
                    if (screen == SCREEN_HOME) renderHomeConsoleSection();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    homeConsoleFetching = false;
                    if (screen != SCREEN_HOME || homeConsoleWorkspaces != null) return;
                    homeConsoleSection.removeAllViews();
                    TextView l = new TextView(MainActivity.this);
                    l.setText("등록된 앱");
                    l.setTextSize(13);
                    l.setTypeface(Typeface.DEFAULT_BOLD);
                    l.setTextColor(GRAY);
                    l.setPadding(dp(4), 0, dp(4), dp(6));
                    homeConsoleSection.addView(l);
                    LinearLayout card = homeConsoleCard();
                    homeConsoleRow(card, "앱 목록을 불러오지 못했어요",
                            String.valueOf(e.getMessage()), true, null, null);
                });
            }
        }, "home-console-apps").start();
    }

    private LinearLayout homeConsoleCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bgd = new GradientDrawable();
        bgd.setColor(Color.WHITE);
        bgd.setCornerRadius(dp(20));
        card.setBackground(bgd);
        homeConsoleSection.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    /** 홈 등록 앱 행. 오른쪽 액션 버튼(최신 테스트)은 행 클릭과 분리한다. */
    private void homeConsoleRow(LinearLayout card, String title, String sub,
            boolean first, String actionLabel, View.OnClickListener onClick) {
        homeConsoleRow(card, title, sub, first, actionLabel, onClick, null);
    }

    private void homeConsoleRow(LinearLayout card, String title, String sub,
            boolean first, String actionLabel, View.OnClickListener onClick,
            View.OnClickListener onAction) {
        if (!first) card.addView(hairline(CARD_HAIR));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(12), dp(12), dp(12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16);
        t.setTextColor(INK);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = new TextView(this);
            s.setText(sub);
            s.setTextSize(12);
            s.setTextColor(GRAY);
            s.setPadding(0, dp(2), 0, 0);
            texts.addView(s);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (actionLabel != null && onAction != null) {
            TextView action = textBtn(actionLabel, 13, BLUE, onAction);
            action.setPadding(dp(10), dp(10), dp(8), dp(10));
            row.addView(action);
        }
        if (onClick != null) {
            row.setContentDescription(title);
            markAsButton(row);
            row.setOnClickListener(onClick);
            addPressDim(row, 0, false);
        }
        card.addView(row);
    }

    private void showHomeConsoleApps(JSONArray workspaces) {
        LinearLayout card = homeConsoleCard();
        int count = 0;
        for (int i = 0; i < workspaces.length(); i++) {
            JSONObject ws = workspaces.optJSONObject(i);
            if (ws == null) continue;
            final long wsId = ws.optLong("id", 0);
            JSONArray apps = ws.optJSONArray("miniApps");
            if (apps == null) continue;
            for (int j = 0; j < apps.length(); j++) {
                final JSONObject app = apps.optJSONObject(j);
                if (app == null) continue;
                String sub = app.optString("appName", "")
                        + " · " + app.optString("status", "");
                homeConsoleRow(card,
                        app.optString("title", app.optString("appName", "")),
                        sub, count == 0, "최신 테스트",
                        v -> openConsoleBuilds(wsId, app),
                        v -> latestTest(wsId, app));
                count++;
            }
        }
        if (count == 0) {
            homeConsoleRow(card, "등록된 앱이 없어요", null, true, null, null);
        }
    }

    /** 홈·앱 목록에서 버전 목록 화면으로 들어간다. */
    private void openConsoleBuilds(long wsId, JSONObject app) {
        consoleWorkspaceId = wsId;
        showScreen(SCREEN_CONSOLE);
        // showScreen이 앱 목록 렌더를 시작하지만, 뒤이은 빌드 렌더가
        // 세대를 올려 그 비동기 결과를 무효화한다.
        renderConsoleBuilds(app);
    }

    private void startConsoleAuthFromUi() {
        new Thread(() -> {
            try {
                startConsoleAuthFlow();
            } catch (Exception e) {
                runOnUiThread(() -> toast(
                        "인가를 시작하지 못했어요: " + e.getMessage()));
            }
        }, "console-auth").start();
    }

    /**
     * 최신 빌드를 쉘에서 바로 테스트한다. bundle_list 첫 항목을 최신으로
     * 본다 (정렬 순서는 라이브 인가 전이라 미검증). 번들이 기기에 없으면
     * 콘솔 도구로 받을 수 없다는 사실을 안내한다.
     */
    private void latestTest(final long wsId, final JSONObject app) {
        toast("최신 빌드를 확인하는 중…");
        new Thread(() -> {
            try {
                JSONObject args = new JSONObject();
                args.put("workspaceId", wsId);
                args.put("miniAppId", app.optLong("miniAppId", 0));
                args.put("page", 0);
                String text = consoleText(consoleAuth.callConsoleTool(
                        "bundle_list", args));
                JSONArray contents = new JSONObject(text).optJSONArray("contents");
                if (contents == null || contents.length() == 0) {
                    runOnUiThread(() -> toast("빌드가 없어요"));
                    return;
                }
                final JSONObject item = contents.optJSONObject(0);
                java.util.Map<String, AppCatalog.LocalBundle> local =
                        AppCatalog.localBundlesByDeployment(MainActivity.this);
                final AppCatalog.LocalBundle lb =
                        local.get(item.optString("deploymentId", ""));
                runOnUiThread(() -> latestTestWith(wsId, app, item, lb));
            } catch (Exception e) {
                runOnUiThread(() -> toast(
                        "최신 빌드를 확인하지 못했어요: " + e.getMessage()));
            }
        }, "console-latest-test").start();
    }

    /** 최신(또는 고른) 빌드 테스트 실행. 로컬 번들이 있을 때만 쉘에서 돈다. */
    private void latestTestWith(final long wsId, final JSONObject app,
            final JSONObject item, final AppCatalog.LocalBundle lb) {
        if (lb != null) {
            runLocalBundleWithTests(lb);
            return;
        }
        String msg = "최신 버전 " + item.optString("versionName", "")
                + "의 번들이 이 기기에 없어요.\n\n"
                + "공식 콘솔 도구에는 번들 다운로드가 없어서 쉘에서 바로 "
                + "받을 수 없어요. 번들을 기기에 넣으면 여기서 바로 "
                + "테스트할 수 있어요.\n\n"
                + "테스트 푸시는 실토스 앱으로 보내는 링크예요. "
                + "쉘 내 테스트와는 달라요.";
        styledDialog("최신 버전 테스트", dialogMessage(msg),
                new DialogBtn("버전 목록", BLUE, true,
                        v -> openConsoleBuilds(wsId, app)),
                new DialogBtn("테스트 푸시 (실토스)", GRAY, true, v -> {
                    consoleWorkspaceId = wsId;
                    testPush(app, item);
                }),
                new DialogBtn("닫기", BLUE, true, null));
    }

    private View buildTile(AppCatalog.Entry e) {
        FrameLayout tile = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{e.gradTop, e.gradBottom});
        bg.setCornerRadius(dp(18));
        tile.setBackground(bg);
        int fg = e.darkText ? INK : Color.WHITE;

        if (e.icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(roundedBitmap(e.icon, dp(96), dp(22)));
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(48), dp(48));
            ip.gravity = Gravity.TOP | Gravity.START;
            ip.setMargins(dp(12), dp(12), 0, 0);
            tile.addView(iv, ip);
        } else if ("__probe".equals(e.appName)) {
            GlyphView gv = new GlyphView(this, GlyphView.SEARCH);
            gv.setFgColor(INK);
            FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(dp(48), dp(48));
            gp.gravity = Gravity.TOP | Gravity.START;
            gp.setMargins(dp(12), dp(12), 0, 0);
            tile.addView(gv, gp);
        } else {
            TextView letter = new TextView(this);
            letter.setText(e.displayName.substring(0, 1));
            letter.setTextSize(20);
            letter.setTypeface(Typeface.DEFAULT_BOLD);
            letter.setTextColor(fg);
            letter.setGravity(Gravity.CENTER);
            GradientDrawable lb = new GradientDrawable();
            lb.setColor(Color.argb(70, 255, 255, 255));
            lb.setCornerRadius(dp(11));
            letter.setBackground(lb);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(48), dp(48));
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.setMargins(dp(12), dp(12), 0, 0);
            tile.addView(letter, lp);
        }

        TextView name = new TextView(this);
        name.setText(e.displayName);
        name.setTextSize(16);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(fg);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.gravity = Gravity.BOTTOM | Gravity.START;
        np.setMargins(dp(12), 0, dp(12), dp(12));
        tile.addView(name, np);

        FrameLayout dotsHit = new FrameLayout(this);
        GlyphView dots = new GlyphView(this, GlyphView.DOTS);
        dots.setFgColor(fg);
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(dp(28), dp(28));
        gp.gravity = Gravity.CENTER;
        dotsHit.addView(dots, gp);
        FrameLayout.LayoutParams dp2 = new FrameLayout.LayoutParams(dp(44), dp(44));
        dp2.gravity = Gravity.TOP | Gravity.END;
        dp2.setMargins(0, dp(2), dp(2), 0);
        tile.addView(dotsHit, dp2);
        dotsHit.setContentDescription(e.displayName + " 상세");
        markAsButton(dotsHit);
        dotsHit.setOnClickListener(v -> {
            if ("__probe".equals(e.appName)) openProbeDetail();
            else openDetail(e);
        });
        addPressDim(dotsHit, 0, true);

        tile.setContentDescription(e.displayName
                + (e.hasBundle() || "__probe".equals(e.appName) ? " 실행" : " 상세"));
        markAsButton(tile);
        tile.setOnClickListener(v -> {
            if ("__probe".equals(e.appName)) {
                loadProbe();
            } else if (e.hasBundle()) {
                runEntry(e);
            } else {
                // 실행할 번들이 없는 타일은 상세로 폴백한다 (정본 §2.1).
                openDetail(e);
            }
        });
        addPressDim(tile, 18, false);
        return tile;
    }

    private Bitmap roundedBitmap(Bitmap src, int sizePx, int radPx) {
        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Path p = new Path();
        p.addRoundRect(new RectF(0, 0, sizePx, sizePx), radPx, radPx, Path.Direction.CW);
        c.clipPath(p);
        float scale = Math.max((float) sizePx / src.getWidth(),
                (float) sizePx / src.getHeight());
        Matrix m = new Matrix();
        m.postScale(scale, scale);
        m.postTranslate((sizePx - src.getWidth() * scale) / 2f,
                (sizePx - src.getHeight() * scale) / 2f);
        c.drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
        return out;
    }

    // ------------------------------------------------------------- 상세 화면

    private void fillCard(String[][] rows) {
        detailCard.removeAllViews();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) {
                View h = hairline(CARD_HAIR);
                LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1);
                hp.setMargins(dp(16), 0, 0, 0);
                detailCard.addView(h, hp);
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(13), dp(16), dp(13));
            TextView label = new TextView(this);
            label.setText(rows[i][0]);
            label.setTextSize(14);
            label.setTextColor(GRAY);
            row.addView(label);
            TextView value = new TextView(this);
            value.setText(rows[i][1]);
            value.setTextSize(14);
            value.setTextColor(INK);
            value.setGravity(Gravity.END);
            row.addView(value, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            detailCard.addView(row);
        }
    }

    private String fmtTime(long ts) {
        if (ts <= 0) return "없음";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(ts));
    }

    private void openDetail(AppCatalog.Entry e) {
        detailEntry = e;
        detailIsProbe = false;
        detailTitle.setText(e.displayName);
        fillCard(new String[][]{
                {"앱 이름", e.displayName},
                {"배포 ID", e.deploymentId.isEmpty() ? "없음" : e.deploymentId},
                {"SDK 버전", e.sdkVersion.isEmpty() ? "없음" : e.sdkVersion},
                {"마지막 실행", fmtTime(runHistory.lastRun(e.appName))},
        });
        renderDetailTimeline();
        showScreen(SCREEN_DETAIL);
    }

    private void openProbeDetail() {
        detailEntry = null;
        detailIsProbe = true;
        detailTitle.setText("환경 프로브");
        fillCard(new String[][]{
                {"이름", "환경 프로브"},
                {"종류", "내장 페이지"},
                {"마지막 실행", fmtTime(runHistory.lastRun("__probe"))},
        });
        renderDetailTimeline();
        showScreen(SCREEN_DETAIL);
    }

    private void openDetailForCurrent() {
        if (sessionKind == SESSION_APP && currentEntry != null) {
            openDetail(currentEntry);
        } else if (sessionKind == SESSION_PROBE) {
            openProbeDetail();
        }
    }

    private boolean detailIsLive() {
        if (detailIsProbe) return sessionKind == SESSION_PROBE;
        return detailEntry != null && detailEntry.appName.equals(sessionKey)
                && sessionKind == SESSION_APP;
    }

    private void renderDetailTimeline() {
        List<TimelineModel.Row> rows;
        if (detailIsLive()) {
            rows = timeline.snapshotRows();
        } else {
            String key = detailIsProbe ? "__probe"
                    : (detailEntry != null ? detailEntry.appName : "");
            long from = runHistory.lastRun(key);
            if (from <= 0) {
                rows = new java.util.ArrayList<>();
            } else {
                rows = TimelineModel.fromLines(bridgeLog.snapshot(), from - 1000, key)
                        .snapshotRows();
            }
        }
        renderTimelineInto(detailTimeline, rows);
        detailEmpty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        if (rows.isEmpty()) {
            if (detailTimeline.indexOfChild(detailEmpty) < 0) {
                detailTimeline.addView(detailEmpty);
            }
        }
        detailTimelineScroll.post(() ->
                detailTimelineScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void playDetail() {
        if (detailIsProbe) {
            loadProbe();
        } else if (detailEntry != null && detailEntry.hasBundle()) {
            runEntry(detailEntry);
        } else {
            pickAitFile();
        }
    }

    // ------------------------------------------------------------- 실행 화면

    private void toggleTimeline() {
        timelineExpanded = !timelineExpanded;
        runToggle.setText(timelineExpanded ? "접기" : "펼치기");
        ViewGroup.LayoutParams lp = runTimelineScroll.getLayoutParams();
        lp.height = dp(timelineExpanded ? 320 : 156);
        runTimelineScroll.setLayoutParams(lp);
        runTimelineScroll.post(() -> runTimelineScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void renderRunTimeline() {
        renderTimelineInto(runTimeline, timeline.snapshotRows());
        runCaption.setText("응답 완료 " + timeline.doneCount()
                + " / 전체 " + timeline.totalCount());
        runTimelineScroll.post(() -> runTimelineScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void renderTimelineInto(LinearLayout container, List<TimelineModel.Row> rows) {
        container.removeAllViews();
        // 상세 화면의 빈 상태 표시는 컨테이너 밖에서 관리하므로 여기서 지우지 않는다.
        for (int i = 0; i < rows.size(); i++) {
            TimelineModel.Row r = rows.get(i);
            LinearLayout rowLayout = new LinearLayout(this);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setGravity(Gravity.CENTER_VERTICAL);
            NodeView node = new NodeView(this);
            node.setNode(r.state, i == 0, i == rows.size() - 1);
            rowLayout.addView(node, new LinearLayout.LayoutParams(dp(28), dp(52)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(10), 0, 0, 0);
            TextView title = new TextView(this);
            title.setText(r.title);
            title.setTextSize(13);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(INK);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(title);
            if (!r.detail.isEmpty()) {
                TextView detail = new TextView(this);
                detail.setText(r.detail);
                detail.setTextSize(11);
                detail.setTextColor(GRAY);
                detail.setSingleLine(true);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(detail);
            }
            rowLayout.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            container.addView(rowLayout, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        }
    }

    // ------------------------------------------------------------- 세션 시작

    private AppCatalog.Entry findEntry(String appName) {
        if (catalogEntries == null) catalogEntries = AppCatalog.scan(this);
        for (AppCatalog.Entry e : catalogEntries) {
            if (e.appName.equals(appName)) return e;
        }
        return null;
    }

    /** 번들을 열기 직전, 세션·기록·타임라인을 먼저 연다. */
    private void openBundle(BundleLoader.BundleInfo info) {
        telemetry.record("bundle_run", true);
        String key = info.appName.isEmpty() ? "__unknown" : info.appName;
        sessionKey = key;
        bridgeLog.setCurrentApp(key);
        sessionKind = SESSION_APP;
        currentEntry = findEntry(key);
        runLabel = currentEntry != null ? currentEntry.displayName
                : (info.appName.isEmpty() ? "번들" : info.appName);
        runHistory.record(key);
        timeline.begin("번들 로드",
                info.appName + (info.sdkVersion.isEmpty() ? "" : " · SDK " + info.sdkVersion));
        applyBundle(info);
        showScreen(SCREEN_RUN);
        updateInfo();
    }

    private void runEntry(AppCatalog.Entry e) {
        new Thread(() -> {
            try {
                BundleLoader.BundleInfo info = e.dirFile != null
                        ? bundleLoader.loadFromDir(e.dirFile)
                        : bundleLoader.loadFromAitFile(e.aitFile);
                runOnUiThread(() -> openBundle(info));
            } catch (Exception ex) {
                telemetry.record("bundle_run", false);
                runOnUiThread(() -> toast("번들을 열지 못했어요: " + ex.getMessage()));
            }
        }, "shell-tile-run").start();
    }

    private void pickAitFile() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/zip", "application/octet-stream"});
        startActivityForResult(pick, REQ_PICK_AIT);
    }

    /**
     * intoss:// 앱 간 이동 라우팅 (호스트 표면 H6).
     * intoss://<앱이름>[/...] 이동을 가로채 셸 안의 번들로 전환한다.
     * 이름은 bundle.json config.appName 기준(표시 이름도 허용)이며,
     * 셸에 없는 앱이면 안내 다이얼로그를 띄우고 브릿지 로그에 남긴다.
     * intoss:// 가 아니면 false를 돌려줘 WebView 기본 동작을 유지한다.
     * intoss-private:// 은 다른 스킴이라 건드리지 않는다.
     */
    private boolean handleIntossNavigation(String url) {
        Uri uri;
        try {
            uri = Uri.parse(url);
        } catch (Exception e) {
            return false;
        }
        if (!"intoss".equals(uri.getScheme())) return false;
        String appName = parseIntossAppName(uri);
        if (appName == null || appName.isEmpty()) {
            bridgeLog.add("host", "intoss-not-found", "앱 이름 없는 이동: " + url);
            telemetry.record("intoss_route", false);
            showIntossNotFound("");
            return true;
        }
        // 홈 새로고침 이후에 푸시된 번들도 잡히게 매번 새로 스캔한다.
        catalogEntries = AppCatalog.scan(this);
        AppCatalog.Entry target = null;
        for (AppCatalog.Entry e : catalogEntries) {
            if (e.appName.equals(appName)) { target = e; break; }
        }
        if (target == null) {
            for (AppCatalog.Entry e : catalogEntries) {
                if (e.displayName.equals(appName)) { target = e; break; }
            }
        }
        if (target == null) {
            bridgeLog.add("host", "intoss-not-found", appName + " " + url);
            telemetry.record("intoss_route", false);
            showIntossNotFound(appName);
            return true;
        }
        bridgeLog.add("host", "intoss-route", appName + " → " + target.deploymentId);
        telemetry.record("intoss_route", true);
        runEntry(target);
        return true;
    }

    /**
     * intoss://<앱이름>[/...]에서 앱 이름을 뽑는다.
     * 호스트가 앱 이름이다. 다만 intoss://miniapp/<앱이름> 형태도
     * 받아 첫 경로 조각을 앱 이름으로 쓴다.
     */
    private static String parseIntossAppName(Uri uri) {
        String host = uri.getHost();
        if (host == null || host.isEmpty()) return "";
        if ("miniapp".equals(host) || "app".equals(host)) {
            String path = uri.getPath();
            if (path == null) return "";
            for (String p : path.split("/")) {
                if (!p.isEmpty()) return p;
            }
            return "";
        }
        return host;
    }

    /** 셸에 없는 앱으로의 이동 안내 — 애플 문법 토큰의 styledDialog. */
    private void showIntossNotFound(String appName) {
        String msg = appName.isEmpty()
                ? "이동할 앱이 셸에 없습니다"
                : "이동할 앱이 셸에 없습니다: " + appName;
        styledDialog("앱 간 이동", dialogMessage(msg),
                new DialogBtn("확인", BLUE, true, null));
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebView.setWebContentsDebuggingEnabled(true);
        WebSettings ws = webView.getSettings();
        cachedUserAgent = ws.getUserAgentString();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        // 다운로드 리스너를 달지 않는 것이 정본 재현이다 (KNOWHOW §9:
        // 토스 웹뷰에서 <a download>+blob이 동작하지 않는 전제).
        webView.addJavascriptInterface(new RNVInterface(), "ReactNativeWebView");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (urlMode) {
                    // URL 직접 로드는 서버 주입을 못 쓰므로 시작 시점에 best-effort 주입.
                    view.evaluateJavascript(bootstrapJs(), null);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                                                      android.webkit.WebResourceRequest req) {
                if (req == null || !req.isForMainFrame()) return false;
                return handleIntossNavigation(req.getUrl().toString());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                bridgeLog.add("host", "page-finished", url);
            }

            @Override
            public void onReceivedError(WebView view, android.webkit.WebResourceRequest req,
                                          android.webkit.WebResourceError err) {
                if (req.isForMainFrame()) {
                    bridgeLog.add("host", "page-error",
                            String.valueOf(err.getDescription()) + " " + req.getUrl());
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage msg) {
                bridgeLog.add("console", msg.messageLevel().name(),
                        msg.message() + " @" + msg.sourceId() + ":" + msg.lineNumber());
                return true;
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progressLine != null) progressLine.setProgress(newProgress);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                fileChooserCallback = callback;
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                pick.setType("*/*");
                String[] types = params.getAcceptTypes();
                if (types != null && types.length > 0) {
                    pick.putExtra(Intent.EXTRA_MIME_TYPES, types);
                }
                startActivityForResult(pick, REQ_WEB_FILE);
                return true;
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Uri uri = (data != null) ? data.getData() : null;
        if (requestCode == REQ_PICK_AIT) {
            if (resultCode != RESULT_OK || uri == null) return;
            new Thread(() -> {
                try {
                    BundleLoader.BundleInfo info = bundleLoader.loadFromAitUri(uri);
                    runOnUiThread(() -> openBundle(info));
                } catch (Exception e) {
                    telemetry.record("bundle_run", false);
                    runOnUiThread(() -> toast("번들을 열지 못했어요: " + e.getMessage()));
                }
            }, "shell-bundle-load").start();
        } else if (requestCode == REQ_WEB_FILE) {
            if (fileChooserCallback != null) {
                fileChooserCallback.onReceiveValue(
                        resultCode == RESULT_OK && uri != null ? new Uri[]{uri} : null);
                fileChooserCallback = null;
            }
        } else if (requestCode == REQ_ALBUM) {
            BridgeRouter.AlbumPickCallback cb = albumPickCallback;
            albumPickCallback = null;
            if (cb == null) return;
            if (resultCode != RESULT_OK || data == null) {
                cb.onCancelled();
                return;
            }
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    uris.add(data.getClipData().getItemAt(i).getUri());
                }
            } else if (uri != null) {
                uris.add(uri);
            }
            if (uris.isEmpty()) cb.onCancelled();
            else cb.onPicked(uris);
        } else if (requestCode == REQ_CONTACTS) {
            BridgeRouter.ContactsPickCallback cb = contactsPickCallback;
            contactsPickCallback = null;
            if (cb == null) return;
            int count = 0;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) count = data.getClipData().getItemCount();
                else if (uri != null) count = 1;
            }
            if (count > 0) cb.onPicked(count);
            else cb.onCancelled();
        } else if (requestCode == REQ_CAMERA) {
            BridgeRouter.CameraCallback cb = cameraCallback;
            cameraCallback = null;
            if (cb == null) return;
            if (resultCode == RESULT_OK && cameraOutputUri != null) {
                cb.onCaptured(cameraOutputUri);
            } else {
                cb.onCancelled();
            }
            cameraOutputUri = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM && permCallback != null) {
            Runnable cb = permCallback;
            permCallback = null;
            cb.run();
        } else if (requestCode == REQ_NOTIF) {
            // 3-24: POST_NOTIFICATIONS 요청 결과. 대기 중인 콜백 전부에 전달한다.
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            ArrayList<BridgeRouter.PermissionResultCallback> cbs =
                    new ArrayList<>(notifPermCallbacks);
            notifPermCallbacks.clear();
            for (BridgeRouter.PermissionResultCallback cb : cbs) {
                try { cb.onResult(granted); } catch (Exception ignored) { }
            }
        }
    }

    // ------------------------------------------------------------- 번들 로드

    private void applyBundle(BundleLoader.BundleInfo info) {
        currentBundle = info;
        urlMode = false;
        server.setRoot(info.sourcesDir);
        // 루트가 아니라 /<appName>/ 아래에 마운트한다. 상대 경로 API
        // 호출이 마운트 아래로 떨어져 프록시 규칙을 타게 하기 위해서다.
        server.setMountPath(info.appName);
        server.setApiProxyBase(profile.apiProxyBase);
        // 번들이 선언한 웹뷰 설정을 적용한다 (bundle.json config.webView).
        if (info.mediaPlaybackRequiresUserAction != null) {
            webView.getSettings().setMediaPlaybackRequiresUserGesture(
                    info.mediaPlaybackRequiresUserAction);
            bridgeLog.add("host", "webview-config",
                    "mediaPlaybackRequiresUserGesture=" + info.mediaPlaybackRequiresUserAction);
        }
        if (!info.sdkVersion.isEmpty() && !info.sdkVersion.startsWith("3.")) {
            toast("경고: SDK 버전이 3.x가 아니에요 (" + info.sdkVersion + ")");
        }
        bridgeLog.add("host", "bundle-loaded",
                info.appName + " deploymentId=" + info.deploymentId + " sdk=" + info.sdkVersion);
        sessionInitialUrl = origin() + "/" + server.mountPath() + "/index.html";
        webView.loadUrl(sessionInitialUrl);
        updateInfo();
    }

    private String origin() {
        return "http://127.0.0.1:" + serverPort;
    }

    private void loadHome() {
        urlMode = false;
        sessionInitialUrl = origin() + "/__shell/home";
        webView.loadUrl(sessionInitialUrl);
    }

    private void loadProbe() {
        telemetry.record("probe_open", true);
        sessionKey = "__probe";
        sessionKind = SESSION_PROBE;
        currentEntry = null;
        runLabel = "환경 프로브";
        runHistory.record("__probe");
        timeline.begin("프로브 열기", "환경 지문 수집");
        urlMode = false;
        bridgeLog.setCurrentApp("__probe");
        bridgeLog.add("host", "probe-open", "");
        sessionInitialUrl = origin() + "/__shell/probe.html";
        webView.loadUrl(sessionInitialUrl);
        showScreen(SCREEN_RUN);
        updateInfo();
    }

    private void showUrlDialog() {
        EditText input = new EditText(this);
        input.setHint("http://<host-ip>:8000/ 같은 번들 URL");
        input.setTextSize(15);
        input.setTextColor(INK);
        input.setHintTextColor(GRAY);
        input.setSingleLine(true);
        GradientDrawable ib = new GradientDrawable();
        ib.setColor(BG);
        ib.setCornerRadius(dp(10));
        input.setBackground(ib);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMargins(dp(24), 0, dp(24), 0);
        input.setLayoutParams(ilp);
        styledDialog("URL로 번들 열기", input,
                new DialogBtn("취소", GRAY, true, null),
                new DialogBtn("열기", BLUE, true, v -> {
                    String url = input.getText().toString().trim();
                    if (url.isEmpty()) return;
                    telemetry.record("url_load", true);
                    sessionKey = "__url";
                    sessionKind = SESSION_URL;
                    currentEntry = null;
                    runLabel = "URL 번들";
                    timeline.begin("URL 로드", url);
                    urlMode = true;
                    currentBundle = null;
                    server.setRoot(null);
                    bridgeLog.setCurrentApp("__url");
                    bridgeLog.add("host", "url-load", url);
                    sessionInitialUrl = url;
                    webView.loadUrl(url);
                    showScreen(SCREEN_RUN);
                    updateInfo();
                }));
    }

    /** 인텐트로 무언가를 로드했으면 true. */
    private boolean handleIntent(Intent intent) {
        if (intent == null) return false;
        Uri intentData = intent.getData();
        if (intentData != null && "miniapp-test-shell".equals(intentData.getScheme())
                && "oauth".equals(intentData.getHost())) {
            String q = "code=" + Uri.encode(intentData.getQueryParameter("code") != null
                    ? intentData.getQueryParameter("code") : "")
                    + "&state=" + Uri.encode(intentData.getQueryParameter("state") != null
                    ? intentData.getQueryParameter("state") : "")
                    + "&error=" + Uri.encode(intentData.getQueryParameter("error") != null
                    ? intentData.getQueryParameter("error") : "");
            handleOauthCallbackQuery(q);
            showScreen(SCREEN_HOME);
            return true;
        }
        String autoload = intent.getStringExtra("autoload");
        if ("probe".equals(autoload)) {
            loadProbe();
            return true;
        }
        String aitPath = intent.getStringExtra("aitPath");
        if (aitPath != null) {
            File f = new File(aitPath);
            if (f.exists() && f.canRead()) {
                try {
                    openBundle(bundleLoader.loadFromAitFile(f));
                } catch (Exception e) {
                    telemetry.record("bundle_run", false);
                    bridgeLog.add("err", "bundle-load", aitPath + " " + e);
                    toast("번들을 열지 못했어요: " + e.getMessage());
                }
                return true;
            }
            if (f.exists()) {
                bridgeLog.add("err", "bundle-load",
                        aitPath + " exists but not readable (storage permission)");
                toast("번들 파일을 읽을 권한이 없어요: " + aitPath);
                return true;
            }
            bridgeLog.add("err", "bundle-load", aitPath + " not found");
        }
        Uri data = intent.getData();
        if (data != null && (Intent.ACTION_VIEW.equals(intent.getAction()))) {
            if ("intoss-private".equals(data.getScheme())) {
                handlePrivateLink(data);
                return true;
            }
            String path = String.valueOf(data);
            if (path.endsWith(".ait") || path.contains("content://")) {
                new Thread(() -> {
                    try {
                        BundleLoader.BundleInfo info = bundleLoader.loadFromAitUri(data);
                        runOnUiThread(() -> openBundle(info));
                    } catch (Exception e) {
                        runOnUiThread(() -> toast("번들을 열지 못했어요: " + e.getMessage()));
                    }
                }, "shell-bundle-intent").start();
                return true;
            }
        }
        return false;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void prepareProbeFile() {
        File probe = new File(getFilesDir(), "env-probe.html");
        try (InputStream is = getAssets().open("env-probe.html");
             OutputStream os = new FileOutputStream(probe)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        } catch (Exception e) {
            bridgeLog.add("host", "probe-copy-failed", String.valueOf(e.getMessage()));
        }
    }

    private void updateInfo() {
        if (runTitle != null) {
            runTitle.setText(runLabel.isEmpty() ? "미니앱 테스트 셸" : runLabel);
        }
        if (connLine != null) {
            connLine.setText("셸 서버 · " + origin());
        }
        refreshConsoleLine();
        if (runDetailBtn != null) {
            runDetailBtn.setVisibility(sessionKind == SESSION_URL ? View.GONE : View.VISIBLE);
        }
    }

    // ------------------------------------------------------------- 로그 복사

    private void copyLog() {
        telemetry.record("log_copy", true);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("bridge-log", bridgeLog.allText()));
            toast("브릿지 로그를 클립보드에 복사했어요");
        }
    }

    // ------------------------------------------------------------- 설정 (조용한 안쪽 배치)

    private TextView settingsRow(String label, String value, View.OnClickListener onClick) {
        TextView t = new TextView(this);
        t.setText(value == null || value.isEmpty() ? label : label + "  ·  " + value);
        t.setTextSize(15);
        t.setTextColor(INK);
        t.setPadding(dp(20), dp(14), dp(20), dp(14));
        if (onClick != null) {
            t.setContentDescription(label);
            markAsButton(t);
            t.setOnClickListener(onClick);
            addPressDim(t, 0, false);
        }
        return t;
    }

    // ------------------------------------------------- 다이얼로그 (앱 디자인 토큰)

    private static class DialogBtn {
        final String label;
        final int color;
        final boolean dismiss;
        final View.OnClickListener onClick;

        DialogBtn(String label, int color, boolean dismiss, View.OnClickListener onClick) {
            this.label = label;
            this.color = color;
            this.dismiss = dismiss;
            this.onClick = onClick;
        }
    }

    private TextView dialogMessage(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(INK);
        t.setLineSpacing(0, 1.35f);
        t.setPadding(dp(24), 0, dp(24), 0);
        return t;
    }

    /**
     * 기본 AlertDialog 스타일을 쓰지 않고 앱 토큰으로 그리는 다이얼로그:
     * 흰 카드(모서리 20dp, 그림자 없음), 제목 20sp 굵게, 버튼은 헤어라인
     * 아래 텍스트 버튼(눌림 딤은 textBtn이 건다). 창 배경을 투명하게 해
     * 카드 모서리가 그대로 보이게 한다.
     */
    private AlertDialog styledDialog(String title, View body, DialogBtn... buttons) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bgd = new GradientDrawable();
        bgd.setColor(Color.WHITE);
        bgd.setCornerRadius(dp(20));
        card.setBackground(bgd);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(20);
        titleView.setTextColor(INK);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setPadding(dp(24), dp(22), dp(24), 0);
        card.addView(titleView);

        LinearLayout bodyWrap = new LinearLayout(this);
        bodyWrap.setOrientation(LinearLayout.VERTICAL);
        bodyWrap.setPadding(0, dp(12), 0, dp(20));
        if (body != null) bodyWrap.addView(body);
        card.addView(bodyWrap);

        final AlertDialog[] self = new AlertDialog[1];
        if (buttons.length > 0) {
            card.addView(hairline(CARD_HAIR));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(6), dp(12), dp(6));
            for (DialogBtn b : buttons) {
                TextView btn = textBtn(b.label, 16, b.color, v -> {
                    if (b.onClick != null) b.onClick.onClick(v);
                    if (b.dismiss && self[0] != null) self[0].dismiss();
                });
                btn.setPadding(dp(12), dp(10), dp(12), dp(10));
                row.addView(btn);
            }
            card.addView(row);
        }

        AlertDialog d = new AlertDialog.Builder(this).setView(card).create();
        self[0] = d;
        d.setOnShowListener(x -> {
            if (d.getWindow() != null) {
                d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            }
        });
        d.show();
        return d;
    }

    private AlertDialog showRowsDialog(String title, TextView... rows) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(0, dp(6), 0, dp(6));
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) layout.addView(hairline(CARD_HAIR));
            layout.addView(rows[i]);
        }
        return styledDialog(title, layout, new DialogBtn("닫기", GRAY, true, null));
    }

    /** 설정 1뎁스. 지표 토글은 여기에 두지 않고 고급 안쪽에 둔다. */
    private void showSettingsDialog() {
        final AlertDialog[] self = new AlertDialog[1];
        TextView about = settingsRow("앱 정보", "", v -> {
            if (self[0] != null) self[0].dismiss();
            showAboutDialog();
        });
        TextView advanced = settingsRow("고급", "", v -> {
            if (self[0] != null) self[0].dismiss();
            showAdvancedDialog();
        });
        self[0] = showRowsDialog("설정", about, advanced);
    }

    private void showAboutDialog() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        styledDialog("앱 정보",
                dialogMessage("미니앱 테스트 셸 " + version
                        + "\n셸 서버 · " + origin()
                        + "\n제어 서버 · 포트 " + ControlServer.PORT
                        + "\n제어 토큰 · " + profile.controlToken),
                new DialogBtn("토큰 복사", BLUE, false, v -> {
                    ClipboardManager cm =
                            (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("control-token",
                                profile.controlToken));
                        toast("제어 토큰을 클립보드에 복사했어요");
                    }
                }),
                new DialogBtn("닫기", BLUE, true, null));
    }

    /** 설정 2뎁스. */
    private void showAdvancedDialog() {
        final AlertDialog[] self = new AlertDialog[1];
        TextView data = settingsRow("데이터 수집", "", v -> {
            if (self[0] != null) self[0].dismiss();
            showTelemetryDialog();
        });
        self[0] = showRowsDialog("고급", data);
    }

    /** 설정 3뎁스: 익명 지표 토글과 익명 ID 관리. */
    private void showTelemetryDialog() {
        final AlertDialog[] self = new AlertDialog[1];
        boolean on = telemetry.isEnabled();
        TextView toggle = settingsRow("사용성 지표 수집", on ? "켜짐" : "꺼짐", v -> {
            telemetry.setEnabled(!on);
            if (self[0] != null) self[0].dismiss();
            showTelemetryDialog();
        });
        TextView idState = settingsRow("익명 ID", telemetry.hasInstallId() ? "설정됨" : "없음", null);
        TextView regen = settingsRow("익명 ID 재생성", "", v -> {
            telemetry.regenerateInstallId();
            if (self[0] != null) self[0].dismiss();
            showTelemetryDialog();
        });
        TextView delete = settingsRow("익명 ID 삭제", "", v -> {
            telemetry.deleteInstallId();
            if (self[0] != null) self[0].dismiss();
            showTelemetryDialog();
        });
        String ep = telemetry.endpoint();
        TextView endpoint = settingsRow("전송 대상", ep.isEmpty() ? "미설정" : ep, null);
        self[0] = showRowsDialog("데이터 수집", toggle, idState, regen, delete, endpoint);
    }

    // ------------------------------------------------- 콘솔 MCP OAuth

    private void refreshConsoleLine() {
        if (consoleLine == null || consoleAuth == null) return;
        if (consoleAuth.isConnected()) {
            JSONObject st = consoleAuth.statusJson();
            String when = st.optLong("expiresAt", 0) > 0
                    ? new SimpleDateFormat("MM-dd HH:mm", Locale.US)
                    .format(new Date(st.optLong("expiresAt", 0))) : "";
            consoleLine.setText("콘솔 MCP · 연결됨 (ait-console, 만료 " + when + ")");
        } else {
            consoleLine.setText("콘솔 MCP · 미연결");
        }
    }

    // ------------------------------------------------- 콘솔 화면
    //
    // 콘솔 연결은 통로만 여는 게 아니라 여기서 앱 → 빌드(버전) 목록을
    // 불러오고, 버전을 골라 로컬 번들로 실행·테스트하는 것까지가 한
    // 흐름이다. 데이터는 공식 콘솔 MCP 도구(workspace_list·bundle_list·
    // bundle_get_live_version·bundle_test_push)를 인가된 연결로 부른다.

    private void buildConsoleScreen() {
        consoleScreen = new LinearLayout(this);
        consoleScreen.setOrientation(LinearLayout.VERTICAL);
        consoleScreen.setBackgroundColor(BG);
        consoleScreen.setVisibility(View.GONE);

        consoleBack = textBtn("‹ 홈", 15, BLUE, v -> {
            if (consoleCurrentApp != null) {
                renderConsoleApps();
            } else {
                showScreen(SCREEN_HOME);
            }
        });
        consoleBack.setPadding(dp(16), dp(12), dp(16), dp(4));
        consoleScreen.addView(consoleBack);

        TextView title = new TextView(this);
        title.setText("토스 콘솔");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(INK);
        title.setPadding(dp(16), dp(2), dp(16), dp(4));
        consoleScreen.addView(title);

        // 콘솔 화면 안 탭: 앱(콘솔 MCP) | 순위(순위 서버 조회) | 김치(보고서 표시) | 심사 점검.
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(dp(16), 0, dp(16), dp(4));
        consoleTabApps = textBtn("앱", 15, BLUE, v -> renderConsoleApps());
        consoleTabApps.setPadding(0, dp(6), dp(20), dp(6));
        tabRow.addView(consoleTabApps);
        consoleTabRankings = textBtn("순위", 15, GRAY, v -> renderRankings());
        consoleTabRankings.setPadding(0, dp(6), dp(20), dp(6));
        tabRow.addView(consoleTabRankings);
        consoleTabKimchi = textBtn("김치", 15, GRAY, v -> renderKimchi());
        consoleTabKimchi.setPadding(0, dp(6), dp(20), dp(6));
        tabRow.addView(consoleTabKimchi);
        consoleTabPrecheck = textBtn("심사 점검", 15, GRAY, v -> renderPrecheck());
        consoleTabPrecheck.setPadding(0, dp(6), 0, dp(6));
        tabRow.addView(consoleTabPrecheck);
        consoleScreen.addView(tabRow);

        consoleStatus = new TextView(this);
        consoleStatus.setTextSize(13);
        consoleStatus.setTextColor(GRAY);
        consoleStatus.setPadding(dp(16), 0, dp(16), dp(12));
        consoleScreen.addView(consoleStatus);

        consoleList = new LinearLayout(this);
        consoleList.setOrientation(LinearLayout.VERTICAL);
        consoleList.setPadding(dp(16), 0, dp(16), dp(16));
        consoleScroll = new ScrollView(this);
        consoleScroll.addView(consoleList);
        consoleScreen.addView(consoleScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    /** 콘솔 MCP 응답 껍질(result.content[0].text)을 벗긴다. 오류면 예외. */
    private String consoleText(JSONObject rpc) throws Exception {
        JSONObject result = rpc.optJSONObject("result");
        if (result == null) throw new Exception("콘솔 응답이 비었어요");
        JSONArray content = result.optJSONArray("content");
        String text = (content != null && content.length() > 0
                && content.optJSONObject(0) != null)
                ? content.optJSONObject(0).optString("text", "") : "";
        if (result.optBoolean("isError", false)) throw new Exception(text);
        return text;
    }

    private LinearLayout consoleCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bgd = new GradientDrawable();
        bgd.setColor(Color.WHITE);
        bgd.setCornerRadius(dp(20));
        card.setBackground(bgd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (consoleList.getChildCount() > 0) lp.topMargin = dp(12);
        consoleList.addView(card, lp);
        return card;
    }

    private void consoleRow(LinearLayout card, String title, String sub,
            boolean first, View.OnClickListener onClick) {
        consoleRow(card, title, sub, first, INK, onClick);
    }

    private void consoleRow(LinearLayout card, String title, String sub,
            boolean first, int titleColor, View.OnClickListener onClick) {
        if (!first) card.addView(hairline(CARD_HAIR));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(20), dp(12), dp(20), dp(12));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16);
        t.setTextColor(titleColor);
        row.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = new TextView(this);
            s.setText(sub);
            s.setTextSize(12);
            s.setTextColor(GRAY);
            s.setPadding(0, dp(2), 0, 0);
            row.addView(s);
        }
        if (onClick != null) {
            row.setContentDescription(title);
            markAsButton(row);
            row.setOnClickListener(onClick);
            addPressDim(row, 0, false);
        }
        card.addView(row);
    }

    private void refreshConsoleTabs() {
        if (consoleTabApps == null || consoleTabRankings == null
                || consoleTabKimchi == null || consoleTabPrecheck == null) return;
        consoleTabApps.setTextColor(consoleTab == 0 ? BLUE : GRAY);
        consoleTabApps.setTypeface(consoleTab == 0
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        consoleTabRankings.setTextColor(consoleTab == 1 ? BLUE : GRAY);
        consoleTabRankings.setTypeface(consoleTab == 1
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        consoleTabKimchi.setTextColor(consoleTab == 2 ? BLUE : GRAY);
        consoleTabKimchi.setTypeface(consoleTab == 2
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        consoleTabPrecheck.setTextColor(consoleTab == 3 ? BLUE : GRAY);
        consoleTabPrecheck.setTypeface(consoleTab == 3
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private void renderConsoleApps() {
        final int gen = ++consoleRenderGen;
        consoleTab = 0;
        refreshConsoleTabs();
        consoleCurrentApp = null;
        consoleBack.setText("‹ 홈");
        consoleList.removeAllViews();
        if (!consoleAuth.isConnected()) {
            consoleStatus.setText("연결되지 않았어요");
            LinearLayout card = consoleCard();
            consoleRow(card, "콘솔 연결",
                    "토스 계정 인가",
                    true, v -> new Thread(() -> {
                        try {
                            startConsoleAuthFlow();
                        } catch (Exception e) {
                            runOnUiThread(() -> toast(
                                    "인가를 시작하지 못했어요: " + e.getMessage()));
                        }
                    }, "console-auth").start());
            return;
        }
        consoleStatus.setText("앱 목록을 불러오는 중…");
        new Thread(() -> {
            try {
                String text = consoleText(consoleAuth.callConsoleTool(
                        "workspace_list", new JSONObject()));
                JSONArray workspaces = new JSONArray(text);
                runOnUiThread(() -> {
                    if (gen == consoleRenderGen) showConsoleApps(workspaces);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (gen != consoleRenderGen) return;
                    consoleStatus.setText("불러오지 못했어요");
                    toast(String.valueOf(e.getMessage()));
                });
            }
        }, "console-apps").start();
    }

    // ------------------------------------------------- 콘솔 화면 순위 탭
    //
    // 순위 서버 조회 표면. 고정 앱 상단 + TOP 100 목록, 기준 시각 표기.
    // 오프라인이면 마지막 성공 데이터 + 기준 시각을 보여준다 (빈 화면 없음).
    // 서버는 내장 기본 서버를 쓰고 프로필 rankingServerUrl로 바꿀 수 있다.
    // 순위 조회는 텔레메트리에 포함하지 않는다.

    private void renderRankings() {
        final int gen = ++consoleRenderGen;
        consoleTab = 1;
        refreshConsoleTabs();
        consoleCurrentApp = null;
        consoleBack.setText("‹ 홈");
        consoleList.removeAllViews();
        consoleStatus.setText("순위를 불러오는 중…");
        new Thread(() -> {
            try {
                JSONObject data = rankingClient.fetchOrCache("top100");
                runOnUiThread(() -> {
                    if (gen == consoleRenderGen) showRankings(data);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (gen != consoleRenderGen) return;
                    consoleList.removeAllViews();
                    consoleStatus.setText("순위를 불러오지 못했어요");
                    LinearLayout card = consoleCard();
                    consoleRow(card, "조회 실패",
                            String.valueOf(e.getMessage())
                                    + "\n서버 주소는 프로필 rankingServerUrl로 바꿀 수 있어요",
                            true, null);
                });
            }
        }, "console-rankings").start();
    }

    private void rankingSectionLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(GRAY);
        label.setPadding(dp(4), dp(12), dp(4), dp(6));
        consoleList.addView(label);
    }

    private String deltaText(JSONObject e) {
        if (e.isNull("prev_rank")) return "신규";
        int delta = e.optInt("delta", 0);
        if (delta > 0) return "▲" + delta;
        if (delta < 0) return "▼" + (-delta);
        return "—";
    }

    /** ISO 시각을 "yyyy-MM-dd HH:mm"으로 줄인다. 형식이 다르면 원본 그대로. */
    private String fmtCapturedAt(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        String s = iso.replace('T', ' ');
        int cut = s.indexOf('+');
        if (cut > 0) s = s.substring(0, cut);
        if (s.length() > 16) s = s.substring(0, 16);
        return s;
    }

    private void showRankings(JSONObject data) {
        consoleList.removeAllViews();
        boolean stale = data.optBoolean("stale", false);
        consoleStatus.setText("기준 시각 " + fmtCapturedAt(data.optString("captured_at", ""))
                + " · 관찰 기반" + (stale ? " · 오프라인 캐시" : ""));

        JSONArray pinned = data.optJSONArray("pinned");
        if (pinned != null && pinned.length() > 0) {
            rankingSectionLabel("우리 앱");
            LinearLayout card = consoleCard();
            for (int i = 0; i < pinned.length(); i++) {
                JSONObject p = pinned.optJSONObject(i);
                if (p == null) continue;
                String name = p.optString("name", "");
                if (name.isEmpty()) name = p.optString("slug", "");
                StringBuilder sub = new StringBuilder();
                if (p.optBoolean("in_rank", false)) {
                    sub.append(p.optInt("rank", 0)).append("위");
                    String cat = p.optString("category", "");
                    if (!cat.isEmpty()) sub.append(" · ").append(cat);
                    sub.append(" · 변동 ").append(deltaText(p));
                } else {
                    sub.append("순위권 밖");
                    if (!p.isNull("category_rank")) {
                        String cat = p.optString("category", "");
                        sub.append(" · ");
                        if (!cat.isEmpty()) sub.append(cat).append(' ');
                        sub.append(p.optInt("category_rank", 0)).append("위");
                        String asOf = fmtCapturedAt(
                                p.optString("category_rank_as_of", ""));
                        if (!asOf.isEmpty()) {
                            sub.append(" (").append(asOf.substring(0, Math.min(10, asOf.length())))
                                    .append(" 기준)");
                        }
                    }
                }
                consoleRow(card, name, sub.toString(), i == 0, null);
            }
        }

        JSONArray entries = data.optJSONArray("entries");
        rankingSectionLabel("TOP " + (entries != null ? entries.length() : 0));
        LinearLayout card = consoleCard();
        if (entries != null) {
            for (int i = 0; i < entries.length(); i++) {
                JSONObject e = entries.optJSONObject(i);
                if (e == null) continue;
                String cat = e.optString("category", "");
                String sub = (cat.isEmpty() ? "" : cat + " · ")
                        + "변동 " + deltaText(e);
                consoleRow(card,
                        e.optInt("rank", 0) + ". " + e.optString("name", ""),
                        sub, i == 0, null);
            }
        }
    }


    // ------------------------------------------------- 콘솔 화면 김치 탭
    //
    // 김치 테스트 보고서 표시 표면. 엔진은 호스트(VM)에서 돌고 셸은
    // push_kimchi_report로 받은 보고서 JSON만 표시한다. 입력 폼은 없다
    // (Phase 1 입력은 호스트 CLI만). 표시 규칙은 엔진 명세가 정본이다:
    // 주의 신호가 첫 줄, D1 1점 취지 고정 표기, 경쟁 지표는 D1 영역과
    // 물리적으로 분리, 구간 라벨(강함/보통/약함) 출력 금지, 하한 구간이면
    // 보류 권고, 기권 시 표본 앵커 대조 첨부. 미측정은 추정으로 메우지
    // 않는다. 보고서 내용은 텔레메트리에 포함하지 않는다.

    private static final String KIMCHI_SCORE_NOTE =
            "엔진의 1점은 '수요가 확인됐다'는 뜻이 아니라 "
            + "'부모 신호가 1점 구간의 근거로 충분하다'는 뜻이다.";

    private File kimchiReportFile() {
        return new File(getFilesDir(), "kimchi-report.json");
    }

    /** 보고서 JSON을 검증하고 원자적으로 보관한다. {ok, idea}를 돌려준다. */
    private JSONObject storeKimchiReport(JSONObject report) throws Exception {
        if (report == null || report.optString("idea", "").trim().isEmpty()
                || report.optJSONArray("warnings") == null
                || report.optJSONObject("d1") == null) {
            throw new Exception(
                    "김치 보고서 형식이 아니에요 (idea·warnings·d1 필수)");
        }
        File tmp = new File(getFilesDir(), "kimchi-report.json.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(report.toString().getBytes("UTF-8"));
        }
        if (!tmp.renameTo(kimchiReportFile())) {
            tmp.delete();
            throw new Exception("김치 보고서를 저장하지 못했어요");
        }
        runOnUiThread(() -> {
            if (screen == SCREEN_CONSOLE && consoleTab == 2) renderKimchi();
        });
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("idea", report.optString("idea", ""));
        return o;
    }

    private JSONObject loadKimchiReport() {
        try {
            File f = kimchiReportFile();
            if (!f.isFile()) return null;
            byte[] bytes = new byte[(int) f.length()];
            try (InputStream in = new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < bytes.length) {
                    int n = in.read(bytes, off, bytes.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            return new JSONObject(new String(bytes, "UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    private void renderKimchi() {
        ++consoleRenderGen;
        consoleTab = 2;
        refreshConsoleTabs();
        consoleCurrentApp = null;
        consoleBack.setText("‹ 홈");
        consoleList.removeAllViews();
        // 주의 신호가 첫 줄이라 상태 줄은 비운다.
        consoleStatus.setText("");
        JSONObject report = loadKimchiReport();
        if (report == null) {
            LinearLayout card = consoleCard();
            consoleRow(card, "김치 보고서가 없어요",
                    "호스트에서 김치 테스트를 실행한 뒤 "
                            + "shellctl kimchi-push <보고서.json>으로 넣어주세요. "
                            + "입력은 호스트 CLI에서만 받아요.",
                    true, null);
            return;
        }
        showKimchiReport(report);
    }

    private String kimchiCount(Object value) {
        if (value == null || value == JSONObject.NULL) return "미측정";
        if (value instanceof Number) {
            return String.format(Locale.US, "%,d", ((Number) value).longValue());
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? "미측정" : text;
    }

    private void showKimchiReport(JSONObject report) {
        // 첫 줄 고정: 주의 신호. 점수 후보를 첫 줄에 두지 않는다.
        rankingSectionLabel("주의 신호");
        LinearLayout warnCard = consoleCard();
        JSONArray warnings = report.optJSONArray("warnings");
        JSONArray failures = report.optJSONArray("source_failures");
        int warnRows = 0;
        if (warnings != null) {
            for (int i = 0; i < warnings.length(); i++) {
                String w = warnings.optString(i, "");
                if (w.isEmpty()) continue;
                consoleRow(warnCard, w, null, warnRows == 0, null);
                warnRows++;
            }
        }
        if (failures != null) {
            for (int i = 0; i < failures.length(); i++) {
                String f = failures.optString(i, "");
                if (f.isEmpty()) continue;
                consoleRow(warnCard, "소스 실패: " + f, null, warnRows == 0, null);
                warnRows++;
            }
        }
        if (warnRows == 0) consoleRow(warnCard, "없음", null, true, null);

        JSONObject d1 = report.optJSONObject("d1");
        rankingSectionLabel("D1 점수 후보");
        LinearLayout d1Card = consoleCard();
        String ideaSub = report.optString("domain", "")
                + (report.optString("channel", "").isEmpty() ? ""
                        : " · " + report.optString("channel", ""));
        consoleRow(d1Card, report.optString("idea", ""), ideaSub, true, null);
        if (report.optBoolean("unverified", false)) {
            // 엔진 보고서 정본 문구 그대로 (kimchi/report.py).
            consoleRow(d1Card,
                    "표기: 미검증 (이 도메인의 백테스트 게이트 통과 전이라 "
                            + "게이트 판정에 쓰지 않는다)",
                    null, false, null);
        }
        boolean abstain = d1 == null || d1.isNull("score_candidate");
        if (!abstain) {
            JSONObject rep = d1.optJSONObject("representative");
            String repText = "";
            Object repValue = null;
            if (rep != null) {
                repValue = rep.opt("monthly_mobile_count");
                repText = "\n대표값: " + rep.optString("keyword", "")
                        + " 월간 모바일 검색수 " + kimchiCount(repValue);
            }
            consoleRow(d1Card,
                    "점수 후보: " + d1.optInt("score_candidate", 0) + "점",
                    KIMCHI_SCORE_NOTE + repText, false, null);
            // 하한 구간(잠정 경계 10 이상 100 미만)이면 보류 권고를 건다.
            // 구간 라벨 자체는 출력하지 않는다.
            boolean warnedHold = false;
            if (warnings != null) {
                for (int i = 0; i < warnings.length(); i++) {
                    if (warnings.optString(i, "").contains("보류")) warnedHold = true;
                }
            }
            if (!warnedHold && repValue instanceof Number) {
                long v = ((Number) repValue).longValue();
                if (v >= 10 && v < 100) {
                    consoleRow(d1Card, "보류 권고",
                            "표본 외 신호가 없으면 보류 권고", false, null);
                }
            }
        } else {
            consoleRow(d1Card, "점수 후보: 기권",
                    "기권 사유: " + (d1 == null ? ""
                            : d1.optString("abstain_reason", "")),
                    false, null);
        }

        JSONObject anchorComparison = report.optJSONObject("anchor_comparison");
        if (abstain || anchorComparison != null) {
            rankingSectionLabel(abstain
                    ? "표본 앵커 대조 결과 (기권 시 필수 첨부)"
                    : "표본 앵커 대조 결과 (수동 첨부 경쟁 정보)");
            LinearLayout anchorCard = consoleCard();
            if (anchorComparison == null || anchorComparison.length() == 0) {
                consoleRow(anchorCard,
                        "첨부 없음",
                        "입력에 표본 앵커 대조 결과가 포함되지 않았다.",
                        true, null);
            } else {
                java.util.Iterator<String> keys = anchorComparison.keys();
                int row = 0;
                while (keys.hasNext()) {
                    String key = keys.next();
                    consoleRow(anchorCard, key,
                            String.valueOf(anchorComparison.opt(key)),
                            row == 0, null);
                    row++;
                }
            }
        }

        rankingSectionLabel("D1 근거 수치");
        LinearLayout volCard = consoleCard();
        int volRows = 0;
        JSONArray behaviors = report.optJSONArray("behavior_volumes");
        if (behaviors != null) {
            for (int i = 0; i < behaviors.length(); i++) {
                JSONObject v = behaviors.optJSONObject(i);
                if (v == null) continue;
                consoleRow(volCard, v.optString("keyword", ""),
                        "월간 모바일 " + kimchiCount(v.opt("monthly_mobile"))
                                + " / 월간 PC " + kimchiCount(v.opt("monthly_pc"))
                                + " (네이버 검색광고 키워드 도구)",
                        volRows == 0, null);
                volRows++;
            }
        }
        JSONArray anchors = report.optJSONArray("anchor_volumes");
        if (anchors != null) {
            for (int i = 0; i < anchors.length(); i++) {
                JSONObject v = anchors.optJSONObject(i);
                if (v == null) continue;
                consoleRow(volCard, v.optString("keyword", "") + " (앵커)",
                        "월간 모바일 " + kimchiCount(v.opt("monthly_mobile"))
                                + " / 월간 PC " + kimchiCount(v.opt("monthly_pc"))
                                + " · 참고용 격리 표기, 점수에 쓰지 않음",
                        volRows == 0, null);
                volRows++;
            }
        }
        if (volRows == 0) consoleRow(volCard, "미측정", null, true, null);

        rankingSectionLabel("트렌드 방향 (참고 지표)");
        LinearLayout trendCard = consoleCard();
        JSONObject trend = report.optJSONObject("trend");
        if (trend == null) {
            consoleRow(trendCard, "미측정",
                    "데이터랩 방향을 측정하지 못했다. 추정으로 메우지 않는다.",
                    true, null);
        } else {
            consoleRow(trendCard,
                    trend.optString("keyword", "") + " · "
                            + trend.optString("direction", "미측정"),
                    trend.optString("basis", "")
                            + "\n데이터랩 ratio는 상대 지수라 절대 검색량과 혼용하지 않는다.",
                    true, null);
        }

        // 경쟁 수치는 D1 영역과 물리적으로 분리해 참고 지표로만 낸다.
        rankingSectionLabel("경쟁 참고 지표 (루브릭 차원이 아님, D1과 분리)");
        LinearLayout compCard = consoleCard();
        JSONObject competition = report.optJSONObject("competition");
        if (competition == null || competition.length() == 0) {
            consoleRow(compCard, "미측정",
                    "자동 소스가 없거나 조회에 실패했다. 추정으로 메우지 않는다.",
                    true, null);
        } else {
            java.util.Iterator<String> keys = competition.keys();
            int row = 0;
            while (keys.hasNext()) {
                String key = keys.next();
                consoleRow(compCard, key,
                        String.valueOf(competition.opt(key)), row == 0, null);
                row++;
            }
        }

        // 법 게이트는 데스크 판정 전용이라 엔진이 판정하지 않는다.
        // 필드가 없는 구 보고서도 미판정으로 표시해 침묵하지 않는다.
        rankingSectionLabel("법 게이트");
        LinearLayout legalCard = consoleCard();
        JSONObject legalGate = report.optJSONObject("legal_gate");
        String legalStatus = legalGate == null ? "미판정"
                : legalGate.optString("status", "미판정");
        String legalNote = legalGate == null
                ? "법 게이트는 데스크 판정 전용이라 엔진이 판정하지 않는다."
                : legalGate.optString("note", "");
        consoleRow(legalCard, "판정: " + legalStatus,
                legalNote.isEmpty() ? null : legalNote, true, null);
    }

    // ------------------------------------------------- 콘솔 화면 심사 점검 탭
    //
    // 반려 사유·콘솔 규격(R1~R10) 사전 점검 표면 (무료 기본 기능).
    // 입력과 번들 HTML 스캔은 로컬 순수 Java 규칙 엔진(ReviewPrecheck)으로만
    // 수행하며 네트워크·텔레메트리를 쓰지 않는다.

    private EditText precheckEditText(String hint, String value, int inputType, int minLines) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value == null ? "" : value);
        et.setTextSize(14);
        et.setTextColor(INK);
        et.setHintTextColor(GRAY);
        et.setInputType(inputType);
        if (minLines <= 1) {
            et.setSingleLine(true);
        } else {
            et.setSingleLine(false);
            et.setMinLines(minLines);
            et.setMaxLines(minLines + 4);
            et.setGravity(Gravity.TOP | Gravity.START);
        }
        GradientDrawable bgd = new GradientDrawable();
        bgd.setColor(BG);
        bgd.setCornerRadius(dp(10));
        et.setBackground(bgd);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        return et;
    }

    private void addPrecheckField(LinearLayout card, String label, View field, boolean first) {
        if (!first) card.addView(hairline(CARD_HAIR));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(10), dp(16), dp(10));
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(GRAY);
        tv.setPadding(0, 0, 0, dp(4));
        row.addView(tv);
        row.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
    }

    private CheckBox addPrecheckCheckbox(LinearLayout card, String label, boolean checked,
            boolean first) {
        if (!first) card.addView(hairline(CARD_HAIR));
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setChecked(checked);
        cb.setTextSize(14);
        cb.setTextColor(INK);
        cb.setPadding(dp(8), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(10), dp(2), dp(10), dp(2));
        card.addView(cb, lp);
        return cb;
    }

    private int parseNonNegInt(EditText et) {
        String s = et.getText().toString().trim();
        if (s.isEmpty()) return 0;
        try {
            return Math.max(0, Integer.parseInt(s));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String numText(int v) {
        return v > 0 ? String.valueOf(v) : "";
    }

    private void renderPrecheck() {
        final int gen = ++consoleRenderGen;
        consoleTab = 3;
        refreshConsoleTabs();
        consoleCurrentApp = null;
        consoleBack.setText("‹ 홈");
        consoleList.removeAllViews();
        consoleStatus.setText(precheckLastResult != null
                ? precheckLastResult.summary()
                : "반려 사유·콘솔 규격 사전 점검 (무료 · 로컬 실행)");

        // 1. 기본 정보
        rankingSectionLabel("기본 정보");
        LinearLayout metaCard = consoleCard();
        final EditText etName = precheckEditText(
                "한국어 10자 이내 (공백 제외)", precheckInput.appName,
                InputType.TYPE_CLASS_TEXT, 1);
        addPrecheckField(metaCard, "앱 이름", etName, true);

        final EditText etSubtitle = precheckEditText(
                "20자 이내, 하이픈(-) 불가", precheckInput.subtitle,
                InputType.TYPE_CLASS_TEXT, 1);
        addPrecheckField(metaCard, "부제", etSubtitle, false);

        final EditText etCategory = precheckEditText(
                "예: 도구 > 일정·할 일 > 집중·타이머", precheckInput.category,
                InputType.TYPE_CLASS_TEXT, 1);
        addPrecheckField(metaCard, "카테고리 (선택)", etCategory, false);

        final EditText etKeywords = precheckEditText(
                "1~10개, 쉼표 구분 (한글·영문·숫자·공백만)", precheckInput.keywords,
                InputType.TYPE_CLASS_TEXT, 1);
        addPrecheckField(metaCard, "키워드 (쉼표 구분)", etKeywords, false);

        // 2. 이미지 규격
        rankingSectionLabel("이미지 규격");
        LinearLayout mediaCard = consoleCard();
        LinearLayout logoRow = new LinearLayout(this);
        logoRow.setOrientation(LinearLayout.HORIZONTAL);
        logoRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText etLogoW = precheckEditText(
                "가로 600", numText(precheckInput.logoWidth), InputType.TYPE_CLASS_NUMBER, 1);
        final EditText etLogoH = precheckEditText(
                "세로 600", numText(precheckInput.logoHeight), InputType.TYPE_CLASS_NUMBER, 1);
        logoRow.addView(etLogoW, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView logoX = new TextView(this);
        logoX.setText(" × ");
        logoX.setTextSize(15);
        logoX.setTextColor(GRAY);
        logoRow.addView(logoX);
        logoRow.addView(etLogoH, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addPrecheckField(mediaCard, "로고 크기 (px, 600×600)", logoRow, true);

        final EditText etShotCount = precheckEditText(
                "최소 3장", numText(precheckInput.screenshotCount),
                InputType.TYPE_CLASS_NUMBER, 1);
        addPrecheckField(mediaCard, "스크린샷 개수", etShotCount, false);

        LinearLayout shotRow = new LinearLayout(this);
        shotRow.setOrientation(LinearLayout.HORIZONTAL);
        shotRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText etShotW = precheckEditText(
                "가로 636 / 1504", numText(precheckInput.screenshotWidth),
                InputType.TYPE_CLASS_NUMBER, 1);
        final EditText etShotH = precheckEditText(
                "세로 1048 / 741", numText(precheckInput.screenshotHeight),
                InputType.TYPE_CLASS_NUMBER, 1);
        shotRow.addView(etShotW, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView shotX = new TextView(this);
        shotX.setText(" × ");
        shotX.setTextSize(15);
        shotX.setTextColor(GRAY);
        shotRow.addView(shotX);
        shotRow.addView(etShotH, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addPrecheckField(mediaCard, "스크린샷 크기 (px, 636×1048 또는 1504×741)", shotRow, false);

        // 3. 번들 HTML 스캔
        rankingSectionLabel("번들 HTML 스캔");
        LinearLayout htmlCard = consoleCard();
        final String[] fullHtmlRef = new String[]{precheckInput.html};
        final boolean[] programmaticHtmlEdit = new boolean[]{false};

        final TextView htmlInfo = new TextView(this);
        htmlInfo.setTextSize(12);
        htmlInfo.setTextColor(GRAY);
        htmlInfo.setText(precheckLoadedBundleLabel.isEmpty()
                ? "HTML을 직접 붙여넣거나 셸 번들을 선택하세요"
                : precheckLoadedBundleLabel);

        final EditText etHtml = precheckEditText(
                "index.html 코드를 붙여넣으세요",
                trimHtmlForEditor(precheckInput.html),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 4);
        etHtml.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (programmaticHtmlEdit[0]) return;
                fullHtmlRef[0] = s.toString();
                precheckLoadedBundleLabel = "";
                htmlInfo.setText(s.length() == 0
                        ? "HTML을 직접 붙여넣거나 셸 번들을 선택하세요"
                        : "직접 입력됨 (" + s.length() + "자)");
            }
        });

        LinearLayout htmlTop = new LinearLayout(this);
        htmlTop.setOrientation(LinearLayout.VERTICAL);
        htmlTop.setPadding(dp(16), dp(12), dp(16), dp(10));
        LinearLayout htmlBtns = new LinearLayout(this);
        htmlBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView clearHtmlBtn = textBtn("비우기", 13, GRAY, v -> {
            programmaticHtmlEdit[0] = true;
            etHtml.setText("");
            programmaticHtmlEdit[0] = false;
            fullHtmlRef[0] = "";
            precheckLoadedBundleLabel = "";
            htmlInfo.setText("HTML을 직접 붙여넣거나 셸 번들을 선택하세요");
        });
        clearHtmlBtn.setPadding(dp(16), dp(4), 0, dp(4));

        // 4. 사전 확인 항목 (체크박스)
        rankingSectionLabel("사전 확인 항목");
        LinearLayout checkCard = consoleCard();
        final CheckBox cbSimilar = addPrecheckCheckbox(checkCard,
                "같은 워크스페이스에 유사 앱 있음", precheckInput.hasSimilarApp, true);
        final CheckBox cbPolicy = addPrecheckCheckbox(checkCard,
                "부동산·금융 정책 카테고리", precheckInput.policyCategory, false);
        final CheckBox cbMedicalAd = addPrecheckCheckbox(checkCard,
                "의료·건강 광고 예정", precheckInput.medicalHealthAd, false);
        final CheckBox cbGacha = addPrecheckCheckbox(checkCard,
                "실제 경품 없는 뽑기", precheckInput.gachaWithoutRealPrize, false);
        final CheckBox cbTerms = addPrecheckCheckbox(checkCard,
                "이용약관 준비됨", precheckInput.termsReady, false);
        final CheckBox cbBackExit = addPrecheckCheckbox(checkCard,
                "최초 화면 뒤로가기 종료 구현됨",
                precheckInput.firstScreenBackExitImplemented, false);

        // 결과 영역 컨테이너 (재점검 시 입력 폼을 유지한 채 결과만 갱신)
        final LinearLayout resultContainer = new LinearLayout(this);
        resultContainer.setOrientation(LinearLayout.VERTICAL);

        final Runnable runCheck = () -> {
            precheckInput.appName = etName.getText().toString();
            precheckInput.subtitle = etSubtitle.getText().toString();
            precheckInput.category = etCategory.getText().toString();
            precheckInput.keywords = etKeywords.getText().toString();
            precheckInput.logoWidth = parseNonNegInt(etLogoW);
            precheckInput.logoHeight = parseNonNegInt(etLogoH);
            precheckInput.screenshotCount = parseNonNegInt(etShotCount);
            precheckInput.screenshotWidth = parseNonNegInt(etShotW);
            precheckInput.screenshotHeight = parseNonNegInt(etShotH);
            precheckInput.html = fullHtmlRef[0] == null ? "" : fullHtmlRef[0];
            precheckInput.hasSimilarApp = cbSimilar.isChecked();
            precheckInput.policyCategory = cbPolicy.isChecked();
            precheckInput.medicalHealthAd = cbMedicalAd.isChecked();
            precheckInput.gachaWithoutRealPrize = cbGacha.isChecked();
            precheckInput.termsReady = cbTerms.isChecked();
            precheckInput.firstScreenBackExitImplemented = cbBackExit.isChecked();

            ReviewPrecheck.Result res = ReviewPrecheck.evaluate(precheckInput);
            precheckLastResult = res;
            consoleStatus.setText(res.summary());
            renderPrecheckResults(resultContainer, res);
            // 실행 직후 결과가 폼 아래에 붙어 화면 밖에 남지 않게
            // 결과 영역으로 스크롤한다. 탭 진입 시 기존 결과 복원
            // 렌더에서는 스크롤하지 않는다 (여기 runCheck에서만).
            if (consoleScroll != null) {
                consoleScroll.post(() -> consoleScroll.smoothScrollTo(
                        0, resultContainer.getTop()));
            }
        };

        TextView pickBundleBtn = textBtn("셸 번들 HTML 불러오기", 14, BLUE,
                v -> showPrecheckBundlePicker(gen, fullHtmlRef, programmaticHtmlEdit,
                        etHtml, etName, htmlInfo, runCheck));
        pickBundleBtn.setPadding(0, dp(4), 0, dp(4));
        htmlBtns.addView(pickBundleBtn);
        htmlBtns.addView(clearHtmlBtn);
        htmlTop.addView(htmlBtns);
        htmlInfo.setPadding(0, dp(4), 0, dp(8));
        htmlTop.addView(htmlInfo);
        htmlTop.addView(etHtml, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        htmlCard.addView(htmlTop);

        // 5. 실행/초기화 버튼 행
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionLp.topMargin = dp(14);

        TextView runBtn = new TextView(this);
        runBtn.setText("심사 점검 실행");
        runBtn.setTextSize(15);
        runBtn.setTypeface(Typeface.DEFAULT_BOLD);
        runBtn.setTextColor(Color.WHITE);
        runBtn.setGravity(Gravity.CENTER);
        runBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
        GradientDrawable runBg = new GradientDrawable();
        runBg.setColor(BLUE);
        runBg.setCornerRadius(dp(14));
        runBtn.setBackground(runBg);
        runBtn.setContentDescription("심사 점검 실행");
        markAsButton(runBtn);
        runBtn.setOnClickListener(v -> runCheck.run());
        addPressDim(runBtn, dp(14), false);
        actionRow.addView(runBtn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView resetBtn = textBtn("초기화", 14, GRAY, v -> {
            resetPrecheckState();
            renderPrecheck();
        });
        resetBtn.setPadding(dp(16), dp(12), dp(8), dp(12));
        actionRow.addView(resetBtn);
        consoleList.addView(actionRow, actionLp);

        consoleList.addView(resultContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (precheckLastResult != null) {
            renderPrecheckResults(resultContainer, precheckLastResult);
        }
    }

    private void resetPrecheckState() {
        precheckInput.appName = "";
        precheckInput.subtitle = "";
        precheckInput.category = "";
        precheckInput.keywords = "";
        precheckInput.logoWidth = 0;
        precheckInput.logoHeight = 0;
        precheckInput.screenshotCount = 0;
        precheckInput.screenshotWidth = 0;
        precheckInput.screenshotHeight = 0;
        precheckInput.html = "";
        precheckInput.hasSimilarApp = false;
        precheckInput.policyCategory = false;
        precheckInput.medicalHealthAd = false;
        precheckInput.gachaWithoutRealPrize = false;
        precheckInput.termsReady = false;
        precheckInput.firstScreenBackExitImplemented = false;
        precheckLoadedBundleLabel = "";
        precheckLastResult = null;
    }

    private static String trimHtmlForEditor(String html) {
        if (html == null) return "";
        if (html.length() <= 16384) return html;
        return html.substring(0, 16384) + "\n<!-- (표시 생략: 전체 " + html.length() + "자 스캔됨) -->";
    }

    private void showPrecheckBundlePicker(final int gen, final String[] fullHtmlRef,
            final boolean[] programmaticHtmlEdit, final EditText etHtml,
            final EditText etName, final TextView htmlInfo, final Runnable onLoaded) {
        List<AppCatalog.Entry> entries = AppCatalog.scan(this);
        if (entries.isEmpty() && currentBundle == null) {
            toast("셸에 설치된 번들이 없어요");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(20), dp(4));

        final Dialog[] holder = new Dialog[1];
        if (currentBundle != null && currentBundle.sourcesDir != null) {
            String label = "현재 열린 번들 · " + (currentBundle.appName.isEmpty()
                    ? currentBundle.originLabel : currentBundle.appName);
            TextView row = settingsRow(label, null, v -> {
                if (holder[0] != null) holder[0].dismiss();
                loadBundleHtmlForPrecheck(gen, currentBundle.sourcesDir, null,
                        currentBundle.appName, fullHtmlRef, programmaticHtmlEdit,
                        etHtml, etName, htmlInfo, onLoaded);
            });
            box.addView(row);
        }
        for (int i = 0; i < entries.size(); i++) {
            final AppCatalog.Entry e = entries.get(i);
            if (!e.hasBundle()) continue;
            if (box.getChildCount() > 0) box.addView(hairline(CARD_HAIR));
            String title = e.displayName.isEmpty() ? e.appName : e.displayName;
            // 배포 ID(UUID)는 선택에 도움이 안 돼 노출하지 않는다.
            // 표시 이름과 appName이 다를 때만 appName을 보조로 붙인다.
            TextView row = settingsRow(title,
                    title.equals(e.appName) ? null : e.appName, v -> {
                if (holder[0] != null) holder[0].dismiss();
                loadBundleHtmlForPrecheck(gen, e.dirFile, e.aitFile,
                        title, fullHtmlRef, programmaticHtmlEdit,
                        etHtml, etName, htmlInfo, onLoaded);
            });
            box.addView(row);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        holder[0] = styledDialog("번들 선택", sv, new DialogBtn("닫기", GRAY, true, null));
    }

    private void loadBundleHtmlForPrecheck(final int gen, final File dirFile,
            final File aitFile, final String label, final String[] fullHtmlRef,
            final boolean[] programmaticHtmlEdit, final EditText etHtml,
            final EditText etName, final TextView htmlInfo, final Runnable onLoaded) {
        new Thread(() -> {
            try {
                final String html = readBundleIndexHtml(dirFile, aitFile);
                runOnUiThread(() -> {
                    if (gen != consoleRenderGen) return;
                    fullHtmlRef[0] = html;
                    precheckLoadedBundleLabel = "불러온 번들: " + label
                            + " (" + html.length() + "자)";
                    htmlInfo.setText(precheckLoadedBundleLabel);
                    programmaticHtmlEdit[0] = true;
                    etHtml.setText(trimHtmlForEditor(html));
                    programmaticHtmlEdit[0] = false;
                    if (etName.getText().toString().trim().isEmpty() && !label.isEmpty()) {
                        etName.setText(label);
                    }
                    onLoaded.run();
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("번들 HTML을 읽지 못했어요: " + e.getMessage()));
            }
        }, "precheck-html-load").start();
    }

    private String readBundleIndexHtml(File dirFile, File aitFile) throws Exception {
        if (dirFile != null) {
            File f = new File(dirFile, "sources/index.html");
            if (!f.isFile()) f = new File(dirFile, "index.html");
            if (!f.isFile()) throw new Exception("index.html을 찾지 못했어요");
            return new String(BundleLoader.readAll(f), "UTF-8");
        }
        if (aitFile != null) {
            try (ZipFile zf = new ZipFile(BundleLoader.cleanedCopy(this, aitFile))) {
                ZipEntry entry = zf.getEntry("sources/index.html");
                if (entry == null) entry = zf.getEntry("index.html");
                if (entry == null) throw new Exception("번들 안에 index.html이 없어요");
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                try (InputStream is = zf.getInputStream(entry)) {
                    int n;
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                }
                return new String(bos.toByteArray(), "UTF-8");
            }
        }
        throw new Exception("번들 경로가 없어요");
    }

    private void renderPrecheckResults(LinearLayout container, final ReviewPrecheck.Result res) {
        container.removeAllViews();

        TextView label = new TextView(this);
        label.setText("점검 결과");
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(GRAY);
        label.setPadding(dp(4), dp(14), dp(4), dp(6));
        container.addView(label);

        // 요약 + 복사 카드
        LinearLayout sumCard = makeWhiteCard();
        LinearLayout sumRow = new LinearLayout(this);
        sumRow.setOrientation(LinearLayout.HORIZONTAL);
        sumRow.setGravity(Gravity.CENTER_VERTICAL);
        sumRow.setPadding(dp(18), dp(14), dp(18), dp(14));

        TextView sumTv = new TextView(this);
        sumTv.setText(res.summary());
        sumTv.setTextSize(15);
        sumTv.setTypeface(Typeface.DEFAULT_BOLD);
        sumTv.setTextColor(res.dangerCount > 0 ? RED
                : (res.warnCount > 0 ? AMBER : GREEN));
        sumRow.addView(sumTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView copyBtn = textBtn("결과 복사", 14, BLUE, v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(
                        "review-precheck", res.formatReport(precheckInput)));
                toast("점검 결과를 클립보드에 복사했어요");
            }
        });
        copyBtn.setPadding(dp(12), dp(4), 0, dp(4));
        sumRow.addView(copyBtn);
        sumCard.addView(sumRow);
        container.addView(sumCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 항목별 체크리스트 카드
        LinearLayout listCard = makeWhiteCard();
        for (int i = 0; i < res.items.size(); i++) {
            ReviewPrecheck.CheckItem item = res.items.get(i);
            int color = item.level == ReviewPrecheck.Level.DANGER ? RED
                    : (item.level == ReviewPrecheck.Level.WARN ? AMBER : GREEN);
            String title = "[" + item.level.label + "] " + item.title
                    + " (" + item.ruleId + ")";
            String sub = item.detail + "\n근거: " + item.basis;
            consoleRow(listCard, title, sub, i == 0, color, null);
        }
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        listLp.topMargin = dp(12);
        container.addView(listCard, listLp);
    }

    private LinearLayout makeWhiteCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bgd = new GradientDrawable();
        bgd.setColor(Color.WHITE);
        bgd.setCornerRadius(dp(20));
        card.setBackground(bgd);
        return card;
    }

    private void showConsoleApps(JSONArray workspaces) {
        consoleList.removeAllViews();
        LinearLayout card = consoleCard();
        int count = 0;
        for (int i = 0; i < workspaces.length(); i++) {
            JSONObject ws = workspaces.optJSONObject(i);
            if (ws == null) continue;
            final long wsId = ws.optLong("id", 0);
            JSONArray apps = ws.optJSONArray("miniApps");
            if (apps == null) continue;
            for (int j = 0; j < apps.length(); j++) {
                final JSONObject app = apps.optJSONObject(j);
                if (app == null) continue;
                String sub = app.optString("appName", "")
                        + " · " + app.optString("status", "");
                consoleRow(card,
                        app.optString("title", app.optString("appName", "")),
                        sub, count == 0, v -> {
                            consoleWorkspaceId = wsId;
                            renderConsoleBuilds(app);
                        });
                count++;
            }
        }
        consoleStatus.setText("앱 " + count + "개");
        LinearLayout foot = consoleCard();
        consoleRow(foot, "연결 해제", null, true, RED, v -> {
            consoleAuth.clear();
            refreshConsoleLine();
            renderConsoleApps();
        });
    }

    private void renderConsoleBuilds(final JSONObject app) {
        final int gen = ++consoleRenderGen;
        consoleCurrentApp = app;
        consoleBack.setText("‹ 앱 목록");
        consoleList.removeAllViews();
        consoleStatus.setText(app.optString("title", "") + " 빌드를 불러오는 중…");
        final long wsId = consoleWorkspaceId;
        final long miniAppId = app.optLong("miniAppId", 0);
        new Thread(() -> {
            try {
                java.util.Map<String, AppCatalog.LocalBundle> local =
                        AppCatalog.localBundlesByDeployment(MainActivity.this);
                String liveDep = "";
                try {
                    JSONObject args = new JSONObject();
                    args.put("workspaceId", wsId);
                    args.put("miniAppId", miniAppId);
                    String lt = consoleText(consoleAuth.callConsoleTool(
                            "bundle_get_live_version", args));
                    liveDep = new JSONObject(lt).optString("deploymentId", "");
                } catch (Exception ignored) {
                    // 라이브 판정은 부가 정보다. 실패해도 목록은 띄운다.
                }
                List<JSONObject> builds = new ArrayList<>();
                int page = 0;
                while (page < 10) {
                    JSONObject args = new JSONObject();
                    args.put("workspaceId", wsId);
                    args.put("miniAppId", miniAppId);
                    args.put("page", page);
                    String text = consoleText(consoleAuth.callConsoleTool(
                            "bundle_list", args));
                    JSONObject d = new JSONObject(text);
                    JSONArray contents = d.optJSONArray("contents");
                    if (contents != null) {
                        for (int i = 0; i < contents.length(); i++) {
                            JSONObject it = contents.optJSONObject(i);
                            if (it != null) builds.add(it);
                        }
                    }
                    if (page + 1 >= d.optInt("totalPage", 1)) break;
                    page++;
                }
                final String live = liveDep;
                runOnUiThread(() -> {
                    if (gen == consoleRenderGen) {
                        showConsoleBuilds(app, builds, local, live);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (gen != consoleRenderGen) return;
                    consoleStatus.setText("빌드를 불러오지 못했어요");
                    toast(String.valueOf(e.getMessage()));
                });
            }
        }, "console-builds").start();
    }

    private void showConsoleBuilds(final JSONObject app, List<JSONObject> builds,
            final java.util.Map<String, AppCatalog.LocalBundle> local,
            String liveDep) {
        consoleList.removeAllViews();
        if (!builds.isEmpty()) {
            final JSONObject latest = builds.get(0);
            final AppCatalog.LocalBundle latestLocal =
                    local.get(latest.optString("deploymentId", ""));
            LinearLayout latestCard = consoleCard();
            consoleRow(latestCard, "최신 버전 테스트",
                    latest.optString("versionName", "")
                            + (latestLocal != null
                                    ? " · 쉘에서 바로 테스트"
                                    : " · 번들이 기기에 없어요"),
                    true, BLUE, v -> latestTestWith(
                            consoleWorkspaceId, app, latest, latestLocal));
        }
        LinearLayout card = consoleCard();
        for (int i = 0; i < builds.size(); i++) {
            final JSONObject item = builds.get(i);
            String dep = item.optString("deploymentId", "");
            StringBuilder sub = new StringBuilder();
            sub.append(item.optString("reviewStatus", ""));
            sub.append(item.optBoolean("deployed", false) ? " · 출시됨" : " · 미출시");
            if (!liveDep.isEmpty() && liveDep.equals(dep)) sub.append(" · 라이브");
            if (local.containsKey(dep)) sub.append(" · 로컬 있음");
            String date = fmtTs(item.optJSONArray("regTs"));
            if (!date.isEmpty()) sub.append(" · ").append(date);
            String memo = item.optString("memo", "");
            if (!memo.isEmpty()) sub.append("\n").append(memo);
            final AppCatalog.LocalBundle lb = local.get(dep);
            consoleRow(card, item.optString("versionName", ""), sub.toString(),
                    i == 0, v -> showBuildDialog(app, item, lb));
        }
        consoleStatus.setText(app.optString("title", "")
                + " · 빌드 " + builds.size() + "개");
    }

    private String fmtTs(JSONArray a) {
        if (a == null || a.length() < 3) return "";
        return a.optInt(0) + "-" + twoDigits(a.optInt(1)) + "-" + twoDigits(a.optInt(2));
    }

    private String twoDigits(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    private void showBuildDialog(final JSONObject app, final JSONObject item,
            final AppCatalog.LocalBundle local) {
        StringBuilder b = new StringBuilder();
        b.append("버전 · ").append(item.optString("versionName", ""));
        b.append("\n배포 ID · ").append(item.optString("deploymentId", ""));
        b.append("\n검토 · ").append(item.optString("reviewStatus", ""));
        b.append("\n출시 · ").append(item.optBoolean("deployed", false) ? "출시됨" : "미출시");
        b.append("\n테스트 · ").append(item.optBoolean("isTested", false) ? "완료" : "안 함");
        b.append("\nSDK · ").append(item.optString("sdkVersion", ""));
        String memo = item.optString("memo", "");
        if (!memo.isEmpty()) b.append("\n메모 · ").append(memo);
        String note = item.optString("releaseNote", "");
        if (!note.isEmpty()) b.append("\n릴리스 노트 · ").append(note);
        if (local == null) {
            b.append("\n\n이 버전의 번들이 이 기기에 없어요. "
                    + "공식 콘솔 도구에는 번들 다운로드가 없어서 쉘에서 "
                    + "바로 받을 수 없어요.");
        }
        List<DialogBtn> btns = new ArrayList<>();
        if (local != null) {
            btns.add(new DialogBtn("쉘에서 테스트", BLUE, true,
                    v -> runLocalBundleWithTests(local)));
            btns.add(new DialogBtn("쉘에서 실행", BLUE, true,
                    v -> runLocalBundle(local)));
        }
        btns.add(new DialogBtn("테스트 푸시 (실토스)", GRAY, true,
                v -> testPush(app, item)));
        btns.add(new DialogBtn("닫기", BLUE, true, null));
        styledDialog(item.optString("versionName", "빌드"),
                dialogMessage(b.toString()), btns.toArray(new DialogBtn[0]));
    }

    /**
     * 콘솔 테스트 전용 딥링크(intoss-private://<appName>?_deploymentId=<uuid>)
     * 가로채기. 링크는 deploymentId만 실어 나르고 번들 바이트는 주지
     * 않는다. 콘솔 MCP에 번들 다운로드 도구가 없고, 실토스 앱은 로그인한
     * 본인 계정으로 서버에서 받아 실행한다. 그래서 셸은 기기에 이미 있는
     * 번들을 deploymentId로 찾아 실행·판정하고, 없으면 그 사실을 안내한다.
     */
    private void handlePrivateLink(final Uri data) {
        final String appName = data.getHost() == null ? "" : data.getHost();
        final String dep = data.getQueryParameter("_deploymentId");
        bridgeLog.add("host", "private-link",
                appName + " dep=" + (dep == null ? "(없음)" : dep));
        if (dep == null || dep.isEmpty()) {
            styledDialog("테스트 링크",
                    dialogMessage("링크에 deploymentId가 없어요.\n"
                            + "콘솔 테스트 푸시가 돌려준 링크 그대로 열어 주세요."),
                    new DialogBtn("닫기", BLUE, true, null));
            return;
        }
        new Thread(() -> {
            AppCatalog.LocalBundle lb =
                    AppCatalog.localBundlesByDeployment(this).get(dep);
            if (lb != null) {
                runLocalBundleWithTests(lb);
                return;
            }
            runOnUiThread(() -> styledDialog("테스트 링크",
                    dialogMessage(appName + " 번들이 이 기기에 없어요.\n\n"
                            + "테스트 링크는 번들을 내려받지 못해요. 콘솔에는 "
                            + "번들 다운로드 경로가 없고, 실토스 앱은 로그인한 "
                            + "본인 계정으로만 번들을 받아요.\n\n"
                            + "셸에서 테스트하려면 같은 번들을 먼저 기기에 넣어 "
                            + "주세요 (shellctl push, 번들 열기, URL 열기). "
                            + "넣은 뒤 이 링크를 다시 열면 바로 실행·판정해요."),
                    new DialogBtn("닫기", BLUE, true, null)));
        }, "private-link").start();
    }

    private void runLocalBundle(final AppCatalog.LocalBundle lb) {
        new Thread(() -> {
            try {
                BundleLoader.BundleInfo info = lb.dirFile != null
                        ? bundleLoader.loadFromDir(lb.dirFile)
                        : bundleLoader.loadFromAitFile(lb.aitFile);
                runOnUiThread(() -> openBundle(info));
            } catch (Exception ex) {
                runOnUiThread(() -> toast("번들을 열지 못했어요: " + ex.getMessage()));
            }
        }, "console-run-bundle").start();
    }

    /** 버전을 열고 내장 자가 테스트 케이스를 돌려 결과를 다이얼로그로 낸다. */
    private void runLocalBundleWithTests(final AppCatalog.LocalBundle lb) {
        new Thread(() -> {
            try {
                BundleLoader.BundleInfo info = lb.dirFile != null
                        ? bundleLoader.loadFromDir(lb.dirFile)
                        : bundleLoader.loadFromAitFile(lb.aitFile);
                runOnUiThread(() -> openBundle(info));
                Thread.sleep(2000);
                JSONObject result = controlRunCases(null);
                JSONArray cases = result.optJSONArray("cases");
                StringBuilder b = new StringBuilder();
                int pass = 0;
                if (cases != null) {
                    for (int i = 0; i < cases.length(); i++) {
                        JSONObject c = cases.optJSONObject(i);
                        if (c == null) continue;
                        boolean ok = c.optBoolean("pass", false);
                        if (ok) pass++;
                        b.append(ok ? "통과 · " : "실패 · ")
                                .append(c.optString("id", ""))
                                .append("\n")
                                .append(c.optString("detail", ""))
                                .append("\n\n");
                    }
                }
                final String text = b.toString().trim();
                final int passCount = pass;
                final int total = cases != null ? cases.length() : 0;
                runOnUiThread(() -> styledDialog(
                        "테스트 결과 · " + passCount + "/" + total,
                        dialogMessage(text),
                        new DialogBtn("닫기", BLUE, true, null)));
            } catch (Exception ex) {
                runOnUiThread(() -> toast("테스트를 돌리지 못했어요: " + ex.getMessage()));
            }
        }, "console-run-tests").start();
    }

    private void testPush(final JSONObject app, final JSONObject item) {
        new Thread(() -> {
            try {
                JSONObject args = new JSONObject();
                args.put("workspaceId", consoleWorkspaceId);
                args.put("miniAppId", app.optLong("miniAppId", 0));
                args.put("deploymentId", item.optString("deploymentId", ""));
                String text = consoleText(consoleAuth.callConsoleTool(
                        "bundle_test_push", args));
                runOnUiThread(() -> styledDialog("테스트 푸시",
                        dialogMessage(text),
                        new DialogBtn("닫기", BLUE, true, null)));
            } catch (Exception e) {
                runOnUiThread(() -> toast("테스트 푸시 실패: " + e.getMessage()));
            }
        }, "console-test-push").start();
    }

    /**
     * 인가 시작: PKCE를 만들고 앱 내 브라우저(Custom Tab)로 인가 화면을 연다.
     * 리다이렉트는 루프백(제어 서버 /oauth/callback)이 기본이고, 프로필
     * consoleRedirectMode=scheme이면 앱 스킴 콜백을 쓴다.
     */
    private JSONObject startConsoleAuthFlow() throws Exception {
        String redirect = "scheme".equals(profile.consoleRedirectMode)
                ? ConsoleAuth.SCHEME_REDIRECT : ConsoleAuth.LOOPBACK_REDIRECT;
        String url;
        try {
            url = consoleAuth.beginAuth(redirect);
        } catch (Exception e) {
            telemetry.record("console_auth_start", false);
            throw e;
        }
        telemetry.record("console_auth_start", true);
        runOnUiThread(() -> openCustomTab(url));
        JSONObject o = new JSONObject();
        o.put("started", true);
        o.put("authorizeUrl", url);
        o.put("redirectUri", redirect);
        return o;
    }

    /** Custom Tabs 프로토콜을 라이브러리 없이 직접 쓴다 (provider 패키지 + SESSION extra). */
    private void openCustomTab(String url) {
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        try {
            Intent serviceIntent = new Intent("android.support.customtabs.action.CustomTabsService");
            java.util.List<android.content.pm.ResolveInfo> providers =
                    getPackageManager().queryIntentServices(serviceIntent, 0);
            if (providers != null && !providers.isEmpty()) {
                String pkg = providers.get(0).serviceInfo.packageName;
                view.setPackage(pkg);
                android.os.Bundle sessionBundle = new android.os.Bundle();
                sessionBundle.putBinder("android.support.customtabs.extra.SESSION",
                        new android.os.Binder());
                view.putExtras(sessionBundle);
                view.putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1);
            }
        } catch (Exception ignored) {
            // Custom Tab 제공자가 없으면 기본 브라우저로 연다.
        }
        try {
            startActivity(view);
        } catch (Exception e) {
            toast("브라우저를 열지 못했어요: " + e.getMessage());
        }
    }

    /** 루프백·스킴 콜백 공용 처리. 결과 HTML(루프백용)을 돌려준다. */
    private String handleOauthCallbackQuery(String query) {
        java.util.Map<String, String> params = new java.util.HashMap<>();
        if (query != null) {
            for (String kv : query.split("&")) {
                String[] p = kv.split("=", 2);
                if (p.length == 2) {
                    params.put(p[0], Uri.decode(p[1]));
                }
            }
        }
        try {
            consoleAuth.handleCallback(params.get("code"), params.get("state"),
                    params.get("error"));
            bridgeLog.add("host", "console-auth", "connected");
            runOnUiThread(() -> {
                refreshConsoleLine();
                homeConsoleFetchedAt = 0;
                if (screen == SCREEN_HOME) renderHomeConsoleSection();
                if (screen == SCREEN_CONSOLE && consoleTab == 0) renderConsoleApps();
                toast("토스 콘솔에 연결됐어요");
            });
            return "<!doctype html><html><head><meta charset=\"utf-8\"></head><body>"
                    + "<p>인가가 완료됐어요. 셸 앱으로 돌아가세요.</p></body></html>";
        } catch (Exception e) {
            bridgeLog.add("err", "console-auth", String.valueOf(e.getMessage()));
            runOnUiThread(() -> toast("콘솔 인가 실패: " + e.getMessage()));
            return "<!doctype html><html><head><meta charset=\"utf-8\"></head><body>"
                    + "<p>인가가 실패했어요: " + escapeHtml(String.valueOf(e.getMessage()))
                    + "</p></body></html>";
        }
    }

    // ------------------------------------------------- BootstrapProvider

    @Override
    public String bootstrapJs() {
        String appName = currentBundle != null ? currentBundle.appName : "";
        String deploymentId = currentBundle != null ? currentBundle.deploymentId : "local";
        String brandName = !profile.brandDisplayName.isEmpty()
                ? profile.brandDisplayName : appName;
        String brandColor = !profile.brandPrimaryColor.isEmpty()
                ? profile.brandPrimaryColor
                : (currentBundle != null && !currentBundle.primaryColor.isEmpty()
                ? currentBundle.primaryColor : "#0071e3");
        String schemeUri = "intoss-private://" + (appName.isEmpty() ? "shell" : appName);
        try {
            JSONObject globals = new JSONObject();
            globals.put("deploymentId", deploymentId);
            globals.put("brandDisplayName", brandName);
            globals.put("brandIcon", "");
            globals.put("brandPrimaryColor", brandColor);

            JSONObject c = new JSONObject();
            c.put("deploymentId", deploymentId);
            c.put("deviceId", profile.deviceId);
            c.put("groupId", profile.groupId);
            c.put("operationalEnvironment", "sandbox");
            c.put("tossAppVersion", profile.tossAppVersion);
            c.put("locale", profile.locale);
            c.put("platformOS", "android");
            c.put("schemeUri", schemeUri);
            c.put("isLoadFullScreenAdSupported", profile.adLoadSupported);
            c.put("isShowFullScreenAdSupported", profile.adShowSupported);
            c.put("isOpenPDFViewerSupported", true);
            c.put("isGetServerTimeSupported", true);
            c.put("isRequestReviewSupported", true);
            c.put("isFetchAlbumItemsSupported", true);
            c.put("isGetConsentedUserDataSupported", true);
            // getDeclaredAgeRange는 iOS 전용 API라 안드로이드 정직한 값은 false다.
            // 직접 호출 시 핸들러가 UNSUPPORTED_OS(계약 status 유니온)를 돌려준다.
            c.put("isGetDeclaredAgeRangeSupported", false);
            c.put("isGetCachedStatusAppsInTossAdmobSupported", true);
            c.put("isLoadAppsInTossAdmobSupported", true);
            c.put("isShowAppsInTossAdmobSupported", true);
            c.put("safeAreaInsets", safeAreaInsetsJson());
            c.put("initialURL", sessionInitialUrl);
            c.put("isRequestOneTimePurchaseSupported", true);
            c.put("isRequestTossPayPaysBillingSupported", true);
            c.put("appsInTossGlobals", globals);
            // 상대 경로 전제 규약: 앱이 읽고 싶으면 읽는 값이다. 프록시가
            // 켜져 있으면 상대 경로 호출은 셸이 apiProxyBase로 전달한다.
            String shellGlobals = "window.__SHELL_MOUNT_PATH__="
                    + JSONObject.quote("/" + server.mountPath() + "/") + ";\n"
                    + "window.__SHELL_API_PROXY_BASE__="
                    + JSONObject.quote(profile.apiProxyBase) + ";\n";
            return shellGlobals + "window.__appsInTossConstants=" + c.toString() + ";\n" + ADS_SHIM_JS
                    + "\n" + mockBridgeJs();
        } catch (Exception e) {
            return "/* bootstrap failed: " + e.getMessage() + " */";
        }
    }

    /** 모의 tossBridge 심 — android/assets/mock-toss-bridge.js.
     * 읽기에 실패하면 빈 문자열을 돌려줘 주입 없이 진행한다 (기존 거동).
     * 바이트→문자열 변환은 new String(bytes, UTF_8) 형태를 쓴다.
     * ByteArrayOutputStream.toString(Charset)은 API 33+ 전용이라
     * API 28 기기에서는 NoSuchMethodError로 죽는다. 이 메서드는
     * ea9f6dc에서 처음 들어올 때부터 이 안전한 형태였고, 별도 수정
     * 커밋은 없다 (추적: git log -S 'toString(StandardCharsets' 무결과). */
    private String mockBridgeJsCache;
    private String mockBridgeJs() {
        if (mockBridgeJsCache != null) return mockBridgeJsCache;
        String js = "";
        try (java.io.InputStream is = getAssets().open("mock-toss-bridge.js")) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            js = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            bridgeLog.add("err", "mock-bridge", "asset read failed: " + e.getMessage());
        }
        mockBridgeJsCache = js;
        return js;
    }

    @Override
    public String homeHtml() {
        String bundleLine = currentBundle != null
                ? ("<p>로드된 번들: <b>" + escapeHtml(currentBundle.appName) + "</b>"
                + " · deploymentId " + escapeHtml(currentBundle.deploymentId)
                + " · SDK " + escapeHtml(currentBundle.sdkVersion) + "</p>"
                + "<p><a href=\"/" + server.mountPath() + "/index.html\">번들 열기</a></p>")
                : "<p>로드된 번들이 없어요.</p>";
        return "<!doctype html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>미니앱 테스트 셸</title></head>"
                + "<body style=\"font-family:sans-serif;padding:20px;line-height:1.6\">"
                + "<h2>미니앱 테스트 셸</h2>"
                + bundleLine
                + "<p><a href=\"/__shell/probe.html\">환경 지문 프로브 열기</a></p>"
                + "</body></html>";
    }

    private static String escapeHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------- BridgeRouter.Host

    @Override
    public void emitToPage(String bridgeId, String eventName, String dataJson, boolean throwOccurred) {
        String js = "(function(){try{"
                + "var map=window.nativeEmitterMap||{};"
                + "var e=map[" + JSONObject.quote(bridgeId) + "]||window.nativeEmitter;"
                + "if(e&&typeof e.emit==='function'){e.emit(" + JSONObject.quote(eventName)
                + "," + (dataJson == null ? "null" : dataJson)
                + "," + (throwOccurred ? "true" : "false") + ");}"
                + "}catch(err){}})();";
        runOnUiThread(() -> webView.evaluateJavascript(js, null));
    }

    @Override
    public void showSharePanel(String message) {
        // 1-07 Share.share / 3-21 Viral.share: 흉내 패널 대신 안드로이드 시스템 공유
        // 시트(ACTION_SEND chooser)를 띄워 사용자가 고른 대상으로 실제 전송한다.
        // 공유 시트는 OS UI라 셸 UI를 따로 그리지 않는다.
        runOnUiThread(() -> {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, message == null ? "" : message);
            try {
                startActivity(Intent.createChooser(send, "공유하기"));
            } catch (Exception e) {
                toast("공유할 앱을 열지 못했어요: " + e.getMessage());
            }
        });
    }

    @Override
    public void showFakeAd(String adGroupId, Runnable onClosed) {
        runOnUiThread(() -> {
            if (fakeAdDialog != null && fakeAdDialog.isShowing()) return;
            TextView tv = new TextView(this);
            tv.setText("셸 목업 전면 광고\n\nadGroupId: " + adGroupId
                    + "\n(실송출이 아니에요. 잠시 뒤 자동으로 닫혀요)");
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(17);
            tv.setBackgroundColor(Color.rgb(24, 28, 36));
            AlertDialog.Builder b = new AlertDialog.Builder(this);
            b.setView(tv);
            b.setCancelable(true);
            fakeAdDialog = b.create();
            fakeAdDialog.setOnDismissListener(d -> onClosed.run());
            fakeAdDialog.show();
            if (fakeAdDialog.getWindow() != null) {
                fakeAdDialog.getWindow().setBackgroundDrawable(
                        new ColorDrawable(Color.TRANSPARENT));
                fakeAdDialog.getWindow().setLayout(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
            }
        });
    }

    @Override
    public void dismissFakeAd() {
        runOnUiThread(() -> {
            if (fakeAdDialog != null && fakeAdDialog.isShowing()) fakeAdDialog.dismiss();
        });
    }

    @Override
    public void closeMiniappView() {
        runOnUiThread(() -> {
            bridgeLog.add("host", "closeView", "미니앱 뷰를 닫고 셸 홈으로 돌아가요");
            loadHome();
            showScreen(SCREEN_HOME);
            toast("closeView — 셸 홈으로 돌아왔어요");
        });
    }

    @Override
    public void toast(String msg) {
        runOnUiThread(() -> {
            if (toastView == null) return;
            toastView.setText(msg);
            toastView.setVisibility(View.VISIBLE);
            toastView.bringToFront();
            uiHandler.removeCallbacksAndMessages(null);
            uiHandler.postDelayed(() -> toastView.setVisibility(View.GONE), 2200);
        });
    }

    // ------------------------------------------------- BridgeRouter.Host (2단계)

    @Override
    public void openExternalUrl(String url) {
        runOnUiThread(() -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                toast("URL을 열지 못했어요: " + e.getMessage());
            }
        });
    }

    @Override
    public void showMockPanel(String title, String body, Runnable onClose) {
        runOnUiThread(() -> {
            AlertDialog d = styledDialog(title, dialogMessage(body),
                    new DialogBtn("닫기", BLUE, true, null));
            if (onClose != null) d.setOnDismissListener(x -> onClose.run());
        });
    }

    /**
     * 2-15 PDF 뷰어: 받은 PDF 바이트를 네이티브 PdfRenderer로 보여준다.
     * 애플 문법 토큰으로 그린다 — 흰 표면, 헤어라인 구분선, 텍스트 버튼(파랑은 닫기·페이지 이동에만).
     * 닫기 버튼·뒤로 가기·바깥 dismiss 모두 닫힘으로 보고 onClosed를 정확히 한 번 부른다.
     * PDF를 열 수 없으면 onError를 부른다.
     */
    @Override
    public void openPdfViewer(byte[] pdfData, String fileName,
                              BridgeRouter.Host.PdfViewerCallback cb) {
        runOnUiThread(() -> {
            final boolean[] done = {false};
            Runnable finishClosed = () -> {
                if (done[0]) return;
                done[0] = true;
                closePdfViewer();
                cb.onClosed();
            };
            Runnable finishError = () -> {
                if (done[0]) return;
                done[0] = true;
                closePdfViewer();
                cb.onError("openPDFViewer: PDF를 열 수 없어요");
            };
            if (pdfDialog != null && pdfDialog.isShowing()) pdfDialog.dismiss();
            closePdfViewer();
            try {
                File dir = new File(getCacheDir(), "pdf-viewer");
                if (!dir.exists()) dir.mkdirs();
                String safeName = (fileName == null || fileName.isEmpty())
                        ? "document.pdf" : fileName.replaceAll("[\\\\/:*?\"<>|]", "_");
                pdfTempFile = new File(dir, safeName);
                try (FileOutputStream fos = new FileOutputStream(pdfTempFile)) {
                    fos.write(pdfData);
                }
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(
                        pdfTempFile, ParcelFileDescriptor.MODE_READ_ONLY);
                try {
                    pdfRenderer = new PdfRenderer(pfd);
                } catch (Exception e) {
                    try { pfd.close(); } catch (Exception ignored) {}
                    throw e;
                }
                if (pdfRenderer.getPageCount() <= 0) {
                    throw new java.io.IOException("empty pdf");
                }
            } catch (Exception e) {
                toast("PDF를 열 수 없어요");
                finishError.run();
                return;
            }
            pdfPageIndex = 0;
            String title = (fileName == null || fileName.isEmpty()) ? "document.pdf" : fileName;

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(Color.WHITE);

            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(dp(20), dp(6), dp(8), dp(6));
            TextView nameView = new TextView(this);
            nameView.setText(title);
            nameView.setTextSize(17);
            nameView.setTextColor(INK);
            nameView.setTypeface(Typeface.DEFAULT_BOLD);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            header.addView(nameView, nameLp);
            TextView closeBtn = textBtn("닫기", 17, BLUE, v -> finishClosed.run());
            closeBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
            header.addView(closeBtn);
            root.addView(header);
            root.addView(hairline(CARD_HAIR));

            ImageView pageView = new ImageView(this);
            pageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            pageView.setBackgroundColor(BG);
            ScrollView scroll = new ScrollView(this);
            scroll.setBackgroundColor(BG);
            scroll.addView(pageView, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            root.addView(scroll, scrollLp);

            root.addView(hairline(CARD_HAIR));
            LinearLayout footer = new LinearLayout(this);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.setPadding(dp(8), dp(2), dp(8), dp(2));
            final Runnable[] syncFooterRef = new Runnable[1];
            Runnable syncAfterRender = () -> {
                if (syncFooterRef[0] != null) syncFooterRef[0].run();
            };
            TextView prevBtn = textBtn("‹ 이전", 16, BLUE, v -> {
                if (pdfPageIndex > 0) {
                    renderPdfPage(pdfPageIndex - 1, pageView, syncAfterRender);
                }
            });
            prevBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
            TextView pageLabel = new TextView(this);
            pageLabel.setTextSize(15);
            pageLabel.setTextColor(GRAY);
            pageLabel.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            TextView nextBtn = textBtn("다음 ›", 16, BLUE, v -> {
                if (pdfRenderer != null && pdfPageIndex < pdfRenderer.getPageCount() - 1) {
                    renderPdfPage(pdfPageIndex + 1, pageView, syncAfterRender);
                }
            });
            nextBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
            footer.addView(prevBtn);
            footer.addView(pageLabel, labelLp);
            footer.addView(nextBtn);
            root.addView(footer);

            Runnable syncFooter = () -> {
                int total = pdfRenderer != null ? pdfRenderer.getPageCount() : 0;
                pageLabel.setText((pdfPageIndex + 1) + " / " + total);
                prevBtn.setTextColor(pdfPageIndex > 0 ? BLUE : GRAY);
                nextBtn.setTextColor(pdfRenderer != null
                        && pdfPageIndex < total - 1 ? BLUE : GRAY);
            };
            syncFooterRef[0] = syncFooter;

            Dialog d = new Dialog(this);
            d.setContentView(root);
            d.setCancelable(true);
            d.setOnDismissListener(x -> finishClosed.run());
            pdfDialog = d;
            d.show();
            if (d.getWindow() != null) {
                d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.WHITE));
                d.getWindow().setLayout(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
            }
            renderPdfPage(0, pageView, syncFooter);
            syncFooter.run();
        });
    }

    /** PDF 뷰어 자원 정리. 다이얼로그를 닫을 때와 열기 실패 때 함께 쓴다. */
    private void closePdfViewer() {
        if (pdfDialog != null) {
            Dialog d = pdfDialog;
            pdfDialog = null;
            try { d.dismiss(); } catch (Exception ignored) {}
        }
        if (pdfPage != null) {
            try { pdfPage.close(); } catch (Exception ignored) {}
            pdfPage = null;
        }
        if (pdfRenderer != null) {
            try { pdfRenderer.close(); } catch (Exception ignored) {}
            pdfRenderer = null;
        }
        if (pdfBitmap != null) {
            pdfBitmap.recycle();
            pdfBitmap = null;
        }
        if (pdfTempFile != null) {
            try { pdfTempFile.delete(); } catch (Exception ignored) {}
            pdfTempFile = null;
        }
    }

    /** PDF 페이지를 화면 너비에 맞춰 렌더링한다. 무거운 렌더링은 워커 스레드에서 한다. */
    private void renderPdfPage(int index, ImageView pageView, Runnable onDone) {
        if (pdfRenderer == null) return;
        final int target = index;
        new Thread(() -> {
            Bitmap bmp = null;
            int count = 0;
            try {
                PdfRenderer.Page page;
                synchronized (MainActivity.this) {
                    if (pdfRenderer == null) return;
                    count = pdfRenderer.getPageCount();
                    if (target < 0 || target >= count) return;
                    if (pdfPage != null) {
                        try { pdfPage.close(); } catch (Exception ignored) {}
                    }
                    page = pdfRenderer.openPage(target);
                    pdfPage = page;
                }
                int widthPx = getResources().getDisplayMetrics().widthPixels;
                int targetW = Math.max(320, widthPx - dp(24));
                float scale = (float) targetW / page.getWidth();
                int h = Math.round(page.getHeight() * scale);
                if (h > 4096) {
                    scale = 4096f / page.getHeight();
                    h = 4096;
                }
                int w = Math.round(page.getWidth() * scale);
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            } catch (Exception e) {
                bmp = null;
            }
            final Bitmap out = bmp;
            final int total = count;
            runOnUiThread(() -> {
                if (pdfRenderer == null) {
                    if (out != null) out.recycle();
                    return;
                }
                if (out != null) {
                    if (pdfBitmap != null) pdfBitmap.recycle();
                    pdfBitmap = out;
                    pdfPageIndex = target;
                    pageView.setImageBitmap(out);
                }
                if (onDone != null) onDone.run();
            });
        }, "shell-pdf-render").start();
    }

    @Override
    public void pickAlbumItems(boolean allowVideo, BridgeRouter.AlbumPickCallback cb) {
        runOnUiThread(() -> {
            albumPickCallback = cb;
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType(allowVideo ? "*/*" : "image/*");
            if (allowVideo) {
                pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            }
            pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(pick, REQ_ALBUM);
            } catch (Exception e) {
                albumPickCallback = null;
                cb.onCancelled();
            }
        });
    }

    @Override
    public void pickContacts(BridgeRouter.ContactsPickCallback cb) {
        // 3-19: 시스템 연락처 피커. READ_CONTACTS 권한 없이 선택만 받고,
        // 연락처 내용은 읽지 않는다 (개수만 콜백).
        runOnUiThread(() -> {
            contactsPickCallback = cb;
            Intent pick = new Intent(Intent.ACTION_PICK,
                    android.provider.ContactsContract.Contacts.CONTENT_URI);
            pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(pick, REQ_CONTACTS);
            } catch (Exception e) {
                contactsPickCallback = null;
                cb.onCancelled();
            }
        });
    }

    @Override
    public void captureCamera(BridgeRouter.CameraCallback cb) {
        runOnUiThread(() -> {
            try {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                        "shell-camera-" + System.currentTimeMillis() + ".jpg");
                v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cameraOutputUri = getContentResolver().insert(
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (cameraOutputUri == null) {
                    cb.onCancelled();
                    return;
                }
                cameraCallback = cb;
                Intent shot = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                shot.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, cameraOutputUri);
                startActivityForResult(shot, REQ_CAMERA);
            } catch (Exception e) {
                cameraCallback = null;
                cb.onCancelled();
            }
        });
    }

    @Override
    public void requestRuntimePermissions(String[] perms, Runnable onDone) {
        runOnUiThread(() -> {
            permCallback = onDone;
            requestPermissions(perms, REQ_PERM);
        });
    }

    @Override
    public void requestSinglePermission(String perm,
                                        BridgeRouter.PermissionResultCallback cb) {
        // 3-24: 단일 권한 요청 + 결과 콜백. OS가 다이얼로그 없이 즉시 거부해도
        // onRequestPermissionsResult가 오므로 결과는 항상 콜백으로 돌아간다.
        runOnUiThread(() -> {
            if (cb != null) notifPermCallbacks.add(cb);
            requestPermissions(new String[]{perm}, REQ_NOTIF);
        });
    }

    @Override
    public void requestInAppReview(Runnable onDone) {
        // 3-23: Play Core 인앱 리뷰 실 플로우. 계약은 () => Promise<void>라
        // 다이얼로그 표시·실패 무관하게 onDone을 반드시 부른다. 셸은 사이드로드
        // 설치라 Play가 플로우를 거부할 수 있고, 그 사유는 브릿지 로그에 남긴다.
        runOnUiThread(() -> {
            Runnable done = () -> { if (onDone != null) onDone.run(); };
            try {
                ReviewManager manager = ReviewManagerFactory.create(this);
                manager.requestReviewFlow().addOnCompleteListener(reqTask -> {
                    if (!reqTask.isSuccessful() || reqTask.getResult() == null) {
                        bridgeLog.add("host", "review-flow-failed",
                                describeReviewError(reqTask.getException()));
                        done.run();
                        return;
                    }
                    ReviewInfo info = reqTask.getResult();
                    bridgeLog.add("host", "review-flow-ok", "launching review flow");
                    manager.launchReviewFlow(this, info)
                            .addOnCompleteListener(launchTask -> {
                                bridgeLog.add("host", "review-launched",
                                        launchTask.isSuccessful() ? "completed"
                                                : "failed: "
                                                + describeReviewError(
                                                        launchTask.getException()));
                                done.run();
                            });
                });
            } catch (Exception e) {
                bridgeLog.add("host", "review-error", String.valueOf(e));
                done.run();
            }
        });
    }

    /** ReviewException이면 에러 코드를 함께 적고, 아니면 예외 문자열을 돌려준다. */
    private static String describeReviewError(Exception e) {
        if (e == null) return "no result";
        if (e instanceof ReviewException) {
            return "ReviewException code=" + ((ReviewException) e).getErrorCode()
                    + " " + String.valueOf(e.getMessage());
        }
        return String.valueOf(e);
    }

    @Override
    public void openAppSettings() {
        runOnUiThread(() -> {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    public void applyNavOptions(JSONObject options) {
        runOnUiThread(() -> {
            if (options.has("withBackButton") && runBackBtn != null) {
                runBackBtn.setVisibility(options.optBoolean("withBackButton", true)
                        ? View.VISIBLE : View.GONE);
            }
            if (options.has("withTitle") && runTitle != null) {
                runTitle.setVisibility(options.optBoolean("withTitle", true)
                        ? View.VISIBLE : View.GONE);
            }
            // 배경색·테마는 상단 바 컨테이너에 반영한다.
            View bar = runTitle != null ? (View) runTitle.getParent() : null;
            if (bar != null && options.has("backgroundColor")
                    && !options.isNull("backgroundColor")) {
                try {
                    bar.setBackgroundColor(Color.parseColor(
                            options.optString("backgroundColor", "#FFFFFF")));
                } catch (Exception ignored) {
                }
            }
        });
    }

    @Override
    public void setAccessoryButton(String id, String title) {
        runOnUiThread(() -> {
            if (accessoryBtn == null) return;
            if (id == null) {
                accessoryId = "";
                accessoryBtn.setVisibility(View.GONE);
            } else {
                accessoryId = id;
                accessoryBtn.setText(title != null && !title.isEmpty() ? title : id);
                accessoryBtn.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    public void setAwake(boolean enabled) {
        runOnUiThread(() -> {
            if (enabled) {
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });
    }

    @Override
    public void setSecure(boolean enabled) {
        runOnUiThread(() -> {
            if (enabled) {
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            } else {
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            }
        });
    }

    @Override
    public void setOrientation(String orientation) {
        runOnUiThread(() -> {
            if ("landscape".equals(orientation)) {
                setRequestedOrientation(
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            } else if ("portrait".equals(orientation)) {
                setRequestedOrientation(
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            }
        });
    }

    @Override
    public void evaluatePageJs(String js) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
        });
    }

    @Override
    public JSONObject safeAreaInsetsJson() {
        // 2-09: API 30+에서는 WindowInsets(systemBars+displayCutout) 실측값(dp).
        // 인셋을 아직 못 받았거나 API 26-29면 리소스 디멘션 근사로 폴백한다.
        JSONObject o = new JSONObject();
        try {
            float d = getResources().getDisplayMetrics().density;
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsets insets = lastWindowInsets;
                if (insets == null && getWindow() != null
                        && getWindow().getDecorView() != null) {
                    insets = getWindow().getDecorView().getRootWindowInsets();
                }
                if (insets != null) {
                    android.graphics.Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars()
                                    | WindowInsets.Type.displayCutout());
                    o.put("top", Math.round(bars.top / d));
                    o.put("left", Math.round(bars.left / d));
                    o.put("right", Math.round(bars.right / d));
                    o.put("bottom", Math.round(bars.bottom / d));
                    return o;
                }
            }
            int statusId = getResources().getIdentifier("status_bar_height", "dimen", "android");
            int navId = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            int top = statusId > 0 ? Math.round(getResources().getDimensionPixelSize(statusId) / d) : 0;
            int bottom = navId > 0 ? Math.round(getResources().getDimensionPixelSize(navId) / d) : 0;
            o.put("top", top);
            o.put("left", 0);
            o.put("right", 0);
            o.put("bottom", bottom);
        } catch (Exception ignored) {
        }
        return o;
    }

    // ------------------------------------------------- 제어면 핸들러 (MCP·REST 공용)

    /** 프로필 패치 — 광고 목업 필드만 받는다 (제어 토큰·콘솔 인가 등 다른
     * 필드는 이 도구로 바꾸지 않는다). 허용 집합 밖 값은 전체를 거부한다.
     * 다음 번들 로드부터 반영되고, 광고 결과는 구독 시점에 읽어
     * 이미 뜬 번들에도 다음 구독부터 적용된다. */
    private JSONObject applyProfilePatch(JSONObject patch) throws Exception {
        if (patch == null) throw new Exception("set_profile: patch is required");
        String loadOutcome = patch.has("adLoadOutcome")
                ? patch.optString("adLoadOutcome", "") : null;
        String showOutcome = patch.has("adShowOutcome")
                ? patch.optString("adShowOutcome", "") : null;
        if (loadOutcome != null && !"loaded".equals(loadOutcome)
                && !"failed".equals(loadOutcome) && !"1005".equals(loadOutcome)) {
            throw new Exception("set_profile: adLoadOutcome must be loaded|failed|1005");
        }
        if (showOutcome != null && !"shown".equals(showOutcome)
                && !"failed".equals(showOutcome) && !"1005".equals(showOutcome)) {
            throw new Exception("set_profile: adShowOutcome must be shown|failed|1005");
        }
        if (loadOutcome != null) profile.adLoadOutcome = loadOutcome;
        if (showOutcome != null) profile.adShowOutcome = showOutcome;
        if (patch.has("adLoadSupported")) {
            profile.adLoadSupported = patch.optBoolean("adLoadSupported", true);
        }
        if (patch.has("adShowSupported")) {
            profile.adShowSupported = patch.optBoolean("adShowSupported", true);
        }
        if (patch.has("adLoadDelayMs")) {
            profile.adLoadDelayMs = Math.max(0, patch.optLong("adLoadDelayMs", 600));
        }
        if (patch.has("adShowDurationMs")) {
            profile.adShowDurationMs = Math.max(0, patch.optLong("adShowDurationMs", 1500));
        }
        if (patch.has("adReward")) profile.adReward = patch.optBoolean("adReward", true);
        if (patch.has("rankingServerUrl")) {
            profile.rankingServerUrl = patch.optString("rankingServerUrl", "");
        }
        if (patch.has("rankingAppSignature")) {
            profile.rankingAppSignature = patch.optString("rankingAppSignature", "");
        }
        if (patch.has("apiProxyBase")) {
            String base = patch.optString("apiProxyBase", "").trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            if (!base.isEmpty() && !base.startsWith("http://") && !base.startsWith("https://")) {
                throw new Exception("set_profile: apiProxyBase must be an http(s) URL or empty");
            }
            profile.apiProxyBase = base;
            server.setApiProxyBase(base);
        }
        profile.save();
        JSONObject o = new JSONObject();
        o.put("adLoadOutcome", profile.adLoadOutcome);
        o.put("adShowOutcome", profile.adShowOutcome);
        o.put("adLoadSupported", profile.adLoadSupported);
        o.put("adShowSupported", profile.adShowSupported);
        o.put("adLoadDelayMs", profile.adLoadDelayMs);
        o.put("adShowDurationMs", profile.adShowDurationMs);
        o.put("adReward", profile.adReward);
        o.put("rankingServerUrl", profile.rankingServerUrl);
        o.put("rankingAppSignatureSet", !profile.rankingAppSignature.isEmpty());
        o.put("apiProxyBase", profile.apiProxyBase);
        return o;
    }

    private JSONObject controlStatus() throws Exception {
        JSONObject o = new JSONObject();
        o.put("app", currentBundle != null ? currentBundle.appName : "");
        o.put("deploymentId", currentBundle != null ? currentBundle.deploymentId : "");
        o.put("sdkVersion", currentBundle != null ? currentBundle.sdkVersion : "");
        o.put("bundleLoaded", currentBundle != null);
        o.put("bundleMtimeMs", currentBundle != null ? currentBundle.bundleMtimeMs : 0);
        o.put("mountPath", "/" + server.mountPath() + "/");
        o.put("apiProxyBase", profile.apiProxyBase);
        int calls = 0;
        for (String line : bridgeLog.snapshot()) {
            if (line.contains("\"dir\":\"in\"")) calls++;
        }
        o.put("bridgeCalls", calls);
        o.put("serverPort", serverPort);
        o.put("controlPort", ControlServer.PORT);
        return o;
    }

    private JSONObject controlPushBundle(byte[] bytes, String fileName) throws Exception {
        try {
            JSONObject r = controlPushBundleInner(bytes, fileName);
            telemetry.record("bundle_push", true);
            return r;
        } catch (Exception e) {
            telemetry.record("bundle_push", false);
            throw e;
        }
    }

    /** UI 스레드에서 번들을 열고 결과를 기다린다 (제어 서버 스레드에서 호출됨). */
    private JSONObject controlPushBundleInner(byte[] bytes, String fileName) throws Exception {
        File incoming = new File(getFilesDir(), "bundles/pushed.ait");
        if (incoming.getParentFile() != null) incoming.getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(incoming)) {
            fos.write(bytes);
        }
        final BundleLoader.BundleInfo[] result = new BundleLoader.BundleInfo[1];
        final Exception[] failure = new Exception[1];
        CountDownLatch latch = new CountDownLatch(1);
        runOnUiThread(() -> {
            try {
                BundleLoader.BundleInfo info = bundleLoader.loadFromAitFile(incoming);
                openBundle(info);
                result[0] = info;
            } catch (Exception e) {
                failure[0] = e;
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(30, TimeUnit.SECONDS)) throw new Exception("bundle load timeout");
        if (failure[0] != null) throw failure[0];
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("appName", result[0].appName);
        o.put("deploymentId", result[0].deploymentId);
        o.put("sdkVersion", result[0].sdkVersion);
        o.put("bundleMtimeMs", result[0].bundleMtimeMs);
        return o;
    }

    private JSONObject controlRunBundle(String path) throws Exception {
        final Exception[] failure = new Exception[1];
        CountDownLatch latch = new CountDownLatch(1);
        runOnUiThread(() -> {
            try {
                if (path != null && !path.isEmpty()) {
                    openBundle(bundleLoader.loadFromAitFile(new File(path)));
                } else {
                    File root = bundleLoader.lastBundleRoot();
                    if (root == null) throw new Exception("no bundle loaded yet");
                    openBundle(bundleLoader.loadFromDir(root));
                }
            } catch (Exception e) {
                failure[0] = e;
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(30, TimeUnit.SECONDS)) {
            telemetry.record("bundle_run", false);
            throw new Exception("bundle run timeout");
        }
        if (failure[0] != null) {
            telemetry.record("bundle_run", false);
            throw failure[0];
        }
        JSONObject o = new JSONObject();
        o.put("ok", true);
        return o;
    }

    /** 콜드 상태 검증용: WebView 캐시·스토리지·쿠키를 비운다. */
    private JSONObject controlClearWebData() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        runOnUiThread(() -> {
            try {
                if (webView != null) {
                    webView.clearCache(true);
                    webView.clearHistory();
                    webView.clearFormData();
                }
                WebStorage.getInstance().deleteAllData();
                CookieManager cm = CookieManager.getInstance();
                cm.removeAllCookies(null);
                cm.flush();
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(10, TimeUnit.SECONDS)) throw new Exception("clear web data timeout");
        bridgeLog.add("host", "clear-web-data", "");
        JSONObject o = new JSONObject();
        o.put("ok", true);
        return o;
    }

    private JSONObject controlProbeDump() throws Exception {
        telemetry.record("probe_dump", true);
        return probeDumpRaw();
    }

    private JSONObject probeDumpRaw() throws Exception {
        JSONObject o = new JSONObject();
        o.put("model", Build.MODEL);
        o.put("manufacturer", Build.MANUFACTURER);
        o.put("androidVersion", Build.VERSION.RELEASE);
        o.put("sdkInt", Build.VERSION.SDK_INT);
        android.content.pm.PackageInfo wv = null;
        try {
            wv = WebView.getCurrentWebViewPackage();
        } catch (Exception ignored) {
        }
        o.put("webViewPackage", wv != null ? wv.packageName : "");
        o.put("webViewVersion", wv != null ? wv.versionName : "");
        o.put("userAgent", cachedUserAgent);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        o.put("screenWidthPx", dm.widthPixels);
        o.put("screenHeightPx", dm.heightPixels);
        o.put("density", dm.density);
        o.put("safeAreaInsets", safeAreaInsetsJson());
        o.put("locale", profile.locale);
        o.put("tossAppVersion", profile.tossAppVersion);
        return o;
    }

    private JSONObject controlRunCases(JSONArray caseIds) throws Exception {
        List<String> ids = new ArrayList<>();
        if (caseIds != null && caseIds.length() > 0) {
            for (int i = 0; i < caseIds.length(); i++) ids.add(caseIds.optString(i, ""));
        } else {
            ids.add("probe");
            ids.add("storage-roundtrip");
            ids.add("clipboard-roundtrip");
            ids.add("network-status");
            ids.add("constants-declared-age");
            ids.add("safe-area-insets");
            ids.add("leaderboard-local");
            ids.add("track-viral-record");
        }
        JSONArray cases = new JSONArray();
        DeviceBridge device = router.device();
        for (String id : ids) {
            JSONObject c = new JSONObject();
            c.put("id", id);
            try {
                switch (id) {
                    case "probe": {
                        JSONObject dump = probeDumpRaw();
                        boolean ok = !dump.optString("webViewVersion", "").isEmpty();
                        c.put("pass", ok);
                        c.put("detail", "webView " + dump.optString("webViewVersion", "?")
                                + " / Android " + dump.optString("androidVersion", "?"));
                        break;
                    }
                    case "storage-roundtrip": {
                        String key = "__shell_selftest__";
                        device.storageSet(key, "roundtrip");
                        String back = device.storageGet(key);
                        device.storageRemove(key);
                        c.put("pass", "roundtrip".equals(back));
                        c.put("detail", "set/get/remove " + (back == null ? "null" : back));
                        break;
                    }
                    case "clipboard-roundtrip": {
                        device.clipboardSet("shell-selftest");
                        String back = device.clipboardGet();
                        c.put("pass", "shell-selftest".equals(back));
                        c.put("detail", "clipboard readback " + (back == null ? "null" : back));
                        break;
                    }
                    case "network-status": {
                        String s = device.networkStatus();
                        boolean inUnion = "OFFLINE".equals(s) || "WIFI".equals(s)
                                || "2G".equals(s) || "3G".equals(s) || "4G".equals(s)
                                || "5G".equals(s) || "WWAN".equals(s)
                                || "UNKNOWN".equals(s);
                        c.put("pass", inUnion);
                        c.put("detail", s);
                        break;
                    }
                    case "constants-declared-age": {
                        // A1: iOS 전용 API 지원 상수는 안드로이드에서 false가 정답.
                        String js = bootstrapJs();
                        boolean ok = js.contains(
                                "\"isGetDeclaredAgeRangeSupported\":false");
                        c.put("pass", ok);
                        c.put("detail", ok ? "isGetDeclaredAgeRangeSupported=false"
                                : "constant is not false");
                        break;
                    }
                    case "safe-area-insets": {
                        JSONObject insets = safeAreaInsetsJson();
                        boolean ok = insets.has("top") && insets.has("left")
                                && insets.has("right") && insets.has("bottom")
                                && insets.optInt("top", -1) >= 0
                                && insets.optInt("left", -1) >= 0
                                && insets.optInt("right", -1) >= 0
                                && insets.optInt("bottom", -1) >= 0;
                        c.put("pass", ok);
                        c.put("detail", insets.toString()
                                + (Build.VERSION.SDK_INT >= 30
                                        ? " (WindowInsets)" : " (resource fallback)"));
                        break;
                    }
                    case "leaderboard-local": {
                        // 3-30: 로컬 최고기록 저장 + 파싱 불가 상태코드.
                        // 자가 테스트는 실기록을 스냅샷·복원해 오염시키지 않는다.
                        double bestBefore = router.leaderboardBest();
                        int countBefore = router.leaderboardSubmitCount();
                        JSONObject st = router.leaderboardSelfTest();
                        double bestDuring = Double.longBitsToDouble(
                                st.optLong("bestDuringBits",
                                        Double.doubleToRawLongBits(Double.NaN)));
                        double bestAfter = router.leaderboardBest();
                        int countAfter = router.leaderboardSubmitCount();
                        boolean restored = Double.doubleToRawLongBits(bestBefore)
                                == Double.doubleToRawLongBits(bestAfter)
                                && countBefore == countAfter;
                        boolean ok = "SUCCESS".equals(st.optString("okStatus"))
                                && "UNPARSABLE_SCORE".equals(st.optString("badStatus"))
                                && !Double.isNaN(bestDuring) && bestDuring >= 12345
                                && restored;
                        c.put("pass", ok);
                        c.put("detail", "submit=" + st.optString("okStatus")
                                + " bad=" + st.optString("badStatus")
                                + " bestDuring=" + BridgeRouter.formatScore(bestDuring)
                                + " restored=" + restored
                                + " best=" + (Double.isNaN(bestAfter) ? "none"
                                        : BridgeRouter.formatScore(bestAfter)));
                        break;
                    }
                    case "track-viral-record": {
                        // 3-22: trackViral이 eventLog 스토어에 기록되는지.
                        JSONObject arg = new JSONObject();
                        arg.put("eventName", "__shell_selftest__");
                        router.recordTrackViral(arg);
                        JSONArray recs = router.eventLogSnapshot("trackViral");
                        boolean found = false;
                        for (int i = 0; i < recs.length(); i++) {
                            JSONObject params = recs.getJSONObject(i)
                                    .optJSONObject("params");
                            if (params != null && "__shell_selftest__".equals(
                                    params.optString("eventName", ""))) {
                                found = true;
                            }
                        }
                        c.put("pass", found);
                        c.put("detail", "trackViral records=" + recs.length());
                        break;
                    }
                    default:
                        c.put("pass", false);
                        c.put("detail", "unknown case id");
                        break;
                }
            } catch (Exception e) {
                c.put("pass", false);
                c.put("detail", String.valueOf(e.getMessage()));
            }
            cases.put(c);
        }
        boolean allPass = true;
        for (int i = 0; i < cases.length(); i++) {
            if (!cases.getJSONObject(i).optBoolean("pass", false)) allPass = false;
        }
        telemetry.record("test_cases", allPass);
        JSONObject o = new JSONObject();
        o.put("cases", cases);
        return o;
    }

    // ------------------------------------------------------------- 기기 키

    @Override
    public void onBackPressed() {
        if (screen == SCREEN_CONSOLE) {
            if (consoleCurrentApp != null) {
                renderConsoleApps();
            } else {
                showScreen(SCREEN_HOME);
            }
            return;
        }
        if (screen == SCREEN_DETAIL) {
            showScreen(SCREEN_HOME);
            return;
        }
        if (screen == SCREEN_RUN) {
            if (router != null && router.fireBackEvent()) return;
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
                return;
            }
            showScreen(SCREEN_HOME);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (router != null) router.fireHomeEvent();
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        if (controlServer != null) controlServer.stop();
        super.onDestroy();
    }

    /** __appsInToss.ads 목업 — 호스트 표면 H4. 계약은 실제 토스 앱 실측 형태. */
    private static final String ADS_SHIM_JS = """
            window.__appsInToss = (function () {
              var slots = {};
              var seq = 0;
              function log(method, detail) {
                try {
                  window.ReactNativeWebView.postMessage(JSON.stringify({
                    type: "shell-ads", body: { method: method, detail: detail }
                  }));
                } catch (e) {}
              }
              function fire(opts, name, payload) {
                var cbs = (opts && opts.callbacks) || {};
                var fn = cbs[name] || (opts && opts[name]);
                if (typeof fn === "function") { try { fn(payload); } catch (e) {} }
              }
              var ads = {
                initialize: function (opts) {
                  log("ads.initialize", { sdkVersion: opts && opts.sdkVersion });
                  setTimeout(function () { fire(opts, "onInitialized", {}); }, 30);
                },
                attachBanner: function (adGroupId, el, opts) {
                  var slotId = "shell-slot-" + (++seq);
                  log("ads.attachBanner", { adGroupId: adGroupId, slotId: slotId });
                  var box = document.createElement("div");
                  box.setAttribute("data-shell-ad-slot", slotId);
                  box.style.cssText = "display:flex;align-items:center;justify-content:center;"
                    + "width:100%;height:50px;background:#eef3fb;color:#3366aa;"
                    + "font-size:12px;border:1px dashed #99b3dd;box-sizing:border-box;";
                  box.textContent = "셸 목업 배너 · " + adGroupId;
                  if (el && el.appendChild) el.appendChild(box);
                  slots[slotId] = box;
                  setTimeout(function () {
                    fire(opts, "onAdRendered", { slotId: slotId, adGroupId: adGroupId });
                  }, 30);
                  return { slotId: slotId, destroy: function () { ads.destroy(slotId); } };
                },
                attach: function (adGroupId, el, opts) {
                  return ads.attachBanner(adGroupId, el, opts || {});
                },
                destroy: function (slotId) {
                  log("ads.destroy", { slotId: slotId });
                  var box = slots[slotId];
                  if (box && box.parentNode) box.parentNode.removeChild(box);
                  delete slots[slotId];
                },
                destroyAll: function () {
                  log("ads.destroyAll", {});
                  Object.keys(slots).forEach(function (k) { ads.destroy(k); });
                }
              };
              ads.initialize.isSupported = function () { return true; };
              return { ads: ads };
            })();
            """;
}
