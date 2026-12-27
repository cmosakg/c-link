package com.cmos.netdiag.core;

import android.content.Context;
import android.os.Build;

import com.cmos.netdiag.route.RouteLog;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 全量排障诊断报告生成、本地归档与群消息摘要 */
public final class Report {

    private Report() {}

    public static String build(Context ctx, DiagEngine.Report rep, boolean full) {
        StringBuilder s = new StringBuilder();
        s.append("========================================\n");
        s.append("   ").append(Channel.APP_NAME).append(" 全量网络故障诊断报告")
                .append(full ? "（深度）" : "（快速）").append('\n');
        s.append("========================================\n");
        if (!rep.anchorDump.isEmpty()) {
            s.append(rep.anchorDump).append('\n');
        } else {
            s.append("采集时间: ").append(Fmt.time()).append('\n');
            s.append("设备型号: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    .append(" (Android ").append(Build.VERSION.RELEASE).append(")\n");
        }
        s.append("诊断耗时: ").append(Fmt.duration(rep.elapsed)).append('\n');
        s.append("5 节点状态: ").append(nodeSummaryLine(DiagEngine.NODE_NAMES, rep.nodeLevels)).append("\n\n");

        s.append("---------- 结论与评分 ----------\n");
        s.append("健康评分: ").append(rep.score()).append("/100 (").append(rep.grade()).append(")\n");
        s.append(rep.conclusion).append('\n');
        if (!rep.advice.isEmpty()) {
            s.append("\n排障建议：\n");
            int n = 1;
            for (String a : rep.advice) {
                s.append("  ").append(n++).append(". ").append(a).append('\n');
            }
        }
        s.append('\n');

        s.append("---------- 逐项检查明细 ----------\n");
        for (DiagEngine.Item i : rep.items) {
            s.append('[').append(i.icon()).append("] ").append(i.name).append('\n');
            s.append("    ").append(i.detail.replace("\n", "\n    ")).append('\n');
        }
        s.append('\n');

        if (!rep.netEnvDump.isEmpty()) {
            s.append("---------- 网络环境与代理 ----------\n");
            s.append(rep.netEnvDump).append("\n\n");
        }
        if (!rep.radioDump.isEmpty()) {
            s.append("---------- 5G/4G 蜂窝基站与邻区 ----------\n");
            s.append(rep.radioDump).append("\n\n");
        }
        if (!rep.wifiDump.isEmpty()) {
            s.append("---------- Wi-Fi 射频与同频干扰 ----------\n");
            s.append(rep.wifiDump).append("\n\n");
        }
        if (!rep.egressDump.isEmpty()) {
            s.append("---------- 公网出口归属 ----------\n");
            s.append(rep.egressDump).append("\n\n");
        }
        if (!rep.dnsDump.isEmpty()) {
            s.append("---------- DNS 并发解析明细（A / AAAA） ----------\n");
            s.append(rep.dnsDump).append("\n\n");
        }
        if (!rep.tlsDump.isEmpty()) {
            s.append("---------- HTTPS / TLS 与证书明细 ----------\n");
            s.append(rep.tlsDump).append("\n");
            if (rep.clockSkewSec != Long.MIN_VALUE) {
                s.append("  系统时钟偏差: ").append(rep.clockSkewSec).append(" 秒\n");
            }
            s.append('\n');
        }
        if (!rep.pathDump.isEmpty()) {
            s.append("---------- 路径 MTU 与路由追踪 ----------\n");
            s.append(rep.pathDump).append("\n\n");
        }
        if (!rep.stackDump.isEmpty()) {
            s.append("---------- 本机网络栈与路由表 ----------\n");
            s.append(rep.stackDump).append("\n\n");
        }

        s.append("---------- 完整系统网络参数 ----------\n");
        for (NetInfo.Section sec : NetInfo.collect(ctx)) {
            s.append('[').append(sec.title).append("]\n");
            for (java.util.Map.Entry<String, String> e : sec.kv.entrySet()) {
                s.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            }
        }
        s.append("\n---------- 由 ").append(Channel.APP_NAME).append(" 生成 ----------\n");
        return s.toString();
    }

    /** 供群机器人 Webhook 推送的精炼排障摘要（上网诊断） */
    public static String webhookSummary(DiagEngine.Report rep) {
        StringBuilder sb = new StringBuilder();
        String badge = rep.fails() > 0 ? "🔴" : (rep.warns() > 0 ? "🟡" : "🟢");
        sb.append(badge).append(" 评分 ").append(rep.score()).append("/100（").append(rep.grade()).append("）\n");
        sb.append("链路：").append(nodeSummaryLine(DiagEngine.NODE_NAMES, rep.nodeLevels)).append('\n');
        sb.append("定界：").append(rep.conclusion).append('\n');
        for (DiagEngine.Item it : rep.items) {
            if (it.level == DiagEngine.FAIL || it.level == DiagEngine.WARN
                    || "出口归属".equals(it.name) || "蜂窝基站射频".equals(it.name)) {
                sb.append("• [").append(it.icon()).append("] ").append(it.name)
                        .append("：").append(it.detail.replace('\n', ' ')).append('\n');
            }
        }
        return sb.toString().trim();
    }

    /** 供群机器人 Webhook 推送的精炼排障摘要（车机诊断） */
    public static String webhookSummary(CarDiag.Result rep) {
        StringBuilder sb = new StringBuilder();
        String badge = rep.fails() > 0 || !rep.reachable ? "🔴" : (rep.warns() > 0 ? "🟡" : "🟢");
        sb.append(badge).append(" 车机评分 ").append(rep.score).append("/100（").append(rep.grade()).append("）\n");
        sb.append("链路：").append(nodeSummaryLine(CarDiag.NODE_NAMES, rep.nodeLevels)).append('\n');
        sb.append("定界：").append(rep.conclusion).append('\n');
        if (rep.env != null && !rep.env.ssid.isEmpty()) {
            sb.append("热点：").append(rep.env.ssid)
                    .append(" · 网关 ").append(rep.env.gateway)
                    .append(" · ").append(rep.env.rssi).append(" dBm\n");
        }
        if (!rep.egressInfo.isEmpty()) {
            sb.append("车机出口：").append(rep.egressInfo).append('\n');
        }
        return sb.toString().trim();
    }

    public static String nodeSummaryLine(String[] names, int[] levels) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.length && i < levels.length; i++) {
            if (i > 0) sb.append(" → ");
            String ic = levels[i] == DiagEngine.OK ? "✓"
                    : (levels[i] == DiagEngine.WARN ? "!"
                    : (levels[i] == DiagEngine.FAIL ? "✗" : "·"));
            sb.append(names[i]).append('(').append(ic).append(')');
        }
        return sb.toString();
    }

    /** 保存到应用外部 reports 目录（命名与服务端 [A-Za-z0-9._-] 规范完全一致，可直接上云） */
    public static File saveFile(Context ctx, String content, String prefix) {
        try {
            File dir = ctx.getExternalFilesDir("reports");
            if (dir == null) dir = new File(ctx.getFilesDir(), "reports");
            if (!dir.exists()) dir.mkdirs();
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            String dev = RouteLog.deviceId(ctx);
            String name = prefix + "_" + dev + "_" + ts + ".txt";
            File f = new File(dir, name);
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(content.getBytes("UTF-8"));
            fo.close();
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 兼容旧调用：保存并返回绝对路径 */
    public static String save(Context ctx, String content, String prefix) {
        File f = saveFile(ctx, content, prefix);
        return f == null ? null : f.getAbsolutePath();
    }

    public static String kvBlock(String title, java.util.Map<String, String> kv) {
        StringBuilder s = new StringBuilder("[" + title + "]\n");
        for (java.util.Map.Entry<String, String> e : kv.entrySet()) {
            s.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        return s.toString();
    }

    public static String join(List<String> lines) {
        StringBuilder s = new StringBuilder();
        for (String l : lines) s.append(l).append('\n');
        return s.toString();
    }
}
