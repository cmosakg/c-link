package com.cmos.netdiag.route;

import android.content.Context;
import android.os.Build;
import android.telephony.CellIdentityLte;
import android.telephony.CellIdentityNr;
import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;
import android.telephony.ServiceState;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;

import java.util.List;

/**
 * 蜂窝侧采集。
 *
 * 制式判定要区分 NSA 和 SA：`getDataNetworkType()` 在 NSA 下返回的是 LTE，
 * 只看它会把手里的 5G 报成 4G。真正的 5G 标识在 TelephonyDisplayInfo 的
 * overrideNetworkType 里（3=NSA、4=NSA 毫米波、5=5G-A），dataType=20 才是 SA。
 */
public final class CellSensor {

    /** 无线状态变化的实时通知（跑在主线程），source 是 SVC / DATA / DISPLAY */
    public interface RadioEvents {
        void onRadio(String source);
    }

    private final TelephonyManager tm;
    private final RadioCallback display = new RadioCallback();
    private TelephonyCallback callback;

    /**
     * 安卓框架里 TelephonyCallback 只是个壳，具体回调要单独实现对应的
     * XxxListener 接口（不同 API 版本往 TelephonyCallback 上并方法的时间不一致，
     * 直接覆盖 onDisplayInfoChanged 在编译期就过不去）。
     *
     * 三类回调缺一不可 —— 只靠 1Hz 采样轮询会漏掉秒级内的切换/重选：
     * 服务态（SVC）抢到注册、数据态（DATA）建链、显示态（DISPLAY）拿到 NSA/SA。
     */
    private static final class RadioCallback extends TelephonyCallback
            implements TelephonyCallback.DisplayInfoListener,
            TelephonyCallback.ServiceStateListener,
            TelephonyCallback.DataConnectionStateListener {

        volatile int overrideType = 0;
        volatile int displayType = 0;
        volatile RadioEvents sink;

        @Override
        public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            if (info == null) return;
            overrideType = info.getOverrideNetworkType();
            displayType = info.getNetworkType();
            RadioEvents ev = sink;
            if (ev != null) ev.onRadio("DISPLAY");
        }

        @Override
        public void onServiceStateChanged(ServiceState state) {
            RadioEvents ev = sink;
            if (ev != null) ev.onRadio("SVC");
        }

