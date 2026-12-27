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
 * Read-only provider for sharing an exported backup file (v2.6.0),
 * e.g. sending the whole-site backup to yourself in WeChat. Only
 * files under cache/backup-share/ or files/backups/ are served, only
 * with a URI grant, and path traversal is rejected.
 */
public final class BackupFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.phoneserver.app.backupfiles";

    public static Uri uriFor(File file) {
        return Uri.parse("content://" + AUTHORITY + "/"
                + Uri.encode(file.getName()));
    }

    public static File shareDir(android.content.Context ctx) {
        File dir = new File(ctx.getCacheDir(), "backup-share");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("no context");
        String name = uri.getLastPathSegment();
        if (name == null || name.contains("/") || name.contains("\\")
                || name.contains("..")) {
            throw new FileNotFoundException("bad name");
        }
        File[] roots = {
                shareDir(getContext()),
                new File(getContext().getFilesDir(), "backups"),
        };
        for (File root : roots) {
            File direct = new File(root, name);
            if (direct.isFile()) return direct;
            // Snapshots live one level down: backups/<siteId>/<file>.
            File[] subs = root.listFiles();
            if (subs != null) {
                for (File sub : subs) {
                    if (!sub.isDirectory()) continue;
                    File f = new File(sub, name);
                    try {
                        if (f.isFile() && f.getCanonicalPath().startsWith(
                                root.getCanonicalPath() + File.separator)) {
                            return f;
                        }
                    } catch (Exception ignored) { }
                }
            }
        }
        throw new FileNotFoundException(name);
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        // v2.10.4: receivers often open shared files as "rw"/"rwt";
        // rejecting those made WeChat fail to read the file and
        // bounce back. Always hand out a read-only fd instead.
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
        String name = uri.getLastPathSegment();
        if (name == null) return "application/octet-stream";
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".sql")) return "text/plain";
        return "application/octet-stream";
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
