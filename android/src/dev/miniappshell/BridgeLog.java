package dev.miniappshell;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 브릿지 로그 — 명세 2절 5번 구성 요소.
 * 모든 브릿지 호출·응답·이벤트를 시각·메서드·인자·결과와 함께 기록한다.
 * 메모리 링(최근 500건)과 파일(bridge-log.jsonl)에 함께 남기고,
 * 화면 표시·파일 내보내기가 이 저장소를 읽는다.
 */
public class BridgeLog {
    private static final int MAX_MEMORY = 500;

    private final List<String> lines = new ArrayList<>();
    private final File logFile;
    private final SimpleDateFormat fmt =
            new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US);

    public interface Listener {
        void onLine(String line);
    }

    private Listener listener;

    /** 지금 기록되는 줄이 속한 세션의 앱 이름. 상세 화면이 앱별로 거를 때 쓴다. */
    private volatile String currentApp = "";

    public void setCurrentApp(String app) {
        currentApp = app == null ? "" : app;
    }

    public BridgeLog(Context ctx) {
        logFile = new File(ctx.getFilesDir(), "bridge-log.jsonl");
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** dir: in(페이지→셸) / out(셸→페이지 응답) / event(셸→페이지 이벤트) / host(셸 내부 동작) */
    public synchronized void add(String dir, String method, String detail) {
        String line;
        try {
            JSONObject o = new JSONObject();
            o.put("ts", fmt.format(new Date()));
            o.put("app", currentApp);
            o.put("dir", dir);
            o.put("method", method);
            o.put("detail", detail == null ? "" : detail);
            line = o.toString();
        } catch (Exception e) {
            line = "{\"ts\":\"" + fmt.format(new Date()) + "\",\"dir\":\"" + dir
                    + "\",\"method\":\"" + method + "\",\"detail\":\"(encode failed)\"}";
        }
        lines.add(line);
        while (lines.size() > MAX_MEMORY) lines.remove(0);
        try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
            fos.write((line + "\n").getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
        Listener l = listener;
        if (l != null) l.onLine(line);
    }

    public synchronized List<String> snapshot() {
        return new ArrayList<>(lines);
    }

    public synchronized String allText() {
        StringBuilder sb = new StringBuilder();
        for (String s : lines) sb.append(s).append('\n');
        return sb.toString();
    }

    public File file() {
        return logFile;
    }

    public synchronized void clear() {
        lines.clear();
        // 파일은 감사용으로 지우지 않는다. 화면 표시만 비운다.
    }
}
