package com.cmos.netdiag.route;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 路测 CSV 落盘。
 *
 * 表头前 39 列与「蜂窝路测」App 完全一致（含分号分隔），后面追加 9 列车机 WiFi 列。
 * 只追加不插队：老的 CSV 仍能被同样的脚本读，新列按表头名取。
 */
public final class RouteLog {

    public static final String DELIM = ";";

    /** 与原 App 一致的 39 列 */
    private static final String[] BASE = {
            "ts_ms", "iso_utc", "device_id", "model", "android", "case",
            "net_type", "data_state", "svc_reg", "svc_tech",
            "rsrp", "rsrq", "sinr", "rssi", "level",
            "pci", "cell_id", "tac", "arfcn", "mcc", "mnc",
            "nr_cells", "nr_reg", "lte_cells", "lte_reg",
            "lat", "lon", "alt", "acc", "battery",
            "dl_mbps", "ul_mbps",
            "ping_min", "ping_avg", "ping_max", "ping_loss", "ping_detail",
            "event", "iperf_srv"
    };

    /** 车机 WiFi 侧追加列，蜂窝入口留空 */
    private static final String[] EXTRA = {
            "mode", "ssid", "bssid", "band", "channel", "width",
            "link_mbps", "gw_rtt", "gw_loss"
    };

    private final Context ctx;
    private final SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
    private final SimpleDateFormat name = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
    private BufferedWriter out;
    private File file;
    private int rows;
    private String mode = "CELL";

    public RouteLog(Context ctx) {
        this.ctx = ctx;
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
    }

    public static String header() {
        List<String> all = new ArrayList<>(Arrays.asList(BASE));
        all.addAll(Arrays.asList(EXTRA));
        StringBuilder sb = new StringBuilder();
        for (String s : all) {
            if (sb.length() > 0) sb.append(DELIM);
            sb.append(s);
        }
        return sb.toString();
    }

    public static int columnCount() {
        return BASE.length + EXTRA.length;
    }

