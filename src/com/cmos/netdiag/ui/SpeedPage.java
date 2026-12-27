package com.cmos.netdiag.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.Fmt;
import com.cmos.netdiag.core.NetInfo;
import com.cmos.netdiag.core.SpeedTest;
import com.cmos.netdiag.route.Iperf;
import com.cmos.netdiag.route.NetLink;
import com.cmos.netdiag.route.RouteConfig;

import java.util.Locale;

/**
 * 带宽测速页：支持「iperf3 专测」与「HTTP 测速」双板块切换。
 *
 * iperf3 默认预置 自定义 iperf3 服务器（与路测同源），支持自定义主机/端口、
 * 上下行方向、时长与并行流数，内置随时中止能力。
 */
public class SpeedPage extends Page {

    private static final String SP = "speed_iperf_prefs";

    private int tab = 0; // 0 = iperf3 专测, 1 = HTTP 测速
    private TextView segIperf, segHttp;
    private LinearLayout iperfGroup, httpGroup;

    // ---- iperf3 控件 ----
    private EditText hostInput, portInput;
    private TextView[] dirPills = new TextView[3];
    private TextView[] durPills = new TextView[3];
    private TextView[] parPills = new TextView[3];
    private final int[] durVals = {5, 10, 15};
    private final int[] parVals = {1, 4, 8};
    private int dirIdx = 0; // 0=双向, 1=仅下行, 2=仅上行
    private int durIdx = 0; // 5s
    private int parIdx = 1; // 4流
    private LinearLayout iperfBtn;
    private ImageView iperfBtnIcon;
    private TextView iperfBtnText;
    private TextView ipDlVal, ipUlVal, ipStage;
    private LinearLayout ipDetail;
    private Iperf iperf;
    private volatile boolean iperfRunning;
    private volatile boolean iperfAbort;

    // ---- HTTP 测速控件 ----
    private TextView live, stage;
    private LinearLayout result;
    private volatile boolean httpRunning;

    public SpeedPage(MainActivity act) {
        super(act);
    }

    @Override
    public String title() {
        return "测速";
    }

    @Override
    public View onCreate() {
        iperf = new Iperf(act);
        begin(null);

        // 顶部两档切换栏
        LinearLayout segWrap = new LinearLayout(act);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setPadding(Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4));
        segWrap.setBackground(Ui.segTrack(act));
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.bottomMargin = Ui.dp(act, 12);

        segIperf = segBtn("iperf3 专测", () -> switchTab(0));
        segHttp = segBtn("HTTP 测速", () -> switchTab(1));
        segWrap.addView(segIperf, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(segHttp, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(segWrap, swlp);

        buildIperfGroup();
        buildHttpGroup();
        String initHost = hostInput.getText() == null ? "" : hostInput.getText().toString().trim();
        switchTab(com.cmos.netdiag.core.Channel.PLAY_STORE && initHost.isEmpty() ? 1 : 0);
        return scroll;
    }

    private TextView segBtn(String label, Runnable onTap) {
        TextView t = Ui.text(act, label, 13.5f, Ui.SUB);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(act, 9), 0, Ui.dp(act, 9));
        t.setClickable(true);
        t.setOnClickListener(v -> onTap.run());
        return t;
    }

    private void switchTab(int idx) {
        hideKeyboard();
        tab = idx;
        paintSeg(segIperf, tab == 0);
        paintSeg(segHttp, tab == 1);
        iperfGroup.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        httpGroup.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
    }

    private void hideKeyboard() {
        try {
            View f = act.getCurrentFocus();
            if (f != null) {
                InputMethodManager imm = (InputMethodManager)
                        act.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
                f.clearFocus();
            }
        } catch (Throwable ignore) {
        }
    }

    private void paintSeg(TextView t, boolean on) {
        t.setTextColor(on ? Ui.TEXT : Ui.SUB);
        t.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        t.setBackground(on ? Ui.segActive(act) : Ui.round(0x00000000, 9, act, 0));
        t.setElevation(on ? Ui.dp(act, 1f) : 0f);
    }

    // ==================== iperf3 专测 ====================

