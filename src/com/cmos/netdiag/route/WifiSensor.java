package com.cmos.netdiag.route;

import android.content.Context;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import com.cmos.netdiag.core.CarNet;
import com.cmos.netdiag.core.Fmt;
import com.cmos.netdiag.core.NetInfo;

import java.util.List;

/**
 * 车机 WiFi 侧采集。
 *
 * 每秒只做便宜调用（getConnectionInfo / 网关路由查询）；信道带宽在 ScanResult 里，
 * 但主动 startScan 会被系统限流（前台 4 次/2 分钟），所以只在每 10 次采样时
 * 读一次「已缓存」的扫描结果，命中当前 BSSID 才取带宽和协议。
 */
public final class WifiSensor {

    private final Context ctx;
    private final WifiManager wm;
    private ScanResult cached;
    private int tick;
    private String gateway = "";
    private long lastReconnectMs = 0;

    public WifiSensor(Context ctx) {
        this.ctx = ctx;
        WifiManager w = null;
        try {
            w = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        } catch (Throwable ignore) {
        }
        this.wm = w;
    }

    public void sample(RouteSample s) {
        WifiInfo wi = null;
        try {
            if (wm != null) wi = wm.getConnectionInfo();
        } catch (Throwable ignore) {
        }
        if (wi == null || wi.getNetworkId() < 0) {
            s.addEvent("NO_WIFI");
            return;
        }
        s.ssid = cleanSsid(wi.getSSID());
        s.bssid = wi.getBSSID() == null ? "" : wi.getBSSID();
        s.rssi = String.valueOf(wi.getRssi());
        s.level = String.valueOf(Fmt.rssiLevel(wi.getRssi()));
        int link = 0;
        try {
            link = wi.getLinkSpeed();
        } catch (Throwable ignore) {
        }
        if (link > 0) s.linkMbps = String.valueOf(link);
        int freq = 0;
        try {
            freq = wi.getFrequency();
        } catch (Throwable ignore) {
        }
        if (freq > 0) {
            s.band = band(freq);
            int ch = Fmt.freqToChannel(freq);
            if (ch > 0) s.channel = String.valueOf(ch);
        }
        s.svcTech = CarNet.securityText(wi);
        s.netType = "WIFI";
        s.dataState = "CONNECTED";
        s.svcReg = "ASSOCIATED";

        if (tick++ % 10 == 0) refreshScan(s.bssid);
        if (cached != null && cached.BSSID != null && cached.BSSID.equals(s.bssid)) {
            int w = widthMhz(cached.channelWidth);
            if (w > 0) s.width = String.valueOf(w);
        }
        gateway = NetInfo.gateway(ctx);
    }

    public boolean isConnected() {
        try {
            if (wm == null || !wm.isWifiEnabled()) return false;
            WifiInfo wi = wm.getConnectionInfo();
            return wi != null && wi.getNetworkId() >= 0;
        } catch (Throwable ignore) {
            return false;
        }
    }

    /** 车机 Wi-Fi 断联时按 10 秒节拍温和尝试 reconnect，不频繁打扰系统 */
    public boolean reconnectIfNeeded() {
        try {
            if (wm == null || !wm.isWifiEnabled()) return false;
            if (isConnected()) return false;
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastReconnectMs < 10_000L) return false;
            lastReconnectMs = now;
            return wm.reconnect();
        } catch (Throwable ignore) {
            return false;
        }
    }

    /** 网关（车机地址）：为长测的网关探测提供目标 */
    public String gateway() {
        if (gateway == null || gateway.length() == 0) gateway = NetInfo.gateway(ctx);
        return gateway == null ? "" : gateway;
    }

    private void refreshScan(String bssid) {
        if (wm == null || bssid == null || bssid.length() == 0) return;
        try {
            List<ScanResult> rs = wm.getScanResults();
            if (rs == null) return;
            for (ScanResult r : rs) {
                if (bssid.equalsIgnoreCase(r.BSSID)) {
                    cached = r;
                    return;
                }
            }
        } catch (Throwable ignore) {
        }
    }

    /** ScanResult.channelWidth 是枚举值不是 MHz，别直接写进 CSV */
    private static int widthMhz(int width) {
        switch (width) {
            case ScanResult.CHANNEL_WIDTH_20MHZ: return 20;
            case ScanResult.CHANNEL_WIDTH_40MHZ: return 40;
            case ScanResult.CHANNEL_WIDTH_80MHZ: return 80;
            case ScanResult.CHANNEL_WIDTH_160MHZ: return 160;
            case 4: return 80;     // 80+80 记为 80，实际是两段
            case 5: return 320;
            default: return 0;
        }
    }

    private static String band(int mhz) {
        if (mhz < 2500) return "2.4G";
        if (mhz < 5925) return "5G";
        return "6G";
    }

    /** WifiInfo 返回的 SSID 带引号，且未知时是 <unknown ssid> */
    private static String cleanSsid(String ssid) {
        if (ssid == null) return "";
        String v = ssid.trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        if (v.contains("unknown ssid")) return "";
        return v;
    }
}
