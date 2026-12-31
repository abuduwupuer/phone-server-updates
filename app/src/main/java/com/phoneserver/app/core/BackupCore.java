package com.phoneserver.app.core;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Whole-site backup format helpers (v2.6.0), pure Java so the desktop
 * tests cover the exact code that ships.
 *
 * Backup zip layout:
 *   backup-manifest.properties  site name / date / table row counts
 *   meta.properties             site identity (name/type)
 *   site-config.properties      per-site settings (no passwords)
 *   files/…                     site files (incl. uploaded images)
 *   data/…                      live data dir (SQLite db, QR codes…)
 *   database/mariadb.sql        MariaDB dump, when the site uses it
 *   phone-server-backup.txt     plain-language note
 *   checksums.sha256            v3.7.0 SHA-256 of every other
 *                               entry; verified before restore
 *
 * Secrets that live in the Android Keystore (env passwords, domain
 * token, admin auto-login password, V免签 key, MariaDB root password)
 * are never written into a backup. The site database itself is inside,
 * so a backup file must be guarded like a password.
 */
public final class BackupCore {

    private BackupCore() { }

    public static final String MANIFEST = "backup-manifest.properties";
    public static final String NOTE = "phone-server-backup.txt";
    public static final String MARIA_SQL_ENTRY = "database/mariadb.sql";
    /** v3.7.0 per-entry SHA-256 list, written last on export. */
    public static final String CHECKSUMS = "checksums.sha256";
    public static final int FORMAT_VERSION = 1;
    public static final int KEEP_SNAPSHOTS = 5;
    public static final long DAILY_MS = 24L * 60 * 60 * 1000;

    /**
     * v4.1.6 real progress for long pack/import work: stage text +
     * bytes done/total (total <= 0 = not known yet). Implementations
     * must be cheap and thread-safe; called off the UI thread.
     * isCancelled lets the user stop a big pack/import; core code
     * checks it between chunks and aborts with a plain message,
     * leaving existing data untouched.
     */
    public interface Progress {
        void onProgress(String stage, long doneBytes, long totalBytes);
        default boolean isCancelled() { return false; }
    }

    public static final Progress NO_PROGRESS = (stage, done, total) -> { };

    public static void checkCancelled(Progress p) throws IOException {
        if (p != null && p.isCancelled()) {
            throw new IOException("已取消，现在的数据没有动。"
                    + "想继续的话重新点一次就行。");
        }
    }

    /** 0..100, or -1 when the total is not known yet. */
    public static int progressPercent(long done, long total) {
        if (total <= 0) return -1;
        if (done <= 0) return 0;
        if (done >= total) return 100;
        return (int) (done * 100L / total);
    }

    /**
     * Plain-language shortfall when usable space cannot hold
     * neededBytes (plus a safety margin), else null. v4.1.6:
     * import size is judged against the phone's real free space,
     * not a small fixed cap.
     */
    public static String spaceShortfall(long neededBytes,
                                        long usableBytes) {
        if (neededBytes <= 0 || usableBytes <= 0) return null;
        long margin = Math.min(512L * 1024 * 1024,
                Math.max(64L * 1024 * 1024, neededBytes / 10));
        long need = neededBytes + margin;
        if (usableBytes >= need) return null;
        return "手机剩余空间不够：这次大约需要 "
                + HttpServerCore.humanSize(need) + "，现在只剩 "
                + HttpServerCore.humanSize(usableBytes) + "，还差约 "
                + HttpServerCore.humanSize(need - usableBytes)
                + "。先删掉不用的大文件/视频再试，现在的数据没有动。";
    }

    /** File types that are already compressed: storing them as-is
     *  packs much faster and barely changes the size (v4.1.6). */
    public static boolean isAlreadyCompressed(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        if (dot < 0) return false;
        switch (n.substring(dot + 1)) {
            case "zip": case "jar": case "apk": case "gz":
            case "tgz": case "bz2": case "xz": case "7z":
            case "rar": case "jpg": case "jpeg": case "png":
            case "gif": case "webp": case "mp4": case "mov":
            case "mkv": case "mp3": case "ogg": case "m4a":
            case "woff": case "woff2": case "psmove":
                return true;
            default:
                return false;
        }
    }

