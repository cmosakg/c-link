package com.cmos.netdiag.ui;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.cmos.netdiag.MainActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * 极客工具箱：把 10 个单点排查工具收纳成 2 列清爽卡片网格，
 * 平时不占顶栏，需要深挖某层网络问题时再点进去。
 */
public final class ToolboxPage extends Page {

    private static final class Entry {
        final int icon;
        final int color;
        final String name;
        final String desc;
        final Page page;
        final boolean common;

        Entry(int icon, int color, String name, String desc, Page page, boolean common) {
            this.icon = icon;
            this.color = color;
            this.name = name;
            this.desc = desc;
            this.page = page;
            this.common = common;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private FrameLayout root;
    private ScrollView gridView;
    private LinearLayout gridBody;
    private int lastCols = 0;
    private LinearLayout detailWrap;
    private TextView detailTitle;
    private FrameLayout detailContent;
    private Page activeSub;

    public ToolboxPage(MainActivity act) {
        super(act);
        // 一、无线与测速（2×2 对称）
        entries.add(new Entry(Icons.CELL,    0xFF007AFF, "基站与无线", "5G/4G 小区与邻区", new RadioPage(act), true));
        entries.add(new Entry(Icons.SWITCH,  0xFFD97706, "切网测试", "切运营商断网时长", new SwitchPage(act), true));
        entries.add(new Entry(Icons.SPEED,   0xFF16A34A, "带宽测速", "iperf3 / HTTP", new SpeedPage(act), true));
        entries.add(new Entry(Icons.WIFI,    0xFF0284C7, "Wi-Fi 分析", "信道与周边 AP", new WifiPage(act), true));

        // 二、协议与链路（3×2 对称，零重复）
        entries.add(new Entry(Icons.PING,    0xFF2563EB, "Ping 探测", "延迟与丢包", new PingPage(act), false));
        entries.add(new Entry(Icons.DNS,     0xFF7C3AED, "DNS 对比", "测速与防劫持", new DnsPage(act), false));
        entries.add(new Entry(Icons.TRACE,   0xFFD97706, "路由追踪", "逐跳路径延迟", new TracePage(act), false));
        entries.add(new Entry(Icons.PORT,    0xFFE11D48, "端口扫描", "TCP 端口探测", new PortPage(act), false));
        entries.add(new Entry(Icons.HTTP,    0xFF0D9488, "HTTP / TLS", "首字节与证书", new HttpPage(act), false));
        entries.add(new Entry(Icons.STACK,   0xFF4F46E5, "本机与 MTU", "连接 / 网络栈 / MTU", new LinkPage(act), false));
    }

    @Override
    public String title() {
        return "工具";
    }

    @Override
    public View onCreate() {
        root = new FrameLayout(act);
        root.setBackgroundColor(Ui.BG);

        gridView = Ui.page(act);
        gridBody = Ui.body(gridView);
        rebuildGrid(true);

        // 子页面容器（带顶部返回条）
        detailWrap = new LinearLayout(act);
        detailWrap.setOrientation(LinearLayout.VERTICAL);
        detailWrap.setBackgroundColor(Ui.BG);
        detailWrap.setVisibility(View.GONE);

        LinearLayout nav = new LinearLayout(act);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(Ui.dp(act, 14), Ui.dp(act, 8), Ui.dp(act, 14), Ui.dp(act, 8));
        nav.setBackgroundColor(Ui.CARD);

        TextView back = Ui.text(act, "← 工具箱", 13.5f, Ui.ACCENT);
        back.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        back.setPadding(0, Ui.dp(act, 4), Ui.dp(act, 14), Ui.dp(act, 4));
        back.setOnClickListener(v -> closeSub());
        nav.addView(back);

        detailTitle = Ui.text(act, "", 14.5f, Ui.TEXT);
        detailTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        nav.addView(detailTitle);

        detailWrap.addView(nav);
        View line = new View(act);
        line.setBackgroundColor(Ui.STROKE);
        detailWrap.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        detailContent = new FrameLayout(act);
        detailWrap.addView(detailContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(gridView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(detailWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return root;
    }

    private int gridCols() {
        int avail = Ui.screenWidthDp(act) - (Ui.useSideRail(act) ? 84 : 0);
        if (avail >= 860) return 4;
        if (avail >= 580) return 3;
        return 2;
    }

    private void rebuildGrid(boolean force) {
        if (gridBody == null) return;
        Ui.applyPagePadding(gridView, 1040);
        int cols = gridCols();
        if (!force && cols == lastCols) return;
        lastCols = cols;
        gridBody.removeAllViews();
        addSection(gridBody, "无线与测速", true, cols);
        gridBody.addView(Ui.spacer(act, 6));
        addSection(gridBody, "协议与链路", false, cols);
    }

    private void addSection(LinearLayout parent, String label, boolean common, int cols) {
        TextView h = Ui.label(act, label);
        h.setPadding(Ui.dp(act, 2), Ui.dp(act, 2), 0, Ui.dp(act, 8));
        parent.addView(h);

        List<Entry> list = new ArrayList<>();
        for (Entry e : entries) {
            if (e.common == common) list.add(e);
        }
        int halfGap = Ui.dp(act, 5);
        for (int i = 0; i < list.size(); i += cols) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Ui.dp(act, 10);

            for (int c = 0; c < cols; c++) {
                View cell = (i + c < list.size()) ? tile(list.get(i + c)) : new View(act);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) clp.leftMargin = halfGap;
                if (c < cols - 1) clp.rightMargin = halfGap;
                row.addView(cell, clp);
            }
            parent.addView(row, rlp);
        }
    }

    private View tile(final Entry e) {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.ripple(Ui.round(Ui.CARD, 16, act, 0xFFEDF0F5), Ui.RIPPLE_LIGHT));
        c.setElevation(Ui.dp(act, 1f));
        int p = Ui.dp(act, 14);
        c.setPadding(p, p, p, p);

        android.widget.ImageView badge = Icons.badge(act, e.icon, e.color, 34, 18);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34));
        blp.bottomMargin = Ui.dp(act, 9);
        c.addView(badge, blp);

