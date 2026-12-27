package com.cmos.netdiag.core;

import android.content.Context;

/**
 * FOSS edition: all features are freely unlocked locally under GPL-3.0 with no remote activation.
 */
public final class License {

    public static final int TRIAL_SECONDS = 0;

    private License() {}

    public static final class Info {
        public String state = "active";
        public String dept = "FOSS";
        public String expireShow = "";
        public long expireAt = 0;
        public boolean active = true;
        public boolean stale = false;

        public String label() {
            return "C-Link (GPL-3.0)";
        }

        public String detailLine(String deviceCode) {
            return "Open Source · GPL-3.0";
        }
    }

    public static String deviceCode(Context ctx) {
        return "FOSS";
    }

    public static Info local(Context ctx) {
        return new Info();
    }

    public static Info refresh(Context ctx) {
        return new Info();
    }

    public static void request(Context ctx) {
        // No-op in FOSS edition
    }

    public static void touchChecked(Context ctx) {
        // No-op in FOSS edition
    }
}
