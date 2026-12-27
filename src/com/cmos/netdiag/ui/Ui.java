package com.cmos.netdiag.ui;

import com.cmos.netdiag.MainActivity;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 纯代码构建的极简浅色卡片 UI 设计系统（白底高对比度，车载强光清晰易读） */
public final class Ui {

    public static final int BG = 0xFFF2F4F7;
    public static final int BG2 = 0xFFF5F7FA;
    public static final int CARD = 0xFFFFFFFF;
    public static final int CARD_HI = 0xFFEEF2F6;
    public static final int STROKE = 0xFFE5EAF0;
    public static final int TEXT = 0xFF111827;
    public static final int SUB = 0xFF6B7280;
    public static final int ACCENT = 0xFF007AFF;
    public static final int ACCENT_DEEP = 0xFF0062D6;
    public static final int ON_ACCENT = 0xFFFFFFFF;
    public static final int OK = 0xFF16A34A;
    public static final int WARN = 0xFFD97706;
    public static final int FAIL = 0xFFDC2626;
    public static final int INFO = 0xFF2563EB;
    public static final int PURPLE = 0xFF7C3AED;
    public static final int RIPPLE_LIGHT = 0x12000000;
    public static final int RIPPLE_ON_ACCENT = 0x26FFFFFF;

    private Ui() {}

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    /** 当前窗口可用宽度（dp），平板横屏/分屏时自动跟随窗口实际尺寸 */
    public static int screenWidthDp(Context c) {
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        if (dm.density <= 0) return 360;
        return Math.round(dm.widthPixels / dm.density);
    }

    public static int screenHeightDp(Context c) {
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        if (dm.density <= 0) return 640;
        return Math.round(dm.heightPixels / dm.density);
    }

    public static boolean isLandscape(Context c) {
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        return dm.widthPixels > dm.heightPixels;
    }

    /** 是否启用平板横屏侧边导航栏（Navigation Rail） */
    public static boolean useSideRail(Context c) {
        return isLandscape(c) && screenWidthDp(c) >= 680;
    }

    /** 路测页是否启用横屏双栏仪表盘（减去左侧 84dp 导航后仍有充足双栏空间） */
    public static boolean useTwoPane(Context c) {
        return isLandscape(c) && screenWidthDp(c) >= 720;
    }

    /**
     * 为滚动页应用响应式左右边距：
     * 窄屏保持 14dp；平板/横屏宽屏按 maxWidthDp 居中，避免卡片拉伸成超长细条。
     */
    public static void applyPagePadding(ScrollView sv, int maxWidthDp) {
        if (sv == null) return;
        LinearLayout inner = body(sv);
        if (inner == null) return;
        Context c = sv.getContext();
        int totalDp = screenWidthDp(c) - (useSideRail(c) ? 84 : 0);
        int sideDp = 14;
        if (totalDp > maxWidthDp + 28) {
            sideDp = Math.max(20, (totalDp - maxWidthDp) / 2);
        } else if (totalDp >= 600) {
            sideDp = 20;
        }
        inner.setPadding(dp(c, sideDp), dp(c, 8), dp(c, sideDp), dp(c, 32));
    }

