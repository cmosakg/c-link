package com.cmos.netdiag.route;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.Ping;
import com.cmos.netdiag.core.PortScan;

import java.io.File;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 路测前台服务（防中断 + 防 Wi-Fi 断联加固版）。
 *
 * 保护机制：
 * 1. 立即进前台（location 优先，失败自动降级 dataSync），并配置 stopWithTask=false；
 * 2. CPU PARTIAL_WAKE_LOCK + 车机模式 WifiLock（LOW_LATENCY / HIGH_PERF），息屏不睡；
 * 3. NetLink.Guard 持续持有 requestNetwork 回调：
 *    - 车机模式显式声明不需要外网校验，防止 Android 把无外网车机热点踢断；
 *    - 蜂窝模式在隧道/切换断网后自动重新绑定蜂窝接口；
 * 4. 会话持久化 + START_STICKY 断点续采：进程被杀重启后自动续写同一个 CSV；
 * 5. 30 秒守护看门狗：续持锁、检查采样线程存活、车机 Wi-Fi 断联温和重连与网关保活心跳；
 * 6. 异步秒停：interrupt 工作线程 + 强杀运行中的 iperf3，不再卡主线程导致 ANR。
 */
public final class RouteTrack extends Service {

    public static final String ACTION_START = "com.cmos.netdiag.route.START";
    public static final String ACTION_STOP = "com.cmos.netdiag.route.STOP";
    public static final String ACTION_MARK = "com.cmos.netdiag.route.MARK";
    public static final String ACTION_PULSE = "com.cmos.netdiag.route.PULSE";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_NOTE = "note";
    public static final String MODE_CELL = "CELL";
    public static final String MODE_CAR = "CAR";

    private static final String CHANNEL = "route";
    private static final String SESSION_SP = "route_active_session";
    private static final int NOTIF_ID = 2001;
    private static final int PULSE_REQ_CODE = 2009;
    private static final int MAX_TIMELINE = 900;
    private static final long WATCHDOG_MS = 30_000L;
    private static final long PULSE_MS = 45_000L;

    /** 未授权时的试跑上限（秒）；0 表示不限 */
    private volatile int trialLimitSec = 0;

    // ---- 供 UI 轮询的实时状态 ----
    public static final class State {
        public volatile boolean running;
        public volatile int rows;
        public volatile long startedAtElapsed;
        public volatile long lastRowAtElapsed;
        public volatile String mode = MODE_CELL;
        public volatile String netType = "";
        public volatile String tech = "";
        public volatile String reg = "";
        public volatile String ssid = "";
        public volatile String gw = "";
        public volatile String rsrp = "";
        public volatile String rssi = "";
        public volatile String level = "";
        public volatile String ping = "";
        public volatile String extPing = "";
        public volatile boolean extDown;
        public volatile int extFailStreak;
        public volatile int outageAlerts;
        public volatile String speed = "";
        public volatile String lastEvent = "";
        public volatile String file = "";
        public volatile String hint = "";
        public volatile String timeline = "";
        // 最近一次停采后的自动异常总结
        public volatile RouteAnalyzer.Summary lastSummary;
        public volatile int summarySeq;
        // 保护机制实时遥测
        public volatile boolean wakeHeld;
        public volatile boolean wifiLockHeld;
        public volatile boolean netBound;
        public volatile int wifiDrops;
        public volatile int restarts;
        public volatile int stallCount;
        public volatile long lastStallSec;
        public volatile int pulses;
        // 最近 60 拍信号强度 (dBm) 与事件字符，供实时波形图绘制
        public final int[] sigHist = new int[60];
        public final char[] evHist = new char[60];
        public volatile int histCount;
        public volatile int histSeq;
        public final Deque<String> log = new ArrayDeque<>();

        public long seconds() {
            if (!running || startedAtElapsed == 0) return 0;
            return Math.max(0, (SystemClock.elapsedRealtime() - startedAtElapsed) / 1000);
        }
    }

    public static final State STATE = new State();

    private volatile boolean stopFlag;
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private Thread sampler, pinger, speeder;
    private RouteConfig cfg;
    private RouteLog log;
    private CellSensor cell;
    private WifiSensor wifi;
    private GeoSensor geo;
    private Iperf iperf;
    private NetLink.Guard netGuard;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifiLock;
    private String mode = MODE_CELL;
    private NotificationManager nm;
    private final StringBuilder timeline = new StringBuilder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean sawBoundOnce;
    private volatile long lastKeepaliveMs;
    private volatile long lastAlertAtMs;
    private volatile boolean wasWifiDown;
    private volatile boolean wasCellDown;