    private void buildIperfGroup() {
        SharedPreferences sp = act.getSharedPreferences(SP, Context.MODE_PRIVATE);
        String savedHost = sp.getString("host", RouteConfig.DEFAULT_SPEED_HOST);
        int savedPort = sp.getInt("port", RouteConfig.DEFAULT_PORT);

        iperfGroup = new LinearLayout(act);
        iperfGroup.setOrientation(LinearLayout.VERTICAL);
        body.addView(iperfGroup);

        // 服务器卡片
        LinearLayout sc = Ui.card(act);
        iperfGroup.addView(sc);
        sc.addView(Ui.label(act, "iperf3 服务器"));
        sc.addView(Ui.spacer(act, 6));

        LinearLayout hpRow = new LinearLayout(act);
        hpRow.setOrientation(LinearLayout.HORIZONTAL);
        hostInput = Ui.input(act, "主机 IP 或域名", savedHost);
        portInput = Ui.input(act, "端口", String.valueOf(savedPort));
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2.4f);
        hlp.rightMargin = Ui.dp(act, 8);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hpRow.addView(hostInput, hlp);
        hpRow.addView(portInput, plp);
        sc.addView(hpRow);

        // 快捷预设
        LinearLayout presets = new LinearLayout(act);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        if (!com.cmos.netdiag.core.Channel.PLAY_STORE && !RouteConfig.DEFAULT_SPEED_HOST.isEmpty()) {
            presets.addView(Ui.pill(act,
                    "默认 " + RouteConfig.DEFAULT_SPEED_HOST + ":" + RouteConfig.DEFAULT_PORT,
                    Ui.ACCENT, () -> {
                        hostInput.setText(RouteConfig.DEFAULT_SPEED_HOST);
                        portInput.setText(String.valueOf(RouteConfig.DEFAULT_PORT));
                    }));
        }
        presets.addView(Ui.pill(act, "当前网关 :5201", Ui.SUB, () -> {
            String gw = NetInfo.gateway(act);
            if (gw == null || gw.isEmpty()) {
                act.toast("未获取到当前网关");
                return;
            }
            hostInput.setText(gw);
            portInput.setText("5201");
        }));
        sc.addView(Ui.hbar(act, presets));

