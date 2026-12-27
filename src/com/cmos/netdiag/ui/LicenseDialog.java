package com.cmos.netdiag.ui;

import android.app.Activity;

import com.cmos.netdiag.core.License;

/** FOSS edition stub: no remote activation dialog. */
public final class LicenseDialog {
    public interface OnGranted {
        void onGranted(License.Info info);
    }

    private LicenseDialog() {}

    public static void show(Activity act, License.Info info, OnGranted cb) {
        if (cb != null) cb.onGranted(License.local(act));
    }
}
