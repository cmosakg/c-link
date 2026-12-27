package com.cmos.netdiag.core;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.RouteInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;
import android.telephony.CellInfo;
import android.telephony.CellSignalStrength;
import android.telephony.TelephonyManager;
import android.text.TextUtils;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** 网络与环境信息采集 */
public final class NetInfo {

    public static final class Section {
        public String title;
        public LinkedHashMap<String, String> kv = new LinkedHashMap<>();
        public Section(String t) { title = t; }
        public Section put(String k, String v) {
            if (v != null && !v.trim().isEmpty()) kv.put(k, v.trim());
            return this;
        }
    }

    private NetInfo() {}

    public static List<Section> collect(Context ctx) {
        List<Section> out = new ArrayList<>();
        try { out.add(connSection(ctx)); } catch (Throwable t) { out.add(err("连接状态", t)); }
        try { Section s = wifiSection(ctx); if (s != null) out.add(s); } catch (Throwable t) { out.add(err("Wi-Fi", t)); }
        try { Section s = cellSection(ctx); if (s != null) out.add(s); } catch (Throwable t) { out.add(err("蜂窝网络", t)); }
        try { out.add(ipSection(ctx)); } catch (Throwable t) { out.add(err("IP 与 DNS", t)); }
        try { out.add(publicIpSection()); } catch (Throwable t) { out.add(err("公网出口", t)); }
        try { out.add(proxySection(ctx)); } catch (Throwable t) { out.add(err("代理 / VPN", t)); }
        try { out.add(ifaceSection()); } catch (Throwable t) { out.add(err("网卡", t)); }
        try { out.add(deviceSection()); } catch (Throwable t) { out.add(err("设备", t)); }
        return out;
    }

    private static Section err(String title, Throwable t) {
        Section s = new Section(title);
        s.put("采集失败", String.valueOf(t.getMessage()));
        return s;
    }

    // ---------------- 连接状态 ----------------
    public static Section connSection(Context ctx) {
        Section s = new Section("连接状态");
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return s;
        Network n = cm.getActiveNetwork();
        if (n == null) {
            s.put("状态", "❌ 无活动网络");
            return s;
        }
        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
        NetworkInfo ni = cm.getActiveNetworkInfo();
        if (nc != null) {
            s.put("传输类型", transportName(nc));
            s.put("联网能力", (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ? "有互联网 " : "无互联网 ")
                    + (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? "✓已验证" : "✗未验证(可能需认证)"));
            s.put("估计带宽", "↓" + (nc.getLinkDownstreamBandwidthKbps() / 1000) + " Mbps / ↑"
                    + (nc.getLinkUpstreamBandwidthKbps() / 1000) + " Mbps");
            s.put("计费网络", nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ? "否(不限量)" : "是(计费)");
            s.put("VPN", nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "是" : "否");
        }
        if (ni != null) {
            s.put("网络类型", ni.getTypeName() + (ni.getSubtypeName().isEmpty() ? "" : " / " + ni.getSubtypeName()));
        }
        return s;
    }