        // 方向 / 时长 / 并行流
        sc.addView(Ui.label(act, "测试方向"));
        sc.addView(Ui.spacer(act, 6));
        LinearLayout dRow = new LinearLayout(act);
        dRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] dLabels = {"↓↑ 双向", "↓ 仅下行", "↑ 仅上行"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            dirPills[i] = Ui.pill(act, dLabels[i], Ui.SUB, () -> {
                if (iperfRunning) return;
                dirIdx = idx;
                paintIperfOpts();
            });
            dRow.addView(dirPills[i]);
        }
        sc.addView(Ui.hbar(act, dRow));

        LinearLayout optRow = new LinearLayout(act);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        optRow.setGravity(Gravity.CENTER_VERTICAL);
        optRow.addView(Ui.text(act, "时长", 11.5f, Ui.SUB));
        optRow.addView(Ui.spacer(act, 1));
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            durPills[i] = Ui.pill(act, durVals[i] + "s", Ui.SUB, () -> {
                if (iperfRunning) return;
                durIdx = idx;
                paintIperfOpts();
            });
            durPills[i].setPadding(Ui.dp(act, 10), Ui.dp(act, 5), Ui.dp(act, 10), Ui.dp(act, 5));
            optRow.addView(durPills[i]);
        }
        TextView spLabel = Ui.text(act, " 流数 ", 11.5f, Ui.SUB);
        optRow.addView(spLabel);
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            parPills[i] = Ui.pill(act, parVals[i] + "流", Ui.SUB, () -> {
                if (iperfRunning) return;
                parIdx = idx;
                paintIperfOpts();
            });
            parPills[i].setPadding(Ui.dp(act, 10), Ui.dp(act, 5), Ui.dp(act, 10), Ui.dp(act, 5));
            optRow.addView(parPills[i]);
        }
        sc.addView(Ui.hbar(act, optRow));
        paintIperfOpts();

        // 主操作按钮（开始 / 停止）
        iperfBtn = Ui.primaryWithIcon(act, Icons.PLAY, "开始 iperf3 测速", this::toggleIperf);
        iperfBtnIcon = (ImageView) iperfBtn.getChildAt(0);
        iperfBtnText = (TextView) iperfBtn.getChildAt(1);
        sc.addView(iperfBtn);

        String initStage = (savedHost != null && !savedHost.trim().isEmpty())
                ? "就绪 · " + savedHost + ":" + savedPort
                : "请输入自建 iperf3 服务器，或切换至 HTTP 测速";
        ipStage = Ui.text(act, initStage, 12, Ui.SUB);
        ipStage.setGravity(Gravity.CENTER);
        ipStage.setPadding(0, Ui.dp(act, 4), 0, 0);
        sc.addView(ipStage);

        // 大字 KPI 仪表盘卡
        LinearLayout kc = Ui.card(act);
        iperfGroup.addView(kc);
        LinearLayout kRow = new LinearLayout(act);
        kRow.setOrientation(LinearLayout.HORIZONTAL);
        ipDlVal = speedBox(kRow, "↓ 下行吞吐", "-", Ui.OK, true);
        ipUlVal = speedBox(kRow, "↑ 上行吞吐", "-", Ui.ACCENT, false);
        kc.addView(kRow);

        ipDetail = new LinearLayout(act);
        ipDetail.setOrientation(LinearLayout.VERTICAL);
        kc.addView(ipDetail);
    }

    private TextView speedBox(LinearLayout parent, String label, String val, int color, boolean gapRight) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.kpiSurface(act));
        box.setPadding(Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (gapRight) lp.rightMargin = Ui.dp(act, 8);
        parent.addView(box, lp);

        box.addView(Ui.text(act, label, 11.5f, Ui.SUB));
        TextView tv = Ui.mono(act, val, 21, color);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        tv.setPadding(0, Ui.dp(act, 4), 0, 0);
        box.addView(tv);
        return tv;
    }

    private void paintIperfOpts() {
        for (int i = 0; i < dirPills.length; i++) styleOpt(dirPills[i], i == dirIdx);
        for (int i = 0; i < durPills.length; i++) styleOpt(durPills[i], i == durIdx);
        for (int i = 0; i < parPills.length; i++) styleOpt(parPills[i], i == parIdx);
    }

    private void styleOpt(TextView p, boolean on) {
        int col = on ? Ui.ACCENT : Ui.SUB;
        p.setTextColor(col);
        p.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        p.setBackground(Ui.ripple(
                Ui.round(Ui.blend(col, on ? 0.18f : 0.08f), 10, act, on ? Ui.ACCENT : Ui.STROKE),
                Ui.blend(col, 0.25f)));
    }

    private void paintIperfBtn(boolean running) {
        if (running) {
            iperfBtn.setBackground(Ui.ripple(
                    Ui.round(Ui.blend(Ui.FAIL, 0.15f), 14, act, Ui.blend(Ui.FAIL, 0.5f)),
                    Ui.blend(Ui.FAIL, 0.28f)));
            iperfBtnIcon.setImageDrawable(Icons.of(act, Icons.STOP, Ui.FAIL, 16));
            iperfBtnText.setText("停止 iperf3 测速");
            iperfBtnText.setTextColor(Ui.FAIL);
        } else {
            iperfBtn.setBackground(Ui.ripple(Ui.gradient(Ui.ACCENT, Ui.ACCENT_DEEP, 14, act), Ui.RIPPLE_ON_ACCENT));
            iperfBtnIcon.setImageDrawable(Icons.of(act, Icons.PLAY, Ui.ON_ACCENT, 18));
            iperfBtnText.setText("开始测速");
            iperfBtnText.setTextColor(Ui.ON_ACCENT);
        }
    }

    private void toggleIperf() {
        hideKeyboard();
        if (iperfRunning) {
            iperfAbort = true;
            iperf.abort();
            ipStage.setText("正在停止…");
            return;
        }
        final String host = hostInput.getText().toString().trim();
        if (host.isEmpty()) {
            act.toast("请输入 iperf3 服务器地址");
            return;
        }
        int port = RouteConfig.DEFAULT_PORT;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (Throwable ignore) {
        }
        if (port <= 0 || port > 65535) {
            act.toast("端口需在 1 ~ 65535 之间");
            return;
        }
        final int finalPort = port;
        act.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                .putString("host", host).putInt("port", finalPort).apply();

        if (!iperf.available()) {
            act.toast(iperf.unavailableReason());
            ipStage.setText(iperf.unavailableReason());
            return;
        }

        final boolean doDown = (dirIdx == 0 || dirIdx == 1);
        final boolean doUp = (dirIdx == 0 || dirIdx == 2);
        final int dur = durVals[durIdx];
        final int par = parVals[parIdx];

        iperfRunning = true;
        iperfAbort = false;
        paintIperfBtn(true);
        ipDlVal.setText(doDown ? "测速中…" : "-");
        ipUlVal.setText(doUp ? (doDown ? "等待中" : "测速中…") : "-");
        ipDetail.removeAllViews();

        final long t0 = System.currentTimeMillis();
        final String transport = NetLink.transport(act);
        final boolean vpn = NetLink.vpnActive(act);

        act.async(() -> {
            Iperf.Result rDown = null;
            Iperf.Result rUp = null;

            if (doDown && !iperfAbort) {
                rDown = runIperfWithBusyRetry(host, finalPort, true, dur, par, "下行");
                final Iperf.Result rd = rDown;
                act.ui(() -> ipDlVal.setText(rd.ok
                        ? String.format(Locale.US, "%.1f Mbps", rd.mbps) : "失败"));
            }

            if (doUp && !iperfAbort) {
                act.ui(() -> ipUlVal.setText("测速中…"));
                rUp = runIperfWithBusyRetry(host, finalPort, false, dur, par, "上行");
                final Iperf.Result ru = rUp;
                act.ui(() -> ipUlVal.setText(ru.ok
                        ? String.format(Locale.US, "%.1f Mbps", ru.mbps) : "失败"));
            }

            final Iperf.Result fDown = rDown;
            final Iperf.Result fUp = rUp;
            final long elapsed = System.currentTimeMillis() - t0;
            act.ui(() -> {
                iperfRunning = false;
                paintIperfBtn(false);
                if (iperfAbort) {
                    ipStage.setText("已手动停止");
                    return;
                }
                renderIperfDetail(host, finalPort, dur, par, transport, vpn, elapsed, fDown, fUp);
            });
        });
    }

    /** 多台设备共用 自定义 iperf3 服务器 时遇「服务器正忙」自动等 3 秒重试（最多 2 次） */
    private Iperf.Result runIperfWithBusyRetry(String host, int port, boolean reverse,
                                               int dur, int par, String dirLabel) {
        Iperf.Result r = null;
        for (int attempt = 0; attempt < 3 && !iperfAbort; attempt++) {
            final int tryNo = attempt;
            act.ui(() -> {
                ipStage.setTextColor(Ui.SUB);
                ipStage.setText(dirLabel + "测速中（" + host + ":" + port + " · " + dur + "s × "
                        + par + "流" + (tryNo > 0 ? " · 第" + (tryNo + 1) + "次重试" : "") + "）…");
            });
            r = iperf.run(host, port, reverse, dur, par, "");
            if (r.ok || iperfAbort) return r;
            if (r.error == null || !r.error.contains("服务器正忙") || attempt == 2) return r;
            act.ui(() -> {
                ipStage.setTextColor(Ui.WARN);
                ipStage.setText("服务器正忙，3 秒后自动重试（" + (tryNo + 1) + "/2）…");
            });
            try { Thread.sleep(3000); } catch (InterruptedException ignore) { break; }
        }
        return r;
    }

    private void renderIperfDetail(String host, int port, int dur, int par,
                                   String transport, boolean vpn, long elapsed,
                                   Iperf.Result rd, Iperf.Result ru) {
        boolean anyOk = (rd != null && rd.ok) || (ru != null && ru.ok);
        ipStage.setText((anyOk ? "完成" : "测速失败") + " · " + host + ":" + port
                + " · 用时 " + Fmt.duration(elapsed));
        ipStage.setTextColor(anyOk ? Ui.OK : Ui.FAIL);

        ipDetail.removeAllViews();
        ipDetail.addView(Ui.divider(act));
        ipDetail.addView(Ui.kv(act, "目标服务器", host + ":" + port));
        ipDetail.addView(Ui.kv(act, "测试参数", dur + "s / 方向 · " + par + " 并行流"));
        ipDetail.addView(Ui.kv(act, "当前承载", (transport.isEmpty() ? "未知" : transport)
                + (vpn ? "（⚠ VPN 已开）" : "")));
        if (rd != null && rd.ok && rd.bytes > 0) {
            ipDetail.addView(Ui.kv(act, "下行流量", Fmt.bytes(rd.bytes)));
        }
        if (ru != null && ru.ok) {
            String upInfo = ru.bytes > 0 ? Fmt.bytes(ru.bytes) : "-";
            if (ru.retransmits >= 0) upInfo += " · 重传 " + ru.retransmits;
            ipDetail.addView(Ui.kv(act, "上行流量", upInfo));
        }
        if (rd != null && !rd.ok) {
            ipDetail.addView(Ui.spacer(act, 4));
            ipDetail.addView(Ui.text(act, "下行错误：" + rd.error, 11.5f, Ui.WARN));
        }
        if (ru != null && !ru.ok) {
            ipDetail.addView(Ui.spacer(act, 4));
            ipDetail.addView(Ui.text(act, "上行错误：" + ru.error, 11.5f, Ui.WARN));
        }
    }

    // ==================== HTTP 测速 ====================

    private void buildHttpGroup() {
        httpGroup = new LinearLayout(act);
        httpGroup.setOrientation(LinearLayout.VERTICAL);
        body.addView(httpGroup);

        LinearLayout c = Ui.card(act);
        httpGroup.addView(c);
        c.addView(Ui.text(act, "公网 HTTP 测速会消耗约 25~100MB 流量，多测速源自动择优。", 12, Ui.SUB));
        c.addView(Ui.spacer(act, 6));
        c.addView(Ui.primaryWithIcon(act, Icons.PLAY, "开始 HTTP 测速", this::startHttp));
        live = Ui.text(act, "0.00 Mbps", 30, Ui.ACCENT);
        live.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        live.setGravity(Gravity.CENTER);
        live.setPadding(0, Ui.dp(act, 14), 0, Ui.dp(act, 4));
        c.addView(live);
        stage = Ui.text(act, "等待开始", 11.5f, Ui.SUB);
        stage.setGravity(Gravity.CENTER);
        c.addView(stage);

        result = new LinearLayout(act);
        result.setOrientation(LinearLayout.VERTICAL);
        httpGroup.addView(result);
    }

    private void startHttp() {
        if (httpRunning) return;
        httpRunning = true;
        result.removeAllViews();
        stage.setText("准备中…");
        act.async(() -> {
            SpeedTest.Result r = SpeedTest.run(7000, new SpeedTest.Progress() {
                public void onTick(double bps, long bytes, long ms) {
                    final String s = Fmt.speed(bps);
                    act.ui(() -> live.setText(s));
                }
                public void onStage(String s) {
                    act.ui(() -> stage.setText(s));
                }
            });
            act.ui(() -> {
                httpRunning = false;
                renderHttp(r);
            });
        });
    }

    private void renderHttp(SpeedTest.Result r) {
        live.setText(r.down());
        stage.setText("完成 · 来源 " + shortHost(r.usedUrl));
        result.removeAllViews();

        LinearLayout c = Ui.card(act);
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout c1 = new LinearLayout(act);
        c1.setOrientation(LinearLayout.VERTICAL);
        TextView d = Ui.text(act, r.down(), 22, Ui.OK);
        d.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        c1.addView(d);
        c1.addView(Ui.text(act, "下载", 11.5f, Ui.SUB));
        row.addView(c1, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout c2 = new LinearLayout(act);
        c2.setOrientation(LinearLayout.VERTICAL);
        TextView u = Ui.text(act, r.up(), 22, Ui.ACCENT);
        u.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        c2.addView(u);
        c2.addView(Ui.text(act, "上传", 11.5f, Ui.SUB));
        row.addView(c2, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        c.addView(row);
        c.addView(Ui.divider(act));
        c.addView(Ui.kv(act, "下载量", Fmt.bytes(r.downBytes) + " / " + Fmt.duration(r.downMs)));
        c.addView(Ui.kv(act, "上传量", Fmt.bytes(r.upBytes) + " / " + Fmt.duration(r.upMs)));
        c.addView(Ui.kv(act, "延迟", Fmt.ms(r.latencyMs)));
        c.addView(Ui.kv(act, "抖动", Fmt.ms(r.jitterMs)));

        String grade;
        int color;
        double mbps = r.downBytesPerSec * 8 / 1e6;
        if (mbps >= 200) { grade = "极佳，可流畅 4K/8K"; color = Ui.OK; }
        else if (mbps >= 80) { grade = "很好，可流畅 4K"; color = Ui.OK; }
        else if (mbps >= 30) { grade = "良好，可流畅 1080P"; color = Ui.OK; }
        else if (mbps >= 10) { grade = "一般，适合 720P"; color = Ui.WARN; }
        else if (mbps >= 2) { grade = "偏慢，仅适合标清"; color = Ui.WARN; }
        else { grade = "很慢，建议检查网络"; color = Ui.FAIL; }
        c.addView(Ui.spacer(act, 8));
        c.addView(Ui.badge(act, grade, color));
        result.addView(c);

        if (r.error != null) {
            LinearLayout ec = Ui.card(act);
            ec.addView(Ui.text(act, "提示：" + r.error + "（部分测速源在特定网络下不可用，可多试几次）", 12, Ui.WARN));
            result.addView(ec);
        }
    }

    private String shortHost(String url) {
        try {
            return new java.net.URL(url).getHost();
        } catch (Throwable t) {
            return "-";
        }
    }

    @Override
    public void onHide() {
        httpRunning = false;
        if (iperfRunning && iperf != null) {
            iperfAbort = true;
            iperf.abort();
        }
    }
}
