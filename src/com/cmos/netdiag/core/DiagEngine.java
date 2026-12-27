package com.cmos.netdiag.core;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.Location;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.ProxyInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

import com.cmos.netdiag.route.NetLink;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 全量一键网络故障诊断引擎（按 5 节点链路逐级定界 + 9 大类免 Root 现场取证）。
 *
 * 5 节点链路：
 *   [0] 无线信号（Wi-Fi / 5G / 4G + VPN/代理/私有DNS）
 *   [1] 局域网网关（ICMP + TCP 双确认 + 网络栈）
 *   [2] 运营商出口（阿里+腾讯双公网 ICMP/TCP443 + IPv6 + 出口 IP/运营商）
 *   [3] DNS 解析（系统 + 公共多源并发 + A/AAAA 双记录 + 劫持校验）
 *   [4] HTTPS 业务（原生 Socket Portal 204 + 多站 TLS/证书/TTFB + 时钟偏差）
 */
public final class DiagEngine {

    public static final int OK = 0, WARN = 1, FAIL = 2, INFO = 3;
    public static final int NODE_WAIT = -1, NODE_RUN = 4;

    public static final String[] NODE_NAMES = {"无线", "网关", "出口", "DNS", "HTTPS"};

    public static final class Item {
        public String name;
        public int level;
        public String detail = "";
        public String advice = "";

        public Item(String n, int l, String d) {
            name = n;
            level = l;
            detail = d;
        }

        public String icon() {
            switch (level) {
                case OK: return "✓";
                case WARN: return "!";
                case FAIL: return "✗";
                default: return "·";
            }
        }
    }

    public static final class Report {
        public final List<Item> items = new ArrayList<>();
        public final List<String> advice = new ArrayList<>();
        public final int[] nodeLevels = {NODE_WAIT, NODE_WAIT, NODE_WAIT, NODE_WAIT, NODE_WAIT};
        public String conclusion = "";
        public long elapsed;
        public boolean fullMode;
        public boolean canceled;
        public String text = "";

        // ---- 9 大类全量现场证据（供完整排障报告输出） ----
        public String anchorDump = "";      // 1. 时间、GPS、机型、电量、省电
        public String netEnvDump = "";      // 2. 多网共存、VPN、代理、私有 DNS、校验态
        public String stackDump = "";       // 2b. 接口、IPv4/v6、路由表、MTU
        public String radioDump = "";       // 3. 5G/4G 服务小区 + Top5 邻区
        public String wifiDump = "";        // 4. Wi-Fi 射频与周边同频干扰
        public String egressDump = "";      // 6. 出口 IP / 运营商
        public String dnsDump = "";         // 7. 全量 DNS A/AAAA 明细
        public String tlsDump = "";         // 8. 多站 HTTPS/TLS/证书/时钟明细
        public String pathDump = "";        // 6b. 深度诊断：前 6 跳 Traceroute + 路径 MTU
        public long clockSkewSec = Long.MIN_VALUE;

        public int fails() {
            int n = 0;
            for (Item i : items) if (i.level == FAIL) n++;
            return n;
        }

        public int warns() {
            int n = 0;
            for (Item i : items) if (i.level == WARN) n++;
            return n;
        }

        public int score() {
            int s = 100 - fails() * 22 - warns() * 7;
            return Math.max(0, Math.min(100, s));
        }

        public String grade() {
            int s = score();
            if (s >= 90) return "优秀";
            if (s >= 75) return "良好";
            if (s >= 60) return "一般";
            if (s >= 40) return "较差";
            return "很差";
        }
    }

    public interface Progress {
        void onStage(String stage);
        void onItem(Item item);
        default void onNode(int nodeIdx, int state) {}
        default void onProgress(int step, int total) {}
    }

    private DiagEngine() {}

    public static Report run(Context ctx, boolean full, Progress p) {
        return run(ctx, full, null, p);
    }

    public static Report run(Context ctx, boolean full, AtomicBoolean cancel, Progress p) {
        Report rep = new Report();
        rep.fullMode = full;
        long t0 = System.currentTimeMillis();
        int totalSteps = full ? 10 : 8;
        int step = 0;

        // ==================== 1. 现场锚点 + 网络栈快照 ====================
        progress(p, ++step, totalSteps);
        node(rep, p, 0, NODE_RUN);
        stage(p, "采集现场环境、射频与网络栈…");

        rep.anchorDump = collectAnchor(ctx);
        rep.stackDump = NetStack.appView(ctx);

        boolean hasNet = false;
        boolean isWifi = false;
        boolean isCell = false;
        boolean validated = false;
        boolean captiveFlag = false;
        boolean notMetered = false;
        boolean vpnOn = NetLink.vpnActive(ctx);
        String transport = "";
        String proxyInfo = "无";
        String privDns = "未启用";
        StringBuilder activeNets = new StringBuilder();

        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network active = cm.getActiveNetwork();
            NetworkCapabilities nc = active == null ? null : cm.getNetworkCapabilities(active);
            if (nc != null) {
                hasNet = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                isWifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                isCell = nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
                validated = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                captiveFlag = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
                notMetered = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                transport = NetInfo.transportName(nc);
            }
            LinkProperties lp = active == null ? null : cm.getLinkProperties(active);
            if (lp != null) {
                ProxyInfo pi = lp.getHttpProxy();
                if (pi != null && pi.getHost() != null && !pi.getHost().isEmpty()) {
                    proxyInfo = pi.getHost() + ":" + pi.getPort();
                } else if (pi != null && pi.getPacFileUrl() != null && !pi.getPacFileUrl().toString().isEmpty()) {
                    proxyInfo = "PAC " + pi.getPacFileUrl();
                }
                if (Build.VERSION.SDK_INT >= 28 && lp.isPrivateDnsActive()) {
                    String pn = lp.getPrivateDnsServerName();
                    privDns = (pn == null || pn.isEmpty()) ? "自动 DoT" : ("严格 DoT · " + pn);
                }
            }
            // 枚举所有并存网络（识别 Wi-Fi 与蜂窝共存状态）
            Network[] all = cm.getAllNetworks();
            if (all != null) {
                for (Network n : all) {
                    NetworkCapabilities c2 = cm.getNetworkCapabilities(n);
                    LinkProperties lp2 = cm.getLinkProperties(n);
                    if (c2 == null) continue;
                    if (activeNets.length() > 0) activeNets.append(" ｜ ");
                    activeNets.append(NetInfo.transportName(c2));
                    if (lp2 != null && lp2.getInterfaceName() != null) {
                        activeNets.append("(").append(lp2.getInterfaceName()).append(")");
                    }
                    if (!c2.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        activeNets.append("[未验证]");
                    }
                }
            }
        } catch (Throwable ignore) {}

