package com.cmos.netdiag;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cmos.netdiag.core.License;
import com.cmos.netdiag.core.NetInfo;
import com.cmos.netdiag.route.NetLink;
import com.cmos.netdiag.route.RouteTrack;
import com.cmos.netdiag.route.SwitchTrack;
import com.cmos.netdiag.ui.DataPage;
import com.cmos.netdiag.ui.DiagHubPage;
import com.cmos.netdiag.ui.Icons;
import com.cmos.netdiag.ui.Page;
import com.cmos.netdiag.ui.RoutePage;
import com.cmos.netdiag.ui.ToolboxPage;
import com.cmos.netdiag.ui.Ui;
import com.cmos.netdiag.ui.UpdateDialog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 主界面：以「路测」为首页的自适应 4 栏架构。
 *
 * - 手机 / 竖屏：底部 4 Tab 导航栏；
 * - 华为平板 / 宽屏横屏（>=680dp）：自动切为左侧 84dp 垂直导航栏（Navigation Rail），
 *   把纵向空间完整留给路测双栏仪表盘与诊断内容，并正确适配状态栏、挖孔与底部 Dock 安全区。
 */
public class MainActivity extends Activity {

    private static final String UI_PREF = "ui_nav";

    private final ExecutorService bg = Executors.newCachedThreadPool();
    private LinearLayout root;
    private LinearLayout mainShell;
    private FrameLayout content;
    private LinearLayout navBar;
    private View navDivider;
    private final List<Page> pages = new ArrayList<>();
    private final int[] navIconIds = {
            Icons.NAV_ROUTE, Icons.NAV_DIAG, Icons.NAV_TOOLS, Icons.NAV_DATA
    };
    private ToolboxPage toolboxPage;
    private int current = -1;
    private boolean railMode = false;
    private TextView subtitle;
    private TextView liveBadge;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable statusPulse = new Runnable() {
        @Override
        public void run() {
            refreshLiveBanner();
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setStatusBarColor(Ui.BG);
        w.setNavigationBarColor(Ui.CARD);
        w.setFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        if (Build.VERSION.SDK_INT >= 30) {
            w.getDecorView().post(() -> {
                android.view.WindowInsetsController ic = w.getInsetsController();
                if (ic != null) {
                    int flags = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ic.setSystemBarsAppearance(flags, flags);
                }
            });
        }

        toolboxPage = new ToolboxPage(this);
        pages.add(new RoutePage(this));
        pages.add(new DiagHubPage(this));
        pages.add(toolboxPage);
        pages.add(new DataPage(this));

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        setupSafeInsets();

        // ---- 极简顶栏 ----
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));

