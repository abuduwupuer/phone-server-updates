package com.phoneserver.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.os.Build;

import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteIconCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * v4.2.0 网站图标 Android layer: decode a site's icon (manual
 * upload first, then the site's own favicon) into a Bitmap for
 * the workbench hero and the site list, and save a manually
 * picked icon image.
 *
 * Manual picks reuse the 收款码 upload strategy (PayWatch
 * .saveQrImage / PayQrCore): stream to a temp file with a high
 * cap instead of rejecting big photos, sniff the real format
 * from magic bytes, keep small originals as-is, auto-scale +
 * recompress big ones with multi-strategy decoding (sampled
 * BitmapFactory, then ImageDecoder for HEIC/AVIF). Two icon
 * differences: the stored copy is at most 512px (it is only
 * ever shown small) and recompression is PNG, not JPEG, so a
 * transparent logo stays transparent.
 *
 * The manual icon lives in the site's data/siteicon/ (never
 * served), so 整站备份 / 自动快照 / 换手机搬家包 carry it with
 * the rest of data/ and 换新源码 keeps it.
 *
 * Decoding never throws: an unreadable candidate falls through
 * to the next one, and no candidate at all returns null, which
 * the UI renders as the default 手机服务器 icon.
 */
public final class SiteIcon {

    /** Longest stored side for a manually uploaded icon. */
    static final int MAX_STORED_DIMENSION = 512;
    /** Originals at/below this (and <=1024px) are kept as-is. */
    static final long KEEP_ORIGINAL_BYTES = 2L * 1024 * 1024;
    static final int KEEP_ORIGINAL_DIMENSION = 1024;
    /** Decode target for display (hero plate / list thumb). */
    private static final int DISPLAY_DIMENSION = 512;

    private SiteIcon() { }

    public static final class Resolved {
        public Bitmap bitmap;                 // null = default icon
        public SiteIconCore.Source source =
                SiteIconCore.Source.NONE;
        public File file;                     // file that decoded
    }

    // Cache keyed by site id; the stamp covers every candidate's
    // path+size+mtime so a new upload / redeploy / delete is
    // picked up without any explicit invalidation plumbing.
    private static final class Cached {
        String stamp;
        Resolved resolved;
    }

    private static final Map<String, Cached> CACHE =
            new ConcurrentHashMap<>();

