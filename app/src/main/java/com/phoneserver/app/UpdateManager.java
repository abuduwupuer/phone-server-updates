package com.phoneserver.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.UpdateCore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v2.6.5 in-app update, Android layer. Pure decisions (manifest
 * parsing, version compare, deep link, state machine) live in
 * core/UpdateCore; this class does the network, the file, the
 * SHA-256 + package + signing-certificate verification and the
 * hand-off to the system installer.
 *
 * Flow: check(manifestUrl) -> UpdateCore.Manifest ->
 * download() in the background with resume + progress
 * notification -> verify() -> install() opens the system
 * installer. Android requires the user to tap 安装 once and,
 * the first time, to allow this app to install apps; the UI
 * explains that in plain words before downloading.
 *
 * Settings (AppState prefs): update_auto_check (default on),
 * update_wifi_only (default off), update_last_check,
 * update_last_notified_code. The update address itself is
 * built in and not a setting (v2.10.2); a legacy
 * update_manifest_url saved by an older version is cleared
 * on first read and never used.
 */
public final class UpdateManager {

    public static final String KEY_MANIFEST_URL = "update_manifest_url";
    public static final String KEY_AUTO_CHECK = "update_auto_check";
    public static final String KEY_WIFI_ONLY = "update_wifi_only";
    public static final String KEY_LAST_CHECK = "update_last_check";
    public static final String KEY_LAST_NOTIFIED =
            "update_last_notified_code";
    /** Intent extra: open the update check when the app opens. */
    public static final String EXTRA_OPEN_UPDATE = "open_update";

    private static final String CHANNEL_UPDATE = "app_update";
    private static final int ID_DOWNLOAD = 2007;
    private static final int ID_AVAILABLE = 2008;

    private UpdateManager() { }

    public interface CheckCallback {
        /** manifest null + error set when the check itself failed. */
        void onResult(UpdateCore.Manifest manifest,
                      UpdateCore.Decision decision, String error);
    }

    public interface DownloadListener {
        void onProgress(int percent, long done, long total);
        /** Plain-Chinese status line, e.g. auto-resume retrying. */
        void onStatus(String text);
        /** verified=true: file passed SHA-256/package/signature. */
        void onDone(File apk, boolean verified, String error);
    }

    /** Carries the HTTP status so retry/Chinese mapping can use it. */
    private static final class HttpStatusException
            extends java.io.IOException {
        final int code;
        HttpStatusException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    private static final AtomicBoolean DOWNLOADING =
            new AtomicBoolean(false);
    private static volatile boolean cancelRequested;
    private static volatile HttpURLConnection activeConnection;
    private static volatile UpdateCore.Phase phase =
            UpdateCore.Phase.IDLE;

    public static UpdateCore.Phase phase() { return phase; }

    private static synchronized boolean moveTo(UpdateCore.Phase to) {
        if (phase == to) return true;
        if (!UpdateCore.canTransition(phase, to)) return false;
        phase = to;
        return true;
    }

    private static synchronized void forcePhase(UpdateCore.Phase to) {
        phase = to;
    }

    // ---- settings ----

    public static String manifestUrl(Context ctx) {
        // v2.10.2: built-in address only. Clear any address an
        // older version saved (settings field / deep link) so it
        // cannot redirect updates, then return the fixed address.
        // The address is never shown in the UI.
        try {
            if (AppState.prefs(ctx).contains(KEY_MANIFEST_URL)) {
                AppState.prefs(ctx).edit()
                        .remove(KEY_MANIFEST_URL).apply();
            }
        } catch (Exception ignored) { }
        return UpdateCore.DEFAULT_MANIFEST_URL;
    }

    public static boolean autoCheck(Context ctx) {
        return AppState.safeBoolean(ctx, KEY_AUTO_CHECK, true);
    }

    public static void setAutoCheck(Context ctx, boolean on) {
        AppState.prefs(ctx).edit().putBoolean(KEY_AUTO_CHECK, on).apply();
    }

    public static boolean wifiOnly(Context ctx) {
        return AppState.safeBoolean(ctx, KEY_WIFI_ONLY, false);
    }

    public static void setWifiOnly(Context ctx, boolean on) {
        AppState.prefs(ctx).edit().putBoolean(KEY_WIFI_ONLY, on).apply();
    }

    public static int currentVersionCode(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return versionCodeOf(info);
        } catch (Exception e) {
            return 0;
        }
    }

