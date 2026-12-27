package com.cmos.netdiag.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.RadioMonitor;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 基站与无线接入实时监控页（类似 Cellular-Z / NetMonster）。
 *
 * 打开即 1Hz 自动监测 5G/4G 服务小区、频段 Band / ARFCN、PCI / TAC / gNB / eNB、
 * RSRP / SINR / RSRQ 实时波形、同异频邻区列表与自动小区切换日志。
 */
public final class RadioPage extends Page {

    private static final int HIST_CAP = 60;

    private RadioMonitor monitor;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean visible;
    private boolean autoWatch = true;
    private int refreshTick = 0;

    // 实时曲线环形缓冲
    private final int[] rsrpHist = new int[HIST_CAP];
    private final char[] evHist = new char[HIST_CAP];
    private int histCount = 0;

    // 切换检测状态
    private int lastPci = -1;
    private long lastCi = -1;
    private String lastTech = "";
    private String lastReg = "";
    private RadioMonitor.Snapshot lastSnap;
    private final List<String> eventLog = new ArrayList<>();

    // UI 控件
    private TextView heroOp, heroMeta;
    private FrameLayout watchSwitch;
    private TextView kpiRsrp, kpiRsrpSub, kpiSinr, kpiRsrq, kpiNbrs;
    private SignalChartView chartView;
    private TextView kvBand, kvPciTac, kvNode, kvDist, kvSecondary;
    private LinearLayout secondaryRow;
    private TextView nbrHead;
    private LinearLayout nbrBox;
    private TextView evHead;
    private LinearLayout evBox;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!visible || !autoWatch) return;
            pollOnce();
            ui.postDelayed(this, 1000);
        }
    };

    public RadioPage(MainActivity act) {
        super(act);
    }

    @Override
    public String title() {
        return "基站与无线";
    }

    @Override
    public View onCreate() {
        monitor = new RadioMonitor(act);
        begin(null);

        // 1. 服务小区主看板
        LinearLayout hc = card();

        LinearLayout hTop = new LinearLayout(act);
        hTop.setOrientation(LinearLayout.HORIZONTAL);
        hTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout hLeft = new LinearLayout(act);
        hLeft.setOrientation(LinearLayout.VERTICAL);
        heroOp = Ui.text(act, "读取基站中…", 18, Ui.TEXT);
        heroOp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        heroMeta = Ui.text(act, "", 12, Ui.SUB);
        heroMeta.setPadding(0, Ui.dp(act, 2), 0, 0);
        hLeft.addView(heroOp);
        hLeft.addView(heroMeta);
        hTop.addView(hLeft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout swWrap = new LinearLayout(act);
        swWrap.setOrientation(LinearLayout.HORIZONTAL);
        swWrap.setGravity(Gravity.CENTER_VERTICAL);
        TextView swLbl = Ui.text(act, "1Hz", 11.5f, Ui.SUB);
        swLbl.setPadding(0, 0, Ui.dp(act, 6), 0);
        watchSwitch = Ui.toggleSwitch(act, autoWatch);
        swWrap.addView(swLbl);
        swWrap.addView(watchSwitch);
        swWrap.setOnClickListener(v -> {
            autoWatch = !autoWatch;
            Ui.setToggleChecked(watchSwitch, autoWatch);
            ui.removeCallbacks(tick);
            if (autoWatch && visible) ui.post(tick);
        });
        hTop.addView(swWrap);
        hc.addView(hTop);
        hc.addView(Ui.spacer(act, 12));

        // 2x2 射频 KPI
        LinearLayout r1 = new LinearLayout(act);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1lp.bottomMargin = Ui.dp(act, 8);
        TextView[] rsrpPair = kpiBoxWithSub(r1, "RSRP", "-", true);
        kpiRsrp = rsrpPair[0];
        kpiRsrpSub = rsrpPair[1];
        kpiSinr = kpiBoxWithSub(r1, "SINR", "-", false)[0];
        hc.addView(r1, r1lp);

        LinearLayout r2 = new LinearLayout(act);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.bottomMargin = Ui.dp(act, 10);
        kpiRsrq = kpiBoxWithSub(r2, "RSRQ", "-", true)[0];
        kpiNbrs = kpiBoxWithSub(r2, "检测到邻区", "0", false)[0];
        hc.addView(r2, r2lp);

        // 60 秒 RSRP 波形图
        chartView = new SignalChartView(act);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 96));
        clp.bottomMargin = Ui.dp(act, 10);
        hc.addView(chartView, clp);

        // 基站标识详情
        kvBand = kvRow(hc, "频段 / 频点", "-");
        kvPciTac = kvRow(hc, "PCI / TAC", "-");
        kvNode = kvRow(hc, "基站 / 小区", "-");
        kvDist = kvRow(hc, "TA 估距", "-");
        secondaryRow = new LinearLayout(act);
        secondaryRow.setOrientation(LinearLayout.HORIZONTAL);
        secondaryRow.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4));
        TextView sk = Ui.text(act, "锚点 / 辅小区", 12.5f, Ui.SUB);
        sk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kvSecondary = Ui.mono(act, "-", 12.5f, Ui.INFO);
        kvSecondary.setGravity(Gravity.END);
        secondaryRow.addView(sk);
        secondaryRow.addView(kvSecondary);
        secondaryRow.setVisibility(View.GONE);
        hc.addView(secondaryRow);

        hc.addView(Ui.spacer(act, 6));
        LinearLayout actRow = new LinearLayout(act);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView copyBtn = Ui.ghost(act, "复制基站快照", () -> {
            if (lastSnap == null) return;
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("NetDiag-Radio", lastSnap.toPlainText()));
                act.toast("基站快照已复制");
            }
        });
        TextView refBtn = Ui.ghost(act, "立即刷新", () -> {
            monitor.requestRefresh();
            pollOnce();
        });
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = Ui.dp(act, 8);
        copyBtn.setLayoutParams(b1);
        refBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actRow.addView(copyBtn);
        actRow.addView(refBtn);
        hc.addView(actRow);

        // 2. 邻区监测卡片
        LinearLayout nc = card();
        nbrHead = Ui.h2(act, "邻区列表");
        nc.addView(nbrHead);
        nc.addView(Ui.spacer(act, 6));
        nbrBox = new LinearLayout(act);
        nbrBox.setOrientation(LinearLayout.VERTICAL);
        nc.addView(nbrBox);

        // 3. 自动切换事件流
        LinearLayout ec = card();
        LinearLayout eTop = new LinearLayout(act);
        eTop.setOrientation(LinearLayout.HORIZONTAL);
        eTop.setGravity(Gravity.CENTER_VERTICAL);
        evHead = Ui.h2(act, "切换记录");
        eTop.addView(evHead, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clr = Ui.text(act, "清空", 12, Ui.SUB);
        clr.setPadding(Ui.dp(act, 8), Ui.dp(act, 2), 0, Ui.dp(act, 2));
        clr.setOnClickListener(v -> {
            eventLog.clear();
            renderEvents();
        });
        eTop.addView(clr);
        ec.addView(eTop);
        ec.addView(Ui.spacer(act, 6));
        evBox = new LinearLayout(act);
        evBox.setOrientation(LinearLayout.VERTICAL);
        ec.addView(evBox);
        renderEvents();

        return scroll;
    }

    private TextView[] kpiBoxWithSub(LinearLayout parent, String label, String val, boolean gapRight) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.kpiSurface(act));
        box.setPadding(Ui.dp(act, 12), Ui.dp(act, 9), Ui.dp(act, 12), Ui.dp(act, 9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (gapRight) lp.rightMargin = Ui.dp(act, 8);
        parent.addView(box, lp);

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView lb = Ui.text(act, label, 11, Ui.SUB);
        lb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(lb);
        TextView sub = Ui.text(act, "", 10.5f, Ui.OK);
        sub.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        top.addView(sub);
        box.addView(top);

        TextView tv = Ui.mono(act, val, 18.5f, Ui.TEXT);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        tv.setPadding(0, Ui.dp(act, 3), 0, 0);
        box.addView(tv);
        return new TextView[]{tv, sub};
    }

    private TextView kvRow(LinearLayout parent, String k, String v) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4));
        TextView kk = Ui.text(act, k, 12.5f, Ui.SUB);
        kk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView vv = Ui.mono(act, v, 12.5f, Ui.TEXT);
        vv.setGravity(Gravity.END);
        r.addView(kk);
        r.addView(vv);
        parent.addView(r);
        return vv;
    }

    private void pollOnce() {
        if (monitor == null) return;
        // 每 3 秒主动请求基带刷新一次邻区，避免系统缓存老数据
        if (++refreshTick % 3 == 0) monitor.requestRefresh();
        RadioMonitor.Snapshot snap = monitor.poll();
        lastSnap = snap;
        renderSnapshot(snap);
    }

    private void renderSnapshot(RadioMonitor.Snapshot s) {
        if (s.noPermission) {
            heroOp.setText("需要定位权限");
            heroOp.setTextColor(Ui.WARN);
            heroMeta.setText("开启精确定位后可读取基站与邻区信息");
            nbrBox.removeAllViews();
            nbrBox.addView(Ui.primary(act, "授予权限", () -> act.requestPermissions(new String[]{
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.READ_PHONE_STATE
            }, 2020)));
            return;
        }
        if (s.noSim && s.serving == null) {
            heroOp.setText("未检测到 SIM 卡");
            heroOp.setTextColor(Ui.SUB);
            heroMeta.setText("插入 SIM 卡后自动展示基站与邻区");
            return;
        }

        String op = s.operator.isEmpty() ? "未知运营商" : s.operator;
        String tech = s.techDetail.isEmpty() ? s.netType : s.techDetail;
        heroOp.setText(op + " · " + tech);
        heroOp.setTextColor(Ui.TEXT);

        StringBuilder meta = new StringBuilder();
        if (!s.plmn.isEmpty()) meta.append("PLMN ").append(s.plmn);
        if (!s.regState.isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(s.regState);
        }
        if (!s.dataState.isEmpty()) {
            if (meta.length() > 0) meta.append(" · 数据").append(s.dataState);
        }
        heroMeta.setText(meta.toString());

        RadioMonitor.CellEntry srv = s.serving;
        char evMark = 0;

        if (srv != null) {
            // 检测制式与小区切换事件
            SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.US);
            String nowStr = tf.format(new Date(s.tsMs));
            if (!lastTech.isEmpty() && !lastTech.equals(tech)) {
                evMark = '*';
                addEvent(nowStr + "  制式切换  " + lastTech + " → " + tech
                        + (srv.hasRsrp() ? (" (" + srv.rsrp + " dBm)") : ""));
            }
            if (lastPci >= 0 && srv.pci >= 0 && (srv.pci != lastPci || (lastCi >= 0 && srv.ci >= 0 && srv.ci != lastCi))) {
                if (evMark == 0) evMark = 'H';
                addEvent(nowStr + "  小区切换  PCI " + lastPci + " → " + srv.pci
                        + (!srv.band.isEmpty() ? (" · " + srv.band) : "")
                        + (srv.hasRsrp() ? (" (" + srv.rsrp + " dBm)") : ""));
            }
            if (!lastReg.isEmpty() && !lastReg.equals(s.regState)) {
                if (evMark == 0) evMark = '!';
                addEvent(nowStr + "  注册变化  " + lastReg + " → " + s.regState);
            }
            lastTech = tech;
            lastReg = s.regState;
            if (srv.pci >= 0) lastPci = srv.pci;
            if (srv.ci >= 0) lastCi = srv.ci;

            // KPI
            if (srv.hasRsrp()) {
                int sc = SignalChartView.signalColor(srv.rsrp);
                kpiRsrp.setText(srv.rsrp + " dBm");
                kpiRsrp.setTextColor(sc);
                kpiRsrpSub.setText(SignalChartView.signalGrade(srv.rsrp));
                kpiRsrpSub.setTextColor(sc);
                pushHist(srv.rsrp, evMark);
            } else {
                kpiRsrp.setText("-");
                kpiRsrp.setTextColor(Ui.SUB);
                kpiRsrpSub.setText("");
            }

            if (srv.hasSinr()) {
                kpiSinr.setText(srv.sinr + " dB");
                kpiSinr.setTextColor(srv.sinr >= 13 ? Ui.OK : (srv.sinr >= 3 ? Ui.ACCENT : (srv.sinr >= 0 ? Ui.WARN : Ui.FAIL)));
            } else {
                kpiSinr.setText("-");
                kpiSinr.setTextColor(Ui.SUB);
            }

            if (srv.hasRsrq()) {
                kpiRsrq.setText(srv.rsrq + " dB");
                kpiRsrq.setTextColor(srv.rsrq >= -10 ? Ui.OK : (srv.rsrq >= -15 ? Ui.WARN : Ui.FAIL));
            } else {
                kpiRsrq.setText("-");
                kpiRsrq.setTextColor(Ui.SUB);
            }

            String nbrSummary = s.neighbors.isEmpty()
                    ? "0"
                    : String.format(Locale.US, "%d (NR %d / LTE %d)",
                    s.neighbors.size(), s.nrNeighborCount, s.lteNeighborCount);
            kpiNbrs.setText(nbrSummary);
            kpiNbrs.setTextSize(s.neighbors.isEmpty() ? 18.5f : 13.5f);

            // 详情 KV
            StringBuilder bandBuf = new StringBuilder();
            bandBuf.append(srv.band.isEmpty() ? srv.tech : (srv.tech + " " + srv.band));
            if (srv.arfcn >= 0) bandBuf.append(" · ").append(srv.arfcn);
            if (srv.bwKhz > 0) bandBuf.append(" · ").append(srv.bwKhz / 1000).append("MHz");
            kvBand.setText(bandBuf.toString());

            kvPciTac.setText((srv.pci >= 0 ? String.valueOf(srv.pci) : "-")
                    + " / " + (srv.tac >= 0 ? String.valueOf(srv.tac) : "-"));
            kvNode.setText(srv.nodeText());
            kvDist.setText(srv.distanceText());

            if (s.secondary != null) {
                secondaryRow.setVisibility(View.VISIBLE);
                RadioMonitor.CellEntry sec = s.secondary;
                kvSecondary.setText(sec.tech + (sec.band.isEmpty() ? "" : (" " + sec.band))
                        + (sec.pci >= 0 ? (" · PCI " + sec.pci) : "")
                        + (sec.hasRsrp() ? (" · " + sec.rsrp + " dBm") : ""));
            } else {
                secondaryRow.setVisibility(View.GONE);
            }
        } else {
            kpiRsrp.setText("-");
            kpiRsrpSub.setText("");
            kpiSinr.setText("-");
            kpiRsrq.setText("-");
            kpiNbrs.setText(String.valueOf(s.neighbors.size()));
            kvBand.setText("-");
            kvPciTac.setText("-");
            kvNode.setText("-");
            kvDist.setText("-");
            secondaryRow.setVisibility(View.GONE);
        }

        // 渲染邻区列表
        nbrHead.setText("邻区列表（" + s.neighbors.size() + "）");
        renderNeighbors(s.neighbors, srv != null && srv.hasRsrp() ? srv.rsrp : Integer.MIN_VALUE);
    }

    private void pushHist(int rsrp, char ev) {
        if (histCount < HIST_CAP) {
            rsrpHist[histCount] = rsrp;
            evHist[histCount] = ev;
            histCount++;
        } else {
            System.arraycopy(rsrpHist, 1, rsrpHist, 0, HIST_CAP - 1);
            System.arraycopy(evHist, 1, evHist, 0, HIST_CAP - 1);
            rsrpHist[HIST_CAP - 1] = rsrp;
            evHist[HIST_CAP - 1] = ev;
        }
        int[] sc = new int[histCount];
        char[] ec = new char[histCount];
        System.arraycopy(rsrpHist, 0, sc, 0, histCount);
        System.arraycopy(evHist, 0, ec, 0, histCount);
        chartView.setData(sc, ec, histCount);
    }

    private void renderNeighbors(List<RadioMonitor.CellEntry> list, int srvRsrp) {
        nbrBox.removeAllViews();
        if (list.isEmpty()) {
            nbrBox.addView(Ui.text(act, "当前未扫描到邻区", 12.5f, Ui.SUB));
            return;
        }
        int max = Math.min(12, list.size());
        for (int i = 0; i < max; i++) {
            RadioMonitor.CellEntry n = list.get(i);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(act, 6), 0, Ui.dp(act, 6));

            // 4 格迷你信号条
            LinearLayout bars = new LinearLayout(act);
            bars.setOrientation(LinearLayout.HORIZONTAL);
            bars.setGravity(Gravity.BOTTOM);
            int lv = n.hasRsrp() ? (n.rsrp >= -85 ? 4 : n.rsrp >= -98 ? 3 : n.rsrp >= -110 ? 2 : 1) : 0;
            int barCol = lv >= 3 ? Ui.OK : (lv == 2 ? Ui.WARN : Ui.FAIL);
            for (int b = 0; b < 4; b++) {
                View bv = new View(act);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dp(act, 3), Ui.dp(act, 4 + b * 3));
                blp.rightMargin = Ui.dp(act, 2);
                bv.setBackground(Ui.round(b < lv ? barCol : 0xFFD1D5DB, 1, act, 0));
                bars.addView(bv, blp);
            }
            LinearLayout.LayoutParams bwrap = new LinearLayout.LayoutParams(Ui.dp(act, 22), Ui.dp(act, 16));
            bwrap.rightMargin = Ui.dp(act, 8);
            row.addView(bars, bwrap);

            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            String title = n.tech + (n.band.isEmpty() ? "" : (" " + n.band))
                    + " · PCI " + (n.pci >= 0 ? n.pci : "-");
            TextView tv = Ui.text(act, title, 13, Ui.TEXT);
            tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            col.addView(tv);
            String sub = "ARFCN " + (n.arfcn >= 0 ? n.arfcn : "-")
                    + (n.hasRsrq() ? (" · RSRQ " + n.rsrq + " dB") : "");
            col.addView(Ui.text(act, sub, 11, Ui.SUB));
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout right = new LinearLayout(act);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END);
            int rc = n.hasRsrp() ? SignalChartView.signalColor(n.rsrp) : Ui.SUB;
            TextView rtv = Ui.mono(act, n.hasRsrp() ? (n.rsrp + " dBm") : "-", 13, rc);
            rtv.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
            right.addView(rtv);

            if (n.hasRsrp() && srvRsrp > -160 && srvRsrp < 0) {
                int diff = n.rsrp - srvRsrp;
                String dStr = (diff >= 0 ? "+" : "") + diff + " dB";
                TextView dtv = Ui.mono(act, dStr, 10.5f, diff >= 0 ? Ui.WARN : Ui.SUB);
                right.addView(dtv);
            }
            row.addView(right);

            nbrBox.addView(row);
            if (i < max - 1) nbrBox.addView(Ui.divider(act));
        }
    }

    private void addEvent(String line) {
        eventLog.add(0, line);
        while (eventLog.size() > 30) eventLog.remove(eventLog.size() - 1);
        renderEvents();
    }

    private void renderEvents() {
        if (evBox == null) return;
        evBox.removeAllViews();
        evHead.setText(eventLog.isEmpty() ? "切换记录" : ("切换记录（" + eventLog.size() + "）"));
        if (eventLog.isEmpty()) {
            evBox.addView(Ui.text(act, "1Hz 巡检中，发生小区或制式切换时自动记录", 12, Ui.SUB));
            return;
        }
        int max = Math.min(10, eventLog.size());
        for (int i = 0; i < max; i++) {
            TextView tv = Ui.mono(act, eventLog.get(i), 11.5f, Ui.TEXT);
            tv.setPadding(0, Ui.dp(act, 3), 0, Ui.dp(act, 3));
            evBox.addView(tv);
            if (i < max - 1) evBox.addView(Ui.divider(act));
        }
    }

    @Override
    public void onShow() {
        visible = true;
        if (monitor != null) {
            monitor.start();
            monitor.requestRefresh();
        }
        pollOnce();
        ui.removeCallbacks(tick);
        if (autoWatch) ui.postDelayed(tick, 1000);
    }

    @Override
    public void onHide() {
        visible = false;
        ui.removeCallbacks(tick);
        if (monitor != null) monitor.stop();
    }
}
