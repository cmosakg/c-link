package com.cmos.netdiag.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * 纯 Canvas 诊断健康分圆环仪表盘（0~100）。
 */
public final class ScoreRingView extends View {

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    private int score = 0;

    public ScoreRingView(Context c) {
        super(c);
        float stroke = Ui.dp(c, 6.5f);
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setColor(Ui.STROKE);
        trackPaint.setStrokeWidth(stroke);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setStrokeWidth(stroke);

        numPaint.setTextAlign(Paint.Align.CENTER);
        numPaint.setTypeface(Typeface.DEFAULT_BOLD);
        numPaint.setTextSize(Ui.dp(c, 22));

        unitPaint.setTextAlign(Paint.Align.CENTER);
        unitPaint.setColor(Ui.SUB);
        unitPaint.setTextSize(Ui.dp(c, 9.5f));
    }

    public void setScore(int score) {
        this.score = Math.max(0, Math.min(100, score));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int sz = Ui.dp(getContext(), 76);
        setMeasuredDimension(sz, sz);
    }

    @Override
    protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        int sz = Math.min(getWidth(), getHeight());
        float pad = Ui.dp(getContext(), 6);
        oval.set(pad, pad, sz - pad, sz - pad);

        int color = score >= 90 ? Ui.OK : score >= 60 ? Ui.WARN : Ui.FAIL;
        arcPaint.setColor(color);
        numPaint.setColor(color);

        cv.drawArc(oval, 0, 360, false, trackPaint);
        float sweep = 360f * score / 100f;
        if (sweep > 0) {
            cv.drawArc(oval, -90, sweep, false, arcPaint);
        }

        float cx = sz / 2f;
        float cy = sz / 2f;
        cv.drawText(String.valueOf(score), cx, cy + Ui.dp(getContext(), 5), numPaint);
        cv.drawText("健康分", cx, cy + Ui.dp(getContext(), 18), unitPaint);
    }
}
