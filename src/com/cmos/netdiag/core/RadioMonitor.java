package com.cmos.netdiag.core;

import android.content.Context;
import android.os.Build;
import android.telephony.CellIdentityGsm;
import android.telephony.CellIdentityLte;
import android.telephony.CellIdentityNr;
import android.telephony.CellIdentityWcdma;
import android.telephony.CellInfo;
import android.telephony.CellInfoGsm;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.CellInfoWcdma;
import android.telephony.CellSignalStrengthGsm;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;
import android.telephony.CellSignalStrengthWcdma;
import android.telephony.ServiceState;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 蜂窝无线接入与基站小区实时监测引擎（零第三方依赖）。
 *
 * 解析主服务小区（5G NR / 4G LTE / 3G / 2G）、同异频邻区列表、频段 Band、
 * PCI / TAC / gNB / eNB / NCI / CI、RSRP / RSRQ / SINR 与 LTE Timing Advance 估距。
 */
public final class RadioMonitor {

    public static final class CellEntry {
        public boolean registered;
        public String tech = "";       // NR / LTE / WCDMA / GSM
        public String band = "";       // n78 / n41 / n28 / B3 / B8 / B39 / B41...
        public int arfcn = -1;
        public int bwKhz = -1;
        public int pci = -1;
        public int tac = -1;
        public long ci = -1;           // NCI (NR) or ECI (LTE) or CID
        public long nodeId = -1;       // gNB ID or eNB ID
        public int sectorId = -1;
        public int rsrp = Integer.MIN_VALUE;  // dBm (or RSSI for GSM/WCDMA)
        public int rsrq = Integer.MIN_VALUE;  // dB
        public int sinr = Integer.MIN_VALUE;  // dB
        public int ta = -1;            // LTE Timing Advance (1 TA ≈ 78m)
        public int level = 0;          // 0..4
        public String plmn = "";

        public boolean hasRsrp() {
            return rsrp > -160 && rsrp < 0;
        }

        public boolean hasRsrq() {
            return rsrq > -40 && rsrq <= 0;
        }

        public boolean hasSinr() {
            return sinr >= -30 && sinr <= 50;
        }

        public String bandText() {
            if (!band.isEmpty()) return band;
            return tech.isEmpty() ? "-" : tech;
        }

        public String nodeText() {
            if (nodeId >= 0 && sectorId >= 0) {
                String pfx = "NR".equals(tech) ? "gNB " : "eNB ";
                return pfx + nodeId + " · #" + sectorId;
            }
            if (ci >= 0) return String.valueOf(ci);
            return "-";
        }

        public String distanceText() {
            if (ta >= 0 && ta < 1282) {
                int meters = ta * 78;
                if (meters >= 1000) {
                    return String.format(Locale.US, "~%.2f km (TA %d)", meters / 1000.0, ta);
                }
                return "~" + meters + " m (TA " + ta + ")";
            }
            return "-";
        }
    }

    public static final class Snapshot {
        public long tsMs;
        public boolean noPermission;
        public boolean noSim;
        public String operator = "";
        public String plmn = "";
        public String netType = "NONE";   // 5G / 4G / 3G / 2G / NONE
        public String techDetail = "";    // 5G NR-SA / 5G NR-NSA / 4G LTE-CA / 4G LTE...
        public String regState = "";      // IN_SERVICE / OUT_OF_SERVICE...
        public String dataState = "";     // CONNECTED / DISCONNECTED
        public CellEntry serving;         // 主服务小区
        public CellEntry secondary;       // NSA 场景下并存的另一制式服务小区（如 NR+LTE 锚点）
        public final List<CellEntry> neighbors = new ArrayList<>();
        public int nrNeighborCount;
        public int lteNeighborCount;

