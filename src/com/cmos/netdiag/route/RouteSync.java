package com.cmos.netdiag.route;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

/**
 * 路测日志云端同步。
 *
 * 为什么是「结束整份传」而不是实时追加：路测 CSV 一小时也就七八百 KB，
 * 整份 POST 一次最省电、最不容易出半行截断；蜂窝链路在车上本来就不稳，
 * 实时流一旦断在半行，服务端要么丢弃要么留个残缺文件，两难。
 *
 * 补传靠标记文件：文件名旁放一个 `<name>.csv.synced`，内容记「大小|时间戳」。
 * 大小对不上说明文件后来又写过（例如采集中途被杀又续跑），会重传。
 * 标记文件放在 logs 目录外的 `.sync` 子目录，避免污染 csv 列表。
 *
 * 协议见服务端 /opt/netdiag/upload_server.py，只用一个 POST + 三个头，
 * 纯 HttpURLConnection 实现，不引任何依赖。
 */
public final class RouteSync {

    /** 预置的接收端地址与令牌，真源在 core/Api；用户可在参数里改 */
    public static final String DEFAULT_URL = com.cmos.netdiag.core.Api.UPLOAD;
    public static final String DEFAULT_TOKEN = com.cmos.netdiag.core.Api.TOKEN;

    private static final String MARK_DIR = ".sync";
    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 60000;
    /**
     * 超过这个尺寸就先 gzip 再传。
     * 实测 3.8 MB 的路测 CSV 压到 550 KB（6.9:1），国际链路 28.9s → 3.2s，
     * 蜂窝流量也省七倍。小文件压缩收益抵不上开销，直接传。
     */
    private static final long GZIP_MIN_BYTES = 32 * 1024;

    /** 同一时刻只跑一条同步线程，避免补传和结束同步撞车重复上传 */
    private static volatile boolean busy = false;
    private static volatile String lastMsg = "";

    public interface Cb {
        void onDone(int ok, int fail, String msg);
    }

    private RouteSync() {
    }

    public static String lastMessage() {
        return lastMsg;
    }

    public static boolean isRunning() {
        return busy;
    }

    // ---------------- 标记 ----------------

    private static File markFile(Context ctx, File csv) {
        File d = new File(RouteLog.dir(ctx), MARK_DIR);
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return new File(d, csv.getName() + ".synced");
    }

