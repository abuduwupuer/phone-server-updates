package com.phoneserver.app.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 换手机搬家包, rewritten from scratch in v4.2.2.
 *
 * One file carries the whole phone: every site backup, all
 * preferences and every secret (domain token, auto-login,
 * database passwords). No payment/collection data is carried
 * (v6.0.0 pure-server build); entries from older packs are
 * ignored on import. With a move password the whole file is
 * AES-256-GCM encrypted (PBKDF2-HmacSHA256); without one it is a
 * plain zip and the caller must warn that secrets are readable.
 *
 * Everything streams through a 256 KB buffer, so pack size is
 * bounded by free storage, never by memory. Every entry carries
 * a SHA-256 in SHA256SUMS and import verifies the complete pack
 * before the caller restores anything.
 *
 * New layout (format 4):
 *   phone-move/manifest.properties
 *   phone-move/settings.properties
 *   phone-move/secrets.properties
 *   phone-move/README.txt
 *   sites/&lt;siteId&gt;.sitepack
 *   SHA256SUMS
 * Packs written by older versions (format 1-3, PSMOVE1 header)
 * still import through the same reader.
 */
public final class PhoneMoveCore {

    private PhoneMoveCore() { }

    public static final int FORMAT = 4;
    public static final long MAX_UNCOMPRESSED = 8L * 1024 * 1024 * 1024;
    public static final String MANIFEST = "phone-move/manifest.properties";
    public static final String SETTINGS = "phone-move/settings.properties";
    public static final String SECRETS = "phone-move/secrets.properties";
    public static final String README = "phone-move/README.txt";
    public static final String SUMS = "SHA256SUMS";

    private static final byte[] MAGIC_V2 =
            "PSMOVE2\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] MAGIC_V1 =
            "PSMOVE1\n".getBytes(StandardCharsets.UTF_8);
    private static final int SALT = 16;
    private static final int IV = 12;
    private static final int ITER_V2 = 210_000;
    private static final int ITER_V1 = 120_000;
    private static final int BUFFER = 262144;
    private static final long MAX_PROPS = 8L * 1024 * 1024;
    private static final long MAX_SUMS = 4L * 1024 * 1024;

    public static final class SiteItem {
        public String id = "";
        public String name = "";
        public File backup;
    }

    public static final class Bundle {
        public final List<SiteItem> sites = new ArrayList<>();
        public Properties settings = new Properties();
        public Properties secrets = new Properties();
        public String appVersion = "";
        public long createdAt;
    }

    public static final class Contents {
        public int format;
        public boolean legacy;
        public boolean encrypted;
        public long createdAt;
        public String appVersion = "";
        public final List<String> siteIds = new ArrayList<>();
        public final List<String> siteNames = new ArrayList<>();
        public Properties settings = new Properties();
        public Properties secrets = new Properties();
        public boolean hasSecrets;
        public long totalBytes;
        public boolean checksumVerified;

        public String siteEntry(String siteId) {
            return legacy ? "sites/" + siteId + ".zip"
                    : "sites/" + siteId + ".sitepack";
        }
    }