        StringBuilder envSb = new StringBuilder();
        envSb.append("当前活跃网络: ").append(transport.isEmpty() ? "无" : transport)
                .append("  (校验=").append(validated ? "VALIDATED" : "UNVALIDATED")
                .append(captiveFlag ? ", CAPTIVE_PORTAL" : "")
                .append(", 计费=").append(notMetered ? "不计费" : "计费").append(")\n");
        if (activeNets.length() > 0) envSb.append("全部并存网络: ").append(activeNets).append('\n');
        envSb.append("VPN 状态: ").append(vpnOn ? "已开启" : "未开启")
                .append("  ｜ 系统代理: ").append(proxyInfo)
                .append("  ｜ 私有 DNS: ").append(privDns);
        rep.netEnvDump = envSb.toString();

        if (!hasNet) {
            node(rep, p, 0, FAIL);
            add(rep, p, new Item("网络连接", FAIL, "未检测到可用网络"));
            rep.advice.add("检查 Wi-Fi 或移动数据开关是否打开");
            rep.advice.add("若已连接，尝试开关一次飞行模式重新注册网络");
            rep.conclusion = "故障定位：接入层。设备当前没有可用的网络连接。";
            finish(ctx, rep, t0);
            return rep;
        }

        int node0 = OK;
        StringBuilder netDetail = new StringBuilder("已连接 · ").append(transport);
        if (vpnOn) netDetail.append(" · VPN 已开");
        if (!"无".equals(proxyInfo)) netDetail.append(" · 代理 ").append(proxyInfo);
        if (!"未启用".equals(privDns)) netDetail.append(" · 私有DNS(").append(privDns).append(")");
        add(rep, p, new Item("网络与代理状态", vpnOn || !"无".equals(proxyInfo) ? INFO : OK, netDetail.toString()));
        if (vpnOn) {
            rep.advice.add("当前 VPN 处于开启状态：若出现延迟偏高、出口异常或部分站点不通，建议关闭 VPN 后复测");
        }
        if (!"无".equals(proxyInfo)) {
            rep.advice.add("检测到系统 HTTP 代理（" + proxyInfo + "）：代理失效会导致全部网页无法打开");
        }

        // ---- 无线射频快照：Wi-Fi 与 5G/4G 基站双采 ----
        if (isWifi) {
            WifiDetail wd = collectWifiDetail(ctx);
            rep.wifiDump = wd.dump;
            if (wd.ok) {
                int lvl = Fmt.rssiLevel(wd.rssi);
                int wState = lvl >= 2 ? OK : WARN;
                if (wd.coChannelCount >= 5 && wState == OK) wState = WARN;
                if (wState == WARN) node0 = WARN;
                StringBuilder ws = new StringBuilder();
                ws.append(wd.ssid.isEmpty() ? "(无 SSID)" : wd.ssid)
                        .append(" · ").append(wd.rssi).append(" dBm (").append(Fmt.rssi(wd.rssi)).append(")");
                if (!wd.band.isEmpty()) ws.append(" · ").append(wd.band);
                if (wd.channel > 0) ws.append(" CH").append(wd.channel);
                if (wd.linkMbps > 0) ws.append(" · ").append(wd.linkMbps).append(" Mbps");
                if (wd.coChannelCount > 0) ws.append(" · 同频干扰 ").append(wd.coChannelCount).append(" AP");
                add(rep, p, new Item("Wi-Fi 射频质量", wState, ws.toString()));
                if (lvl < 2) rep.advice.add("Wi-Fi 信号偏弱（" + wd.rssi + " dBm），建议靠近热点或切至 5G 频段");
                if (wd.coChannelCount >= 5) rep.advice.add("当前信道同频干扰较重（" + wd.coChannelCount + " 个 AP），易引起抖动和丢包");
            }
        }

        // 无论当前主链路是蜂窝还是 Wi-Fi，都采一份基站快照供报告留证；主链路为蜂窝时直接呈现在诊断项
        RadioMonitor.Snapshot radioSnap = null;
        try {
            RadioMonitor rm = new RadioMonitor(ctx);
            radioSnap = rm.poll();
            rep.radioDump = buildRadioEvidence(radioSnap);
        } catch (Throwable ignore) {}

