package com.cmos.netdiag.route;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;

/**
 * iperf3 封装。
 *
 * 二进制以 lib/arm64-v8a/libiperf3.so 打进 APK，由系统解压到 nativeLibraryDir。
 *
 * 为什么不能放 assets 再释放到 filesDir：Android 10 起 SELinux 禁止 app 执行自己
 * 私有目录里的文件，chmod 755 也没用，一 exec 就是 IOException errno 13
 * （真机实测：Cannot run program ".../files/iperf3": err …）。
 * APK 的 lib 目录是唯一允许执行的落点，所以必须走 nativeLibraryDir。
 *
 * 用 -J 拿 JSON，只取 end.sum_received / end.sum_sent 的 bits_per_second。
 */
public final class Iperf {

    private static final String LIB = "libiperf3.so";
    private static final String BIN = "iperf3";

    private final Context ctx;
    private File bin;
    private String reason = "";
    private volatile Process activeProc;

    public Iperf(Context ctx) {
        this.ctx = ctx;
    }

    /** 停止路测时立即终止正在运行的 iperf3 子进程，避免卡住收尾流程 */
    public void abort() {
        Process p = activeProc;
        if (p != null) {
            try {
                p.destroyForcibly();
            } catch (Throwable ignore) {
                try { p.destroy(); } catch (Throwable ignore2) {}
            }
        }
    }

    public static final class Result {
        public boolean ok;
        public double mbps;
        public long bytes;
        public int retransmits = -1;
        public String error = "";
        public String raw = "";

        public boolean isBusy() {
            return !ok && isBusyError(error);
        }
    }

    public static boolean isBusyError(String err) {
        if (err == null || err.isEmpty()) return false;
        String lo = err.toLowerCase(java.util.Locale.US);
        return lo.contains("busy") || err.contains("正忙");
    }

    /** 释放并校验二进制，失败时理由放在 reason 里 */
    public synchronized boolean available() {
        if (bin != null && bin.exists() && bin.canExecute()) return true;
        // 首选：APK 解压出来的 native lib 目录（系统已设可执行位，SELinux 允许 exec）
        try {
            File f = new File(ctx.getApplicationInfo().nativeLibraryDir, LIB);
            if (f.exists() && f.canExecute()) {
                bin = f;
                return true;
            }
        } catch (Throwable ignore) {
        }
        // 兜底：老系统 / 允许 filesDir 执行的 ROM
        try {
            File f = new File(ctx.getFilesDir(), BIN);
            if (!f.exists() || f.length() == 0) {
                InputStream in = ctx.getAssets().open(LIB);
                FileOutputStream out = new FileOutputStream(f);
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
                out.close();
                in.close();
            }
            if (!f.setExecutable(true)) {
                reason = "无法为 iperf3 设置可执行权限（" + f.getAbsolutePath() + "）";
                return false;
            }
            bin = f;
            return true;
        } catch (Throwable t) {
            reason = "找不到可执行的 iperf3（nativeLibraryDir 与包内 assets 都没有）";
            return false;
        }
    }

    public String unavailableReason() {
        return reason.length() == 0 ? "iperf3 不可用" : reason;
    }

