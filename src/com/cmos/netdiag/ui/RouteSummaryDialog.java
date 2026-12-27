package com.cmos.netdiag.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.route.RouteAnalyzer;
import com.cmos.netdiag.route.RouteShareProvider;

import java.io.File;

/**
 * 路测完成异常总结弹窗（也供数据页查看历史 CSV 总结）。
 *
 * 第一眼给出「正常 / 轻度异常 / 建议进一步分析」明确结论，
 * 列出带精确发生时段的异常清单、核心指标概览与人工打点，
 * 支持一键复制群报摘要与分享原始 CSV。
 */
public final class RouteSummaryDialog {

    private RouteSummaryDialog() {}

    public static void show(MainActivity act, RouteAnalyzer.Summary sum) {
        if (act == null || sum == null || act.isFinishing() || act.isDestroyed()) return;

        int accent = colorOf(sum.level);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.CARD);
        root.setPadding(Ui.dp(act, 18), Ui.dp(act, 16), Ui.dp(act, 18), Ui.dp(act, 14));

        // 1. 顶部结论横幅（一眼决定是否要进一步分析）
        LinearLayout banner = new LinearLayout(act);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setBackground(Ui.round(Ui.blend(accent, 0.14f), 12, act, Ui.blend(accent, 0.45f)));
        banner.setPadding(Ui.dp(act, 14), Ui.dp(act, 12), Ui.dp(act, 14), Ui.dp(act, 12));

        String dot = sum.level == RouteAnalyzer.LEVEL_SEVERE ? "● "
                : (sum.level == RouteAnalyzer.LEVEL_WARN ? "● " : "✓ ");
        TextView verdict = Ui.text(act, dot + sum.verdictTitle, 16.5f, accent);
        verdict.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        banner.addView(verdict);

        TextView sub = Ui.text(act, sum.verdictSub, 12, Ui.TEXT);
        sub.setPadding(0, Ui.dp(act, 4), 0, 0);
        banner.addView(sub);
        root.addView(banner);

        // 元信息行
        StringBuilder meta = new StringBuilder();
        meta.append(sum.modeLabel());
        if (!sum.tag.isEmpty()) meta.append(" · ").append(sum.tag);
        if (!sum.ssid.isEmpty()) meta.append(" · ").append(sum.ssid);
        meta.append("\n").append(sum.timeRangeText())
                .append("（").append(sum.durationText()).append(" · ").append(sum.totalRows).append(" 行）");
        TextView metaTv = Ui.text(act, meta.toString(), 11.5f, Ui.SUB);
        metaTv.setPadding(Ui.dp(act, 2), Ui.dp(act, 10), Ui.dp(act, 2), Ui.dp(act, 8));
        root.addView(metaTv);

