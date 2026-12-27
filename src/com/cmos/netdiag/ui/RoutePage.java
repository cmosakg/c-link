package com.cmos.netdiag.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.License;
import com.cmos.netdiag.route.KeepAlive;
import com.cmos.netdiag.route.NetLink;
import com.cmos.netdiag.route.RouteAnalyzer;
import com.cmos.netdiag.route.RouteConfig;
import com.cmos.netdiag.route.RouteSync;
import com.cmos.netdiag.route.RouteTrack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 路测首页（旗舰仪表盘视觉版）。
 *
 * 两种清晰状态，支持竖屏单列与平板/横屏左右双栏：
 * 1. 准备态：矢量图标模式二选一 + 内联场景标签 + 出发前保活自检 + 渐变主按钮 + 折叠高级参数；
 * 2. 采集态：无 Emoji 护盾胶囊 + 2×2 大字 KPI 仪表盘 + 60 秒实时信号波形面积图 + 超大矢量打点与二次确认停止。
 */
public final class RoutePage extends Page {

    private RouteConfig cfg;

    // 授权提醒条（已授权时隐藏）
    private LinearLayout licBanner;
    private TextView licText;

    // 准备态容器
    private LinearLayout setupGroup, setupLeft, setupRight;
    private LinearLayout lastSummaryCard;
    private TextView lastSummaryTitle, lastSummarySub;
    private LinearLayout cardCell, cardCar;
    private ImageView cardCellIcon, cardCarIcon;
    private TextView cardCellTitle, cardCellSub, cardCarTitle, cardCarSub;
    private EditText tagInput;
    private LinearLayout tagChipsWrap;
    private LinearLayout preflightBox;
    private FrameLayout screenOnSwitch;
    private FrameLayout alertSwitch;
    private TextView advHeader;
    private LinearLayout advBody;
    private boolean advExpanded = false;
    private boolean syncingTagEdit = false;