    /** Everything the export side knows that the core cannot see. */
    public static final class ExportOptions {
        public long createdAt = System.currentTimeMillis();
        public String appVersion = "";
        /** sqlite / mariadb / sqlite+mariadb / none */
        public String dbType = "none";
        public String dbName = "";
        public Map<String, Long> tableCounts = new LinkedHashMap<>();
        /** Extra zip entries backed by files (e.g. MariaDB dump). */
        public Map<String, File> extraFiles = new LinkedHashMap<>();
        /** Why this backup was made: export / auto / before-delete… */
        public String reason = "export";
        /** v4.1.6 optional real progress + cancel for big sites. */
        public Progress progress;
        /** Estimated uncompressed bytes to pack (0 = unknown);
            progressDoneBytes accumulates as files are written. */
        public long progressTotalBytes;
        public long progressDoneBytes;
    }

    /** What a backup zip contains, for the restore preview. */
    public static final class Preview {
        public String siteName = "";
        public long createdAt = 0;
        public String appVersion = "";
        public String dbType = "";
        public String dbName = "";
        public Map<String, Long> tableCounts = new LinkedHashMap<>();
        public boolean hasMariaSql;
        public List<String> sqliteEntries = new ArrayList<>();
        public int fileEntries;
        public long totalBytes;
        public boolean legacy; // pre-v2.6 backup without a manifest
        /** v3.7.0: checksums.sha256 present and every entry
            matched it. False for older backups (no checksum
            list) - restore still allowed, preview says so. */
        public boolean checksumVerified;
        public int checksumEntries;
    }

