package com.cmos.netdiag.core;

import android.content.Context;
import android.os.Build;

import com.cmos.netdiag.route.NetLink;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 车机（车载 Wi-Fi 热点）一键故障诊断引擎。
 *
 * 5 节点链路：
 *   [0] 热点（Wi-Fi 射频、频段/信道、周边干扰、安全加密）
 *   [1] DHCP（本机 IP、子网掩码、网关、DNS、MTU、租期）
 *   [2] 网关（车机网关 TCP/ICMP 可达 + RTT/抖动/丢包）
 *   [3] 服务（14 个车机常见端口 + Banner + 管理页响应）
 *   [4] 外网（ICMP + TCP 443 双确认，有外网时自动识别车机出口运营商/IP 与时钟）
 */
public final class CarDiag {

    public static final String[] NODE_NAMES = {"热点", "DHCP", "网关", "服务", "外网"};

    public static final class Result {
        public CarNet.Env env;
        public Profile profile;
        public final List<DiagEngine.Item> items = new ArrayList<>();
        public final List<String> advice = new ArrayList<>();
        public final List<Integer> openPorts = new ArrayList<>();
        public final int[] nodeLevels = {
                DiagEngine.NODE_WAIT, DiagEngine.NODE_WAIT, DiagEngine.NODE_WAIT,
                DiagEngine.NODE_WAIT, DiagEngine.NODE_WAIT
        };
        public int probePort;
        public boolean reachable;
        public boolean hasInternet;
        public boolean canceled;
        public String egressInfo = "";
        public String anchorDump = "";
        public String wifiDump = "";
        public String stackDump = "";
        public String radioDump = "";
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
        default void onNode(int nodeIdx, int state) {}
        default void onProgress(int step, int total) {}
    }

    private CarDiag() {}

    public static Result run(Context ctx, boolean includeSpeed, Progress p) {
        return run(ctx, includeSpeed, null, p);
    }

