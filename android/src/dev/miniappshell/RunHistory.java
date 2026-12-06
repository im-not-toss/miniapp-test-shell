package dev.miniappshell;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 앱별 마지막 실행 기록 — files/run-history.json.
 * 상세 카드의 "마지막 실행" 표시와, 상세 타임라인이 지난 세션을
 * 로그에서 재구성할 때 쓰는 세션 시작 시각을 함께 남긴다.
 */
public class RunHistory {
    private final File file;
    private JSONObject data = new JSONObject();

    public RunHistory(Context ctx) {
        file = new File(ctx.getFilesDir(), "run-history.json");
        if (file.exists()) {
            try {
                byte[] buf = new byte[(int) file.length()];
                try (FileInputStream fis = new FileInputStream(file)) {
                    int read = fis.read(buf);
                    if (read > 0) data = new JSONObject(new String(buf, "UTF-8"));
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** 실행 시작을 기록한다. 세션 시작 시각 = 지금. */
    public synchronized void record(String key) {
        try {
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            data.put(key, o);
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(data.toString(2).getBytes("UTF-8"));
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized long lastRun(String key) {
        JSONObject o = data.optJSONObject(key);
        return o != null ? o.optLong("ts", 0) : 0;
    }
}
