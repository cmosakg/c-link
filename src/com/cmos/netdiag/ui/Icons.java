package com.cmos.netdiag.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.ImageView;

/**
 * 纯代码手绘抗锯齿矢量图标库（零 PNG、零三方依赖、任意 DPI 锐利清晰）。
 * 彻底替代系统 Emoji，统一深空暗夜仪表盘视觉风格。
 */
public final class Icons {

    public static final int NAV_ROUTE = 1;
    public static final int NAV_DIAG = 2;
    public static final int NAV_TOOLS = 3;
    public static final int NAV_DATA = 4;
    public static final int CELL = 5;
    public static final int WIFI = 6;
    public static final int PLAY = 7;
    public static final int PIN = 8;
    public static final int STOP = 9;
    public static final int SPEED = 10;
    public static final int PING = 11;
    public static final int DNS = 12;
    public static final int TRACE = 13;
    public static final int PORT = 14;
    public static final int HTTP = 15;
    public static final int STACK = 16;
    public static final int INFO = 17;
    public static final int SLIDERS = 18;
    public static final int SHIELD = 19;
    public static final int SWITCH = 20;

    private Icons() {}

    public static Drawable of(Context c, int id, int color, float sizeDp) {
        return new VectorDrawable(id, color, Ui.dp(c, sizeDp), Ui.dp(c, 1.8f));
    }

    public static ImageView view(Context c, int id, int color, float sizeDp) {
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(of(c, id, color, sizeDp));
        return iv;
    }

    /** 彩色柔光底圆角图标徽标（用于工具箱卡片与模式卡） */
    public static ImageView badge(Context c, int id, int color, float boxDp, float iconDp) {
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(of(c, id, color, iconDp));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(Ui.round(Ui.blend(color, 0.16f), boxDp * 0.28f, c, Ui.blend(color, 0.30f)));
        int sz = Ui.dp(c, boxDp);
        iv.setMinimumWidth(sz);
        iv.setMinimumHeight(sz);
        return iv;
    }

    private static final class VectorDrawable extends Drawable {
        private final int id;
        private final int sizePx;
        private final Paint stroke;
        private final Paint fill;

        VectorDrawable(int id, int color, int sizePx, float strokeWidth) {
            this.id = id;
            this.sizePx = sizePx;
            this.stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.stroke.setStyle(Paint.Style.STROKE);
            this.stroke.setStrokeCap(Paint.Cap.ROUND);
            this.stroke.setStrokeJoin(Paint.Join.ROUND);
            this.stroke.setStrokeWidth(Math.max(2f, strokeWidth));
            this.stroke.setColor(color);

            this.fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.fill.setStyle(Paint.Style.FILL);
            this.fill.setColor(color);
        }

        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }

        @Override
        public void draw(Canvas cv) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height());
            if (s <= 0) s = sizePx;
            float ox = b.left + (b.width() - s) / 2f;
            float oy = b.top + (b.height() - s) / 2f;
            cv.save();
            cv.translate(ox, oy);
            // 统一按 24x24 逻辑坐标系绘制
            float k = s / 24f;
            stroke.setStrokeWidth(Math.max(1.8f, 1.9f * k));

            switch (id) {
                case NAV_ROUTE: drawRoute(cv, k); break;
                case NAV_DIAG:  drawDiag(cv, k); break;
                case NAV_TOOLS: drawTools(cv, k); break;
                case NAV_DATA:  drawData(cv, k); break;
                case CELL:      drawCell(cv, k); break;
                case WIFI:      drawWifi(cv, k); break;
                case PLAY:      drawPlay(cv, k); break;
                case PIN:       drawPin(cv, k); break;
                case STOP:      drawStop(cv, k); break;
                case SPEED:     drawSpeed(cv, k); break;
                case PING:      drawPing(cv, k); break;
                case DNS:       drawDns(cv, k); break;
                case TRACE:     drawTrace(cv, k); break;
                case PORT:      drawPort(cv, k); break;
                case HTTP:      drawHttp(cv, k); break;
                case STACK:     drawStack(cv, k); break;
                case INFO:      drawInfo(cv, k); break;
                case SLIDERS:   drawSliders(cv, k); break;
                case SHIELD:    drawShield(cv, k); break;
                case SWITCH:    drawSwitch(cv, k); break;
                default:        drawRoute(cv, k); break;
            }
            cv.restore();
        }

        private void drawRoute(Canvas cv, float k) {
            // 路测脉冲波形 + 轨迹圆点
            Path p = new Path();
            p.moveTo(2.5f * k, 13f * k);
            p.lineTo(6.5f * k, 13f * k);
            p.lineTo(9.2f * k, 5.5f * k);
            p.lineTo(13.2f * k, 18.5f * k);
            p.lineTo(16.2f * k, 11f * k);
            p.lineTo(21.5f * k, 11f * k);
            cv.drawPath(p, stroke);
            cv.drawCircle(21f * k, 11f * k, 1.8f * k, fill);
        }

        private void drawDiag(Canvas cv, float k) {
            // 盾牌 + 对勾
            Path s = new Path();
            s.moveTo(12f * k, 2.8f * k);
            s.lineTo(19.5f * k, 5.8f * k);
            s.lineTo(19.5f * k, 11.8f * k);
            s.cubicTo(19.5f * k, 16.6f * k, 16.1f * k, 19.9f * k, 12f * k, 21.4f * k);
            s.cubicTo(7.9f * k, 19.9f * k, 4.5f * k, 16.6f * k, 4.5f * k, 11.8f * k);
            s.lineTo(4.5f * k, 5.8f * k);
            s.close();
            cv.drawPath(s, stroke);
            Path chk = new Path();
            chk.moveTo(8.7f * k, 12.2f * k);
            chk.lineTo(11.0f * k, 14.5f * k);
            chk.lineTo(15.6f * k, 9.6f * k);
            cv.drawPath(chk, stroke);
        }

        private void drawTools(Canvas cv, float k) {
            float r = 2.0f * k;
            cv.drawRoundRect(new RectF(3.5f * k, 3.5f * k, 10.5f * k, 10.5f * k), r, r, stroke);
            cv.drawRoundRect(new RectF(13.5f * k, 3.5f * k, 20.5f * k, 10.5f * k), r, r, stroke);
            cv.drawRoundRect(new RectF(3.5f * k, 13.5f * k, 10.5f * k, 20.5f * k), r, r, stroke);
            cv.drawRoundRect(new RectF(13.5f * k, 13.5f * k, 20.5f * k, 20.5f * k), r, r, stroke);
        }

        private void drawData(Canvas cv, float k) {
            // 柱形数据库 / 云端存储三层
            cv.drawOval(new RectF(4.5f * k, 3.5f * k, 19.5f * k, 8.5f * k), stroke);
            cv.drawLine(4.5f * k, 6f * k, 4.5f * k, 18f * k, stroke);
            cv.drawLine(19.5f * k, 6f * k, 19.5f * k, 18f * k, stroke);
            cv.drawArc(new RectF(4.5f * k, 9.5f * k, 19.5f * k, 14.5f * k), 0, 180, false, stroke);
            cv.drawArc(new RectF(4.5f * k, 15.5f * k, 19.5f * k, 20.5f * k), 0, 180, false, stroke);
        }

        private void drawCell(Canvas cv, float k) {
            // 四格递增信号柱
            float w = 2.6f * k;
            float r = 1.1f * k;
            cv.drawRoundRect(new RectF(3.5f * k, 15.5f * k, 3.5f * k + w, 20f * k), r, r, fill);
            cv.drawRoundRect(new RectF(8.3f * k, 12.2f * k, 8.3f * k + w, 20f * k), r, r, fill);
            cv.drawRoundRect(new RectF(13.1f * k, 8.5f * k, 13.1f * k + w, 20f * k), r, r, fill);
            cv.drawRoundRect(new RectF(17.9f * k, 4.5f * k, 17.9f * k + w, 20f * k), r, r, fill);
        }

        private void drawWifi(Canvas cv, float k) {
            cv.drawArc(new RectF(2.5f * k, 5.5f * k, 21.5f * k, 24.5f * k), -135, 90, false, stroke);
            cv.drawArc(new RectF(6.2f * k, 9.2f * k, 17.8f * k, 20.8f * k), -135, 90, false, stroke);
            cv.drawArc(new RectF(9.6f * k, 12.8f * k, 14.4f * k, 17.6f * k), -135, 90, false, stroke);
            cv.drawCircle(12f * k, 18.8f * k, 1.5f * k, fill);
        }

        private void drawPlay(Canvas cv, float k) {
            Path p = new Path();
            p.moveTo(7.5f * k, 4.8f * k);
            p.lineTo(19.5f * k, 12f * k);
            p.lineTo(7.5f * k, 19.2f * k);
            p.close();
            cv.drawPath(p, fill);
        }

        private void drawPin(Canvas cv, float k) {
            Path p = new Path();
            p.moveTo(12f * k, 21f * k);
            p.cubicTo(12f * k, 21f * k, 18.5f * k, 14.8f * k, 18.5f * k, 9.8f * k);
            p.arcTo(new RectF(5.5f * k, 3.3f * k, 18.5f * k, 16.3f * k), 0, -180, false);
            p.cubicTo(5.5f * k, 14.8f * k, 12f * k, 21f * k, 12f * k, 21f * k);
            cv.drawPath(p, stroke);
            cv.drawCircle(12f * k, 9.8f * k, 2.2f * k, fill);
        }

        private void drawStop(Canvas cv, float k) {
            cv.drawRoundRect(new RectF(5.5f * k, 5.5f * k, 18.5f * k, 18.5f * k), 2.5f * k, 2.5f * k, fill);
        }

        private void drawSpeed(Canvas cv, float k) {
            cv.drawArc(new RectF(3.5f * k, 4.5f * k, 20.5f * k, 21.5f * k), 145, 250, false, stroke);
            cv.drawLine(12f * k, 13.5f * k, 16.8f * k, 8.5f * k, stroke);
            cv.drawCircle(12f * k, 13.5f * k, 1.8f * k, fill);
        }

        private void drawPing(Canvas cv, float k) {
            cv.drawCircle(12f * k, 12f * k, 8.5f * k, stroke);
            cv.drawCircle(12f * k, 12f * k, 4.5f * k, stroke);
            cv.drawCircle(12f * k, 12f * k, 1.5f * k, fill);
        }

        private void drawDns(Canvas cv, float k) {
            cv.drawCircle(12f * k, 12f * k, 8.5f * k, stroke);
            cv.drawOval(new RectF(8f * k, 3.5f * k, 16f * k, 20.5f * k), stroke);
            cv.drawLine(3.8f * k, 12f * k, 20.2f * k, 12f * k, stroke);
        }

        private void drawTrace(Canvas cv, float k) {
            cv.drawCircle(5.5f * k, 6f * k, 2.2f * k, stroke);
            cv.drawCircle(18.5f * k, 12f * k, 2.2f * k, stroke);
            cv.drawCircle(6.5f * k, 18.5f * k, 2.2f * k, stroke);
            cv.drawLine(7.5f * k, 7f * k, 16.3f * k, 11f * k, stroke);
            cv.drawLine(16.3f * k, 13f * k, 8.5f * k, 17.5f * k, stroke);
        }

        private void drawPort(Canvas cv, float k) {
            cv.drawRoundRect(new RectF(4f * k, 5f * k, 20f * k, 19f * k), 2.5f * k, 2.5f * k, stroke);
            cv.drawLine(8f * k, 10f * k, 10.5f * k, 12f * k, stroke);
            cv.drawLine(10.5f * k, 12f * k, 8f * k, 14f * k, stroke);
            cv.drawLine(12.5f * k, 14f * k, 16f * k, 14f * k, stroke);
        }

        private void drawHttp(Canvas cv, float k) {
            Path l = new Path();
            l.moveTo(8.5f * k, 7f * k);
            l.lineTo(4f * k, 12f * k);
            l.lineTo(8.5f * k, 17f * k);
            cv.drawPath(l, stroke);
            Path r = new Path();
            r.moveTo(15.5f * k, 7f * k);
            r.lineTo(20f * k, 12f * k);
            r.lineTo(15.5f * k, 17f * k);
            cv.drawPath(r, stroke);
            cv.drawLine(13.5f * k, 6.2f * k, 10.5f * k, 17.8f * k, stroke);
        }

        private void drawStack(Canvas cv, float k) {
            Path p1 = new Path();
            p1.moveTo(12f * k, 4f * k);
            p1.lineTo(20f * k, 8.5f * k);
            p1.lineTo(12f * k, 13f * k);
            p1.lineTo(4f * k, 8.5f * k);
            p1.close();
            cv.drawPath(p1, stroke);
            Path p2 = new Path();
            p2.moveTo(4f * k, 12.5f * k);
            p2.lineTo(12f * k, 17f * k);
            p2.lineTo(20f * k, 12.5f * k);
            cv.drawPath(p2, stroke);
            Path p3 = new Path();
            p3.moveTo(4f * k, 16.5f * k);
            p3.lineTo(12f * k, 21f * k);
            p3.lineTo(20f * k, 16.5f * k);
            cv.drawPath(p3, stroke);
        }

        private void drawInfo(Canvas cv, float k) {
            cv.drawCircle(12f * k, 12f * k, 8.5f * k, stroke);
            cv.drawCircle(12f * k, 8.2f * k, 1.1f * k, fill);
            cv.drawLine(12f * k, 11.2f * k, 12f * k, 16.5f * k, stroke);
        }

        private void drawSliders(Canvas cv, float k) {
            cv.drawLine(4f * k, 7f * k, 20f * k, 7f * k, stroke);
            cv.drawCircle(9f * k, 7f * k, 2.2f * k, fill);
            cv.drawLine(4f * k, 12f * k, 20f * k, 12f * k, stroke);
            cv.drawCircle(15.5f * k, 12f * k, 2.2f * k, fill);
            cv.drawLine(4f * k, 17f * k, 20f * k, 17f * k, stroke);
            cv.drawCircle(10.5f * k, 17f * k, 2.2f * k, fill);
        }

        private void drawShield(Canvas cv, float k) {
            Path s = new Path();
            s.moveTo(12f * k, 3f * k);
            s.lineTo(19f * k, 6f * k);
            s.lineTo(19f * k, 12f * k);
            s.cubicTo(19f * k, 16.5f * k, 16f * k, 19.6f * k, 12f * k, 21f * k);
            s.cubicTo(8f * k, 19.6f * k, 5f * k, 16.5f * k, 5f * k, 12f * k);
            s.lineTo(5f * k, 6f * k);
            s.close();
            cv.drawPath(s, stroke);
        }

        private void drawSwitch(Canvas cv, float k) {
            // 双向切换箭头（代表运营商/链路切换）
            cv.drawLine(4.5f * k, 8.5f * k, 19.5f * k, 8.5f * k, stroke);
            Path p1 = new Path();
            p1.moveTo(15.5f * k, 4.8f * k);
            p1.lineTo(19.5f * k, 8.5f * k);
            p1.lineTo(15.5f * k, 12.2f * k);
            cv.drawPath(p1, stroke);

            cv.drawLine(19.5f * k, 15.5f * k, 4.5f * k, 15.5f * k, stroke);
            Path p2 = new Path();
            p2.moveTo(8.5f * k, 11.8f * k);
            p2.lineTo(4.5f * k, 15.5f * k);
            p2.lineTo(8.5f * k, 19.2f * k);
            cv.drawPath(p2, stroke);
        }

        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); fill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { stroke.setColorFilter(cf); fill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
