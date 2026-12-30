package com.phoneserver.app;

import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.os.Build;
import android.media.ExifInterface;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.text.TextUtils;

import com.phoneserver.app.core.PayDiagCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.PayWatchCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 「收款系统」settings, uploaded collection QR images, receipt
 * records and the signed callback sender (v2.5.8 listener, v2.6.1
 * in-APP QR upload). Everything stays on this phone: the user
 * uploads their WeChat/Alipay QR images here, copies sync into the
 * bound site's data/qrpay/ for the shop to display, and the
 * listener service hears collection notifications and POSTs to the
 * bound site on 127.0.0.1; the shop matches the unique amount and
 * auto-delivers. The shared secret lives in SecureStore
 * (Keystore-encrypted) and is never logged.
 */
public final class PayWatch {

    private static final String PREF_ENABLED = "paywatch_enabled";
    private static final String PREF_SITE_ID = "paywatch_site_id";
    private static final String PREF_RECORDS = "paywatch_records";
    private static final String PREF_PAYEE = "payqr_payee";
    private static final String PREF_TODAY = "payqr_today";
    private static final String PREF_LAST_CONFIRMED =
            "paywatch_last_confirmed_at";
    private static final String PREF_SYNC_STATUS = "payqr_sync_status";
    private static final String PREF_TEST_OK_AT = "paywatch_test_ok_at";
    private static final int MAX_RECORDS = 30;

    private PayWatch() { }

    // ---- settings ----

    public static boolean enabled(Context ctx) {
        return AppState.safeBoolean(ctx, PREF_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean on) {
        AppState.prefs(ctx).edit().putBoolean(PREF_ENABLED, on).apply();
        if (on) {
            kickOutbox(ctx);
            // v4.1.4: switching on also (re)connects the listener.
            try { PayHeal.ensureConnected(ctx, "打开开关"); }
            catch (Throwable ignored) { }
        }
    }

    public static String boundSiteId(Context ctx) {
        return AppState.safeString(ctx, PREF_SITE_ID, "");
    }

    public static void setBoundSiteId(Context ctx, String siteId) {
        String next = siteId == null ? "" : siteId;
        if (!next.equals(boundSiteId(ctx))) {
            AppState.prefs(ctx).edit().remove(PREF_TEST_OK_AT).apply();
        }
        AppState.prefs(ctx).edit().putString(PREF_SITE_ID, next).apply();
    }

    /** Existing secret, or "" when not generated yet. */
    public static String secret(Context ctx) {
        String s = SecureStore.get(ctx, SecureStore.PAYWATCH_SECRET);
        return s == null ? "" : s;
    }

    /** Generate (or regenerate) and store a fresh secret. */
    public static String regenerateSecret(Context ctx) {
        String s = PayWatchCore.generateSecret();
        SecureStore.put(ctx, SecureStore.PAYWATCH_SECRET, s);
        // New secret: the shop side must be updated and re-tested.
        AppState.prefs(ctx).edit().remove(PREF_TEST_OK_AT).apply();
        return s;
    }

    public static String ensureSecret(Context ctx) {
        String s = secret(ctx);
        return s.isEmpty() ? regenerateSecret(ctx) : s;
    }

    /** Has the user granted notification access to this app? */
    public static boolean notificationAccessGranted(Context ctx) {
        String flat = Settings.Secure.getString(
                ctx.getContentResolver(), "enabled_notification_listeners");
        if (TextUtils.isEmpty(flat)) return false;
        String[] names = flat.split(":");
        for (String n : names) {
            ComponentName cn = ComponentName.unflattenFromString(n);
            if (cn != null && ctx.getPackageName().equals(cn.getPackageName())) {
                return true;
            }
        }
        return false;
    }

    // ---- bound site / callback target ----

    public static SiteStore store(Context ctx) {
        return new SiteStore(ctx.getFilesDir(),
                AppState.phpRuntimeAvailable(ctx));
    }

    /**
     * Bound site. v3.6.0: when a site was explicitly bound and
     * has since been deleted, return null - NEVER silently fall
     * back to whatever site is current. The old fallback could
     * sync collection QR codes into, and confirm orders on, a
     * completely different shop. Only when nothing was ever
     * bound does the current site act as the default.
     */
    public static SiteStore.Site boundSite(Context ctx) {
        SiteStore store = store(ctx);
        String id = boundSiteId(ctx);
        if (!id.isEmpty()) return store.loadSite(id);
        return store.loadSite(AppState.currentSiteId(ctx));
    }

    /** True when an explicitly bound site no longer exists. */
    public static boolean boundSiteMissing(Context ctx) {
        String id = boundSiteId(ctx);
        return !id.isEmpty() && store(ctx).loadSite(id) == null;
    }

    /** Human line for the missing-binding state, "" when fine. */
    public static String boundSiteMissingLine(Context ctx) {
        return boundSiteMissing(ctx)
                ? "原来绑定的网站已被删除，收款已暂停：不会自动改绑"
                        + "到当前网站（怕确认错商城的订单）。请点"
                        + "「选择绑定网站」重新绑定；已收到的到账都"
                        + "保存在待处理里，不会丢。"
                : "";
    }

    /**
     * Loopback port the bound site answers on: its own multi-site
     * port when set, otherwise the main server port.
     */
    public static int callbackPort(Context ctx, SiteStore.Site site) {
        if (site != null) {
            try {
                SiteConfig cfg = SiteConfig.load(store(ctx).siteDirOf(site));
                if (cfg.sitePort > 0
                        && !site.id.equals(AppState.currentSiteId(ctx))) {
                    return cfg.sitePort;
                }
            } catch (Exception ignored) { }
        }
        return AppState.port(ctx);
    }

    // ---- uploaded collection QR images (v2.6.1) ----

    /** APP-private folder holding the uploaded QR originals. */
    public static File qrDir(Context ctx) {
        return new File(ctx.getFilesDir(), PayQrCore.PRIVATE_DIR_NAME);
    }

    /** Uploaded QR original for a channel, or null when none. */
    public static File qrFile(Context ctx, String channel) {
        for (String ext : PayQrCore.ALLOWED_EXTS) {
            File f = new File(qrDir(ctx),
                    PayQrCore.privateFileName(channel, ext));
            if (f.isFile() && f.length() > 0) return f;
        }
        return null;
    }

    public static boolean hasQr(Context ctx, String channel) {
        return qrFile(ctx, channel) != null;
    }

    /**
     * True when this channel's QR is uploaded here AND the copy the
     * shop actually displays exists in the bound site's data/qrpay
     * (real file check, not the last sync status text).
     */
    public static boolean qrSyncedToSite(Context ctx, String channel) {
        if (!hasQr(ctx, channel)) return false;
        SiteStore.Site site = boundSite(ctx);
        if (site == null) return false;
        File dir = new File(site.dataDir, PayQrCore.SITE_DIR_NAME);
        for (String ext : PayQrCore.ALLOWED_EXTS) {
            File f = new File(dir, PayQrCore.siteFileName(channel, ext));
            if (f.isFile() && f.length() > 0) return true;
        }
        return false;
    }

    // ---- v2.10 setup checklist: manual confirms + skips ----
    // Things the app cannot read directly (WeChat/Alipay in-app
    // notice switches) are remembered once the user confirms;
    // channels the user does not take can be skipped.

    public static boolean setupManualDone(Context ctx, String key) {
        return AppState.safeBoolean(ctx, "paysetup_manual_" + key, false);
    }

    public static void setSetupManualDone(Context ctx, String key,
                                          boolean done) {
        AppState.prefs(ctx).edit()
                .putBoolean("paysetup_manual_" + key, done).apply();
    }

    public static boolean setupSkipped(Context ctx, String key) {
        return AppState.safeBoolean(ctx, "paysetup_skip_" + key, false);
    }

    public static void setSetupSkipped(Context ctx, String key,
                                       boolean skipped) {
        AppState.prefs(ctx).edit()
                .putBoolean("paysetup_skip_" + key, skipped).apply();
    }

    // Listener service heartbeat: proves the system actually
    // connected our NotificationListenerService, which the
    // enabled_notification_listeners setting alone does not.
    private static volatile long listenerConnectedAt = 0;
    private static volatile long lastHeardAt = 0;
    private static volatile String lastHeardPkg = "";

    public static void noteListenerConnected(Context ctx) {
        listenerConnectedAt = System.currentTimeMillis();
        // v4.1.4: a (re)connect ends any repair cycle.
        if (ctx != null) {
            try { PayHeal.onConnected(ctx); }
            catch (Throwable ignored) { }
        }
        // v3.5.0: listener (re)connected - flush any receipts
        // that were persisted while it was down.
        if (ctx != null) kickOutbox(ctx);
    }

    public static void noteListenerDisconnected() {
        listenerConnectedAt = 0;
    }

    public static void noteHeard(String pkg) {
        lastHeardAt = System.currentTimeMillis();
        lastHeardPkg = pkg == null ? "" : pkg;
    }

    public static boolean listenerConnected() {
        return listenerConnectedAt > 0;
    }

    /** Human heartbeat line for the payment page, "" when unknown. */
    public static String listenerHeartbeatLine() {
        if (!listenerConnected()) {
            return "监听服务还没连上：开好通知使用权后，"
                    + "如果一直这样，重启手机再看。";
        }
        if (lastHeardAt <= 0) {
            return "监听服务已连接，还没听到微信/支付宝通知"
                    + "（测一笔到账后这里会显示）。";
        }
        long mins = (System.currentTimeMillis() - lastHeardAt) / 60000;
        String who = PayWatchCore.PKG_WECHAT.equals(lastHeardPkg)
                ? "微信" : "支付宝";
        return "监听服务已连接，最近听到" + who + "通知："
                + (mins <= 0 ? "刚刚" : mins + " 分钟前") + "。";
    }


    // ---- v5.4.1 per-channel diagnosis records -----------------
    // Only times / amounts / plain failure reasons are kept.
    // Notification full text is never stored or uploaded.

    public static void noteHeard(Context ctx, String pkg) {
        noteHeard(pkg);
        if (ctx == null) return;
        String ch = PayWatchCore.PKG_ALIPAY.equals(pkg)
                ? PayWatchCore.CHANNEL_ALIPAY
                : PayWatchCore.CHANNEL_WECHAT;
        AppState.prefs(ctx).edit()
                .putLong("paydiag_heard_" + ch,
                        System.currentTimeMillis()).apply();
    }

    public static void noteParsed(Context ctx,
            PayWatchCore.Receipt receipt) {
        if (ctx == null || receipt == null) return;
        long now = System.currentTimeMillis();
        AppState.prefs(ctx).edit()
                .putLong("paydiag_parsed_" + receipt.channel, now)
                .putLong("paydiag_cents_" + receipt.channel,
                        receipt.amountCents)
                .putLong("paydiag_heard_" + receipt.channel, now)
                .remove("paydiag_fail_" + receipt.channel)
                .apply();
    }

    public static void noteParseFail(Context ctx, String pkg,
                                     String reason) {
        if (ctx == null) return;
        String ch = PayWatchCore.PKG_ALIPAY.equals(pkg)
                ? PayWatchCore.CHANNEL_ALIPAY
                : PayWatchCore.CHANNEL_WECHAT;
        AppState.prefs(ctx).edit()
                .putLong("paydiag_fail_at_" + ch,
                        System.currentTimeMillis())
                .putString("paydiag_fail_" + ch,
                        reason == null ? "" : reason)
                .apply();
    }

    public static boolean beginnerMode(Context ctx) {
        return AppState.safeBoolean(ctx, "pay_beginner_mode", true);
    }

    public static void setBeginnerMode(Context ctx, boolean on) {
        AppState.prefs(ctx).edit()
                .putBoolean("pay_beginner_mode", on).apply();
    }

    private static boolean appInstalled(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return ctx.getPackageManager()
                    .getLaunchIntentForPackage(pkg) != null;
        }
    }

