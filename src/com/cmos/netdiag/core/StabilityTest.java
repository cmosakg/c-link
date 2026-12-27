package com.cmos.netdiag.core;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 长稳测试：持续电梯度探测车机，抓间歇性断连。
 *
 * 为什么需要单独的模块：单车机热点"能连上"和"连得稳"是两件事。
 * 车机 Wi-Fi 模组在多媒体负载高、OTA 后台下载、座舱休眠唤醒时会出现周期性卡顿，
 * 一次几秒的 ping 根本看不出来，必须连续采样才能暴露丢包聚集和瞬时断连。
 *
 * 探测方式优先 TCP 建连（车机热点的网关经常屏蔽 ICMP，用 ICMP 会全程超时误判死机），
 * 只有确认网关有开放端口时才用 TCP，否则回退 ICMP。
 */
public final class StabilityTest {

    public interface Listener {
        /** 每次探测完成后回调，seq 从 1 开始 */
        void onProbe(int seq, double rttMs, boolean ok);
        /** 每秒汇总一次，可直接刷新界面 */
        void onSecond(Stats st);
        /** 结束（正常到时或手动停止） */
        void onFinish(Stats st);
        void onNote(String note);
    }

    /** 单次探测的中断阈值：超过它就算这一秒"偏高" */
    public static final double SLOW_MS = 100;

    public static final class Stats {
        public String host = "";
        public int port;                    // >0 表示 TCP 探测，0 表示 ICMP
        public long startAt;
        public long endAt;
        public long durationMs;             // 计划时长
        public int intervalMs = 1000;

        public int sent;
        public int recv;
        public int seq;

        public double min = Double.NaN, avg = Double.NaN, max = Double.NaN;
        public double jitter = Double.NaN;
        public double p95 = Double.NaN;

        public int curConsecutiveLoss;
        public int maxConsecutiveLoss;
        public int outages;                 // 连续失败 >= OUTAGE_STREAK 次算一次断连
        public double worstSecondLoss;      // 单秒最差丢包率

        /** 每秒状态：0=未采样 1=正常 2=偏高 3=丢包（>50%）4=全丢 */
        public int[] secondState = new int[0];
        public final List<Double> rtts = new ArrayList<>();

        public static final int OUTAGE_STREAK = 3;

        public double loss() { return sent == 0 ? 0 : (sent - recv) * 100d / sent; }
        public long elapsedMs() {
            long end = endAt > 0 ? endAt : System.currentTimeMillis();
            return startAt == 0 ? 0 : end - startAt;
        }
        public int percent() {
            if (durationMs <= 0) return 0;
            return (int) Math.min(100, elapsedMs() * 100 / durationMs);
        }
        public boolean running() { return startAt > 0 && endAt == 0; }
    }

    private final Object lock = new Object();
    private volatile boolean stopFlag;
    private volatile boolean finished;
    private Thread worker;
    private final Stats stats = new Stats();

    public Stats snapshot() {
        synchronized (lock) { return copy(stats); }
    }

    public boolean isRunning() { return worker != null && worker.isAlive() && !finished; }

    /**
     * @param durationSec 计划时长（秒）
     * @param host        车机地址
     * @param port        >0 用 TCP 建连探测，0 用 ICMP
     */
    public void start(int durationSec, String host, int port, int intervalMs, final Listener l) {
        if (isRunning()) return;
        stopFlag = false;
        finished = false;
        final int dur = Math.max(5, durationSec);
        final int iv = Math.max(200, intervalMs);
        synchronized (lock) {
            stats.host = host;
            stats.port = port;
            stats.startAt = System.currentTimeMillis();
            stats.endAt = 0;
            stats.durationMs = dur * 1000L;
            stats.intervalMs = iv;
            stats.sent = 0;
            stats.recv = 0;
            stats.seq = 0;
            stats.min = stats.avg = stats.max = stats.jitter = stats.p95 = Double.NaN;
            stats.curConsecutiveLoss = 0;
            stats.maxConsecutiveLoss = 0;
            stats.outages = 0;
            stats.worstSecondLoss = 0;
            stats.rtts.clear();
            int buckets = (int) Math.ceil(stats.durationMs / 1000.0) + 1;
            stats.secondState = new int[buckets];
        }
        if (l != null) {
            l.onNote(port > 0
                    ? "TCP 探测车机 " + host + ":" + port + "，每 " + iv + "ms 一次"
                    : "ICMP 探测车机 " + host + "，每 " + iv + "ms 一次（网关未开放 TCP 端口）");
        }
        worker = new Thread(() -> loop(dur * 1000L, host, port, iv, l), "stability");
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        stopFlag = true;
        Thread t = worker;
        if (t != null) t.interrupt();
    }

