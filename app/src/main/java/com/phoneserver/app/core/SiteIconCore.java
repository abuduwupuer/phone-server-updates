package com.phoneserver.app.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v4.2.0 网站图标 pure logic (no Android APIs, desktop-testable).
 *
 * Priority for a site's icon, highest first:
 *   1. 手动上传的图标: data/siteicon/custom.{png,jpg,webp,gif}
 *      (data/ is never served, survives 换新源码, and rides along
 *      in 整站备份 / 自动快照 / 换手机搬家包 because those all pack
 *      the whole data/ tree)
 *   2. 网站自己的图标: <link rel="icon"/apple-touch-icon> in the
 *      index page, web-app-manifest icons, then the usual file
 *      names in the site root and common asset folders
 *      (favicon.ico/png/svg, apple-touch-icon.png, ...)
 *   3. 都没有: caller shows the default 手机服务器 icon.
 *
 * candidates() returns the ordered list; the Android layer tries
 * each in turn until one decodes, so a corrupt favicon or an SVG
 * with no embedded raster falls through instead of blanking.
 *
 * ICO decoding lives here too: parse the directory, take the
 * largest entry; a PNG entry is handed back as-is, a BMP/DIB
 * entry is converted to ARGB pixels (32/24/8bpp). Anything we
 * cannot parse returns null -- never throws on bad input.
 *
 * SVG: only the simple case is handled -- an embedded
 * data:image/...;base64 raster is extracted. A pure-vector SVG
 * returns null and the caller falls back. No crash either way.
 */
public final class SiteIconCore {

    /** Folder under the site's dataDir holding the manual icon. */
    public static final String MANUAL_DIR_NAME = "siteicon";
    public static final String MANUAL_BASE_NAME = "custom";
    public static final String[] MANUAL_EXTS =
            {"png", "jpg", "webp", "gif"};

    /** Auto-discovered icons bigger than this are skipped (a real
        favicon is never 5 MB; something else is going on). */
    public static final long MAX_AUTO_ICON_BYTES = 5L * 1024 * 1024;
    /** Index pages are only scanned this far for <link> tags. */
    static final int MAX_INDEX_SCAN_BYTES = 512 * 1024;
    static final int MAX_MANIFEST_SCAN_BYTES = 256 * 1024;
    static final int MAX_SVG_SCAN_BYTES = 2 * 1024 * 1024;

    public enum Source { MANUAL, AUTO, NONE }

    private SiteIconCore() { }

    // ---- manual icon -------------------------------------------------

    public static File manualDir(File dataDir) {
        return dataDir == null ? null
                : new File(dataDir, MANUAL_DIR_NAME);
    }

    /** The manual icon file if one was uploaded, else null. */
    public static File manualIconFile(File dataDir) {
        File dir = manualDir(dataDir);
        if (dir == null) return null;
        for (String ext : MANUAL_EXTS) {
            File f = new File(dir, MANUAL_BASE_NAME + "." + ext);
            if (f.isFile() && f.length() > 0) return f;
        }
        return null;
    }

    public static boolean hasManualIcon(File dataDir) {
        return manualIconFile(dataDir) != null;
    }

    /** Remove every manual-icon variant. True when one was removed. */
    public static boolean deleteManualIcon(File dataDir) {
        File dir = manualDir(dataDir);
        if (dir == null) return false;
        boolean removed = false;
        for (String ext : MANUAL_EXTS) {
            File f = new File(dir, MANUAL_BASE_NAME + "." + ext);
            if (f.isFile() && f.delete()) removed = true;
        }
        return removed;
    }

    // ---- candidate discovery ------------------------------------------

    /**
     * Ordered icon candidates for a site: manual first, then the
     * site's own favicon locations. Empty = show the default icon.
     * indexFile is the site's configured 首页文件 (may be null/"").
     */
    public static List<File> candidates(File filesDir, File dataDir,
                                        String indexFile) {
        List<File> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        File manual = manualIconFile(dataDir);
        if (manual != null) addCandidate(out, seen, manual, true);
        if (filesDir != null && filesDir.isDirectory()) {
            for (File f : autoCandidates(filesDir, indexFile)) {
                addCandidate(out, seen, f, false);
            }
        }
        return out;
    }

