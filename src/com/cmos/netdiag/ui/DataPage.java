package com.cmos.netdiag.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.cmos.netdiag.MainActivity;
import com.cmos.netdiag.core.License;
import com.cmos.netdiag.core.Updater;
import com.cmos.netdiag.route.CloudSyncProviders;
import com.cmos.netdiag.route.KeepAlive;
import com.cmos.netdiag.route.RouteAnalyzer;
import com.cmos.netdiag.route.RouteConfig;
import com.cmos.netdiag.route.RouteLog;
import com.cmos.netdiag.route.RouteSync;
import com.cmos.netdiag.route.RouteTrack;
import com.cmos.netdiag.route.SwitchTrack;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 数据与设置页：拆分为「路测记录」与「保活与设置」两栏，清爽聚焦不混杂。
 */
public final class DataPage extends Page {

    private static final String BADGE_PREFS = "netdiag_badge_cache_v1";

    private RouteConfig cfg;
    private TextView segFiles, segSettings;
    private LinearLayout filesPane, settingsPane;
    private LinearLayout fileBox, protectBox, syncBox, webhookBox, licBox;
    private TextView syncBtn, syncSummary;
    private FrameLayout autoSyncSwitch, webhookSwitch;
    private int activeTab = 0; // 0 = 记录, 1 = 设置
    private int fileLoadGen = 0;

    public DataPage(MainActivity act) {
        super(act);
    }

    @Override
    public String title() {
        return "数据";
    }