        @Override
        public void onDataConnectionStateChanged(int state, int networkType) {
            RadioEvents ev = sink;
            if (ev != null) ev.onRadio("DATA");
        }
    }

    public CellSensor(Context ctx) {
        TelephonyManager t = null;
        try {
            t = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
        } catch (Throwable ignore) {
        }
        this.tm = t;
    }

    public void start(Context ctx) {
        start(ctx, null);
    }

    /** @param events 变化回调；为 null 时只更新 NSA/SA 判定，不产生事件 */
    public void start(Context ctx, RadioEvents events) {
        if (Build.VERSION.SDK_INT < 31 || tm == null) return;
        display.sink = events;
        try {
            tm.registerTelephonyCallback(ctx.getMainExecutor(), display);
            callback = display;
        } catch (Throwable ignore) {
        }
    }

    public void stop() {
        display.sink = null;
        if (callback == null || tm == null) return;
        try {
            tm.unregisterTelephonyCallback(callback);
        } catch (Throwable ignore) {
        }
        callback = null;
    }

    /** 采集一行：制式、注册态、信号、主小区、邻区数量 */
    public void sample(RouteSample s) {
        if (tm == null) {
            s.addEvent("NO_TELEPHONY");
            return;
        }
        int dataType = 0;
        try {
            dataType = tm.getDataNetworkType();
        } catch (Throwable ignore) {
        }
        resolveType(s, dataType);

        try {
            s.dataState = dataState(tm.getDataState());
        } catch (Throwable ignore) {
        }

        try {
            ServiceState ss = tm.getServiceState();
            if (ss != null) s.svcReg = regState(ss.getState());
        } catch (Throwable ignore) {
        }

        List<CellInfo> cells;
        try {
            cells = tm.getAllCellInfo();
        } catch (SecurityException e) {
            // 没有定位权限时安卓会直接拒绝（不是返回空表）
            s.addEvent("NO_LOCATION_PERM");
            return;
        } catch (Throwable t) {
            return;
        }
        if (cells == null || cells.isEmpty()) return;

        int nrCount = 0, lteCount = 0;
        boolean nrReg = false, lteReg = false;
        CellInfoNr nrPrimary = null;
        CellInfoLte ltePrimary = null;
        for (CellInfo ci : cells) {
            if (ci instanceof CellInfoNr) {
                nrCount++;
                CellInfoNr c = (CellInfoNr) ci;
                if (c.isRegistered()) {
                    nrReg = true;
                    if (nrPrimary == null) nrPrimary = c;
                }
            } else if (ci instanceof CellInfoLte) {
                lteCount++;
                CellInfoLte c = (CellInfoLte) ci;
                if (c.isRegistered()) {
                    lteReg = true;
                    if (ltePrimary == null) ltePrimary = c;
                }
            }
        }
        // 优先 NR 主小区；没有注册的 NR 就退回 LTE（NSA 场景常见）
        if (nrPrimary == null && nrCount > 0) nrPrimary = firstNr(cells);
        if (nrPrimary != null) fillNr(s, nrPrimary);
        else if (ltePrimary != null) fillLte(s, ltePrimary);
        else {
            CellInfoLte l = firstLte(cells);
            if (l != null) fillLte(s, l);
        }

        s.nrCells = String.valueOf(nrCount);
        s.nrReg = nrReg ? "1" : "0";
        s.lteCells = String.valueOf(lteCount);
        s.lteReg = lteReg ? "1" : "0";
    }

    /** 制式：net_type 存大类（5G/4G/3G/2G），svc_tech 存细分（NR-SA/NR-NSA/LTE） */
    private void resolveType(RouteSample s, int dataType) {
        int ov = display.overrideType;
        int displayType = display.displayType;
        if (ov == 3) {
            s.netType = "5G";
            s.svcTech = "NR-NSA";
            return;
        }
        if (ov == 4) {
            s.netType = "5G";
            s.svcTech = "NR-NSA-MMW";
            return;
        }
        if (ov == 5) {
            s.netType = "5G";
            s.svcTech = "NR-ADV";
            return;
        }
        if (dataType == 20) {
            s.netType = "5G";
            s.svcTech = "NR-SA";
            return;
        }
        if (displayType == 20) {
            s.netType = "5G";
            s.svcTech = "NR-NSA";
            return;
        }
        if (dataType == 13) {
            s.netType = "4G";
            s.svcTech = "LTE";
            return;
        }
        s.svcTech = techName(dataType);
        s.netType = bucket(dataType);
    }

    /** 大类划分，纯粹为了 CSV 里能按 2/3/4/5G 聚合 */
    private static String bucket(int t) {
        switch (t) {
            case 0:
                return "NONE";
            case 1: case 2: case 16:
                return "2G";
            case 3: case 4: case 5: case 6: case 7: case 8:
            case 9: case 10: case 11: case 12: case 15: case 17:
                return "3G";
            case 13: case 14: case 19:
                return "4G";
            case 18:
                return "IWLAN";
            case 20:
                return "5G";
            default:
                return "T" + t;
        }
    }

    private static String techName(int t) {
        switch (t) {
            case 1: return "GPRS";
            case 2: return "EDGE";
            case 3: return "UMTS";
            case 4: return "CDMA";
            case 5: case 6: case 12: return "EVDO";
            case 7: return "1xRTT";
            case 8: case 9: case 10: case 15: return "HSPA";
            case 11: return "IDEN";
            case 13: return "LTE";
            case 14: return "eHRPD";
            case 16: return "GSM";
            case 17: return "TD-SCDMA";
            case 18: return "IWLAN";
            case 19: return "LTE-CA";
            case 20: return "NR";
            default: return t == 0 ? "NONE" : "T" + t;
        }
    }

    private static String dataState(int st) {
        switch (st) {
            case 0: return "DISCONNECTED";
            case 1: return "CONNECTING";
            case 2: return "CONNECTED";
            case 3: return "SUSPENDED";
            default: return "S" + st;
        }
    }

    private static String regState(int st) {
        switch (st) {
            case 0: return "IN_SERVICE";
            case 1: return "OUT_OF_SERVICE";
            case 2: return "EMERGENCY_ONLY";
            case 3: return "POWER_OFF";
            default: return "S" + st;
        }
    }

    private static CellInfoNr firstNr(List<CellInfo> cells) {
        for (CellInfo ci : cells) {
            if (ci instanceof CellInfoNr) return (CellInfoNr) ci;
        }
        return null;
    }

    private static CellInfoLte firstLte(List<CellInfo> cells) {
        for (CellInfo ci : cells) {
            if (ci instanceof CellInfoLte) return (CellInfoLte) ci;
        }
        return null;
    }

    /** NR 主小区：RSRP/RSRQ/SINR + NCI/PCI/TAC/ARFCN/MCC-MNC */
    private static void fillNr(RouteSample s, CellInfoNr ci) {
        try {
            if (ci.getCellSignalStrength() instanceof CellSignalStrengthNr) {
                CellSignalStrengthNr ss = (CellSignalStrengthNr) ci.getCellSignalStrength();
                s.rsrp = num(ss.getSsRsrp());
                s.rsrq = num(ss.getSsRsrq());
                s.sinr = num(ss.getSsSinr());
                s.level = String.valueOf(ss.getLevel());
            }
        } catch (Throwable ignore) {
        }
        try {
            if (!(ci.getCellIdentity() instanceof CellIdentityNr)) return;
            CellIdentityNr id = (CellIdentityNr) ci.getCellIdentity();
            if (Build.VERSION.SDK_INT >= 30) {
                s.pci = num(id.getPci());
                s.arfcn = num(id.getNrarfcn());
            }
            s.tac = numLong(id.getTac());
            s.cellId = numLong(id.getNci());
            if (id.getMccString() != null) s.mcc = id.getMccString();
            if (id.getMncString() != null) s.mnc = id.getMncString();
        } catch (Throwable ignore) {
        }
    }

    /** LTE 主小区：只在字段为空时填，避免覆盖已采到的 NR 值（NSA 下两者并存） */
    private static void fillLte(RouteSample s, CellInfoLte ci) {
        try {
            CellSignalStrengthLte ss = ci.getCellSignalStrength();
            if (ss != null) {
                if (blank(s.rsrp)) s.rsrp = num(ss.getRsrp());
                if (blank(s.rsrq)) s.rsrq = num(ss.getRsrq());
                if (blank(s.sinr)) s.sinr = num(ss.getRssnr());
                if (blank(s.rssi)) s.rssi = num(ss.getRssi());
                if (blank(s.level)) s.level = String.valueOf(ss.getLevel());
            }
        } catch (Throwable ignore) {
        }
        try {
            CellIdentityLte id = ci.getCellIdentity();
            if (id == null) return;
            if (blank(s.pci)) s.pci = num(id.getPci());
            if (blank(s.cellId)) s.cellId = num(id.getCi());
            if (blank(s.tac)) s.tac = num(id.getTac());
            if (blank(s.arfcn)) s.arfcn = num(id.getEarfcn());
            if (Build.VERSION.SDK_INT >= 28) {
                if (blank(s.mcc) && id.getMccString() != null) s.mcc = id.getMccString();
                if (blank(s.mnc) && id.getMncString() != null) s.mnc = id.getMncString();
            }
        } catch (Throwable ignore) {
        }
    }

    private static boolean blank(String v) {
        return v == null || v.length() == 0;
    }

    /** 安卓用 -1 / MAX_VALUE 表示「无此字段」，直接写成空而不是 -1 */
    private static String num(int v) {
        return (v == -1 || v == Integer.MAX_VALUE) ? "" : String.valueOf(v);
    }

    private static String numLong(long v) {
        return (v == -1L || v == Long.MAX_VALUE) ? "" : String.valueOf(v);
    }
}
