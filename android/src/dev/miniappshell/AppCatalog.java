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
 * 타일 아이콘과 색은 사용자가 고르지 않는다: 번들 안에 실린 실제 앱
 * 아이콘(sources/icon*.png)에서 자동으로 뽑고, 번들이 없거나 아이콘이
 * 없으면 콘솔 등록 로고(assets/appicons), 그래도 없으면 brand 색 →
 * appName 해시 파스텔 순으로 폴백한다.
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

    // 표시 이름 매핑의 예시. 자기 미니앱의 appName과 표시 이름을 여기에 더한다.
    // 매핑이 없으면 appName이 그대로 표시 이름이 된다.
    private static final String[][] DEFS = {
            {"sample-app", "Sample App"},
    };

    /** appName → 표시 이름. 카탈로그에 없으면 appName 그대로. */
    public static String displayNameOf(String appName) {
        for (String[] def : DEFS) {
            if (def[0].equals(appName)) return def[1];
        }
        return appName;
    }

    public static List<Entry> scan(Context ctx) {
        List<Entry> out = new ArrayList<>();
        for (String[] def : DEFS) {
            Entry e = new Entry(def[0], def[1]);
            fillFromInternal(ctx, e);
            fillFromExternal(ctx, e);
            if (e.icon == null) e.icon = loadAssetIcon(ctx, e.appName);
            computeColors(e);
            out.add(e);
        }
        return out;
    }

    // ------------------------------------------------------------ 발견

    private static void fillFromInternal(Context ctx, Entry e) {
        File bundles = new File(ctx.getFilesDir(), "bundles");
        File[] kids = bundles.listFiles();
        if (kids == null) return;
        for (File kid : kids) {
            if (!kid.isDirectory()) continue;
            File bj = new File(kid, "bundle.json");
            if (!bj.exists()) continue;
            try {
                JSONObject o = new JSONObject(new String(BundleLoader.readAll(bj), "UTF-8"));
                if (!e.appName.equals(appNameOf(o))) continue;
                long mt = kid.lastModified();
                if (e.dirFile != null && e.dirFile.lastModified() >= mt) continue;
                e.dirFile = kid;
                e.aitFile = null;
                applyMeta(e, o);
                File sources = new File(kid, "sources");
                File iconFile = findIconFile(sources.exists() ? sources : kid);
                if (iconFile != null) e.icon = decodeFile(iconFile);
            } catch (Exception ignored) {
            }
        }
    }

    private static void fillFromExternal(Context ctx, Entry e) {
        // 공용 /sdcard/miniapp-shell (Android 10 이하·권한 있을 때)과
        // 앱 전용 외부 files/bundles (전 버전 무권한 — Android 11+ 스코프드
        // 스토리지에서는 공용 경로가 안 읽혀 이쪽이 본 경로다)를 함께 본다.
        List<File> all = new ArrayList<>();
        File shared = new File(Environment.getExternalStorageDirectory(), "miniapp-shell");
        File[] a = shared.listFiles((d, name) -> name.toLowerCase().endsWith(".ait"));
        if (a != null) all.addAll(Arrays.asList(a));
        File own = ctx.getExternalFilesDir("bundles");
        if (own != null) {
            File[] b = own.listFiles((d, name) -> name.toLowerCase().endsWith(".ait"));
            if (b != null) all.addAll(Arrays.asList(b));
        }
        if (all.isEmpty()) return;
        all.sort((x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        for (File f : all) {
            try (ZipFile zf = new ZipFile(BundleLoader.cleanedCopy(ctx, f))) {
                ZipEntry bj = zf.getEntry("bundle.json");
                if (bj == null) continue;
                String text = new String(readAll(zf.getInputStream(bj)), "UTF-8");
                JSONObject o = new JSONObject(text);
                if (!e.appName.equals(appNameOf(o))) continue;
                if (e.dirFile != null && e.dirFile.lastModified() >= f.lastModified()) return;
                e.aitFile = f;
                e.dirFile = null;
                applyMeta(e, o);
                ZipEntry iconEntry = findIconEntry(zf);
                if (iconEntry != null) {
                    e.icon = decodeStream(zf.getInputStream(iconEntry));
                }
                return;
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

    private static ZipEntry findIconEntry(ZipFile zf) {
        ZipEntry fallback = null;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry ze = en.nextElement();
            String n = ze.getName().toLowerCase();
            if (n.contains("/icon") && n.endsWith(".png")) {
                if (n.endsWith("/icon.png")) return ze;
                if (fallback == null) fallback = ze;
            }
        }
        return fallback;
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

    private static Bitmap loadAssetIcon(Context ctx, String appName) {
        try (InputStream is = ctx.getAssets().open("appicons/" + appName + ".png")) {
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = 4;
            return BitmapFactory.decodeStream(is, null, opt);
        } catch (Exception e) {
            return null;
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
