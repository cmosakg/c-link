package com.cmos.netdiag.core;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.File;

/**
 * FOSS edition version helper.
 * Updates are managed strictly by F-Droid / IzzyOnDroid / user package manager.
 */
public final class Updater {

    public static final class Info {
        public int versionCode;
        public String versionName = "";
        public String notes = "";
        public String url = "";
        public String fallbackUrl = "";
        public String sha256 = "";
        public long size;
        public String source = "";

        public String versionKey() {
            return versionCode > 0 ? String.valueOf(versionCode) : versionName;
        }
    }

    public interface Progress {
        void onProgress(long got, long total);
    }

    private Updater() {}

    public static int localCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) {
                return (int) pi.getLongVersionCode();
            }
            //noinspection deprecation
            return pi.versionCode;
        } catch (Throwable ignore) {
            return 0;
        }
    }

    public static String localName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "0.0.0" : pi.versionName;
        } catch (Throwable ignore) {
            return "0.0.0";
        }
    }

    public static boolean shouldAutoCheck(Context ctx) { return false; }
    public static void markChecked(Context ctx) {}
    public static boolean isNewer(Context ctx, Info info) { return false; }
    public static boolean isDismissed(Context ctx, Info info) { return true; }
    public static void dismiss(Context ctx, Info info) {}

    public static Info check() throws Exception {
        throw new Exception("Updates are managed by F-Droid");
    }

    public static File download(Context ctx, Info info, Progress cb) throws Exception {
        throw new Exception("Self-update disabled in FOSS build");
    }

    public static boolean install(Context ctx, File apk) {
        return false;
    }
}
