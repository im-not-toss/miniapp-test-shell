package dev.miniappshell;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * 캔버스 경로 글리프 모음 — 텍스트 글자(▶ ✓ ✕)를 아이콘으로 쓰지
 * 않는다는 단축어 문법 정본 규칙에 따라 전부 경로로 그린다.
 * - PLAY: 파란 채움 원 + 흰 재생 삼각형 (상세 화면 하단 실행 버튼)
 * - DOTS: 반투명 원 + 점 3개 (타일 우상단 상세 버튼)
 * - SEARCH: 돋보기 (프로브 타일 폴백 아이콘)
 */
public class GlyphView extends View {
    public static final int PLAY = 1;
    public static final int DOTS = 2;
    public static final int SEARCH = 3;

    private final int mode;
    private int fgColor = Color.WHITE;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public GlyphView(Context ctx, int mode) {
        super(ctx);
        this.mode = mode;
    }

    public void setFgColor(int color) {
        fgColor = color;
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
        float r = Math.min(w, h) / 2f;

        switch (mode) {
            case PLAY: {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.rgb(0, 122, 255));
                canvas.drawCircle(cx, cy, r, paint);
                path.reset();
                path.moveTo(cx - r * 0.26f, cy - r * 0.40f);
                path.lineTo(cx - r * 0.26f, cy + r * 0.40f);
                path.lineTo(cx + r * 0.44f, cy);
                path.close();
                paint.setColor(Color.WHITE);
                canvas.drawPath(path, paint);
                break;
            }
            case DOTS: {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(46, 0, 0, 0));
                canvas.drawCircle(cx, cy, r, paint);
                paint.setColor(fgColor);
                float dotR = r * 0.16f;
                float gap = r * 0.44f;
                for (int i = -1; i <= 1; i++) {
                    canvas.drawCircle(cx + i * gap, cy, dotR, paint);
                }
                break;
            }
            case SEARCH: {
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(fgColor);
                paint.setStrokeWidth(2.4f * density);
                paint.setStrokeCap(Paint.Cap.ROUND);
                float gr = r * 0.52f;
                canvas.drawCircle(cx - r * 0.14f, cy - r * 0.14f, gr, paint);
                canvas.drawLine(cx + gr * 0.55f, cy + gr * 0.55f,
                        cx + r * 0.72f, cy + r * 0.72f, paint);
                break;
            }
            default:
                break;
        }
    }
}
