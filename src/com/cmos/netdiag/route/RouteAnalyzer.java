package com.cmos.netdiag.route;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 路测 CSV 自动异常分析器（纯 Java，零 Android 依赖，可离线单测）。
 *
 * 路测结束后自动扫描整份 CSV（支持车机 Wi-Fi cartest / 手机蜂窝 celltest / 切网 switchtest），
 * 给出明确结论：
 * - LEVEL_OK (0)     : 正常，无需深入分析
 * - LEVEL_WARN (1)   : 轻度异常，建议抽查关键时段
 * - LEVEL_SEVERE (2) : 明显异常，建议进一步分析
 *
 * 车机模式会自动拆解 ping_detail，严格区分「车机 Wi-Fi 网关异常」与「车机外网断联」。
 */
public final class RouteAnalyzer {

    public static final int LEVEL_OK = 0;
    public static final int LEVEL_WARN = 1;
    public static final int LEVEL_SEVERE = 2;

    /** 文件列表轻量摘要（供数据页与缓存使用，零 UI 依赖） */
    public static final class FileBadge {
        public final int level;
        public final String mode;
        public final String tag;
        public final String dur;
        public final int severeCount;
        public final int warnCount;
        public final String headline;

        public FileBadge(int level, String mode, String tag, String dur,
                         int severeCount, int warnCount, String headline) {
            this.level = level;
            this.mode = mode == null ? "" : mode;
            this.tag = tag == null ? "" : tag;
            this.dur = dur == null ? "" : dur;
            this.severeCount = severeCount;
            this.warnCount = warnCount;
            this.headline = headline == null ? "" : headline;
        }

        public String modeShort() {
            if ("CAR".equals(mode)) return "车机";
            if ("CELL".equals(mode)) return "蜂窝";
            if ("SWITCH".equals(mode)) return "切网";
            return "路测";
        }

        public String statusLabel() {
            if (level == LEVEL_SEVERE) {
                return "严重" + severeCount + (warnCount > 0 ? "/关注" + warnCount : "");
            }
            if (level == LEVEL_WARN) {
                return "关注" + warnCount;
            }
            return "正常";
        }

        public String serialize() {
            return level + "\t" + esc(mode) + "\t" + esc(tag) + "\t" + esc(dur)
                    + "\t" + severeCount + "\t" + warnCount + "\t" + esc(headline);
        }

        public static FileBadge deserialize(String raw) {
            if (raw == null || raw.isEmpty()) return null;
            String[] p = raw.split("\t", -1);
            if (p.length < 7) return null;
            try {
                return new FileBadge(
                        Integer.parseInt(p[0]), p[1], p[2], p[3],
                        Integer.parseInt(p[4]), Integer.parseInt(p[5]), p[6]);
            } catch (Throwable ignore) {
                return null;
            }
        }

        private static String esc(String s) {
            if (s == null) return "";
            return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
        }
    }

    private static final ConcurrentHashMap<String, FileBadge> BADGE_CACHE = new ConcurrentHashMap<>();

    public static String cacheKeyOf(File f) {
        if (f == null) return "";
        return f.getName() + "|" + f.length() + "|" + f.lastModified();
    }

    public static FileBadge peekBadge(File f) {
        if (f == null) return null;
        return BADGE_CACHE.get(cacheKeyOf(f));
    }

    public static void putBadge(File f, FileBadge b) {
        if (f == null || b == null) return;
        if (BADGE_CACHE.size() > 256) BADGE_CACHE.clear();
        BADGE_CACHE.put(cacheKeyOf(f), b);
    }

    public static FileBadge badgeFromSummary(Summary s) {
        String dur = "SWITCH".equals(s.mode)
                ? (s.totalRows + "条")
                : (s.durationSec > 0 ? s.durationText() : (s.totalRows + "行"));
        String hl = s.findings.isEmpty() ? "" : s.findings.get(0).title;
        return new FileBadge(s.level, s.mode, s.tag, dur, s.severeCount, s.warnCount, hl);
    }

    public static FileBadge badgeOf(File f) {
        if (f == null || !f.isFile()) return null;
        String key = cacheKeyOf(f);
        FileBadge hit = BADGE_CACHE.get(key);
        if (hit != null) return hit;
        Summary s = analyze(f);
        FileBadge b = badgeFromSummary(s);
        putBadge(f, b);
        return b;
    }

    public static final class Finding {
        public final int level;
        public final String category;
        public final String title;
        public final String detail;

        public Finding(int level, String category, String title, String detail) {
            this.level = level;
            this.category = category;
            this.title = title;
            this.detail = detail;
        }
    }

    public static final class MarkItem {
        public final String time;
        public final String label;
        public final String coord;

        public MarkItem(String time, String label, String coord) {
            this.time = time;
            this.label = label;
            this.coord = coord == null ? "" : coord;
        }
    }

    public static final class SwitchDirStat {
        public final String label;
        public final int count;
        public final long avgMs;
        public final long minMs;
        public final long maxMs;

        public SwitchDirStat(String label, int count, long avgMs, long minMs, long maxMs) {
            this.label = label;
            this.count = count;
            this.avgMs = avgMs;
            this.minMs = minMs;
            this.maxMs = maxMs;
        }
    }

    public static final class Summary {
        public File file;
        public String fileName = "";
        public String mode = "";     // CAR / CELL / SWITCH
        public String tag = "";
        public String ssid = "";
        public String model = "";
        public long startMs;
        public long endMs;
        public long durationSec;
        public int totalRows;

        public int level = LEVEL_OK;
        public String verdictTitle = "路测正常 · 无需深入分析";
        public String verdictSub = "信号、连通性、时延与吞吐均未发现明显异常";
        public int severeCount;
        public int warnCount;

        public String metricSignal = "-";
        public String metricExtPing = "-";
        public String metricGwPing = "-";
        public String metricSpeed = "-";
        public String metricMobility = "-";

        public final List<Finding> findings = new ArrayList<>();
        public final List<MarkItem> marks = new ArrayList<>();
        public final List<SwitchDirStat> switchDirs = new ArrayList<>();

        public String modeLabel() {
            if ("CAR".equals(mode)) return "车机 Wi-Fi";
            if ("CELL".equals(mode)) return "手机蜂窝";
            if ("SWITCH".equals(mode)) return "切网断网测试";
            return "路测";
        }

        public String timeRangeText() {
            if (startMs <= 0) return "-";
            SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.US);
            if (endMs <= startMs) return tf.format(new Date(startMs));
            return tf.format(new Date(startMs)) + " ~ " + tf.format(new Date(endMs));
        }

