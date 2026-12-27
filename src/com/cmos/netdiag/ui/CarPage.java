package com.cmos.netdiag.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.PowerManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.CarDiag;
import com.cmos.netdiag.core.CarNet;
import com.cmos.netdiag.core.DiagEngine;
import com.cmos.netdiag.core.Fmt;
import com.cmos.netdiag.core.PortScan;
import com.cmos.netdiag.core.Report;
import com.cmos.netdiag.core.StabilityTest;
import com.cmos.netdiag.route.CloudSyncProviders;
import com.cmos.netdiag.route.RouteConfig;
import com.cmos.netdiag.route.RouteSync;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** 车机 Wi-Fi 诊断页：极简浅色风格 + 5 节点链路图 + 全量报告上云 + 折叠式短稳抽测 */
public class CarPage extends Page {

    private final TextView[] nodeDots = new TextView[5];
    private final TextView[] nodeLabels = new TextView[5];
    private final View[] nodeLines = new View[4];

    private LinearLayout envBox;
    private TextView startBtn, speedBtn, stageView;
    private ProgressBar progressBar;
    private LinearLayout summaryCard;
    private LinearLayout resultCard;
    private LinearLayout results;
    private volatile boolean diagRunning;
    private AtomicBoolean cancelFlag;
    private CarDiag.Result lastRep;
    private File lastSavedFile;

    // 折叠式短时网关抽测
    private LinearLayout stabilityBody;
    private TextView stabilityToggle;
    private boolean stabilityExpanded = false;
    private final int[] durations = {60, 180, 300, 600};
    private final String[] durationLabels = {"1 分钟", "3 分钟", "5 分钟", "10 分钟"};
    private int durationIdx = 0;
    private final TextView[] durPills = new TextView[4];
    private TextView stabilityBtn;
    private TextView stHeadline, stLoss, stRtt, stOutage, stStrip, stNote;
    private final StabilityTest stability = new StabilityTest();
    private PowerManager.WakeLock wakeLock;
    private double lastRtt = Double.NaN;

    public CarPage(MainActivity act) { super(act); }

    @Override
    public String title() { return "车机"; }

    @Override
    public View onCreate() {
        begin(null);

        // 1. 当前热点精简状态卡
        LinearLayout envCard = card();
        LinearLayout envHead = new LinearLayout(act);
        envHead.setOrientation(LinearLayout.HORIZONTAL);
        envHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView eh = Ui.h2(act, "车机热点");
        eh.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView refBtn = Ui.text(act, "刷新", 12.5f, Ui.ACCENT);
        refBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        refBtn.setPadding(Ui.dp(act, 10), Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4));
        refBtn.setOnClickListener(v -> refreshEnv());
        envHead.addView(eh);
        envHead.addView(refBtn);
        envCard.addView(envHead);
        envCard.addView(Ui.spacer(act, 6));
        envBox = new LinearLayout(act);
        envBox.setOrientation(LinearLayout.VERTICAL);
        envCard.addView(envBox);

        // 2. 5 节点链路健康图 + 一键车机诊断
        LinearLayout dc = card();
        dc.setPadding(Ui.dp(act, 16), Ui.dp(act, 16), Ui.dp(act, 16), Ui.dp(act, 14));
        dc.addView(buildNodeStrip(CarDiag.NODE_NAMES));
        dc.addView(Ui.spacer(act, 14));

        startBtn = Ui.primary(act, "开始车机诊断", () -> {
            if (diagRunning) {
                if (cancelFlag != null) cancelFlag.set(true);
                stageView.setText("正在停止…");
                startBtn.setEnabled(false);
            } else {
                runDiag(false);
            }
        });
        dc.addView(startBtn);

        speedBtn = Ui.ghost(act, "含车机外网带宽测试", () -> runDiag(true));
        dc.addView(speedBtn);

        progressBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 4));
        plp.topMargin = Ui.dp(act, 8);
        dc.addView(progressBar, plp);

        stageView = Ui.text(act, "专测车机网关可达性、端口服务与外网运营商（无外网不扣分）", 12, Ui.SUB);
        stageView.setGravity(Gravity.CENTER);
        stageView.setPadding(0, Ui.dp(act, 6), 0, 0);
        dc.addView(stageView);

        // 3. 结论与上云卡
        summaryCard = card();
        summaryCard.setVisibility(View.GONE);

        // 4. 明细卡
        resultCard = card("检查项明细");
        results = new LinearLayout(act);
        results.setOrientation(LinearLayout.VERTICAL);
        resultCard.addView(results);
        resultCard.setVisibility(View.GONE);

        // 5. 折叠式：短时网关稳定性抽测（不占首屏，按需展开）
        LinearLayout sc = card();
        stabilityToggle = Ui.text(act, "▸ 短时车机网关抽测（1~10 分钟抓瞬时断连）", 13, Ui.TEXT);
        stabilityToggle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        stabilityToggle.setPadding(0, Ui.dp(act, 2), 0, Ui.dp(act, 2));
        stabilityToggle.setOnClickListener(v -> {
            stabilityExpanded = !stabilityExpanded;
            stabilityToggle.setText((stabilityExpanded ? "▾ " : "▸ ")
                    + "短时车机网关抽测（1~10 分钟抓瞬时断连）");
            stabilityToggle.setTextColor(stabilityExpanded ? Ui.ACCENT : Ui.TEXT);
            stabilityBody.setVisibility(stabilityExpanded ? View.VISIBLE : View.GONE);
        });
        sc.addView(stabilityToggle);

        stabilityBody = new LinearLayout(act);
        stabilityBody.setOrientation(LinearLayout.VERTICAL);
        stabilityBody.setVisibility(View.GONE);
        stabilityBody.addView(Ui.spacer(act, 10));
        stabilityBody.addView(buildDurationRow());
        stabilityBody.addView(Ui.spacer(act, 6));

        stHeadline = Ui.text(act, "未开始", 14.5f, Ui.TEXT);
        stHeadline.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        stabilityBody.addView(stHeadline);
        stabilityBody.addView(Ui.spacer(act, 6));

        LinearLayout nums = new LinearLayout(act);
        nums.setOrientation(LinearLayout.HORIZONTAL);
        stLoss = miniStat(nums, "丢包", "-", true);
        stRtt = miniStat(nums, "当前 RTT", "-", true);
        stOutage = miniStat(nums, "断连", "-", false);
        stabilityBody.addView(nums);

        stabilityBody.addView(Ui.spacer(act, 8));
        stStrip = Ui.mono(act, "", 11, Ui.OK);
        stStrip.setLineSpacing(Ui.dp(act, 2), 1f);
        stabilityBody.addView(stStrip);
        stNote = Ui.text(act, "每格 1 秒：. 正常   - 偏高   x 部分丢   # 全丢", 11, Ui.SUB);
        stNote.setPadding(0, Ui.dp(act, 4), 0, 0);
        stabilityBody.addView(stNote);

        stabilityBody.addView(Ui.spacer(act, 8));
        stabilityBtn = Ui.primary(act, "开始网关抽测", this::toggleStability);
        stabilityBody.addView(stabilityBtn);
        sc.addView(stabilityBody);

        return scroll;
    }

    private View buildNodeStrip(String[] names) {
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setBackground(Ui.kpiSurface(act));
        wrap.setPadding(Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 12));

        for (int i = 0; i < 5; i++) {
            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);

            TextView dot = Ui.text(act, String.valueOf(i + 1), 11.5f, Ui.SUB);
            dot.setGravity(Gravity.CENTER);
            dot.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            int sz = Ui.dp(act, 28);
            dot.setBackground(Ui.round(Ui.blend(Ui.SUB, 0.14f), 14, act, 0));
            col.addView(dot, new LinearLayout.LayoutParams(sz, sz));

            TextView lb = Ui.text(act, names[i], 11, Ui.SUB);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, Ui.dp(act, 5), 0, 0);
            col.addView(lb);

            nodeDots[i] = dot;
            nodeLabels[i] = lb;
            wrap.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (i < 4) {
                View line = new View(act);
                line.setBackgroundColor(Ui.STROKE);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(Ui.dp(act, 12), Ui.dp(act, 2));
                llp.bottomMargin = Ui.dp(act, 14);
                nodeLines[i] = line;
                wrap.addView(line, llp);
            }
        }
        return wrap;
    }

    private void resetNodes() {
        for (int i = 0; i < 5; i++) paintNode(i, DiagEngine.NODE_WAIT);
    }

    private void paintNode(int idx, int state) {
        if (idx < 0 || idx >= 5 || nodeDots[idx] == null) return;
        TextView dot = nodeDots[idx];
        TextView lb = nodeLabels[idx];
        int color;
        String sym;
        if (state == DiagEngine.NODE_RUN) {
            color = Ui.ACCENT;
            sym = "…";
        } else if (state == DiagEngine.OK) {
            color = Ui.OK;
            sym = "✓";
        } else if (state == DiagEngine.WARN) {
            color = Ui.WARN;
            sym = "!";
        } else if (state == DiagEngine.FAIL) {
            color = Ui.FAIL;
            sym = "✗";
        } else if (state == DiagEngine.INFO) {
            color = Ui.INFO;
            sym = "·";
        } else {
            color = Ui.SUB;
            sym = String.valueOf(idx + 1);
        }
        dot.setText(sym);
        dot.setTextColor(state == DiagEngine.NODE_WAIT ? Ui.SUB : color);
        dot.setBackground(Ui.round(Ui.blend(color, state == DiagEngine.NODE_WAIT ? 0.12f : 0.18f), 14, act,
                state == DiagEngine.NODE_RUN ? Ui.ACCENT : 0));
        lb.setTextColor(state == DiagEngine.NODE_WAIT ? Ui.SUB : (state == DiagEngine.OK ? Ui.TEXT : color));
        lb.setTypeface(state == DiagEngine.NODE_WAIT
                ? android.graphics.Typeface.DEFAULT : android.graphics.Typeface.DEFAULT_BOLD);
        if (idx > 0 && nodeLines[idx - 1] != null) {
            nodeLines[idx - 1].setBackgroundColor(
                    state == DiagEngine.NODE_WAIT ? Ui.STROKE : Ui.blend(color, 0.55f));
        }
    }

    private View buildDurationRow() {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < durations.length; i++) {
            final int idx = i;
            TextView p = Ui.pill(act, durationLabels[i], Ui.SUB, () -> {
                if (stability.isRunning()) {
                    act.toast("抽测进行中，请先停止");
                    return;
                }
                durationIdx = idx;
                paintDuration();
            });
            durPills[i] = p;
            row.addView(p);
        }
        paintDuration();
        return Ui.hbar(act, row);
    }

    private void paintDuration() {
        for (int i = 0; i < durPills.length; i++) {
            boolean on = i == durationIdx;
            TextView p = durPills[i];
            int color = on ? Ui.ACCENT : Ui.SUB;
            p.setTextColor(color);
            p.setBackground(Ui.round(on ? Ui.blend(Ui.ACCENT, 0.16f) : Ui.blend(Ui.SUB, 0.08f), 11, act, 0));
            p.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        }
    }

    private TextView miniStat(LinearLayout parent, String label, String value, boolean gap) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(act, 10), Ui.dp(act, 8), Ui.dp(act, 10), Ui.dp(act, 8));
        box.setBackground(Ui.kpiSurface(act));
        TextView v = Ui.text(act, value, 16, Ui.TEXT);
        v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        TextView l = Ui.text(act, label, 11, Ui.SUB);
        box.addView(v);
        box.addView(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (gap) lp.rightMargin = Ui.dp(act, 8);
        parent.addView(box, lp);
        return v;
    }

    @Override
    public void onShow() {
        refreshEnv();
    }

    private void refreshEnv() {
        CarNet.Env e = CarNet.detect(act);
        envBox.removeAllViews();

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView ssid = Ui.text(act, e.wifi ? (e.ssid.isEmpty() ? "(无 SSID)" : e.ssid) : "未连接 Wi-Fi",
                15.5f, e.wifi ? Ui.TEXT : Ui.WARN);
        ssid.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(ssid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (e.wifi) {
            int c = e.vendor.isEmpty() ? Ui.INFO : Ui.ACCENT;
            head.addView(Ui.badge(act, e.vendor.isEmpty() ? "Wi-Fi 热点" : e.vendor, c));
        }
        envBox.addView(head);
        envBox.addView(Ui.spacer(act, 6));

        if (!e.wifi) {
            envBox.addView(Ui.text(act, "请先在系统设置里连接车机 Wi-Fi 热点。", 12.5f, Ui.SUB));
            return;
        }

        envBox.addView(Ui.kv(act, "车机网关", e.gateway.isEmpty() ? "未取到" : e.gateway));
        envBox.addView(Ui.kv(act, "本机地址", e.localIp.isEmpty() ? "-" : e.localIp));
        envBox.addView(Ui.kv(act, "信号链路", e.rssi + " dBm（" + CarNet.signalGrade(e.rssi) + "）"
                + (e.linkMbps > 0 ? " · " + e.linkMbps + " Mbps" : "")));
    }

    // ---------------- 一键车机诊断 ----------------
    private void runDiag(boolean speed) {
        if (diagRunning) return;
        diagRunning = true;
        cancelFlag = new AtomicBoolean(false);
        lastSavedFile = null;
        resetNodes();

        results.removeAllViews();
        resultCard.setVisibility(View.VISIBLE);
        summaryCard.setVisibility(View.GONE);
        summaryCard.removeAllViews();

        startBtn.setText("停止诊断");
        startBtn.setEnabled(true);
        startBtn.setBackground(Ui.round(Ui.FAIL, 12, act, 0));
        speedBtn.setVisibility(View.GONE);
        progressBar.setProgress(5);
        progressBar.setVisibility(View.VISIBLE);
        stageView.setText("准备中…");
        stageView.setTextColor(Ui.ACCENT);

        final long t0 = System.currentTimeMillis();
        act.async(() -> {
            CarDiag.Result rep = CarDiag.run(act, speed, cancelFlag, new CarDiag.Progress() {
                @Override
                public void onStage(String s) {
                    act.ui(() -> stageView.setText(s));
                }

                @Override
                public void onItem(final DiagEngine.Item it) {
                    act.ui(() -> addItem(it));
                }

                @Override
                public void onNode(int nodeIdx, int state) {
                    act.ui(() -> paintNode(nodeIdx, state));
                }

                @Override
                public void onProgress(int step, int total) {
                    int pct = total <= 0 ? 0 : Math.min(100, step * 100 / total);
                    act.ui(() -> progressBar.setProgress(pct));
                }
            });
            lastRep = rep;
            act.ui(() -> {
                diagRunning = false;
                startBtn.setText("重新车机诊断");
                startBtn.setEnabled(true);
                startBtn.setBackground(Ui.round(Ui.ACCENT, 12, act, 0));
                speedBtn.setVisibility(View.VISIBLE);
                progressBar.setVisibility(View.GONE);
                stageView.setText((rep.canceled ? "已停止 · " : "完成 · ")
                        + Fmt.duration(System.currentTimeMillis() - t0));
                stageView.setTextColor(Ui.SUB);
                showSummary(rep);
                refreshEnv();
            });
        });
    }

    private void addItem(DiagEngine.Item it) {
        int color = Ui.levelColor(it.level);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Ui.dp(act, 7), 0, Ui.dp(act, 7));

        TextView badge = Ui.text(act, it.icon(), 12, color);
        badge.setGravity(Gravity.CENTER);
        badge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        badge.setBackground(Ui.round(Ui.blend(color, 0.16f), 9, act, 0));
        int sz = Ui.dp(act, 24);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(sz, sz);
        blp.rightMargin = Ui.dp(act, 10);
        blp.topMargin = Ui.dp(act, 1);
        row.addView(badge, blp);

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = Ui.text(act, it.name, 13.5f, Ui.TEXT);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        TextView detail = Ui.text(act, it.detail, 12, color == Ui.OK ? Ui.SUB : color);
        detail.setTextIsSelectable(true);
        col.addView(name);
        col.addView(detail);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        results.addView(row);
        results.addView(Ui.divider(act));
    }

    private void showSummary(final CarDiag.Result rep) {
        summaryCard.setVisibility(View.VISIBLE);
        summaryCard.removeAllViews();

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ScoreRingView ring = new ScoreRingView(act);
        ring.setScore(rep.score);
        int rsz = Ui.dp(act, 72);
        head.addView(ring, new LinearLayout.LayoutParams(rsz, rsz));

        LinearLayout right = new LinearLayout(act);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(Ui.dp(act, 14), 0, 0, 0);
        TextView g = Ui.text(act, rep.grade() + " · 车机总评", 15.5f, Ui.TEXT);
        g.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        String extra = rep.reachable
                ? (rep.hasInternet ? "车机在线 · 可转发外网" : "车机在线 · 纯内网热点")
                : "车机网关不可达";
        right.addView(g);
        right.addView(Ui.spacer(act, 3));
        right.addView(Ui.text(act, extra, 12.5f, Ui.SUB));
        head.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        summaryCard.addView(head);

        summaryCard.addView(Ui.divider(act));
        summaryCard.addView(Ui.text(act, rep.conclusion, 13.5f, Ui.TEXT));
        summaryCard.addView(Ui.spacer(act, 8));

        if (!rep.advice.isEmpty()) {
            summaryCard.addView(Ui.label(act, "排障建议"));
            summaryCard.addView(Ui.spacer(act, 4));
            int i = 1;
            for (String a : rep.advice) {
                TextView t = Ui.text(act, i++ + ". " + a, 12.5f, Ui.WARN);
                t.setPadding(0, Ui.dp(act, 2), 0, Ui.dp(act, 2));
                summaryCard.addView(t);
            }
            summaryCard.addView(Ui.spacer(act, 8));
        }

        final RouteConfig cfg = RouteConfig.load(act);
        final TextView uploadBtn = Ui.primary(act, "上传车机报告（" + cfg.syncTypeLabel() + "）", null);
        uploadBtn.setOnClickListener(v -> doUploadReport(rep, uploadBtn));
        summaryCard.addView(uploadBtn);

        LinearLayout actRow = new LinearLayout(act);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.topMargin = Ui.dp(act, 8);

        TextView shareBtn = smallAction("导出分享", Ui.ACCENT, () -> {
            File f = ensureSaved(rep);
            if (f != null) act.toast("已保存：" + f.getName());
            act.share(rep.text);
        });
        TextView copyBtn = smallAction("复制全文", Ui.TEXT, () -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("C-Link Car Report", rep.text));
                act.toast("车机诊断报告已复制");
            }
        });
        TextView pushBtn = smallAction("推送群里", Ui.INFO, () -> doPushWebhook(rep));

        LinearLayout.LayoutParams blp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp1.rightMargin = Ui.dp(act, 6);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp2.rightMargin = Ui.dp(act, 6);
        LinearLayout.LayoutParams blp3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        actRow.addView(shareBtn, blp1);
        actRow.addView(copyBtn, blp2);
        actRow.addView(pushBtn, blp3);
        summaryCard.addView(actRow, arlp);

        // 折叠式全量报告预览
        final TextView rawView = Ui.mono(act, rep.text, 10.5f, Ui.SUB);
        rawView.setTextIsSelectable(true);
        rawView.setPadding(Ui.dp(act, 10), Ui.dp(act, 8), Ui.dp(act, 10), Ui.dp(act, 8));
        rawView.setBackground(Ui.kpiSurface(act));
        rawView.setVisibility(View.GONE);

        final TextView rawToggle = Ui.text(act, "▸ 查看全量车机取证报告", 12, Ui.SUB);
        rawToggle.setGravity(Gravity.CENTER);
        rawToggle.setPadding(0, Ui.dp(act, 10), 0, Ui.dp(act, 4));
        rawToggle.setOnClickListener(v -> {
            boolean show = rawView.getVisibility() != View.VISIBLE;
            rawView.setVisibility(show ? View.VISIBLE : View.GONE);
            rawToggle.setText((show ? "▾ 收起" : "▸ 查看") + "全量车机取证报告");
            rawToggle.setTextColor(show ? Ui.ACCENT : Ui.SUB);
        });
        summaryCard.addView(rawToggle);
        summaryCard.addView(rawView);

        if (!rep.canceled && cfg.diagAutoUpload && cfg.isSyncConfigured()) {
            doUploadReport(rep, uploadBtn);
        }
    }

    private File ensureSaved(CarDiag.Result rep) {
        if (lastSavedFile == null || !lastSavedFile.isFile()) {
            lastSavedFile = Report.saveFile(act, rep.text, "car");
        }
        return lastSavedFile;
    }

    private void doUploadReport(CarDiag.Result rep, TextView btn) {
        File f = ensureSaved(rep);
        if (f == null) {
            act.toast("报告落盘失败");
            return;
        }
        btn.setEnabled(false);
        btn.setText("正在上传…");
        RouteSync.uploadSingleFileAsync(act, f, (ok, msg) -> act.ui(() -> {
            btn.setEnabled(true);
            if (ok) {
                btn.setText("✓ 已上传云端（点击重传）");
                btn.setBackground(Ui.round(Ui.OK, 12, act, 0));
            } else {
                btn.setText("重试上传云端");
                btn.setBackground(Ui.round(Ui.ACCENT, 12, act, 0));
            }
            Toast.makeText(act, (ok ? "✓ " : "✗ ") + msg, Toast.LENGTH_LONG).show();
        }));
    }

    private void doPushWebhook(CarDiag.Result rep) {
        RouteConfig cfg = RouteConfig.load(act);
        if (cfg.webhookUrl.trim().isEmpty()) {
            act.toast("请先在「数据 → 保活与设置」配置群机器人 Webhook");
            return;
        }
        act.toast("正在推送摘要到群…");
        act.async(() -> {
            CloudSyncProviders.OpResult r = CloudSyncProviders.sendWebhook(
                    cfg.webhookUrl, "C-Link 车机诊断报告", Report.webhookSummary(rep));
            act.ui(() -> Toast.makeText(act, (r.ok ? "✓ " : "✗ ") + r.msg, Toast.LENGTH_LONG).show());
        });
    }

    private TextView smallAction(String label, int color, Runnable onTap) {
        TextView t = Ui.text(act, label, 12.5f, color);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setBackground(Ui.round(Ui.BG2, 10, act, Ui.STROKE));
        t.setPadding(Ui.dp(act, 6), Ui.dp(act, 9), Ui.dp(act, 6), Ui.dp(act, 9));
        t.setOnClickListener(v -> onTap.run());
        return t;
    }

    // ---------------- 短时车机网关抽测 ----------------
    private void toggleStability() {
        if (stability.isRunning()) {
            stability.stop();
            stabilityBtn.setText("正在停止…");
            stabilityBtn.setEnabled(false);
            return;
        }
        CarNet.Env e = CarNet.detect(act);
        if (!e.wifi || e.gateway.isEmpty()) {
            act.toast("请先连接车机热点");
            return;
        }
        final String gw = e.gateway;
        final int secs = durations[durationIdx];
        int known = (lastRep != null && lastRep.env != null && gw.equals(lastRep.env.gateway))
                ? lastRep.probePort : 0;
        final int knownPort = known;

        stabilityBtn.setText("准备中…");
        stabilityBtn.setEnabled(false);
        stHeadline.setText("正在确定探测端口…");
        stHeadline.setTextColor(Ui.SUB);

        act.async(() -> {
            int port = knownPort;
            if (port == 0) {
                for (int p : CarNet.PROBE_PORT_PRIORITY) {
                    PortScan.Item it = PortScan.probe(gw, p, 500, false);
                    if (it.open) { port = p; break; }
                }
            }
            final int probePort = port;
            act.ui(() -> actuallyStartStability(gw, probePort, secs));
        });
    }

    private void actuallyStartStability(String gw, int probePort, int secs) {
        acquireWake();
        stabilityBtn.setText("停止抽测");
        stabilityBtn.setEnabled(true);
        stabilityBtn.setBackground(Ui.round(Ui.FAIL, 12, act, 0));
        stabilityBtn.setTextColor(Ui.ON_ACCENT);
        stStrip.setText("");
        stHeadline.setText("采样中…");
        stHeadline.setTextColor(Ui.ACCENT);
        lastRtt = Double.NaN;

        stability.start(secs, gw, probePort, 1000, new StabilityTest.Listener() {
            @Override
            public void onProbe(int seq, double rttMs, boolean ok) {
                if (ok && !Double.isNaN(rttMs)) lastRtt = rttMs;
            }

            @Override
            public void onSecond(StabilityTest.Stats st) {
                act.ui(() -> renderStability(st, false));
            }

            @Override
            public void onFinish(StabilityTest.Stats st) {
                act.ui(() -> {
                    renderStability(st, true);
                    resetStabilityBtn();
                    releaseWake();
                    if (lastRep != null && lastRep.profile != null) {
                        CarDiag.afterStability(lastRep, st);
                        lastSavedFile = null;
                        showSummary(lastRep);
                    }
                });
            }

            @Override
            public void onNote(String note) {
                act.ui(() -> stNote.setText(note));
            }
        });
    }

    private void resetStabilityBtn() {
        stabilityBtn.setText("开始网关抽测");
        stabilityBtn.setEnabled(true);
        stabilityBtn.setBackground(Ui.round(Ui.ACCENT, 12, act, 0));
        stabilityBtn.setTextColor(Ui.ON_ACCENT);
    }

    private void renderStability(StabilityTest.Stats st, boolean done) {
        int used = (int) (st.elapsedMs() / 1000);
        stHeadline.setText(done
                ? "完成 · " + StabilityTest.grade(st)
                : "采样中 " + used + "s / " + (st.durationMs / 1000) + "s · " + StabilityTest.grade(st));
        stHeadline.setTextColor(done ? gradeColor(st) : Ui.ACCENT);

        stLoss.setText(String.format(Locale.US, "%.1f%%", st.loss()));
        stLoss.setTextColor(st.loss() <= 0 ? Ui.OK : st.loss() < 5 ? Ui.WARN : Ui.FAIL);

        stRtt.setText(Double.isNaN(lastRtt) ? "-" : String.format(Locale.US, "%.0fms", lastRtt));
        stOutage.setText(String.valueOf(st.outages));
        stOutage.setTextColor(st.outages == 0 ? Ui.OK : st.outages <= 2 ? Ui.WARN : Ui.FAIL);

        stStrip.setText(stripOf(st));
        stStrip.setTextColor(done ? gradeColor(st) : Ui.OK);

        if (done) {
            stNote.setText(StabilityTest.summary(st) + "\n每格 1 秒：. 正常   - 偏高   x 部分丢   # 全丢");
        }
    }

    private static int gradeColor(StabilityTest.Stats st) {
        if (st.outages == 0 && st.loss() < 0.5) return Ui.OK;
        if (st.outages <= 1 && st.loss() < 3) return Ui.OK;
        if (st.loss() < 10) return Ui.WARN;
        return Ui.FAIL;
    }

    private String stripOf(StabilityTest.Stats st) {
        int[] arr = st.secondState;
        if (arr == null || arr.length == 0) return "";
        int upto = Math.min(arr.length - 1, (int) (st.elapsedMs() / 1000));
        int from = Math.max(0, upto - 239);
        StringBuilder b = new StringBuilder();
        for (int i = from; i <= upto; i++) {
            switch (arr[i]) {
                case 1: b.append('.'); break;
                case 2: b.append('-'); break;
                case 3: b.append('x'); break;
                case 4: b.append('#'); break;
                default: b.append(' '); break;
            }
        }
        return b.toString();
    }

    private void acquireWake() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) act.getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clink:carstability");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(11 * 60 * 1000L);
        } catch (Throwable ignore) {}
    }

    private void releaseWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignore) {}
    }

    @Override
    public void onHide() {}
}
