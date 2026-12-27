package com.cmos.netdiag.route;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 位置采集（GPS + Android 12+ FUSED 融合定位 + NETWORK 兜底）。
 *
 * 采样循环每秒跑一次，这里只订阅一次位置更新并缓存最优定位点：
 * - 室外优先保留高精度 GPS（不被低精度网络定位覆盖）；
 * - 室内 / 高架 / 隧道口自动由 FUSED / NETWORK 补点，提高定位有效率；
 * - 超过 60 秒未更新的过期点自动丢弃，避免整段轨迹重复写旧坐标。
 */
public final class GeoSensor {

    private static final long STALE_MS = 60_000;

    private final Context ctx;
    private volatile Location last;
    private LocationListener listener;
    private boolean started;
    private String hint = "";

    public GeoSensor(Context ctx) {
        this.ctx = ctx;
    }

    public void start() {
        if (started) return;
        started = true;
        LocationManager lm = null;
        try {
            lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        } catch (Throwable ignore) {
        }
        if (lm == null) {
            hint = "系统无定位服务";
            return;
        }
        LocationListener l = new LocationListener() {
            @Override
            public void onLocationChanged(Location location) {
                accept(location);
            }

            @Override
            public void onStatusChanged(String provider, int status, Bundle extras) {
            }

            @Override
            public void onProviderEnabled(String provider) {
            }

            @Override
            public void onProviderDisabled(String provider) {
            }
        };
        listener = l;

        List<String> providers = new ArrayList<>();
        providers.add(LocationManager.GPS_PROVIDER);
        if (Build.VERSION.SDK_INT >= 31) {
            providers.add(LocationManager.FUSED_PROVIDER);
        }
        providers.add(LocationManager.NETWORK_PROVIDER);

        boolean any = false;
        for (String p : providers) {
            try {
                if (!lm.isProviderEnabled(p)) continue;
                lm.requestLocationUpdates(p, 1000, 0, l, Looper.getMainLooper());
                Location known = lm.getLastKnownLocation(p);
                accept(known);
                any = true;
            } catch (SecurityException e) {
                hint = "未授予定位权限：位置列将为空";
                return;
            } catch (Throwable ignore) {
            }
        }
        if (!any) hint = "定位开关未打开：位置列将为空";
    }

    /** 择优更新缓存：不让低精度网络定位在 5 秒内覆盖刚收到的高精度 GPS 点 */
    private void accept(Location cand) {
        if (cand == null) return;
        Location cur = last;
        if (cur == null) {
            last = cand;
            return;
        }
        long dt = cand.getTime() - cur.getTime();
        if (dt > 5_000L) {
            last = cand;
            return;
        }
        if (dt < -5_000L) return;

        boolean candGps = LocationManager.GPS_PROVIDER.equals(cand.getProvider());
        boolean curGps = LocationManager.GPS_PROVIDER.equals(cur.getProvider());
        if (candGps && !curGps) {
            last = cand;
            return;
        }
        float curAcc = cur.hasAccuracy() ? cur.getAccuracy() : 9999f;
        float candAcc = cand.hasAccuracy() ? cand.getAccuracy() : 9999f;
        if (candAcc <= curAcc + 15f) {
            last = cand;
        }
    }

    public void stop() {
        started = false;
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null && listener != null) lm.removeUpdates(listener);
        } catch (Throwable ignore) {
        }
        listener = null;
    }

    /** 采集开始前的一次性提示，空串表示定位可用 */
    public String hint() {
        return hint;
    }

    /** 返回当前未过期的定位对象，用于切网测试等轻量场景直接取经纬度 */
    public Location current() {
        Location l = last;
        if (l == null) return null;
        if (System.currentTimeMillis() - l.getTime() > STALE_MS) return null;
        return l;
    }

    public String[] latLon() {
        Location l = current();
        if (l == null) return new String[]{"", ""};
        return new String[]{
                String.format(Locale.US, "%.6f", l.getLatitude()),
                String.format(Locale.US, "%.6f", l.getLongitude())
        };
    }

    public void fill(RouteSample s) {
        Location l = current();
        if (l == null) return;
        s.lat = String.format(Locale.US, "%.6f", l.getLatitude());
        s.lon = String.format(Locale.US, "%.6f", l.getLongitude());
        if (l.hasAltitude()) s.alt = String.format(Locale.US, "%.1f", l.getAltitude());
        if (l.hasAccuracy()) s.acc = String.format(Locale.US, "%.1f", l.getAccuracy());
    }
}