        public String durationText() {
            long s = Math.max(0, durationSec);
            if (s >= 3600) {
                return String.format(Locale.US, "%d小时%d分%02d秒", s / 3600, (s % 3600) / 60, s % 60);
            }
            if (s >= 60) {
                return String.format(Locale.US, "%d分%02d秒", s / 60, s % 60);
            }
            return s + "秒";
        }

        public String headline() {
            if (findings.isEmpty()) return verdictSub;
            StringBuilder sb = new StringBuilder();
            int n = Math.min(2, findings.size());
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append("；");
                sb.append(findings.get(i).title);
            }
            if (findings.size() > n) sb.append(" 等 ").append(findings.size()).append(" 项");
            return sb.toString();
        }

        /** 生成可直接粘贴到微信/企微群的纯文本路测总结 */
        public String toPlainText() {
            StringBuilder sb = new StringBuilder();
            String badge = level == LEVEL_SEVERE ? "🔴" : (level == LEVEL_WARN ? "🟡" : "🟢");
            sb.append("【C-Link 路测异常总结】\n");
            sb.append("结论：").append(badge).append(" ").append(verdictTitle).append('\n');
            sb.append("模式：").append(modeLabel());
            if (!tag.isEmpty()) sb.append(" ｜ 标签：").append(tag);
            if (!ssid.isEmpty()) sb.append(" ｜ 热点：").append(ssid);
            sb.append('\n');
            sb.append("时间：").append(timeRangeText())
                    .append("（").append(durationText()).append("，").append(totalRows).append(" 行）\n");
            if (!"-".equals(metricSignal)) sb.append("信号：").append(metricSignal).append('\n');
            if (!"-".equals(metricExtPing)) {
                sb.append("SWITCH".equals(mode) ? "切网：" : "外网：").append(metricExtPing).append('\n');
            }
            if ("CAR".equals(mode) && !"-".equals(metricGwPing)) {
                sb.append("网关：").append(metricGwPing).append('\n');
            }
            if (!"-".equals(metricSpeed)) sb.append("测速：").append(metricSpeed).append('\n');
            if (!"-".equals(metricMobility)) sb.append("稳定：").append(metricMobility).append('\n');
            if (!switchDirs.isEmpty()) {
                sb.append("按切换方向分组（最慢排前）：\n");
                for (SwitchDirStat d : switchDirs) {
                    sb.append(String.format(Locale.US, "  %s：%d次 ｜ 均值 %.2fs ｜ 最短 %.2fs ｜ 最长 %.2fs\n",
                            d.label, d.count, d.avgMs / 1000.0, d.minMs / 1000.0, d.maxMs / 1000.0));
                }
            }
            sb.append("------------------------------\n");
            if (findings.isEmpty()) {
                sb.append("✓ 未发现明显异常，可免去逐行排查。\n");
            } else {
                sb.append("异常清单（严重 ").append(severeCount).append(" / 关注 ").append(warnCount).append("）：\n");
                for (Finding f : findings) {
                    sb.append(f.level == LEVEL_SEVERE ? "[严重] " : "[关注] ")
                            .append(f.title).append('\n');
                    if (f.detail != null && !f.detail.isEmpty()) {
                        sb.append("  ").append(f.detail).append('\n');
                    }
                }
            }
            if (!marks.isEmpty()) {
                sb.append("------------------------------\n");
                sb.append("人工打点（").append(marks.size()).append(" 处）：");
                for (int i = 0; i < Math.min(8, marks.size()); i++) {
                    if (i > 0) sb.append("、");
                    MarkItem m = marks.get(i);
                    sb.append(m.time).append(" ").append(m.label);
                    if (!m.coord.isEmpty()) sb.append(" @").append(m.coord);
                }
                if (marks.size() > 8) sb.append(" 等");
                sb.append('\n');
            }
            if (!fileName.isEmpty()) sb.append("文件：").append(fileName);
            return sb.toString();
        }
    }

    private static final class Span {
        long startTs;
        long endTs;
        int count;
        String coord = "";

        Span(long ts, String coord) {
            this.startTs = ts;
            this.endTs = ts;
            this.count = 1;
            this.coord = coord == null ? "" : coord;
        }

        long sec() {
            return Math.max(1, (endTs - startTs + 500) / 1000);
        }
    }

    private RouteAnalyzer() {}

    public static Summary analyze(File file) {
        Summary sum = new Summary();
        if (file == null) return sum;
        sum.file = file;
        sum.fileName = file.getName();
        if (!file.exists() || file.length() == 0) {
            sum.level = LEVEL_WARN;
            sum.verdictTitle = "空文件 · 无法分析";
            sum.verdictSub = "日志文件为空或不存在";
            return sum;
        }
        if (file.getName().startsWith("switchtest_")) {
            return analyzeSwitch(file, sum);
        }
        return analyzeRoute(file, sum);
    }

    // ---------------- 路测 CSV（cartest / celltest）分析 ----------------

    private static Summary analyzeRoute(File file, Summary sum) {
        SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.US);

        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
            String headerLine = br.readLine();
            if (headerLine == null) return sum;
            String[] hdr = headerLine.split(";", -1);
            Map<String, Integer> col = new HashMap<>();
            for (int i = 0; i < hdr.length; i++) {
                col.put(hdr[i].trim(), i);
            }

            int iTs = idx(col, "ts_ms");
            int iModel = idx(col, "model");
            int iCase = idx(col, "case");
            int iMode = idx(col, "mode");
            int iNetType = idx(col, "net_type");
            int iDataState = idx(col, "data_state");
            int iSvcReg = idx(col, "svc_reg");
            int iSvcTech = idx(col, "svc_tech");
            int iRsrp = idx(col, "rsrp");
            int iSinr = idx(col, "sinr");
            int iRssi = idx(col, "rssi");
            int iLat = idx(col, "lat");
            int iLon = idx(col, "lon");
            int iDl = idx(col, "dl_mbps");
            int iUl = idx(col, "ul_mbps");
            int iPingAvg = idx(col, "ping_avg");
            int iPingLoss = idx(col, "ping_loss");
            int iPingDetail = idx(col, "ping_detail");
            int iEvent = idx(col, "event");
            int iSsid = idx(col, "ssid");
            int iGwRtt = idx(col, "gw_rtt");
            int iGwLoss = idx(col, "gw_loss");

            boolean isCar = file.getName().startsWith("cartest_");
            sum.mode = isCar ? "CAR" : "CELL";

            long prevTs = 0;
            int gapCount = 0;
            long maxGapSec = 0;
            List<String> gapTimes = new ArrayList<>();

            int restartCount = 0;
            int gpsTotal = 0, gpsValid = 0;
            String recentCoord = "";
            long recentCoordTs = 0;

            // 信号统计
            List<Integer> sigVals = new ArrayList<>();
            int weakSig = 0, extremeSig = 0;
            int worstSig = 0;
            long worstSigTs = 0;
            String worstSigCoord = "";
            int sinrTotal = 0, poorSinr = 0;

            // 制式 / 切换统计
            int periodicRows = 0, nrRows = 0, lteRows = 0, lowTechRows = 0;
            int techChanges = 0, techDowngrades = 0, cellChanges = 0;

            // 断联/脱网区间
            List<Span> wifiDownSpans = new ArrayList<>();
            Span curWifiDown = null;
            List<Span> cellDownSpans = new ArrayList<>();
            Span curCellDown = null;

            // 外网 Ping 统计（按每轮解析 ping_detail）
            int extRounds = 0, extFailRounds = 0, extHighLossRounds = 0, extHighRttRounds = 0;
            double extRttSum = 0, extRttMax = 0, extLossSum = 0;
            int extRttCount = 0;
            List<Double> extRtts = new ArrayList<>();
            List<Span> extOutageSpans = new ArrayList<>();
            Span curExtOutage = null;
            long lastPingTs = 0;
            List<Long> pingGaps = new ArrayList<>();
            long estPingPeriodMs = 10_000L;

            // 车机网关 Ping 统计
            int gwRounds = 0, gwLossRounds = 0, gwHighRttRounds = 0;
            double gwRttSum = 0, gwRttMax = 0, gwLossSum = 0;
            int gwRttCount = 0;

            // 测速统计
            int speedTotal = 0, speedFail = 0, speedLeakedNoWifi = 0;
            List<Double> dlVals = new ArrayList<>();
            List<Double> ulVals = new ArrayList<>();
            int lowDlCount = 0, lowUlCount = 0;
            double minDlSeen = Double.NaN, minUlSeen = Double.NaN;
            String minDlLoc = "", minUlLoc = "";
            List<String> speedFailTimes = new ArrayList<>();

            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                String[] f = line.split(";", -1);
                long ts = parseLong(val(f, iTs));
                if (ts <= 0) continue;

                sum.totalRows++;
                if (sum.startMs == 0 || ts < sum.startMs) sum.startMs = ts;
                if (ts > sum.endMs) sum.endMs = ts;

                if (sum.model.isEmpty()) sum.model = val(f, iModel);
                if (sum.tag.isEmpty()) sum.tag = val(f, iCase);
                String rowMode = val(f, iMode);
                if ("CAR".equals(rowMode)) {
                    isCar = true;
                    sum.mode = "CAR";
                } else if ("CELL".equals(rowMode)) {
                    isCar = false;
                    sum.mode = "CELL";
                }
                if (sum.ssid.isEmpty()) sum.ssid = val(f, iSsid);

                // 提取当前行坐标（若当前行无坐标，容许沿用 30 秒内最近有效 GPS 点）
                String rowCoord = fmtCoord(val(f, iLat), val(f, iLon));
                if (!rowCoord.isEmpty()) {
                    recentCoord = rowCoord;
                    recentCoordTs = ts;
                } else if (!recentCoord.isEmpty() && ts >= recentCoordTs && (ts - recentCoordTs) <= 30_000L) {
                    rowCoord = recentCoord;
                }

                // 采样断档检查
                if (prevTs > 0 && ts - prevTs > 12_000L) {
                    gapCount++;
                    long gs = (ts - prevTs) / 1000L;
                    if (gs > maxGapSec) maxGapSec = gs;
                    if (gapTimes.size() < 4) {
                        gapTimes.add(tf.format(new Date(prevTs)) + " 断档" + gs + "s");
                    }
                }
                if (ts > prevTs) prevTs = ts;

                String ev = val(f, iEvent);
                if (ev.contains("SERVICE_RESTARTED")) restartCount++;

                // 人工打点收集
                if (ev.contains("MARK")) {
                    for (String part : ev.split("\\+")) {
                        if (part.startsWith("MARK")) {
                            sum.marks.add(new MarkItem(tf.format(new Date(ts)), part, rowCoord));
                        }
                    }
                }

                // 切换事件统计
                if (ev.contains("TECH_CHANGE")) {
                    techChanges++;
                    if (isTechDowngrade(ev)) techDowngrades++;
                }
                if (ev.contains("CELL_CHANGE")) {
                    cellChanges++;
                }

                boolean isPingRow = ev.contains("PING");
                boolean isSpeedRow = ev.contains("SPEED");
                boolean isPeriodic = !isPingRow && !isSpeedRow && !ev.contains("MARK") && !ev.contains("AUTO_OUTAGE");

                if (isPeriodic) {
                    periodicRows++;
                    gpsTotal++;
                    if (!val(f, iLat).isEmpty() && !val(f, iLon).isEmpty()) gpsValid++;

                    if (isCar) {
                        boolean wifiDown = ev.contains("NO_WIFI") || ev.contains("WIFI_LOST")
                                || (val(f, iRssi).isEmpty() && !"CONNECTED".equals(val(f, iDataState)));
                        if (wifiDown) {
                            curWifiDown = appendSpan(wifiDownSpans, curWifiDown, ts, 4_000L, rowCoord);
                        } else {
                            curWifiDown = null;
                            int rssi = parseInt(val(f, iRssi), 0);
                            if (rssi < 0 && rssi > -120) {
                                sigVals.add(rssi);
                                if (worstSig == 0 || rssi < worstSig) {
                                    worstSig = rssi;
                                    worstSigTs = ts;
                                    worstSigCoord = rowCoord;
                                }
                                if (rssi < -75) weakSig++;
                                if (rssi < -85) extremeSig++;
                            }
                        }
                    } else {
                        String reg = val(f, iSvcReg);
                        String ds = val(f, iDataState);
                        String nt = val(f, iNetType);
                        boolean cellDown = (!reg.isEmpty() && !"IN_SERVICE".equals(reg))
                                || "DISCONNECTED".equals(ds) || "SUSPENDED".equals(ds);
                        if (cellDown) {
                            curCellDown = appendSpan(cellDownSpans, curCellDown, ts, 4_000L, rowCoord);
                        } else {
                            curCellDown = null;
                        }
                        if ("5G".equals(nt) || val(f, iSvcTech).contains("NR")) nrRows++;
                        else if ("4G".equals(nt) || "LTE".equals(nt)) lteRows++;
                        else if (!nt.isEmpty()) lowTechRows++;

                        int rsrp = parseInt(val(f, iRsrp), 0);
                        if (rsrp < -30 && rsrp > -150) {
                            sigVals.add(rsrp);
                            if (worstSig == 0 || rsrp < worstSig) {
                                worstSig = rsrp;
                                worstSigTs = ts;
                                worstSigCoord = rowCoord;
                            }
                            if (rsrp < -110) weakSig++;
                            if (rsrp < -118) extremeSig++;
                        }
                        int sinr = parseInt(val(f, iSinr), -999);
                        if (sinr > -30 && sinr < 50) {
                            sinrTotal++;
                            if (sinr < 0) poorSinr++;
                        }
                    }
                }

                // Ping 轮次分析（拆解 ping_detail，区分网关 vs 外网）
                if (isPingRow) {
                    if (lastPingTs > 0 && ts > lastPingTs) {
                        long dt = ts - lastPingTs;
                        if (dt >= 2_000L && dt <= 60_000L) pingGaps.add(dt);
                    }
                    lastPingTs = ts;

                    String detail = val(f, iPingDetail);
                    double gwRtt = parseDouble(val(f, iGwRtt));
                    double gwLoss = parseDouble(val(f, iGwLoss));
                    double pAvg = parseDouble(val(f, iPingAvg));
                    double pLoss = parseDouble(val(f, iPingLoss));

                    List<Double> roundExtRtts = new ArrayList<>();
                    List<Double> roundExtLosses = new ArrayList<>();
                    List<Double> roundGwRtts = new ArrayList<>();
                    List<Double> roundGwLosses = new ArrayList<>();

                    if (!detail.isEmpty()) {
                        for (String item : detail.split("\\|")) {
                            int colon = item.lastIndexOf(':');
                            if (colon <= 0 || colon >= item.length() - 1) continue;
                            String host = item.substring(0, colon).trim();
                            String rest = item.substring(colon + 1).trim();
                            int slash = rest.indexOf('/');
                            if (slash < 0) continue;
                            double rtt = parseDouble(rest.substring(0, slash));
                            double loss = parseDouble(rest.substring(slash + 1).replace("%", ""));
                            boolean isGwTarget = isCar && isPrivateIp(host);
                            if (isGwTarget) {
                                if (!Double.isNaN(rtt)) roundGwRtts.add(rtt);
                                if (!Double.isNaN(loss)) roundGwLosses.add(loss);
                            } else {
                                if (!Double.isNaN(rtt)) roundExtRtts.add(rtt);
                                if (!Double.isNaN(loss)) roundExtLosses.add(loss);
                            }
                        }
                    }

                    // 网关统计（CAR 模式）
                    if (isCar) {
                        double gLoss = !Double.isNaN(gwLoss) ? gwLoss : avgOf(roundGwLosses);
                        double gRtt = !Double.isNaN(gwRtt) ? gwRtt : avgOf(roundGwRtts);
                        if (!Double.isNaN(gLoss) || !Double.isNaN(gRtt)) {
                            gwRounds++;
                            if (!Double.isNaN(gLoss)) {
                                gwLossSum += gLoss;
                                if (gLoss > 0) gwLossRounds++;
                            }
                            if (!Double.isNaN(gRtt)) {
                                gwRttSum += gRtt;
                                gwRttCount++;
                                if (gRtt > gwRttMax) gwRttMax = gRtt;
                                if (gRtt > 50.0) gwHighRttRounds++;
                            }
                        }
                    }

                    // 外网统计（CAR 模式优先取 ping_detail 中公网目标；CELL 模式回退 ping_avg/ping_loss）
                    double eLoss;
                    double eRtt;
                    boolean allExtDead;
                    if (!roundExtLosses.isEmpty()) {
                        eLoss = avgOf(roundExtLosses);
                        eRtt = avgOf(roundExtRtts);
                        allExtDead = true;
                        for (double lv : roundExtLosses) {
                            if (lv < 99.5) {
                                allExtDead = false;
                                break;
                            }
                        }
                    } else if (!isCar) {
                        eLoss = Double.isNaN(pLoss) ? (ev.contains("PING_FAIL") ? 100.0 : Double.NaN) : pLoss;
                        eRtt = pAvg;
                        allExtDead = ev.contains("PING_FAIL") || (!Double.isNaN(eLoss) && eLoss >= 99.5);
                    } else if (ev.contains("PING_FAIL")) {
                        eLoss = 100.0;
                        eRtt = Double.NaN;
                        allExtDead = true;
                    } else {
                        eLoss = Double.NaN;
                        eRtt = Double.NaN;
                        allExtDead = false;
                    }

                    if (!Double.isNaN(eLoss) || !Double.isNaN(eRtt)) {
                        extRounds++;
                        if (!Double.isNaN(eLoss)) {
                            extLossSum += eLoss;
                            if (eLoss >= 20.0) extHighLossRounds++;
                        }
                        if (!Double.isNaN(eRtt)) {
                            extRttSum += eRtt;
                            extRttCount++;
                            extRtts.add(eRtt);
                            if (eRtt > extRttMax) extRttMax = eRtt;
                            if (eRtt > 150.0) extHighRttRounds++;
                        }
                        if (allExtDead) {
                            extFailRounds++;
                            curExtOutage = appendSpan(extOutageSpans, curExtOutage, ts,
                                    Math.max(15_000L, estPingPeriodMs * 2 + 5_000L), rowCoord);
                        } else {
                            curExtOutage = null;
                        }
                    }
                }

                // 测速轮次分析
                if (isSpeedRow) {
                    speedTotal++;
                    String locTag = tf.format(new Date(ts)) + (rowCoord.isEmpty() ? "" : (" @" + rowCoord));
                    if (ev.contains("SPEED_FAIL")) {
                        speedFail++;
                        if (speedFailTimes.size() < 4) speedFailTimes.add(locTag);
                    } else {
                        if (isCar && ev.contains("NO_WIFI")) {
                            speedLeakedNoWifi++;
                        }
                        double dl = parseDouble(val(f, iDl));
                        double ul = parseDouble(val(f, iUl));
                        if (!Double.isNaN(dl)) {
                            dlVals.add(dl);
                            if (dl < 10.0) lowDlCount++;
                            if (Double.isNaN(minDlSeen) || dl < minDlSeen) {
                                minDlSeen = dl;
                                minDlLoc = locTag;
                            }
                        }
                        if (!Double.isNaN(ul)) {
                            ulVals.add(ul);
                            if (ul < 3.0) lowUlCount++;
                            if (Double.isNaN(minUlSeen) || ul < minUlSeen) {
                                minUlSeen = ul;
                                minUlLoc = locTag;
                            }
                        }
                        if (Double.isNaN(dl) && Double.isNaN(ul)) {
                            speedFail++;
                            if (speedFailTimes.size() < 4) speedFailTimes.add(locTag);
                        }
                    }
                }
            }

            sum.durationSec = sum.endMs > sum.startMs ? (sum.endMs - sum.startMs) / 1000L : 0;
            if (!pingGaps.isEmpty()) {
                Collections.sort(pingGaps);
                estPingPeriodMs = pingGaps.get(pingGaps.size() / 2);
            }

            // ---------------- 汇总指标文本 ----------------
            if (!sigVals.isEmpty()) {
                Collections.sort(sigVals);
                long sSum = 0;
                for (int v : sigVals) sSum += v;
                int avg = (int) Math.round(sSum * 1.0 / sigVals.size());
                int p10 = sigVals.get(Math.max(0, (int) (sigVals.size() * 0.10)));
                int worst = sigVals.get(0);
                sum.metricSignal = String.format(Locale.US, "%d dBm (P10 %d / 最差 %d)", avg, p10, worst);
            }

            if (extRounds > 0) {
                double avgLoss = extLossSum / extRounds;
                String rttPart = extRttCount > 0
                        ? String.format(Locale.US, "%.0f ms", extRttSum / extRttCount) : "全断";
                sum.metricExtPing = String.format(Locale.US, "%s · 丢包 %.1f%% (%d轮)",
                        rttPart, avgLoss, extRounds);
            }

            if (isCar && gwRounds > 0) {
                double avgGwLoss = gwLossSum / gwRounds;
                String gRttPart = gwRttCount > 0
                        ? String.format(Locale.US, "%.0f ms", gwRttSum / gwRttCount) : "失败";
                sum.metricGwPing = String.format(Locale.US, "%s · 丢包 %.1f%%", gRttPart, avgGwLoss);
            }

            if (speedTotal > 0) {
                String dlStr = dlVals.isEmpty() ? "-" : String.format(Locale.US, "%.1f", avgOf(dlVals));
                String ulStr = ulVals.isEmpty() ? "-" : String.format(Locale.US, "%.1f", avgOf(ulVals));
                sum.metricSpeed = "↓" + dlStr + " / ↑" + ulStr + " Mbps"
                        + (speedFail > 0 ? " (失败" + speedFail + "/" + speedTotal + ")" : " (" + speedTotal + "轮)");
            }

            if (isCar) {
                long downSec = totalSpanSec(wifiDownSpans);
                double onlinePct = sum.durationSec > 0
                        ? Math.max(0, 100.0 * (sum.durationSec - downSec) / sum.durationSec)
                        : (wifiDownSpans.isEmpty() ? 100.0 : 0.0);
                sum.metricMobility = String.format(Locale.US, "Wi-Fi在线 %.1f%% · 断联 %d 次",
                        onlinePct, wifiDownSpans.size());
            } else if (periodicRows > 0) {
                double nrPct = 100.0 * nrRows / periodicRows;
                sum.metricMobility = String.format(Locale.US, "5G %.0f%% · 切小区 %d · 切制式 %d",
                        nrPct, cellChanges, techChanges);
            }

            // ---------------- 异常规则判定 ----------------

            // 1. 车机 Wi-Fi 断联
            if (isCar && !wifiDownSpans.isEmpty()) {
                long totalDown = totalSpanSec(wifiDownSpans);
                long maxDown = maxSpanSec(wifiDownSpans);
                int lv = (maxDown >= 5 || totalDown >= 10) ? LEVEL_SEVERE : LEVEL_WARN;
                sum.findings.add(new Finding(lv, "Wi-Fi断联",
                        String.format(Locale.US, "车机 Wi-Fi 断联 %d 次（累计 %ds，最长 %ds）",
                                wifiDownSpans.size(), totalDown, maxDown),
                        "发生时段：" + formatSpans(wifiDownSpans, tf)));
            }

            // 2. 蜂窝脱网 / 数据断开
            if (!isCar && !cellDownSpans.isEmpty()) {
                long totalDown = totalSpanSec(cellDownSpans);
                long maxDown = maxSpanSec(cellDownSpans);
                int lv = (maxDown >= 5 || totalDown >= 10) ? LEVEL_SEVERE : LEVEL_WARN;
                sum.findings.add(new Finding(lv, "蜂窝脱网",
                        String.format(Locale.US, "蜂窝无服务/断数据 %d 次（累计 %ds，最长 %ds）",
                                cellDownSpans.size(), totalDown, maxDown),
                        "发生时段：" + formatSpans(cellDownSpans, tf)));
            }

            // 3. 外网全断 / 高丢包 / 高时延
            if (extRounds > 0) {
                double avgLoss = extLossSum / extRounds;
                if (extFailRounds > 0) {
                    long estSec = Math.max(extFailRounds * (estPingPeriodMs / 1000L), totalSpanSec(extOutageSpans));
                    String who = isCar ? "车机外网全断" : "外网 Ping 全丢";
                    sum.findings.add(new Finding(LEVEL_SEVERE, "外网断联",
                            String.format(Locale.US, "%s %d 段（共 %d/%d 轮 100%% 丢包，约 %ds）",
                                    who, extOutageSpans.size(), extFailRounds, extRounds, estSec),
                            "发生时段：" + formatSpans(extOutageSpans, tf)
                                    + (isCar && gwLossRounds == 0 ? "（同期车机网关正常，属车机蜂窝/外网侧断联）" : "")));
                } else if (avgLoss >= 10.0) {
                    sum.findings.add(new Finding(LEVEL_SEVERE, "外网高丢包",
                            String.format(Locale.US, "外网平均丢包率 %.1f%%（高丢包 %d/%d 轮）",
                                    avgLoss, extHighLossRounds, extRounds),
                            "平均外网丢包超过 10%，链路存在明显丢包抖动"));
                } else if (avgLoss >= 3.0 || (extHighLossRounds >= 2)) {
                    sum.findings.add(new Finding(LEVEL_WARN, "外网丢包",
                            String.format(Locale.US, "外网存在丢包 %.1f%%（%d/%d 轮 ≥20%% 丢包）",
                                    avgLoss, extHighLossRounds, extRounds),
                            "建议结合对应时刻信号与切换事件核查"));
                }

                if (extRttCount >= 3) {
                    Collections.sort(extRtts);
                    double p95 = extRtts.get(Math.min(extRtts.size() - 1, (int) Math.ceil(extRtts.size() * 0.95) - 1));
                    double highRatio = 100.0 * extHighRttRounds / extRttCount;
                    if (highRatio >= 15.0 || p95 > 250.0) {
                        sum.findings.add(new Finding(LEVEL_WARN, "外网高延迟",
                                String.format(Locale.US, "外网时延偏高（P95 %.0fms / 最大 %.0fms）", p95, extRttMax),
                                String.format(Locale.US, "共有 %d/%d 轮外网延迟 > 150ms（占比 %.0f%%）",
                                        extHighRttRounds, extRttCount, highRatio)));
                    }
                }
            }

            // 4. 车机 Wi-Fi 网关异常（仅 CAR 模式）
            if (isCar && gwRounds > 0) {
                double avgGwLoss = gwLossSum / gwRounds;
                double avgGwRtt = gwRttCount > 0 ? gwRttSum / gwRttCount : Double.NaN;
                if (avgGwLoss >= 5.0 || gwLossRounds >= 3) {
                    sum.findings.add(new Finding(LEVEL_SEVERE, "车机网关异常",
                            String.format(Locale.US, "车机网关丢包 %.1f%%（%d/%d 轮出现丢包）",
                                    avgGwLoss, gwLossRounds, gwRounds),
                            "手机到车机热点本身丢包，可能为热点拥塞/射频干扰或车机 Wi-Fi 卡顿"));
                } else if ((!Double.isNaN(avgGwRtt) && avgGwRtt > 50.0) || gwHighRttRounds >= 3) {
                    sum.findings.add(new Finding(LEVEL_WARN, "车机网关高延迟",
                            String.format(Locale.US, "车机网关时延偏高（均值 %.0fms / 最大 %.0fms）",
                                    Double.isNaN(avgGwRtt) ? 0 : avgGwRtt, gwRttMax),
                            String.format(Locale.US, "有 %d/%d 轮网关延迟 > 50ms", gwHighRttRounds, gwRounds)));
                }
            }

            // 5. 信号覆盖质量
            if (!sigVals.isEmpty()) {
                double weakPct = 100.0 * weakSig / sigVals.size();
                double extPct = 100.0 * extremeSig / sigVals.size();
                String worstLoc = worstSigTs > 0
                        ? ("（" + tf.format(new Date(worstSigTs))
                        + (worstSigCoord.isEmpty() ? "" : (" @" + worstSigCoord)) + "）")
                        : "";
                if (!isCar) {
                    if (extPct >= 10.0 || weakPct >= 30.0) {
                        sum.findings.add(new Finding(LEVEL_SEVERE, "弱信号覆盖",
                                String.format(Locale.US, "蜂窝弱信号占比 %.1f%%（极弱 < -118dBm 占 %.1f%%）",
                                        weakPct, extPct),
                                "有效 RSRP 采样 " + sigVals.size() + " 次，最差 " + sigVals.get(0) + " dBm" + worstLoc));
                    } else if (weakPct >= 15.0) {
                        sum.findings.add(new Finding(LEVEL_WARN, "弱信号覆盖",
                                String.format(Locale.US, "局部蜂窝弱信号（< -110dBm 占比 %.1f%%）", weakPct),
                                "最差 RSRP " + sigVals.get(0) + " dBm" + worstLoc));
                    }
                    if (sinrTotal >= 10) {
                        double poorPct = 100.0 * poorSinr / sinrTotal;
                        if (poorPct >= 20.0) {
                            sum.findings.add(new Finding(LEVEL_WARN, "信号干扰",
                                    String.format(Locale.US, "蜂窝 SINR < 0dB 占比 %.1f%%（%d/%d）",
                                            poorPct, poorSinr, sinrTotal),
                                    "存在较明显同频干扰或边缘覆盖"));
                        }
                    }
                } else if (weakPct >= 20.0) {
                    sum.findings.add(new Finding(LEVEL_WARN, "热点信号弱",
                            String.format(Locale.US, "车机 Wi-Fi 弱信号（< -75dBm）占比 %.1f%%", weakPct),
                            "最差 RSSI " + sigVals.get(0) + " dBm" + worstLoc));
                }
            }

            // 6. 制式回落 / 频繁切换（CELL 模式）
            if (!isCar && sum.durationSec >= 30) {
                double per10Min = sum.durationSec > 0 ? (600.0 / Math.max(60, sum.durationSec)) : 1.0;
                double cellRate10m = cellChanges * per10Min;
                if (techDowngrades >= 3 || (techChanges >= 6 && sum.durationSec < 1800)) {
                    sum.findings.add(new Finding(LEVEL_WARN, "频繁切制式",
                            String.format(Locale.US, "制式切换 %d 次（含 5G 回落/降级 %d 次）",
                                    techChanges, techDowngrades),
                            "可排查 5G 边缘回落或重选导致的业务卡顿"));
                }
                if (cellChanges >= 10 && cellRate10m >= 15.0) {
                    sum.findings.add(new Finding(LEVEL_WARN, "频繁切小区",
                            String.format(Locale.US, "小区切换 %d 次（折合 %.0f 次/10分钟）",
                                    cellChanges, cellRate10m),
                            "切换频度较高，建议核查是否存在乒乓切换"));
                }
            }

            // 7. 测速异常
            if (speedTotal > 0) {
                double failRatio = 100.0 * speedFail / speedTotal;
                double minDl = dlVals.isEmpty() ? Double.NaN : Collections.min(dlVals);
                double minUl = ulVals.isEmpty() ? Double.NaN : Collections.min(ulVals);
                if (speedFail >= 2 || (speedFail >= 1 && failRatio >= 50.0)) {
                    sum.findings.add(new Finding(LEVEL_SEVERE, "测速失败",
                            String.format(Locale.US, "定时测速失败 %d/%d 轮（%.0f%%）",
                                    speedFail, speedTotal, failRatio),
                            "失败时刻：" + join(speedFailTimes, "、")));
                } else if (speedFail == 1) {
                    sum.findings.add(new Finding(LEVEL_WARN, "测速失败",
                            String.format(Locale.US, "定时测速失败 1/%d 轮", speedTotal),
                            "失败时刻：" + join(speedFailTimes, "、")));
                }
                if ((!Double.isNaN(minDl) && minDl < 2.0) || (!Double.isNaN(minUl) && minUl < 1.0)) {
                    String loc = !minDlLoc.isEmpty() ? ("发生位置：" + minDlLoc) : "速率接近中断，建议结合信号与丢包排查";
                    sum.findings.add(new Finding(LEVEL_SEVERE, "极低速率",
                            String.format(Locale.US, "出现极低速率（最低 ↓%s / ↑%s Mbps）",
                                    Double.isNaN(minDl) ? "-" : String.format(Locale.US, "%.1f", minDl),
                                    Double.isNaN(minUl) ? "-" : String.format(Locale.US, "%.1f", minUl)),
                            loc));
                } else if (lowDlCount > 0 || lowUlCount > 0) {
                    String loc = !minDlLoc.isEmpty() ? (" · 最低点 " + minDlLoc)
                            : (!minUlLoc.isEmpty() ? (" · 最低点 " + minUlLoc) : "");
                    sum.findings.add(new Finding(LEVEL_WARN, "速率偏低",
                            String.format(Locale.US, "局部速率偏低（最低 ↓%s / ↑%s Mbps）",
                                    Double.isNaN(minDl) ? "-" : String.format(Locale.US, "%.1f", minDl),
                                    Double.isNaN(minUl) ? "-" : String.format(Locale.US, "%.1f", minUl)),
                            String.format(Locale.US, "下行 <10Mbps 共 %d 轮，上行 <3Mbps 共 %d 轮%s",
                                    lowDlCount, lowUlCount, loc)));
                }
                if (speedLeakedNoWifi > 0) {
                    sum.findings.add(new Finding(LEVEL_WARN, "数据混杂",
                            "有 " + speedLeakedNoWifi + " 轮测速发生在 Wi-Fi 断联期间",
                            "该轮测速可能走了手机蜂窝口，分析吞吐时需剔除"));
                }
            }

            // 8. 数据完整性与采集健康度
            if (gapCount > 0 || restartCount > 0) {
                int lv = (maxGapSec >= 60 || restartCount >= 2) ? LEVEL_SEVERE : LEVEL_WARN;
                sum.findings.add(new Finding(lv, "采集中断",
                        String.format(Locale.US, "采集出现 %d 次时间断档（最长 %ds）%s",
                                gapCount, maxGapSec,
                                restartCount > 0 ? " · 后台重启 " + restartCount + " 次" : ""),
                        gapTimes.isEmpty() ? "请确认省电策略为无限制" : ("断档点：" + join(gapTimes, "、"))));
            }
            if (sum.durationSec >= 60 && gpsTotal >= 20 && gpsValid * 100 / gpsTotal < 50) {
                sum.findings.add(new Finding(LEVEL_WARN, "GPS 缺失",
                        String.format(Locale.US, "GPS 有效定位仅占 %.0f%%（%d/%d）",
                                100.0 * gpsValid / gpsTotal, gpsValid, gpsTotal),
                        "室外路测若定位率过低，地图轨迹将无法还原问题路段"));
            }
            if (sum.durationSec < 20 || sum.totalRows < 10) {
                sum.findings.add(new Finding(LEVEL_WARN, "样本过短",
                        "本次采集仅 " + sum.durationSec + " 秒（" + sum.totalRows + " 行）",
                        "样本时长较短，统计结果仅供参考"));
            }

            finalizeVerdict(sum);
        } catch (Throwable t) {
            sum.level = LEVEL_WARN;
            sum.verdictTitle = "解析异常";
            sum.verdictSub = "读取 CSV 失败：" + t.getClass().getSimpleName();
        }
        return sum;
    }

    // ---------------- 切网断网 CSV（switchtest）分析 ----------------

    private static Summary analyzeSwitch(File file, Summary sum) {
        sum.mode = "SWITCH";
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
            String headerLine = br.readLine();
            if (headerLine == null) return sum;
            String[] hdr = headerLine.split(";", -1);
            Map<String, Integer> col = new HashMap<>();
            for (int i = 0; i < hdr.length; i++) col.put(hdr[i].trim(), i);

            int iTag = idx(col, "tag");
            int iOutMs = idx(col, "outage_ms");
            int iFromIsp = idx(col, "from_isp");
            int iToIsp = idx(col, "to_isp");
            int iSsid = idx(col, "ssid");
            int iWifiDrop = idx(col, "wifi_dropped");
            int iInc = idx(col, "incomplete");
            int iLat = idx(col, "lat");
            int iLon = idx(col, "lon");

            List<Long> durs = new ArrayList<>();
            Map<String, long[]> dirBuckets = new LinkedHashMap<>();
            int wifiDropCnt = 0;
            int incCnt = 0;
            int longCnt = 0;
            List<String> slowCoords = new ArrayList<>();

            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                String[] f = line.split(";", -1);
                sum.totalRows++;
                if (sum.tag.isEmpty()) sum.tag = val(f, iTag);
                if (sum.ssid.isEmpty()) sum.ssid = val(f, iSsid);
                long ms = parseLong(val(f, iOutMs));
                String fromIsp = val(f, iFromIsp);
                String toIsp = val(f, iToIsp);
                boolean inc = "1".equals(val(f, iInc)) || toIsp.contains("未恢复");
                String coord = fmtCoord(val(f, iLat), val(f, iLon));
                if ("1".equals(val(f, iWifiDrop))) wifiDropCnt++;
                if (inc) {
                    incCnt++;
                } else if (ms > 0) {
                    durs.add(ms);
                    String dirKey = switchDirectionLabel(fromIsp, toIsp);
                    long[] acc = dirBuckets.get(dirKey);
                    if (acc == null) {
                        acc = new long[]{0L, 0L, Long.MAX_VALUE, 0L};
                        dirBuckets.put(dirKey, acc);
                    }
                    acc[0]++;
                    acc[1] += ms;
                    if (ms < acc[2]) acc[2] = ms;
                    if (ms > acc[3]) acc[3] = ms;
                    if (ms > 10_000L) {
                        longCnt++;
                        if (!coord.isEmpty() && slowCoords.size() < 4) slowCoords.add("@" + coord);
                    }
                }
            }

            if (!dirBuckets.isEmpty()) {
                for (Map.Entry<String, long[]> en : dirBuckets.entrySet()) {
                    long[] a = en.getValue();
                    long avg = a[0] > 0 ? (a[1] / a[0]) : 0L;
                    long min = a[2] == Long.MAX_VALUE ? 0L : a[2];
                    sum.switchDirs.add(new SwitchDirStat(en.getKey(), (int) a[0], avg, min, a[3]));
                }
                Collections.sort(sum.switchDirs, (x, y) -> {
                    int c = Long.compare(y.avgMs, x.avgMs);
                    if (c != 0) return c;
                    c = Long.compare(y.maxMs, x.maxMs);
                    if (c != 0) return c;
                    c = Integer.compare(y.count, x.count);
                    if (c != 0) return c;
                    return x.label.compareTo(y.label);
                });
            }

            if (!durs.isEmpty()) {
                Collections.sort(durs);
                long s = 0;
                for (long v : durs) s += v;
                long avg = s / durs.size();
                long max = durs.get(durs.size() - 1);
                long p95 = durs.get(Math.min(durs.size() - 1, (int) Math.ceil(durs.size() * 0.95) - 1));
                sum.metricExtPing = String.format(Locale.US, "有效 %d 次 · 均值 %.2fs · 最长 %.2fs · P95 %.2fs",
                        durs.size(), avg / 1000.0, max / 1000.0, p95 / 1000.0);
                String locHint = slowCoords.isEmpty() ? "" : (" · 位置：" + join(slowCoords, "、"));
                if (max > 15_000L || longCnt >= 2) {
                    sum.findings.add(new Finding(LEVEL_SEVERE, "切网断网偏长",
                            String.format(Locale.US, "最长切网断网 %.2fs（>10s 共 %d 次）", max / 1000.0, longCnt),
                            "切网恢复耗时偏长，建议分析车机搜网/拨号日志" + locHint));
                } else if (max > 8_000L) {
                    sum.findings.add(new Finding(LEVEL_WARN, "切网略慢",
                            String.format(Locale.US, "单次切网最长 %.2fs（均值 %.2fs）", max / 1000.0, avg / 1000.0),
                            "个别切网超过 8 秒，可抽查对应切换记录" + locHint));
                }
            } else {
                sum.metricExtPing = incCnt > 0 ? "全程未恢复" : "0 次断网";
            }
            if (incCnt > 0) {
                sum.findings.add(new Finding(LEVEL_SEVERE, "停止时未恢复",
                        "有 " + incCnt + " 次断网截至停止仍未恢复外网",
                        "请核查是否车机切网彻底失败或当时外网不可达"));
            }
            if (wifiDropCnt > 0) {
                sum.findings.add(new Finding(LEVEL_WARN, "Wi-Fi 曾掉线",
                        "有 " + wifiDropCnt + " 次断网期间伴随车机 Wi-Fi 掉线",
                        "掉线期间时长包含 Wi-Fi 重连耗时"));
            }
            finalizeVerdict(sum);
        } catch (Throwable t) {
            sum.level = LEVEL_WARN;
            sum.verdictTitle = "解析异常";
            sum.verdictSub = "读取 CSV 失败：" + t.getClass().getSimpleName();
        }
        return sum;
    }

    // ---------------- 工具方法 ----------------

    private static void finalizeVerdict(Summary sum) {
        // 按严重度降序排列（严重在前，关注在后）
        Collections.sort(sum.findings, (a, b) -> Integer.compare(b.level, a.level));
        int sev = 0, wrn = 0;
        for (Finding f : sum.findings) {
            if (f.level == LEVEL_SEVERE) sev++;
            else if (f.level == LEVEL_WARN) wrn++;
        }
        sum.severeCount = sev;
        sum.warnCount = wrn;
        if (sev > 0) {
            sum.level = LEVEL_SEVERE;
            sum.verdictTitle = "存在明显异常 · 建议进一步分析";
            sum.verdictSub = "检出 " + sev + " 项严重异常"
                    + (wrn > 0 ? "、" + wrn + " 项关注项" : "") + "，建议拉取 CSV 深入定位";
        } else if (wrn > 0) {
            sum.level = LEVEL_WARN;
            sum.verdictTitle = "轻度异常 · 建议抽查重点时段";
            sum.verdictSub = "无严重断网，检出 " + wrn + " 项关注项，可按需抽查";
        } else {
            sum.level = LEVEL_OK;
            sum.verdictTitle = "路测正常 · 无需深入分析";
            sum.verdictSub = "未检出明显断网、高丢包、严重弱信号或测速失败";
        }
    }

    private static Span appendSpan(List<Span> list, Span cur, long ts, long mergeGapMs, String coord) {
        if (cur != null && ts >= cur.endTs && (ts - cur.endTs) <= mergeGapMs) {
            cur.endTs = ts;
            cur.count++;
            if (cur.coord.isEmpty() && coord != null && !coord.isEmpty()) cur.coord = coord;
            return cur;
        }
        Span next = new Span(ts, coord);
        list.add(next);
        return next;
    }

    private static long totalSpanSec(List<Span> list) {
        long s = 0;
        for (Span sp : list) s += sp.sec();
        return s;
    }

    private static long maxSpanSec(List<Span> list) {
        long m = 0;
        for (Span sp : list) {
            long sc = sp.sec();
            if (sc > m) m = sc;
        }
        return m;
    }

    private static String formatSpans(List<Span> list, SimpleDateFormat tf) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(4, list.size());
        for (int i = 0; i < n; i++) {
            Span sp = list.get(i);
            if (i > 0) sb.append("、");
            sb.append(tf.format(new Date(sp.startTs)));
            if (sp.endTs > sp.startTs + 1000L) {
                sb.append("~").append(tf.format(new Date(sp.endTs)))
                        .append("(").append(sp.sec()).append("s)");
            }
            if (!sp.coord.isEmpty()) {
                sb.append(" @").append(sp.coord);
            }
        }
        if (list.size() > n) sb.append(" 等").append(list.size()).append("段");
        return sb.toString();
    }

    private static String fmtCoord(String lat, String lon) {
        if (lat == null || lon == null || lat.isEmpty() || lon.isEmpty()) return "";
        try {
            double la = Double.parseDouble(lat);
            double lo = Double.parseDouble(lon);
            if (Math.abs(la) < 0.001 && Math.abs(lo) < 0.001) return "";
            return String.format(Locale.US, "%.5f,%.5f", la, lo);
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static boolean isTechDowngrade(String ev) {
        if (ev == null) return false;
        return ev.contains("5G->4G") || ev.contains("5G->3G") || ev.contains("5G->2G")
                || ev.contains("5G->NONE") || ev.contains("4G->3G") || ev.contains("4G->2G")
                || ev.contains("4G->NONE");
    }

    private static boolean isPrivateIp(String host) {
        if (host == null) return false;
        if (host.startsWith("10.") || host.startsWith("192.168.")) return true;
        if (host.startsWith("172.")) {
            String[] p = host.split("\\.");
            if (p.length >= 2) {
                int b = parseInt(p[1], -1);
                return b >= 16 && b <= 31;
            }
        }
        return false;
    }

    private static int idx(Map<String, Integer> col, String key) {
        Integer v = col.get(key);
        return v == null ? -1 : v;
    }

    private static String val(String[] row, int idx) {
        if (idx < 0 || idx >= row.length) return "";
        return row[idx].trim();
    }

    private static long parseLong(String s) {
        if (s == null || s.isEmpty()) return 0;
        try { return Long.parseLong(s); } catch (Throwable ignore) { return 0; }
    }

    private static int parseInt(String s, int def) {
        if (s == null || s.isEmpty()) return def;
        try { return Integer.parseInt(s); } catch (Throwable ignore) { return def; }
    }

    private static double parseDouble(String s) {
        if (s == null || s.isEmpty() || "-".equals(s)) return Double.NaN;
        try { return Double.parseDouble(s); } catch (Throwable ignore) { return Double.NaN; }
    }

    private static double avgOf(List<Double> vals) {
        if (vals.isEmpty()) return Double.NaN;
        double sum = 0;
        for (double v : vals) sum += v;
        return sum / vals.size();
    }

    private static String shortIsp(String raw) {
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

    private static String switchDirectionLabel(String fromIsp, String toIsp) {
        String a = shortIsp(fromIsp);
        String b = shortIsp(toIsp);
        if ("未知".equals(a) && "未知".equals(b)) return "未识别方向";
        if (a.equals(b)) return "同网(" + a + ")";
        return a + " → " + b;
    }

    private static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
