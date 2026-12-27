package com.cmos.netdiag.route;

/**
 * 无线状态变化的判定器，行为对齐原「蜂窝路测」App 的 RadioChangeDetector。
 *
 * 关键点（原版就是靠这些才看得出「切换小区」发生了几次、是同频还是跨频）：
 *  1. 一次变化只产生**一个**标签，按 TECH > CELL(INTRA/INTER) > SVC > DATA 取最高优先级，
 *     而不是把 5 个变化各自写一条 —— 否则一次跨频切换会在一行里堆出 3 个事件，
 *     事后没法统计切换次数。
 *  2. 小区变化要区分同频/跨频：PCI 变了但 ARFCN 没变是 INTRA，ARFCN 也变了是 INTER。
 *  3. 制式变化的标签可带 `(制式描述)` 后缀，例：`TECH_CHANGE:LTE->NR(NR NSA)`。
 *
 * 线程安全：diff 会被采样线程和 TelephonyCallback（主线程）同时调用，内部加锁。
 */
public final class RadioDelta {

    // ---- 本次 diff 的结果 ----
    public boolean techChanged;
    public boolean regChanged;
    public boolean dataChanged;
    public boolean cellChanged;
    /** 小区变化的同时频点也变了 = 跨频切换/重选 */
    public boolean interFreq;

    public String oldTech = "";
    public String oldReg = "";
    public String oldData = "";
    public String oldPci = "";
    public String oldArfcn = "";

    // ---- 本次的值（tag() 用它们拼新值，不依赖 RouteSample 的字段语义，
    //      这样车机 WiFi 模式可以把 BSSID/信道 当作小区标识传进来） ----
    private String curTech = "";
    private String curReg = "";
    private String curData = "";
    private String curPci = "";
    private String curArfcn = "";

    // ---- 上一次的值 ----
    private String lastTech = "";
    private String lastReg = "";
    private String lastData = "";
    private String lastPci = "";
    private String lastArfcn = "";

    /** 采集启动/停止时清空基线，避免上一轮的残留值被当成变化 */
    public synchronized void reset() {
        lastTech = lastReg = lastData = lastPci = lastArfcn = "";
        curTech = curReg = curData = curPci = curArfcn = "";
        techChanged = regChanged = dataChanged = cellChanged = interFreq = false;
        oldTech = oldReg = oldData = oldPci = oldArfcn = "";
    }

    /**
     * 与上一次比对。首次调用只建基线，不报变化。
     *
     * @return this（便于链式使用）
     */
    public synchronized RadioDelta diff(String netType, String svcReg, String dataState,
                                        String pci, String arfcn) {
        String n = nz(netType), r = nz(svcReg), d = nz(dataState);
        String p = nz(pci), a = nz(arfcn);

        techChanged = lastTech.length() > 0 && !lastTech.equals(n);
        regChanged = lastReg.length() > 0 && !lastReg.equals(r);
        dataChanged = lastData.length() > 0 && !lastData.equals(d);
        // 小区身份 = PCI + ARFCN，任一变化都算换小区；只要频点变了就是跨频
        boolean pciMoved = lastPci.length() > 0 && !lastPci.equals(p);
        boolean arfcnMoved = lastArfcn.length() > 0 && !lastArfcn.equals(a);
        cellChanged = pciMoved || arfcnMoved;
        interFreq = arfcnMoved;

        oldTech = lastTech;
        oldReg = lastReg;
        oldData = lastData;
        oldPci = lastPci;
        oldArfcn = lastArfcn;

        curTech = n;
        curReg = r;
        curData = d;
        curPci = p;
        curArfcn = a;

        lastTech = n;
        lastReg = r;
        lastData = d;
        lastPci = p;
        lastArfcn = a;
        return this;
    }

    public boolean any() {
        return techChanged || regChanged || dataChanged || cellChanged;
    }

    /**
     * 生成事件标签，空串表示无需记录。优先级与原版一致。
     *
     * @param withTechSuffix 制式变化是否附带制式描述（实时回调用 true，周期采样用 false）
     */
    public String tag(RouteSample s, boolean withTechSuffix) {
        if (techChanged) {
            // 后缀只在「制式描述」比制式本身更有信息时才加，否则会出现
            // TECH_CHANGE:NONE->IWLAN(IWLAN) 这种括号里外一样的废话
            String to = curTech;
            if (withTechSuffix && s != null && !isEmpty(s.svcTech)
                    && !s.svcTech.equals(curTech)) {
                to = curTech + "(" + s.svcTech + ")";
            }
            return "TECH_CHANGE:" + oldTech + "->" + to;
        }
        if (cellChanged) {
            if (interFreq) {
                return "CELL_CHANGE_INTER:" + oldPci + "->" + curPci
                        + "|" + oldArfcn + "->" + curArfcn;
            }
            return "CELL_CHANGE_INTRA:" + oldPci + "->" + curPci + "|" + curArfcn;
        }
        if (regChanged) {
            return "SVC_CHANGE:" + oldReg + "->" + curReg;
        }
        if (dataChanged) {
            return "DATA_CHANGE:" + oldData + "->" + curData;
        }
        return "";
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }

    private static boolean isEmpty(String v) {
        return v == null || v.length() == 0;
    }
}
