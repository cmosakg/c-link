package com.cmos.netdiag.core;

/**
 * FOSS / F-Droid release channel configuration.
 * No private servers, no default iperf3 host, no in-app APK updater, no trackers.
 */
public final class Channel {
    public static final boolean PLAY_STORE = true;
    public static final String APP_NAME = "C-Link";
    public static final String PRIVACY_URL = "https://github.com/cmosakg/c-link/blob/main/PRIVACY.md";
    public static final String DEFAULT_SPEED_HOST = "";
    public static final int DEFAULT_SPEED_PORT = 5201;

    private Channel() {}
}
