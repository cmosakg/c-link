package com.cmos.netdiag.core;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.text.TextUtils;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 车机（车载信息娱乐系统）热点环境识别。
 *
 * 与普通上网诊断的关键区别：车机热点的设计目标通常只是让手机/平板与车机通信，
 * 绝大多数车型不提供外网出口，也没有可用的 DNS。因此「公网不可达」「DNS 解析失败」
 * 在这里是**正常现象**，不能作为故障判定，真正的被测对象是车机网关本身。
 */
public final class CarNet {

    public static final class Env {
        public boolean wifi;
        public String ssid = "";
        public String bssid = "";
        /** 车机地址（默认网关），空表示没取到 */
        public String gateway = "";
        public String localIp = "";
        public String netmask = "";
        public String dns1 = "";
        public int leaseSec;
        public int mtu;
        public int rssi = -127;
        public int freq;
        public int channel;
        public int linkMbps;
        public int wifiStd;
        public String security = "";
        public boolean openNet;
        public boolean hasInternet;      // 系统认为有互联网能力
        public boolean validated;        // 系统已验证可上网
        /** SSID 里命中的车厂/协议关键词，空表示没认出来 */
        public String vendor = "";
        /** 网关落在典型随身/车载热点网段 */
        public boolean hotspotSubnet;
        /** 未连接 Wi-Fi（在用蜂窝） */
        public boolean cellular;

        public boolean connected() { return wifi && !TextUtils.isEmpty(gateway); }

        public String vendorOrUnknown() { return vendor.isEmpty() ? "未识别" : vendor; }
    }

    /**
     * 车机侧常见服务端口。车机 IVI 多为定制 Android/Linux，
     * 除标准 Web 管理页外，调试口（ADB/Telnet/SSH）和投屏协议端口也很常见。
     */
    public static final int[] CAR_PORTS = {
            5555,   // ADB 无线调试
            5037,   // adb server
            22,     // SSH
            23,     // Telnet（老平台调试口）
            80,     // HTTP 管理页
            443,    // HTTPS
            8080,   // HTTP-alt / 代理
            8443,   // HTTPS-alt
            8000,
            8888,
            9090,
            7000,   // AirPlay
            62078,  // iOS lockdownd / 无线 CarPlay
            3689    // DAAP / AirPlay 媒体
    };

    private static final Map<Integer, String> PORT_NAME = new LinkedHashMap<>();
    static {
        PORT_NAME.put(5555, "ADB 无线调试");
        PORT_NAME.put(5037, "adb server");
        PORT_NAME.put(22, "SSH");
        PORT_NAME.put(23, "Telnet");
        PORT_NAME.put(80, "HTTP 管理页");
        PORT_NAME.put(443, "HTTPS");
        PORT_NAME.put(8080, "HTTP-alt");
        PORT_NAME.put(8443, "HTTPS-alt");
        PORT_NAME.put(8000, "服务端口");
        PORT_NAME.put(8888, "服务端口");
        PORT_NAME.put(9090, "服务端口");
        PORT_NAME.put(7000, "AirPlay");
        PORT_NAME.put(62078, "无线 CarPlay");
        PORT_NAME.put(3689, "DAAP/AirPlay");
    }

    public static String portLabel(int port) {
        String s = PORT_NAME.get(port);
        return s == null ? "端口 " + port : s;
    }

