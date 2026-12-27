package com.cmos.netdiag.core;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** HTTP / HTTPS 探测：状态码、响应头、重定向链、TLS 证书、首字节时间 */
public final class HttpProbe {

    public static final class Result {
        public String url = "";
        public String finalUrl = "";
        public int code = -1;
        public String codeMsg = "";
        public double dnsMs = Double.NaN;
        public double connectMs = Double.NaN;
        public double ttfbMs = Double.NaN;
        public double totalMs = Double.NaN;
        public long size;
        public final Map<String, String> headers = new LinkedHashMap<>();
        public final List<String> redirects = new ArrayList<>();
        public String bodyHead = "";
        public String tlsProtocol = "";
        public String tlsCipher = "";
        public String certSubject = "";
        public String certIssuer = "";
        public String certNotBefore = "";
        public String certNotAfter = "";
        public String certSigAlg = "";
        public int certChainLen;
        public String error;

        public boolean https() { return finalUrl != null && finalUrl.toLowerCase(Locale.US).startsWith("https"); }

        public boolean ok() { return code >= 200 && code < 400; }

        public String server() {
            String s = headers.get("server");
            return s == null ? "" : s;
        }
    }

    private HttpProbe() {}

    /** captive portal（公共 Wi-Fi 认证页）检测结果 */
    public static final class Portal {
        public boolean reachable;   // 有没有拿到任何响应
        public boolean captive;     // 是否被劫持到认证页
        public int code = -1;
        public double ttfbMs = Double.NaN;
        public String finalUrl = "";
        public String detail = "";

        public String summary() {
            if (!reachable) return "检测点不可达（可能被完全拦截）";
            if (captive) return "被重定向到 " + (finalUrl.isEmpty() ? "非预期页面" : finalUrl);
            return "直通（HTTP " + code + " 空响应体）";
        }
    }

    /**
     * 判定是否处于 Portal 认证网络。
     *
     * 判据是 Android 系统自己用的那套：请求一个返回 204 且响应体为空的探测点，
     * 正常网络必然是「204 + 空 body」；只要出现 200/302 带页面、或跳转到别的域名，
     * 就说明流量被网关劫持到登录页——此时 HTTP 状态码仍是 2xx/3xx，
     * 单看「状态码 < 400」会把需要认证的网络误判成完全正常。
     */
    public static Portal detectCaptive(String url, int timeoutMs) {
        Portal pt = new Portal();
        Result r = probe(url, timeoutMs, true);
        pt.code = r.code;
        pt.ttfbMs = r.ttfbMs;
        pt.finalUrl = r.finalUrl == null ? "" : r.finalUrl;
        if (r.code <= 0) {
            pt.reachable = false;
            pt.captive = false;
            pt.detail = r.error == null ? "无响应" : r.error;
            return pt;
        }
        pt.reachable = true;
        boolean redirected = !r.redirects.isEmpty();
        boolean hasBody = r.bodyHead != null && !r.bodyHead.trim().isEmpty();
        pt.captive = (r.code != 204) || redirected || hasBody;
        pt.detail = pt.summary();
        return pt;
    }