        TextView t = Ui.text(act, e.name, 14.5f, Ui.TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        c.addView(t);
        c.addView(Ui.spacer(act, 3));
        c.addView(Ui.text(act, e.desc, 11.5f, Ui.SUB));

        c.setClickable(true);
        c.setOnClickListener(v -> openSub(e));
        return c;
    }

    private void openSub(Entry e) {
        activeSub = e.page;
        detailTitle.setText(e.name);
        detailContent.removeAllViews();
        detailContent.addView(e.page.get(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        gridView.setVisibility(View.GONE);
        detailWrap.setVisibility(View.VISIBLE);
        e.page.onLayoutChanged();
        e.page.onShow();
    }

    @Override
    public void onLayoutChanged() {
        rebuildGrid(false);
        if (activeSub != null) activeSub.onLayoutChanged();
    }

    public void openRadioMonitor() {
        openByClass(RadioPage.class);
    }

    public void openSwitchTest() {
        openByClass(SwitchPage.class);
    }

    public void openSpeedTest() {
        openByClass(SpeedPage.class);
    }

    private void openByClass(Class<?> cls) {
        get();
        for (Entry e : entries) {
            if (cls.isInstance(e.page)) {
                openSub(e);
                return;
            }
        }
    }

    public boolean closeSub() {
        if (activeSub == null) return false;
        activeSub.onHide();
        activeSub = null;
        detailContent.removeAllViews();
        detailWrap.setVisibility(View.GONE);
        gridView.setVisibility(View.VISIBLE);
        return true;
    }

    @Override
    public void onShow() {
        if (activeSub != null) activeSub.onShow();
    }

    @Override
    public void onHide() {
        if (activeSub != null) activeSub.onHide();
    }
}