    public static String fileName(long when, boolean encrypted) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT)
                .format(new Date(when));
        return "手机服务器-换手机搬家包-" + ts
                + (encrypted ? ".psmove" : ".zip");
    }

    public static boolean isEncrypted(File f) throws IOException {
        byte[] head = readHead(f);
        return same(head, MAGIC_V2) || same(head, MAGIC_V1);
    }

    // ---- writing ---------------------------------------------------

    public static void write(OutputStream out, Bundle bundle,
                             String password,
                             BackupCore.Progress progress)
            throws Exception {
        if (bundle == null || bundle.sites.isEmpty()) {
            throw new IOException("没有可搬的网站。");
        }
        boolean encrypted = password != null && !password.isEmpty();
        if (!encrypted) {
            writeZip(out, bundle, false, progress);
            out.flush();
            return;
        }
        File tmp = File.createTempFile("phone-move-", ".zip");
        try {
            try (OutputStream fos = new FileOutputStream(tmp)) {
                writeZip(fos, bundle, true, progress);
            }
            try (InputStream in = new FileInputStream(tmp)) {
                encrypt(in, out, password, progress, tmp.length());
            }
            out.flush();
        } finally {
            tmp.delete();
        }
    }

    private static void writeZip(OutputStream out, Bundle b,
                                 boolean encrypted,
                                 BackupCore.Progress progress)
            throws Exception {
        long total = 0;
        for (SiteItem s : b.sites) total += s.backup.length();
        long[] done = {0};
        Map<String, String> sums = new LinkedHashMap<>();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            Properties manifest = new Properties();
            manifest.setProperty("format", String.valueOf(FORMAT));
            manifest.setProperty("createdAt",
                    String.valueOf(b.createdAt));
            manifest.setProperty("appVersion",
                    b.appVersion == null ? "" : b.appVersion);
            manifest.setProperty("siteCount",
                    String.valueOf(b.sites.size()));
            manifest.setProperty("secretCount", String.valueOf(
                    b.secrets == null ? 0 : b.secrets.size()));
            for (int i = 0; i < b.sites.size(); i++) {
                manifest.setProperty("site." + i + ".id",
                        b.sites.get(i).id);
                manifest.setProperty("site." + i + ".name",
                        b.sites.get(i).name);
            }
            zos.setLevel(6);
            sums.put(MANIFEST, putProps(zos, MANIFEST, manifest));
            sums.put(SETTINGS, putProps(zos, SETTINGS,
                    b.settings == null ? new Properties() : b.settings));
            if (b.secrets != null && !b.secrets.isEmpty()) {
                sums.put(SECRETS, putProps(zos, SECRETS, b.secrets));
            }
            byte[] readme = readme(b.sites.size(), b.createdAt,
                    encrypted,
                    b.secrets != null && !b.secrets.isEmpty())
                    .getBytes(StandardCharsets.UTF_8);
            sums.put(README, putBytes(zos, README, readme));
            // Already-compressed payloads are stored, not squeezed
            // again: faster packing, same size.
            zos.setLevel(0);
            for (SiteItem s : b.sites) {
                String entry = "sites/" + s.id + ".sitepack";
                sums.put(entry, putFile(zos, entry, s.backup,
                        progress, "正在打包网站", done, total));
            }
            zos.setLevel(6);
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : sums.entrySet()) {
                sb.append(e.getValue()).append("  ")
                        .append(e.getKey()).append('\n');
            }
            putBytes(zos, SUMS,
                    sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (progress != null) {
            progress.onProgress("打包完成", total, total);
        }
    }

    // ---- reading ---------------------------------------------------

    /** Decrypt/copy the pack into a plain temp zip. */
    public static File openToZip(File pack, String password, File dest,
                                 BackupCore.Progress progress)
            throws Exception {
        if (pack == null || !pack.isFile() || pack.length() == 0) {
            throw new IOException("这个搬家包读不到，可能已经损坏。"
                    + "换一个文件再试，现在的数据没有动。");
        }
        try (InputStream in = new FileInputStream(pack)) {
            byte[] head = new byte[MAGIC_V2.length];
            int got = fill(in, head);
            boolean v2 = got == head.length && same(head, MAGIC_V2);
            boolean v1 = got == head.length && same(head, MAGIC_V1);
            try (OutputStream os = new FileOutputStream(dest)) {
                if (!v2 && !v1) {
                    os.write(head, 0, got);
                    long[] done = {got};
                    pump(in, os, null, progress, "正在读取搬家包",
                            done, pack.length());
                } else {
                    if (password == null || password.isEmpty()) {
                        throw new IOException("这个搬家包设了密码，"
                                + "先输入搬家密码再导入。");
                    }
                    decrypt(in, os, password,
                            v2 ? ITER_V2 : ITER_V1, progress,
                            pack.length());
                }
            } catch (IOException e) {
                dest.delete();
                throw e;
            }
        }
        return dest;
    }

    /** Validate the whole pack and read its contents. */
    public static Contents inspect(File zip, boolean encrypted,
                                   long maxTotalBytes,
                                   BackupCore.Progress progress)
            throws IOException {
        Contents c = new Contents();
        c.encrypted = encrypted;
        Properties manifest = null;
        String sumsBody = null;
        String sumsEntry = null;
        Set<String> names = new LinkedHashSet<>();
        try (ZipFile zf = new ZipFile(zip, StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            int count = 0;
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (++count > SiteStore.MAX_ENTRIES) {
                    throw bad("这个搬家包里文件太多了，不像手机服务器"
                            + "的搬家包，已取消。");
                }
                String name = e.getName().replace('\\', '/');
                if (BackupCore.isUnsafeEntry(name)) {
                    throw bad("这个搬家包里有不安全的文件路径，"
                            + "已拒绝导入。");
                }
                if (e.isDirectory()) continue;
                if (!names.add(name)) {
                    throw bad("这个搬家包里有重复文件，已拒绝导入。");
                }
                if (e.getSize() > 0) c.totalBytes += e.getSize();
                if (c.totalBytes > maxTotalBytes) {
                    throw bad("这个搬家包解开后太大了（约 "
                            + HttpServerCore.humanSize(c.totalBytes)
                            + "），手机剩余空间装不下，已取消导入。"
                            + "先清理存储再试。");
                }
                switch (name) {
                    case MANIFEST:
                    case "move-manifest.properties":
                        manifest = readProps(zf, e);
                        c.legacy = name.startsWith("move-");
                        break;
                    case SETTINGS:
                    case "settings.properties":
                        c.settings = readProps(zf, e);
                        break;
                    case SECRETS:
                    case "secrets.properties":
                        c.secrets = readProps(zf, e);
                        c.hasSecrets = !c.secrets.isEmpty();
                        break;
                    case SUMS:
                    case "checksums.sha256":
                        if (e.getSize() > MAX_SUMS) {
                            throw bad("搬家包里的校验文件异常大，"
                                    + "已取消导入。");
                        }
                        sumsEntry = name;
                        sumsBody = new String(readSmall(zf, e),
                                StandardCharsets.UTF_8);
                        break;
                    default:
                        // Legacy payment entries in old packs
                        // are ignored (checksum still verified).
                        break;
                }
            }
            if (manifest == null) {
                throw bad(notMovePackText(names));
            }
            c.format = (int) parseLong(
                    manifest.getProperty("format", "1"));
            if (c.format > FORMAT) {
                throw bad("这个搬家包是更新版 APP 打的，先把手机"
                        + "服务器更新到最新版再导入。");
            }
            c.createdAt = parseLong(
                    manifest.getProperty("createdAt", "0"));
            c.appVersion = manifest.getProperty("appVersion", "");
            int n = (int) parseLong(
                    manifest.getProperty("siteCount", "0"));
            if (n <= 0 || n > 200) {
                throw bad("这个搬家包里没有网站，已取消导入。");
            }
            for (int i = 0; i < n; i++) {
                String id = manifest.getProperty(
                        "site." + i + ".id", "");
                if (id.isEmpty()
                        || !names.contains(c.siteEntry(id))) {
                    throw bad("搬家包里有网站文件缺失，可能打包时"
                            + "损坏了，已取消导入。");
                }
                c.siteIds.add(id);
                c.siteNames.add(manifest.getProperty(
                        "site." + i + ".name", id));
            }
        } catch (java.util.zip.ZipException ze) {
            throw bad("这个文件不是完好的搬家包，可能发送时损坏了。"
                    + "重新打包再发一次。");
        }
        if (sumsBody != null) {
            verifySums(zip, sumsEntry, sumsBody, c, progress);
            c.checksumVerified = true;
        }
        return c;
    }

    private static void verifySums(File zip, String sumsEntry,
                                   String body, Contents c,
                                   BackupCore.Progress progress)
            throws IOException {
        // Legacy packs (format 2/3, v4.1.6-v4.2.1) wrote
        // checksums.sha256 via BackupCore.checksumsText, which
        // starts with two "# ..." comment lines. v4.2.2 parsed
        // those comments as file entries, so every legacy pack
        // failed with "少了文件" and could not import at all.
        // Skip comments and anything that is not a 64-hex hash,
        // exactly like BackupCore.parseChecksums.
        Map<String, String> expected = new LinkedHashMap<>();
        for (String line : body.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int sp = t.indexOf(' ');
            if (sp <= 0) continue;
            String hash = t.substring(0, sp).trim();
            if (!hash.matches("[0-9a-fA-F]{64}")) continue;
            String name = t.substring(sp).trim()
                    .replace('\\', '/');
            if (name.startsWith("*")) name = name.substring(1);
            if (!name.isEmpty()) expected.put(name, hash);
        }
        if (expected.isEmpty()) {
            throw bad("这个搬家包的校验文件是空的，已拒绝导入。");
        }
        long hashed = 0;
        Set<String> seen = new LinkedHashSet<>();
        try (ZipFile zf = new ZipFile(zip, StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName().replace('\\', '/');
                if (name.equals(sumsEntry)) continue;
                BackupCore.checkCancelled(progress);
                String want = expected.get(name);
                if (want == null) {
                    throw bad("搬家包里多出未登记的文件「" + name
                            + "」，校验没通过，已拒绝导入。");
                }
                MessageDigest md = sha256();
                try (InputStream in = zf.getInputStream(e)) {
                    pump(in, null, md, null, "", new long[1], 0);
                }
                if (!hex(md.digest()).equalsIgnoreCase(want)) {
                    throw bad("搬家包里的文件「" + name
                            + "」校验对不上（可能发送时损坏或被改"
                            + "过），已拒绝导入。重新打包再发一次。");
                }
                seen.add(name);
                if (e.getSize() > 0) hashed += e.getSize();
                if (progress != null) {
                    progress.onProgress("正在校验搬家包", hashed,
                            c.totalBytes);
                }
            }
        } catch (java.util.zip.ZipException ze) {
            throw bad("这个文件不是完好的搬家包，可能发送时损坏了。"
                    + "重新打包再发一次。");
        }
        if (seen.size() != expected.size()) {
            StringBuilder missing = new StringBuilder();
            for (String name : expected.keySet()) {
                if (!seen.contains(name)) {
                    if (missing.length() > 0) missing.append("、");
                    missing.append("「").append(name).append("」");
                    if (missing.length() > 200) break;
                }
            }
            throw bad("搬家包里少了文件" + missing
                    + "，校验没通过，已拒绝导入。"
                    + "重新打包再发一次。");
        }
    }

    public static void extractSite(File zip, Contents c, String siteId,
                                   File dest,
                                   BackupCore.Progress progress,
                                   long[] done, long total)
            throws IOException {
        try (ZipFile zf = new ZipFile(zip, StandardCharsets.UTF_8)) {
            ZipEntry e = zf.getEntry(c.siteEntry(siteId));
            if (e == null) {
                throw bad("搬家包里找不到这个网站，已取消。");
            }
            try (InputStream in = zf.getInputStream(e);
                 OutputStream os = new FileOutputStream(dest)) {
                pump(in, os, null, progress, "正在取出网站备份",
                        done, total);
            }
        }
    }

    /** Extract files under a prefix (flat) into dir. */
    public static int extractFolder(File zip, String prefix, File dir)
            throws IOException {
        int written = 0;
        try (ZipFile zf = new ZipFile(zip, StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName().replace('\\', '/');
                if (e.isDirectory() || !name.startsWith(prefix)) {
                    continue;
                }
                String base = name.substring(prefix.length());
                if (base.isEmpty() || base.contains("/")
                        || base.contains("..")) continue;
                if (!dir.exists()) dir.mkdirs();
                try (InputStream in = zf.getInputStream(e);
                     OutputStream os = new FileOutputStream(
                             new File(dir, base))) {
                    pump(in, os, null, null, "", new long[1], 0);
                }
                written++;
            }
        }
        return written;
    }

    // ---- sniffing: what did the user actually pick? -------------

    public static final String KIND_MOVE_ENCRYPTED = "move-encrypted";
    public static final String KIND_MOVE_ZIP = "move-zip";
    public static final String KIND_SITE_BACKUP = "site-backup";
    public static final String KIND_ZIP = "zip";
    public static final String KIND_NOT_ZIP = "not-zip";

    /** Plain-language name for a sniffed kind. */
    public static String kindText(String kind) {
        switch (kind == null ? "" : kind) {
            case KIND_MOVE_ENCRYPTED:
                return "设了密码的换手机搬家包";
            case KIND_MOVE_ZIP:
                return "换手机搬家包（zip）";
            case KIND_SITE_BACKUP:
                return "单个网站的整站备份";
            case KIND_ZIP:
                return "普通 zip 压缩包";
            default:
                return "不是 zip 的文件";
        }
    }

    /** Where a picked file belongs, for wrong-entry guidance. */
    public static String kindRouteText(String kind) {
        switch (kind == null ? "" : kind) {
            case KIND_MOVE_ENCRYPTED:
            case KIND_MOVE_ZIP:
                return "这是换手机搬家包，要在「我的 → 换手机搬家」"
                        + "点「从旧手机导入」选它，这里处理不了它。";
            case KIND_SITE_BACKUP:
                return "这是单个网站的整站备份，要在「备份 / 恢复」"
                        + "里导入恢复。";
            default:
                return "";
        }
    }

    private static String notMovePackText(Set<String> names) {
        boolean hasFiles = false, source = false;
        for (String n : names) {
            if (n.startsWith("files/")) hasFiles = true;
            String l = n.toLowerCase(Locale.ROOT);
            if (l.endsWith("index.php") || l.endsWith("index.html")
                    || l.endsWith("index.htm")) source = true;
        }
        boolean backup = names.contains("meta.properties") && hasFiles;
        if (backup) {
            return "这个文件是单个网站的整站备份，"
                    + "不是换手机搬家包。整站备份请在"
                    + "「备份 / 恢复」里导入；搬家包是"
                    + "「手机服务器-换手机搬家包-日期」这样的文件。";
        }
        if (source) {
            return "这个文件像网站源码包，不是换手机搬家包。"
                    + "源码请回工作台点「上传源码 zip」；搬家包是"
                    + "「手机服务器-换手机搬家包-日期」这样的文件。";
        }
        return "这个文件不是手机服务器的换手机搬家包"
                + "（里面没有搬家清单，共有 " + names.size()
                + " 个文件）。搬家包是「手机服务器-换手机"
                + "搬家包-日期」这样的文件，在旧手机"
                + "「我的 → 换手机搬家」打包出来的那个。";
    }

    /** Sniff a local file by magic + zip entry names. */
    public static String sniff(File f) {
        if (f == null || !f.isFile() || f.length() == 0) {
            return KIND_NOT_ZIP;
        }
        try {
            if (isEncrypted(f)) return KIND_MOVE_ENCRYPTED;
        } catch (Exception ignored) { }
        try (ZipFile zf = new ZipFile(f, StandardCharsets.UTF_8)) {
            boolean backupMeta = false, backupFiles = false;
            Enumeration<? extends ZipEntry> en = zf.entries();
            int scanned = 0;
            while (en.hasMoreElements() && scanned++ < 100000) {
                String name = en.nextElement().getName()
                        .replace('\\', '/');
                if (name.equals(MANIFEST)
                        || name.equals("move-manifest.properties")) {
                    return KIND_MOVE_ZIP;
                }
                if (name.equals("meta.properties")) backupMeta = true;
                if (name.startsWith("files/")) backupFiles = true;
            }
            if (backupMeta && backupFiles) return KIND_SITE_BACKUP;
            return KIND_ZIP;
        } catch (Exception e) {
            return KIND_NOT_ZIP;
        }
    }

    /**
     * Sniff a picked stream without copying it first (source-zip
     * entry): reads the head and at most the first 16 zip entry
     * names. The move manifest is the first entry in every pack
     * this app has written, so a move pack is recognised before
     * any large entry data is skipped. Consumes the stream.
     */
    public static String sniffStream(InputStream in) {
        try {
            java.io.PushbackInputStream pin =
                    new java.io.PushbackInputStream(in, 16);
            byte[] head = new byte[MAGIC_V2.length];
            int got = fill(pin, head);
            if (got == head.length
                    && (same(head, MAGIC_V2) || same(head, MAGIC_V1))) {
                return KIND_MOVE_ENCRYPTED;
            }
            if (got < 4 || head[0] != 'P' || head[1] != 'K') {
                return KIND_NOT_ZIP;
            }
            pin.unread(head, 0, got);
            try (java.util.zip.ZipInputStream zin =
                         new java.util.zip.ZipInputStream(pin,
                                 StandardCharsets.UTF_8)) {
                ZipEntry e;
                int scanned = 0;
                while ((e = zin.getNextEntry()) != null
                        && scanned++ < 16) {
                    String name = e.getName().replace('\\', '/');
                    if (name.equals(MANIFEST)
                            || name.equals(
                                    "move-manifest.properties")) {
                        return KIND_MOVE_ZIP;
                    }
                }
            }
            return KIND_ZIP;
        } catch (Exception e) {
            return KIND_ZIP;
        }
    }

    // ---- crypto ----------------------------------------------------

    private static void encrypt(InputStream in, OutputStream out,
                                String password,
                                BackupCore.Progress progress,
                                long total) throws Exception {
        byte[] salt = new byte[SALT];
        byte[] iv = new byte[IV];
        SecureRandom rnd = new SecureRandom();
        rnd.nextBytes(salt);
        rnd.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt, ITER_V2),
                new GCMParameterSpec(128, iv));
        out.write(MAGIC_V2);
        out.write(salt);
        out.write(iv);
        long[] done = {0};
        byte[] buf = new byte[BUFFER];
        int n;
        while ((n = in.read(buf)) > 0) {
            BackupCore.checkCancelled(progress);
            byte[] chunk = cipher.update(buf, 0, n);
            if (chunk != null && chunk.length > 0) out.write(chunk);
            done[0] += n;
            if (progress != null) {
                progress.onProgress("正在加密搬家包", done[0], total);
            }
        }
        byte[] tail = cipher.doFinal();
        if (tail != null && tail.length > 0) out.write(tail);
        out.flush();
    }

    private static void decrypt(InputStream in, OutputStream out,
                                String password, int iterations,
                                BackupCore.Progress progress,
                                long total) throws IOException {
        byte[] salt = new byte[SALT];
        byte[] iv = new byte[IV];
        if (fill(in, salt) < SALT || fill(in, iv) < IV) {
            throw bad("这个搬家包不完整，可能发送时损坏了。"
                    + "重新打包再发一次。");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,
                    key(password, salt, iterations),
                    new GCMParameterSpec(128, iv));
            byte[] buf = new byte[BUFFER];
            int n;
            long done = 0;
            while ((n = in.read(buf)) > 0) {
                BackupCore.checkCancelled(progress);
                byte[] chunk = cipher.update(buf, 0, n);
                if (chunk != null && chunk.length > 0) {
                    out.write(chunk);
                }
                done += n;
                if (progress != null) {
                    progress.onProgress("正在解密搬家包", done, total);
                }
            }
            byte[] tail = cipher.doFinal();
            if (tail != null && tail.length > 0) out.write(tail);
            out.flush();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw bad("搬家密码不对，或者文件损坏了。"
                    + "检查密码再试。");
        }
    }

    private static SecretKeySpec key(String password, byte[] salt,
                                     int iterations) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt,
                iterations, 256);
        byte[] raw = SecretKeyFactory
                .getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();
        return new SecretKeySpec(raw, "AES");
    }

    /**
     * v6.6.4 audit fix #10: truthful import-failure state.
     * Secrets/settings are written before sites restore, so a
     * failure (or cancel) mid-restore has already changed data;
     * the old blanket "现在的数据没有动" was false then. Only
     * claim untouched when nothing was written yet; otherwise
     * name exactly what landed and warn it is not auto-undone.
     */
    public static String importWrittenText(int secretsRestored,
                                           boolean settingsApplied,
                                           List<String> restoredNames,
                                           String restoringName) {
        List<String> parts = new ArrayList<>();
        if (secretsRestored > 0) {
            parts.add(secretsRestored + " 项密码密钥");
        }
        if (settingsApplied) {
            parts.add("搬家包里的设置（可能已写入一部分）");
        }
        if (restoredNames != null && !restoredNames.isEmpty()) {
            parts.add("已恢复 " + restoredNames.size() + " 个网站（"
                    + String.join("、", restoredNames) + "）");
        }
        if (restoringName != null && !restoringName.isEmpty()) {
            parts.add("正在恢复的网站「" + restoringName
                    + "」可能已写入一部分");
        }
        if (parts.isEmpty()) return "现在的数据没有动。";
        return "注意：失败前已经写入一部分，不会自动撤销："
                + String.join("、", parts)
                + "。原有网站没有被覆盖删除。先到网站列表检查"
                + "已恢复的网站和设置，再决定是否重新导入，"
                + "避免重复导入。";
    }

    /** True when importWrittenText would report partial writes. */
    public static boolean importWroteAnything(int secretsRestored,
                                              boolean settingsApplied,
                                              List<String> restoredNames,
                                              String restoringName) {
        return secretsRestored > 0 || settingsApplied
                || (restoredNames != null && !restoredNames.isEmpty())
                || (restoringName != null && !restoringName.isEmpty());
    }

    // ---- helpers ---------------------------------------------------

    private static IOException bad(String msg) {
        return new IOException(msg + "现在的数据没有动。");
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static byte[] readHead(File f) throws IOException {
        byte[] head = new byte[MAGIC_V2.length];
        try (InputStream in = new FileInputStream(f)) {
            int got = fill(in, head);
            if (got < head.length) return new byte[0];
        }
        return head;
    }

    private static boolean same(byte[] a, byte[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private static int fill(InputStream in, byte[] buf)
            throws IOException {
        int got = 0;
        while (got < buf.length) {
            int n = in.read(buf, got, buf.length - got);
            if (n < 0) break;
            got += n;
        }
        return got;
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("这台手机不支持 SHA-256 校验。");
        }
    }

    private static String hex(byte[] raw) {
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void pump(InputStream in, OutputStream out,
                             MessageDigest md,
                             BackupCore.Progress progress,
                             String stage, long[] done, long total)
            throws IOException {
        byte[] buf = new byte[BUFFER];
        int n;
        while ((n = in.read(buf)) > 0) {
            BackupCore.checkCancelled(progress);
            if (out != null) out.write(buf, 0, n);
            if (md != null) md.update(buf, 0, n);
            done[0] += n;
            if (progress != null) {
                progress.onProgress(stage, done[0], total);
            }
        }
    }

    private static String putBytes(ZipOutputStream zos, String name,
                                   byte[] body) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(body);
        zos.closeEntry();
        MessageDigest md = sha256();
        return hex(md.digest(body));
    }

    private static String putProps(ZipOutputStream zos, String name,
                                   Properties p) throws IOException {
        ByteArrayOutputStream mb = new ByteArrayOutputStream();
        try (OutputStreamWriter w = new OutputStreamWriter(mb,
                StandardCharsets.UTF_8)) {
            p.store(w, "phone-server move pack");
        }
        return putBytes(zos, name, mb.toByteArray());
    }

    private static String putFile(ZipOutputStream zos, String name,
                                  File f,
                                  BackupCore.Progress progress,
                                  String stage, long[] done, long total)
            throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        MessageDigest md = sha256();
        try (InputStream in = new FileInputStream(f)) {
            pump(in, zos, md, progress, stage, done, total);
        }
        zos.closeEntry();
        return hex(md.digest());
    }

    private static Properties readProps(ZipFile zf, ZipEntry e)
            throws IOException {
        if (e.getSize() > MAX_PROPS) {
            throw bad("搬家包里的说明文件异常大，已取消导入。");
        }
        Properties p = new Properties();
        try (InputStream in = zf.getInputStream(e)) {
            p.load(new java.io.InputStreamReader(in,
                    StandardCharsets.UTF_8));
        }
        return p;
    }

    private static byte[] readSmall(ZipFile zf, ZipEntry e)
            throws IOException {
        try (InputStream in = zf.getInputStream(e)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pump(in, out, null, null, "", new long[1], 0);
            return out.toByteArray();
        }
    }

    // ---- copy ------------------------------------------------------

    public static String intro() {
        return "单机版没有云账号，换手机靠搬家包：旧手机在这里"
                + "打包发到新手机，新手机点「从旧手机导入」选这个"
                + "文件，全部网站、数据、固定网址、密钥和"
                + "设置就都回来了，不用重新做、不用重新填。";
    }

    public static String plainWarning() {
        return "你没有设搬家密码。这个搬家包里有全部密码密钥"
                + "（Cloudflare 令牌、后台自动登录、"
                + "数据库密码等），不设密码它们就是明文：谁拿到"
                + "这个文件，谁就能看到全部密钥、接管你的固定网址"
                + "和网站。\n\n建议回去设一个搬家密码再打包；"
                + "确定不设密码、就这样打包吗？搬完请立刻删掉"
                + "这个文件。";
    }

    public static String readme(int siteCount, long createdAt,
                                boolean encrypted,
                                boolean hasSecrets) {
        return "手机服务器换手机搬家包\n"
                + "打包时间：" + BackupCore.formatWhen(createdAt) + "\n"
                + "里面有 " + siteCount + " 个网站（文件、数据库、"
                + "上传图片）和全部 APP 设置"
                + (hasSecrets
                        ? "，还有固定网址配置和 Cloudflare 令牌、"
                                + "后台自动登录、数据库"
                                + "连接等全部密码密钥"
                        : "")
                + "。\n"
                + "恢复方法：新手机装好手机服务器，打开后在「我的 → "
                + "换手机搬家」点「从旧手机导入」，选这个文件"
                + (encrypted ? "，再输入打包时设的搬家密码" : "")
                + "，全部网站和设置就回来了，不用重新填，"
                + "固定网址会自动同步。\n"
                + (hasSecrets
                        ? (encrypted
                                ? "密码密钥在这个包里用搬家密码加密"
                                        + "（AES-GCM），没有密码打不开，"
                                        + "密码忘了谁也解不开，记牢它。\n"
                                : "警告：这个包没有设搬家密码，里面的"
                                        + "密码密钥是明文，谁拿到这个"
                                        + "文件谁就能看到全部密钥、接管"
                                        + "你的固定网址和网站。只发给"
                                        + "自己的新手机，搬完立刻删掉"
                                        + "这个文件。\n")
                        : "这个包里没有 APP 加密保存的密码和密钥，"
                                + "到新手机后需要重新填一次。\n")
                + "通知、电池优化、自启动这些系统开关要在"
                + "新手机上重新打开。\n"
                + "包里带每个文件的 SHA-256 校验，导入时会自动"
                + "核对，校验没通过会在恢复前拒绝；恢复中途"
                + "失败或取消时，弹窗会写明已写入哪些内容，"
                + "不会假装数据没动。\n"
                + "注意：搬家包里有全部数据和密钥，请像保管密码"
                + "一样保管，不要发给不相干的人。\n";
    }

    public static String[] allCopy() {
        return new String[]{intro(), plainWarning(),
                readme(2, 1766620800000L, true, true)};
    }
}
