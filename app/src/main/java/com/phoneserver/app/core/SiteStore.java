package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Site storage, safe zip import and site-type detection. Pure Java (no
 * Android APIs) so it can be tested on a desktop JVM.
 *
 * Layout under baseDir:
 *   sites/<id>/meta.properties   name/type/note/created
 *   sites/<id>/files/            deployed site files (served root)
 *   sites/<id>/data/             preserved across redeploys (never served)
 */
public final class SiteStore {

    // v4.1.6: the old 500 MB / 200 MB / 5000-file caps rejected
    // real whole-site + data packs. These are now only hard
    // anti-zip-bomb ceilings; the practical limit is the phone's
    // free space, checked with a plain-language shortfall message
    // before and during import (BackupCore.spaceShortfall).
    public static final long MAX_TOTAL_UNCOMPRESSED =
            8L * 1024 * 1024 * 1024;
    public static final long MAX_SINGLE_FILE =
            4L * 1024 * 1024 * 1024;
    public static final int MAX_ENTRIES = 100_000;

    /**
     * Version of the type/note/canRun judgement persisted in
     * meta.properties. Bump whenever app capabilities or detection rules
     * change: loadSite then re-detects legacy sites once and rewrites
     * meta, instead of trusting a stale verdict forever. (v1.4.1 bug:
     * a PHP site imported before the PHP runtime existed kept
     * canRun=false + "还没有内置 PHP 解释器" and warned on every start
     * even though PHP was already bundled.)
     */
    static final int DETECTION_VERSION = 3;

    /** Sites whose meta migration already ran in this process but could
        not be persisted; prevents a full tree rescan on every UI refresh. */
    private static final java.util.Map<String, Site> MIGRATION_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static final class Site {
        public String id;
        public String name;
        public String type;       // STATIC / PHP / NODE / PYTHON / JAVA / GO / UNKNOWN
        public String typeLabel;  // Chinese label
        public String note;       // Chinese explanation
        public boolean canRun;    // fully runnable in this version
        public long totalBytes;
        public int fileCount;
        public long createdAt;
        public File filesDir;
        public File dataDir;
    }

    public static final class ImportResult {
        public Site site;
        public List<String> warnings = new ArrayList<>();
    }

    private final File baseDir;
    private final boolean phpRuntimeAvailable;
    private final boolean javaRuntimeAvailable;

    /** Desktop/core default: bundled PHP + Java runtimes present. */
    public SiteStore(File baseDir) {
        this(baseDir, true, true);
    }

    /**
     * @param phpRuntimeAvailable whether this device can actually run
     *        the bundled php-cgi (arm64 native lib extracted). Detection
     *        and legacy-meta migration judge PHP sites against this
     *        current capability, never against the app version that
     *        originally imported the site.
     */
    public SiteStore(File baseDir, boolean phpRuntimeAvailable) {
        this(baseDir, phpRuntimeAvailable, phpRuntimeAvailable);
    }

    public SiteStore(File baseDir, boolean phpRuntimeAvailable,
                     boolean javaRuntimeAvailable) {
        this.baseDir = baseDir;
        this.phpRuntimeAvailable = phpRuntimeAvailable;
        this.javaRuntimeAvailable = javaRuntimeAvailable;
    }

    public File sitesRoot() {
        File f = new File(baseDir, "sites");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public List<Site> listSites() {
        List<Site> out = new ArrayList<>();
        File[] dirs = sitesRoot().listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            Site s = loadSite(d.getName());
            if (s != null) out.add(s);
        }
        out.sort(Comparator.comparingLong((Site s) -> s.createdAt).reversed());
        return out;
    }

    static boolean isValidSiteId(String id) {
        return id != null && id.matches("[A-Za-z0-9][A-Za-z0-9-]{0,80}");
    }

    public Site loadSite(String id) {
        if (!isValidSiteId(id)) return null;
        File dir = new File(sitesRoot(), id);
        File meta = new File(dir, "meta.properties");
        if (!meta.isFile() || meta.length() > 256 * 1024) return null;
        Properties p = new Properties();
        try (java.io.Reader r = new java.io.InputStreamReader(
                new FileInputStream(meta), StandardCharsets.UTF_8)) {
            // Properties.load(InputStream) is ISO-8859-1; we store UTF-8.
            p.load(r);
        } catch (Exception e) {
            // Incl. malformed unicode escape in meta.properties
            // (IllegalArgumentException): treat as no site
            // instead of crashing every list/refresh.
            return null;
        }
        Site s = new Site();
        s.id = id;
        s.name = p.getProperty("name", id);
        s.type = p.getProperty("type", "UNKNOWN");
        s.typeLabel = p.getProperty("typeLabel", "未知类型");
        s.note = p.getProperty("note", "");
        s.canRun = Boolean.parseBoolean(p.getProperty("canRun", "false"));
        s.createdAt = parseLong(p.getProperty("createdAt", "0"));
        s.filesDir = new File(dir, "files");
        s.dataDir = new File(dir, "data");

        // type/note/canRun are a judgement made by the app version that
        // imported the site. Capabilities change across upgrades (PHP
        // runtime arrived in v1.4), so a persisted verdict can go stale
        // and mislead forever. Re-detect once when the detection
        // version / PHP capability stamp is missing or different, or
        // when the persisted verdict is plainly inconsistent with the
        // current runtime, then persist the fresh judgement + stats.
        boolean stale = needsRedetection(p, s);
        String fc = p.getProperty("fileCount");
        String tb = p.getProperty("totalBytes");
        if (stale) {
            String attemptKey = dir.getAbsolutePath() + "|" + phpRuntimeAvailable
                    + "|" + javaRuntimeAvailable
                    + "|" + meta.lastModified() + "|" + meta.length();
            Site cached = MIGRATION_CACHE.get(attemptKey);
            if (cached != null) {
                s.type = cached.type;
                s.typeLabel = cached.typeLabel;
                s.note = cached.note;
                s.canRun = cached.canRun;
                s.fileCount = cached.fileCount;
                s.totalBytes = cached.totalBytes;
                return s;
            }
            {
                Site detected = detectType(s.filesDir);
                MIGRATION_CACHE.put(attemptKey, detected);
                s.type = detected.type;
                s.typeLabel = detected.typeLabel;
                s.note = detected.note;
                s.canRun = detected.canRun;
                s.fileCount = detected.fileCount;
                s.totalBytes = detected.totalBytes;
                p.setProperty("type", s.type);
                p.setProperty("typeLabel", s.typeLabel);
                p.setProperty("note", s.note);
                p.setProperty("canRun", String.valueOf(s.canRun));
                p.setProperty("fileCount", String.valueOf(s.fileCount));
                p.setProperty("totalBytes", String.valueOf(s.totalBytes));
                p.setProperty("detectionVersion",
                        String.valueOf(DETECTION_VERSION));
                p.setProperty("phpRuntimeAvailable",
                        String.valueOf(phpRuntimeAvailable));
                p.setProperty("javaRuntimeAvailable",
                        String.valueOf(javaRuntimeAvailable));
                writeMeta(meta, p);
                return s;
            }
        }
        // Stats are cached in meta.properties at import/migration time.
        // Walking the whole site tree here made every UI refresh
        // (1x/second, main thread) recursively stat every file ->
        // scroll jank / freezes. Only compute (once) for legacy sites
        // whose meta has no stats, then persist.
        if (fc != null && tb != null) {
            s.fileCount = (int) parseLong(fc);
            s.totalBytes = parseLong(tb);
        } else {
            long[] stats = dirStats(s.filesDir);
            s.fileCount = (int) stats[0];
            s.totalBytes = stats[1];
            p.setProperty("fileCount", String.valueOf(s.fileCount));
            p.setProperty("totalBytes", String.valueOf(s.totalBytes));
            writeMeta(meta, p);
        }
        return s;
    }

