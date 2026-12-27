package com.cmos.netdiag.route;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 路测参数。
 *
 * 参数语义与「蜂窝路测」App 保持一致：
 * sampleSec 采样周期、pingSec ICMP 周期、speedSec 测速周期、durationSec 单轮测速时长、
 * parallel 并行流数。改动默认值时请同步 README，避免两条链路口径漂移。
 */
public final class RouteConfig {

    public static final int MIN_SAMPLE_SEC = 1, MAX_SAMPLE_SEC = 60;
    public static final int MIN_PING_SEC = 2, MAX_PING_SEC = 600;
    public static final int MIN_SPEED_SEC = 30, MAX_SPEED_SEC = 3600;
    public static final int MIN_DURATION_SEC = 1, MAX_DURATION_SEC = 60;
    public static final int MIN_PARALLEL = 1, MAX_PARALLEL = 16;
    /** 默认 iperf3 端口与主机（由 Channel 控制：内部版预置，Google Play 版留空） */
    public static final int DEFAULT_PORT = com.cmos.netdiag.core.Channel.DEFAULT_SPEED_PORT;
    public static final String DEFAULT_SPEED_HOST = com.cmos.netdiag.core.Channel.DEFAULT_SPEED_HOST;

    private static final String SP = "route_config";

    /** 采样周期（秒）：信号 + 位置 + 电量落一行 */
    public int sampleSec = 1;
    /** ICMP 周期（秒） */
    public int pingSec = 10;
    public boolean pingEnabled = true;
    /** ICMP 目标，逗号分隔存盘 */
    public List<String> pingTargets = new ArrayList<>(Arrays.asList("223.5.5.5", "119.29.29.29"));
    /** 测速周期（秒） */
    public int speedSec = 600;
    /** 单轮测速时长（秒） */
    public int durationSec = 5;
    /** iperf3 并行流数 */
    public int parallel = 4;
    public boolean down = true;
    public boolean up = true;
    public boolean speedEnabled = !com.cmos.netdiag.core.Channel.PLAY_STORE;
    /** iperf3 服务器；为空时测速自动跳过 */
    public String host = DEFAULT_SPEED_HOST;
    public int port = DEFAULT_PORT;
    /** 场景标签，写进 CSV 的 case 列，用于区分「高速/市区/地库」等 */
    public String caseTag = "";
    /** true = 车机 WiFi 入口；false = 手机蜂窝入口 */
    public boolean carMode = false;
    /** 采集中保持屏幕常亮（车载支架防国产 ROM 息屏杀后台） */
    public boolean keepScreenOn = false;
    /** 断网/Wi-Fi 掉线时短震动提醒并自动写 AUTO_OUTAGE 标记 */
    public boolean alertOnOutage = true;
    /** 最近使用过的场景标签（逗号分隔，最多 5 个） */
    public List<String> recentTags = new ArrayList<>();

    public static final String SYNC_CUSTOM = "CUSTOM";
    public static final String SYNC_WEBDAV = "WEBDAV";
    public static final String SYNC_S3 = "S3";
    public static final String SYNC_GITHUB = "GITHUB";

    /** 采集结束后把 CSV 传到云端 */
    public boolean syncEnabled = !com.cmos.netdiag.core.Channel.PLAY_STORE;
    /** 诊断报告完成后是否自动上传云端（默认关闭，由用户每次自主选择或手动开启） */
    public boolean diagAutoUpload = false;
    /** 同步方式：CUSTOM（自建服务） / WEBDAV（坚果云/NAS/AList） / S3（OSS/COS/R2/MinIO） / GITHUB */
    public String syncType = com.cmos.netdiag.core.Channel.PLAY_STORE ? SYNC_WEBDAV : SYNC_CUSTOM;
    /** 自建接收端完整 URL，允许只填 IP，保存时补全 */
    public String syncUrl = com.cmos.netdiag.core.Channel.PLAY_STORE ? "" : RouteSync.DEFAULT_URL;
    public String syncToken = com.cmos.netdiag.core.Channel.PLAY_STORE ? "" : RouteSync.DEFAULT_TOKEN;