        public String toPlainText() {
            StringBuilder sb = new StringBuilder();
            sb.append("【C-Link 基站与无线快照】\n");
            sb.append("运营商：").append(operator.isEmpty() ? "-" : operator);
            if (!plmn.isEmpty()) sb.append(" (").append(plmn).append(")");
            sb.append(" ｜ 制式：").append(techDetail.isEmpty() ? netType : techDetail).append('\n');
            sb.append("注册态：").append(regState.isEmpty() ? "-" : regState)
                    .append(" ｜ 数据：").append(dataState.isEmpty() ? "-" : dataState).append('\n');
            if (serving != null) {
                sb.append("服务小区：").append(serving.tech);
                if (!serving.band.isEmpty()) sb.append(' ').append(serving.band);
                if (serving.arfcn >= 0) sb.append(" (ARFCN ").append(serving.arfcn).append(')');
                sb.append('\n');
                sb.append("标识：PCI ").append(serving.pci >= 0 ? serving.pci : "-")
                        .append(" ｜ TAC ").append(serving.tac >= 0 ? serving.tac : "-")
                        .append(" ｜ ").append(serving.nodeText()).append('\n');
                sb.append("射频：RSRP ").append(serving.hasRsrp() ? (serving.rsrp + " dBm") : "-")
                        .append(" ｜ SINR ").append(serving.hasSinr() ? (serving.sinr + " dB") : "-")
                        .append(" ｜ RSRQ ").append(serving.hasRsrq() ? (serving.rsrq + " dB") : "-");
                if (!"-".equals(serving.distanceText())) {
                    sb.append(" ｜ 估距 ").append(serving.distanceText());
                }
                sb.append('\n');
            }
            if (!neighbors.isEmpty()) {
                sb.append("邻区（共 ").append(neighbors.size()).append(" 个，按信号降序）：\n");
                int max = Math.min(8, neighbors.size());
                for (int i = 0; i < max; i++) {
                    CellEntry n = neighbors.get(i);
                    sb.append(String.format(Locale.US, "  %s %s  PCI %s  ARFCN %s  %s\n",
                            n.tech, n.band.isEmpty() ? "-" : n.band,
                            n.pci >= 0 ? String.valueOf(n.pci) : "-",
                            n.arfcn >= 0 ? String.valueOf(n.arfcn) : "-",
                            n.hasRsrp() ? (n.rsrp + " dBm") : "-"));
                }
            }
            return sb.toString();
        }
    }

    private final Context ctx;
    private final TelephonyManager tm;
    private volatile int overrideType = 0;
    private volatile int displayType = 0;
    private TelephonyCallback callback;

    public RadioMonitor(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        TelephonyManager t = null;
        try {
            t = (TelephonyManager) this.ctx.getSystemService(Context.TELEPHONY_SERVICE);
        } catch (Throwable ignore) {
        }
        this.tm = t;
    }

    public void start() {
        if (Build.VERSION.SDK_INT < 31 || tm == null || callback != null) return;
        try {
            DisplayCb cb = new DisplayCb();
            tm.registerTelephonyCallback(ctx.getMainExecutor(), cb);
            callback = cb;
        } catch (Throwable ignore) {
        }
    }

    public void stop() {
        if (callback == null || tm == null) return;
        try {
            tm.unregisterTelephonyCallback(callback);
        } catch (Throwable ignore) {
        }
        callback = null;
    }

    /** 主动请求一次基带最新邻区刷新（API 29+ 异步，部分机型不调此方法 getAllCellInfo 会缓存旧值） */
    public void requestRefresh() {
        if (tm == null) return;
        try {
            tm.requestCellInfoUpdate(ctx.getMainExecutor(), new TelephonyManager.CellInfoCallback() {
                @Override
                public void onCellInfo(List<CellInfo> cellInfo) {
                }
            });
        } catch (Throwable ignore) {
        }
    }

