package com.phoneserver.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Read-only provider handing the downloaded update APK to the
 * system installer (v2.6.5). Only files under files/updates/ with
 * an .apk name are served, only with a URI grant, and path
 * traversal is rejected. Same pattern as BackupFileProvider.
 */
public final class UpdateFileProvider extends ContentProvider {

    public static final String AUTHORITY =
            "com.phoneserver.app.updatefiles";

    public static Uri uriFor(File file) {
        return Uri.parse("content://" + AUTHORITY + "/"
                + Uri.encode(file.getName()));
    }

    public static File updateDir(android.content.Context ctx) {
        File dir = new File(ctx.getFilesDir(), "updates");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        if (getContext() == null) {
            throw new FileNotFoundException("no context");
        }
        String name = uri.getLastPathSegment();
        if (name == null || name.contains("/") || name.contains("\\")
                || name.contains("..")
                || !name.toLowerCase(java.util.Locale.ROOT)
                        .endsWith(".apk")) {
            throw new FileNotFoundException("bad name");
        }
        // v6.5.1: also serve the verified MPay listener APK
        // kept under files/mpay-listener/ to the installer.
        File[] roots = {updateDir(getContext()),
                ListenerInstaller.listenerDir(getContext())};
        for (File root : roots) {
            File f = new File(root, name);
            try {
                if (f.isFile() && f.getCanonicalPath().startsWith(
                        root.getCanonicalPath() + File.separator)) {
                    return f;
                }
            } catch (Exception ignored) { }
        }
        throw new FileNotFoundException(name);
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (mode == null || !mode.startsWith("r")) {
            throw new FileNotFoundException("read only");
        }
        return ParcelFileDescriptor.open(resolve(uri),
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME,
                        OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols);
        try {
            File f = resolve(uri);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                    row[i] = f.getName();
                } else if (OpenableColumns.SIZE.equals(cols[i])) {
                    row[i] = f.length();
                }
            }
            cursor.addRow(row);
        } catch (Exception ignored) { }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }
}
