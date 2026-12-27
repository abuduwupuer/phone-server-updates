package com.phoneserver.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.text.TextUtils;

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
    private static final long DEDUPE_WINDOW_MS = 90_000L;

    private PayWatch() { }

    // ---- settings ----

    public static boolean enabled(Context ctx) {
        return AppState.safeBoolean(ctx, PREF_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean on) {
        AppState.prefs(ctx).edit().putBoolean(PREF_ENABLED, on).apply();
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

    /** Bound site, falling back to the current site when unset/gone. */
    public static SiteStore.Site boundSite(Context ctx) {
        SiteStore store = store(ctx);
        String id = boundSiteId(ctx);
        SiteStore.Site site = id.isEmpty() ? null : store.loadSite(id);
        if (site == null) site = store.loadSite(AppState.currentSiteId(ctx));
        return site;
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

    public static void noteListenerConnected() {
        listenerConnectedAt = System.currentTimeMillis();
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
     * The real type is sniffed from the bytes, so a renamed or
     * HEIC file is rejected instead of breaking the shop page.
     */
    public static String saveQrImage(Context ctx, String channel,
                                     InputStream in, String mimeType) {
        if (in == null) {
            return "读不到这张图，请重新从相册选一次。";
        }
        byte[] bytes;
        try {
            bytes = readCapped(in, PayQrCore.MAX_IMAGE_BYTES + 1);
        } catch (IOException e) {
            return "读取这张图失败，请重新从相册选一次。";
        }
        String ext = PayQrCore.sniffExt(bytes);
        String err = PayQrCore.validateImage(channel, ext, bytes.length);
        if (err != null) return err;
        File dir = qrDir(ctx);
        if (!dir.exists() && !dir.mkdirs()) {
            return "保存失败：APP 里存不下这张图，请检查手机存储空间。";
        }
        File tmp = new File(dir, channel + ".tmp");
        try (OutputStream os = new FileOutputStream(tmp)) {
            os.write(bytes);
        } catch (IOException e) {
            tmp.delete();
            return "保存失败，请检查手机存储空间后重试。";
        }
        // Replace any previous code for this channel, whatever its
        // old extension was, then move the new one into place.
        deletePrivateVariants(ctx, channel);
        File dest = new File(dir, PayQrCore.privateFileName(channel, ext));
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            return "保存失败，请重新选一次。";
        }
        syncToBoundSite(ctx);
        return null;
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
            status = "同步到网站失败，请稍后重新打开收款系统再试。"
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
        String name = PayQrCore.siteFileName(channel, ext);
        File tmp = new File(dir, name + ".tmp");
        try (InputStream in = new FileInputStream(src);
             OutputStream os = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } catch (IOException e) {
            tmp.delete();
            throw e;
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
                                                     long cents) {
        PayQrCore.Today stored = PayQrCore.decodeToday(
                AppState.safeString(ctx, PREF_TODAY, ""));
        PayQrCore.Today next = PayQrCore.add(stored, PayQrCore.dayKey(
                System.currentTimeMillis(), TimeZone.getDefault()), cents);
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

    // ---- callback ----

    private static final com.phoneserver.app.core.AttemptGate.Dedupe DEDUPE =
            new com.phoneserver.app.core.AttemptGate.Dedupe(DEDUPE_WINDOW_MS);

    /**
     * Handle one parsed receipt: dedupe re-posted notifications,
     * then POST the signed callback with retries (same nonce, so
     * the shop side stays idempotent). Blocking; call off-main.
     * Returns a human result line, also written to records/log.
     */
    public static String dispatch(Context ctx, PayWatchCore.Receipt receipt) {
        // Keyed without a time bucket: a re-post must not slip through just
        // because it crossed a 90s boundary, or while the first callback
        // is still retrying.
        String key = receipt.channel + "|" + receipt.amountCents;
        if (!DEDUPE.begin(key, android.os.SystemClock.elapsedRealtime())) {
            return "重复通知已忽略（" + receipt.channelLabel()
                    + " ¥" + receipt.amountYuan() + "）";
        }
        CallbackResult cb = null;
        try {
            cb = postCallback(ctx, receipt.channel,
                    receipt.amountCents, false);
        } finally {
            // A callback that never reached the shop stays retryable.
            DEDUPE.end(key, cb != null && cb.processed,
                    android.os.SystemClock.elapsedRealtime());
        }
        if (cb.confirmed) {
            // Only a real auto-confirmation counts toward today;
            // duplicates / unmatched / failures must not inflate it.
            recordConfirmed(ctx, receipt.amountCents);
            // v2.6.4: heads-up pay_event notification (switch
            // notify_pay, default on). The shop callback carries
            // qrpay_kind (order=recharge distinction) + order_no,
            // but there is no new-order event source in the app,
            // so no order_event is posted from here.
            boolean recharge = "recharge".equals(cb.kind);
            Notify.pay(ctx,
                    receipt.channelLabel() + "到账 ¥"
                            + receipt.amountYuan(),
                    (recharge ? "已自动确认充值到账" : "已自动确认发卡")
                            + (cb.orderNo.isEmpty() ? ""
                                    : "（订单 " + cb.orderNo + "）")
                            + "。今日已确认 "
                            + todaySummary(ctx).count + " 笔，共 ¥"
                            + todaySummary(ctx).amountYuan() + "。");
        }
        if (!cb.confirmed) {
            // Money arrived but did not auto-confirm: the user
            // must hear about it now, not find it in records later.
            Notify.pay(ctx,
                    receipt.channelLabel() + "到账 ¥"
                            + receipt.amountYuan() + "，还没自动确认",
                    cb.message + "。点开收款系统看「付了没自动确认」，"
                            + "或去商城后台手动确认。");
        }
        String line = receipt.channelLabel() + "到账 ¥"
                + receipt.amountYuan() + " → " + cb.message;
        addRecord(ctx, line);
        AppState.appendLog(ctx, "收款系统：" + line);
        return line;
    }

    /** Test button: signed test callback, no order touched. */
    public static String testCallback(Context ctx) {
        // Test callbacks never count toward today's totals.
        String result = postCallback(ctx, PayWatchCore.CHANNEL_WECHAT,
                1, true).message;
        if ("商城已收到，密钥和网址都对".equals(result)) {
            AppState.prefs(ctx).edit().putLong(PREF_TEST_OK_AT,
                    System.currentTimeMillis()).apply();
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
        /** Shop received and processed it (match/duplicate/unmatched).
         *  Only then may the dedupe slot be taken; a callback that
         *  never reached the shop must stay retryable. */
        final boolean processed;

        CallbackResult(String message, boolean confirmed) {
            this(message, confirmed, "", "", false);
        }

        CallbackResult(String message, boolean confirmed,
                       String kind, String orderNo) {
            this(message, confirmed, kind, orderNo, false);
        }

        CallbackResult(String message, boolean confirmed,
                       String kind, String orderNo, boolean processed) {
            this.message = message;
            this.confirmed = confirmed;
            this.kind = kind == null ? "" : kind;
            this.orderNo = orderNo == null ? "" : orderNo;
            this.processed = processed;
        }
    }

    private static CallbackResult postCallback(Context ctx, String channel,
                                               long amountCents,
                                               boolean test) {
        String secret = secret(ctx);
        if (secret.isEmpty()) {
            return new CallbackResult(
                    "还没生成密钥，先在收款系统里生成并填到商城后台", false);
        }
        SiteStore.Site site = boundSite(ctx);
        int port = callbackPort(ctx, site);
        String url = "http://127.0.0.1:" + port + PayWatchCore.CALLBACK_PATH;
        String nonce = PayWatchCore.generateNonce();
        long ts = System.currentTimeMillis() / 1000L;
        String body = PayWatchCore.callbackBody(secret, channel,
                amountCents, ts, nonce, test);
        String lastError = "";
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                String resp = httpPost(url, body);
                boolean processed = resp != null
                        && (resp.contains("\"matched\"")
                                || PayQrCore.isDuplicateResponse(resp));
                return new CallbackResult(describeResponse(resp, test),
                        !test && PayQrCore.isAutoConfirmedResponse(resp),
                        extract(resp, "qrpay_kind"),
                        extract(resp, "order_no"), processed);
            } catch (Exception e) {
                AppState.appendLog(ctx, "收款回调失败：" + e);
                lastError = "连不上商城";
                try { Thread.sleep(800L * (attempt + 1)); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return new CallbackResult(
                "回调失败（网站没启动或端口不对？）：" + lastError
                        + "。订单不会丢，可在商城后台手动确认", false);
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
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(6000);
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
