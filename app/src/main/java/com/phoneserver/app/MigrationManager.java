package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.phoneserver.app.core.MigrationCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * v2.9.1 换手机搬家: the honest single-device move path. Export
 * packs every site (whole-site backup each, so databases, uploaded
 * images and QR codes ride along), whitelisted non-secret settings
 * and payment QR originals into one optionally-encrypted file.
 * Import restores each site as a new site (existing sites on the
 * new phone are snapshotted first when replaced by name match is
 * NOT done — restored sites always land beside existing ones, the
 * user deletes leftovers), reapplies settings, then starts and
 * verifies the current site. Keystore secrets never enter the pack.
 * All methods block; call off the UI thread.
 */
public final class MigrationManager {

    private MigrationManager() { }

    /** Non-secret preference keys carried to the new phone. */
    static final String[] SETTING_KEYS = {
            "port", "localhostOnly", "directoryListing", "autostart",
            "keepAwake", "phpDebug", "domainMode", "customDomain",
            "engine", "easyMode", "onboardingSeenV22", "easyHasSite",
            "payqr_payee", "paywatch_enabled", "paywatch_site_id",
            "ad_enabled", "ad_contact", "ftpPort", "ftpUser",
            "ftpReadOnly", "smtpHost", "smtpPort", "smtpUser",
            "smtpFrom", "smtpSecurity", "webAdminPort", "mariaPoolMb",
            "notify_pay", "notify_order", "notify_channel",
            "notify_system", "update_auto_check", "update_wifi_only",
    };

    public static List<SiteStore.Site> movableSites(SiteStore store) {
        List<SiteStore.Site> out = new ArrayList<>();
        for (SiteStore.Site s : store.listSites()) {
            if (!"示例站点".equals(s.name)) out.add(s);
        }
        return out;
    }

    public static void exportMovePack(Context ctx, SiteStore store,
                                      OutputStream out, String password)
            throws Exception {
        List<SiteStore.Site> sites = movableSites(store);
        if (sites.isEmpty()) {
            throw new IOException("还没有自己的网站，先上传源码 zip，"
                    + "有网站了再打包搬家。");
        }
        List<MigrationCore.SitePack> packs = new ArrayList<>();
        List<File> temps = new ArrayList<>();
        try {
            for (SiteStore.Site site : sites) {
                File tmp = new File(ctx.getCacheDir(),
                        "move-site-" + site.id + "-"
                                + System.nanoTime() + ".zip");
                try (OutputStream os = new FileOutputStream(tmp)) {
                    BackupManager.exportSite(ctx, store, site, os, "move");
                }
                temps.add(tmp);
                MigrationCore.SitePack pack = new MigrationCore.SitePack();
                pack.siteId = site.id;
                pack.siteName = site.name;
                pack.backupZip = tmp;
                packs.add(pack);
            }
            List<File> qrFiles = new ArrayList<>();
            File qrDir = PayWatch.qrDir(ctx);
            File[] qrs = qrDir.listFiles();
            if (qrs != null) {
                for (File f : qrs) if (f.isFile()) qrFiles.add(f);
            }
            MigrationCore.pack(out, packs, exportSettings(ctx), qrFiles,
                    BackupManager.appVersion(ctx),
                    System.currentTimeMillis(), password);
            AppState.appendLog(ctx, "已打包换手机搬家包（"
                    + sites.size() + " 个网站"
                    + (password != null && !password.isEmpty()
                            ? "，已设搬家密码" : "") + "）");
        } finally {
            for (File t : temps) {
                try { t.delete(); } catch (Exception ignored) { }
            }
        }
    }

    static Properties exportSettings(Context ctx) {
        Properties p = new Properties();
        // v2.10.7: visit counts ride along to the new phone
        // (app-level stats; whole-site backups do not carry them,
        // restoring an old site must not rewind the counter).
        String[] visits = VisitStats.exportSnapshot(ctx);
        p.setProperty("visit.date", visits[0]);
        p.setProperty("visit.today", visits[1]);
        p.setProperty("visit.total", visits[2]);
        SharedPreferences prefs = AppState.prefs(ctx);
        p.setProperty("currentSiteId", AppState.currentSiteId(ctx));
        for (String key : SETTING_KEYS) {
            Object v = prefs.getAll().get(key);
            if (v instanceof Boolean || v instanceof Integer
                    || v instanceof Long || v instanceof String) {
                p.setProperty("pref." + key,
                        v.getClass().getSimpleName() + ":" + v);
            }
        }
        return p;
    }

    /** Expected pref type per key. A move package must never
     *  write a different type than readers expect: typed
     *  SharedPreferences getters throw ClassCastException on
     *  mismatch, which would crash whichever page reads the
     *  poisoned key first. Mismatched entries are converted
     *  when safely possible, otherwise skipped. */
    static String expectedType(String key) {
        switch (key) {
            case "port": case "ftpPort": case "smtpPort":
            case "webAdminPort": case "mariaPoolMb":
                return "Integer";
            case "localhostOnly": case "directoryListing":
            case "autostart": case "keepAwake": case "phpDebug":
            case "easyMode": case "onboardingSeenV22":
            case "easyHasSite": case "paywatch_enabled":
            case "ad_enabled": case "ftpReadOnly":
            case "notify_pay": case "notify_order":
            case "notify_channel": case "notify_system":
            case "update_auto_check": case "update_wifi_only":
                return "Boolean";
            default:
                return "String";
        }
    }

