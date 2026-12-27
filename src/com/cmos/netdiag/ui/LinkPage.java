package com.cmos.netdiag.ui;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.Mtu;

/**
 * 本机与 MTU 合集页：合并「连接详情」「网络栈」「路径 MTU」，消除工具箱里的重复入口。
 */
public final class LinkPage extends Page {

    private final InfoPage infoPage;
    private final StackPage stackPage;
    private ScrollView mtuScroll;
    private EditText mtuHost;
    private LinearLayout mtuOut;
    private volatile boolean mtuBusy;

    private FrameLayout holder;
    private LinearLayout segWrap;
    private TextView tabInfo, tabStack, tabMtu;
    private int mode = 0;

    public LinkPage(MainActivity act) {
        super(act);
        this.infoPage = new InfoPage(act);
        this.stackPage = new StackPage(act);
    }

    @Override
    public String title() {
        return "本机与 MTU";
    }

    @Override
    public View onCreate() {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        segWrap = new LinearLayout(act);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setPadding(Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4));
        segWrap.setBackground(Ui.segTrack(act));
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.setMargins(Ui.dp(act, 14), Ui.dp(act, 8), Ui.dp(act, 14), Ui.dp(act, 6));

        tabInfo = segBtn("连接详情", () -> switchMode(0));
        tabStack = segBtn("网络栈", () -> switchMode(1));
        tabMtu = segBtn("路径 MTU", () -> switchMode(2));
        segWrap.addView(tabInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(tabStack, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(tabMtu, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(segWrap, swlp);

        holder = new FrameLayout(act);
        root.addView(holder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        buildMtuView();
        switchMode(0);
        onLayoutChanged();
        return root;
    }

    private void buildMtuView() {
        mtuScroll = Ui.page(act);
        LinearLayout b = Ui.body(mtuScroll);
        LinearLayout mc = Ui.card(act);
        b.addView(mc);
        mc.addView(Ui.h2(act, "路径 MTU 探测"));
        mc.addView(Ui.spacer(act, 8));
        mtuHost = Ui.input(act, "目标 IP 或域名", "223.5.5.5");
        mc.addView(mtuHost);
        mc.addView(Ui.primary(act, "开始探测", this::runMtu));
        mtuOut = new LinearLayout(act);
        mtuOut.setOrientation(LinearLayout.VERTICAL);
        mc.addView(mtuOut);
    }

    private void runMtu() {
        if (mtuBusy) return;
        String h = mtuHost.getText().toString().trim();
        if (h.isEmpty()) { act.toast("请输入目标"); return; }
        mtuBusy = true;
        mtuOut.removeAllViews();
        mtuOut.addView(Ui.text(act, "探测中…", 12.5f, Ui.SUB));
        act.async(() -> {
            final Mtu.Result r = Mtu.probe(h, 1500);
            act.ui(() -> {
                mtuBusy = false;
                mtuOut.removeAllViews();
                TextView v = Ui.text(act, r.text(), 14.5f,
                        r.error != null ? Ui.FAIL : r.mtu >= 1400 ? Ui.OK : Ui.WARN);
                v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                mtuOut.addView(v);
                mtuOut.addView(Ui.spacer(act, 6));
                for (String l : r.log) {
                    mtuOut.addView(Ui.text(act, "· " + l, 11.5f, Ui.SUB));
                }
            });
        });
    }

    private TextView segBtn(String label, Runnable onTap) {
        TextView t = Ui.text(act, label, 13, Ui.SUB);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(act, 8), 0, Ui.dp(act, 8));
        t.setClickable(true);
        t.setOnClickListener(v -> onTap.run());
        return t;
    }

    private void switchMode(int m) {
        mode = m;
        paintSeg(tabInfo, mode == 0);
        paintSeg(tabStack, mode == 1);
        paintSeg(tabMtu, mode == 2);

        holder.removeAllViews();
        if (mode == 0) {
            holder.addView(infoPage.get(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            infoPage.onShow();
        } else if (mode == 1) {
            holder.addView(stackPage.get(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            stackPage.onShow();
        } else {
            holder.addView(mtuScroll, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    private void paintSeg(TextView t, boolean on) {
        t.setTextColor(on ? Ui.TEXT : Ui.SUB);
        t.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        t.setBackground(on ? Ui.segActive(act) : Ui.round(0x00000000, 9, act, 0));
        t.setElevation(on ? Ui.dp(act, 1f) : 0f);
    }

    @Override
    public void onLayoutChanged() {
        infoPage.onLayoutChanged();
        stackPage.onLayoutChanged();
        if (mtuScroll != null) Ui.applyPagePadding(mtuScroll, 760);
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
    }

    @Override
    public void onShow() {
        if (mode == 0) infoPage.onShow();
        else if (mode == 1) stackPage.onShow();
    }
}