    /** Snapshot of every link, from real recorded state only. */
    public static PayDiagCore.Snapshot diagSnapshot(Context ctx) {
        PayDiagCore.Snapshot s = new PayDiagCore.Snapshot();
        s.enabled = enabled(ctx);
        s.access = notificationAccessGranted(ctx);
        s.connected = listenerConnected();
        s.wechatInstalled = appInstalled(ctx, PayWatchCore.PKG_WECHAT);
        s.alipayInstalled = appInstalled(ctx, PayWatchCore.PKG_ALIPAY);
        s.wechatHeardAt = AppState.safeLong(ctx,
                "paydiag_heard_wechat", 0);
        s.alipayHeardAt = AppState.safeLong(ctx,
                "paydiag_heard_alipay", 0);
        s.wechatParsedAt = AppState.safeLong(ctx,
                "paydiag_parsed_wechat", 0);
        s.alipayParsedAt = AppState.safeLong(ctx,
                "paydiag_parsed_alipay", 0);
        s.wechatParsedCents = AppState.safeLong(ctx,
                "paydiag_cents_wechat", 0);
        s.alipayParsedCents = AppState.safeLong(ctx,
                "paydiag_cents_alipay", 0);
        s.wechatFailReason = AppState.safeString(ctx,
                "paydiag_fail_wechat", "");
        s.alipayFailReason = AppState.safeString(ctx,
                "paydiag_fail_alipay", "");
        s.wechatQr = hasQr(ctx, PayQrCore.CHANNEL_WECHAT);
        s.alipayQr = hasQr(ctx, PayQrCore.CHANNEL_ALIPAY);
        s.wechatQrReadable = s.wechatQr;
        s.alipayQrReadable = s.alipayQr;
        s.wechatQrSynced = qrSyncedToSite(ctx,
                PayQrCore.CHANNEL_WECHAT);
        s.alipayQrSynced = qrSyncedToSite(ctx,
                PayQrCore.CHANNEL_ALIPAY);
        SiteStore.Site site = boundSite(ctx);
        s.boundSiteMissing = boundSiteMissing(ctx);
        s.boundSiteName = site == null || boundSiteId(ctx).isEmpty()
                ? "" : site.name;
        s.serverRunning = ServerService.isRunning();
        s.secretSet = !secret(ctx).isEmpty();
        s.testPassedAt = testPassedAt(ctx);
        PayOutboxCore.Stats st = payStats(ctx);
        s.waiting = st.waiting;
        s.manual = st.manual;
        s.failed = st.failed;
        s.done = st.doneKept;
        s.duplicates = AppState.safeInt(ctx, "paydiag_duplicates", 0);
        for (PayOutboxCore.Event e : outboxEvents(ctx)) {
            long at = e.notifyTimeMs > 0 ? e.notifyTimeMs
                    : e.createdAtMs;
            if (at > s.lastArrivalAt) s.lastArrivalAt = at;
            if (e.state == PayOutboxCore.State.DONE && e.confirmed
                    && at > s.lastCallbackOkAt) {
                s.lastCallbackOkAt = at;
            }
            // A parsed receipt already in the outbox proves the
            // parse link even on installs from before v5.4.1.
            if (PayWatchCore.CHANNEL_ALIPAY.equals(e.channel)) {
                if (s.alipayParsedAt <= 0) {
                    s.alipayParsedAt = at;
                    s.alipayParsedCents = e.amountCents;
                }
                if (s.alipayHeardAt <= 0) s.alipayHeardAt = at;
            } else {
                if (s.wechatParsedAt <= 0) {
                    s.wechatParsedAt = at;
                    s.wechatParsedCents = e.amountCents;
                }
                if (s.wechatHeardAt <= 0) s.wechatHeardAt = at;
            }
        }
        if (lastConfirmedAt(ctx) > s.lastCallbackOkAt) {
            s.lastCallbackOkAt = lastConfirmedAt(ctx);
            if (s.done <= 0) s.done = 1;
        }
        return s;
    }

    /** Epoch ms of the last successful test callback, 0 = never. */
    public static long testPassedAt(Context ctx) {
        return AppState.safeLong(ctx, PREF_TEST_OK_AT, 0);
    }

    public static String payee(Context ctx) {
        String s = AppState.safeString(ctx, PREF_PAYEE, "");
        return s == null ? "" : s;
    }

