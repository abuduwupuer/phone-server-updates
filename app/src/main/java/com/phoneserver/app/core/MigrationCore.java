package com.phoneserver.app.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 换手机搬家包 (pure Java). A single-device account cannot follow
 * the user to a new phone, so the honest way to move is a file:
 * every site's whole-site backup zip + ALL settings + uploaded
 * payment QR originals, packed into one zip, optionally encrypted
 * with a move password (AES-GCM, PBKDF2 key).
 *
 * v4.1.9 (format 3): EVERYTHING moves, nothing left to re-fill --
 * domain config + Cloudflare token, payment QR + V免签 secret,
 * per-site admin auto-login, database connection env + MariaDB
 * root, site/global access passwords, FTP/SMTP/WebDAV/AI keys,
 * the local account record and all preferences. Secrets live in
 * secrets.properties INSIDE the pack, so a move password encrypts
 * them with the whole pack (AES-GCM + PBKDF2). Without a password
 * they are plaintext in the zip; the UI must warn explicitly and
 * get a confirmation before packing that way. (Whole-site backups
 * still exclude secrets -- only the move pack carries them.)
 *
 * Layout inside the (decrypted) zip:
 *   move-manifest.properties  date / app version / site list
 *   settings.properties       all preferences (typed, prefixed)
 *   secrets.properties        format 3+: every SecureStore secret
 *   sites/<siteId>.zip        one whole-site backup per site
 *   payqr/<file>              uploaded collection QR originals
 *   appdata/<file>            format 3+: app data (pay outbox)
 *   phone-server-move.txt     plain-language note
 *
 * Encrypted form: magic "PSMOVE1\n" + salt(16) + iv(12) + AES-GCM
 * ciphertext of the zip above. Format 1/2 packs (no secrets entry)
 * still import; the preview flags them so the UI can say the old
 * pack's secrets must be re-filled once.
 */
public final class MigrationCore {

    private MigrationCore() { }

    public static final String MANIFEST = "move-manifest.properties";
    public static final String SETTINGS = "settings.properties";
    public static final String NOTE = "phone-server-move.txt";
    /** v4.1.6: per-entry SHA-256 list inside the pack, verified
        before anything is restored. Format 1 packs (no list)
        still import; the preview flags them unverified. */
    public static final String CHECKSUMS = "checksums.sha256";
    /** v4.1.9: every SecureStore secret, decrypted into the pack
        (protected by the move password when one is set). */
    public static final String SECRETS = "secrets.properties";
    /** v4.1.9: app-level data files (payment outbox) by name. */
    public static final String APPDATA_PREFIX = "appdata/";
    public static final int FORMAT_VERSION = 3;
    /** Hard anti-bomb ceiling; practical limit is free space. */
    public static final long MAX_PACK_UNCOMPRESSED =
            8L * 1024 * 1024 * 1024;
    private static final byte[] MAGIC =
            "PSMOVE1\n".getBytes(StandardCharsets.UTF_8);
    private static final int SALT_BYTES = 16;
    private static final int IV_BYTES = 12;
    private static final int PBKDF2_ITERATIONS = 120_000;

    public static final class SitePack {
        public String siteId = "";
        public String siteName = "";
        public File backupZip;
    }

    public static final class Preview {
        public long createdAt;
        public String appVersion = "";
        public boolean encrypted;
        public List<String> siteIds = new ArrayList<>();
        public List<String> siteNames = new ArrayList<>();
        public Properties settings = new Properties();
        public int payQrFiles;
        public int formatVersion = 1;
        public long totalBytes;
        public boolean checksumVerified;
        /** v4.1.9: secrets carried by the pack (format 3+). */
        public Properties secrets = new Properties();
        public boolean hasSecrets;
        public int appDataFiles;
    }

