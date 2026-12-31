package dev.miniappshell;

import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 번들 로더 — 명세 4절.
 * .ait (zip: bundle.json + project-package.json + sources/) 를 풀어
 * bundle.json의 deploymentId·sdk.version을 읽고, 로컬 서버가 서빙할
 * sources 디렉토리를 돌려준다. 디렉토리 번들(sources를 직접 가진 폴더)도 받는다.
 */
public class BundleLoader {

    public static class BundleInfo {
        public String deploymentId = "local";
        public String sdkVersion = "";
        public String appName = "";
        public String primaryColor = "";
        public Boolean mediaPlaybackRequiresUserAction; // bundle.json config.webView 값. 없으면 null.
        public File sourcesDir;
        public long bundleMtimeMs; // 원본 .ait(또는 번들 루트) 수정 시각. 신선도 표시용.
        public String originLabel; // 표시용 출처
    }

    private final Context ctx;

    public BundleLoader(Context ctx) {
        this.ctx = ctx;
    }

    public BundleInfo loadFromAitUri(Uri uri) throws Exception {
        File incoming = new File(ctx.getFilesDir(), "bundles/incoming.ait");
        if (incoming.getParentFile() != null) incoming.getParentFile().mkdirs();
        try (InputStream is = ctx.getContentResolver().openInputStream(uri);
             OutputStream os = new FileOutputStream(incoming)) {
            if (is == null) throw new Exception("번들 파일을 열지 못했어요");
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        }
        return loadFromAitFile(incoming);
    }

    public BundleInfo loadFromAitFile(File ait) throws Exception {
        File staging = new File(ctx.getFilesDir(), "bundles/staging");
        deleteRecursively(staging);
        if (!staging.mkdirs()) throw new Exception("번들 폴더를 만들지 못했어요");
        unzip(ait, staging);
        BundleInfo info = finishLoad(staging, ait.getName());
        info.bundleMtimeMs = ait.lastModified();
        return info;
    }

    /** 이미 풀려 있는 번들 루트(bundle.json이 있는 폴더)에서 다시 읽는다. */
    public BundleInfo loadFromDir(File root) throws Exception {
        BundleInfo info = finishLoad(root, root.getName());
        info.bundleMtimeMs = root.lastModified();
        return info;
    }

    private BundleInfo finishLoad(File root, String label) throws Exception {
        File bundleJson = new File(root, "bundle.json");
        if (!bundleJson.exists()) throw new Exception("bundle.json이 없는 번들이에요");
        String text = new String(readAll(bundleJson), "UTF-8");
        JSONObject o = new JSONObject(text);
        BundleInfo info = new BundleInfo();
        info.deploymentId = o.optString("deploymentId", "local");
        JSONObject sdk = o.optJSONObject("sdk");
        if (sdk != null) info.sdkVersion = sdk.optString("version", "");
        JSONObject config = o.optJSONObject("config");
        if (config != null) {
            info.appName = config.optString("appName", "");
            JSONObject brand = config.optJSONObject("brand");
            if (brand != null) info.primaryColor = brand.optString("primaryColor", "");
            JSONObject webView = config.optJSONObject("webView");
            if (webView != null && webView.has("mediaPlaybackRequiresUserAction")) {
                info.mediaPlaybackRequiresUserAction =
                        webView.optBoolean("mediaPlaybackRequiresUserAction");
            }
        }
        File sources = new File(root, "sources");
        info.sourcesDir = sources.exists() ? sources : root;
        if (!new File(info.sourcesDir, "index.html").exists()) {
            throw new Exception("번들에 index.html이 없어요");
        }
        info.originLabel = label;
        // deploymentId 기준으로 고정 위치에 옮겨 다음 실행에서도 같은 번들을 연다.
        File fixed = new File(ctx.getFilesDir(),
                "bundles/" + info.deploymentId.replaceAll("[^A-Za-z0-9._-]", "_"));
        if (!root.getCanonicalPath().equals(fixed.getCanonicalPath())) {
            deleteRecursively(fixed);
            copyRecursively(root, fixed);
            info.sourcesDir = new File(fixed, sources.exists() ? "sources" : ".");
            info.originLabel = label + " → " + fixed.getName();
        }
        return info;
    }