    /** True when persisted type/note/canRun must be re-judged against
        the current app capabilities. */
    private boolean needsRedetection(Properties p, Site s) {
        if (parseLong(p.getProperty("detectionVersion", "0"))
                != DETECTION_VERSION) {
            return true;
        }
        String cap = p.getProperty("phpRuntimeAvailable");
        if (cap == null
                || Boolean.parseBoolean(cap) != phpRuntimeAvailable) {
            return true;
        }
        String jcap = p.getProperty("javaRuntimeAvailable");
        if (jcap == null
                || Boolean.parseBoolean(jcap) != javaRuntimeAvailable) {
            return true;
        }
        if ("JAVA".equals(s.type) && s.canRun != javaRuntimeAvailable) {
            return true;
        }
        // Belt and braces: even a current-stamped meta must not keep a
        // verdict that contradicts the runtime on this device, or old
        // pre-PHP-runtime wording.
        if ("PHP".equals(s.type) && s.canRun != phpRuntimeAvailable) {
            return true;
        }
        String note = s.note == null ? "" : s.note;
        return note.contains("还没有内置 PHP")
                || note.contains("没有内置 PHP 解释器")
                || note.contains("接入 PHP 运行时后就能")
                || note.contains("不能直接运行 Java 后端");
    }

    /** Persist meta.properties via temp file + rename when possible. */
    private static void writeMeta(File meta, Properties p) {
        File tmp = new File(meta.getParentFile(),
                meta.getName() + ".tmp-" + System.nanoTime());
        try (java.io.Writer w = new java.io.OutputStreamWriter(
                new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            p.store(w, "phone-server site");
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(meta)) {
            // Some filesystems refuse rename-over; fall back to copy.
            try {
                Files.copy(tmp.toPath(), meta.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
            } finally {
                tmp.delete();
            }
        }
    }

    /**
     * Import a zip stream as a new site, or redeploy into an existing site
     * when existingId is non-null (files/ replaced, data/ preserved).
     */
    public ImportResult importZip(InputStream zipIn, String displayName, String existingId)
            throws IOException {
        return importZip(zipIn, displayName, existingId,
                StandardCharsets.UTF_8);
    }

    public ImportResult importZip(InputStream zipIn, String displayName,
                                  String existingId,
                                  java.nio.charset.Charset charset)
            throws IOException {
        if (existingId != null && !isValidSiteId(existingId)) {
            throw new IOException("站点编号不合法，已取消导入。");
        }
        String id = existingId != null ? existingId
                : "site-" + java.util.UUID.randomUUID();
        File siteDir = new File(sitesRoot(), id);
        File tmpDir = new File(sitesRoot(), id + ".tmp-" + System.nanoTime());
        File tmpFiles = new File(tmpDir, "files");
        if (!tmpFiles.mkdirs()) throw new IOException("无法创建临时目录");

        ImportResult result = new ImportResult();
        try {
            unzipSafely(zipIn, tmpFiles, result.warnings, charset);
            // v2.6.0 anti-loss: a whole-site backup uploaded as source
            // would become a broken site and look like data loss.
            // Refuse it and point at the restore entry instead.
            if (isBackupTree(tmpFiles)) {
                throw new IOException("这是整站备份包，不是源码包，"
                        + "不要用「上传源码」打开它。恢复请点简易首页"
                        + "「备份 / 恢复」→「导入备份恢复」，选这个文件。"
                        + "原来的网站和数据都没有动。");
            }
            File root = detectRoot(tmpFiles);
            if (root != tmpFiles) {
                // Move detected root contents up into tmpFiles.
                File staging = new File(tmpDir, "staging");
                moveDir(root, staging);
                deleteRecursively(tmpFiles);
                moveDir(staging, tmpFiles);
            }
            Site detected = detectType(tmpFiles);
            if (detected.fileCount == 0) {
                throw new IOException("这个 zip 里没有找到网站文件，确认一下是不是传错文件了。");
            }

            // Commit: swap files/ via rename so a failed move cannot
            // destroy the previously working site. data/ is kept.
            if (!siteDir.exists()) siteDir.mkdirs();
            File filesDir = new File(siteDir, "files");
            File dataDir = new File(siteDir, "data");
            if (!dataDir.exists()) dataDir.mkdirs();
            File oldFiles = new File(siteDir, "files.old-" + System.nanoTime());
            boolean hadOld = filesDir.exists();
            if (hadOld && !filesDir.renameTo(oldFiles)) {
                throw new IOException("旧站点文件暂时移不开，导入已取消，旧站没动。");
            }
            try {
                moveDir(tmpFiles, filesDir);
            } catch (IOException e) {
                if (hadOld) oldFiles.renameTo(filesDir);
                throw e;
            }
            if (hadOld) deleteRecursively(oldFiles);

            String name = displayName != null && !displayName.trim().isEmpty()
                    ? stripZipExt(displayName.trim()) : id;
            if (existingId != null) {
                // Replacing source keeps the site's own name: the zip
                // file name (faka-app-ready.zip…) is not the site name,
                // and a renamed site looks like the old one vanished.
                Site old = loadSite(existingId);
                if (old != null) name = old.name;
                result.warnings.add("已保留原来的用户、订单、商品等数据"
                        + "（数据区没有动），只是换了网站文件。");
            }
            Properties p = new Properties();
            p.setProperty("name", name);
            p.setProperty("type", detected.type);
            p.setProperty("typeLabel", detected.typeLabel);
            p.setProperty("note", detected.note);
            p.setProperty("canRun", String.valueOf(detected.canRun));
            p.setProperty("detectionVersion", String.valueOf(DETECTION_VERSION));
            p.setProperty("phpRuntimeAvailable",
                    String.valueOf(phpRuntimeAvailable));
            p.setProperty("javaRuntimeAvailable",
                    String.valueOf(javaRuntimeAvailable));
            p.setProperty("fileCount", String.valueOf(detected.fileCount));
            p.setProperty("totalBytes", String.valueOf(detected.totalBytes));
            Site oldSite = existingId != null ? loadSite(existingId) : null;
            p.setProperty("createdAt", String.valueOf(
                    oldSite != null ? oldSite.createdAt : System.currentTimeMillis()));
            try (java.io.Writer w = new java.io.OutputStreamWriter(
                    new FileOutputStream(new File(siteDir, "meta.properties")),
                    StandardCharsets.UTF_8)) {
                p.store(w, "phone-server site");
            }
            result.site = loadSite(id);
            return result;
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    /** Create the built-in sample site so users can test without any source. */
    public Site createSampleSite() throws IOException {
        for (Site s : listSites()) {
            if ("示例站点".equals(s.name)) return s;
        }
        String id = "sample-" + java.util.UUID.randomUUID();
        File siteDir = new File(sitesRoot(), id);
        File filesDir = new File(siteDir, "files");
        File dataDir = new File(siteDir, "data");
        filesDir.mkdirs();
        dataDir.mkdirs();
        writeText(new File(filesDir, "index.html"), SAMPLE_INDEX);
        writeText(new File(filesDir, "style.css"), SAMPLE_CSS);
        writeText(new File(filesDir, "app.js"), SAMPLE_JS);
        File sub = new File(filesDir, "about");
        sub.mkdirs();
        writeText(new File(sub, "index.html"), SAMPLE_ABOUT);
        ensureSampleDatabase(dataDir);
        Properties p = new Properties();
        p.setProperty("name", "示例站点");
        p.setProperty("type", "STATIC");
        p.setProperty("typeLabel", "静态网站");
        p.setProperty("note", "这是内置示例，用来测试服务器能不能跑通。");
        p.setProperty("canRun", "true");
        p.setProperty("detectionVersion", String.valueOf(DETECTION_VERSION));
        p.setProperty("phpRuntimeAvailable", String.valueOf(phpRuntimeAvailable));
        p.setProperty("javaRuntimeAvailable", String.valueOf(javaRuntimeAvailable));
        long[] sampleStats = dirStats(filesDir);
        p.setProperty("fileCount", String.valueOf(sampleStats[0]));
        p.setProperty("totalBytes", String.valueOf(sampleStats[1]));
        p.setProperty("createdAt", String.valueOf(System.currentTimeMillis()));
        try (java.io.Writer w = new java.io.OutputStreamWriter(
                new FileOutputStream(new File(siteDir, "meta.properties")),
                StandardCharsets.UTF_8)) {
            p.store(w, "sample");
        }
        return loadSite(id);
    }


    public File siteDirOf(Site site) {
        return new File(sitesRoot(), site.id);
    }

    /** Write the bundled sample SQLite database into data/ if absent. */
    public static void ensureSampleDatabase(File dataDir) throws IOException {
        File db = new File(dataDir, "sample.db");
        if (db.isFile() && DbCore.isSqliteFile(db)) return;
        if (!dataDir.exists()) dataDir.mkdirs();
        byte[] bytes = java.util.Base64.getDecoder().decode(SAMPLE_DB_BASE64);
        try (OutputStream os = new FileOutputStream(db)) {
            os.write(bytes);
        }
    }

    /** Rename a site (updates meta.properties, keeps everything else). */
    public boolean renameSite(String id, String newName) {
        Site site = loadSite(id);
        if (site == null || newName == null || newName.trim().isEmpty()) return false;
        File meta = new File(new File(sitesRoot(), id), "meta.properties");
        Properties p = new Properties();
        try (java.io.Reader r = new java.io.InputStreamReader(
                new FileInputStream(meta), StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            return false;
        }
        p.setProperty("name", newName.trim());
        try (java.io.Writer w = new java.io.OutputStreamWriter(
                new FileOutputStream(meta), StandardCharsets.UTF_8)) {
            p.store(w, "phone-server site");
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Export a whole site (files + live data + config + manifest) as a
     * backup zip that restoreBackupZip can bring back. Keystore secrets
     * (env passwords, domain token, admin auto-login, V免签 key) are
     * deliberately NOT included; the note inside says so.
     */
    public void exportSiteZip(Site site, OutputStream out) throws IOException {
        exportSiteZip(site, out, new BackupCore.ExportOptions());
    }

    public void exportSiteZip(Site site, OutputStream out,
                              BackupCore.ExportOptions opt)
            throws IOException {
        File siteDir = siteDirOf(site);
        // v3.7.0: SHA-256 of every entry, written as the last
        // entry (checksums.sha256) and verified on restore.
        java.util.Map<String, String> sums =
                new java.util.LinkedHashMap<>();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            // v4.1.6 speed: level 1 (fast) instead of default 6;
            // already-compressed files are stored as-is in
            // addToZip. A whole shop packs in a fraction of the
            // old time for a slightly larger file.
            zos.setLevel(1);
            Properties manifest = BackupCore.buildManifest(
                    site.id, site.name, opt);
            zos.putNextEntry(new ZipEntry(BackupCore.MANIFEST));
            java.io.ByteArrayOutputStream mb =
                    new java.io.ByteArrayOutputStream();
            try (java.io.Writer w = new java.io.OutputStreamWriter(
                    mb, StandardCharsets.UTF_8)) {
                manifest.store(w, "phone-server backup manifest");
            }
            zos.write(mb.toByteArray());
            zos.closeEntry();
            sums.put(BackupCore.MANIFEST,
                    BackupCore.sha256Hex(mb.toByteArray()));
            addToZip(zos, new File(siteDir, "meta.properties"),
                    "meta.properties", sums, opt);
            File cfgFile = SiteConfig.configFile(siteDir);
            if (cfgFile.isFile()) {
                addToZip(zos, cfgFile, "site-config.properties",
                        sums, opt);
            } else {
                // Settings never saved yet: still ship the effective
                // defaults so a restore reproduces this site exactly.
                zos.putNextEntry(new ZipEntry("site-config.properties"));
                java.io.ByteArrayOutputStream cb =
                        new java.io.ByteArrayOutputStream();
                try (java.io.Writer w = new java.io.OutputStreamWriter(
                        cb, StandardCharsets.UTF_8)) {
                    SiteConfig.load(siteDir).toProperties().store(w,
                            "phone-server site config (never served)");
                }
                zos.write(cb.toByteArray());
                zos.closeEntry();
                sums.put("site-config.properties",
                        BackupCore.sha256Hex(cb.toByteArray()));
            }
            addDirToZip(zos, site.filesDir, "files", sums, opt);
            addDirToZip(zos, site.dataDir, "data", sums, opt);
            for (java.util.Map.Entry<String, File> e
                    : opt.extraFiles.entrySet()) {
                if (e.getValue() != null && e.getValue().isFile()) {
                    addToZip(zos, e.getValue(), e.getKey(), sums, opt);
                }
            }
            byte[] noteBytes = BackupCore.noteText(site.name, opt)
                    .getBytes(StandardCharsets.UTF_8);
            zos.putNextEntry(new ZipEntry(BackupCore.NOTE));
            zos.write(noteBytes);
            zos.closeEntry();
            sums.put(BackupCore.NOTE,
                    BackupCore.sha256Hex(noteBytes));
            zos.putNextEntry(new ZipEntry(BackupCore.CHECKSUMS));
            zos.write(BackupCore.checksumsText(sums)
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }

    /** True when an extracted tree is one of our whole-site backups. */
    static boolean isBackupTree(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        if (new File(dir, "meta.properties").isFile()
                && new File(dir, "files").isDirectory()
                && (new File(dir, BackupCore.MANIFEST).isFile()
                        || new File(dir, BackupCore.NOTE).isFile())) {
            return true;
        }
        File[] children = dir.listFiles();
        if (children != null && children.length == 1
                && children[0].isDirectory()) {
            return isBackupTree(children[0]);
        }
        return false;
    }

    // ---- auto snapshots (v2.6.0) -------------------------------------------
    // Snapshots live OUTSIDE sites/<id>/ (backups/<id>/), so deleting a
    // site does not delete its snapshots and it stays restorable.

    public File backupsRoot() {
        File f = BackupCore.snapshotsRoot(baseDir);
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public File snapshotDir(String siteId) {
        File f = BackupCore.snapshotDir(baseDir, siteId);
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public List<File> listSnapshots(String siteId) {
        return BackupCore.listSnapshots(snapshotDir(siteId));
    }

    public File latestSnapshot(String siteId) {
        return BackupCore.latestSnapshot(snapshotDir(siteId));
    }

    /** Snapshot groups whose site no longer exists (deleted sites). */
    public List<String> orphanSnapshotSiteIds() {
        List<String> out = new ArrayList<>();
        File[] dirs = backupsRoot().listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.isDirectory() || !isValidSiteId(d.getName())) continue;
            if (loadSite(d.getName()) == null
                    && !BackupCore.listSnapshots(d).isEmpty()) {
                out.add(d.getName());
            }
        }
        return out;
    }

    /**
     * Write one whole-site snapshot inside the app and prune to the
     * newest {@link BackupCore#KEEP_SNAPSHOTS}. Written to a temp name
     * first so a crash mid-write never leaves a half snapshot that
     * looks restorable.
     */
    public File createSnapshot(Site site, BackupCore.ExportOptions opt)
            throws IOException {
        File dir = snapshotDir(site.id);
        File dest = new File(dir, BackupCore.snapshotFileName(
                site.name, opt.createdAt));
        int n = 1;
        while (dest.exists()) {
            dest = new File(dir, BackupCore.snapshotFileName(
                    site.name, opt.createdAt + (n++)));
        }
        File tmp = new File(dir, dest.getName() + ".writing");
        try (OutputStream os = new FileOutputStream(tmp)) {
            exportSiteZip(site, os, opt);
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(dest)) {
            copyRecursively(tmp, dest);
            tmp.delete();
        }
        dest.setLastModified(opt.createdAt);
        BackupCore.pruneSnapshots(dir, BackupCore.KEEP_SNAPSHOTS);
        return dest;
    }

    private void addToZip(ZipOutputStream zos, File f,
                          String entryName,
                          java.util.Map<String, String> sums,
                          BackupCore.ExportOptions opt)
            throws IOException {
        BackupCore.Progress progress =
                opt == null ? null : opt.progress;
        if (!f.isFile()) return;
        // v4.1.6: images/zips/videos gain nothing from deflate;
        // storing them is the single biggest packing speedup.
        zos.setLevel(BackupCore.isAlreadyCompressed(entryName)
                ? 0 : 1);
        zos.putNextEntry(new ZipEntry(entryName));
        java.security.MessageDigest md = null;
        try {
            md = java.security.MessageDigest
                    .getInstance("SHA-256");
        } catch (Exception ignored) { }
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[262144];
            int n;
            while ((n = in.read(buf)) > 0) {
                BackupCore.checkCancelled(progress);
                zos.write(buf, 0, n);
                if (md != null) md.update(buf, 0, n);
                if (progress != null) {
                    opt.progressDoneBytes += n;
                    progress.onProgress("正在打包网站文件",
                            opt.progressDoneBytes,
                            opt.progressTotalBytes);
                }
            }
        }
        zos.closeEntry();
        if (sums != null && md != null) {
            sums.put(entryName, BackupCore.hex(md.digest()));
        }
    }

    private void addDirToZip(ZipOutputStream zos, File dir,
                             String prefix,
                             java.util.Map<String, String> sums,
                             BackupCore.ExportOptions opt)
            throws IOException {
        addDirToZip(zos, dir, prefix, 0, sums, opt);
    }

    private void addDirToZip(ZipOutputStream zos, File dir, String prefix,
                             int depth,
                             java.util.Map<String, String> sums,
                             BackupCore.ExportOptions opt)
            throws IOException {
        if (dir == null || depth > 40 || !dir.isDirectory()
                || Files.isSymbolicLink(dir.toPath())) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            // Never follow symlinks into a backup, and never pack PHP
            // sessions / uploads / temp / error logs.
            if (Files.isSymbolicLink(f.toPath())) continue;
            String entry = prefix + "/" + f.getName();
            // WAL sidecars, nested backups, PHP sessions/tmp/logs and
            // a leftover restore dump stay out (v2.6.0). Uploaded
            // images and collection QR codes in data/ DO go in.
            if (BackupCore.shouldExcludeFromBackup(entry)) continue;
            if (f.isDirectory()) {
                addDirToZip(zos, f, entry, depth + 1, sums, opt);
            } else {
                addToZip(zos, f, entry, sums, opt);
            }
        }
    }

    /** True when a zip looks like our own site backup (has files/ + meta). */
    public static boolean looksLikeBackup(java.util.Set<String> entryNames) {
        boolean meta = false, files = false;
        for (String n : entryNames) {
            if (n.equals("meta.properties")) meta = true;
            if (n.startsWith("files/")) files = true;
        }
        return meta && files;
    }

    /** Result of a whole-site restore. */
    public static final class RestoreResult {
        public Site site;
        public BackupCore.Preview preview;
        /** MariaDB dump extracted to data/restore-database.sql, or null.
            Caller imports it, then deletes the file. */
        public File mariaSqlFile;
        public List<String> warnings = new ArrayList<>();
    }

    /** Restore a backup zip as a NEW site (legacy entry point). */
    public ImportResult importBackupZip(InputStream zipIn, String displayName)
            throws IOException {
        File tmp = new File(sitesRoot(),
                "restore-" + System.nanoTime() + ".zip");
        try {
            try (OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                long total = 0;
                while ((n = zipIn.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_TOTAL_UNCOMPRESSED) {
                        throw new IOException("这个备份太大了，已取消恢复。");
                    }
                    os.write(buf, 0, n);
                }
            }
            RestoreResult r = restoreBackupZip(tmp, null);
            ImportResult out = new ImportResult();
            out.site = r.site;
            out.warnings.addAll(r.warnings);
            return out;
        } finally {
            tmp.delete();
        }
    }

    /**
     * Restore a backup zip atomically: validate first, extract to a
     * staging dir, then swap files/ + data/ + meta + config in one go
     * with rename-based rollback. targetSiteId null = new site;
     * otherwise the backup replaces that site in place (same id, so
     * saved settings keyed by site id keep working). The caller is
     * responsible for snapshotting the current site first and for
     * importing mariaSqlFile when present.
     */
    public RestoreResult restoreBackupZip(File backupZip, String targetSiteId)
            throws IOException {
        return restoreBackupZip(backupZip, targetSiteId, null);
    }

    /** v4.1.6: progress + cancel; size judged by free space. */
    public RestoreResult restoreBackupZip(File backupZip,
                                          String targetSiteId,
                                          BackupCore.Progress progress)
            throws IOException {
        return restoreBackupZip(backupZip, targetSiteId, progress,
                null);
    }

    /**
     * knownPreview: a preview the caller already verified for
     * this exact file (move-pack import validates every inner
     * backup first). Reusing it avoids hashing a big site two
     * extra times; extraction still enforces path/size safety.
     */
    public RestoreResult restoreBackupZip(File backupZip,
                                          String targetSiteId,
                                          BackupCore.Progress progress,
                                          BackupCore.Preview knownPreview)
            throws IOException {
        long usable = sitesRoot().getUsableSpace();
        // Staging extraction must fit in free space as-is; the
        // backup zip itself is deleted only after the swap.
        long cap = usable > 0
                ? Math.min(MAX_TOTAL_UNCOMPRESSED, usable)
                : MAX_TOTAL_UNCOMPRESSED;
        BackupCore.Preview preview = knownPreview != null
                ? knownPreview
                : BackupCore.inspect(backupZip, cap, progress);
        String shortfall = BackupCore.spaceShortfall(
                preview.totalBytes, usable);
        if (shortfall != null) throw new IOException(shortfall);
        if (targetSiteId != null && !isValidSiteId(targetSiteId)) {
            throw new IOException("站点编号不合法，已取消恢复，原网站没有动。");
        }
        String id = targetSiteId != null ? targetSiteId
                : "site-" + java.util.UUID.randomUUID();
        File siteDir = new File(sitesRoot(), id);
        File tmpDir = new File(sitesRoot(), id + ".restore-" + System.nanoTime());
        if (!tmpDir.mkdirs()) throw new IOException("无法创建临时目录");
        RestoreResult result = new RestoreResult();
        result.preview = preview;
        try {
            List<String> warnings = new ArrayList<>();
            try (InputStream in = new java.io.BufferedInputStream(
                    new FileInputStream(backupZip))) {
                unzipSafely(in, tmpDir, warnings,
                        StandardCharsets.UTF_8, progress,
                        preview.totalBytes);
            }
            result.warnings.addAll(warnings);
            File stagedFiles = new File(tmpDir, "files");
            File stagedMeta = new File(tmpDir, "meta.properties");
            if (!stagedFiles.isDirectory() || !stagedMeta.isFile()) {
                throw new IOException("这个 zip 不是手机服务器的整站备份，"
                        + "已取消恢复，原网站没有动。");
            }
            if (stagedMeta.length() > 256 * 1024) {
                throw new IOException("备份里的站点信息文件异常大，"
                        + "已取消恢复，原网站没有动。");
            }
            File stagedData = new File(tmpDir, "data");
            if (!stagedData.isDirectory()) stagedData.mkdirs();
            // MariaDB dump rides along in data/ until the caller has
            // imported it; it is never served from there.
            File mariaSql = new File(tmpDir, BackupCore.MARIA_SQL_ENTRY);
            if (mariaSql.isFile()) {
                copyRecursively(mariaSql,
                        new File(stagedData, "restore-database.sql"));
            }
            File stagedConfig = new File(tmpDir, "site-config.properties");
            boolean hasConfig = stagedConfig.isFile()
                    && stagedConfig.length() <= 64 * 1024;

            Site before = targetSiteId != null ? loadSite(targetSiteId) : null;
            if (!siteDir.exists()) siteDir.mkdirs();
            String stamp = ".old-" + System.nanoTime();
            File oldFiles = new File(siteDir, "files" + stamp);
            File oldData = new File(siteDir, "data" + stamp);
            File oldMeta = new File(siteDir, "meta.properties" + stamp);
            File oldConfig = new File(siteDir,
                    "site-config.properties" + stamp);
            File liveFiles = new File(siteDir, "files");
            File liveData = new File(siteDir, "data");
            File liveMeta = new File(siteDir, "meta.properties");
            File liveConfig = SiteConfig.configFile(siteDir);
            boolean hadFiles = liveFiles.exists();
            boolean hadData = liveData.exists();
            boolean hadMeta = liveMeta.exists();
            boolean hadConfig = liveConfig.exists();
            // Move current state aside; any failure here leaves the
            // live site untouched.
            if (hadFiles && !liveFiles.renameTo(oldFiles)) {
                throw new IOException("原网站文件暂时移不开，"
                        + "恢复已取消，原网站没有动。");
            }
            if (hadData && !liveData.renameTo(oldData)) {
                if (hadFiles) oldFiles.renameTo(liveFiles);
                throw new IOException("原网站数据暂时移不开，"
                        + "恢复已取消，原网站没有动。");
            }
            if (hadMeta) liveMeta.renameTo(oldMeta);
            if (hadConfig) liveConfig.renameTo(oldConfig);
            try {
                moveDir(stagedFiles, liveFiles);
                moveDir(stagedData, liveData);
                copyRecursively(stagedMeta, liveMeta);
                if (hasConfig) copyRecursively(stagedConfig, liveConfig);
            } catch (IOException e) {
                // Roll back to the pre-restore site.
                deleteRecursively(liveFiles);
                deleteRecursively(liveData);
                liveMeta.delete();
                liveConfig.delete();
                if (hadFiles) oldFiles.renameTo(liveFiles);
                if (hadData) oldData.renameTo(liveData);
                if (hadMeta) oldMeta.renameTo(liveMeta);
                if (hadConfig) oldConfig.renameTo(liveConfig);
                throw new IOException("恢复中途失败，已回到恢复前的样子："
                        + e.getMessage());
            }
            deleteRecursively(oldFiles);
            deleteRecursively(oldData);
            oldMeta.delete();
            oldConfig.delete();

            // Stats in a backup can lie; recompute from restored files.
            // Keep the target site's original createdAt when replacing.
            try {
                Properties rp = new Properties();
                try (java.io.Reader r = new java.io.InputStreamReader(
                        new FileInputStream(liveMeta),
                        StandardCharsets.UTF_8)) {
                    rp.load(r);
                }
                long[] st = dirStats(liveFiles);
                rp.setProperty("fileCount", String.valueOf(st[0]));
                rp.setProperty("totalBytes", String.valueOf(st[1]));
                if (before != null && before.createdAt > 0) {
                    rp.setProperty("createdAt",
                            String.valueOf(before.createdAt));
                }
                try (java.io.Writer w = new java.io.OutputStreamWriter(
                        new FileOutputStream(liveMeta),
                        StandardCharsets.UTF_8)) {
                    rp.store(w, "phone-server site");
                }
            } catch (IOException ignored) { }
            result.site = loadSite(id);
            if (result.site == null) {
                throw new IOException("备份恢复失败：站点信息读不出来。");
            }
            File restoredSql = new File(result.site.dataDir,
                    "restore-database.sql");
            if (restoredSql.isFile()) result.mariaSqlFile = restoredSql;
            result.warnings.add("已从备份恢复。APP 里加密保存的密码和密钥"
                    + "没有打进备份，需要重新填写一次。");
            return result;
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    public boolean deleteSite(String id) {
        if (!isValidSiteId(id)) return false;
        return deleteRecursively(new File(sitesRoot(), id));
    }

    /** Flat file listing (relative paths) for display, capped. */
    public List<String> listFiles(Site site, int cap) {
        List<String> out = new ArrayList<>();
        collectFiles(site.filesDir, site.filesDir, out, cap, 0);
        return out;
    }

    private void collectFiles(File root, File dir, List<String> out,
                              int cap, int depth) {
        if (out.size() >= cap || dir == null || depth > 40) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            if (out.size() >= cap) return;
            String rel = root.toPath().relativize(f.toPath()).toString();
            if (Files.isSymbolicLink(f.toPath())) {
                out.add(rel + "  (链接)");
            } else if (f.isDirectory()) {
                out.add(rel + "/");
                collectFiles(root, f, out, cap, depth + 1);
            } else {
                out.add(rel + "  (" + HttpServerCore.humanSize(f.length()) + ")");
            }
        }
    }

    // ---- zip handling ----------------------------------------------------

    private void unzipSafely(InputStream zipIn, File destDir,
                             List<String> warnings,
                             java.nio.charset.Charset charset)
            throws IOException {
        unzipSafely(zipIn, destDir, warnings, charset, null, 0);
    }

    private void unzipSafely(InputStream zipIn, File destDir,
                             List<String> warnings,
                             java.nio.charset.Charset charset,
                             BackupCore.Progress progress,
                             long totalHint)
            throws IOException {
        String destPath = destDir.getCanonicalPath();
        long total = 0;
        int entries = 0;
        byte[] buf = new byte[262144];
        java.util.Set<String> seen = new java.util.HashSet<>();
        try (ZipInputStream zis = new ZipInputStream(
                new BufferedInputStream(zipIn), charset)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw new IOException("zip 里文件太多了（超过 " + MAX_ENTRIES
                            + " 个），已停止导入，怕手机存不下。");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("__MACOSX/") || name.endsWith("/.DS_Store")
                        || name.equals(".DS_Store")) {
                    continue;
                }
                if (name.startsWith("/")
                        || name.matches("^[A-Za-z]:.*")) {
                    warnings.add("跳过可疑路径：" + name);
                    continue;
                }
                if (!seen.add(name)) {
                    warnings.add("zip 里有重名文件，后面的覆盖了前面的：" + name);
                }
                long usableNow = destDir.getUsableSpace();
                if (usableNow > 0
                        && usableNow < 20L * 1024 * 1024) {
                    throw new IOException("手机剩余空间不足 20MB，"
                            + "导入已停止，先清理一下存储再试，"
                            + "现在的数据没有动。");
                }
                if (entry.getSize() > 0 && usableNow > 0
                        && entry.getSize() > usableNow) {
                    throw new IOException("手机剩余空间不够："
                            + "下一个文件约 "
                            + HttpServerCore.humanSize(entry.getSize())
                            + "，只剩 "
                            + HttpServerCore.humanSize(usableNow)
                            + "，还差约 " + HttpServerCore.humanSize(
                                    entry.getSize() - usableNow)
                            + "。先清理存储再试，现在的数据没有动。");
                }
                File outFile = new File(destDir, name);
                String outPath = outFile.getCanonicalPath();
                if (!outPath.equals(destPath)
                        && !outPath.startsWith(destPath + File.separator)) {
                    warnings.add("跳过越界路径（防路径穿越）：" + name);
                    continue;
                }
                if (entry.isDirectory() || name.endsWith("/")) {
                    outFile.mkdirs();
                    continue;
                }
                File parent = outFile.getParentFile();
                if (parent != null) parent.mkdirs();
                long fileBytes = 0;
                try (OutputStream os = new FileOutputStream(outFile)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        BackupCore.checkCancelled(progress);
                        fileBytes += n;
                        total += n;
                        if (fileBytes > MAX_SINGLE_FILE) {
                            throw new IOException("zip 里有个文件太大了（超过 "
                                    + HttpServerCore.humanSize(MAX_SINGLE_FILE)
                                    + "）：" + name + "，已停止导入。");
                        }
                        if (total > MAX_TOTAL_UNCOMPRESSED) {
                            throw new IOException("zip 解压后太大了（超过 "
                                    + HttpServerCore.humanSize(MAX_TOTAL_UNCOMPRESSED)
                                    + "），已停止导入，怕手机存不下。");
                        }
                        os.write(buf, 0, n);
                        if (progress != null) {
                            progress.onProgress("正在恢复网站文件",
                                    total, totalHint);
                        }
                    }
                }
                // Zip-bomb heuristic: extreme compression ratio on a big file.
                long compressed = entry.getCompressedSize();
                if (compressed > 0 && fileBytes > 10L * 1024 * 1024
                        && fileBytes / Math.max(1, compressed) > 200) {
                    warnings.add("文件压缩比异常高，请确认来源可信：" + name);
                }
            }
        }
        if (entries == 0) {
            throw new IOException("这个文件不是有效的 zip，或者里面是空的。");
        }
    }

    /** If the zip wraps everything in ONE folder, use that folder as
        root. Only unwrap when the single folder is the sole content:
        picking a subfolder among siblings would silently discard the
        rest of the site. */
    private File detectRoot(File dir) {
        File cur = dir;
        for (int depth = 0; depth < 5; depth++) {
            if (hasIndex(cur)) return cur;
            File[] children = cur.listFiles();
            if (children == null) return cur;
            List<File> visible = new ArrayList<>();
            for (File c : children) {
                visible.add(c);
            }
            if (visible.size() == 1 && visible.get(0).isDirectory()
                    && !Files.isSymbolicLink(visible.get(0).toPath())) {
                cur = visible.get(0);
            } else {
                return cur;
            }
        }
        return cur;
    }

    private boolean hasIndex(File dir) {
        return new File(dir, "index.html").isFile()
                || new File(dir, "index.htm").isFile()
                || new File(dir, "index.php").isFile();
    }

    // ---- type detection --------------------------------------------------

    public Site detectType(File root) {
        Site s = new Site();
        long[] stats = dirStats(root);
        s.fileCount = (int) stats[0];
        s.totalBytes = stats[1];

        boolean indexHtml = new File(root, "index.html").isFile()
                || new File(root, "index.htm").isFile();
        boolean indexPhp = new File(root, "index.php").isFile();
        int phpCount = countByExt(root, ".php", 3);
        boolean packageJson = new File(root, "package.json").isFile();
        boolean python = new File(root, "requirements.txt").isFile()
                || new File(root, "manage.py").isFile()
                || new File(root, "app.py").isFile()
                || new File(root, "main.py").isFile();
        boolean java = new File(root, "pom.xml").isFile()
                || new File(root, "build.gradle").isFile()
                || new File(root, "build.gradle.kts").isFile()
                || hasRunnableJar(root);
        boolean go = new File(root, "go.mod").isFile();
        boolean hasEnv = new File(root, ".env").isFile();

        if (indexPhp || phpCount > 0 && !indexHtml) {
            s.type = "PHP";
            s.typeLabel = "PHP 网站";
            s.canRun = phpRuntimeAvailable;
            s.note = phpRuntimeAvailable
                    ? "检测到 PHP 源码。APP 已内置 PHP " + PhpCgiCore.PHP_VERSION
                            + " 运行时，点「现在启动」就能直接访问，表单、登录、Session、"
                            + "文件上传、SQLite 都能用。如果站点依赖 MySQL，需要外部 MySQL 服务器，"
                            + "在「数据库」页填好连接配置即可。"
                    : "检测到 PHP 源码，但这台手机的处理器架构不支持 APP 内置的 "
                            + "PHP 运行组件（只支持 64 位 ARM），PHP 页面在这台手机上"
                            + "运行不了；静态图片、CSS、JS 文件可以正常访问。"
                            + "换一台 64 位 ARM 手机，或把站点部署到电脑/云服务器即可运行。";
        } else if (packageJson && !indexHtml) {
            s.type = "NODE";
            s.typeLabel = "Node.js 项目";
            s.canRun = false;
            s.note = "检测到 Node.js 项目（package.json）。当前版本还没有内置 Node 运行时，"
                    + "后端暂时跑不起来；如果项目里有打包好的静态文件，可以把 dist/build 目录单独打包上传。"
                    + "后续版本会评估接入 Node 运行时。";
        } else if (python && !indexHtml) {
            s.type = "PYTHON";
            s.typeLabel = "Python 项目";
            s.canRun = false;
            s.note = "检测到 Python 项目。当前版本还没有内置 Python 运行时，后端暂时跑不起来；"
                    + "静态文件可以正常访问。后续版本会评估接入 Python 运行时。";
        } else if (java && !indexHtml) {
            s.type = "JAVA";
            s.typeLabel = "Java 项目";
            s.canRun = javaRuntimeAvailable;
            s.note = javaRuntimeAvailable
                    ? "检测到 Java 项目。APP 已内置 OpenJDK 17 和 Maven，"
                            + "点启动后会自动构建、配好数据库和缓存，"
                            + "再把网址给你。第一次构建要下载依赖，"
                            + "可能几分钟到几十分钟，请保持联网插电。"
                    : "检测到 Java 项目，但这台手机的处理器架构不支持"
                            + " APP 内置的 Java 运行组件（只支持 64 位 ARM），"
                            + "Java 后端在这台手机上运行不了。";
        } else if (go && !indexHtml) {
            s.type = "GO";
            s.typeLabel = "Go 项目";
            s.canRun = false;
            s.note = "检测到 Go 项目。当前版本不能直接运行 Go 后端；"
                    + "如果有打包好的静态页面，可以单独上传静态部分。";
        } else if (indexHtml) {
            s.type = "STATIC";
            s.typeLabel = phpCount > 0 ? "静态网站（带少量 PHP 文件）" : "静态网站";
            s.canRun = phpCount == 0 || phpRuntimeAvailable;
            s.note = phpCount == 0
                    ? "静态网站，上传后启动服务器就能直接访问。"
                    : phpRuntimeAvailable
                            ? "首页是静态页面，可以直接运行；里面的 PHP 文件也能执行（内置 PHP 运行时）。"
                            : "首页是静态页面，可以直接运行；但里面的 PHP 文件在这台手机上"
                                    + "运行不了，因为内置 PHP 组件只支持 64 位 ARM 架构。";
        } else {
            s.type = "UNKNOWN";
            s.typeLabel = "未识别类型";
            s.canRun = false;
            s.note = "没有找到 index.html / index.php 首页。服务器可以启动并提供文件访问，"
                    + "但打开首页可能会提示没有首页文件。检查一下 zip 里是不是少了首页，"
                    + "或者源码是不是套了好几层文件夹。";
        }
        if (hasEnv) {
            s.note += " 另外检测到 .env 配置文件，它默认不会对外提供，请妥善保管里面的密钥。";
        }
        return s;
    }

    private boolean hasRunnableJar(File root) {
        File[] files = root.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT)
                    .endsWith(".jar")) return true;
        }
        return false;
    }

    private int countByExt(File dir, String ext, int depth) {
        if (depth < 0 || dir == null) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int count = 0;
        for (File f : files) {
            if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
                if (!f.getName().startsWith(".")) count += countByExt(f, ext, depth - 1);
            } else if (f.getName().toLowerCase(Locale.ROOT).endsWith(ext)) {
                count++;
            }
        }
        return count;
    }

