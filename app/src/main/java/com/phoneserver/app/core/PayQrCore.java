package com.phoneserver.app.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

/**
 * 「收款系统」pure logic (v2.6.1): the user uploads their own
 * WeChat / Alipay personal collection QR images inside the APP
 * instead of in the shop admin. The APP keeps the originals in its
 * private files/payqr/ folder and syncs copies into the bound
 * site's data/qrpay/ folder under fixed names, plus one JSON
 * manifest the shop side reads:
 *
 *   data/qrpay/app_wechat.png   (or .jpg/.webp/.gif)
 *   data/qrpay/app_alipay.jpg
 *   data/qrpay/app_qrpay.json
 *     {"wechat":"app_wechat.png"|"","alipay":"app_alipay.jpg"|"",
 *      "payee":"收款人姓名","updated_at":epoch秒,"source":"app"}
 *
 * An empty string means that channel has no APP-uploaded code.
 * This class only decides names / validation / JSON / the daily
 * totals; Android file IO lives in PayWatch.
 */
public final class PayQrCore {

    public static final String CHANNEL_WECHAT = PayWatchCore.CHANNEL_WECHAT;
    public static final String CHANNEL_ALIPAY = PayWatchCore.CHANNEL_ALIPAY;

    /** APP-private folder (under files/) holding the originals. */
    public static final String PRIVATE_DIR_NAME = "payqr";
    /** Folder under the bound site's dataDir receiving the copies. */
    public static final String SITE_DIR_NAME = "qrpay";
    /** Manifest file name inside SITE_DIR_NAME. */
    public static final String SITE_JSON_NAME = "app_qrpay.json";

    /**
     * v4.1.7: input ceiling only guards against a pathological pick
     * (a video renamed .jpg, a decompression bomb). Any ordinary
     * screenshot -- 6 MB, 20 MB, a full-resolution photo -- is
     * accepted and auto-scaled/recompressed before storing; the
     * old 5 MB rejection is gone.
     */
    public static final long MAX_IMAGE_BYTES = 200L * 1024 * 1024;
    /** Stored copy target: above this, recompress (never reject). */
    public static final long COMPRESS_ABOVE_BYTES = 2L * 1024 * 1024;
    /** Longest stored side; a QR stays crisply scannable at this. */
    public static final int MAX_STORED_DIMENSION = 1600;
    /** Recompressed JPEG should land at or below this if possible. */
    public static final long COMPRESSED_TARGET_BYTES = 1536L * 1024;

    /** Extensions the shop can serve in a browser, normalized. */
    public static final String[] ALLOWED_EXTS = {"png", "jpg", "webp", "gif"};

    private PayQrCore() { }

    public static boolean isChannel(String channel) {
        return CHANNEL_WECHAT.equals(channel)
                || CHANNEL_ALIPAY.equals(channel);
    }

    public static String channelLabel(String channel) {
        return CHANNEL_ALIPAY.equals(channel) ? "支付宝" : "微信";
    }

    /**
     * Normalize an extension: lower-case, strip a leading dot, fold
     * jpeg to jpg. Returns "" for anything not servable.
     */
    public static String normalizeExt(String ext) {
        if (ext == null) return "";
        String e = ext.trim().toLowerCase(Locale.ROOT);
        if (e.startsWith(".")) e = e.substring(1);
        if (e.equals("jpeg")) e = "jpg";
        for (String ok : ALLOWED_EXTS) {
            if (ok.equals(e)) return e;
        }
        return "";
    }

    /** Extension implied by a MIME type, or "" when unsupported. */
    public static String extForMime(String mime) {
        if (mime == null) return "";
        String m = mime.trim().toLowerCase(Locale.ROOT);
        int semi = m.indexOf(';');
        if (semi >= 0) m = m.substring(0, semi).trim();
        switch (m) {
            case "image/png": return "png";
            case "image/jpeg": return "jpg";
            case "image/webp": return "webp";
            case "image/gif": return "gif";
            default: return "";
        }
    }

    /** Extension implied by a file name, or "" when unsupported. */
    public static String extForFileName(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return normalizeExt(name.substring(dot + 1));
    }