    @Override
    public View onCreate() {
        cfg = RouteConfig.load(act);
        begin(null);

        // 顶部两栏切换：路测记录 | 保活与设置
        LinearLayout segWrap = new LinearLayout(act);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setPadding(Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4), Ui.dp(act, 4));
        segWrap.setBackground(Ui.segTrack(act));
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.bottomMargin = Ui.dp(act, 12);
        segFiles = segBtn("路测记录", () -> switchTab(0));
        segSettings = segBtn("保活与设置", () -> switchTab(1));
        segWrap.addView(segFiles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(segSettings, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(segWrap, swlp);

        // ---- 1. 路测记录页 ----
        filesPane = new LinearLayout(act);
        filesPane.setOrientation(LinearLayout.VERTICAL);
        body.addView(filesPane);

        LinearLayout fc = Ui.card(act);
        filesPane.addView(fc);

        LinearLayout fHead = new LinearLayout(act);
        fHead.setOrientation(LinearLayout.HORIZONTAL);
        fHead.setGravity(Gravity.CENTER_VERTICAL);
        syncSummary = Ui.text(act, "", 13, Ui.TEXT);
        syncSummary.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        fHead.addView(syncSummary, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        syncBtn = Ui.text(act, "同步云端", 12.5f, Ui.ON_ACCENT);
        syncBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        syncBtn.setPadding(Ui.dp(act, 12), Ui.dp(act, 6), Ui.dp(act, 12), Ui.dp(act, 6));
        syncBtn.setBackground(Ui.ripple(Ui.gradient(Ui.ACCENT, Ui.ACCENT_DEEP, 99, act), Ui.RIPPLE_ON_ACCENT));
        syncBtn.setOnClickListener(v -> syncNow());
        fHead.addView(syncBtn);
        fc.addView(fHead);
        fc.addView(Ui.divider(act));

        fileBox = new LinearLayout(act);
        fileBox.setOrientation(LinearLayout.VERTICAL);
        fc.addView(fileBox);

        // ---- 2. 保活与设置页 ----
        settingsPane = new LinearLayout(act);
        settingsPane.setOrientation(LinearLayout.VERTICAL);
        body.addView(settingsPane);

        LinearLayout pc = Ui.card(act);
        settingsPane.addView(pc);
        pc.addView(Ui.h2(act, "后台保活"));
        pc.addView(Ui.spacer(act, 6));
        protectBox = new LinearLayout(act);
        protectBox.setOrientation(LinearLayout.VERTICAL);
        pc.addView(protectBox);

        LinearLayout sc = Ui.card(act);
        settingsPane.addView(sc);
        sc.addView(Ui.h2(act, "云端同步"));
        sc.addView(Ui.spacer(act, 6));
        syncBox = new LinearLayout(act);
        syncBox.setOrientation(LinearLayout.VERTICAL);
        sc.addView(syncBox);

        LinearLayout wc = Ui.card(act);
        settingsPane.addView(wc);
        wc.addView(Ui.h2(act, "群消息推送"));
        wc.addView(Ui.spacer(act, 6));
        webhookBox = new LinearLayout(act);
        webhookBox.setOrientation(LinearLayout.VERTICAL);
        wc.addView(webhookBox);

        licBox = Ui.card(act);
        settingsPane.addView(licBox);

        switchTab(activeTab);
        refreshAll();
        return scroll;
    }

    private TextView segBtn(String label, Runnable onTap) {
        TextView t = Ui.text(act, label, 13.5f, Ui.SUB);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(act, 9), 0, Ui.dp(act, 9));
        t.setClickable(true);
        t.setOnClickListener(v -> onTap.run());
        return t;
    }

    private void switchTab(int idx) {
        activeTab = idx;
        paintSeg(segFiles, activeTab == 0);
        paintSeg(segSettings, activeTab == 1);
        filesPane.setVisibility(activeTab == 0 ? View.VISIBLE : View.GONE);
        settingsPane.setVisibility(activeTab == 1 ? View.VISIBLE : View.GONE);
    }

    private void paintSeg(TextView t, boolean on) {
        t.setTextColor(on ? Ui.TEXT : Ui.SUB);
        t.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        t.setBackground(on ? Ui.segActive(act) : Ui.round(0x00000000, 9, act, 0));
        t.setElevation(on ? Ui.dp(act, 1f) : 0f);
    }

    @Override
    public void onShow() {
        cfg = RouteConfig.load(act);
        refreshAll();
    }

    private void refreshAll() {
        if (fileBox == null) return;
        fillFiles();
        fillProtect();
        fillSyncConfig();
        fillWebhookConfig();
        fillLicenseAndVersion();
    }

    private void fillFiles() {
        fileBox.removeAllViews();
        List<File> fs = RouteLog.list(act);
        int pending = 0;
        for (File f : fs) {
            if (!RouteSync.isSynced(act, f)) pending++;
        }
        String head = fs.size() + " 份记录" + (pending > 0 ? " · " + pending + " 待传" : " · 已同步");
        syncSummary.setText(head);
        syncSummary.setTextColor(pending > 0 ? Ui.WARN : Ui.TEXT);

        if (fs.isEmpty()) {
            fileBox.addView(Ui.text(act, "暂无路测记录", 13, Ui.SUB));
            return;
        }
        final int gen = ++fileLoadGen;
        final SharedPreferences sp = act.getSharedPreferences(BADGE_PREFS, Context.MODE_PRIVATE);
        final List<PendingRow> pendingScan = new ArrayList<>();

        int n = Math.min(20, fs.size());
        for (int i = 0; i < n; i++) {
            final File f = fs.get(i);
            String size = f.length() >= 1024 * 1024
                    ? String.format(Locale.US, "%.1f MB", f.length() / (1024.0 * 1024.0))
                    : String.format(Locale.US, "%.0f KB", Math.max(1, f.length() / 1024.0));
            boolean up = RouteSync.isSynced(act, f);
            boolean writing = (RouteTrack.STATE.running
                    && f.getAbsolutePath().equals(RouteTrack.STATE.file))
                    || (SwitchTrack.STATE.running
                    && f.getAbsolutePath().equals(SwitchTrack.STATE.file));

            LinearLayout item = new LinearLayout(act);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(0, Ui.dp(act, 8), 0, Ui.dp(act, 8));

            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView dot = Ui.text(act, "●", 11, writing ? Ui.ACCENT : Ui.SUB);
            dot.setPadding(0, 0, Ui.dp(act, 7), 0);
            top.addView(dot);

            TextView name = Ui.text(act, f.getName(), 12.5f, Ui.TEXT);
            name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(name);

            String syncTag = writing ? " ·采集中" : (up ? " ✓" : " ·待传");
            int col = writing ? Ui.ACCENT : (up ? Ui.OK : Ui.WARN);
            TextView sz = Ui.text(act, size + syncTag, 11.5f, col);
            sz.setPadding(Ui.dp(act, 6), 0, 0, 0);
            top.addView(sz);
            item.addView(top);

            TextView meta = Ui.text(act, "", 11.5f, Ui.SUB);
            meta.setPadding(Ui.dp(act, 17), Ui.dp(act, 3), 0, 0);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            item.addView(meta);

            if (writing) {
                meta.setText(modeGuess(f.getName()) + " · 采集中");
                meta.setTextColor(Ui.ACCENT);
            } else {
                RouteAnalyzer.FileBadge badge = loadCachedBadge(sp, f);
                if (badge != null) {
                    applyBadge(dot, meta, badge);
                } else {
                    meta.setText(modeGuess(f.getName()) + " · 分析中…");
                    pendingScan.add(new PendingRow(f, dot, meta));
                }
            }

            item.setOnClickListener(v -> openSummary(f));
            item.setOnLongClickListener(v -> {
                if (writing) {
                    act.toast("采集中不能删除");
                    return true;
                }
                confirmDelete(f);
                return true;
            });
            fileBox.addView(item);
            if (i < n - 1) fileBox.addView(Ui.divider(act));
        }

        if (!pendingScan.isEmpty()) {
            act.async(() -> {
                SharedPreferences.Editor ed = sp.edit();
                boolean dirty = false;
                for (PendingRow pr : pendingScan) {
                    if (gen != fileLoadGen) break;
                    RouteAnalyzer.FileBadge b = RouteAnalyzer.badgeOf(pr.file);
                    if (b == null) continue;
                    ed.putString(RouteAnalyzer.cacheKeyOf(pr.file), b.serialize());
                    dirty = true;
                    final RouteAnalyzer.FileBadge fb = b;
                    act.ui(() -> {
                        if (gen == fileLoadGen) applyBadge(pr.dot, pr.meta, fb);
                    });
                }
                if (dirty) ed.apply();
            });
        }
    }

    private static final class PendingRow {
        final File file;
        final TextView dot;
        final TextView meta;

        PendingRow(File file, TextView dot, TextView meta) {
            this.file = file;
            this.dot = dot;
            this.meta = meta;
        }
    }

    private static RouteAnalyzer.FileBadge loadCachedBadge(SharedPreferences sp, File f) {
        RouteAnalyzer.FileBadge mem = RouteAnalyzer.peekBadge(f);
        if (mem != null) return mem;
        String raw = sp.getString(RouteAnalyzer.cacheKeyOf(f), null);
        RouteAnalyzer.FileBadge b = RouteAnalyzer.FileBadge.deserialize(raw);
        if (b != null) RouteAnalyzer.putBadge(f, b);
        return b;
    }

    private static void applyBadge(TextView dot, TextView meta, RouteAnalyzer.FileBadge b) {
        int c = RouteSummaryDialog.colorOf(b.level);
        dot.setText("●");
        dot.setTextColor(c);
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(b.modeShort()).append("] ");
        sb.append(b.statusLabel());
        if (!b.tag.isEmpty()) sb.append(" · ").append(b.tag);
        if (!b.dur.isEmpty()) sb.append(" · ").append(b.dur);
        if (!b.headline.isEmpty() && b.level > RouteAnalyzer.LEVEL_OK) {
            sb.append(" · ").append(b.headline);
        }
        meta.setText(sb.toString());
        meta.setTextColor(b.level == RouteAnalyzer.LEVEL_SEVERE ? Ui.FAIL
                : (b.level == RouteAnalyzer.LEVEL_WARN ? Ui.WARN : Ui.SUB));
    }

    private static String modeGuess(String fn) {
        if (fn.startsWith("cartest_")) return "[车机]";
        if (fn.startsWith("switchtest_")) return "[切网]";
        return "[蜂窝]";
    }

    private void confirmDelete(File f) {
        new AlertDialog.Builder(act)
                .setTitle("删除文件？")
                .setMessage(f.getName())
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> {
                    if (f.delete()) {
                        act.toast("已删除");
                        fillFiles();
                    } else {
                        act.toast("删除失败");
                    }
                })
                .show();
    }

