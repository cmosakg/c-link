package com.cmos.netdiag.route;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 主流第三方云端同步与群消息推送引擎（纯 Java 11 标准库，零外部依赖，可在 JVM 直接单测）。
 *
 * 支持：
 * 1. WebDAV（坚果云 / 群晖 / 飞牛 / Unraid / AList / Nextcloud）：自动 MKCOL 建目录 + PUT 上传；
 * 2. S3 兼容对象存储（阿里云 OSS / 腾讯云 COS / 华为云 OBS / Cloudflare R2 / AWS S3 / MinIO）：标准 AWS SigV4 直传；
 * 3. GitHub 私有仓库：Contents API Base64 归档；
 * 4. 群机器人 Webhook（企业微信 / 飞书 / 钉钉 / 通用 JSON）：停测自动推送异常总结。
 */
public final class CloudSyncProviders {

    private static final int CONNECT_MS = 12_000;
    private static final int READ_MS = 45_000;

    public static final class OpResult {
        public final boolean ok;
        public final String msg;

        public OpResult(boolean ok, String msg) {
            this.ok = ok;
            this.msg = msg == null ? "" : msg;
        }
    }

    private CloudSyncProviders() {}

    // ==================== 1. WebDAV ====================

    public static OpResult uploadWebDav(File file, String baseUrl, String user, String pass,
                                        String devId, String month) {
        String base = trimSlash(baseUrl);
        if (base.isEmpty()) return new OpResult(false, "未配置 WebDAV 地址");
        String auth = basicAuth(user, pass);
        String dir1 = base + "/" + encSeg(devId);
        String dir2 = dir1 + "/" + encSeg(month);
        String target = dir2 + "/" + encSeg(file.getName());

        OpResult r = webdavPut(target, file, auth);
        if (r.ok) return r;
        // 404 / 409 通常表示上级目录尚不存在，用原生 Socket MKCOL 逐级建目录后重试 PUT
        if (r.msg.contains("HTTP 404") || r.msg.contains("HTTP 409")) {
            mkcolRaw(dir1, auth);
            mkcolRaw(dir2, auth);
            return webdavPut(target, file, auth);
        }
        return r;
    }