    /**
     * Sniff the real image type from magic bytes. Gallery picks can
     * carry a lying MIME type / file name; the bytes decide what the
     * shop will actually serve. Returns "" when not a supported
     * image (HEIC, BMP, a renamed zip, ...).
     */
    public static String sniffExt(byte[] head) {
        if (head == null) return "";
        if (head.length >= 8
                && (head[0] & 0xFF) == 0x89 && head[1] == 'P'
                && head[2] == 'N' && head[3] == 'G'
                && head[4] == 0x0D && head[5] == 0x0A
                && head[6] == 0x1A && head[7] == 0x0A) {
            return "png";
        }
        if (head.length >= 3
                && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8
                && (head[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if (head.length >= 6
                && head[0] == 'G' && head[1] == 'I' && head[2] == 'F'
                && head[3] == '8' && (head[4] == '7' || head[4] == '9')
                && head[5] == 'a') {
            return "gif";
        }
        if (head.length >= 12
                && head[0] == 'R' && head[1] == 'I' && head[2] == 'F'
                && head[3] == 'F' && head[8] == 'W' && head[9] == 'E'
                && head[10] == 'B' && head[11] == 'P') {
            return "webp";
        }
        return "";
    }

    /**
     * v4.1.8: a file whose magic bytes are a browser-servable
     * image is accepted as-is even when this phone's decoder
     * cannot report its size. The shop only needs to serve the
     * bytes; refusing a valid PNG/JPG because BitmapFactory
     * bounds came back -1 was the v4.1.7 failure.
     */
    public static boolean acceptOriginalBytes(String sniffedExt) {
        return !normalizeExt(sniffedExt).isEmpty();
    }

    /** Container/brand name from magic bytes, for diagnostics. */
    public static String sniffBrand(byte[] head) {
        String ext = sniffExt(head);
        if (!ext.isEmpty()) return ext.toUpperCase(Locale.ROOT);
        if (head == null) return "";
        if (head.length >= 12 && head[4] == 'f' && head[5] == 't'
                && head[6] == 'y' && head[7] == 'p') {
            String brand = new String(head, 8, 4,
                    java.nio.charset.StandardCharsets.US_ASCII)
                    .trim().toLowerCase(Locale.ROOT);
            if (brand.startsWith("hei") || brand.startsWith("hev")
                    || brand.equals("mif1") || brand.equals("msf1")) {
                return "HEIC/HEIF";
            }
            if (brand.startsWith("avif") || brand.startsWith("avis")) {
                return "AVIF";
            }
            return "MP4类容器(" + brand + ")";
        }
        if (head.length >= 2 && head[0] == 'B' && head[1] == 'M') {
            return "BMP";
        }
        if (head.length >= 4
                && ((head[0] == 'I' && head[1] == 'I'
                        && head[2] == 42 && head[3] == 0)
                    || (head[0] == 'M' && head[1] == 'M'
                        && head[2] == 0 && head[3] == 42))) {
            return "TIFF";
        }
        if (head.length >= 4 && head[0] == 'P' && head[1] == 'K') {
            return "ZIP压缩包";
        }
        if (head.length >= 4 && head[0] == '%' && head[1] == 'P'
                && head[2] == 'D' && head[3] == 'F') {
            return "PDF";
        }
        return "";
    }

    /** First bytes as hex, so a failure screenshot is diagnosable. */
    public static String headHex(byte[] head, int maxBytes) {
        if (head == null || head.length == 0) return "无";
        int n = Math.min(head.length, Math.max(1, maxBytes));
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            sb.append(String.format(Locale.ROOT, "%02X", head[i]));
        }
        return sb.toString();
    }

    /**
     * v4.1.8: concrete failure reason (size / declared type /
     * actual format / decoder result) instead of a generic
     * "读不出来", so one screenshot locates the cause.
     */
    public static String decodeFailureReason(long sizeBytes,
            String mimeType, byte[] head, int boundsW, int boundsH) {
        String brand = sniffBrand(head);
        StringBuilder sb = new StringBuilder();
        sb.append("这张图还是处理不了。文件约 ")
                .append(String.format(Locale.ROOT, "%.1f",
                        sizeBytes / 1048576.0))
                .append("MB，相册标注类型 ")
                .append(mimeType == null || mimeType.isEmpty()
                        ? "未知" : mimeType)
                .append("，实际格式 ")
                .append(brand.isEmpty() ? "认不出(文件头 "
                        + headHex(head, 8) + ")" : brand)
                .append("，手机解码结果 ")
                .append(boundsW > 0 && boundsH > 0
                        ? boundsW + "x" + boundsH : "读不出宽高")
                .append("。请把收款码在微信/支付宝里打开后截屏，")
                .append("再选那张截屏图；还不行就把这条提示截图发我。");
        return sb.toString();
    }

    /**
     * Human-readable rejection, or null when the image may be saved.
     * ext must already be the sniffed/normalized extension.
     */
    public static String validateImage(String channel, String ext,
                                       long sizeBytes) {
        if (!isChannel(channel)) {
            return "不知道这是哪个收款码，请重新选一次。";
        }
        if (sizeBytes <= 0) {
            return "这张图是空的，读不到内容，请换一张收款码图片。";
        }
        if (sizeBytes > MAX_IMAGE_BYTES) {
            return "这张图大得不正常（超过 200MB），不像收款码截图，"
                    + "请确认选的是收款码图片。";
        }
        if (normalizeExt(ext).isEmpty()) {
            return "这张图不是常见的图片格式，顾客的浏览器打不开。"
                    + "请选 PNG 或 JPG 的收款码图片，"
                    + "也可以先打开收款码截图，再选那张截图。";
        }
        return null;
    }

    /** v4.1.7: big/oversized images are compressed, not refused. */
    public static boolean needsCompression(long sizeBytes,
                                           int width, int height) {
        return sizeBytes > COMPRESS_ABOVE_BYTES
                || width > MAX_STORED_DIMENSION
                || height > MAX_STORED_DIMENSION;
    }

    /**
     * Power-of-two decode sample so a huge photo never lands in
     * memory at full size: smallest sample bringing both sides to
     * at most twice the stored dimension (final exact scale after).
     */
    public static int sampleSizeFor(int width, int height) {
        int sample = 1;
        while (Math.max(width, height) / (sample * 2)
                >= MAX_STORED_DIMENSION && sample < 64) {
            sample *= 2;
        }
        return sample;
    }

    /** Exact stored size: longest side capped, aspect kept, >=1. */
    public static int[] scaledDimensions(int width, int height) {
        return scaledDimensions(width, height, MAX_STORED_DIMENSION);
    }
    public static int[] scaledDimensions(int width, int height,
                                         int maxDimension) {
        if (width <= 0 || height <= 0) return new int[]{0, 0};
        int longest = Math.max(width, height);
        if (longest <= maxDimension) {
            return new int[]{width, height};
        }
        double scale = (double) maxDimension / longest;
        return new int[]{
                Math.max(1, (int) Math.round(width * scale)),
                Math.max(1, (int) Math.round(height * scale))};
    }

    /** Private original name, e.g. wechat.png. "" when invalid. */
    public static String privateFileName(String channel, String ext) {
        String e = normalizeExt(ext);
        if (!isChannel(channel) || e.isEmpty()) return "";
        return channel + "." + e;
    }

    /** Synced site copy name, e.g. app_wechat.png. "" when invalid. */
    public static String siteFileName(String channel, String ext) {
        String e = normalizeExt(ext);
        if (!isChannel(channel) || e.isEmpty()) return "";
        return "app_" + channel + "." + e;
    }

    /** True only for the exact fixed names this APP writes. */
    public static boolean isValidSiteFileName(String channel, String name) {
        if (name == null || name.isEmpty()) return false;
        for (String e : ALLOWED_EXTS) {
            if (siteFileName(channel, e).equals(name)) return true;
        }
        return false;
    }

    /** Keep a manifest value only when it is a name we would write. */
    private static String manifestValue(String channel, String name) {
        return isValidSiteFileName(channel, name) ? name : "";
    }

    /** JSON string escaping (quotes, backslash, control chars). */
    public static String jsonEscape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    /**
     * The app_qrpay.json manifest. wechatFile / alipayFile are site
     * file names (app_wechat.png) or ""/null for "not uploaded";
     * anything else is dropped to "" so a stray path can never leak
     * into what the shop serves.
     */
    public static String manifestJson(String wechatFile, String alipayFile,
                                      String payee, long updatedAtSec) {
        return "{\"wechat\":\""
                + manifestValue(CHANNEL_WECHAT, wechatFile)
                + "\",\"alipay\":\""
                + manifestValue(CHANNEL_ALIPAY, alipayFile)
                + "\",\"payee\":\"" + jsonEscape(payee == null ? "" : payee.trim())
                + "\",\"updated_at\":" + Math.max(0, updatedAtSec)
                + ",\"source\":\"app\"}";
    }

    // ---- today's confirmed totals ----

    /** Immutable per-day totals; date is yyyy-MM-dd in local time. */
    public static final class Today {
        public final String date;
        public final int count;
        public final long cents;
        // v3.7.0 per-channel split of the same auto-confirmed
        // receipts (收款中心统计). Zero for totals recorded
        // before the split existed; count/cents stay the truth.
        public final int wechatCount;
        public final long wechatCents;
        public final int alipayCount;
        public final long alipayCents;

        public Today(String date, int count, long cents) {
            this(date, count, cents, 0, 0, 0, 0);
        }

        public Today(String date, int count, long cents,
                     int wechatCount, long wechatCents,
                     int alipayCount, long alipayCents) {
            this.date = date == null ? "" : date;
            this.count = Math.max(0, count);
            this.cents = Math.max(0, cents);
            this.wechatCount = Math.max(0, wechatCount);
            this.wechatCents = Math.max(0, wechatCents);
            this.alipayCount = Math.max(0, alipayCount);
            this.alipayCents = Math.max(0, alipayCents);
        }

        /** True when the channel split covers every receipt. */
        public boolean channelSplitComplete() {
            return wechatCount + alipayCount == count;
        }

        public String amountYuan() {
            return PayWatchCore.formatCents(cents);
        }
    }

    public static String dayKey(long epochMs, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        if (tz != null) f.setTimeZone(tz);
        return f.format(new Date(epochMs));
    }

    /** Stored totals viewed on dayKey: a stale date reads as zero. */
    public static Today forDay(Today stored, String dayKey) {
        if (stored == null || dayKey == null
                || !dayKey.equals(stored.date)) {
            return new Today(dayKey == null ? "" : dayKey, 0, 0);
        }
        return stored;
    }

    /** Add one auto-confirmed receipt; crossing midnight resets. */
    public static Today add(Today stored, String dayKey, long cents) {
        return add(stored, dayKey, cents, "");
    }

    /** Add one auto-confirmed receipt with its channel. */
    public static Today add(Today stored, String dayKey, long cents,
                            String channel) {
        Today base = forDay(stored, dayKey);
        if (cents <= 0) return base;
        boolean ali = CHANNEL_ALIPAY.equals(channel);
        boolean wx = CHANNEL_WECHAT.equals(channel);
        return new Today(base.date, base.count + 1,
                base.cents + cents,
                base.wechatCount + (wx ? 1 : 0),
                base.wechatCents + (wx ? cents : 0),
                base.alipayCount + (ali ? 1 : 0),
                base.alipayCents + (ali ? cents : 0));
    }

    /** Compact SharedPreferences form:
        yyyy-MM-dd|count|cents|wxCount|wxCents|aliCount|aliCents
        (the 3-field pre-v3.7.0 form still decodes). */
    public static String encodeToday(Today t) {
        if (t == null) return "";
        return t.date + "|" + t.count + "|" + t.cents
                + "|" + t.wechatCount + "|" + t.wechatCents
                + "|" + t.alipayCount + "|" + t.alipayCents;
    }

    /** Tolerant decode: garbage / old / missing values read as zero. */
    public static Today decodeToday(String raw) {
        if (raw == null) return new Today("", 0, 0);
        String[] parts = raw.trim().split("\\|", -1);
        if ((parts.length != 3 && parts.length != 7)
                || !parts[0].matches("\\d{4}-\\d{2}-\\d{2}")) {
            return new Today("", 0, 0);
        }
        try {
            if (parts.length == 3) {
                return new Today(parts[0],
                        Integer.parseInt(parts[1]),
                        Long.parseLong(parts[2]));
            }
            return new Today(parts[0], Integer.parseInt(parts[1]),
                    Long.parseLong(parts[2]),
                    Integer.parseInt(parts[3]),
                    Long.parseLong(parts[4]),
                    Integer.parseInt(parts[5]),
                    Long.parseLong(parts[6]));
        } catch (NumberFormatException e) {
            return new Today("", 0, 0);
        }
    }

    private static final Pattern MATCHED_TRUE =
            Pattern.compile("\"matched\"\\s*:\\s*true");

    /**
     * Did the shop auto-confirm an order for this callback? Only a
     * real match counts toward today's totals: a duplicate callback
     * (already delivered) and a test callback must not double-count.
     */
    /**
     * True only for a first-time match. A duplicate response also
     * carries matched:true (the shop already processed this nonce);
     * counting it again would double today's totals and re-notify.
     */
    public static boolean isAutoConfirmedResponse(String resp) {
        return resp != null && MATCHED_TRUE.matcher(resp).find()
                && !resp.contains("\"duplicate\":true")
                && !resp.contains("\"duplicate\": true");
    }

    /** Shop already processed this callback (matched or not). */
    public static boolean isDuplicateResponse(String resp) {
        return resp != null && (resp.contains("\"duplicate\":true")
                || resp.contains("\"duplicate\": true"));
    }
}
