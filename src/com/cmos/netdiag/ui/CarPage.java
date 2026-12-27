package com.cmos.netdiag.ui;

import com.cmos.netdiag.MainActivity;

import android.os.PowerManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.cmos.netdiag.core.CarDiag;
import com.cmos.netdiag.core.CarNet;
import com.cmos.netdiag.core.Fmt;
import com.cmos.netdiag.core.Profile;
import com.cmos.netdiag.core.Report;
import com.cmos.netdiag.core.StabilityTest;
import com.cmos.netdiag.core.DiagEngine;

import java.util.ArrayList;
import java.util.List;

/** 车机 Wi-Fi 测试页：热点识别 + 统一维度 + 一键诊断 + 长稳测试 */
public class CarPage extends Page {

    private LinearLayout envCard;
    private LinearLayout envBox;
    private LinearLayout profileBox;
    private TextView profileToggle;
    private boolean profileExpanded = false;

    private TextView stageView;
    private LinearLayout results;
    private LinearLayout summaryCard;
    private boolean diagRunning;
    private CarDiag.Result lastRep;

    // 长稳测试
    private final int[] durations = {60, 180, 300, 600};
    private final String[] durationLabels = {"1 分钟", "3 分钟", "5 分钟", "10 分钟"};
    private int durationIdx = 1;
    private TextView[] durPills = new TextView[4];
    private TextView stabilityBtn;
    private TextView stHeadline, stLoss, stRtt, stOutage;
    private TextView stStrip, stNote;
    private final StabilityTest stability = new StabilityTest();
    private PowerManager.WakeLock wakeLock;
    private double lastRtt = Double.NaN;

    public CarPage(MainActivity act) { super(act); }

    public String title() { return "车机"; }

    public View onCreate() {
        begin(null);

        // ---- 环境 ----
        envCard = card("当前车机热点");
        envBox = new LinearLayout(act);
        envBox.setOrientation(LinearLayout.VERTICAL);
        envCard.addView(envBox);
        envCard.addView(Ui.spacer(act, 6));
        envCard.addView(Ui.ghost(act, "重新检测热点", this::refreshEnv));

        // ---- 一键诊断 ----
        LinearLayout dc = card("一键车机诊断");
        dc.addView(Ui.text(act, "针对车机网关检测可达性、抖动与服务端口（无外网不扣分）。", 12, Ui.SUB));
        dc.addView(Ui.spacer(act, 6));
        dc.addView(Ui.primary(act, "开始车机诊断", () -> runDiag(false)));
        dc.addView(Ui.ghost(act, "含外网带宽测试", () -> runDiag(true)));
        stageView = Ui.text(act, "", 12, Ui.ACCENT);
        stageView.setPadding(0, Ui.dp(act, 6), 0, 0);
        dc.addView(stageView);

        // 结论卡置顶，测完不用翻到最底部
        summaryCard = card();
        summaryCard.setVisibility(View.GONE);

        // ---- 明细 ----
        LinearLayout rc = card("检查项明细");
        results = new LinearLayout(act);
        results.setOrientation(LinearLayout.VERTICAL);
        rc.addView(results);
        TextView hint = Ui.text(act, "点击上方按钮开始车机诊断", 12.5f, Ui.SUB);
        results.addView(hint);
        results.setTag(hint);

        // ---- 长稳测试 ----
        LinearLayout sc = card("短时稳定性抽测");
        sc.addView(Ui.text(act, "持续探测车机网关抓瞬时卡顿/断连（长时间路测请用「路测」页）。", 12, Ui.SUB));
        sc.addView(Ui.spacer(act, 8));
        sc.addView(buildDurationRow());
        sc.addView(Ui.spacer(act, 4));

        stHeadline = Ui.text(act, "未开始", 15, Ui.TEXT);
        stHeadline.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        sc.addView(stHeadline);
        sc.addView(Ui.spacer(act, 4));

        LinearLayout nums = new LinearLayout(act);
        nums.setOrientation(LinearLayout.HORIZONTAL);
        stLoss = miniStat(nums, "丢包", "-");
        stRtt = miniStat(nums, "当前 RTT", "-");
        stOutage = miniStat(nums, "断连", "-");
        sc.addView(nums);

        sc.addView(Ui.spacer(act, 8));
        stStrip = Ui.mono(act, "", 11, Ui.OK);
        stStrip.setLineSpacing(Ui.dp(act, 2), 1f);
        sc.addView(stStrip);
        stNote = Ui.text(act, "每格 1 秒：. 正常   - 偏高   x 部分丢   # 全丢", 11, Ui.SUB);
        stNote.setPadding(0, Ui.dp(act, 6), 0, 0);
        sc.addView(stNote);

        sc.addView(Ui.spacer(act, 6));
        stabilityBtn = Ui.primary(act, "开始长稳测试", this::toggleStability);
        sc.addView(stabilityBtn);

        // ---- 统一维度（默认折叠，按需展开） ----
        LinearLayout pc = card();
        profileToggle = Ui.text(act, "▸ 统一维度明细（58 项，与蜂窝采集同表，点击展开）", 12.5f, Ui.SUB);
        profileToggle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        profileToggle.setOnClickListener(v -> {
            profileExpanded = !profileExpanded;
            profileToggle.setText((profileExpanded ? "▾ " : "▸ ")
                    + "统一维度明细（58 项，与蜂窝采集同表）");
            profileToggle.setTextColor(profileExpanded ? Ui.ACCENT : Ui.SUB);
            profileBox.setVisibility(profileExpanded ? View.VISIBLE : View.GONE);
        });
        pc.addView(profileToggle);
        profileBox = new LinearLayout(act);
        profileBox.setOrientation(LinearLayout.VERTICAL);
        profileBox.setVisibility(View.GONE);
        pc.addView(profileBox);
        profileBox.addView(Ui.text(act, "开始诊断后显示", 12, Ui.SUB));

        return scroll;
    }

