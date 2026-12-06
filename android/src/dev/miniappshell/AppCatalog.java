package dev.miniappshell;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Environment;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 홈 타일의 앱 카탈로그 — 단축어 문법 정본 §5 (자동화 규칙) 적용.
 * 타일 아이콘과 색은 사용자가 고르지 않는다: 아이콘은 오직 번들 자체에서만
 * 뽑는다(.ait 안 sources/icon*.png, 풀린 번들이면 sources 폴더의 icon*.png).
 * 번들이 바뀌면 아이콘도 그 빌드의 것으로 따라 바뀌고, 새 번들에 아이콘이
 * 없으면 이전 번들의 아이콘도 남지 않는다. 번들이 없거나 번들 안에 아이콘이
 * 없으면 아이콘을 표시하지 않고 중립 플레이스홀더(첫 글자 타일)를 쓰며,
 * 타일 색은 brand 색 → appName 해시 파스텔 순으로 정한다.
 * 앱 외부에서 따로 등록한 아이콘(콘솔 로고 복사본 등)은 어떤 경우에도
 * 쓰지 않는다.
 *
 * 번들 발견 경로 2곳:
 * - 내부 저장소 files/bundles/<deploymentId>/ (한 번이라도 연 번들)
 * - 외부 /sdcard/miniapp-shell/*.ait (adb로 넣어 둔 번들)
 * - 앱 전용 외부 files/bundles/*.ait (Android 11+ 스코프드 스토리지 대응)
 * 같은 앱의 번들이 여럿이면 가장 최근 것을 쓴다.
 */
public class AppCatalog {

    public static class Entry {
        public final String appName;
        public final String displayName;
        public File aitFile;   // .ait 파일로 발견된 경우
        public File dirFile;   // 풀린 디렉토리로 발견된 경우
        public String deploymentId = "";
        public String sdkVersion = "";
        public String brandColor = "";
        public Bitmap icon;
        public int gradTop;
        public int gradBottom;
        public boolean darkText;

        Entry(String appName, String displayName) {
            this.appName = appName;
            this.displayName = displayName;
        }

        public boolean hasBundle() {
            return aitFile != null || dirFile != null;
        }
    }

    // 표시 이름은 소스에 박지 않는다. 번들 config에는 appName만 있어
    // 기본 표시 이름은 appName 그대로다. 기기 로컬 files/display-names.json
    // ({"appName": "표시 이름"})이 있으면 그것이 우선한다 — 이 파일은
    // 앱 저장소에만 있고 소스·공개 저장소에는 들어가지 않는다.
    private static final java.util.Map<String, String> NAME_OVERRIDES =
            new java.util.HashMap<>();

