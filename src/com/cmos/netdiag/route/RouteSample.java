package com.cmos.netdiag.route;

/**
 * 路测一行数据。
 *
 * 前 35 个字段与「蜂窝路测」App 的 CSV 列一一对应（名字、顺序都不动），
 * 这样手机蜂窝的历史数据可以直接和新数据拼在一起分析。
 * 车机 WiFi 入口在后面追加 wifi_* 系列列，蜂窝入口留空。
 */
public final class RouteSample {

    /** 毫秒时间戳（本机墙钟，和原 App 一致） */
    public long ts = System.currentTimeMillis();
    /** 场景标签 */
    public String tag = "";

    // ---- 蜂窝：接入与注册 ----
    public String netType = "";
    public String dataState = "";
    public String svcReg = "";
    public String svcTech = "";

    // ---- 信号 ----
    public String rsrp = "";
    public String rsrq = "";
    public String sinr = "";
    public String rssi = "";
    public String level = "";

    // ---- 主服务小区 ----
    public String pci = "";
    public String cellId = "";
    public String tac = "";
    public String arfcn = "";
    public String mcc = "";
    public String mnc = "";
    public String nrCells = "";
    public String nrReg = "";
    public String lteCells = "";
    public String lteReg = "";

    // ---- 位置 ----
    public String lat = "";
    public String lon = "";
    public String alt = "";
    public String acc = "";

    public String battery = "";

    // ---- 吞吐与 ICMP ----
    public String dlMbps = "";
    public String ulMbps = "";
    public String pingMin = "";
    public String pingAvg = "";
    public String pingMax = "";
    public String pingLoss = "";
    public String pingDetail = "";
    public String event = "";
    public String iperfSrv = "";

    // ---- 追加列：车机 WiFi 侧特有 ----
    /** 采集入口：CELL / CAR */
    public String mode = "";
    public String ssid = "";
    public String bssid = "";
    /** 2.4G / 5G / 6G */
    public String band = "";
    public String channel = "";
    /** 信道带宽 MHz */
    public String width = "";
    public String linkMbps = "";
    /** 到车机网关的 RTT 与丢包 */
    public String gwRtt = "";
    public String gwLoss = "";

    /** 追加事件标签，多个用 + 连接（与原 App 的 event 语义一致） */
    public void addEvent(String e) {
        if (e == null || e.length() == 0) return;
        event = (event == null || event.length() == 0) ? e : event + "+" + e;
    }

    public boolean hasEvent() {
        return event != null && event.length() > 0;
    }
}