    private void fillProtect() {
        protectBox.removeAllViews();
        boolean bat = KeepAlive.isIgnoringBattery(act);
        boolean bgLoc = KeepAlive.hasBackgroundLocation(act);
        boolean notif = KeepAlive.hasNotification(act);

        protectRow("电池白名单", bat ? "已开启 ✓" : "去开启", bat ? Ui.OK : Ui.WARN,
                () -> KeepAlive.requestIgnoreBattery(act), true);
        protectRow("始终定位", bgLoc ? "已开启 ✓" : "去设置", bgLoc ? Ui.OK : Ui.WARN,
                () -> KeepAlive.promptBackgroundLocation(act), true);
        protectRow("通知权限", notif ? "已开启 ✓" : "去设置", notif ? Ui.OK : Ui.WARN,
                () -> KeepAlive.openAppSettings(act), true);
        protectRow("自启动 / 省电无限制", "去设置 ›", Ui.ACCENT,
                () -> KeepAlive.openAutoStart(act), true);
        protectRow("防冻结指引 · " + KeepAlive.brandName(), "查看 ›", Ui.OK,
                this::showBrandGuide, false);
    }

    private void showBrandGuide() {
        new AlertDialog.Builder(act)
                .setTitle("防息屏指引 · " + KeepAlive.brandName())
                .setMessage(KeepAlive.brandGuideText())
                .setNegativeButton("应用详情", (d, w) -> KeepAlive.openAppSettings(act))
                .setNeutralButton("省电白名单", (d, w) -> KeepAlive.requestIgnoreBattery(act))
                .setPositiveButton("自启动", (d, w) -> KeepAlive.openAutoStart(act))
                .show();
    }

