package com.phoneserver.app;

import android.content.Context;

import com.phoneserver.app.core.BackupCore;
import com.phoneserver.app.core.ErrorCore;
import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.MariaDbCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android side of whole-site backup (v2.6.0): prepares export options
 * (checkpoint live SQLite, dump MariaDB when the site uses it, count
 * table rows for the preview), writes snapshots, and restores with a
 * pre-restore snapshot + start-and-verify. All methods block; call
 * off the UI thread.
 *
 * Sites live in getFilesDir()/sites/<id>/ (files/ + data/), snapshots
 * in getFilesDir()/backups/<id>/. Overlay-installing a new APK keeps
 * getFilesDir(), so data survives upgrades; uninstalling or clearing
 * app data deletes it, which is why the UI pushes exported backups.
 */
public final class BackupManager {

    private BackupManager() { }

    private static final AtomicBoolean SNAPSHOT_BUSY = new AtomicBoolean(false);

    public static String appVersion(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    public static String siteDbName(Context ctx, String siteId) {
        try {
            String raw = SecureStore.get(ctx, SecureStore.siteEnvKey(siteId));
            if (raw == null) return null;
            String name = DbCore.parseEnv(raw).get("DB_NAME");
            return name == null || name.trim().isEmpty() ? null : name.trim();
        } catch (Exception e) {
            return null;
        }
    }

    public static List<DbCore.DbFile> liveDatabases(SiteStore store,
                                                    SiteStore.Site site) {
        return DbCore.preferLiveDatabases(DbCore.discover(
                store.siteDirOf(site), site.filesDir, site.dataDir));
    }

    /**
     * Build export options for a site. Checkpoints every live SQLite
     * file first so the copy inside the zip is consistent, and when
     * the site has a MariaDB database, starts MariaDB and dumps it to
     * a cache file the caller must delete via {@link #cleanup}.
     */
    public static BackupCore.ExportOptions prepareOptions(
            Context ctx, SiteStore store, SiteStore.Site site, String reason)
            throws Exception {
        BackupCore.ExportOptions opt = new BackupCore.ExportOptions();
        opt.createdAt = System.currentTimeMillis();
        opt.appVersion = appVersion(ctx);
        opt.reason = reason;

        List<DbCore.DbFile> dbs = liveDatabases(store, site);
        for (DbCore.DbFile d : dbs) {
            DatabaseManager.checkpoint(d.file);
            try {
                for (DatabaseManager.TableInfo t
                        : DatabaseManager.listTables(d.file)) {
                    opt.tableCounts.merge(t.name, t.rowCount, Long::sum);
                }
            } catch (Exception ignored) { }
        }
        boolean hasSqlite = !dbs.isEmpty();

        String dbName = siteDbName(ctx, site.id);
        // Only dump the phone's own MariaDB. A site wired to an
        // external database server keeps its data over there; the
        // backup still carries files/settings and says so via dbName.
        String dbHost = DbCore.parseEnv(SecureStore.get(ctx,
                SecureStore.siteEnvKey(site.id))).getOrDefault(
                        "DB_HOST", "");
        boolean localMaria = dbName != null && (dbHost.isEmpty()
                || dbHost.equals("127.0.0.1") || dbHost.equals("localhost"));
        boolean hasMaria = false;
        if (localMaria) {
            String err = V2Manager.startMaria(ctx);
            if (err != null) {
                throw new IOException("网站的数据库没能启动，备份先停下，"
                        + "免得备出一份缺数据的备份：" + err);
            }
            File dump = new File(ctx.getCacheDir(),
                    "backup-mariadb-" + System.nanoTime() + ".sql");
            V2Manager.mariaDump(ctx, dbName, dump);
            opt.extraFiles.put(BackupCore.MARIA_SQL_ENTRY, dump);
            opt.dbName = dbName;
            hasMaria = true;
            try {
                String out = V2Manager.mariaQuery(ctx,
                        "SELECT TABLE_NAME, TABLE_ROWS FROM "
                                + "information_schema.TABLES WHERE "
                                + "TABLE_SCHEMA = '"
                                + dbName.replace("'", "''")
                                + "' ORDER BY TABLE_NAME");
                for (String line : out.split("\\r?\\n")) {
                    String[] parts = line.split("\\t", -1);
                    if (parts.length >= 2 && !parts[0].trim().isEmpty()) {
                        long rows = 0;
                        try {
                            rows = Long.parseLong(parts[1].trim());
                        } catch (Exception ignored) { }
                        opt.tableCounts.merge(parts[0].trim(), rows,
                                Long::sum);
                    }
                }
            } catch (Exception ignored) { }
        }
        if (!hasMaria && dbName != null) opt.dbName = dbName;
        opt.dbType = hasSqlite && hasMaria ? "sqlite+mariadb"
                : hasMaria ? "mariadb" : hasSqlite ? "sqlite" : "none";
        return opt;
    }

    public static void cleanup(BackupCore.ExportOptions opt) {
        if (opt == null) return;
        for (File f : opt.extraFiles.values()) {
            try { if (f != null) f.delete(); } catch (Exception ignored) { }
        }
    }

    /** Export the whole site to a stream (SAF save / share file). */
    public static void exportSite(Context ctx, SiteStore store,
                                  SiteStore.Site site, OutputStream out,
                                  String reason) throws Exception {
        exportSite(ctx, store, site, out, reason, null);
    }

    /** v4.1.6: real progress + cancel for big-site packing. */
    public static void exportSite(Context ctx, SiteStore store,
                                  SiteStore.Site site, OutputStream out,
                                  String reason,
                                  BackupCore.Progress progress)
            throws Exception {
        BackupCore.ExportOptions opt = prepareOptions(ctx, store, site, reason);
        opt.progress = progress;
        opt.progressTotalBytes = Math.max(0, site.totalBytes);
        try {
            store.exportSiteZip(site, out, opt);
        } finally {
            cleanup(opt);
        }
    }

    /** One in-app snapshot, pruned to the newest five. */
    public static File createSnapshot(Context ctx, SiteStore store,
                                      SiteStore.Site site, String reason)
            throws Exception {
        BackupCore.ExportOptions opt = prepareOptions(ctx, store, site, reason);
        try {
            File snap = store.createSnapshot(site, opt);
            AppState.appendLog(ctx, "已留整站自动备份：「" + site.name
                    + "」（" + reason + "）");
            HistoryLog.record(ctx,
                    com.phoneserver.app.core.HistoryCore.BACKUP,
                    "整站备份完成：「" + site.name + "」（" + reason
                            + "，带 SHA-256 校验和）");
            return snap;
        } finally {
            cleanup(opt);
        }
    }

    /**
     * Auto-backup by the AI ops interval setting (v6.7.0 audit
     * #16: the configured hours were ignored and this always used
     * a fixed day, even when the user set 0=off). Fire-and-forget
     * from server start / boot / ops check: snapshot the current
     * real site when the newest snapshot is older than the
     * interval. Never blocks or fails the caller.
     */
    private static volatile long lastLongRunTickMs = 0;

    /** v6.9.0 long-run: daily DB-only zip + weekly full snapshot.
        Stored under backups/<siteId>/ (app-private, never served
        over the public tunnel). Failures notify, never silent. */
    public static void maybeLongRunBackups(Context ctx) {
        long now = System.currentTimeMillis();
        if (now - lastLongRunTickMs < 10 * 60_000L) return;
        lastLongRunTickMs = now;
        Context app = ctx.getApplicationContext();
        if (!SNAPSHOT_BUSY.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                SiteStore store = new SiteStore(app.getFilesDir(),
                        AppState.phpRuntimeAvailable(app),
                        AppState.javaRuntimeAvailable(app));
                SiteStore.Site site = store.loadSite(
                        AppState.currentSiteId(app));
                if (site == null || "示例站点".equals(site.name)) return;
                long lastDb = AppState.safeLong(app,
                        "longrun_last_db_backup", 0);
                long lastFull = AppState.safeLong(app,
                        "longrun_last_full_backup", 0);
                if (com.phoneserver.app.core.LongRunCore
                        .weeklyFullDue(lastFull, now)) {
                    createSnapshot(app, store, site, "每周完整备份");
                    AppState.prefs(app).edit().putLong(
                            "longrun_last_full_backup", now).apply();
                }
                if (com.phoneserver.app.core.LongRunCore
                        .dailyDbDue(lastDb, now)) {
                    File out = writeDbOnlyBackup(app, store, site);
                    AppState.prefs(app).edit().putLong(
                            "longrun_last_db_backup", now).apply();
                    AppState.appendLog(app, "每日数据库备份完成："
                            + out.getName());
                }
            } catch (Exception e) {
                AppState.appendLog(app, ErrorCore.plain(
                        "长期运行自动备份没成功", e));
                Notify.system(app, "自动备份没成功",
                        "每日数据库/每周完整备份这次没做成，"
                        + "请打开 APP 手动备份一次，原因在监控记录。");
            } finally {
                SNAPSHOT_BUSY.set(false);
            }
        }, "longrun-backup").start();
    }

    static File writeDbOnlyBackup(Context ctx, SiteStore store,
                                  SiteStore.Site site) throws Exception {
        BackupCore.ExportOptions opt = prepareOptions(ctx, store,
                site, "每日数据库备份");
        try {
            File dir = store.snapshotDir(site.id);
            dir.mkdirs();
            String stamp = new java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmm", java.util.Locale.ROOT)
                    .format(new java.util.Date());
            File out = new File(dir, "db-" + stamp + ".zip");
            File tmp = new File(dir, "db-" + stamp + ".zip.tmp");
            try (java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(
                            new FileOutputStream(tmp))) {
                String note = "VEYR 每日数据库备份\n网站：" + site.name
                        + "\n类型：" + opt.dbType
                        + "\n恢复：MariaDB 用 database/mariadb.sql 导入；"
                        + "SQLite 把文件放回原相对路径。\n";
                zos.putNextEntry(new java.util.zip.ZipEntry(
                        "db-backup.txt"));
                zos.write(note.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                for (Map.Entry<String, File> e
                        : opt.extraFiles.entrySet()) {
                    addZipFile(zos, e.getKey(), e.getValue());
                }
                for (DbCore.DbFile d : liveDatabases(store, site)) {
                    addZipFile(zos, "sqlite/" + d.relativePath, d.file);
                }
            }
            if (!tmp.renameTo(out)) {
                Files.copy(tmp.toPath(), out.toPath(),
                        java.nio.file.StandardCopyOption
                                .REPLACE_EXISTING);
                tmp.delete();
            }
            // Keep newest 7 daily DB backups.
            File[] all = dir.listFiles((d, n) ->
                    n.startsWith("db-") && n.endsWith(".zip"));
            if (all != null && all.length > 7) {
                java.util.Arrays.sort(all, (a, b) -> Long.compare(
                        b.lastModified(), a.lastModified()));
                for (int i = 7; i < all.length; i++) all[i].delete();
            }
            return out;
        } finally {
            cleanup(opt);
        }
    }

    private static void addZipFile(java.util.zip.ZipOutputStream zos,
                                   String name, File f) throws Exception {
        if (f == null || !f.isFile()) return;
        zos.putNextEntry(new java.util.zip.ZipEntry(name));
        Files.copy(f.toPath(), zos);
        zos.closeEntry();
    }

    public static void maybeDailySnapshot(Context ctx) {
        if (AppState.safeBoolean(ctx,
                com.phoneserver.app.core.LongRunCore.PREF_MODE, false)) {
            maybeLongRunBackups(ctx);
            return;
        }
        int backupH = AppState.safeInt(ctx,
                AiButler2Ui.PREF_BACKUP_H, 24);
        if (backupH <= 0) return;
        Context app = ctx.getApplicationContext();
        if (!SNAPSHOT_BUSY.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                SiteStore store = new SiteStore(app.getFilesDir(),
                        AppState.phpRuntimeAvailable(app),
                        AppState.javaRuntimeAvailable(app));
                SiteStore.Site site = store.loadSite(
                        AppState.currentSiteId(app));
                if (site == null || "示例站点".equals(site.name)) return;
                File latest = store.latestSnapshot(site.id);
                if (!BackupCore.snapshotDue(latest,
                        System.currentTimeMillis(),
                        backupH * 3600_000L)) return;
                File snap = createSnapshot(app, store, site,
                        "按间隔自动备份");
                // v2.6.4: system_event notification (switch
                // notify_system, default on). Manual / pre-restore
                // snapshots stay silent: the user is in the app.
                long kb = snap != null && snap.isFile()
                        ? Math.max(1, snap.length() / 1024) : 0;
                Notify.system(app, "自动备份完成",
                        "「" + site.name + "」已留整站自动备份"
                                + (kb > 0 ? "（约 " + kb + " KB）" : "")
                                + "，在「备份 / 恢复」里能看到。");
            } catch (Exception e) {
                AppState.appendLog(app, ErrorCore.plain("自动备份没成功", e));
                // v3.7.0: a silent backup failure means the user
                // believes they are protected when they are not.
                HistoryLog.record(app,
                        com.phoneserver.app.core.HistoryCore.ANOMALY,
                        "自动备份失败");
                Notify.system(app, "自动备份没成功",
                        "这次整站自动备份没做成，网站数据暂时没有"
                                + "新备份。打开 APP 到「备份 / 恢复」"
                                + "手动备份一次，原因在监控→监控记录。");
            } finally {
                SNAPSHOT_BUSY.set(false);
            }
        }, "daily-snapshot").start();
    }

    public static final class RestoreOutcome {
        public SiteStore.Site site;
        public BackupCore.Preview preview;
        /** Pre-restore snapshot of the replaced site, or null. */
        public File rollbackSnapshot;
        public String verifyText = "";
        public String mariaNote = "";
    }

    /**
     * Restore a backup file over targetSite (or as a new site when
     * null): snapshot the current site first for rollback, stop the
     * server while files swap, import the MariaDB dump when present,
     * then start the restored site and verify it answers.
     */
    public static RestoreOutcome restore(Context ctx, SiteStore store,
                                         File backupZip,
                                         SiteStore.Site targetSite)
            throws Exception {
        return restore(ctx, store, backupZip, targetSite, null);
    }

    public static RestoreOutcome restore(Context ctx, SiteStore store,
                                         File backupZip,
                                         SiteStore.Site targetSite,
                                         BackupCore.Progress progress)
            throws Exception {
        return restore(ctx, store, backupZip, targetSite, progress,
                null);
    }

    public static RestoreOutcome restore(Context ctx, SiteStore store,
                                         File backupZip,
                                         SiteStore.Site targetSite,
                                         BackupCore.Progress progress,
                                         BackupCore.Preview knownPreview)
            throws Exception {
        return restoreInternal(ctx, store, backupZip, targetSite,
                targetSite == null ? null : targetSite.id,
                progress, knownPreview);
    }

    /**
     * v4.1.9 换手机搬家: restore keeping the OLD site id when it is
     * free on this phone, so per-site secrets (admin auto-login,
     * database env, site password) and settings that reference the
     * id (payment binding, current site) line up with no remap.
     * Callers must only pass an id that does not exist here yet --
     * an existing id would be replaced in place. Null = new id.
     */
    public static RestoreOutcome restoreKeepingId(Context ctx,
            SiteStore store, File backupZip, String keepSiteId,
            BackupCore.Progress progress,
            BackupCore.Preview knownPreview) throws Exception {
        return restoreInternal(ctx, store, backupZip, null,
                keepSiteId, progress, knownPreview);
    }

    private static RestoreOutcome restoreInternal(Context ctx,
            SiteStore store, File backupZip,
            SiteStore.Site targetSite, String targetSiteId,
            BackupCore.Progress progress,
            BackupCore.Preview knownPreview) throws Exception {
        RestoreOutcome outcome = new RestoreOutcome();
        long usable = ctx.getFilesDir().getUsableSpace();
        long cap = usable > 0
                ? Math.min(SiteStore.MAX_TOTAL_UNCOMPRESSED, usable)
                : SiteStore.MAX_TOTAL_UNCOMPRESSED;
        outcome.preview = knownPreview != null ? knownPreview
                : BackupCore.inspect(backupZip, cap, progress);
        String shortfall = BackupCore.spaceShortfall(
                outcome.preview.totalBytes, usable);
        if (shortfall != null) throw new IOException(shortfall);
        if (targetSite != null) {
            outcome.rollbackSnapshot = createSnapshot(
                    ctx, store, targetSite, "恢复前自动备份");
        }
        boolean wasRunning = ServerService.isRunning();
        if (wasRunning) {
            ServerService.stop(ctx);
            long deadline = System.currentTimeMillis() + 8000;
            while (ServerService.isRunning()
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(200);
            }
        }
        SiteStore.RestoreResult r = store.restoreBackupZip(backupZip,
                targetSiteId, progress, outcome.preview);
        outcome.site = r.site;
        AppState.setCurrentSiteId(ctx, r.site.id);
        AppState.prefs(ctx).edit().putBoolean("easyHasSite", true).apply();

        if (r.mariaSqlFile != null) {
            outcome.mariaNote = importMariaDump(ctx, r.site,
                    outcome.preview, r.mariaSqlFile);
        }
        outcome.verifyText = startAndVerify(ctx, r.site);
        AppState.appendLog(ctx, "已恢复整站备份：「" + r.site.name + "」"
                + (outcome.rollbackSnapshot != null
                        ? "（恢复前的样子已自动备份，可回滚）" : ""));
        return outcome;
    }

    private static String importMariaDump(Context ctx, SiteStore.Site site,
                                          BackupCore.Preview preview,
                                          File sqlFile) throws Exception {
        String dbName = siteDbName(ctx, site.id);
        if (dbName == null || dbName.isEmpty()) {
            dbName = preview.dbName != null && !preview.dbName.isEmpty()
                    ? preview.dbName
                    : EasyCore.autoDbName(site.id, site.name);
            // Fresh site (or secrets not yet re-filled): create the
            // database + user and wire the connection for the site.
            String err = V2Manager.startMaria(ctx);
            if (err != null) {
                return "网站文件已恢复，但数据库没能启动，数据还没导进去："
                        + err + "。数据文件留在了网站数据区，"
                        + "修好后在「备份 / 恢复」里重新恢复一次即可。";
            }
            String pw = MariaDbCore.generatePassword(20);
            V2Manager.mariaQuery(ctx,
                    MariaDbCore.createDatabaseSql(dbName, dbName, pw));
            LinkedHashMap<String, String> env = DbCore.parseEnv(
                    SecureStore.get(ctx, SecureStore.siteEnvKey(site.id)));
            env.put("DB_HOST", "127.0.0.1");
            env.put("DB_PORT", "3306");
            env.put("DB_NAME", dbName);
            env.put("DB_USER", dbName);
            env.put("DB_PASS", pw);
            SecureStore.put(ctx, SecureStore.siteEnvKey(site.id),
                    DbCore.serializeEnv(env));
        } else {
            String err = V2Manager.startMaria(ctx);
            if (err != null) {
                return "网站文件已恢复，但数据库没能启动，数据还没导进去："
                        + err;
            }
            // v4.1.9: a move pack restores the site's database
            // connection env, but on a fresh phone the MariaDB
            // user behind it does not exist yet -- creating only
            // the database left the shop unable to log in to its
            // own data. Create/align the user with the restored
            // password too (createDatabaseSql does CREATE USER +
            // ALTER USER + GRANT). External DB hosts keep the old
            // behaviour: their user lives on that server.
            java.util.Map<String, String> env = DbCore.parseEnv(
                    SecureStore.get(ctx,
                            SecureStore.siteEnvKey(site.id)));
            String host = env.getOrDefault("DB_HOST", "");
            String user = env.getOrDefault("DB_USER", "").trim();
            String pass = env.getOrDefault("DB_PASS", "");
            boolean local = host.isEmpty() || host.equals("127.0.0.1")
                    || host.equals("localhost");
            if (local && !user.isEmpty()
                    && pass.matches("[A-Za-z0-9]+")
                    && MariaDbCore.validateIdentifier(dbName) == null
                    && MariaDbCore.validateIdentifier(user) == null) {
                V2Manager.mariaQuery(ctx,
                        MariaDbCore.createDatabaseSql(dbName, user,
                                pass));
            } else {
                // Make sure the database exists before importing.
                V2Manager.mariaQuery(ctx,
                        "CREATE DATABASE IF NOT EXISTS `"
                                + dbName.replace("`", "``")
                                + "` CHARACTER SET utf8mb4");
            }
        }
        V2Manager.mariaImport(ctx, dbName, sqlFile);
        sqlFile.delete();
        return "数据库数据已导回「" + dbName + "」。";
    }

    /** Start the restored site and check the homepage answers. */
    public static String startAndVerify(Context ctx, SiteStore.Site site) {
        try {
            ServerService.start(ctx);
            long deadline = System.currentTimeMillis() + 15000;
            while (!ServerService.isRunning()
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(250);
            }
            if (!ServerService.isRunning()) {
                return "网站已恢复，但启动没成功。回工作台点「启动」"
                        + "再试，还不行点「打不开？检查一下」。";
            }
            int port = AppState.port(ctx);
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                    new java.net.URL("http://127.0.0.1:" + port + "/")
                            .openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(false);
            int code = conn.getResponseCode();
            conn.disconnect();
            if (code >= 200 && code < 500) {
                return "已启动并验证：首页能打开（状态 " + code + "）。";
            }
            return "网站已恢复并启动，但首页返回状态 " + code
                    + "。打开网址看看，还不行点「打不开？检查一下」。";
        } catch (Exception e) {
            return ErrorCore.plain("网站已恢复，启动验证没完成", e)
                    + "。回工作台点「启动」再试。";
        }
    }

    /** Read a picked file into cache with a size cap. */
    public static File copyToCache(Context ctx, android.net.Uri uri,
                                   String prefix, long maxBytes)
            throws Exception {
        return copyToCache(ctx, uri, prefix, maxBytes, null, 0);
    }

    /**
     * v4.1.6: streaming copy (never whole file in memory) with
     * real progress, cancel, and a free-space check up front.
     * maxBytes is now a hard anti-bomb ceiling judged against
     * free space by callers, not a small fixed cap.
     */
    public static File copyToCache(Context ctx, android.net.Uri uri,
                                   String prefix, long maxBytes,
                                   BackupCore.Progress progress,
                                   long totalHint)
            throws Exception {
        long usable = ctx.getCacheDir().getUsableSpace();
        if (totalHint > 0) {
            String shortfall = BackupCore.spaceShortfall(
                    totalHint, usable);
            if (shortfall != null) throw new IOException(shortfall);
        }
        File tmp = new File(ctx.getCacheDir(),
                prefix + "-" + System.nanoTime() + ".tmp");
        try (java.io.InputStream in = openPicked(ctx, uri);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[262144];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                BackupCore.checkCancelled(progress);
                total += n;
                if (total > maxBytes) {
                    tmp.delete();
                    throw new IOException("这个文件太大了（超过 "
                            + com.phoneserver.app.core
                                    .HttpServerCore.humanSize(maxBytes)
                            + "），已取消，原数据没有动。"
                            + "先清理手机存储再试。");
                }
                out.write(buf, 0, n);
                if (progress != null) {
                    progress.onProgress("正在读取文件", total,
                            totalHint);
                }
            }
        } catch (Exception e) {
            try { tmp.delete(); } catch (Exception ignored) { }
            throw e;
        }
        return tmp;
    }

    /**
     * Open a picked document. Some file managers (vivo/WeChat
     * providers) fail openInputStream for large zips or report
     * octet-stream; fall back to a file descriptor, which reads
     * the same bytes. Failure names the provider error so one
     * screenshot locates the step.
     */
    static java.io.InputStream openPicked(Context ctx,
                                          android.net.Uri uri)
            throws IOException {
        Exception first = null;
        try {
            java.io.InputStream in =
                    ctx.getContentResolver().openInputStream(uri);
            if (in != null) return in;
        } catch (Exception e) {
            first = e;
        }
        try {
            android.os.ParcelFileDescriptor pfd = ctx
                    .getContentResolver()
                    .openFileDescriptor(uri, "r");
            if (pfd != null) {
                return new android.os.ParcelFileDescriptor
                        .AutoCloseInputStream(pfd);
            }
        } catch (Exception e) {
            if (first == null) first = e;
        }
        throw new IOException("读不到这个文件（文件管理器没把"
                + "内容给过来"
                + (first != null
                        ? "：" + first.getClass().getSimpleName()
                                + (first.getMessage() != null
                                        ? " " + first.getMessage()
                                        : "")
                        : "")
                + "）。把文件先存到手机「下载」文件夹，"
                + "再从「下载」里选一次。");
    }

    public static String readTextFile(File f, long maxBytes) throws Exception {
        if (f.length() > maxBytes) {
            throw new IOException("这个数据文件太大了，已取消，原数据没有动。");
        }
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }
}
