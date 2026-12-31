import com.phoneserver.app.core.SiteIconCore;
import com.phoneserver.app.core.SiteStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * v4.2.0 网站图标 tests: favicon discovery order, manual-icon
 * priority/delete, ICO parsing (PNG + DIB entries, largest
 * wins, corrupt input falls back), SVG embedded-raster
 * extraction, path-traversal refusal, and the manual icon
 * riding along in a whole-site backup + restore.
 */
public class TestSiteIcon {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name);
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name + " :: " + detail);
        }
    }

    // 1x1 transparent PNG.
    private static final byte[] PNG_1PX = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8"
                    + "Xw8AAwMCAO+ip1sAAAAASUVORK5CYII=");

    private static File write(File dir, String name, byte[] bytes)
            throws Exception {
        File f = new File(dir, name);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(bytes);
        }
        return f;
    }

    private static File write(File dir, String name, String text)
            throws Exception {
        return write(dir, name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static String firstName(List<File> files) {
        return files.isEmpty() ? "<none>" : files.get(0).getName();
    }

    /** Build an ICO with the given entries (w,h,bitCount,bytes). */
    private static byte[] buildIco(int[][] dims, byte[][] images)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU16(out, 0);
        writeU16(out, 1);
        writeU16(out, images.length);
        int offset = 6 + images.length * 16;
        for (int i = 0; i < images.length; i++) {
            out.write(dims[i][0] >= 256 ? 0 : dims[i][0]);
            out.write(dims[i][1] >= 256 ? 0 : dims[i][1]);
            out.write(0);
            out.write(0);
            writeU16(out, 1);
            writeU16(out, dims[i][2]);
            writeU32(out, images[i].length);
            writeU32(out, offset);
            offset += images[i].length;
        }
        for (byte[] img : images) out.write(img);
        return out.toByteArray();
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >> 8) & 0xFF));
        out.write((int) ((v >> 16) & 0xFF));
        out.write((int) ((v >> 24) & 0xFF));
    }

    /** 2x2 32bpp DIB: top row red/green, bottom blue/white. */
    private static byte[] dib2x2() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU32(out, 40);      // header size
        writeU32(out, 2);       // width
        writeU32(out, 4);       // height x2 (XOR+AND)
        writeU16(out, 1);       // planes
        writeU16(out, 32);      // bpp
        writeU32(out, 0);       // compression
        writeU32(out, 0);       // image size
        writeU32(out, 0);
        writeU32(out, 0);
        writeU32(out, 0);       // colours used
        writeU32(out, 0);
        // XOR mask, bottom-up BGRA rows, each row padded to 4B
        // (2px * 4B = 8B, already aligned).
        // bottom row: blue, white
        out.write(new byte[]{(byte) 255, 0, 0, (byte) 255});
        out.write(new byte[]{(byte) 255, (byte) 255, (byte) 255,
                (byte) 255});
        // top row: red, green
        out.write(new byte[]{0, 0, (byte) 255, (byte) 255});
        out.write(new byte[]{0, (byte) 255, 0, (byte) 255});
        // AND mask: 2 rows x 4 bytes, all zero (opaque).
        out.write(new byte[8]);
        return out.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("site-icon-test");
        File files = new File(tmp.toFile(), "files");
        File data = new File(tmp.toFile(), "data");
        files.mkdirs();
        data.mkdirs();

        // ---- no icon anywhere -> empty (default icon) ----
        check("v4.2.0 no icon -> no candidates",
                SiteIconCore.candidates(files, data, "").isEmpty());

        // ---- root favicon.ico discovered ----
        byte[] icoPng = buildIco(
                new int[][]{{16, 16, 32}, {32, 32, 32}},
                new byte[][]{PNG_1PX, PNG_1PX});
        write(files, "favicon.ico", icoPng);
        List<File> c = SiteIconCore.candidates(files, data, "");
        check("v4.2.0 root favicon.ico found",
                "favicon.ico".equals(firstName(c)), firstName(c));

        // ---- apple-touch-icon.png beats favicon.ico ----
        write(files, "apple-touch-icon.png", PNG_1PX);
        c = SiteIconCore.candidates(files, data, "");
        check("v4.2.0 apple-touch-icon preferred over ico",
                "apple-touch-icon.png".equals(firstName(c)),
                firstName(c));

        // ---- link rel=icon in index.html beats root names ----
        write(files, "img/my-logo.png", PNG_1PX);
        write(files, "index.html",
                "<html><head>"
                        + "<link rel=\"stylesheet\" href=\"style.css\">"
                        + "<link rel=\"icon\" type=\"image/png\" "
                        + "sizes=\"32x32\" href=\"img/my-logo.png?v=2\">"
                        + "<link rel=\"apple-touch-icon\" "
                        + "href=\"/touch.png\">"
                        + "</head><body>hi</body></html>");
        write(files, "touch.png", PNG_1PX);
        c = SiteIconCore.candidates(files, data, "");
        check("v4.2.0 apple-touch-icon link first, root-relative",
                "touch.png".equals(firstName(c)), firstName(c));
        check("v4.2.0 icon link second, query stripped",
                c.size() > 1
                        && "my-logo.png".equals(c.get(1).getName()),
                String.valueOf(c));

        // ---- external / data / traversal hrefs refused ----
        File files2 = new File(tmp.toFile(), "files2");
        files2.mkdirs();
        write(files2, "index.html",
                "<link rel=\"icon\" href=\"https://evil.example/x.png\">"
                        + "<link rel=\"icon\" href=\"data:image/png,"
                        + "base64,AAAA\">"
                        + "<link rel=\"icon\" href=\"../outside.png\">"
                        + "<link rel=\"icon\" href=\"//cdn.example/y.png\">");
        write(tmp.toFile(), "outside.png", PNG_1PX);
        check("v4.2.0 external/data/traversal icon hrefs refused",
                SiteIconCore.candidates(files2, data, "").isEmpty());

        // ---- manifest icons, largest first ----
        File files3 = new File(tmp.toFile(), "files3");
        files3.mkdirs();
        write(files3, "icon-192.png", PNG_1PX);
        write(files3, "icon-512.png", PNG_1PX);
        write(files3, "manifest.json",
                "{\"name\":\"x\",\"icons\":["
                        + "{\"src\":\"icon-192.png\","
                        + "\"sizes\":\"192x192\",\"type\":\"image/png\"},"
                        + "{\"src\":\"icon-512.png\","
                        + "\"sizes\":\"512x512\",\"type\":\"image/png\"}"
                        + "]}");
        c = SiteIconCore.candidates(files3, data, "");
        check("v4.2.0 manifest icon largest first",
                "icon-512.png".equals(firstName(c)), firstName(c));

        // ---- common subdir favicon ----
        File files4 = new File(tmp.toFile(), "files4");
        files4.mkdirs();
        write(files4, "static/favicon.png", PNG_1PX);
        c = SiteIconCore.candidates(files4, data, "");
        check("v4.2.0 static/favicon.png found",
                "favicon.png".equals(firstName(c)), firstName(c));

        // ---- manual icon beats everything, delete falls back ----
        File manualDir = SiteIconCore.manualDir(data);
        write(manualDir, "custom.png", PNG_1PX);
        c = SiteIconCore.candidates(files, data, "");
        check("v4.2.0 manual icon first",
                "custom.png".equals(firstName(c))
                        && SiteIconCore.sourceOf(c.get(0), data)
                                == SiteIconCore.Source.MANUAL,
                firstName(c));
        check("v4.2.0 hasManualIcon", SiteIconCore.hasManualIcon(data));
        check("v4.2.0 deleteManualIcon removes",
                SiteIconCore.deleteManualIcon(data)
                        && !SiteIconCore.hasManualIcon(data));
        c = SiteIconCore.candidates(files, data, "");
        check("v4.2.0 after delete falls back to site icon",
                "touch.png".equals(firstName(c)), firstName(c));

        // ---- ICO parsing: largest PNG entry ----
        SiteIconCore.IcoEntry largest =
                SiteIconCore.largestIcoEntry(icoPng);
        check("v4.2.0 ico largest entry is 32px PNG",
                largest != null && largest.width == 32 && largest.png);
        byte[] extracted = SiteIconCore.largestIcoImage(icoPng);
        check("v4.2.0 ico PNG bytes extracted",
                extracted != null
                        && java.util.Arrays.equals(extracted, PNG_1PX));

        // ---- ICO DIB entry -> ARGB pixels ----
        byte[] icoDib = buildIco(new int[][]{{2, 2, 32}},
                new byte[][]{dib2x2()});
        SiteIconCore.ArgbImage img = SiteIconCore.icoDibToArgb(icoDib);
        check("v4.2.0 ico DIB decoded 2x2",
                img != null && img.width == 2 && img.height == 2);
        check("v4.2.0 ico DIB pixels top-left red, bottom-right white",
                img != null
                        && img.pixels[0] == 0xFFFF0000
                        && img.pixels[1] == 0xFF00FF00
                        && img.pixels[2] == 0xFF0000FF
                        && img.pixels[3] == 0xFFFFFFFF,
                img == null ? "null"
                        : Integer.toHexString(img.pixels[0]));

        // ---- corrupt ICO / SVG fall back, never throw ----
        check("v4.2.0 corrupt ico -> null",
                SiteIconCore.largestIcoEntry(
                        new byte[]{0, 0, 1, 0, 9, 9, 1, 2}) == null
                        && SiteIconCore.icoDibToArgb(
                                "not an ico".getBytes(
                                        StandardCharsets.UTF_8))
                                == null
                        && SiteIconCore.largestIcoEntry(null) == null);
        String svgPlain = "<svg xmlns=\"http://www.w3.org/2000/svg\" "
                + "viewBox=\"0 0 10 10\"><rect width=\"10\" "
                + "height=\"10\" fill=\"red\"/></svg>";
        check("v4.2.0 pure-vector svg -> null (fallback)",
                SiteIconCore.svgEmbeddedRaster(
                        svgPlain.getBytes(StandardCharsets.UTF_8))
                        == null);
        String svgEmbedded = "<svg xmlns=\"http://www.w3.org/2000/svg\">"
                + "<image href=\"data:image/png;base64,"
                + Base64.getEncoder().encodeToString(PNG_1PX)
                + "\"/></svg>";
        byte[] raster = SiteIconCore.svgEmbeddedRaster(
                svgEmbedded.getBytes(StandardCharsets.UTF_8));
        check("v4.2.0 svg embedded raster extracted",
                raster != null
                        && java.util.Arrays.equals(raster, PNG_1PX));
        check("v4.2.0 sniff ico/svg formats",
                "ico".equals(SiteIconCore.sniffFormat(icoPng,
                        "favicon.ico"))
                        && "svg".equals(SiteIconCore.sniffFormat(
                                svgPlain.getBytes(
                                        StandardCharsets.UTF_8),
                                "favicon.svg"))
                        && "png".equals(SiteIconCore.sniffFormat(
                                PNG_1PX, "x.png")));

        // ---- manual icon rides in whole-site backup + restore ----
        Path base = Files.createTempDirectory("site-icon-backup");
        SiteStore store = new SiteStore(base.toFile());
        SiteStore.Site site = store.createSampleSite();
        check("v4.2.0 sample site for backup test", site != null);
        write(SiteIconCore.manualDir(site.dataDir), "custom.png",
                PNG_1PX);
        File backup = new File(base.toFile(), "backup.zip");
        try (FileOutputStream os = new FileOutputStream(backup)) {
            store.exportSiteZip(site, os);
        }
        boolean inZip = false;
        try (ZipFile zf = new ZipFile(backup)) {
            ZipEntry e = zf.getEntry("data/siteicon/custom.png");
            inZip = e != null && e.getSize() == PNG_1PX.length;
        }
        check("v4.2.0 manual icon inside whole-site backup zip",
                inZip);
        SiteStore.RestoreResult restored =
                store.restoreBackupZip(backup, null);
        check("v4.2.0 manual icon restored from backup",
                restored.site != null
                        && SiteIconCore.hasManualIcon(
                                restored.site.dataDir));

        // ---- UI wiring + version ----
        String main = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/"
                        + "MainActivity.java"),
                StandardCharsets.UTF_8);
        String uiKit = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/UiKit.java"),
                StandardCharsets.UTF_8);
        String manifest = Files.readString(Path.of(
                "app/src/main/AndroidManifest.xml"),
                StandardCharsets.UTF_8);
        check("v4.2.0 hero + list + settings icon wiring",
                main.contains("updateHeroSiteIcon")
                        && main.contains("\"网站图标\"")
                        && main.contains("\"上传网站图标\"")
                        && main.contains("REQ_PICK_SITE_ICON")
                        && main.contains("confirmDeleteSiteIcon")
                        && uiKit.contains("setSiteIcon")
                        && manifest.contains(
                                "android:versionName=\"6.8.0\"")
                        && manifest.contains(
                                "android:versionCode=\"143\""));

        System.out.println("TestSiteIcon: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
