package com.cmos.netdiag.route;

import android.app.Activity;
import android.app.AlarmManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import java.util.Locale;

/**
 * 后台保活与出发前环境自检工具。
 *
 * 集中处理路测最容易踩的四个坑：
 * 1. 未忽略电池优化（国产 ROM 息屏 5~15 分钟直接冻结进程）；
 * 2. 缺定位/后台定位/通知权限（Android 13+ 无通知易被杀，Android 14+ 缺定位拉不起前台服务）；
 * 3. VPN 开启（测速和 Ping 全部绕道）；
 * 4. 网络状态与采集模式不匹配（蜂窝模式连着 Wi-Fi / 车机模式没连 Wi-Fi）。
 */
public final class KeepAlive {

    private KeepAlive() {}

    public static boolean isIgnoringBattery(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasFineLocation(Context ctx) {
        return ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasBackgroundLocation(Context ctx) {
        if (Build.VERSION.SDK_INT < 29) return hasFineLocation(ctx);
        return ctx.checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasNotification(Context ctx) {
        if (Build.VERSION.SDK_INT < 33) return true;
        return ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 弹出系统「忽略电池优化」白名单请求，失败时退回系统电池设置页 */
    public static void requestIgnoreBattery(Activity act) {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
            return;
        } catch (Throwable ignore) {
        }
        try {
            act.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            return;
        } catch (Throwable ignore) {
        }
        openAppSettings(act);
    }

    /** 打开各厂商自启动/后台管理页，兜底到应用详情页 */
    public static void openAutoStart(Activity act) {
        String[][] targets = {
                // 小米 / HyperOS / MIUI
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                // 华为 / 荣耀
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                // OPPO / OnePlus / Realme
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"},
                // vivo
                {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
        };
        for (String[] pair : targets) {
            try {
                Intent i = new Intent();
                i.setComponent(new ComponentName(pair[0], pair[1]));
                if (act.getPackageManager().resolveActivity(i, 0) != null) {
                    act.startActivity(i);
                    return;
                }
            } catch (Throwable ignore) {
            }
        }
        openAppSettings(act);
    }

    public static void openAppSettings(Activity act) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
        } catch (Throwable ignore) {
        }
    }

    /**
     * Google Play 合规前置说明弹窗（Prominent Disclosure）：
     * 在引导用户授予「始终允许定位（ACCESS_BACKGROUND_LOCATION）」前，清晰告知采集用途与数据去向。
     */
    public static void promptBackgroundLocation(final Activity act) {
        if (hasBackgroundLocation(act)) {
            openAppSettings(act);
            return;
        }
        new android.app.AlertDialog.Builder(act)
                .setTitle("后台定位权限说明")
                .setMessage("C-Link 仅在你手动启动「路测采集」后，为在息屏或后台持续记录 GPS 轨迹与基站信号（用于复现弱信号/断网路段）而使用后台定位权限。\n\n"
                        + "所有记录默认仅保存在本机，未主动开启云端同步时不会上传任何数据。")
                .setNegativeButton("暂不开启", null)
                .setPositiveButton("去系统设置授权", (d, w) -> openAppSettings(act))
                .show();
    }

    public static boolean canScheduleExactAlarm(Context ctx) {
        if (Build.VERSION.SDK_INT < 31) return true;
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            return am != null && am.canScheduleExactAlarms();
        } catch (Throwable t) {
            return false;
        }
    }

    public static String brandName() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.US);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.US);
        String all = m + " " + b;
        if (all.contains("xiaomi") || all.contains("redmi") || all.contains("poco")) return "小米 / HyperOS";
        if (all.contains("oneplus") || all.contains("oppo") || all.contains("realme")) return "一加 / OPPO (ColorOS)";
        if (all.contains("huawei")) return "华为 / HarmonyOS";
        if (all.contains("honor")) return "荣耀 / MagicOS";
        if (all.contains("vivo") || all.contains("iqoo")) return "vivo / iQOO";
        if (all.contains("samsung")) return "三星 / OneUI";
        return Build.MANUFACTURER == null || Build.MANUFACTURER.isEmpty() ? "通用安卓" : Build.MANUFACTURER;
    }

    /** 按手机品牌给出防后台冻结（解决息屏采集断档）的三步必做指引 */
    public static String brandGuideText() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.US);
        String b = (Build.BRAND == null ? "" : Build.BRAND).toLowerCase(Locale.US);
        String all = m + " " + b;
        if (all.contains("xiaomi") || all.contains("redmi") || all.contains("poco")) {
            return "【小米 / HyperOS 防断档三步】\n"
                    + "1. 省电策略设为「无限制」：应用详情 → 省电策略 → 选择「无限制」（最重要，否则息屏 10 分钟必冻）；\n"
                    + "2. 开启「自启动」：允许后台自启动与关联启动；\n"
                    + "3. 后台多任务加锁：上滑进入最近任务，长按 NetDiag 卡片点「锁头」图标防清理。";
        }
        if (all.contains("oneplus") || all.contains("oppo") || all.contains("realme")) {
            return "【一加 / OPPO ColorOS 防断档三步】\n"
                    + "1. 耗电管理全放开：应用详情 → 耗电管理 → 开启「允许完全后台行为」与「允许后台自启动」（ColorOS 墓碑机制最狠，不开息屏必断档）；\n"
                    + "2. 多任务卡片锁定：最近任务页点 NetDiag 右上角「⋮」→「锁定」；\n"
                    + "3. 建议在路测准备页开启「保持屏幕常亮」（车上插充电线时最稳）。";
        }
        if (all.contains("huawei") || all.contains("honor")) {
            return "【华为 / 荣耀防断档三步】\n"
                    + "1. 应用启动管理改为「手动管理」：设置 → 应用 → 应用启动管理 → 关闭 NetDiag「自动管理」，同时勾选「允许自启动 / 关联启动 / 后台活动」；\n"
                    + "2. 电池优化设为「不允许」：搜索「电池优化」→ 所有应用 → NetDiag → 不允许；\n"
                    + "3. 多任务卡片下拉加锁，防止息屏清理。";
        }
        if (all.contains("vivo") || all.contains("iqoo")) {
            return "【vivo / iQOO 防断档三步】\n"
                    + "1. 应用详情 → 耗电 → 后台耗电管理 → 选择「允许后台高耗电」；\n"
                    + "2. 权限管理 → 开启「自启动」；\n"
                    + "3. 最近任务页下拉 NetDiag 卡片加锁。";
        }
        return "【通用安卓防断档三步】\n"
                + "1. 应用详情 → 电池 → 设为「不受限制 / 忽略电池优化」；\n"
                + "2. 定位权限设为「始终允许」，允许前台服务通知；\n"
                + "3. 最近任务中锁定 NetDiag 卡片，避免息屏被系统冻结。";
    }

    public static void openWifiSettings(Activity act) {
        try {
            act.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
        } catch (Throwable ignore) {
        }
    }
}