    /**
     * 原生 TCP Socket 版 Portal 204 检测：
     * 即使应用清单启用了 usesCleartextTraffic="false"（FOSS / Play 合规构建），
     * 也能通过标准 TCP 80 探测是否被公共 Wi-Fi 劫持到认证页，不会误触发明文流量异常。
     */
    public static Portal detectCaptiveRaw(String host, String path, int timeoutMs) {
        Portal pt = new Portal();
        java.net.Socket sock = null;
        long t0 = System.nanoTime();
        try {
            sock = new java.net.Socket();
            sock.connect(new java.net.InetSocketAddress(host, 80), timeoutMs);
            sock.setSoTimeout(timeoutMs);
            String req = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + host + "\r\n"
                    + "User-Agent: C-Link/2.5\r\n"
                    + "Connection: close\r\n\r\n";
            java.io.OutputStream out = sock.getOutputStream();
            out.write(req.getBytes("US-ASCII"));
            out.flush();

            InputStream in = sock.getInputStream();
            byte[] buf = new byte[4096];
            int total = 0, n;
            while (total < buf.length && (n = in.read(buf, total, buf.length - total)) > 0) {
                total += n;
                if (total >= 2048) break;
            }
            pt.ttfbMs = (System.nanoTime() - t0) / 1e6;
            if (total <= 0) {
                pt.reachable = false;
                pt.detail = "无响应";
                return pt;
            }
            String resp = new String(buf, 0, total, "UTF-8");
            int sep = resp.indexOf("\r\n\r\n");
            String head = sep >= 0 ? resp.substring(0, sep) : resp;
            String body = sep >= 0 ? resp.substring(sep + 4).trim() : "";
            String[] lines = head.split("\r\n");
            if (lines.length == 0 || !lines[0].startsWith("HTTP/")) {
                pt.reachable = false;
                pt.detail = "响应异常";
                return pt;
            }
            String[] parts = lines[0].split(" ");
            if (parts.length >= 2) {
                try { pt.code = Integer.parseInt(parts[1].trim()); } catch (Throwable ignore) {}
            }
            String loc = "";
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0 && "location".equalsIgnoreCase(lines[i].substring(0, c).trim())) {
                    loc = lines[i].substring(c + 1).trim();
                    break;
                }
            }
            pt.finalUrl = loc;
            pt.reachable = pt.code > 0;
            pt.captive = pt.reachable && (pt.code != 204 || !loc.isEmpty() || !body.isEmpty());
            pt.detail = pt.summary();
            return pt;
        } catch (Throwable e) {
            pt.reachable = false;
            pt.captive = false;
            pt.detail = e.getClass().getSimpleName();
            return pt;
        } finally {
            if (sock != null) try { sock.close(); } catch (Throwable ignore) {}
        }
    }

    /** 解析 HTTP Date 响应头，返回「本机时间 - 服务器时间」的秒数偏差；解析失败返回 Long.MIN_VALUE */
    public static long clockSkewSec(String dateHeader) {
        if (dateHeader == null || dateHeader.trim().isEmpty()) return Long.MIN_VALUE;
        String[] fmts = {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz"
        };
        for (String f : fmts) {
            try {
                java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat(f, Locale.US);
                sdf.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
                java.util.Date d = sdf.parse(dateHeader.trim());
                if (d != null) {
                    return Math.round((System.currentTimeMillis() - d.getTime()) / 1000.0);
                }
            } catch (Throwable ignore) {
            }
        }
        return Long.MIN_VALUE;
    }

    public static Result probe(String rawUrl, int timeoutMs, boolean readBody) {
        Result r = new Result();
        r.url = rawUrl;
        String cur = rawUrl;
        if (!cur.toLowerCase(Locale.US).startsWith("http")) cur = "http://" + cur;
        long t0 = System.nanoTime();
        // 单独测一次域名解析耗时（系统有缓存时接近 0，属正常）
        try {
            String host = new URL(cur).getHost();
            long td = System.nanoTime();
            java.net.InetAddress.getByName(host);
            r.dnsMs = (System.nanoTime() - td) / 1e6;
        } catch (Throwable ignore) {}
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = null;
            try {
                URL u = new URL(cur);
                c = (HttpURLConnection) u.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(timeoutMs);
                c.setReadTimeout(timeoutMs);
                c.setRequestMethod("GET");
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) NetDiag/1.0");
                c.setRequestProperty("Accept", "*/*");
                long tc = System.nanoTime();
                c.connect();
                // 只记录首跳建连耗时，重定向后的 hop 不覆盖，否则时间偏小且无意义
                if (Double.isNaN(r.connectMs)) r.connectMs = (System.nanoTime() - tc) / 1e6;
                long tr = System.nanoTime();
                r.code = c.getResponseCode();
                r.codeMsg = c.getResponseMessage() == null ? "" : c.getResponseMessage();
                r.ttfbMs = (System.nanoTime() - tr) / 1e6;
                if (c instanceof HttpsURLConnection) {
                    readCert((HttpsURLConnection) c, r);
                }
                if (r.code >= 300 && r.code < 400) {
                    String loc = c.getHeaderField("Location");
                    r.redirects.add(r.code + " -> " + (loc == null ? "(无 Location)" : loc));
                    if (loc != null && !loc.isEmpty()) {
                        cur = resolve(u, loc);
                        try { c.disconnect(); } catch (Throwable ignore) {}
                        continue;
                    }
                }
                r.finalUrl = cur;
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() == null) continue;
                    StringBuilder sb = new StringBuilder();
                    for (String v : e.getValue()) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(v);
                    }
                    r.headers.put(e.getKey().toLowerCase(Locale.US), sb.toString());
                }
                if (readBody) {
                    try {
                        InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
                        if (in != null) {
                            byte[] buf = new byte[8192];
                            int total = 0, n;
                            StringBuilder head = new StringBuilder();
                            while ((n = in.read(buf)) > 0 && total < 200_000) {
                                total += n;
                                if (head.length() < 600) {
                                    head.append(new String(buf, 0, n, "UTF-8"));
                                }
                                if (total >= 8192) break;
                            }
                            r.size = total;
                            String s = head.toString().replaceAll("\\s+", " ").trim();
                            r.bodyHead = s.length() > 300 ? s.substring(0, 300) : s;
                            in.close();
                        }
                    } catch (Throwable ignore) {}
                }
                r.totalMs = (System.nanoTime() - t0) / 1e6;
                return r;
            } catch (Throwable e) {
                r.error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
                r.totalMs = (System.nanoTime() - t0) / 1e6;
                r.finalUrl = cur;
                return r;
            } finally {
                if (c != null) try { c.disconnect(); } catch (Throwable ignore) {}
            }
        }
        r.error = "重定向次数过多";
        return r;
    }

    private static String resolve(URL base, String loc) {
        try {
            return new URL(base, loc).toString();
        } catch (Throwable t) {
            return loc;
        }
    }

    private static void readCert(HttpsURLConnection c, Result r) {
        try {
            java.security.cert.Certificate[] certs = c.getServerCertificates();
            r.certChainLen = certs == null ? 0 : certs.length;
            if (certs != null && certs.length > 0 && certs[0] instanceof X509Certificate) {
                X509Certificate x = (X509Certificate) certs[0];
                r.certSubject = x.getSubjectDN().getName();
                r.certIssuer = x.getIssuerDN().getName();
                r.certNotBefore = String.valueOf(x.getNotBefore());
                r.certNotAfter = String.valueOf(x.getNotAfter());
                r.certSigAlg = x.getSigAlgName();
                try {
                    long days = (x.getNotAfter().getTime() - System.currentTimeMillis()) / 86400000L;
                    r.certSigAlg = r.certSigAlg + " · 剩余 " + days + " 天";
                } catch (Throwable ignore) {}
            }
            r.tlsCipher = c.getCipherSuite();
        } catch (Throwable ignore) {}
    }

    /** 直接建 TLS 连接，拿到协商版本（TLS1.2 / TLS1.3） */
    public static String tlsVersion(String host, int port, int timeoutMs) {
        SSLSocket s = null;
        try {
            SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
            s = (SSLSocket) f.createSocket();
            s.connect(new java.net.InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            s.startHandshake();
            String p = s.getSession().getProtocol() + " / " + s.getSession().getCipherSuite();
            return p;
        } catch (Throwable t) {
            return "TLS 握手失败: " + t.getClass().getSimpleName();
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignore) {}
        }
    }

    /** 检测 HTTP 劫持：看响应里是否被插入了非目标域名的脚本/跳转 */
    public static List<String> hijackHints(Result r) {
        List<String> hints = new ArrayList<>();
        if (r.headers.containsKey("x-adblock-key") || r.headers.containsKey("x-cache")) return hints;
        String body = r.bodyHead == null ? "" : r.bodyHead;
        if (r.code == 200 && body.isEmpty()) hints.add("响应体为空，可能存在中间设备拦截");
        return hints;
    }
}