    private void loop(long durationMs, String host, int port, int iv, Listener l) {
        long t0 = System.currentTimeMillis();
        long lastTick = t0;
        long nextAt = t0;
        int secSent = 0, secRecv = 0;
        try {
            while (!stopFlag) {
                long now = System.currentTimeMillis();
                if (now - t0 >= durationMs) break;

                long st = System.nanoTime();
                boolean ok;
                double rtt = Double.NaN;
                if (port > 0) {
                    Socket so = new Socket();
                    try {
                        so.connect(new InetSocketAddress(host, port), Math.min(1200, iv));
                        rtt = (System.nanoTime() - st) / 1e6;
                        ok = true;
                    } catch (Throwable e) {
                        ok = false;
                    } finally {
                        try { so.close(); } catch (Throwable ignore) {}
                    }
                } else {
                    // 单包 ICMP：进程开销换实现简单，1 次/秒的量级可以接受
                    Shell.R r = Shell.run("ping -c 1 -W 1 " + host + " 2>&1", 2600);
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("time[=<]\\s*([\\d.]+)\\s*ms").matcher(r.out);
                    ok = r.out.contains("bytes from");
                    if (ok && m.find()) {
                        try { rtt = Double.parseDouble(m.group(1)); } catch (Exception ignore) {}
                    }
                    if (ok && Double.isNaN(rtt)) rtt = (System.nanoTime() - st) / 1e6;
                }

                int seqNo;
                synchronized (lock) {
                    seqNo = ++stats.seq;
                    stats.sent++;
                    if (ok) {
                        stats.recv++;
                        stats.rtts.add(rtt);
                        stats.curConsecutiveLoss = 0;
                    } else {
                        stats.curConsecutiveLoss++;
                        if (stats.curConsecutiveLoss > stats.maxConsecutiveLoss) {
                            stats.maxConsecutiveLoss = stats.curConsecutiveLoss;
                        }
                        if (stats.curConsecutiveLoss == Stats.OUTAGE_STREAK) stats.outages++;
                    }
                    secSent++;
                    if (ok) secRecv++;
                }
                if (l != null) l.onProbe(seqNo, rtt, ok);

                long after = System.currentTimeMillis();
                if (after - lastTick >= 1000) {
                    synchronized (lock) {
                        int idx = (int) ((after - t0) / 1000);
                        if (idx >= 0 && idx < stats.secondState.length) {
                            double sp = secSent == 0 ? 0 : (secSent - secRecv) * 100d / secSent;
                            stats.secondState[idx] = secSent == 0 ? 0
                                    : (sp >= 100 ? 4 : sp > 50 ? 3 : sp > 0 ? 2 : 1);
                            if (sp > stats.worstSecondLoss) stats.worstSecondLoss = sp;
                        }
                        secSent = 0;
                        secRecv = 0;
                        computeLocked();
                    }
                    lastTick = after;
                    if (l != null) l.onSecond(copy(stats));
                }

                // 固定节拍：按"起点 + n×间隔"推进，而不是每次补 sleep(interval)。
                // 后者会把单次探测的耗时累加进去，跑 10 分钟能漂出上百毫秒/次，
                // 时间轴上"每秒一格"就和真实时间对不上了。
                nextAt = Math.max(nextAt + iv, System.currentTimeMillis());
                long wait = nextAt - System.currentTimeMillis();
                if (wait > 0) {
                    try { Thread.sleep(wait); } catch (InterruptedException e) {
                        if (stopFlag) break;
                    }
                }
            }
        } finally {
            synchronized (lock) {
                stats.endAt = System.currentTimeMillis();
                if (secSent > 0) {
                    int idx = (int) ((stats.endAt - t0) / 1000);
                    if (idx >= 0 && idx < stats.secondState.length) {
                        double sp = (secSent - secRecv) * 100d / secSent;
                        stats.secondState[idx] = sp >= 100 ? 4 : sp > 50 ? 3 : sp > 0 ? 2 : 1;
                    }
                }
                computeLocked();
            }
            finished = true;
            if (l != null) l.onFinish(copy(stats));
        }
    }