    public File lastBundleRoot() {
        File bundles = new File(ctx.getFilesDir(), "bundles");
        File[] kids = bundles.listFiles();
        if (kids == null) return null;
        File best = null;
        for (File k : kids) {
            if (k.isDirectory() && new File(k, "bundle.json").exists()) {
                if (best == null || k.lastModified() > best.lastModified()) best = k;
            }
        }
        return best;
    }

    /**
     * .ait는 zip 본체 앞에 접두 바이트(약 1.5KB, 서명 등)가 붙어 있다.
     * 구형 libcore ZipFile은 중앙 디렉토리 오프셋을 보정해 읽지만, 신형
     * (Android 15 실측)은 "Entry at offset zero has invalid LFH signature"로
     * 거부한다. 첫 로컬 헤더 시그니처(PK\x03\x04)까지의 접두를 잘라낸
     * 사본을 캐시에 만들어 기기·버전과 무관하게 같은 경로로 읽는다.
     */
    static File cleanedCopy(Context ctx, File ait) throws Exception {
        byte[] head = new byte[65536];
        int headLen;
        try (InputStream is = new FileInputStream(ait)) {
            headLen = is.read(head);
        }
        if (headLen >= 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4) {
            return ait;
        }
        int offset = -1;
        for (int i = 0; i + 4 <= headLen; i++) {
            if (head[i] == 'P' && head[i + 1] == 'K' && head[i + 2] == 3 && head[i + 3] == 4) {
                offset = i;
                break;
            }
        }
        if (offset <= 0) return ait;
        File dir = new File(ctx.getCacheDir(), "ait-clean");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, ait.getName() + "-" + ait.length() + "-" + ait.lastModified() + ".zip");
        if (!out.exists()) {
            try (InputStream is = new FileInputStream(ait);
                 OutputStream os = new FileOutputStream(out)) {
                long skipped = is.skip(offset);
                if (skipped != offset) throw new Exception("번들 접두를 건너뛰지 못했어요");
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            }
        }
        return out;
    }

    // .ait는 zip 본체 앞에 접두 바이트(서명 등)가 붙을 수 있어 스트림 순차
    // 읽기로는 엔트리를 못 찾는다. 중앙 디렉토리를 읽는 ZipFile로 연다.
    private void unzip(File zipFile, File dest) throws Exception {
        byte[] buf = new byte[8192];
        String destPath = dest.getCanonicalPath();
        try (ZipFile zf = new ZipFile(cleanedCopy(ctx, zipFile))) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                File out = new File(dest, e.getName());
                if (!out.getCanonicalPath().startsWith(destPath)) {
                    throw new Exception("번들 경로가 올바르지 않아요: " + e.getName());
                }
                if (e.isDirectory()) {
                    out.mkdirs();
                } else {
                    if (out.getParentFile() != null) out.getParentFile().mkdirs();
                    try (InputStream is = zf.getInputStream(e);
                         OutputStream os = new FileOutputStream(out)) {
                        int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                    }
                }
            }
        }
    }

    static byte[] readAll(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        try (FileInputStream fis = new FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int n = fis.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return buf;
    }

    static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursively(k);
        }
        f.delete();
    }

    static void copyRecursively(File from, File to) throws Exception {
        if (from.isDirectory()) {
            if (!to.mkdirs() && !to.exists()) throw new Exception("폴더 생성 실패: " + to);
            File[] kids = from.listFiles();
            if (kids != null) for (File k : kids) copyRecursively(k, new File(to, k.getName()));
        } else {
            try (InputStream is = new FileInputStream(from);
                 OutputStream os = new FileOutputStream(to)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            }
        }
    }
}
