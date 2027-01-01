package com.phoneserver.app;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.util.Base64;

import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.MariaDbCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.MonitorCore;
import com.phoneserver.app.core.MpayCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.SmtpCore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * v4.1 stage 2: executes the ten capability items.
 *
 * Everything here is user-configured and off until turned on:
 * health checks probe this phone's own site, WebDAV uploads go
 * to the user's own address with a Keystore-held password,
 * SMTP alerts go through the user's own mailbox with cooldown
 * de-duplication. No capability phones home anywhere else.
 */
public final class CapabilityRunner {

    private CapabilityRunner() { }

    // Pref keys (non-secret; secrets live in SecureStore).
    public static final String PREF_TASKS = "cap_cron_tasks";
    public static final String PREF_HEALTH_ON = "cap_health_on";
    public static final String PREF_HEALTH_INTERVAL = "cap_health_min";
    public static final String PREF_HEALTH_LAST = "cap_health_last";
    public static final String PREF_HEALTH_STATE = "cap_health_state";
    public static final String PREF_WEBDAV_URL = "cap_webdav_url";
    public static final String PREF_WEBDAV_USER = "cap_webdav_user";
    public static final String PREF_WEBDAV_LAST = "cap_webdav_last";
    // v6.7.1 audit #17: auto upload + remote restore.
    public static final String PREF_WEBDAV_AUTO = "cap_webdav_auto";
    public static final String PREF_WEBDAV_UPLOADED =
            "cap_webdav_uploaded_name";
    public static final String PREF_WEBDAV_ATTEMPT =
            "cap_webdav_auto_attempt";
    public static final String PREF_ALERT_ON = "cap_smtp_alert_on";
    public static final String PREF_ALERT_TO = "cap_smtp_alert_to";
    public static final String PREF_PLUGINS = "cap_plugins";
    public static final String PREF_PLUGIN_THEME_PREV =
            "cap_plugin_theme_prev";
    public static final String PREF_MEM_WARN = "cap_mem_warn_pct";
    public static final String PREF_FREE_WARN = "cap_free_warn_mb";
    public static final String PREF_CPU_WARN = "cap_cpu_warn_pct";
    // v6.7.2 audit #18: opt-in resource limit action.
    public static final String PREF_LIMIT_MODE = "cap_limit_mode";
    public static final String PREF_LIMIT_STREAK =
            "cap_limit_streak";
    public static final String PREF_LIMIT_ACTED =
            "cap_limit_acted";

    // ---- cron tasks ------------------------------------------------

    public static List<CapabilityCore.CronTask> tasks(Context ctx) {
        return CapabilityCore.decodeTasks(
                AppState.safeString(ctx, PREF_TASKS, ""));
    }

    public static void saveTasks(Context ctx,
                                 List<CapabilityCore.CronTask> tasks) {
        AppState.prefs(ctx).edit().putString(PREF_TASKS,
                CapabilityCore.encodeTasks(tasks)).apply();
    }

    // ---- health check ----------------------------------------------

    public static final class HealthResult {
        public CapabilityCore.Health health =
                CapabilityCore.Health.UNKNOWN;
        public int status = -1;
        public long latencyMs = -1;
        public String line = "";
    }

    /** Probe the local site once (blocking; call off-UI). */
    public static HealthResult probeSite(Context ctx) {
        HealthResult r = new HealthResult();
        boolean running = ServerService.isRunning();
        if (!running) {
            r.health = CapabilityCore.Health.DOWN;
            r.line = "网站没有启动，健康检查：打不开。";
            return r;
        }
        HttpURLConnection conn = null;
        long t0 = System.currentTimeMillis();
        try {
            URL url = new URL("http://127.0.0.1:"
                    + AppState.port(ctx) + "/");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(false);
            // Internal UA: health probes never count as visits.
            conn.setRequestProperty("User-Agent",
                    "PhoneServer-Health/1.0");
            conn.setRequestMethod("GET");
            r.status = conn.getResponseCode();
            r.latencyMs = System.currentTimeMillis() - t0;
            try (InputStream in = r.status >= 400
                    ? conn.getErrorStream() : conn.getInputStream()) {
                if (in != null) {
                    byte[] buf = new byte[4096];
                    int total = 0;
                    int n;
                    while ((n = in.read(buf)) > 0 && total < 65536) {
                        total += n;
                    }
                }
            } catch (Exception ignored) { }
        } catch (Exception e) {
            r.status = -1;
            r.latencyMs = System.currentTimeMillis() - t0;
        } finally {
            if (conn != null) conn.disconnect();
        }
        r.health = CapabilityCore.judgeHealth(true, r.status,
                r.latencyMs);
        r.line = "健康检查：" + CapabilityCore.healthLabel(r.health)
                + (r.status > 0 ? "（状态 " + r.status + "，" 
                        + r.latencyMs + "ms）" : "（连不上本机网站）");
        return r;
    }

    private static final Object HEALTH_LOCK = new Object();

