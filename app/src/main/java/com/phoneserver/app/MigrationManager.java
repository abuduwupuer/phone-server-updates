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
 * 换手机搬家: the honest single-device move path.
 *
 * v4.1.9: EVERYTHING moves, nothing left to re-fill. Export packs
 * every site (whole-site backup each: files + SQLite/MariaDB
 * databases), payment QR originals, the payment outbox, ALL
 * preferences (main / pay_ui / account) and EVERY SecureStore
 * secret -- fixed-domain config + Cloudflare token, tunnel token,
 * V免签 payment secret, per-site admin auto-login, database
 * connection env + MariaDB root, site/global access passwords,
 * FTP/SMTP/WebDAV/AI keys, local account record. Secrets sit
 * inside the pack, so the user's move password encrypts them
 * with the whole pack (AES-GCM + PBKDF2 in MigrationCore);
 * without a password they are plaintext and the UI warns and
 * asks for explicit confirmation before packing.
 *
 * Import validates everything before touching existing data,
 * keeps each old site id when free on this phone (so per-site
 * secrets and id references line up; a taken id gets a fresh one
 * and every reference is remapped), restores secrets/settings,
 * starts and verifies the current site, then automatically
 * resumes fixed-domain sync (tunnel on when public access was
 * on) and the payment listener. Format 1/2 packs (no secrets)
 * still import; the outcome says secrets must be re-filled.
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
            "publicAccess", "preferredTunnel", "freeDomain",
    };

    /**
     * v4.1.9: preferences that must NOT move. Ephemeral/device
     * state that would be wrong on the new phone: the legacy
     * plaintext password (its encrypted form moves as a secret),
     * tunnel quota ledger/cooldown, the stale last-good tunnel
     * origin and sync status text, was-running (import starts
     * the server itself) and login-failure counters.
     */
    static boolean skipPref(String file, String key) {
        switch (key) {
            case "password":
            case "tunnelmoleLedger":
            case "tunnelmoleBlockedUntil":
            case "tunnelmoleLastAttemptAt":
            case "freeDomainStatus":
            case "freeDomainLastGoodOrigin":
            case "wasRunning":
            case "login_failures":
            case "login_last_failure":
                return true;
            default:
                return false;
        }
    }

    /** Preference files carried whole: settings key prefix -> file. */
    static final String[][] PREF_FILES = {
            {"main", "phone_server"},
            {"payui", "pay_ui"},
            {"account", "phone_server_account"},
    };

    public static List<SiteStore.Site> movableSites(SiteStore store) {
        List<SiteStore.Site> out = new ArrayList<>();
        for (SiteStore.Site s : store.listSites()) {
            if (!"示例站点".equals(s.name)) out.add(s);
        }
        return out;
    }

    /** Estimated uncompressed size of all movable sites. */
    public static long estimatedMoveBytes(SiteStore store) {
        long total = 0;
        for (SiteStore.Site s : movableSites(store)) {
            total += Math.max(0, s.totalBytes);
        }
        return total;
    }

    public static void exportMovePack(Context ctx, SiteStore store,
                                      OutputStream out, String password)
            throws Exception {
        exportMovePack(ctx, store, out, password, null);
    }

    /** v4.1.6: real progress + cancel through every stage. */
    public static void exportMovePack(Context ctx, SiteStore store,
                                      OutputStream out, String password,
                                      com.phoneserver.app.core
                                              .BackupCore.Progress progress)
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
                    BackupManager.exportSite(ctx, store, site, os,
                            "move", progress);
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
            // v4.1.9: every secret moves. Reading the global
            // access password first migrates any legacy plaintext
            // preference into SecureStore so it is included.
            AppState.password(ctx);
            Properties secrets = new Properties();
            for (java.util.Map.Entry<String, String> e
                    : SecureStore.exportAll(ctx).entrySet()) {
                secrets.setProperty(e.getKey(), e.getValue());
            }
            // Payment outbox: receipts not yet confirmed by the
            // shop must survive the move, never be dropped.
            List<File> appData = new ArrayList<>();
            File outbox = new File(ctx.getFilesDir(), "pay_outbox.txt");
            if (outbox.isFile() && outbox.length() > 0) {
                appData.add(outbox);
            }
            MigrationCore.pack(out, packs, exportSettings(ctx), qrFiles,
                    BackupManager.appVersion(ctx),
                    System.currentTimeMillis(), password, progress,
                    secrets, appData);
            AppState.appendLog(ctx, "已打包换手机搬家包（"
                    + sites.size() + " 个网站，含全部设置和 "
                    + secrets.size() + " 项密码密钥"
                    + (password != null && !password.isEmpty()
                            ? "，已设搬家密码加密" : "，未设密码")
                    + "）");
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
        // v4.1.9: ALL preferences move (theme, appearance, cron
        // tasks, WebDAV, health/alert config, payment records,
        // per-site flags, ...), typed so import restores the
        // exact type readers expect. pref.* above stays so an
        // older app version can still import the basics.
        for (String[] pf : PREF_FILES) {
            SharedPreferences sp = ctx.getSharedPreferences(pf[1],
                    Context.MODE_PRIVATE);
            for (java.util.Map.Entry<String, ?> e
                    : sp.getAll().entrySet()) {
                String key = e.getKey();
                Object v = e.getValue();
                if (key == null || skipPref(pf[0], key)) continue;
                if (v instanceof Boolean || v instanceof Integer
                        || v instanceof Long || v instanceof Float
                        || v instanceof String) {
                    p.setProperty("allpref." + pf[0] + "." + key,
                            v.getClass().getSimpleName() + ":" + v);
                } else if (v instanceof java.util.Set) {
                    StringBuilder sb = new StringBuilder();
                    for (Object item : (java.util.Set<?>) v) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(String.valueOf(item));
                    }
                    p.setProperty("allpref." + pf[0] + "." + key,
                            "StringSet:" + sb);
                }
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
            case "publicAccess":
                return "Boolean";
            default:
                return "String";
        }
    }

    static void applySettings(Context ctx, Properties p) {
        applySettings(ctx, p, java.util.Collections.emptyMap());
    }

    /**
     * v4.1.9: apply ALL preferences from the pack. idRemap maps
     * old site ids that could not be kept to their new ids;
     * every key or value referencing an old id is rewritten.
     * Falls back to the legacy pref.* whitelist for old packs.
     */
    static void applySettings(Context ctx, Properties p,
                              java.util.Map<String, String> idRemap) {
        if (p == null) return;
        boolean hasAll = false;
        for (String name : p.stringPropertyNames()) {
            if (name.startsWith("allpref.")) { hasAll = true; break; }
        }
        if (hasAll) {
            for (String[] pf : PREF_FILES) {
                String prefix = "allpref." + pf[0] + ".";
                SharedPreferences.Editor edit = ctx
                        .getSharedPreferences(pf[1],
                                Context.MODE_PRIVATE).edit();
                for (String name : p.stringPropertyNames()) {
                    if (!name.startsWith(prefix)) continue;
                    String key = name.substring(prefix.length());
                    if (key.isEmpty() || skipPref(pf[0], key)) continue;
                    String raw = p.getProperty(name, "");
                    int colon = raw.indexOf(':');
                    if (colon <= 0) continue;
                    String type = raw.substring(0, colon);
                    String value = raw.substring(colon + 1);
                    key = remapKey(key, idRemap);
                    value = remapValue(key, value, idRemap);
                    try {
                        switch (type) {
                            case "Boolean":
                                edit.putBoolean(key,
                                        Boolean.parseBoolean(value));
                                break;
                            case "Integer":
                                edit.putInt(key, Integer.parseInt(
                                        value.trim()));
                                break;
                            case "Long":
                                edit.putLong(key, Long.parseLong(
                                        value.trim()));
                                break;
                            case "Float":
                                edit.putFloat(key, Float.parseFloat(
                                        value.trim()));
                                break;
                            case "StringSet": {
                                java.util.Set<String> set =
                                        new java.util.HashSet<>();
                                if (!value.isEmpty()) {
                                    for (String item
                                            : value.split("\n", -1)) {
                                        set.add(item);
                                    }
                                }
                                edit.putStringSet(key, set);
                                break;
                            }
                            default:
                                edit.putString(key, value);
                                break;
                        }
                    } catch (Exception ignored) { }
                }
                edit.apply();
            }
            applyVisitSnapshot(ctx, p);
            return;
        }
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
        applyVisitSnapshot(ctx, p);
    }

    private static void applyVisitSnapshot(Context ctx, Properties p) {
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

    /** Rewrite a preference key that ends with an old site id. */
    static String remapKey(String key,
                           java.util.Map<String, String> idRemap) {
        for (java.util.Map.Entry<String, String> e
                : idRemap.entrySet()) {
            if (key.endsWith("_" + e.getKey())) {
                return key.substring(0,
                        key.length() - e.getKey().length())
                        + e.getValue();
            }
        }
        return key;
    }

    /** Rewrite a preference value that IS an old site id. */
    static String remapValue(String key, String value,
                             java.util.Map<String, String> idRemap) {
        String mapped = idRemap.get(value);
        return mapped != null ? mapped : value;
    }

    /** Rewrite a secret name that ends with an old site id. */
    static String remapSecretName(String name,
                                  java.util.Map<String, String> idRemap) {
        return remapKey(name, idRemap);
    }

    public static final class ImportOutcome {
        public MigrationCore.Preview preview;
        public List<String> restoredNames = new ArrayList<>();
        public String verifyText = "";
        public String mariaNote = "";
        /** v4.1.6 result-list facts for the plain-language summary. */
        public long restoredBytes;
        public int payQrFiles;
        public boolean checksumVerified;
        /** v4.1.9: secrets/settings restored + auto-resume facts. */
        public int secretsRestored;
        public boolean packHasSecrets;
        public boolean domainConfigured;
        public String domainName = "";
        public boolean payEnabled;
        public boolean publicAccessOn;
        public String autoNote = "";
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
        return importMovePack(ctx, store, packFile, password, null);
    }

    public static ImportOutcome importMovePack(Context ctx,
                                               SiteStore store,
                                               File packFile,
                                               String password,
                                               com.phoneserver.app.core
                                                       .BackupCore.Progress
                                                       progress)
            throws Exception {
        boolean encrypted = MigrationCore.isEncrypted(packFile);
        // v4.1.6 space precheck: staging needs roughly the pack
        // itself (decrypted zip) + inner site zips + restored
        // files. Judge by real free space, say the shortfall.
        long usable = ctx.getFilesDir().getUsableSpace();
        String preShort = com.phoneserver.app.core.BackupCore
                .spaceShortfall(packFile.length() * 2, usable);
        if (preShort != null) throw new java.io.IOException(preShort);
        File moveZip = new File(ctx.getCacheDir(),
                "move-import-" + System.nanoTime() + ".zip");
        List<File> temps = new ArrayList<>();
        try {
            MigrationCore.unpackToZip(packFile, password, moveZip,
                    progress);
            long cap = usable > 0
                    ? Math.min(MigrationCore.MAX_PACK_UNCOMPRESSED,
                            usable)
                    : MigrationCore.MAX_PACK_UNCOMPRESSED;
            MigrationCore.Preview pv = MigrationCore.inspect(
                    moveZip, encrypted, cap, progress);
            // Validate every inner site backup (incl. its own
            // SHA-256 list) before restoring any of them, so a
            // damaged pack never half-restores.
            long[] extracted = {0};
            long innerTotal = 0;
            List<com.phoneserver.app.core.BackupCore.Preview>
                    innerPreviews = new ArrayList<>();
            for (String siteId : pv.siteIds) {
                File tmp = new File(ctx.getCacheDir(),
                        "move-site-in-" + siteId + "-"
                                + System.nanoTime() + ".zip");
                MigrationCore.extractSiteZip(moveZip, siteId, tmp,
                        progress, extracted, pv.totalBytes);
                com.phoneserver.app.core.BackupCore.Preview ip =
                        com.phoneserver.app.core.BackupCore.inspect(
                                tmp, cap, progress);
                innerPreviews.add(ip);
                innerTotal += ip.totalBytes;
                temps.add(tmp);
            }
            String shortfall = com.phoneserver.app.core.BackupCore
                    .spaceShortfall(innerTotal,
                            ctx.getFilesDir().getUsableSpace());
            if (shortfall != null) {
                throw new java.io.IOException(shortfall);
            }
            ImportOutcome outcome = new ImportOutcome();
            outcome.preview = pv;
            outcome.restoredBytes = innerTotal;
            outcome.payQrFiles = pv.payQrFiles;
            outcome.checksumVerified = pv.checksumVerified;
            outcome.packHasSecrets = pv.hasSecrets;

            // v4.1.9 id plan: keep each old site id when it is
            // free here, so per-site secrets (admin auto-login,
            // database env, site password) and settings that
            // reference the id line up exactly. A taken id (e.g.
            // re-importing on the old phone) gets a fresh id and
            // every reference below is remapped -- existing sites
            // are never replaced.
            java.util.Map<String, String> idRemap =
                    new java.util.HashMap<>();
            java.util.Set<String> taken = new java.util.HashSet<>();
            for (SiteStore.Site s : store.listSites()) taken.add(s.id);
            String[] keepIds = new String[pv.siteIds.size()];
            for (int i = 0; i < pv.siteIds.size(); i++) {
                String oldId = pv.siteIds.get(i);
                if (!taken.contains(oldId)
                        && oldId.matches("[A-Za-z0-9_\\-]{1,80}")) {
                    keepIds[i] = oldId;
                    taken.add(oldId);
                } else {
                    // Fresh id assigned by restore; remap filled
                    // in after that site lands.
                    keepIds[i] = null;
                }
            }

            // Secrets first (database env must be in place before
            // the MariaDB dump import wires the site to its data),
            // remapped for sites that cannot keep their id. The
            // MariaDB root password is the one exception: if this
            // phone's MariaDB is already initialized with another
            // root password, overwriting the secret would lock
            // the app out of its own database -- keep this
            // phone's root; site users are aligned on import.
            if (pv.hasSecrets) {
                java.util.Map<String, String> secrets =
                        new java.util.HashMap<>();
                for (String name : pv.secrets.stringPropertyNames()) {
                    secrets.put(name, pv.secrets.getProperty(name));
                }
                if (V2Manager.mariaInitialized(ctx)) {
                    String mine = SecureStore.get(ctx,
                            SecureStore.MARIADB_ROOT);
                    String theirs = secrets.get(
                            SecureStore.MARIADB_ROOT);
                    if (!mine.isEmpty() && theirs != null
                            && !mine.equals(theirs)) {
                        secrets.remove(SecureStore.MARIADB_ROOT);
                    }
                }
                outcome.secretsRestored =
                        SecureStore.importAll(ctx, secrets);
            }
            // Settings before starting anything, so the server,
            // tunnel/domain sync and payment listener come up
            // with the old phone's configuration. References to
            // remapped ids are fixed again after restore below.
            applySettings(ctx, pv.settings, idRemap);

            StringBuilder maria = new StringBuilder();
            SiteStore.Site first = null;
            java.util.Map<String, SiteStore.Site> restoredByOldId =
                    new java.util.HashMap<>();
            for (int i = 0; i < pv.siteIds.size(); i++) {
                BackupManager.RestoreOutcome r = keepIds[i] != null
                        ? BackupManager.restoreKeepingId(ctx, store,
                                temps.get(i), keepIds[i], progress,
                                innerPreviews.get(i))
                        : BackupManager.restore(ctx, store,
                                temps.get(i), null, progress,
                                innerPreviews.get(i));
                if (keepIds[i] == null) {
                    idRemap.put(pv.siteIds.get(i), r.site.id);
                }
                restoredByOldId.put(pv.siteIds.get(i), r.site);
                outcome.restoredNames.add(r.site.name);
                if (first == null) first = r.site;
                if (r.mariaNote != null && !r.mariaNote.isEmpty()) {
                    if (maria.length() > 0) maria.append('\n');
                    maria.append(r.mariaNote);
                }
                outcome.verifyText = r.verifyText;
            }
            // Sites that got a fresh id: move their per-site
            // secrets and id-referencing settings onto the new id.
            if (!idRemap.isEmpty()) {
                if (pv.hasSecrets) {
                    java.util.Map<String, String> moved =
                            new java.util.HashMap<>();
                    for (String name
                            : pv.secrets.stringPropertyNames()) {
                        String mapped = remapSecretName(name, idRemap);
                        if (!mapped.equals(name)) {
                            moved.put(mapped,
                                    pv.secrets.getProperty(name));
                        }
                    }
                    SecureStore.importAll(ctx, moved);
                }
                applySettings(ctx, pv.settings, idRemap);
            }
            MigrationCore.extractPayQr(moveZip, PayWatch.qrDir(ctx));
            MigrationCore.extractAppData(moveZip, ctx.getFilesDir());
            // Current site: the one that was current on the old
            // phone, else the first restored site.
            String wanted = pv.settings.getProperty("currentSiteId", "");
            SiteStore.Site current = restoredByOldId.get(wanted);
            if (current == null) current = first;
            if (current != null) {
                AppState.setCurrentSiteId(ctx, current.id);
            }
            // Payment binding: keep it only if it points at a
            // site that exists now (remapped above when needed);
            // never silently bind a different shop.
            String bound = PayWatch.boundSiteId(ctx);
            if (!bound.isEmpty() && store.loadSite(bound) == null
                    && current != null && pv.hasSecrets) {
                PayWatch.setBoundSiteId(ctx, current.id);
            }
            if (current != null) {
                outcome.verifyText = BackupManager.startAndVerify(
                        ctx, current);
            }
            outcome.mariaNote = maria.toString();
            outcome.domainName = FreeDomainSync.domain(ctx);
            outcome.domainConfigured = FreeDomainSync.configured(ctx);
            outcome.payEnabled = PayWatch.enabled(ctx);
            outcome.publicAccessOn = AppState.publicAccess(ctx);
            outcome.autoNote = autoResume(ctx, outcome);
            AppState.appendLog(ctx, "已从搬家包导入 "
                    + outcome.restoredNames.size() + " 个网站"
                    + (pv.hasSecrets
                            ? "，恢复 " + outcome.secretsRestored
                                    + " 项密码密钥和全部设置"
                            : "（旧版搬家包，没有密钥）"));
            return outcome;
        } finally {
            try { moveZip.delete(); } catch (Exception ignored) { }
            for (File t : temps) {
                try { t.delete(); } catch (Exception ignored) { }
            }
        }
    }

    /**
     * v4.1.9: after import, resume what was running on the old
     * phone with no re-filling: payment QR sync to the bound
     * shop, payment listener + outbox, and the public tunnel
     * (which triggers fixed-domain sync to the new tunnel origin
     * as soon as it is up; if a tunnel is already up, sync the
     * domain to it right away). System switches (notification
     * access, battery, autostart) cannot move -- the result
     * dialog says so. Returns a plain-language summary line.
     */
    static String autoResume(Context ctx, ImportOutcome outcome) {
        StringBuilder note = new StringBuilder();
        try {
            String sync = PayWatch.syncToBoundSite(ctx);
            if (outcome.payQrFiles > 0) {
                note.append("收款码已同步到绑定的商城");
                if (sync != null && !sync.isEmpty()) {
                    note.append("（").append(sync).append("）");
                }
                note.append("。");
            }
        } catch (Throwable ignored) { }
        if (outcome.payEnabled) {
            try { PayHeal.ensureConnected(ctx, "搬家导入"); }
            catch (Throwable ignored) { }
            try { PayWatch.kickOutbox(ctx); }
            catch (Throwable ignored) { }
            note.append(PayWatch.notificationAccessGranted(ctx)
                    ? "收款监听已自动恢复。"
                    : "收款已开启，但这台手机还没给通知使用权，"
                            + "到收款页按提示打开后监听自动恢复。");
        }
        if (outcome.publicAccessOn || outcome.domainConfigured) {
            try {
                String url = ServerService.tunnelUrl();
                if (url != null && !url.isEmpty()
                        && outcome.domainConfigured) {
                    FreeDomainSync.maybeSync(ctx, url);
                } else {
                    // Opens the tunnel; ServerService syncs the
                    // fixed domain to the new origin when it is up.
                    ServerService.tunnelOn(ctx);
                }
            } catch (Throwable ignored) { }
            note.append(outcome.domainConfigured
                    ? "固定域名 " + outcome.domainName
                            + " 已恢复，正在自动同步到这台手机的"
                            + "外网通道，不用重新填令牌。"
                    : "外网访问已按旧手机设置自动打开。");
        }
        return note.toString();
    }
}
