package com.cmos.netdiag.route;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.NetInfo;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 车机切运营商断网高精度监测前台服务（严格 200ms 流水线探测）。
 *
 * 设计要点：
 * 1. NetLink.Guard(carMode=true) + Network.bindSocket() + WifiLock + WakeLock：
 *    把探测死死钉在车机 Wi-Fi 上，断网期间绝不偷跑手机蜂窝，也不会被 Android 踢掉车机热点；
 * 2. 严格每 200ms 异步流水线发起双厂商 TCP 443 短连接探针（阿里 DoH 223.5.5.5 / 223.6.6.6
 *    + 腾讯 DoH 1.12.12.12 / 120.53.53.53 轮询，单次超时 700ms，不阻塞节拍）：
 *    - 零域名解析、不受车机/路由器本地 DNS 缓存欺骗、不被防火墙封 UDP 53；
 *    - TCP SYN/SYN-ACK 1 RTT 即完成，close 前 setSoLinger(true,0) 避免堆积 TIME_WAIT；
 *    - 单拍 700ms 容忍蜂窝高抖动，同时断网期间依然严格保持 200ms 发包密度；
 * 3. 连续 3 拍（600ms）确认断网，起点回溯至首次失败发包时刻，并同时记录末次在线时刻；
 *    已过期的旧失败回包不会污染已恢复状态；恢复后 1.5s 内闪断自动合并；
 * 4. 恢复后异步反查公网出口 IP 与运营商（移动/联通/电信），停止时未恢复事件不污染均值统计，
 *    实时落盘 CSV 并在停止后按需同步至用户配置的云端。
 */
public final class SwitchTrack extends Service {

    public static final String ACTION_START = "com.cmos.netdiag.switch.START";
    public static final String ACTION_STOP = "com.cmos.netdiag.switch.STOP";
    public static final String EXTRA_TAG = "tag";

    private static final String CHANNEL = "switch_monitor";
    private static final int NOTIF_ID = 2002;
    private static final long PERIOD_MS = 200L;
    private static final int PROBE_TIMEOUT_MS = 700;
    private static final int FAIL_THRESHOLD = 3;       // 连续 3 拍 (600ms) 确认断网
    private static final long MERGE_WINDOW_MS = 1500L; // 恢复后 1.5s 内再断合并为同一次
    private static final int PROBE_PORT = 443;

    // 阿里 + 腾讯公网 DoH 任播节点（全直连 IP、三网任播、443 端口不被 T-BOX/运营商拦截）
    private static final String[] PROBE_ALI = {"223.5.5.5", "223.6.6.6"};
    private static final String[] PROBE_TX = {"1.12.12.12", "120.53.53.53"};

    public static final class Event {
        public int seq;
        public long lastOkWallMs;
        public long startWallMs;
        public long endWallMs;
        public long startElapsed;
        public long endElapsed;
        public long outageMs;
        public String fromIsp = "";
        public String toIsp = "";
        public String fromIp = "";
        public String toIp = "";
        public boolean ipChanged;
        public String ssid = "";
        public String rssiBefore = "";
        public String rssiAfter = "";
        public boolean wifiDropped;
        public int merged;
        public boolean incomplete;
        public double recoverRttMs = Double.NaN;
        public String lat = "";
        public String lon = "";
    }

    public static final class State {
        public volatile boolean running;
        public volatile boolean online = true;
        public volatile boolean hasSample;
        public volatile long startedAtElapsed;
        public volatile long currentDownElapsed; // >0 表示当前正处于断网态
        public volatile double lastRttMs = Double.NaN;
        public volatile String lastProbeInfo = "";
        public volatile String lastProbeErr = "";
        public volatile long totalProbes;
        public volatile String tag = "";
        public volatile String ssid = "";
        public volatile String rssi = "";
        public volatile String curIsp = "";
        public volatile String curIp = "";
        public volatile String file = "";
        public volatile String syncMsg = "";
        public volatile boolean wakeHeld;
        public volatile boolean wifiLockHeld;
        public volatile boolean lockWifi;
        public volatile boolean netBound;
        public volatile String boundIface = "";
        public final List<Event> events = new ArrayList<>();

        public long runSeconds() {
            if (!running || startedAtElapsed == 0) return 0;
            return Math.max(0, (SystemClock.elapsedRealtime() - startedAtElapsed) / 1000);
        }

        public long currentOutageMs() {
            if (!running || online || currentDownElapsed == 0) return 0;
            return Math.max(0, SystemClock.elapsedRealtime() - currentDownElapsed);
        }

        public synchronized List<Event> snapshotEvents() {
            return new ArrayList<>(events);
        }

        public synchronized Stats stats() {
            Stats st = new Stats();
            int total = events.size();
            if (total == 0) return st;
            long[] arr = new long[total];
            int n = 0;
            long sum = 0;
            long min = Long.MAX_VALUE;
            long max = 0;
            for (int i = 0; i < total; i++) {
                Event e = events.get(i);
                if (e.incomplete) {
                    st.incompleteCount++;
                    continue;
                }
                long v = e.outageMs;
                arr[n++] = v;
                sum += v;
                if (v < min) min = v;
                if (v > max) max = v;
            }
            st.count = n;
            if (n == 0) return st;
            Arrays.sort(arr, 0, n);
            st.avgMs = sum / n;
            st.minMs = min;
            st.maxMs = max;
            int p95Idx = Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1);
            st.p95Ms = arr[Math.max(0, p95Idx)];
            return st;
        }