    /** Save the payee name and sync it to the bound site. */
    public static String setPayee(Context ctx, String name) {
        AppState.prefs(ctx).edit().putString(PREF_PAYEE,
                name == null ? "" : name.trim()).apply();
        return syncToBoundSite(ctx);
    }

    /** Last sync outcome, for the settings page. */
    public static String syncStatus(Context ctx) {
        String s = AppState.safeString(ctx, PREF_SYNC_STATUS, "");
        return s == null ? "" : s;
    }

    /**
     * Save one picked QR image into the private folder, then sync
     * to the bound site. Blocking; call off-main. Returns null on
     * success (sync outcome is in syncStatus) or a human error.
     *
     * v4.1.7: no more 5 MB rejection. The pick is streamed to a
     * temp file (never whole-in-memory), and a big screenshot /
     * photo is auto-scaled and recompressed to a scannable JPEG
     * before storing. Small images keep their original bytes.
     * Formats Android itself can decode (incl. HEIC on phones
     * that support it) are converted instead of refused.
     */
    public static String saveQrImage(Context ctx, String channel,
                                     InputStream in, String mimeType) {
        if (in == null) {
            return "读不到这张图，请重新从相册选一次。";
        }
        if (!PayQrCore.isChannel(channel)) {
            return "不知道这是哪个收款码，请重新选一次。";
        }
        File dir = qrDir(ctx);
        if (!dir.exists() && !dir.mkdirs()) {
            return "保存失败：APP 里存不下这张图，请检查手机存储空间。";
        }
        File raw = new File(dir, channel + ".raw.tmp");
        File tmp = new File(dir, channel + ".tmp");
        try {
            long size = streamCapped(in, raw,
                    PayQrCore.MAX_IMAGE_BYTES);
            if (size < 0) {
                return "这张图大得不正常（超过 200MB），不像收款码截图，"
                        + "请确认选的是收款码图片。";
            }
            if (size == 0) {
                return "这张图是空的，读不到内容，请换一张收款码图片。";
            }
            byte[] head = readHead(raw, 64);
            String sniffed = PayQrCore.sniffExt(head);
            int[] bounds = probeBounds(raw);
            int w = bounds[0], h = bounds[1];
            boolean decodable = w > 0 && h > 0;
            String ext;
            if (PayQrCore.acceptOriginalBytes(sniffed)
                    && (!decodable
                        || !PayQrCore.needsCompression(size, w, h))) {
                // v4.1.8 路径1 原样拷贝: magic bytes say PNG/JPG/
                // WEBP/GIF, the browser can serve it. Never refuse
                // it just because this phone's decoder cannot
                // report bounds (the v4.1.7 failure).
                ext = sniffed;
                copyFile(raw, tmp);
            } else if (compressToJpeg(raw, tmp, w, h)) {
                // 路径2/3: BitmapFactory 多采样策略, then
                // ImageDecoder (HEIC/AVIF where supported).
                ext = "jpg";
            } else if (PayQrCore.acceptOriginalBytes(sniffed)) {
                // Compression failed but original is servable:
                // keep it whole rather than refusing the upload.
                ext = sniffed;
                copyFile(raw, tmp);
            } else {
                String reason = PayQrCore.decodeFailureReason(
                        size, mimeType, head, w, h);
                try {
                    AppState.appendLog(ctx, "收款码图片处理失败: "
                            + reason);
                } catch (Throwable ignored) { }
                return reason;
            }
            String err = PayQrCore.validateImage(channel, ext,
                    tmp.length());
            if (err != null) return err;
            // Replace any previous code for this channel, whatever
            // its old extension was, then move the new into place.
            deletePrivateVariants(ctx, channel);
            File dest = new File(dir,
                    PayQrCore.privateFileName(channel, ext));
            if (!tmp.renameTo(dest)) {
                return "保存失败，请重新选一次。";
            }
        } catch (IOException e) {
            String why = e instanceof java.io.FileNotFoundException
                    ? "文件找不到了" : "读取中途断了";
            return "读取这张图失败（" + why
                    + "），请重新从相册选一次；还不行把这条截图发我。";
        } catch (OutOfMemoryError e) {
            return "这张图太大了，手机内存不够处理，"
                    + "请先打开收款码截图，再选那张截图。";
        } finally {
            raw.delete();
            tmp.delete();
        }
        syncToBoundSite(ctx);
        // v5.3.0 一体化: uploading the QR is the last manual
        // step - auto-bind the site and auto-fill its payment
        // channels in the background.
        PayAuto.runAsync(ctx);
        return null;
    }

    /** Stream to file; returns bytes, or -1 when over cap. */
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