    private View buildDurationRow() {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < durations.length; i++) {
            final int idx = i;
            TextView p = Ui.pill(act, durationLabels[i], Ui.SUB, () -> {
                if (stability.isRunning()) {
                    act.toast("测试进行中，先停止再改时长");
                    return;
                }
                durationIdx = idx;
                paintDuration();
            });
            durPills[i] = p;
            row.addView(p);
        }
        paintDuration();
        return row;
    }

    private void paintDuration() {
        for (int i = 0; i < durPills.length; i++) {
            boolean on = i == durationIdx;
            TextView p = durPills[i];
            int color = on ? Ui.ACCENT : Ui.SUB;
            p.setTextColor(color);
            p.setBackground(Ui.round(on ? Ui.blend(Ui.ACCENT, 0.18f) : Ui.blend(Ui.SUB, 0.08f),
                    11, act, 0));
            p.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD
                    : android.graphics.Typeface.DEFAULT);
        }
    }

    private TextView miniStat(LinearLayout parent, String label, String value) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(act, 12), Ui.dp(act, 8), Ui.dp(act, 12), Ui.dp(act, 8));
        box.setBackground(Ui.round(Ui.BG2, 10, act, Ui.STROKE));
        TextView v = Ui.text(act, value, 17, Ui.TEXT);
        v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        TextView l = Ui.text(act, label, 11, Ui.SUB);
        box.addView(v);
        box.addView(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = Ui.dp(act, 8);
        parent.addView(box, lp);
        return v;
    }

    public void onShow() {
        refreshEnv();
    }

    // ---------------- 环境 ----------------
    private void refreshEnv() {
        CarNet.Env e = CarNet.detect(act);
        envBox.removeAllViews();

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView ssid = Ui.text(act, e.wifi ? (e.ssid.isEmpty() ? "(无 SSID)" : e.ssid) : "未连接 Wi-Fi",
                16, e.wifi ? Ui.TEXT : Ui.WARN);
        ssid.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(ssid, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (e.wifi) {
            int c = e.vendor.isEmpty() ? Ui.INFO : Ui.ACCENT;
            head.addView(Ui.badge(act, e.vendor.isEmpty() ? "未识别车厂" : e.vendor, c));
        }
        envBox.addView(head);
        envBox.addView(Ui.spacer(act, 6));

        if (!e.wifi) {
            envBox.addView(Ui.text(act,
                    e.cellular ? "当前在用蜂窝数据。请先在系统设置里连接车机热点。" : "请先在系统设置里连接车机热点。",
                    12.5f, Ui.SUB));
            return;
        }

        envBox.addView(Ui.kv(act, "车机地址", e.gateway.isEmpty() ? "未取到" : e.gateway));
        envBox.addView(Ui.kv(act, "本机地址", e.localIp.isEmpty() ? "-" : e.localIp
                + (e.netmask.isEmpty() ? "" : " / " + e.netmask)));
        envBox.addView(Ui.kv(act, "信号", e.rssi + " dBm（" + CarNet.signalGrade(e.rssi) + "）"
                + (e.linkMbps > 0 ? " · 链路 " + e.linkMbps + " Mbps" : "")));
        envBox.addView(Ui.kv(act, "外网", e.hasInternet
                ? (e.validated ? "有（已通过系统验证）" : "有（未验证）")
                : "无（车机热点常见设计）"));

        String v = CarNet.matchVendor(e.ssid);
        if (v.isEmpty() && !e.gateway.isEmpty()) {
            envBox.addView(Ui.spacer(act, 4));
            envBox.addView(Ui.text(act,
                    "SSID 未匹配到车厂关键词，仍可按车机模式测试（以当前网关 " + e.gateway + " 为被测对象）。",
                    11.5f, Ui.SUB));
        }

        // 进页面先给出 Wi-Fi 侧能直接采到的维度，不必等诊断；
        // 诊断后 lastRep 已有完整维度（含探测结果），不能再被这份实时快照覆盖
        if (lastRep == null) renderProfile(Profile.radio(act, e));
    }

    // ---------------- 一键诊断 ----------------
    private void runDiag(boolean speed) {
        if (diagRunning) return;
        diagRunning = true;
        results.removeAllViews();
        results.setTag(null);
        summaryCard.setVisibility(View.GONE);
        summaryCard.removeAllViews();
        stageView.setText("准备中…");
        final long t0 = System.currentTimeMillis();
        act.async(() -> {
            CarDiag.Result rep = CarDiag.run(act, speed, new CarDiag.Progress() {
                public void onStage(String s) {
                    act.ui(() -> stageView.setText(s));
                }
                public void onItem(final DiagEngine.Item it) {
                    act.ui(() -> addItem(it));
                }
            });
            lastRep = rep;
            act.ui(() -> {
                diagRunning = false;
                stageView.setText("完成，用时 " + Fmt.duration(System.currentTimeMillis() - t0));
                renderProfile(rep.profile);
                showSummary(rep);
                refreshEnv();
            });
        });
    }

    private void addItem(DiagEngine.Item it) {
        if (results.getTag() != null) {
            results.removeAllViews();
            results.setTag(null);
        }
        int color = Ui.levelColor(it.level);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Ui.dp(act, 7), 0, Ui.dp(act, 7));

        TextView badge = Ui.text(act, it.icon(), 12, color);
        badge.setGravity(Gravity.CENTER);
        badge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        badge.setBackground(Ui.round(Ui.blend(color, 0.16f), 9, act, 0));
        int sz = Ui.dp(act, 24);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(sz, sz);
        blp.rightMargin = Ui.dp(act, 10);
        blp.topMargin = Ui.dp(act, 1);
        row.addView(badge, blp);

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = Ui.text(act, it.name, 13.5f, Ui.TEXT);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        TextView detail = Ui.text(act, it.detail, 12, color == Ui.OK ? Ui.SUB : color);
        detail.setTextIsSelectable(true);
        col.addView(name);
        col.addView(detail);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        results.addView(row);
        View div = new View(act);
        div.setBackgroundColor(Ui.STROKE);
        results.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
    }

    // ---------------- 统一维度 ----------------
    /**
     * 按分区渲染维度表。
     *
     * 只列出本侧有值的项，未采集的 TBOX 项合并成一行 key 清单——
     * 这样既保证维度完整可见，又不会让一屏全是「—」。key 保留英文原名，
     * 因为它是和 CellMon / TBOX 日志对接的锚点，翻译了反而对不上。
     */
    private void renderProfile(Profile p) {
        if (p == null || profileBox == null) return;
        profileBox.removeAllViews();
        for (String sec : p.sections()) {
            List<Profile.Metric> filled = new ArrayList<>();
            List<String> pend = new ArrayList<>();
            for (Profile.Metric m : p.section(sec)) {
                if (m.filled()) filled.add(m);
                else if (m.source == Profile.SRC_TBOX) pend.add(m.key);
            }
            if (filled.isEmpty() && pend.isEmpty()) continue;

            TextView head = Ui.text(act, sec, 11.5f, Ui.ACCENT);
            head.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            head.setPadding(0, Ui.dp(act, 9), 0, Ui.dp(act, 2));
            profileBox.addView(head);

            for (Profile.Metric m : filled) profileBox.addView(metricRow(m));

            if (!pend.isEmpty()) {
                StringBuilder b = new StringBuilder("待 TBOX：");
                for (int i = 0; i < pend.size(); i++) {
                    if (i > 0) b.append(" · ");
                    b.append(pend.get(i));
                }
                TextView t = Ui.text(act, b.toString(), 11, Ui.SUB);
                t.setTextIsSelectable(true);
                t.setPadding(0, Ui.dp(act, 3), 0, Ui.dp(act, 2));
                profileBox.addView(t);
            }
        }
    }

    private View metricRow(Profile.Metric m) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(act, 3), 0, Ui.dp(act, 3));

        TextView label = Ui.text(act, m.label, 12, Ui.SUB);
        row.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int c = m.level == DiagEngine.WARN ? Ui.WARN
                : m.level == DiagEngine.FAIL ? Ui.FAIL : Ui.TEXT;
        TextView val = Ui.text(act, m.display(), 12.5f, c);
        val.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        row.addView(val);

        TextView tag = Ui.text(act, "  " + m.sourceTag(), 10, Ui.SUB);
        row.addView(tag);
        return row;
    }

    private void showSummary(CarDiag.Result rep) {
        summaryCard.setVisibility(View.VISIBLE);
        summaryCard.removeAllViews();

        int score = rep.score;

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ScoreRingView ring = new ScoreRingView(act);
        ring.setScore(score);
        int rsz = Ui.dp(act, 76);
        head.addView(ring, new LinearLayout.LayoutParams(rsz, rsz));
        LinearLayout right = new LinearLayout(act);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(Ui.dp(act, 14), 0, 0, 0);
        TextView g = Ui.text(act, rep.grade() + " · 车机总评", 15.5f, Ui.TEXT);
        g.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        right.addView(g);
        right.addView(Ui.spacer(act, 3));
        String extra = rep.reachable
                ? (rep.openPorts.isEmpty() ? "车机在线 · 未开放端口" : "车机在线 · " + rep.openPorts.size() + " 个端口开放")
                : "车机不可达";
        right.addView(Ui.text(act, extra, 12.5f, Ui.SUB));
        head.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        summaryCard.addView(head);

        summaryCard.addView(Ui.divider(act));
        summaryCard.addView(Ui.text(act, rep.conclusion, 13.5f, Ui.TEXT));
        summaryCard.addView(Ui.spacer(act, 8));

        if (!rep.advice.isEmpty()) {
            summaryCard.addView(Ui.label(act, "改 进 建 议"));
            summaryCard.addView(Ui.spacer(act, 6));
            int i = 1;
            for (String a : rep.advice) {
                TextView t = Ui.text(act, i++ + ". " + a, 12.5f, Ui.WARN);
                t.setPadding(0, Ui.dp(act, 2), 0, Ui.dp(act, 2));
                summaryCard.addView(t);
            }
            summaryCard.addView(Ui.spacer(act, 8));
        }

        summaryCard.addView(Ui.primary(act, "保存 / 分享车机报告", () -> {
            String path = Report.save(act, rep.text, "car");
            if (path != null) act.toast("已保存：" + path);
            act.share(rep.text);
        }));
        summaryCard.addView(Ui.ghost(act, "仅复制文本", () -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    act.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("NetDiag", rep.text));
            act.toast("报告已复制到剪贴板");
        }));
    }

    // ---------------- 长稳测试 ----------------
    private void toggleStability() {
        if (stability.isRunning()) {
            stability.stop();
            stabilityBtn.setText("正在停止…");
            stabilityBtn.setEnabled(false);
            return;
        }
        CarNet.Env e = CarNet.detect(act);
        if (!e.wifi || e.gateway.isEmpty()) {
            act.toast("请先连接车机热点");
            return;
        }
        final String gw = e.gateway;
        final int secs = durations[durationIdx];

        // 探测端口可能要先扫一遍（最多几个百毫秒），放后台，避免卡住界面
        int known = 0;
        if (lastRep != null && lastRep.env != null && gw.equals(lastRep.env.gateway)) {
            known = lastRep.probePort;
        }
        final int knownPort = known;
        stabilityBtn.setText("准备中…");
        stabilityBtn.setEnabled(false);
        stHeadline.setText("正在确定探测方式…");
        stHeadline.setTextColor(Ui.SUB);

        act.async(() -> {
            int port = knownPort;
            if (port == 0) {
                for (int p : CarNet.PROBE_PORT_PRIORITY) {
                    com.cmos.netdiag.core.PortScan.Item it =
                            com.cmos.netdiag.core.PortScan.probe(gw, p, 500, false);
                    if (it.open) { port = p; break; }
                }
            }
            final int probePort = port;
            act.ui(() -> actuallyStartStability(gw, probePort, secs));
        });
    }

    private void actuallyStartStability(String gw, int probePort, int secs) {
        acquireWake();
        stabilityBtn.setText("停止测试");
        stabilityBtn.setEnabled(true);
        stabilityBtn.setBackground(Ui.round(Ui.FAIL, 12, act, 0));
        stabilityBtn.setTextColor(Ui.ON_ACCENT);
        stStrip.setText("");
        stHeadline.setText("采样中…");
        stHeadline.setTextColor(Ui.ACCENT);
        lastRtt = Double.NaN;

        stability.start(secs, gw, probePort, 1000, new StabilityTest.Listener() {
            public void onProbe(int seq, double rttMs, boolean ok) {
                if (ok && !Double.isNaN(rttMs)) lastRtt = rttMs;
            }

            public void onSecond(StabilityTest.Stats st) {
                act.ui(() -> renderStability(st, false));
            }

            public void onFinish(StabilityTest.Stats st) {
                act.ui(() -> {
                    renderStability(st, true);
                    resetStabilityBtn();
                    releaseWake();
                    // 长稳结果回填到「稳定性」分区：报告的这几项不能永远空着
                    if (lastRep != null && lastRep.profile != null) {
                        CarDiag.afterStability(lastRep, st);
                        renderProfile(lastRep.profile);
                        showSummary(lastRep);
                    }
                });
            }

            public void onNote(String note) {
                act.ui(() -> stNote.setText(note));
            }
        });
    }

    private void resetStabilityBtn() {
        stabilityBtn.setText("开始长稳测试");
        stabilityBtn.setEnabled(true);
        stabilityBtn.setBackground(Ui.round(Ui.ACCENT, 12, act, 0));
        stabilityBtn.setTextColor(Ui.ON_ACCENT);
    }

    private void renderStability(StabilityTest.Stats st, boolean done) {
        int used = (int) (st.elapsedMs() / 1000);
        stHeadline.setText(done
                ? "完成 · " + StabilityTest.grade(st)
                : "采样中 " + used + "s / " + (st.durationMs / 1000) + "s · " + StabilityTest.grade(st));
        stHeadline.setTextColor(done ? gradeColor(st) : Ui.ACCENT);

        stLoss.setText(String.format(java.util.Locale.US, "%.1f%%", st.loss()));
        stLoss.setTextColor(st.loss() <= 0 ? Ui.OK : st.loss() < 5 ? Ui.WARN : Ui.FAIL);

        stRtt.setText(Double.isNaN(lastRtt) ? "-" : String.format(java.util.Locale.US, "%.0f", lastRtt) + "ms");
        stRtt.setTextColor(Ui.TEXT);

        stOutage.setText(String.valueOf(st.outages));
        stOutage.setTextColor(st.outages == 0 ? Ui.OK : st.outages <= 2 ? Ui.WARN : Ui.FAIL);

        stStrip.setText(stripOf(st));
        stStrip.setTextColor(done ? gradeColor(st) : Ui.OK);

        if (done) {
            stNote.setText(StabilityTest.summary(st)
                    + "\n每格 1 秒：. 正常   - 偏高   x 部分丢   # 全丢");
        }
    }

    private static int gradeColor(StabilityTest.Stats st) {
        if (st.outages == 0 && st.loss() < 0.5) return Ui.OK;
        if (st.outages <= 1 && st.loss() < 3) return Ui.OK;
        if (st.loss() < 10) return Ui.WARN;
        return Ui.FAIL;
    }

    /** 每秒一格的字符条，最近 240 秒滚动显示 */
    private String stripOf(StabilityTest.Stats st) {
        int[] arr = st.secondState;
        if (arr == null || arr.length == 0) return "";
        int upto = Math.min(arr.length - 1, (int) (st.elapsedMs() / 1000));
        int from = Math.max(0, upto - 239);
        StringBuilder b = new StringBuilder();
        for (int i = from; i <= upto; i++) {
            switch (arr[i]) {
                case 1: b.append('.'); break;
                case 2: b.append('-'); break;
                case 3: b.append('x'); break;
                case 4: b.append('#'); break;
                default: b.append(' '); break;
            }
        }
        return b.toString();
    }

    private void acquireWake() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) act.getSystemService(android.content.Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netdiag:carstability");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(11 * 60 * 1000L);
        } catch (Throwable ignore) {}
    }

    private void releaseWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignore) {}
    }

    public void onHide() {
        // 切页不打断测试，仅释放屏幕常亮之外的资源；长稳测试本身继续跑
    }
}