    /** 限制平板横屏下弹窗最大宽度，保持居中精致不拉爆 */
    public static void clampDialogWidth(android.app.Dialog dlg, Context c) {
        if (dlg == null || dlg.getWindow() == null) return;
        int availDp = screenWidthDp(c);
        if (availDp >= 520) {
            dlg.getWindow().setLayout(dp(c, Math.min(460, availDp - 48)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    public static GradientDrawable round(int fill, float radiusDp, Context c, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) d.setStroke(dp(c, 1), stroke);
        return d;
    }

    /** 科技感双色水平渐变圆角背景 */
    public static GradientDrawable gradient(int startColor, int endColor, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{startColor, endColor});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    /** 给任意背景包一层原生水波纹反馈（RippleDrawable） */
    public static Drawable ripple(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    /** 内嵌柔灰指标底框（用于 KPI 格、图表、弹窗摘要区，无生硬粗边框） */
    public static GradientDrawable kpiSurface(Context c) {
        return round(BG2, 13, c, 0);
    }

    /** 分段控制器的浅灰底槽 */
    public static GradientDrawable segTrack(Context c) {
        return round(0xFFE7ECF2, 12, c, 0);
    }

    /** 分段控制器的纯白选中块 */
    public static GradientDrawable segActive(Context c) {
        return round(CARD, 9, c, 0x10000000);
    }

    /** 实体圆角开关（iOS 风格，替代「已开启/已关闭」文字） */
    public static FrameLayout toggleSwitch(Context c, boolean checked) {
        FrameLayout track = new FrameLayout(c);
        int w = dp(c, 46);
        int h = dp(c, 26);
        track.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        int pad = dp(c, 3);
        track.setPadding(pad, pad, pad, pad);

        View thumb = new View(c);
        int tsz = dp(c, 20);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(tsz, tsz);
        tlp.gravity = Gravity.CENTER_VERTICAL | (checked ? Gravity.END : Gravity.START);
        thumb.setBackground(round(0xFFFFFFFF, 99, c, 0));
        thumb.setElevation(dp(c, 1.5f));
        track.addView(thumb, tlp);

        setToggleChecked(track, checked);
        return track;
    }

    public static void setToggleChecked(FrameLayout track, boolean checked) {
        if (track == null) return;
        Context c = track.getContext();
        track.setBackground(round(checked ? ACCENT : 0xFFD1D5DB, 99, c, 0));
        if (track.getChildCount() > 0) {
            View thumb = track.getChildAt(0);
            FrameLayout.LayoutParams tlp = (FrameLayout.LayoutParams) thumb.getLayoutParams();
            tlp.gravity = Gravity.CENTER_VERTICAL | (checked ? Gravity.END : Gravity.START);
            thumb.setLayoutParams(tlp);
        }
    }

    /** 带矢量图标的主按钮（蓝色纯洁质感 + 水波纹） */
    public static LinearLayout primaryWithIcon(Context c, int iconId, String label, Runnable onClick) {
        LinearLayout btn = new LinearLayout(c);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        btn.setBackground(ripple(gradient(ACCENT, ACCENT_DEEP, 14, c), RIPPLE_ON_ACCENT));
        btn.setElevation(dp(c, 1.5f));
        btn.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 6);
        lp.bottomMargin = dp(c, 8);
        btn.setLayoutParams(lp);

        android.widget.ImageView iv = Icons.view(c, iconId, ON_ACCENT, 18);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.rightMargin = dp(c, 8);
        btn.addView(iv, ilp);

        TextView tv = text(c, label, 15.5f, ON_ACCENT);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        btn.addView(tv);
        btn.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return btn;
    }

    /** 精致状态微胶囊（圆点 + 文字，用于护盾条、状态灯） */
    public static TextView chipDot(Context c, String label, int color) {
        TextView t = text(c, "● " + label, 11, color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(c, 9), dp(c, 4), dp(c, 9), dp(c, 4));
        t.setBackground(round(blend(color, 0.11f), 99, c, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(c, 6);
        t.setLayoutParams(lp);
        return t;
    }

    public static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(dp(c, 3), 1f);
        return t;
    }

    public static TextView mono(Context c, String s, float sp, int color) {
        TextView t = text(c, s, sp, color);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        return t;
    }

    public static TextView label(Context c, String s) {
        TextView t = text(c, s, 12, SUB);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    public static TextView h1(Context c, String s) {
        TextView t = text(c, s, 19, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    public static TextView h2(Context c, String s) {
        TextView t = text(c, s, 15, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** 纯白无框感卡片容器（柔和阴影 + 18dp 圆角） */
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(CARD, 18, c, 0xFFEDF0F5));
        l.setElevation(dp(c, 1f));
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 12);
        l.setLayoutParams(lp);
        return l;
    }

    /** 页面根容器（自动适配平板与横屏居中宽度） */
    public static ScrollView page(Context c) {
        ScrollView sv = new ScrollView(c);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        LinearLayout inner = new LinearLayout(c);
        inner.setOrientation(LinearLayout.VERTICAL);
        sv.addView(inner, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.setTag(inner);
        applyPagePadding(sv, 760);
        return sv;
    }

    public static LinearLayout body(ScrollView sv) {
        return (LinearLayout) sv.getTag();
    }

    /** 键值行 */
    public static View kv(Context c, String k, String v) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(c, 5), 0, dp(c, 5));
        TextView kk = text(c, k, 13, SUB);
        kk.setSingleLine(false);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.42f);
        TextView vv = text(c, v == null ? "-" : v, 13, TEXT);
        vv.setTextIsSelectable(true);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.58f);
        row.addView(kk, klp);
        row.addView(vv, vlp);
        return row;
    }

    /** 胶囊按钮（柔底无框 + 涟漪反馈） */
    public static TextView pill(Context c, String label, int color, Runnable onClick) {
        TextView t = text(c, label, 12.5f, color);
        t.setPadding(dp(c, 12), dp(c, 7), dp(c, 12), dp(c, 7));
        int bg = color == SUB ? CARD_HI : blend(color, 0.11f);
        GradientDrawable d = round(bg, 99, c, 0);
        t.setBackground(ripple(d, color == SUB ? RIPPLE_LIGHT : blend(color, 0.22f)));
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(c, 8);
        t.setLayoutParams(lp);
        t.setClickable(true);
        t.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return t;
    }

    /** 主按钮（简洁蓝渐变 + 白字） */
    public static TextView primary(Context c, String label, Runnable onClick) {
        TextView t = text(c, label, 14.5f, ON_ACCENT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 13), dp(c, 16), dp(c, 13));
        t.setBackground(ripple(gradient(ACCENT, ACCENT_DEEP, 13, c), RIPPLE_ON_ACCENT));
        t.setElevation(dp(c, 1f));
        t.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 8);
        lp.bottomMargin = dp(c, 6);
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return t;
    }

    public static TextView ghost(Context c, String label, Runnable onClick) {
        TextView t = text(c, label, 14, TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        t.setBackground(ripple(round(CARD_HI, 13, c, 0), RIPPLE_LIGHT));
        t.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 6);
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return t;
    }

    public static EditText input(Context c, String hint, String def) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(def);
        e.setTextSize(14);
        e.setTextColor(TEXT);
        e.setHintTextColor(0xFF9CA3AF);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setBackground(round(BG2, 11, c, STROKE));
        e.setPadding(dp(c, 13), dp(c, 11), dp(c, 13), dp(c, 11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 8);
        e.setLayoutParams(lp);
        return e;
    }

    /** 横向按钮条 */
    public static HorizontalScrollView hbar(Context c, View... items) {
        HorizontalScrollView h = new HorizontalScrollView(c);
        h.setHorizontalScrollBarEnabled(false);
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setPadding(0, dp(c, 2), 0, dp(c, 2));
        for (View v : items) l.addView(v);
        h.addView(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 10);
        h.setLayoutParams(lp);
        return h;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(STROKE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.7f)));
        lp.topMargin = dp(c, 8);
        lp.bottomMargin = dp(c, 8);
        v.setLayoutParams(lp);
        return v;
    }

    public static View spacer(Context c, int h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, h)));
        return v;
    }

    /** 状态徽标 */
    public static TextView badge(Context c, String text, int color) {
        TextView t = text(c, text, 11.5f, color);
        t.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        t.setBackground(round(blend(color, 0.15f), 8, c, 0));
        return t;
    }

    public static int blend(int color, float alpha) {
        int a = (int) (alpha * 255);
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    public static int levelColor(int level) {
        switch (level) {
            case 0: return OK;
            case 1: return WARN;
            case 2: return FAIL;
            default: return INFO;
        }
    }
}