    public static OpResult testWebDav(String baseUrl, String user, String pass) {
        String base = trimSlash(baseUrl);
        if (base.isEmpty()) return new OpResult(false, "请先填写 WebDAV 地址");
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + "/").openConnection();
            c.setRequestMethod("OPTIONS");
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(15_000);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "C-Link/2.4");
            c.setRequestProperty("Connection", "close");
            String auth = basicAuth(user, pass);
            if (!auth.isEmpty()) c.setRequestProperty("Authorization", auth);
            int code = c.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            if (code == 200 || code == 204 || code == 207 || code == 301 || code == 302) {
                return new OpResult(true, "WebDAV 连接正常（" + ms + " ms）");
            }
            if (code == 401 || code == 403) {
                return new OpResult(false, "鉴权失败（HTTP " + code + "），请检查账号或应用密码");
            }
            if (code == 404) {
                return new OpResult(false, "目录不存在（HTTP 404），请先在网盘里建好根目录");
            }
            return new OpResult(false, "HTTP " + code);
        } catch (Throwable t) {
            return new OpResult(false, shortErr(t));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static OpResult webdavPut(String urlStr, File file, String auth) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setRequestMethod("PUT");
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setDoOutput(true);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "C-Link/2.4");
            c.setRequestProperty("Content-Type",
                    file.getName().endsWith(".txt") ? "text/plain; charset=utf-8" : "text/csv; charset=utf-8");
            c.setRequestProperty("Connection", "close");
            if (!auth.isEmpty()) c.setRequestProperty("Authorization", auth);
            long len = file.length();
            if (len <= Integer.MAX_VALUE) c.setFixedLengthStreamingMode((int) len);

            try (OutputStream out = c.getOutputStream();
                 InputStream in = new FileInputStream(file)) {
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            }
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) {
                return new OpResult(true, "OK");
            }
            return new OpResult(false, "HTTP " + code + " " + readRespBrief(c, code));
        } catch (Throwable t) {
            return new OpResult(false, shortErr(t));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * 使用原生 Socket / SSLSocket 发送标准 HTTP/1.1 MKCOL，绕开 Android OkHttp 对非标准方法名的白名单拦截。
     */
    private static void mkcolRaw(String urlStr, String auth) {
        Socket sock = null;
        try {
            URL u = new URL(urlStr);
            boolean tls = "https".equalsIgnoreCase(u.getProtocol());
            String host = u.getHost();
            int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
            String path = u.getPath();
            if (path == null || path.isEmpty()) path = "/";
            if (!path.endsWith("/")) path += "/";

            Socket raw = new Socket();
            raw.connect(new InetSocketAddress(host, port), 8000);
            raw.setSoTimeout(8000);
            if (tls) {
                SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ss = (SSLSocket) sf.createSocket(raw, host, port, true);
                ss.startHandshake();
                sock = ss;
            } else {
                sock = raw;
            }
            String hostHdr = (port == (tls ? 443 : 80)) ? host : (host + ":" + port);
            StringBuilder req = new StringBuilder();
            req.append("MKCOL ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHdr).append("\r\n");
            req.append("User-Agent: C-Link/2.4\r\n");
            if (!auth.isEmpty()) req.append("Authorization: ").append(auth).append("\r\n");
            req.append("Content-Length: 0\r\n");
            req.append("Connection: close\r\n\r\n");

            OutputStream out = sock.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            byte[] buf = new byte[512];
            sock.getInputStream().read(buf);
        } catch (Throwable ignore) {
        } finally {
            if (sock != null) try { sock.close(); } catch (Throwable ignore) {}
        }
    }

    // ==================== 2. S3 兼容对象存储（AWS SigV4） ====================

    public static OpResult uploadS3(File file, String endpoint, String region, String bucket,
                                    String prefix, String ak, String sk, String devId, String month) {
        if (blank(endpoint) || blank(bucket) || blank(ak) || blank(sk)) {
            return new OpResult(false, "S3 配置不完整（需 Endpoint / Bucket / AK / SK）");
        }
        try {
            byte[] payload = readFileBytes(file);
            String key = joinPrefix(prefix, devId + "/" + month + "/" + file.getName());
            String ctype = file.getName().endsWith(".txt") ? "text/plain; charset=utf-8" : "text/csv; charset=utf-8";
            return s3SignedRequest("PUT", endpoint, region, bucket, key, ak, sk, payload, ctype);
        } catch (Throwable t) {
            return new OpResult(false, shortErr(t));
        }
    }

    public static OpResult testS3(String endpoint, String region, String bucket, String ak, String sk) {
        if (blank(endpoint) || blank(bucket) || blank(ak) || blank(sk)) {
            return new OpResult(false, "请填写 Endpoint / Bucket / AccessKey / SecretKey");
        }
        long t0 = System.currentTimeMillis();
        OpResult r = s3SignedRequest("HEAD", endpoint, region, bucket, "", ak, sk, new byte[0], null);
        long ms = System.currentTimeMillis() - t0;
        if (r.ok) return new OpResult(true, "S3 存储桶连通（" + ms + " ms）");
        return r;
    }

    private static boolean useVirtualHostedS3(String host, String bucket) {
        String lo = host.toLowerCase(Locale.US);
        if (bucket.contains(".")) return false;
        // 阿里云 OSS / 腾讯云 COS / 华为云 OBS 要求虚拟主机模式（<bucket>.<endpoint>）
        return lo.endsWith(".aliyuncs.com")
                || lo.endsWith(".myqcloud.com")
                || lo.endsWith(".myhuaweicloud.com")
                || lo.endsWith(".amazonaws.com");
    }

    private static OpResult s3SignedRequest(String method, String endpointRaw, String regionRaw,
                                            String bucketRaw, String objectKey, String ak, String sk,
                                            byte[] payload, String contentType) {
        HttpURLConnection c = null;
        try {
            String ep = ensureHttp(endpointRaw);
            URL epUrl = new URL(ep);
            String scheme = epUrl.getProtocol();
            String epHost = epUrl.getHost();
            int port = epUrl.getPort();
            String bucket = bucketRaw.trim();
            String region = blank(regionRaw) ? inferS3Region(epHost) : regionRaw.trim();

            boolean vhost = useVirtualHostedS3(epHost, bucket);
            String targetHost = vhost ? (bucket + "." + epHost) : epHost;
            String hostHdr = (port > 0 && port != ("https".equalsIgnoreCase(scheme) ? 443 : 80))
                    ? (targetHost + ":" + port) : targetHost;

            StringBuilder uriPath = new StringBuilder();
            if (!vhost) uriPath.append('/').append(encSeg(bucket));
            if (!blank(objectKey)) {
                for (String seg : objectKey.split("/")) {
                    if (!seg.isEmpty()) uriPath.append('/').append(encSeg(seg));
                }
            } else {
                uriPath.append('/');
            }
            String canonicalUri = uriPath.toString();
            String fullUrl = scheme + "://" + hostHdr + canonicalUri;

            Date now = new Date();
            SimpleDateFormat amzFmt = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US);
            amzFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            SimpleDateFormat dayFmt = new SimpleDateFormat("yyyyMMdd", Locale.US);
            dayFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            String amzDate = amzFmt.format(now);
            String dateStamp = dayFmt.format(now);

            String payloadHash = sha256Hex(payload);
            String canonicalHeaders = "host:" + hostHdr + "\n"
                    + "x-amz-content-sha256:" + payloadHash + "\n"
                    + "x-amz-date:" + amzDate + "\n";
            String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
            String canonicalReq = method + "\n"
                    + canonicalUri + "\n"
                    + "\n"
                    + canonicalHeaders + "\n"
                    + signedHeaders + "\n"
                    + payloadHash;

            String scope = dateStamp + "/" + region + "/s3/aws4_request";
            String stringToSign = "AWS4-HMAC-SHA256\n"
                    + amzDate + "\n"
                    + scope + "\n"
                    + sha256Hex(canonicalReq.getBytes(StandardCharsets.UTF_8));

            byte[] kDate = hmacSha256(("AWS4" + sk.trim()).getBytes(StandardCharsets.UTF_8), dateStamp);
            byte[] kRegion = hmacSha256(kDate, region);
            byte[] kService = hmacSha256(kRegion, "s3");
            byte[] kSigning = hmacSha256(kService, "aws4_request");
            String sig = hex(hmacSha256(kSigning, stringToSign));

            String auth = "AWS4-HMAC-SHA256 Credential=" + ak.trim() + "/" + scope
                    + ", SignedHeaders=" + signedHeaders + ", Signature=" + sig;

            c = (HttpURLConnection) new URL(fullUrl).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setUseCaches(false);
            c.setRequestProperty("Host", hostHdr);
            c.setRequestProperty("x-amz-date", amzDate);
            c.setRequestProperty("x-amz-content-sha256", payloadHash);
            c.setRequestProperty("Authorization", auth);
            c.setRequestProperty("Connection", "close");
            if (contentType != null) c.setRequestProperty("Content-Type", contentType);

            if ("PUT".equals(method)) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(payload.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(payload);
                    out.flush();
                }
            }
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) {
                return new OpResult(true, "OK");
            }
            return new OpResult(false, "HTTP " + code + " " + readRespBrief(c, code));
        } catch (Throwable t) {
            return new OpResult(false, shortErr(t));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String inferS3Region(String host) {
        String lo = host.toLowerCase(Locale.US);
        // 阿里云 oss-cn-hangzhou.aliyuncs.com -> cn-hangzhou
        if (lo.startsWith("oss-") && lo.contains(".aliyuncs.com")) {
            return lo.substring(4, lo.indexOf(".aliyuncs.com"));
        }
        // 腾讯云 cos.ap-guangzhou.myqcloud.com -> ap-guangzhou
        if (lo.startsWith("cos.") && lo.contains(".myqcloud.com")) {
            return lo.substring(4, lo.indexOf(".myqcloud.com"));
        }
        if (lo.contains("r2.cloudflarestorage.com")) return "auto";
        return "us-east-1";
    }

    // ==================== 3. GitHub 私有仓库 ====================

    public static OpResult uploadGitHub(File file, String repo, String branch, String prefix,
                                        String token, String devId, String month) {
        String rp = trimSlash(repo);
        if (blank(rp) || !rp.contains("/") || blank(token)) {
            return new OpResult(false, "GitHub 配置不完整（需 owner/repo 与 PAT 令牌）");
        }
        String br = blank(branch) ? "main" : branch.trim();
        String relPath = joinPrefix(prefix, devId + "/" + month + "/" + file.getName());
        String apiUrl = "https://api.github.com/repos/" + rp + "/contents/" + encPath(relPath);

        HttpURLConnection c = null;
        try {
            // 先查文件是否已存在（更新时 GitHub Contents API 必填 sha）
            String existingSha = githubFetchSha(apiUrl + "?ref=" + encSeg(br), token.trim());

            byte[] raw = readFileBytes(file);
            String b64 = Base64.getEncoder().encodeToString(raw);
            StringBuilder json = new StringBuilder(b64.length() + 160);
            json.append("{\"message\":").append(jstr("sync " + file.getName()))
                    .append(",\"branch\":").append(jstr(br))
                    .append(",\"content\":").append(jstr(b64));
            if (existingSha != null && !existingSha.isEmpty()) {
                json.append(",\"sha\":").append(jstr(existingSha));
            }
            json.append('}');

            byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
            c = (HttpURLConnection) new URL(apiUrl).openConnection();
            c.setRequestMethod("PUT");
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setDoOutput(true);
            c.setUseCaches(false);
            c.setRequestProperty("Authorization", "Bearer " + token.trim());
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            c.setRequestProperty("User-Agent", "C-Link/2.4");
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("Connection", "close");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
                out.flush();
            }
            int code = c.getResponseCode();
            if (code == 200 || code == 201) return new OpResult(true, "OK");
            return new OpResult(false, "HTTP " + code + " " + readRespBrief(c, code));
        } catch (Throwable t) {
            return new OpResult(false, shortErr(t));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static OpResult testGitHub(String repo, String token) {
        String rp = trimSlash(repo);
        if (blank(rp) || !rp.contains("/") || blank(token)) {
            return new OpResult(false, "请填写仓库名（owner/repo）与 PAT 令牌");
        }
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://api.github.com/repos/" + rp).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(15_000);
            c.setUseCaches(false);
            c.setRequestProperty("Authorization", "Bearer " + token.trim());
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "C-Link/2.4");
            c.setRequestProperty("Connection", "close");
            int code = c.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            String body = readRespFull(c, code);
            if (code == 200) {
                boolean canPush = body.contains("\"push\":true") || body.contains("\"push\": true");
                return new OpResult(true, canPush
                        ? ("GitHub 仓库可写（" + ms + " ms）")
                        : ("仓库已连通但令牌无写入权限（" + ms + " ms）"));
            }
            if (code == 401 || code == 403) return new OpResult(false, "PAT 令牌无效或无权限（HTTP " + code + "）");
            if (code == 404) return new OpResult(false, "仓库不存在或令牌无权访问（HTTP 404）");
            return new OpResult(false, "HTTP " + code);
        } catch (Throwable t) {
            return new OpResult(false, shortErr(t));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String githubFetchSha(String urlStr, String token) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(8000);
            c.setReadTimeout(10_000);
            c.setUseCaches(false);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "C-Link/2.4");
            c.setRequestProperty("Connection", "close");
            if (c.getResponseCode() != 200) return null;
            String body = readRespFull(c, 200);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"sha\"\\s*:\\s*\"([0-9a-f]{40})\"").matcher(body);
            return m.find() ? m.group(1) : null;
        } catch (Throwable ignore) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ==================== 4. 群机器人 Webhook 推送（企微 / 飞书 / 钉钉 / 通用） ====================

    public static void pushWebhookAsync(final RouteConfig cfg, final String title, final String text) {
        if (cfg == null || !cfg.webhookEnabled || blank(cfg.webhookUrl)) return;
        Thread t = new Thread(() -> sendWebhook(cfg.webhookUrl, title, text), "clink-webhook");
        t.setDaemon(true);
        t.start();
    }

    public static OpResult sendWebhook(String webhookUrl, String title, String text) {
        String u = webhookUrl == null ? "" : webhookUrl.trim();
        if (u.isEmpty()) return new OpResult(false, "未配置 Webhook 地址");
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            String json = buildWebhookJson(u, title == null ? "C-Link 路测报告" : title, text == null ? "" : text);
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(15_000);
            c.setDoOutput(true);
            c.setUseCaches(false);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("User-Agent", "C-Link/2.4");
            c.setRequestProperty("Connection", "close");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
                out.flush();
            }
            int code = c.getResponseCode();
            long ms = System.currentTimeMillis() - t0;
            String resp = readRespBrief(c, code);
            if (code >= 200 && code < 300) {
                return new OpResult(true, "推送成功（" + ms + " ms）");
            }
            return new OpResult(false, "HTTP " + code + " " + resp);
        } catch (Throwable t) {
            return new OpResult(false, shortErr(t));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String buildWebhookJson(String url, String title, String text) {
        String lo = url.toLowerCase(Locale.US);
        if (lo.contains("qyapi.weixin.qq.com")) {
            // 企业微信群机器人 Markdown
            return "{\"msgtype\":\"markdown\",\"markdown\":{\"content\":" + jstr(text) + "}}";
        }
        if (lo.contains("feishu.cn") || lo.contains("larksuite.com")) {
            // 飞书 / Lark 群机器人文本消息
            return "{\"msg_type\":\"text\",\"content\":{\"text\":" + jstr(text) + "}}";
        }
        if (lo.contains("oapi.dingtalk.com")) {
            // 钉钉群机器人 Markdown
            return "{\"msgtype\":\"markdown\",\"markdown\":{\"title\":" + jstr(title)
                    + ",\"text\":" + jstr(text) + "}}";
        }
        // 通用 Webhook JSON
        return "{\"app\":\"C-Link\",\"title\":" + jstr(title) + ",\"text\":" + jstr(text) + "}";
    }

    // ==================== 辅助方法 ====================

    private static String basicAuth(String user, String pass) {
        String u = user == null ? "" : user.trim();
        String p = pass == null ? "" : pass;
        if (u.isEmpty() && p.isEmpty()) return "";
        String tok = Base64.getEncoder().encodeToString((u + ":" + p).getBytes(StandardCharsets.UTF_8));
        return "Basic " + tok;
    }

    private static String ensureHttp(String raw) {
        String s = trimSlash(raw);
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            boolean isIp = s.matches("^[0-9.]+(:\\d+)?(/.*)?$");
            s = (isIp ? "http://" : "https://") + s;
        }
        return s;
    }

    private static String trimSlash(String s) {
        if (s == null) return "";
        String r = s.trim();
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        return r;
    }

    private static String joinPrefix(String prefix, String rest) {
        String p = prefix == null ? "" : prefix.trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? rest : (p + "/" + rest);
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String encPath(String path) {
        StringBuilder sb = new StringBuilder();
        String[] parts = path.split("/");
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(encSeg(parts[i]));
        }
        return sb.toString();
    }

    private static String encSeg(String s) {
        byte[] bs = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bs.length * 2);
        for (byte b : bs) {
            int v = b & 0xFF;
            if ((v >= 'A' && v <= 'Z') || (v >= 'a' && v <= 'z')
                    || (v >= '0' && v <= '9') || v == '-' || v == '_' || v == '.' || v == '~') {
                sb.append((char) v);
            } else {
                sb.append('%').append(HEX[(v >>> 4) & 0xF]).append(HEX[v & 0xF]);
            }
        }
        return sb.toString();
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(Character.toLowerCase(HEX[(b >>> 4) & 0xF]))
                    .append(Character.toLowerCase(HEX[b & 0xF]));
        }
        return sb.toString();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return hex(md.digest(data));
    }

    private static byte[] hmacSha256(byte[] key, String msg) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(msg.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readFileBytes(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.min(f.length(), 1024 * 1024))) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }

    private static String readRespFull(HttpURLConnection c, int code) {
        try {
            InputStream rs = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (rs == null) return "";
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = rs.read(buf)) > 0 && bo.size() < 32768) bo.write(buf, 0, n);
            rs.close();
            return bo.toString("UTF-8");
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static String readRespBrief(HttpURLConnection c, int code) {
        String s = readRespFull(c, code).replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() > 100 ? s.substring(0, 100) + "…" : s;
    }

    private static String shortErr(Throwable t) {
        String m = t.getClass().getSimpleName();
        if (t.getMessage() != null && !t.getMessage().isEmpty()) {
            String s = t.getMessage().replace('\n', ' ').replace('\r', ' ');
            m += ": " + (s.length() > 80 ? s.substring(0, 80) + "…" : s);
        }
        return m;
    }

    private static String jstr(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"') sb.append("\\\"");
            else if (ch == '\\') sb.append("\\\\");
            else if (ch == '\n') sb.append("\\n");
            else if (ch == '\r') sb.append("\\r");
            else if (ch == '\t') sb.append("\\t");
            else if (ch < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
            else sb.append(ch);
        }
        sb.append('"');
        return sb.toString();
    }
}