        if (radioSnap != null && (isCell || (radioSnap.serving != null && radioSnap.serving.hasRsrp()))) {
            RadioMonitor.CellEntry sv = radioSnap.serving;
            String tech = radioSnap.techDetail.isEmpty() ? radioSnap.netType : radioSnap.techDetail;
            if (sv != null && sv.hasRsrp()) {
                int rLvl = sv.rsrp >= -100 && (!sv.hasSinr() || sv.sinr >= 3) ? OK
                        : (sv.rsrp >= -112 ? WARN : FAIL);
                if (isCell && rLvl > node0) node0 = rLvl;
                StringBuilder rs = new StringBuilder();
                if (!radioSnap.operator.isEmpty()) rs.append(radioSnap.operator).append(" · ");
                rs.append(tech);
                if (!sv.band.isEmpty()) rs.append(" ").append(sv.band);
                rs.append(" · RSRP ").append(sv.rsrp).append(" dBm");
                if (sv.hasSinr()) rs.append(" · SINR ").append(sv.sinr).append(" dB");
                if (sv.pci >= 0) rs.append(" · PCI ").append(sv.pci);
                rs.append(" · 邻区 ").append(radioSnap.neighbors.size()).append(" 个");
                add(rep, p, new Item(isCell ? "蜂窝基站射频" : "蜂窝背景信号", isCell ? rLvl : INFO, rs.toString()));
                if (isCell && sv.rsrp < -108) {
                    rep.advice.add("蜂窝弱覆盖（RSRP " + sv.rsrp + " dBm）：处于信号边缘，易丢包或切网掉话");
                }
                if (isCell && sv.hasSinr() && sv.sinr < 0) {
                    rep.advice.add("信噪比偏低（SINR " + sv.sinr + " dB）：存在同频干扰或导频污染");
                }
            } else if (isCell) {
                add(rep, p, new Item("蜂窝基站射频", INFO,
                        (radioSnap.operator.isEmpty() ? "" : radioSnap.operator + " · ")
                                + tech + (radioSnap.noPermission ? "（缺少定位权限，未读到详细小区）" : "")));
            }
        }
        node(rep, p, 0, node0);
        if (isCanceled(cancel, rep)) { finish(ctx, rep, t0); return rep; }

        // ==================== 2. 局域网网关 ====================
        progress(p, ++step, totalSteps);
        node(rep, p, 1, NODE_RUN);
        String gwRaw = NetInfo.gateway(ctx);
        boolean gwFail = false;
        if (gwRaw != null) {
            String pingGw = NetInfo.pingableGateway(ctx, gwRaw);
            if (pingGw == null) {
                add(rep, p, new Item("局域网网关", INFO, gwRaw + " · IPv6 链路本地地址，跳过 ICMP"));
                node(rep, p, 1, OK);
            } else {
                stage(p, "探测局域网网关 " + gwRaw + "…");
                Ping.Stats g = Ping.icmp(pingGw, 4, 250, 0, 1, null);
                if (g.recv > 0) {
                    int gl = (g.loss() > 0 || g.avg > 25) ? WARN : OK;
                    add(rep, p, new Item("局域网网关", gl, gwRaw + " · " + g.summary()));
                    node(rep, p, 1, gl);
                    if (g.avg > 30) rep.advice.add("网关延迟偏高（" + Fmt.ms(g.avg) + "），局域网存在干扰或信道拥堵");
                } else {
                    Ping.Stats gt = Ping.tcp(pingGw, 80, 2, 1000, null);
                    if (gt.recv > 0) {
                        add(rep, p, new Item("局域网网关", OK,
                                gwRaw + " · TCP:80 可达 " + Fmt.ms(gt.avg) + "（网关禁 ICMP）"));
                        node(rep, p, 1, OK);
                    } else {
                        gwFail = true;
                        add(rep, p, new Item("局域网网关", FAIL, gwRaw + " · ICMP 与 TCP 均无响应"));
                        node(rep, p, 1, FAIL);
                        rep.advice.add("网关不可达：路由器/热点异常、休眠或 IP 冲突，建议重连或重启网关");
                    }
                }
            }
        } else {
            add(rep, p, new Item("局域网网关", isCell ? INFO : WARN,
                    isCell ? "蜂窝点对点链路（无传统局域网网关）" : "未获取到默认网关"));
            node(rep, p, 1, isCell ? OK : WARN);
        }
        if (isCanceled(cancel, rep)) { finish(ctx, rep, t0); return rep; }

        // ==================== 3. 公网连通性 + IPv6 + 出口归属 ====================
        progress(p, ++step, totalSteps);
        node(rep, p, 2, NODE_RUN);
        stage(p, "并发探测公网出口（阿里+腾讯双点）与运营商归属…");

        final Ping.Stats[] pubRes = new Ping.Stats[2];
        final NetInfo.Egress[] egressRef = new NetInfo.Egress[1];
        ExecutorService p3 = Executors.newFixedThreadPool(3);
        p3.submit(() -> pubRes[0] = Ping.icmp("223.5.5.5", 4, 250, 0, 1, null));
        p3.submit(() -> pubRes[1] = Ping.icmp("119.29.29.29", 3, 250, 0, 1, null));
        p3.submit(() -> egressRef[0] = NetInfo.probeEgress());
        p3.shutdown();
        try { p3.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}

        Ping.Stats pubAli = pubRes[0];
        Ping.Stats pubTx = pubRes[1];
        boolean pubOk = (pubAli != null && pubAli.recv > 0) || (pubTx != null && pubTx.recv > 0);
        int node2 = OK;

        if (pubOk) {
            Ping.Stats best = (pubAli != null && pubAli.recv > 0) ? pubAli : pubTx;
            String targetName = best == pubAli ? "223.5.5.5" : "119.29.29.29";
            int pl = (best.loss() > 0 || best.avg > 150) ? WARN : OK;
            if (pl > node2) node2 = pl;
            String extra = (pubAli != null && pubAli.recv > 0 && pubTx != null && pubTx.recv > 0)
                    ? String.format(Locale.US, " · 备点 %s", Fmt.ms(pubTx.avg)) : "";
            add(rep, p, new Item("公网连通性", pl, targetName + " · " + best.summary() + extra));
            if (best.avg > 150) rep.advice.add("公网延迟偏高（" + Fmt.ms(best.avg) + "），可能存在跨网调度或链路拥塞");
            if (best.loss() > 0) rep.advice.add("公网存在丢包（" + String.format(Locale.US, "%.0f%%", best.loss()) + "），实时通话/车控可能卡顿");
        } else {
            Ping.Stats tcp443 = Ping.tcp("223.5.5.5", 443, 3, 1200, null);
            if (tcp443.recv == 0) tcp443 = Ping.tcp("119.29.29.29", 443, 2, 1200, null);
            if (tcp443.recv > 0) {
                pubOk = true;
                node2 = WARN;
                add(rep, p, new Item("公网连通性", WARN, "ICMP 禁 Ping，但 TCP 443 可达 · " + tcp443.summary()));
            } else {
                node2 = FAIL;
                add(rep, p, new Item("公网连通性", FAIL, "双目标 ICMP 与 TCP 443 均不可达"));
                rep.advice.add("公网不可达：上游线路断开、欠费停机、车机未转发外网或需 Portal 认证");
            }
        }