    private static void loadNameOverrides(Context ctx) {
        NAME_OVERRIDES.clear();
        File f = new File(ctx.getFilesDir(), "display-names.json");
        if (!f.exists()) {
            File ext = ctx.getExternalFilesDir(null);
            if (ext != null) f = new File(ext, "display-names.json");
        }
        if (!f.exists()) return;
        try {
            JSONObject o = new JSONObject(new String(BundleLoader.readAll(f), "UTF-8"));
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, "");
                if (!v.isEmpty()) NAME_OVERRIDES.put(k, v);
            }
        } catch (Exception ignored) {
        }
    }

    /** appName → 표시 이름. 로컬 오버라이드가 없으면 appName 그대로. */
    public static String displayNameOf(String appName) {
        String v = NAME_OVERRIDES.get(appName);
        return v != null ? v : appName;
    }

    /**
     * 타일은 발견된 번들에서만 생긴다. 번들이 없으면 타일도 없다 —
     * 특정 앱 목록을 기본값으로 심지 않는다.
     */
    public static List<Entry> scan(Context ctx) {
        loadNameOverrides(ctx);
        java.util.Map<String, Entry> byApp = new java.util.LinkedHashMap<>();
        collectFromInternal(ctx, byApp);
        collectFromExternal(ctx, byApp);
        List<Entry> out = new ArrayList<>(byApp.values());
        for (Entry e : out) computeColors(e);
        out.sort((a, b) -> a.displayName.compareTo(b.displayName));
        return out;
    }

    // ------------------------------------------------------------ 발견

    private static void collectFromInternal(Context ctx,
            java.util.Map<String, Entry> byApp) {
        File bundles = new File(ctx.getFilesDir(), "bundles");
        File[] kids = bundles.listFiles();
        if (kids == null) return;
        for (File kid : kids) {
            if (!kid.isDirectory()) continue;
            File bj = new File(kid, "bundle.json");
            if (!bj.exists()) continue;
            try {
                JSONObject o = new JSONObject(new String(BundleLoader.readAll(bj), "UTF-8"));
                String appName = appNameOf(o);
                if (appName.isEmpty()) continue;
                Entry e = byApp.get(appName);
                if (e == null) {
                    e = new Entry(appName, displayNameOf(appName));
                    byApp.put(appName, e);
                }
                long mt = kid.lastModified();
                if (e.dirFile != null && e.dirFile.lastModified() >= mt) continue;
                e.dirFile = kid;
                e.aitFile = null;
                applyMeta(e, o);
                File sources = new File(kid, "sources");
                File iconFile = findIconFile(sources.exists() ? sources : kid);
                // 이긴 번들의 아이콘으로 교체한다. 없으면 null — 이전 번들의
                // 아이콘이 남아 따라오는 일이 없게 한다.
                e.icon = iconFile != null ? decodeFile(iconFile) : null;
            } catch (Exception ignored) {
            }
        }
    }

    /** 외부 .ait 후보 전체 (공용 경로 + 앱 전용 외부 경로). */
    private static List<File> externalAitFiles(Context ctx) {
        List<File> all = new ArrayList<>();
        File shared = new File(Environment.getExternalStorageDirectory(), "miniapp-shell");
        File[] a = shared.listFiles((d, name) -> name.toLowerCase().endsWith(".ait"));
        if (a != null) all.addAll(Arrays.asList(a));
        File own = ctx.getExternalFilesDir("bundles");
        if (own != null) {
            File[] b = own.listFiles((d, name) -> name.toLowerCase().endsWith(".ait"));
            if (b != null) all.addAll(Arrays.asList(b));
        }
        return all;
    }

    /** 로컬에 있는 번들 1건 (풀린 디렉토리 또는 .ait 파일). */
    public static class LocalBundle {
        public File dirFile;
        public File aitFile;
    }

    /**
     * 로컬 번들을 deploymentId로 전부 색인한다. 콘솔 빌드 목록의 각
     * 버전을 로컬 실행·테스트 가능 여부와 짝짓는 데 쓴다. 내부 풀린
     * 번들이 같은 deploymentId의 .ait보다 우선한다.
     */
    public static java.util.Map<String, LocalBundle> localBundlesByDeployment(Context ctx) {
        java.util.Map<String, LocalBundle> out = new java.util.HashMap<>();
        File bundles = new File(ctx.getFilesDir(), "bundles");
        File[] kids = bundles.listFiles();
        if (kids != null) {
            for (File kid : kids) {
                if (!kid.isDirectory()) continue;
                File bj = new File(kid, "bundle.json");
                if (!bj.exists()) continue;
                try {
                    JSONObject o = new JSONObject(
                            new String(BundleLoader.readAll(bj), "UTF-8"));
                    String dep = o.optString("deploymentId", "");
                    if (dep.isEmpty() || out.containsKey(dep)) continue;
                    LocalBundle lb = new LocalBundle();
                    lb.dirFile = kid;
                    out.put(dep, lb);
                } catch (Exception ignored) {
                }
            }
        }
        for (File f : externalAitFiles(ctx)) {
            try (ZipFile zf = new ZipFile(BundleLoader.cleanedCopy(ctx, f))) {
                ZipEntry bj = zf.getEntry("bundle.json");
                if (bj == null) continue;
                JSONObject o = new JSONObject(
                        new String(readAll(zf.getInputStream(bj)), "UTF-8"));
                String dep = o.optString("deploymentId", "");
                if (dep.isEmpty() || out.containsKey(dep)) continue;
                LocalBundle lb = new LocalBundle();
                lb.aitFile = f;
                out.put(dep, lb);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static void collectFromExternal(Context ctx,
            java.util.Map<String, Entry> byApp) {
        // 공용 /sdcard/miniapp-shell (Android 10 이하·권한 있을 때)과
        // 앱 전용 외부 files/bundles (전 버전 무권한 — Android 11+ 스코프드
        // 스토리지에서는 공용 경로가 안 읽혀 이쪽이 본 경로다)를 함께 본다.
        List<File> all = externalAitFiles(ctx);
        if (all.isEmpty()) return;
        all.sort((x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        for (File f : all) {
            try (ZipFile zf = new ZipFile(BundleLoader.cleanedCopy(ctx, f))) {
                ZipEntry bj = zf.getEntry("bundle.json");
                if (bj == null) continue;
                String text = new String(readAll(zf.getInputStream(bj)), "UTF-8");
                JSONObject o = new JSONObject(text);
                String appName = appNameOf(o);
                if (appName.isEmpty()) continue;
                Entry e = byApp.get(appName);
                // 더 최근 .ait가 이미 이겼으면 유지한다.
                if (e != null && e.aitFile != null) continue;
                // 내부 번들이 더 최근이면 그쪽이 이긴다.
                if (e != null && e.dirFile != null
                        && e.dirFile.lastModified() >= f.lastModified()) continue;
                if (e == null) {
                    e = new Entry(appName, displayNameOf(appName));
                    byApp.put(appName, e);
                }
                e.aitFile = f;
                e.dirFile = null;
                applyMeta(e, o);
                ZipEntry iconEntry = findIconEntry(zf);
                // 이긴 번들의 아이콘으로 교체한다. 없으면 null.
                e.icon = iconEntry != null ? decodeStream(zf.getInputStream(iconEntry)) : null;
            } catch (Exception ignored) {
            }
        }
    }

    private static String appNameOf(JSONObject bundleJson) {
        JSONObject config = bundleJson.optJSONObject("config");
        return config != null ? config.optString("appName", "") : "";
    }

    private static void applyMeta(Entry e, JSONObject bundleJson) {
        e.deploymentId = bundleJson.optString("deploymentId", "");
        JSONObject sdk = bundleJson.optJSONObject("sdk");
        if (sdk != null) e.sdkVersion = sdk.optString("version", "");
        JSONObject config = bundleJson.optJSONObject("config");
        if (config != null) {
            JSONObject brand = config.optJSONObject("brand");
            if (brand != null) e.brandColor = brand.optString("primaryColor", "");
        }
    }

    private static File findIconFile(File dir) {
        File[] files = dir.listFiles((d, name) -> {
            String n = name.toLowerCase();
            return n.startsWith("icon") && n.endsWith(".png");
        });
        if (files == null || files.length == 0) return null;
        for (File f : files) if (f.getName().equalsIgnoreCase("icon.png")) return f;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        return files[0];
    }

    /**
     * .ait 안에서 아이콘 엔트리를 찾는다. 아이콘의 표준 위치는 sources/
     * 바로 아래(번들이 sources 없이 풀리는 형태면 번들 루트)의 icon*.png
     * 뿐이다. 하위 폴더의 동명 파일은 앱 아이콘이 아니므로 보지 않는다.
     * 우선순위: sources/icon.png → sources/icon*.png → icon.png →
     * icon*.png, 같은 등급 안에서는 이름순으로 결정적으로 고른다.
     */
    private static ZipEntry findIconEntry(ZipFile zf) {
        ZipEntry exactSources = null, anySources = null, exactRoot = null, anyRoot = null;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry ze = en.nextElement();
            String lower = ze.getName().toLowerCase();
            boolean inSources = lower.startsWith("sources/");
            String file = inSources ? lower.substring("sources/".length()) : lower;
            if (file.contains("/") || !file.startsWith("icon") || !file.endsWith(".png")) {
                continue;
            }
            if (inSources) {
                if (file.equals("icon.png")) exactSources = ze;
                else if (anySources == null
                        || ze.getName().compareTo(anySources.getName()) < 0) anySources = ze;
            } else {
                if (file.equals("icon.png")) exactRoot = ze;
                else if (anyRoot == null
                        || ze.getName().compareTo(anyRoot.getName()) < 0) anyRoot = ze;
            }
        }
        if (exactSources != null) return exactSources;
        if (anySources != null) return anySources;
        if (exactRoot != null) return exactRoot;
        return anyRoot;
    }

    // ------------------------------------------------------------ 아이콘·색

    private static Bitmap decodeFile(File f) {
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = 4;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        return b;
    }

    private static Bitmap decodeStream(InputStream is) throws Exception {
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = 4;
        try (InputStream in = is) {
            return BitmapFactory.decodeStream(in, null, opt);
        }
    }

    private static byte[] readAll(InputStream is) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static void computeColors(Entry e) {
        int base = 0;
        if (e.icon != null) base = dominantColor(e.icon);
        if (base == 0 && !e.brandColor.isEmpty()) {
            try {
                base = Color.parseColor(e.brandColor);
            } catch (Exception ignored) {
            }
        }
        if (base == 0) base = hashPastel(e.appName);
        e.gradTop = shade(base, 0.94f);
        e.gradBottom = mix(base, Color.WHITE, 0.45f);
        int mid = mix(e.gradTop, e.gradBottom, 0.5f);
        double lum = (0.299 * Color.red(mid) + 0.587 * Color.green(mid)
                + 0.114 * Color.blue(mid)) / 255.0;
        e.darkText = lum > 0.72;
    }

    /**
     * 아이콘 대표 색 — 48x48로 줄여 채도 낮은 배경 픽셀을 빼고,
     * 32단위 버킷에 채도 가중으로 투표한 뒤 우승 버킷 픽셀의 실제
     * 평균 색을 돌려준다. 실행마다 같은 결과가 나오게 결정적으로 계산한다.
     */
    static int dominantColor(Bitmap bmp) {
        Bitmap small = Bitmap.createScaledBitmap(bmp, 48, 48, true);
        java.util.Map<Integer, double[]> acc = new java.util.HashMap<>();
        float[] hsv = new float[3];
        for (int y = 0; y < 48; y++) {
            for (int x = 0; x < 48; x++) {
                int px = small.getPixel(x, y);
                if (Color.alpha(px) < 200) continue;
                Color.RGBToHSV(Color.red(px), Color.green(px), Color.blue(px), hsv);
                if (hsv[1] < 0.18f || hsv[2] < 0.15f) continue;
                int key = ((Color.red(px) >> 5) << 6) | ((Color.green(px) >> 5) << 3)
                        | (Color.blue(px) >> 5);
                double w = 0.3 + hsv[1];
                double[] a = acc.get(key);
                if (a == null) {
                    a = new double[4];
                    acc.put(key, a);
                }
                a[0] += w;
                a[1] += Color.red(px) * w;
                a[2] += Color.green(px) * w;
                a[3] += Color.blue(px) * w;
            }
        }
        double best = -1;
        double[] win = null;
        for (double[] a : acc.values()) {
            if (a[0] > best) {
                best = a[0];
                win = a;
            }
        }
        if (win == null || best <= 0) return 0;
        return Color.rgb((int) (win[1] / best), (int) (win[2] / best), (int) (win[3] / best));
    }

    static int hashPastel(String seed) {
        int h = seed.hashCode();
        float hue = ((h % 360) + 360) % 360;
        return Color.HSVToColor(new float[]{hue, 0.32f, 0.88f});
    }

    static int mix(int c1, int c2, float t) {
        return Color.rgb(
                (int) (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t),
                (int) (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t),
                (int) (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t));
    }

    static int shade(int c, float f) {
        return Color.rgb((int) (Color.red(c) * f), (int) (Color.green(c) * f),
                (int) (Color.blue(c) * f));
    }
}