    private static String indexFileOf(SiteStore store,
                                      SiteStore.Site site) {
        try {
            return SiteConfig.load(store.siteDirOf(site)).indexFile;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String stampOf(List<File> candidates) {
        StringBuilder sb = new StringBuilder();
        for (File f : candidates) {
            sb.append(f.getAbsolutePath()).append(':')
                    .append(f.length()).append(':')
                    .append(f.lastModified()).append(';');
        }
        return sb.toString();
    }

    /**
     * Resolve + decode the site's icon. Blocking file IO and
     * image decode: call off the main thread. Cached per site;
     * repeat calls with unchanged files return instantly.
     */
    public static Resolved resolve(SiteStore store,
                                   SiteStore.Site site) {
        Resolved none = new Resolved();
        if (store == null || site == null) return none;
        try {
            List<File> candidates = SiteIconCore.candidates(
                    site.filesDir, site.dataDir,
                    indexFileOf(store, site));
            String stamp = stampOf(candidates);
            Cached cached = CACHE.get(site.id);
            if (cached != null && stamp.equals(cached.stamp)) {
                return cached.resolved;
            }
            Resolved resolved = new Resolved();
            for (File f : candidates) {
                Bitmap bmp = decodeIconFile(f);
                if (bmp != null) {
                    resolved.bitmap = bmp;
                    resolved.file = f;
                    resolved.source = SiteIconCore.sourceOf(
                            f, site.dataDir);
                    break;
                }
            }
            Cached entry = new Cached();
            entry.stamp = stamp;
            entry.resolved = resolved;
            CACHE.put(site.id, entry);
            return resolved;
        } catch (Throwable ignored) {
            return none;
        }
    }

    /** Drop the cached icon for a site (after upload/delete). */
    public static void invalidate(String siteId) {
        if (siteId != null) CACHE.remove(siteId);
    }

    public static boolean hasManual(SiteStore.Site site) {
        return site != null
                && SiteIconCore.hasManualIcon(site.dataDir);
    }

    /** Delete the manual icon; the site falls back to its own
        favicon or the default icon. True when one was removed. */
    public static boolean deleteManual(SiteStore.Site site) {
        if (site == null) return false;
        boolean removed = SiteIconCore.deleteManualIcon(site.dataDir);
        invalidate(site.id);
        return removed;
    }

    // ---- decoding ----------------------------------------------------

    /** Decode one candidate file; null when it cannot be shown. */
    static Bitmap decodeIconFile(File f) {
        try {
            if (f == null || !f.isFile() || f.length() <= 0) {
                return null;
            }
            byte[] head = readHead(f, 1024);
            String format = SiteIconCore.sniffFormat(
                    head, f.getName());
            switch (format) {
                case "ico": {
                    byte[] data = SiteIconCore.readBytesCapped(
                            f, SiteIconCore.MAX_AUTO_ICON_BYTES);
                    if (data == null) return null;
                    SiteIconCore.IcoEntry entry =
                            SiteIconCore.largestIcoEntry(data);
                    if (entry == null) return null;
                    if (entry.png) {
                        byte[] png = SiteIconCore
                                .largestIcoImage(data);
                        return png == null ? null
                                : decodeBytesSampled(png);
                    }
                    SiteIconCore.ArgbImage img =
                            SiteIconCore.icoDibToArgb(data);
                    if (img == null) return null;
                    return Bitmap.createBitmap(img.pixels,
                            img.width, img.height,
                            Bitmap.Config.ARGB_8888);
                }
                case "svg": {
                    byte[] data = SiteIconCore.readBytesCapped(
                            f, SiteIconCore.MAX_AUTO_ICON_BYTES);
                    byte[] raster = SiteIconCore
                            .svgEmbeddedRaster(data);
                    return raster == null ? null
                            : decodeBytesSampled(raster);
                }
                default:
                    return decodeFileSampled(f);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeBytesSampled(byte[] data) {
        try {
            BitmapFactory.Options bounds =
                    new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length,
                    bounds);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sampleFor(bounds.outWidth,
                    bounds.outHeight);
            return BitmapFactory.decodeByteArray(
                    data, 0, data.length, o);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeFileSampled(File f) {
        try {
            BitmapFactory.Options bounds =
                    new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            int[] samples = {sampleFor(bounds.outWidth,
                    bounds.outHeight), 4, 8, 16};
            for (int sample : samples) {
                try {
                    BitmapFactory.Options o =
                            new BitmapFactory.Options();
                    o.inSampleSize = Math.max(1, sample);
                    Bitmap bmp = BitmapFactory.decodeFile(
                            f.getAbsolutePath(), o);
                    if (bmp != null) return bmp;
                } catch (Throwable ignored) { }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                try {
                    return ImageDecoder.decodeBitmap(
                            ImageDecoder.createSource(f),
                            (decoder, info, source) -> {
                                decoder.setAllocator(ImageDecoder
                                        .ALLOCATOR_SOFTWARE);
                                int w = info.getSize().getWidth();
                                int h = info.getSize().getHeight();
                                int longest = Math.max(w, h);
                                if (longest > DISPLAY_DIMENSION) {
                                    double s = (double)
                                            DISPLAY_DIMENSION
                                            / longest;
                                    decoder.setTargetSize(
                                            Math.max(1, (int) (w * s)),
                                            Math.max(1,
                                                    (int) (h * s)));
                                }
                            });
                } catch (Throwable ignored) { }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int sampleFor(int w, int h) {
        int sample = 1;
        int longest = Math.max(w, h);
        while (longest / (sample * 2) >= DISPLAY_DIMENSION) {
            sample *= 2;
        }
        return sample;
    }

    // ---- manual upload -------------------------------------------------

    /**
     * Save a picked image as the site's manual icon. Blocking;
     * call off-main. Returns null on success or a plain-language
     * error. Same strategy as the 收款码 upload: big photos are
     * auto-scaled/compressed, never refused for size alone.
     */
    public static String saveManualIcon(SiteStore.Site site,
                                        InputStream in,
                                        String mimeType) {
        if (site == null) return "还没有网站，先上传源码。";
        if (in == null) return "读不到这张图，请重新从相册选一次。";
        File dir = SiteIconCore.manualDir(site.dataDir);
        if (dir == null || (!dir.exists() && !dir.mkdirs())) {
            return "保存失败：APP 里存不下这张图，请检查手机存储空间。";
        }
        File raw = new File(dir, "custom.raw.tmp");
        File tmp = new File(dir, "custom.tmp");
        try {
            long size = streamCapped(in, raw,
                    PayQrCore.MAX_IMAGE_BYTES);
            if (size < 0) {
                return "这张图大得不正常（超过 200MB），不像图标图片，"
                        + "请确认选的是图标图片。";
            }
            if (size == 0) {
                return "这张图是空的，读不到内容，请换一张图片。";
            }
            byte[] head = readHead(raw, 1024);
            String format = SiteIconCore.sniffFormat(head,
                    mimeType != null && mimeType.contains("svg")
                            ? "icon.svg"
                            : mimeType != null
                                    && mimeType.contains("icon")
                                    ? "icon.ico" : "");
            String ext;
            if ("ico".equals(format)) {
                // Picked an .ico: store its largest image as PNG.
                if (!convertIcoToPng(raw, tmp)) {
                    return "这个 ICO 图标读不出来，请换一张 PNG 或 JPG "
                            + "图片当网站图标。";
                }
                ext = "png";
            } else if ("svg".equals(format)) {
                if (!convertSvgToPng(raw, tmp)) {
                    return "这个 SVG 里没有能直接用的图片，"
                            + "请换一张 PNG 或 JPG 图片当网站图标。";
                }
                ext = "png";
            } else {
                String sniffed = PayQrCore.sniffExt(head);
                int[] bounds = probeBounds(raw);
                int w = bounds[0], h = bounds[1];
                boolean decodable = w > 0 && h > 0;
                boolean keepOriginal = PayQrCore
                        .acceptOriginalBytes(sniffed)
                        && size <= KEEP_ORIGINAL_BYTES
                        && (!decodable
                                || Math.max(w, h)
                                        <= KEEP_ORIGINAL_DIMENSION);
                if (keepOriginal) {
                    ext = sniffed;
                    copyFile(raw, tmp);
                } else if (compressToPng(raw, tmp, w, h)) {
                    ext = "png";
                } else if (PayQrCore.acceptOriginalBytes(sniffed)) {
                    // Compression failed but the original is a
                    // real image: keep it rather than refusing.
                    ext = sniffed;
                    copyFile(raw, tmp);
                } else {
                    return "这张图处理不了（文件约 "
                            + String.format(java.util.Locale.ROOT,
                                    "%.1f", size / 1048576.0)
                            + "MB，实际格式 "
                            + (PayQrCore.sniffBrand(head).isEmpty()
                                    ? "认不出"
                                    : PayQrCore.sniffBrand(head))
                            + "）。请选 PNG 或 JPG 图片，"
                            + "也可以先截图再选那张截图。";
                }
            }
            if (tmp.length() <= 0) {
                return "保存失败，请重新选一次。";
            }
            SiteIconCore.deleteManualIcon(site.dataDir);
            File dest = new File(dir,
                    SiteIconCore.MANUAL_BASE_NAME + "." + ext);
            if (!tmp.renameTo(dest)) {
                copyFile(tmp, dest);
                tmp.delete();
            }
            invalidate(site.id);
            return null;
        } catch (IOException e) {
            return "读取这张图失败，请重新从相册选一次；"
                    + "还不行把这条截图发我。";
        } catch (OutOfMemoryError e) {
            return "这张图太大了，手机内存不够处理，"
                    + "请先截图，再选那张截图。";
        } finally {
            raw.delete();
            tmp.delete();
        }
    }

    private static boolean convertIcoToPng(File raw, File dest) {
        try {
            byte[] data = SiteIconCore.readBytesCapped(raw,
                    SiteIconCore.MAX_AUTO_ICON_BYTES);
            if (data == null) return false;
            Bitmap bmp = decodeIconFile(raw);
            if (bmp == null) return false;
            return writePng(bmp, dest);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean convertSvgToPng(File raw, File dest) {
        try {
            Bitmap bmp = decodeIconFile(raw);
            if (bmp == null) return false;
            return writePng(bmp, dest);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean writePng(Bitmap bmp, File dest) {
        try (OutputStream os = new FileOutputStream(dest)) {
            return bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        } catch (IOException e) {
            return false;
        } finally {
            if (!bmp.isRecycled()) bmp.recycle();
        }
    }

    /**
     * Decode (multi-strategy, like 收款码), honour EXIF rotation,
     * scale longest side to 512 and PNG-encode keeping alpha.
     */
    private static boolean compressToPng(File raw, File dest,
                                         int srcW, int srcH) {
        Bitmap bmp = decodeMulti(raw, srcW, srcH);
        if (bmp == null) return false;
        try {
            bmp = applyExifRotation(raw, bmp);
            int longest = Math.max(bmp.getWidth(), bmp.getHeight());
            if (longest > MAX_STORED_DIMENSION) {
                double s = (double) MAX_STORED_DIMENSION / longest;
                Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, (int) Math.round(
                                bmp.getWidth() * s)),
                        Math.max(1, (int) Math.round(
                                bmp.getHeight() * s)), true);
                if (scaled != bmp) {
                    bmp.recycle();
                    bmp = scaled;
                }
            }
            try (OutputStream os = new FileOutputStream(dest)) {
                return bmp.compress(
                        Bitmap.CompressFormat.PNG, 100, os);
            } catch (IOException e) {
                return false;
            }
        } finally {
            if (!bmp.isRecycled()) bmp.recycle();
        }
    }

    private static Bitmap decodeMulti(File raw, int srcW, int srcH) {
        int base = 1;
        int longest = Math.max(srcW, srcH);
        while (longest / (base * 2) >= MAX_STORED_DIMENSION) {
            base *= 2;
        }
        int[] samples = {base, base * 2, base * 4, 16, 32};
        for (int sample : samples) {
            try {
                BitmapFactory.Options o =
                        new BitmapFactory.Options();
                o.inSampleSize = Math.max(1, sample);
                Bitmap bmp = BitmapFactory.decodeFile(
                        raw.getAbsolutePath(), o);
                if (bmp != null) return bmp;
            } catch (Throwable ignored) { }
        }
        try (InputStream in = new FileInputStream(raw)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = Math.max(1, base);
            Bitmap bmp = BitmapFactory.decodeStream(in, null, o);
            if (bmp != null) return bmp;
        } catch (Throwable ignored) { }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                return ImageDecoder.decodeBitmap(
                        ImageDecoder.createSource(raw),
                        (decoder, info, source) -> {
                            decoder.setAllocator(ImageDecoder
                                    .ALLOCATOR_SOFTWARE);
                            int w = info.getSize().getWidth();
                            int h = info.getSize().getHeight();
                            int l = Math.max(w, h);
                            if (l > MAX_STORED_DIMENSION) {
                                double s = (double)
                                        MAX_STORED_DIMENSION / l;
                                decoder.setTargetSize(
                                        Math.max(1, (int) (w * s)),
                                        Math.max(1, (int) (h * s)));
                            }
                        });
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static int[] probeBounds(File raw) {
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(raw.getAbsolutePath(), b);
            if (b.outWidth > 0 && b.outHeight > 0) {
                return new int[]{b.outWidth, b.outHeight};
            }
        } catch (Throwable ignored) { }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                final int[] wh = {-1, -1};
                ImageDecoder.decodeBitmap(
                        ImageDecoder.createSource(raw),
                        (decoder, info, source) -> {
                            wh[0] = info.getSize().getWidth();
                            wh[1] = info.getSize().getHeight();
                            decoder.setTargetSize(1, 1);
                        });
                if (wh[0] > 0 && wh[1] > 0) return wh;
            } catch (Throwable ignored) { }
        }
        return new int[]{-1, -1};
    }

    private static Bitmap applyExifRotation(File raw, Bitmap bmp) {
        try {
            int orientation = new ExifInterface(
                    raw.getAbsolutePath()).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            int degrees;
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    degrees = 90; break;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    degrees = 180; break;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    degrees = 270; break;
                default:
                    return bmp;
            }
            Matrix m = new Matrix();
            m.postRotate(degrees);
            Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0,
                    bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) bmp.recycle();
            return rotated;
        } catch (Exception e) {
            return bmp;
        }
    }

    private static long streamCapped(InputStream in, File dest,
                                     long cap) throws IOException {
        long total = 0;
        byte[] buf = new byte[65536];
        try (OutputStream os = new FileOutputStream(dest)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) continue;
                total += n;
                if (total > cap) return -1;
                os.write(buf, 0, n);
            }
        }
        return total;
    }

    private static void copyFile(File src, File dest)
            throws IOException {
        try (InputStream in = new FileInputStream(src);
             OutputStream os = new FileOutputStream(dest)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private static byte[] readHead(File f, int max)
            throws IOException {
        byte[] buf = new byte[max];
        int got = 0;
        try (InputStream in = new FileInputStream(f)) {
            while (got < max) {
                int n = in.read(buf, got, max - got);
                if (n < 0) break;
                got += n;
            }
        }
        return java.util.Arrays.copyOf(buf, got);
    }
}
