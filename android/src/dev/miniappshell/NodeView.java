package dev.miniappshell;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * 타임라인 상태 노드 — 단축어 문법 정본 §2.3·§3.
 * 글리프를 텍스트로 쓰지 않고 캔버스 경로로 직접 그린다.
 * 완료 = 초록 원 + 체크 경로, 실행 중 = 파란 채움 원, 대기 = 빈 원.
 * 노드 중심을 세로 헤어라인 1개로 연결한다 (첫 행은 위쪽 선 없음,
 * 마지막 행은 아래쪽 선 없음).
 */
public class NodeView extends View {
    private static final int GREEN = Color.rgb(52, 199, 89);
    private static final int BLUE = Color.rgb(0, 122, 255);
    private static final int HAIR = Color.rgb(199, 199, 204);
    private static final int PENDING_STROKE = Color.rgb(174, 174, 178);

    private int state = TimelineModel.DONE;
    private boolean first;
    private boolean last;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path checkPath = new Path();

    public NodeView(Context ctx) {
        super(ctx);
    }

    public void setNode(int state, boolean first, boolean last) {
        this.state = state;
        this.first = first;
        this.last = last;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float cx = w / 2f;
        float cy = h / 2f;
        float density = getResources().getDisplayMetrics().density;
        float r = 9f * density;

        // 연결 헤어라인
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, 0.7f * density));
        paint.setColor(HAIR);
        if (!first) canvas.drawLine(cx, 0, cx, cy - r, paint);
        if (!last) canvas.drawLine(cx, cy + r, cx, h, paint);

        if (state == TimelineModel.DONE) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(GREEN);
            canvas.drawCircle(cx, cy, r, paint);
            checkPath.reset();
            checkPath.moveTo(cx - r * 0.50f, cy + r * 0.02f);
            checkPath.lineTo(cx - r * 0.16f, cy + r * 0.38f);
            checkPath.lineTo(cx + r * 0.54f, cy - r * 0.34f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(1.8f * density);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawPath(checkPath, paint);
        } else if (state == TimelineModel.RUNNING) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(BLUE);
            canvas.drawCircle(cx, cy, r, paint);
        } else {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(cx, cy, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(PENDING_STROKE);
            paint.setStrokeWidth(1.2f * density);
            canvas.drawCircle(cx, cy, r, paint);
        }
    }
}