    private static PendingIntent healthAlarmIntent(Context ctx) {
        Intent i = new Intent(ctx, HealthCheckReceiver.class)
                .setAction(HealthCheckReceiver.ACTION);
        return PendingIntent.getBroadcast(ctx, 6741, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * v6.8.0 audit #20: keep health checks alive outside the
     * server process. Before this the only caller was the
     * in-server 30s tick, so a dead server meant a dead
     * checker and no alert. One inexact allow-while-idle
     * alarm, re-armed on enable / interval change / app start
     * / boot / every check; cancelled when switched off. No
     * exact-alarm permission is needed for this alarm type.
     */
    public static void scheduleHealthAlarm(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(
                    Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = healthAlarmIntent(ctx);
            if (!AppState.safeBoolean(ctx, PREF_HEALTH_ON, false)) {
                am.cancel(pi);
                return;
            }
            int intervalMin = AppState.safeInt(ctx,
                    PREF_HEALTH_INTERVAL, 5);
            long at = CapabilityCore.nextHealthCheckMs(
                    AppState.safeLong(ctx, PREF_HEALTH_LAST, 0),
                    intervalMin, System.currentTimeMillis());
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Throwable ignored) {
            // Scheduling must never break the UI or serving;
            // the in-server tick still checks while running.
        }
    }

    /**
     * Scheduled health check (in-server tick + health alarm).
     * Records history + notifies + emails only on transitions.
     * A server that was supposed to be running but is not
     * probes DOWN and alerts; one the user stopped on purpose
     * (wasRunning=false) stays silent.
     */
    public static void maybeHealthCheck(Context ctx) {
      synchronized (HEALTH_LOCK) {
        try {
            if (!CapabilityCore.healthShouldProbe(
                    AppState.safeBoolean(ctx, PREF_HEALTH_ON, false),
                    ServerService.isRunning(),
                    AppState.wasRunning(ctx))) {
                return;
            }
            int intervalMin = Math.max(1, Math.min(1440,
                    AppState.safeInt(ctx, PREF_HEALTH_INTERVAL, 5)));
            long now = System.currentTimeMillis();
            long last = AppState.safeLong(ctx, PREF_HEALTH_LAST, 0);
            if (!CapabilityCore.healthDue(last, intervalMin, now)) {
                return;
            }
            AppState.prefs(ctx).edit()
                    .putLong(PREF_HEALTH_LAST, now).apply();
            HealthResult r = probeSite(ctx);
            String beforeName = AppState.safeString(ctx,
                    PREF_HEALTH_STATE, "");
            CapabilityCore.Health before = parseHealth(beforeName);
            AppState.prefs(ctx).edit().putString(PREF_HEALTH_STATE,
                    r.health.name()).apply();
            if (CapabilityCore.healthTransitionWorthNotifying(
                    before, r.health)) {
                boolean down = r.health == CapabilityCore.Health.DOWN;
                String text = down
                        ? "网站健康检查打不开（服务器可能已停止），顾客可能进不去。"
                                + "打开 APP 看工作台和监控记录。"
                        : "网站健康检查恢复正常。";
                HistoryLog.record(ctx, down ? HistoryCore.ANOMALY
                        : HistoryCore.PROBE,
                        down ? "网站健康检查失败：打不开"
                                : "网站健康检查恢复正常");
                Notify.system(ctx, down ? "网站打不开" : "网站恢复了",
                        text);
                if (down) maybeSmtpAlert(ctx, "网站打不开", text);
            }
        } catch (Throwable ignored) {
            // A health-check bug must never break serving.
        }
      }
    }

    private static CapabilityCore.Health parseHealth(String name) {
        try {
            return CapabilityCore.Health.valueOf(name);
        } catch (Exception e) {
            return CapabilityCore.Health.UNKNOWN;
        }
    }

    // ---- resource warnings ------------------------------------------

    public static MonitorCore.Thresholds thresholds(Context ctx) {
        MonitorCore.Thresholds t = new MonitorCore.Thresholds();
        t.memPct = clamp(AppState.safeInt(ctx, PREF_MEM_WARN, 90),
                50, 99);
        t.storageFreeMb = Math.max(50,
                AppState.safeInt(ctx, PREF_FREE_WARN, 500));
        // CPU is % of total device capacity now (0..100);
        // old stored values above 100 clamp down.
        t.cpuPct = clamp(AppState.safeInt(ctx, PREF_CPU_WARN, 80),
                10, 100);
        return t;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Current opt-in resource limit mode (default warn-only). */
    public static int limitMode(Context ctx) {
        return MonitorCore.normalizeLimitMode(
                AppState.safeInt(ctx, PREF_LIMIT_MODE,
                        MonitorCore.LIMIT_WARN_ONLY));
    }

    public static void saveLimitMode(Context ctx, int mode) {
        AppState.prefs(ctx).edit()
                .putInt(PREF_LIMIT_MODE,
                        MonitorCore.normalizeLimitMode(mode))
                .putInt(PREF_LIMIT_STREAK, 0)
                .putBoolean(PREF_LIMIT_ACTED, false)
                .apply();
    }

    /** Warn (notify + email) on new resource warnings, and act
        on the user-opted-in limit after consecutive over-
        threshold checks. Warn-only unless the user chose a
        limit in the resource card; one action per episode. */
    public static void maybeResourceWarn(Context ctx) {
        try {
            MonitorCore.Sample s = MetricsStore.readNow(ctx);
            List<String> warnings = MonitorCore.resourceWarnings(
                    s, thresholds(ctx));
            int mode = limitMode(ctx);
            if (warnings.isEmpty()) {
                AppState.prefs(ctx).edit()
                        .putInt(PREF_LIMIT_STREAK, 0)
                        .putBoolean(PREF_LIMIT_ACTED, false)
                        .apply();
            } else if (mode != MonitorCore.LIMIT_WARN_ONLY) {
                int streak = AppState.safeInt(ctx,
                        PREF_LIMIT_STREAK, 0) + 1;
                boolean acted = AppState.safeBoolean(ctx,
                        PREF_LIMIT_ACTED, false);
                AppState.prefs(ctx).edit()
                        .putInt(PREF_LIMIT_STREAK, streak).apply();
                if (MonitorCore.limitDue(mode, streak, acted)) {
                    AppState.prefs(ctx).edit()
                            .putBoolean(PREF_LIMIT_ACTED, true)
                            .apply();
                    String act = mode
                            == MonitorCore.LIMIT_STOP_SERVER
                            ? "已按你的设置停止服务器"
                            : "已按你的设置暂停外网（本机网站还开着）";
                    String text = String.join("\n", warnings)
                            + "\n" + act + "。资源恢复后手动重新"
                            + "开启；不想自动限制可在能力中心"
                            + "资源预警里改回只提醒。";
                    HistoryLog.record(ctx, HistoryCore.ANOMALY,
                            "资源超限自动保护：" + act);
                    Notify.system(ctx, "资源超限自动保护", text);
                    maybeSmtpAlert(ctx, "资源超限自动保护", text);
                    if (mode == MonitorCore.LIMIT_STOP_SERVER) {
                        ServerService.stop(ctx);
                    } else {
                        ServerService.tunnelOff(ctx);
                    }
                    return;
                }
            }
            String sig = String.join(";", warnings);
            String lastSig = AppState.safeString(ctx,
                    "cap_resource_warn_sig", "");
            if (sig.equals(lastSig)) return;
            AppState.prefs(ctx).edit().putString(
                    "cap_resource_warn_sig", sig).apply();
            if (warnings.isEmpty()) return;
            String text = String.join("\n", warnings);
            HistoryLog.record(ctx, HistoryCore.ANOMALY,
                    "资源预警：" + warnings.get(0));
            Notify.system(ctx, "资源预警", text);
            maybeSmtpAlert(ctx, "资源预警", text);
        } catch (Throwable ignored) { }
    }

    // ---- SMTP alerts -------------------------------------------------

    /** Send an alert email if enabled + cooldown allows.
        Blocking network; call off-UI. Returns a human line. */
    public static String maybeSmtpAlert(Context ctx, String kind,
                                        String body) {
        try {
            if (!AppState.safeBoolean(ctx, PREF_ALERT_ON, false)) {
                return "邮件告警没开启。";
            }
            String to = AppState.safeString(ctx, PREF_ALERT_TO, "")
                    .trim();
            if (!SmtpCore.isValidEmail(to)) {
                return "告警收件邮箱没填对，邮件没发。";
            }
            String key = "cap_alert_last_" + kind.hashCode();
            long now = System.currentTimeMillis();
            long last = AppState.safeLong(ctx, key, 0);
            if (!CapabilityCore.alertDue(last, now)) {
                return "同类告警刚发过，冷却中没重复发。";
            }
            SmtpCore.Config cfg = V2Manager.smtpConfig(ctx);
            String err = SmtpCore.validate(cfg);
            if (err != null) return "SMTP 没配好，邮件没发：" + err;
            SmtpCore.Result r = SmtpCore.send(cfg, to,
                    CapabilityCore.alertSubject(kind),
                    body + "\n\n（手机服务器自动告警，"
                            + "同类告警 30 分钟内只发一封。）");
            if (r != null && r.ok) {
                AppState.prefs(ctx).edit().putLong(key, now).apply();
                return "告警邮件已发到 " + to + "。";
            }
            return "告警邮件没发成功："
                    + (r == null ? "未知错误" : r.message);
        } catch (Throwable e) {
            return "告警邮件没发成功（已拦下，不影响网站）。";
        }
    }

    // ---- WebDAV off-site backup --------------------------------------

    /** Upload the newest snapshot of the current site.
        Blocking; call off-UI. Returns a human line. */
    public static String uploadLatestToWebDav(Context ctx) {
        String base = AppState.safeString(ctx, PREF_WEBDAV_URL, "")
                .trim();
        String err = CapabilityCore.webDavUrlError(base);
        if (!err.isEmpty()) return err;
        SiteStore store = new SiteStore(ctx.getFilesDir(),
                AppState.phpRuntimeAvailable(ctx),
                AppState.javaRuntimeAvailable(ctx));
        SiteStore.Site site = store.loadSite(
                AppState.currentSiteId(ctx));
        if (site == null) return "还没有网站，没有可上传的备份。";
        File snap = store.latestSnapshot(site.id);
        if (snap == null || !snap.isFile()) {
            return "还没有整站备份。先在网站→备份里备份一次，"
                    + "再上传到 WebDAV。";
        }
        String target = CapabilityCore.webDavTargetUrl(base,
                snap.getName());
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(target)
                    .openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(120000);
            conn.setRequestMethod("PUT");
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(false);
            String user = AppState.safeString(ctx,
                    PREF_WEBDAV_USER, "").trim();
            String pass = SecureStore.get(ctx,
                    SecureStore.WEBDAV_PASSWORD);
            if (!user.isEmpty()) {
                String auth = user + ":"
                        + (pass == null ? "" : pass);
                conn.setRequestProperty("Authorization", "Basic "
                        + Base64.encodeToString(auth.getBytes(
                                StandardCharsets.UTF_8),
                                Base64.NO_WRAP));
            }
            conn.setRequestProperty("Content-Type",
                    "application/zip");
            conn.setFixedLengthStreamingMode(snap.length());
            try (InputStream in = new FileInputStream(snap);
                 OutputStream out = conn.getOutputStream()) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            int code = conn.getResponseCode();
            String line = CapabilityCore.webDavResultText(code)
                    + "（" + snap.getName() + "，约 "
                    + Math.max(1, snap.length() / 1024) + " KB）";
            if (code == 200 || code == 201 || code == 204) {
                AppState.prefs(ctx).edit().putLong(
                        PREF_WEBDAV_LAST,
                        System.currentTimeMillis())
                        .putString(PREF_WEBDAV_UPLOADED,
                                snap.getName()).apply();
                HistoryLog.record(ctx, HistoryCore.BACKUP,
                        "整站备份已上传 WebDAV 异地保存");
            } else {
                HistoryLog.record(ctx, HistoryCore.ANOMALY,
                        "WebDAV 异地备份失败（" + code + "）");
            }
            return line;
        } catch (Exception e) {
            HistoryLog.record(ctx, HistoryCore.ANOMALY,
                    "WebDAV 异地备份失败：连不上");
            return "连不上 WebDAV，检查地址、网络和应用密码。"
                    + "本地备份还在，不受影响。";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean
            WEBDAV_BUSY = new java.util.concurrent.atomic.AtomicBoolean(false);

    private static void webDavAuth(Context ctx,
                                   HttpURLConnection conn) {
        String user = AppState.safeString(ctx,
                PREF_WEBDAV_USER, "").trim();
        if (user.isEmpty()) return;
        String pass = SecureStore.get(ctx,
                SecureStore.WEBDAV_PASSWORD);
        String auth = user + ":" + (pass == null ? "" : pass);
        conn.setRequestProperty("Authorization", "Basic "
                + Base64.encodeToString(auth.getBytes(
                        StandardCharsets.UTF_8), Base64.NO_WRAP));
    }

    /**
     * v6.7.1 audit #17: WebDAV was manual-upload only, so the
     * off-site copy silently went stale. When the user turns
     * auto upload on, a snapshot newer than the last uploaded
     * one is sent in the background (server tick / app open),
     * with a 30-minute retry gate after a failure. Off by
     * default; never blocks or breaks serving.
     */
    public static void maybeAutoWebDav(Context ctx) {
        try {
            if (!AppState.safeBoolean(ctx, PREF_WEBDAV_AUTO, false)) {
                return;
            }
            String base = AppState.safeString(ctx,
                    PREF_WEBDAV_URL, "").trim();
            if (!CapabilityCore.webDavUrlError(base).isEmpty()) return;
            Context app = ctx.getApplicationContext();
            SiteStore store = new SiteStore(app.getFilesDir(),
                    AppState.phpRuntimeAvailable(app),
                    AppState.javaRuntimeAvailable(app));
            SiteStore.Site site = store.loadSite(
                    AppState.currentSiteId(app));
            if (site == null) return;
            File snap = store.latestSnapshot(site.id);
            if (snap == null || !snap.isFile()) return;
            long now = System.currentTimeMillis();
            if (!CapabilityCore.webDavAutoDue(true, snap.getName(),
                    AppState.safeString(app, PREF_WEBDAV_UPLOADED, ""),
                    AppState.safeLong(app, PREF_WEBDAV_ATTEMPT, 0),
                    now)) {
                return;
            }
            if (!WEBDAV_BUSY.compareAndSet(false, true)) return;
            AppState.prefs(app).edit()
                    .putLong(PREF_WEBDAV_ATTEMPT, now).apply();
            new Thread(() -> {
                try {
                    String line = uploadLatestToWebDav(app);
                    boolean ok = snap.getName().equals(
                            AppState.safeString(app,
                                    PREF_WEBDAV_UPLOADED, ""));
                    Notify.system(app,
                            ok ? "备份已自动上传 WebDAV"
                                    : "WebDAV 自动上传没成功",
                            ok ? "最新整站备份已异地保存。"
                                    : line + "稍后会自动重试，"
                                            + "本地备份不受影响。");
                } catch (Throwable ignored) {
                } finally {
                    WEBDAV_BUSY.set(false);
                }
            }, "webdav-auto").start();
        } catch (Throwable ignored) {
            // Auto upload must never break serving.
        }
    }

    /** Remote backup names, newest first. Blocking; off-UI. */
    public static List<String> listWebDavBackups(Context ctx)
            throws Exception {
        String base = AppState.safeString(ctx,
                PREF_WEBDAV_URL, "").trim();
        String err = CapabilityCore.webDavUrlError(base);
        if (!err.isEmpty()) throw new Exception(err);
        String url = base.endsWith("/") ? base : base + "/";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod("PROPFIND");
            conn.setRequestProperty("Depth", "1");
            conn.setInstanceFollowRedirects(false);
            webDavAuth(ctx, conn);
            int code = conn.getResponseCode();
            if (code != 200 && code != 207) {
                throw new Exception(
                        CapabilityCore.webDavResultText(code));
            }
            StringBuilder sb = new StringBuilder();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0
                        && sb.length() < 2_000_000) {
                    sb.append(new String(buf, 0, n,
                            StandardCharsets.UTF_8));
                }
            }
            return CapabilityCore.parseWebDavBackups(sb.toString());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * v6.7.1 audit #17: restore a backup straight from WebDAV
     * (previously the uploaded copy could not be brought back
     * in-app at all). Downloads to cache, then goes through
     * the same verified restore as a local backup file:
     * inspect + space check + pre-restore rollback snapshot +
     * start-and-verify. Blocking; call off-UI.
     */
    public static String downloadAndRestoreWebDav(Context ctx,
                                                  String name) {
        String base = AppState.safeString(ctx,
                PREF_WEBDAV_URL, "").trim();
        String err = CapabilityCore.webDavUrlError(base);
        if (!err.isEmpty()) return err;
        if (name == null || name.contains("/") || name.contains("..")
                || !name.toLowerCase(java.util.Locale.ROOT)
                        .endsWith(".zip")) {
            return "这个远端文件名不对，没恢复。";
        }
        File tmp = new File(ctx.getCacheDir(),
                "webdav-restore-" + System.nanoTime() + ".zip");
        HttpURLConnection conn = null;
        try {
            String target = CapabilityCore.webDavTargetUrl(base, name);
            conn = (HttpURLConnection) new URL(target)
                    .openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(180000);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false);
            webDavAuth(ctx, conn);
            int code = conn.getResponseCode();
            if (code != 200) {
                return CapabilityCore.webDavResultText(code)
                        + "没下载，没恢复，网站没动。";
            }
            long usable = ctx.getCacheDir().getUsableSpace();
            try (InputStream in = conn.getInputStream();
                 OutputStream out = new java.io.FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (usable > 0 && total > usable) {
                        return "手机空间不够装下这份备份，"
                                + "没恢复，网站没动。";
                    }
                    out.write(buf, 0, n);
                }
            }
            if (tmp.length() < 100) {
                return "下载下来的文件是空的，没恢复，网站没动。";
            }
            SiteStore store = new SiteStore(ctx.getFilesDir(),
                    AppState.phpRuntimeAvailable(ctx),
                    AppState.javaRuntimeAvailable(ctx));
            SiteStore.Site current = store.loadSite(
                    AppState.currentSiteId(ctx));
            BackupManager.RestoreOutcome o = BackupManager.restore(
                    ctx, store, tmp, current);
            HistoryLog.record(ctx, HistoryCore.BACKUP,
                    "已从 WebDAV 恢复整站备份");
            return "已从 WebDAV 恢复「" + o.site.name + "」。"
                    + (o.rollbackSnapshot != null
                            ? "恢复前的样子已自动备份，可回滚。" : "")
                    + (o.mariaNote == null || o.mariaNote.isEmpty()
                            ? "" : o.mariaNote)
                    + o.verifyText;
        } catch (Exception e) {
            return "从 WebDAV 恢复没成功（已拦下）："
                    + (e.getMessage() == null ? "连不上或文件不对"
                            : e.getMessage())
                    + "。恢复前自动备份还在，可在备份/恢复里回滚。";
        } finally {
            if (conn != null) conn.disconnect();
            try { tmp.delete(); } catch (Exception ignored) { }
        }
    }

    // ---- templates -----------------------------------------------------

    /** Deploy a blank template as a new site. Blocking. */
    public static String deployBlankTemplate(Context ctx,
                                             boolean php) {
        try {
            SiteStore store = new SiteStore(ctx.getFilesDir(),
                    AppState.phpRuntimeAvailable(ctx),
                    AppState.javaRuntimeAvailable(ctx));
            String name = php ? "空白PHP网站.zip" : "空白静态网站.zip";
            byte[] zip = zipOf(php ? "index.php" : "index.html",
                    php ? CapabilityCore.blankPhpIndex()
                            : CapabilityCore.blankStaticIndex());
            SiteStore.ImportResult result = store.importZip(
                    new java.io.ByteArrayInputStream(zip), name, null);
            AppState.setCurrentSiteId(ctx, result.site.id);
            return "模板装好了：「" + result.site.name
                    + "」。回工作台点启动就能打开。";
        } catch (Exception e) {
            return "模板没装上（已拦下）。可以改用上传源码 zip。";
        }
    }

    private static byte[] zipOf(String entry, String content)
            throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zos =
                     new java.util.zip.ZipOutputStream(bos)) {
            zos.putNextEntry(new java.util.zip.ZipEntry(entry));
            zos.write(content.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    // ---- MPay optional payment service (v6.5.0) -------------------

    /** The deployed MPay site, or null. v6.8.1: MPay v1.4.0
        (the package the user supplied) is bundled as a template
        asset and default-deployed on first start, at the user's
        explicit request; no account/keys are bundled. If the
        MPay author objects, the template must be removed. */
    public static SiteStore.Site findMpaySite(Context ctx) {
        SiteStore store = new SiteStore(ctx.getFilesDir(),
                AppState.phpRuntimeAvailable(ctx),
                AppState.javaRuntimeAvailable(ctx));
        for (SiteStore.Site site : store.listSites()) {
            if (MpayCore.looksLikeMpay(site.filesDir, site.name)) {
                return site;
            }
        }
        return null;
    }


    public static final String MPAY_TEMPLATE_ASSET =
            "templates/mpay-v1.4.0.zip";
    public static final String MPAY_SITE_NAME = "MPay支付服务";

    /** Default-deploy MPay when no MPay site exists yet:
        import the bundled template, pin PHP 8.3 + ThinkPHP
        rewrites (public/ entry is auto-switched by the
        server), create its database and hand the connection
        to the site. Existing deployments (incl. the user's
        own upload) are reused untouched -- never re-upload,
        never overwrite data. Blocking. Returns the site or
        null; deployNote[0] gets a plain-words note. */
    public static SiteStore.Site ensureMpaySite(Context ctx,
            String[] deployNote) {
        SiteStore.Site existing = findMpaySite(ctx);
        if (existing != null) {
            // v6.8.2: an existing but never-installed MPay (the
            // user's own upload) 500'd on "/" because a stale
            // .env / injected DB_NAME made it look installed.
            MpayCore.healStaleInstallEnv(existing.filesDir);
            // v6.8.6: an incomplete/corrupt upload dies inside
            // ThinkPHP as an empty 500 with no log. Verify
            // critical code files against the bundled template
            // and repair (data/.env/runtime untouched; installed
            // sites only get missing files back).
            repairMpaySite(ctx, existing);
            return existing;
        }
        try {
            SiteStore store = new SiteStore(ctx.getFilesDir(),
                    AppState.phpRuntimeAvailable(ctx),
                    AppState.javaRuntimeAvailable(ctx));
            SiteStore.ImportResult result;
            try (InputStream in = ctx.getAssets()
                    .open(MPAY_TEMPLATE_ASSET)) {
                result = store.importZip(in,
                        MPAY_SITE_NAME + ".zip", null);
            }
            SiteConfig cfg = SiteConfig.load(
                    store.siteDirOf(result.site));
            cfg.phpVersion = "8.3";
            cfg.rewriteTemplate = "thinkphp";
            cfg.adaptMode = "auto";
            cfg.save(store.siteDirOf(result.site));
            String dbNote = setupMpayDatabase(ctx, result.site);
            AppState.appendLog(ctx,
                    "MPay 已默认部署（内置模板，不用再上传）");
            if (deployNote != null && deployNote.length > 0) {
                deployNote[0] = "MPay 已自动部署好（不用再上传源码）："
                        + "PHP 8.3、ThinkPHP 入口、数据库都配好了。"
                        + (dbNote == null ? "" : "\n" + dbNote);
            }
            return result.site;
        } catch (Throwable e) {
            try { AppState.appendLog(ctx,
                    "MPay 默认部署失败：" + e); }
            catch (Throwable ignored) { }
            if (deployNote != null && deployNote.length > 0) {
                deployNote[0] = "MPay 自动部署没成功（已拦下）："
                        + e.getMessage();
            }
            return null;
        }
    }

    /** v6.8.6 critical-file repair from the bundled template.
        Returns a plain-words summary (also logged when it
        actually repaired something). Never touches data. */
    public static String repairMpaySite(Context ctx,
            SiteStore.Site site) {
        try {
            boolean installed = MpayCore.isInstalled(site.filesDir);
            MpayCore.RepairReport rep;
            try (InputStream in = ctx.getAssets()
                    .open(MPAY_TEMPLATE_ASSET)) {
                rep = MpayCore.repairFromTemplate(in, site.filesDir,
                        !installed);
            }
            String s = rep.summary();
            if (rep.restoredMissing + rep.replacedDiffering > 0) {
                AppState.appendLog(ctx, s
                        + "，原文件已备份到 runtime/veyr-repair-backup");
            }
            return s;
        } catch (Throwable e) {
            return "MPay关键文件检查没能完成：" + e.getMessage();
        }
    }

    /** Create MPay's database + saved env (same scheme as the
        upload auto-setup). Returns install-page fill text. */
    private static String setupMpayDatabase(Context ctx,
            SiteStore.Site site) {
        try {
            String err = V2Manager.startMaria(ctx);
            if (err != null) {
                return "数据库没能自动启动（" + err
                        + "），先去服务器页启动数据库，"
                        + "再打开 MPay 安装页。";
            }
            String dbName = EasyCore.autoDbName(site.id, site.name);
            java.util.LinkedHashMap<String, String> env =
                    DbCore.parseEnv(SecureStore.get(ctx,
                            SecureStore.siteEnvKey(site.id)));
            String pw = env.getOrDefault("DB_PASS", "");
            if (!pw.matches("[A-Za-z0-9]{8,}")) {
                pw = MariaDbCore.generatePassword(20);
            }
            V2Manager.mariaQuery(ctx,
                    MariaDbCore.createDatabaseSql(dbName, dbName, pw));
            env.put("DB_HOST", "127.0.0.1");
            env.put("DB_PORT", "3306");
            env.put("DB_NAME", dbName);
            env.put("DB_USER", dbName);
            env.put("DB_PASS", pw);
            SecureStore.put(ctx, SecureStore.siteEnvKey(site.id),
                    DbCore.serializeEnv(env));
            return "打开 MPay 安装页照下面逐格填：\n"
                    + "数据库地址：127.0.0.1\n端口：3306\n"
                    + "数据库名：" + dbName + "\n"
                    + "用户名：" + dbName + "\n"
                    + "密码：" + pw + "\n"
                    + "表前缀：保持安装页默认的不要改";
        } catch (Throwable e) {
            return "数据库自动创建没成功，先去服务器页启动数据库"
                    + "再打开 MPay 安装页。";
        }
    }

    /** Configured MPay loopback port, 0 when not enabled/found. */
    public static int mpayPort(Context ctx) {
        SiteStore.Site site = findMpaySite(ctx);
        if (site == null) return 0;
        SiteStore store = new SiteStore(ctx.getFilesDir(),
                AppState.phpRuntimeAvailable(ctx),
                AppState.javaRuntimeAvailable(ctx));
        return SiteConfig.load(store.siteDirOf(site)).sitePort;
    }

    // v6.5.3: MPay has its own bottom tab and its own start/stop.
    // It never starts or stops with the shop: startMpay/stopMpay
    // below are the only switches, and the shop is not restarted.

    public static final String PREF_MPAY_WANTED = "mpayWantedOnV653";

    /** True only while the MPay listener is really running. */
    public static boolean mpayRunning(Context ctx) {
        return V2Manager.runningMpayPort(ctx) > 0;
    }

    /** v6.6.6 audit fix #12: the user's own MPay switch state.
        Written by startMpay/stopMpay; read on app/service start
        so a restart restores MPay only if it was left on. */
    public static boolean mpayWanted(Context ctx) {
        return AppState.safeBoolean(ctx, PREF_MPAY_WANTED, false);
    }

    private static final java.util.concurrent.atomic.AtomicBoolean
            MPAY_RESTORING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Restore MPay after a restart (app reopened, service or
     * phone restarted) when the user left it on. If the user
     * stopped MPay in its tab, wanted is false and nothing
     * starts -- shop start still never starts MPay by itself.
     * Blocking; call off the main thread. Returns a log line,
     * or null when there was nothing to restore.
     */
    public static String restoreMpayIfWanted(Context ctx) {
        if (!mpayWanted(ctx) || mpayRunning(ctx)) return null;
        if (!MPAY_RESTORING.compareAndSet(false, true)) return null;
        try {
            if (mpayRunning(ctx)) return null;
            if (findMpaySite(ctx) == null) {
                // Site was deleted; do not retry forever.
                AppState.prefs(ctx).edit()
                        .putBoolean(PREF_MPAY_WANTED, false).apply();
                return null;
            }
            String result = startMpay(ctx);
            boolean ok = mpayRunning(ctx);
            String line = ok
                    ? "MPay 已按上次状态自动恢复运行"
                            + "（重启前是开着的）"
                    : "MPay 自动恢复没成功：" + result
                            + " 到 MPay 页点启动再试。";
            AppState.appendLog(ctx, line);
            return line;
        } catch (Throwable e) {
            String line = "MPay 自动恢复没成功，到 MPay 页"
                    + "点启动再试。";
            try { AppState.appendLog(ctx, line); }
            catch (Throwable ignored) { }
            return line;
        } finally {
            MPAY_RESTORING.set(false);
        }
    }

    /**
     * Start MPay alone: own loopback port, PHP 8.3, ThinkPHP
     * rewrites, MariaDB if needed. The shop keeps whatever state
     * it is in; if it is running, /__mpay/ starts proxying live
     * without a shop restart. Blocking.
     */
    public static String startMpay(Context ctx) {
        String[] deployNote = {""};
        SiteStore.Site site = ensureMpaySite(ctx, deployNote);
        if (site == null) {
            return deployNote[0].isEmpty()
                    ? "MPay 自动部署没成功，再点一次启动试试。"
                    : deployNote[0];
        }
        if (mpayRunning(ctx)) {
            return "MPay 已经在运行了，不用重复启动。";
        }
        try {
            SiteStore store = new SiteStore(ctx.getFilesDir(),
                    AppState.phpRuntimeAvailable(ctx),
                    AppState.javaRuntimeAvailable(ctx));
            java.util.Set<Integer> used = new java.util.HashSet<>();
            used.add(AppState.port(ctx));
            used.add(18080);
            for (SiteStore.Site other : store.listSites()) {
                int port = SiteConfig.load(
                        store.siteDirOf(other)).sitePort;
                if (port > 0 && !other.id.equals(site.id)) {
                    used.add(port);
                }
            }
            SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
            if (cfg.sitePort <= 0 || used.contains(cfg.sitePort)) {
                cfg.sitePort = MpayCore.pickPort(used);
            }
            cfg.phpVersion = "8.3";
            cfg.rewriteTemplate = "thinkphp";
            cfg.save(store.siteDirOf(site));
            String mariaNote = "";
            if (!MpayCore.isInstalled(site.filesDir)) {
                // v6.8.2: existing-but-uninstalled MPay gets the
                // same treatment as a fresh default deploy:
                // database created/started now, installer fill
                // values handed back, "/" redirects to /install
                // (DB_NAME is withheld from PHP until installed,
                // see MpayCore.envForPhp). Already-installed
                // sites and their data are untouched.
                MpayCore.healStaleInstallEnv(site.filesDir);
                String dbNote = setupMpayDatabase(ctx, site);
                mariaNote = "\n还没完成 MPay 安装：打开下面"
                        + "安装页，照这组信息逐格填，装完就能进后台。"
                        + (dbNote == null ? "" : "\n" + dbNote);
            } else if (V2Manager.mariaInitialized(ctx)
                    && !V2Manager.mariaRunning()) {
                String err = V2Manager.startMaria(ctx);
                if (err != null) {
                    mariaNote = "\n数据库没能自动启动（" + err
                            + "），安装页打不开时先去服务器页启动数据库。";
                }
            }
            String err = V2Manager.startMpaySite(ctx);
            if (err != null) {
                return "MPay 没启动成功：" + err + mariaNote;
            }
            AppState.prefs(ctx).edit()
                    .putBoolean(PREF_MPAY_WANTED, true).apply();
            ServerService.setMpayProxyPort(cfg.sitePort);
            String local = MpayCore.localBase(cfg.sitePort);
            return (deployNote[0].isEmpty() ? ""
                    : deployNote[0] + "\n")
                    + "MPay 已单独启动，不跟商城一起启停。\n"
                    + "本机安装页：" + local + "install\n"
                    + "本机后台：" + local + "admin/login\n"
                    + (ServerService.isRunning()
                            ? "商城正在运行，外网收银台在商城网址"
                                    + "后面加 __mpay/ 。"
                            : "商城还没启动：MPay 本机能用，"
                                    + "外网收银台要等商城和外网"
                                    + "开着时才能转发。")
                    + mariaNote
                    + "\n下一步：装好 MPay 后台加收款通道，"
                    + "再看监听助手配合说明。";
        } catch (Throwable e) {
            // v6.8.1: VerifyError etc. are Errors, not Exceptions;
            // catching only Exception let MPay start flash-crash.
            try { AppState.appendLog(ctx, "MPay 启动失败：" + e); }
            catch (Throwable ignored) { }
            return "MPay 启动失败（已拦下，商城不受影响）。"
                    + "再点一次启动试试。";
        }
    }

    /** Stop MPay alone. Shop, other sites and MPay data stay. */
    public static String stopMpay(Context ctx) {
        SiteStore.Site site = findMpaySite(ctx);
        if (site == null) return "还没找到 MPay 网站，不用停。";
        try {
            V2Manager.stopExtraSite(site.id);
            AppState.prefs(ctx).edit()
                    .putBoolean(PREF_MPAY_WANTED, false).apply();
            ServerService.setMpayProxyPort(0);
            return "MPay 已停止，商城照常运行。"
                    + "MPay 网站和数据都保留，"
                    + "想再用在 MPay 页点启动即可。";
        } catch (Throwable e) {
            return "停止没成功，再点一次停止试试。";
        }
    }

    // ---- plugins ---------------------------------------------------------

    public static List<CapabilityCore.Plugin> plugins(Context ctx) {
        return CapabilityCore.decodePlugins(
                AppState.safeString(ctx, PREF_PLUGINS, ""));
    }

    public static void savePlugins(Context ctx,
            List<CapabilityCore.Plugin> plugins) {
        AppState.prefs(ctx).edit().putString(PREF_PLUGINS,
                CapabilityCore.encodePlugins(plugins)).apply();
    }

    /** Deploy a template plugin as a NEW site. Blocking.
        The generated page is escaped title/body text only. */
    public static String deployPluginTemplate(Context ctx,
            CapabilityCore.Plugin plugin) {
        if (CapabilityCore.pluginIsLegacy(plugin)
                || !"template".equals(plugin.type)) {
            return "这个模板插件没有实际内容，不能部署。"
                    + "卸载后按新格式重新安装。";
        }
        try {
            boolean php = CapabilityCore
                    .pluginTemplateIsPhp(plugin);
            SiteStore store = new SiteStore(ctx.getFilesDir(),
                    AppState.phpRuntimeAvailable(ctx),
                    AppState.javaRuntimeAvailable(ctx));
            byte[] zip = zipOf(php ? "index.php" : "index.html",
                    CapabilityCore.pluginTemplateIndex(plugin));
            SiteStore.ImportResult result = store.importZip(
                    new java.io.ByteArrayInputStream(zip),
                    plugin.name + ".zip", null);
            AppState.setCurrentSiteId(ctx, result.site.id);
            return "模板插件「" + plugin.name + "」已部署为新网站「"
                    + result.site.name
                    + "」，原网站和数据没动。回工作台点启动就能打开。";
        } catch (Exception e) {
            return "模板插件没部署上（已拦下）。"
                    + "可以改用上传源码 zip。";
        }
    }

    /** Apply a theme plugin to the real appearance prefs.
        The pre-plugin appearance is remembered once, so
        disabling/uninstalling restores it. Caller recreates. */
    public static void applyThemePlugin(Activity activity,
            CapabilityCore.Plugin plugin) {
        if (CapabilityCore.pluginIsLegacy(plugin)
                || !"theme".equals(plugin.type)) return;
        String prev = AppState.safeString(activity,
                PREF_PLUGIN_THEME_PREV, "");
        if (prev.isEmpty()) {
            AppState.prefs(activity).edit().putString(
                    PREF_PLUGIN_THEME_PREV,
                    UiKit.themeMode(activity) + ","
                            + UiKit.accentIndex(activity)).apply();
        }
        int mode = CapabilityCore.pluginThemeMode(plugin);
        int accent = CapabilityCore.pluginAccent(plugin);
        if (mode >= 0) UiKit.setThemeMode(activity, mode);
        if (accent >= 0) UiKit.setAccentIndex(activity, accent);
    }

    /** A theme plugin was disabled/uninstalled. If another
        theme plugin is still enabled, apply that one; else
        restore the remembered pre-plugin appearance (only for
        fields still showing this plugin's values, so a manual
        appearance change in between is kept). Caller recreates
        when this returns true. */
    public static boolean themePluginRemoved(Activity activity,
            CapabilityCore.Plugin removed,
            CapabilityCore.Plugin remainingEnabled) {
        if (remainingEnabled != null) {
            applyThemePlugin(activity, remainingEnabled);
            return true;
        }
        String prev = AppState.safeString(activity,
                PREF_PLUGIN_THEME_PREV, "");
        AppState.prefs(activity).edit()
                .remove(PREF_PLUGIN_THEME_PREV).apply();
        if (prev.isEmpty() || removed == null) return false;
        String[] parts = prev.split(",", 2);
        if (parts.length != 2) return false;
        try {
            int prevMode = Integer.parseInt(parts[0].trim());
            int prevAccent = Integer.parseInt(parts[1].trim());
            int mode = CapabilityCore.pluginThemeMode(removed);
            int accent = CapabilityCore.pluginAccent(removed);
            boolean changed = false;
            if (mode >= 0
                    && UiKit.themeMode(activity) == mode
                    && prevMode != mode) {
                UiKit.setThemeMode(activity, prevMode);
                changed = true;
            }
            if (accent >= 0
                    && UiKit.accentIndex(activity) == accent
                    && prevAccent != accent) {
                UiKit.setAccentIndex(activity, prevAccent);
                changed = true;
            }
            return changed;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
