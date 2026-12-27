package com.cmos.netdiag.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/**
 * 纯 Canvas 实时信号波形面积图（最近 60 拍 RSRP/RSSI + 事件打点标注）。
 *
 * 纵轴固定映射 [-120 dBm, -45 dBm]，带 -65 / -90 / -110 dBm 参考虚线；
 * 在曲线上叠加显示打点(M)、换区/切网(H/*)、断联/丢包(!/#)、测速(S)标记。
 */
public final class SignalChartView extends View {

    private static final int MIN_DBM = -120;
    private static final int MAX_DBM = -45;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    private int[] sigs = new int[0];
    private char[] evs = new char[0];
    private int count = 0;
    private int lastColor = Ui.ACCENT;
    private int lastHeight = 0;

    public SignalChartView(Context c) {
        super(c);
        setBackground(Ui.kpiSurface(c));

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setColor(0x55CBD5E1);
        gridPaint.setStrokeWidth(Math.max(1f, Ui.dp(c, 0.8f)));
        gridPaint.setPathEffect(new DashPathEffect(new float[]{Ui.dp(c, 4), Ui.dp(c, 4)}, 0));

        labelPaint.setColor(0xFF6B7280);
        labelPaint.setTextSize(Ui.dp(c, 9.5f));
        labelPaint.setTextAlign(Paint.Align.RIGHT);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(Ui.dp(c, 2.2f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);
        dotPaint.setStyle(Paint.Style.FILL);
        glowPaint.setStyle(Paint.Style.FILL);

        markerPaint.setStyle(Paint.Style.STROKE);
        markerPaint.setStrokeWidth(Ui.dp(c, 1.2f));
    }

    public void setData(int[] sigCopy, char[] evCopy, int n) {
        this.sigs = sigCopy;
        this.evs = evCopy;
        this.count = n;
        invalidate();
    }

    public static int signalColor(int dbm) {
        if (dbm == 0) return Ui.SUB;
        if (dbm >= -72) return Ui.OK;
        if (dbm >= -90) return Ui.ACCENT;
        if (dbm >= -105) return Ui.WARN;
        return Ui.FAIL;
    }

    public static String signalGrade(int dbm) {
        if (dbm == 0) return "";
        if (dbm >= -68) return "极好";
        if (dbm >= -82) return "良好";
        if (dbm >= -96) return "一般";
        if (dbm >= -108) return "较弱";
        return "极弱";
    }

    @Override
    protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float padL = Ui.dp(getContext(), 10);
        float padR = Ui.dp(getContext(), 44);
        float padT = Ui.dp(getContext(), 12);
        float padB = Ui.dp(getContext(), 12);
        float cw = Math.max(1f, w - padL - padR);
        float ch = Math.max(1f, h - padT - padB);

        // 1. 参考虚线 (-65 / -90 / -110 dBm)
        int[] refs = {-65, -90, -110};
        for (int r : refs) {
            float y = mapY(r, padT, ch);
            cv.drawLine(padL, y, w - padR, y, gridPaint);
            cv.drawText(r + "dB", w - Ui.dp(getContext(), 6), y + Ui.dp(getContext(), 3), labelPaint);
        }

        if (count <= 0) {
            Paint emptyP = new Paint(Paint.ANTI_ALIAS_FLAG);
            emptyP.setColor(0xFF9CA3AF);
            emptyP.setTextSize(Ui.dp(getContext(), 11.5f));
            emptyP.setTextAlign(Paint.Align.CENTER);
            cv.drawText("实时信号曲线 · 等待采样…", padL + cw / 2f, padT + ch / 2f + Ui.dp(getContext(), 4), emptyP);
            return;
        }

        // 取最新有效值决定曲线主色调
        int latestSig = 0;
        for (int i = count - 1; i >= 0; i--) {
            if (sigs[i] < 0) { latestSig = sigs[i]; break; }
        }
        int color = latestSig < 0 ? signalColor(latestSig) : Ui.ACCENT;
        linePaint.setColor(color);
        if (color != lastColor || h != lastHeight) {
            lastColor = color;
            lastHeight = h;
            fillPaint.setShader(new LinearGradient(
                    0, padT, 0, padT + ch,
                    Ui.blend(color, 0.30f), Ui.blend(color, 0.0f),
                    Shader.TileMode.CLAMP));
        }

        int slots = Math.max(15, count);
        float stepX = slots > 1 ? cw / (slots - 1) : cw;

        linePath.reset();
        fillPath.reset();
        boolean started = false;
        float firstX = padL, lastX = padL, lastY = padT + ch;

        for (int i = 0; i < count; i++) {
            float x = padL + i * stepX;
            int s = sigs[i];
            if (s < 0) {
                float y = mapY(s, padT, ch);
                if (!started) {
                    linePath.moveTo(x, y);
                    fillPath.moveTo(x, padT + ch);
                    fillPath.lineTo(x, y);
                    firstX = x;
                    started = true;
                } else {
                    linePath.lineTo(x, y);
                    fillPath.lineTo(x, y);
                }
                lastX = x;
                lastY = y;
            }
        }

        if (started) {
            fillPath.lineTo(lastX, padT + ch);
            fillPath.close();
            if (lastX > firstX) {
                cv.drawPath(fillPath, fillPaint);
                cv.drawPath(linePath, linePaint);
            }
            // 最新采样发光点
            glowPaint.setColor(Ui.blend(color, 0.30f));
            cv.drawCircle(lastX, lastY, Ui.dp(getContext(), 6.5f), glowPaint);
            dotPaint.setColor(color);
            cv.drawCircle(lastX, lastY, Ui.dp(getContext(), 3.2f), dotPaint);
        }

        // 2. 叠加关键事件标记（打点 M / 切换 H* / 丢包断联 #! / 测速 S）
        for (int i = 0; i < count; i++) {
            char ev = evs[i];
            if (ev == '.' || ev == 0) continue;
            float x = padL + i * stepX;
            int mc;
            if (ev == 'M') mc = Ui.ACCENT;
            else if (ev == '!' || ev == '#') mc = Ui.FAIL;
            else if (ev == 'H' || ev == '*') mc = Ui.WARN;
            else if (ev == 'S') mc = Ui.OK;
            else continue;

            if (ev == 'M' || ev == '!') {
                markerPaint.setColor(Ui.blend(mc, 0.45f));
                cv.drawLine(x, padT, x, padT + ch, markerPaint);
            }
            float y = sigs[i] < 0 ? mapY(sigs[i], padT, ch) : (padT + ch * 0.5f);
            dotPaint.setColor(mc);
            cv.drawCircle(x, y, Ui.dp(getContext(), 3.2f), dotPaint);
        }
    }

    private static float mapY(int dbm, float padT, float ch) {
        int clamped = Math.max(MIN_DBM, Math.min(MAX_DBM, dbm));
        float ratio = (float) (MAX_DBM - clamped) / (float) (MAX_DBM - MIN_DBM);
        return padT + ratio * ch;
    }
}