    private void protectRow(String title, String action, int color, Runnable onTap, boolean div) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(act, 7), 0, Ui.dp(act, 7));
        TextView k = Ui.text(act, title, 13.5f, Ui.TEXT);
        k.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.text(act, action, 13, color);
        v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        r.addView(k);
        r.addView(v);
        r.setOnClickListener(x -> onTap.run());
        protectBox.addView(r);
        if (div) protectBox.addView(Ui.divider(act));
    }

    private void fillSyncConfig() {
        syncBox.removeAllViews();

        LinearLayout swRow = new LinearLayout(act);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        swRow.setPadding(0, Ui.dp(act, 5), 0, Ui.dp(act, 5));
        TextView swk = Ui.text(act, "自动云端同步", 13.5f, Ui.TEXT);
        swk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoSyncSwitch = Ui.toggleSwitch(act, cfg.syncEnabled);
        swRow.addView(swk);
        swRow.addView(autoSyncSwitch);
        swRow.setOnClickListener(v -> {
            cfg.syncEnabled = !cfg.syncEnabled;
            cfg.save(act);
            Ui.setToggleChecked(autoSyncSwitch, cfg.syncEnabled);
        });
        syncBox.addView(swRow);
        syncBox.addView(Ui.divider(act));

        LinearLayout dRow = new LinearLayout(act);
        dRow.setOrientation(LinearLayout.HORIZONTAL);
        dRow.setGravity(Gravity.CENTER_VERTICAL);
        dRow.setPadding(0, Ui.dp(act, 5), 0, Ui.dp(act, 5));
        TextView dk = Ui.text(act, "诊断报告自动上云", 13.5f, Ui.TEXT);
        dk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout dSw = Ui.toggleSwitch(act, cfg.diagAutoUpload);
        dRow.addView(dk);
        dRow.addView(dSw);
        dRow.setOnClickListener(v -> {
            cfg.diagAutoUpload = !cfg.diagAutoUpload;
            cfg.save(act);
            Ui.setToggleChecked(dSw, cfg.diagAutoUpload);
        });
        syncBox.addView(dRow);
        syncBox.addView(Ui.divider(act));

        // 同步方式选择器（自建服务 / WebDAV / S3 对象存储 / GitHub 仓库）
        settingRowAccent("同步方式", cfg.syncTypeLabel() + " ›", this::pickSyncType, true);

        if (RouteConfig.SYNC_WEBDAV.equals(cfg.syncType)) {
            LinearLayout pr = new LinearLayout(act);
            pr.setOrientation(LinearLayout.HORIZONTAL);
            pr.addView(Ui.pill(act, "坚果云模板", Ui.ACCENT, () -> {
                cfg.webdavUrl = "https://dav.jianguoyun.com/dav/C-Link/";
                cfg.save(act);
                fillSyncConfig();
            }));
            pr.addView(Ui.pill(act, "AList / NAS 模板", Ui.SUB, () -> {
                cfg.webdavUrl = "http://192.168.1.100:5244/dav/C-Link/";
                cfg.save(act);
                fillSyncConfig();
            }));
            syncBox.addView(Ui.hbar(act, pr));

            settingRow("WebDAV 地址", shortVal(cfg.webdavUrl, "未配置") + " ›", () ->
                    editText("WebDAV 目录地址", cfg.webdavUrl, v -> {
                        cfg.webdavUrl = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("账号", shortVal(cfg.webdavUser, "未填写") + " ›", () ->
                    editText("WebDAV 用户名 / 邮箱", cfg.webdavUser, v -> {
                        cfg.webdavUser = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("应用密码", RouteSync.maskToken(cfg.webdavPass) + " ›", () ->
                    editText("WebDAV 密码 / 应用密码", cfg.webdavPass, v -> {
                        cfg.webdavPass = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
        } else if (RouteConfig.SYNC_S3.equals(cfg.syncType)) {
            LinearLayout pr = new LinearLayout(act);
            pr.setOrientation(LinearLayout.HORIZONTAL);
            pr.addView(Ui.pill(act, "阿里云 OSS", Ui.ACCENT, () -> {
                cfg.s3Endpoint = "https://oss-cn-hangzhou.aliyuncs.com";
                cfg.s3Region = "cn-hangzhou";
                cfg.save(act);
                fillSyncConfig();
            }));
            pr.addView(Ui.pill(act, "腾讯云 COS", Ui.SUB, () -> {
                cfg.s3Endpoint = "https://cos.ap-guangzhou.myqcloud.com";
                cfg.s3Region = "ap-guangzhou";
                cfg.save(act);
                fillSyncConfig();
            }));
            pr.addView(Ui.pill(act, "Cloudflare R2", Ui.SUB, () -> {
                cfg.s3Endpoint = "https://<account_id>.r2.cloudflarestorage.com";
                cfg.s3Region = "auto";
                cfg.save(act);
                fillSyncConfig();
            }));
            pr.addView(Ui.pill(act, "MinIO", Ui.SUB, () -> {
                cfg.s3Endpoint = "http://192.168.1.100:9000";
                cfg.s3Region = "us-east-1";
                cfg.save(act);
                fillSyncConfig();
            }));
            syncBox.addView(Ui.hbar(act, pr));

            settingRow("Endpoint", shortVal(cfg.s3Endpoint, "未配置") + " ›", () ->
                    editText("S3 Endpoint 地址", cfg.s3Endpoint, v -> {
                        cfg.s3Endpoint = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("Bucket", shortVal(cfg.s3Bucket, "未填写") + " ›", () ->
                    editText("存储桶名称（Bucket）", cfg.s3Bucket, v -> {
                        cfg.s3Bucket = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("Region / 目录", (cfg.s3Region.isEmpty() ? "自动" : cfg.s3Region)
                    + " · " + (cfg.s3Prefix.isEmpty() ? "/" : cfg.s3Prefix) + " ›", () ->
                    editText("Region（如 cn-hangzhou 或 auto）", cfg.s3Region, v -> {
                        cfg.s3Region = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("AccessKey", RouteSync.maskToken(cfg.s3AccessKey) + " ›", () ->
                    editText("AccessKey ID", cfg.s3AccessKey, v -> {
                        cfg.s3AccessKey = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("SecretKey", RouteSync.maskToken(cfg.s3SecretKey) + " ›", () ->
                    editText("SecretAccessKey", cfg.s3SecretKey, v -> {
                        cfg.s3SecretKey = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
        } else if (RouteConfig.SYNC_GITHUB.equals(cfg.syncType)) {
            settingRow("仓库", shortVal(cfg.ghRepo, "owner/repo") + " ›", () ->
                    editText("GitHub 仓库（如 user/clink-logs）", cfg.ghRepo, v -> {
                        cfg.ghRepo = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("分支 / 目录", cfg.ghBranch + " · " + (cfg.ghPath.isEmpty() ? "/" : cfg.ghPath) + " ›", () ->
                    editText("目标分支（默认 main）", cfg.ghBranch, v -> {
                        cfg.ghBranch = v.trim().isEmpty() ? "main" : v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("PAT 令牌", RouteSync.maskToken(cfg.ghToken) + " ›", () ->
                    editText("GitHub Personal Access Token", cfg.ghToken, v -> {
                        cfg.ghToken = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
        } else {
            settingRow("服务器", RouteSync.hostOf(cfg.syncUrl) + " ›", () ->
                    editText("自建接收端地址", cfg.syncUrl, v -> {
                        cfg.syncUrl = RouteSync.normalize(v);
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
            settingRow("令牌", RouteSync.maskToken(cfg.syncToken) + " ›", () ->
                    editText("同步令牌", cfg.syncToken, v -> {
                        cfg.syncToken = v.trim();
                        cfg.save(act);
                        fillSyncConfig();
                    }), true);
        }

        // 测试当前通道连通性
        TextView testBtn = Ui.ghost(act, "测试云端连接", null);
        testBtn.setOnClickListener(v -> {
            testBtn.setEnabled(false);
            testBtn.setText("测试中…");
            RouteSync.testConnectionAsync(act, (ok, msg) -> act.ui(() -> {
                testBtn.setEnabled(true);
                testBtn.setText("测试云端连接");
                Toast.makeText(act, (ok ? "✓ " : "✗ ") + msg, Toast.LENGTH_LONG).show();
            }));
        });
        syncBox.addView(testBtn);
    }

    private void pickSyncType() {
        final String[] labels = {
                com.cmos.netdiag.core.Channel.PLAY_STORE ? "自定义 HTTP 服务" : "自建服务（C-Link 默认）",
                "WebDAV 网盘（坚果云 / NAS / AList）",
                "S3 对象存储（阿里云 / 腾讯 / R2 / MinIO）",
                "GitHub 私有仓库（免费归档）"
        };
        final String[] types = {
                RouteConfig.SYNC_CUSTOM,
                RouteConfig.SYNC_WEBDAV,
                RouteConfig.SYNC_S3,
                RouteConfig.SYNC_GITHUB
        };
        int cur = 0;
        for (int i = 0; i < types.length; i++) {
            if (types[i].equals(cfg.syncType)) { cur = i; break; }
        }
        new AlertDialog.Builder(act)
                .setTitle("选择云端同步方式")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    cfg.syncType = types[which];
                    cfg.save(act);
                    d.dismiss();
                    fillSyncConfig();
                    fillFiles();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void fillWebhookConfig() {
        if (webhookBox == null) return;
        webhookBox.removeAllViews();

        LinearLayout swRow = new LinearLayout(act);
        swRow.setOrientation(LinearLayout.HORIZONTAL);
        swRow.setGravity(Gravity.CENTER_VERTICAL);
        swRow.setPadding(0, Ui.dp(act, 5), 0, Ui.dp(act, 5));
        TextView swk = Ui.text(act, "停测自动发群摘要", 13.5f, Ui.TEXT);
        swk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        webhookSwitch = Ui.toggleSwitch(act, cfg.webhookEnabled);
        swRow.addView(swk);
        swRow.addView(webhookSwitch);
        swRow.setOnClickListener(v -> {
            cfg.webhookEnabled = !cfg.webhookEnabled;
            cfg.save(act);
            Ui.setToggleChecked(webhookSwitch, cfg.webhookEnabled);
        });
        webhookBox.addView(swRow);
        webhookBox.addView(Ui.divider(act));

        LinearLayout wRow = new LinearLayout(act);
        wRow.setOrientation(LinearLayout.HORIZONTAL);
        wRow.setGravity(Gravity.CENTER_VERTICAL);
        wRow.setPadding(0, Ui.dp(act, 7), 0, Ui.dp(act, 7));
        TextView wk = Ui.text(act, "Webhook 地址", 13.5f, Ui.TEXT);
        wk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView wv = Ui.text(act, webhookLabel(cfg.webhookUrl) + " ›", 13,
                cfg.webhookUrl.isEmpty() ? Ui.SUB : Ui.ACCENT);
        wRow.addView(wk);
        wRow.addView(wv);
        wRow.setOnClickListener(v -> editText("企微 / 飞书 / 钉钉 Webhook URL", cfg.webhookUrl, val -> {
            cfg.webhookUrl = val.trim();
            cfg.save(act);
            fillWebhookConfig();
        }));
        webhookBox.addView(wRow);
        webhookBox.addView(Ui.divider(act));

        TextView pushBtn = Ui.ghost(act, "发送测试消息", null);
        pushBtn.setOnClickListener(v -> {
            if (cfg.webhookUrl.trim().isEmpty()) {
                act.toast("请先配置 Webhook 地址");
                return;
            }
            pushBtn.setEnabled(false);
            pushBtn.setText("发送中…");
            act.async(() -> {
                CloudSyncProviders.OpResult r = CloudSyncProviders.sendWebhook(
                        cfg.webhookUrl,
                        "C-Link 连接测试",
                        "【C-Link 测试通知】\n群机器人 Webhook 已连通，路测或切网测试结束后将自动推送 🟢🟡🔴 异常总结。");
                act.ui(() -> {
                    pushBtn.setEnabled(true);
                    pushBtn.setText("发送测试消息");
                    Toast.makeText(act, (r.ok ? "✓ " : "✗ ") + r.msg, Toast.LENGTH_LONG).show();
                });
            });
        });
        webhookBox.addView(pushBtn);
    }

    private static String webhookLabel(String u) {
        if (u == null || u.trim().isEmpty()) return "企微 / 飞书 / 钉钉";
        String lo = u.toLowerCase(Locale.US);
        if (lo.contains("qyapi.weixin.qq.com")) return "企业微信（已配置）";
        if (lo.contains("feishu.cn") || lo.contains("larksuite.com")) return "飞书（已配置）";
        if (lo.contains("oapi.dingtalk.com")) return "钉钉（已配置）";
        return "自定义（已配置）";
    }

    private static String shortVal(String s, String def) {
        if (s == null || s.trim().isEmpty()) return def;
        String t = s.trim();
        if (t.startsWith("https://")) t = t.substring(8);
        else if (t.startsWith("http://")) t = t.substring(7);
        return t.length() > 26 ? t.substring(0, 25) + "…" : t;
    }

    private void settingRowAccent(String label, String val, Runnable onTap, boolean div) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(act, 7), 0, Ui.dp(act, 7));
        TextView k = Ui.text(act, label, 13.5f, Ui.TEXT);
        k.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.text(act, val, 13, Ui.ACCENT);
        v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        r.addView(k);
        r.addView(v);
        r.setOnClickListener(x -> onTap.run());
        syncBox.addView(r);
        if (div) syncBox.addView(Ui.divider(act));
    }

    private void settingRow(String label, String val, Runnable onTap, boolean div) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(act, 7), 0, Ui.dp(act, 7));
        TextView k = Ui.text(act, label, 13.5f, Ui.TEXT);
        k.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.text(act, val, 13, Ui.SUB);
        r.addView(k);
        r.addView(v);
        r.setOnClickListener(x -> onTap.run());
        syncBox.addView(r);
        if (div) syncBox.addView(Ui.divider(act));
    }

    private void fillLicenseAndVersion() {
        licBox.removeAllViews();
        licBox.addView(Ui.h2(act, com.cmos.netdiag.core.Channel.PLAY_STORE ? "关于与隐私" : "授权与版本"));
        licBox.addView(Ui.spacer(act, 8));

        if (!com.cmos.netdiag.core.Channel.PLAY_STORE) {
            License.Info info = License.local(act);
            String code = License.deviceCode(act);

            LinearLayout lr = new LinearLayout(act);
            lr.setOrientation(LinearLayout.HORIZONTAL);
            lr.setGravity(Gravity.CENTER_VERTICAL);
            lr.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4));
            LinearLayout lcol = new LinearLayout(act);
            lcol.setOrientation(LinearLayout.VERTICAL);
            TextView lt = Ui.text(act, info.label(), 13.5f, info.active ? Ui.OK : Ui.WARN);
            lt.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            lcol.addView(lt);
            TextView lc = Ui.text(act, info.detailLine(code), 12, Ui.SUB);
            lc.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("deviceCode", code));
                    act.toast("已复制：" + code);
                }
            });
            lcol.addView(lc);
            lr.addView(lcol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView lbtn = Ui.pill(act, info.active ? "刷新" : "激活", Ui.ACCENT, () ->
                    LicenseDialog.show(act, info, g -> fillLicenseAndVersion()));
            ((LinearLayout.LayoutParams) lbtn.getLayoutParams()).rightMargin = 0;
            lr.addView(lbtn);
            licBox.addView(lr);

            licBox.addView(Ui.divider(act));
        }

        LinearLayout vr = new LinearLayout(act);
        vr.setOrientation(LinearLayout.HORIZONTAL);
        vr.setGravity(Gravity.CENTER_VERTICAL);
        vr.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4));
        TextView vt = Ui.text(act, com.cmos.netdiag.core.Channel.APP_NAME + " v"
                + Updater.localName(act) + " (" + Updater.localCode(act) + ")", 13.5f, Ui.TEXT);
        vt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        vr.addView(vt);
        if (!com.cmos.netdiag.core.Channel.PLAY_STORE) {
            TextView vbtn = Ui.pill(act, "检查更新", Ui.ACCENT, () -> UpdateDialog.checkAsync(act, true));
            ((LinearLayout.LayoutParams) vbtn.getLayoutParams()).rightMargin = 0;
            vr.addView(vbtn);
        }
        licBox.addView(vr);

        licBox.addView(Ui.divider(act));

        LinearLayout pr = new LinearLayout(act);
        pr.setOrientation(LinearLayout.HORIZONTAL);
        pr.setGravity(Gravity.CENTER_VERTICAL);
        pr.setPadding(0, Ui.dp(act, 6), 0, Ui.dp(act, 4));
        TextView pk = Ui.text(act, "隐私政策", 13.5f, Ui.TEXT);
        pk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pv = Ui.text(act, "查看 ›", 13, Ui.SUB);
        pr.addView(pk);
        pr.addView(pv);
        pr.setOnClickListener(v -> act.openUrl(com.cmos.netdiag.core.Channel.PRIVACY_URL));
        licBox.addView(pr);
    }

    private void syncNow() {
        if (RouteSync.isRunning()) {
            Toast.makeText(act, "同步中…", Toast.LENGTH_SHORT).show();
            return;
        }
        syncBtn.setEnabled(false);
        syncBtn.setText("同步中…");
        String exclude = RouteTrack.STATE.running ? RouteTrack.STATE.file
                : (SwitchTrack.STATE.running ? SwitchTrack.STATE.file : null);
        RouteSync.syncAsync(act, exclude, (ok, fail, msg) -> act.ui(() -> {
            syncBtn.setEnabled(true);
            syncBtn.setText("同步云端");
            fillFiles();
            Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
        }));
    }

    private void openSummary(File f) {
        act.toast("正在分析…");
        act.async(() -> {
            RouteAnalyzer.Summary sum = RouteAnalyzer.analyze(f);
            RouteAnalyzer.FileBadge b = RouteAnalyzer.badgeFromSummary(sum);
            RouteAnalyzer.putBadge(f, b);
            act.getSharedPreferences(BADGE_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(RouteAnalyzer.cacheKeyOf(f), b.serialize()).apply();
            act.ui(() -> RouteSummaryDialog.show(act, sum));
        });
    }

    private interface TextOk {
        void ok(String v);
    }

    private void editText(String title, String cur, TextOk cb) {
        EditText e = Ui.input(act, "", cur == null ? "" : cur);
        FrameLayout wrap = new FrameLayout(act);
        int p = Ui.dp(act, 18);
        wrap.setPadding(p, Ui.dp(act, 8), p, 0);
        wrap.addView(e);
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(wrap)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> cb.ok(e.getText().toString()))
                .show();
    }
}