    /** Where the shown icon comes from, by candidate position. */
    public static Source sourceOf(File chosen, File dataDir) {
        if (chosen == null) return Source.NONE;
        File manual = manualIconFile(dataDir);
        if (manual != null
                && manual.getAbsolutePath()
                        .equals(chosen.getAbsolutePath())) {
            return Source.MANUAL;
        }
        return Source.AUTO;
    }

    public static String sourceLabel(Source s) {
        switch (s) {
            case MANUAL: return "手动上传的网站图标";
            case AUTO: return "网站自己的图标（favicon）";
            default: return "默认手机服务器图标";
        }
    }

    private static void addCandidate(List<File> out, Set<String> seen,
                                     File f, boolean manual) {
        if (f == null || !f.isFile()) return;
        long len = f.length();
        if (len <= 0) return;
        if (!manual && len > MAX_AUTO_ICON_BYTES) return;
        String key;
        try {
            key = f.getCanonicalPath();
        } catch (Exception e) {
            key = f.getAbsolutePath();
        }
        if (seen.add(key)) out.add(f);
    }

    /** The site's own icon files, best first. */
    static List<File> autoCandidates(File filesDir, String indexFile) {
        List<File> out = new ArrayList<>();
        // 1. <link rel="icon"> in the index page: the site author
        //    said exactly which file is the icon.
        for (String href : indexIconHrefs(filesDir, indexFile)) {
            File f = resolveInside(filesDir, href);
            if (f != null) out.add(f);
        }
        // 2. Web app manifest icons (usually the big PNGs).
        for (String src : manifestIconSrcs(filesDir)) {
            File f = resolveInside(filesDir, src);
            if (f != null) out.add(f);
        }
        // 3. Usual names in the root. Raster before ico before
        //    svg: a PNG decodes everywhere, ico needs our parser,
        //    svg only works with an embedded raster.
        String[] rootNames = {
            "apple-touch-icon.png",
            "apple-touch-icon-precomposed.png",
            "android-chrome-512x512.png",
            "android-chrome-192x192.png",
            "favicon.png",
            "favicon-32x32.png",
            "favicon-16x16.png",
            "icon.png",
            "favicon.ico",
            "icon.ico",
            "favicon.jpg",
            "favicon.webp",
            "favicon.gif",
            "favicon.svg",
            "icon.svg",
            "logo.png",
            "logo.ico",
        };
        for (String name : rootNames) out.add(new File(filesDir, name));
        // 4. Same idea in the folders frameworks put assets in.
        String[] subDirs = {"assets", "static", "public", "img",
                "images", "favicon", "icons"};
        String[] subNames = {"favicon.ico", "favicon.png",
                "apple-touch-icon.png", "icon.png", "favicon.svg",
                "logo.png"};
        for (String dir : subDirs) {
            for (String name : subNames) {
                out.add(new File(new File(filesDir, dir), name));
            }
        }
        // Keep only real files, de-duplicated, order preserved.
        List<File> real = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (File f : out) addCandidate(real, seen, f, false);
        return real;
    }