    public static String transportName(NetworkCapabilities nc) {
        List<String> t = new ArrayList<>();
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) t.add("Wi-Fi");
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) t.add("蜂窝数据");
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) t.add("以太网");
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) t.add("VPN");
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) t.add("蓝牙");
        if (Build.VERSION.SDK_INT >= 31 && nc.hasTransport(NetworkCapabilities.TRANSPORT_USB)) t.add("USB");
        return t.isEmpty() ? "未知" : TextUtils.join(" + ", t);
    }

    // ---------------- Wi-Fi ----------------
    @SuppressWarnings("deprecation")
    public static Section wifiSection(Context ctx) {
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm == null) return null;
        WifiInfo wi = wm.getConnectionInfo();
        Section s = new Section("Wi-Fi");
        if (wi == null || wi.getNetworkId() == -1) {
            s.put("状态", "未连接 Wi-Fi");
            s.put("Wi-Fi 开关", wm.isWifiEnabled() ? "已开启" : "已关闭");
            return s;
        }
        String ssid = wi.getSSID();
        if (ssid != null) ssid = ssid.replace("\"", "");
        s.put("SSID", ssid);
        s.put("BSSID", wi.getBSSID());
        int rssi = wi.getRssi();
        s.put("信号强度", rssi + " dBm · " + Fmt.rssi(rssi));
        int freq = wi.getFrequency();
        s.put("频率", Fmt.freqBand(freq));
        int ch = Fmt.freqToChannel(freq);
        if (ch > 0) s.put("信道", String.valueOf(ch));
        if (Build.VERSION.SDK_INT >= 30 && wi.getRxLinkSpeedMbps() > 0) {
            s.put("链接速率", "接收 " + wi.getRxLinkSpeedMbps() + " / 发送 " + wi.getTxLinkSpeedMbps() + " Mbps");
        } else if (wi.getLinkSpeed() > 0) {
            s.put("链接速率", wi.getLinkSpeed() + " Mbps");
        }
        if (Build.VERSION.SDK_INT >= 30) {
            s.put("Wi-Fi 标准", wifiStandard(wi.getWifiStandard()));
            if (wi.getMaxSupportedRxLinkSpeedMbps() > 0) {
                s.put("最大能力", "↓" + wi.getMaxSupportedRxLinkSpeedMbps() + " / ↑" + wi.getMaxSupportedTxLinkSpeedMbps() + " Mbps");
            }
        }
        s.put("IP 地址", intToIp(wi.getIpAddress()));
        s.put("隐藏 SSID", wi.getHiddenSSID() ? "是" : "否");
        DhcpInfo d = wm.getDhcpInfo();
        if (d != null) {
            s.put("网关", intToIp(d.gateway));
            s.put("子网掩码", intToIp(d.netmask));
            s.put("DHCP 服务器", intToIp(d.serverAddress));
            s.put("DNS1", intToIp(d.dns1));
            if (d.dns2 != 0) s.put("DNS2", intToIp(d.dns2));
            if (d.leaseDuration > 0) s.put("租期", Fmt.duration(d.leaseDuration * 1000L));
        }
        return s;
    }

    public static String wifiStandard(int std) {
        switch (std) {
            case 1: return "802.11a";
            case 2: return "802.11b";
            case 3: return "802.11g";
            case 4: return "802.11n (Wi-Fi 4)";
            case 5: return "802.11ac (Wi-Fi 5)";
            case 6: return "802.11ax (Wi-Fi 6)";
            case 7: return "802.11be (Wi-Fi 7)";
            default: return "未知";
        }
    }

    // ---------------- 蜂窝 ----------------
    public static Section cellSection(Context ctx) {
        TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
        if (tm == null) return null;
        String op = tm.getNetworkOperatorName();
        if (TextUtils.isEmpty(op) && TextUtils.isEmpty(tm.getSimOperatorName())) return null;
        Section s = new Section("蜂窝网络");
        s.put("运营商", op);
        s.put("SIM 运营商", tm.getSimOperatorName() + " (" + tm.getSimOperator() + ")");
        s.put("SIM 状态", simState(tm.getSimState()));
        s.put("网络类型", netType(tm.getDataNetworkType()));
        s.put("漫游", tm.isNetworkRoaming() ? "是" : "否");
        try {
            android.telephony.SignalStrength ss = tm.getSignalStrength();
            if (ss != null) {
                List<CellSignalStrength> list = ss.getCellSignalStrengths();
                for (CellSignalStrength c : list) {
                    String name = c.getClass().getSimpleName();
                    String label;
                    if (c instanceof android.telephony.CellSignalStrengthNr) label = "5G NR";
                    else if (c instanceof android.telephony.CellSignalStrengthLte) label = "LTE";
                    else if (c instanceof android.telephony.CellSignalStrengthWcdma) label = "WCDMA";
                    else if (c instanceof android.telephony.CellSignalStrengthGsm) label = "GSM";
                    else if (c instanceof android.telephony.CellSignalStrengthCdma) label = "CDMA";
                    else label = name;
                    s.put(label + " 信号", c.getDbm() + " dBm (level " + c.getLevel() + "/4, asu " + c.getAsuLevel() + ")");
                }
            }
        } catch (Throwable ignore) {}
        try {
            List<CellInfo> cells = tm.getAllCellInfo();
            if (cells != null) {
                int n = 0;
                for (CellInfo ci : cells) {
                    if (!ci.isRegistered()) continue;
                    n++;
                    String extra = "";
                    if (ci instanceof android.telephony.CellInfoLte) {
                        android.telephony.CellIdentityLte id = ((android.telephony.CellInfoLte) ci).getCellIdentity();
                        extra = "TAC " + id.getTac() + " / CI " + id.getCi();
                    } else if (Build.VERSION.SDK_INT >= 29 && ci instanceof android.telephony.CellInfoNr) {
                        android.telephony.CellIdentity cid =
                                ((android.telephony.CellInfoNr) ci).getCellIdentity();
                        if (cid instanceof android.telephony.CellIdentityNr) {
                            android.telephony.CellIdentityNr id = (android.telephony.CellIdentityNr) cid;
                            extra = "TAC " + id.getTac() + " / NCI " + id.getNci()
                                    + " / NRARFCN " + id.getNrarfcn();
                        }
                    }
                    if (!extra.isEmpty()) s.put("服务小区", extra);
                    if (n >= 1) break;
                }
            }
        } catch (Throwable ignore) {}
        try {
            s.put("数据开关", tm.isDataEnabled() ? "开启" : "关闭");
        } catch (Throwable ignore) {}
        return s;
    }

    public static String simState(int st) {
        switch (st) {
            case TelephonyManager.SIM_STATE_READY: return "就绪";
            case TelephonyManager.SIM_STATE_ABSENT: return "无 SIM 卡";
            case TelephonyManager.SIM_STATE_PIN_REQUIRED: return "需要 PIN";
            case TelephonyManager.SIM_STATE_PUK_REQUIRED: return "需要 PUK";
            case TelephonyManager.SIM_STATE_NETWORK_LOCKED: return "网络锁定";
            default: return "状态" + st;
        }
    }

    public static String netType(int t) {
        switch (t) {
            case TelephonyManager.NETWORK_TYPE_NR: return "5G NR";
            case TelephonyManager.NETWORK_TYPE_LTE: return "4G LTE";
            case TelephonyManager.NETWORK_TYPE_HSPAP: return "3G HSPA+";
            case TelephonyManager.NETWORK_TYPE_UMTS: return "3G UMTS";
            case TelephonyManager.NETWORK_TYPE_EDGE: return "2G EDGE";
            case TelephonyManager.NETWORK_TYPE_GPRS: return "2G GPRS";
            case TelephonyManager.NETWORK_TYPE_CDMA: return "2G CDMA";
            case TelephonyManager.NETWORK_TYPE_EVDO_0: return "3G EVDO";
            case TelephonyManager.NETWORK_TYPE_UNKNOWN: return "未知";
            default: return "类型" + t;
        }
    }

    // ---------------- IP / DNS ----------------
    public static Section ipSection(Context ctx) {
        Section s = new Section("IP 与 DNS");
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return s;
        Network n = cm.getActiveNetwork();
        LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
        if (lp == null) {
            s.put("状态", "无链路信息");
            return s;
        }
        s.put("接口", lp.getInterfaceName());
        for (LinkAddress la : lp.getLinkAddresses()) {
            InetAddress a = la.getAddress();
            String prefix = "/" + la.getPrefixLength();
            if (a instanceof Inet4Address) s.put("IPv4", a.getHostAddress() + prefix);
            else if (a instanceof Inet6Address) {
                if (!a.isLinkLocalAddress()) s.put("IPv6", a.getHostAddress() + prefix);
            }
        }
        List<InetAddress> dns = lp.getDnsServers();
        for (int i = 0; i < dns.size() && i < 3; i++) {
            s.put("DNS " + (i + 1), dns.get(i).getHostAddress());
        }
        for (RouteInfo ri : lp.getRoutes()) {
            if (ri.isDefaultRoute()) {
                InetAddress gw = ri.getGateway();
                if (gw != null && !gw.isAnyLocalAddress()) {
                    s.put("默认网关", gw.getHostAddress());
                    break;
                }
            }
        }
        s.put("MTU", String.valueOf(lp.getMtu()));
        if (!TextUtils.isEmpty(lp.getDomains())) s.put("搜索域", lp.getDomains());
        String pd = null;
        try {
            pd = Settings.Global.getString(ctx.getContentResolver(), "private_dns_mode");
        } catch (Throwable ignore) {}
        if (pd != null) {
            String spec = null;
            try {
                spec = Settings.Global.getString(ctx.getContentResolver(), "private_dns_specifier");
            } catch (Throwable ignore) {}
            s.put("私有 DNS", ("hostname".equals(pd) ? "指定主机 " + (spec == null ? "" : spec)
                    : "off".equals(pd) ? "关闭" : "自动"));
        }
        return s;
    }

    // ---------------- 公网出口 ----------------
    private static String cachedPublic = null;
    private static long cachedAt = 0;

    public static Section publicIpSection() {
        Section s = new Section("公网出口");
        String[] urls = {
                "http://ip-api.com/json/?lang=zh-CN&fields=status,country,regionName,city,isp,as,query",
                "https://api.ip.sb/jsonip",
                "https://myip.ipip.net"
        };
        for (String u : urls) {
            String body = httpGet(u, 4000);
            if (body == null) continue;
            String ip = find(body, "\"query\"\\s*:\\s*\"([^\"]+)\"");
            if (ip == null) ip = find(body, "\"ip\"\\s*:\\s*\"([^\"]+)\"");
            if (ip == null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})").matcher(body);
                if (m.find()) ip = m.group(1);
            }
            if (ip != null) {
                s.put("公网 IP", ip);
                cachedPublic = ip;
                cachedAt = System.currentTimeMillis();
                String country = find(body, "\"country\"\\s*:\\s*\"([^\"]+)\"");
                String region = find(body, "\"regionName\"\\s*:\\s*\"([^\"]+)\"");
                String city = find(body, "\"city\"\\s*:\\s*\"([^\"]+)\"");
                if (country != null) s.put("位置", country + " " + nz(region) + " " + nz(city));
                String isp = find(body, "\"isp\"\\s*:\\s*\"([^\"]+)\"");
                if (isp != null) s.put("运营商", isp);
                String as = find(body, "\"as\"\\s*:\\s*\"([^\"]+)\"");
                if (as != null) s.put("AS", as);
                return s;
            }
        }
        s.put("公网 IP", "获取失败（可能无外网）");
        return s;
    }

    public static String cachedPublicIp() {
        if (cachedPublic != null && System.currentTimeMillis() - cachedAt < 120_000) return cachedPublic;
        return null;
    }

    /** 快速探测当前公网出口 IP 与运营商简名（用于切网前后识别移动/联通/电信） */
    public static final class Egress {
        public String ip = "";
        public String isp = "";
        public String source = "";
    }

    private static final java.util.concurrent.ExecutorService EGRESS_RACE_POOL =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "egress-race");
                t.setDaemon(true);
                return t;
            });

    public static Egress probeEgress() {
        return probeEgress(null);
    }

    /**
     * 多源并行竞速探测出口 IP 与运营商（禁用 Keep-Alive 防切网复用死连接，谁先拿到有效 IP+ISP 立刻返回）。
     * 传入 net（如锁定车机 Wi-Fi 的 Network）时强制走该链路。
     */
    public static Egress probeEgress(final Network net) {
        final String[][] sources = Channel.PLAY_STORE
                ? new String[][]{
                        {"ipip", "https://myip.ipip.net", "curl/8.0"},
                        {"pconline", "https://whois.pconline.com.cn/ipJson.jsp?json=true", "Mozilla/5.0"},
                        {"ipsb", "https://api.ip.sb/geoip", "curl/8.0"},
                }
                : new String[][]{
                        {"ipip", "https://myip.ipip.net", "curl/8.0"},
                        {"pconline", "https://whois.pconline.com.cn/ipJson.jsp?json=true", "Mozilla/5.0"},
                        {"cip", "http://cip.cc", "curl/8.0"},
                        {"vps", Api.HTTPS_BASE + "/netdiag/egress", "NetDiag/1.8"},
                };
        final java.util.concurrent.BlockingQueue<Egress> queue =
                new java.util.concurrent.LinkedBlockingQueue<>();
        for (final String[] src : sources) {
            EGRESS_RACE_POOL.submit(() -> {
                Egress r = new Egress();
                r.source = src[0];
                try {
                    String body = httpGet(src[1], 2200, net, src[2]);
                    if (body != null && !body.isEmpty()) {
                        parseEgressBody(src[0], body, r);
                    }
                } catch (Throwable ignore) {
                }
                queue.offer(r);
            });
        }

        Egress bestPartial = new Egress();
        long deadline = System.currentTimeMillis() + 2400L;
        int received = 0;
        while (received < sources.length) {
            long rem = deadline - System.currentTimeMillis();
            if (rem <= 0) break;
            try {
                Egress r = queue.poll(rem, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (r == null) break;
                received++;
                if (!r.ip.isEmpty() && !r.isp.isEmpty()) {
                    return r;
                }
                if (!r.ip.isEmpty() && bestPartial.ip.isEmpty()) {
                    bestPartial = r;
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        // 兜底：若并发探测均未拿到运营商，补一次备用源（Play 版禁止明文 HTTP，跳过 ip-api）
        if (!Channel.PLAY_STORE) {
            String b2 = httpGet("http://ip-api.com/json/?lang=zh-CN&fields=status,isp,as,query",
                    2200, net, "NetDiag/1.8");
            if (b2 != null && !b2.isEmpty()) {
                Egress fb = new Egress();
                fb.source = "ip-api";
                parseEgressBody("ip-api", b2, fb);
                if (!fb.ip.isEmpty() && !fb.isp.isEmpty()) return fb;
                if (bestPartial.ip.isEmpty() && !fb.ip.isEmpty()) bestPartial = fb;
            }
        }
        return bestPartial;
    }

    private static void parseEgressBody(String src, String body, Egress out) {
        if ("vps".equals(src) || "ipsb".equals(src)) {
            String ip = find(body, "\"ip\"\\s*:\\s*\"([^\"]+)\"");
            String isp = find(body, "\"isp\"\\s*:\\s*\"([^\"]+)\"");
            if (isp == null) isp = find(body, "\"organization\"\\s*:\\s*\"([^\"]+)\"");
            if (ip != null) out.ip = ip;
            if (isp != null) {
                String norm = normalizeIsp(isp);
                out.isp = !norm.isEmpty() ? norm : isp;
            }
            return;
        }
        if ("pconline".equals(src)) {
            String ip = find(body, "\"ip\"\\s*:\\s*\"([^\"]+)\"");
            String addr = find(body, "\"addr\"\\s*:\\s*\"([^\"]+)\"");
            if (ip != null) out.ip = ip;
            if (addr != null) out.isp = normalizeIsp(addr);
            return;
        }
        if ("ip-api".equals(src)) {
            String ip = find(body, "\"query\"\\s*:\\s*\"([^\"]+)\"");
            String isp = find(body, "\"isp\"\\s*:\\s*\"([^\"]+)\"");
            String as = find(body, "\"as\"\\s*:\\s*\"([^\"]+)\"");
            if (ip != null) out.ip = ip;
            String norm = normalizeIsp(nz(isp) + " " + nz(as));
            if (!norm.isEmpty()) out.isp = norm;
            else if (isp != null) out.isp = isp;
            return;
        }
        // ipip / cip 纯文本格式
        String ip = find(body, "(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})");
        if (ip != null) out.ip = ip;
        out.isp = normalizeIsp(body);
    }

    private static String normalizeIsp(String s) {
        if (s == null) return "";
        String lo = s.toLowerCase(java.util.Locale.US);
        if (s.contains("移动") || s.contains("移通") || s.contains("铁通")
                || lo.contains("china mobile") || lo.contains("cmcc") || lo.contains("cmnet")
                || lo.contains("as9808") || lo.contains("as5604") || lo.contains("as24400")) {
            return "中国移动";
        }
        if (s.contains("联通")
                || lo.contains("china unicom") || lo.contains("unicom") || lo.contains("cucc") || lo.contains("uninet")
                || lo.contains("as4837") || lo.contains("as17621") || lo.contains("as17816") || lo.contains("as9929")) {
            return "中国联通";
        }
        if (s.contains("电信")
                || lo.contains("china telecom") || lo.contains("chinanet") || lo.contains("ctcc") || lo.contains("ctnet")
                || lo.contains("as4134") || lo.contains("as4809") || lo.contains("as4812") || lo.contains("as4816")) {
            return "中国电信";
        }
        if (s.contains("广电") || lo.contains("cbn") || lo.contains("broadnet") || lo.contains("as7605")) {
            return "中国广电";
        }
        return "";
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String find(String s, String regex) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(regex).matcher(s);
            if (m.find()) return m.group(1);
        } catch (Throwable ignore) {}
        return null;
    }

    public static String httpGet(String url, int timeoutMs) {
        return httpGet(url, timeoutMs, null, "NetDiag/1.0");
    }

    public static String httpGet(String url, int timeoutMs, Network net, String userAgent) {
        java.net.HttpURLConnection c = null;
        try {
            java.net.URL u = new java.net.URL(url);
            c = (java.net.HttpURLConnection) (net != null ? net.openConnection(u) : u.openConnection());
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", userAgent == null ? "NetDiag/1.0" : userAgent);
            // 强制短连接：切网后严禁复用旧运营商 NAT 下已死掉的 Keep-Alive 连接
            c.setRequestProperty("Connection", "close");
            if (c.getResponseCode() >= 400) return null;
            String ct = c.getContentType();
            String charset = "UTF-8";
            if ((ct != null && ct.toLowerCase(java.util.Locale.US).contains("gb"))
                    || url.contains("pconline")) {
                charset = "GBK";
            }
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0 && bo.size() < 65536) bo.write(buf, 0, n);
            in.close();
            return bo.toString(charset);
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignore) {}
        }
    }

    // ---------------- 代理 / VPN ----------------
    @SuppressWarnings("deprecation")
    public static Section proxySection(Context ctx) {
        Section s = new Section("代理 / VPN");
        String host = System.getProperty("http.proxyHost");
        String port = System.getProperty("http.proxyPort");
        s.put("系统代理", host == null ? "未设置" : host + ":" + (port == null ? "?" : port));
        try {
            String ph = Settings.Global.getString(ctx.getContentResolver(), "http_proxy");
            s.put("全局 HTTP 代理", ph == null || ph.isEmpty() ? "未设置" : ph);
        } catch (Throwable ignore) {}
        boolean vpn = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true;
            }
        } catch (Throwable ignore) {}
        s.put("VPN", vpn ? "已连接" : "未连接");
        // 检测常见代理端口是否在本机监听
        StringBuilder sb = new StringBuilder();
        for (int p : new int[]{7890, 7891, 1080, 10808, 10809, 8889, 9090}) {
            PortScan.Item it = PortScan.probe("127.0.0.1", p, 200, false);
            if (it.open) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(p);
            }
        }
        s.put("本机代理端口", sb.length() == 0 ? "无监听" : sb.toString() + " 已监听");
        return s;
    }

    // ---------------- 网卡 ----------------
    public static Section ifaceSection() {
        Section s = new Section("网卡");
        try {
            List<NetworkInterface> list = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : list) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                StringBuilder sb = new StringBuilder();
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a.isLinkLocalAddress()) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(a.getHostAddress());
                }
                if (sb.length() == 0) continue;
                s.put(ni.getName(), sb + " · MTU " + ni.getMTU()
                        + (ni.isVirtual() ? " · 虚拟" : ""));
            }
        } catch (Throwable t) {
            s.put("错误", String.valueOf(t.getMessage()));
        }
        return s;
    }

    public static Section deviceSection() {
        Section s = new Section("设备");
        s.put("型号", Build.MANUFACTURER + " " + Build.MODEL);
        s.put("系统", "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        s.put("指纹", Build.FINGERPRINT);
        s.put("时间", Fmt.time());
        Shell.R r = Shell.run("getprop ro.build.version.security_patch");
        if (r.ok()) s.put("安全补丁", r.out.trim());
        Shell.R k = Shell.root("uname -r", 3000);
        if (k.ok()) s.put("内核", k.out.trim());
        s.put("Root", Shell.hasRoot() ? "可用" : "不可用");
        return s;
    }

    public static String intToIp(int ip) {
        if (ip == 0) return null;
        return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
    }

    /** 默认网关（优先 IPv4，IPv6 链路本地地址无法直接 ping） */
    public static String gateway(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp != null) {
                String v6 = null;
                for (RouteInfo ri : lp.getRoutes()) {
                    if (!ri.isDefaultRoute()) continue;
                    InetAddress gw = ri.getGateway();
                    if (gw == null || gw.isAnyLocalAddress()) continue;
                    if (gw instanceof Inet4Address) return gw.getHostAddress();
                    if (v6 == null) v6 = gw.getHostAddress();
                }
                if (v6 != null) return v6;
            }
        } catch (Throwable ignore) {}
        Shell.R r = Shell.root("ip route 2>/dev/null | grep default", 3000);
        for (String line : Shell.lines(r.out)) {
            String[] parts = line.split("\\s+");
            for (int i = 0; i < parts.length - 1; i++) {
                if ("via".equals(parts[i])) return parts[i + 1];
            }
        }
        return null;
    }

    /** 网关是否可直接 ping（IPv6 链路本地地址需要接口 scope，单独处理） */
    public static String pingableGateway(Context ctx, String gw) {
        if (gw == null) return null;
        if (gw.startsWith("fe80:") || gw.startsWith("FE80:")) {
            String iface = currentInterface(ctx);
            if (iface == null) return null;
            return gw + "%" + iface;
        }
        return gw;
    }

    public static String currentInterface(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp != null) return lp.getInterfaceName();
        } catch (Throwable ignore) {}
        return null;
    }

    /** 运营商 DNS（Dialer 里配置的），用于对比 */
    public static List<String> dnsServers(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp != null) {
                for (InetAddress a : lp.getDnsServers()) {
                    String h = a.getHostAddress();
                    if (h != null && h.contains(".") && !out.contains(h)) out.add(h);
                }
            }
        } catch (Throwable ignore) {}
        if (out.isEmpty()) {
            Shell.R r = Shell.run("getprop net.dns1", 2000);
            if (r.ok() && !r.out.trim().isEmpty()) out.add(r.out.trim());
        }
        return out;
    }

    /**
     * 从当前活动链路里取一个可用的全局 IPv6 地址（排除链路本地与 ULA）。
     * 返回 null 表示当前网络是 IPv4 单栈。
     */
    public static String globalIpv6(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
            if (lp != null) {
                for (LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress a = la.getAddress();
                    if (!(a instanceof Inet6Address)) continue;
                    if (a.isLinkLocalAddress() || a.isLoopbackAddress()) continue;
                    if (a.isSiteLocalAddress()) continue;          // fec0::/10，已废弃
                    String h = a.getHostAddress();
                    if (h == null) continue;
                    String low = h.toLowerCase(Locale.US);
                    if (low.startsWith("fc") || low.startsWith("fd")) continue; // ULA，不能上公网
                    return h;
                }
            }
        } catch (Throwable ignore) {}
        // 兜底：遍历网卡，排除常见虚拟接口
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName();
                if (name.startsWith("rmnet") || name.startsWith("wlan") || name.startsWith("eth")) {
                    for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                        if (!(a instanceof Inet6Address)) continue;
                        if (a.isLinkLocalAddress()) continue;
                        String h = a.getHostAddress();
                        String low = h == null ? "" : h.toLowerCase(Locale.US);
                        if (low.startsWith("fc") || low.startsWith("fd")) continue;
                        return h;
                    }
                }
            }
        } catch (Throwable ignore) {}
        return null;
    }

    public static String interfaceMtu(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp != null) return String.valueOf(lp.getMtu());
        } catch (Throwable ignore) {}
        return "1500";
    }

    public static String wifiBand(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo wi = wm.getConnectionInfo();
            if (wi == null) return "";
            int f = wi.getFrequency();
            if (f <= 0) return "";
            return f < 3000 ? "2.4G" : "5G";
        } catch (Throwable t) {
            return "";
        }
    }

    public static String locale(double d) {
        return String.format(Locale.US, "%.1f", d);
    }
}