    private final class DisplayCb extends TelephonyCallback
            implements TelephonyCallback.DisplayInfoListener {
        @Override
        public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            if (info == null) return;
            overrideType = info.getOverrideNetworkType();
            displayType = info.getNetworkType();
        }
    }

    public Snapshot poll() {
        Snapshot snap = new Snapshot();
        snap.tsMs = System.currentTimeMillis();
        if (tm == null) {
            snap.noSim = true;
            return snap;
        }
        try {
            int sim = tm.getSimState();
            snap.noSim = (sim == TelephonyManager.SIM_STATE_ABSENT);
        } catch (Throwable ignore) {
        }

        try {
            String op = tm.getNetworkOperatorName();
            if (op == null || op.trim().isEmpty()) op = tm.getSimOperatorName();
            snap.operator = op == null ? "" : op.trim();
            String rawPlmn = tm.getNetworkOperator();
            if (rawPlmn == null || rawPlmn.length() < 5) rawPlmn = tm.getSimOperator();
            if (rawPlmn != null && rawPlmn.length() >= 5) {
                snap.plmn = rawPlmn.substring(0, 3) + "-" + rawPlmn.substring(3);
                if (snap.operator.isEmpty()) snap.operator = plmnOperator(rawPlmn);
            }
        } catch (Throwable ignore) {
        }

        int dataType = 0;
        try {
            dataType = tm.getDataNetworkType();
        } catch (Throwable ignore) {
        }
        resolveTech(snap, dataType);

        try {
            snap.dataState = dataStateName(tm.getDataState());
        } catch (Throwable ignore) {
        }
        try {
            ServiceState ss = tm.getServiceState();
            if (ss != null) snap.regState = regStateName(ss.getState());
        } catch (Throwable ignore) {
        }

        List<CellInfo> cells;
        try {
            cells = tm.getAllCellInfo();
        } catch (SecurityException se) {
            snap.noPermission = true;
            return snap;
        } catch (Throwable t) {
            return snap;
        }
        if (cells == null || cells.isEmpty()) return snap;

        CellEntry regNr = null;
        CellEntry regLte = null;
        CellEntry regOther = null;
        for (CellInfo ci : cells) {
            CellEntry e = parseCell(ci);
            if (e == null) continue;
            if (e.registered) {
                if ("NR".equals(e.tech) && regNr == null) regNr = e;
                else if ("LTE".equals(e.tech) && regLte == null) regLte = e;
                else if (regOther == null) regOther = e;
            } else {
                snap.neighbors.add(e);
                if ("NR".equals(e.tech)) snap.nrNeighborCount++;
                else if ("LTE".equals(e.tech)) snap.lteNeighborCount++;
            }
        }

        if (regNr != null) {
            snap.serving = regNr;
            snap.secondary = regLte;
        } else if (regLte != null) {
            snap.serving = regLte;
            snap.secondary = regOther;
        } else if (regOther != null) {
            snap.serving = regOther;
        }

        // 若未查到 PLMN，从服务小区回填
        if (snap.plmn.isEmpty() && snap.serving != null && !snap.serving.plmn.isEmpty()) {
            snap.plmn = snap.serving.plmn;
        }

        // 邻区按信号强度降序（最强排前）
        Collections.sort(snap.neighbors, (a, b) -> {
            int ra = a.hasRsrp() ? a.rsrp : -999;
            int rb = b.hasRsrp() ? b.rsrp : -999;
            return Integer.compare(rb, ra);
        });
        return snap;
    }

    private CellEntry parseCell(CellInfo ci) {
        if (ci instanceof CellInfoNr) {
            CellInfoNr nr = (CellInfoNr) ci;
            CellEntry e = new CellEntry();
            e.registered = nr.isRegistered();
            e.tech = "NR";
            if (nr.getCellSignalStrength() instanceof CellSignalStrengthNr) {
                CellSignalStrengthNr ss = (CellSignalStrengthNr) nr.getCellSignalStrength();
                e.rsrp = validSig(ss.getSsRsrp(), -156, -1);
                if (!e.hasRsrp()) e.rsrp = validSig(ss.getCsiRsrp(), -156, -1);
                e.rsrq = validSig(ss.getSsRsrq(), -40, 0);
                e.sinr = validSig(ss.getSsSinr(), -30, 50);
                e.level = ss.getLevel();
            }
            if (nr.getCellIdentity() instanceof CellIdentityNr) {
                CellIdentityNr id = (CellIdentityNr) nr.getCellIdentity();
                e.pci = validInt(id.getPci(), 1007);
                e.tac = validInt(id.getTac(), Integer.MAX_VALUE - 1);
                e.arfcn = validInt(id.getNrarfcn(), 3279165);
                e.ci = validLong(id.getNci());
                if (e.ci >= 0) {
                    e.nodeId = e.ci >>> 14;
                    e.sectorId = (int) (e.ci & 0x3FFFL);
                }
                if (id.getMccString() != null && id.getMncString() != null) {
                    e.plmn = id.getMccString() + "-" + id.getMncString();
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        int[] bands = id.getBands();
                        if (bands != null && bands.length > 0 && bands[0] > 0) {
                            e.band = "n" + bands[0];
                        }
                    } catch (Throwable ignore) {
                    }
                }
                if (e.band.isEmpty() && e.arfcn >= 0) {
                    e.band = nrBandFromArfcn(e.arfcn);
                }
            }
            return e;
        }
        if (ci instanceof CellInfoLte) {
            CellInfoLte lte = (CellInfoLte) ci;
            CellEntry e = new CellEntry();
            e.registered = lte.isRegistered();
            e.tech = "LTE";
            CellSignalStrengthLte ss = lte.getCellSignalStrength();
            if (ss != null) {
                e.rsrp = validSig(ss.getRsrp(), -150, -1);
                e.rsrq = validSig(ss.getRsrq(), -40, 0);
                e.sinr = validSig(ss.getRssnr(), -30, 50);
                e.ta = validInt(ss.getTimingAdvance(), 1282);
                e.level = ss.getLevel();
            }
            CellIdentityLte id = lte.getCellIdentity();
            if (id != null) {
                e.pci = validInt(id.getPci(), 503);
                e.tac = validInt(id.getTac(), 65535);
                e.arfcn = validInt(id.getEarfcn(), 262143);
                e.bwKhz = validInt(id.getBandwidth(), 100000);
                int eci = validInt(id.getCi(), Integer.MAX_VALUE - 1);
                e.ci = eci;
                if (eci >= 0) {
                    e.nodeId = eci >>> 8;
                    e.sectorId = eci & 0xFF;
                }
                if (Build.VERSION.SDK_INT >= 28 && id.getMccString() != null && id.getMncString() != null) {
                    e.plmn = id.getMccString() + "-" + id.getMncString();
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        int[] bands = id.getBands();
                        if (bands != null && bands.length > 0 && bands[0] > 0) {
                            e.band = "B" + bands[0];
                        }
                    } catch (Throwable ignore) {
                    }
                }
                if (e.band.isEmpty() && e.arfcn >= 0) {
                    e.band = lteBandFromEarfcn(e.arfcn);
                }
            }
            return e;
        }
        if (ci instanceof CellInfoWcdma) {
            CellInfoWcdma w = (CellInfoWcdma) ci;
            CellEntry e = new CellEntry();
            e.registered = w.isRegistered();
            e.tech = "3G";
            CellSignalStrengthWcdma ss = w.getCellSignalStrength();
            if (ss != null) {
                e.rsrp = validSig(ss.getDbm(), -140, -1);
                e.level = ss.getLevel();
            }
            CellIdentityWcdma id = w.getCellIdentity();
            if (id != null) {
                e.pci = validInt(id.getPsc(), 511);
                e.tac = validInt(id.getLac(), 65535);
                e.ci = validInt(id.getCid(), Integer.MAX_VALUE - 1);
                e.arfcn = validInt(id.getUarfcn(), 16383);
            }
            return e;
        }
        if (ci instanceof CellInfoGsm) {
            CellInfoGsm g = (CellInfoGsm) ci;
            CellEntry e = new CellEntry();
            e.registered = g.isRegistered();
            e.tech = "2G";
            CellSignalStrengthGsm ss = g.getCellSignalStrength();
            if (ss != null) {
                e.rsrp = validSig(ss.getDbm(), -140, -1);
                e.level = ss.getLevel();
            }
            CellIdentityGsm id = g.getCellIdentity();
            if (id != null) {
                e.tac = validInt(id.getLac(), 65535);
                e.ci = validInt(id.getCid(), 65535);
                e.arfcn = validInt(id.getArfcn(), 1023);
            }
            return e;
        }
        return null;
    }

    private void resolveTech(Snapshot snap, int dataType) {
        int ov = overrideType;
        int dt = displayType;
        if (ov == 5) { snap.netType = "5G"; snap.techDetail = "5G-A"; return; }
        if (ov == 4) { snap.netType = "5G"; snap.techDetail = "5G NR-NSA mmW"; return; }
        if (ov == 3) { snap.netType = "5G"; snap.techDetail = "5G NR-NSA"; return; }
        if (dataType == 20) { snap.netType = "5G"; snap.techDetail = "5G NR-SA"; return; }
        if (dt == 20) { snap.netType = "5G"; snap.techDetail = "5G NR-NSA"; return; }
        if (dataType == 19) { snap.netType = "4G"; snap.techDetail = "4G LTE-CA"; return; }
        if (dataType == 13) { snap.netType = "4G"; snap.techDetail = "4G LTE"; return; }
        if (dataType == 0) { snap.netType = "NONE"; snap.techDetail = "无蜂窝数据"; return; }
        snap.netType = (dataType == 1 || dataType == 2 || dataType == 16) ? "2G" : "3G";
        snap.techDetail = snap.netType;
    }

    /** 常见国内 5G NR-ARFCN 频段换算（3GPP TS 38.104） */
    public static String nrBandFromArfcn(int n) {
        if (n >= 151600 && n <= 160600) return "n28";   // 700MHz 移动/广电
        if (n >= 173800 && n <= 178800) return "n5";    // 850MHz 电信
        if (n >= 185000 && n <= 192000) return "n8";    // 900MHz 联通/移动
        if (n >= 361000 && n <= 376000) return "n3";    // 1800MHz
        if (n >= 422000 && n <= 434000) return "n1";    // 2100MHz 电信/联通
        if (n >= 499200 && n <= 537999) return "n41";   // 2.6GHz 移动/广电
        if (n >= 620000 && n <= 653333) return "n78";   // 3.5GHz 电信/联通
        if (n >= 653334 && n <= 680000) return "n77";
        if (n >= 693334 && n <= 733333) return "n79";   // 4.9GHz 移动
        return "";
    }

    /** 常见国内 4G LTE EARFCN 频段换算（3GPP TS 36.101） */
    public static String lteBandFromEarfcn(int e) {
        if (e >= 0 && e <= 599) return "B1";
        if (e >= 1200 && e <= 1949) return "B3";
        if (e >= 2400 && e <= 2649) return "B5";
        if (e >= 3450 && e <= 3799) return "B8";
        if (e >= 36200 && e <= 36349) return "B34";
        if (e >= 37750 && e <= 38249) return "B38";
        if (e >= 38250 && e <= 38649) return "B39";
        if (e >= 38650 && e <= 39649) return "B40";
        if (e >= 39650 && e <= 41589) return "B41";
        return "";
    }

    private static String plmnOperator(String plmn) {
        if (plmn.startsWith("46000") || plmn.startsWith("46002") || plmn.startsWith("46004")
                || plmn.startsWith("46007") || plmn.startsWith("46008")) return "中国移动";
        if (plmn.startsWith("46001") || plmn.startsWith("46006") || plmn.startsWith("46009")) return "中国联通";
        if (plmn.startsWith("46003") || plmn.startsWith("46005") || plmn.startsWith("46011")) return "中国电信";
        if (plmn.startsWith("46015")) return "中国广电";
        return "";
    }

    private static String dataStateName(int st) {
        switch (st) {
            case 0: return "未连接";
            case 1: return "连接中";
            case 2: return "已连接";
            case 3: return "挂起";
            default: return "-";
        }
    }

    private static String regStateName(int st) {
        switch (st) {
            case 0: return "已注册";
            case 1: return "无服务";
            case 2: return "仅紧急呼叫";
            case 3: return "射频关闭";
            default: return "-";
        }
    }

    private static int validInt(int v, int max) {
        return (v >= 0 && v <= max && v != Integer.MAX_VALUE) ? v : -1;
    }

    private static long validLong(long v) {
        return (v >= 0 && v != Long.MAX_VALUE) ? v : -1L;
    }

    private static int validSig(int v, int min, int max) {
        return (v >= min && v <= max && v != Integer.MAX_VALUE) ? v : Integer.MIN_VALUE;
    }
}