    /**
     * 跑一轮测速。
     *
     * @param reverse true = 下行（服务端发、本机收），false = 上行
     * @param bindIp  指定出口源地址；为空则走系统默认路由
     */
    public Result run(String host, int port, boolean reverse, int durationSec,
                      int parallel, String bindIp) {
        Result r = new Result();
        if (!available()) {
            r.error = unavailableReason();
            return r;
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("-c");
        cmd.add(host);
        cmd.add("-p");
        cmd.add(String.valueOf(port));
        cmd.add("-t");
        cmd.add(String.valueOf(durationSec));
        cmd.add("-P");
        cmd.add(String.valueOf(parallel));
        cmd.add("--connect-timeout");
        cmd.add("3000");
        cmd.add("-J");
        if (reverse) cmd.add("-R");
        if (bindIp != null && bindIp.length() > 0) {
            cmd.add("-B");
            cmd.add(bindIp);
        }

        long limitMs = (durationSec + 15L) * 1000L;
        Exec e = exec(cmd, limitMs);
        if (e.exit != 0) {
            // 仅在真正因 -B 绑定源地址失败时才退回默认路由重试；
            // 若是 server is busy / 超时 / 连接被拒，绝不去掉 -B 盲目重跑（防车机模式误跑蜂窝）
            String errLow = (e.err == null ? "" : e.err).toLowerCase(java.util.Locale.US);
            String outLow = (e.out == null ? "" : e.out).toLowerCase(java.util.Locale.US);
            boolean bindFailed = errLow.contains("bind") || errLow.contains("cannot assign")
                    || outLow.contains("unable to bind") || outLow.contains("cannot assign");
            if (bindIp != null && bindIp.length() > 0 && bindFailed) {
                List<String> again = new ArrayList<>(cmd);
                again.remove(again.size() - 1);
                again.remove(again.size() - 1);
                e = exec(again, limitMs);
            }
        }
        r.raw = e.out;
        if (e.timeout) {
            r.error = "iperf3 超时（" + (durationSec + 15) + "s 未返回）";
            return r;
        }
        if (e.exit != 0) {
            String reason = parseJsonError(e.out);
            if (reason.isEmpty()) reason = shortErr(e.err);
            r.error = reason.isEmpty() ? ("iperf3 退出码 " + e.exit) : reason;
            return r;
        }
        double mbps = parseMbps(e.out, reverse);
        if (mbps <= 0) {
            r.error = "iperf3 输出无法解析" + shortErr(e.err);
            return r;
        }
        r.mbps = mbps;
        r.bytes = parseLongField(e.out, reverse ? "sum_received" : "sum_sent", "bytes");
        r.retransmits = (int) parseLongField(e.out, "sum_sent", "retransmits");
        r.ok = true;
        return r;
    }

    private static long parseLongField(String json, String section, String field) {
        if (json == null) return -1;
        int at = json.indexOf("\"" + section + "\"");
        if (at < 0) at = json.indexOf("\"sum\"");
        if (at < 0) return -1;
        int pos = json.indexOf("\"" + field + "\"", at);
        if (pos < 0) return -1;
        int colon = json.indexOf(':', pos);
        if (colon < 0) return -1;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int start = i;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == ',' || c == '}' || Character.isWhitespace(c)) break;
            i++;
        }
        try {
            return (long) Double.parseDouble(json.substring(start, i));
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String parseJsonError(String json) {
        if (json == null || json.isEmpty()) return "";
        int pos = json.indexOf("\"error\"");
        if (pos < 0) return "";
        int colon = json.indexOf(':', pos);
        if (colon < 0) return "";
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) return "";
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 <= q1) return "";
        String raw = json.substring(q1 + 1, q2).trim();
        String lo = raw.toLowerCase(java.util.Locale.US);
        if (lo.contains("connection refused")) return "连接被拒（服务端未启动或端口未监听）";
        if (lo.contains("server is busy")) return "服务器正忙（其他客户端正在测速，请稍后重试）";
        if (lo.contains("timed out") || lo.contains("timeout")) return "连接超时（网络不可达或防火墙拦截）";
        if (lo.contains("no route to host") || lo.contains("unreachable")) return "目标不可达（请检查 IP 与网络）";
        return raw;
    }

    private static String shortErr(String err) {
        if (err == null) return "";
        String v = err.trim();
        if (v.length() == 0) return "";
        int nl = v.indexOf('\n');
        if (nl > 0) v = v.substring(0, nl);
        return "：" + (v.length() > 80 ? v.substring(0, 80) : v);
    }

    private static final class Exec {
        int exit = -1;
        boolean timeout;
        String out = "";
        String err = "";
    }

    private Exec exec(List<String> cmd, long limitMs) {
        Exec e = new Exec();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            p = pb.start();
            activeProc = p;
            final Process proc = p;
            final ByteArrayOutputStream ob = new ByteArrayOutputStream();
            final ByteArrayOutputStream eb = new ByteArrayOutputStream();
            Thread to = drain(proc.getInputStream(), ob);
            Thread te = drain(proc.getErrorStream(), eb);
            long t0 = System.currentTimeMillis();
            while (System.currentTimeMillis() - t0 < limitMs) {
                try {
                    e.exit = proc.exitValue();
                    break;
                } catch (IllegalThreadStateException alive) {
                    Thread.sleep(100);
                }
            }
            if (e.exit == -1) {
                e.timeout = true;
                try {
                    proc.destroy();
                } catch (Throwable ignore) {
                }
            }
            to.join(800);
            te.join(800);
            e.out = ob.toString("UTF-8");
            e.err = eb.toString("UTF-8");
        } catch (Throwable t) {
            e.err = t.getClass().getSimpleName() + " " + t.getMessage();
        } finally {
            activeProc = null;
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignore) {
                }
            }
        }
        return e;
    }

    private static Thread drain(final InputStream in, final ByteArrayOutputStream sink) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) > 0) sink.write(buf, 0, n);
            } catch (Throwable ignore) {
            } finally {
                try {
                    in.close();
                } catch (Throwable ignore) {
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    /**
     * 从 iperf3 的 JSON 里取吞吐。
     * 不引 org.json 是为了能在纯 JVM 里跑解析测试——JSON 结构固定，取键即可。
     */
    static double parseMbps(String json, boolean reverse) {
        if (json == null) return 0;
        String key = reverse ? "sum_received" : "sum_sent";
        int at = json.indexOf("\"" + key + "\"");
        if (at < 0) at = json.indexOf("\"sum\"");
        if (at < 0) return 0;
        int bps = json.indexOf("\"bits_per_second\"", at);
        if (bps < 0) return 0;
        int colon = json.indexOf(':', bps);
        if (colon < 0) return 0;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int start = i;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == ',' || c == '}' || Character.isWhitespace(c)) break;
            i++;
        }
        try {
            double bits = Double.parseDouble(json.substring(start, i));
            return bits / 1e6;
        } catch (Throwable t) {
            return 0;
        }
    }
}