    /** 日志目录：应用外部私有目录，adb pull 可直接取 */
    public static File dir(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        File d = new File(base, "logs");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 设备标识，取 android_id 末 8 位，与原 App 的 device_id 同源同格式 */
    public static String deviceId(Context ctx) {
        try {
            String id = Settings.Secure.getString(ctx.getContentResolver(), "android_id");
            if (id == null || id.trim().isEmpty()) return "pc-unknown";
            return "pc" + id.substring(Math.max(0, id.length() - 8));
        } catch (Throwable t) {
            return "pc-unknown";
        }
    }

    public synchronized File open(String mode) {
        this.mode = mode == null ? "CELL" : mode;
        if (out != null && file != null) return file;
        String prefix = "CAR".equals(this.mode) ? "cartest_" : "celltest_";
        String base = prefix + deviceId(ctx) + "_" + name.format(new Date()) + ".csv";
        File f = fresh(new File(dir(ctx), base));
        try {
            BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8"));
            if (f.length() == 0) {
                w.write(header());
                w.newLine();
                w.flush();
            }
            out = w;
            file = f;
        } catch (Throwable t) {
            out = null;
            file = null;
        }
        return file;
    }

    private static File fresh(File base) {
        if (!base.exists()) return base;
        String n = base.getName();
        String stem = n.endsWith(".csv") ? n.substring(0, n.length() - 4) : n;
        for (int i = 2; i < 100; i++) {
            File c = new File(base.getParentFile(), stem + "-" + i + ".csv");
            if (!c.exists()) return c;
        }
        return new File(base.getParentFile(), stem + "-" + System.currentTimeMillis() + ".csv");
    }

    /** 断点续采：服务被系统重启后继续追加写入同一个 CSV，不割裂数据 */
    public synchronized File openExisting(File f, String mode) {
        this.mode = mode == null ? "CELL" : mode;
        if (f == null || !f.exists()) return open(this.mode);
        if (out != null && file != null) return file;
        try {
            BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8"));
            if (f.length() == 0) {
                w.write(header());
                w.newLine();
                w.flush();
            }
            out = w;
            file = f;
        } catch (Throwable t) {
            out = null;
            file = null;
            return open(this.mode);
        }
        return file;
    }

    public synchronized boolean write(RouteSample s) {
        if (out == null && open(mode) == null) return false;
        try {
            out.write(row(s));
            out.newLine();
            rows++;
            // 每 5 行或遇到关键事件（打点/切换/测速/Ping/断联）立即刷盘，防止被杀丢关键帧
            if (rows % 5 == 0 || s.hasEvent()) out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public synchronized void flush() {
        try {
            if (out != null) out.flush();
        } catch (Throwable ignore) {
        }
    }

    public synchronized void close() {
        try {
            if (out != null) {
                out.flush();
                out.close();
            }
        } catch (Throwable ignore) {
        } finally {
            out = null;
            file = null;
        }
    }

    public synchronized int rows() {
        return rows;
    }

    public synchronized File file() {
        return file;
    }

    public String row(RouteSample s) {
        return build(s, deviceId(ctx), Build.MODEL,
                "Android " + Build.VERSION.RELEASE + "(API " + Build.VERSION.SDK_INT + ")",
                iso.format(new Date(s.ts)));
    }

    /**
     * 拼一行 CSV。抽成静态是为了能在纯 JVM 上逐列校验——
     * 列错位不会报错，只会让所有数据静默错位，必须用测试卡住。
     */
    static String build(RouteSample s, String devId, String model, String android, String isoUtc) {
        StringBuilder sb = new StringBuilder(256);
        // ---- 原 39 列 ----
        cell(sb, String.valueOf(s.ts));
        cell(sb, isoUtc);
        cell(sb, devId);
        cell(sb, model);
        cell(sb, android);
        cell(sb, s.tag);
        cell(sb, s.netType);
        cell(sb, s.dataState);
        cell(sb, s.svcReg);
        cell(sb, s.svcTech);
        cell(sb, s.rsrp);
        cell(sb, s.rsrq);
        cell(sb, s.sinr);
        cell(sb, s.rssi);
        cell(sb, s.level);
        cell(sb, s.pci);
        cell(sb, s.cellId);
        cell(sb, s.tac);
        cell(sb, s.arfcn);
        cell(sb, s.mcc);
        cell(sb, s.mnc);
        cell(sb, s.nrCells);
        cell(sb, s.nrReg);
        cell(sb, s.lteCells);
        cell(sb, s.lteReg);
        cell(sb, s.lat);
        cell(sb, s.lon);
        cell(sb, s.alt);
        cell(sb, s.acc);
        cell(sb, s.battery);
        cell(sb, s.dlMbps);
        cell(sb, s.ulMbps);
        cell(sb, s.pingMin);
        cell(sb, s.pingAvg);
        cell(sb, s.pingMax);
        cell(sb, s.pingLoss);
        cell(sb, s.pingDetail);
        cell(sb, s.event);
        cell(sb, s.iperfSrv);
        // ---- 追加列 ----
        cell(sb, s.mode);
        cell(sb, s.ssid);
        cell(sb, s.bssid);
        cell(sb, s.band);
        cell(sb, s.channel);
        cell(sb, s.width);
        cell(sb, s.linkMbps);
        cell(sb, s.gwRtt);
        cell(sb, s.gwLoss);
        return sb.toString();
    }

    private static void cell(StringBuilder sb, String v) {
        if (sb.length() > 0) sb.append(DELIM);
        sb.append(clean(v));
    }

    /** 分号/换行会破坏列结构，原 App 的做法是替换成空格/逗号，这里保持一致 */
    private static String clean(String v) {
        if (v == null || v.length() == 0) return "";
        boolean dirty = false;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == ';' || c == '\n' || c == '\r') {
                dirty = true;
                break;
            }
        }
        if (!dirty) return v;
        return v.replace(';', ',').replace('\n', ' ').replace('\r', ' ');
    }

    /** 已生成的 CSV，按时间倒序 */
    public static List<File> list(Context ctx) {
        List<File> out = new ArrayList<>();
        File[] fs = dir(ctx).listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (f.isFile() && f.getName().endsWith(".csv")) out.add(f);
        }
        out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }
}
