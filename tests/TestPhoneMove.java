import com.phoneserver.app.core.BackupCore;
import com.phoneserver.app.core.PhoneMoveCore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** v4.2.2 phone-move rewrite tests. */
public class TestPhoneMove {
    static int passed, failed;

    static void check(String name, boolean ok, String detail) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else {
            failed++;
            System.out.println("FAIL " + name + " :: " + detail);
        }
    }

    static PhoneMoveCore.Bundle bundle(File siteZip, File qr,
                                      File outbox) {
        PhoneMoveCore.Bundle b = new PhoneMoveCore.Bundle();
        PhoneMoveCore.SiteItem item = new PhoneMoveCore.SiteItem();
        item.id = "shop1";
        item.name = "自动发卡商城";
        item.backup = siteZip;
        b.sites.add(item);
        b.settings.setProperty("currentSiteId", "shop1");
        b.settings.setProperty("allpref.main.publicAccess",
                "Boolean:true");
        b.settings.setProperty("allpref.main.freeDomain",
                "String:example.de5.net");
        b.secrets.setProperty("cloudflare_api_token", "tok-422");
        b.secrets.setProperty("paywatch_secret", "pay-422");
        b.secrets.setProperty("admin_pass_shop1", "admin-422");
        if (qr != null) b.payQr.add(qr);
        if (outbox != null) b.appData.add(outbox);
        b.appVersion = "4.2.2";
        b.createdAt = 1766620800000L;
        return b;
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("phone-move").toFile();
        File siteZip = new File(dir, "site.zip");
        try (ZipOutputStream z = new ZipOutputStream(
                new FileOutputStream(siteZip))) {
            z.putNextEntry(new ZipEntry("index.html"));
            z.write("<h1>shop</h1>".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        File qr = new File(dir, "wechat.png");
        Files.write(qr.toPath(), new byte[]{1, 2, 3, 4});
        File outbox = new File(dir, "pay_outbox.txt");
        Files.writeString(outbox.toPath(), "pending-receipt");

        for (String pw : new String[]{"", "move-pass-422"}) {
            File pack = new File(dir, pw.isEmpty()
                    ? "plain.zip" : "enc.psmove");
            try (OutputStream os = new FileOutputStream(pack)) {
                PhoneMoveCore.write(os, bundle(siteZip, qr, outbox),
                        pw, null);
            }
            check("encrypted flag pw=" + pw.isEmpty(),
                    PhoneMoveCore.isEncrypted(pack) == !pw.isEmpty(),
                    pack.getName());
            String raw = Files.readString(pack.toPath(),
                    StandardCharsets.ISO_8859_1);
            if (!pw.isEmpty()) {
                check("secrets not readable in encrypted pack",
                        !raw.contains("tok-422")
                                && !raw.contains("pay-422"),
                        "leak");
            }
            File zip = new File(dir, "open-" + pack.getName() + ".zip");
            PhoneMoveCore.openToZip(pack, pw, zip, null);
            PhoneMoveCore.Contents c = PhoneMoveCore.inspect(zip,
                    !pw.isEmpty(), PhoneMoveCore.MAX_UNCOMPRESSED,
                    null);
            check("roundtrip contents pw=" + pw.isEmpty(),
                    c.format == 4 && !c.legacy && c.checksumVerified
                            && c.siteIds.equals(
                                    java.util.List.of("shop1"))
                            && c.hasSecrets
                            && "tok-422".equals(c.secrets.getProperty(
                                    "cloudflare_api_token"))
                            && "shop1".equals(c.settings.getProperty(
                                    "currentSiteId"))
                            && c.payQrFiles == 1
                            && c.appDataFiles == 1,
                    c.format + "/" + c.siteIds);
            File inner = new File(dir, "inner-" + pack.getName());
            PhoneMoveCore.extractSite(zip, c, "shop1", inner, null,
                    new long[1], c.totalBytes);
            File qrDir = new File(dir, "qr-" + pack.getName());
            int qrWritten = PhoneMoveCore.extractFolder(zip,
                    "payqr/", qrDir);
            check("extract site+qr pw=" + pw.isEmpty(),
                    inner.length() == siteZip.length()
                            && qrWritten == 1
                            && new File(qrDir, "wechat.png").isFile(),
                    inner.length() + "/" + qrWritten);
        }

        // Wrong password: plain error, nothing restored.
        File enc = new File(dir, "enc.psmove");
        boolean wrongRejected = false;
        try {
            PhoneMoveCore.openToZip(enc, "wrong-pass",
                    new File(dir, "wrong.zip"), null);
        } catch (java.io.IOException e) {
            wrongRejected = e.getMessage().contains("密码不对");
        }
        check("wrong password rejected", wrongRejected, "wrong");

        // Tamper: rewrite secrets entry, checksum must refuse.
        File plainZip = new File(dir, "open-plain.zip.zip");
        File tamper = new File(dir, "tamper.zip");
        try (ZipFile zf = new ZipFile(plainZip);
             ZipOutputStream zos = new ZipOutputStream(
                     new FileOutputStream(tamper))) {
            java.util.Enumeration<? extends ZipEntry> en =
                    zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                zos.putNextEntry(new ZipEntry(e.getName()));
                byte[] body = zf.getInputStream(e).readAllBytes();
                if (e.getName().equals(PhoneMoveCore.SECRETS)) {
                    body = new String(body, StandardCharsets.UTF_8)
                            .replace("tok-422", "tok-XXX")
                            .getBytes(StandardCharsets.UTF_8);
                }
                zos.write(body);
                zos.closeEntry();
            }
        }
        boolean tamperRejected = false;
        try {
            PhoneMoveCore.inspect(tamper, false,
                    PhoneMoveCore.MAX_UNCOMPRESSED, null);
        } catch (java.io.IOException e) {
            tamperRejected = e.getMessage().contains("校验");
        }
        check("tampered pack rejected", tamperRejected, "tamper");

        // Legacy format-3 pack (old layout) still imports.
        File legacy = new File(dir, "legacy.zip");
        try (ZipOutputStream z = new ZipOutputStream(
                new FileOutputStream(legacy))) {
            Properties man = new Properties();
            man.setProperty("format", "3");
            man.setProperty("createdAt", "1766620800000");
            man.setProperty("appVersion", "4.1.9");
            man.setProperty("siteCount", "1");
            man.setProperty("site.0.id", "shop1");
            man.setProperty("site.0.name", "旧商城");
            addProps(z, "move-manifest.properties", man);
            Properties set = new Properties();
            set.setProperty("currentSiteId", "shop1");
            set.setProperty("pref.port", "Integer:9090");
            addProps(z, "settings.properties", set);
            Properties sec = new Properties();
            sec.setProperty("cloudflare_api_token", "old-tok");
            addProps(z, "secrets.properties", sec);
            z.putNextEntry(new ZipEntry("sites/shop1.zip"));
            Files.copy(siteZip.toPath(), z);
            z.closeEntry();
            z.putNextEntry(new ZipEntry("payqr/alipay.png"));
            z.write(new byte[]{9, 9});
            z.closeEntry();
        }
        PhoneMoveCore.Contents lc = PhoneMoveCore.inspect(legacy,
                false, PhoneMoveCore.MAX_UNCOMPRESSED, null);
        File legacyInner = new File(dir, "legacy-inner.zip");
        PhoneMoveCore.extractSite(legacy, lc, "shop1", legacyInner,
                null, new long[1], lc.totalBytes);
        check("legacy pack imports",
                lc.legacy && lc.format == 3 && lc.hasSecrets
                        && "old-tok".equals(lc.secrets.getProperty(
                                "cloudflare_api_token"))
                        && legacyInner.length() == siteZip.length()
                        && lc.payQrFiles == 1,
                lc.format + "/" + lc.legacy);

        // v4.2.4 regression: REAL legacy packs (format 2/3,
        // v4.1.6-v4.2.1) carry checksums.sha256 written by
        // BackupCore.checksumsText, whose first two lines are
        // "# ..." comments. v4.2.2 parsed the comments as file
        // entries, so every such pack failed import with
        // "少了文件". The user's 155 MB pack is one of these.
        for (int fmt : new int[]{1, 2, 3}) {
            File lp = new File(dir, "legacy-fmt" + fmt + ".zip");
            Map<String, String> sums = new LinkedHashMap<>();
            try (ZipOutputStream z = new ZipOutputStream(
                    new FileOutputStream(lp))) {
                Properties man = new Properties();
                man.setProperty("format", String.valueOf(fmt));
                man.setProperty("createdAt", "1766620800000");
                man.setProperty("appVersion", "4.1.9");
                man.setProperty("siteCount", "1");
                man.setProperty("site.0.id", "shop1");
                man.setProperty("site.0.name", "旧商城");
                sums.put("move-manifest.properties",
                        addPropsHash(z, "move-manifest.properties",
                                man));
                Properties set = new Properties();
                set.setProperty("currentSiteId", "shop1");
                sums.put("settings.properties",
                        addPropsHash(z, "settings.properties", set));
                if (fmt >= 3) {
                    Properties sec = new Properties();
                    sec.setProperty("cloudflare_api_token",
                            "old-tok");
                    sums.put("secrets.properties",
                            addPropsHash(z, "secrets.properties",
                                    sec));
                    sums.put("appdata/pay_outbox.txt",
                            addBytesHash(z, "appdata/pay_outbox.txt",
                                    "pending".getBytes(
                                            StandardCharsets.UTF_8)));
                }
                z.putNextEntry(new ZipEntry("sites/shop1.zip"));
                Files.copy(siteZip.toPath(), z);
                z.closeEntry();
                sums.put("sites/shop1.zip", BackupCore.sha256Hex(
                        Files.readAllBytes(siteZip.toPath())));
                sums.put("payqr/wechat.png",
                        addBytesHash(z, "payqr/wechat.png",
                                new byte[]{9, 9}));
                sums.put("phone-server-move.txt",
                        addBytesHash(z, "phone-server-move.txt",
                                "note".getBytes(
                                        StandardCharsets.UTF_8)));
                if (fmt >= 2) {
                    // Exact old writer output, comments included.
                    addBytesHash(z, "checksums.sha256",
                            BackupCore.checksumsText(sums)
                                    .getBytes(StandardCharsets.UTF_8));
                }
            }
            PhoneMoveCore.Contents fc = PhoneMoveCore.inspect(lp,
                    false, PhoneMoveCore.MAX_UNCOMPRESSED, null);
            check("legacy format " + fmt + " with real checksums",
                    fc.legacy && fc.format == fmt
                            && (fmt < 2 || fc.checksumVerified)
                            && fc.siteIds.equals(
                                    java.util.List.of("shop1"))
                            && (fmt < 3 || fc.hasSecrets),
                    fc.format + "/" + fc.checksumVerified);
            check("sniff legacy format " + fmt,
                    PhoneMoveCore.KIND_MOVE_ZIP.equals(
                            PhoneMoveCore.sniff(lp))
                            && PhoneMoveCore.KIND_MOVE_ZIP.equals(
                                    PhoneMoveCore.sniffStream(
                                            new java.io
                                                    .FileInputStream(
                                                            lp))),
                    PhoneMoveCore.sniff(lp));
            if (fmt == 3) {
                // Same pack, legacy PSMOVE1 encryption.
                File encLegacy = new File(dir, "legacy-fmt3.psmove");
                encryptLegacy(lp, encLegacy, "old-pass-419");
                check("legacy encrypted sniff",
                        PhoneMoveCore.isEncrypted(encLegacy)
                                && PhoneMoveCore.KIND_MOVE_ENCRYPTED
                                        .equals(PhoneMoveCore.sniff(
                                                encLegacy))
                                && PhoneMoveCore.KIND_MOVE_ENCRYPTED
                                        .equals(PhoneMoveCore
                                                .sniffStream(
                                                        new java.io
                                                                .FileInputStream(
                                                                        encLegacy))),
                        "sniff-enc");
                File opened = new File(dir, "legacy-fmt3-open.zip");
                PhoneMoveCore.openToZip(encLegacy, "old-pass-419",
                        opened, null);
                PhoneMoveCore.Contents ec = PhoneMoveCore.inspect(
                        opened, true,
                        PhoneMoveCore.MAX_UNCOMPRESSED, null);
                check("legacy encrypted pack imports",
                        ec.format == 3 && ec.checksumVerified
                                && ec.hasSecrets,
                        ec.format + "/" + ec.checksumVerified);
            }
        }

        // Wrong-entry guidance: what the user actually picked.
        File srcZip = new File(dir, "source.zip");
        try (ZipOutputStream z = new ZipOutputStream(
                new FileOutputStream(srcZip))) {
            z.putNextEntry(new ZipEntry("index.php"));
            z.write("<?php".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        File bakZip = new File(dir, "site-backup.zip");
        try (ZipOutputStream z = new ZipOutputStream(
                new FileOutputStream(bakZip))) {
            z.putNextEntry(new ZipEntry("meta.properties"));
            z.write("name=x".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("files/index.php"));
            z.write("<?php".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        check("sniff source/backup/not-zip",
                PhoneMoveCore.KIND_ZIP.equals(
                        PhoneMoveCore.sniff(srcZip))
                        && PhoneMoveCore.KIND_SITE_BACKUP.equals(
                                PhoneMoveCore.sniff(bakZip))
                        && PhoneMoveCore.KIND_NOT_ZIP.equals(
                                PhoneMoveCore.sniff(qr))
                        && PhoneMoveCore.kindRouteText(
                                PhoneMoveCore.KIND_MOVE_ZIP)
                                .contains("从旧手机导入"),
                PhoneMoveCore.sniff(bakZip));
        String srcMsg = "", bakMsg = "";
        try {
            PhoneMoveCore.inspect(srcZip, false,
                    PhoneMoveCore.MAX_UNCOMPRESSED, null);
        } catch (java.io.IOException e) { srcMsg = e.getMessage(); }
        try {
            PhoneMoveCore.inspect(bakZip, false,
                    PhoneMoveCore.MAX_UNCOMPRESSED, null);
        } catch (java.io.IOException e) { bakMsg = e.getMessage(); }
        check("not-move-pack messages route correctly",
                srcMsg.contains("上传源码")
                        && bakMsg.contains("备份 / 恢复"),
                srcMsg + " | " + bakMsg);

        // >100 MB pack streams end to end (user's pack is 155 MB).
        File hugeSite = new File(dir, "huge.zip");
        byte[] chunk = new byte[1024 * 1024];
        java.util.Random hrng = new java.util.Random(42);
        try (ZipOutputStream z = new ZipOutputStream(
                new FileOutputStream(hugeSite))) {
            z.setLevel(0);
            z.putNextEntry(new ZipEntry("files/blob.bin"));
            for (int i = 0; i < 105; i++) {
                hrng.nextBytes(chunk);
                z.write(chunk);
            }
            z.closeEntry();
        }
        File hugePack = new File(dir,
                "move-pack-20261230-1000.zip");
        long hugeSiteLen = hugeSite.length();
        try (OutputStream os = new FileOutputStream(hugePack)) {
            PhoneMoveCore.write(os, bundle(hugeSite, qr, outbox),
                    "", null);
        }
        hugeSite.delete();
        long hugePackLen = hugePack.length();
        boolean hugeSniff = PhoneMoveCore.KIND_MOVE_ZIP.equals(
                PhoneMoveCore.sniff(hugePack));
        File hugeOpen = new File(dir, "huge-open.zip");
        PhoneMoveCore.openToZip(hugePack, "", hugeOpen, null);
        hugePack.delete();
        PhoneMoveCore.Contents hc = PhoneMoveCore.inspect(hugeOpen,
                false, PhoneMoveCore.MAX_UNCOMPRESSED, null);
        File hugeInner = new File(dir, "huge-inner.zip");
        PhoneMoveCore.extractSite(hugeOpen, hc, "shop1", hugeInner,
                null, new long[1], hc.totalBytes);
        check("105MB pack roundtrip",
                hugePackLen > 100L * 1024 * 1024
                        && hc.checksumVerified
                        && hugeInner.length() == hugeSiteLen
                        && hugeSniff,
                hugePackLen + "/" + hugeInner.length() + "/" + hugeSiteLen
                        + "/" + hc.checksumVerified + "/" + hugeSniff);
        hugeOpen.delete();
        hugeInner.delete();

        // Big site streams (12 MB incompressible), plain+encrypted.
        File bigSite = new File(dir, "big.zip");
        byte[] rnd = new byte[1024 * 1024];
        java.util.Random rng = new java.util.Random(7);
        try (ZipOutputStream z = new ZipOutputStream(
                new FileOutputStream(bigSite))) {
            z.putNextEntry(new ZipEntry("files/blob.bin"));
            for (int i = 0; i < 12; i++) {
                rng.nextBytes(rnd);
                z.write(rnd);
            }
            z.closeEntry();
        }
        boolean bigOk = true;
        for (String pw : new String[]{"", "big-pass-422"}) {
            File pack = new File(dir, pw.isEmpty()
                    ? "big.zip.pack" : "big.psmove");
            PhoneMoveCore.Bundle b = bundle(bigSite, null, null);
            try (OutputStream os = new FileOutputStream(pack)) {
                PhoneMoveCore.write(os, b, pw, null);
            }
            File zip = new File(dir, "big-open-" + pack.getName());
            PhoneMoveCore.openToZip(pack, pw, zip, null);
            PhoneMoveCore.Contents c = PhoneMoveCore.inspect(zip,
                    !pw.isEmpty(), PhoneMoveCore.MAX_UNCOMPRESSED,
                    null);
            File inner = new File(dir, "big-inner-" + pack.getName());
            PhoneMoveCore.extractSite(zip, c, "shop1", inner, null,
                    new long[1], c.totalBytes);
            bigOk &= c.checksumVerified
                    && inner.length() == bigSite.length();
        }
        check("big pack streams plain+encrypted", bigOk, "big");

        // Cancel stops packing.
        BackupCore.Progress cancelled = new BackupCore.Progress() {
            public void onProgress(String s, long d, long t) { }
            public boolean isCancelled() { return true; }
        };
        boolean cancelOk = false;
        try (OutputStream os = new FileOutputStream(
                new File(dir, "cancel.zip"))) {
            PhoneMoveCore.write(os, bundle(bigSite, null, null), "",
                    cancelled);
        } catch (java.io.IOException e) {
            cancelOk = e.getMessage().contains("已取消");
        }
        check("cancel stops packing", cancelOk, "cancel");

        // Old code is gone; new wiring present.
        String base = "app/src/main/java/com/phoneserver/app/";
        check("old move code deleted",
                !Files.exists(Path.of(base + "MigrationManager.java"))
                        && !Files.exists(Path.of(base
                                + "core/MigrationCore.java")),
                "old-files");
        String mgr = Files.readString(Path.of(
                base + "PhoneMoveManager.java"));
        String main = Files.readString(Path.of(
                base + "MainActivity.java"));
        String core = Files.readString(Path.of(
                base + "core/PhoneMoveCore.java"));
        check("new move wiring",
                mgr.contains("SecureStore.exportAll")
                        && mgr.contains("SecureStore.importAll")
                        && mgr.contains("restoreKeepingId")
                        && mgr.contains("autoResume")
                        && mgr.contains("FreeDomainSync")
                        && mgr.contains("PayHeal.ensureConnected")
                        && main.contains("buildPhoneMoveCard")
                        && main.contains("plainWarning")
                        && main.contains("我知道风险，继续打包")
                        && main.contains("pickedInfo")
                        && main.contains("sniffStream")
                        && core.contains("startsWith(\"#\")")
                        && !main.contains("Migration")
                        && !core.contains("readAllBytes"),
                "wiring");
        String manifest = Files.readString(Path.of(
                "app/src/main/AndroidManifest.xml"));
        check("version 5.1.1/102",
                manifest.contains("android:versionName=\"5.1.1\"")
                        && manifest.contains(
                                "android:versionCode=\"103\""),
                "version");
        check("copy plain language",
                PhoneMoveCore.intro().contains("搬家包")
                        && PhoneMoveCore.plainWarning()
                                .contains("明文")
                        && PhoneMoveCore.fileName(1766620800000L, true)
                                .endsWith(".psmove"),
                "copy");

        System.out.println("\n结果: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static String addBytesHash(ZipOutputStream z, String name,
                               byte[] body) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        z.write(body);
        z.closeEntry();
        return BackupCore.sha256Hex(body);
    }

    static String addPropsHash(ZipOutputStream z, String name,
                               Properties p) throws Exception {
        java.io.ByteArrayOutputStream mb =
                new java.io.ByteArrayOutputStream();
        try (java.io.Writer w = new java.io.OutputStreamWriter(mb,
                StandardCharsets.UTF_8)) {
            p.store(w, "legacy");
        }
        return addBytesHash(z, name, mb.toByteArray());
    }

    /** PSMOVE1 encryption exactly as pre-v4.2.2 versions wrote. */
    static void encryptLegacy(File zip, File out, String password)
            throws Exception {
        byte[] salt = new byte[16], iv = new byte[12];
        new java.security.SecureRandom().nextBytes(salt);
        new java.security.SecureRandom().nextBytes(iv);
        javax.crypto.spec.PBEKeySpec spec =
                new javax.crypto.spec.PBEKeySpec(
                        password.toCharArray(), salt, 120_000, 256);
        byte[] raw = javax.crypto.SecretKeyFactory
                .getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();
        javax.crypto.Cipher cipher = javax.crypto.Cipher
                .getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
                new javax.crypto.spec.SecretKeySpec(raw, "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, iv));
        try (OutputStream os = new FileOutputStream(out)) {
            os.write("PSMOVE1\n".getBytes(StandardCharsets.UTF_8));
            os.write(salt);
            os.write(iv);
            os.write(cipher.doFinal(
                    Files.readAllBytes(zip.toPath())));
        }
    }

    static void addProps(ZipOutputStream z, String name,
                         Properties p) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        java.io.ByteArrayOutputStream mb =
                new java.io.ByteArrayOutputStream();
        try (java.io.Writer w = new java.io.OutputStreamWriter(mb,
                StandardCharsets.UTF_8)) {
            p.store(w, "legacy");
        }
        z.write(mb.toByteArray());
        z.closeEntry();
    }
}
