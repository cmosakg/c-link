package com.cmos.netdiag.core;

import android.content.Context;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 统一网络维度模型。
 *
 * <p>车机 Wi-Fi 和手机蜂窝是两条完全不同的链路，但要做横向对比就必须放在同一张表里。
 * 这里把维度定义成一张<b>固定表</b>：字段名直接沿用 CellMon 采集 JSON 的命名
 * （device / env / sim / serviceState / signal / cells / addr / link / stab / radio），
 * 同一个 key 在两条链路上含义一致，区别只在取值来源。
 *
 * <p>每条维度的来源：
 * <ul>
 *   <li>{@link #SRC_WIFI} —— 本机 Wi-Fi 框架可直接采到</li>
 *   <li>{@link #SRC_LINK} —— 本机主动探测得到（ping / TCP 建连 / HTTP / 测速）</li>
 *   <li>{@link #SRC_TBOX} —— 蜂窝或车机侧专有，Wi-Fi 采不到，靠车机 TBOX 日志补全</li>
 * </ul>
 *
 * <p>TBOX 项<b>不参与评分</b>，只占位输出。否则"采不到"会被当成"不合格"，
 * 把一台正常的车机误判成故障。
 */
public final class Profile {

    public static final int SRC_NONE = 0;
    public static final int SRC_WIFI = 1;
    public static final int SRC_LINK = 2;
    public static final int SRC_TBOX = 3;

    public static final class Metric {
        public String section;
        public String key;
        public String label;
        public String unit = "";
        public String value = "";
        public int source = SRC_NONE;
        public int level = DiagEngine.INFO;
        public boolean scored;
        /** TBOX 项：日志里该找什么 */
        public String tboxHint = "";
        /** 判定说明，附在值的后面 */
        public String note = "";

        public boolean filled() {
            return value != null && !value.isEmpty();
        }

        public String sourceTag() {
            switch (source) {
                case SRC_WIFI: return "WiFi";
                case SRC_LINK: return "实测";
                case SRC_TBOX: return "TBOX";
                default: return "";
            }
        }

        /** 报告里的展示值：未采集的 TBOX 项明确写成"待补全"，不留空白引起歧义 */
        public String display() {
            if (filled()) return unit.isEmpty() ? value : value + " " + unit;
            if (source == SRC_TBOX) return "待 TBOX 日志";
            return "—";
        }
    }

    /**
     * 维度定义表。列：分区 / key / 显示名 / 单位 / 缺失时来源 / 是否评分 / TBOX 提示
     *
     * <p>key 与 CellMon 的 JSON 字段一一对应。加新维度只改这张表，两条链路自动同步，
     * 这是"维度一致"的硬约束——不靠人记。
     */
    private static final String[][] DEFS = {
            // ---- 设备 / 环境 ----
            {"设备 / 环境", "device.model", "设备型号", "", "", "0", ""},
            {"设备 / 环境", "device.platform", "平台 / 芯片", "", "", "0", ""},
            {"设备 / 环境", "device.release", "系统版本", "", "", "0", ""},
            {"设备 / 环境", "env.airplaneMode", "飞行模式", "", "", "0", ""},
            {"设备 / 环境", "env.mobileData", "移动数据", "", "", "0", ""},
            {"设备 / 环境", "env.locationEnabled", "定位开关", "", "", "0", ""},

            // ---- 接入身份（蜂窝 SIM ↔ Wi-Fi 热点）----
            {"接入身份", "sim.simOperator", "网络标识", "", "", "0", ""},
            {"接入身份", "sim.simOperatorName", "网络名称", "", "", "0", ""},
            {"接入身份", "sim.mcc", "MCC", "", "TBOX", "0", "SIM 移动国家码，如 460"},
            {"接入身份", "sim.mnc", "MNC", "", "TBOX", "0", "SIM 移动网络码，如 01"},
            {"接入身份", "sim.simCountryIso", "归属国", "", "TBOX", "0", "SIM 注册国家"},
            {"接入身份", "sim.dataNetworkType", "承载制式", "", "", "0", ""},
            {"接入身份", "sim.isRoaming", "漫游", "", "TBOX", "0", "是否漫游，影响 APN 与资费"},
            {"接入身份", "wifi.bssid", "BSSID", "", "", "0", ""},
            {"接入身份", "wifi.security", "加密 / 鉴权", "", "", "1", ""},

            // ---- 网络注册 ----
            {"网络注册", "serviceState.state", "服务状态", "", "", "1", ""},
            {"网络注册", "serviceState.rejectCause", "拒绝原因", "", "TBOX", "0", "注册被拒时的 rejectCause"},
            {"网络注册", "addr.dhcp", "地址获取", "", "", "1", ""},

            // ---- 信号强度（核心对比项）----
            {"信号强度", "signal.rssi", "RSSI", "dBm", "", "1", ""},
            {"信号强度", "signal.level", "信号等级", "", "", "0", ""},
            {"信号强度", "signal.rsrp", "RSRP", "dBm", "TBOX", "1", "LTE/NR 参考信号接收功率，-80 以上优秀"},
            {"信号强度", "signal.rsrq", "RSRQ", "dB", "TBOX", "1", "参考信号接收质量，-10 以上良好"},
            {"信号强度", "signal.sinr", "SINR", "dB", "TBOX", "1", "信噪比，13 以上可跑高阶调制"},
            {"信号强度", "signal.linkSpeed", "链路速率", "Mbps", "", "1", ""},
            {"信号强度", "signal.txPower", "发射功率", "dBm", "TBOX", "0", "上行发射功率，判断是否顶功率"},

            // ---- 服务小区 / 邻区 ----
            {"服务小区 / 邻区", "cells.registered.ident", "服务小区标识", "", "", "0", ""},
            {"服务小区 / 邻区", "cells.registered.band", "频段", "", "", "0", "LTE B3 / NR n78 等"},
            {"服务小区 / 邻区", "cells.registered.bandwidth", "带宽", "MHz", "", "0", "小区带宽，如 20/40/100"},
            {"服务小区 / 邻区", "cells.registered.earfcn", "频点 / 信道", "", "", "0", "EARFCN / NRARFCN / Wi-Fi 信道"},
            {"服务小区 / 邻区", "cells.registered.pci", "PCI", "", "TBOX", "0", "物理小区 ID"},
            {"服务小区 / 邻区", "cells.registered.ci", "CI / NCI", "", "TBOX", "0", "小区标识"},
            {"服务小区 / 邻区", "cells.registered.tac", "TAC / LAC", "", "TBOX", "0", "跟踪区 / 位置区码"},
            {"服务小区 / 邻区", "cells.neighbor.count", "邻区数", "", "", "0", ""},

            // ---- 承载 / 地址 ----
            {"承载 / 地址", "addr.ip", "本机地址", "", "", "1", ""},
            {"承载 / 地址", "addr.gateway", "网关 / 对端", "", "", "0", ""},
            {"承载 / 地址", "addr.dns", "DNS", "", "", "0", ""},
            {"承载 / 地址", "addr.mtu", "接口 MTU", "", "", "0", ""},
            {"承载 / 地址", "addr.apn", "APN", "", "TBOX", "0", "承载 APN，如 cmnet / 专用 DNN"},

            // ---- 连通性与质量 ----
            {"连通性与质量", "link.gwRtt", "到对端 RTT", "ms", "", "1", ""},
            {"连通性与质量", "link.gwLoss", "丢包", "%", "", "1", ""},
            {"连通性与质量", "link.jitter", "抖动", "ms", "", "1", ""},
            {"连通性与质量", "link.tcpConnect", "TCP 建连", "ms", "", "0", ""},
            {"连通性与质量", "link.dnsMs", "DNS 时延", "ms", "", "0", ""},
            {"连通性与质量", "link.ttfb", "HTTP 首字节", "ms", "", "1", ""},
            {"连通性与质量", "link.downMbps", "下行速率", "Mbps", "", "0", ""},
            {"连通性与质量", "link.upMbps", "上行速率", "Mbps", "", "0", ""},

            // ---- 稳定性（长稳测试回填）----
            {"稳定性", "stab.loss", "丢包率", "%", "", "1", ""},
            {"稳定性", "stab.rttAvg", "RTT 均值", "ms", "", "1", ""},
            {"稳定性", "stab.rttP95", "RTT P95", "ms", "", "1", ""},
            {"稳定性", "stab.jitter", "抖动", "ms", "", "0", ""},
            {"稳定性", "stab.outages", "断连次数", "", "", "1", ""},
            {"稳定性", "stab.maxGap", "最长连续丢包", "", "", "1", ""},

            // ---- 蜂窝专有（Wi-Fi 侧恒缺）----
            {"蜂窝专有", "radio.ca", "载波聚合", "", "TBOX", "0", "CA 状态与辅载波数"},
            {"蜂窝专有", "radio.dc", "双连接", "", "TBOX", "0", "EN-DC / SA / NSA 组网形态"},
            {"蜂窝专有", "radio.handover", "切换 / 重选", "", "TBOX", "0", "切换次数与目标小区，判断移动中断"},
            {"蜂窝专有", "radio.ta", "时间提前量", "", "TBOX", "0", "TA 值，估算距离与覆盖"},
            {"蜂窝专有", "radio.cqi", "CQI / RI / PMI", "", "TBOX", "0", "信道质量与秩指示"},
            {"蜂窝专有", "radio.neighbors", "邻区列表", "", "TBOX", "0", "邻区 PCI + RSRP，判断覆盖空洞"}
    };

    public final List<Metric> metrics = new ArrayList<>();
    private final Map<String, Metric> index = new LinkedHashMap<>();

    /** 包内可见，便于脱离 Android 跑单元验证 */
    Profile() {
        for (String[] d : DEFS) {
            Metric m = new Metric();
            m.section = d[0];
            m.key = d[1];
            m.label = d[2];
            m.unit = d[3];
            m.source = "TBOX".equals(d[4]) ? SRC_TBOX : SRC_NONE;
            m.scored = "1".equals(d[5]);
            m.tboxHint = d[6];
            metrics.add(m);
            index.put(m.key, m);
        }
    }

    // ---------------- 采集 ----------------

    /** 采集不依赖网络探测的维度：设备、环境、接入身份、信号、小区、地址 */
    public static Profile radio(Context ctx, CarNet.Env e) {
        Profile p = new Profile();
        p.fillDevice(ctx);
        p.fillIdentity(e);
        p.fillService(e);
        p.fillSignal(ctx, e);
        p.fillCells(ctx, e);
        p.fillAddr(e);
        return p;
    }

    private void fillDevice(Context ctx) {
        set("device.model", Build.MANUFACTURER + " " + Build.MODEL, SRC_WIFI);
        String platform = Build.HARDWARE;
        if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != null
                && !Build.SOC_MODEL.equalsIgnoreCase("unknown")) {
            platform = Build.SOC_MODEL + " / " + Build.HARDWARE;
        }
        set("device.platform", platform, SRC_WIFI);
        set("device.release", "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
                SRC_WIFI);

        try {
            boolean airplane = Settings.Global.getInt(ctx.getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
            set("env.airplaneMode", airplane ? "开" : "关", SRC_WIFI);
        } catch (Throwable ignore) { set("env.airplaneMode", "未知", SRC_WIFI); }

        try {
            boolean data = Settings.Global.getInt(ctx.getContentResolver(), "mobile_data", 0) == 1;
            set("env.mobileData", data ? "开" : "关", SRC_WIFI);
        } catch (Throwable ignore) { set("env.mobileData", "未知", SRC_WIFI); }

        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            set("env.locationEnabled", lm != null && lm.isLocationEnabled() ? "开" : "关", SRC_WIFI);
        } catch (Throwable ignore) { set("env.locationEnabled", "未知", SRC_WIFI); }
    }

    private void fillIdentity(CarNet.Env e) {
        // Wi-Fi 链路的"接入身份"就是热点本身，对应蜂窝侧的 SIM / PLMN
        set("sim.simOperator", e.wifi ? (e.ssid.isEmpty() ? "(未取到 SSID)" : e.ssid) : "未接入", SRC_WIFI);
        set("sim.simOperatorName", e.wifi
                ? (e.vendor.isEmpty() ? "未识别车厂（按网关测试）" : e.vendor) : "未接入", SRC_WIFI);
        set("sim.dataNetworkType", wifiStandardText(e.wifiStd), SRC_WIFI);
        set("wifi.bssid", e.bssid.isEmpty() ? "" : e.bssid, SRC_WIFI);
        if (!e.security.isEmpty()) {
            set("wifi.security", e.security, SRC_WIFI, e.openNet ? DiagEngine.WARN : DiagEngine.OK);
        }
    }

    private void fillService(CarNet.Env e) {
        String state;
        int lv;
        if (e.wifi && !e.gateway.isEmpty()) { state = "IN_SERVICE（已关联并拿到地址）"; lv = DiagEngine.OK; }
        else if (e.wifi) { state = "ATTACHING（已关联，未拿到地址）"; lv = DiagEngine.WARN; }
        else { state = e.cellular ? "OUT_OF_SERVICE（当前走蜂窝）" : "OUT_OF_SERVICE（无接入）";
            lv = DiagEngine.FAIL; }
        set("serviceState.state", state, SRC_WIFI, lv);

        boolean dhcpOk = !e.localIp.isEmpty() && !e.localIp.startsWith("169.254.");
        if (e.wifi) {
            set("addr.dhcp", !e.localIp.isEmpty()
                            ? (dhcpOk ? "成功 · " + e.localIp : "失败 · 169.254 自分配") : "未取到地址",
                    SRC_WIFI, dhcpOk ? DiagEngine.OK : DiagEngine.FAIL);
        }
    }

    private void fillSignal(Context ctx, CarNet.Env e) {
        if (!e.wifi || e.rssi == -127) return;
        int grade = Fmt.rssiLevel(e.rssi);
        set("signal.rssi", String.valueOf(e.rssi), SRC_WIFI,
                grade >= 3 ? DiagEngine.OK : grade == 2 ? DiagEngine.WARN : DiagEngine.FAIL);
        set("signal.level", String.valueOf(grade), SRC_WIFI);
        if (e.linkMbps > 0) {
            set("signal.linkSpeed", String.valueOf(e.linkMbps), SRC_WIFI,
                    e.linkMbps < 20 ? DiagEngine.WARN : DiagEngine.OK);
        }
    }

    private void fillCells(Context ctx, CarNet.Env e) {
        if (!e.wifi) return;
        set("cells.registered.ident", e.bssid.isEmpty() ? "—" : e.bssid, SRC_WIFI);
        if (e.freq > 0) {
            set("cells.registered.band", Fmt.freqBand(e.freq), SRC_WIFI);
            set("cells.registered.earfcn", e.channel > 0 ? "CH" + e.channel : "-", SRC_WIFI);
        }

        // 带宽和邻区数只能从扫描结果里拿：当前 BSSID 的 channelWidth + 周边 AP 数
        int width = 0, sameBand = 0, total = 0;
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                List<ScanResult> rs = wm.getScanResults();
                if (rs != null) {
                    for (ScanResult r : rs) {
                        boolean self = e.bssid != null && e.bssid.equalsIgnoreCase(r.BSSID);
                        if (!self) {
                            total++;
                            if (e.freq > 0 && sameBand(r.frequency, e.freq)) sameBand++;
                            continue;
                        }
                        width = r.channelWidth;
                    }
                }
            }
        } catch (Throwable ignore) {}

        if (width > 0) {
            set("cells.registered.bandwidth", channelWidthText(width), SRC_WIFI);
        }
        if (total > 0) {
            // 同频段 AP 越多，空口竞争越激烈；5GHz 干扰天然更小，阈值放宽
            boolean crowded = e.freq >= 3000 ? sameBand > 12 : sameBand > 6;
            set("cells.neighbor.count", sameBand + " 个同频段 / 共 " + total + " 个", SRC_WIFI,
                    crowded ? DiagEngine.WARN : DiagEngine.OK);
            if (crowded) {
                note("cells.neighbor.count", "同频段 AP 较多，空口竞争会拉高时延与抖动");
            }
        }
    }

    private void fillAddr(CarNet.Env e) {
        if (!e.localIp.isEmpty()) set("addr.ip", e.localIp + (e.netmask.isEmpty() ? "" : "/" + e.netmask), SRC_WIFI);
        if (!e.gateway.isEmpty()) set("addr.gateway", e.gateway, SRC_WIFI);
        if (!e.dns1.isEmpty()) set("addr.dns", e.dns1, SRC_WIFI);
        if (e.mtu > 0) set("addr.mtu", String.valueOf(e.mtu), SRC_WIFI);
    }

    // ---------------- 探测结果回填 ----------------

    /**
     * 简单数值写入，自带单位。
     *
     * <p>注意 RSSI / RSRP / RSRQ 全是负值，这里只能过滤 NaN 与无穷大，
     * 不能按符号判断「无效」——否则信号强度会被静默丢弃，报告里只剩一个横杠。
     */
    public void put(String key, double value, int level) {
        Metric m = index.get(key);
        if (m == null || Double.isNaN(value) || Double.isInfinite(value)) return;
        m.value = Math.abs(value - Math.rint(value)) < 0.05
                ? String.format(Locale.US, "%.0f", value)
                : String.format(Locale.US, "%.1f", value);
        m.level = level;
        m.source = SRC_LINK;
    }

    public void put(String key, String value, int level) {
        set(key, value, SRC_LINK, level);
    }

    /** 长稳测试结果回填到稳定性分区 */
    public void stability(StabilityTest.Stats st) {
        if (st == null) return;
        put("stab.loss", st.loss(), st.loss() < 1 ? DiagEngine.OK
                : st.loss() < 5 ? DiagEngine.WARN : DiagEngine.FAIL);
        if (!Double.isNaN(st.avg)) {
            put("stab.rttAvg", st.avg, st.avg < 50 ? DiagEngine.OK
                    : st.avg < 150 ? DiagEngine.WARN : DiagEngine.FAIL);
        }
        if (!Double.isNaN(st.p95)) put("stab.rttP95", st.p95, DiagEngine.INFO);
        if (!Double.isNaN(st.jitter)) put("stab.jitter", st.jitter,
                st.jitter < 30 ? DiagEngine.OK : DiagEngine.WARN);
        put("stab.outages", String.valueOf(st.outages), st.outages == 0 ? DiagEngine.OK
                : st.outages <= 2 ? DiagEngine.WARN : DiagEngine.FAIL);
        put("stab.maxGap", st.maxConsecutiveLoss + " 次", st.maxConsecutiveLoss <= 1 ? DiagEngine.OK
                : st.maxConsecutiveLoss <= 3 ? DiagEngine.WARN : DiagEngine.FAIL);
    }

    // ---------------- 查询 ----------------

    public Metric get(String key) { return index.get(key); }

    public List<String> sections() {
        List<String> out = new ArrayList<>();
        for (Metric m : metrics) if (!out.contains(m.section)) out.add(m.section);
        return out;
    }

    public List<Metric> section(String name) {
        List<Metric> out = new ArrayList<>();
        for (Metric m : metrics) if (m.section.equals(name)) out.add(m);
        return out;
    }

    /** 本侧采不到的项数——报告里要明确告诉用户这些值得靠日志 */
    public int tboxPending() {
        int n = 0;
        for (Metric m : metrics) if (m.source == SRC_TBOX && !m.filled()) n++;
        return n;
    }

    public int score() {
        int s = 100;
        for (Metric m : metrics) {
            if (!m.scored) continue;
            if (m.level == DiagEngine.FAIL) s -= 14;
            else if (m.level == DiagEngine.WARN) s -= 6;
        }
        return Math.max(0, Math.min(100, s));
    }

    private void set(String key, String value, int source) {
        set(key, value, source, DiagEngine.INFO);
    }

    private void set(String key, String value, int source, int level) {
        Metric m = index.get(key);
        if (m == null) return;
        if (value == null || value.isEmpty()) return;
        m.value = value;
        m.source = source;
        m.level = level;
    }

    private void note(String key, String n) {
        Metric m = index.get(key);
        if (m != null) m.note = n;
    }

    // ---------------- 输出 ----------------

    /** 维度表文本。分区与 key 都与 CellMon 输出对齐，方便与 TBOX 日志并排看 */
    public String toText() {
        StringBuilder s = new StringBuilder();
        s.append("以下维度与手机蜂窝采集（CellMon）同名同义，可直接横向对比。\n");
        s.append("标记 TBOX 的项 Wi-Fi 侧采不到，需用车机 TBOX 日志补全，不参与评分。\n");
        for (String sec : sections()) {
            s.append('\n').append("---------- ").append(sec).append(" ----------\n");
            for (Metric m : section(sec)) {
                String key = String.format(Locale.US, "%-28s", m.key);
                s.append("  ").append(key).append(' ').append(m.display());
                if (m.source == SRC_TBOX && !m.filled()) {
                    if (!m.tboxHint.isEmpty()) s.append("（").append(m.tboxHint).append("）");
                } else if (!m.sourceTag().isEmpty()) {
                    s.append("   [").append(m.sourceTag()).append(']');
                }
                s.append('\n');
            }
        }
        return s.toString();
    }

    /** JSON：key 还原成嵌套结构，形状与 CellMon 的采集 JSON 一致 */
    public String toJson(String profileName) {
        StringBuilder s = new StringBuilder();
        s.append("{\n");
        s.append("  \"profile\": ").append(quote(profileName)).append(",\n");
        s.append("  \"timestamp\": ").append(quote(Fmt.time())).append(",\n");

        Map<String, Object> root = new LinkedHashMap<>();
        for (Metric m : metrics) {
            if (!m.filled() && m.source != SRC_TBOX) continue;
            String[] path = m.key.split("\\.");
            Map<String, Object> cur = root;
            for (int i = 0; i < path.length - 1; i++) {
                Object nxt = cur.get(path[i]);
                if (!(nxt instanceof Map)) {
                    Map<String, Object> created = new LinkedHashMap<>();
                    cur.put(path[i], created);
                    cur = created;
                } else {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> mm = (Map<String, Object>) nxt;
                    cur = mm;
                }
            }
            cur.put(path[path.length - 1], m.filled() ? m.value : null);
        }
        // 来源映射单独放一份，避免破坏与 CellMon 相同的结构
        Map<String, Object> sources = new LinkedHashMap<>();
        for (Metric m : metrics) sources.put(m.key, m.filled() ? m.sourceTag() : "TBOX");

        s.append("  \"data\": ").append(json(root, 1)).append(",\n");
        s.append("  \"_sources\": ").append(json(sources, 1)).append(",\n");
        s.append("  \"_pendingTbox\": ").append(tboxPending()).append('\n');
        s.append("}\n");
        return s.toString();
    }

    @SuppressWarnings("unchecked")
    private static String json(Object o, int depth) {
        String pad = repeat("  ", depth + 1);
        String padEnd = repeat("  ", depth);
        if (o == null) return "null";
        if (o instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (m.isEmpty()) return "{}";
            StringBuilder b = new StringBuilder("{\n");
            int i = 0;
            for (Map.Entry<String, Object> en : m.entrySet()) {
                b.append(pad).append(quote(en.getKey())).append(": ").append(json(en.getValue(), depth + 1));
                if (++i < m.size()) b.append(',');
                b.append('\n');
            }
            return b.append(padEnd).append('}').toString();
        }
        return quote(String.valueOf(o));
    }

    private static String quote(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    // ---------------- 工具 ----------------

    private static boolean sameBand(int f1, int f2) {
        return (f1 < 3000) == (f2 < 3000);
    }

    static String wifiStandardText(int std) {
        switch (std) {
            case 1: return "802.11 legacy";
            case 4: return "802.11n（Wi-Fi 4）";
            case 5: return "802.11ac（Wi-Fi 5）";
            case 6: return "802.11ax（Wi-Fi 6）";
            case 7: return "802.11ad（60G）";
            case 8: return "802.11be（Wi-Fi 7）";
            default: return std > 0 ? "802.11 std=" + std : "未知";
        }
    }

    static String channelWidthText(int w) {
        switch (w) {
            case ScanResult.CHANNEL_WIDTH_20MHZ: return "20";
            case ScanResult.CHANNEL_WIDTH_40MHZ: return "40";
            case ScanResult.CHANNEL_WIDTH_80MHZ: return "80";
            case ScanResult.CHANNEL_WIDTH_160MHZ: return "160";
            case 4: return "80+80";
            case 5: return "320";
            default: return "";
        }
    }
}