        TextView logo = Ui.text(this, com.cmos.netdiag.core.Channel.APP_NAME, 20, Ui.TEXT);
        logo.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.HORIZONTAL);
        left.setGravity(Gravity.CENTER_VERTICAL);
        left.addView(logo);

        liveBadge = Ui.text(this, "", 11.5f, Ui.ON_ACCENT);
        liveBadge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        liveBadge.setPadding(Ui.dp(this, 8), Ui.dp(this, 3), Ui.dp(this, 8), Ui.dp(this, 3));
        liveBadge.setBackground(Ui.round(Ui.OK, 99, this, 0));
        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lblp.leftMargin = Ui.dp(this, 10);
        liveBadge.setVisibility(View.GONE);
        liveBadge.setOnClickListener(v -> {
            if (RouteTrack.STATE.running) {
                select(0);
            } else if (SwitchTrack.STATE.running) {
                select(2);
                if (toolboxPage != null) toolboxPage.openSwitchTest();
            }
        });
        left.addView(liveBadge, lblp);

        header.addView(left, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        subtitle = Ui.text(this, "", 11.5f, Ui.SUB);
        subtitle.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4));
        subtitle.setBackground(Ui.round(Ui.CARD, 99, this, Ui.STROKE));
        header.addView(subtitle);
        root.addView(header);

        // ---- 主壳层（竖屏：上下；平板横屏：左侧边栏 + 右主区） ----
        mainShell = new LinearLayout(this);
        mainShell.setBackgroundColor(Ui.BG);
        root.addView(mainShell, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content = new FrameLayout(this);
        content.setBackgroundColor(Ui.BG);

        navDivider = new View(this);
        navDivider.setBackgroundColor(Ui.STROKE);

        navBar = new LinearLayout(this);
        navBar.setBackgroundColor(Ui.CARD);
        for (int i = 0; i < pages.size(); i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setOnClickListener(v -> select(idx));

            ImageView ic = Icons.view(this, navIconIds[i], Ui.SUB, 20);
            LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 22), Ui.dp(this, 22));
            iclp.bottomMargin = Ui.dp(this, 3);
            TextView tv = Ui.text(this, pages.get(i).title(), 11.5f, Ui.SUB);
            tv.setGravity(Gravity.CENTER);
            item.addView(ic, iclp);
            item.addView(tv);
            navBar.addView(item);
        }

        applyNavigationMode(true);
        setContentView(root);

        int initTab = RouteTrack.STATE.running ? 0 : loadLastTab();
        select(initTab);
        requestPerms();

        // 后台静默复验过期授权，冷启动不弹窗打断路测操作
        bg.submit(() -> {
            try {
                License.Info info = License.local(this);
                if (info.active && info.stale) License.refresh(this);
            } catch (Throwable ignore) {
            }
        });

        // 启动 2.5 秒后静默检查新版本（采集中不打扰，4 小时节流）
        main.postDelayed(() -> UpdateDialog.checkAsync(this, false), 2500);
    }

    /** 适配状态栏、横屏挖孔、华为平板底部 Dock / 手势条安全区 */
    private void setupSafeInsets() {
        root.setPadding(0, statusBarHeight(), 0, 0);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
    }

    /** 根据当前窗口宽高动态切换「底部 Tab」与「平板横屏左侧栏」 */
    private void applyNavigationMode(boolean force) {
        boolean wantRail = Ui.useSideRail(this);
        if (!force && wantRail == railMode && mainShell.getChildCount() > 0) return;
        railMode = wantRail;

        mainShell.removeAllViews();
        if (railMode) {
            boolean compactH = Ui.screenHeightDp(this) < 500;
            int vPad = Ui.dp(this, compactH ? 6 : 12);
            int gap = Ui.dp(this, compactH ? 4 : 8);
            mainShell.setOrientation(LinearLayout.HORIZONTAL);
            navBar.setOrientation(LinearLayout.VERTICAL);
            navBar.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            navBar.setPadding(Ui.dp(this, 6), Ui.dp(this, compactH ? 6 : 12),
                    Ui.dp(this, 6), Ui.dp(this, compactH ? 6 : 12));
            for (int i = 0; i < navBar.getChildCount(); i++) {
                LinearLayout item = (LinearLayout) navBar.getChildAt(i);
                item.setPadding(Ui.dp(this, 4), vPad, Ui.dp(this, 4), vPad);
                LinearLayout.LayoutParams ilp = compactH
                        ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                        : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.bottomMargin = gap;
                item.setLayoutParams(ilp);
            }
            mainShell.addView(navBar, new LinearLayout.LayoutParams(
                    Ui.dp(this, 84), ViewGroup.LayoutParams.MATCH_PARENT));
            mainShell.addView(navDivider, new LinearLayout.LayoutParams(
                    1, ViewGroup.LayoutParams.MATCH_PARENT));
            mainShell.addView(content, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        } else {
            mainShell.setOrientation(LinearLayout.VERTICAL);
            navBar.setOrientation(LinearLayout.HORIZONTAL);
            navBar.setGravity(Gravity.CENTER_VERTICAL);
            navBar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 8));
            for (int i = 0; i < navBar.getChildCount(); i++) {
                LinearLayout item = (LinearLayout) navBar.getChildAt(i);
                item.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                item.setLayoutParams(ilp);
            }
            mainShell.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            mainShell.addView(navDivider, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1));
            mainShell.addView(navBar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyNavigationMode(false);
        for (Page p : pages) {
            p.onLayoutChanged();
        }
        if (root != null) root.requestApplyInsets();
    }

    private int loadLastTab() {
        try {
            SharedPreferences sp = getSharedPreferences(UI_PREF, MODE_PRIVATE);
            int idx = sp.getInt("tab", 0);
            return (idx >= 0 && idx < pages.size()) ? idx : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private void saveLastTab(int idx) {
        try {
            getSharedPreferences(UI_PREF, MODE_PRIVATE).edit().putInt("tab", idx).apply();
        } catch (Throwable ignore) {
        }
    }

    private int statusBarHeight() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return getResources().getDimensionPixelSize(id);
        } catch (Throwable ignore) {}
        return Ui.dp(this, 24);
    }

    public void select(int idx) {
        if (idx < 0 || idx >= pages.size()) return;
        if (idx == current && content.getChildCount() > 0) {
            pages.get(idx).onShow();
            return;
        }
        if (current >= 0 && current < pages.size()) pages.get(current).onHide();
        current = idx;
        saveLastTab(idx);

        for (int i = 0; i < navBar.getChildCount(); i++) {
            LinearLayout item = (LinearLayout) navBar.getChildAt(i);
            ImageView ic = (ImageView) item.getChildAt(0);
            TextView tv = (TextView) item.getChildAt(1);
            boolean on = i == idx;
            int color = on ? Ui.ACCENT : Ui.SUB;
            ic.setImageDrawable(Icons.of(this, navIconIds[i], color, 20));
            tv.setTextColor(color);
            tv.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
            item.setBackground(on
                    ? Ui.ripple(Ui.round(Ui.blend(Ui.ACCENT, 0.10f), 12, this, 0),
                    Ui.blend(Ui.ACCENT, 0.18f))
                    : Ui.ripple(Ui.round(0x00000000, 12, this, 0), Ui.RIPPLE_LIGHT));
        }

        Page p = pages.get(idx);
        content.removeAllViews();
        content.addView(p.get(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onLayoutChanged();
        p.onShow();
        refreshSubtitle();
    }

    /** 首页快捷入口：直达基站与无线监测 */
    public void openRadioMonitor() {
        select(2);
        if (toolboxPage != null) toolboxPage.openRadioMonitor();
    }

    /** 首页快捷入口：直达切网断网测试 */
    public void openSwitchTest() {
        select(2);
        if (toolboxPage != null) toolboxPage.openSwitchTest();
    }

    /** 首页快捷入口：直达带宽测速 */
    public void openSpeedTest() {
        select(2);
        if (toolboxPage != null) toolboxPage.openSpeedTest();
    }

    /** 采集中可开启防息屏常亮，车载支架下最抗国产 ROM 后台冻结 */
    public void setKeepScreenOn(boolean on) {
        ui(() -> {
            if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    public void refreshSubtitle() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    getSystemService(CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            String s = nc == null ? "离线" : NetInfo.transportName(nc);
            if (nc != null && !nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                s += " 无外网";
            }
            if (NetLink.vpnActive(this)) {
                subtitle.setText("● VPN · " + s);
                subtitle.setTextColor(Ui.WARN);
                subtitle.setBackground(Ui.round(Ui.blend(Ui.WARN, 0.14f), 99, this, Ui.blend(Ui.WARN, 0.35f)));
            } else {
                subtitle.setText("● " + s);
                subtitle.setTextColor(nc != null ? Ui.OK : Ui.SUB);
                subtitle.setBackground(Ui.round(Ui.CARD, 99, this, Ui.STROKE));
            }
        } catch (Throwable t) {
            subtitle.setText("");
        }
    }

    private void refreshLiveBanner() {
        if (RouteTrack.STATE.running) {
            long sec = RouteTrack.STATE.seconds();
            liveBadge.setText(String.format(Locale.US, "● 路测中 %d:%02d", sec / 60, sec % 60));
            liveBadge.setBackground(Ui.round(Ui.OK, 10, this, 0));
            liveBadge.setVisibility(View.VISIBLE);
        } else if (SwitchTrack.STATE.running) {
            if (!SwitchTrack.STATE.online) {
                liveBadge.setText(String.format(Locale.US, "● 断网中 %.1fs",
                        SwitchTrack.STATE.currentOutageMs() / 1000.0));
                liveBadge.setBackground(Ui.round(Ui.FAIL, 10, this, 0));
            } else {
                liveBadge.setText("● 切网中 " + SwitchTrack.STATE.stats().count + "次");
                liveBadge.setBackground(Ui.round(Ui.OK, 10, this, 0));
            }
            liveBadge.setVisibility(View.VISIBLE);
        } else {
            liveBadge.setVisibility(View.GONE);
        }
    }

    /** 后台执行 */
    public void async(Runnable r) {
        bg.submit(r);
    }

    /** 回主线程 */
    public void ui(Runnable r) {
        runOnUiThread(r);
    }

    public void toast(String msg) {
        ui(() -> android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show());
    }

    public void share(String text) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "NetDiag 网络诊断报告");
            i.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(i, "分享诊断报告"));
        } catch (Throwable t) {
            toast("分享失败");
        }
    }

    public void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            toast("无法打开链接");
        }
    }

    private void requestPerms() {
        List<String> need = new ArrayList<>();
        String[] ps = {
                android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.READ_PHONE_STATE
        };
        for (String p : ps) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") != PackageManager.PERMISSION_GRANTED) {
                need.add("android.permission.NEARBY_WIFI_DEVICES");
            }
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                need.add("android.permission.POST_NOTIFICATIONS");
            }
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), 1001);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        refreshSubtitle();
        if (current >= 0 && current < pages.size()) {
            pages.get(current).onShow();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshSubtitle();
        refreshLiveBanner();
        main.removeCallbacks(statusPulse);
        main.postDelayed(statusPulse, 1000);
        if (current >= 0 && current < pages.size()) {
            pages.get(current).onShow();
        }
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(statusPulse);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (current == 2 && toolboxPage != null && toolboxPage.closeSub()) {
            return;
        }
        if (current != 0) select(0);
        else super.onBackPressed();
    }
}
