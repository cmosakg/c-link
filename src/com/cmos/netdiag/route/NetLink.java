package com.cmos.netdiag.route;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.List;

/**
 * 出口控制与链路保活：把测量流量持续钉在「被测网络」上。
 *
 * 两个关键保护：
 * 1. 手机蜂窝模式：通过 requestNetwork(TRANSPORT_CELLULAR) 持有蜂窝链路，
 *    进出隧道断网重连后 onAvailable 会自动重新 bindProcessToNetwork，不再只绑一次就飘走；
 * 2. 车机 Wi-Fi 模式：通过 requestNetwork(TRANSPORT_WIFI) 且移除 INTERNET/VALIDATED 要求，
 *    明确告诉系统「有前台任务需要这个无外网 Wi-Fi」，防止 Android 把无外网车机热点自动踢掉或切去蜂窝。
 */
public final class NetLink {

    private NetLink() {}

    /** 活跃链路守护器：由 RouteTrack 在会话期间持有，停止时 release() */
    public static final class Guard {
        public interface Listener {
            void onBound(String label);
            void onLost(String label);
        }

        private final Context ctx;
        private final boolean carMode;
        private final Listener listener;
        private ConnectivityManager cm;
        private ConnectivityManager.NetworkCallback cb;
        private volatile Network currentNet;
        private volatile String boundIface = "";
        private volatile boolean active;

        public Guard(Context ctx, boolean carMode, Listener listener) {
            this.ctx = ctx.getApplicationContext();
            this.carMode = carMode;
            this.listener = listener;
        }

        /** 开始请求并持续绑定目标链路 */
        public synchronized boolean start() {
            if (active) return true;
            try {
                cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm == null) return false;

                NetworkRequest.Builder rb = new NetworkRequest.Builder();
                if (carMode) {
                    rb.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
                    rb.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
                    // 关键：车机热点往往无外网，移除 INTERNET / VALIDATED 要求，
                    // 否则系统要么拒绝匹配，要么因为无外网而主动断联/切回蜂窝
                    rb.removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                    rb.removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                } else {
                    rb.addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
                    rb.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                }

                cb = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(Network network) {
                        if (!shouldAdopt(cm, network, carMode)) return;
                        currentNet = network;
                        boundIface = ifaceOf(cm, network);
                        try {
                            if (cm != null) cm.bindProcessToNetwork(network);
                        } catch (Throwable ignore) {
                        }
                        if (listener != null) {
                            listener.onBound(carMode ? "车机 Wi-Fi" : "手机蜂窝");
                        }
                    }

                    @Override
                    public void onLost(Network network) {
                        if (network != null && network.equals(currentNet)) {
                            currentNet = null;
                            boundIface = "";
                            try {
                                if (cm != null) cm.bindProcessToNetwork(null);
                            } catch (Throwable ignore) {
                            }
                            if (listener != null) {
                                listener.onLost(carMode ? "车机 Wi-Fi" : "手机蜂窝");
                            }
                        }
                    }
                };