    /** 已同步且内容未再变化的才算数（切换云端方式后自动视为未同步） */
    public static boolean isSynced(Context ctx, File csv) {
        File m = markFile(ctx, csv);
        if (!m.isFile()) return false;
        try {
            String s = readAll(m).trim();
            String type = RouteConfig.load(ctx).syncType;
            String want = type + "|" + csv.length() + "|" + csv.lastModified();
            String legacy = csv.length() + "|" + csv.lastModified();
            return s.equals(want) || (RouteConfig.SYNC_CUSTOM.equals(type) && s.equals(legacy));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void mark(Context ctx, File csv, String syncType) {
        try {
            File m = markFile(ctx, csv);
            writeAll(m, syncType + "|" + csv.length() + "|" + csv.lastModified());
        } catch (Throwable ignore) {
        }
    }

    /** 待传列表：按时间正序（先传旧的），跳过正在写的那个文件 */
    public static List<File> pending(Context ctx, String excludePath) {
        List<File> out = new ArrayList<>();
        for (File f : RouteLog.list(ctx)) {
            if (excludePath != null && f.getAbsolutePath().equals(excludePath)) continue;
            if (f.length() <= 0) continue;
            if (!isSynced(ctx, f)) out.add(f);
        }
        // RouteLog.list 是倒序，这里翻成先旧后新
        List<File> rev = new ArrayList<>();
        for (int i = out.size() - 1; i >= 0; i--) rev.add(out.get(i));
        return rev;
    }

    // ---------------- 同步 ----------------

    /**
     * 后台把未同步的文件逐个传上去。
     *
     * @param excludePath 正在采集的那个文件路径，传 null 表示不排除
     * @param cb          在后台线程回调，UI 侧自己 post 到主线程
     */
    public static void syncAsync(Context ctx, String excludePath, Cb cb) {
        final Context app = ctx.getApplicationContext();
        final RouteConfig cfg = RouteConfig.load(app);
        // 未授权不上传：作者没同意就不该占用服务器，也避免数据流到不该去的地方
        if (!com.cmos.netdiag.core.License.local(app).active) {
            lastMsg = "未授权，数据留在本地";
            if (cb != null) cb.onDone(0, 0, lastMsg);
            return;
        }
        if (!cfg.syncEnabled) {
            lastMsg = "云端同步未开启";
            if (cb != null) cb.onDone(0, 0, lastMsg);
            return;
        }
        if (!cfg.isSyncConfigured()) {
            lastMsg = "未配置 " + cfg.syncTypeLabel();
            if (cb != null) cb.onDone(0, 0, lastMsg);
            return;
        }
        if (busy) {
            if (cb != null) cb.onDone(0, 0, "已有同步任务在跑");
            return;
        }
        busy = true;
        lastMsg = "正在同步…";
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0, fail = 0;
                String err = "";
                try {
                    List<File> q = pending(app, excludePath);
                    if (q.isEmpty()) {
                        lastMsg = "全部已同步";
                        busy = false;
                        if (cb != null) cb.onDone(0, 0, lastMsg);
                        return;
                    }
                    for (File f : q) {
                        lastMsg = "正在上传 " + f.getName();
                        if (upload(app, f, cfg)) {
                            mark(app, f, cfg.syncType);
                            ok++;
                        } else {
                            fail++;
                            if (err.length() == 0) err = lastError;
                        }
                    }
                } catch (Throwable t2) {
                    err = t2.getClass().getSimpleName();
                } finally {
                    busy = false;
                }
                lastMsg = fail == 0
                        ? String.format(Locale.US, "已同步 %d 个文件", ok)
                        : String.format(Locale.US, "同步 %d 成功 / %d 失败%s", ok, fail,
                        err.length() > 0 ? "（" + err + "）" : "");
                if (cb != null) cb.onDone(ok, fail, lastMsg);
            }
        }, "route-sync");
        t.setDaemon(true);
        t.start();
    }

    private static volatile String lastError = "";

    /** 最近一次上传失败的原因，UI 和测试都可能要用 */
    public static String lastError() { return lastError; }

    /** 单个文件上传：按 syncType 自动路由至 自建服务 / WebDAV / S3 / GitHub */
    static boolean upload(Context ctx, File f, RouteConfig cfg) {
        String devId = RouteLog.deviceId(ctx);
        String month = new java.text.SimpleDateFormat("yyyy-MM", Locale.US).format(new java.util.Date(f.lastModified()));
        if (RouteConfig.SYNC_WEBDAV.equals(cfg.syncType)) {
            CloudSyncProviders.OpResult r = CloudSyncProviders.uploadWebDav(
                    f, cfg.webdavUrl, cfg.webdavUser, cfg.webdavPass, devId, month);
            lastError = r.ok ? "" : r.msg;
            return r.ok;
        }
        if (RouteConfig.SYNC_S3.equals(cfg.syncType)) {
            CloudSyncProviders.OpResult r = CloudSyncProviders.uploadS3(
                    f, cfg.s3Endpoint, cfg.s3Region, cfg.s3Bucket, cfg.s3Prefix,
                    cfg.s3AccessKey, cfg.s3SecretKey, devId, month);
            lastError = r.ok ? "" : r.msg;
            return r.ok;
        }
        if (RouteConfig.SYNC_GITHUB.equals(cfg.syncType)) {
            CloudSyncProviders.OpResult r = CloudSyncProviders.uploadGitHub(
                    f, cfg.ghRepo, cfg.ghBranch, cfg.ghPath, cfg.ghToken, devId, month);
            lastError = r.ok ? "" : r.msg;
            return r.ok;
        }

        // 默认：C-Link 自建服务器（HTTPS 优先，内部版默认服务器失败时自动回退 HTTP 备用通道）
        String primary = normalize(cfg.syncUrl);
        if (primary.isEmpty()) {
            lastError = "未配置服务器地址";
            return false;
        }
        if (uploadRaw(f, primary, cfg.syncToken, devId, ctx.getCacheDir())) {
            return true;
        }
        if (!com.cmos.netdiag.core.Channel.PLAY_STORE
                && !com.cmos.netdiag.core.Api.UPLOAD_FALLBACK.isEmpty()
                && com.cmos.netdiag.core.Api.UPLOAD.equals(primary)) {
            String firstErr = lastError;
            if (uploadRaw(f, com.cmos.netdiag.core.Api.UPLOAD_FALLBACK,
                    cfg.syncToken, devId, ctx.getCacheDir())) {
                return true;
            }
            lastError = firstErr + " / 备用:" + lastError;
        }
        return false;
    }

    public interface TestCb {
        void onResult(boolean ok, String msg);
    }

    /**
     * 按需上传单份报告文件（如诊断报告 diag_*.txt / car_*.txt）至当前配置的云端通道。
     * 不受路测自动同步开关限制，只要用户已配置好对应云端通道即可手动上传。
     */
    public static void uploadSingleFileAsync(Context ctx, final File file, final TestCb cb) {
        final Context app = ctx.getApplicationContext();
        final RouteConfig cfg = RouteConfig.load(app);
        if (!com.cmos.netdiag.core.License.local(app).active) {
            if (cb != null) cb.onResult(false, "未激活授权，无法上传");
            return;
        }
        if (file == null || !file.isFile() || file.length() <= 0) {
            if (cb != null) cb.onResult(false, "报告文件为空");
            return;
        }
        if (!cfg.isSyncConfigured()) {
            if (cb != null) cb.onResult(false, "请先在「数据 → 保活与设置」配置 " + cfg.syncTypeLabel());
            return;
        }
        Thread t = new Thread(() -> {
            boolean ok = false;
            String msg;
            try {
                ok = upload(app, file, cfg);
                msg = ok ? ("已上传至 " + cfg.syncTypeLabel() + "（" + file.getName() + "）")
                        : (lastError.isEmpty() ? "上传失败" : lastError);
            } catch (Throwable e) {
                msg = e.getClass().getSimpleName();
            }
            if (cb != null) cb.onResult(ok, msg);
        }, "diag-upload");
        t.setDaemon(true);
        t.start();
    }

    /** 测试当前选中的云端同步通道连通性 */
    public static void testConnectionAsync(Context ctx, TestCb cb) {
        final RouteConfig cfg = RouteConfig.load(ctx.getApplicationContext());
        Thread t = new Thread(() -> {
            CloudSyncProviders.OpResult r;
            if (RouteConfig.SYNC_WEBDAV.equals(cfg.syncType)) {
                r = CloudSyncProviders.testWebDav(cfg.webdavUrl, cfg.webdavUser, cfg.webdavPass);
            } else if (RouteConfig.SYNC_S3.equals(cfg.syncType)) {
                r = CloudSyncProviders.testS3(cfg.s3Endpoint, cfg.s3Region, cfg.s3Bucket,
                        cfg.s3AccessKey, cfg.s3SecretKey);
            } else if (RouteConfig.SYNC_GITHUB.equals(cfg.syncType)) {
                r = CloudSyncProviders.testGitHub(cfg.ghRepo, cfg.ghToken);
            } else {
                r = testCustomServer(cfg.syncUrl);
            }
            if (cb != null) cb.onResult(r.ok, r.msg);
        }, "sync-test");
        t.setDaemon(true);
        t.start();
    }

    private static CloudSyncProviders.OpResult testCustomServer(String syncUrl) {
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            String u = normalize(syncUrl);
            if (u.isEmpty()) {
                return new CloudSyncProviders.OpResult(false, "请先配置自建服务器地址");
            }
            String health = u.replace("/netdiag/upload", "/healthz");
            c = (HttpURLConnection) new URL(health).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setUseCaches(false);
            c.setRequestProperty("Connection", "close");
            int code = c.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            if (code >= 200 && code < 400) {
                return new CloudSyncProviders.OpResult(true, "自建服务连通（" + ms + " ms）");
            }
            return new CloudSyncProviders.OpResult(false, "HTTP " + code);
        } catch (Throwable t) {
            return new CloudSyncProviders.OpResult(false, t.getClass().getSimpleName());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * 上传实现本体。刻意不碰 Context，JVM 上可以直接拿真实服务器跑通，
     * 不用为了验一段 HTTP 代码去折腾真机。
     */
    public static boolean uploadRaw(File f, String urlStr, String token, String device, File cacheDir) {
        HttpURLConnection c = null;
        InputStream in = null;
        File tmp = null;
        lastError = "";
        try {
            // 大文件先压到 cacheDir，拿到确定长度才能定长流式传
            File src = f;
            boolean gz = false;
            if (f.length() >= GZIP_MIN_BYTES) {
                File t = new File(cacheDir, "up-" + f.getName() + ".gz");
                if (gzipTo(f, t) && t.length() > 0) {
                    tmp = t;
                    src = t;
                    gz = true;
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    t.delete();
                }
            }

            URL url = new URL(urlStr);
            c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setDoOutput(true);
            c.setUseCaches(false);
            String ctype = f.getName().endsWith(".txt")
                    ? "text/plain; charset=utf-8" : "text/csv; charset=utf-8";
            c.setRequestProperty("Content-Type", ctype);
            c.setRequestProperty("X-Token", token == null ? "" : token);
            c.setRequestProperty("X-Device", device);
            // X-Name 始终是原始文件名，服务端解压后按这个名字落盘
            c.setRequestProperty("X-Name", f.getName());
            if (gz) c.setRequestProperty("Content-Encoding", "gzip");
            long len = src.length();
            if (len > Integer.MAX_VALUE) {
                lastError = "文件过大";
                return false;
            }
            c.setFixedLengthStreamingMode((int) len);

            OutputStream out = c.getOutputStream();
            in = new FileInputStream(src);
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            out.close();
            in.close();
            in = null;

            int code = c.getResponseCode();
            String body = "";
            try {
                InputStream rs = code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (rs != null) {
                    body = new String(readAllBytes(rs), Charset.forName("UTF-8"));
                    rs.close();
                }
            } catch (Throwable ignore) {
            }
            if (code != 200) {
                lastError = "HTTP " + code + (body.length() > 0 ? " " + brief(body) : "");
                return false;
            }
            if (!body.contains("\"ok\": true") && !body.contains("\"ok\":true")) {
                lastError = "响应异常 " + brief(body);
                return false;
            }
            return true;
        } catch (Throwable t) {
            String m = t.getClass().getSimpleName();
            if (t.getMessage() != null) m += " " + brief(t.getMessage());
            lastError = m;
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignore) {
            }
            if (c != null) c.disconnect();
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    /** 压到目标文件；失败返回 false，调用方退回明文上传 */
    private static boolean gzipTo(File src, File dst) {
        GZIPOutputStream out = null;
        FileInputStream in = null;
        try {
            out = new GZIPOutputStream(new FileOutputStream(dst), 64 * 1024);
            in = new FileInputStream(src);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.finish();
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignore) {
            }
            try {
                if (out != null) out.close();
            } catch (Throwable ignore) {
            }
        }
    }

    /**
     * 容忍用户在参数里只填了 IP 或域名：
     * `example.com` → `https://example.com/netdiag/upload`
     */
    public static String normalize(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 0) return com.cmos.netdiag.core.Channel.PLAY_STORE ? "" : DEFAULT_URL;
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            // 纯域名默认走 HTTPS，裸 IP 走 HTTP
            boolean isIp = s.matches("^[0-9.]+(:\\d+)?(/.*)?$");
            s = (isIp ? "http://" : "https://") + s;
        }
        int scheme = s.indexOf("://") + 3;
        int slash = s.indexOf('/', scheme);
        if (slash < 0) {
            s = s + "/netdiag/upload";
        } else if (s.substring(slash).equals("/")) {
            s = s + "netdiag/upload";
        }
        return s;
    }

    /** 界面展示用：只显示主机部分，别把长路径铺满一行 */
    public static String hostOf(String raw) {
        String s = normalize(raw);
        if (s.isEmpty()) return "未配置";
        try {
            return new URL(s).getHost();
        } catch (Throwable t) {
            return s;
        }
    }

    public static String maskToken(String token) {
        String t = token == null ? "" : token.trim();
        if (t.length() <= 6) return t.length() == 0 ? "未设置" : "******";
        return "****" + t.substring(t.length() - 6);
    }

    // ---------------- 杂项 ----------------

    private static String brief(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }

    private static String readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            return new String(readAllBytes(in), Charset.forName("UTF-8"));
        } finally {
            in.close();
        }
    }

    private static void writeAll(File f, String s) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(s.getBytes(Charset.forName("UTF-8")));
            out.flush();
        } finally {
            out.close();
        }
    }

    private static byte[] readAllBytes(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[16 * 1024];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }
}
