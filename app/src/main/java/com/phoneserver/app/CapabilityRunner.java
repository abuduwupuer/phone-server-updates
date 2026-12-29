package com.phoneserver.app;

import android.content.Context;
import android.util.Base64;

import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.MonitorCore;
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
    public static final String PREF_ALERT_ON = "cap_smtp_alert_on";
    public static final String PREF_ALERT_TO = "cap_smtp_alert_to";
    public static final String PREF_PLUGINS = "cap_plugins";
    public static final String PREF_MEM_WARN = "cap_mem_warn_pct";
    public static final String PREF_FREE_WARN = "cap_free_warn_mb";
    public static final String PREF_CPU_WARN = "cap_cpu_warn_pct";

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

    /**
     * Scheduled health check (ServerService tick). Records
     * history + notifies + emails only on transitions.
     */
    public static void maybeHealthCheck(Context ctx) {
        try {
            if (!AppState.safeBoolean(ctx, PREF_HEALTH_ON, false)) {
                return;
            }
            int intervalMin = Math.max(1, Math.min(1440,
                    AppState.safeInt(ctx, PREF_HEALTH_INTERVAL, 5)));
            long now = System.currentTimeMillis();
            long last = AppState.safeLong(ctx, PREF_HEALTH_LAST, 0);
            if (now - last < intervalMin * 60_000L) return;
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
                        ? "网站健康检查打不开，顾客可能进不去。"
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
        t.cpuPct = clamp(AppState.safeInt(ctx, PREF_CPU_WARN, 90),
                50, 999);
        return t;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Warn (notify + email) on new resource warnings only. */
    public static void maybeResourceWarn(Context ctx) {
        try {
            MonitorCore.Sample s = MetricsStore.readNow(ctx);
            List<String> warnings = MonitorCore.resourceWarnings(
                    s, thresholds(ctx));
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
                        System.currentTimeMillis()).apply();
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

    /** Deploy the bundled card-shop template. Blocking. */
    public static String deployFakaTemplate(Context ctx) {
        try (InputStream in = ctx.getAssets().open(
                "templates/faka-app-ready.zip")) {
            SiteStore store = new SiteStore(ctx.getFilesDir(),
                    AppState.phpRuntimeAvailable(ctx),
                    AppState.javaRuntimeAvailable(ctx));
            SiteStore.ImportResult result = store.importZip(in,
                    "发卡商城模板.zip", null);
            AppState.setCurrentSiteId(ctx, result.site.id);
            return "发卡商城模板装好了，不用填数据库。"
                    + "管理员初始密码登录后立刻改，不要外发模板包。";
        } catch (Exception e) {
            return "发卡商城模板没装上（已拦下），稍后再试。";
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
}