        // 出口 IP & 运营商归属
        NetInfo.Egress eg = egressRef[0];
        if (eg != null && !eg.ip.isEmpty()) {
            String egLine = eg.ip + (eg.isp.isEmpty() ? "" : " · " + eg.isp)
                    + (eg.source.isEmpty() ? "" : " (" + eg.source + ")");
            rep.egressDump = "公网出口 IP: " + eg.ip + "\n出口运营商: " + (eg.isp.isEmpty() ? "未识别" : eg.isp)
                    + "\n探测源: " + eg.source;
            add(rep, p, new Item("出口归属", OK, egLine));
        } else if (pubOk) {
            rep.egressDump = "公网出口识别超时（可能受防火墙或限流影响）";
            add(rep, p, new Item("出口归属", INFO, "未获取到公网出口 IP/运营商"));
        }

        // IPv6 双栈出口
        progress(p, ++step, totalSteps);
        stage(p, "检查 IPv6 双栈出口…");
        String v6 = NetInfo.globalIpv6(ctx);
        if (v6 == null) {
            add(rep, p, new Item("IPv6 双栈", INFO, "无全局 IPv6 地址（IPv4 单栈）"));
        } else {
            final Ping.Stats[] v6res = new Ping.Stats[IPV6_PROBES.length];
            ExecutorService v6p = Executors.newFixedThreadPool(IPV6_PROBES.length);
            for (int i = 0; i < IPV6_PROBES.length; i++) {
                final int k = i;
                v6p.submit(() -> v6res[k] = Ping.tcp(IPV6_PROBES[k], 53, 2, 1200, null));
            }
            v6p.shutdown();
            try { v6p.awaitTermination(4, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
            Ping.Stats b6 = null;
            String used = "";
            for (int i = 0; i < v6res.length; i++) {
                if (v6res[i] != null && v6res[i].recv > 0) { b6 = v6res[i]; used = IPV6_PROBES[i]; break; }
            }
            if (b6 != null) {
                add(rep, p, new Item("IPv6 双栈", OK, v6 + " · 可达 " + used + " (" + Fmt.ms(b6.avg) + ")"));
            } else {
                if (node2 == OK) node2 = WARN;
                add(rep, p, new Item("IPv6 双栈", WARN, v6 + " · 有 v6 地址但出口不通（疑似 v6 黑洞）"));
                rep.advice.add("IPv6 出口不通但设备拿到了 v6 地址：双栈 App 会先等 v6 超时再切 v4，易造成首包卡顿 3~5 秒");
            }
        }
        node(rep, p, 2, node2);
        if (isCanceled(cancel, rep)) { finish(ctx, rep, t0); return rep; }

        // ==================== 4. DNS 并发解析 + A/AAAA + 防劫持 ====================
        progress(p, ++step, totalSteps);
        node(rep, p, 3, NODE_RUN);
        stage(p, "多源并发 DNS 解析与 A/AAAA 校验…");

        List<String> servers = serverList(ctx);
        final Dns.Result[] sysRef = new Dns.Result[1];
        final Dns.Result[] aaaaRef = new Dns.Result[1];
        List<Dns.Result> dnsResults = dnsConcurrent(servers, "www.baidu.com", "A", 2000, sysRef, aaaaRef);
        Dns.Result sys = sysRef[0] != null ? sysRef[0] : Dns.systemResolve("www.baidu.com", 2500);
        int dnsOk = 0, dnsFail = 0;
        double bestMs = Double.MAX_VALUE;
        String bestServer = "";
        StringBuilder dnsLog = new StringBuilder();
        boolean privateHijack = false;
        Set<String> distinct = new LinkedHashSet<>();

        for (Dns.Result r : dnsResults) {
            dnsLog.append(String.format(Locale.US, "  %-16s (%s)  %s  %s\n",
                    r.server, serverLabel(r.server),
                    r.ok() ? Fmt.ms(r.ms) : "FAIL",
                    r.ok() ? r.firstIp() : (r.error == null ? "超时" : r.error)));
            if (r.ok()) {
                dnsOk++;
                if (r.ms < bestMs) { bestMs = r.ms; bestServer = r.server; }
                String ip = r.firstIp();
                if (ip != null) {
                    distinct.add(ip);
                    if (isPrivateIpv4(ip)) privateHijack = true;
                }
            } else {
                dnsFail++;
            }
        }
        dnsFail += Math.max(0, servers.size() - dnsResults.size());
        dnsLog.append(String.format(Locale.US, "  %-16s (系统解析器)  %s  %s\n",
                "system", sys.ok() ? Fmt.ms(sys.ms) : "FAIL",
                sys.ok() ? sys.firstIp() : (sys.error == null ? "失败" : sys.error)));
        if (sys.ok()) {
            dnsOk++;
            if (isPrivateIpv4(sys.firstIp())) privateHijack = true;
        } else {
            dnsFail++;
        }
        Dns.Result aaaa = aaaaRef[0];
        if (aaaa != null) {
            dnsLog.append(String.format(Locale.US, "  AAAA(223.5.5.5)  %s  %s\n",
                    aaaa.ok() ? Fmt.ms(aaaa.ms) : "无/失败",
                    aaaa.ok() ? aaaa.firstIp() : "-"));
        }
        rep.dnsDump = dnsLog.toString().trim();

        int node3 = dnsOk == 0 ? FAIL : ((!sys.ok() || privateHijack || dnsFail >= servers.size()) ? WARN : OK);
        String dnsSummary = String.format(Locale.US, "%d/%d 可用 · 最快 %s (%s)%s",
                dnsOk, servers.size() + 1,
                bestMs == Double.MAX_VALUE ? "-" : Fmt.ms(bestMs),
                bestServer.isEmpty() ? "-" : bestServer,
                (aaaa != null && aaaa.ok()) ? " · AAAA✓" : "");
        add(rep, p, new Item("DNS 解析", node3, dnsSummary));
        if (dnsOk == 0) {
            rep.advice.add("DNS 全部解析失败：可能是运营商 DNS 故障或被拦截，建议切换 223.5.5.5 / 119.29.29.29");
        } else if (!sys.ok()) {
            rep.advice.add("系统 DNS 失败但公共 DNS 正常：请检查私有 DNS（DoT）配置或路由器下发的 DNS");
        }
        if (privateHijack) {
            add(rep, p, new Item("DNS 防劫持", WARN, "公网域名返回了私网/保留 IP，疑似被 Portal 或本地 DNS 劫持"));
            rep.advice.add("公网域名被解析到私网 IP，通常是未登录的认证热点或本地 DNS 劫持");
        }
        node(rep, p, 3, node3);
        if (isCanceled(cancel, rep)) { finish(ctx, rep, t0); return rep; }

        // ==================== 5. 应用层：Portal 204 + 多站 HTTPS/TLS + 时钟偏差 ====================
        progress(p, ++step, totalSteps);
        node(rep, p, 4, NODE_RUN);
        stage(p, "Portal 认证检测与 HTTPS/TLS 握手…");

        // 原生 Socket 探测 204（兼容 usesCleartextTraffic="false"，绝不误报）
        HttpProbe.Portal portal = HttpProbe.detectCaptiveRaw("connect.rom.miui.com", "/generate_204", 4000);
        if (!portal.reachable) {
            portal = HttpProbe.detectCaptiveRaw("connectivitycheck.gstatic.com", "/generate_204", 4000);
        }
        boolean captive = portal.reachable && portal.captive;
        if (captive) {
            add(rep, p, new Item("Portal 认证", WARN, "检测到登录劫持 · " + portal.detail));
            rep.advice.add("当前网络需要网页认证（Portal），请打开浏览器完成登录后再测");
        } else if (portal.reachable) {
            add(rep, p, new Item("Portal 认证", OK, "直通未劫持（HTTP 204 · " + Fmt.ms(portal.ttfbMs) + "）"));
        }

        // 多目标 HTTPS/TLS 并发探（拿 TLS 版本、证书有效期、TTFB 和服务器 Date 时钟）
        progress(p, ++step, totalSteps);
        String[] httpsTargets = full
                ? new String[]{"https://www.baidu.com", "https://www.aliyun.com", "https://cp.cloudflare.com/generate_204"}
                : new String[]{"https://www.baidu.com", "https://www.aliyun.com"};
        final HttpProbe.Result[] hRes = new HttpProbe.Result[httpsTargets.length];
        ExecutorService hp = Executors.newFixedThreadPool(httpsTargets.length);
        for (int i = 0; i < httpsTargets.length; i++) {
            final int idx = i;
            hp.submit(() -> hRes[idx] = HttpProbe.probe(httpsTargets[idx], 5000, false));
        }
        hp.shutdown();
        try { hp.awaitTermination(7, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}

        int httpsOkCount = 0;
        StringBuilder tlsLog = new StringBuilder();
        String tlsBrief = "";
        double bestTtfb = Double.MAX_VALUE;
        for (int i = 0; i < httpsTargets.length; i++) {
            HttpProbe.Result hr = hRes[i];
            if (hr == null) continue;
            tlsLog.append("  ").append(httpsTargets[i]).append('\n');
            if (hr.ok()) {
                httpsOkCount++;
                if (!Double.isNaN(hr.ttfbMs) && hr.ttfbMs < bestTtfb) bestTtfb = hr.ttfbMs;
                if (tlsBrief.isEmpty()) {
                    tlsBrief = "HTTP " + hr.code + " · TTFB " + Fmt.ms(hr.ttfbMs)
                            + (hr.tlsCipher.isEmpty() ? "" : " · " + hr.tlsCipher);
                }
                tlsLog.append("    HTTP ").append(hr.code)
                        .append("  DNS ").append(Fmt.ms(hr.dnsMs))
                        .append("  TCP ").append(Fmt.ms(hr.connectMs))
                        .append("  TTFB ").append(Fmt.ms(hr.ttfbMs)).append('\n');
                if (!hr.tlsCipher.isEmpty()) {
                    tlsLog.append("    TLS: ").append(hr.tlsCipher);
                    if (!hr.certSigAlg.isEmpty()) tlsLog.append("  证书: ").append(hr.certSigAlg);
                    tlsLog.append('\n');
                }
                if (rep.clockSkewSec == Long.MIN_VALUE) {
                    String dateH = hr.headers.get("date");
                    long skew = HttpProbe.clockSkewSec(dateH);
                    if (skew != Long.MIN_VALUE) rep.clockSkewSec = skew;
                }
            } else {
                tlsLog.append("    失败: ").append(hr.error == null ? "无响应" : hr.error).append('\n');
            }
        }
        String tlsVer = HttpProbe.tlsVersion("www.baidu.com", 443, 4000);
        tlsLog.append("  TLS 握手详情: ").append(tlsVer);
        rep.tlsDump = tlsLog.toString().trim();

        boolean httpOk = httpsOkCount > 0 && !captive;
        int node4;
        if (captive) {
            node4 = WARN;
        } else if (httpsOkCount == 0) {
            node4 = FAIL;
            add(rep, p, new Item("HTTPS / TLS 业务", FAIL, "全部 HTTPS 目标不可达 · " + tlsVer));
            rep.advice.add("HTTPS 访问失败：可能是代理失效、防火墙阻断 443、系统时间不准或证书校验失败");
        } else {
            int hl = bestTtfb > 1500 ? WARN : OK;
            node4 = hl;
            add(rep, p, new Item("HTTPS / TLS 业务", hl,
                    httpsOkCount + "/" + httpsTargets.length + " 通 · "
                            + (tlsVer.startsWith("TLS") ? tlsVer.split(" / ")[0] + " · " : "")
                            + "最快 TTFB " + Fmt.ms(bestTtfb)));
            if (bestTtfb > 1500) rep.advice.add("HTTPS 首字节耗时偏长（" + Fmt.ms(bestTtfb) + "），网页与接口响应会明显偏慢");
        }

        // 本机时钟偏差检查
        if (rep.clockSkewSec != Long.MIN_VALUE) {
            long absSkew = Math.abs(rep.clockSkewSec);
            if (absSkew > 120) {
                if (node4 == OK) node4 = WARN;
                add(rep, p, new Item("系统时钟校准", WARN,
                        "本机与公网时钟相差 " + rep.clockSkewSec + " 秒（>2 分钟易导致 TLS/鉴权失败）"));
                rep.advice.add("设备系统时间偏差过大（" + rep.clockSkewSec + " 秒），请开启「自动设置日期和时间」");
            } else {
                add(rep, p, new Item("系统时钟校准", OK, "与标准时间偏差 " + absSkew + " 秒"));
            }
        }
        node(rep, p, 4, node4);
        if (isCanceled(cancel, rep)) { finish(ctx, rep, t0); return rep; }

        // ==================== 6. 深度诊断：路径 MTU + 前 6 跳 Traceroute ====================
        if (full && pubOk) {
            progress(p, ++step, totalSteps);
            stage(p, "深度诊断：探测路径 MTU 与前 6 跳路由…");
            final Mtu.Result[] mtuRef = new Mtu.Result[1];
            final List<Trace.Hop>[] traceRef = new List[1];
            ExecutorService dp = Executors.newFixedThreadPool(2);
            dp.submit(() -> {
                String ip = Ping.resolve("223.5.5.5");
                if (ip != null) mtuRef[0] = Mtu.probe("223.5.5.5", 1500);
            });
            dp.submit(() -> traceRef[0] = Trace.run("223.5.5.5", 6, 1, 1, null));
            dp.shutdown();
            try { dp.awaitTermination(25, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}

            StringBuilder pathSb = new StringBuilder();
            if (mtuRef[0] != null) {
                Mtu.Result m = mtuRef[0];
                add(rep, p, new Item("路径 MTU", m.mtu >= 1400 ? OK : WARN, m.text()));
                pathSb.append("路径 MTU: ").append(m.text()).append('\n');
                if (m.mtu > 0 && m.mtu < 1400) {
                    rep.advice.add("路径 MTU 偏小（" + m.mtu + " 字节），大包易分片丢包或导致图片/大接口加载卡死");
                }
            }
            if (traceRef[0] != null && !traceRef[0].isEmpty()) {
                int validHops = 0;
                pathSb.append("前 6 跳路由（→ 223.5.5.5）:\n");
                for (Trace.Hop h : traceRef[0]) {
                    if (!"*".equals(h.ip)) validHops++;
                    pathSb.append(String.format(Locale.US, "  #%d  %s\n", h.ttl, h.display()));
                }
                add(rep, p, new Item("路由前 6 跳", INFO,
                        "共探测 " + traceRef[0].size() + " 跳（" + validHops + " 跳有响应，完整路径见报告）"));
            }
            rep.pathDump = pathSb.toString().trim();
        }

        progress(p, totalSteps, totalSteps);
        rep.conclusion = conclusion(rep, gwFail, pubOk, dnsOk > 0, httpOk, captive);
        finish(ctx, rep, t0);
        return rep;
    }

    private static void finish(Context ctx, Report rep, long t0) {
        rep.elapsed = System.currentTimeMillis() - t0;
        if (rep.canceled && rep.conclusion.isEmpty()) {
            rep.conclusion = "诊断已被手动停止，已完成部分节点的现场取证。";
        }
        rep.text = com.cmos.netdiag.core.Report.build(ctx, rep, rep.fullMode);
    }

    private static boolean isCanceled(AtomicBoolean cancel, Report rep) {
        if (cancel != null && cancel.get()) {
            rep.canceled = true;
            return true;
        }
        return false;
    }

    /** 1. 复现锚点：时间、GPS、机型、电量、省电模式 */
    public static String collectAnchor(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("采集时间: ").append(Fmt.time())
                .append(" (").append(java.util.TimeZone.getDefault().getID()).append(")\n");
        sb.append("设备型号: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")");
        if (Build.VERSION.SECURITY_PATCH != null && !Build.VERSION.SECURITY_PATCH.isEmpty()) {
            sb.append(" · 补丁 ").append(Build.VERSION.SECURITY_PATCH);
        }
        sb.append('\n');
        sb.append("软件版本: ").append(Channel.APP_NAME).append(" v")
                .append(Updater.localName(ctx)).append(" (").append(Updater.localCode(ctx)).append(")\n");

        // 电量与省电模式
        try {
            Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int pct = -1;
            boolean charging = false;
            if (bi != null) {
                int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) pct = lv * 100 / sc;
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING
                        || st == BatteryManager.BATTERY_STATUS_FULL;
            }
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            boolean ps = pm != null && pm.isPowerSaveMode();
            sb.append("电量状态: ").append(pct >= 0 ? pct + "%" : "-")
                    .append(charging ? " (充电中)" : "")
                    .append(" ｜ 省电模式: ").append(ps ? "已开启" : "关").append('\n');
        } catch (Throwable ignore) {}

        // GPS 快速快照（读取最近定位，不阻塞主流程）
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            if (lm != null) {
                for (String prov : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                    try {
                        Location l = lm.getLastKnownLocation(prov);
                        if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                    } catch (Throwable ignore) {}
                }
            }
            if (best != null) {
                long ageSec = Math.max(0, (System.currentTimeMillis() - best.getTime()) / 1000L);
                sb.append(String.format(Locale.US, "位置锚点: %.6f, %.6f  (精度 %.0fm · 速度 %.1f km/h · %ds 前)\n",
                        best.getLatitude(), best.getLongitude(), best.getAccuracy(),
                        best.getSpeed() * 3.6f, ageSec));
            } else {
                sb.append("位置锚点: 未获取到定位缓存\n");
            }
        } catch (Throwable ignore) {}

        return sb.toString().trim();
    }

    /** 3. 蜂窝射频与 Top5 邻区取证文本 */
    public static String buildRadioEvidence(RadioMonitor.Snapshot s) {
        if (s == null) return "";
        if (s.noSim) return "未检测到 SIM 卡";
        if (s.noPermission) return "缺少定位/电话权限，无法读取详细小区信息";
        StringBuilder sb = new StringBuilder();
        sb.append("运营商: ").append(s.operator.isEmpty() ? "-" : s.operator);
        if (!s.plmn.isEmpty()) sb.append(" (PLMN ").append(s.plmn).append(")");
        sb.append(" ｜ 制式: ").append(s.techDetail.isEmpty() ? s.netType : s.techDetail)
                .append(" ｜ 注册: ").append(s.regState.isEmpty() ? "-" : s.regState)
                .append(" ｜ 数据: ").append(s.dataState.isEmpty() ? "-" : s.dataState).append('\n');
        if (s.serving != null) {
            RadioMonitor.CellEntry c = s.serving;
            sb.append("服务小区: ").append(c.tech);
            if (!c.band.isEmpty()) sb.append(' ').append(c.band);
            if (c.arfcn >= 0) sb.append(" (ARFCN ").append(c.arfcn).append(')');
            sb.append(" ｜ PCI ").append(c.pci >= 0 ? c.pci : "-")
                    .append(" ｜ TAC ").append(c.tac >= 0 ? c.tac : "-")
                    .append(" ｜ ").append(c.nodeText()).append('\n');
            sb.append("射频指标: RSRP ").append(c.hasRsrp() ? c.rsrp + " dBm" : "-")
                    .append(" ｜ SINR ").append(c.hasSinr() ? c.sinr + " dB" : "-")
                    .append(" ｜ RSRQ ").append(c.hasRsrq() ? c.rsrq + " dB" : "-");
            if (!"-".equals(c.distanceText())) sb.append(" ｜ TA 估距 ").append(c.distanceText());
            sb.append('\n');
        }
        if (s.secondary != null) {
            RadioMonitor.CellEntry sc = s.secondary;
            sb.append("辅锚小区: ").append(sc.tech).append(' ').append(sc.bandText())
                    .append(" PCI ").append(sc.pci >= 0 ? sc.pci : "-")
                    .append(" RSRP ").append(sc.hasRsrp() ? sc.rsrp + " dBm" : "-").append('\n');
        }
        if (!s.neighbors.isEmpty()) {
            int max = Math.min(5, s.neighbors.size());
            sb.append("Top ").append(max).append(" 邻区（共 ").append(s.neighbors.size()).append(" 个）:\n");
            for (int i = 0; i < max; i++) {
                RadioMonitor.CellEntry n = s.neighbors.get(i);
                String delta = "";
                if (s.serving != null && s.serving.hasRsrp() && n.hasRsrp()) {
                    int d = n.rsrp - s.serving.rsrp;
                    delta = String.format(Locale.US, " (%+d dB)", d);
                }
                sb.append(String.format(Locale.US, "  %s %-4s PCI %-4s ARFCN %-7s %s%s\n",
                        n.tech, n.band.isEmpty() ? "-" : n.band,
                        n.pci >= 0 ? String.valueOf(n.pci) : "-",
                        n.arfcn >= 0 ? String.valueOf(n.arfcn) : "-",
                        n.hasRsrp() ? n.rsrp + " dBm" : "-", delta));
            }
        }
        return sb.toString().trim();
    }

    public static final class WifiDetail {
        public boolean ok;
        public String ssid = "";
        public String bssid = "";
        public int rssi = -127;
        public int freq;
        public int channel;
        public int linkMbps;
        public String band = "";
        public int coChannelCount;
        public String dump = "";
    }

    /** 4. Wi-Fi 射频与周边同频干扰快照（读系统扫描缓存，不阻塞） */
    @SuppressWarnings("deprecation")
    public static WifiDetail collectWifiDetail(Context ctx) {
        WifiDetail d = new WifiDetail();
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return d;
            WifiInfo wi = wm.getConnectionInfo();
            if (wi == null || wi.getNetworkId() == -1) return d;
            d.ok = true;
            d.ssid = wi.getSSID() == null ? "" : wi.getSSID().replace("\"", "");
            d.bssid = wi.getBSSID() == null ? "" : wi.getBSSID();
            d.rssi = wi.getRssi();
            d.freq = wi.getFrequency();
            d.channel = Fmt.freqToChannel(d.freq);
            d.linkMbps = wi.getLinkSpeed();
            d.band = d.freq > 5900 ? "6G" : (d.freq >= 4900 ? "5G" : (d.freq > 0 ? "2.4G" : ""));

            StringBuilder sb = new StringBuilder();
            sb.append("SSID: ").append(d.ssid.isEmpty() ? "(未知)" : d.ssid);
            if (!d.bssid.isEmpty()) sb.append(" (").append(d.bssid).append(")");
            sb.append('\n');
            sb.append("射频: ").append(d.band.isEmpty() ? "-" : d.band)
                    .append(" · CH").append(d.channel)
                    .append(" (").append(d.freq).append(" MHz)")
                    .append(" · RSSI ").append(d.rssi).append(" dBm (").append(Fmt.rssi(d.rssi)).append(")")
                    .append(" · 速率 ").append(d.linkMbps).append(" Mbps");
            if (Build.VERSION.SDK_INT >= 29 && wi.getRxLinkSpeedMbps() > 0) {
                sb.append(" (Tx ").append(wi.getTxLinkSpeedMbps())
                        .append(" / Rx ").append(wi.getRxLinkSpeedMbps()).append(")");
            }
            sb.append('\n');

            // 统计周边同频/邻频 AP 干扰（只读缓存，不强制触发 scan 耗电）
            try {
                List<android.net.wifi.ScanResult> rs = wm.getScanResults();
                if (rs != null && !rs.isEmpty() && d.channel > 0) {
                    int sameCh = 0, totalAp = rs.size();
                    for (android.net.wifi.ScanResult r : rs) {
                        if (d.bssid.equalsIgnoreCase(r.BSSID)) continue;
                        int ch = Fmt.freqToChannel(r.frequency);
                        if (d.freq < 3000) {
                            if (Math.abs(ch - d.channel) <= 2) sameCh++;
                        } else if (ch == d.channel) {
                            sameCh++;
                        }
                    }
                    d.coChannelCount = sameCh;
                    sb.append("周边干扰: 共扫描到 ").append(totalAp)
                            .append(" 个 AP，同频/邻频重叠 ").append(sameCh).append(" 个");
                }
            } catch (Throwable ignore) {}
            d.dump = sb.toString().trim();
        } catch (Throwable ignore) {}
        return d;
    }

