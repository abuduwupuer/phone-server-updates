package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.phoneserver.app.core.BackupCore;
import com.phoneserver.app.core.PhoneMoveCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * 换手机搬家, rewritten from scratch in v4.2.2 on top of
 * PhoneMoveCore. Everything moves in one pack: all sites with
 * databases, all preferences, every SecureStore secret (fixed
 * domain + Cloudflare token, payment secret, admin auto-login,
 * database env, access passwords, FTP/SMTP/WebDAV/AI keys),
 * payment QR originals and the payment outbox. Import validates
 * the complete pack and every inner site backup before touching
 * existing data, restores, then resumes payment listening and
 * fixed-domain sync by itself. Blocking; call off the UI thread.
 */
public final class PhoneMoveManager {

    private PhoneMoveManager() { }

    private static final String[][] PREF_FILES = {
            {"main", "phone_server"},
            {"payui", "pay_ui"},
            {"account", "phone_server_account"},
    };

    /** Device/ephemeral state that must not move to a new phone. */
    private static boolean skipPref(String key) {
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

    public static List<SiteStore.Site> sites(SiteStore store) {
        List<SiteStore.Site> out = new ArrayList<>();
        for (SiteStore.Site s : store.listSites()) {
            if (!"示例站点".equals(s.name)) out.add(s);
        }
        return out;
    }

    public static long estimatedBytes(SiteStore store) {
        long total = 0;
        for (SiteStore.Site s : sites(store)) {
            total += Math.max(0, s.totalBytes);
        }
        return total;
    }

    // ---- export ----------------------------------------------------

    public static void exportPack(Context ctx, SiteStore store,
                                  OutputStream out, String password,
                                  BackupCore.Progress progress)
            throws Exception {
        List<SiteStore.Site> movable = sites(store);
        if (movable.isEmpty()) {
            throw new IOException("还没有自己的网站，先上传源码 zip，"
                    + "有网站了再打包搬家。");
        }
        PhoneMoveCore.Bundle bundle = new PhoneMoveCore.Bundle();
        List<File> temps = new ArrayList<>();
        try {
            for (SiteStore.Site site : movable) {
                File tmp = new File(ctx.getCacheDir(),
                        "phone-move-site-" + site.id + "-"
                                + System.nanoTime() + ".zip");
                try (OutputStream os = new FileOutputStream(tmp)) {
                    BackupManager.exportSite(ctx, store, site, os,
                            "move", progress);
                }
                temps.add(tmp);
                PhoneMoveCore.SiteItem item =
                        new PhoneMoveCore.SiteItem();
                item.id = site.id;
                item.name = site.name;
                item.backup = tmp;
                bundle.sites.add(item);
            }
            File[] qrs = PayWatch.qrDir(ctx).listFiles();
            if (qrs != null) {
                for (File f : qrs) {
                    if (f.isFile()) bundle.payQr.add(f);
                }
            }
            File outbox = new File(ctx.getFilesDir(),
                    "pay_outbox.txt");
            if (outbox.isFile() && outbox.length() > 0) {
                bundle.appData.add(outbox);
            }
            // Reading the global password first migrates any legacy
            // plaintext preference into SecureStore so it moves too.
            AppState.password(ctx);
            for (Map.Entry<String, String> e
                    : SecureStore.exportAll(ctx).entrySet()) {
                bundle.secrets.setProperty(e.getKey(), e.getValue());
            }
            bundle.settings = collectSettings(ctx);
            bundle.appVersion = BackupManager.appVersion(ctx);
            bundle.createdAt = System.currentTimeMillis();
            PhoneMoveCore.write(out, bundle, password, progress);
            AppState.appendLog(ctx, "已打包换手机搬家包（"
                    + movable.size() + " 个网站，含全部设置和 "
                    + bundle.secrets.size() + " 项密码密钥"
                    + (password != null && !password.isEmpty()
                            ? "，已设搬家密码加密" : "，未设密码")
                    + "）");
        } finally {
            for (File t : temps) t.delete();
        }
    }

    static Properties collectSettings(Context ctx) {
        Properties p = new Properties();
        String[] visits = VisitStats.exportSnapshot(ctx);
        p.setProperty("visit.date", visits[0]);
        p.setProperty("visit.today", visits[1]);
        p.setProperty("visit.total", visits[2]);
        p.setProperty("currentSiteId", AppState.currentSiteId(ctx));
        for (String[] pf : PREF_FILES) {
            SharedPreferences sp = ctx.getSharedPreferences(pf[1],
                    Context.MODE_PRIVATE);
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                String key = e.getKey();
                Object v = e.getValue();
                if (key == null || skipPref(key) || v == null) continue;
                if (v instanceof Set) {
                    StringBuilder sb = new StringBuilder();
                    for (Object item : (Set<?>) v) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(String.valueOf(item));
                    }
                    p.setProperty("allpref." + pf[0] + "." + key,
                            "StringSet:" + sb);
                } else if (v instanceof Boolean
                        || v instanceof Integer || v instanceof Long
                        || v instanceof Float || v instanceof String) {
                    p.setProperty("allpref." + pf[0] + "." + key,
                            v.getClass().getSimpleName() + ":" + v);
                }
            }
        }
        return p;
    }

    // ---- import ----------------------------------------------------

    public static final class Result {
        public PhoneMoveCore.Contents contents;
        public final List<String> restoredNames = new ArrayList<>();
        public String verifyText = "";
        public String mariaNote = "";
        public long restoredBytes;
        public int payQrFiles;
        public boolean checksumVerified;
        public int secretsRestored;
        public boolean packHasSecrets;
        public boolean domainConfigured;
        public String domainName = "";
        public boolean payEnabled;
        public boolean publicAccessOn;
        public String autoNote = "";
    }

    public static Result importPack(Context ctx, SiteStore store,
                                    File packFile, String password,
                                    BackupCore.Progress progress)
            throws Exception {
        boolean encrypted = PhoneMoveCore.isEncrypted(packFile);
        long usable = ctx.getFilesDir().getUsableSpace();
        String preShort = BackupCore.spaceShortfall(
                packFile.length() * 2, usable);
        if (preShort != null) throw new IOException(preShort);
        File zip = new File(ctx.getCacheDir(),
                "phone-move-import-" + System.nanoTime() + ".zip");
        List<File> temps = new ArrayList<>();
        String[] stage = {"打开搬家包"};
        try {
            PhoneMoveCore.openToZip(packFile, password, zip, progress);
            stage[0] = "校验搬家包";
            long cap = usable > 0
                    ? Math.min(PhoneMoveCore.MAX_UNCOMPRESSED, usable)
                    : PhoneMoveCore.MAX_UNCOMPRESSED;
            PhoneMoveCore.Contents c = PhoneMoveCore.inspect(
                    zip, encrypted, cap, progress);
            stage[0] = "检查包里的网站备份";
            // Validate every inner site backup before restoring
            // any of them: a damaged pack never half-restores.
            long[] extracted = {0};
            long innerTotal = 0;
            List<BackupCore.Preview> inner = new ArrayList<>();
            for (String siteId : c.siteIds) {
                File tmp = new File(ctx.getCacheDir(),
                        "phone-move-site-in-" + siteId + "-"
                                + System.nanoTime() + ".zip");
                PhoneMoveCore.extractSite(zip, c, siteId, tmp,
                        progress, extracted, c.totalBytes);
                BackupCore.Preview ip =
                        BackupCore.inspect(tmp, cap, progress);
                inner.add(ip);
                innerTotal += ip.totalBytes;
                temps.add(tmp);
            }
            String shortfall = BackupCore.spaceShortfall(innerTotal,
                    ctx.getFilesDir().getUsableSpace());
            if (shortfall != null) throw new IOException(shortfall);

            Result result = new Result();
            result.contents = c;
            result.restoredBytes = innerTotal;
            result.payQrFiles = c.payQrFiles;
            result.checksumVerified = c.checksumVerified;
            result.packHasSecrets = c.hasSecrets;

            // Keep each old site id when free here so per-site
            // secrets and id references line up; a taken id gets a
            // fresh one and references are remapped. Existing
            // sites are never replaced.
            Set<String> taken = new HashSet<>();
            for (SiteStore.Site s : store.listSites()) taken.add(s.id);
            String[] keepIds = new String[c.siteIds.size()];
            for (int i = 0; i < c.siteIds.size(); i++) {
                String oldId = c.siteIds.get(i);
                if (!taken.contains(oldId)
                        && oldId.matches("[A-Za-z0-9_\\-]{1,80}")) {
                    keepIds[i] = oldId;
                    taken.add(oldId);
                }
            }
            Map<String, String> idRemap = new HashMap<>();

            stage[0] = "恢复网站和设置";
            // Secrets before restore: database env must be in
            // place for the MariaDB dump import. Exception: this
            // phone's MariaDB root, if already initialized with a
            // different password, stays (site users are aligned
            // during import) so we never lock ourselves out.
            if (c.hasSecrets) {
                Map<String, String> secrets = new HashMap<>();
                for (String name : c.secrets.stringPropertyNames()) {
                    secrets.put(name, c.secrets.getProperty(name));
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
                result.secretsRestored =
                        SecureStore.importAll(ctx, secrets);
            }
            applySettings(ctx, c.settings, idRemap);

            StringBuilder maria = new StringBuilder();
            SiteStore.Site first = null;
            Map<String, SiteStore.Site> restored = new HashMap<>();
            for (int i = 0; i < c.siteIds.size(); i++) {
                BackupManager.RestoreOutcome r = keepIds[i] != null
                        ? BackupManager.restoreKeepingId(ctx, store,
                                temps.get(i), keepIds[i], progress,
                                inner.get(i))
                        : BackupManager.restore(ctx, store,
                                temps.get(i), null, progress,
                                inner.get(i));
                if (keepIds[i] == null) {
                    idRemap.put(c.siteIds.get(i), r.site.id);
                }
                restored.put(c.siteIds.get(i), r.site);
                result.restoredNames.add(r.site.name);
                if (first == null) first = r.site;
                if (r.mariaNote != null && !r.mariaNote.isEmpty()) {
                    if (maria.length() > 0) maria.append('\n');
                    maria.append(r.mariaNote);
                }
                result.verifyText = r.verifyText;
            }
            if (!idRemap.isEmpty()) {
                if (c.hasSecrets) {
                    Map<String, String> moved = new HashMap<>();
                    for (String name
                            : c.secrets.stringPropertyNames()) {
                        String mapped = remapSuffix(name, idRemap);
                        if (!mapped.equals(name)) {
                            moved.put(mapped,
                                    c.secrets.getProperty(name));
                        }
                    }
                    SecureStore.importAll(ctx, moved);
                }
                applySettings(ctx, c.settings, idRemap);
            }
            PhoneMoveCore.extractFolder(zip, "payqr/",
                    PayWatch.qrDir(ctx));
            PhoneMoveCore.extractFolder(zip, "appdata/",
                    ctx.getFilesDir());

            SiteStore.Site current = restored.get(
                    c.settings.getProperty("currentSiteId", ""));
            if (current == null) current = first;
            if (current != null) {
                AppState.setCurrentSiteId(ctx, current.id);
            }
            String bound = PayWatch.boundSiteId(ctx);
            if (!bound.isEmpty() && store.loadSite(bound) == null
                    && current != null && c.hasSecrets) {
                PayWatch.setBoundSiteId(ctx, current.id);
            }
            if (current != null) {
                result.verifyText =
                        BackupManager.startAndVerify(ctx, current);
            }
            result.mariaNote = maria.toString();
            result.domainName = FreeDomainSync.domain(ctx);
            result.domainConfigured = FreeDomainSync.configured(ctx);
            result.payEnabled = PayWatch.enabled(ctx);
            result.publicAccessOn = AppState.publicAccess(ctx);
            result.autoNote = autoResume(ctx, result);
            AppState.appendLog(ctx, "已从搬家包导入 "
                    + result.restoredNames.size() + " 个网站"
                    + (c.hasSecrets
                            ? "，恢复 " + result.secretsRestored
                                    + " 项密码密钥和全部设置"
                            : "（旧版搬家包，没有密钥）"));
            return result;
        } catch (Exception e) {
            // Name the step that failed so one screenshot of the
            // dialog locates it (校验/检查/恢复), keeping the
            // original plain-language reason.
            String msg = e.getMessage();
            if (msg != null && msg.startsWith("已取消")) throw e;
            throw new IOException("卡在「" + stage[0] + "」这一步："
                    + (msg == null || msg.isEmpty()
                            ? e.getClass().getSimpleName() : msg), e);
        } finally {
            zip.delete();
            for (File t : temps) t.delete();
        }
    }

    static void applySettings(Context ctx, Properties p,
                              Map<String, String> idRemap) {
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
                    if (key.isEmpty() || skipPref(key)) continue;
                    String raw = p.getProperty(name, "");
                    int colon = raw.indexOf(':');
                    if (colon <= 0) continue;
                    String type = raw.substring(0, colon);
                    String value = raw.substring(colon + 1);
                    key = remapSuffix(key, idRemap);
                    String mapped = idRemap.get(value);
                    if (mapped != null) value = mapped;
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
                                Set<String> set = new HashSet<>();
                                if (!value.isEmpty()) {
                                    Collections.addAll(set,
                                            value.split("\n", -1));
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
        } else {
            // Legacy packs: pref.<key> typed whitelist entries.
            SharedPreferences.Editor edit = AppState.prefs(ctx).edit();
            for (String name : p.stringPropertyNames()) {
                if (!name.startsWith("pref.")) continue;
                String key = name.substring("pref.".length());
                if (key.isEmpty() || skipPref(key)) continue;
                String raw = p.getProperty(name, "");
                int colon = raw.indexOf(':');
                if (colon <= 0) continue;
                String value = raw.substring(colon + 1);
                // Never write a type readers do not expect: a
                // poisoned pack must not crash the page that reads
                // the key first. Convert to the expected type.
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
        }
        try {
            VisitStats.importSnapshot(ctx,
                    p.getProperty("visit.date", ""),
                    Long.parseLong(p.getProperty(
                            "visit.today", "0").trim()),
                    Long.parseLong(p.getProperty(
                            "visit.total", "0").trim()));
        } catch (Exception ignored) { }
    }

    /** Expected preference type for legacy-pack keys. */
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

    private static String remapSuffix(String key,
                                      Map<String, String> idRemap) {
        for (Map.Entry<String, String> e : idRemap.entrySet()) {
            if (key.endsWith("_" + e.getKey())) {
                return key.substring(0,
                        key.length() - e.getKey().length())
                        + e.getValue();
            }
        }
        return key;
    }

    /** Resume payment + fixed domain with no re-filling. */
    static String autoResume(Context ctx, Result result) {
        StringBuilder note = new StringBuilder();
        try {
            String sync = PayWatch.syncToBoundSite(ctx);
            if (result.payQrFiles > 0) {
                note.append("收款码已同步到绑定的商城");
                if (sync != null && !sync.isEmpty()) {
                    note.append("（").append(sync).append("）");
                }
                note.append("。");
            }
        } catch (Throwable ignored) { }
        if (result.payEnabled) {
            try { PayHeal.ensureConnected(ctx, "搬家导入"); }
            catch (Throwable ignored) { }
            try { PayWatch.kickOutbox(ctx); }
            catch (Throwable ignored) { }
            note.append(PayWatch.notificationAccessGranted(ctx)
                    ? "收款监听已自动恢复。"
                    : "收款已开启，但这台手机还没给通知使用权，"
                            + "到收款页按提示打开后监听自动恢复。");
        }
        if (result.publicAccessOn || result.domainConfigured) {
            try {
                String url = ServerService.tunnelUrl();
                if (url != null && !url.isEmpty()
                        && result.domainConfigured) {
                    FreeDomainSync.maybeSync(ctx, url);
                } else {
                    ServerService.tunnelOn(ctx);
                }
            } catch (Throwable ignored) { }
            note.append(result.domainConfigured
                    ? "固定域名 " + result.domainName
                            + " 已恢复，正在自动同步到这台手机的"
                            + "外网通道，不用重新填令牌。"
                    : "外网访问已按旧手机设置自动打开。");
        }
        return note.toString();
    }
}