    /** SSID 里常见的车厂 / 车机协议关键词，用于判断当前热点是不是车机 */
    private static final String[][] VENDOR_KEYS = {
            {"carplay", "CarPlay"},
            {"androidauto", "Android Auto"},
            {"android auto", "Android Auto"},
            {"byd", "比亚迪 BYD"},
            {"比亚迪", "比亚迪 BYD"},
            {"nio", "蔚来 NIO"},
            {"蔚来", "蔚来 NIO"},
            {"xpeng", "小鹏 XPENG"},
            {"小鹏", "小鹏 XPENG"},
            {"liauto", "理想 Li Auto"},
            {"li auto", "理想 Li Auto"},
            {"理想", "理想 Li Auto"},
            {"aito", "问界 AITO"},
            {"问界", "问界 AITO"},
            {"hima", "鸿蒙智行"},
            {"geely", "吉利 Geely"},
            {"吉利", "吉利 Geely"},
            {"chery", "奇瑞 Chery"},
            {"奇瑞", "奇瑞 Chery"},
            {"haval", "哈弗 Haval"},
            {"哈弗", "哈弗 Haval"},
            {"greatwall", "长城 GWM"},
            {"长城", "长城 GWM"},
            {"bmw", "宝马 BMW"},
            {"benz", "奔驰 Mercedes"},
            {"mercedes", "奔驰 Mercedes"},
            {"audi", "奥迪 Audi"},
            {"volkswagen", "大众 VW"},
            {"tesla", "特斯拉 Tesla"},
            {"zeekr", "极氪 ZEEKR"},
            {"极氪", "极氪 ZEEKR"},
            {"voyah", "岚图 VOYAH"},
            {"leapmotor", "零跑 Leapmotor"},
            {"零跑", "零跑 Leapmotor"},
            {"neta", "哪吒 NETA"},
            {"哪吒", "哪吒 NETA"},
            {"weltmeister", "威马 WM"},
            {"roewe", "荣威 Roewe"},
            {"aion", "埃安 AION"},
            {"changan", "长安 Changan"},
            {"长安", "长安 Changan"},
            {"xiaomi", "小米汽车"},
            {"su7", "小米 SU7"},
            {"ivi", "车机 IVI"},
            {"headunit", "车机 HeadUnit"},
            {"head-unit", "车机 HeadUnit"},
            {"hu-", "车机 HeadUnit"},
            {"v2x", "车机 V2X"},
            {"tbox", "T-Box"},
            {"ota", "车机 OTA"}
    };

    /** 典型热点网段（Android 热点、iOS 热点、部分车机自建热点） */
    private static final String[] HOTSPOT_SUBNETS = {
            "192.168.43.", "192.168.44.", "192.168.137.", "192.168.4.", "172.20.10."
    };

    private CarNet() {}

