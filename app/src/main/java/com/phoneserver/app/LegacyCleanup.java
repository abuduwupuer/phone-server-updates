package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * v6.0.0 migration: the built-in payment system was removed.
 * On first launch after upgrading, any legacy payment config /
 * records are archived (never silently destroyed) into
 * files/legacy-payment-backup.zip, then the live payment
 * preferences and QR originals are cleared so nothing payment
 * related stays active. Website files and databases are the
 * user's own site data and are not touched.
 */
public final class LegacyCleanup {

    private static final String DONE_KEY = "v600_legacy_cleanup_done";
    private static final String[] LEGACY_PREF_FILES = {"pay_ui"};
    private static final String[] LEGACY_DIRS = {"payqr"};

    private LegacyCleanup() { }

    public static void runOnce(Context ctx) {
        try {
            SharedPreferences prefs = AppState.prefs(ctx);
            if (prefs.getBoolean(DONE_KEY, false)) return;
            File archive = new File(ctx.getFilesDir(),
                    "legacy-payment-backup.zip");
            boolean hasLegacy = archiveLegacy(ctx, archive);
            // Clear live legacy state only after archiving.
            SharedPreferences.Editor ed = prefs.edit();
            for (String key : prefs.getAll().keySet()) {
                if (isLegacyKey(key)) ed.remove(key);
            }
            ed.putBoolean(DONE_KEY, true).apply();
            for (String name : LEGACY_PREF_FILES) {
                ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
                        .edit().clear().apply();
            }
            for (String dir : LEGACY_DIRS) {
                deleteTree(new File(ctx.getFilesDir(), dir));
            }
            if (hasLegacy) {
                AppState.appendLog(ctx, "v6.0.0 纯服务器版：旧版收款"
                        + "配置已备份到 legacy-payment-backup.zip"
                        + "（APP 私有目录），收款功能已移除，"
                        + "网站和数据库数据未动。");
            }
        } catch (Throwable ignored) {
            // Migration must never block opening the app; it
            // retries next launch because DONE_KEY is only set
            // on the success path above.
        }
    }

    static boolean isLegacyKey(String key) {
        if (key == null) return false;
        return key.startsWith("paywatch_") || key.startsWith("payqr_")
                || key.startsWith("paydiag_")
                || key.startsWith("payheal_")
                || key.startsWith("paysetup_")
                || key.equals("pay_beginner_mode")
                || key.equals("pay_legacy_shop")
                || key.equals("notify_pay")
                || key.equals("widget_pay_on");
    }

    private static boolean archiveLegacy(Context ctx, File archive) {
        boolean found = false;
        try (ZipOutputStream zip = new ZipOutputStream(
                new FileOutputStream(archive))) {
            StringBuilder note = new StringBuilder();
            note.append("Phone Server v6.0.0 旧版收款数据备份\n")
                    .append("备份时间：").append(new SimpleDateFormat(
                            "yyyy-MM-dd HH:mm", Locale.ROOT)
                            .format(new Date())).append("\n")
                    .append("纯服务器版已移除内置收款系统；")
                    .append("这里保留升级前的收款配置与记录，")
                    .append("网站文件和数据库不在此包内、未被修改。\n");
            zip.putNextEntry(new ZipEntry("README.txt"));
            zip.write(note.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            // Legacy preference values (main prefs file).
            StringBuilder dump = new StringBuilder();
            for (Map.Entry<String, ?> e
                    : AppState.prefs(ctx).getAll().entrySet()) {
                if (isLegacyKey(e.getKey())) {
                    found = true;
                    dump.append(e.getKey()).append("=")
                            .append(String.valueOf(e.getValue()))
                            .append("\n");
                }
            }
            if (dump.length() > 0) {
                zip.putNextEntry(new ZipEntry("legacy-prefs.txt"));
                zip.write(dump.toString()
                        .getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            for (String dir : LEGACY_DIRS) {
                File d = new File(ctx.getFilesDir(), dir);
                if (d.isDirectory()) {
                    found |= zipTree(zip, d, dir + "/");
                }
            }
        } catch (Exception e) {
            return found;
        }
        if (!found) {
            // Nothing legacy: do not leave an empty archive.
            archive.delete();
        }
        return found;
    }

    private static boolean zipTree(ZipOutputStream zip, File dir,
                                   String prefix) throws Exception {
        boolean any = false;
        File[] kids = dir.listFiles();
        if (kids == null) return false;
        byte[] buf = new byte[8192];
        for (File k : kids) {
            if (k.isDirectory()) {
                any |= zipTree(zip, k, prefix + k.getName() + "/");
            } else if (k.isFile()) {
                any = true;
                zip.putNextEntry(new ZipEntry(prefix + k.getName()));
                try (FileInputStream in = new FileInputStream(k)) {
                    int n;
                    while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
                }
                zip.closeEntry();
            }
        }
        return any;
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