    /**
     * Resolve an href/src from the site's own markup to a file
     * inside filesDir. External URLs, data: URIs and paths that
     * escape the site root are refused (null).
     */
    static File resolveInside(File filesDir, String href) {
        if (filesDir == null || href == null) return null;
        String h = href.trim();
        if (h.isEmpty()) return null;
        String lower = h.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("//") || lower.startsWith("data:")
                || lower.startsWith("javascript:")
                || lower.startsWith("blob:")) {
            return null;
        }
        int cut = h.length();
        int q = h.indexOf('?');
        if (q >= 0) cut = Math.min(cut, q);
        int hash = h.indexOf('#');
        if (hash >= 0) cut = Math.min(cut, hash);
        h = h.substring(0, cut).trim();
        if (h.isEmpty()) return null;
        try {
            h = java.net.URLDecoder.decode(h, "UTF-8");
        } catch (Exception ignored) { }
        // Root-relative and relative both resolve from the site
        // root: index pages live at the root in this app, and a
        // leading ../ that stays inside is normalised by the
        // canonical check below.
        while (h.startsWith("/")) h = h.substring(1);
        while (h.startsWith("./")) h = h.substring(2);
        if (h.isEmpty()) return null;
        File f = new File(filesDir, h);
        try {
            String root = filesDir.getCanonicalPath();
            String path = f.getCanonicalPath();
            if (!path.equals(root)
                    && !path.startsWith(root + File.separator)) {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        return f;
    }

    private static final Pattern LINK_TAG = Pattern.compile(
            "<link\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR = Pattern.compile(
            "(rel|href|sizes|type)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'"
                    + "|([^\\s>]+))",
            Pattern.CASE_INSENSITIVE);

    /**
     * Icon hrefs from the index page, best first: apple-touch-icon
     * (big PNG) before plain icon, larger declared sizes before
     * smaller, raster before svg.
     */
    static List<String> indexIconHrefs(File filesDir, String indexFile) {
        List<String> names = new ArrayList<>();
        if (indexFile != null && !indexFile.trim().isEmpty()) {
            names.add(indexFile.trim());
        }
        for (String n : new String[]{"index.html", "index.htm",
                "index.php", "default.html", "home.html"}) {
            if (!names.contains(n)) names.add(n);
        }
        for (String name : names) {
            File f = resolveInside(filesDir, name);
            if (f == null || !f.isFile()) continue;
            String html = readTextCapped(f, MAX_INDEX_SCAN_BYTES);
            if (html == null) continue;
            List<String[]> found = new ArrayList<>(); // href, score
            Matcher tags = LINK_TAG.matcher(html);
            while (tags.find()) {
                String tag = tags.group();
                String rel = "", href = "", sizes = "", type = "";
                Matcher attrs = ATTR.matcher(tag);
                while (attrs.find()) {
                    String key = attrs.group(1).toLowerCase(Locale.ROOT);
                    String val = attrs.group(2) != null ? attrs.group(2)
                            : attrs.group(3) != null ? attrs.group(3)
                            : attrs.group(4);
                    if (val == null) val = "";
                    switch (key) {
                        case "rel": rel = val; break;
                        case "href": href = val; break;
                        case "sizes": sizes = val; break;
                        case "type": type = val; break;
                        default: break;
                    }
                }
                String r = rel.toLowerCase(Locale.ROOT);
                boolean isIcon = r.contains("icon")
                        && !r.contains("mask-icon");
                if (!isIcon || href.trim().isEmpty()) continue;
                int score = 0;
                if (r.contains("apple-touch-icon")) score += 400;
                score += Math.min(300, declaredSize(sizes));
                String hl = href.toLowerCase(Locale.ROOT);
                if (hl.contains(".png")) score += 60;
                else if (hl.contains(".ico")) score += 40;
                else if (hl.contains(".jpg") || hl.contains(".jpeg")
                        || hl.contains(".webp")) score += 30;
                else if (hl.contains(".svg")
                        || type.toLowerCase(Locale.ROOT)
                                .contains("svg")) score -= 100;
                found.add(new String[]{href.trim(),
                        String.valueOf(score)});
            }
            if (!found.isEmpty()) {
                found.sort((a, b) -> Integer.compare(
                        Integer.parseInt(b[1]), Integer.parseInt(a[1])));
                List<String> hrefs = new ArrayList<>();
                for (String[] e : found) hrefs.add(e[0]);
                return hrefs;
            }
        }
        return new ArrayList<>();
    }

    /** Largest N from a sizes="16x16 32x32" attribute, else 0. */
    static int declaredSize(String sizes) {
        if (sizes == null) return 0;
        int best = 0;
        Matcher m = Pattern.compile("(\\d+)\\s*x\\s*(\\d+)")
                .matcher(sizes);
        while (m.find()) {
            try {
                best = Math.max(best, Integer.parseInt(m.group(1)));
            } catch (NumberFormatException ignored) { }
        }
        return best;
    }

    private static final Pattern MANIFEST_ICON = Pattern.compile(
            "\"src\"\\s*:\\s*\"([^\"]+)\"[^}]*?\"sizes\"\\s*:\\s*"
                    + "\"([^\"]*)\"|\"sizes\"\\s*:\\s*\"([^\"]*)\""
                    + "[^}]*?\"src\"\\s*:\\s*\"([^\"]+)\"");

    /** Icon srcs from manifest.json / site.webmanifest, big first. */
    static List<String> manifestIconSrcs(File filesDir) {
        for (String name : new String[]{"manifest.json",
                "site.webmanifest", "manifest.webmanifest"}) {
            File f = new File(filesDir, name);
            if (!f.isFile()) continue;
            String json = readTextCapped(f, MAX_MANIFEST_SCAN_BYTES);
            if (json == null || !json.contains("icons")) continue;
            List<String[]> found = new ArrayList<>();
            Matcher m = MANIFEST_ICON.matcher(json);
            while (m.find()) {
                String src = m.group(1) != null ? m.group(1)
                        : m.group(4);
                String sizes = m.group(2) != null ? m.group(2)
                        : m.group(3);
                if (src == null || src.trim().isEmpty()) continue;
                int score = Math.min(512, declaredSize(sizes));
                if (src.toLowerCase(Locale.ROOT).contains(".svg")) {
                    score -= 200;
                }
                found.add(new String[]{src.trim(),
                        String.valueOf(score)});
            }
            if (!found.isEmpty()) {
                found.sort((a, b) -> Integer.compare(
                        Integer.parseInt(b[1]), Integer.parseInt(a[1])));
                List<String> srcs = new ArrayList<>();
                for (String[] e : found) srcs.add(e[0]);
                return srcs;
            }
        }
        return new ArrayList<>();
    }

    static String readTextCapped(File f, int cap) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[Math.min(cap,
                    (int) Math.max(1, Math.min(f.length(), cap)))];
            int got = 0;
            while (got < buf.length) {
                int n = in.read(buf, got, buf.length - got);
                if (n < 0) break;
                got += n;
            }
            return new String(buf, 0, got, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    public static byte[] readBytesCapped(File f, long cap) {
        if (f == null || !f.isFile() || f.length() > cap) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int got = 0;
            while (got < buf.length) {
                int n = in.read(buf, got, buf.length - got);
                if (n < 0) break;
                got += n;
            }
            if (got != buf.length) {
                byte[] trimmed = new byte[got];
                System.arraycopy(buf, 0, trimmed, 0, got);
                return trimmed;
            }
            return buf;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- format sniffing ----------------------------------------------

    /** "png"/"jpg"/"gif"/"webp"/"ico"/"svg"/"" from magic bytes,
        falling back to the file name for svg/ico. */
    public static String sniffFormat(byte[] head, String fileName) {
        String ext = ImageCore.sniffExt(head);
        if (!ext.isEmpty()) return ext;
        if (head != null && head.length >= 4
                && head[0] == 0 && head[1] == 0
                && (head[2] == 1 || head[2] == 2) && head[3] == 0) {
            return "ico";
        }
        if (head != null && head.length > 0) {
            String text = new String(head, 0,
                    Math.min(head.length, 1024),
                    StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            if (text.contains("<svg")) return "svg";
        }
        if (fileName != null) {
            String n = fileName.toLowerCase(Locale.ROOT);
            if (n.endsWith(".ico")) return "ico";
            if (n.endsWith(".svg")) return "svg";
        }
        return "";
    }

    // ---- ICO ------------------------------------------------------------

    public static final class IcoEntry {
        public int width;
        public int height;
        public int bitCount;
        public int bytesInRes;
        public int imageOffset;
        public boolean png;
    }

    /** Parse an ICO directory. Empty list on anything malformed. */
    public static List<IcoEntry> parseIco(byte[] data) {
        List<IcoEntry> out = new ArrayList<>();
        try {
            if (data == null || data.length < 6) return out;
            int reserved = u16(data, 0);
            int type = u16(data, 2);
            int count = u16(data, 4);
            if (reserved != 0 || (type != 1 && type != 2)
                    || count <= 0 || count > 256) {
                return out;
            }
            if (data.length < 6 + count * 16) return out;
            for (int i = 0; i < count; i++) {
                int off = 6 + i * 16;
                IcoEntry e = new IcoEntry();
                e.width = data[off] & 0xFF;
                if (e.width == 0) e.width = 256;
                e.height = data[off + 1] & 0xFF;
                if (e.height == 0) e.height = 256;
                e.bitCount = u16(data, off + 6);
                e.bytesInRes = (int) u32(data, off + 8);
                e.imageOffset = (int) u32(data, off + 12);
                if (e.bytesInRes <= 0 || e.imageOffset < 0
                        || (long) e.imageOffset + e.bytesInRes
                                > data.length) {
                    continue;
                }
                e.png = e.bytesInRes >= 8
                        && (data[e.imageOffset] & 0xFF) == 0x89
                        && data[e.imageOffset + 1] == 'P'
                        && data[e.imageOffset + 2] == 'N'
                        && data[e.imageOffset + 3] == 'G';
                out.add(e);
            }
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
        return out;
    }

    /** The largest entry (area, then bit depth), or null. */
    public static IcoEntry largestIcoEntry(byte[] data) {
        IcoEntry best = null;
        for (IcoEntry e : parseIco(data)) {
            if (best == null
                    || (long) e.width * e.height
                            > (long) best.width * best.height
                    || ((long) e.width * e.height
                                    == (long) best.width * best.height
                            && e.bitCount > best.bitCount)) {
                best = e;
            }
        }
        return best;
    }

    /** Raw bytes of the largest entry (PNG or DIB), or null. */
    public static byte[] largestIcoImage(byte[] data) {
        IcoEntry e = largestIcoEntry(data);
        if (e == null) return null;
        byte[] out = new byte[e.bytesInRes];
        System.arraycopy(data, e.imageOffset, out, 0, e.bytesInRes);
        return out;
    }

    public static final class ArgbImage {
        public int width;
        public int height;
        public int[] pixels; // ARGB, row-major, top row first
    }

    /**
     * Convert the largest ICO entry to ARGB pixels when it is a
     * BMP/DIB (32/24/8bpp). Returns null for a PNG entry (caller
     * decodes the PNG itself) and for anything unsupported.
     */
    public static ArgbImage icoDibToArgb(byte[] icoData) {
        try {
            IcoEntry e = largestIcoEntry(icoData);
            if (e == null || e.png) return null;
            byte[] dib = new byte[e.bytesInRes];
            System.arraycopy(icoData, e.imageOffset, dib, 0,
                    e.bytesInRes);
            return dibToArgb(dib, e.width, e.height);
        } catch (Exception ignored) {
            return null;
        }
    }

    static ArgbImage dibToArgb(byte[] dib, int entryW, int entryH) {
        if (dib == null || dib.length < 40) return null;
        long headerSize = u32(dib, 0);
        if (headerSize < 40 || headerSize > dib.length) return null;
        int width = (int) u32(dib, 4);
        int height2 = (int) u32(dib, 8); // XOR + AND masks
        int planes = u16(dib, 12);
        int bpp = u16(dib, 14);
        long compression = u32(dib, 16);
        if (width <= 0 || width > 1024 || height2 <= 0
                || height2 > 2048 || planes != 1
                || compression != 0) {
            return null;
        }
        int height = height2 / 2;
        if (height <= 0) height = entryH;
        if (width != entryW && entryW > 0) width = entryW;
        if (bpp != 32 && bpp != 24 && bpp != 8) return null;

        int paletteCount = 0;
        if (bpp == 8) {
            long used = u32(dib, 32);
            paletteCount = used > 0 && used <= 256
                    ? (int) used : 256;
        }
        int paletteOff = (int) headerSize;
        int pixelsOff = paletteOff + paletteCount * 4;
        int rowBytes = ((width * bpp + 31) / 32) * 4;
        if ((long) pixelsOff + (long) rowBytes * height
                > dib.length) {
            return null;
        }
        int[] palette = new int[Math.max(1, paletteCount)];
        for (int i = 0; i < paletteCount; i++) {
            int p = paletteOff + i * 4;
            if (p + 3 >= dib.length) break;
            int b = dib[p] & 0xFF, g = dib[p + 1] & 0xFF;
            int r = dib[p + 2] & 0xFF;
            palette[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        int[] pixels = new int[width * height];
        boolean anyAlpha = false;
        for (int y = 0; y < height; y++) {
            int srcRow = height - 1 - y; // DIB rows are bottom-up
            int rowOff = pixelsOff + srcRow * rowBytes;
            for (int x = 0; x < width; x++) {
                int argb;
                if (bpp == 32) {
                    int p = rowOff + x * 4;
                    int b = dib[p] & 0xFF, g = dib[p + 1] & 0xFF;
                    int r = dib[p + 2] & 0xFF, a = dib[p + 3] & 0xFF;
                    if (a != 0) anyAlpha = true;
                    argb = (a << 24) | (r << 16) | (g << 8) | b;
                } else if (bpp == 24) {
                    int p = rowOff + x * 3;
                    int b = dib[p] & 0xFF, g = dib[p + 1] & 0xFF;
                    int r = dib[p + 2] & 0xFF;
                    argb = 0xFF000000 | (r << 16) | (g << 8) | b;
                } else {
                    int idx = dib[rowOff + x] & 0xFF;
                    argb = idx < palette.length
                            ? palette[idx] : 0xFF000000;
                }
                pixels[y * width + x] = argb;
            }
        }
        // Old icons store alpha=0 everywhere and carry shape in
        // the 1bpp AND mask after the XOR mask. Honour it.
        if (bpp != 32 || !anyAlpha) {
            int maskOff = pixelsOff + rowBytes * height;
            int maskRowBytes = ((width + 31) / 32) * 4;
            boolean hasMask = (long) maskOff
                    + (long) maskRowBytes * height <= dib.length;
            for (int i = 0; i < pixels.length; i++) {
                int x = i % width, y = i / width;
                int alpha = 0xFF;
                if (hasMask) {
                    int srcRow = height - 1 - y;
                    int byteOff = maskOff + srcRow * maskRowBytes
                            + x / 8;
                    int bit = (dib[byteOff] >> (7 - (x % 8))) & 1;
                    if (bit == 1) alpha = 0;
                }
                pixels[i] = (alpha << 24) | (pixels[i] & 0x00FFFFFF);
            }
        }
        ArgbImage img = new ArgbImage();
        img.width = width;
        img.height = height;
        img.pixels = pixels;
        return img;
    }

    // ---- SVG --------------------------------------------------------------

    private static final Pattern SVG_DATA_IMAGE = Pattern.compile(
            "data:image/(png|jpe?g|gif|webp);base64,([A-Za-z0-9+/=\\s]+)",
            Pattern.CASE_INSENSITIVE);

    /**
     * Simple SVG handling: extract an embedded base64 raster
     * (<image href="data:image/png;base64,...">). Pure-vector
     * SVGs return null so the caller falls back to the next
     * candidate or the default icon. Never throws.
     */
    public static byte[] svgEmbeddedRaster(byte[] svgData) {
        try {
            if (svgData == null || svgData.length == 0
                    || svgData.length > MAX_SVG_SCAN_BYTES) {
                return null;
            }
            String text = new String(svgData, StandardCharsets.UTF_8);
            Matcher m = SVG_DATA_IMAGE.matcher(text);
            if (!m.find()) return null;
            String b64 = m.group(2).replaceAll("\\s", "");
            if (b64.isEmpty() || b64.length() > 8 * 1024 * 1024) {
                return null;
            }
            byte[] out = Base64.getDecoder().decode(b64);
            return out.length > 0 ? out : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    // ---- little-endian helpers -------------------------------------------

    private static int u16(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] d, int off) {
        return (d[off] & 0xFFL) | ((d[off + 1] & 0xFFL) << 8)
                | ((d[off + 2] & 0xFFL) << 16)
                | ((d[off + 3] & 0xFFL) << 24);
    }
}
