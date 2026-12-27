package com.cmos.netdiag.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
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
import com.cmos.netdiag.route.KeepAlive;
import com.cmos.netdiag.route.NetLink;
import com.cmos.netdiag.route.SwitchTrack;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 车机切运营商断网高精度测试页（工具箱 → 切网断网测试）。
 *
 * 手机连车机 Wi-Fi 热点，车机重复切换运营商时，本页以 200ms 无状态 UDP 双探针
 * 精确捕获每次断网时长、自动识别切换前后运营商与出口 IP，并落 CSV 按需同步至用户配置的云端。
 */
public final class SwitchPage extends Page {

    private TextView heroStatus, heroSub, envLine, syncLine;
    private LinearLayout guardRow;
    private TextView kpiCount, kpiAvg, kpiMax, kpiP95;
    private EditText tagInput;
    private LinearLayout actionBtn;
    private ImageView actionIcon;
    private TextView actionText;
    private LinearLayout dirCard, dirBox;
    private LinearLayout listBox;
    private LinearLayout exportRow;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean polling;
    private int lastRenderSig = -1;
    private String lastGuardKey = "";

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!polling) return;
            refreshLive();
            ui.postDelayed(this, 250);
        }
    };

    public SwitchPage(MainActivity act) {
        super(act);
    }

    @Override
    public String title() {
        return "切网断网测试";
    }

    @Override
    public View onCreate() {
        begin(null);

        // 1. 实时状态大看板
        LinearLayout hc = card();
        heroStatus = Ui.text(act, "○ 待开始", 22, Ui.TEXT);
        heroStatus.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        hc.addView(heroStatus);

        heroSub = Ui.text(act, "200ms 外网监测 · 锁定 Wi-Fi", 12, Ui.SUB);
        heroSub.setPadding(0, Ui.dp(act, 3), 0, 0);
        hc.addView(heroSub);

        envLine = Ui.text(act, "", 12, Ui.ACCENT);
        envLine.setPadding(0, Ui.dp(act, 6), 0, 0);
        hc.addView(envLine);

        hc.addView(Ui.spacer(act, 8));
        guardRow = new LinearLayout(act);
        guardRow.setOrientation(LinearLayout.HORIZONTAL);
        hc.addView(Ui.hbar(act, guardRow));

        // 2x2 统计 KPI
        LinearLayout r1 = new LinearLayout(act);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1lp.bottomMargin = Ui.dp(act, 8);
        kpiCount = kpiBox(r1, "断网次数", "0", Ui.TEXT, true);
        kpiAvg = kpiBox(r1, "平均断网", "-", Ui.ACCENT, false);
        hc.addView(r1, r1lp);

        LinearLayout r2 = new LinearLayout(act);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        kpiMax = kpiBox(r2, "最长断网", "-", Ui.WARN, true);
        kpiP95 = kpiBox(r2, "最短 / P95", "-", Ui.OK, false);
        hc.addView(r2);

        // 2. 操作控制卡
        LinearLayout cc = card();
        cc.addView(Ui.label(act, "场景备注"));
        cc.addView(Ui.spacer(act, 6));
        tagInput = Ui.input(act, "如：移动切联通 / 地下车库", SwitchTrack.STATE.tag);
        tagInput.setInputType(InputType.TYPE_CLASS_TEXT);
        cc.addView(tagInput);

        actionBtn = Ui.primaryWithIcon(act, Icons.PLAY, "开始监测", this::toggle);
        actionIcon = (ImageView) actionBtn.getChildAt(0);
        actionText = (TextView) actionBtn.getChildAt(1);
        cc.addView(actionBtn);

        syncLine = Ui.text(act, "", 11.5f, Ui.SUB);
        syncLine.setGravity(Gravity.CENTER);
        syncLine.setPadding(0, Ui.dp(act, 2), 0, 0);
        cc.addView(syncLine);

        // 3. 按切换方向分组统计（有有效记录时自动展示，最慢排前）
        dirCard = card("切换方向统计");
        dirBox = new LinearLayout(act);
        dirBox.setOrientation(LinearLayout.VERTICAL);
        dirCard.addView(dirBox);
        dirCard.setVisibility(View.GONE);

        // 4. 历次断网记录台账
        LinearLayout lc = card("断网记录");
        listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        lc.addView(listBox);

        exportRow = new LinearLayout(act);
        exportRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dp(act, 10);
        TextView shareBtn = Ui.ghost(act, "分享报告", () -> act.share(SwitchTrack.buildReportText()));
        TextView copyBtn = Ui.ghost(act, "复制文本", () -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("NetDiag-Switch", SwitchTrack.buildReportText()));
                act.toast("切网报告已复制");
            }
        });
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = Ui.dp(act, 8);
        shareBtn.setLayoutParams(b1);
        copyBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        exportRow.addView(shareBtn);
        exportRow.addView(copyBtn);
        lc.addView(exportRow, elp);

        refreshLive();
        return scroll;
    }

    private TextView kpiBox(LinearLayout parent, String label, String val, int color, boolean gapRight) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.kpiSurface(act));
        box.setPadding(Ui.dp(act, 12), Ui.dp(act, 9), Ui.dp(act, 12), Ui.dp(act, 9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (gapRight) lp.rightMargin = Ui.dp(act, 8);
        parent.addView(box, lp);

        box.addView(Ui.text(act, label, 11, Ui.SUB));
        TextView tv = Ui.mono(act, val, 18.5f, color);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        tv.setPadding(0, Ui.dp(act, 3), 0, 0);
        box.addView(tv);
        return tv;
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

    private void toggle() {
        hideKeyboard();
        if (SwitchTrack.STATE.running) {
            Intent i = new Intent(act, SwitchTrack.class);
            i.setAction(SwitchTrack.ACTION_STOP);
            try {
                act.startService(i);
                com.cmos.netdiag.route.RouteConfig sc = com.cmos.netdiag.route.RouteConfig.load(act);
                act.toast(sc.syncEnabled && sc.isSyncConfigured()
                        ? "已停止，正在同步云端…" : "已停止，记录已保存本地");
            } catch (Throwable ignore) {
            }
            ui.postDelayed(this::refreshLive, 350);
            return;
        }

        if (Build.VERSION.SDK_INT >= 33 && !KeepAlive.hasNotification(act)) {
            act.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2010);
        }

        if (NetLink.vpnActive(act)) {
            new AlertDialog.Builder(act)
                    .setTitle("检测到 VPN 已开启")
                    .setMessage("VPN 重连会把几秒的切网断网拉长成十几秒，测出来不准。建议先关掉 VPN。")
                    .setNegativeButton("先去关闭", null)
                    .setPositiveButton("仍然开始", (d, w) -> startService())
                    .show();
            return;
        }

        if (!NetLink.wifiConnected(act)) {
            new AlertDialog.Builder(act)
                    .setTitle("尚未连接车机 Wi-Fi")
                    .setMessage("请先连接车机热点再开始测试，否则无法锁定车机 Wi-Fi 链路。")
                    .setNegativeButton("去连 Wi-Fi", (d, w) -> KeepAlive.openWifiSettings(act))
                    .setPositiveButton("直接开始", (d, w) -> startService())
                    .show();
            return;
        }
        startService();
    }

    private void startService() {
        String tag = tagInput != null ? tagInput.getText().toString().trim() : "";
        Intent i = new Intent(act, SwitchTrack.class);
        i.setAction(SwitchTrack.ACTION_START);
        i.putExtra(SwitchTrack.EXTRA_TAG, tag);
        try {
            act.startForegroundService(i);
            act.toast("切网监测已启动（200ms 高频探测）");
        } catch (Throwable t) {
            act.toast("启动失败：" + t.getClass().getSimpleName());
        }
        ui.postDelayed(this::refreshLive, 300);
    }

    private void paintButton(boolean running) {
        if (running) {
            actionBtn.setBackground(Ui.ripple(
                    Ui.round(Ui.blend(Ui.FAIL, 0.12f), 14, act, Ui.blend(Ui.FAIL, 0.4f)),
                    Ui.blend(Ui.FAIL, 0.22f)));
            actionIcon.setImageDrawable(Icons.of(act, Icons.STOP, Ui.FAIL, 16));
            actionText.setText("停止并上传");
            actionText.setTextColor(Ui.FAIL);
        } else {
            actionBtn.setBackground(Ui.ripple(Ui.gradient(Ui.ACCENT, Ui.ACCENT_DEEP, 14, act), Ui.RIPPLE_ON_ACCENT));
            actionIcon.setImageDrawable(Icons.of(act, Icons.PLAY, Ui.ON_ACCENT, 18));
            actionText.setText("开始监测");
            actionText.setTextColor(Ui.ON_ACCENT);
        }
        tagInput.setEnabled(!running);
    }

    private void refreshLive() {
        SwitchTrack.State s = SwitchTrack.STATE;
        boolean run = s.running;
        paintButton(run);

        if (!run) {
            heroStatus.setText("○ 待开始");
            heroStatus.setTextColor(Ui.TEXT);
            String wifiName = NetLink.wifiSsid(act);
            heroSub.setText(NetLink.wifiConnected(act)
                    ? ("已连 " + (wifiName.isEmpty() ? "Wi-Fi" : wifiName))
                    : "请先连接车机 Wi-Fi");
        } else if (!s.hasSample) {
            heroStatus.setText("● 正在建立探针…");
            heroStatus.setTextColor(Ui.ACCENT);
            heroSub.setText("正在通过双厂商 TCP 443 探测外网连通性…");
        } else if (!s.online) {
            double sec = s.currentOutageMs() / 1000.0;
            heroStatus.setText(String.format(Locale.US, "● 外网中断中 · %.1f s", sec));
            heroStatus.setTextColor(Ui.FAIL);
            String reason = s.lastProbeErr != null && !s.lastProbeErr.isEmpty()
                    ? (" · " + s.lastProbeErr) : "";
            heroSub.setText("已回溯锁定断网起点，等待恢复" + reason);
        } else {
            String rtt = Double.isNaN(s.lastRttMs) ? "探测中" : String.format(Locale.US, "%.0f ms", s.lastRttMs);
            heroStatus.setText("● 外网在线 · " + rtt);
            heroStatus.setTextColor(Ui.OK);
            long rs = s.runSeconds();
            String via = s.lastProbeInfo != null && !s.lastProbeInfo.isEmpty()
                    ? (" · " + s.lastProbeInfo) : "";
            heroSub.setText(String.format(Locale.US, "已监测 %d:%02d（%d 拍）%s",
                    rs / 60, rs % 60, s.totalProbes, via));
        }

        // 环境 & 出口运营商行
        StringBuilder eb = new StringBuilder();
        String ssid = run ? s.ssid : NetLink.wifiSsid(act);
        if (ssid != null && !ssid.isEmpty()) eb.append(ssid);
        if (run && !s.rssi.isEmpty()) eb.append(" (").append(s.rssi).append(" dBm)");
        if (!s.curIsp.isEmpty()) {
            if (eb.length() > 0) eb.append(" · ");
            eb.append(s.curIsp);
        }
        if (!s.curIp.isEmpty()) {
            if (eb.length() > 0) eb.append(" · ");
            eb.append(s.curIp);
        }
        envLine.setText(eb.length() > 0 ? eb.toString() : "等待识别热点与出口运营商…");

        // 护盾状态徽标
        String gk = run + "|" + s.wakeHeld + "|" + s.wifiLockHeld + "|" + s.lockWifi + "|" + s.netBound + "|" + s.boundIface;
        if (!gk.equals(lastGuardKey)) {
            lastGuardKey = gk;
            guardRow.removeAllViews();
            if (run) {
                guardRow.addView(Ui.chipDot(act, s.wakeHeld ? "CPU保活" : "无CPU锁",
                        s.wakeHeld ? Ui.OK : Ui.WARN));
                guardRow.addView(Ui.chipDot(act, s.wifiLockHeld ? "Wi-Fi锁" : "无Wi-Fi锁",
                        s.wifiLockHeld ? Ui.OK : Ui.WARN));
                if (s.lockWifi) {
                    if (s.netBound) {
                        String ifText = s.boundIface != null && !s.boundIface.isEmpty()
                                ? ("锁定Wi-Fi(" + s.boundIface + ")") : "锁定Wi-Fi口";
                        guardRow.addView(Ui.chipDot(act, ifText, Ui.ACCENT));
                    } else if (NetLink.vpnActive(act)) {
                        guardRow.addView(Ui.chipDot(act, "VPN兼容(未锁口)", Ui.WARN));
                    } else {
                        guardRow.addView(Ui.chipDot(act, "Wi-Fi等待重连", Ui.WARN));
                    }
                } else {
                    guardRow.addView(Ui.chipDot(act, "默认网络(未连Wi-Fi)", Ui.WARN));
                }
            } else {
                guardRow.addView(Ui.chipDot(act, "200ms 流水线 TCP443 探针", Ui.ACCENT));
                guardRow.addView(Ui.chipDot(act, "1.5s 闪断合并", Ui.SUB));
            }
        }

        // 统计 KPI
        SwitchTrack.Stats st = s.stats();
        kpiCount.setText(String.valueOf(st.count));
        if (st.count > 0) {
            kpiAvg.setText(fmtSec(st.avgMs));
            kpiMax.setText(fmtSec(st.maxMs));
            kpiP95.setText(String.format(Locale.US, "%.1fs / %.1fs",
                    st.minMs / 1000.0, st.p95Ms / 1000.0));
        } else {
            kpiAvg.setText("-");
            kpiMax.setText("-");
            kpiP95.setText("-");
        }

        if (s.syncMsg == null || s.syncMsg.isEmpty() || s.syncMsg.contains("停止后自动")) {
            syncLine.setVisibility(View.GONE);
        } else {
            syncLine.setVisibility(View.VISIBLE);
            syncLine.setText("同步：" + s.syncMsg);
        }

        // 历次记录与方向分组列表（仅变化时重绘）
        List<SwitchTrack.Event> list = s.snapshotEvents();
        int sig = list.size() * 31;
        for (SwitchTrack.Event e : list) {
            sig = sig * 17 + (int) e.outageMs
                    + (e.fromIsp == null ? 0 : e.fromIsp.hashCode() * 3)
                    + (e.toIsp == null ? 0 : e.toIsp.hashCode())
                    + (e.ipChanged ? 7 : 0)
                    + (e.incomplete ? 13 : 0)
                    + e.merged;
        }
        if (sig != lastRenderSig) {
            lastRenderSig = sig;
            renderDirectionStats(s.directionStats());
            renderEvents(list);
        }
    }

    private void renderDirectionStats(List<SwitchTrack.DirStat> dirs) {
        if (dirCard == null || dirBox == null) return;
        dirBox.removeAllViews();
        if (dirs == null || dirs.isEmpty()) {
            dirCard.setVisibility(View.GONE);
            return;
        }
        dirCard.setVisibility(View.VISIBLE);
        for (int i = 0; i < dirs.size(); i++) {
            SwitchTrack.DirStat d = dirs.get(i);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(act, 7), 0, Ui.dp(act, 7));

            LinearLayout left = new LinearLayout(act);
            left.setOrientation(LinearLayout.VERTICAL);

            TextView title = Ui.text(act, d.label, 13.5f, Ui.TEXT);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            left.addView(title);

            String sub = String.format(Locale.US, "%d 次 · 最短 %.2fs · 最长 %.2fs",
                    d.count, d.minMs / 1000.0, d.maxMs / 1000.0);
            left.addView(Ui.text(act, sub, 11, Ui.SUB));
            row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout right = new LinearLayout(act);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END);
            right.setPadding(Ui.dp(act, 10), 0, 0, 0);

            int avgColor = d.avgMs <= 3000 ? Ui.OK : (d.avgMs <= 8000 ? Ui.WARN : Ui.FAIL);
            TextView avg = Ui.mono(act, fmtSec(d.avgMs), 16.5f, avgColor);
            avg.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
            right.addView(avg);
            right.addView(Ui.text(act, "均值", 10, Ui.SUB));
            row.addView(right);

            dirBox.addView(row);
            if (i < dirs.size() - 1) dirBox.addView(Ui.divider(act));
        }
    }

    private void renderEvents(List<SwitchTrack.Event> list) {
        listBox.removeAllViews();
        exportRow.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        if (list.isEmpty()) {
            listBox.addView(Ui.text(act, "暂无断网记录", 12.5f, Ui.SUB));
            return;
        }
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss.S", Locale.US);
        // 倒序显示，最新一次在最上面
        for (int i = list.size() - 1; i >= 0; i--) {
            SwitchTrack.Event e = list.get(i);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(act, 8), 0, Ui.dp(act, 8));

            LinearLayout left = new LinearLayout(act);
            left.setOrientation(LinearLayout.VERTICAL);

            String ispText;
            if (!e.fromIsp.isEmpty() || !e.toIsp.isEmpty()) {
                ispText = "#" + e.seq + "  "
                        + (e.fromIsp.isEmpty() ? "未知" : e.fromIsp)
                        + " → " + (e.toIsp.isEmpty() ? "识别中…" : e.toIsp);
            } else {
                ispText = "#" + e.seq + "  外网中断恢复";
            }
            TextView title = Ui.text(act, ispText, 13.5f, Ui.TEXT);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            left.addView(title);

            StringBuilder sub = new StringBuilder();
            sub.append(tf.format(new Date(e.startWallMs)))
                    .append(" ~ ").append(tf.format(new Date(e.endWallMs)));
            if (e.ipChanged) sub.append(" · IP已变");
            sub.append(e.wifiDropped ? " · ⚠Wi-Fi曾掉线" : " · Wi-Fi稳");
            if (e.merged > 0) sub.append(" · 合并").append(e.merged).append("次闪断");
            if (e.lat != null && !e.lat.isEmpty() && e.lon != null && !e.lon.isEmpty()) {
                sub.append(" · ").append(shortCoord(e.lat, e.lon));
            }
            left.addView(Ui.text(act, sub.toString(), 11, e.wifiDropped ? Ui.WARN : Ui.SUB));

            row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            int durColor = e.outageMs <= 3000 ? Ui.OK : (e.outageMs <= 8000 ? Ui.WARN : Ui.FAIL);
            TextView dur = Ui.mono(act, fmtSec(e.outageMs), 18, durColor);
            dur.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
            dur.setPadding(Ui.dp(act, 10), 0, 0, 0);
            row.addView(dur);

            listBox.addView(row);
            if (i > 0) listBox.addView(Ui.divider(act));
        }
    }

    private static String fmtSec(long ms) {
        return String.format(Locale.US, "%.2f s", ms / 1000.0);
    }

    private static String shortCoord(String lat, String lon) {
        try {
            return String.format(Locale.US, "%.5f,%.5f",
                    Double.parseDouble(lat), Double.parseDouble(lon));
        } catch (Throwable ignore) {
            return lat + "," + lon;
        }
    }

    @Override
    public void onShow() {
        polling = true;
        lastRenderSig = -1;
        SwitchTrack.prewarmEgress(act);
        refreshLive();
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override
    public void onHide() {
        polling = false;
        ui.removeCallbacks(tick);
    }
}
