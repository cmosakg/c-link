package com.cmos.netdiag.core;

import android.content.Context;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 车机（车载 Wi-Fi 热点）一键诊断。
 *
 * 判定逻辑与 {@link DiagEngine} 相反：
 * <pre>
 *   上网诊断：链路 → 网关 → 公网 → DNS → HTTP，任何一环不通都是故障
 *   车机诊断：链路 → 车机可达 → 车机响应质量 → 车机服务 → （外网，可选加分）
 * </pre>
 * 车机热点不提供外网或 DNS 是常态，这两项只作为信息展示，不影响评分与结论。
 */
public final class CarDiag {

    public static final class Result {
        public CarNet.Env env;
        /** 统一维度表：与手机蜂窝采集同名同义，便于横向对比 */
        public Profile profile;
        public final List<DiagEngine.Item> items = new ArrayList<>();
        public final List<String> advice = new ArrayList<>();
        public final List<Integer> openPorts = new ArrayList<>();
        public int probePort;          // 可用于长稳探测的端口，0 表示只能 ICMP
        public boolean reachable;
        public boolean hasInternet;
        public String conclusion = "";
        public String text = "";
        public String json = "";
        public long elapsed;
        public int score = 100;

        public int fails() {
            int n = 0;
            for (DiagEngine.Item i : items) if (i.level == DiagEngine.FAIL) n++;
            return n;
        }
        public int warns() {
            int n = 0;
            for (DiagEngine.Item i : items) if (i.level == DiagEngine.WARN) n++;
            return n;
        }
        public String grade() {
            if (score >= 90) return "优秀";
            if (score >= 75) return "良好";
            if (score >= 60) return "一般";
            if (score >= 40) return "较差";
            return "很差";
        }
    }

    public interface Progress {
        void onStage(String stage);
        void onItem(DiagEngine.Item item);
    }

    private CarDiag() {}

