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
 * v2.9.1 换手机搬家包 (pure Java). A single-device account cannot
 * follow the user to a new phone, so the honest way to move is a
 * file: every site's whole-site backup zip + non-secret settings +
 * uploaded payment QR originals, packed into one zip, optionally
 * encrypted with a move password (AES-GCM, PBKDF2 key).
 *
 * Layout inside the (decrypted) zip:
 *   move-manifest.properties  date / app version / site list
 *   settings.properties       whitelisted non-secret preferences
 *   sites/<siteId>.zip        one whole-site backup per site
 *   payqr/<file>              uploaded collection QR originals
 *   phone-server-move.txt     plain-language note
 *
 * Encrypted form: magic "PSMOVE1\n" + salt(16) + iv(12) + AES-GCM
 * ciphertext of the zip above. Keystore secrets (env passwords,
 * domain token, admin auto-login, V免签 key) never enter the pack,
 * same rule as whole-site backups.
 */
public final class MigrationCore {

    private MigrationCore() { }

    public static final String MANIFEST = "move-manifest.properties";
    public static final String SETTINGS = "settings.properties";
    public static final String NOTE = "phone-server-move.txt";
    public static final int FORMAT_VERSION = 1;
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
        boolean encrypted = password != null && !password.isEmpty();
        if (!encrypted) {
            writeZip(out, sites, settings, payQrFiles, appVersion,
                    createdAt, false);
            out.flush();
            return;
        }
        File tmp = File.createTempFile("move-pack-", ".zip");
        try {
            try (OutputStream fos = new FileOutputStream(tmp)) {
                writeZip(fos, sites, settings, payQrFiles, appVersion,
                        createdAt, true);
            }
            try (InputStream in = new FileInputStream(tmp)) {
                encryptStream(in, out, password);
            }
            out.flush();
        } finally {
            try { tmp.delete(); } catch (Exception ignored) { }
        }
    }

    private static void writeZip(OutputStream out, List<SitePack> sites,
                                 Properties settings,
                                 List<File> payQrFiles,
                                 String appVersion, long createdAt,
                                 boolean encrypted) throws Exception {
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            Properties manifest = new Properties();
            manifest.setProperty("format", String.valueOf(FORMAT_VERSION));
            manifest.setProperty("createdAt", String.valueOf(createdAt));
            manifest.setProperty("appVersion",
                    appVersion == null ? "" : appVersion);
            manifest.setProperty("siteCount", String.valueOf(sites.size()));
            for (int i = 0; i < sites.size(); i++) {
                manifest.setProperty("site." + i + ".id", sites.get(i).siteId);
                manifest.setProperty("site." + i + ".name",
                        sites.get(i).siteName);
            }
            putProperties(zos, MANIFEST, manifest);
            putProperties(zos, SETTINGS,
                    settings == null ? new Properties() : settings);
            for (SitePack s : sites) {
                zos.putNextEntry(new ZipEntry("sites/" + s.siteId + ".zip"));
                copyFile(s.backupZip, zos);
                zos.closeEntry();
            }
            if (payQrFiles != null) {
                for (File f : payQrFiles) {
                    if (f == null || !f.isFile()) continue;
                    zos.putNextEntry(new ZipEntry("payqr/" + f.getName()));
                    copyFile(f, zos);
                    zos.closeEntry();
                }
            }
            zos.putNextEntry(new ZipEntry(NOTE));
            zos.write(noteText(sites.size(), createdAt, encrypted)
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }

    public static String noteText(int siteCount, long createdAt,
                                  boolean encrypted) {
        return "手机服务器换手机搬家包\n"
                + "打包时间：" + BackupCore.formatWhen(createdAt) + "\n"
                + "里面有 " + siteCount + " 个网站（文件、数据库、"
                + "上传图片和收款码）、APP 设置和收款码原图。\n"
                + "恢复方法：新手机装好手机服务器，打开后在「我的 → "
                + "换手机搬家」点「从旧手机导入」，选这个文件"
                + (encrypted ? "，再输入打包时设的搬家密码" : "")
                + "，全部网站就回来了，不用重新做。\n"
                + "里面没有 APP 加密保存的密码和密钥（数据库连接密码、"
                + "固定网址密钥、后台自动登录密码、收款监听密钥），"
                + "到新手机后需要重新填一次。\n"
                + "注意：搬家包里有全部数据，请像保管密码一样保管，"
                + "不要发给不相干的人。\n";
    }

    /**
     * Decrypt (when needed) into a temp zip and read the preview.
     * Wrong password throws a plain-language IOException and the
     * caller must not have touched any existing data yet.
     */
    public static File unpackToZip(File packFile, String password,
                                   File tempZip) throws Exception {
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
                    copy(in, os);
                } else {
                    if (password == null || password.isEmpty()) {
                        throw new IOException("这个搬家包设了密码，"
                                + "先输入搬家密码再导入。");
                    }
                    decryptStream(in, os, password);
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
        Preview pv = new Preview();
        pv.encrypted = encrypted;
        Properties manifest = null;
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
                if (total > SiteStore.MAX_TOTAL_UNCOMPRESSED * 2L) {
                    throw new IOException("这个搬家包解开后太大了，"
                            + "已取消导入，现在的数据没有动。");
                }
                if (name.equals(MANIFEST)) {
                    manifest = readProperties(zf, e);
                } else if (name.equals(SETTINGS)) {
                    pv.settings = readProperties(zf, e);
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
        return pv;
    }

    /** Extract one site's whole-site backup zip to dest. */
    public static void extractSiteZip(File moveZip, String siteId,
                                      File dest) throws IOException {
        try (ZipFile zf = new ZipFile(moveZip, StandardCharsets.UTF_8)) {
            ZipEntry e = zf.getEntry("sites/" + siteId + ".zip");
            if (e == null) {
                throw new IOException("搬家包里找不到这个网站，"
                        + "已取消，现在的数据没有动。");
            }
            try (InputStream in = zf.getInputStream(e);
                 OutputStream os = new FileOutputStream(dest)) {
                copy(in, os);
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

    // ---- crypto -------------------------------------------------------------

    /** Stream-encrypt: MAGIC + salt + iv + AES-GCM ciphertext. */
    private static void encryptStream(InputStream in, OutputStream out,
                                      String password) throws Exception {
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
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) {
            byte[] chunk = cipher.update(buf, 0, n);
            if (chunk != null && chunk.length > 0) out.write(chunk);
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
                                      String password) throws IOException {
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
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                byte[] chunk = cipher.update(buf, 0, n);
                if (chunk != null && chunk.length > 0) out.write(chunk);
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

    private static void copyFile(File f, OutputStream out)
            throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            copy(in, out);
        }
    }

    private static void copy(InputStream in, OutputStream out)
            throws IOException {
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static void putProperties(ZipOutputStream zos, String name,
                                      Properties p) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        ByteArrayOutputStream mb = new ByteArrayOutputStream();
        try (java.io.Writer w = new java.io.OutputStreamWriter(
                mb, StandardCharsets.UTF_8)) {
            p.store(w, "phone-server move pack");
        }
        zos.write(mb.toByteArray());
        zos.closeEntry();
    }

    private static Properties readProperties(ZipFile zf, ZipEntry e)
            throws IOException {
        if (e.getSize() > 256 * 1024) {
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
                + "文件，全部网站和数据就回来了，不用重新做。";
    }

    public static String[] allCopy() {
        return new String[]{moveNote(),
                noteText(2, 1766620800000L, true)};
    }
}