    // 上一帧用于事件检测（对齐原路测 App 的 RadioChangeDetector）
    private final RadioDelta radio = new RadioDelta();

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!STATE.running || stopFlag) return;
            runWatchdogOnce(false);
            main.postDelayed(this, WATCHDOG_MS);
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createChannel();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26 || nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "路测采集",
                NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setDescription("蜂窝/车机路测的持续采集状态与防中断保活");
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            // 系统因内存压力杀进程后按 START_STICKY 拉起：自动从持久化状态断点续采
            if (!STATE.running && hasPersistedSession()) {
                resumePersistedSession();
                return START_STICKY;
            }
            return STATE.running ? START_STICKY : START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_NOT_STICKY;
        }
        if (ACTION_MARK.equals(action)) {
            mark(intent.getStringExtra(EXTRA_NOTE));
            return START_STICKY;
        }
        if (ACTION_PULSE.equals(action)) {
            if (!STATE.running || stopFlag) {
                cancelDozePulse();
                return START_NOT_STICKY;
            }
            STATE.pulses++;
            scheduleDozePulse();
            runWatchdogOnce(true);
            return START_STICKY;
        }
        if (ACTION_START.equals(action)) {
            String m = intent.getStringExtra(EXTRA_MODE);
            startSession(m == null ? MODE_CELL : m, null, 0, 0);
            return START_STICKY;
        }
        return STATE.running ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (STATE.running && !stopFlag) {
            note("应用卡片已划掉，前台保活服务继续采集中");
            refreshNotification(true);
        }
        super.onTaskRemoved(rootIntent);
    }

    // ---------------- 会话持久化（断点续采） ----------------

    private boolean hasPersistedSession() {
        try {
            SharedPreferences sp = getSharedPreferences(SESSION_SP, MODE_PRIVATE);
            return sp.getBoolean("active", false);
        } catch (Throwable t) {
            return false;
        }
    }

    private void savePersistedSession(String m, String filePath, long startedWallMs, int restarts) {
        try {
            getSharedPreferences(SESSION_SP, MODE_PRIVATE).edit()
                    .putBoolean("active", true)
                    .putString("mode", m)
                    .putString("file", filePath)
                    .putLong("startedWallMs", startedWallMs)
                    .putInt("restarts", restarts)
                    .apply();
        } catch (Throwable ignore) {
        }
    }

    private void clearPersistedSession() {
        try {
            getSharedPreferences(SESSION_SP, MODE_PRIVATE).edit().clear().apply();
        } catch (Throwable ignore) {
        }
    }

    private void resumePersistedSession() {
        SharedPreferences sp = getSharedPreferences(SESSION_SP, MODE_PRIVATE);
        String m = sp.getString("mode", MODE_CELL);
        String path = sp.getString("file", "");
        long startedWall = sp.getLong("startedWallMs", System.currentTimeMillis());
        int restarts = sp.getInt("restarts", 0) + 1;
        File existing = path != null && path.length() > 0 ? new File(path) : null;
        startSession(m, existing, startedWall, restarts);
    }

    // ---------------- 会话控制 ----------------

    private void startSession(String m, File resumeFile, long resumeStartedWallMs, int restartCount) {
        if (STATE.running) {
            note("已在采集中，忽略重复启动");
            return;
        }
        stopping.set(false);
        mode = MODE_CAR.equals(m) ? MODE_CAR : MODE_CELL;
        STATE.mode = mode;

        // 第一时间进前台，避免 Android 14+ 因初始化耗时触发 ForegroundServiceDidNotStartInTimeException
        enterForeground();

        cfg = RouteConfig.load(this);
        cfg.carMode = MODE_CAR.equals(mode);
        cfg.save(this);

        // 未授权只能试跑：时间到自动停，数据也不会上传
        trialLimitSec = com.cmos.netdiag.core.License.local(this).active
                ? 0 : com.cmos.netdiag.core.License.TRIAL_SECONDS;

        log = new RouteLog(this);
        File f = (resumeFile != null && resumeFile.exists())
                ? log.openExisting(resumeFile, mode)
                : log.open(mode);
        if (f == null) {
            note("无法创建日志文件，采集未启动");
            clearPersistedSession();
            stopForegroundQuietly();
            stopSelf();
            return;
        }

        cell = new CellSensor(this);
        wifi = new WifiSensor(this);
        geo = new GeoSensor(this);
        iperf = new Iperf(this);

        STATE.running = true;
        if (resumeFile == null) {
            STATE.rows = 0;
            STATE.wifiDrops = 0;
            STATE.stallCount = 0;
            STATE.lastStallSec = 0;
            STATE.pulses = 0;
            STATE.lastEvent = "";
            STATE.ping = "";
            STATE.extPing = "";
            STATE.extDown = false;
            STATE.extFailStreak = 0;
            STATE.outageAlerts = 0;
            STATE.speed = "";
            STATE.timeline = "";
            synchronized (timeline) {
                timeline.setLength(0);
                STATE.histCount = 0;
                STATE.histSeq++;
            }
            synchronized (STATE.log) {
                STATE.log.clear();
            }
        }
        STATE.restarts = restartCount;
        long elapsedOffset = (resumeFile != null && resumeStartedWallMs > 0)
                ? Math.max(0, System.currentTimeMillis() - resumeStartedWallMs) : 0;
        STATE.startedAtElapsed = SystemClock.elapsedRealtime() - elapsedOffset;
        STATE.lastRowAtElapsed = SystemClock.elapsedRealtime();
        STATE.file = f.getAbsolutePath();
        STATE.wakeHeld = false;
        STATE.wifiLockHeld = false;
        STATE.netBound = false;
        sawBoundOnce = false;
        lastKeepaliveMs = SystemClock.elapsedRealtime();
        lastAlertAtMs = 0;
        wasWifiDown = false;
        wasCellDown = false;
        radio.reset();

        // 1. CPU 唤醒锁 + 车机 Wi-Fi 锁
        acquireWake();
        if (MODE_CAR.equals(mode)) {
            acquireWifiLock();
        }

        // 2. 持续链路守护（requestNetwork + 自动重绑）
        startNetworkGuard();

        if (NetLink.vpnActive(this)) {
            note("⚠️ 检测到 VPN：出口被隧道接管，路测数据会被带偏，建议先关闭");
        }

        // 3. 实时无线事件回调 + 定位
        if (MODE_CELL.equals(mode)) {
            cell.start(this, this::onRadio);
        }
        geo.start();
        STATE.hint = geo.hint();

        long wallStart = resumeFile != null && resumeStartedWallMs > 0
                ? resumeStartedWallMs : System.currentTimeMillis();
        savePersistedSession(mode, f.getAbsolutePath(), wallStart, restartCount);

        if (resumeFile != null) {
            note("⚡ 系统重启后自动断点续采（第 " + restartCount + " 次）｜继续写入 " + f.getName());
            RouteSample rs = snapshot();
            rs.addEvent("SERVICE_RESTARTED");
            write(rs);
        } else {
            note("开始采集｜" + (MODE_CAR.equals(mode) ? "车机 WiFi" : "手机蜂窝") + "｜" + cfg.summary());
            note("数据文件：" + f.getName());
        }

        if (trialLimitSec > 0) {
            note("⚠️ 未授权：本次最多试跑 " + (trialLimitSec / 60) + " 分钟，数据不会上传");
        }
        if (STATE.hint != null && STATE.hint.length() > 0) note("⚠️ " + STATE.hint);
        if (cfg.willSpeedTest() && !iperf.available()) {
            note("⚠️ " + iperf.unavailableReason() + "（测速已跳过）");
        }
        if (cfg.pingTargets.isEmpty() && !MODE_CAR.equals(mode)) {
            note("⚠️ 未配置 ICMP 目标：只采信号与位置");
        }

        stopFlag = false;
        sampler = new Thread(this::samplerLoop, "route-sample");
        pinger = new Thread(this::pingLoop, "route-ping");
        speeder = new Thread(this::speedLoop, "route-speed");
        sampler.start();
        pinger.start();
        speeder.start();

        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, WATCHDOG_MS);
        scheduleDozePulse();
        refreshNotification(true);

        // 补传上次没传成功的历史文件。延后 20 秒，别让上传把启动首帧和首轮探测挤掉。
        final Context app = getApplicationContext();
        final String current = f.getAbsolutePath();
        main.postDelayed(() -> RouteSync.syncAsync(app, current, null), 20_000L);
    }

    private void enterForeground() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                return;
            } catch (SecurityException se) {
                // 后台重启且无「始终允许」定位时，退回 dataSync 类型保活，不崩
                try {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                    note("⚠️ 缺后台定位权限，前台服务已降级为数据保活模式");
                    return;
                } catch (Throwable ignore) {
                }
            } catch (Throwable ignore) {
            }
        }
        try {
            startForeground(NOTIF_ID, n);
        } catch (Throwable t) {
            note("⚠️ 前台服务启动受限：" + t.getClass().getSimpleName());
        }
    }

    private void startNetworkGuard() {
        final boolean isCar = MODE_CAR.equals(mode);
        netGuard = new NetLink.Guard(this, isCar, new NetLink.Guard.Listener() {
            @Override
            public void onBound(String label) {
                boolean recover = sawBoundOnce;
                sawBoundOnce = true;
                STATE.netBound = true;
                if (recover) {
                    note("✓ " + label + "链路已恢复并重新绑定");
                    if (STATE.running && !stopFlag) {
                        RouteSample s = snapshot();
                        s.addEvent(isCar ? "WIFI_RECOVERED" : "CELL_RECOVERED");
                        write(s);
                    }
                } else {
                    note("✓ 已锁定 " + label + " 链路（防系统自动切网/断联）");
                }
            }

            @Override
            public void onLost(String label) {
                STATE.netBound = false;
                if (isCar) STATE.wifiDrops++;
                note("⚠️ " + label + " 链路断开，正在监控恢复…");
                if (STATE.running && !stopFlag) {
                    RouteSample s = snapshot();
                    s.addEvent(isCar ? "WIFI_LOST" : "CELL_LOST");
                    write(s);
                    if (isCar) {
                        wasWifiDown = true;
                        triggerOutageAlert("车机 Wi-Fi 断联", "AUTO_OUTAGE:WIFI_LOST");
                    } else {
                        wasCellDown = true;
                        triggerOutageAlert("蜂窝链路断开", "AUTO_OUTAGE:CELL_LOST");
                    }
                    if (isCar && wifi != null && wifi.reconnectIfNeeded()) {
                        note("↻ 已触发车机 Wi-Fi 自动重连");
                    }
                }
            }
        });
        boolean ok = netGuard.start();
        STATE.netBound = netGuard.isBound();
        if (!ok) {
            note("⚠️ 未找到可用的" + (isCar ? " Wi-Fi " : "蜂窝") + "链路，将持续等待自动绑定");
        }
    }

    private void runWatchdogOnce(boolean fromPulse) {
        if (!STATE.running || stopFlag) return;
        // 1. 检查 CPU 唤醒锁
        if (wake == null || !wake.isHeld()) {
            acquireWake();
            if (STATE.wakeHeld) note("✓ 看门狗：已续持 CPU 唤醒锁");
        }
        // 2. 车机模式检查 Wi-Fi 锁与连接
        if (MODE_CAR.equals(mode)) {
            if (wifiLock == null || !wifiLock.isHeld()) {
                acquireWifiLock();
                if (STATE.wifiLockHeld) note("✓ 看门狗：已续持 Wi-Fi 高性能锁");
            }
            if (wifi != null && !wifi.isConnected()) {
                if (wifi.reconnectIfNeeded()) {
                    note("↻ 看门狗：检测到 Wi-Fi 断联，已尝试自动重连");
                }
            }
        }
        // 3. 检测采样断档（>15s 且超过 3 倍采样周期）：说明被国产 ROM 冻结/Doze 挂起
        long sampleGapLimit = Math.max(15L, (cfg != null ? cfg.sampleSec : 1) * 3L);
        long staleSec = STATE.lastRowAtElapsed > 0
                ? Math.max(0L, (SystemClock.elapsedRealtime() - STATE.lastRowAtElapsed) / 1000L) : 0L;
        Thread s = sampler;
        boolean needRestartSampler = (s == null || !s.isAlive());
        if (staleSec > sampleGapLimit) {
            STATE.stallCount++;
            STATE.lastStallSec = staleSec;
            note("⚠️ " + (fromPulse ? "Doze唤醒" : "看门狗") + "：检测到采样断档 " + staleSec
                    + "s，已续锁并触发自恢复（第 " + STATE.stallCount + " 次）");
            if (s != null && s.isAlive()) {
                try { s.interrupt(); } catch (Throwable ignore) {}
            }
            needRestartSampler = true;
            try {
                RouteSample rec = snapshot();
                rec.addEvent("STALL_RECOVERED:" + staleSec + "s");
                write(rec);
            } catch (Throwable ignore) {
            }
        }
        if (needRestartSampler) {
            note("⚠️ 看门狗：采样线程中断，正在自动重启");
            sampler = new Thread(this::samplerLoop, "route-sample");
            sampler.start();
        }
        // 4. 刷新通知栏实时状态
        refreshNotification(true);
    }

    /** AlarmManager Doze 唤醒心跳：息屏进 Doze 时每 45 秒唤醒服务检查采样线程与锁状态 */
    private PendingIntent pulsePendingIntent() {
        Intent i = new Intent(this, RouteTrack.class).setAction(ACTION_PULSE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        if (Build.VERSION.SDK_INT >= 26) {
            return PendingIntent.getForegroundService(this, PULSE_REQ_CODE, i, flags);
        }
        return PendingIntent.getService(this, PULSE_REQ_CODE, i, flags);
    }

    private void scheduleDozePulse() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            long triggerAt = SystemClock.elapsedRealtime() + PULSE_MS;
            PendingIntent pi = pulsePendingIntent();
            if (Build.VERSION.SDK_INT >= 31) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
                }
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            }
        } catch (Throwable ignore) {
        }
    }

    private void cancelDozePulse() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(pulsePendingIntent());
        } catch (Throwable ignore) {
        }
    }

    private void stopSession() {
        if (!STATE.running) {
            clearPersistedSession();
            stopForegroundQuietly();
            stopSelf();
            return;
        }
        if (!stopping.compareAndSet(false, true)) return;

        stopFlag = true;
        STATE.running = false;
        main.removeCallbacks(watchdog);
        cancelDozePulse();
        clearPersistedSession();

        // 立刻打断正在睡眠或测速的工作线程，不阻塞主线程避免 ANR
        final Thread tSample = sampler;
        final Thread tPing = pinger;
        final Thread tSpeed = speeder;
        final Iperf ip = iperf;
        final CellSensor c = cell;
        final GeoSensor g = geo;
        final RouteLog rl = log;
        final NetLink.Guard ng = netGuard;
        sampler = pinger = speeder = null;
        netGuard = null;

        if (ip != null) ip.abort();
        if (tSample != null) tSample.interrupt();
        if (tPing != null) tPing.interrupt();
        if (tSpeed != null) tSpeed.interrupt();

        new Thread(() -> {
            joinQuietly(tSample, 1500);
            joinQuietly(tPing, 1500);
            joinQuietly(tSpeed, 1500);

            try { if (c != null) c.stop(); } catch (Throwable ignore) {}
            try { if (g != null) g.stop(); } catch (Throwable ignore) {}

            int rows = 0;
            File finishedFile = null;
            try {
                if (rl != null) {
                    rows = rl.rows();
                    finishedFile = rl.file();
                    rl.flush();
                    rl.close();
                }
            } catch (Throwable ignore) {}

            try { if (ng != null) ng.stop(); } catch (Throwable ignore) {}
            NetLink.unbind(RouteTrack.this);
            STATE.netBound = false;
            releaseWifiLock();
            releaseWake();

            // 采集结束后立刻离线汇总异常，方便测试员第一时间判断是否需要深入分析
            if (finishedFile != null && finishedFile.exists()) {
                try {
                    RouteAnalyzer.Summary sum = RouteAnalyzer.analyze(finishedFile);
                    STATE.lastSummary = sum;
                    STATE.summarySeq++;
                    note("异常自检：" + sum.verdictTitle + "（严重 " + sum.severeCount
                            + " / 关注 " + sum.warnCount + "）");
                    CloudSyncProviders.pushWebhookAsync(RouteConfig.load(getApplicationContext()),
                            "C-Link 路测报告 · " + sum.verdictTitle, sum.toPlainText());
                } catch (Throwable ignore) {
                }
            }

            note("采集结束，共写 " + rows + " 行");
            // 文件已 close、大小固定，这时整份传上去最稳；失败就留着下次补传
            RouteSync.syncAsync(getApplicationContext(), null, null);

            main.post(() -> {
                stopping.set(false);
                stopForegroundQuietly();
                stopSelf();
            });
        }, "route-stop").start();
    }

    private void stopForegroundQuietly() {
        try {
            stopForeground(true);
        } catch (Throwable ignore) {
        }
    }

    private static void joinQuietly(Thread t, long ms) {
        if (t == null) return;
        try {
            t.join(ms);
        } catch (InterruptedException ignore) {
        }
    }

    @Override
    public void onDestroy() {
        stopFlag = true;
        main.removeCallbacks(watchdog);
        cancelDozePulse();
        if (iperf != null) iperf.abort();
        if (netGuard != null) {
            try { netGuard.stop(); } catch (Throwable ignore) {}
            netGuard = null;
        }
        releaseWifiLock();
        releaseWake();
        // 注意：若未走 stopSession()（被系统强杀），不清理 persistedSession，以便下次 START_STICKY 断点续采
        STATE.running = false;
        STATE.netBound = false;
        try {
            if (log != null) log.close();
        } catch (Throwable ignore) {
        }
        super.onDestroy();
    }

    // ---------------- 三条循环 ----------------

    /** 采样：每 sampleSec 一行 */
    private void samplerLoop() {
        RouteTicker tk = new RouteTicker(Math.max(1, cfg.sampleSec) * 1000L,
                SystemClock::elapsedRealtime);
        while (!stopFlag) {
            long wait = tk.nextWaitMs();
            if (wait > 0 && sleep(wait)) break;
            if (stopFlag) break;
            if (trialLimitSec > 0
                    && SystemClock.elapsedRealtime() - STATE.startedAtElapsed
                    > trialLimitSec * 1000L) {
                note("试跑时间到（未授权），采集已停止");
                main.post(this::stopSession);
                return;
            }
            try {
                RouteSample s = snapshot();
                // 周期采样带事件（不带制式后缀，跟原版 sampleOnce 一致）
                String tag = radio.diff(s.netType, s.svcReg, s.dataState,
                        cellKey(s), freqKey(s)).tag(s, false);
                if (tag.length() > 0) s.addEvent(tag);
                write(s);

                // 车机 Wi-Fi 保护：若断联立即尝试温和重连；若关闭了高频 Ping，每 15 秒轻保活防 AP 踢闲置
                if (MODE_CAR.equals(mode)) {
                    boolean wifiDownNow = s.event != null && s.event.contains("NO_WIFI");
                    if (wifiDownNow) {
                        if (!wasWifiDown) {
                            wasWifiDown = true;
                            triggerOutageAlert("车机 Wi-Fi 断联", "AUTO_OUTAGE:NO_WIFI");
                        }
                        if (wifi != null && wifi.reconnectIfNeeded()) {
                            note("↻ 检测到车机 Wi-Fi 断联，已尝试重连");
                        }
                    } else {
                        wasWifiDown = false;
                        if (!cfg.pingEnabled || cfg.pingSec > 15) {
                            long now = SystemClock.elapsedRealtime();
                            if (now - lastKeepaliveMs >= 15_000L) {
                                lastKeepaliveMs = now;
                                nudgeGateway(wifi != null ? wifi.gateway() : "");
                            }
                        }
                    }
                } else {
                    boolean cellDownNow = (s.svcReg != null && !s.svcReg.isEmpty() && !"IN_SERVICE".equals(s.svcReg))
                            || "DISCONNECTED".equals(s.dataState);
                    if (cellDownNow && !wasCellDown) {
                        wasCellDown = true;
                        triggerOutageAlert("蜂窝无服务/断数据", "AUTO_OUTAGE:CELL_DOWN");
                    } else if (!cellDownNow) {
                        wasCellDown = false;
                    }
                }
            } catch (Throwable ignore) {
            }
        }
    }

    /** 极轻量级车机网关保活包（不产生事件行），防止车机热点因无流量踢掉客户端 */
    private void nudgeGateway(String gw) {
        if (gw == null || gw.length() == 0) return;
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setSoTimeout(300);
            byte[] b = new byte[]{0};
            ds.send(new DatagramPacket(b, b.length, InetAddress.getByName(gw), 53));
        } catch (Throwable ignore) {
        }
    }

    /** ICMP：每 pingSec 一轮，写一行带 PING 事件的数据 */
    private void pingLoop() {
        if (!cfg.pingEnabled) return;
        RouteTicker tk = new RouteTicker(Math.max(2, cfg.pingSec) * 1000L,
                SystemClock::elapsedRealtime);
        while (!stopFlag) {
            long wait = tk.nextWaitMs();
            if (wait > 0 && sleep(wait)) break;
            if (stopFlag) break;
            try {
                pingRound();
            } catch (Throwable ignore) {
            }
        }
    }

    /** 测速：每 speedSec 一轮，首轮压到 60 秒内；整轮失败时 30 秒后自动补测 1 次 */
    private void speedLoop() {
        if (!cfg.willSpeedTest()) return;
        long period = Math.max(30, cfg.speedSec) * 1000L;
        if (sleep(Math.min(period, 60_000L))) return;
        RouteTicker tk = new RouteTicker(period, SystemClock::elapsedRealtime);
        while (!stopFlag) {
            long wait = tk.nextWaitMs();
            if (wait > 0 && sleep(wait)) break;
            if (stopFlag) break;
            try {
                boolean ok = speedRound(false);
                // 整轮失败且距下一轮还有足够余量时，30 秒后自动补测 1 次（应对过隧道/短暂忙）
                if (!ok && !stopFlag && period >= 70_000L) {
                    note("↻ 本轮测速失败，30 秒后自动补测 1 次");
                    STATE.speed = "失败（30s后补测）";
                    if (!sleep(30_000L) && !stopFlag) {
                        speedRound(true);
                    }
                }
            } catch (Throwable ignore) {
            }
        }
    }

    // ---------------- 采集与落盘 ----------------

    private RouteSample snapshot() {
        RouteSample s = new RouteSample();
        s.tag = cfg.caseTag;
        s.mode = mode;
        if (MODE_CAR.equals(mode)) {
            wifi.sample(s);
            s.gwRtt = "";
            s.gwLoss = "";
            STATE.ssid = s.ssid;
            STATE.gw = wifi.gateway();
            STATE.netType = "WIFI";
            STATE.tech = s.svcTech;
            STATE.reg = s.svcReg;
            STATE.rsrp = "";
            STATE.rssi = s.rssi;
            STATE.level = s.level;
        } else {
            cell.sample(s);
            STATE.netType = s.netType;
            STATE.tech = s.svcTech;
            STATE.reg = s.svcReg;
            STATE.rsrp = s.rsrp;
            STATE.rssi = s.rssi;
            STATE.level = s.level;
            STATE.ssid = "";
            STATE.gw = "";
        }
        geo.fill(s);
        s.battery = String.valueOf(battery());
        return s;
    }

    private String cellKey(RouteSample s) {
        return MODE_CAR.equals(mode) ? s.bssid : s.pci;
    }

    private String freqKey(RouteSample s) {
        return MODE_CAR.equals(mode) ? s.channel : s.arfcn;
    }

    private void onRadio(String source) {
        if (stopFlag || !STATE.running) return;
        try {
            RouteSample s = snapshot();
            RadioDelta d = radio.diff(s.netType, s.svcReg, s.dataState,
                    cellKey(s), freqKey(s));
            boolean relevant;
            if ("DISPLAY".equals(source)) {
                relevant = d.techChanged || d.cellChanged;
            } else if ("SVC".equals(source)) {
                relevant = d.techChanged || d.regChanged || d.cellChanged;
            } else {
                relevant = d.dataChanged;
            }
            if (!relevant) return;
            String tag = d.tag(s, true);
            if (tag.length() == 0) return;
            s.addEvent(tag);
            write(s);
            note("事件 " + tag + (source.length() > 0 ? "（源=" + source + "）" : ""));
        } catch (Throwable ignore) {
        }
    }

    private void pingRound() {
        List<String> targets = new ArrayList<>(cfg.pingTargets);
        String gw = MODE_CAR.equals(mode) ? wifi.gateway() : "";
        List<String> primary = new ArrayList<>();
        if (MODE_CAR.equals(mode)) {
            if (gw.length() > 0) {
                primary.add(gw);
                if (!targets.contains(gw)) targets.add(0, gw);
            } else {
                primary.addAll(targets);
            }
        } else {
            primary.addAll(targets);
        }

        StringBuilder detail = new StringBuilder();
        int sent = 0, recv = 0;
        double min = Double.NaN, max = Double.NaN, sum = 0;
        int n = 0;
        // 单独统计公网外网目标（车机模式下排除车机网关，蜂窝模式与 primary 一致）
        int extSent = 0, extRecv = 0, extN = 0;
        double extSum = 0;

        for (String t : targets) {
            if (stopFlag) break;
            Ping.Stats st = Ping.icmp(t, 3, 200, 0, 1, null);
            if (st.recv == 0) {
                Ping.Stats tcp = Ping.tcp(t, 443, 2, 1200, null);
                if (tcp.recv > 0) st = tcp;
            }
            boolean isPrimary = isPrimary(primary, t);
            if (isPrimary) {
                sent += st.sent;
                recv += st.recv;
                if (!Double.isNaN(st.min) && (Double.isNaN(min) || st.min < min)) min = st.min;
                if (!Double.isNaN(st.max) && (Double.isNaN(max) || st.max > max)) max = st.max;
                if (!Double.isNaN(st.avg)) {
                    sum += st.avg;
                    n++;
                }
            }
            boolean isExtTarget = !MODE_CAR.equals(mode) || gw.isEmpty() || !gw.equals(t);
            if (isExtTarget) {
                extSent += st.sent;
                extRecv += st.recv;
                if (!Double.isNaN(st.avg)) {
                    extSum += st.avg;
                    extN++;
                }
            }
            if (detail.length() > 0) detail.append('|');
            detail.append(t).append(':')
                    .append(Double.isNaN(st.avg) ? "-" : String.format(Locale.US, "%.0f", st.avg))
                    .append('/').append(Double.isNaN(st.loss()) ? "-" : String.format(Locale.US, "%.0f", st.loss()))
                    .append('%');
        }

        if (stopFlag) return;
        double avg = n > 0 ? sum / n : Double.NaN;
        double loss = sent > 0 ? (sent - recv) * 100.0 / sent : Double.NaN;
        double extAvg = extN > 0 ? extSum / extN : Double.NaN;
        double extLoss = extSent > 0 ? (extSent - extRecv) * 100.0 / extSent : Double.NaN;

        RouteSample s = snapshot();
        s.pingMin = Double.isNaN(min) ? "" : fmt1(min);
        s.pingAvg = Double.isNaN(avg) ? "" : fmt1(avg);
        s.pingMax = Double.isNaN(max) ? "" : fmt1(max);
        s.pingLoss = Double.isNaN(loss) ? "" : String.format(Locale.US, "%.0f", loss);
        s.pingDetail = detail.toString();
        s.addEvent(recv > 0 ? "PING" : "PING_FAIL");
        if (MODE_CAR.equals(mode) && gw.length() > 0) {
            double gwAvg = primary.contains(gw) ? avg : Double.NaN;
            if (!Double.isNaN(gwAvg)) {
                s.gwRtt = fmt1(gwAvg);
                s.gwLoss = Double.isNaN(loss) ? "" : String.format(Locale.US, "%.0f", loss);
            } else {
                PortScan.Item it = probeGateway(gw);
                if (it != null) {
                    s.gwRtt = fmt1(it.ms);
                    s.gwLoss = "0";
                } else {
                    s.gwLoss = "100";
                }
            }
        }
        write(s);
        STATE.ping = Double.isNaN(avg) ? (recv > 0 ? "ok" : "失败")
                : String.format(Locale.US, "%.0f ms · %s%%",
                avg, Double.isNaN(loss) ? "-" : String.format(Locale.US, "%.0f", loss));
        if (extSent > 0) {
            boolean extAllFail = (extRecv == 0);
            STATE.extDown = extAllFail;
            if (extAllFail) {
                STATE.extPing = "全断 100%";
                STATE.extFailStreak++;
                if (STATE.extFailStreak >= 2) {
                    triggerOutageAlert(MODE_CAR.equals(mode) ? "车机外网连续断联" : "外网连续全丢包",
                            "AUTO_OUTAGE:EXT_DOWN");
                }
            } else {
                STATE.extFailStreak = 0;
                STATE.extPing = Double.isNaN(extAvg) ? "ok"
                        : String.format(Locale.US, "%.0f ms · %.0f%%", extAvg, extLoss);
            }
        }
        if (recv == 0) note("ICMP 本轮全部失败（" + detail + "）");
        else if (MODE_CAR.equals(mode) && extSent > 0 && extRecv == 0) {
            note("⚠️ 车机网关正常但外网全断（" + detail + "）");
        }
    }

    /** 断网/掉线主动提醒：自动写 AUTO_OUTAGE 坐标标记 + 可选短震动（30s 冷却防刷屏） */
    private void triggerOutageAlert(String reason, String autoEvent) {
        if (stopFlag || !STATE.running) return;
        long now = SystemClock.elapsedRealtime();
        if (lastAlertAtMs > 0 && now - lastAlertAtMs < 30_000L) return;
        lastAlertAtMs = now;
        STATE.outageAlerts++;
        note("🔔 异常提醒：" + reason);
        try {
            RouteSample s = snapshot();
            s.addEvent(autoEvent);
            write(s);
        } catch (Throwable ignore) {
        }
        if (cfg != null && cfg.alertOnOutage) {
            vibrateAlert();
        }
        refreshNotification(true);
    }

    private void vibrateAlert() {
        try {
            long[] pattern = {0, 180, 100, 260};
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) {
                    vm.getDefaultVibrator().vibrate(VibrationEffect.createWaveform(pattern, -1));
                    return;
                }
            }
            @SuppressWarnings("deprecation")
            Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    vib.vibrate(VibrationEffect.createWaveform(pattern, -1));
                } else {
                    vib.vibrate(pattern, -1);
                }
            }
        } catch (Throwable ignore) {
        }
    }

    private static boolean isPrimary(List<String> primary, String t) {
        for (String p : primary) {
            if (p.equals(t)) return true;
        }
        return false;
    }

    private PortScan.Item probeGateway(String gw) {
        int[] ports = {80, 443, 5555, 8080, 22, 8000};
        for (int p : ports) {
            if (stopFlag) return null;
            PortScan.Item it = PortScan.probe(gw, p, 500, false);
            if (it != null && it.open) return it;
        }
        return null;
    }

    /** 遇到 iperf3 server is busy 时随机错峰 3~6 秒重试最多 2 次，避免双机同时测速撞车 */
    private Iperf.Result runIperfWithBusyRetry(String host, int port, boolean reverse,
                                               int durationSec, int parallel, String bindIp) {
        Iperf.Result r = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (stopFlag) break;
            r = iperf.run(host, port, reverse, durationSec, parallel, bindIp);
            if (r.ok || !r.isBusy() || attempt == 2 || stopFlag) {
                return r;
            }
            long backoffMs = 3000L + (long) (Math.random() * 3000.0);
            note(String.format(Locale.US, "↻ 测速服务端忙，%.1f 秒后错峰重试（%d/2）",
                    backoffMs / 1000.0, attempt + 1));
            STATE.speed = "服务端忙 · 重试中";
            if (sleep(backoffMs)) break;
        }
        return r != null ? r : new Iperf.Result();
    }

    private boolean speedRound(boolean isRetry) {
        if (!iperf.available()) return true;
        String bindIp = MODE_CELL.equals(mode) ? NetLink.cellularIpv4() : NetLink.wifiIpv4();
        // 车机 Wi-Fi 模式下若 Wi-Fi 已掉线或拿不到 wlan IP，严禁无 -B 偷跑手机蜂窝测速
        if (MODE_CAR.equals(mode) && (wifi == null || !wifi.isConnected() || bindIp.isEmpty())) {
            RouteSample s = snapshot();
            s.iperfSrv = cfg.host.trim() + ":" + cfg.port;
            s.addEvent("SPEED_FAIL");
            write(s);
            note((isRetry ? "补测" : "测速") + "跳过：车机 Wi-Fi 已断联（防误测蜂窝）");
            STATE.speed = "Wi-Fi断联";
            return false;
        }
        double dl = Double.NaN, ul = Double.NaN;
        String err = "";
        if (cfg.down) {
            Iperf.Result r = runIperfWithBusyRetry(cfg.host.trim(), cfg.port, true,
                    cfg.durationSec, cfg.parallel, bindIp);
            if (r.ok) dl = r.mbps;
            else err = "下行 " + r.error;
            if (!stopFlag) publishSpeed(dl, Double.NaN, err);
        }
        if (cfg.up && !stopFlag) {
            Iperf.Result r = runIperfWithBusyRetry(cfg.host.trim(), cfg.port, false,
                    cfg.durationSec, cfg.parallel, bindIp);
            if (r.ok) ul = r.mbps;
            else err = "上行 " + r.error;
        }
        if (stopFlag) return true;
        RouteSample s = snapshot();
        s.dlMbps = Double.isNaN(dl) ? "" : fmt1(dl);
        s.ulMbps = Double.isNaN(ul) ? "" : fmt1(ul);
        s.iperfSrv = cfg.host.trim() + ":" + cfg.port;
        boolean failed = Double.isNaN(dl) && Double.isNaN(ul);
        s.addEvent(failed ? "SPEED_FAIL" : "SPEED");
        write(s);
        if (failed) {
            note((isRetry ? "补测失败：" : "测速失败：") + err);
            STATE.speed = "失败";
            return false;
        } else {
            note((isRetry ? "补测成功 ↓" : "测速 ↓") + (Double.isNaN(dl) ? "-" : fmt1(dl))
                    + " / ↑" + (Double.isNaN(ul) ? "-" : fmt1(ul)) + " Mbps");
            STATE.speed = "↓" + (Double.isNaN(dl) ? "-" : fmt1(dl))
                    + " / ↑" + (Double.isNaN(ul) ? "-" : fmt1(ul)) + " Mbps";
            return true;
        }
    }

    private void publishSpeed(double dl, double ul, String err) {
        if (!Double.isNaN(dl)) STATE.speed = "↓" + fmt1(dl) + " Mbps";
        else if (err != null && err.length() > 0) STATE.speed = "测速中…";
    }

    private void mark(String extraNote) {
        if (!STATE.running) {
            note("未在采集中，打点已忽略");
            return;
        }
        RouteSample s = snapshot();
        String clean = extraNote == null ? "" : extraNote.trim().replace(";", ",").replace("\n", " ");
        String ev = clean.length() > 0 ? ("MARK:" + clean) : "MARK";
        s.addEvent(ev);
        write(s);
        note("打点 " + ev + " #" + STATE.rows);
    }

    private synchronized void write(RouteSample s) {
        if (log == null) return;
        if (log.write(s)) {
            STATE.rows++;
            STATE.lastRowAtElapsed = SystemClock.elapsedRealtime();
            appendTimeline(s);
            if (s.hasEvent()) STATE.lastEvent = s.event;
            refreshNotification(false);
        }
    }

    private void appendTimeline(RouteSample s) {
        char c = '.';
        if (s.hasEvent()) {
            if (s.event.contains("SPEED")) c = 'S';
            else if (s.event.contains("WIFI_LOST") || s.event.contains("NO_WIFI")) c = '!';
            else if (s.event.contains("PING_FAIL")) c = '#';
            else if (s.event.contains("MARK")) c = 'M';
            else if (s.event.contains("CELL_CHANGE")) c = 'H';
            else if (s.event.contains("TECH_CHANGE") || s.event.contains("SVC_CHANGE")
                    || s.event.contains("DATA_CHANGE") || s.event.contains("RESTART")) c = '*';
        }
        synchronized (timeline) {
            timeline.append(c);
            if (timeline.length() > MAX_TIMELINE) {
                timeline.delete(0, timeline.length() - MAX_TIMELINE);
            }
            STATE.timeline = timeline.toString();

            // 同步更新最近 60 拍信号曲线历史（蜂窝取 RSRP，车机取 RSSI）
            int dbm = parseDbm(MODE_CAR.equals(mode) ? s.rssi : s.rsrp);
            if (dbm == 0) dbm = parseDbm(s.rssi);
            int cap = STATE.sigHist.length;
            if (STATE.histCount < cap) {
                STATE.sigHist[STATE.histCount] = dbm;
                STATE.evHist[STATE.histCount] = c;
                STATE.histCount++;
            } else {
                System.arraycopy(STATE.sigHist, 1, STATE.sigHist, 0, cap - 1);
                System.arraycopy(STATE.evHist, 1, STATE.evHist, 0, cap - 1);
                STATE.sigHist[cap - 1] = dbm;
                STATE.evHist[cap - 1] = c;
            }
            STATE.histSeq++;
        }
    }

    private static int parseDbm(String v) {
        if (v == null || v.isEmpty()) return 0;
        try {
            int n = Integer.parseInt(v.trim());
            return (n < 0 && n > -150) ? n : 0;
        } catch (Throwable ignore) {
            return 0;
        }
    }

    // ---------------- 锁与通知 ----------------

    private int battery() {
        try {
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            if (bm != null) return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (Throwable ignore) {
        }
        return -1;
    }

    private boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            return true;
        }
        return stopFlag;
    }

    private void note(String msg) {
        synchronized (STATE.log) {
            STATE.log.addLast(msg);
            while (STATE.log.size() > 60) STATE.log.removeFirst();
        }
    }

    private void acquireWake() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            if (wake == null) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netdiag:route");
                wake.setReferenceCounted(false);
            }
            if (!wake.isHeld()) wake.acquire(12 * 60 * 60 * 1000L);
            STATE.wakeHeld = wake.isHeld();
        } catch (Throwable ignore) {
            STATE.wakeHeld = false;
        }
    }

    private void releaseWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Throwable ignore) {
        }
        wake = null;
        STATE.wakeHeld = false;
    }

    /** 车机 Wi-Fi 锁：息屏时保持 Wi-Fi 芯片高性能/低延迟在线，防系统断联 */
    private void acquireWifiLock() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return;
            if (wifiLock == null) {
                int lockType = Build.VERSION.SDK_INT >= 29
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(lockType, "netdiag:carwifi");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) wifiLock.acquire();
            STATE.wifiLockHeld = wifiLock.isHeld();
        } catch (Throwable ignore) {
            STATE.wifiLockHeld = false;
        }
    }

    private void releaseWifiLock() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Throwable ignore) {
        }
        wifiLock = null;
        STATE.wifiLockHeld = false;
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, RouteTrack.class).setAction(ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent mk = new Intent(this, RouteTrack.class).setAction(ACTION_MARK);
        PendingIntent pmk = PendingIntent.getService(this, 2, mk,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        long sec = STATE.seconds();
        String dur = String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
        String title = (MODE_CAR.equals(mode) ? "车机 Wi-Fi 路测中" : "手机蜂窝路测中")
                + " · " + dur;
        StringBuilder sub = new StringBuilder();
        sub.append("已采 ").append(STATE.rows).append(" 行");
        if (MODE_CAR.equals(mode)) {
            if (STATE.ssid.length() > 0) sub.append(" · ").append(STATE.ssid);
            if (STATE.rssi.length() > 0) sub.append(" ").append(STATE.rssi).append("dBm");
            if (STATE.extDown) sub.append(" · ⚠外网全断");
            else if (STATE.extPing.length() > 0) sub.append(" · 外网").append(STATE.extPing);
        } else {
            if (STATE.tech.length() > 0) sub.append(" · ").append(STATE.tech);
            if (STATE.rsrp.length() > 0) sub.append(" ").append(STATE.rsrp).append("dBm");
            if (STATE.extDown) sub.append(" · ⚠外网全断");
        }
        if (STATE.stallCount > 0) {
            sub.append(" · ⚠曾断档").append(STATE.stallCount).append("次");
        } else if (STATE.wifiLockHeld) {
            sub.append(" · WiFi锁");
        }

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(sub.toString())
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(pi)
                .setOngoing(true);
        if (Build.VERSION.SDK_INT >= 23) {
            android.graphics.drawable.Icon ic =
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_mylocation);
            b.addAction(new Notification.Action.Builder(ic, "打点", pmk).build());
            b.addAction(new Notification.Action.Builder(ic, "停止", ps).build());
        }
        return b.build();
    }

    private void refreshNotification(boolean force) {
        if (nm == null) return;
        if (!force && STATE.rows % 20 != 0) return;
        try {
            nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignore) {
        }
    }

    static String fmt1(double v) {
        return String.format(Locale.US, "%.1f", v);
    }

    /** 供 UI 取最近一次会话的文件 */
    public static List<File> files(Context ctx) {
        List<File> f = RouteLog.list(ctx);
        return f == null ? Collections.<File>emptyList() : f;
    }
}