    /** SHA-256 hex of a byte block (export side). */
    public static String sha256Hex(byte[] data) {
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            return hex(md.digest(data == null ? new byte[0] : data));
        } catch (Exception e) {
            return "";
        }
    }

    static String hex(byte[] raw) {
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    /** checksums.sha256 body: "<sha256>  <entry>" per line. */
    public static String checksumsText(Map<String, String> sums) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 手机服务器整站备份校验和（SHA-256）\n");
        sb.append("# 恢复时 APP 会逐个文件核对，对不上就拒绝恢复。\n");
        java.util.List<String> names =
                new java.util.ArrayList<>(sums.keySet());
        java.util.Collections.sort(names);
        for (String name : names) {
            sb.append(sums.get(name)).append("  ")
                    .append(name).append('\n');
        }
        return sb.toString();
    }

    /** Parse checksums.sha256; junk lines skipped. */
    public static Map<String, String> parseChecksums(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int sp = t.indexOf(' ');
            if (sp <= 0) continue;
            String hash = t.substring(0, sp).trim()
                    .toLowerCase(Locale.ROOT);
            String name = t.substring(sp).trim()
                    .replace('\\', '/');
            if (hash.matches("[0-9a-f]{64}") && !name.isEmpty()) {
                out.put(name, hash);
            }
        }
        return out;
    }

    // ---- naming -----------------------------------------------------------

    public static String safeFileNamePart(String name) {
        String s = name == null ? "" : name.trim();
        s = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "-")
                .replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || s.equals(".") || s.equals("..")) s = "我的网站";
        if (s.length() > 40) s = s.substring(0, 40).trim();
        return s;
    }

    /** Export file name carries the site name and the date. */
    public static String exportFileName(String siteName, long when) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT)
                .format(new Date(when));
        return safeFileNamePart(siteName) + "-整站备份-" + ts + ".zip";
    }

    public static String snapshotFileName(String siteName, long when) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
                .format(new Date(when));
        return ts + "-" + safeFileNamePart(siteName) + ".zip";
    }

    public static String formatWhen(long when) {
        if (when <= 0) return "时间不详";
        return new SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA)
                .format(new Date(when));
    }

    public static String formatWhenShort(long when) {
        if (when <= 0) return "时间不详";
        return new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA)
                .format(new Date(when));
    }

    /**
     * v6.6.3 audit fix #9: backup overview must report the real
     * snapshots on disk, not a generic explanation. snapshots is
     * newest-first as returned by listSnapshots; missing/deleted
     * entries are ignored so the count and latest time never claim
     * a backup that is not there.
     */
    public static String backupOverviewText(String siteName,
                                            List<File> snapshots) {
        String name = siteName == null || siteName.trim().isEmpty()
                ? "当前网站" : siteName.trim();
        List<File> real = new ArrayList<>();
        if (snapshots != null) {
            for (File f : snapshots) {
                if (f != null && f.isFile()) real.add(f);
            }
        }
        if (real.isEmpty()) {
            return "当前网站「" + name + "」还没有自动备份。"
                    + "启动网站后每天会自动留一份（保留最近 "
                    + KEEP_SNAPSHOTS + " 份）；重要数据先点下面"
                    + "去「网站」手动导出存好。";
        }
        File latest = real.get(0);
        return "当前网站「" + name + "」\n最近自动备份："
                + formatWhen(latest.lastModified())
                + "（" + HttpServerCore.humanSize(latest.length())
                + "）\nAPP 内共 " + real.size() + " 份，保留最近 "
                + KEEP_SNAPSHOTS + " 份；导出一份存到「下载」"
                + "或发给自己更保险。";
    }

    // ---- manifest -----------------------------------------------------------

    public static Properties buildManifest(String siteId, String siteName,
                                           ExportOptions opt) {
        Properties p = new Properties();
        p.setProperty("format", String.valueOf(FORMAT_VERSION));
        p.setProperty("siteId", siteId == null ? "" : siteId);
        p.setProperty("siteName", siteName == null ? "" : siteName);
        p.setProperty("createdAt", String.valueOf(opt.createdAt));
        p.setProperty("appVersion", opt.appVersion == null ? "" : opt.appVersion);
        p.setProperty("dbType", opt.dbType == null ? "none" : opt.dbType);
        p.setProperty("dbName", opt.dbName == null ? "" : opt.dbName);
        p.setProperty("reason", opt.reason == null ? "" : opt.reason);
        int i = 0;
        for (Map.Entry<String, Long> e : opt.tableCounts.entrySet()) {
            p.setProperty("table." + i + ".name", e.getKey());
            p.setProperty("table." + i + ".rows",
                    String.valueOf(e.getValue() == null ? -1 : e.getValue()));
            i++;
        }
        p.setProperty("tableCount", String.valueOf(i));
        return p;
    }

    public static String noteText(String siteName, ExportOptions opt) {
        return "手机服务器整站备份：" + siteName + "\n"
                + "备份时间：" + formatWhen(opt.createdAt) + "\n"
                + "恢复方法：打开手机服务器 APP，简易工作台点「备份 / 恢复」，"
                + "再点「导入备份恢复」，选这个 zip。\n"
                + "里面有：网站文件、上传的图片、活数据库"
                + ("none".equals(opt.dbType) ? "" : "（" + opt.dbType + "）")
                + "、站点设置。\n"
                + "里面没有：APP 里加密保存的密码和密钥（数据库连接密码、"
                + "固定网址的密钥、后台自动登录密码），"
                + "恢复后需要重新填一次。\n"
                + "备份里带每个文件的 SHA-256 校验和（checksums.sha256），"
                + "恢复时会自动逐个核对，损坏或被改过的备份会被拒绝。\n"
                + "注意：备份里有网站的全部数据（用户、订单、商品），"
                + "请像保管密码一样保管，不要随便发给别人。\n";
    }

    // ---- inspection / validation -------------------------------------------

    /** Entry names that must never be extracted from a backup. */
    public static boolean isUnsafeEntry(String name) {
        if (name == null || name.isEmpty()) return true;
        String n = name.replace('\\', '/');
        if (n.startsWith("/") || n.startsWith("../") || n.contains("/../")
                || n.endsWith("/..") || n.equals("..")) return true;
        if (n.length() >= 2 && Character.isLetter(n.charAt(0))
                && n.charAt(1) == ':') return true;
        return false;
    }

    /**
     * Validate a backup zip and read its preview. Throws with a
     * plain-language message when the file is not one of our backups;
     * nothing is extracted here.
     */
    public static Preview inspect(File zip) throws IOException {
        return inspect(zip, SiteStore.MAX_TOTAL_UNCOMPRESSED,
                NO_PROGRESS);
    }

    /**
     * v4.1.6: maxTotalBytes is judged against real free space by
     * the caller (hard ceiling SiteStore.MAX_TOTAL_UNCOMPRESSED);
     * progress reports the checksum-verification bytes.
     */
    public static Preview inspect(File zip, long maxTotalBytes,
                                  Progress progress)
            throws IOException {
        if (progress == null) progress = NO_PROGRESS;
        if (zip == null || !zip.isFile() || zip.length() == 0) {
            throw new IOException("这个备份文件读不到，可能已经损坏。"
                    + "换一个备份文件再试，原网站没有动。");
        }
        Preview pv = new Preview();
        boolean hasMeta = false, hasFiles = false;
        Properties manifest = null;
        Properties meta = null;
        Map<String, String> actualSums = new LinkedHashMap<>();
        String checksumsBody = null;
        try (ZipFile zf = new ZipFile(zip, StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            int entries = 0;
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                entries++;
                if (entries > SiteStore.MAX_ENTRIES) {
                    throw new IOException("这个备份里文件太多了，"
                            + "不像手机服务器的备份，已取消，原网站没有动。");
                }
                String name = e.getName().replace('\\', '/');
                if (isUnsafeEntry(name)) {
                    throw new IOException("这个备份里有不安全的文件路径（"
                            + name + "），已拒绝恢复，原网站没有动。");
                }
                if (e.isDirectory()) continue;
                pv.fileEntries++;
                // v4.1.6: do NOT hash here. Hashing every entry
                // even when the backup carries no checksum list
                // doubled import time on big sites. Entries are
                // hashed in a second pass only when a
                // checksums.sha256 is actually present.
                if (e.getSize() > 0) pv.totalBytes += e.getSize();
                if (pv.totalBytes > maxTotalBytes) {
                    throw new IOException("这个备份解开后太大了（约 "
                            + HttpServerCore.humanSize(pv.totalBytes)
                            + "），手机剩余空间装不下，"
                            + "已取消恢复，原网站没有动。"
                            + "先清理存储再试。");
                }
                if (name.equals("meta.properties")) {
                    hasMeta = true;
                    meta = readProperties(zf, e);
                } else if (name.equals(MANIFEST)) {
                    manifest = readProperties(zf, e);
                } else if (name.startsWith("files/")) {
                    hasFiles = true;
                    if (DbCore.isDatabaseFileName(name)) {
                        pv.sqliteEntries.add(name);
                    }
                } else if (name.startsWith("data/")) {
                    if (DbCore.isDatabaseFileName(name)) {
                        pv.sqliteEntries.add(name);
                    }
                } else if (name.equals(MARIA_SQL_ENTRY)) {
                    pv.hasMariaSql = true;
                } else if (name.equals(CHECKSUMS)) {
                    if (e.getSize() > 4 * 1024 * 1024) {
                        throw new IOException("备份里的校验和文件异常大，"
                                + "已取消恢复，原网站没有动。");
                    }
                    try (InputStream in = zf.getInputStream(e)) {
                        checksumsBody = new String(readAll(in),
                                StandardCharsets.UTF_8);
                    }
                }
            }
        } catch (java.util.zip.ZipException ze) {
            throw new IOException("这个文件不是完好的 zip 备份，"
                    + "可能下载时损坏了。换一个备份文件再试，原网站没有动。");
        }
        // v3.7.0 restore gate: when the backup carries a
        // checksum list, every listed file must match and no
        // unlisted file may ride along. A mismatch means the
        // zip was damaged or tampered with in transit - refuse
        // before extraction, original site untouched. Older
        // backups without the list still restore (preview
        // flags checksumVerified=false so the UI can say the
        // integrity could not be checked).
        if (checksumsBody != null) {
            // Second pass: hash every entry (streaming) and
            // compare with the list before anything is extracted.
            try (ZipFile zf = new ZipFile(zip,
                    StandardCharsets.UTF_8)) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                long hashed = 0;
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (e.isDirectory()) continue;
                    String name = e.getName().replace('\\', '/');
                    if (name.equals(CHECKSUMS)) continue;
                    checkCancelled(progress);
                    actualSums.put(name, hashEntry(zf, e));
                    if (e.getSize() > 0) hashed += e.getSize();
                    progress.onProgress("正在校验备份完整性",
                            hashed, pv.totalBytes);
                }
            } catch (java.util.zip.ZipException ze) {
                throw new IOException("这个文件不是完好的 zip 备份，"
                        + "可能下载时损坏了。换一个备份文件再试，"
                        + "原网站没有动。");
            }
            Map<String, String> expected =
                    parseChecksums(checksumsBody);
            if (expected.isEmpty()) {
                throw new IOException("这个备份的校验和文件是空的，"
                        + "不像完好的整站备份，已拒绝恢复，"
                        + "原网站没有动。");
            }
            for (Map.Entry<String, String> en
                    : expected.entrySet()) {
                String actual = actualSums.get(en.getKey());
                if (actual == null) {
                    throw new IOException("备份里少了文件「"
                            + en.getKey() + "」，校验没通过，"
                            + "已拒绝恢复，原网站没有动。"
                            + "换一个完好的备份再试。");
                }
                if (!actual.equals(en.getValue())) {
                    throw new IOException("备份文件「" + en.getKey()
                            + "」校验对不上（可能下载时损坏或被改过），"
                            + "已拒绝恢复，原网站没有动。"
                            + "换一个完好的备份再试。");
                }
            }
            for (String name : actualSums.keySet()) {
                if (!expected.containsKey(name)) {
                    throw new IOException("备份里多出未登记的文件「"
                            + name + "」，校验没通过，"
                            + "已拒绝恢复，原网站没有动。");
                }
            }
            pv.checksumVerified = true;
            pv.checksumEntries = expected.size();
        }
        if (!hasMeta || !hasFiles) {
            throw new IOException("这个 zip 不是手机服务器的整站备份"
                    + "（里面没有网站文件）。如果你选的是源码包，"
                    + "请回工作台点「上传源码 zip」；恢复备份要选"
                    + "「某某-整站备份-日期.zip」这样的文件。原网站没有动。");
        }
        if (manifest != null) {
            pv.siteName = manifest.getProperty("siteName", "");
            pv.createdAt = parseLong(manifest.getProperty("createdAt", "0"));
            pv.appVersion = manifest.getProperty("appVersion", "");
            pv.dbType = manifest.getProperty("dbType", "");
            pv.dbName = manifest.getProperty("dbName", "");
            int n = (int) parseLong(manifest.getProperty("tableCount", "0"));
            for (int i = 0; i < n && i < 500; i++) {
                String t = manifest.getProperty("table." + i + ".name", "");
                if (!t.isEmpty()) {
                    pv.tableCounts.put(t, parseLong(
                            manifest.getProperty("table." + i + ".rows", "-1")));
                }
            }
        } else {
            pv.legacy = true;
            pv.createdAt = zip.lastModified();
        }
        if (pv.siteName.isEmpty() && meta != null) {
            pv.siteName = meta.getProperty("name", "");
        }
        if (pv.siteName.isEmpty()) pv.siteName = "未命名网站";
        if (pv.dbType.isEmpty()) {
            pv.dbType = pv.hasMariaSql ? "mariadb"
                    : !pv.sqliteEntries.isEmpty() ? "sqlite" : "none";
        }
        return pv;
    }

    private static String hashEntry(ZipFile zf, ZipEntry e)
            throws IOException {
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            try (InputStream in = zf.getInputStream(e)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            return hex(md.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IOException("这台手机不支持 SHA-256 校验。");
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static Properties readProperties(ZipFile zf, ZipEntry e)
            throws IOException {
        if (e.getSize() > 256 * 1024) {
            throw new IOException("备份里的说明文件异常大，"
                    + "已取消恢复，原网站没有动。");
        }
        Properties p = new Properties();
        try (InputStream in = zf.getInputStream(e)) {
            p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }

    static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    // ---- what stays out of a backup -----------------------------------------

    /**
     * Entries excluded from every export: WAL sidecars (checkpointed
     * into the main db file first), nested backups (would recurse and
     * bloat), PHP sessions/tmp/logs, and a leftover restore dump.
     */
    public static boolean shouldExcludeFromBackup(String entry) {
        String n = entry.replace('\\', '/');
        String lower = n.toLowerCase(Locale.ROOT);
        if (lower.endsWith("-wal") || lower.endsWith("-shm")
                || lower.endsWith("-journal")) return true;
        if (n.equals("data/db-backups") || n.startsWith("data/db-backups/")
                || n.equals("data/backups") || n.startsWith("data/backups/")
                || n.equals("data/restore-database.sql")) return true;
        if (n.equals("data/php/sessions") || n.startsWith("data/php/sessions/")
                || n.equals("data/php/uploads")
                || n.startsWith("data/php/uploads/")
                || n.equals("data/php/tmp") || n.startsWith("data/php/tmp/")
                || n.equals("data/php/php-error.log")
                || n.equals("data/php/php-error.log.1")) return true;
        return lower.endsWith("/.ds_store") || lower.equals(".ds_store");
    }

    // ---- auto snapshots -------------------------------------------------------

    public static File snapshotsRoot(File baseDir) {
        return new File(baseDir, "backups");
    }

    public static File snapshotDir(File baseDir, String siteId) {
        return new File(snapshotsRoot(baseDir),
                SiteStore.isValidSiteId(siteId) ? siteId : "unknown");
    }

    /** Newest first. Snapshot names start with a timestamp, so name
        order is time order even when mtimes tie. */
    public static List<File> listSnapshots(File dir) {
        List<File> out = new ArrayList<>();
        File[] files = dir == null ? null : dir.listFiles(
                (d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".zip"));
        if (files != null) {
            Arrays.sort(files, Comparator.comparing(File::getName).reversed()
                    .thenComparing(Comparator.comparingLong(
                            File::lastModified).reversed()));
            out.addAll(Arrays.asList(files));
        }
        return out;
    }

    public static File latestSnapshot(File dir) {
        List<File> all = listSnapshots(dir);
        return all.isEmpty() ? null : all.get(0);
    }

    public static void pruneSnapshots(File dir, int keep) {
        List<File> all = listSnapshots(dir);
        for (int i = Math.max(1, keep); i < all.size(); i++) {
            try { all.get(i).delete(); } catch (Exception ignored) { }
        }
    }

    /** Daily auto-backup is due when there is none or it is a day old. */
    public static boolean snapshotDue(File latest, long now) {
        return snapshotDue(latest, now, DAILY_MS);
    }
    /** v6.7.0 audit #16: due by the configured interval
     *  (intervalMs<=0 = auto-backup off, never due). */
    public static boolean snapshotDue(File latest, long now,
                                      long intervalMs) {
        if (intervalMs <= 0) return false;
        return latest == null || !latest.isFile()
                || now - latest.lastModified() >= intervalMs;
    }

    // ---- SQL text helpers (database export / import) -------------------------

    public static String sqlLiteral(Object value) {
        if (value == null) return "NULL";
        if (value instanceof byte[]) {
            StringBuilder sb = new StringBuilder("X'");
            for (byte b : (byte[]) value) {
                sb.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
            }
            return sb.append('\'').toString();
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) return "NULL";
            return String.valueOf(d);
        }
        if (value instanceof Number) return String.valueOf(value);
        return "'" + String.valueOf(value).replace("'", "''") + "'";
    }

    /**
     * Build a restorable SQLite dump. schemaSql holds CREATE statements
     * in dependency order; rows maps table name to row values.
     */
    public static String buildSqliteDump(String dbName,
                                         List<String> schemaSql,
                                         Map<String, List<Object[]>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("-- 手机服务器数据库导出（SQLite）：").append(dbName)
                .append('\n');
        sb.append("-- 恢复方法：APP「看数据库 → 导入数据」选这个文件，")
                .append("导入前会自动备份当前数据库。\n");
        sb.append("PRAGMA foreign_keys=OFF;\nBEGIN TRANSACTION;\n");
        for (String sql : schemaSql) {
            String s = sql.trim();
            if (!s.isEmpty()) sb.append(s).append(";\n");
        }
        for (Map.Entry<String, List<Object[]>> e : rows.entrySet()) {
            for (Object[] row : e.getValue()) {
                sb.append("INSERT INTO ").append(DbCore.quoteIdent(e.getKey()))
                        .append(" VALUES(");
                for (int i = 0; i < row.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(sqlLiteral(row[i]));
                }
                sb.append(");\n");
            }
        }
        sb.append("COMMIT;\nPRAGMA foreign_keys=ON;\n");
        return sb.toString();
    }

    /**
     * Split a SQL script into statements, respecting quoted strings,
     * quoted identifiers and comments. Line/block comments are dropped.
     */
    public static List<String> splitSqlStatements(String script) {
        List<String> out = new ArrayList<>();
        if (script == null) return out;
        StringBuilder cur = new StringBuilder();
        int i = 0, n = script.length();
        while (i < n) {
            char c = script.charAt(i);
            char next = i + 1 < n ? script.charAt(i + 1) : '\0';
            if (c == '-' && next == '-') {
                while (i < n && script.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && next == '*') {
                int end = script.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                cur.append(' ');
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                char quote = c;
                cur.append(c);
                i++;
                while (i < n) {
                    char d = script.charAt(i);
                    cur.append(d);
                    i++;
                    if (d == quote) {
                        if (i < n && script.charAt(i) == quote) {
                            cur.append(quote);
                            i++;
                        } else {
                            break;
                        }
                    }
                }
                continue;
            }
            if (c == ';') {
                String s = cur.toString().trim();
                if (!s.isEmpty()) out.add(s);
                cur.setLength(0);
                i++;
                continue;
            }
            cur.append(c);
            i++;
        }
        String s = cur.toString().trim();
        if (!s.isEmpty()) out.add(s);
        return out;
    }

    /** Statements a database import may run; anything else is refused
        before a single row changes. */
    public static boolean isImportableStatement(String stmt) {
        String s = stmt.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("create table") || s.startsWith("create index")
                || s.startsWith("create unique index")
                || s.startsWith("create view")
                || s.startsWith("create trigger")
                || s.startsWith("insert into") || s.startsWith("insert or ")
                || s.startsWith("replace into")
                || s.startsWith("drop table if exists")
                || s.startsWith("drop view if exists")
                || s.startsWith("drop trigger if exists")
                || s.startsWith("drop index if exists")
                || s.startsWith("delete from")
                || s.startsWith("pragma foreign_keys")
                || s.equals("begin transaction") || s.equals("begin")
                || s.equals("commit") || s.equals("end");
    }

    /** Rough row counts from a MariaDB/MySQL dump, for previews of
        backups that carry no manifest counts. */
    public static Map<String, Long> parseMariaDumpCounts(String sql) {
        Map<String, Long> counts = new LinkedHashMap<>();
        if (sql == null) return counts;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?is)INSERT\\s+INTO\\s+`([^`]+)`[^;]*?VALUES\\s*(.*?);")
                .matcher(sql);
        while (m.find()) {
            String table = m.group(1);
            String values = m.group(2);
            long rows = 1;
            boolean inStr = false;
            for (int i = 0; i + 2 < values.length(); i++) {
                char c = values.charAt(i);
                if (c == '\'' && values.charAt(i + 1) != '\'') inStr = !inStr;
                if (!inStr && c == ')' && values.charAt(i + 1) == ','
                        && values.charAt(i + 2) == '(') rows++;
            }
            counts.merge(table, rows, Long::sum);
        }
        return counts;
    }

    /** Highlight 商品/用户/订单 counts first in preview text. */
    public static List<Map.Entry<String, Long>> sortedCounts(
            Map<String, Long> counts) {
        List<Map.Entry<String, Long>> list =
                new ArrayList<>(counts.entrySet());
        list.sort((a, b) -> {
            int ra = countRank(a.getKey()), rb = countRank(b.getKey());
            if (ra != rb) return Integer.compare(ra, rb);
            return a.getKey().compareToIgnoreCase(b.getKey());
        });
        return list;
    }

    private static int countRank(String table) {
        String t = table.toLowerCase(Locale.ROOT);
        if (t.contains("product") || t.contains("goods")) return 0;
        if (t.contains("user") || t.contains("member")) return 1;
        if (t.contains("order")) return 2;
        if (t.contains("card") || t.contains("kami")) return 3;
        return 4;
    }
}
