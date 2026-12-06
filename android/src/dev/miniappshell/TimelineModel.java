package dev.miniappshell;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 브릿지 로그 → 상태 타임라인 변환 (단축어 문법 정본 §2.3).
 * 상태 노드는 3종만 쓴다: 완료(초록 체크)·실행 중(파란 채움)·대기(빈 원).
 * - in(호출) 행은 실행 중으로 생기고, 같은 메서드의 out/err가 오면 완료로 바뀐다.
 * - err로 끝난 호출도 노드는 완료로 닫고, 오류 내용은 행 텍스트에 남긴다.
 * - event·host·console 행은 그 자체로 완료 행이다.
 * - 세션 첫 행은 "번들 로드"(실행 중), 둘째 행은 "페이지 로드"(대기)이며
 *   host의 bundle-loaded·page-finished가 각각 완료로 바꾼다.
 */
public class TimelineModel {
    public static final int PENDING = 0;
    public static final int RUNNING = 1;
    public static final int DONE = 2;

    public static class Row {
        public String title = "";
        public String detail = "";
        public int state = DONE;
    }

    private static final int MAX_ROWS = 150;

    private final List<Row> rows = new ArrayList<>();
    private final Map<String, Deque<Row>> pendingByMethod = new HashMap<>();
    private Row loadRow;
    private Row pageRow;

    /** 새 실행 세션을 연다. loadTitle은 "번들 로드" 또는 "프로브 열기". */
    public synchronized void begin(String loadTitle, String loadDetail) {
        rows.clear();
        pendingByMethod.clear();
        loadRow = new Row();
        loadRow.title = loadTitle;
        loadRow.detail = loadDetail;
        loadRow.state = RUNNING;
        rows.add(loadRow);
        pageRow = new Row();
        pageRow.title = "페이지 로드";
        pageRow.state = PENDING;
        rows.add(pageRow);
    }

    public synchronized void feed(String jsonLine) {
        if (jsonLine == null) return;
        String dir;
        String method;
        String detail;
        try {
            JSONObject o = new JSONObject(jsonLine);
            dir = o.optString("dir", "");
            method = o.optString("method", "");
            detail = o.optString("detail", "");
        } catch (Exception e) {
            return;
        }
        switch (dir) {
            case "in": {
                if (method.startsWith("__subscribe") || method.startsWith("__unsubscribe")) {
                    return; // host의 subscribe/unsubscribe 행이 대신 남는다.
                }
                Row r = new Row();
                r.title = method;
                r.detail = trim(detail);
                r.state = RUNNING;
                addRow(r);
                pendingByMethod.computeIfAbsent(method, k -> new ArrayDeque<>()).addLast(r);
                break;
            }
            case "out": {
                Row r = pollPending(method);
                if (r != null) {
                    r.state = DONE;
                    if (!detail.isEmpty() && !"null".equals(detail)) r.detail = trim(detail);
                } else {
                    addRow(doneRow(method, detail));
                }
                break;
            }
            case "err": {
                Row r = pollPending(method);
                if (r != null) {
                    r.state = DONE;
                    r.detail = "오류 — " + trim(detail);
                } else {
                    addRow(doneRow(method, "오류 — " + detail));
                }
                break;
            }
            case "event": {
                addRow(doneRow(method, detail));
                break;
            }
            case "host": {
                if ("UNIMPLEMENTED".equals(method)) return; // err 행이 이어서 온다.
                if ("bundle-loaded".equals(method) && loadRow != null
                        && loadRow.state != DONE) {
                    loadRow.state = DONE;
                    loadRow.detail = trim(detail);
                    if (pageRow != null && pageRow.state == PENDING) pageRow.state = RUNNING;
                    return;
                }
                if ("page-finished".equals(method)) {
                    if (pageRow != null && pageRow.state != DONE) {
                        pageRow.state = DONE;
                        pageRow.detail = trim(detail);
                        return;
                    }
                    addRow(doneRow("페이지 로드", detail));
                    return;
                }
                if ("probe-open".equals(method)) {
                    if (loadRow != null && loadRow.state != DONE) {
                        loadRow.state = DONE;
                        if (pageRow != null && pageRow.state == PENDING) {
                            pageRow.state = RUNNING;
                        }
                        return;
                    }
                    addRow(doneRow("프로브 열기", detail));
                    return;
                }
                addRow(doneRow(method, detail));
                break;
            }
            case "console": {
                addRow(doneRow("console", detail));
                break;
            }
            default: {
                addRow(doneRow(method, detail));
            }
        }
    }

    private Row pollPending(String method) {
        Deque<Row> q = pendingByMethod.get(method);
        if (q == null) return null;
        Row r = q.pollFirst();
        if (q.isEmpty()) pendingByMethod.remove(method);
        return r;
    }

    private static Row doneRow(String title, String detail) {
        Row r = new Row();
        r.title = title;
        r.detail = trim(detail);
        r.state = DONE;
        return r;
    }

    private void addRow(Row r) {
        rows.add(r);
        while (rows.size() > MAX_ROWS) {
            Row removed = rows.remove(0);
            if (removed == loadRow) loadRow = null;
            if (removed == pageRow) pageRow = null;
        }
    }

    private static String trim(String s) {
        if (s == null) return "";
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    public synchronized List<Row> snapshotRows() {
        return new ArrayList<>(rows);
    }

    public synchronized int doneCount() {
        int n = 0;
        for (Row r : rows) if (r.state == DONE) n++;
        return n;
    }

    public synchronized int totalCount() {
        return rows.size();
    }

    /**
     * 저장된 로그에서 특정 시각 이후분만으로 타임라인을 재구성한다
     * (상세 화면에서 지난 실행 세션을 보여줄 때 쓴다).
     */
    public static TimelineModel fromLines(List<String> lines, long fromTsMillis) {
        return fromLines(lines, fromTsMillis, null);
    }

    /** appKey가 있으면 그 앱 세션으로 태그된 줄만 거른다. */
    public static TimelineModel fromLines(List<String> lines, long fromTsMillis,
                                          String appKey) {
        TimelineModel m = new TimelineModel();
        SimpleDateFormat fmt =
                new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US);
        for (String line : lines) {
            try {
                JSONObject o = new JSONObject(line);
                String ts = o.optString("ts", "");
                long t = fmt.parse(ts).getTime();
                if (t < fromTsMillis) continue;
                if (appKey != null && !appKey.equals(o.optString("app", ""))) continue;
            } catch (Exception e) {
                continue;
            }
            m.feed(line);
        }
        return m;
    }
}