    private void computeLocked() {
        if (stats.rtts.isEmpty()) return;
        double sum = 0, min = Double.MAX_VALUE, max = -1, prev = Double.NaN, jsum = 0;
        int jn = 0;
        for (double v : stats.rtts) {
            sum += v;
            min = Math.min(min, v);
            max = Math.max(max, v);
            if (!Double.isNaN(prev)) { jsum += Math.abs(v - prev); jn++; }
            prev = v;
        }
        stats.min = min;
        stats.max = max;
        stats.avg = sum / stats.rtts.size();
        stats.jitter = jn == 0 ? 0 : jsum / jn;
        List<Double> sorted = new ArrayList<>(stats.rtts);
        Collections.sort(sorted);
        int i = (int) Math.round(sorted.size() * 0.95) - 1;
        stats.p95 = sorted.get(Math.max(0, Math.min(sorted.size() - 1, i)));
    }

    private static Stats copy(Stats s) {
        Stats c = new Stats();
        c.host = s.host;
        c.port = s.port;
        c.startAt = s.startAt;
        c.endAt = s.endAt;
        c.durationMs = s.durationMs;
        c.intervalMs = s.intervalMs;
        c.sent = s.sent;
        c.recv = s.recv;
        c.seq = s.seq;
        c.min = s.min;
        c.avg = s.avg;
        c.max = s.max;
        c.jitter = s.jitter;
        c.p95 = s.p95;
        c.curConsecutiveLoss = s.curConsecutiveLoss;
        c.maxConsecutiveLoss = s.maxConsecutiveLoss;
        c.outages = s.outages;
        c.worstSecondLoss = s.worstSecondLoss;
        c.secondState = s.secondState.clone();
        c.rtts.addAll(s.rtts);
        return c;
    }

    /** 稳定性评级：车机场景下重点看丢包与断连，而不是绝对延迟 */
    public static String grade(Stats s) {
        if (s.sent == 0) return "无数据";
        double loss = s.loss();
        if (s.outages == 0 && loss < 0.5) return "很稳";
        if (s.outages <= 1 && loss < 3) return "基本稳定";
        if (s.outages <= 3 && loss < 10) return "偶有断连";
        if (loss < 30) return "不稳定";
        return "频繁断连";
    }

    public static String summary(Stats s) {
        if (s.sent == 0) return "没有采样数据";
        StringBuilder b = new StringBuilder();
        b.append(s.recv).append('/').append(s.sent).append(" 成功 · 丢包 ")
                .append(String.format(java.util.Locale.US, "%.1f%%", s.loss()));
        if (!Double.isNaN(s.avg)) {
            b.append(" · RTT ").append(String.format(java.util.Locale.US, "%.0f/%.0f/%.0f", s.min, s.avg, s.max))
                    .append(" ms · P95 ").append(String.format(java.util.Locale.US, "%.0f", s.p95))
                    .append(" ms · 抖动 ").append(String.format(java.util.Locale.US, "%.1f", s.jitter));
        }
        b.append(" · 断连 ").append(s.outages).append(" 次");
        if (s.maxConsecutiveLoss > 0) b.append("（最长连续丢 ").append(s.maxConsecutiveLoss).append(" 包）");
        return b.toString();
    }
}