        /** 按切换方向（如 移动 → 联通）分组统计，按平均断网时长降序排列（最慢排前） */
        public synchronized List<DirStat> directionStats() {
            Map<String, long[]> buckets = new LinkedHashMap<>();
            for (int i = 0; i < events.size(); i++) {
                Event e = events.get(i);
                if (e.incomplete || e.outageMs <= 0) continue;
                String key = directionLabel(e.fromIsp, e.toIsp);
                long[] acc = buckets.get(key);
                if (acc == null) {
                    acc = new long[]{0L, 0L, Long.MAX_VALUE, 0L}; // count, sum, min, max
                    buckets.put(key, acc);
                }
                acc[0]++;
                acc[1] += e.outageMs;
                if (e.outageMs < acc[2]) acc[2] = e.outageMs;
                if (e.outageMs > acc[3]) acc[3] = e.outageMs;
            }
            List<DirStat> out = new ArrayList<>(buckets.size());
            for (Map.Entry<String, long[]> en : buckets.entrySet()) {
                long[] a = en.getValue();
                DirStat d = new DirStat(en.getKey());
                d.count = (int) a[0];
                d.avgMs = a[0] > 0 ? (a[1] / a[0]) : 0L;
                d.minMs = a[2] == Long.MAX_VALUE ? 0L : a[2];
                d.maxMs = a[3];
                out.add(d);
            }
            Collections.sort(out, (x, y) -> {
                int c = Long.compare(y.avgMs, x.avgMs);
                if (c != 0) return c;
                c = Long.compare(y.maxMs, x.maxMs);
                if (c != 0) return c;
                c = Integer.compare(y.count, x.count);
                if (c != 0) return c;
                return x.label.compareTo(y.label);
            });
            return out;
        }
    }

    public static final class Stats {
        public int count;
        public int incompleteCount;
        public long avgMs;
        public long minMs;
        public long maxMs;
        public long p95Ms;
    }

    public static final class DirStat {
        public final String label;
        public int count;
        public long avgMs;
        public long minMs;
        public long maxMs;

        public DirStat(String label) {
            this.label = label;
        }
    }

    public static String shortIsp(String raw) {
        if (raw == null) return "未知";
        String s = raw.trim();
        if (s.isEmpty() || "?".equals(s) || "未知".equals(s) || s.contains("未恢复")) return "未知";
        String lo = s.toLowerCase(Locale.US);
        if (s.contains("移动") || lo.contains("china mobile") || lo.contains("cmcc")) return "移动";
        if (s.contains("联通") || lo.contains("china unicom") || lo.contains("cucc")) return "联通";
        if (s.contains("电信") || lo.contains("china telecom") || lo.contains("ctcc")) return "电信";
        if (s.contains("广电") || lo.contains("broadnet") || lo.contains("cbn")) return "广电";
        if (s.startsWith("中国") && s.length() > 2) return s.substring(2);
        return s;
    }

    public static String directionLabel(String fromIsp, String toIsp) {
        String a = shortIsp(fromIsp);
        String b = shortIsp(toIsp);
        if ("未知".equals(a) && "未知".equals(b)) return "未识别方向";
        if (a.equals(b)) return "同网(" + a + ")";
        return a + " → " + b;
    }

    private static final class Beat {
        final long sentElapsed;
        final long sentWall;
        final boolean wifiUp;
        final String rssi;
        final AtomicBoolean settled = new AtomicBoolean(false);
        final AtomicInteger finished = new AtomicInteger(0);
        final String[] errs = new String[2];

        Beat(long sentElapsed, long sentWall, boolean wifiUp, String rssi) {
            this.sentElapsed = sentElapsed;
            this.sentWall = sentWall;
            this.wifiUp = wifiUp;
            this.rssi = rssi == null ? "" : rssi;
        }
    }

    public static final State STATE = new State();

    private static final AtomicBoolean prewarmBusy = new AtomicBoolean(false);
    private static volatile long lastPrewarmAt = 0L;

    /** 打开切网测试页时预热出口 IP 与运营商，避免点开始后立刻切网导致首条 fromIsp 为空 */
    public static void prewarmEgress(final Context ctx) {
        if (STATE.running) return;
        long now = SystemClock.elapsedRealtime();
        if (!STATE.curIsp.isEmpty() && now - lastPrewarmAt < 10_000L) return;
        if (!prewarmBusy.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                String ssidNow = NetLink.wifiSsid(ctx);
                NetInfo.Egress eg = NetInfo.probeEgress();
                if (!STATE.running) {
                    if (!eg.ip.isEmpty()) STATE.curIp = eg.ip;
                    if (!eg.isp.isEmpty()) STATE.curIsp = eg.isp;
                    if (ssidNow != null && !ssidNow.isEmpty()) STATE.ssid = ssidNow;
                    lastPrewarmAt = SystemClock.elapsedRealtime();
                }
            } catch (Throwable ignore) {
            } finally {
                prewarmBusy.set(false);
            }
        }, "switch-prewarm");
        t.setDaemon(true);
        t.start();
    }

    private volatile boolean stopFlag;
    private volatile boolean vpnBypassFallback;
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final AtomicInteger egressEpoch = new AtomicInteger(0);
    private Thread worker;
    private ExecutorService probePool;
    private ExecutorService egressPool;
    private NetLink.Guard netGuard;
    private WifiSensor wifi;
    private GeoSensor geo;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifiLock;
    private NotificationManager nm;
    private File csvFile;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int notifTick = 0;

    // 探测状态机成员（统一由 stateLock 保护）
    private final Object stateLock = new Object();
    private int consecFail;
    private long lastOkSentElapsed;
    private long lastOkWall;
    private long candDownElapsed;
    private long candDownWall;
    private long candLastOkWall;
    private String candRssi = "";
    private String candLat = "";
    private String candLon = "";
    private boolean inOutage;
    private boolean wifiDropped;
    private Event activeMerge;
    private Event lastFinished;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "切网断网监测",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setDescription("车机切换运营商时的外网中断高精度计时");
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            String tag = intent.getStringExtra(EXTRA_TAG);
            startSession(tag == null ? "" : tag.trim());
            return START_STICKY;
        }
        return STATE.running ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (STATE.running && !stopFlag) {
            refreshNotification();
        }
        super.onTaskRemoved(rootIntent);
    }

    private void startSession(String tag) {
        if (STATE.running) return;
        stopping.set(false);
        stopFlag = false;

        enterForeground();

        synchronized (stateLock) {
            consecFail = 0;
            lastOkSentElapsed = 0;
            lastOkWall = 0;
            candDownElapsed = 0;
            candDownWall = 0;
            candLastOkWall = 0;
            candRssi = "";
            candLat = "";
            candLon = "";
            inOutage = false;
            wifiDropped = false;
            activeMerge = null;
            lastFinished = null;
        }

        boolean hasWifiNow = NetLink.wifiConnected(this);
        String curSsidNow = NetLink.wifiSsid(this);
        boolean sameSsid = curSsidNow != null && !curSsidNow.isEmpty() && curSsidNow.equals(STATE.ssid);
        STATE.running = true;
        STATE.online = true;
        STATE.hasSample = false;
        STATE.startedAtElapsed = SystemClock.elapsedRealtime();
        STATE.currentDownElapsed = 0;
        STATE.lastRttMs = Double.NaN;
        STATE.lastProbeInfo = "";
        STATE.lastProbeErr = "";
        STATE.totalProbes = 0;
        STATE.tag = tag;
        // 若进入页面时已预热且同一热点，保留已有出口运营商（避免刚点开始马上切网丢首条 fromIsp），同时后台立即刷新
        if (!sameSsid) {
            STATE.curIsp = "";
            STATE.curIp = "";
        }
        STATE.lockWifi = hasWifiNow;
        STATE.netBound = false;
        STATE.boundIface = "";
        vpnBypassFallback = false;
        egressEpoch.incrementAndGet();
        RouteConfig initCfg = RouteConfig.load(getApplicationContext());
        STATE.syncMsg = initCfg.syncEnabled && initCfg.isSyncConfigured()
                ? "停止后自动同步至 " + initCfg.syncTypeLabel()
                : "停止后保存至本地";
        synchronized (STATE) {
            STATE.events.clear();
        }

        // 创建 CSV 文件（落在 logs/ 目录，无缝接入 RouteSync 与数据页）
        SimpleDateFormat fn = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        String name = "switchtest_" + RouteLog.deviceId(this) + "_" + fn.format(new Date()) + ".csv";
        csvFile = new File(RouteLog.dir(this), name);
        STATE.file = csvFile.getAbsolutePath();
        flushCsv();

        wifi = new WifiSensor(this);
        geo = new GeoSensor(this);
        geo.start();
        probePool = Executors.newFixedThreadPool(12);
        egressPool = Executors.newFixedThreadPool(4);

        acquireWake();
        acquireWifiLock();
        if (hasWifiNow) {
            if (NetLink.vpnActive(this)) {
                // VPN 开启时 Android netd 会对跨 VPN 绑定物理 wlan0 报 EPERM（权限受阻），
                // 仅保活 Wi-Fi 锁并监控 wifiUp，不强行 bindProcessToNetwork / bindSocket
                vpnBypassFallback = true;
            } else {
                startNetGuard();
            }
        }

        // 启动时立刻多源并发探测一次基线出口 IP 与运营商（若首次失败 800ms 后自动重试一次）
        final int initEpoch = egressEpoch.get();
        egressPool.submit(() -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                if (stopFlag || egressEpoch.get() != initEpoch) return;
                if (attempt > 0) {
                    try { Thread.sleep(800); } catch (InterruptedException ignore) { return; }
                    if (stopFlag || egressEpoch.get() != initEpoch) return;
                }
                NetInfo.Egress eg = NetInfo.probeEgress(egressNetwork());
                if (!eg.ip.isEmpty()) STATE.curIp = eg.ip;
                if (!eg.isp.isEmpty()) {
                    STATE.curIsp = eg.isp;
                    return;
                }
            }
        });

        worker = new Thread(this::monitorLoop, "switch-probe");
        worker.start();
        refreshNotification();
    }

    private void enterForeground() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                return;
            } catch (Throwable ignore) {
            }
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                return;
            } catch (Throwable ignore) {
            }
        }
        try {
            startForeground(NOTIF_ID, n);
        } catch (Throwable ignore) {
        }
    }

    private void startNetGuard() {
        netGuard = new NetLink.Guard(this, true, new NetLink.Guard.Listener() {
            @Override
            public void onBound(String label) {
                STATE.netBound = true;
                NetLink.Guard g = netGuard;
                STATE.boundIface = g != null ? g.iface() : "";
            }

            @Override
            public void onLost(String label) {
                STATE.netBound = false;
                STATE.boundIface = "";
                if (wifi != null) wifi.reconnectIfNeeded();
            }
        });
        netGuard.start();
        STATE.netBound = netGuard.isBound();
        STATE.boundIface = netGuard.iface();
    }

    private void stopSession() {
        if (!STATE.running) {
            stopForegroundQuietly();
            stopSelf();
            return;
        }
        if (!stopping.compareAndSet(false, true)) return;
        stopFlag = true;
        STATE.running = false;

        final Thread w = worker;
        final ExecutorService pp = probePool;
        final ExecutorService ep = egressPool;
        final NetLink.Guard ng = netGuard;
        final GeoSensor gs = geo;
        worker = null;
        probePool = null;
        egressPool = null;
        netGuard = null;
        geo = null;

        if (w != null) w.interrupt();

        new Thread(() -> {
            if (w != null) {
                try { w.join(1200); } catch (InterruptedException ignore) {}
            }
            if (pp != null) {
                try { pp.shutdownNow(); } catch (Throwable ignore) {}
            }
            finalizeIncompleteOutage();
            if (ep != null) {
                try {
                    ep.shutdown();
                    ep.awaitTermination(2500, TimeUnit.MILLISECONDS);
                    ep.shutdownNow();
                } catch (Throwable ignore) {}
            }

            flushCsv();
            try { if (gs != null) gs.stop(); } catch (Throwable ignore) {}
            try { if (ng != null) ng.stop(); } catch (Throwable ignore) {}
            NetLink.unbind(SwitchTrack.this);
            STATE.netBound = false;
            STATE.boundIface = "";
            releaseWifiLock();
            releaseWake();

            // 自动上传云端并按需推送群机器人报告
            STATE.syncMsg = "正在同步云端…";
            RouteConfig scfg = RouteConfig.load(getApplicationContext());
            if (scfg.webhookEnabled && !STATE.snapshotEvents().isEmpty()) {
                CloudSyncProviders.pushWebhookAsync(scfg, "C-Link 切网测试报告", buildReportText());
            }
            RouteSync.syncAsync(getApplicationContext(), null, (ok, fail, msg) -> {
                STATE.syncMsg = msg;
            });

            main.post(() -> {
                stopping.set(false);
                stopForegroundQuietly();
                stopSelf();
            });
        }, "switch-stop").start();
    }

    // ---------------- 严格 200ms 流水线异步探测 ----------------

    private void monitorLoop() {
        RouteTicker tk = new RouteTicker(PERIOD_MS, SystemClock::elapsedRealtime);
        int beatIdx = 0;

        while (!stopFlag) {
            long wait = tk.nextWaitMs();
            if (wait > 0) {
                try { Thread.sleep(wait); } catch (InterruptedException e) { break; }
            }
            if (stopFlag) break;

            // 采 Wi-Fi 侧状态（每拍极低开销）
            RouteSample ws = new RouteSample();
            boolean wifiUp = false;
            try {
                wifi.sample(ws);
                wifiUp = ws.event == null || !ws.event.contains("NO_WIFI");
                STATE.ssid = ws.ssid;
                STATE.rssi = ws.rssi;
                if (STATE.lockWifi && !wifiUp) wifi.reconnectIfNeeded();
            } catch (Throwable ignore) {
            }

            long beatElapsed = SystemClock.elapsedRealtime();
            long beatWall = System.currentTimeMillis();
            Beat beat = new Beat(beatElapsed, beatWall, wifiUp, STATE.rssi);
            int slot = beatIdx++ & 1;

            // 锁车机 Wi-Fi 模式下，若 Wi-Fi 链路本身已掉线，直接判失败，绝不偷跑蜂窝
            Network boundNet = null;
            if (STATE.lockWifi) {
                if (!wifiUp) {
                    onBeatFailure(beat, "车机Wi-Fi已断联");
                    if (++notifTick % 25 == 0) refreshNotification();
                    continue;
                }
                if (!vpnBypassFallback) {
                    NetLink.Guard g = netGuard;
                    boundNet = g != null ? g.network() : null;
                    if (boundNet == null) {
                        onBeatFailure(beat, "车机Wi-Fi已断联");
                        if (++notifTick % 25 == 0) refreshNotification();
                        continue;
                    }
                }
            }

            dispatchBeat(beat, boundNet, PROBE_ALI[slot], PROBE_TX[slot]);

            if (++notifTick % 25 == 0) refreshNotification(); // 每 5 秒刷新一次通知
        }
    }

    /** 并行向阿里 + 腾讯 DoH 443 发起 TCP 短连接，任一连上即刻回调成功，双双失败才判该拍失败 */
    private void dispatchBeat(final Beat beat, final Network boundNet,
                              final String host0, final String host1) {
        final ExecutorService pool = probePool;
        if (pool == null || pool.isShutdown()) return;
        final String[] hosts = {host0, host1};
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            final String ip = hosts[i];
            try {
                pool.submit(() -> {
                    if (stopFlag || beat.settled.get()) return;
                    long t0 = System.nanoTime();
                    Socket s = null;
                    try {
                        s = new Socket();
                        if (boundNet != null && !vpnBypassFallback) {
                            try {
                                boundNet.bindSocket(s);
                            } catch (Throwable bindErr) {
                                String bm = bindErr.getMessage();
                                if (bm != null && (bm.contains("EPERM")
                                        || bm.toLowerCase(Locale.US).contains("permission"))) {
                                    // 运行中被 VPN 拦截 bindSocket(wlan0)：立即解绑进程网络并降级直连
                                    vpnBypassFallback = true;
                                    NetLink.unbind(SwitchTrack.this);
                                    STATE.netBound = false;
                                    try { s.close(); } catch (Throwable ignore) {}
                                    s = new Socket();
                                } else {
                                    throw bindErr;
                                }
                            }
                        }
                        try { s.setSoLinger(true, 0); } catch (Throwable ignore) {}
                        s.connect(new InetSocketAddress(ip, PROBE_PORT), PROBE_TIMEOUT_MS);
                        double rttMs = (System.nanoTime() - t0) / 1e6;
                        long ackEl = SystemClock.elapsedRealtime();
                        long ackWall = System.currentTimeMillis();
                        if (!stopFlag && beat.settled.compareAndSet(false, true)) {
                            onBeatSuccess(beat, ip + ":" + PROBE_PORT, rttMs, ackEl, ackWall);
                        }
                    } catch (Throwable t) {
                        beat.errs[idx] = ip + " " + shortErr(t);
                        if (!stopFlag && beat.finished.incrementAndGet() >= 2
                                && beat.settled.compareAndSet(false, true)) {
                            String e0 = beat.errs[0] == null ? "" : beat.errs[0];
                            String e1 = beat.errs[1] == null ? "" : beat.errs[1];
                            String summary = e0.isEmpty() ? e1 : (e1.isEmpty() ? e0 : (e0 + " / " + e1));
                            onBeatFailure(beat, summary);
                        }
                    } finally {
                        if (s != null) {
                            try { s.close(); } catch (Throwable ignore) {}
                        }
                    }
                });
            } catch (Throwable ignore) {
            }
        }
    }

    private void onBeatSuccess(Beat beat, String target, double rttMs, long ackElapsed, long ackWall) {
        Event recovered = null;
        synchronized (stateLock) {
            if (stopFlag) return;
            STATE.hasSample = true;
            STATE.totalProbes++;
            STATE.lastRttMs = rttMs;
            STATE.lastProbeInfo = target + " · " + Math.round(rttMs) + "ms";
            STATE.lastProbeErr = "";

            if (beat.sentElapsed > lastOkSentElapsed) {
                lastOkSentElapsed = beat.sentElapsed;
                lastOkWall = beat.sentWall;
            }
            consecFail = 0;

            if (inOutage) {
                inOutage = false;
                STATE.online = true;
                STATE.currentDownElapsed = 0;

                if (activeMerge != null) {
                    recovered = activeMerge;
                    recovered.endElapsed = ackElapsed;
                    recovered.endWallMs = ackWall;
                    recovered.outageMs = Math.max(100, ackElapsed - recovered.startElapsed);
                    recovered.rssiAfter = STATE.rssi;
                    recovered.wifiDropped = recovered.wifiDropped || wifiDropped;
                    recovered.recoverRttMs = rttMs;
                    if (recovered.lat.isEmpty() && geo != null) {
                        String[] ll = geo.latLon();
                        recovered.lat = ll[0];
                        recovered.lon = ll[1];
                    }
                    recovered.merged++;
                    activeMerge = null;
                } else {
                    recovered = new Event();
                    synchronized (STATE) {
                        recovered.seq = STATE.events.size() + 1;
                        recovered.lastOkWallMs = candLastOkWall;
                        recovered.startElapsed = candDownElapsed;
                        recovered.startWallMs = candDownWall;
                        recovered.endElapsed = ackElapsed;
                        recovered.endWallMs = ackWall;
                        recovered.outageMs = Math.max(100, ackElapsed - candDownElapsed);
                        recovered.fromIsp = STATE.curIsp;
                        recovered.fromIp = STATE.curIp;
                        recovered.ssid = STATE.ssid;
                        recovered.rssiBefore = candRssi;
                        recovered.rssiAfter = STATE.rssi;
                        recovered.wifiDropped = wifiDropped;
                        recovered.recoverRttMs = rttMs;
                        if (!candLat.isEmpty()) {
                            recovered.lat = candLat;
                            recovered.lon = candLon;
                        } else if (geo != null) {
                            String[] ll = geo.latLon();
                            recovered.lat = ll[0];
                            recovered.lon = ll[1];
                        }
                        STATE.events.add(recovered);
                    }
                }
                lastFinished = recovered;
                wifiDropped = false;
            }
        }

        if (recovered != null) {
            flushCsv();
            refreshNotification();
            scheduleEgressCheck(recovered);
        }
    }

    private void onBeatFailure(Beat beat, String errSummary) {
        boolean enteredOutage = false;
        synchronized (stateLock) {
            if (stopFlag) return;
            // 若已有更晚发出的拍成功回来，说明本拍只是旧包超时，直接丢弃不污染状态
            if (beat.sentElapsed <= lastOkSentElapsed) return;

            STATE.hasSample = true;
            STATE.totalProbes++;
            STATE.lastProbeErr = errSummary == null ? "探测超时" : errSummary;

            if (!beat.wifiUp) wifiDropped = true;
            if (consecFail == 0) {
                candDownElapsed = beat.sentElapsed;
                candDownWall = beat.sentWall;
                candLastOkWall = lastOkWall;
                candRssi = beat.rssi;
                String[] ll = geo != null ? geo.latLon() : new String[]{"", ""};
                candLat = ll[0];
                candLon = ll[1];
                wifiDropped = !beat.wifiUp;
            } else if (beat.sentElapsed < candDownElapsed) {
                // 更早发出的拍因超时比后发出的「无路由」略晚回调，把起点往前修正到真正首拍
                candDownElapsed = beat.sentElapsed;
                candDownWall = beat.sentWall;
                if (inOutage && activeMerge == null && beat.sentElapsed < STATE.currentDownElapsed) {
                    STATE.currentDownElapsed = beat.sentElapsed;
                }
            }
            consecFail++;

            if (!inOutage && consecFail >= FAIL_THRESHOLD) {
                inOutage = true;
                STATE.online = false;
                // 若距离上次恢复不足 1.5s，合并为同一次切网（处理二次拨号抖动）
                if (lastFinished != null && (candDownElapsed - lastFinished.endElapsed) <= MERGE_WINDOW_MS) {
                    activeMerge = lastFinished;
                    STATE.currentDownElapsed = activeMerge.startElapsed;
                } else {
                    activeMerge = null;
                    STATE.currentDownElapsed = candDownElapsed;
                }
                enteredOutage = true;
                egressEpoch.incrementAndGet();
            }
        }
        if (enteredOutage) {
            refreshNotification();
        }
    }

    /** 停止时若正好处于断网中，如实记录一条标记 incomplete=true 的断网（不污染均值统计） */
    private void finalizeIncompleteOutage() {
        boolean changed = false;
        synchronized (stateLock) {
            if (inOutage && STATE.currentDownElapsed > 0) {
                long nowEl = SystemClock.elapsedRealtime();
                long nowWall = System.currentTimeMillis();
                if (activeMerge != null) {
                    activeMerge.endElapsed = nowEl;
                    activeMerge.endWallMs = nowWall;
                    activeMerge.outageMs = Math.max(100, nowEl - activeMerge.startElapsed);
                    activeMerge.toIsp = "(停止时未恢复)";
                    activeMerge.incomplete = true;
                } else {
                    Event ev = new Event();
                    synchronized (STATE) {
                        ev.seq = STATE.events.size() + 1;
                        ev.lastOkWallMs = candLastOkWall;
                        ev.startElapsed = candDownElapsed;
                        ev.startWallMs = candDownWall;
                        ev.endElapsed = nowEl;
                        ev.endWallMs = nowWall;
                        ev.outageMs = Math.max(100, nowEl - candDownElapsed);
                        ev.fromIsp = STATE.curIsp;
                        ev.fromIp = STATE.curIp;
                        ev.toIsp = "(停止时未恢复)";
                        ev.ssid = STATE.ssid;
                        ev.rssiBefore = candRssi;
                        ev.wifiDropped = wifiDropped;
                        ev.incomplete = true;
                        ev.lat = candLat;
                        ev.lon = candLon;
                        STATE.events.add(ev);
                    }
                }
                inOutage = false;
                STATE.online = true;
                STATE.currentDownElapsed = 0;
                changed = true;
            }
        }
        if (changed) flushCsv();
    }

    private static String shortErr(Throwable t) {
        if (t instanceof SocketTimeoutException) return "超时";
        if (t instanceof NoRouteToHostException) return "无路由";
        if (t instanceof ConnectException) return "连接被拒";
        if (t instanceof SocketException) {
            String m = t.getMessage();
            if (m != null) {
                String lo = m.toLowerCase(Locale.US);
                if (lo.contains("unreachable") || lo.contains("enetunreach")) return "网络不可达";
                if (lo.contains("eperm") || lo.contains("permission")) return "权限受阻";
                if (lo.contains("reset")) return "连接重置";
            }
            return "Socket异常";
        }
        return t.getClass().getSimpleName();
    }

    private Network egressNetwork() {
        if (!STATE.lockWifi || vpnBypassFallback) return null;
        NetLink.Guard g = netGuard;
        return g != null ? g.network() : null;
    }

    /**
     * 恢复后立即（150ms）多源并发反查公网出口 IP 与运营商；
     * 若因新切链路 DNS/NAT 尚未完全收敛导致首查未拿到运营商，自动在 +700ms、+1800ms 重试；
     * 若期间进入新一轮断网（egressEpoch 递增），旧查询立即让路不覆盖新状态。
     */
    private void scheduleEgressCheck(final Event ev) {
        final ExecutorService ep = egressPool;
        if (ep == null || ep.isShutdown()) return;
        final int epoch = egressEpoch.incrementAndGet();
        ep.submit(() -> {
            final long[] delays = {150L, 700L, 1800L};
            for (int i = 0; i < delays.length; i++) {
                try { Thread.sleep(delays[i]); } catch (InterruptedException ignore) { return; }
                if (stopFlag || egressEpoch.get() != epoch) return;
                NetInfo.Egress eg = NetInfo.probeEgress(egressNetwork());
                if (egressEpoch.get() != epoch) return;
                boolean updated = false;
                if (!eg.ip.isEmpty()) {
                    ev.toIp = eg.ip;
                    ev.ipChanged = !ev.fromIp.isEmpty() && !ev.fromIp.equals(eg.ip);
                    STATE.curIp = eg.ip;
                    updated = true;
                }
                if (!eg.isp.isEmpty()) {
                    ev.toIsp = eg.isp;
                    STATE.curIsp = eg.isp;
                    updated = true;
                }
                if (updated) flushCsv();
                if (!ev.toIsp.isEmpty()) return;
            }
        });
    }

    // ---------------- CSV 落盘 ----------------

    private static final String CSV_HEADER =
            "seq;tag;last_ok_utc;start_utc;end_utc;outage_ms;outage_sec;from_isp;to_isp;"
                    + "from_ip;to_ip;ip_changed;ssid;rssi_before;rssi_after;wifi_dropped;merged;incomplete;probe_rtt_ms;lat;lon";

    private synchronized void flushCsv() {
        if (csvFile == null) return;
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        List<Event> list = STATE.snapshotEvents();
        File tmp = new File(csvFile.getParentFile(), csvFile.getName() + ".tmp");
        try (BufferedWriter w = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(tmp, false), "UTF-8"))) {
            w.write(CSV_HEADER);
            w.newLine();
            for (Event e : list) {
                StringBuilder sb = new StringBuilder(180);
                sb.append(e.seq).append(';')
                        .append(clean(STATE.tag)).append(';')
                        .append(e.lastOkWallMs > 0 ? iso.format(new Date(e.lastOkWallMs)) : "").append(';')
                        .append(iso.format(new Date(e.startWallMs))).append(';')
                        .append(iso.format(new Date(e.endWallMs))).append(';')
                        .append(e.outageMs).append(';')
                        .append(String.format(Locale.US, "%.2f", e.outageMs / 1000.0)).append(';')
                        .append(clean(e.fromIsp)).append(';')
                        .append(clean(e.toIsp)).append(';')
                        .append(clean(e.fromIp)).append(';')
                        .append(clean(e.toIp)).append(';')
                        .append(e.ipChanged ? "1" : "0").append(';')
                        .append(clean(e.ssid)).append(';')
                        .append(clean(e.rssiBefore)).append(';')
                        .append(clean(e.rssiAfter)).append(';')
                        .append(e.wifiDropped ? "1" : "0").append(';')
                        .append(e.merged).append(';')
                        .append(e.incomplete ? "1" : "0").append(';')
                        .append(Double.isNaN(e.recoverRttMs) ? "" : String.format(Locale.US, "%.1f", e.recoverRttMs)).append(';')
                        .append(clean(e.lat)).append(';')
                        .append(clean(e.lon));
                w.write(sb.toString());
                w.newLine();
            }
            w.flush();
            if (!tmp.renameTo(csvFile)) {
                try (BufferedWriter w2 = new BufferedWriter(
                        new OutputStreamWriter(new FileOutputStream(csvFile, false), "UTF-8"))) {
                    w2.write(CSV_HEADER);
                    w2.newLine();
                }
            }
        } catch (Throwable ignore) {
            tmp.delete();
        }
    }

    private static String clean(String v) {
        if (v == null) return "";
        return v.replace(';', ',').replace('\n', ' ').replace('\r', ' ');
    }

    /** 生成可直接复制到群里的汇总文本报告 */
    public static String buildReportText() {
        List<Event> list = STATE.snapshotEvents();
        Stats st = STATE.stats();
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss.S", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("C-Link 车机切运营商断网测试报告\n");
        if (!STATE.tag.isEmpty()) sb.append("场景：").append(STATE.tag).append('\n');
        if (!STATE.ssid.isEmpty()) sb.append("热点：").append(STATE.ssid).append('\n');
        sb.append("有效断网恢复次数：").append(st.count);
        if (st.incompleteCount > 0) sb.append("（另有 ").append(st.incompleteCount).append(" 次停止时未恢复）");
        sb.append('\n');
        if (st.count > 0) {
            sb.append(String.format(Locale.US, "平均 %.2fs ｜ 最短 %.2fs ｜ 最长 %.2fs ｜ P95 %.2fs\n",
                    st.avgMs / 1000.0, st.minMs / 1000.0, st.maxMs / 1000.0, st.p95Ms / 1000.0));
        }
        List<DirStat> dirs = STATE.directionStats();
        if (!dirs.isEmpty()) {
            sb.append("【按切换方向分组（最慢排前）】\n");
            for (DirStat d : dirs) {
                sb.append(String.format(Locale.US, "  %s：%d次 ｜ 均值 %.2fs ｜ 最短 %.2fs ｜ 最长 %.2fs\n",
                        d.label, d.count, d.avgMs / 1000.0, d.minMs / 1000.0, d.maxMs / 1000.0));
            }
        }
        sb.append("------------------------------\n");
        for (Event e : list) {
            String isp = (!e.fromIsp.isEmpty() || !e.toIsp.isEmpty())
                    ? ((e.fromIsp.isEmpty() ? "?" : e.fromIsp) + " -> " + (e.toIsp.isEmpty() ? "?" : e.toIsp))
                    : "运营商未识别";
            sb.append(String.format(Locale.US, "#%d  %.2fs  [%s ~ %s]  %s%s%s%s\n",
                    e.seq, e.outageMs / 1000.0,
                    tf.format(new Date(e.startWallMs)), tf.format(new Date(e.endWallMs)),
                    isp,
                    e.ipChanged ? " (IP已变)" : "",
                    e.wifiDropped ? " [车机WiFi曾掉线]" : "",
                    (!e.lat.isEmpty() && !e.lon.isEmpty()) ? (" @" + e.lat + "," + e.lon) : ""));
        }
        return sb.toString();
    }

    // ---------------- 锁与通知 ----------------

    private void acquireWake() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netdiag:switch");
            wake.setReferenceCounted(false);
            wake.acquire(12 * 60 * 60 * 1000L);
            STATE.wakeHeld = wake.isHeld();
        } catch (Throwable ignore) {
            STATE.wakeHeld = false;
        }
    }

    private void releaseWake() {
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Throwable ignore) {}
        wake = null;
        STATE.wakeHeld = false;
    }

    private void acquireWifiLock() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return;
            int t = Build.VERSION.SDK_INT >= 29
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(t, "netdiag:switchwifi");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
            STATE.wifiLockHeld = wifiLock.isHeld();
        } catch (Throwable ignore) {
            STATE.wifiLockHeld = false;
        }
    }

    private void releaseWifiLock() {
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Throwable ignore) {}
        wifiLock = null;
        STATE.wifiLockHeld = false;
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 10, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, SwitchTrack.class).setAction(ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(this, 11, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Stats st = STATE.stats();
        String title = STATE.online
                ? ("切网监测中 · 已捕获 " + st.count + " 次")
                : String.format(Locale.US, "外网中断中 · %.1fs", STATE.currentOutageMs() / 1000.0);
        String text = (STATE.ssid.isEmpty() ? "车机 Wi-Fi" : STATE.ssid)
                + (STATE.curIsp.isEmpty() ? "" : " · " + STATE.curIsp)
                + (st.count > 0 ? String.format(Locale.US, " · 均值 %.1fs", st.avgMs / 1000.0) : "");

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(pi)
                .setOngoing(true);
        if (Build.VERSION.SDK_INT >= 23) {
            android.graphics.drawable.Icon ic =
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel);
            b.addAction(new Notification.Action.Builder(ic, "停止", ps).build());
        }
        return b.build();
    }

    private void refreshNotification() {
        if (nm == null || !STATE.running) return;
        try { nm.notify(NOTIF_ID, buildNotification()); } catch (Throwable ignore) {}
    }

    private void stopForegroundQuietly() {
        try { stopForeground(true); } catch (Throwable ignore) {}
    }

    @Override
    public void onDestroy() {
        stopFlag = true;
        STATE.running = false;
        if (geo != null) {
            try { geo.stop(); } catch (Throwable ignore) {}
            geo = null;
        }
        if (netGuard != null) {
            try { netGuard.stop(); } catch (Throwable ignore) {}
            netGuard = null;
        }
        releaseWifiLock();
        releaseWake();
        finalizeIncompleteOutage();
        flushCsv();
        super.onDestroy();
    }
}