    /**
     * Decode downsampled, honour EXIF rotation, scale longest
     * side to PayQrCore.MAX_STORED_DIMENSION, flatten onto white
     * (QR codes need a light background), JPEG-encode stepping
     * quality down until near the target size. True on success.
     */
    private static byte[] readHead(File f, int max) throws IOException {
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

    /** Bounds via decodeFile, decodeStream and ImageDecoder. */
    private static int[] probeBounds(File raw) {
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(raw.getAbsolutePath(), b);
            if (b.outWidth > 0 && b.outHeight > 0) {
                return new int[]{b.outWidth, b.outHeight};
            }
        } catch (Throwable ignored) { }
        try (InputStream in = new FileInputStream(raw)) {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, b);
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

    /**
     * Decode with escalating strategies: sampled decodeFile,
     * larger samples, RGB_565, decodeStream, ImageDecoder
     * (software allocator, target size). Null only if all fail.
     */
    private static Bitmap decodeMulti(File raw, int srcW, int srcH) {
        int base = (srcW > 0 && srcH > 0)
                ? PayQrCore.sampleSizeFor(srcW, srcH) : 4;
        int[] samples = {base, base * 2, base * 4, 16, 32};
        for (int sample : samples) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = Math.max(1, sample);
                Bitmap bmp = BitmapFactory.decodeFile(
                        raw.getAbsolutePath(), o);
                if (bmp != null) return bmp;
            } catch (Throwable ignored) { }
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = Math.max(1, base);
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeFile(
                    raw.getAbsolutePath(), o);
            if (bmp != null) return bmp;
        } catch (Throwable ignored) { }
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
                            decoder.setAllocator(
                                    ImageDecoder.ALLOCATOR_SOFTWARE);
                            int w = info.getSize().getWidth();
                            int h = info.getSize().getHeight();
                            int longest = Math.max(w, h);
                            if (longest > PayQrCore
                                    .MAX_STORED_DIMENSION) {
                                double s = (double) PayQrCore
                                        .MAX_STORED_DIMENSION / longest;
                                decoder.setTargetSize(
                                        Math.max(1, (int) (w * s)),
                                        Math.max(1, (int) (h * s)));
                            }
                        });
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static boolean compressToJpeg(File raw, File dest,
                                          int srcW, int srcH) {
        return compressToJpeg(raw, dest, srcW, srcH,
                PayQrCore.MAX_STORED_DIMENSION,
                PayQrCore.COMPRESSED_TARGET_BYTES);
    }
    private static boolean compressToJpeg(File raw, File dest,
            int srcW, int srcH, int maxDim, long targetBytes) {
        Bitmap bmp = decodeMulti(raw, srcW, srcH);
        if (bmp == null) return false;
        try {
            bmp = applyExifRotation(raw, bmp);
            int[] dim = PayQrCore.scaledDimensions(
                    bmp.getWidth(), bmp.getHeight(), maxDim);
            if (dim[0] != bmp.getWidth()
                    || dim[1] != bmp.getHeight()) {
                Bitmap scaled = Bitmap.createScaledBitmap(
                        bmp, dim[0], dim[1], true);
                if (scaled != bmp) { bmp.recycle(); bmp = scaled; }
            }
            Bitmap flat = Bitmap.createBitmap(bmp.getWidth(),
                    bmp.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(flat);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(bmp, 0, 0, null);
            if (flat != bmp) { bmp.recycle(); bmp = flat; }
            int[] qualities = {92, 85, 75, 65};
            for (int q : qualities) {
                try (OutputStream os = new FileOutputStream(dest)) {
                    if (!bmp.compress(Bitmap.CompressFormat.JPEG,
                            q, os)) return false;
                } catch (IOException e) {
                    return false;
                }
                if (dest.length() <= targetBytes) {
                    return true;
                }
            }
            return dest.length() > 0;
        } finally {
            if (!bmp.isRecycled()) bmp.recycle();
        }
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

    /** Remove one channel's QR here and on the bound site. */
    public static String deleteQr(Context ctx, String channel) {
        deletePrivateVariants(ctx, channel);
        return syncToBoundSite(ctx);
    }

    private static void deletePrivateVariants(Context ctx, String channel) {
        for (String ext : PayQrCore.ALLOWED_EXTS) {
            new File(qrDir(ctx),
                    PayQrCore.privateFileName(channel, ext)).delete();
        }
        new File(qrDir(ctx), channel + ".jpeg").delete();
    }

    private static byte[] readCapped(InputStream in, long cap)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > cap) break;
        }
        return out.toByteArray();
    }

    /**
     * Copy the uploaded QR images + payee name into the bound
     * site's data/qrpay/ (fixed app_wechat.* / app_alipay.* names,
     * stale extensions removed) and rewrite app_qrpay.json, which
     * is what the shop reads to show the codes at checkout/recharge.
     * Blocking file IO; call off-main. Returns (and stores) a
     * human status line for the settings page.
     *
     * When nothing was ever uploaded in the APP and the site has no
     * manifest yet, nothing is written: an empty manifest must not
     * wipe codes the user uploaded in the shop admin before v2.6.1.
     * Once a manifest exists (or a code/payee is set), every sync
     * rewrites it, so deletions propagate.
     */
    public static synchronized String syncToBoundSite(Context ctx) {
        String status;
        try {
            status = syncToBoundSiteInner(ctx);
        } catch (Exception e) {
            AppState.appendLog(ctx, "收款码同步失败：" + e);
            status = "同步到网站失败，请稍后重新打开收款中心再试。"
                    + "收款码已保存在 APP 里，不会丢。";
        }
        AppState.prefs(ctx).edit()
                .putString(PREF_SYNC_STATUS, status).apply();
        return status;
    }

    private static String syncToBoundSiteInner(Context ctx)
            throws IOException {
        File wechat = qrFile(ctx, PayQrCore.CHANNEL_WECHAT);
        File alipay = qrFile(ctx, PayQrCore.CHANNEL_ALIPAY);
        String payee = payee(ctx);
        SiteStore.Site site = boundSite(ctx);
        if (site == null) {
            if (boundSiteMissing(ctx)) {
                return boundSiteMissingLine(ctx);
            }
            return (wechat == null && alipay == null && payee.isEmpty())
                    ? "还没上传收款码。上传后会自动同步到绑定的网站，"
                            + "顾客下单/充值时就能看到。"
                    : "收款码已保存在 APP 里；还没有网站，"
                            + "上传商城源码后打开这里会自动同步过去。";
        }
        File dir = new File(site.dataDir, PayQrCore.SITE_DIR_NAME);
        File manifest = new File(dir, PayQrCore.SITE_JSON_NAME);
        if (wechat == null && alipay == null && payee.isEmpty()
                && !manifest.isFile()) {
            return "还没上传收款码。上传后会自动同步到「" + site.name
                    + "」，不用再去商城后台传。";
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("网站数据文件夹建不出来");
        }
        String wechatName = syncOne(dir, PayQrCore.CHANNEL_WECHAT, wechat);
        String alipayName = syncOne(dir, PayQrCore.CHANNEL_ALIPAY, alipay);
        String json = PayQrCore.manifestJson(wechatName, alipayName,
                payee, System.currentTimeMillis() / 1000L);
        writeAtomically(manifest, json.getBytes(StandardCharsets.UTF_8));
        if (wechat == null && alipay == null) {
            return "已同步到「" + site.name
                    + "」，但还没上传收款码，顾客还看不到码。";
        }
        StringBuilder which = new StringBuilder();
        if (wechat != null) which.append("微信");
        if (alipay != null) {
            if (which.length() > 0) which.append("、");
            which.append("支付宝");
        }
        return "已同步到「" + site.name + "」（" + which
                + "收款码），顾客下单/充值时会显示这里上传的码。";
    }

    /**
     * Sync one channel into the site qrpay folder: copy the new
     * image in (via a temp name), drop stale-extension copies, or
     * remove every copy when the channel was deleted in the APP.
     * Returns the manifest file name, or "" when none.
     */
    private static String syncOne(File dir, String channel, File src)
            throws IOException {
        if (src == null) {
            deleteSiteVariants(dir, channel, null);
            return "";
        }
        String ext = PayQrCore.extForFileName(src.getName());
        // v5.1.1: customers fetch this image through the tunnel;
        // a multi-MB original screenshot made the QR crawl. Sync
        // a small (<=900px JPEG) copy to the site, keep the
        // original in the APP untouched.
        File small = null;
        if (src.length() > 300L * 1024) {
            small = new File(dir, channel + "_small.jpg.tmp");
            int[] b = probeBounds(src);
            if (!compressToJpeg(src, small, b[0], b[1], 900, 200L * 1024)
                    || small.length() == 0
                    || small.length() >= src.length()) {
                small.delete(); small = null;
            } else {
                ext = "jpg";
            }
        }
        String name = PayQrCore.siteFileName(channel, ext);
        File tmp = new File(dir, name + ".tmp");
        try (InputStream in = new FileInputStream(
                    small != null ? small : src);
             OutputStream os = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } catch (IOException e) {
            tmp.delete();
            throw e;
        } finally {
            if (small != null) small.delete();
        }
        deleteSiteVariants(dir, channel, name);
        File dest = new File(dir, name);
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new IOException("收款码图片写不进网站文件夹");
        }
        return name;
    }

    private static void deleteSiteVariants(File dir, String channel,
                                           String keepName) {
        for (String ext : PayQrCore.ALLOWED_EXTS) {
            String name = PayQrCore.siteFileName(channel, ext);
            if (!name.equals(keepName)) new File(dir, name).delete();
        }
        String jpeg = "app_" + channel + ".jpeg";
        if (!jpeg.equals(keepName)) new File(dir, jpeg).delete();
    }

    private static void writeAtomically(File dest, byte[] bytes)
            throws IOException {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        try (OutputStream os = new FileOutputStream(tmp)) {
            os.write(bytes);
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new IOException("收款码信息写不进网站文件夹");
        }
    }

    // ---- today's confirmed totals ----

    /** Today's auto-confirmed count + amount (resets at midnight). */
    public static PayQrCore.Today todaySummary(Context ctx) {
        PayQrCore.Today stored = PayQrCore.decodeToday(
                AppState.safeString(ctx, PREF_TODAY, ""));
        return PayQrCore.forDay(stored, PayQrCore.dayKey(
                System.currentTimeMillis(), TimeZone.getDefault()));
    }

    /** Epoch ms of the last auto-confirmed receipt, 0 = never.
        Heartbeat for the ongoing notification (v2.6.4). */
    public static long lastConfirmedAt(Context ctx) {
        return AppState.safeLong(ctx, PREF_LAST_CONFIRMED, 0);
    }

    private static synchronized void recordConfirmed(Context ctx,
                                                     long cents,
                                                     String channel) {
        PayQrCore.Today stored = PayQrCore.decodeToday(
                AppState.safeString(ctx, PREF_TODAY, ""));
        PayQrCore.Today next = PayQrCore.add(stored, PayQrCore.dayKey(
                System.currentTimeMillis(), TimeZone.getDefault()),
                cents, channel);
        AppState.prefs(ctx).edit()
                .putString(PREF_TODAY, PayQrCore.encodeToday(next))
                .putLong(PREF_LAST_CONFIRMED, System.currentTimeMillis())
                .apply();
    }

    // ---- records ----

    public static synchronized void addRecord(Context ctx, String line) {
        SharedPreferences p = AppState.prefs(ctx);
        String old = AppState.safeString(ctx, PREF_RECORDS, "");
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)
                .format(new Date());
        String entry = "[" + ts + "] " + line.replace('\n', ' ');
        String combined = old.isEmpty() ? entry : entry + "\n" + old;
        String[] lines = combined.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(lines.length, MAX_RECORDS); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines[i]);
        }
        p.edit().putString(PREF_RECORDS, sb.toString()).apply();
    }

    public static List<String> records(Context ctx) {
        String raw = AppState.safeString(ctx, PREF_RECORDS, "");
        List<String> out = new ArrayList<>();
        if (!raw.isEmpty()) {
            for (String l : raw.split("\n")) out.add(l);
        }
        return out;
    }

    // ---- v3.5.0 persistent callback outbox ----
    // A receipt is written to disk BEFORE any network attempt and
    // stays there until the shop confirms it, the shop records it
    // as unmatched (manual), or the retry budget runs out
    // (failed, manual retry entry). Process death, a stopped
    // site, a reboot or a listener reconnect can no longer lose
    // a payment: boot / server start / listener connect all kick
    // the drain, and the stable event id (= callback nonce) makes
    // every resend idempotent shop-side. Dedupe is per event
    // (notification key + post time), so two real payments of the
    // same amount are both delivered.

    private static final Object OUTBOX_LOCK = new Object();
    private static final String OUTBOX_FILE = "pay_outbox.txt";
    private static final java.util.concurrent.ScheduledExecutorService
            OUTBOX_EXEC = java.util.concurrent.Executors
            .newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "paywatch-outbox");
                t.setDaemon(true);
                return t;
            });
    private static final java.util.concurrent.atomic.AtomicBoolean
            OUTBOX_DRAINING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile java.util.concurrent.ScheduledFuture<?>
            outboxWake;

    private static File outboxFile(Context ctx) {
        return new File(ctx.getFilesDir(), OUTBOX_FILE);
    }

    /** Load events; caller must hold OUTBOX_LOCK. */
    private static List<PayOutboxCore.Event> loadOutboxLocked(
            Context ctx) {
        File f = outboxFile(ctx);
        if (!f.isFile()) return new ArrayList<>();
        try (InputStream in = new FileInputStream(f)) {
            byte[] bytes = readCapped(in, 4L * 1024 * 1024);
            return PayOutboxCore.decode(
                    new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            AppState.appendLog(ctx, "收款发件箱读取失败：" + e);
            return new ArrayList<>();
        }
    }

    /** Atomic durable save; caller must hold OUTBOX_LOCK. */
    private static boolean saveOutboxLocked(Context ctx,
                                            List<PayOutboxCore.Event> events) {
        List<PayOutboxCore.Event> kept = PayOutboxCore.prune(events);
        File dest = outboxFile(ctx);
        File tmp = new File(dest.getParentFile(), OUTBOX_FILE + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            os.write(PayOutboxCore.encode(kept)
                    .getBytes(StandardCharsets.UTF_8));
            os.flush();
            os.getFD().sync();
        } catch (Exception e) {
            tmp.delete();
            AppState.appendLog(ctx, "收款发件箱保存失败：" + e);
            return false;
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            AppState.appendLog(ctx, "收款发件箱保存失败：改名失败");
            return false;
        }
        return true;
    }

    /**
     * Persist one receipt, then kick the drain. Returns the
     * event (existing one when the same notification was already
     * recorded - a system re-post, not a second payment).
     * Safe to call from the notification listener thread: file
     * IO is one small append-style rewrite, network is async.
     */
    public static PayOutboxCore.Event enqueueReceipt(
            Context ctx, PayWatchCore.Receipt receipt,
            long notifyTimeMs, String notifKey) {
        long now = System.currentTimeMillis();
        long when = notifyTimeMs > 0 ? notifyTimeMs : now;
        PayOutboxCore.Event event;
        boolean duplicate;
        synchronized (OUTBOX_LOCK) {
            List<PayOutboxCore.Event> events = loadOutboxLocked(ctx);
            String id = PayOutboxCore.eventId(receipt.channel,
                    receipt.amountCents, when, notifKey);
            event = null;
            for (PayOutboxCore.Event e : events) {
                if (e.id.equals(id)) { event = e; break; }
            }
            duplicate = event != null;
            if (!duplicate) {
                event = PayOutboxCore.newEvent(receipt.channel,
                        receipt.amountCents, when, notifKey, now);
                events.add(event);
                saveOutboxLocked(ctx, events);
            }
        }
        if (duplicate) {
            AppState.prefs(ctx).edit().putInt("paydiag_duplicates",
                    AppState.safeInt(ctx, "paydiag_duplicates", 0) + 1)
                    .apply();
            AppState.appendLog(ctx, "收款系统：同一条到账通知重复推送，"
                    + "已按同一笔处理（" + receipt.channelLabel()
                    + " ¥" + receipt.amountYuan() + "）");
        }
        kickOutbox(ctx);
        if (!duplicate) {
            // v5.2.0: also match built-in 易支付 orders.
            try {
                PayEpay.onArrival(ctx, receipt.channel,
                        receipt.amountCents);
            } catch (Exception ignored) { }
        }
        return event;
    }

    /** Legacy entry: enqueue with receive time, drain inline. */
    public static String dispatch(Context ctx,
                                  PayWatchCore.Receipt receipt) {
        PayOutboxCore.Event e = enqueueReceipt(ctx, receipt,
                System.currentTimeMillis(), "");
        drainOutbox(ctx.getApplicationContext());
        synchronized (OUTBOX_LOCK) {
            for (PayOutboxCore.Event cur : loadOutboxLocked(ctx)) {
                if (cur.id.equals(e.id)) {
                    return cur.channelLabel() + "到账 ¥"
                            + cur.amountYuan() + " → "
                            + (cur.message.isEmpty()
                                    ? "已记录，等待自动确认重试"
                                    : cur.message);
                }
            }
        }
        return receipt.channelLabel() + "到账 ¥"
                + receipt.amountYuan() + " → 已记录，等待自动确认";
    }

    /**
     * Ask the outbox to send whatever is due. Called on receipt,
     * boot / app start, server start and listener reconnect.
     * Cheap no-op when nothing is waiting.
     */
    public static void kickOutbox(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        try {
            OUTBOX_EXEC.execute(() -> {
                try {
                    drainOutbox(app);
                } catch (Throwable e) {
                    try {
                        AppState.appendLog(app,
                                "收款发件箱补发出错（已拦下）：" + e);
                    } catch (Throwable ignored) { }
                }
            });
        } catch (Throwable ignored) { }
    }

    private static void scheduleOutboxWake(Context app, long delayMs) {
        synchronized (OUTBOX_LOCK) {
            if (outboxWake != null) outboxWake.cancel(false);
            long delay = Math.max(1_000L,
                    Math.min(delayMs, 30L * 60_000L));
            outboxWake = OUTBOX_EXEC.schedule(
                    () -> drainOutbox(app), delay,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Send every due event once, persist each transition, emit
     * terminal notifications/records exactly once, and arm the
     * wake timer for the next backoff. Single-drainer guarded.
     */
    static void drainOutbox(Context app) {
        if (!OUTBOX_DRAINING.compareAndSet(false, true)) return;
        try {
            while (true) {
                long now = System.currentTimeMillis();
                PayOutboxCore.Event due = null;
                List<PayOutboxCore.Event> unnotified =
                        new ArrayList<>();
                synchronized (OUTBOX_LOCK) {
                    List<PayOutboxCore.Event> events =
                            loadOutboxLocked(app);
                    for (PayOutboxCore.Event e : events) {
                        if (e.terminal() && !e.notified) {
                            unnotified.add(e);
                        } else if (due == null
                                && PayOutboxCore.isDue(e, now)) {
                            due = e;
                        }
                    }
                }
                // Terminal events whose notification was lost to a
                // crash between save and notify: emit once now.
                for (PayOutboxCore.Event e : unnotified) {
                    emitTerminal(app, e);
                }
                if (due == null) break;
                processEvent(app, due);
            }
            long now = System.currentTimeMillis();
            long next;
            synchronized (OUTBOX_LOCK) {
                next = PayOutboxCore.nextDueAtMs(
                        loadOutboxLocked(app), now);
            }
            if (next > now) scheduleOutboxWake(app, next - now);
        } finally {
            OUTBOX_DRAINING.set(false);
        }
    }

    private static void processEvent(Context app,
                                     PayOutboxCore.Event event) {
        long now = System.currentTimeMillis();
        // Site stopped / secret missing: wait without burning the
        // retry budget; server start / test success re-kicks.
        if (!ServerService.isRunning()) {
            updateEvent(app, event.id, e -> PayOutboxCore.defer(e,
                    "网站还没启动，启动后自动补发确认",
                    System.currentTimeMillis(), 15_000L));
            return;
        }
        if (boundSiteMissing(app)) {
            updateEvent(app, event.id, e -> PayOutboxCore.defer(e,
                    boundSiteMissingLine(app),
                    System.currentTimeMillis(), 30_000L));
            warnOnce(app, event, boundSiteMissingLine(app));
            return;
        }
        if (secret(app).isEmpty()) {
            updateEvent(app, event.id, e -> PayOutboxCore.defer(e,
                    "还没生成密钥，先在收款中心里生成并填到商城后台",
                    System.currentTimeMillis(), 30_000L));
            warnOnce(app, event,
                    "还没生成密钥，填好后会自动补发确认");
            return;
        }
        updateEvent(app, event.id,
                e -> PayOutboxCore.markSending(e,
                        System.currentTimeMillis()));
        CallbackResult cb;
        try {
            cb = postCallbackOnce(app, event.channel,
                    event.amountCents, false, event.nonce(),
                    event.id);
        } catch (Throwable t) {
            cb = new CallbackResult("连不上商城：" + t, false,
                    "", "", false, PayOutboxCore.Outcome.RETRYABLE);
        }
        final CallbackResult result = cb;
        PayOutboxCore.Event after = updateEvent(app, event.id, e -> {
            e.kind = result.kind;
            if (!result.orderNo.isEmpty()) e.orderNo = result.orderNo;
            if (!result.reason.isEmpty()) e.reason = result.reason;
            if (!result.candidates.isEmpty()) {
                e.candidates = result.candidates;
            }
            PayOutboxCore.applyOutcome(e, result.outcome,
                    result.message, System.currentTimeMillis());
        });
        if (after == null) return;
        if (after.terminal()) {
            emitTerminal(app, after);
        } else if (after.attempts >= 3) {
            warnOnce(app, after, after.message
                    + "。APP 会继续自动重试（已试 "
                    + after.attempts + " 次），也可以去商城后台"
                    + "手动确认。");
        }
        AppState.appendLog(app, "收款系统：" + after.channelLabel()
                + "到账 ¥" + after.amountYuan() + " → "
                + after.message + "（状态 " + after.state
                + "，已试 " + after.attempts + " 次）");
    }

    private interface EventEdit {
        void apply(PayOutboxCore.Event e);
    }

    /** Load, edit one event, save; returns the edited copy. */
    private static PayOutboxCore.Event updateEvent(
            Context app, String id, EventEdit edit) {
        synchronized (OUTBOX_LOCK) {
            List<PayOutboxCore.Event> events = loadOutboxLocked(app);
            for (PayOutboxCore.Event e : events) {
                if (e.id.equals(id)) {
                    edit.apply(e);
                    saveOutboxLocked(app, events);
                    return e;
                }
            }
            return null;
        }
    }

    /** "Still retrying" heads-up, at most once per event. */
    private static void warnOnce(Context app,
                                 PayOutboxCore.Event event,
                                 String detail) {
        boolean shouldWarn;
        synchronized (OUTBOX_LOCK) {
            List<PayOutboxCore.Event> events = loadOutboxLocked(app);
            shouldWarn = false;
            for (PayOutboxCore.Event e : events) {
                if (e.id.equals(event.id) && !e.warned
                        && !e.terminal()) {
                    e.warned = true;
                    shouldWarn = true;
                }
            }
            if (shouldWarn) saveOutboxLocked(app, events);
        }
        if (shouldWarn) {
            Notify.pay(app, event.channelLabel() + "到账 ¥"
                    + event.amountYuan() + "，还没自动确认", detail);
        }
    }

    /**
     * Terminal transition side effects, exactly once: today's
     * totals (confirmed only), heads-up notification, record.
     * The notified flag is persisted after emitting; a crash in
     * between re-emits on next drain rather than losing it.
     */
    private static void emitTerminal(Context app,
                                     PayOutboxCore.Event event) {
        synchronized (OUTBOX_LOCK) {
            List<PayOutboxCore.Event> events = loadOutboxLocked(app);
            boolean already = true;
            for (PayOutboxCore.Event e : events) {
                if (e.id.equals(event.id)) already = e.notified;
            }
            if (already) return;
        }
        if (event.state == PayOutboxCore.State.DONE
                && event.confirmed) {
            recordConfirmed(app, event.amountCents, event.channel);
            boolean recharge = "recharge".equals(event.kind);
            Notify.pay(app,
                    event.channelLabel() + "到账 ¥"
                            + event.amountYuan(),
                    (recharge ? "已自动确认充值到账" : "已自动确认发卡")
                            + (event.orderNo.isEmpty() ? ""
                                    : "（订单 " + event.orderNo + "）")
                            + "。今日已确认 "
                            + todaySummary(app).count + " 笔，共 ¥"
                            + todaySummary(app).amountYuan() + "。");
        } else {
            Notify.pay(app,
                    event.channelLabel() + "到账 ¥"
                            + event.amountYuan() + "，还没自动确认",
                    event.message + "。点开收款中心看待处理记录，"
                            + "或去商城后台手动确认。");
        }
        String line = event.channelLabel() + "到账 ¥"
                + event.amountYuan() + " → " + event.message;
        addRecord(app, line);
        HistoryLog.record(app,
                event.state == PayOutboxCore.State.DONE
                        ? com.phoneserver.app.core.HistoryCore.PAY
                        : com.phoneserver.app.core.HistoryCore.ANOMALY,
                line);
        updateEvent(app, event.id, e -> e.notified = true);
    }

    // ---- outbox status / manual entry (for the payment page) ----

    /** All events, newest first. */
    public static List<PayOutboxCore.Event> outboxEvents(Context ctx) {
        synchronized (OUTBOX_LOCK) {
            List<PayOutboxCore.Event> events = loadOutboxLocked(ctx);
            java.util.Collections.reverse(events);
            return events;
        }
    }

    /** One-line summary; "" when the outbox is empty/all done. */
    public static String outboxSummaryLine(Context ctx) {
        int waiting = 0, manual = 0, failed = 0;
        for (PayOutboxCore.Event e : outboxEvents(ctx)) {
            switch (e.state) {
                case PENDING:
                case SENDING:
                    waiting++;
                    break;
                case MANUAL:
                    manual++;
                    break;
                case FAILED:
                    failed++;
                    break;
                default:
                    break;
            }
        }
        if (waiting == 0 && manual == 0 && failed == 0) return "";
        StringBuilder sb = new StringBuilder("待处理到账：");
        if (waiting > 0) sb.append(waiting).append(" 笔等待自动重试");
        if (manual > 0) {
            if (waiting > 0) sb.append("，");
            sb.append(manual).append(" 笔商城没匹配到订单、需手动确认");
        }
        if (failed > 0) {
            if (waiting > 0 || manual > 0) sb.append("，");
            sb.append(failed).append(" 笔多次重试没成功");
        }
        sb.append("。到账记录已保存在手机里，不会丢。");
        return sb.toString();
    }

    /** v3.7.0 payment-centre statistics from the real outbox. */
    public static PayOutboxCore.Stats payStats(Context ctx) {
        return PayOutboxCore.stats(outboxEvents(ctx));
    }

    /** Human lines for MANUAL / FAILED events (manual entry). */
    public static List<String> outboxManualLines(Context ctx) {
        List<String> out = new ArrayList<>();
        for (PayOutboxCore.Event e : manualEvents(ctx)) {
            out.add(manualLine(e));
        }
        return out;
    }

    /** Events waiting in the manual workbench, newest first. */
    public static List<PayOutboxCore.Event> manualEvents(Context ctx) {
        List<PayOutboxCore.Event> out = new ArrayList<>();
        for (PayOutboxCore.Event e : outboxEvents(ctx)) {
            if (e.needsManual()) out.add(e);
        }
        return out;
    }

    public static String manualLine(PayOutboxCore.Event e) {
        String label = PayOutboxCore.reasonLabel(e.reason);
        StringBuilder sb = new StringBuilder();
        sb.append(e.channelLabel()).append(" ¥").append(e.amountYuan());
        if (!label.isEmpty()) sb.append("（").append(label).append("）");
        sb.append("：").append(e.message);
        if (e.candidates != null && !e.candidates.isEmpty()) {
            sb.append("。可能是订单：")
                    .append(e.candidates.replace(",", "、"));
        }
        return sb.toString();
    }

    /** Audit trail lines for one event (workbench detail). */
    public static List<String> auditLines(PayOutboxCore.Event e) {
        List<String> out = new ArrayList<>();
        if (e == null || e.audit == null || e.audit.isEmpty()) {
            return out;
        }
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
                "MM-dd HH:mm", Locale.ROOT);
        for (String line : e.audit.split("\n")) {
            int sp = line.indexOf(' ');
            if (sp > 0) {
                try {
                    long at = Long.parseLong(line.substring(0, sp));
                    out.add("[" + fmt.format(new Date(at)) + "] "
                            + line.substring(sp + 1));
                    continue;
                } catch (Exception ignored) { }
            }
            out.add(line);
        }
        return out;
    }

    /**
     * Workbench resend one event. MANUAL gets a fresh shop
     * nonce (original burned as unmatched), FAILED keeps its
     * nonce (delivery unknown). Audit-trailed either way.
     */
    public static boolean resendEvent(Context ctx, String eventId) {
        boolean[] done = {false};
        updateEvent(ctx, eventId, e -> {
            if (e.needsManual()) {
                PayOutboxCore.resend(e, System.currentTimeMillis());
                done[0] = true;
            }
        });
        if (done[0]) {
            addRecord(ctx, "待处理到账已人工重发");
            kickOutbox(ctx);
        }
        return done[0];
    }

    /**
     * Workbench confirm-to-order / reject. Sends the signed
     * manual action to the shop; only a shop-confirmed answer
     * resolves the event locally (and counts today for a
     * confirm). An old-template shop that does not know the
     * action leaves the event in the workbench with the audit
     * trail showing the attempt - never a silent local-only
     * "confirmed" while the shop never delivered.
     * Blocking; call off-main. Returns a human result line.
     */
    public static String manualAction(Context ctx, String eventId,
                                      boolean confirm,
                                      String orderNo) {
        PayOutboxCore.Event event = null;
        for (PayOutboxCore.Event e : outboxEvents(ctx)) {
            if (e.id.equals(eventId)) event = e;
        }
        if (event == null || !event.needsManual()) {
            return "这笔已经处理过了，刷新看看。";
        }
        if (boundSiteMissing(ctx)) {
            return boundSiteMissingLine(ctx);
        }
        if (!ServerService.isRunning()) {
            return "网站还没启动，先启动服务器再确认。";
        }
        String secret = secret(ctx);
        if (secret.isEmpty()) {
            return "还没生成密钥，先在收款中心里生成并填到商城后台。";
        }
        String action = confirm ? "manual_confirm" : "manual_reject";
        String picked = orderNo == null ? "" : orderNo.trim();
        if (confirm && picked.isEmpty()) {
            return "先选或填订单号。";
        }
        long now = System.currentTimeMillis();
        updateEvent(ctx, eventId, e -> e.addAudit(confirm
                ? "人工选订单确认（发送中）：" + picked
                : "人工驳回（发送中）", now));
        SiteStore.Site site = boundSite(ctx);
        int port = callbackPort(ctx, site);
        String url = "http://127.0.0.1:" + port
                + PayWatchCore.CALLBACK_PATH;
        String body = PayWatchCore.manualBody(secret, event.channel,
                event.amountCents, now / 1000L, event.nonce(),
                event.id, action, picked);
        String resp;
        try {
            resp = httpPost(url, body);
        } catch (Exception ex) {
            String msg = "连不上商城，这笔还留在待处理里，"
                    + "网站启动后再试。";
            updateEvent(ctx, eventId,
                    e -> e.addAudit("人工处理没送达：" + msg,
                            System.currentTimeMillis()));
            return msg;
        }
        boolean ok = confirm
                ? (resp.contains("\"matched\":true")
                        && resp.contains("\"manual\":true"))
                : resp.contains("\"rejected\":true");
        if (!ok) {
            String why = resp.contains("bad_sign")
                    ? "商城没认这个确认（密钥不一致，或商城还是旧模板"
                            + "不支持 APP 里选订单确认）。请去商城后台"
                            + "手动确认这一笔，确认完回来点驳回清掉，"
                            + "或更新商城模板后再试。"
                    : resp.contains("amount_mismatch")
                    ? "这个订单的金额和到账金额对不上，已拦下，"
                            + "请核对订单号再选。"
                    : resp.contains("order_not_found")
                    ? "商城里找不到这个订单号，请核对后再选。"
                    : resp.contains("order_not_pending")
                    ? "这个订单已经不是待支付状态了（可能已确认/"
                            + "已取消），请去商城后台核对。"
                    : "商城没有确认成功：" + describeResponse(resp, false)
                            + "。这笔还留在待处理里。";
            updateEvent(ctx, eventId,
                    e -> e.addAudit("人工处理未成功：" + why,
                            System.currentTimeMillis()));
            addRecord(ctx, event.channelLabel() + "到账 ¥"
                    + event.amountYuan() + " 人工处理未成功");
            return why;
        }
        long doneAt = System.currentTimeMillis();
        if (confirm) {
            updateEvent(ctx, eventId, e -> {
                e.kind = extract(resp, "qrpay_kind");
                PayOutboxCore.resolveConfirmed(e, picked, doneAt);
                e.notified = true;
            });
            // v3.7.0 caliber: manual workbench confirms do NOT
            // enter the 今日自动确认收款 totals; they are counted
            // separately in the payment-centre statistics.
            String line = event.channelLabel() + "到账 ¥"
                    + event.amountYuan() + " → 已人工确认到订单 "
                    + picked;
            HistoryLog.record(ctx,
                    com.phoneserver.app.core.HistoryCore.PAY,
                    line);
            addRecord(ctx, line);
            AppState.appendLog(ctx, "收款系统：" + line);
            return "已确认到订单 " + picked
                    + "，商城已发卡/入账。";
        }
        updateEvent(ctx, eventId, e -> {
            PayOutboxCore.resolveRejected(e, doneAt);
            e.notified = true;
        });
        String line = event.channelLabel() + "到账 ¥"
                + event.amountYuan() + " → 已人工驳回";
        addRecord(ctx, line);
        AppState.appendLog(ctx, "收款系统：" + line);
        return "已驳回，这笔不再待处理（没有确认任何订单）。";
    }

    public static boolean hasRetryableFailed(Context ctx) {
        for (PayOutboxCore.Event e : outboxEvents(ctx)) {
            if (e.state == PayOutboxCore.State.FAILED) return true;
        }
        return false;
    }

    /**
     * Manual retry entry: requeue every FAILED event (same event
     * id / nonce, so the shop stays idempotent) and kick.
     * Returns how many were requeued.
     */
    public static int retryFailedOutbox(Context ctx) {
        int n = 0;
        synchronized (OUTBOX_LOCK) {
            List<PayOutboxCore.Event> events = loadOutboxLocked(ctx);
            long now = System.currentTimeMillis();
            for (PayOutboxCore.Event e : events) {
                if (e.state == PayOutboxCore.State.FAILED) {
                    PayOutboxCore.requeue(e, now);
                    n++;
                }
            }
            if (n > 0) saveOutboxLocked(ctx, events);
        }
        if (n > 0) kickOutbox(ctx);
        return n;
    }

    /** Test button: signed test callback, no order touched. */
    public static String testCallback(Context ctx) {
        // Test callbacks never count toward today's totals and
        // never enter the outbox.
        String nonce = PayWatchCore.generateNonce();
        String result = postCallbackOnce(ctx,
                PayWatchCore.CHANNEL_WECHAT, 1, true, nonce).message;
        if ("商城已收到，密钥和网址都对".equals(result)) {
            AppState.prefs(ctx).edit().putLong(PREF_TEST_OK_AT,
                    System.currentTimeMillis()).apply();
            // Config just proven good: give failed receipts
            // another run automatically.
            retryFailedOutbox(ctx);
            kickOutbox(ctx);
        }
        addRecord(ctx, "测试回调 → " + result);
        AppState.appendLog(ctx, "收款系统：测试回调 → " + result);
        return result;
    }

    private static final class CallbackResult {
        final String message;
        /** Shop matched and auto-confirmed an order. */
        final boolean confirmed;
        /** "recharge" / "order" from qrpay_kind, "" when unknown. */
        final String kind;
        final String orderNo;
        /** Shop received and processed it (match/duplicate/unmatched). */
        final boolean processed;
        final PayOutboxCore.Outcome outcome;
        final String reason;
        final String candidates;

        CallbackResult(String message, boolean confirmed,
                       String kind, String orderNo, boolean processed,
                       PayOutboxCore.Outcome outcome) {
            this.message = message;
            this.confirmed = confirmed;
            this.kind = kind == null ? "" : kind;
            this.orderNo = orderNo == null ? "" : orderNo;
            this.processed = processed;
            this.outcome = outcome;
            this.reason = "";
            this.candidates = "";
        }
        CallbackResult(String message, boolean confirmed,
                       String kind, String orderNo, boolean processed,
                       PayOutboxCore.Outcome outcome, String reason,
                       String candidates) {
            this.message = message;
            this.confirmed = confirmed;
            this.kind = kind == null ? "" : kind;
            this.orderNo = orderNo == null ? "" : orderNo;
            this.processed = processed;
            this.outcome = outcome;
            this.reason = reason == null ? "" : reason;
            this.candidates = candidates == null ? "" : candidates;
        }
    }

    /**
     * One callback attempt. v2 signature first (covers the test
     * flag + event id); a shop still on the old template answers
     * bad_sign, so retry once with the legacy signature and the
     * same nonce - already-running shops keep working after an
     * APP update. Fresh timestamp per attempt keeps retries
     * inside the shop's freshness window; the nonce (event id)
     * never changes, so the shop side stays idempotent.
     */
    private static CallbackResult postCallbackOnce(
            Context ctx, String channel, long amountCents,
            boolean test, String eventId) {
        return postCallbackOnce(ctx, channel, amountCents, test,
                eventId, eventId);
    }

    private static CallbackResult postCallbackOnce(
            Context ctx, String channel, long amountCents,
            boolean test, String nonce, String eventId) {
        String secret = secret(ctx);
        if (secret.isEmpty()) {
            return new CallbackResult(
                    "还没生成密钥，先在收款中心里生成并填到商城后台",
                    false, "", "", false,
                    PayOutboxCore.Outcome.RETRYABLE);
        }
        SiteStore.Site site = boundSite(ctx);
        int port = callbackPort(ctx, site);
        String url = "http://127.0.0.1:" + port
                + PayWatchCore.CALLBACK_PATH;
        long ts = System.currentTimeMillis() / 1000L;
        // v5.1.1: once a shop proved it only speaks the legacy
        // signature, send legacy first - one POST instead of two
        // on every receipt.
        boolean legacyFirst = AppState.safeString(ctx,
                "pay_legacy_shop", "").equals(url);
        String bodyV2 = legacyFirst
                ? PayWatchCore.callbackBody(secret, channel,
                        amountCents, ts, nonce, test)
                : PayWatchCore.callbackBodyV2(secret, channel,
                        amountCents, ts, nonce, test, eventId);
        try {
            String resp = httpPost(url, bodyV2);
            if (!legacyFirst && resp != null
                    && resp.contains("bad_sign")) {
                // Old-template shop (or wrong secret): one legacy
                // attempt distinguishes the two.
                long ts2 = System.currentTimeMillis() / 1000L;
                String legacy = PayWatchCore.callbackBody(secret,
                        channel, amountCents, ts2, nonce, test);
                resp = httpPost(url, legacy);
                if (resp == null || !resp.contains("bad_sign")) {
                    AppState.prefs(ctx).edit().putString(
                            "pay_legacy_shop", url).apply();
                }
            }
            PayOutboxCore.Outcome outcome =
                    PayOutboxCore.classify(resp);
            boolean processed =
                    outcome != PayOutboxCore.Outcome.RETRYABLE;
            return new CallbackResult(describeResponse(resp, test),
                    !test && outcome
                            == PayOutboxCore.Outcome.CONFIRMED,
                    extract(resp, "qrpay_kind"),
                    extract(resp, "order_no"), processed, outcome,
                    PayOutboxCore.reasonOf(resp),
                    PayOutboxCore.candidatesOf(resp));
        } catch (Exception e) {
            AppState.appendLog(ctx, "收款回调失败：" + e);
            return new CallbackResult(
                    "连不上商城（网站没启动或端口不对？）。"
                            + "到账已记录，会自动重试，"
                            + "也可以在商城后台手动确认",
                    false, "", "", false,
                    PayOutboxCore.Outcome.RETRYABLE);
        }
    }

    private static String describeResponse(String resp, boolean test) {
        if (resp == null) resp = "";
        // Duplicate first: it also carries matched:true when the
        // first attempt succeeded, and matched:false when it did
        // not. Reporting either as a fresh confirm is wrong.
        if (PayQrCore.isDuplicateResponse(resp)) {
            return resp.contains("\"matched\":true")
                    ? "已处理过（重复回调，商城之前已确认，不重复计数）"
                    : "已处理过（重复回调，商城之前没匹配到订单，"
                            + "请在商城后台手动确认）";
        }
        if (resp.contains("\"matched\":true")) {
            String order = extract(resp, "order_no");
            boolean recharge = "recharge".equals(
                    extract(resp, "qrpay_kind"));
            return (recharge ? "已自动确认充值" : "已自动确认发卡")
                    + (order.isEmpty() ? "" : "（订单 " + order + "）");
        }
        if (test && resp.contains("\"test\":true")) {
            return "商城已收到，密钥和网址都对";
        }
        String reason = PayOutboxCore.reasonOf(resp);
        if ("ambiguous".equals(reason)) {
            return "有多个同金额订单，分不清是哪一笔，已记录待人工"
                    + "处理：到收款中心待处理里选订单确认";
        }
        if ("late".equals(reason)) {
            return "订单尾数已过期才到账（迟付），没有自动发卡，"
                    + "已记录待人工处理：核对后在待处理里确认";
        }
        if (resp.contains("deliver_failed")) {
            return "匹配到订单但发卡/入账失败，已记录待人工处理";
        }
        if (resp.contains("\"matched\":false")) {
            return "商城收到但没匹配到订单（金额不对或订单已过期），"
                    + "已记录待人工处理";
        }
        if (resp.contains("bad_sign")) {
            return "密钥不一致：商城后台填的密钥要和 APP 里的一模一样";
        }
        if (resp.contains("vmq_disabled")) {
            return "商城后台还没开启 V免签自动确认";
        }
        if (resp.contains("stale")) {
            return "手机时间不对，校准系统时间后重试";
        }
        String trimmed = resp.trim();
        if (trimmed.length() > 120) trimmed = trimmed.substring(0, 120);
        return "商城返回：" + (trimmed.isEmpty() ? "（空）" : trimmed);
    }

    private static String extract(String json, String field) {
        String needle = "\"" + field + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) return "";
        int start = i + needle.length();
        int end = json.indexOf('"', start);
        return end > start ? json.substring(start, end) : "";
    }

    private static String httpPost(String url, String body) throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(1500);
        conn.setReadTimeout(4000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded; charset=utf-8");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        conn.setRequestProperty("Content-Length",
                String.valueOf(bytes.length));
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream()
                : conn.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (in != null) {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String l;
                while ((l = br.readLine()) != null) sb.append(l);
            }
        }
        conn.disconnect();
        if (code >= 500) {
            throw new java.io.IOException("HTTP " + code + " " + sb);
        }
        return sb.toString();
    }
}