    public static Result run(Context ctx, boolean includeSpeed, Progress p) {
        Result rep = new Result();
        long t0 = System.currentTimeMillis();
        rep.env = CarNet.detect(ctx);
        CarNet.Env e = rep.env;

        // ---- 0. 统一维度 ----
        // 先采集 Wi-Fi 框架能直接读到的部分（设备/接入身份/注册/信号/小区/地址），
        // 后面的探测结果再逐项回填。蜂窝专有维度保持 TBOX 占位，不参与评分。
        stage(p, "采集网络维度…");
        rep.profile = Profile.radio(ctx, e);

        // ---- 1. 热点 ----
        stage(p, "识别车机热点…");
        if (!e.wifi) {
            add(rep, p, new DiagEngine.Item("车机热点", DiagEngine.FAIL,
                    e.cellular ? "当前在用蜂窝数据，没有连接任何 Wi-Fi"
                            : "当前没有 Wi-Fi 连接"));
            rep.advice.add("先在系统设置里连接车机的 Wi-Fi 热点，再回来测试");
            rep.score = 0;
            rep.conclusion = "未接入任何 Wi-Fi：请先连接车机热点再测试。";
            finish(rep, t0);
            return rep;
        }
        String band = e.freq > 0 ? (e.freq < 3000 ? "2.4G" : "5G") : "";
        StringBuilder hot = new StringBuilder();
        hot.append(e.ssid.isEmpty() ? "(未取到 SSID)" : e.ssid);
        if (!e.vendor.isEmpty()) hot.append(" · ").append(e.vendor);
        if (!band.isEmpty()) hot.append(" · ").append(band);
        if (e.channel > 0) hot.append(" · CH").append(e.channel);
        hot.append(" · ").append(e.rssi).append(" dBm (").append(CarNet.signalGrade(e.rssi)).append(")");
        if (e.linkMbps > 0) hot.append(" · 链路 ").append(e.linkMbps).append(" Mbps");
        if (!e.security.isEmpty()) hot.append(" · ").append(e.security);
        int hotLevel = e.openNet ? DiagEngine.WARN : DiagEngine.OK;
        add(rep, p, new DiagEngine.Item("车机热点", hotLevel, hot.toString()));
        // 开放热点与"未验证外网"的统一提示由 CarNet.notes 提供，避免重复
        if (e.rssi < -75) {
            rep.advice.add("信号偏弱（" + e.rssi + " dBm）：靠后座或隔物体会掉连，测试时把平板放在中控附近");
        }

        if (e.gateway == null || e.gateway.isEmpty()) {
            add(rep, p, new DiagEngine.Item("车机地址", DiagEngine.FAIL, "没有取到默认网关，可能是 DHCP 未完成"));
            rep.advice.add("断开重连一次热点；若仍无网关，检查车机 DHCP 是否正常");
            rep.conclusion = "已连上热点但没取到车机地址（DHCP 未完成），无法继续测试。";
            computeScore(rep);
            finish(rep, t0);
            return rep;
        }

        // ---- 2. 本机地址 / DHCP ----
        stage(p, "检查 DHCP 分配…");
        StringBuilder addr = new StringBuilder();
        addr.append("本机 ").append(e.localIp.isEmpty() ? "-" : e.localIp);
        if (!e.netmask.isEmpty()) addr.append(" / ").append(e.netmask);
        addr.append(" · 车机 ").append(e.gateway);
        if (!e.dns1.isEmpty()) addr.append(" · DNS ").append(e.dns1);
        addr.append(" · MTU ").append(e.mtu);
        if (e.leaseSec > 0) addr.append(" · 租期 ").append(Fmt.duration(e.leaseSec * 1000L));
        boolean dhcpOk = !e.localIp.isEmpty() && !e.localIp.startsWith("169.254.");
        add(rep, p, new DiagEngine.Item("DHCP / 地址", dhcpOk ? DiagEngine.OK : DiagEngine.FAIL, addr.toString()));
        if (!dhcpOk) {
            rep.advice.add("拿到 169.254 开头的地址说明 DHCP 失败：车机热点可能未分配地址池或连接数已满");
        }

        // ---- 3. 车机可达性 ----
        stage(p, "探测车机 " + e.gateway + " 是否可达…");
        final List<Integer> open = new ArrayList<>();
        // 8 个候选端口并发探，串行最坏要 7s 以上
        java.util.concurrent.ExecutorService reachPool =
                java.util.concurrent.Executors.newFixedThreadPool(CarNet.PROBE_PORT_PRIORITY.length);
        for (final int port : CarNet.PROBE_PORT_PRIORITY) {
            reachPool.submit(() -> {
                PortScan.Item it = PortScan.probe(e.gateway, port, 900, false);
                if (it.open) synchronized (open) { open.add(it.port); }
            });
        }
        reachPool.shutdown();
        try { reachPool.awaitTermination(4, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException ignore) {}
        java.util.Collections.sort(open);
        boolean tcpOk = !open.isEmpty();
        long tcpMs = 0;
        if (tcpOk) {
            PortScan.Item first = PortScan.probe(e.gateway, open.get(0), 900, false);
            tcpMs = (long) first.ms;
        }
        rep.reachable = tcpOk;
        if (tcpOk) {
            rep.profile.put("link.tcpConnect", (double) tcpMs, DiagEngine.OK);
            add(rep, p, new DiagEngine.Item("车机可达", DiagEngine.OK,
                    e.gateway + " · TCP 建连成功 " + tcpMs + " ms（端口 " + open.get(0) + "）"));
        } else {
            // TCP 全不通时用 ICMP 二次确认，避免"车机屏蔽了端口"被误判为"车机不在"
            Ping.Stats ic = Ping.icmp(e.gateway, 3, 300, 0, 1, null);
            if (ic.recv > 0) {
                rep.reachable = true;
                add(rep, p, new DiagEngine.Item("车机可达", DiagEngine.WARN,
                        e.gateway + " · ICMP 可达但未开放常见 TCP 端口 · " + ic.summary()));
                rep.advice.add("车机能 ping 通但没有任何开放端口：可能关闭了调试口/管理页，属安全配置，不影响投屏与钥匙功能");
            } else {
                add(rep, p, new DiagEngine.Item("车机可达", DiagEngine.FAIL,
                        e.gateway + " · TCP 与 ICMP 均无响应"));
                rep.advice.add("热点已连上但车机不响应：车机 Wi-Fi 模组可能处于休眠，尝试打开车门/上电唤醒后再测");
            }
        }

        // ---- 4. 响应质量 ----
        if (rep.reachable) {
            stage(p, "测量车机响应质量…");
            if (tcpOk) {
                int port = open.get(0);
                Ping.Stats s = Ping.tcp(e.gateway, port, 5, 1000, null);
                int level = DiagEngine.OK;
                if (s.loss() > 20 || (!Double.isNaN(s.avg) && s.avg > 50)) level = DiagEngine.WARN;
                if (s.recv == 0) level = DiagEngine.FAIL;
                add(rep, p, new DiagEngine.Item("车机响应", level, "TCP:" + port + " · " + s.summary()));
                // 回填连通性维度：这两项才是和蜂窝侧真正可比的东西
                rep.profile.put("link.gwRtt", s.avg,
                        s.recv == 0 ? DiagEngine.FAIL : (!Double.isNaN(s.avg) && s.avg > 50
                                ? DiagEngine.WARN : DiagEngine.OK));
                rep.profile.put("link.gwLoss", s.loss(),
                        s.loss() > 20 ? DiagEngine.WARN : DiagEngine.OK);
                if (!Double.isNaN(s.jitter)) {
                    rep.profile.put("link.jitter", s.jitter,
                            s.jitter > 30 ? DiagEngine.WARN : DiagEngine.OK);
                }
                if (!Double.isNaN(s.jitter) && s.jitter > 30) {
                    rep.advice.add("车机响应抖动较大（" + Fmt.ms(s.jitter) + "），座舱可能有后台任务在占用 Wi-Fi 模组");
                }
            } else {
                add(rep, p, new DiagEngine.Item("车机响应", DiagEngine.INFO,
                        "仅 ICMP 可用，延迟参考值见上一项；长稳测试会继续用 ICMP 采样"));
            }
        }

        // ---- 5. 服务端口 ----
        if (rep.reachable) {
            stage(p, "扫描车机服务端口…");
            final List<PortScan.Item> found = new ArrayList<>();
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(7);
            for (final int port : CarNet.CAR_PORTS) {
                pool.submit(() -> {
                    PortScan.Item it = PortScan.probe(e.gateway, port, 700, true);
                    if (it.open) synchronized (found) { found.add(it); }
                });
            }
            pool.shutdown();
            try { pool.awaitTermination(8, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException ignore) {}
            java.util.Collections.sort(found, (a, b) -> Integer.compare(a.port, b.port));
            for (PortScan.Item it : found) {
                if (!rep.openPorts.contains(it.port)) rep.openPorts.add(it.port);
            }
            if (rep.openPorts.isEmpty()) {
                add(rep, p, new DiagEngine.Item("车机服务", DiagEngine.INFO, "常见端口均未开放（安全配置下的正常现象）"));
            } else {
                StringBuilder sb = new StringBuilder();
                for (PortScan.Item it : found) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(it.port).append(" ").append(CarNet.portLabel(it.port));
                    if (it.banner != null && !it.banner.isEmpty()) {
                        String b = it.banner.length() > 40 ? it.banner.substring(0, 40) + "…" : it.banner;
                        sb.append("  「").append(b).append("」");
                    }
                }
                add(rep, p, new DiagEngine.Item("车机服务", DiagEngine.OK,
                        "开放 " + rep.openPorts.size() + " 个端口\n" + sb));
                if (rep.openPorts.contains(5555)) {
                    rep.advice.add("车机开放了 5555（ADB）：调试方便，但量产车上存在被同级设备接入的风险");
                }
                if (rep.openPorts.contains(23)) {
                    rep.advice.add("车机开放了 23（Telnet，明文）：建议确认是否为遗留调试口");
                }
            }
            rep.probePort = CarNet.pickProbePort(rep.openPorts);
        }

        // ---- 6. 管理页 ----
        if (rep.reachable && (rep.openPorts.contains(80) || rep.openPorts.contains(8080)
                || rep.openPorts.contains(443) || rep.openPorts.contains(8443))) {
            stage(p, "访问车机管理页…");
            String[] urls;
            if (rep.openPorts.contains(443)) urls = new String[]{"https://" + e.gateway, "http://" + e.gateway};
            else if (rep.openPorts.contains(8443)) urls = new String[]{"https://" + e.gateway + ":8443"};
            else if (rep.openPorts.contains(8080)) urls = new String[]{"http://" + e.gateway + ":8080", "http://" + e.gateway};
            else urls = new String[]{"http://" + e.gateway};
            HttpProbe.Result best = null;
            for (String u : urls) {
                HttpProbe.Result r = HttpProbe.probe(u, 3000, true);
                if (r.code > 0) { best = r; break; }
            }
            if (best == null) {
                add(rep, p, new DiagEngine.Item("车机管理页", DiagEngine.WARN, "端口开放但 HTTP 无响应"));
            } else {
                String title = htmlTitle(best.bodyHead);
                StringBuilder sb = new StringBuilder();
                sb.append(best.finalUrl).append(" · HTTP ").append(best.code)
                        .append(" · TTFB ").append(Fmt.ms(best.ttfbMs));
                if (!title.isEmpty()) sb.append("\n「").append(title).append("」");
                if (!best.redirects.isEmpty()) sb.append("\n跳转 ").append(best.redirects.size()).append(" 次");
                rep.profile.put("link.ttfb", best.ttfbMs,
                        best.ttfbMs > 1500 ? DiagEngine.WARN : DiagEngine.OK);
                add(rep, p, new DiagEngine.Item("车机管理页", DiagEngine.OK, sb.toString()));
            }
        }

        // ---- 7. 外网（信息项，不影响评分）----
        stage(p, "检查外网出口（可选）…");
        Ping.Stats pub = Ping.icmp("223.5.5.5", 2, 300, 0, 1, null);
        rep.hasInternet = pub.recv > 0;
        if (rep.hasInternet) {
            // 有外网才谈得上 DNS 与带宽，这两项直接对齐蜂窝侧的体验维度
            Dns.Result dr = Dns.systemResolve("www.baidu.com", 2500);
            if (dr.ok()) {
                rep.profile.put("link.dnsMs", dr.ms, dr.ms > 200 ? DiagEngine.WARN : DiagEngine.OK);
            }
            add(rep, p, new DiagEngine.Item("外网出口", DiagEngine.OK,
                    "车机转发了外网 · " + pub.summary()));
        } else {
            add(rep, p, new DiagEngine.Item("外网出口", DiagEngine.INFO,
                    "无外网（车机热点常见设计，不影响车内功能测试）"));
        }

        // ---- 8. 带宽（可选）----
        if (includeSpeed && rep.hasInternet) {
            stage(p, "测量车机转发的带宽…");
            SpeedTest.Result sp = SpeedTest.run(8000, null);
            if (sp.downBytesPerSec > 0) {
                rep.profile.put("link.downMbps", sp.downBytesPerSec * 8d / 1e6,
                        sp.downBytesPerSec * 8 > 20e6 ? DiagEngine.OK : DiagEngine.WARN);
                if (sp.upBytesPerSec > 0) {
                    rep.profile.put("link.upMbps", sp.upBytesPerSec * 8d / 1e6, DiagEngine.INFO);
                }
                add(rep, p, new DiagEngine.Item("带宽", DiagEngine.OK,
                        "下载 " + sp.down() + " · 上传 " + sp.up()
                                + (sp.latencyMs > 0 ? " · 延迟 " + Fmt.ms(sp.latencyMs) : "")));
            } else {
                add(rep, p, new DiagEngine.Item("带宽", DiagEngine.WARN,
                        sp.error == null ? "测速失败" : sp.error));
            }
        }

        computeScore(rep);
        rep.conclusion = conclusion(rep);
        rep.advice.addAll(0, CarNet.notes(e));
        finish(rep, t0);
        return rep;
    }

    /**
     * 长稳测试结束后回填稳定性维度，并重算评分与报告。
     * 稳定性是车机场景最关键的维度，不能因为「先跑诊断、后跑长稳」就漏掉。
     */
    public static void afterStability(Result r, StabilityTest.Stats st) {
        if (r == null || st == null) return;
        if (r.profile != null) r.profile.stability(st);
        computeScore(r);
        r.text = buildText(r);
        r.json = r.profile == null ? "{}" : r.profile.toJson("car-wifi-stability");
    }

    private static void computeScore(Result r) {
        // 以统一维度为准：每项按自身阈值扣分，TBOX 占位项本来就不参与（score() 已跳过）
        int s = r.profile == null ? 100 : r.profile.score();
        if (!r.reachable) s -= 45;
        else if (r.openPorts.isEmpty()) s -= 5;
        if (r.env.openNet) s -= 8;
        r.score = Math.max(0, Math.min(100, s));
    }

    private static String conclusion(Result r) {
        if (!r.reachable) {
            return "车机不可达：平板已经连上热点，但车机自身没有响应。问题在车机 Wi-Fi 模组或热点配置，不是平板。";
        }
        StringBuilder c = new StringBuilder();
        if (r.openPorts.isEmpty()) {
            c.append("车机在线，未发现开放服务端口（安全配置下正常）。");
        } else {
            c.append("车机在线，开放 ").append(r.openPorts.size()).append(" 个服务端口（")
                    .append(joinPorts(r.openPorts)).append("）。");
        }
        if (!r.hasInternet) {
            c.append("热点未转发外网，属常见设计。");
        } else {
            c.append("热点可转发外网。");
        }
        if (r.env.openNet) c.append("注意该热点为开放网络。");
        return c.toString();
    }

    private static String joinPorts(List<Integer> ports) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < ports.size() && i < 6; i++) {
            if (i > 0) b.append("/");
            b.append(ports.get(i));
        }
        if (ports.size() > 6) b.append("…");
        return b.toString();
    }

    private static String htmlTitle(String body) {
        if (body == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?is)<title[^>]*>(.*?)</title>").matcher(body);
        if (m.find()) {
            String t = m.group(1).replaceAll("\\s+", " ").trim();
            return t.length() > 60 ? t.substring(0, 60) : t;
        }
        return "";
    }

    private static void finish(Result rep, long t0) {
        rep.elapsed = System.currentTimeMillis() - t0;
        rep.text = buildText(rep);
        rep.json = rep.profile == null ? "{}"
                : rep.profile.toJson(rep.env != null && rep.env.wifi ? "car-wifi" : "car-wifi-unattached");
    }

    /** 车机测试报告文本。维度分区与 CellMon 采集同名，方便与蜂窝侧或 TBOX 日志并排对比 */
    public static String buildText(Result rep) {
        CarNet.Env e = rep.env;
        StringBuilder s = new StringBuilder();
        s.append("====================================\n");
        s.append("      NetDiag 车机 Wi-Fi 测试报告\n");
        s.append("====================================\n");
        s.append("时间: ").append(Fmt.time()).append('\n');
        s.append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (Android ").append(Build.VERSION.RELEASE).append(")\n");
        s.append("耗时: ").append(Fmt.duration(rep.elapsed)).append('\n');
        s.append("被测对象: ").append(e.gateway == null || e.gateway.isEmpty()
                ? "未连接车机" : e.gateway + "（车机网关）").append('\n');
        s.append('\n');

        s.append("========== 统一维度表 ==========\n");
        if (rep.profile != null) s.append(rep.profile.toText());

        if (rep.profile != null && rep.profile.tboxPending() > 0) {
            s.append("\n---------- 待 TBOX 日志补全 ----------\n");
            s.append("以下 ").append(rep.profile.tboxPending())
                    .append(" 项 Wi-Fi 侧采不到，未参与评分：\n");
            StringBuilder keys = new StringBuilder();
            for (Profile.Metric m : rep.profile.metrics) {
                if (m.source != Profile.SRC_TBOX || m.filled()) continue;
                if (keys.length() > 0) keys.append(" / ");
                keys.append(m.key);
            }
            s.append(keys).append('\n');
            s.append("把车机 TBOX 日志与这份报告一起交给分析，即可补齐 RSRP/SINR/PCI/CA 等蜂窝侧指标。\n");
        }

        s.append('\n');
        s.append("========== 车机检查项 ==========\n");
        for (DiagEngine.Item i : rep.items) {
            s.append('[').append(i.icon()).append("] ").append(i.name).append('\n');
            s.append("    ").append(i.detail).append('\n');
        }
        s.append('\n');

        s.append("========== 结论 ==========\n");
        s.append(rep.conclusion).append('\n');
        s.append("车机评分: ").append(rep.score).append("/100 (").append(rep.grade()).append(")\n");
        s.append('\n');

        if (!rep.advice.isEmpty()) {
            s.append("---------- 建议 ----------\n");
            int n = 1;
            for (String a : rep.advice) s.append(n++).append(". ").append(a).append('\n');
            s.append('\n');
        }
        s.append("---------- 由 NetDiag 生成 ----------\n");
        return s.toString();
    }

    private static void stage(Progress p, String s) {
        if (p != null) p.onStage(s);
    }

    private static void add(Result r, Progress p, DiagEngine.Item i) {
        r.items.add(i);
        if (p != null) p.onItem(i);
    }

    /** 供 UI 显示：车机环境一行摘要 */
    public static String envLine(CarNet.Env e) {
        if (!e.wifi) return "未连接 Wi-Fi";
        StringBuilder b = new StringBuilder();
        b.append(e.ssid.isEmpty() ? "(无 SSID)" : e.ssid);
        if (!e.vendor.isEmpty()) b.append(" · ").append(e.vendor);
        if (!e.gateway.isEmpty()) b.append(" · 车机 ").append(e.gateway);
        b.append(" · ").append(String.format(Locale.US, "%d dBm", e.rssi));
        return b.toString();
    }
}