    static void applySettings(Context ctx, Properties p) {
        if (p == null) return;
        SharedPreferences.Editor edit = AppState.prefs(ctx).edit();
        for (String key : SETTING_KEYS) {
            String raw = p.getProperty("pref." + key);
            if (raw == null) continue;
            int colon = raw.indexOf(':');
            if (colon <= 0) continue;
            String value = raw.substring(colon + 1);
            try {
                switch (expectedType(key)) {
                    case "Boolean":
                        if ("true".equalsIgnoreCase(value)
                                || "1".equals(value)) {
                            edit.putBoolean(key, true);
                        } else if ("false".equalsIgnoreCase(value)
                                || "0".equals(value)) {
                            edit.putBoolean(key, false);
                        }
                        break;
                    case "Integer":
                        edit.putInt(key, (int) Math.round(
                                Double.parseDouble(value.trim())));
                        break;
                    default:
                        edit.putString(key, value);
                        break;
                }
            } catch (Exception ignored) { }
        }
        edit.apply();
        // v2.10.7: merge visit counts from the pack (never rewind).
        try {
            String vd = p.getProperty("visit.date", "");
            long vt = Long.parseLong(
                    p.getProperty("visit.today", "0").trim());
            long vtotal = Long.parseLong(
                    p.getProperty("visit.total", "0").trim());
            VisitStats.importSnapshot(ctx, vd, vt, vtotal);
        } catch (Exception ignored) { }
    }

    public static final class ImportOutcome {
        public MigrationCore.Preview preview;
        public List<String> restoredNames = new ArrayList<>();
        public String verifyText = "";
        public String mariaNote = "";
    }

    /**
     * Import a move pack file. Decrypt + validate everything before
     * touching existing data; wrong password changes nothing.
     */
    public static ImportOutcome importMovePack(Context ctx,
                                               SiteStore store,
                                               File packFile,
                                               String password)
            throws Exception {
        boolean encrypted = MigrationCore.isEncrypted(packFile);
        File moveZip = new File(ctx.getCacheDir(),
                "move-import-" + System.nanoTime() + ".zip");
        List<File> temps = new ArrayList<>();
        try {
            MigrationCore.unpackToZip(packFile, password, moveZip);
            MigrationCore.Preview pv =
                    MigrationCore.inspect(moveZip, encrypted);
            // Validate every inner site backup before restoring any.
            for (String siteId : pv.siteIds) {
                File tmp = new File(ctx.getCacheDir(),
                        "move-site-in-" + siteId + "-"
                                + System.nanoTime() + ".zip");
                MigrationCore.extractSiteZip(moveZip, siteId, tmp);
                com.phoneserver.app.core.BackupCore.inspect(tmp);
                temps.add(tmp);
            }
            ImportOutcome outcome = new ImportOutcome();
            outcome.preview = pv;
            StringBuilder maria = new StringBuilder();
            SiteStore.Site first = null;
            for (int i = 0; i < pv.siteIds.size(); i++) {
                BackupManager.RestoreOutcome r = BackupManager.restore(
                        ctx, store, temps.get(i), null);
                outcome.restoredNames.add(r.site.name);
                if (first == null) first = r.site;
                if (r.mariaNote != null && !r.mariaNote.isEmpty()) {
                    if (maria.length() > 0) maria.append('\n');
                    maria.append(r.mariaNote);
                }
                outcome.verifyText = r.verifyText;
            }
            MigrationCore.extractPayQr(moveZip, PayWatch.qrDir(ctx));
            applySettings(ctx, pv.settings);
            // Current site: the one that was current on the old phone
            // when it restored, else the first restored site.
            String wanted = pv.settings.getProperty("currentSiteId", "");
            SiteStore.Site current = null;
            for (SiteStore.Site s : store.listSites()) {
                if (s.name != null && pv.siteNames.contains(s.name)
                        && (wanted.isEmpty()
                                || pv.siteIds.indexOf(wanted) >= 0)) {
                    current = s;
                    break;
                }
            }
            if (current == null) current = first;
            if (current != null) {
                AppState.setCurrentSiteId(ctx, current.id);
                outcome.verifyText = BackupManager.startAndVerify(
                        ctx, current);
            }
            outcome.mariaNote = maria.toString();
            AppState.appendLog(ctx, "已从搬家包导入 "
                    + outcome.restoredNames.size() + " 个网站");
            return outcome;
        } finally {
            try { moveZip.delete(); } catch (Exception ignored) { }
            for (File t : temps) {
                try { t.delete(); } catch (Exception ignored) { }
            }
        }
    }
}