    // ---- file helpers ----------------------------------------------------

    public static long[] dirStats(File dir) {
        long[] stats = new long[2];
        dirStatsInto(dir, stats, 0);
        return stats;
    }

    private static void dirStatsInto(File dir, long[] stats, int depth) {
        if (dir == null || depth > 40 || !dir.exists()
                || Files.isSymbolicLink(dir.toPath())) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (Files.isSymbolicLink(f.toPath())) {
                stats[0]++;
            } else if (f.isDirectory()) {
                dirStatsInto(f, stats, depth + 1);
            } else {
                stats[0]++;
                stats[1] += f.length();
            }
        }
    }

    /** Delete a tree WITHOUT following symlinks: a link inside a site
        (PHP can create them) must never delete its target outside. */
    public static boolean deleteRecursively(File f) {
        return deleteRecursively(f, 0);
    }

    private static boolean deleteRecursively(File f, int depth) {
        if (f == null || depth > 60) return true;
        if (Files.isSymbolicLink(f.toPath())) return f.delete();
        if (!f.exists()) return true;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c, depth + 1);
            }
        }
        return f.delete();
    }

    private void moveDir(File from, File to) throws IOException {
        if (to.exists()) deleteRecursively(to);
        File parent = to.getParentFile();
        if (parent != null) parent.mkdirs();
        try {
            Files.move(from.toPath(), to.toPath());
        } catch (IOException e) {
            copyRecursively(from, to);
            deleteRecursively(from);
        }
    }

    private void copyRecursively(File from, File to) throws IOException {
        if (Files.isSymbolicLink(from.toPath())) return;
        if (from.isDirectory()) {
            to.mkdirs();
            File[] children = from.listFiles();
            if (children != null) {
                for (File c : children) copyRecursively(c, new File(to, c.getName()));
            }
        } else {
            File parent = to.getParentFile();
            if (parent != null) parent.mkdirs();
            try (InputStream in = new FileInputStream(from);
                 OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        }
    }

    private static void writeText(File f, String text) throws IOException {
        try (OutputStream os = new FileOutputStream(f)) {
            os.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s); } catch (Exception e) { return 0; }
    }

    private static String stripZipExt(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) return name.substring(0, name.length() - 4);
        return name;
    }

    /** Bundled sample SQLite DB (users/messages/settings), 5KB. */
    private static final String SAMPLE_DB_BASE64 = ""
            + "U1FMaXRlIGZvcm1hdCAzAAQAAQEAQCAgAAAAAwAAAAUAAAAAAAAAAAAAAAQAAAAEAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAADAC52iQ0DFAAEAo0AA5QDHAKNAuMAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABUAwYXHR0BfXRhYmxlc2V0dGluZ3Nz"
            + "ZXR0aW5ncwRDUkVBVEUgVEFCTEUgc2V0dGluZ3MgKGtleSBURVhUIFBSSU1BUlkgS0VZLCB2YWx1ZSBURVhUKS8EBhdDHQEAaW5k"
            + "ZXhzcWxpdGVfYXV0b2luZGV4X3NldHRpbmdzXzFzZXR0aW5ncwUAAAAIAAAAAHYCBxcdHQGBP3RhYmxlbWVzc2FnZXNtZXNzYWdl"
            + "cwNDUkVBVEUgVEFCTEUgbWVzc2FnZXMgKGlkIElOVEVHRVIgUFJJTUFSWSBLRVksIHRpdGxlIFRFWFQsIGNvbnRlbnQgVEVYVCwg"
            + "Y3JlYXRlZF9hdCBURVhUKWoBBxcXFwGBM3RhYmxldXNlcnN1c2VycwJDUkVBVEUgVEFCTEUgdXNlcnMgKGlkIElOVEVHRVIgUFJJ"
            + "TUFSWSBLRVksIG5hbWUgVEVYVCwgcGhvbmUgVEVYVCwgY3JlYXRlZF9hdCBURVhUKQ0AAAADA5oAA94DvAOaAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAwUA"
            + "GSMh546L5LqUMTM4MDAwMDAwMDMyMDI2LTEyLTI0IAIFABkjIeadjuWbmzEzODAwMDAwMDAyMjAyNi0xMi0yNCABBQAZIyHlvKDk"
            + "uIkxMzgwMDAwMDAwMTIwMjYtMTItMjQNAAAAAgMfAAOJAx8AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAaAIG"
            + "ABmBMSHmj5DnpLrkuIrkvKDmupDnoIEgemlwIOWQju+8jOermeeCuemHjOeahCBTUUxpdGUg5pWw5o2u5bqT5Lmf5Lya6Ieq5Yqo"
            + "5Ye6546w5Zyo6L+Z6YeM44CCMjAyNi0xMi0yNHUBBgAlgT8h5qyi6L+O5L2/55So6L+Z5piv56S65L6L5pWw5o2u5bqT77yM5L2g"
            + "5Y+v5Lul5ZyoIEFQUCDnmoTmlbDmja7lupPpobXph4zmn6XnnIvlkozkv67mlLnov5nkupvmlbDmja7jgIIyMDI2LTEyLTI0DQAA"
            + "AAID1QAD5gPVAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAADwIDGxd2ZXJzaW9uMS4yLjAYAQMfJXNpdGVfbmFtZeekuuS+i+ermeeCuQoAAAACA+cAA/MD5wAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAsDGwF2"
            + "ZXJzaW9uAgwDHwlzaXRlX25hbWU=";

    private static final String SAMPLE_INDEX =
            "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>手机服务器示例站点</title><link rel=\"stylesheet\" href=\"style.css\"></head>"
            + "<body><div class=\"box\"><h1>🎉 服务器跑通了！</h1>"
            + "<p>你现在看到的这个页面，是从一台安卓手机上发出来的。</p>"
            + "<p id=\"time\">正在读取时间…</p>"
            + "<p><a href=\"about/\">看看子页面 →</a></p>"
            + "<p class=\"tip\">把你的网站源码打包成 zip，在 APP 里点「上传源码 zip」，"
            + "就能把你自己的网站也这样跑起来。</p></div>"
            + "<script src=\"app.js\"></script></body></html>";

    private static final String SAMPLE_CSS =
            "body{font-family:sans-serif;margin:0;background:linear-gradient(135deg,#e8f5e9,#e3f2fd);"
            + "min-height:100vh;display:flex;align-items:center;justify-content:center}"
            + ".box{background:#fff;border-radius:20px;padding:36px;max-width:560px;margin:20px;"
            + "box-shadow:0 8px 32px rgba(0,0,0,.12);text-align:center}"
            + "h1{color:#2e7d32}p{line-height:1.8;color:#444}.tip{background:#f1f8e9;"
            + "border-radius:12px;padding:14px}a{color:#1565c0;font-weight:bold}";

    private static final String SAMPLE_JS =
            "document.getElementById('time').textContent='当前时间：'+new Date().toLocaleString('zh-CN');";

    private static final String SAMPLE_ABOUT =
            "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>子页面 - 手机服务器示例</title><link rel=\"stylesheet\" href=\"../style.css\"></head>"
            + "<body><div class=\"box\"><h1>这是子页面</h1>"
            + "<p>说明目录和子页面访问都正常。</p><p><a href=\"../\">← 回首页</a></p></div></body></html>";
}