        // 2. 中部可滚动内容（核心指标 + 异常清单 + 打点），在 onMeasure 阶段限高，避免弹窗底部出现多余留白
        final int maxScrollPx = Ui.dp(act, 340);
        ScrollView sv = new ScrollView(act) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec,
                        MeasureSpec.makeMeasureSpec(maxScrollPx, MeasureSpec.AT_MOST));
            }
        };
        sv.setBackground(Ui.kpiSurface(act));
        LinearLayout content = new LinearLayout(act);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10));
        sv.addView(content);

        // 核心指标汇总
        content.addView(Ui.label(act, "核 心 指 标 概 览"));
        content.addView(Ui.spacer(act, 4));
        if (!"-".equals(sum.metricSignal)) metricRow(act, content, "信号质量", sum.metricSignal);
        if (!"-".equals(sum.metricExtPing)) {
            metricRow(act, content, "SWITCH".equals(sum.mode) ? "切网汇总" : "外网连通", sum.metricExtPing);
        }
        if ("CAR".equals(sum.mode) && !"-".equals(sum.metricGwPing)) {
            metricRow(act, content, "车机网关", sum.metricGwPing);
        }
        if (!"-".equals(sum.metricSpeed)) metricRow(act, content, "吞吐测速", sum.metricSpeed);
        if (!"-".equals(sum.metricMobility)) metricRow(act, content, "链路稳定", sum.metricMobility);

        if (!sum.switchDirs.isEmpty()) {
            content.addView(Ui.spacer(act, 8));
            content.addView(Ui.divider(act));
            content.addView(Ui.spacer(act, 8));
            content.addView(Ui.label(act, "按 切 换 方 向 分 组（最 慢 排 前）"));
            content.addView(Ui.spacer(act, 4));
            for (RouteAnalyzer.SwitchDirStat d : sum.switchDirs) {
                String val = String.format(java.util.Locale.US, "%d次 · 均值 %.2fs（%.2f~%.2fs）",
                        d.count, d.avgMs / 1000.0, d.minMs / 1000.0, d.maxMs / 1000.0);
                metricRow(act, content, d.label, val);
            }
        }

        content.addView(Ui.spacer(act, 8));
        content.addView(Ui.divider(act));
        content.addView(Ui.spacer(act, 8));

        // 异常清单
        String fHead = sum.findings.isEmpty()
                ? "异 常 检 查 结 果"
                : ("异 常 清 单（严重 " + sum.severeCount + " / 关注 " + sum.warnCount + "）");
        content.addView(Ui.label(act, fHead));
        content.addView(Ui.spacer(act, 6));

        if (sum.findings.isEmpty()) {
            TextView ok = Ui.text(act, "✓ 本次路测未检出断网、高丢包、严重弱信号或测速失败，无需进一步人工逐行分析。",
                    12.5f, Ui.OK);
            content.addView(ok);
        } else {
            for (int i = 0; i < sum.findings.size(); i++) {
                RouteAnalyzer.Finding f = sum.findings.get(i);
                int fc = colorOf(f.level);
                LinearLayout item = new LinearLayout(act);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 6));

                String tag = f.level == RouteAnalyzer.LEVEL_SEVERE ? "[严重] " : "[关注] ";
                TextView ft = Ui.text(act, tag + f.title, 13, fc);
                ft.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                item.addView(ft);

                if (f.detail != null && !f.detail.isEmpty()) {
                    TextView fd = Ui.text(act, f.detail, 11.5f, Ui.SUB);
                    fd.setPadding(0, Ui.dp(act, 2), 0, 0);
                    item.addView(fd);
                }
                content.addView(item);
                if (i < sum.findings.size() - 1) content.addView(Ui.divider(act));
            }
        }

        // 人工打点
        if (!sum.marks.isEmpty()) {
            content.addView(Ui.spacer(act, 8));
            content.addView(Ui.divider(act));
            content.addView(Ui.spacer(act, 8));
            content.addView(Ui.label(act, "人 工 打 点（" + sum.marks.size() + " 处）"));
            content.addView(Ui.spacer(act, 4));
            StringBuilder mb = new StringBuilder();
            int max = Math.min(10, sum.marks.size());
            for (int i = 0; i < max; i++) {
                if (i > 0) mb.append("\n");
                RouteAnalyzer.MarkItem m = sum.marks.get(i);
                mb.append(m.time).append("  ").append(m.label);
                if (!m.coord.isEmpty()) mb.append("  @").append(m.coord);
            }
            if (sum.marks.size() > max) {
                mb.append("\n… 共 ").append(sum.marks.size()).append(" 处打点");
            }
            content.addView(Ui.mono(act, mb.toString(), 11.5f, Ui.ACCENT));
        }

        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.bottomMargin = Ui.dp(act, 12);
        sv.setLayoutParams(svlp);
        root.addView(sv);

        // 3. 底部操作按钮行
        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        final AlertDialog dlg = new AlertDialog.Builder(act)
                .setView(root)
                .create();

        TextView copyBtn = actionChip(act, "复制摘要", Ui.ACCENT, true, () -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("NetDiag-Summary", sum.toPlainText()));
                act.toast("路测异常摘要已复制，可直接发群");
            }
        });
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = Ui.dp(act, 8);
        btnRow.addView(copyBtn, b1);

        if (sum.file != null && sum.file.exists()) {
            TextView shareBtn = actionChip(act, "分享 CSV", Ui.TEXT, false, () -> shareCsv(act, sum.file));
            LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b2.rightMargin = Ui.dp(act, 8);
            btnRow.addView(shareBtn, b2);
        }

        TextView closeBtn = actionChip(act, "知道了", Ui.SUB, false, dlg::dismiss);
        btnRow.addView(closeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f));
        root.addView(btnRow);

        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(Ui.round(Ui.CARD, 16, act, Ui.STROKE));
        }
        Ui.clampDialogWidth(dlg, act);
    }

    public static int colorOf(int level) {
        if (level == RouteAnalyzer.LEVEL_SEVERE) return Ui.FAIL;
        if (level == RouteAnalyzer.LEVEL_WARN) return Ui.WARN;
        return Ui.OK;
    }

    private static void metricRow(Context ctx, LinearLayout parent, String k, String v) {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, Ui.dp(ctx, 3), 0, Ui.dp(ctx, 3));
        TextView kt = Ui.text(ctx, k, 12, Ui.SUB);
        kt.setMinWidth(Ui.dp(ctx, 68));
        kt.setPadding(0, 0, Ui.dp(ctx, 8), 0);
        TextView vt = Ui.mono(ctx, v, 12, Ui.TEXT);
        vt.setGravity(Gravity.END);
        r.addView(kt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(r);
    }

    private static TextView actionChip(Context ctx, String text, int fg, boolean primary, Runnable onClick) {
        TextView tv = Ui.text(ctx, text, 13, primary ? Ui.ON_ACCENT : fg);
        tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 11), Ui.dp(ctx, 10), Ui.dp(ctx, 11));
        if (primary) {
            tv.setBackground(Ui.ripple(Ui.gradient(Ui.ACCENT, Ui.ACCENT_DEEP, 10, ctx), Ui.RIPPLE_ON_ACCENT));
        } else {
            tv.setBackground(Ui.ripple(Ui.round(Ui.CARD_HI, 10, ctx, 0), Ui.RIPPLE_LIGHT));
        }
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private static void shareCsv(MainActivity act, File f) {
        try {
            Uri u = Uri.parse("content://" + RouteShareProvider.authority(act) + "/" + f.getName());
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/csv");
            i.putExtra(Intent.EXTRA_STREAM, u);
            i.putExtra(Intent.EXTRA_SUBJECT, f.getName());
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(i, "分享路测数据"));
        } catch (Throwable t) {
            act.toast("分享失败");
        }
    }
}