    public static Result run(Context ctx, boolean includeSpeed, AtomicBoolean cancel, Progress p) {
        Result rep = new Result();
        long t0 = System.currentTimeMillis();
        int totalSteps = includeSpeed ? 8 : 7;
        int step = 0;

        // ---- 0. 现场取证锚点 + 环境 ----
        progress(p, ++step, totalSteps);
        node(rep, p, 0, DiagEngine.NODE_RUN);
        stage(p, "识别车机热点与现场环境…");

        rep.env = CarNet.detect(ctx);
        CarNet.Env e = rep.env;
        rep.profile = Profile.radio(ctx, e);
        rep.anchorDump = DiagEngine.collectAnchor(ctx);
        rep.stackDump = NetStack.appView(ctx);
        try {
            rep.radioDump = DiagEngine.buildRadioEvidence(new RadioMonitor(ctx).poll());
        } catch (Throwable ignore) {}

        // ---- 1. 热点 ----
        if (!e.wifi) {
            node(rep, p, 0, DiagEngine.FAIL);
            add(rep, p, new DiagEngine.Item("车机热点", DiagEngine.FAIL,
                    e.cellular ? "当前在用蜂窝数据，未连接任何 Wi-Fi" : "当前未连接 Wi-Fi"));
            rep.advice.add("请先在系统设置里连接车机的 Wi-Fi 热点，再回来测试");
            rep.score = 0;
            rep.conclusion = "未接入任何 Wi-Fi：请先连接车机热点再进行诊断。";
            finish(rep, t0);
            return rep;
        }

        DiagEngine.WifiDetail wd = DiagEngine.collectWifiDetail(ctx);
        rep.wifiDump = wd.dump;
        boolean vpnOn = NetLink.vpnActive(ctx);

        String band = e.freq > 0 ? (e.freq < 3000 ? "2.4G" : "5G") : "";
        StringBuilder hot = new StringBuilder();
        hot.append(e.ssid.isEmpty() ? "(未取到 SSID)" : e.ssid);
        if (!e.vendor.isEmpty()) hot.append(" · ").append(e.vendor);
        if (!band.isEmpty()) hot.append(" · ").append(band);
        if (e.channel > 0) hot.append(" · CH").append(e.channel);
        hot.append(" · ").append(e.rssi).append(" dBm (").append(CarNet.signalGrade(e.rssi)).append(")");
        if (e.linkMbps > 0) hot.append(" · ").append(e.linkMbps).append(" Mbps");
        if (!e.security.isEmpty()) hot.append(" · ").append(e.security);
        if (wd.coChannelCount > 0) hot.append(" · 同频干扰 ").append(wd.coChannelCount).append(" AP");
        if (vpnOn) hot.append(" · VPN 已开");
        int hotLevel = (e.openNet || e.rssi < -75 || wd.coChannelCount >= 5) ? DiagEngine.WARN : DiagEngine.OK;
        add(rep, p, new DiagEngine.Item("车机热点", hotLevel, hot.toString()));
        node(rep, p, 0, hotLevel);
        if (e.rssi < -75) {
            rep.advice.add("热点信号偏弱（" + e.rssi + " dBm）：隔挡易掉连，测试时请将设备放在中控附近");
        }
        if (vpnOn) {
            rep.advice.add("当前设备开启了 VPN：可能拦截车机内网地址或干扰外网测速，建议关闭后复测");
        }

        if (isCanceled(cancel, rep)) { finish(rep, t0); return rep; }

        // ---- 2. DHCP / 地址 ----
        progress(p, ++step, totalSteps);
        node(rep, p, 1, DiagEngine.NODE_RUN);
        stage(p, "检查车机 DHCP 地址分配…");
        if (e.gateway == null || e.gateway.isEmpty()) {
            node(rep, p, 1, DiagEngine.FAIL);
            add(rep, p, new DiagEngine.Item("DHCP / 地址", DiagEngine.FAIL, "未获取到车机默认网关，DHCP 可能未完成"));
            rep.advice.add("断开重连热点；若仍无网关，检查车机 DHCP 服务是否正常或连接数已满");
            rep.conclusion = "已连上热点但未分配车机网关（DHCP 异常），无法继续探测。";
            computeScore(rep);
            finish(rep, t0);
            return rep;
        }
        StringBuilder addr = new StringBuilder();
        addr.append("本机 ").append(e.localIp.isEmpty() ? "-" : e.localIp);
        if (!e.netmask.isEmpty()) addr.append(" / ").append(e.netmask);
        addr.append(" · 车机 ").append(e.gateway);
        if (!e.dns1.isEmpty()) addr.append(" · DNS ").append(e.dns1);
        if (e.mtu > 0) addr.append(" · MTU ").append(e.mtu);
        if (e.leaseSec > 0) addr.append(" · 租期 ").append(Fmt.duration(e.leaseSec * 1000L));
        boolean dhcpOk = !e.localIp.isEmpty() && !e.localIp.startsWith("169.254.");
        add(rep, p, new DiagEngine.Item("DHCP / 地址", dhcpOk ? DiagEngine.OK : DiagEngine.FAIL, addr.toString()));
        node(rep, p, 1, dhcpOk ? DiagEngine.OK : DiagEngine.FAIL);
        if (!dhcpOk) {
            rep.advice.add("拿到 169.254 自配地址说明 DHCP 失败：车机热点地址池异常或已满");
        }
        if (isCanceled(cancel, rep)) { finish(rep, t0); return rep; }

        // ---- 3. 车机网关可达与响应质量 ----
        progress(p, ++step, totalSteps);
        node(rep, p, 2, DiagEngine.NODE_RUN);
        stage(p, "探测车机网关 " + e.gateway + " 可达性与抖动…");
        final List<Integer> open = new ArrayList<>();
        ExecutorService reachPool = Executors.newFixedThreadPool(CarNet.PROBE_PORT_PRIORITY.length);
        for (final int port : CarNet.PROBE_PORT_PRIORITY) {
            reachPool.submit(() -> {
                PortScan.Item it = PortScan.probe(e.gateway, port, 850, false);
                if (it.open) synchronized (open) { open.add(it.port); }
            });
        }
        reachPool.shutdown();
        try { reachPool.awaitTermination(4, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
        java.util.Collections.sort(open);
        boolean tcpOk = !open.isEmpty();
        long tcpMs = 0;
        if (tcpOk) {
            PortScan.Item first = PortScan.probe(e.gateway, open.get(0), 850, false);
            tcpMs = (long) first.ms;
        }
        rep.reachable = tcpOk;
        int node2 = DiagEngine.OK;

        if (tcpOk) {
            rep.profile.put("link.tcpConnect", (double) tcpMs, DiagEngine.OK);
            Ping.Stats s = Ping.tcp(e.gateway, open.get(0), 5, 900, null);
            int level = DiagEngine.OK;
            if (s.loss() > 20 || (!Double.isNaN(s.avg) && s.avg > 50)) level = DiagEngine.WARN;
            if (s.recv == 0) level = DiagEngine.FAIL;
            node2 = level;
            add(rep, p, new DiagEngine.Item("车机网关响应", level,
                    e.gateway + " · TCP:" + open.get(0) + " · " + s.summary()));
            rep.profile.put("link.gwRtt", s.avg, level);
            rep.profile.put("link.gwLoss", s.loss(), s.loss() > 20 ? DiagEngine.WARN : DiagEngine.OK);
            if (!Double.isNaN(s.jitter)) {
                rep.profile.put("link.jitter", s.jitter, s.jitter > 30 ? DiagEngine.WARN : DiagEngine.OK);
                if (s.jitter > 30) {
                    rep.advice.add("车机响应抖动较大（" + Fmt.ms(s.jitter) + "），座舱可能存在高负载占用 Wi-Fi 模组");
                }
            }
        } else {
            Ping.Stats ic = Ping.icmp(e.gateway, 4, 250, 0, 1, null);
            if (ic.recv > 0) {
                rep.reachable = true;
                node2 = ic.loss() > 0 || ic.avg > 50 ? DiagEngine.WARN : DiagEngine.OK;
                add(rep, p, new DiagEngine.Item("车机网关响应", node2,
                        e.gateway + " · ICMP 可达 · " + ic.summary()));
            } else {
                node2 = DiagEngine.FAIL;
                add(rep, p, new DiagEngine.Item("车机网关响应", DiagEngine.FAIL,
                        e.gateway + " · TCP 与 ICMP 均无响应"));
                rep.advice.add("热点已连但车机网关无响应：车机 Wi-Fi 模组可能处于休眠，尝试上电/唤醒车机后复测");
            }
        }
        node(rep, p, 2, node2);
        if (isCanceled(cancel, rep)) { finish(rep, t0); return rep; }

        // ---- 4. 车机服务端口 + 管理页 ----
        progress(p, ++step, totalSteps);
        node(rep, p, 3, DiagEngine.NODE_RUN);
        if (rep.reachable) {
            stage(p, "扫描车机服务端口与管理页…");
            final List<PortScan.Item> found = new ArrayList<>();
            ExecutorService pool = Executors.newFixedThreadPool(7);
            for (final int port : CarNet.CAR_PORTS) {
                pool.submit(() -> {
                    PortScan.Item it = PortScan.probe(e.gateway, port, 700, true);
                    if (it.open) synchronized (found) { found.add(it); }
                });
            }
            pool.shutdown();
            try { pool.awaitTermination(6, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
            java.util.Collections.sort(found, (a, b) -> Integer.compare(a.port, b.port));
            for (PortScan.Item it : found) {
                if (!rep.openPorts.contains(it.port)) rep.openPorts.add(it.port);
            }
            int node3 = DiagEngine.OK;
            if (rep.openPorts.isEmpty()) {
                add(rep, p, new DiagEngine.Item("车机服务端口", DiagEngine.INFO, "常见端口均未开放（安全加固下的正常配置）"));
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
                boolean risky = rep.openPorts.contains(5555) || rep.openPorts.contains(23);
                if (risky) node3 = DiagEngine.WARN;
                add(rep, p, new DiagEngine.Item("车机服务端口", risky ? DiagEngine.WARN : DiagEngine.OK,
                        "开放 " + rep.openPorts.size() + " 个端口\n" + sb));
                if (rep.openPorts.contains(5555)) {
                    rep.advice.add("车机开放了 5555（ADB 无线调试）：量产车环境存在安全暴露风险");
                }
                if (rep.openPorts.contains(23)) {
                    rep.advice.add("车机开放了 23（明文 Telnet）：建议核查是否为遗留调试口");
                }
            }
            rep.probePort = CarNet.pickProbePort(rep.openPorts);

            if (rep.openPorts.contains(80) || rep.openPorts.contains(8080)
                    || rep.openPorts.contains(443) || rep.openPorts.contains(8443)) {
                String[] urls = rep.openPorts.contains(443)
                        ? new String[]{"https://" + e.gateway, "http://" + e.gateway}
                        : (rep.openPorts.contains(8443)
                        ? new String[]{"https://" + e.gateway + ":8443"}
                        : (rep.openPorts.contains(8080)
                        ? new String[]{"http://" + e.gateway + ":8080", "http://" + e.gateway}
                        : new String[]{"http://" + e.gateway}));
                HttpProbe.Result best = null;
                for (String u : urls) {
                    HttpProbe.Result r = HttpProbe.probe(u, 2500, true);
                    if (r.code > 0) { best = r; break; }
                }
                if (best != null) {
                    String title = htmlTitle(best.bodyHead);
                    StringBuilder sb = new StringBuilder();
                    sb.append(best.finalUrl).append(" · HTTP ").append(best.code)
                            .append(" · TTFB ").append(Fmt.ms(best.ttfbMs));
                    if (!title.isEmpty()) sb.append("\n「").append(title).append("」");
                    rep.profile.put("link.ttfb", best.ttfbMs, best.ttfbMs > 1500 ? DiagEngine.WARN : DiagEngine.OK);
                    add(rep, p, new DiagEngine.Item("车机管理页", DiagEngine.OK, sb.toString()));
                }
            }
            node(rep, p, 3, node3);
        } else {
            node(rep, p, 3, DiagEngine.NODE_WAIT);
        }
        if (isCanceled(cancel, rep)) { finish(rep, t0); return rep; }

        // ---- 5. 车机外网转发 + 出口运营商识别（ICMP + TCP 443 双确认，杜绝禁 Ping 误报）----
        progress(p, ++step, totalSteps);
        node(rep, p, 4, DiagEngine.NODE_RUN);
        stage(p, "检测车机外网转发与出口运营商…");

        Ping.Stats pubIcmp = Ping.icmp("223.5.5.5", 2, 250, 0, 1, null);
        boolean byTcp = false;
        Ping.Stats pubTcp = null;
        if (pubIcmp.recv > 0) {
            rep.hasInternet = true;
        } else {
            pubTcp = Ping.tcp("223.5.5.5", 443, 2, 1200, null);
            if (pubTcp.recv == 0) pubTcp = Ping.tcp("119.29.29.29", 443, 2, 1200, null);
            if (pubTcp.recv > 0) {
                rep.hasInternet = true;
                byTcp = true;
            }
        }

        if (rep.hasInternet) {
            progress(p, ++step, totalSteps);
            stage(p, "识别车机当前出口运营商与 DNS…");
            final NetInfo.Egress[] egRef = new NetInfo.Egress[1];
            final Dns.Result[] dnsRef = new Dns.Result[1];
            ExecutorService ep = Executors.newFixedThreadPool(2);
            ep.submit(() -> egRef[0] = NetInfo.probeEgress());
            ep.submit(() -> dnsRef[0] = Dns.systemResolve("www.baidu.com", 2500));
            ep.shutdown();
            try { ep.awaitTermination(4, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}

            StringBuilder ext = new StringBuilder();
            ext.append(byTcp ? ("车机可转发外网（TCP 443 · " + pubTcp.summary() + "，禁 ICMP）")
                    : ("车机可转发外网 · " + pubIcmp.summary()));
            NetInfo.Egress eg = egRef[0];
            if (eg != null && !eg.ip.isEmpty()) {
                rep.egressInfo = eg.ip + (eg.isp.isEmpty() ? "" : " · " + eg.isp);
                ext.append("\n车机出口：").append(rep.egressInfo);
            }
            Dns.Result dr = dnsRef[0];
            if (dr != null && dr.ok()) {
                rep.profile.put("link.dnsMs", dr.ms, dr.ms > 200 ? DiagEngine.WARN : DiagEngine.OK);
                ext.append(" · DNS ").append(Fmt.ms(dr.ms));
            } else {
                ext.append(" · DNS 解析异常");
                rep.advice.add("车机转发了公网 IP 但 DNS 不可用：检查车机 DHCP 下发的 DNS 地址");
            }
            add(rep, p, new DiagEngine.Item("外网与运营商", DiagEngine.OK, ext.toString()));
            node(rep, p, 4, (dr != null && !dr.ok()) ? DiagEngine.WARN : DiagEngine.OK);
        } else {
            add(rep, p, new DiagEngine.Item("外网与运营商", DiagEngine.INFO,
                    "无外网转发（ICMP 与 TCP 443 均不通；车机纯内网热点属正常，不扣分）"));
            node(rep, p, 4, DiagEngine.INFO);
        }

        // ---- 6. 可选外网带宽测试 ----
        if (includeSpeed && rep.hasInternet && !isCanceled(cancel, rep)) {
            progress(p, ++step, totalSteps);
            stage(p, "测量车机转发的 HTTPS 带宽…");
            SpeedTest.Result sp = SpeedTest.run(8000, null);
            if (sp.downBytesPerSec > 0) {
                rep.profile.put("link.downMbps", sp.downBytesPerSec * 8d / 1e6,
                        sp.downBytesPerSec * 8 > 20e6 ? DiagEngine.OK : DiagEngine.WARN);
                if (sp.upBytesPerSec > 0) {
                    rep.profile.put("link.upMbps", sp.upBytesPerSec * 8d / 1e6, DiagEngine.INFO);
                }
                add(rep, p, new DiagEngine.Item("车机转发带宽", DiagEngine.OK,
                        "下载 " + sp.down() + " · 上传 " + sp.up()
                                + (!Double.isNaN(sp.latencyMs) ? " · 延迟 " + Fmt.ms(sp.latencyMs) : "")));
            } else {
                add(rep, p, new DiagEngine.Item("车机转发带宽", DiagEngine.WARN,
                        sp.error == null ? "测速失败" : sp.error));
            }
        }

        progress(p, totalSteps, totalSteps);
        computeScore(rep);
        rep.conclusion = conclusion(rep);
        rep.advice.addAll(0, CarNet.notes(e));
        finish(rep, t0);
        return rep;
    }

    public static void afterStability(Result r, StabilityTest.Stats st) {
        if (r == null || st == null) return;
        if (r.profile != null) r.profile.stability(st);
        computeScore(r);
        r.text = buildText(r);
        r.json = r.profile == null ? "{}" : r.profile.toJson("car-wifi-stability");
    }

    private static void computeScore(Result r) {
        int s = r.profile == null ? 100 : r.profile.score();
        if (!r.reachable) s -= 45;
        else if (r.openPorts.isEmpty()) s -= 5;
        if (r.env != null && r.env.openNet) s -= 8;
        r.score = Math.max(0, Math.min(100, s));
    }

    private static String conclusion(Result r) {
        if (r.canceled) return "车机诊断已被手动停止，已完成部分节点取证。";
        if (!r.reachable) {
            return "故障定位：车机网关不可达。设备已连上热点但车机无响应，问题在车机 Wi-Fi 模组或热点配置。";
        }
        StringBuilder c = new StringBuilder();
        if (r.openPorts.isEmpty()) {
            c.append("车机在线（常见端口未开放，属安全配置）。");
        } else {
            c.append("车机在线，开放 ").append(r.openPorts.size()).append(" 个端口（")
                    .append(joinPorts(r.openPorts)).append("）。");
        }
        if (r.hasInternet) {
            c.append("热点可转发外网");
            if (!r.egressInfo.isEmpty()) c.append("（出口：").append(r.egressInfo).append("）");
            c.append("。");
        } else {
            c.append("热点未转发外网（纯内网模式）。");
        }
        if (r.env != null && r.env.openNet) c.append("注意该热点未加密。");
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

    /** 全量车机排障文本报告（含复现锚点、Wi-Fi 干扰、网络栈、蜂窝背景、出口与全部检查项） */
    public static String buildText(Result rep) {
        CarNet.Env e = rep.env;
        StringBuilder s = new StringBuilder();
        s.append("========================================\n");
        s.append("   ").append(Channel.APP_NAME).append(" 车机 Wi-Fi 故障诊断报告\n");
        s.append("========================================\n");
        if (!rep.anchorDump.isEmpty()) {
            s.append(rep.anchorDump).append('\n');
        } else {
            s.append("采集时间: ").append(Fmt.time()).append('\n');
            s.append("设备型号: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    .append(" (Android ").append(Build.VERSION.RELEASE).append(")\n");
        }
        s.append("诊断耗时: ").append(Fmt.duration(rep.elapsed)).append('\n');
        s.append("车机网关: ").append(e == null || e.gateway == null || e.gateway.isEmpty()
                ? "未连接车机" : e.gateway).append('\n');
        if (!rep.egressInfo.isEmpty()) s.append("车机出口: ").append(rep.egressInfo).append('\n');
        s.append('\n');

        s.append("---------- 结论与评分 ----------\n");
        s.append("车机评分: ").append(rep.score).append("/100 (").append(rep.grade()).append(")\n");
        s.append(rep.conclusion).append('\n');
        if (!rep.advice.isEmpty()) {
            s.append("\n建议：\n");
            int n = 1;
            for (String a : rep.advice) s.append("  ").append(n++).append(". ").append(a).append('\n');
        }
        s.append('\n');

        s.append("---------- 车机检查明细 ----------\n");
        for (DiagEngine.Item i : rep.items) {
            s.append('[').append(i.icon()).append("] ").append(i.name).append('\n');
            s.append("    ").append(i.detail.replace("\n", "\n    ")).append('\n');
        }
        s.append('\n');

        if (!rep.wifiDump.isEmpty()) {
            s.append("---------- Wi-Fi 射频与干扰 ----------\n");
            s.append(rep.wifiDump).append("\n\n");
        }
        if (!rep.stackDump.isEmpty()) {
            s.append("---------- 本机网络栈与路由 ----------\n");
            s.append(rep.stackDump).append("\n\n");
        }
        if (!rep.radioDump.isEmpty()) {
            s.append("---------- 手机蜂窝对照快照 ----------\n");
            s.append(rep.radioDump).append("\n\n");
        }
        s.append("---------- 由 ").append(Channel.APP_NAME).append(" 生成 ----------\n");
        return s.toString();
    }

    private static boolean isCanceled(AtomicBoolean cancel, Result rep) {
        if (cancel != null && cancel.get()) {
            rep.canceled = true;
            return true;
        }
        return false;
    }

    private static void stage(Progress p, String s) {
        if (p != null) p.onStage(s);
    }

    private static void node(Result r, Progress p, int idx, int state) {
        if (idx >= 0 && idx < r.nodeLevels.length) r.nodeLevels[idx] = state;
        if (p != null) p.onNode(idx, state);
    }

    private static void progress(Progress p, int step, int total) {
        if (p != null) p.onProgress(step, total);
    }

    private static void add(Result r, Progress p, DiagEngine.Item i) {
        r.items.add(i);
        if (p != null) p.onItem(i);
    }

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