    /** WebDAV 配置 */
    public String webdavUrl = "";
    public String webdavUser = "";
    public String webdavPass = "";

    /** S3 兼容对象存储配置 */
    public String s3Endpoint = "";
    public String s3Region = "";
    public String s3Bucket = "";
    public String s3Prefix = "clink";
    public String s3AccessKey = "";
    public String s3SecretKey = "";

    /** GitHub 私有仓库配置 */
    public String ghRepo = "";
    public String ghBranch = "main";
    public String ghPath = "clink";
    public String ghToken = "";

    /** 停测后自动推送异常总结到群机器人（企微 / 飞书 / 钉钉 / 通用 Webhook） */
    public boolean webhookEnabled = false;
    public String webhookUrl = "";

    public static RouteConfig load(Context ctx) {
        RouteConfig c = new RouteConfig();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE);
            c.sampleSec = sp.getInt("sampleSec", c.sampleSec);
            c.pingSec = sp.getInt("pingSec", c.pingSec);
            c.pingEnabled = sp.getBoolean("pingEnabled", c.pingEnabled);
            String t = sp.getString("pingTargets", "");
            if (t != null && t.trim().length() > 0) {
                List<String> list = new ArrayList<>();
                for (String s : t.split(",")) {
                    String v = s.trim();
                    if (v.length() > 0) list.add(v);
                }
                if (!list.isEmpty()) c.pingTargets = list;
            }
            c.speedSec = sp.getInt("speedSec", c.speedSec);
            c.durationSec = sp.getInt("durationSec", c.durationSec);
            c.parallel = sp.getInt("parallel", c.parallel);
            c.down = sp.getBoolean("down", c.down);
            c.up = sp.getBoolean("up", c.up);
            c.speedEnabled = sp.getBoolean("speedEnabled", c.speedEnabled);
            c.host = sp.getString("host", c.host);
            c.port = sp.getInt("port", c.port);
            c.caseTag = sp.getString("caseTag", c.caseTag);
            c.carMode = sp.getBoolean("carMode", c.carMode);
            c.keepScreenOn = sp.getBoolean("keepScreenOn", c.keepScreenOn);
            c.alertOnOutage = sp.getBoolean("alertOnOutage", c.alertOnOutage);
            String rt = sp.getString("recentTags", "");
            if (rt != null && rt.trim().length() > 0) {
                for (String s : rt.split("\\|")) {
                    String v = s.trim();
                    if (v.length() > 0 && !c.recentTags.contains(v)) c.recentTags.add(v);
                }
            }
            c.syncEnabled = sp.getBoolean("syncEnabled", c.syncEnabled);
            c.diagAutoUpload = sp.getBoolean("diagAutoUpload", c.diagAutoUpload);
            c.syncType = sp.getString("syncType", c.syncType);
            c.syncUrl = sp.getString("syncUrl", c.syncUrl);
            c.syncToken = sp.getString("syncToken", c.syncToken);
            c.webdavUrl = sp.getString("webdavUrl", c.webdavUrl);
            c.webdavUser = sp.getString("webdavUser", c.webdavUser);
            c.webdavPass = sp.getString("webdavPass", c.webdavPass);
            c.s3Endpoint = sp.getString("s3Endpoint", c.s3Endpoint);
            c.s3Region = sp.getString("s3Region", c.s3Region);
            c.s3Bucket = sp.getString("s3Bucket", c.s3Bucket);
            c.s3Prefix = sp.getString("s3Prefix", c.s3Prefix);
            c.s3AccessKey = sp.getString("s3AccessKey", c.s3AccessKey);
            c.s3SecretKey = sp.getString("s3SecretKey", c.s3SecretKey);
            c.ghRepo = sp.getString("ghRepo", c.ghRepo);
            c.ghBranch = sp.getString("ghBranch", c.ghBranch);
            c.ghPath = sp.getString("ghPath", c.ghPath);
            c.ghToken = sp.getString("ghToken", c.ghToken);
            c.webhookEnabled = sp.getBoolean("webhookEnabled", c.webhookEnabled);
            c.webhookUrl = sp.getString("webhookUrl", c.webhookUrl);
        } catch (Throwable ignore) {
        }
        return c.normalized();
    }

    public void save(Context ctx) {
        try {
            SharedPreferences.Editor e = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit();
            e.putInt("sampleSec", sampleSec);
            e.putInt("pingSec", pingSec);
            e.putBoolean("pingEnabled", pingEnabled);
            e.putString("pingTargets", targetsText());
            e.putInt("speedSec", speedSec);
            e.putInt("durationSec", durationSec);
            e.putInt("parallel", parallel);
            e.putBoolean("down", down);
            e.putBoolean("up", up);
            e.putBoolean("speedEnabled", speedEnabled);
            e.putString("host", host);
            e.putInt("port", port);
            e.putString("caseTag", caseTag);
            e.putBoolean("carMode", carMode);
            e.putBoolean("keepScreenOn", keepScreenOn);
            e.putBoolean("alertOnOutage", alertOnOutage);
            StringBuilder rtb = new StringBuilder();
            for (String s : recentTags) {
                if (rtb.length() > 0) rtb.append('|');
                rtb.append(s);
            }
            e.putString("recentTags", rtb.toString());
            e.putBoolean("syncEnabled", syncEnabled);
            e.putBoolean("diagAutoUpload", diagAutoUpload);
            e.putString("syncType", syncType);
            e.putString("syncUrl", syncUrl);
            e.putString("syncToken", syncToken);
            e.putString("webdavUrl", webdavUrl);
            e.putString("webdavUser", webdavUser);
            e.putString("webdavPass", webdavPass);
            e.putString("s3Endpoint", s3Endpoint);
            e.putString("s3Region", s3Region);
            e.putString("s3Bucket", s3Bucket);
            e.putString("s3Prefix", s3Prefix);
            e.putString("s3AccessKey", s3AccessKey);
            e.putString("s3SecretKey", s3SecretKey);
            e.putString("ghRepo", ghRepo);
            e.putString("ghBranch", ghBranch);
            e.putString("ghPath", ghPath);
            e.putString("ghToken", ghToken);
            e.putBoolean("webhookEnabled", webhookEnabled);
            e.putString("webhookUrl", webhookUrl);
            e.apply();
        } catch (Throwable ignore) {
        }
    }

    public String targetsText() {
        StringBuilder sb = new StringBuilder();
        for (String s : pingTargets) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        return sb.toString();
    }

    public RouteConfig normalized() {
        sampleSec = clamp(sampleSec, MIN_SAMPLE_SEC, MAX_SAMPLE_SEC);
        pingSec = clamp(pingSec, MIN_PING_SEC, MAX_PING_SEC);
        speedSec = clamp(speedSec, MIN_SPEED_SEC, MAX_SPEED_SEC);
        durationSec = clamp(durationSec, MIN_DURATION_SEC, MAX_DURATION_SEC);
        parallel = clamp(parallel, MIN_PARALLEL, MAX_PARALLEL);
        if (port <= 0 || port > 65535) port = DEFAULT_PORT;
        if (host == null) host = "";
        if (caseTag == null) caseTag = "";
        if (syncUrl == null) syncUrl = "";
        if (!com.cmos.netdiag.core.Channel.PLAY_STORE
                && (syncUrl.trim().length() == 0
                || com.cmos.netdiag.core.Api.UPLOAD_FALLBACK.equals(syncUrl.trim()))) {
            syncUrl = RouteSync.DEFAULT_URL;
        }
        if (syncToken == null) syncToken = "";
        if (!SYNC_WEBDAV.equals(syncType) && !SYNC_S3.equals(syncType) && !SYNC_GITHUB.equals(syncType)) {
            syncType = SYNC_CUSTOM;
        }
        if (webdavUrl == null) webdavUrl = "";
        if (webdavUser == null) webdavUser = "";
        if (webdavPass == null) webdavPass = "";
        if (s3Endpoint == null) s3Endpoint = "";
        if (s3Region == null) s3Region = "";
        if (s3Bucket == null) s3Bucket = "";
        if (s3Prefix == null) s3Prefix = "clink";
        if (s3AccessKey == null) s3AccessKey = "";
        if (s3SecretKey == null) s3SecretKey = "";
        if (ghRepo == null) ghRepo = "";
        if (ghBranch == null || ghBranch.trim().isEmpty()) ghBranch = "main";
        if (ghPath == null) ghPath = "clink";
        if (ghToken == null) ghToken = "";
        if (webhookUrl == null) webhookUrl = "";
        List<String> clean = new ArrayList<>();
        if (pingTargets != null) {
            for (String s : pingTargets) {
                if (s == null) continue;
                String v = s.trim();
                if (v.length() > 0 && !clean.contains(v)) clean.add(v);
            }
        }
        pingTargets = clean;
        return this;
    }

    /** 本场是否会跑测速：开关打开 + 配了服务器 + 至少一个方向 */
    public boolean willSpeedTest() {
        return speedEnabled && hasDirection() && host != null && host.trim().length() > 0;
    }

    public boolean hasDirection() {
        return down || up;
    }

    /** 一轮测速自身要占用的秒数（下行 + 上行） */
    public int speedRoundSec() {
        return (down ? durationSec : 0) + (up ? durationSec : 0);
    }

    public static String fmtInterval(int sec) {
        return (sec < 60 || sec % 60 != 0) ? sec + "s" : (sec / 60) + "min";
    }

    public void rememberTag(String tag) {
        if (tag == null) return;
        String t = tag.trim().replace("|", " ");
        if (t.length() == 0) return;
        recentTags.remove(t);
        recentTags.add(0, t);
        while (recentTags.size() > 5) recentTags.remove(recentTags.size() - 1);
    }

    /** 快捷预设：0=标准路测，1=省流仅信号，2=高频排障 */
    public void applyPreset(int preset) {
        if (preset == 0) {
            sampleSec = 1;
            pingEnabled = true;
            pingSec = 10;
            speedEnabled = !com.cmos.netdiag.core.Channel.PLAY_STORE
                    || (host != null && !host.trim().isEmpty());
            speedSec = 600;
            durationSec = 5;
            parallel = 4;
            down = true;
            up = true;
        } else if (preset == 1) {
            sampleSec = 1;
            pingEnabled = true;
            pingSec = 15;
            speedEnabled = false;
        } else if (preset == 2) {
            sampleSec = 1;
            pingEnabled = true;
            pingSec = 5;
            speedEnabled = !com.cmos.netdiag.core.Channel.PLAY_STORE
                    || (host != null && !host.trim().isEmpty());
            speedSec = 180;
            durationSec = 5;
            parallel = 4;
            down = true;
            up = true;
        }
        normalized();
    }

    public String summary() {
        String dir = down && up ? "↓↑" : (down ? "↓" : (up ? "↑" : ""));
        String speed = willSpeedTest()
                ? String.format(Locale.US, "测速 %s/次·%ds×%d流%s", fmtInterval(speedSec), durationSec, parallel, dir)
                : "不测速";
        String ping = pingEnabled && !pingTargets.isEmpty()
                ? String.format(Locale.US, "ICMP %s/次×%d目标", fmtInterval(pingSec), pingTargets.size())
                : "ICMP 关";
        return String.format(Locale.US, "采样 %s｜%s｜%s", fmtInterval(sampleSec), speed, ping);
    }

    public String syncTypeLabel() {
        if (SYNC_WEBDAV.equals(syncType)) return "WebDAV 网盘";
        if (SYNC_S3.equals(syncType)) return "S3 对象存储";
        if (SYNC_GITHUB.equals(syncType)) return "GitHub 仓库";
        return "自建服务";
    }

    public boolean isSyncConfigured() {
        if (SYNC_WEBDAV.equals(syncType)) return webdavUrl.trim().length() > 0;
        if (SYNC_S3.equals(syncType)) {
            return s3Endpoint.trim().length() > 0 && s3Bucket.trim().length() > 0
                    && s3AccessKey.trim().length() > 0 && s3SecretKey.trim().length() > 0;
        }
        if (SYNC_GITHUB.equals(syncType)) {
            return ghRepo.trim().contains("/") && ghToken.trim().length() > 0;
        }
        return syncUrl.trim().length() > 0;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