    // 采集态容器
    private LinearLayout liveGroup, liveLeft, liveRight;
    private TextView liveModeTitle;
    private LinearLayout guardChipRow;
    private TextView kpiTime, kpiSig, kpiSigSub, kpiRows, kpiPingLabel, kpiPing, kpiPingSub, kpiPingExtra;
    private LinearLayout kpiPingBox;
    private SignalChartView chartView;
    private TextView statNet, statSpeed, statEvent, statSync;
    private LinearLayout logBox;
    private TextView logToggle;
    private boolean logExpanded = false;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean polling;
    private int lastLogHash;
    private int lastHistSeq = -1;
    private String lastGuardKey = "";
    private String lastPreflightKey = "";
    private int shownSummarySeq = RouteTrack.STATE.summarySeq;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!polling) return;
            refreshLive();
            ui.postDelayed(this, 700);
        }
    };

    public RoutePage(MainActivity act) {
        super(act);
        cfg = RouteConfig.load(act);
    }

    @Override
    public String title() {
        return "路测";
    }

    @Override
    protected int maxContentWidthDp() {
        return 1080;
    }

    @Override
    public View onCreate() {
        begin(null);
        buildLicenseBanner();
        buildSetupGroup();
        buildLiveGroup();
        onLayoutChanged();
        refreshAll();
        return scroll;
    }

    @Override
    public void onLayoutChanged() {
        super.onLayoutChanged();
        applyTwoPane();
    }

    private void applyTwoPane() {
        if (setupGroup == null || liveGroup == null) return;
        boolean two = Ui.useTwoPane(act);
        int gap = Ui.dp(act, 14);
        layoutPair(setupGroup, setupLeft, setupRight, two, 1.15f, 1.0f, gap);
        layoutPair(liveGroup, liveLeft, liveRight, two, 1.28f, 1.0f, gap);
    }

    private static void layoutPair(LinearLayout parent, LinearLayout left, LinearLayout right,
                                   boolean two, float wLeft, float wRight, int gap) {
        if (two) {
            parent.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, wLeft);
            llp.rightMargin = gap;
            left.setLayoutParams(llp);
            right.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, wRight));
        } else {
            parent.setOrientation(LinearLayout.VERTICAL);
            left.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            right.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    // ---------------- 精简授权条 ----------------

    private void buildLicenseBanner() {
        licBanner = new LinearLayout(act);
        licBanner.setOrientation(LinearLayout.HORIZONTAL);
        licBanner.setGravity(Gravity.CENTER_VERTICAL);
        licBanner.setBackground(Ui.round(Ui.blend(Ui.WARN, 0.14f), 12, act, Ui.blend(Ui.WARN, 0.4f)));
        licBanner.setPadding(Ui.dp(act, 12), Ui.dp(act, 9), Ui.dp(act, 12), Ui.dp(act, 9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(act, 10);
        licBanner.setLayoutParams(lp);

        licText = Ui.text(act, "", 12, Ui.WARN);
        licBanner.addView(licText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView actBtn = Ui.text(act, "去激活", 12.5f, Ui.ON_ACCENT);
        actBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        actBtn.setPadding(Ui.dp(act, 12), Ui.dp(act, 6), Ui.dp(act, 12), Ui.dp(act, 6));
        actBtn.setBackground(Ui.round(Ui.WARN, 8, act, 0));
        actBtn.setOnClickListener(v -> LicenseDialog.show(act, null, g -> {
            paintLicense();
            refreshLive();
        }));
        licBanner.addView(actBtn);
        body.addView(licBanner);
    }

    private void paintLicense() {
        if (licBanner == null) return;
        License.Info info = License.local(act);
        if (info.active) {
            licBanner.setVisibility(View.GONE);
        } else {
            licText.setText("未授权 · 限试跑 " + (License.TRIAL_SECONDS / 60) + " 分钟且不上云（"
                    + License.deviceCode(act) + "）");
            licBanner.setVisibility(View.VISIBLE);
        }
    }

    // ---------------- 准备态 ----------------

    private void buildSetupGroup() {
        setupGroup = new LinearLayout(act);
        setupGroup.setOrientation(LinearLayout.VERTICAL);
        body.addView(setupGroup);

        setupLeft = new LinearLayout(act);
        setupLeft.setOrientation(LinearLayout.VERTICAL);
        setupRight = new LinearLayout(act);
        setupRight.setOrientation(LinearLayout.VERTICAL);
        setupGroup.addView(setupLeft);
        setupGroup.addView(setupRight);

        // 左栏：模式选择 + 场景标签 + 出发前自检
        LinearLayout mc = Ui.card(act);
        setupLeft.addView(mc);

        LinearLayout modeRow = new LinearLayout(act);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        cardCell = modeTile(Icons.CELL, "手机蜂窝", "5G/4G 信号", false);
        cardCar = modeTile(Icons.WIFI, "车机 Wi-Fi", "车机热点", true);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = Ui.dp(act, 10);
        modeRow.addView(cardCell, lp1);
        modeRow.addView(cardCar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mc.addView(modeRow);

        mc.addView(Ui.spacer(act, 12));
        mc.addView(Ui.label(act, "场景标签"));
        mc.addView(Ui.spacer(act, 6));
        tagInput = Ui.input(act, "如：高速 / 城区 / 地库", cfg.caseTag);
        tagInput.setInputType(InputType.TYPE_CLASS_TEXT);
        tagInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (syncingTagEdit) return;
                cfg.caseTag = s.toString().trim();
                cfg.save(act);
            }
        });
        mc.addView(tagInput);

        tagChipsWrap = new LinearLayout(act);
        tagChipsWrap.setOrientation(LinearLayout.HORIZONTAL);
        mc.addView(Ui.hbar(act, tagChipsWrap));
        fillTagChips();

        LinearLayout pc = Ui.card(act);
        setupLeft.addView(pc);
        preflightBox = new LinearLayout(act);
        preflightBox.setOrientation(LinearLayout.VERTICAL);
        pc.addView(preflightBox);

        // 右栏：最近一次路测异常结论卡 + 渐变开始按钮 + 常亮开关 + 折叠高级参数 + 数据入口
        lastSummaryCard = new LinearLayout(act);
        lastSummaryCard.setOrientation(LinearLayout.VERTICAL);
        lastSummaryCard.setPadding(Ui.dp(act, 14), Ui.dp(act, 12), Ui.dp(act, 14), Ui.dp(act, 12));
        LinearLayout.LayoutParams lslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lslp.bottomMargin = Ui.dp(act, 12);
        lastSummaryCard.setLayoutParams(lslp);
        lastSummaryCard.setVisibility(View.GONE);
        lastSummaryTitle = Ui.text(act, "", 13.5f, Ui.TEXT);
        lastSummaryTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        lastSummaryCard.addView(lastSummaryTitle);
        lastSummarySub = Ui.text(act, "", 11.5f, Ui.SUB);
        lastSummarySub.setPadding(0, Ui.dp(act, 3), 0, 0);
        lastSummaryCard.addView(lastSummarySub);
        lastSummaryCard.setOnClickListener(v -> {
            RouteAnalyzer.Summary sum = RouteTrack.STATE.lastSummary;
            if (sum != null) RouteSummaryDialog.show(act, sum);
        });
        setupRight.addView(lastSummaryCard);

        LinearLayout bigStart = Ui.primaryWithIcon(act, Icons.PLAY, "开始路测", this::start);
        bigStart.setPadding(Ui.dp(act, 16), Ui.dp(act, 15), Ui.dp(act, 16), Ui.dp(act, 15));
        setupRight.addView(bigStart);

        // 精简设置卡（实体开关 + 可折叠高级参数）
        LinearLayout optCard = Ui.card(act);
        setupRight.addView(optCard);

        LinearLayout keepRow = new LinearLayout(act);
        keepRow.setOrientation(LinearLayout.HORIZONTAL);
        keepRow.setGravity(Gravity.CENTER_VERTICAL);
        keepRow.setPadding(0, Ui.dp(act, 2), 0, Ui.dp(act, 2));
        TextView kl = Ui.text(act, "屏幕常亮", 14, Ui.TEXT);
        kl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        screenOnSwitch = Ui.toggleSwitch(act, cfg.keepScreenOn);
        keepRow.addView(kl);
        keepRow.addView(screenOnSwitch);
        keepRow.setOnClickListener(v -> {
            cfg.keepScreenOn = !cfg.keepScreenOn;
            cfg.save(act);
            paintScreenOn();
        });
        optCard.addView(keepRow);

        optCard.addView(Ui.divider(act));

        LinearLayout alertWrap = new LinearLayout(act);
        alertWrap.setOrientation(LinearLayout.HORIZONTAL);
        alertWrap.setGravity(Gravity.CENTER_VERTICAL);
        alertWrap.setPadding(0, Ui.dp(act, 2), 0, Ui.dp(act, 2));
        TextView al = Ui.text(act, "断网震动", 14, Ui.TEXT);
        al.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        alertSwitch = Ui.toggleSwitch(act, cfg.alertOnOutage);
        alertWrap.addView(al);
        alertWrap.addView(alertSwitch);
        alertWrap.setOnClickListener(v -> {
            cfg.alertOnOutage = !cfg.alertOnOutage;
            cfg.save(act);
            paintAlertRow();
        });
        optCard.addView(alertWrap);

        optCard.addView(Ui.divider(act));

        advHeader = Ui.text(act, "", 13, Ui.SUB);
        advHeader.setPadding(0, Ui.dp(act, 2), 0, Ui.dp(act, 2));
        advHeader.setOnClickListener(v -> {
            advExpanded = !advExpanded;
            paintAdvVisibility();
        });
        optCard.addView(advHeader);

        advBody = new LinearLayout(act);
        advBody.setOrientation(LinearLayout.VERTICAL);
        optCard.addView(advBody);
        fillAdvParams();
        paintAdvVisibility();
        paintScreenOn();
        paintAlertRow();

        // 首页高频快捷入口（基站无线 + 切网测试 + 带宽测速，一触直达）
        LinearLayout quickRow = new LinearLayout(act);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.bottomMargin = Ui.dp(act, 12);
        View qRadio = quickTile(Icons.CELL, Ui.ACCENT, "基站无线", () -> act.openRadioMonitor());
        View qSwitch = quickTile(Icons.SWITCH, 0xFFD97706, "切网测试", () -> act.openSwitchTest());
        View qSpeed = quickTile(Icons.SPEED, 0xFF16A34A, "带宽测速", () -> act.openSpeedTest());
        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q1.rightMargin = Ui.dp(act, 8);
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q2.rightMargin = Ui.dp(act, 8);
        quickRow.addView(qRadio, q1);
        quickRow.addView(qSwitch, q2);
        quickRow.addView(qSpeed, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        setupRight.addView(quickRow, qlp);
    }

    private View quickTile(int iconId, int color, String title, Runnable onTap) {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setBackground(Ui.ripple(Ui.round(Ui.CARD, 16, act, 0xFFEDF0F5), Ui.RIPPLE_LIGHT));
        c.setElevation(Ui.dp(act, 1f));
        c.setPadding(Ui.dp(act, 8), Ui.dp(act, 12), Ui.dp(act, 8), Ui.dp(act, 12));

        ImageView badge = Icons.badge(act, iconId, color, 34, 17);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dp(act, 34), Ui.dp(act, 34));
        blp.bottomMargin = Ui.dp(act, 6);
        c.addView(badge, blp);

        TextView t = Ui.text(act, title, 12.5f, Ui.TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        c.addView(t);

        c.setClickable(true);
        c.setOnClickListener(v -> onTap.run());
        return c;
    }

    private LinearLayout modeTile(int iconId, String title, String sub, final boolean car) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(act, 12), Ui.dp(act, 12), Ui.dp(act, 12), Ui.dp(act, 12));

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = Icons.view(act, iconId, Ui.SUB, 18);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(act, 20), Ui.dp(act, 20));
        ilp.rightMargin = Ui.dp(act, 7);
        top.addView(iv, ilp);

        TextView t = Ui.text(act, title, 14.5f, Ui.TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        top.addView(t);
        box.addView(top);

        TextView s = Ui.text(act, sub, 11, Ui.SUB);
        s.setPadding(0, Ui.dp(act, 5), 0, 0);
        box.addView(s);

        box.setClickable(true);
        box.setOnClickListener(v -> {
            cfg.carMode = car;
            cfg.save(act);
            paintMode();
            paintPreflight();
        });
        if (car) {
            cardCarIcon = iv;
            cardCarTitle = t;
            cardCarSub = s;
        } else {
            cardCellIcon = iv;
            cardCellTitle = t;
            cardCellSub = s;
        }
        return box;
    }

    private void paintMode() {
        boolean car = cfg.carMode;
        styleModeTile(cardCell, cardCellIcon, Icons.CELL, cardCellTitle, cardCellSub, !car);
        styleModeTile(cardCar, cardCarIcon, Icons.WIFI, cardCarTitle, cardCarSub, car);
    }

    private void styleModeTile(LinearLayout box, ImageView iv, int iconId,
                               TextView title, TextView sub, boolean on) {
        box.setBackground(Ui.ripple(
                Ui.round(on ? Ui.blend(Ui.ACCENT, 0.08f) : Ui.BG2,
                        14, act, on ? Ui.ACCENT : 0),
                Ui.blend(Ui.ACCENT, 0.16f)));
        iv.setImageDrawable(Icons.of(act, iconId, on ? Ui.ACCENT : Ui.SUB, 18));
        title.setTextColor(on ? Ui.ACCENT : Ui.TEXT);
        sub.setTextColor(on ? Ui.ACCENT_DEEP : Ui.SUB);
    }

    private void fillTagChips() {
        tagChipsWrap.removeAllViews();
        List<String> tags = new ArrayList<>();
        for (String t : cfg.recentTags) {
            if (!tags.contains(t)) tags.add(t);
        }
        String[] presets = {"高速", "市区", "地库", "车机对比"};
        for (String p : presets) {
            if (!tags.contains(p)) tags.add(p);
        }
        for (final String tag : tags) {
            TextView chip = Ui.pill(act, tag, Ui.SUB, () -> {
                syncingTagEdit = true;
                tagInput.setText(tag);
                tagInput.setSelection(tag.length());
                syncingTagEdit = false;
                cfg.caseTag = tag;
                cfg.save(act);
            });
            chip.setPadding(Ui.dp(act, 10), Ui.dp(act, 5), Ui.dp(act, 10), Ui.dp(act, 5));
            chip.setTextSize(11.5f);
            tagChipsWrap.addView(chip);
        }
    }

    private void paintScreenOn() {
        Ui.setToggleChecked(screenOnSwitch, cfg.keepScreenOn);
    }

    private void paintAlertRow() {
        Ui.setToggleChecked(alertSwitch, cfg.alertOnOutage);
    }

    private void paintPreflight() {
        if (preflightBox == null) return;
        boolean vpn = NetLink.vpnActive(act);
        boolean wifi = NetLink.wifiConnected(act);
        boolean bat = KeepAlive.isIgnoringBattery(act);
        boolean fine = KeepAlive.hasFineLocation(act);
        boolean bg = KeepAlive.hasBackgroundLocation(act);
        boolean notif = KeepAlive.hasNotification(act);
        String ssid = cfg.carMode && wifi ? NetLink.wifiSsid(act) : "";
        String pk = cfg.carMode + "|" + vpn + "|" + wifi + "|" + bat + "|" + fine + "|" + bg + "|" + notif + "|" + ssid;
        if (pk.equals(lastPreflightKey)) return;
        lastPreflightKey = pk;
        preflightBox.removeAllViews();

        List<View> issues = new ArrayList<>();
        if (vpn) {
            issues.add(checkRow("VPN 已开启，测速与延迟会严重失真", "请关闭", Ui.FAIL,
                    () -> act.toast("请在系统状态栏或 VPN 应用中断开连接")));
        }
        if (cfg.carMode) {
            if (!wifi) {
                issues.add(checkRow("尚未连接车机 Wi-Fi 热点", "去连 WiFi", Ui.FAIL,
                        () -> KeepAlive.openWifiSettings(act)));
            }
        } else {
            if (wifi) {
                issues.add(checkRow("Wi-Fi 已连（已自动绑定蜂窝口，建议关 Wi-Fi 更稳）", "去关闭", Ui.WARN,
                        () -> KeepAlive.openWifiSettings(act)));
            }
        }
        if (!bat) {
            issues.add(checkRow("未开启电池优化白名单，息屏易中断", "一键开启", Ui.WARN,
                    () -> KeepAlive.requestIgnoreBattery(act)));
        }
        if (!fine) {
            issues.add(checkRow("缺少定位权限，无法记录 GPS / 信号", "去授权", Ui.FAIL,
                    () -> act.requestPermissions(new String[]{
                            android.Manifest.permission.ACCESS_FINE_LOCATION,
                            android.Manifest.permission.READ_PHONE_STATE
                    }, 2002)));
        } else if (!bg) {
            issues.add(checkRow("定位未设为「始终允许」，后台重启后可能降级", "去设置", Ui.WARN,
                    () -> KeepAlive.promptBackgroundLocation(act)));
        }
        if (!notif && Build.VERSION.SDK_INT >= 33) {
            issues.add(checkRow("缺少通知权限，系统更容易杀掉后台采集", "去授权", Ui.WARN,
                    () -> act.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2003)));
        }

        if (issues.isEmpty()) {
            LinearLayout okRow = new LinearLayout(act);
            okRow.setOrientation(LinearLayout.HORIZONTAL);
            okRow.setGravity(Gravity.CENTER_VERTICAL);
            ImageView sh = Icons.view(act, Icons.SHIELD, Ui.OK, 17);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(Ui.dp(act, 19), Ui.dp(act, 19));
            slp.rightMargin = Ui.dp(act, 8);
            okRow.addView(sh, slp);
            String extra = cfg.carMode ? empty(ssid, "Wi-Fi") : "蜂窝链路";
            TextView ok = Ui.text(act, "已就绪 · " + extra, 13, Ui.OK);
            ok.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            okRow.addView(ok, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            preflightBox.addView(okRow);
            return;
        }

        TextView head = Ui.text(act, "待处理（" + issues.size() + " 项）", 12.5f, Ui.WARN);
        head.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        preflightBox.addView(head);
        preflightBox.addView(Ui.spacer(act, 4));
        for (int i = 0; i < issues.size(); i++) {
            preflightBox.addView(issues.get(i));
            if (i < issues.size() - 1) preflightBox.addView(Ui.divider(act));
        }
    }

    private View checkRow(String text, String action, int color, Runnable onTap) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(act, 5), 0, Ui.dp(act, 5));
        TextView t = Ui.text(act, "● " + text, 12, color);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView b = Ui.text(act, action, 11.5f, Ui.ACCENT);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setPadding(Ui.dp(act, 10), Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4));
        r.addView(t);
        r.addView(b);
        r.setOnClickListener(v -> onTap.run());
        return r;
    }

    private void paintAdvVisibility() {
        if (advHeader == null || advBody == null) return;
        advHeader.setText((advExpanded ? "▾ " : "▸ ") + "高级参数 · " + cfg.summary());
        advHeader.setTextColor(advExpanded ? Ui.ACCENT : Ui.SUB);
        advBody.setVisibility(advExpanded ? View.VISIBLE : View.GONE);
    }

    private void fillAdvParams() {
        advBody.removeAllViews();
        advBody.addView(Ui.spacer(act, 8));

        LinearLayout presets = new LinearLayout(act);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        presets.addView(Ui.pill(act, "标准路测", Ui.ACCENT, () -> applyPreset(0, "已切换：标准路测")));
        presets.addView(Ui.pill(act, "省流仅信号", Ui.OK, () -> applyPreset(1, "已切换：省流仅信号（不测速）")));
        presets.addView(Ui.pill(act, "高频排障", Ui.WARN, () -> applyPreset(2, "已切换：高频排障")));
        advBody.addView(Ui.hbar(act, presets));

        advRow("采样周期", RouteConfig.fmtInterval(cfg.sampleSec), () ->
                editNumber("采样周期（秒）", cfg.sampleSec,
                        RouteConfig.MIN_SAMPLE_SEC, RouteConfig.MAX_SAMPLE_SEC, v -> {
                            cfg.sampleSec = v;
                            saveAdv();
                        }));
        advRow("ICMP 开关", cfg.pingEnabled ? "开" : "关", () -> {
            cfg.pingEnabled = !cfg.pingEnabled;
            saveAdv();
        });
        if (cfg.pingEnabled) {
            advRow("ICMP 周期", RouteConfig.fmtInterval(cfg.pingSec), () ->
                    editNumber("ICMP 周期（秒）", cfg.pingSec,
                            RouteConfig.MIN_PING_SEC, RouteConfig.MAX_PING_SEC, v -> {
                                cfg.pingSec = v;
                                saveAdv();
                            }));
            advRow("ICMP 目标", cfg.pingTargets.isEmpty() ? "未设置" : cfg.targetsText(), () ->
                    editText("ICMP 目标（逗号分隔）", cfg.targetsText(), v -> {
                        List<String> list = new ArrayList<>();
                        for (String s : v.split(",")) {
                            String x = s.trim();
                            if (x.length() > 0) list.add(x);
                        }
                        cfg.pingTargets = list;
                        saveAdv();
                    }));
        }
        advRow("定时测速", cfg.speedEnabled ? "开" : "关", () -> {
            cfg.speedEnabled = !cfg.speedEnabled;
            saveAdv();
        });
        if (cfg.speedEnabled) {
            advRow("测速周期", RouteConfig.fmtInterval(cfg.speedSec), () ->
                    editNumber("测速周期（秒）", cfg.speedSec,
                            RouteConfig.MIN_SPEED_SEC, RouteConfig.MAX_SPEED_SEC, v -> {
                                cfg.speedSec = v;
                                saveAdv();
                            }));
            advRow("单轮时长 / 并行流", cfg.durationSec + "s · " + cfg.parallel + "流", () ->
                    editNumber("单轮测速时长（秒）", cfg.durationSec,
                            RouteConfig.MIN_DURATION_SEC, RouteConfig.MAX_DURATION_SEC, v -> {
                                cfg.durationSec = v;
                                saveAdv();
                            }));
            advRow("测速方向", dirText(), () -> {
                if (cfg.down && cfg.up) cfg.up = false;
                else if (cfg.down) { cfg.down = false; cfg.up = true; }
                else if (cfg.up) cfg.up = false;
                else { cfg.down = true; cfg.up = true; }
                saveAdv();
            });
            advRow("测速服务器", cfg.host == null || cfg.host.isEmpty()
                    ? "未配置（不测速）" : cfg.host + ":" + cfg.port, () ->
                    editText("iperf3 服务器（host:port）",
                            cfg.host + (cfg.host.isEmpty() ? "" : ":" + cfg.port), v -> {
                                String h = v.trim();
                                int p = RouteConfig.DEFAULT_PORT;
                                int cut = h.lastIndexOf(':');
                                if (cut > 0 && cut < h.length() - 1) {
                                    try {
                                        p = Integer.parseInt(h.substring(cut + 1).trim());
                                        h = h.substring(0, cut).trim();
                                    } catch (Throwable ignore) {
                                    }
                                }
                                cfg.host = h;
                                cfg.port = p;
                                saveAdv();
                            }));
        }
        paintAdvVisibility();
    }

    private void applyPreset(int preset, String msg) {
        cfg.applyPreset(preset);
        cfg.save(act);
        fillAdvParams();
        act.toast(msg);
    }

    private void saveAdv() {
        cfg.save(act);
        fillAdvParams();
    }

    private String dirText() {
        if (cfg.down && cfg.up) return "↓ 下行 + ↑ 上行";
        if (cfg.down) return "↓ 仅下行";
        if (cfg.up) return "↑ 仅上行";
        return "都不测";
    }

    private void advRow(String label, String value, Runnable onTap) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(act, 6), 0, Ui.dp(act, 6));
        TextView k = Ui.text(act, label, 12.5f, Ui.SUB);
        k.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.text(act, value, 12.5f, Ui.TEXT);
        v.setGravity(Gravity.END);
        r.addView(k);
        r.addView(v);
        r.setOnClickListener(x -> onTap.run());
        advBody.addView(r);
        advBody.addView(Ui.divider(act));
    }

    // ---------------- 采集态（专业车载仪表盘） ----------------

    private void buildLiveGroup() {
        liveGroup = new LinearLayout(act);
        liveGroup.setOrientation(LinearLayout.VERTICAL);
        liveGroup.setVisibility(View.GONE);
        body.addView(liveGroup);

        liveLeft = new LinearLayout(act);
        liveLeft.setOrientation(LinearLayout.VERTICAL);
        liveRight = new LinearLayout(act);
        liveRight.setOrientation(LinearLayout.VERTICAL);
        liveGroup.addView(liveLeft);
        liveGroup.addView(liveRight);

        // 左栏：仪表盘卡片
        LinearLayout c = Ui.card(act);
        liveLeft.addView(c);

        liveModeTitle = Ui.text(act, "", 13.5f, Ui.OK);
        liveModeTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        c.addView(liveModeTitle);
        c.addView(Ui.spacer(act, 6));

        // 精致护盾徽标行（彻底告别 Emoji）
        guardChipRow = new LinearLayout(act);
        guardChipRow.setOrientation(LinearLayout.HORIZONTAL);
        c.addView(Ui.hbar(act, guardChipRow));

        // 2x2 大字 KPI 仪表盘格
        LinearLayout r1 = new LinearLayout(act);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1lp.bottomMargin = Ui.dp(act, 8);
        kpiTime = kpiTile(r1, "已采时长", "0:00", null, true);
        TextView[] sigPair = kpiTileWithSub(r1, "实时信号", "-", "", false);
        kpiSig = sigPair[0];
        kpiSigSub = sigPair[1];
        c.addView(r1, r1lp);

        LinearLayout r2 = new LinearLayout(act);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.bottomMargin = Ui.dp(act, 10);
        kpiRows = kpiTile(r2, "已落行数", "0", null, true);

        // 网关 + 外网双指标 KPI 格（外网全断时整格红框高亮）
        kpiPingBox = new LinearLayout(act);
        kpiPingBox.setOrientation(LinearLayout.VERTICAL);
        kpiPingBox.setBackground(Ui.kpiSurface(act));
        kpiPingBox.setPadding(Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10));
        r2.addView(kpiPingBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout pTop = new LinearLayout(act);
        pTop.setOrientation(LinearLayout.HORIZONTAL);
        pTop.setGravity(Gravity.CENTER_VERTICAL);
        kpiPingLabel = Ui.text(act, "延迟 / 丢包", 11, Ui.SUB);
        kpiPingLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pTop.addView(kpiPingLabel);
        kpiPingSub = Ui.text(act, "", 10.5f, Ui.OK);
        kpiPingSub.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        pTop.addView(kpiPingSub);
        kpiPingBox.addView(pTop);

        kpiPing = Ui.mono(act, "-", 18f, Ui.TEXT);
        kpiPing.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        kpiPing.setPadding(0, Ui.dp(act, 3), 0, 0);
        kpiPingBox.addView(kpiPing);

        kpiPingExtra = Ui.mono(act, "", 11f, Ui.SUB);
        kpiPingExtra.setPadding(0, Ui.dp(act, 2), 0, 0);
        kpiPingExtra.setVisibility(View.GONE);
        kpiPingBox.addView(kpiPingExtra);

        c.addView(r2, r2lp);

        // 60 秒实时信号波形面积图
        chartView = new SignalChartView(act);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 104));
        clp.bottomMargin = Ui.dp(act, 6);
        c.addView(chartView, clp);

        TextView legend = Ui.text(act, "近 60 秒信号(dBm) · 青=打点  黄=切网  红=断联  绿=测速",
                10.5f, Ui.SUB);
        legend.setPadding(0, 0, 0, Ui.dp(act, 6));
        c.addView(legend);

        c.addView(Ui.divider(act));
        statNet = kvLive(c, "网络 / 制式", "-");
        statSpeed = kvLive(c, "测速吞吐", "-");
        statEvent = kvLive(c, "最近事件", "-");
        statSync = kvLive(c, "云端同步", "-");

        // 右栏：超大矢量打点 + 快捷场景打点 + 二次确认停止 + 实时日志
        LinearLayout bigMark = Ui.primaryWithIcon(act, Icons.PIN, "立即打点（MARK）", () -> mark(null));
        bigMark.setPadding(Ui.dp(act, 16), Ui.dp(act, 17), Ui.dp(act, 16), Ui.dp(act, 17));
        liveRight.addView(bigMark);

        LinearLayout quickMarks = new LinearLayout(act);
        quickMarks.setOrientation(LinearLayout.HORIZONTAL);
        String[] notes = {"隧道", "地库", "卡顿", "切换区"};
        for (final String n : notes) {
            quickMarks.addView(Ui.pill(act, "+ " + n, Ui.ACCENT, () -> mark(n)));
        }
        liveRight.addView(Ui.hbar(act, quickMarks));

        // 矢量停止按钮（暗红玻璃质感 + 水波纹）
        LinearLayout stopBtn = new LinearLayout(act);
        stopBtn.setOrientation(LinearLayout.HORIZONTAL);
        stopBtn.setGravity(Gravity.CENTER);
        stopBtn.setPadding(Ui.dp(act, 16), Ui.dp(act, 13), Ui.dp(act, 16), Ui.dp(act, 13));
        stopBtn.setBackground(Ui.ripple(
                Ui.round(Ui.blend(Ui.FAIL, 0.13f), 13, act, Ui.blend(Ui.FAIL, 0.42f)),
                Ui.blend(Ui.FAIL, 0.25f)));
        ImageView stopIc = Icons.view(act, Icons.STOP, Ui.FAIL, 15);
        LinearLayout.LayoutParams siclp = new LinearLayout.LayoutParams(Ui.dp(act, 16), Ui.dp(act, 16));
        siclp.rightMargin = Ui.dp(act, 8);
        stopBtn.addView(stopIc, siclp);
        TextView stopTv = Ui.text(act, "停止采集并上传", 14.5f, Ui.FAIL);
        stopTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        stopBtn.addView(stopTv);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(act, 4);
        slp.bottomMargin = Ui.dp(act, 12);
        stopBtn.setLayoutParams(slp);
        stopBtn.setOnClickListener(v -> confirmStop());
        liveRight.addView(stopBtn);

        LinearLayout lc = Ui.card(act);
        liveRight.addView(lc);
        logToggle = Ui.text(act, "▸ 运行日志", 12.5f, Ui.SUB);
        logToggle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        logToggle.setOnClickListener(v -> {
            logExpanded = !logExpanded;
            lastLogHash = 0;
            refreshLive();
        });
        lc.addView(logToggle);
        lc.addView(Ui.spacer(act, 6));
        logBox = new LinearLayout(act);
        logBox.setOrientation(LinearLayout.VERTICAL);
        lc.addView(logBox);
    }

    private TextView kpiTile(LinearLayout parent, String label, String val, String sub, boolean hasRightGap) {
        return kpiTileWithSub(parent, label, val, sub, hasRightGap)[0];
    }

    private TextView[] kpiTileWithSub(LinearLayout parent, String label, String val, String sub, boolean hasRightGap) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.kpiSurface(act));
        box.setPadding(Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (hasRightGap) lp.rightMargin = Ui.dp(act, 8);
        parent.addView(box, lp);

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView lb = Ui.text(act, label, 11, Ui.SUB);
        lb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(lb);
        TextView subTv = Ui.text(act, sub == null ? "" : sub, 10.5f, Ui.OK);
        subTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        top.addView(subTv);
        box.addView(top);

        TextView v = Ui.mono(act, val, 21, Ui.TEXT);
        v.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        v.setPadding(0, Ui.dp(act, 3), 0, 0);
        box.addView(v);
        return new TextView[]{v, subTv};
    }

    private TextView kvLive(LinearLayout card, String k, String v) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4));
        TextView kk = Ui.text(act, k, 12.5f, Ui.SUB);
        kk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView vv = Ui.text(act, v, 12.5f, Ui.TEXT);
        vv.setGravity(Gravity.END);
        r.addView(kk);
        r.addView(vv);
        card.addView(r);
        return vv;
    }

    // ---------------- 动作 ----------------

    private void start() {
        if (RouteTrack.STATE.running) {
            act.toast("已在采集中");
            return;
        }
        String tag = tagInput != null ? tagInput.getText().toString().trim() : cfg.caseTag;
        cfg.caseTag = tag;
        cfg.rememberTag(tag);
        cfg.save(act);
        fillTagChips();

        if (Build.VERSION.SDK_INT >= 33 && !KeepAlive.hasNotification(act)) {
            act.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2001);
        }

        if (NetLink.vpnActive(act)) {
            new AlertDialog.Builder(act)
                    .setTitle("检测到 VPN 已开启")
                    .setMessage("VPN 会让测速与 Ping 全部绕道，数据会失真。确定仍要开始采集？")
                    .setNegativeButton("先去关闭", null)
                    .setPositiveButton("仍然开始", (d, w) -> launchService())
                    .show();
            return;
        }
        if (cfg.carMode && !NetLink.wifiConnected(act)) {
            new AlertDialog.Builder(act)
                    .setTitle("未连接车机 Wi-Fi")
                    .setMessage("当前选择了「车机 Wi-Fi」模式，但手机尚未连上 Wi-Fi。要先去连接吗？")
                    .setNegativeButton("去连 Wi-Fi", (d, w) -> KeepAlive.openWifiSettings(act))
                    .setPositiveButton("直接开始", (d, w) -> launchService())
                    .show();
            return;
        }
        launchService();
    }

    private void launchService() {
        Intent i = new Intent(act, RouteTrack.class);
        i.setAction(RouteTrack.ACTION_START);
        i.putExtra(RouteTrack.EXTRA_MODE, cfg.carMode ? RouteTrack.MODE_CAR : RouteTrack.MODE_CELL);
        try {
            act.startForegroundService(i);
            act.toast("已开始路测采集");
        } catch (Throwable t) {
            act.toast("启动失败：" + t.getClass().getSimpleName());
        }
        ui.postDelayed(this::refreshLive, 300);
    }

    private void mark(String note) {
        if (!RouteTrack.STATE.running) {
            act.toast("未在采集中");
            return;
        }
        Intent i = new Intent(act, RouteTrack.class);
        i.setAction(RouteTrack.ACTION_MARK);
        if (note != null && note.length() > 0) i.putExtra(RouteTrack.EXTRA_NOTE, note);
        try {
            act.startService(i);
            act.toast(note == null ? "已打点 MARK" : "已打点：" + note);
        } catch (Throwable ignore) {
        }
    }

    private void confirmStop() {
        if (!RouteTrack.STATE.running) return;
        RouteTrack.State s = RouteTrack.STATE;
        long sec = s.seconds();
        String msg = String.format(Locale.US, "当前已采集 %d:%02d（共 %d 行）。停止后将自动保存并同步到云端。",
                sec / 60, sec % 60, s.rows);
        new AlertDialog.Builder(act)
                .setTitle("确认停止采集？")
                .setMessage(msg)
                .setNegativeButton("继续采集", null)
                .setPositiveButton("停止并上传", (d, w) -> stop())
                .show();
    }

    private void stop() {
        Intent i = new Intent(act, RouteTrack.class);
        i.setAction(RouteTrack.ACTION_STOP);
        try {
            act.startService(i);
            act.toast("正在收尾并同步云端…");
        } catch (Throwable ignore) {
        }
        ui.postDelayed(this::refreshAll, 500);
    }

    // ---------------- 刷新 ----------------

    private void refreshAll() {
        cfg = RouteConfig.load(act);
        paintLicense();
        paintMode();
        paintScreenOn();
        paintAlertRow();
        paintPreflight();
        fillAdvParams();
        refreshLive();
    }

    private void refreshLive() {
        RouteTrack.State s = RouteTrack.STATE;
        boolean run = s.running;

        setupGroup.setVisibility(run ? View.GONE : View.VISIBLE);
        liveGroup.setVisibility(run ? View.VISIBLE : View.GONE);
        act.setKeepScreenOn(run && cfg.keepScreenOn);

        if (!run) {
            paintPreflight();
            paintLastSummary();
            // 刚停止采集生成了新的路测异常总结，自动弹出报告供测试员判断是否需深入分析
            if (s.summarySeq > shownSummarySeq && s.lastSummary != null) {
                shownSummarySeq = s.summarySeq;
                RouteSummaryDialog.show(act, s.lastSummary);
            }
            return;
        }

        boolean isCar = RouteTrack.MODE_CAR.equals(s.mode);
        liveModeTitle.setText("● " + (isCar ? "车机 Wi-Fi 采集中" : "手机蜂窝采集中")
                + (cfg.caseTag.isEmpty() ? "" : " · " + cfg.caseTag));

        // 护盾状态徽标（仅在状态变化时重绘）
        String gKey = isCar + "|" + s.wakeHeld + "|" + s.wifiLockHeld + "|" + s.netBound
                + "|" + s.wifiDrops + "|" + s.restarts + "|" + s.outageAlerts + "|" + s.stallCount;
        if (!gKey.equals(lastGuardKey)) {
            lastGuardKey = gKey;
            guardChipRow.removeAllViews();
            guardChipRow.addView(Ui.chipDot(act, s.wakeHeld ? "CPU保活" : "无CPU锁",
                    s.wakeHeld ? Ui.OK : Ui.WARN));
            if (isCar) {
                guardChipRow.addView(Ui.chipDot(act, s.wifiLockHeld ? "Wi-Fi锁" : "无Wi-Fi锁",
                        s.wifiLockHeld ? Ui.OK : Ui.WARN));
            }
            guardChipRow.addView(Ui.chipDot(act, s.netBound ? "链路已锁" : "重连中",
                    s.netBound ? Ui.ACCENT : Ui.FAIL));
            if (s.wifiDrops > 0) {
                guardChipRow.addView(Ui.chipDot(act, "断联 " + s.wifiDrops + " 次", Ui.WARN));
            }
            if (s.outageAlerts > 0) {
                guardChipRow.addView(Ui.chipDot(act, "断网告警 " + s.outageAlerts + " 次", Ui.FAIL));
            }
            if (s.stallCount > 0) {
                guardChipRow.addView(Ui.chipDot(act, "断档恢复 " + s.stallCount + " 次", Ui.WARN));
            }
            if (s.restarts > 0) {
                guardChipRow.addView(Ui.chipDot(act, "续采 " + s.restarts + " 次", Ui.INFO));
            }
        }

        long sec = s.seconds();
        kpiTime.setText(String.format(Locale.US, "%d:%02d", sec / 60, sec % 60));
        kpiRows.setText(String.valueOf(s.rows));

        String rawDbm = isCar ? s.rssi : (s.rsrp.isEmpty() ? s.rssi : s.rsrp);
        int dbmVal = 0;
        try { if (!rawDbm.isEmpty()) dbmVal = Integer.parseInt(rawDbm.trim()); } catch (Throwable ignore) {}
        if (dbmVal < 0) {
            int sc = SignalChartView.signalColor(dbmVal);
            kpiSig.setText(dbmVal + " dBm");
            kpiSig.setTextColor(sc);
            kpiSigSub.setText(SignalChartView.signalGrade(dbmVal));
            kpiSigSub.setTextColor(sc);
        } else {
            kpiSig.setText("-");
            kpiSig.setTextColor(Ui.SUB);
            kpiSigSub.setText("");
        }

        // 网关 + 外网双指标显示（车机模式外网置顶、网关紧随其下；外网全断整格红框提醒）
        if (isCar) {
            kpiPingLabel.setText("外网 / 网关");
            String ext = s.extPing == null ? "" : s.extPing;
            String gw = s.ping == null ? "" : s.ping;
            if (s.extDown) {
                kpiPing.setText("外网 全断!");
                kpiPing.setTextColor(Ui.FAIL);
                kpiPing.setTextSize(17.5f);
                kpiPingSub.setText("告警");
                kpiPingSub.setTextColor(Ui.FAIL);
                kpiPingBox.setBackground(Ui.round(Ui.blend(Ui.FAIL, 0.14f), 12, act, Ui.blend(Ui.FAIL, 0.55f)));
            } else {
                kpiPing.setText(ext.isEmpty() ? (gw.isEmpty() ? "-" : gw) : ext);
                kpiPing.setTextColor(ext.isEmpty() ? Ui.TEXT : Ui.OK);
                kpiPing.setTextSize(kpiPing.getText().length() > 10 ? 15f : 18f);
                kpiPingSub.setText(ext.isEmpty() ? "" : "外网正常");
                kpiPingSub.setTextColor(Ui.OK);
                kpiPingBox.setBackground(Ui.kpiSurface(act));
            }
            if (!gw.isEmpty()) {
                kpiPingExtra.setVisibility(View.VISIBLE);
                kpiPingExtra.setText("网关 " + gw);
                kpiPingExtra.setTextColor("失败".equals(gw) ? Ui.FAIL : Ui.SUB);
            } else {
                kpiPingExtra.setVisibility(View.GONE);
            }
        } else {
            kpiPingLabel.setText("延迟 / 丢包");
            kpiPingExtra.setVisibility(View.GONE);
            if (s.extDown) {
                kpiPing.setText("外网 全断!");
                kpiPing.setTextColor(Ui.FAIL);
                kpiPing.setTextSize(17.5f);
                kpiPingSub.setText("告警");
                kpiPingSub.setTextColor(Ui.FAIL);
                kpiPingBox.setBackground(Ui.round(Ui.blend(Ui.FAIL, 0.14f), 12, act, Ui.blend(Ui.FAIL, 0.55f)));
            } else {
                kpiPing.setText(s.ping.isEmpty() ? "-" : s.ping);
                kpiPing.setTextColor(Ui.TEXT);
                kpiPing.setTextSize(s.ping.length() > 10 ? 15.5f : 19f);
                kpiPingSub.setText("");
                kpiPingBox.setBackground(Ui.kpiSurface(act));
            }
        }

        // 更新实时信号波形图
        if (s.histSeq != lastHistSeq) {
            lastHistSeq = s.histSeq;
            int n = Math.min(s.histCount, s.sigHist.length);
            int[] scopy = new int[n];
            char[] ecopy = new char[n];
            System.arraycopy(s.sigHist, 0, scopy, 0, n);
            System.arraycopy(s.evHist, 0, ecopy, 0, n);
            chartView.setData(scopy, ecopy, n);
        }

        String netSummary = isCar
                ? (empty(s.ssid, "未连 Wi-Fi") + (s.tech.isEmpty() ? "" : " · " + s.tech))
                : (empty(s.netType, "-") + (s.tech.isEmpty() ? "" : " · " + s.tech)
                + (s.reg.isEmpty() ? "" : " · " + s.reg));
        statNet.setText(netSummary);
        statSpeed.setText(s.speed.isEmpty() ? "-" : s.speed);
        statEvent.setText(s.lastEvent.isEmpty() ? "-" : s.lastEvent);
        String syn = RouteSync.lastMessage();
        statSync.setText(syn == null || syn.length() == 0
                ? (cfg.syncEnabled ? "停止后自动上传" : "已关闭") : syn);

        List<String> lines;
        synchronized (s.log) {
            lines = new ArrayList<>(s.log);
        }
        int h = lines.hashCode() + (logExpanded ? 1000 : 0);
        if (h != lastLogHash) {
            lastLogHash = h;
            logToggle.setText((logExpanded ? "▾ " : "▸ ") + "运行日志（最近 "
                    + (logExpanded ? Math.min(18, lines.size()) : Math.min(4, lines.size())) + " 条）");
            logBox.removeAllViews();
            if (lines.isEmpty()) {
                logBox.addView(Ui.text(act, "暂无日志", 11.5f, Ui.SUB));
            } else {
                int show = logExpanded ? 18 : 4;
                int from = Math.max(0, lines.size() - show);
                for (int i = from; i < lines.size(); i++) {
                    logBox.addView(Ui.mono(act, lines.get(i), 11, Ui.SUB));
                }
            }
        }
    }

    private void paintLastSummary() {
        if (lastSummaryCard == null) return;
        RouteAnalyzer.Summary sum = RouteTrack.STATE.lastSummary;
        if (sum == null) {
            lastSummaryCard.setVisibility(View.GONE);
            return;
        }
        lastSummaryCard.setVisibility(View.VISIBLE);
        int c = RouteSummaryDialog.colorOf(sum.level);
        lastSummaryCard.setBackground(Ui.ripple(
                Ui.round(Ui.blend(c, 0.12f), 13, act, Ui.blend(c, 0.42f)),
                Ui.blend(c, 0.24f)));
        lastSummaryTitle.setText("上次路测：" + sum.verdictTitle + " ›");
        lastSummaryTitle.setTextColor(c);
        lastSummarySub.setText(sum.modeLabel() + " · " + sum.durationText() + " · " + sum.headline());
    }

    private static String empty(String v, String def) {
        return v == null || v.length() == 0 ? def : v;
    }

    @Override
    public void onShow() {
        polling = true;
        refreshAll();
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override
    public void onHide() {
        polling = false;
        ui.removeCallbacks(tick);
    }

    // ---------------- 小工具 ----------------

    private interface IntOk { void ok(int v); }
    private interface TextOk { void ok(String v); }

    private void editNumber(String title, int cur, int min, int max, IntOk cb) {
        EditText e = Ui.input(act, min + " ~ " + max, String.valueOf(cur));
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(wrap(e))
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> {
                    try {
                        int v = Integer.parseInt(e.getText().toString().trim());
                        if (v < min) v = min;
                        if (v > max) v = max;
                        cb.ok(v);
                    } catch (Throwable t) {
                        act.toast("请输入数字");
                    }
                })
                .show();
    }

    private void editText(String title, String cur, TextOk cb) {
        EditText e = Ui.input(act, "", cur == null ? "" : cur);
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(wrap(e))
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> cb.ok(e.getText().toString()))
                .show();
    }

    private View wrap(EditText e) {
        FrameLayout f = new FrameLayout(act);
        int p = Ui.dp(act, 18);
        f.setPadding(p, Ui.dp(act, 8), p, 0);
        f.addView(e);
        return f;
    }
}
