package com.cmos.netdiag.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.DiagEngine;
import com.cmos.netdiag.core.Fmt;
import com.cmos.netdiag.core.Report;
import com.cmos.netdiag.route.CloudSyncProviders;
import com.cmos.netdiag.route.RouteConfig;
import com.cmos.netdiag.route.RouteSync;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/** 上网一键诊断页：5 节点链路健康图 + 进度/停止 + 全量 9 类取证 + 可选上云/推群 */
public class DiagPage extends Page {

    private final TextView[] nodeDots = new TextView[5];
    private final TextView[] nodeLabels = new TextView[5];
    private final View[] nodeLines = new View[4];

    private TextView fastBtn, deepBtn, stageView;
    private ProgressBar progressBar;
    private LinearLayout summaryCard;
    private LinearLayout resultCard;
    private LinearLayout results;

    private volatile boolean running;
    private AtomicBoolean cancelFlag;
    private DiagEngine.Report last;
    private File lastSavedFile;

    public DiagPage(MainActivity act) { super(act); }

    @Override
    public String title() { return "诊断"; }

    @Override
    public View onCreate() {
        begin(null);

        // 1. 顶部操作卡 + 5 节点链路健康图
        LinearLayout c = card();
        c.setPadding(Ui.dp(act, 16), Ui.dp(act, 16), Ui.dp(act, 16), Ui.dp(act, 14));

        c.addView(buildNodeStrip(DiagEngine.NODE_NAMES));
        c.addView(Ui.spacer(act, 14));

        fastBtn = Ui.primary(act, "开始快速诊断", () -> {
            if (running) {
                if (cancelFlag != null) cancelFlag.set(true);
                stageView.setText("正在停止…");
                fastBtn.setEnabled(false);
            } else {
                run(false);
            }
        });
        c.addView(fastBtn);

        deepBtn = Ui.ghost(act, "深度诊断（含前 6 跳路由 & MTU）", () -> run(true));
        c.addView(deepBtn);

        progressBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 4));
        plp.topMargin = Ui.dp(act, 8);
        c.addView(progressBar, plp);

        stageView = Ui.text(act, "按无线 → 网关 → 出口 → DNS → HTTPS 全链路定界", 12, Ui.SUB);
        stageView.setGravity(Gravity.CENTER);
        stageView.setPadding(0, Ui.dp(act, 6), 0, 0);
        c.addView(stageView);

        // 2. 结论与可选上云卡（测完置顶展示）
        summaryCard = card();
        summaryCard.setVisibility(View.GONE);

        // 3. 逐项诊断明细卡
        resultCard = card("诊断明细");
        results = new LinearLayout(act);
        results.setOrientation(LinearLayout.VERTICAL);
        resultCard.addView(results);
        resultCard.setVisibility(View.GONE);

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

    private void run(boolean full) {
        if (running) return;
        running = true;
        cancelFlag = new AtomicBoolean(false);
        lastSavedFile = null;
        resetNodes();

        results.removeAllViews();
        resultCard.setVisibility(View.VISIBLE);
        summaryCard.setVisibility(View.GONE);
        summaryCard.removeAllViews();

        fastBtn.setText("停止诊断");
        fastBtn.setEnabled(true);
        fastBtn.setBackground(Ui.round(Ui.FAIL, 12, act, 0));
        deepBtn.setVisibility(View.GONE);
        progressBar.setProgress(5);
        progressBar.setVisibility(View.VISIBLE);
        stageView.setText("准备中…");
        stageView.setTextColor(Ui.ACCENT);

        final long t0 = System.currentTimeMillis();
        act.async(() -> {
            DiagEngine.Report rep = DiagEngine.run(act, full, cancelFlag, new DiagEngine.Progress() {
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
            last = rep;
            act.ui(() -> {
                running = false;
                fastBtn.setText("重新快速诊断");
                fastBtn.setEnabled(true);
                fastBtn.setBackground(Ui.round(Ui.ACCENT, 12, act, 0));
                deepBtn.setVisibility(View.VISIBLE);
                progressBar.setVisibility(View.GONE);
                stageView.setText((rep.canceled ? "已停止 · " : "完成 · ")
                        + Fmt.duration(System.currentTimeMillis() - t0));
                stageView.setTextColor(Ui.SUB);
                showSummary(rep);
                act.refreshSubtitle();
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

    private void showSummary(final DiagEngine.Report rep) {
        summaryCard.setVisibility(View.VISIBLE);
        summaryCard.removeAllViews();

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ScoreRingView ring = new ScoreRingView(act);
        ring.setScore(rep.score());
        int rsz = Ui.dp(act, 72);
        head.addView(ring, new LinearLayout.LayoutParams(rsz, rsz));

        LinearLayout right = new LinearLayout(act);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(Ui.dp(act, 14), 0, 0, 0);
        TextView g = Ui.text(act, rep.grade() + " · 诊断总评", 15.5f, Ui.TEXT);
        g.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        TextView st = Ui.text(act, (rep.fails() == 0 ? "无严重故障" : rep.fails() + " 项严重故障")
                + (rep.warns() > 0 ? " · " + rep.warns() + " 项关注" : ""), 12.5f, Ui.SUB);
        right.addView(g);
        right.addView(Ui.spacer(act, 3));
        right.addView(st);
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

        // 可选上云与分享操作区
        final RouteConfig cfg = RouteConfig.load(act);
        final TextView uploadBtn = Ui.primary(act, "上传诊断报告（" + cfg.syncTypeLabel() + "）", null);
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
                cm.setPrimaryClip(ClipData.newPlainText("C-Link Report", rep.text));
                act.toast("全量诊断报告已复制");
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

        // 折叠式全量现场取证预览
        final TextView rawView = Ui.mono(act, rep.text, 10.5f, Ui.SUB);
        rawView.setTextIsSelectable(true);
        rawView.setPadding(Ui.dp(act, 10), Ui.dp(act, 8), Ui.dp(act, 10), Ui.dp(act, 8));
        rawView.setBackground(Ui.kpiSurface(act));
        rawView.setVisibility(View.GONE);

        final TextView rawToggle = Ui.text(act, "▸ 查看全量现场取证报告（9 大类证据）", 12, Ui.SUB);
        rawToggle.setGravity(Gravity.CENTER);
        rawToggle.setPadding(0, Ui.dp(act, 10), 0, Ui.dp(act, 4));
        rawToggle.setOnClickListener(v -> {
            boolean show = rawView.getVisibility() != View.VISIBLE;
            rawView.setVisibility(show ? View.VISIBLE : View.GONE);
            rawToggle.setText((show ? "▾ 收起" : "▸ 查看") + "全量现场取证报告（9 大类证据）");
            rawToggle.setTextColor(show ? Ui.ACCENT : Ui.SUB);
        });
        summaryCard.addView(rawToggle);
        summaryCard.addView(rawView);

        // 若用户在设置中主动开启了「诊断报告自动上云」，测完自动上传
        if (!rep.canceled && cfg.diagAutoUpload && cfg.isSyncConfigured()) {
            doUploadReport(rep, uploadBtn);
        }
    }

    private File ensureSaved(DiagEngine.Report rep) {
        if (lastSavedFile == null || !lastSavedFile.isFile()) {
            lastSavedFile = Report.saveFile(act, rep.text, "diag");
        }
        return lastSavedFile;
    }

    private void doUploadReport(DiagEngine.Report rep, TextView btn) {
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

    private void doPushWebhook(DiagEngine.Report rep) {
        RouteConfig cfg = RouteConfig.load(act);
        if (cfg.webhookUrl.trim().isEmpty()) {
            act.toast("请先在「数据 → 保活与设置」配置群机器人 Webhook");
            return;
        }
        act.toast("正在推送摘要到群…");
        act.async(() -> {
            CloudSyncProviders.OpResult r = CloudSyncProviders.sendWebhook(
                    cfg.webhookUrl, "C-Link 上网诊断报告", Report.webhookSummary(rep));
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
}