    public static String currentVersionName(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    @SuppressWarnings("deprecation")
    private static int versionCodeOf(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) {
            return (int) info.getLongVersionCode();
        }
        return info.versionCode;
    }

    public static boolean onWifi(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null && (caps.hasTransport(
                    NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(
                            NetworkCapabilities.TRANSPORT_ETHERNET));
        } catch (Exception e) {
            return false;
        }
    }

    // ---- check ----

    /**
     * Fetch + parse the manifest on a background thread.
     * v2.10.5: every built-in route (CDN copies of the manifest,
     * accelerator mirrors, direct) is asked in parallel with
     * short timeouts and the highest versionCode wins, so the
     * check works on a mainland connection without a VPN and a
     * lagging CDN cache cannot hide a new release. The url
     * argument is kept for call-site compatibility; routes are
     * fixed in UpdateCore and never shown in the UI.
     */
    public static void check(Context ctx, String url,
                             CheckCallback callback) {
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            String error = null;
            UpdateCore.Manifest manifest = null;
            UpdateCore.Decision decision = UpdateCore.Decision.INVALID;
            try {
                manifest = fetchManifestMultiRoute(app);
                if (manifest == null) {
                    throw new java.io.IOException(
                            "all update routes unreachable");
                }
                decision = UpdateCore.decide(
                        currentVersionCode(app), manifest);
                AppState.prefs(app).edit()
                        .putLong(KEY_LAST_CHECK,
                                System.currentTimeMillis())
                        .apply();
            } catch (Exception e) {
                logRaw(app, "检查更新失败，", e);
                error = UpdateCore.checkFailedText();
                manifest = null;
            }
            if (callback != null) {
                try {
                    callback.onResult(manifest, decision, error);
                } catch (Throwable e) {
                    logRaw(app, "更新检查回调出错（已拦下），",
                            e instanceof Exception
                                    ? (Exception) e
                                    : new Exception(e));
                }
            }
        }, "update-check").start();
    }

    /** Ask every manifest route in parallel (6s connect / 8s
     *  read each, 12s overall); return the best valid manifest
     *  or null when no route answered with a usable one. */
    private static UpdateCore.Manifest fetchManifestMultiRoute(
            Context app) {
        java.util.List<String> sources =
                UpdateCore.manifestSources();
        java.util.List<UpdateCore.Manifest> found =
                java.util.Collections.synchronizedList(
                        new java.util.ArrayList<>());
        java.util.List<Thread> threads = new java.util.ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            final int index = i;
            final String source = sources.get(i);
            Thread t = new Thread(() -> {
                try {
                    String json = fetchText(source,
                            UpdateCore.MAX_MANIFEST_BYTES);
                    UpdateCore.Manifest m =
                            UpdateCore.parseManifest(json);
                    if (m != null && m.isValid()) {
                        // Keep source order for tie-breaking.
                        synchronized (found) {
                            while (found.size() <= index) {
                                found.add(null);
                            }
                            found.set(index, m);
                        }
                    }
                } catch (Exception e) {
                    logRaw(app, "更新线路 " + (index + 1)
                            + " 没连上，", e);
                }
            }, "update-check-" + index);
            t.setDaemon(true);
            threads.add(t);
            t.start();
        }
        long deadline = System.currentTimeMillis() + 12_000;
        for (Thread t : threads) {
            long wait = deadline - System.currentTimeMillis();
            if (wait <= 0) break;
            try {
                t.join(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        synchronized (found) {
            return UpdateCore.pickBestManifest(
                    new java.util.ArrayList<>(found));
        }
    }

    private static String fetchText(String url, int maxBytes)
            throws Exception {
        HttpURLConnection conn = open(url, 6_000, 8_000);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException(
                        "更新地址返回了 " + code + "，可能地址已过期。");
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > maxBytes) {
                        throw new IllegalStateException(
                                "更新说明太大了，不像是更新文件。");
                    }
                }
                return new String(out.toByteArray(),
                        StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        return open(url, 6_000, 30_000);
    }

    private static HttpURLConnection open(String url,
                                          int connectMs, int readMs)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
        // Short connect timeout: a dead route must fail fast so
        // the next backup route takes over, not hang for ages.
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setRequestProperty("User-Agent", "PhoneServer-Update");
        conn.setInstanceFollowRedirects(true);
        return conn;
    }

    /**
     * v2.9.3: user-facing errors are always plain Chinese. The raw
     * English exception ("unexpected end of stream" on the user's
     * VPN+5G download) goes to the log via logRaw, never the dialog.
     */
    private static String plainError(Exception e) {
        int code = e instanceof HttpStatusException
                ? ((HttpStatusException) e).code : 0;
        return UpdateCore.plainDownloadError(
                e.getClass().getName(), e.getMessage(), code);
    }

    private static void logRaw(Context ctx, String where, Exception e) {
        try {
            AppState.appendLog(ctx, where + "原始错误："
                    + e.getClass().getName() + ": " + e.getMessage());
        } catch (Exception ignored) { }
    }

    /**
     * Daily silent check (called from MainActivity.onResume).
     * Only notifies; downloading always waits for the user to tap.
     */
    public static void maybeAutoCheck(Context ctx) {
        Context app = ctx.getApplicationContext();
        String url = manifestUrl(app);
        long last = AppState.safeLong(app, KEY_LAST_CHECK, 0);
        if (!UpdateCore.autoCheckDue(autoCheck(app),
                UpdateCore.isValidManifestUrl(url), last,
                System.currentTimeMillis())) {
            return;
        }
        check(app, url, (manifest, decision, error) -> {
          try {
            if (manifest == null) return;
            if (decision != UpdateCore.Decision.UPDATE_AVAILABLE
                    && decision != UpdateCore.Decision.UPDATE_FORCED) {
                return;
            }
            int notified = AppState.safeInt(app, KEY_LAST_NOTIFIED, 0);
            if (notified >= manifest.versionCode) return;
            AppState.prefs(app).edit()
                    .putInt(KEY_LAST_NOTIFIED, manifest.versionCode)
                    .apply();
            ensureChannel(app);
            Intent open = new Intent(app, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(EXTRA_OPEN_UPDATE, true);
            PendingIntent pi = PendingIntent.getActivity(app,
                    ID_AVAILABLE, open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification n = Notify.builder(app, CHANNEL_UPDATE)
                    .setContentTitle(UpdateCore
                            .updateAvailableTitle(manifest))
                    .setContentText("点开就能在 APP 里下载更新，"
                            + "大小约 "
                            + UpdateCore.formatSize(manifest.size)
                            + "，网站数据不会丢。")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            NotificationManager nm = (NotificationManager)
                    app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID_AVAILABLE, n);
          } catch (Throwable e) {
            logRaw(app, "更新通知出错（已拦下），",
                    e instanceof Exception ? (Exception) e
                            : new Exception(e));
          }
        });
    }

    // ---- download ----

    public static boolean isDownloading() { return DOWNLOADING.get(); }

    public static void cancelDownload() {
        cancelRequested = true;
        HttpURLConnection conn = activeConnection;
        if (conn != null) {
            try { conn.disconnect(); } catch (Exception ignored) { }
        }
    }

    static File apkFile(Context ctx, UpdateCore.Manifest m) {
        return new File(UpdateFileProvider.updateDir(ctx),
                "phone-server-v" + m.versionName + "-"
                        + m.versionCode + ".apk");
    }

    /**
     * Background download with resume: a .part file keeps what
     * arrived, the next attempt sends a Range header, and a server
     * that ignores Range (200 instead of 206) restarts cleanly.
     * On completion the file is verified (size + SHA-256 + package
     * + signing certificate + version) before onDone(verified).
     */
    public static void download(Context ctx, UpdateCore.Manifest m,
                                DownloadListener listener) {
        Context app = ctx.getApplicationContext();
        if (!DOWNLOADING.compareAndSet(false, true)) {
            if (listener != null) {
                listener.onDone(null, false, "已经在下载了，等它下完。");
            }
            return;
        }
        cancelRequested = false;
        forcePhase(UpdateCore.Phase.DOWNLOADING);
        new Thread(() -> {
            File apk = apkFile(app, m);
            File part = new File(apk.getParentFile(),
                    apk.getName() + ".part");
            String error = null;
            boolean verified = false;
            try {
                // Already have the exact file? Verify and finish.
                if (UpdateCore.resumeDecision(
                        apk.isFile() ? apk.length() : 0, m.size)
                        == UpdateCore.Resume.VERIFY_EXISTING
                        && verify(app, apk, m) == null) {
                    verified = true;
                } else {
                    downloadTo(app, m, part, listener);
                    if (cancelRequested) {
                        throw new InterruptedException("cancelled");
                    }
                    if (part.length() != m.size) {
                        throw new IllegalStateException(
                                "下载不完整（" + part.length() + " / "
                                        + m.size + "），再点一次会接着下。");
                    }
                    moveTo(UpdateCore.Phase.VERIFYING);
                    String bad = verify(app, part, m);
                    if (bad != null) {
                        // Never keep a file that failed verification:
                        // resuming onto it could never fix the hash.
                        part.delete();
                        throw new IllegalStateException(bad);
                    }
                    if (apk.exists()) apk.delete();
                    if (!part.renameTo(apk)) {
                        copyFile(part, apk);
                        part.delete();
                    }
                    verified = true;
                }
            } catch (InterruptedException e) {
                error = "已取消下载，已经下好的部分还在，"
                        + "下次点「继续下载」接着下。";
            } catch (Exception e) {
                if (cancelRequested) {
                    error = "已取消下载，已经下好的部分还在，"
                            + "下次点「继续下载」接着下。";
                } else {
                    logRaw(app, "更新下载失败，", e);
                    long doneBytes = part.isFile() ? part.length() : 0;
                    error = UpdateCore.downloadFailedText(
                            plainError(e), doneBytes, m.size);
                }
            } finally {
                DOWNLOADING.set(false);
                activeConnection = null;
                clearProgressNotification(app);
                if (verified) {
                    forcePhase(UpdateCore.Phase.READY);
                    notifyReady(app, m);
                } else {
                    forcePhase(UpdateCore.Phase.FAILED);
                }
                if (listener != null) {
                    listener.onDone(verified ? apk : null,
                            verified, error);
                }
            }
        }, "update-download").start();
    }

    /**
     * v2.9.3: transient breaks retry automatically, resuming
     * from the .part file via Range. v2.10.5: several download
     * routes (manifest mirrors, direct, generated accelerator
     * prefixes) take turns — one route failing switches to the
     * next at the same .part offset, so a mainland connection
     * without a VPN is not stuck on the overseas direct route.
     * A route that answers 404 is dropped for this download;
     * other failures keep it for the next round. Rounds back
     * off exponentially. Only when every route/round fails does
     * the caller show a (Chinese) dialog; the partial stays.
     * Whichever route delivered the bytes, SHA-256 + package +
     * signing certificate verification afterwards is unchanged.
     */
    private static void downloadTo(Context app, UpdateCore.Manifest m,
                                   File part,
                                   DownloadListener listener)
            throws Exception {
        java.util.List<String> routes = UpdateCore.downloadUrls(m);
        if (routes.isEmpty()) routes.add(m.apkUrl);
        java.util.Set<Integer> deadRoutes =
                new java.util.HashSet<>();
        Exception last = null;
        int rounds = 3;
        for (int round = 0; round < rounds; round++) {
            if (round > 0) {
                long have = part.isFile() ? part.length() : 0;
                String text = UpdateCore.retryingText(round, rounds - 1,
                        UpdateCore.progressPercent(have, m.size));
                if (listener != null) listener.onStatus(text);
                progressNotification(app,
                        UpdateCore.progressPercent(have, m.size),
                        have, m.size, text);
                sleepCancellable(UpdateCore.retryBackoffMs(round));
            }
            for (int i = 0; i < routes.size(); i++) {
                if (cancelRequested) {
                    throw new InterruptedException("cancelled");
                }
                if (deadRoutes.contains(i)) continue;
                if (round > 0 || i > 0) {
                    long have = part.isFile() ? part.length() : 0;
                    String text = UpdateCore.switchingRouteText(
                            i + 1, routes.size(),
                            UpdateCore.progressPercent(have, m.size));
                    if (listener != null) listener.onStatus(text);
                    progressNotification(app,
                            UpdateCore.progressPercent(have, m.size),
                            have, m.size, text);
                }
                try {
                    if (downloadAttempt(app, m, routes.get(i),
                            part, listener)) {
                        return;
                    }
                    // Stream ended short: a break; next route
                    // resumes from the same offset.
                    throw new java.io.IOException(
                            "unexpected end of stream");
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    if (cancelRequested) {
                        throw new InterruptedException("cancelled");
                    }
                    last = e;
                    logRaw(app, "更新下载线路 " + (i + 1) + "/"
                            + routes.size() + " 第 " + (round + 1)
                            + " 轮中断，", e);
                    int code = e instanceof HttpStatusException
                            ? ((HttpStatusException) e).code : 0;
                    if (code == 404) {
                        // This route does not have the file;
                        // other routes still might.
                        deadRoutes.add(i);
                    }
                }
            }
            if (deadRoutes.size() >= routes.size()) break;
        }
        throw last == null
                ? new java.io.IOException("unexpected end of stream")
                : last;
    }

    private static void sleepCancellable(long ms) throws Exception {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (cancelRequested) {
                throw new InterruptedException("cancelled");
            }
            Thread.sleep(Math.min(200L,
                    until - System.currentTimeMillis()));
        }
    }

    /** One connection on one route. Returns true when the part
     *  file is complete; the .part offset carries across routes. */
    private static boolean downloadAttempt(Context app,
                                           UpdateCore.Manifest m,
                                           String routeUrl,
                                           File part,
                                           DownloadListener listener)
            throws Exception {
        long have = part.isFile() ? part.length() : 0;
        UpdateCore.Resume resume =
                UpdateCore.resumeDecision(have, m.size);
        if (resume == UpdateCore.Resume.FRESH && part.exists()) {
            part.delete();
            have = 0;
        }
        if (resume == UpdateCore.Resume.VERIFY_EXISTING) return true;

        HttpURLConnection conn =
                openFollowingRedirects(routeUrl, have);
        activeConnection = conn;
        try {
            int code = conn.getResponseCode();
            long rangeStart = UpdateCore.contentRangeStart(
                    conn.getHeaderField("Content-Range"));
            UpdateCore.RangeAction action = UpdateCore.rangeAction(
                    have, m.size, code, rangeStart);
            switch (action) {
                case ALREADY_COMPLETE:
                    return true;
                case DROP_AND_RETRY:
                    // 416 with a wrong-sized partial, or a 206 from
                    // an offset we did not ask for: the partial
                    // cannot be trusted. Drop it; the retry loop
                    // restarts cleanly from byte 0.
                    part.delete();
                    throw new java.io.IOException(
                            "range not satisfiable, restarting");
                case RETRY:
                case FAIL:
                    throw new HttpStatusException(code);
                default:
                    break;
            }
            boolean append = action == UpdateCore.RangeAction.APPEND;
            if (!append) have = 0;
            long done = have;
            long lastNotifyAt = 0;
            int lastPercent = -1;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out =
                         new FileOutputStream(part, append)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelRequested) {
                        throw new InterruptedException("cancelled");
                    }
                    out.write(buf, 0, n);
                    done += n;
                    if (done > m.size
                            || done > UpdateCore.MAX_APK_BYTES) {
                        out.close();
                        part.delete();
                        throw new IllegalStateException(
                                "下载的文件比更新说明里的大，"
                                        + "已停下并删掉。");
                    }
                    int percent = UpdateCore.progressPercent(
                            done, m.size);
                    long now = System.currentTimeMillis();
                    if (listener != null && percent != lastPercent) {
                        listener.onProgress(percent, done, m.size);
                    }
                    if (percent != lastPercent
                            && now - lastNotifyAt > 1000) {
                        lastNotifyAt = now;
                        progressNotification(app, percent, done,
                                m.size);
                    }
                    lastPercent = percent;
                }
                out.flush();
            }
            // Stream ended: complete only at the exact size. Short
            // means the connection was cut — caller retries/resumes.
            return part.isFile() && part.length() == m.size;
        } finally {
            conn.disconnect();
            if (activeConnection == conn) activeConnection = null;
        }
    }

    /**
     * Follow redirects by hand, re-sending the Range header on
     * every hop. GitHub release downloads redirect to a signed
     * storage URL; relying on HttpURLConnection's automatic
     * redirect handling does not guarantee the Range header (or a
     * fresh signature after expiry) survives, which is exactly
     * what resume needs. Each retry starts again from the
     * original apkUrl, so an expired signed URL is replaced.
     * Redirect targets must stay https (loopback http allowed).
     */
    private static HttpURLConnection openFollowingRedirects(
            String url, long have) throws Exception {
        String current = url;
        for (int hop = 0; hop <= 5; hop++) {
            HttpURLConnection conn = open(current);
            conn.setInstanceFollowRedirects(false);
            conn.setReadTimeout(30_000);
            if (have > 0) {
                conn.setRequestProperty("Range",
                        "bytes=" + have + "-");
            }
            int code = conn.getResponseCode();
            if (!UpdateCore.isRedirect(code)) return conn;
            String location = conn.getHeaderField("Location");
            conn.disconnect();
            if (location == null || location.trim().isEmpty()) {
                throw new HttpStatusException(code);
            }
            String next = new URL(new URL(current), location.trim())
                    .toString();
            if (!UpdateCore.isHttpsUrl(next)) {
                throw new IllegalStateException(
                        "下载地址跳转到了不安全的地址，已拒绝。");
            }
            current = next;
        }
        throw new IllegalStateException(
                "下载地址跳转次数太多，已停下。换个网络再试。");
    }

    private static void copyFile(File from, File to) throws Exception {
        try (InputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    // ---- verify + install ----

    /**
     * Null when the file is exactly the promised update: right
     * size, right SHA-256, same package, same signing certificate
     * as the installed app, and a higher versionCode. Anything
     * else returns a plain-words reason and must not be installed.
     */
    public static String verify(Context ctx, File apk,
                                UpdateCore.Manifest m) {
        try {
            if (apk == null || !apk.isFile()) {
                return "更新文件不在了，重新下载一次。";
            }
            if (apk.length() != m.size) {
                return UpdateCore.verifyFailedText();
            }
            String sha = sha256Hex(apk);
            if (!m.sha256.equalsIgnoreCase(sha)) {
                return UpdateCore.verifyFailedText();
            }
            PackageManager pm = ctx.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo archive = pm.getPackageArchiveInfo(
                    apk.getAbsolutePath(), flags);
            if (archive == null) {
                return "下载的不是能安装的更新包，已拒绝。";
            }
            if (!UpdateCore.PACKAGE_NAME.equals(archive.packageName)) {
                return "这个安装包不是手机服务器，已拒绝安装。";
            }
            if (versionCodeOf(archive) != m.versionCode
                    || versionCodeOf(archive)
                            <= currentVersionCode(ctx)) {
                return "安装包版本和更新说明对不上，已拒绝安装。";
            }
            PackageInfo installed = pm.getPackageInfo(
                    ctx.getPackageName(), flags);
            String archiveCert = certDigest(archive);
            String installedCert = certDigest(installed);
            if (archiveCert == null || installedCert == null
                    || !archiveCert.equals(installedCert)) {
                return "安装包的签名和现在的 APP 不一样，已拒绝安装。"
                        + "只装我发你的更新。";
            }
            return null;
        } catch (Exception e) {
            return "检查更新文件时出错：" + plainError(e);
        }
    }

    @SuppressWarnings("deprecation")
    private static String certDigest(PackageInfo info) throws Exception {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            sigs = info.signingInfo.getApkContentsSigners();
        } else if (info.signatures != null) {
            sigs = info.signatures;
        }
        if (sigs == null || sigs.length == 0) return null;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        // Sort so multi-signer order cannot cause a false mismatch.
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (Signature s : sigs) {
            parts.add(toHex(md.digest(s.toByteArray())));
            md.reset();
        }
        java.util.Collections.sort(parts);
        return String.join(",", parts);
    }

    public static String sha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return toHex(md.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** First in-app update needs the user to allow installs. */
    public static boolean canInstall(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            return ctx.getPackageManager()
                    .canRequestPackageInstalls();
        } catch (Exception e) {
            return false;
        }
    }

    /** System page: 允许此应用安装应用. */
    public static Intent installPermissionIntent(Context ctx) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + ctx.getPackageName()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /**
     * Hand the verified APK to the system installer. The user
     * still taps 安装 on the system page (Android rule); the
     * overlay install keeps all site data.
     */
    public static boolean install(Context ctx, File apk) {
        try {
            forcePhase(UpdateCore.Phase.INSTALLING);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(UpdateFileProvider.uriFor(apk),
                            "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            AppState.appendLog(ctx, "已打开系统安装页面，"
                    + "点「安装」完成更新，网站数据保留。");
            return true;
        } catch (Exception e) {
            forcePhase(UpdateCore.Phase.FAILED);
            logRaw(ctx, "打开安装页面失败，", e);
            return false;
        }
    }

    /**
     * Whole-site snapshot before updating (current real site).
     * Runs synchronously; call from a background thread. Returns
     * a plain-words result, never throws: a failed snapshot must
     * not block the update (overlay install keeps data anyway),
     * but the user should hear about it.
     */
    public static String snapshotBeforeUpdate(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            SiteStore store = new SiteStore(app.getFilesDir(),
                    AppState.phpRuntimeAvailable(app),
                    AppState.javaRuntimeAvailable(app));
            SiteStore.Site site = store.loadSite(
                    AppState.currentSiteId(app));
            if (site == null || "示例站点".equals(site.name)) {
                return "还没有自己的网站，不用备份，直接更新就行。";
            }
            BackupManager.createSnapshot(app, store, site,
                    "更新软件前自动备份");
            return "已先备份「" + site.name
                    + "」，更新后数据都在；万一出问题，"
                    + "在「备份 / 恢复」里能恢复回来。";
        } catch (Exception e) {
            logRaw(ctx, "更新前自动备份没成功，", e);
            return "自动备份没成功。覆盖更新一般不丢数据，"
                    + "不放心的话先去「备份 / 恢复」手动导出一份。";
        }
    }

    // ---- notifications ----

    private static void ensureChannel(Context ctx) {
        Notify.ensureChannels(ctx);
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_UPDATE, "软件更新",
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("有新版本、下载进度和下载完成提醒");
        nm.createNotificationChannel(ch);
    }

    private static void progressNotification(Context ctx, int percent,
                                             long done, long total) {
        progressNotification(ctx, percent, done, total, null);
    }

    private static void progressNotification(Context ctx, int percent,
                                             long done, long total,
                                             String statusText) {
        try {
            ensureChannel(ctx);
            Notification n = Notify.builder(ctx, CHANNEL_UPDATE)
                    .setContentTitle(com.phoneserver.app.core.I18nCore.t("正在下载新版本"))
                    .setContentText(statusText != null ? statusText
                            : UpdateCore.downloadingText(
                                    percent, done, total))
                    .setProgress(100, Math.max(0, percent), percent < 0)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(Notify.openAppIntent(
                            ctx, ID_DOWNLOAD))
                    .build();
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID_DOWNLOAD, n);
        } catch (Exception ignored) { }
    }

    private static void clearProgressNotification(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID_DOWNLOAD);
        } catch (Exception ignored) { }
    }

    private static void notifyReady(Context ctx,
                                    UpdateCore.Manifest m) {
        try {
            ensureChannel(ctx);
            Intent open = new Intent(ctx, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(EXTRA_OPEN_UPDATE, true);
            PendingIntent pi = PendingIntent.getActivity(ctx,
                    ID_AVAILABLE, open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification n = Notify.builder(ctx, CHANNEL_UPDATE)
                    .setContentTitle("新版本 v" + m.versionName
                            + " 下载好了")
                    .setContentText("点开 APP，点「安装新版本」，"
                            + "再在系统页面点「安装」就行，数据不会丢。")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(ID_AVAILABLE, n);
        } catch (Exception ignored) { }
    }
}
