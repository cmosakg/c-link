package com.cmos.netdiag.route;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * 极小的只读 ContentProvider，零依赖替代 AndroidX FileProvider。
 *
 * 放行两类受控只读路径（严格拦截路径穿越）：
 * 1. content://com.cmos.netdiag.routeshare/<csv>           → logs 目录下的路测 CSV
 * 2. content://com.cmos.netdiag.routeshare/update/<apk>    → cache/update 目录下的更新 APK
 */
public final class RouteShareProvider extends ContentProvider {

    public static final String AUTHORITY = "com.cmos.netdiag.routeshare";

    /** 动态兼容内部版（com.cmos.netdiag）与 Play 版（com.clink.car）的 FileProvider 域名 */
    public static String authority(android.content.Context ctx) {
        if (ctx == null) return AUTHORITY;
        return ctx.getPackageName() + ".routeshare";
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        if (getContext() == null || uri == null) throw new FileNotFoundException("no context");
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.isEmpty()) throw new FileNotFoundException("empty uri");

        File dir;
        String name;
        if (segs.size() == 2 && "update".equals(segs.get(0))) {
            dir = new File(getContext().getCacheDir(), "update");
            name = segs.get(1);
        } else if (segs.size() == 1) {
            dir = RouteLog.dir(getContext());
            name = segs.get(0);
        } else {
            throw new FileNotFoundException("bad path");
        }
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("..")) {
            throw new FileNotFoundException("bad name");
        }
        File f = new File(dir, name);
        if (!f.exists() || !f.isFile()) throw new FileNotFoundException(name);
        return f;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public android.content.res.AssetFileDescriptor openAssetFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = resolve(uri);
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        return new android.content.res.AssetFileDescriptor(pfd, 0, f.length());
    }

    @Override
    public String getType(Uri uri) {
        if (uri != null && uri.getLastPathSegment() != null
                && uri.getLastPathSegment().endsWith(".apk")) {
            return "application/vnd.android.package-archive";
        }
        return "text/csv";
    }

    /** 系统安装器打开 content:// APK 时会查 _display_name 和 _size，不能返回 null */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        try {
            File f = resolve(uri);
            String[] cols = (projection != null && projection.length > 0)
                    ? projection
                    : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor c = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
                else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            }
            c.addRow(row);
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
