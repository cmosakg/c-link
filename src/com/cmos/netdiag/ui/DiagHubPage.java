package com.cmos.netdiag.ui;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.CarNet;

/**
 * 诊断中心：合并「上网诊断」与「车机诊断」，顶部两档切换。
 *
 * 进入时自动识别当前网络：若连着无外网 Wi-Fi 或车厂热点，温和提示切到「车机诊断」，
 * 避免拿公网诊断去测车机热点导致全盘误报。
 */
public final class DiagHubPage extends Page {

    private final DiagPage netPage;
    private final CarPage carPage;
    private FrameLayout holder;
    private LinearLayout segWrap;
    private TextView tabNet, tabCar;
    private LinearLayout smartBar;
    private TextView smartText;
    private int mode = 0; // 0 = 上网诊断, 1 = 车机诊断

    public DiagHubPage(MainActivity act) {
        super(act);
        this.netPage = new DiagPage(act);
        this.carPage = new CarPage(act);
    }

    @Override
    public String title() {
        return "诊断";
    }

    @Override
    public View onCreate() {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        // 顶部两档切换栏
        segWrap = new LinearLayout(act);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setPadding(Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4));
        segWrap.setBackground(Ui.segTrack(act));
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.setMargins(Ui.dp(act, 14), Ui.dp(act, 4), Ui.dp(act, 14), Ui.dp(act, 8));

        tabNet = segBtn("上网诊断", () -> switchMode(0));
        tabCar = segBtn("车机诊断", () -> switchMode(1));
        segWrap.addView(tabNet, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(tabCar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(segWrap, swlp);

        // 智能场景提示条（仅在当前模式与网络形态不匹配时出现）
        smartBar = new LinearLayout(act);
        smartBar.setOrientation(LinearLayout.HORIZONTAL);
        smartBar.setGravity(Gravity.CENTER_VERTICAL);
        smartBar.setBackground(Ui.round(Ui.blend(Ui.INFO, 0.14f), 10, act, Ui.blend(Ui.INFO, 0.35f)));
        smartBar.setPadding(Ui.dp(act, 12), Ui.dp(act, 8), Ui.dp(act, 12), Ui.dp(act, 8));
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.setMargins(Ui.dp(act, 14), 0, Ui.dp(act, 14), Ui.dp(act, 6));
        smartText = Ui.text(act, "", 12, Ui.INFO);
        smartBar.addView(smartText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView go = Ui.text(act, "切换", 12, Ui.ACCENT);
        go.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        go.setPadding(Ui.dp(act, 10), Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4));
        smartBar.addView(go);
        smartBar.setOnClickListener(v -> switchMode(mode == 0 ? 1 : 0));
        smartBar.setVisibility(View.GONE);
        root.addView(smartBar, sblp);

        holder = new FrameLayout(act);
        root.addView(holder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        switchMode(0);
        onLayoutChanged();
        return root;
    }

    @Override
    public void onLayoutChanged() {
        netPage.onLayoutChanged();
        carPage.onLayoutChanged();
        if (segWrap == null) return;
        int totalDp = Ui.screenWidthDp(act) - (Ui.useSideRail(act) ? 84 : 0);
        int sideDp = totalDp > 788 ? Math.max(20, (totalDp - 760) / 2) : (totalDp >= 600 ? 20 : 14);
        int sidePx = Ui.dp(act, sideDp);
        LinearLayout.LayoutParams swlp = (LinearLayout.LayoutParams) segWrap.getLayoutParams();
        if (swlp != null) {
            swlp.leftMargin = sidePx;
            swlp.rightMargin = sidePx;
            segWrap.setLayoutParams(swlp);
        }
        if (smartBar != null && smartBar.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams sblp = (LinearLayout.LayoutParams) smartBar.getLayoutParams();
            sblp.leftMargin = sidePx;
            sblp.rightMargin = sidePx;
            smartBar.setLayoutParams(sblp);
        }
    }

    private TextView segBtn(String label, Runnable onTap) {
        TextView t = Ui.text(act, label, 13.5f, Ui.SUB);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(act, 9), 0, Ui.dp(act, 9));
        t.setClickable(true);
        t.setOnClickListener(v -> onTap.run());
        return t;
    }

    private void switchMode(int m) {
        if (holder.getChildCount() > 0) {
            (mode == 0 ? netPage : carPage).onHide();
        }
        mode = m;
        paintSeg(tabNet, mode == 0);
        paintSeg(tabCar, mode == 1);

        Page p = mode == 0 ? netPage : carPage;
        holder.removeAllViews();
        holder.addView(p.get(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onShow();
        checkSmartHint();
    }

    private void paintSeg(TextView t, boolean on) {
        t.setTextColor(on ? Ui.TEXT : Ui.SUB);
        t.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        t.setBackground(on ? Ui.segActive(act) : Ui.round(0x00000000, 9, act, 0));
        t.setElevation(on ? Ui.dp(act, 1f) : 0f);
    }

    private void checkSmartHint() {
        try {
            CarNet.Env e = CarNet.detect(act);
            if (mode == 0 && e.wifi && (!e.vendor.isEmpty() || !e.hasInternet)) {
                String why = !e.vendor.isEmpty()
                        ? "检测到车机热点（" + e.vendor + "），建议用「车机诊断」"
                        : "当前 Wi-Fi 无外网，若是车机热点建议切到「车机诊断」";
                smartText.setText(why);
                smartBar.setVisibility(View.VISIBLE);
                return;
            }
            smartBar.setVisibility(View.GONE);
        } catch (Throwable ignore) {
            smartBar.setVisibility(View.GONE);
        }
    }

    @Override
    public void onShow() {
        if (holder != null) {
            (mode == 0 ? netPage : carPage).onShow();
            checkSmartHint();
        }
    }

    @Override
    public void onHide() {
        if (holder != null) {
            (mode == 0 ? netPage : carPage).onHide();
        }
    }
}