    public static Env detect(Context ctx) {
        Env e = new Env();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return e;
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null) {
                e.wifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                e.cellular = nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
                e.hasInternet = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                e.validated = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            }
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp != null) {
                e.mtu = lp.getMtu();
                for (LinkAddress la : lp.getLinkAddresses()) {
                    if (la.getAddress() instanceof Inet4Address) {
                        e.localIp = la.getAddress().getHostAddress();
                        break;
                    }
                }
                for (RouteInfo ri : lp.getRoutes()) {
                    if (!ri.isDefaultRoute()) continue;
                    InetAddress gw = ri.getGateway();
                    if (gw == null || gw.isAnyLocalAddress()) continue;
                    if (gw instanceof Inet4Address) { e.gateway = gw.getHostAddress(); break; }
                }
                List<InetAddress> dns = lp.getDnsServers();
                for (InetAddress a : dns) {
                    String h = a.getHostAddress();
                    if (h != null && h.contains(".")) { e.dns1 = h; break; }
                }
            }
        } catch (Throwable ignore) {}

        // Wi-Fi 细节 + DHCP
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null && wi.getNetworkId() != -1) {
                    String ssid = wi.getSSID();
                    if (ssid != null) e.ssid = ssid.replace("\"", "");
                    e.bssid = wi.getBSSID() == null ? "" : wi.getBSSID();
                    e.rssi = wi.getRssi();
                    e.freq = wi.getFrequency();
                    e.channel = Fmt.freqToChannel(e.freq);
                    e.linkMbps = Build.VERSION.SDK_INT >= 30
                            ? wi.getRxLinkSpeedMbps() : wi.getLinkSpeed();
                    if (Build.VERSION.SDK_INT >= 30) e.wifiStd = wi.getWifiStandard();
                    e.security = securityText(wi);
                    e.openNet = "开放".equals(e.security) || "OWE".equals(e.security);
                }
                DhcpInfo d = wm.getDhcpInfo();
                if (d != null) {
                    if (TextUtils.isEmpty(e.gateway)) e.gateway = nz(NetInfo.intToIp(d.gateway));
                    e.netmask = nz(NetInfo.intToIp(d.netmask));
                    if (TextUtils.isEmpty(e.dns1)) e.dns1 = nz(NetInfo.intToIp(d.dns1));
                    e.leaseSec = d.leaseDuration;
                }
            }
        } catch (Throwable ignore) {}

        e.vendor = matchVendor(e.ssid);
        // Android 16 上 LinkProperties.getMtu() 会返回 0（字段没填），
        // 真机实测车机页一度显示「MTU 0」。用本机 IPv4 反查网卡 MTU 兜底。
        if (e.mtu <= 0) e.mtu = ifaceMtu(e.localIp);
        for (String p : HOTSPOT_SUBNETS) {
            if (e.gateway != null && e.gateway.startsWith(p)) e.hotspotSubnet = true;
        }
        return e;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    /**
     * 用本机 IPv4 找到对应网卡，读它的 MTU。
     * LinkProperties.getMtu() 在部分系统版本上返回 0，这时这是唯一可靠来源。
     */
    private static int ifaceMtu(String localIp) {
        if (TextUtils.isEmpty(localIp)) return 0;
        try {
            java.util.Enumeration<java.net.NetworkInterface> it =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (it != null && it.hasMoreElements()) {
                java.net.NetworkInterface ni = it.nextElement();
                if (ni == null || !ni.isUp()) continue;
                java.util.Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (a instanceof Inet4Address && localIp.equals(a.getHostAddress())) {
                        int m = ni.getMTU();
                        if (m > 0) return m;
                    }
                }
            }
        } catch (Throwable ignore) {}
        return 0;
    }

    public static String matchVendor(String ssid) {
        if (ssid == null || ssid.isEmpty()) return "";
        String low = ssid.toLowerCase(Locale.US).replace("_", "-");
        for (String[] kv : VENDOR_KEYS) {
            if (low.contains(kv[0])) return kv[1];
        }
        return "";
    }

    /** 加密方式。车机热点如果完全开放，等同让同车厢任何人接入车机内网 */
    public static String securityText(WifiInfo wi) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                switch (wi.getCurrentSecurityType()) {
                    case WifiInfo.SECURITY_TYPE_OPEN: return "开放";
                    case WifiInfo.SECURITY_TYPE_WEP: return "WEP";
                    case WifiInfo.SECURITY_TYPE_PSK: return "WPA2-PSK";
                    case WifiInfo.SECURITY_TYPE_EAP: return "WPA2-EAP";
                    case WifiInfo.SECURITY_TYPE_SAE: return "WPA3-SAE";
                    case WifiInfo.SECURITY_TYPE_OWE: return "OWE";
                    case WifiInfo.SECURITY_TYPE_WAPI_PSK: return "WAPI-PSK";
                    case WifiInfo.SECURITY_TYPE_WAPI_CERT: return "WAPI-CERT";
                    case WifiInfo.SECURITY_TYPE_OSEN: return "OSEN";
                    default: return "未知";
                }
            } catch (Throwable ignore) {}
        }
        return "未知";
    }

    /** 车机侧可用于长稳探测的端口，按"最可能开放且轻量"排序 */
    public static final int[] PROBE_PORT_PRIORITY = {80, 8080, 443, 8443, 5555, 22, 8000, 8888};

    /**
     * 从端口扫描结果里挑一个适合做持续探测的端口。
     * 车机热点的网关常常屏蔽 ICMP，此时只能靠 TCP 建连来判断"车机还在不在"。
     */
    public static int pickProbePort(List<Integer> openPorts) {
        if (openPorts == null || openPorts.isEmpty()) return 0;
        for (int want : PROBE_PORT_PRIORITY) {
            if (openPorts.contains(want)) return want;
        }
        return openPorts.get(0);
    }

    /** 车机 Wi-Fi 质量评级（与"能否上网"无关，只看这一跳） */
    public static String signalGrade(int rssi) {
        if (rssi >= -55) return "优秀";
        if (rssi >= -65) return "良好";
        if (rssi >= -73) return "一般";
        if (rssi >= -80) return "偏弱";
        return "很差";
    }

    public static List<String> notes(Env e) {
        List<String> out = new ArrayList<>();
        if (!e.wifi) {
            out.add(e.cellular ? "当前在用蜂窝数据，车机测试需要先连上车机 Wi-Fi 热点" : "当前没有 Wi-Fi 连接");
        }
        if (e.openNet) {
            out.add("该热点为开放网络，同车厢任何人都能接入车机内网，建议车机侧开启 WPA2/WPA3");
        }
        if (e.hasInternet && !e.validated) {
            out.add("热点能拿到 IP 但系统未验证可上网，车机可能只提供局域网、未做外网转发（这是常见设计）");
        }
        return out;
    }
}