    private static boolean isPrivateIpv4(String ip) {
        if (ip == null) return false;
        return ip.startsWith("10.") || ip.startsWith("192.168.") || ip.startsWith("127.")
                || ip.startsWith("169.254.") || ip.startsWith("0.")
                || ip.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
    }

    private static final String[] IPV6_PROBES = {
            "2400:3200::1", "2400:3200:baba::1", "2606:4700:4700::1111"
    };

    private static List<Dns.Result> dnsConcurrent(List<String> servers, String domain,
                                                  String qtype, int timeoutMs,
                                                  final Dns.Result[] sysRef,
                                                  final Dns.Result[] aaaaRef) {
        int n = servers.size();
        final Dns.Result[] slot = new Dns.Result[n];
        if (n == 0) return new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(8, n + 2));
        for (int i = 0; i < n; i++) {
            final int idx = i;
            final String srv = servers.get(i);
            pool.submit(() -> slot[idx] = Dns.query(srv, domain, qtype, timeoutMs));
        }
        pool.submit(() -> sysRef[0] = Dns.systemResolve(domain, timeoutMs + 500));
        if (aaaaRef != null) {
            pool.submit(() -> aaaaRef[0] = Dns.query("223.5.5.5", domain, "AAAA", timeoutMs));
        }
        pool.shutdown();
        try { pool.awaitTermination(timeoutMs + 2000L, TimeUnit.MILLISECONDS); }
        catch (InterruptedException ignore) {}
        List<Dns.Result> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (slot[i] != null) out.add(slot[i]);
        }
        return out;
    }

    private static void stage(Progress p, String s) {
        if (p != null) p.onStage(s);
    }

    private static void node(Report r, Progress p, int idx, int state) {
        if (idx >= 0 && idx < r.nodeLevels.length) r.nodeLevels[idx] = state;
        if (p != null) p.onNode(idx, state);
    }

    private static void progress(Progress p, int step, int total) {
        if (p != null) p.onProgress(step, total);
    }

    private static void add(Report r, Progress p, Item i) {
        r.items.add(i);
        if (p != null) p.onItem(i);
    }

    private static String conclusion(Report r, boolean gwFail, boolean pubOk,
                                     boolean dnsOk, boolean httpOk, boolean captive) {
        if (captive) {
            return "故障定位：应用层（Portal 认证拦截）。底层已通，但流量被重定向到登录页，完成网页认证后即可恢复。";
        }
        if (r.fails() == 0 && r.warns() == 0) {
            return "全链路 5 个节点均正常，无线、网关、出口、DNS 与 HTTPS 业务均可正常使用。";
        }
        if (gwFail) {
            return "故障定位：局域网/网关层。设备与网关不通，问题出在 Wi-Fi 关联或路由器/热点本身。";
        }
        if (!pubOk) {
            return "故障定位：出口/运营商层。局域网正常但公网不可达，需排查上游宽带、SIM 卡状态或车机热点转发。";
        }
        if (!dnsOk) {
            return "故障定位：DNS 域名层。公网 IP 已通但无法解析域名，建议更换公共 DNS 或检查私有 DNS 设置。";
        }
        if (!httpOk) {
            return "故障定位：应用层（HTTPS/TLS）。网络和 DNS 正常但 HTTPS 业务失败，请排查代理、时钟偏差或防火墙。";
        }
        return "网络整体可通，但存在 " + r.warns() + " 项关注指标，建议结合下方建议排查优化。";
    }

    public static List<String> serverList(Context ctx) {
        Set<String> set = new LinkedHashSet<>();
        for (String d : NetInfo.dnsServers(ctx)) set.add(d);
        set.add("223.5.5.5");
        set.add("119.29.29.29");
        set.add("114.114.114.114");
        set.add("8.8.8.8");
        set.add("1.1.1.1");
        return new ArrayList<>(set);
    }

    public static String serverLabel(String ip) {
        switch (ip) {
            case "223.5.5.5": return "阿里 DNS";
            case "119.29.29.29": return "腾讯 DNS";
            case "114.114.114.114": return "114 DNS";
            case "8.8.8.8": return "Google DNS";
            case "1.1.1.1": return "Cloudflare";
            case "180.76.76.76": return "百度 DNS";
            default: return "运营商/本地";
        }
    }
}