                cm.requestNetwork(rb.build(), cb);
                active = true;
                // 同步先绑一次当前已存在的同类型网络，避免首帧等待异步回调
                bindImmediate(cm, carMode);
                return true;
            } catch (Throwable t) {
                active = false;
                // 兜底：若 requestNetwork 失败（例如系统限制），退回静态绑定
                return carMode ? bindWifi(ctx) : bindCellular(ctx);
            }
        }

        private boolean shouldAdopt(ConnectivityManager cm, Network candidate, boolean car) {
            if (cm == null || candidate == null) return false;
            try {
                NetworkCapabilities nc = cm.getNetworkCapabilities(candidate);
                if (nc == null) return true;
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false;
                if (currentNet != null && !currentNet.equals(candidate)) {
                    // 若当前已绑定一个有效的、带外网能力的主 Wi-Fi，不让辅通道/P2P 顶掉它
                    NetworkCapabilities curNc = cm.getNetworkCapabilities(currentNet);
                    if (curNc != null
                            && curNc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            && !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        return false;
                    }
                }
            } catch (Throwable ignore) {
            }
            return true;
        }

        private void bindImmediate(ConnectivityManager cm, boolean car) {
            try {
                int transport = car ? NetworkCapabilities.TRANSPORT_WIFI
                        : NetworkCapabilities.TRANSPORT_CELLULAR;
                Network best = null;
                int bestScore = -1;
                Network activeNet = cm.getActiveNetwork();
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc == null || !nc.hasTransport(transport)) continue;
                    if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                    int score = 1;
                    if (n.equals(activeNet)) score += 10;
                    if (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) score += 5;
                    if (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) score += 3;
                    LinkProperties lp = cm.getLinkProperties(n);
                    if (lp != null && lp.getInterfaceName() != null && !lp.getLinkAddresses().isEmpty()) {
                        score += 2;
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        best = n;
                    }
                }
                if (best != null) {
                    currentNet = best;
                    boundIface = ifaceOf(cm, best);
                    cm.bindProcessToNetwork(best);
                }
            } catch (Throwable ignore) {
            }
        }

        private static String ifaceOf(ConnectivityManager cm, Network n) {
            if (cm == null || n == null) return "";
            try {
                LinkProperties lp = cm.getLinkProperties(n);
                return lp != null && lp.getInterfaceName() != null ? lp.getInterfaceName() : "";
            } catch (Throwable ignore) {
                return "";
            }
        }

        public boolean isBound() {
            return currentNet != null;
        }

        public Network network() {
            return currentNet;
        }

        public String iface() {
            return boundIface;
        }

        public synchronized void stop() {
            active = false;
            currentNet = null;
            boundIface = "";
            try {
                if (cm != null && cb != null) cm.unregisterNetworkCallback(cb);
            } catch (Throwable ignore) {
            }
            cb = null;
            unbind(ctx);
        }
    }

    /** 找到蜂窝网络并把当前进程绑过去；返回是否绑定成功 */
    public static boolean bindCellular(Context ctx) {
        return bindTransport(ctx, NetworkCapabilities.TRANSPORT_CELLULAR);
    }

    /** 找到 Wi-Fi 网络并把当前进程绑过去 */
    public static boolean bindWifi(Context ctx) {
        return bindTransport(ctx, NetworkCapabilities.TRANSPORT_WIFI);
    }

    private static boolean bindTransport(Context ctx, int transport) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null) continue;
                if (nc.hasTransport(transport)) {
                    return cm.bindProcessToNetwork(n);
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    public static void unbind(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.bindProcessToNetwork(null);
        } catch (Throwable ignore) {
        }
    }

    /** 蜂窝接口名（rmnet / ccmni / pdp），取不到返回空 */
    public static String cellularIface() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (n == null) continue;
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("pdp")) {
                    if (ipv4(ni) != null) return n;
                }
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    /** 蜂窝接口的 IPv4 地址，给 iperf3 的 -B 用 */
    public static String cellularIpv4() {
        try {
            String name = cellularIface();
            if (name.length() == 0) return "";
            return ipv4(NetworkInterface.getByName(name));
        } catch (Throwable ignore) {
        }
        return "";
    }

    /** Wi-Fi 接口的 IPv4 地址（wlan*），车机模式测速时可绑定 */
    public static String wifiIpv4() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (n != null && n.startsWith("wlan")) {
                    String ip = ipv4(ni);
                    if (ip != null) return ip;
                }
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    private static String ipv4(NetworkInterface ni) {
        if (ni == null) return null;
        List<InetAddress> addrs = Collections.list(ni.getInetAddresses());
        for (InetAddress a : addrs) {
            if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                return a.getHostAddress();
            }
        }
        return null;
    }

    public static boolean wifiEnabled(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Throwable ignore) {
            return false;
        }
    }

    public static boolean wifiConnected(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || !wm.isWifiEnabled()) return false;
            WifiInfo wi = wm.getConnectionInfo();
            if (wi != null && wi.getNetworkId() >= 0) return true;
        } catch (Throwable ignore) {
        }
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    public static String wifiSsid(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return "";
            WifiInfo wi = wm.getConnectionInfo();
            if (wi == null || wi.getNetworkId() < 0) return "";
            String s = wi.getSSID();
            if (s == null) return "";
            s = s.trim();
            if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
                s = s.substring(1, s.length() - 1);
            }
            return s.contains("unknown ssid") ? "" : s;
        } catch (Throwable ignore) {
            return "";
        }
    }

    /** VPN 会把所有流量改道，路测前必须关掉，否则测的是隧道 */
    public static boolean vpnActive(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    /** 当前承载类型，页面上显示用 */
    public static String transport(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "";
            Network n = cm.getActiveNetwork();
            if (n == null) return "";
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc == null) return "";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "WIFI";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "CELLULAR";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ETHERNET";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
        } catch (Throwable ignore) {
        }
        return "";
    }
}