    public static String moveFileName(long when, boolean encrypted) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT)
                .format(new Date(when));
        return "手机服务器-换手机搬家包-" + ts + (encrypted ? ".psmove" : ".zip");
    }

    public static boolean isEncrypted(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] head = new byte[MAGIC.length];
            int n = in.read(head);
            if (n < MAGIC.length) return false;
            for (int i = 0; i < MAGIC.length; i++) {
                if (head[i] != MAGIC[i]) return false;
            }
            return true;
        }
    }

    /**
     * Pack everything into out; password empty/null = plain zip.
     *
     * v2.10.4: STREAMING. The old code built the whole move pack in
     * a ByteArrayOutputStream, copied it with toByteArray(), and
     * encrypted another full copy in memory. With several sites
     * (a Java project site alone can be hundreds of MB) that OOMs;
     * OutOfMemoryError is an Error, so the caller's
     * catch (Exception) never saw it and the whole app died --
     * the user's "打包发给微信好友全是闪退". Now the zip is
     * written straight to out (plain) or to a temp file that is
     * stream-encrypted chunk by chunk (password). Peak memory is
     * one 64 KB buffer regardless of pack size. Wire format is
     * unchanged: MAGIC + salt + iv + AES-GCM ciphertext, so packs
     * made by old versions still import and vice versa.
     */
    public static void pack(OutputStream out, List<SitePack> sites,
                            Properties settings, List<File> payQrFiles,
                            String appVersion, long createdAt,
                            String password) throws Exception {
        pack(out, sites, settings, payQrFiles, appVersion,
                createdAt, password, null);
    }

    /** v4.1.6: real byte progress + cancel while packing. */
    public static void pack(OutputStream out, List<SitePack> sites,
                            Properties settings, List<File> payQrFiles,
                            String appVersion, long createdAt,
                            String password,
                            BackupCore.Progress progress)
            throws Exception {
        pack(out, sites, settings, payQrFiles, appVersion, createdAt,
                password, progress, null, null);
    }

    /**
     * v4.1.9 full move: secrets (every SecureStore entry, already
     * decrypted by the caller) and app-data files ride along.
     * With a password the whole pack -- secrets included -- is
     * AES-GCM encrypted (PBKDF2 key); without one the secrets are
     * plaintext in the zip and the caller must have warned the
     * user and got an explicit confirmation first.
     */
    public static void pack(OutputStream out, List<SitePack> sites,
                            Properties settings, List<File> payQrFiles,
                            String appVersion, long createdAt,
                            String password,
                            BackupCore.Progress progress,
                            Properties secrets, List<File> appDataFiles)
            throws Exception {
        boolean encrypted = password != null && !password.isEmpty();
        if (!encrypted) {
            writeZip(out, sites, settings, payQrFiles, appVersion,
                    createdAt, false, progress, secrets, appDataFiles);
            out.flush();
            return;
        }
        File tmp = File.createTempFile("move-pack-", ".zip");
        try {
            try (OutputStream fos = new FileOutputStream(tmp)) {
                writeZip(fos, sites, settings, payQrFiles, appVersion,
                        createdAt, true, progress, secrets,
                        appDataFiles);
            }
            try (InputStream in = new FileInputStream(tmp)) {
                encryptStream(in, out, password, progress,
                        tmp.length());
            }
            out.flush();
        } finally {
            try { tmp.delete(); } catch (Exception ignored) { }
        }
    }

    /** Total bytes that will go into the pack (for progress). */
    public static long packTotalBytes(List<SitePack> sites,
                                      List<File> payQrFiles) {
        long total = 0;
        if (sites != null) {
            for (SitePack s : sites) {
                if (s.backupZip != null) total += s.backupZip.length();
            }
        }
        if (payQrFiles != null) {
            for (File f : payQrFiles) {
                if (f != null && f.isFile()) total += f.length();
            }
        }
        return total;
    }

    private static void writeZip(OutputStream out, List<SitePack> sites,
                                 Properties settings,
                                 List<File> payQrFiles,
                                 String appVersion, long createdAt,
                                 boolean encrypted,
                                 BackupCore.Progress progress,
                                 Properties secrets,
                                 List<File> appDataFiles)
            throws Exception {
        long total = packTotalBytes(sites, payQrFiles);
        long[] done = {0};
        java.util.Map<String, String> sums =
                new java.util.LinkedHashMap<>();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.setLevel(1);
            Properties manifest = new Properties();
            manifest.setProperty("format", String.valueOf(FORMAT_VERSION));
            manifest.setProperty("createdAt", String.valueOf(createdAt));
            manifest.setProperty("appVersion",
                    appVersion == null ? "" : appVersion);
            manifest.setProperty("siteCount", String.valueOf(sites.size()));
            manifest.setProperty("hasSecrets",
                    secrets != null && !secrets.isEmpty() ? "1" : "0");
            manifest.setProperty("secretCount", String.valueOf(
                    secrets == null ? 0 : secrets.size()));
            manifest.setProperty("totalBytes", String.valueOf(total));
            for (int i = 0; i < sites.size(); i++) {
                manifest.setProperty("site." + i + ".id", sites.get(i).siteId);
                manifest.setProperty("site." + i + ".name",
                        sites.get(i).siteName);
            }
            sums.put(MANIFEST, putProperties(zos, MANIFEST, manifest));
            sums.put(SETTINGS, putProperties(zos, SETTINGS,
                    settings == null ? new Properties() : settings));
            if (secrets != null && !secrets.isEmpty()) {
                sums.put(SECRETS, putProperties(zos, SECRETS, secrets));
            }
            if (appDataFiles != null) {
                for (File f : appDataFiles) {
                    if (f == null || !f.isFile()) continue;
                    zos.setLevel(1);
                    String entry = APPDATA_PREFIX + f.getName();
                    zos.putNextEntry(new ZipEntry(entry));
                    sums.put(entry, copyFileHash(f, zos, progress,
                            "正在打包收款记录", done, total));
                    zos.closeEntry();
                }
            }
            for (SitePack s : sites) {
                // v4.1.6 speed: a site backup is already a zip;
                // recompressing it was the slowest part of packing
                // and saved almost nothing. Store as-is.
                zos.setLevel(0);
                String entry = "sites/" + s.siteId + ".zip";
                zos.putNextEntry(new ZipEntry(entry));
                sums.put(entry, copyFileHash(s.backupZip, zos,
                        progress, "正在打包网站", done, total));
                zos.closeEntry();
            }
            if (payQrFiles != null) {
                for (File f : payQrFiles) {
                    if (f == null || !f.isFile()) continue;
                    zos.setLevel(0);
                    String entry = "payqr/" + f.getName();
                    zos.putNextEntry(new ZipEntry(entry));
                    sums.put(entry, copyFileHash(f, zos, progress,
                            "正在打包收款码", done, total));
                    zos.closeEntry();
                }
            }
            zos.setLevel(1);
            byte[] noteBytes = noteText(sites.size(), createdAt,
                    encrypted,
                    secrets != null && !secrets.isEmpty())
                    .getBytes(StandardCharsets.UTF_8);
            zos.putNextEntry(new ZipEntry(NOTE));
            zos.write(noteBytes);
            zos.closeEntry();
            sums.put(NOTE, BackupCore.sha256Hex(noteBytes));
            // Written last: SHA-256 of every other entry. Import
            // verifies the whole pack before restoring anything.
            zos.putNextEntry(new ZipEntry(CHECKSUMS));
            zos.write(BackupCore.checksumsText(sums)
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            if (progress != null) {
                progress.onProgress("打包完成", total, total);
            }
        }
    }

    public static String noteText(int siteCount, long createdAt,
                                  boolean encrypted) {
        return noteText(siteCount, createdAt, encrypted, true);
    }

    public static String noteText(int siteCount, long createdAt,
                                  boolean encrypted,
                                  boolean hasSecrets) {
        return "手机服务器换手机搬家包\n"
                + "打包时间：" + BackupCore.formatWhen(createdAt) + "\n"
                + "里面有 " + siteCount + " 个网站（文件、数据库、"
                + "上传图片和收款码）、全部 APP 设置和收款码原图"
                + (hasSecrets
                        ? "，还有固定网址配置和 Cloudflare 令牌、"
                                + "收款密钥、后台自动登录、数据库连接"
                                + "等全部密码密钥"
                        : "")
                + "。\n"
                + "恢复方法：新手机装好手机服务器，打开后在「我的 → "
                + "换手机搬家」点「从旧手机导入」，选这个文件"
                + (encrypted ? "，再输入打包时设的搬家密码" : "")
                + "，全部网站和设置就回来了，不用重新填，"
                + "固定网址会自动同步、收款监听会自动恢复。\n"
                + (hasSecrets
                        ? (encrypted
                                ? "密码密钥在这个包里用搬家密码加密"
                                        + "（AES-GCM），没有密码打不开，"
                                        + "密码忘了谁也解不开，记牢它。\n"
                                : "警告：这个包没有设搬家密码，里面的"
                                        + "密码密钥是明文，谁拿到这个文件"
                                        + "谁就能看到全部密钥、接管你的"
                                        + "固定网址和商城。只发给自己的新手机，"
                                        + "搬完立刻删掉这个文件。\n")
                        : "这是旧版搬家包，里面没有 APP 加密保存的密码"
                                + "和密钥，到新手机后需要重新填一次。\n")
                + "通知使用权、电池优化、自启动这些系统开关"
                + "要在新手机上重新打开（收款页会按提示带你开）。\n"
                + "包里带每个文件的 SHA-256 校验和，导入时会自动"
                + "核对，损坏的包会被拒绝、不会恢复一半。\n"
                + "注意：搬家包里有全部数据和密钥，请像保管密码"
                + "一样保管，不要发给不相干的人。\n";
    }

    /**
     * Decrypt (when needed) into a temp zip and read the preview.
     * Wrong password throws a plain-language IOException and the
     * caller must not have touched any existing data yet.
     */
    public static File unpackToZip(File packFile, String password,
                                   File tempZip) throws Exception {
        return unpackToZip(packFile, password, tempZip, null);
    }

    public static File unpackToZip(File packFile, String password,
                                   File tempZip,
                                   BackupCore.Progress progress)
            throws Exception {
        if (packFile == null || !packFile.isFile()
                || packFile.length() == 0) {
            throw new IOException("这个搬家包读不到，可能已经损坏。"
                    + "换一个文件再试，现在的数据没有动。");
        }
        // v2.10.4: stream; the old code held the whole pack
        // (and a decrypted copy) in memory and OOM-killed the app
        // on big packs, same as pack().
        try (InputStream in = new FileInputStream(packFile)) {
            byte[] head = new byte[MAGIC.length];
            int got = 0;
            while (got < head.length) {
                int n = in.read(head, got, head.length - got);
                if (n < 0) break;
                got += n;
            }
            boolean encrypted = got == MAGIC.length
                    && startsWithMagic(head);
            try (OutputStream os = new FileOutputStream(tempZip)) {
                if (!encrypted) {
                    os.write(head, 0, got);
                    copy(in, os, progress, "正在读取搬家包",
                            new long[]{got}, packFile.length());
                } else {
                    if (password == null || password.isEmpty()) {
                        throw new IOException("这个搬家包设了密码，"
                                + "先输入搬家密码再导入。");
                    }
                    decryptStream(in, os, password, progress,
                            packFile.length());
                }
            } catch (IOException e) {
                try { tempZip.delete(); } catch (Exception ignored) { }
                throw e;
            }
        }
        return tempZip;
    }

    /** Validate an unpacked move zip and read its preview. */
    public static Preview inspect(File zip, boolean encrypted)
            throws IOException {
        return inspect(zip, encrypted, MAX_PACK_UNCOMPRESSED, null);
    }

    /**
     * v4.1.6: maxTotalBytes comes from real free space; when the
     * pack carries checksums.sha256 every entry is hashed and
     * compared here, before the caller restores anything. A
     * mismatch refuses the whole import (never half-restored).
     * Format 1 packs without a checksum list still pass.
     */
    public static Preview inspect(File zip, boolean encrypted,
                                  long maxTotalBytes,
                                  BackupCore.Progress progress)
            throws IOException {
        Preview pv = new Preview();
        pv.encrypted = encrypted;
        Properties manifest = null;
        String checksumsBody = null;
        try (ZipFile zf = new ZipFile(zip, StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            int entries = 0;
            long total = 0;
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (++entries > SiteStore.MAX_ENTRIES) {
                    throw new IOException("这个搬家包里文件太多了，"
                            + "不像手机服务器的搬家包，已取消，"
                            + "现在的数据没有动。");
                }
                String name = e.getName().replace('\\', '/');
                if (BackupCore.isUnsafeEntry(name)) {
                    throw new IOException("这个搬家包里有不安全的文件"
                            + "路径，已拒绝导入，现在的数据没有动。");
                }
                if (e.isDirectory()) continue;
                if (e.getSize() > 0) total += e.getSize();
                if (total > maxTotalBytes) {
                    throw new IOException("这个搬家包解开后太大了（约 "
                            + HttpServerCore.humanSize(total)
                            + "），手机剩余空间装不下，"
                            + "已取消导入，现在的数据没有动。"
                            + "先清理存储再试。");
                }
                if (name.equals(MANIFEST)) {
                    manifest = readProperties(zf, e);
                } else if (name.equals(SETTINGS)) {
                    pv.settings = readProperties(zf, e);
                } else if (name.equals(CHECKSUMS)) {
                    if (e.getSize() > 4 * 1024 * 1024) {
                        throw new IOException("搬家包里的校验和文件"
                                + "异常大，已取消导入，"
                                + "现在的数据没有动。");
                    }
                    try (InputStream in = zf.getInputStream(e)) {
                        checksumsBody = new String(readChecksumText(in),
                                StandardCharsets.UTF_8);
                    }
                } else if (name.equals(SECRETS)) {
                    pv.secrets = readProperties(zf, e);
                    pv.hasSecrets = !pv.secrets.isEmpty();
                } else if (name.startsWith(APPDATA_PREFIX)) {
                    pv.appDataFiles++;
                } else if (name.startsWith("payqr/")) {
                    pv.payQrFiles++;
                }
            }
            if (manifest == null) {
                throw new IOException("这个文件不是手机服务器的换手机"
                        + "搬家包。单站备份请在「备份 / 恢复」里导入；"
                        + "搬家包是「手机服务器-换手机搬家包-日期」"
                        + "这样的文件。现在的数据没有动。");
            }
            pv.totalBytes = total;
            pv.formatVersion = (int) BackupCore.parseLong(
                    manifest.getProperty("format", "1"));
            if (pv.formatVersion > FORMAT_VERSION) {
                throw new IOException("这个搬家包是更新版 APP 打的，"
                        + "先把手机服务器更新到最新版再导入，"
                        + "现在的数据没有动。");
            }
            pv.createdAt = BackupCore.parseLong(
                    manifest.getProperty("createdAt", "0"));
            pv.appVersion = manifest.getProperty("appVersion", "");
            int n = (int) BackupCore.parseLong(
                    manifest.getProperty("siteCount", "0"));
            for (int i = 0; i < n && i < 200; i++) {
                String id = manifest.getProperty("site." + i + ".id", "");
                if (id.isEmpty() || zf.getEntry("sites/" + id + ".zip") == null) {
                    throw new IOException("搬家包里有网站文件缺失，"
                            + "可能打包时损坏了，已取消导入，"
                            + "现在的数据没有动。");
                }
                pv.siteIds.add(id);
                pv.siteNames.add(manifest.getProperty(
                        "site." + i + ".name", id));
            }
        } catch (java.util.zip.ZipException ze) {
            throw new IOException("这个文件不是完好的搬家包，"
                    + "可能发送时损坏了。重新打包再发一次，"
                    + "现在的数据没有动。");
        }
        if (checksumsBody != null) {
            java.util.Map<String, String> expected =
                    BackupCore.parseChecksums(checksumsBody);
            if (expected.isEmpty()) {
                throw new IOException("这个搬家包的校验和文件是空的，"
                        + "不像完好的搬家包，已拒绝导入，"
                        + "现在的数据没有动。");
            }
            long hashed = 0;
            try (ZipFile zf = new ZipFile(zip,
                    StandardCharsets.UTF_8)) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                java.util.Set<String> seen =
                        new java.util.HashSet<>();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (e.isDirectory()) continue;
                    String name = e.getName().replace('\\', '/');
                    if (name.equals(CHECKSUMS)) continue;
                    BackupCore.checkCancelled(progress);
                    String want = expected.get(name);
                    if (want == null) {
                        throw new IOException("搬家包里多出未登记的"
                                + "文件「" + name + "」，校验没通过，"
                                + "已拒绝导入，现在的数据没有动。");
                    }
                    String actual = hashEntry(zf, e);
                    if (!actual.equals(want)) {
                        throw new IOException("搬家包里的文件「"
                                + name + "」校验对不上（可能发送时"
                                + "损坏或被改过），已拒绝导入，"
                                + "现在的数据没有动。"
                                + "重新打包再发一次。");
                    }
                    seen.add(name);
                    if (e.getSize() > 0) hashed += e.getSize();
                    if (progress != null) {
                        progress.onProgress("正在校验搬家包",
                                hashed, pv.totalBytes);
                    }
                }
                if (seen.size() != expected.size()) {
                    throw new IOException("搬家包里少了文件，"
                            + "校验没通过，已拒绝导入，"
                            + "现在的数据没有动。");
                }
            } catch (java.util.zip.ZipException ze) {
                throw new IOException("这个文件不是完好的搬家包，"
                        + "可能发送时损坏了。重新打包再发一次，"
                        + "现在的数据没有动。");
            }
            pv.checksumVerified = true;
        }
        return pv;
    }

    private static String hashEntry(ZipFile zf, ZipEntry e)
            throws IOException {
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            try (InputStream in = zf.getInputStream(e)) {
                byte[] buf = new byte[262144];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            return BackupCore.hex(md.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IOException("这台手机不支持 SHA-256 校验。");
        }
    }

    private static byte[] readChecksumText(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** Extract one site's whole-site backup zip to dest. */
    public static void extractSiteZip(File moveZip, String siteId,
                                      File dest) throws IOException {
        extractSiteZip(moveZip, siteId, dest, null, new long[1], 0);
    }

    public static void extractSiteZip(File moveZip, String siteId,
                                      File dest,
                                      BackupCore.Progress progress,
                                      long[] done, long total)
            throws IOException {
        try (ZipFile zf = new ZipFile(moveZip, StandardCharsets.UTF_8)) {
            ZipEntry e = zf.getEntry("sites/" + siteId + ".zip");
            if (e == null) {
                throw new IOException("搬家包里找不到这个网站，"
                        + "已取消，现在的数据没有动。");
            }
            try (InputStream in = zf.getInputStream(e);
                 OutputStream os = new FileOutputStream(dest)) {
                copy(in, os, progress, "正在取出网站备份", done,
                        total);
            }
        }
    }

    /** Extract payqr/ originals into dir; returns files written. */
    public static int extractPayQr(File moveZip, File dir)
            throws IOException {
        int written = 0;
        try (ZipFile zf = new ZipFile(moveZip, StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName().replace('\\', '/');
                if (e.isDirectory() || !name.startsWith("payqr/")) continue;
                String base = name.substring("payqr/".length());
                if (base.isEmpty() || base.contains("/")
                        || base.contains("..")) continue;
                if (!dir.exists()) dir.mkdirs();
                try (InputStream in = zf.getInputStream(e);
                     OutputStream os = new FileOutputStream(
                             new File(dir, base))) {
                    copy(in, os);
                }
                written++;
            }
        }
        return written;
    }

    /** Extract appdata/ files into dir; returns files written. */
    public static int extractAppData(File moveZip, File dir)
            throws IOException {
        int written = 0;
        try (ZipFile zf = new ZipFile(moveZip, StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName().replace('\\', '/');
                if (e.isDirectory()
                        || !name.startsWith(APPDATA_PREFIX)) continue;
                String base = name.substring(APPDATA_PREFIX.length());
                if (base.isEmpty() || base.contains("/")
                        || base.contains("..")) continue;
                if (!dir.exists()) dir.mkdirs();
                try (InputStream in = zf.getInputStream(e);
                     OutputStream os = new FileOutputStream(
                             new File(dir, base))) {
                    copy(in, os);
                }
                written++;
            }
        }
        return written;
    }

    // ---- crypto -------------------------------------------------------------

    /** Stream-encrypt: MAGIC + salt + iv + AES-GCM ciphertext. */
    private static void encryptStream(InputStream in, OutputStream out,
                                      String password,
                                      BackupCore.Progress progress,
                                      long total) throws Exception {
        byte[] salt = new byte[SALT_BYTES];
        byte[] iv = new byte[IV_BYTES];
        SecureRandom rnd = new SecureRandom();
        rnd.nextBytes(salt);
        rnd.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt),
                new GCMParameterSpec(128, iv));
        out.write(MAGIC);
        out.write(salt);
        out.write(iv);
        byte[] buf = new byte[262144];
        int n;
        long done = 0;
        while ((n = in.read(buf)) > 0) {
            BackupCore.checkCancelled(progress);
            byte[] chunk = cipher.update(buf, 0, n);
            if (chunk != null && chunk.length > 0) out.write(chunk);
            done += n;
            if (progress != null) {
                progress.onProgress("正在加密搬家包", done, total);
            }
        }
        byte[] tail = cipher.doFinal();
        if (tail != null && tail.length > 0) out.write(tail);
        out.flush();
    }

    /**
     * Stream-decrypt the part after MAGIC (already consumed by the
     * caller). GCM tag is verified by doFinal at the end; a wrong
     * password or truncated file throws the plain-language error
     * and the caller deletes the partial temp zip.
     */
    private static void decryptStream(InputStream in, OutputStream out,
                                      String password,
                                      BackupCore.Progress progress,
                                      long total) throws IOException {
        byte[] salt = readExactly(in, SALT_BYTES);
        byte[] iv = readExactly(in, IV_BYTES);
        if (salt == null || iv == null) {
            throw new IOException("这个搬家包不完整，可能发送时损坏了。"
                    + "重新打包再发一次，现在的数据没有动。");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(password, salt),
                    new GCMParameterSpec(128, iv));
            byte[] buf = new byte[262144];
            int n;
            long done = 0;
            while ((n = in.read(buf)) > 0) {
                BackupCore.checkCancelled(progress);
                byte[] chunk = cipher.update(buf, 0, n);
                if (chunk != null && chunk.length > 0) out.write(chunk);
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
            throw new IOException("搬家密码不对，或者文件损坏了。"
                    + "检查密码再试，现在的数据没有动。");
        }
    }

    private static byte[] readExactly(InputStream in, int len)
            throws IOException {
        byte[] buf = new byte[len];
        int got = 0;
        while (got < len) {
            int n = in.read(buf, got, len - got);
            if (n < 0) return null;
            got += n;
        }
        return buf;
    }

    private static SecretKeySpec key(String password, byte[] salt)
            throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt,
                PBKDF2_ITERATIONS, 256);
        byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();
        return new SecretKeySpec(raw, "AES");
    }

    // ---- io helpers -----------------------------------------------------------

    private static boolean startsWithMagic(byte[] raw) {
        if (raw.length < MAGIC.length) return false;
        for (int i = 0; i < MAGIC.length; i++) {
            if (raw[i] != MAGIC[i]) return false;
        }
        return true;
    }

    /** Stream-copy while hashing; returns SHA-256 hex. */
    private static String copyFileHash(File f, OutputStream out,
                                       BackupCore.Progress progress,
                                       String stage, long[] done,
                                       long total) throws IOException {
        java.security.MessageDigest md;
        try {
            md = java.security.MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("这台手机不支持 SHA-256 校验。");
        }
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[262144];
            int n;
            while ((n = in.read(buf)) > 0) {
                BackupCore.checkCancelled(progress);
                out.write(buf, 0, n);
                md.update(buf, 0, n);
                done[0] += n;
                if (progress != null) {
                    progress.onProgress(stage, done[0], total);
                }
            }
        }
        return BackupCore.hex(md.digest());
    }

    private static void copy(InputStream in, OutputStream out)
            throws IOException {
        copy(in, out, null, "", new long[1], 0);
    }

    private static void copy(InputStream in, OutputStream out,
                             BackupCore.Progress progress,
                             String stage, long[] done, long total)
            throws IOException {
        byte[] buf = new byte[262144];
        int n;
        while ((n = in.read(buf)) > 0) {
            BackupCore.checkCancelled(progress);
            out.write(buf, 0, n);
            done[0] += n;
            if (progress != null) {
                progress.onProgress(stage, done[0], total);
            }
        }
    }

    /** Writes a properties entry; returns its SHA-256 hex. */
    private static String putProperties(ZipOutputStream zos, String name,
                                      Properties p) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        ByteArrayOutputStream mb = new ByteArrayOutputStream();
        try (java.io.Writer w = new java.io.OutputStreamWriter(
                mb, StandardCharsets.UTF_8)) {
            p.store(w, "phone-server move pack");
        }
        byte[] body = mb.toByteArray();
        zos.write(body);
        zos.closeEntry();
        return BackupCore.sha256Hex(body);
    }

    private static Properties readProperties(ZipFile zf, ZipEntry e)
            throws IOException {
        // v4.1.9: all preferences + all secrets ride along, so
        // these entries can legitimately be a few hundred KB
        // (payment records, cron tasks); 8 MB is the bomb guard.
        if (e.getSize() > 8 * 1024 * 1024) {
            throw new IOException("搬家包里的说明文件异常大，"
                    + "已取消导入，现在的数据没有动。");
        }
        Properties p = new Properties();
        try (InputStream in = zf.getInputStream(e)) {
            p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }

    // ---- copy -----------------------------------------------------------------

    public static String moveNote() {
        return "单机版没有云账号，换手机靠搬家包：旧手机在这里"
                + "打包发到新手机，新手机点「从旧手机导入」选这个"
                + "文件，全部网站、数据、固定网址、收款码、密钥和设置"
                + "就都回来了，不用重新做、不用重新填。";
    }

    /** Explicit warning shown before packing WITHOUT a password:
        the secrets in a plain pack are readable by anyone. */
    public static String plainPackWarning() {
        return "你没有设搬家密码。这个搬家包里有全部密码密钥"
                + "（Cloudflare 令牌、收款密钥、后台自动登录、"
                + "数据库密码等），不设密码它们就是明文：谁拿到"
                + "这个文件，谁就能看到全部密钥、接管你的固定网址"
                + "和商城。\n\n建议回去设一个搬家密码再打包；"
                + "确定不设密码、就这样打包吗？搬完请立刻删掉"
                + "这个文件。";
    }

    public static String[] allCopy() {
        return new String[]{moveNote(),
                noteText(2, 1766620800000L, true)};
    }
}
