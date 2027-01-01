package com.phoneserver.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.ErrorCore;
import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.TunnelCore;
import com.phoneserver.app.core.TunnelmoleTunnel;
import com.phoneserver.app.core.DomainCore;
import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.PhpCgiCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.CronCore;
import com.phoneserver.app.core.PhpFastCgi;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Foreground service that owns the HTTP server so Android does not kill it
 * when the user leaves the app or turns the screen off. It also owns the
 * optional public-access tunnel (cloudflared Quick Tunnel): the tunnel
 * process lives and dies with this service, and stopping the server always
 * stops the tunnel first.
 */
public class ServerService extends Service {

    public static final String ACTION_START = "com.phoneserver.app.START";
    public static final String ACTION_STOP = "com.phoneserver.app.STOP";
    public static final String ACTION_RESTART = "com.phoneserver.app.RESTART";
    public static final String ACTION_TUNNEL_ON = "com.phoneserver.app.TUNNEL_ON";
    public static final String ACTION_TUNNEL_OFF = "com.phoneserver.app.TUNNEL_OFF";
    public static final String ACTION_TUNNEL_RESTART = "com.phoneserver.app.TUNNEL_RESTART";
    public static final String ACTION_TUNNEL_SWITCH = "com.phoneserver.app.TUNNEL_SWITCH";
    private static final int NOTIF_ID = Notify.ID_SERVER;
    private static final int MAX_TUNNEL_RESTARTS = 3;

    public enum TunnelState { OFF, CONNECTING, ON, FAILED }

    private static volatile HttpServerCore core;
    private static volatile String lastError = "";
    // v4.2.8: real start/stop phases for the hologram visual.
    private static volatile boolean starting;
    private static volatile boolean stopping;
    public static boolean isStarting() { return starting; }
    public static boolean isStopping() { return stopping; }
    private static volatile String runningSiteName = "";
    private static volatile TunnelState tunnelState = TunnelState.OFF;
    private static volatile String tunnelUrl = "";
    private static volatile String tunnelError = "";
    private static volatile boolean tunnelDesired = false;
    private static volatile String tunnelProviderLabel = "";
    private static volatile String tunnelProgress = "";
    private static volatile String tunnelLimitNote = "";
    private static volatile String tunnelProviderId = "";
    /** v2.6.3: measured public-URL round trip (ms), -1 = not yet. */
    private static volatile long tunnelLatencyMs = -1;
    /** v3.7.0 when tunnelLatencyMs was measured (epoch ms). */
    private static volatile long tunnelLatencyAtMs = 0;
    /** v2.6.4 health for the ongoing notification: -1 unknown,
        0 last probe failed, 1 last probe ok. */
    private static volatile int tunnelHealth = -1;
    private static volatile int tunnelProbeFailures = 0;
    /** Last public URL announced to the user; a different new URL
        means an automatic switch/renewal worth a notification. */
    private static volatile String lastAnnouncedUrl = "";
    /** v2.10.8: automatic retry after every free channel failed.
        Attempt count drives TunnelCore.retryDelayMs backoff;
        tunnelRetryNote is the user-visible "正在自动重试" line
        (empty when no retry is pending). Failure is announced
        once per outage (tunnelFailureNotified), retries only
        update the ongoing notification, success announces URL. */
    private static volatile int tunnelRetryAttempt = 0;
    private static volatile String tunnelRetryNote = "";
    private static volatile boolean tunnelFailureNotified = false;
    private Thread tunnelRetryThread;
    // v3.7.0 anomaly monitor (MariaDB died / quota nearly out)
    private volatile int monitorGen = 0;
    private volatile boolean mariaWasRunning = false;
    private volatile boolean mariaAlerted = false;
    private android.net.ConnectivityManager.NetworkCallback netCallback;
    private volatile long lastNetRetryAt = 0;

    private PowerManager.WakeLock wakeLock;
    private Process tunnelProcess;
    private Thread tunnelReader;
    private SshTunnel sshTunnel;
    private BoreTunnel boreTunnel;
    private TunnelmoleTunnel tunnelmoleTunnel;
    private volatile int tunnelGen = 0;
    /** All start/stop/tunnel work runs here, never on the main thread. */
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "server-worker");
                t.setDaemon(true);
                return t;
            });
    /** Max wait for a public URL before giving up with a clear reason. */
    static final long TUNNEL_CONNECT_TIMEOUT_MS = 40_000;
    private int tunnelRestarts = 0;
    private volatile long tunnelConnectedAt = 0;
    private volatile boolean tunnelStopping = false;
    // Scheduled PHP script (cron) state, valid while server runs.
    private java.util.concurrent.ScheduledExecutorService cronExec;
    private volatile long cronLastRunMs = 0;
    private volatile SiteStore.Site cronSite;
    private volatile SiteConfig cronCfg;
    private volatile File cronPhpBin;
    private volatile File cronPhpIni;
    private volatile java.util.Map<String, String> cronEnv;
    private volatile String cronToken;

    public static boolean isRunning() {
        HttpServerCore c = core;
        return (c != null && c.isRunning()) || V2Manager.engineRunning();
    }

    public static long requestCount() {
        HttpServerCore c = core;
        return c != null ? c.getRequestCount() : 0;
    }

    public static long bytesServed() {
        HttpServerCore c = core;
        return c != null ? c.getBytesServed() : 0;
    }

    public static long uptimeMs() {
        HttpServerCore c = core;
        return Math.max(c != null ? c.getUptimeMs() : 0,
                V2Manager.engineUptimeMs());
    }

    public static String lastError() { return lastError; }
    public static String runningSiteName() { return runningSiteName; }
    public static TunnelState tunnelState() { return tunnelState; }
    public static String tunnelUrl() { return tunnelUrl; }
    public static String tunnelError() { return tunnelError; }
    public static String tunnelProviderLabel() { return tunnelProviderLabel; }
    public static String tunnelProgress() { return tunnelProgress; }
    /** "正在自动重试…" line, empty when no retry is pending. */
    public static String tunnelRetryNote() { return tunnelRetryNote; }
    public static boolean tunnelRetrying() {
        return tunnelState == TunnelState.FAILED
                && !tunnelRetryNote.isEmpty();
    }
    public static String tunnelLimitNote() {
        // v3.6.0: quota warning rides along wherever the limit
        // note is shown (home card, domain page).
        String quota = quotaNoteCached;
        if (quota == null || quota.isEmpty()) return tunnelLimitNote;
        return tunnelLimitNote.isEmpty() ? quota
                : tunnelLimitNote + "\n" + quota;
    }
    private static volatile String quotaNoteCached = "";
    private void refreshQuotaNote() {
        try {
            quotaNoteCached = AppState.tunnelmoleQuotaNote(this);
        } catch (Throwable ignored) { quotaNoteCached = ""; }
    }
    public static String tunnelProviderId() { return tunnelProviderId; }
    public static long tunnelLatencyMs() { return tunnelLatencyMs; }
    public static long tunnelLatencyAtMs() {
        return tunnelLatencyAtMs;
    }
    /** One line: channel + latency rating + prompt-page or not. */
    /** Plain latency for easy mode (no channel jargon). */
    public static String tunnelLatencyNote() {
        if (tunnelLatencyMs < 0) return "正在测速";
        String when = com.phoneserver.app.core.DashboardCore
                .measuredAtText(tunnelLatencyAtMs,
                        System.currentTimeMillis());
        return "打开速度" + TunnelCore.ratingFor(tunnelLatencyMs)
                + "（延迟约 " + tunnelLatencyMs + " 毫秒"
                + (when.isEmpty() ? "" : "，" + when) + "）";
    }
    public static String tunnelSpeedNote() {
        if (tunnelState != TunnelState.ON) return "";
        return TunnelCore.speedNote(tunnelProviderLabel, tunnelLatencyMs,
                tunnelVisitorScreen());
    }
    /** True when visitors first see the provider warning page. */
    public static boolean tunnelVisitorScreen() {
        com.phoneserver.app.core.TunnelCore.Provider p =
                com.phoneserver.app.core.TunnelCore.providerById(tunnelProviderId);
        return p != null && p.visitorScreen;
    }

    public static void start(Context ctx) {
        send(ctx, ACTION_START, true);
    }

    public static void stop(Context ctx) {
        send(ctx, ACTION_STOP, false);
    }

    public static void restart(Context ctx) {
        send(ctx, ACTION_RESTART, true);
    }

    /** v6.5.3: MPay tab start/stop updates the /__mpay/ proxy
        target live; the shop is never restarted for MPay. */
    public static void setMpayProxyPort(int port) {
        HttpServerCore c = core;
        if (c != null) c.setMpayProxyPort(port);
    }

    /** v6.6.1: multi-site domain bindings pushed live to the
        main listener (see V2Manager.refreshHostBindings). */
    public static void setHostBindings(
            java.util.List<com.phoneserver.app.core.MultiSiteCore
                    .SiteBinding> bindings) {
        HttpServerCore c = core;
        if (c != null) c.setHostBindings(bindings);
    }

    /** Start the server if needed, then open the public tunnel. */
    public static void tunnelOn(Context ctx) {
        send(ctx, ACTION_TUNNEL_ON, true);
    }

    public static void tunnelOff(Context ctx) {
        send(ctx, ACTION_TUNNEL_OFF, false);
    }

    /** Restart tunnel (e.g. after switching free/custom domain mode). */
    public static void tunnelRestart(Context ctx) {
        send(ctx, ACTION_TUNNEL_RESTART, true);
    }

    /** Switch to the next free channel (e.g. off Pinggy's warning page). */
    public static void tunnelSwitch(Context ctx) {
        send(ctx, ACTION_TUNNEL_SWITCH, true);
    }

    /** Effective tunnel mode: custom only when a valid domain AND token
        are actually saved. Selecting 自有域名 without configuring it must
        not break the free temporary URL or claim a fixed domain exists. */
    public static boolean isCustomDomainMode(Context ctx) {
        return DomainCore.isCustomConfigured(AppState.domainMode(ctx),
                AppState.customDomain(ctx))
                && DomainCore.validateToken(
                        SecureStore.get(ctx, SecureStore.TUNNEL_TOKEN)) == null;
    }

    private static void send(Context ctx, String action, boolean foreground) {
        // Android 12+ refuses foreground-service starts from the
        // background (vivo small-window / recents / importance
        // downgrade can make a visible tap count as background).
        // That refusal must be a toast, never a crash.
        if (!foreground && !isRunning()
                && (ACTION_STOP.equals(action)
                        || ACTION_TUNNEL_OFF.equals(action))) {
            return; // nothing to stop; do not start a service to say so
        }
        try {
            Intent i = new Intent(ctx, ServerService.class)
                    .setAction(action);
            if (foreground && Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable e) {
            try {
                AppState.appendLog(ctx, "启动服务器服务被系统拒绝："
                        + e.getClass().getSimpleName());
                android.widget.Toast.makeText(
                        ctx.getApplicationContext(),
                        "系统没让服务器在后台启动。把 APP 切到前台，"
                                + "再点一次启动。",
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private volatile int lastStartId = 0;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        String action = intent != null ? intent.getAction() : ACTION_START;
        boolean needsForeground = !ACTION_STOP.equals(action)
                && !ACTION_TUNNEL_OFF.equals(action);
        if (needsForeground) {
            // Must happen promptly on the main thread; the heavy work
            // (bind port, spawn cloudflared, file IO) goes to the worker.
            try {
                createChannel();
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIF_ID, buildNotification("正在启动…"),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                } else {
                    startForeground(NOTIF_ID, buildNotification("正在启动…"));
                }
            } catch (Throwable e) {
                // Without foreground status the system will kill us;
                // abort cleanly instead of half-starting.
                lastError = ErrorCore.plain("启动前台服务失败，服务器没有启动", e)
                        + "。请打开 APP 重新点启动。";
                AppState.appendLog(this, lastError);
                Notify.system(this, "服务器没能启动", lastError);
                stopSelf(startId);
                return START_NOT_STICKY;
            }
        }
        worker.execute(() -> {
            try {
                handleAction(action);
            } catch (Throwable e) {
                // A background-thread RuntimeException kills the
                // whole process (site + tunnel with it). Log and
                // keep the service alive instead.
                try {
                    AppState.appendLog(this, "服务器处理出错（已拦下，"
                            + "网站继续运行）：" + e);
                } catch (Throwable ignored) { }
            }
        });
        return ACTION_STOP.equals(action) ? START_NOT_STICKY : START_STICKY;
    }

    private void handleAction(String action) {
        if (ACTION_STOP.equals(action)) {
            stopping = true;
            tunnelDesired = false;
            stopTunnel("用户停止服务器");
            stopServer();
            stopping = false;
            AppState.setWasRunning(this, false);
            AppState.setPublicAccess(this, false);
            stopForeground(true);
            stopSelf(lastStartId);
            return;
        }
        if (ACTION_TUNNEL_RESTART.equals(action)) {
            createChannel();
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIF_ID, buildNotification("正在切换外网模式…"),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                } else {
                    startForeground(NOTIF_ID, buildNotification("正在切换外网模式…"));
                }
            } catch (Exception ignored) { }
            tunnelDesired = true;
            AppState.setPublicAccess(this, true);
            resetTunnelRetry();
            stopTunnel("切换域名模式");
            if (!isRunning()) startServer();
            if (isRunning()) {
                tunnelRestarts = 0;
                startTunnel();
            }
            return;
        }
        if (ACTION_TUNNEL_SWITCH.equals(action)) {
            if (isCustomDomainMode(this)) {
                AppState.appendLog(this,
                        "固定域名模式没有提示页，不用换通道。");
                updateNotification();
                return;
            }
            String current = tunnelProviderId;
            tunnelDesired = true;
            AppState.setPublicAccess(this, true);
            resetTunnelRetry();
            stopTunnel("用户换一条通道");
            if (!isRunning()) startServer();
            if (isRunning()) {
                tunnelRestarts = 0;
                AppState.appendLog(this, "正在换一条外网通道"
                        + "（优先无提示页的，网址会变）…");
                startTunnel(current);
            }
            return;
        }
        if (ACTION_TUNNEL_OFF.equals(action)) {
            tunnelDesired = false;
            AppState.setPublicAccess(this, false);
            stopTunnel("用户关闭外网访问");
            updateNotification();
            if (!isRunning()) {
                stopForeground(true);
                stopSelf(lastStartId);
                return;
            }
            return;
        }
        createChannel();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, buildNotification("正在启动…"),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, buildNotification("正在启动…"));
            }
        } catch (Exception e) {
            lastError = ErrorCore.plain("启动前台服务失败", e);
            AppState.appendLog(this, lastError);
        }
        if (ACTION_RESTART.equals(action)) {
            boolean wantTunnel = tunnelDesired;
            stopTunnel("重启服务器");
            stopServer();
            startServer();
            if (wantTunnel && isRunning()) startTunnel();
        } else if (ACTION_TUNNEL_ON.equals(action)) {
            tunnelDesired = true;
            AppState.setPublicAccess(this, true);
            resetTunnelRetry();
            if (!isRunning()) startServer();
            if (isRunning()) startTunnel();
            else {
                tunnelState = TunnelState.FAILED;
                tunnelError = "本地服务器没启动成功，外网访问开不了。先看上面的启动错误。";
                AppState.appendLog(this, "外网访问开启失败：" + tunnelError);
            }
        } else {
            startServer();
            // Restore public access after boot / service restart if it was on.
            if (isRunning() && AppState.publicAccess(this) && !tunnelDesired) {
                tunnelDesired = true;
                startTunnel();
            }
        }
        return;
    }

    // ---- HTTP server ------------------------------------------------------

    private void startServer() {
        if (isRunning()) { startServerInner(); return; }
        starting = true;
        try { startServerInner(); }
        finally { starting = false; }
        // v6.6.6 audit fix #12: service (re)start after boot /
        // update / process kill restores MPay only when the
        // user left it on; a stopped MPay stays stopped.
        if (isRunning()) {
            CapabilityRunner.restoreMpayIfWanted(this);
        }
    }

    private void startServerInner() {
        if (isRunning()) {
            updateNotification();
            return;
        }
        lastError = "";
        try {
            SiteStore store = new SiteStore(getFilesDir(), AppState.phpRuntimeAvailable(this),
                    AppState.javaRuntimeAvailable(this));
            String siteId = AppState.currentSiteId(this);
            SiteStore.Site site = store.loadSite(siteId);
            if (site == null) {
                java.util.List<SiteStore.Site> sites = store.listSites();
                if (!sites.isEmpty()) {
                    site = sites.get(0);
                    AppState.setCurrentSiteId(this, site.id);
                }
            }
            if (site == null) {
                throw new IllegalStateException("还没有站点。先上传源码 zip，或者使用示例站点。");
            }
            // MariaDB rides along once initialized (sites may need it).
            if (V2Manager.mariaInitialized(this) && !V2Manager.mariaRunning()) {
                String mariaErr = V2Manager.startMaria(this);
                if (mariaErr != null) {
                    AppState.appendLog(this, "MariaDB 自动启动失败：" + mariaErr);
                    HistoryLog.record(this,
                            com.phoneserver.app.core.HistoryCore.MARIA,
                            "MariaDB 自动启动失败");
                    Notify.system(this, "数据库没能启动",
                            "MariaDB 自动启动失败，用到数据库的页面会打不开。"
                                    + "打开 APP 看运行记录，或重启服务器再试。");
                }
            }
            // External engine (nginx) when selected;
            // any failure falls back to the builtin engine below.
            String selectedEngine = V2Manager.engine(this);
            if (!"JAVA".equals(site.type)
                    && !com.phoneserver.app.core.EngineConfigCore.BUILTIN
                    .equals(selectedEngine)) {
                String engineErr = V2Manager.startEngine(this, selectedEngine,
                        store, site, AppState.port(this));
                if (engineErr == null) {
                    runningSiteName = site.name;
                    AppState.setWasRunning(this, true);
                    acquireWakeLockIfNeeded();
                    String extraErr = V2Manager.startExtraSites(this);
                    if (extraErr != null) {
                        AppState.appendLog(this, extraErr);
                    }
                    updateNotification();
                    startAnomalyMonitor();
                    return;
                }
                AppState.appendLog(this, engineErr
                        + " 已自动回退自研引擎启动。");
            }
            HttpServerCore.Config cfg = new HttpServerCore.Config();
            cfg.visitObserver = VisitStats.observer(this);
            cfg.visitorSecret = FreeDomainSync.visitorSecret(this);
            cfg.rootDir = site.filesDir;
            cfg.port = AppState.port(this);
            cfg.localhostOnly = AppState.localhostOnly(this);
            cfg.password = AppState.password(this);
            cfg.directoryListing = AppState.directoryListing(this);
            cfg.siteName = site.name;
            cfg.siteTypeNote = site.note;
            SiteConfig siteCfg = SiteConfig.load(store.siteDirOf(site));
            cfg.indexFile = siteCfg.indexFile;
            cfg.spaMode = siteCfg.spaMode;
            cfg.custom404 = siteCfg.custom404;
            cfg.cors = siteCfg.cors;
            if (siteCfg.useSitePassword) {
                String sp = SecureStore.get(this, SecureStore.sitePasswordKey(site.id));
                if (sp.isEmpty()) {
                    // Fail closed: the user turned the site password on,
                    // so never silently serve without one.
                    throw new IllegalStateException(
                            "站点密码已开启但读不到保存的密码，服务器没有启动。"
                            + "去「站点」页重新填一次站点密码再启动。");
                }
                cfg.password = sp;
            }
            cfg.rewriteTemplate = siteCfg.rewriteTemplate;
            cfg.customRewrites = siteCfg.customRewrites;
            // v6.6.1: bound domains of other sites route by Host
            // from the main port too, not only their own port.
            cfg.hostBindings = V2Manager.buildHostBindings(this);
            // v6.5.3 MPay is independent: proxy /__mpay/ only
            // while the MPay listener is actually running (started
            // from its own tab). Starting the shop never starts
            // MPay, and a saved MPay port alone is not "running".
            int mpayPort = V2Manager.runningMpayPort(this);
            if (mpayPort > 0 && !V2Manager.mpaySiteId(this)
                    .equals(site.id)) {
                cfg.mpayProxyPort = mpayPort;
                AppState.appendLog(this,
                        "MPay 正在单独运行，已挂到 /__mpay/（本机端口 "
                        + mpayPort + "）");
            }
            // v6.8.4: MPay needs PHP >=8.2; an existing upload left
            // on an old PHP version empty-500s with no log. Pin 8.3
            // + ThinkPHP rewrites whichever way it is started.
            if (com.phoneserver.app.core.MpayCore
                    .looksLikeMpay(site.filesDir, site.name)
                    && !"8.3".equals(siteCfg.phpVersion)) {
                siteCfg.phpVersion = "8.3";
                siteCfg.rewriteTemplate = "thinkphp";
                cfg.rewriteTemplate = "thinkphp";
                try { siteCfg.save(store.siteDirOf(site)); }
                catch (Throwable ignored) { }
                AppState.appendLog(this,
                        "MPay 需要 PHP 8.3，已自动切换（原来不是 8.3）");
            }
            // PHP runtime (bundled php-cgi as libphp.so in nativeLibraryDir).
            File phpBin = V2Manager.phpBinary(this, siteCfg.phpVersion);
            if (phpBin != null && phpBin.isFile()) {
                cfg.phpBinary = phpBin;
                cfg.phpDataDir = site.dataDir;
                File ini = new File(store.siteDirOf(site), "php.ini");
                PhpCgiCore.Options phpOpt = PhpCgiCore.Options
                        .fromSiteConfig(siteCfg, AppState.phpDebug(this));
                byte[] tokenBytes = new byte[24];
                new java.security.SecureRandom().nextBytes(tokenBytes);
                StringBuilder tokenHex = new StringBuilder();
                for (byte b : tokenBytes) {
                    tokenHex.append(String.format("%02x", b));
                }
                phpOpt.poolToken = tokenHex.toString();
                cfg.phpToken = phpOpt.poolToken;
                com.phoneserver.app.core.PhpVersionCore.Version phpVer =
                        com.phoneserver.app.core.PhpVersionCore
                                .byId(siteCfg.phpVersion);
                if (phpVer.opcache != null) {
                    File opcacheLib = new File(phpBin.getParentFile(),
                            phpVer.opcache);
                    if (opcacheLib.isFile()) {
                        phpOpt.opcachePath = opcacheLib.getAbsolutePath();
                    }
                }
                V2Manager.applyMailAndDb(this, phpOpt);
                if (com.phoneserver.app.core.MpayCore
                        .looksLikeMpay(site.filesDir, site.name)) {
                    // v6.8.6: same critical-file repair as the
                    // MPay-tab path when MPay is the main site.
                    CapabilityRunner.repairMpaySite(this, site);
                    phpOpt.diagnosticSiteRoot =
                            site.filesDir.getAbsolutePath();
                    if (!com.phoneserver.app.core.MpayCore
                            .isInstalled(site.filesDir)) {
                        com.phoneserver.app.core.PhpDiagCore
                                .clearOpcacheFileCache(site.dataDir);
                    }
                }
                PhpCgiCore.writePhpIni(ini, site.filesDir, site.dataDir,
                        phpOpt);
                cfg.phpIni = ini;
                cfg.phpEnv = DbCore.parseEnv(
                        SecureStore.get(this, SecureStore.siteEnvKey(site.id)));
                // v6.8.2: same MPay-as-main-site guard as V2Manager.
                if (com.phoneserver.app.core.MpayCore
                        .looksLikeMpay(site.filesDir, site.name)) {
                    com.phoneserver.app.core.MpayCore
                            .healStaleInstallEnv(site.filesDir);
                    cfg.phpEnv = com.phoneserver.app.core.MpayCore
                            .envForPhp(cfg.phpEnv, site.filesDir);
                    cfg.installGateRoot = site.filesDir;
                    if (!com.phoneserver.app.core.MpayCore
                            .isInstalled(site.filesDir)) {
                        cfg.phpEnv.put("PHONE_SERVER_DIAG", "1");
                    }
                }
                cfg.phpFallback = "PHP".equals(site.type)
                        || new java.io.File(site.filesDir, "index.php").isFile();
                cfg.phpTimeoutMs = Math.max(5000,
                        siteCfg.phpTimeoutSec * 1000L + 5000);
                cfg.phpMaxBodyMb = Math.max(64, siteCfg.phpUploadMb * 2);
                if (siteCfg.phpPool) {
                    android.app.ActivityManager am =
                            (android.app.ActivityManager)
                                    getSystemService(Context.ACTIVITY_SERVICE);
                    long memClass = am != null ? am.getMemoryClass() : 0;
                    // v6.9.0 long-run shop profile: 2-3 PHP
                    // workers only; otherwise adaptive as before.
                    cfg.phpPoolSize = AppState.safeBoolean(this,
                            com.phoneserver.app.core.LongRunCore.PREF_MODE,
                            false)
                            ? com.phoneserver.app.core.LongRunCore
                                    .clampWorkers(AppState.safeInt(this,
                                            com.phoneserver.app.core
                                                    .LongRunCore.PREF_WORKERS,
                                            com.phoneserver.app.core
                                                    .LongRunCore.DEFAULT_WORKERS))
                            : PhpFastCgi.adaptivePoolSize(memClass,
                                    Runtime.getRuntime()
                                            .availableProcessors());
                }
                cronSite = site;
                cronCfg = siteCfg;
                cronPhpBin = phpBin;
                cronPhpIni = ini;
                cronEnv = cfg.phpEnv;
                cronToken = cfg.phpToken;
                AppState.appendLog(this, "PHP 运行时已就绪（PHP "
                        + siteCfg.phpVersion + "），PHP 页面可直接运行"
                        + (cfg.phpPoolSize > 0
                                ? "，常驻进程池 " + cfg.phpPoolSize + " 个进程"
                                : "，每请求启动模式"));
            } else if ("PHP".equals(site.type)) {
                AppState.appendLog(this,
                        "这台手机没有 PHP 运行组件（只支持 64 位 ARM），PHP 页面打不开");
            }
            if ("JAVA".equals(site.type)) {
                cfg.javaProxy = true;
                cfg.javaBackendPort = JavaManager::backendPort;
                cfg.javaStatusText = JavaManager::statusSentence;
                cfg.javaLandingHtml = JavaManager::landingHtml;
                JavaManager.startAsync(this, store, site);
                AppState.appendLog(this, "Java 网站启动中：自动构建、"
                        + "配数据库和缓存，准备好后网址就能打开。");
            }
            final Context appCtx = getApplicationContext();
            core = new HttpServerCore(cfg, line -> AppState.appendLog(appCtx, line));
            core.start();
            String extraErr = V2Manager.startExtraSites(this);
            if (extraErr != null) AppState.appendLog(this, extraErr);
            startCronIfConfigured();
            prewarmHomepage();
            runningSiteName = site.name;
            AppState.setWasRunning(this, true);
            acquireWakeLockIfNeeded();
            updateNotification();
            startAnomalyMonitor();
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : String.valueOf(e);
            if (msg.contains("EADDRINUSE") || msg.contains("Address already in use")) {
                msg = "端口 " + AppState.port(this) + " 已被占用。换一个端口（比如 8081）再启动。";
            } else if (msg.contains("EACCES") || msg.contains("Permission denied")) {
                msg = "端口 " + AppState.port(this) + " 不能用。1024 以下的端口需要系统权限，请用 8080 这样的端口。";
            } else {
                AppState.appendLog(this, "启动失败详情：" + e);
                msg = ErrorCore.plain("网站启动失败", e);
            }
            lastError = msg;
            AppState.appendLog(this, "启动失败：" + msg);
            Notify.system(this, "服务器异常停止", msg);
            core = null;
            runningSiteName = "";
            stopForeground(true);
            stopSelf(lastStartId);
        }
    }

    /**
     * v3.7.0 anomaly monitor: while the server runs, watch the
     * two silent-failure spots the user otherwise discovers
     * from a broken site - MariaDB dying under a running site,
     * and the tunnelmole free quota running out. Each alerts
     * once per incident (quota at most once an hour), lands in
     * history, and MariaDB gets one automatic restart attempt.
     * Channel-all-dead and backup-failure alerts live at their
     * own failure sites.
     */
    private void startAnomalyMonitor() {
        final int gen = ++monitorGen;
        mariaWasRunning = V2Manager.mariaRunning();
        mariaAlerted = false;
        Thread t = new Thread(() -> {
            while (gen == monitorGen && isRunning()) {
                try { Thread.sleep(60_000L); }
                catch (InterruptedException e) { return; }
                if (gen != monitorGen || !isRunning()) return;
                try {
                    checkMariaAnomaly();
                    checkQuotaAnomaly();
                    checkLongRunAnomaly();
                } catch (Throwable e) {
                    try {
                        AppState.appendLog(this,
                                "异常监控出错（已拦下）：" + e);
                    } catch (Throwable ignored) { }
                }
            }
        }, "anomaly-monitor");
        t.setDaemon(true);
        t.start();
    }

    private void checkMariaAnomaly() {
        boolean running = V2Manager.mariaRunning();
        if (running) {
            mariaWasRunning = true;
            mariaAlerted = false;
            return;
        }
        if (!mariaWasRunning || mariaAlerted
                || !V2Manager.mariaInitialized(this)) {
            return;
        }
        // Was running under this server session, now dead.
        mariaAlerted = true;
        mariaWasRunning = false;
        HistoryLog.record(this,
                com.phoneserver.app.core.HistoryCore.ANOMALY,
                "MariaDB 进程停了，正在自动重启");
        AppState.appendLog(this,
                "MariaDB 进程停了，正在自动重启…");
        String err = V2Manager.startMaria(this);
        if (err == null && V2Manager.mariaRunning()) {
            mariaWasRunning = true;
            mariaAlerted = false;
            HistoryLog.record(this,
                    com.phoneserver.app.core.HistoryCore.MARIA,
                    "MariaDB 已自动重启成功");
            Notify.system(this, "数据库已自动恢复",
                    "MariaDB 刚才停了，APP 已自动重启成功，"
                            + "网站可以继续用。");
        } else {
            HistoryLog.record(this,
                    com.phoneserver.app.core.HistoryCore.ANOMALY,
                    "MariaDB 自动重启失败");
            Notify.system(this, "数据库停了，自动重启没成功",
                    "MariaDB 进程停了且自动重启失败，用到数据库"
                            + "的页面会打不开。打开 APP 重启服务器"
                            + "再试，记录在监控→监控记录。");
        }
    }

    // v6.9.0: temperature + disk guard for long-run shops.
    // >=50C pauses the public tunnel (high load) instead of
    // hard-killing shop/DB; warn/disk alerts at most hourly.
    private void checkLongRunAnomaly() {
        try {
            android.content.Intent bat = registerReceiver(null,
                    new android.content.IntentFilter(
                            android.content.Intent.ACTION_BATTERY_CHANGED));
            int tenths = bat != null ? bat.getIntExtra(
                    android.os.BatteryManager.EXTRA_TEMPERATURE, -1) : -1;
            int level = com.phoneserver.app.core.LongRunCore
                    .tempLevel(tenths);
            long now = System.currentTimeMillis();
            if (level == 2 && tunnelState == TunnelState.ON) {
                tunnelDesired = false;
                AppState.setPublicAccess(this, false);
                stopTunnel("温度过高停高负载");
                AppState.appendLog(this, "温度过高（"
                        + com.phoneserver.app.core.LongRunCore
                                .tempText(tenths)
                        + "），已暂停外网通道降温；本地商城和数据库继续运行，"
                        + "凉下来后在 APP 里重新开启外网。");
                Notify.system(this, "手机温度过高，已暂停外网",
                        com.phoneserver.app.core.LongRunCore
                                .tempText(tenths)
                        + "，已暂停外网通道降温，本地商城未强杀。");
            } else if (level == 1) {
                long last = AppState.safeLong(this, "longrunTempWarnAt", 0);
                if (now - last >= 3600_000L) {
                    AppState.prefs(this).edit()
                            .putLong("longrunTempWarnAt", now).apply();
                    Notify.system(this, "手机温度偏高",
                            com.phoneserver.app.core.LongRunCore
                                    .tempText(tenths)
                                    + "，注意通风，充电时发热更明显。");
                }
            }
            android.os.StatFs fs = new android.os.StatFs(
                    getFilesDir().getAbsolutePath());
            long freeMb = fs.getAvailableBytes() / (1024 * 1024);
            if (com.phoneserver.app.core.LongRunCore
                    .diskLevel(freeMb) == 2) {
                long last = AppState.safeLong(this, "longrunDiskWarnAt", 0);
                if (now - last >= 3600_000L) {
                    AppState.prefs(this).edit()
                            .putLong("longrunDiskWarnAt", now).apply();
                    AppState.appendLog(this, "磁盘空间不足告警：剩余约 "
                            + freeMb + "MB，备份和上传可能失败。");
                    Notify.system(this, "手机空间不足",
                            "剩余约 " + freeMb
                            + "MB，备份和上传可能失败，请清理旧备份。");
                }
            }
            // Daily DB / weekly full backup tick (long-run mode).
            BackupManager.maybeDailySnapshot(this);
        } catch (Throwable ignored) { }
    }

    private void checkQuotaAnomaly() {
        long now = System.currentTimeMillis();
        int used = TunnelCore.tunnelmoleUsedInHour(
                AppState.tunnelmoleLedger(this), now);
        boolean blocked = AppState.tunnelmoleBlockedUntil(this)
                > now;
        if (!blocked && used < TunnelCore.TUNNELMOLE_WARN_AT) {
            return;
        }
        long last = AppState.safeLong(this,
                "quotaNotifyAt", 0);
        if (now - last < 60L * 60_000L) return;
        AppState.prefs(this).edit()
                .putLong("quotaNotifyAt", now).apply();
        String note = AppState.tunnelmoleQuotaNote(this);
        if (note.isEmpty()) return;
        HistoryLog.record(this,
                com.phoneserver.app.core.HistoryCore.ANOMALY,
                "免费通道额度将尽：" + note);
        Notify.channel(this, "免费外网额度快用完了",
                note + "。不要反复开关外网，开关恢复不了额度，"
                        + "APP 会自动用其他通道并在额度恢复后切回。",
                tunnelUrl.isEmpty() ? null : tunnelUrl);
    }

    private void stopServer() {
        monitorGen++;
        lastNotifBig = "";
        JavaManager.stop();
        stopCron();
        V2Manager.stopEngine(this);
        V2Manager.stopExtraSites(this); // MPay keeps its own state
        HttpServerCore c = core;
        if (c != null) {
            c.stop();
            core = null;
        }
        runningSiteName = "";
        releaseWakeLock();
        // v2.10.7: final engine-log read + persist visit counts.
        VisitStats.pollEngineLogs(this, true);
        VisitStats.flushNow(this);
    }

    // ---- Public tunnel (cloudflared Quick Tunnel) -------------------------

    // ---- Scheduled PHP script (cron) -----------------------------------
    // Runs only while the server (foreground service) is running, which
    // matches the service lifecycle: stopping the server stops the cron.

    private synchronized void startCronIfConfigured() {
        stopCron();
        // v4.1 stage 2: the scheduler always runs while the
        // server runs — site cron, capability-centre tasks,
        // health checks, resource warnings and metric samples
        // all ride this one 30s tick. Each is opt-in/throttled.
        cronLastRunMs = 0;
        cronExec = java.util.concurrent.Executors
                .newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "php-cron");
                    t.setDaemon(true);
                    return t;
                });
        cronExec.scheduleWithFixedDelay(this::runCronTick,
                20, 30, java.util.concurrent.TimeUnit.SECONDS);
        SiteConfig cfg = cronCfg;
        if (cfg != null
                && !CronCore.normalizeScript(cfg.cronScript).isEmpty()
                && CronCore.sanitizeIntervalMin(
                        cfg.cronIntervalMin) > 0) {
            AppState.appendLog(this, "定时任务已开启："
                    + CronCore.describe(cfg.cronScript,
                            cfg.cronIntervalMin));
        }
        MetricsStore.writeWidgetSnapshot(this);
    }

    private synchronized void stopCron() {
        if (cronExec != null) {
            cronExec.shutdownNow();
            cronExec = null;
        }
        MetricsStore.writeWidgetSnapshot(this);
    }

    private long lastResourceWarnMs = 0;

    private void runCronTick() {
        try {
            long now = System.currentTimeMillis();
            // Metric sample (1/min inside MetricsStore) + widget.
            MetricsStore.collect(this, false);
            // Auto health check + resource warnings (opt-in /
            // transition-only inside CapabilityRunner).
            CapabilityRunner.maybeHealthCheck(this);
            // v6.7.0 audit #16: AI ops patrol/backup run in the
            // background on this tick while the server is up,
            // honouring their configured intervals (0 = off).
            AiButler2Ui.maybeOpsCheck(this);
            // v6.7.1 audit #17: WebDAV auto upload of new
            // snapshots (opt-in inside CapabilityRunner).
            CapabilityRunner.maybeAutoWebDav(this);
            if (now - lastResourceWarnMs >= 5 * 60_000L) {
                lastResourceWarnMs = now;
                CapabilityRunner.maybeResourceWarn(this);
            }
            SiteConfig cfg = cronCfg;
            SiteStore.Site site = cronSite;
            if (cfg == null || site == null || cronPhpBin == null) {
                return;
            }
            if (CronCore.isDue(cronLastRunMs, cfg.cronIntervalMin,
                    now)
                    && !CronCore.normalizeScript(cfg.cronScript)
                            .isEmpty()) {
                cronLastRunMs = now;
                String line = runPhpScript(cfg.cronScript,
                        "定时任务");
                AppState.appendLog(this, line);
            }
            // Capability-centre tasks (multiple, named).
            java.util.List<com.phoneserver.app.core.CapabilityCore
                    .CronTask> tasks = CapabilityRunner.tasks(this);
            boolean changed = false;
            for (com.phoneserver.app.core.CapabilityCore.CronTask t
                    : tasks) {
                // v6.8.0 audit #20: a task runs only inside the
                // site it was bound to. Switching the current
                // site used to run its script in the wrong
                // site; unbound legacy tasks never run until
                // bound in the UI. Skipped tasks keep their
                // lastRun, so they are due when their site is
                // current again.
                if (!com.phoneserver.app.core.CapabilityCore
                        .taskDueForSite(t, now, site.id)) {
                    continue;
                }
                t.lastRunMs = now;
                t.lastResult = runPhpScript(t.script,
                        "定时任务「" + t.name + "」");
                AppState.appendLog(this, t.lastResult);
                changed = true;
            }
            if (changed) CapabilityRunner.saveTasks(this, tasks);
        } catch (Exception e) {
            AppState.appendLog(this, ErrorCore.plain("定时任务出错", e));
        }
    }

    /** Run one site PHP script via CGI; returns a log line. */
    private String runPhpScript(String scriptPath, String label) {
        SiteConfig cfg = cronCfg;
        SiteStore.Site site = cronSite;
        if (cfg == null || site == null || cronPhpBin == null) {
            return label + " " + scriptPath + " 跳过：PHP 没就绪";
        }
        File script = CronCore.resolveScript(site.filesDir,
                scriptPath);
        if (script == null) {
            return label + "脚本不存在：" + scriptPath
                    + "，已跳过本次";
        }
        java.util.Map<String, String> env =
                new java.util.LinkedHashMap<>();
        env.putAll(PhpCgiCore.sanitizeEnv(cronEnv));
        env.put("GATEWAY_INTERFACE", "CGI/1.1");
        env.put("SERVER_SOFTWARE", "PhoneServer/2.4.0");
        env.put("REQUEST_METHOD", "GET");
        env.put("REQUEST_URI", "/"
                + CronCore.normalizeScript(scriptPath));
        env.put("QUERY_STRING", "cron=1");
        env.put("SCRIPT_NAME", "/"
                + CronCore.normalizeScript(scriptPath));
        env.put("SCRIPT_FILENAME", script.getAbsolutePath());
        env.put("DOCUMENT_ROOT", site.filesDir.getAbsolutePath());
        env.put("SERVER_NAME", "localhost");
        env.put("SERVER_PORT", String.valueOf(AppState.port(this)));
        env.put("REMOTE_ADDR", "127.0.0.1");
        env.put("CONTENT_TYPE", "");
        env.put("CONTENT_LENGTH", "0");
        env.put("HOME", site.filesDir.getAbsolutePath());
        env.put("PHONE_SERVER_DATA_DIR",
                site.dataDir.getAbsolutePath());
        if (cronToken != null) {
            env.put("PHONE_SERVER_TOKEN", cronToken);
        }
        long t0 = System.currentTimeMillis();
        PhpCgiCore.Result r;
        try {
            r = PhpCgiCore.run(cronPhpBin, cronPhpIni,
                    env, new byte[0],
                    Math.max(10000, cfg.phpTimeoutSec * 1000L));
        } catch (Exception e) {
            return label + " " + scriptPath + " 运行出错（已拦下）";
        }
        long ms = System.currentTimeMillis() - t0;
        String out = new String(r.body,
                java.nio.charset.StandardCharsets.UTF_8).trim();
        if (out.length() > 200) out = out.substring(0, 200) + "…";
        return label + " " + scriptPath
                + (r.timedOut ? " 超时被停掉"
                        : " 已运行（状态 " + r.status + "，"
                                + ms + "ms）")
                + (out.isEmpty() ? ""
                        : " 输出：" + out.replace('\n', ' '));
    }

    private File phpBinary() {
        String dir = getApplicationInfo().nativeLibraryDir;
        return dir == null ? null : new File(dir, "libphp.so");
    }

    private File tunnelBinary() {
        String dir = getApplicationInfo().nativeLibraryDir;
        return dir == null ? null : new File(dir, "libcloudflared.so");
    }

    /**
     * Open public access. Custom-domain mode uses the Cloudflare named
     * tunnel only. Free mode tries several account-less providers in
     * strict tiers (localhost.run/Cloudflare/tunnelmole -> bore -> Serveo -> Pinggy last; no-screen first, speed never promotes a warning-page channel)
     * until one yields a URL: from mainland mobile networks any single
     * provider can be unreachable, which is exactly how v1.4 failed.
     * Runs on its own thread; generation checks make sure a superseded
     * attempt can never resurrect a tunnel the user closed.
     */
    private synchronized void startTunnel() { startTunnel(null); }

    /** startAfterId: when switching channels, try the next provider
     *  after this one first (wrapping), still falling back to all. */
    private synchronized void startTunnel(String startAfterId) {
        registerNetworkRetry();
        if (tunnelState == TunnelState.ON || tunnelState == TunnelState.CONNECTING) {
            updateNotification();
            return;
        }
        boolean custom = isCustomDomainMode(this);
        tunnelStopping = false;
        tunnelState = TunnelState.CONNECTING;
        tunnelUrl = "";
        tunnelError = "";
        tunnelProviderLabel = "";
        tunnelLimitNote = "";
        tunnelProviderId = "";
        tunnelLatencyMs = -1;
        tunnelLatencyAtMs = 0;
        tunnelHealth = -1;
        tunnelProbeFailures = 0;
        final int gen = ++tunnelGen;
        if (custom) {
            String domain = DomainCore.normalizeDomain(AppState.customDomain(this));
            String token = SecureStore.get(this, SecureStore.TUNNEL_TOKEN);
            String domainErr = DomainCore.validateDomain(domain);
            String tokenErr = DomainCore.validateToken(token);
            if (domainErr != null || tokenErr != null) {
                tunnelState = TunnelState.FAILED;
                tunnelError = domainErr != null ? domainErr : tokenErr;
                AppState.appendLog(this, "外网访问开启失败：" + tunnelError);
                updateNotification();
                return;
            }
            tunnelProgress = "正在用自有域名 " + domain + " 开启外网访问…";
            AppState.appendLog(this,
                    "正在开启外网访问（自有域名 " + domain + "，固定网址）…");
            updateNotification();
            Thread t = new Thread(() -> runCloudflareAttempt(gen, true, domain,
                    token, TUNNEL_CONNECT_TIMEOUT_MS), "tunnel-custom");
            t.setDaemon(true);
            t.start();
            return;
        }
        tunnelProgress = "正在开启外网访问，会依次尝试多个免费通道…";
        // v3.4.10: fixed domain configured -> warning channels off.
        AppState.appendLog(this, FreeDomainSync.configured(this)
                ? "正在开启外网访问（已配置固定域名，只用无提示页的"
                        + "localhost.run、Cloudflare、Cloudflare 备用、tunnelmole、bore，"
                        + "不用 Pinggy/Serveo；都连不上会自动重试，"
                        + "固定域名保持上次可用通道）…"
                : "正在开启外网访问（先试无提示页的 localhost.run、"
                        + "Cloudflare、Cloudflare 备用、tunnelmole、bore，都连不上才用有提示页的"
                        + "Serveo、Pinggy）…");
        updateNotification();
        Thread t = new Thread(() -> runFreeTunnelChain(gen, startAfterId), "tunnel-chain");
        t.setDaemon(true);
        t.start();
    }

    private boolean tunnelGenCurrent(int gen) {
        return gen == tunnelGen && tunnelDesired && !tunnelStopping;
    }

    private void runFreeTunnelChain(int gen, String startAfterId) {
        // v2.6.3 channel race: probe every provider endpoint in
        // parallel (TCP connect timing, IPv4 first), then attempt in
        // strict-tier order (v3.4.4: no-screen first regardless of
        // speed, Pinggy last only; latency sorts within a tier).
        // Sequential blind attempts wasted up to a minute
        // on dead channels before reaching the one that works.
        tunnelProgress = "正在给各条外网通道测速，先选无提示页的…";
        updateNotification();
        boolean noScreenOnly = FreeDomainSync.configured(this);
        java.util.Map<String, Long> latency = probeProviders(noScreenOnly);
        if (!tunnelGenCurrent(gen)) return;
        java.util.List<TunnelCore.Provider> providers = TunnelCore.raceOrder(
                latency, AppState.preferredTunnel(this), startAfterId,
                noScreenOnly);
        StringBuilder raceLog = new StringBuilder("外网通道测速：");
        for (TunnelCore.Provider pr : providers) {
            Long ms = latency.get(pr.id);
            raceLog.append(" ").append(pr.label).append("=")
                    .append(ms == null || ms < 0 ? "连不上" : ms + "毫秒");
        }
        AppState.appendLog(this, raceLog.toString());
        java.util.List<String> reasons = new java.util.ArrayList<>();
        // v6.4.2 two rounds: round 1 caps each attempt at 15s so a
        // hanging channel cannot stall the chain for half a minute;
        // if every channel fails, wait 15s and run round 2 with
        // full timeouts (transient blips / VPN settling recover
        // here instead of waiting out the backoff). tunnelmole's
        // quota gate still applies in both rounds.
        for (int round = 1; round <= 2; round++) {
        reasons.clear();
        if (round == 2) {
            tunnelProgress = "第一轮通道都没连上，15 秒后自动再试一轮…";
            AppState.appendLog(this, tunnelProgress);
            updateNotification();
            try { Thread.sleep(15000); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt(); return;
            }
            if (!tunnelGenCurrent(gen)) return;
            latency = probeProviders(noScreenOnly);
            providers = TunnelCore.raceOrder(latency,
                    AppState.preferredTunnel(this), startAfterId,
                    noScreenOnly);
        }
        for (int i = 0; i < providers.size(); i++) {
            if (!tunnelGenCurrent(gen)) return;
            TunnelCore.Provider provider = providers.get(i);
            tunnelProgress = (round == 2 ? "第二轮：" : "")
                    + TunnelCore.attemptProgress(i, providers.size(), provider);
            AppState.appendLog(this, tunnelProgress);
            updateNotification();
            String reason;
            try {
                reason = attemptProvider(gen, provider,
                        round == 1 ? 15000L : provider.timeoutMs);
            } catch (Exception e) {
                reason = TunnelCore.friendlySshError(
                        e.getMessage() != null ? e.getMessage() : String.valueOf(e))
                        + "（原始错误：" + e.getClass().getSimpleName()
                        + ": " + e.getMessage() + "）";
            }
            if (reason == null) return; // success; state already ON
            if (!tunnelGenCurrent(gen)) return;
            reasons.add(provider.label + "：" + reason);
            AppState.appendLog(this, provider.label + " 没连上：" + reason
                    + "，换下一个通道…");
        }
        } // round
        if (!tunnelGenCurrent(gen)) return;
        String summary = TunnelCore.failureSummary(reasons);
        scheduleTunnelRetry(gen, summary,
                noScreenOnly
                        ? "无提示页通道暂时都连不上，正在自动重试；"
                                + "固定域名保持上次可用通道，不会跳到"
                                + "有提示页的通道。本地服务器还在运行。"
                        : "所有免费通道都连不上。本地服务器还在运行，"
                                + "局域网/本机访问不受影响。");
    }

    /**
     * v2.10.8: every channel failed - do not park in FAILED
     * waiting for the user (their screenshot: failure notice sat
     * for 2 hours). Keep the tunnel desired, back off
     * 1/2/5/10 minutes and re-run the chain; a network change
     * retries immediately (see registerNetworkRetry). The
     * failure event notification fires once per outage; later
     * failures only refresh the ongoing notification + log.
     */
    private void scheduleTunnelRetry(int gen, String error,
                                     String shortReason) {
        final int attempt;
        final long delay;
        final boolean announce;
        synchronized (this) {
            if (!tunnelGenCurrent(gen) || !isRunning()) return;
            tunnelState = TunnelState.FAILED;
            tunnelUrl = "";
            tunnelProgress = "";
            tunnelError = error;
            // Desired stays true and publicAccess stays on, so a
            // service restart also resumes trying.
            tunnelRetryAttempt++;
            attempt = tunnelRetryAttempt;
            // v3.6.0: steady-state retries align to the
            // tunnelmole cooldown when only no-screen channels
            // are allowed, instead of waking, skipping it and
            // failing the same way. Custom-domain retries use
            // the plain ladder.
            long moleWait = 0;
            try {
                moleWait = TunnelCore.tunnelmoleLedgerWaitMs(
                        AppState.tunnelmoleLedger(this),
                        AppState.tunnelmoleBlockedUntil(this),
                        System.currentTimeMillis());
            } catch (Throwable ignored) { }
            delay = isCustomDomainMode(this)
                    ? TunnelCore.namedRetryDelayMs(attempt)
                    : TunnelCore.retryDelayAlignedMs(attempt, moleWait,
                            FreeDomainSync.configured(this));
            refreshQuotaNote();
            tunnelRetryNote = TunnelCore.retryNote(attempt, delay);
            announce = !tunnelFailureNotified;
            tunnelFailureNotified = true;
        }
        AppState.appendLog(this, "外网访问暂时连不上：" + shortReason
                + tunnelRetryNote);
        HistoryLog.record(this,
                com.phoneserver.app.core.HistoryCore.ANOMALY,
                "外网通道全灭：" + shortReason + tunnelRetryNote);
        if (announce) {
            Notify.channel(this, "外网暂时连不上，正在自动重试",
                    shortReason + tunnelRetryNote, null);
        }
        updateNotification();
        Thread t = new Thread(() -> {
            try { Thread.sleep(delay); }
            catch (InterruptedException ignored) { return; }
            retryTunnelNow(gen, "到自动重试时间了");
        }, "tunnel-retry");
        t.setDaemon(true);
        synchronized (this) { tunnelRetryThread = t; }
        t.start();
    }

    /** Fire a pending retry now (timer or network recovery). */
    private void retryTunnelNow(int gen, String why) {
        synchronized (this) {
            if (!tunnelGenCurrent(gen) || !isRunning()) return;
            if (tunnelState != TunnelState.FAILED
                    || tunnelRetryNote.isEmpty()) return;
            tunnelRetryNote = "";
            tunnelState = TunnelState.OFF;
            AppState.appendLog(this,
                    "外网自动重试（" + why + "），重新尝试各条通道…");
            startTunnel();
        }
    }

    /** Manual start/switch/off: forget backoff + announced state. */
    private void resetTunnelRetry() {
        Thread t;
        synchronized (this) {
            tunnelRetryAttempt = 0;
            tunnelRetryNote = "";
            tunnelFailureNotified = false;
            t = tunnelRetryThread;
            tunnelRetryThread = null;
        }
        if (t != null) t.interrupt();
    }

    /**
     * Network recovery (Wi-Fi/mobile/VPN toggle) retries a pending
     * failure immediately instead of waiting out the backoff.
     * Debounced: onAvailable fires per network, and the chain
     * itself is the expensive part.
     */
    private void registerNetworkRetry() {
        if (netCallback != null
                || Build.VERSION.SDK_INT < 24) return;
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager)
                            getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return;
            netCallback = new android.net.ConnectivityManager
                    .NetworkCallback() {
                @Override public void onAvailable(
                        android.net.Network network) {
                    long now = System.currentTimeMillis();
                    if (now - lastNetRetryAt < 15000) return;
                    if (!tunnelRetrying() || !tunnelDesired) return;
                    lastNetRetryAt = now;
                    Thread t = tunnelRetryThread;
                    if (t != null) t.interrupt();
                    // Small settle delay: the network that just
                    // appeared may not route yet.
                    Thread d = new Thread(() -> {
                        try { Thread.sleep(3000); }
                        catch (InterruptedException ignored) { }
                        retryTunnelNow(tunnelGen, "网络恢复了");
                    }, "tunnel-net-retry");
                    d.setDaemon(true);
                    d.start();
                }
            };
            cm.registerDefaultNetworkCallback(netCallback);
        } catch (Throwable ignored) {
            netCallback = null;
        }
    }

    private void unregisterNetworkRetry() {
        if (netCallback == null) return;
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager)
                            getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(netCallback);
        } catch (Throwable ignored) { }
        netCallback = null;
    }


    /** Parallel TCP-connect timing to each provider endpoint. */
    private java.util.Map<String, Long> probeProviders(
            boolean noScreenOnly) {
        java.util.Map<String, Long> out =
                new java.util.concurrent.ConcurrentHashMap<>();
        java.util.List<Thread> threads = new java.util.ArrayList<>();
        for (TunnelCore.Provider pr : noScreenOnly
                ? TunnelCore.noScreenProviders()
                : TunnelCore.freeProviders()) {
            Thread t = new Thread(() -> {
                long ms = probeTcp(TunnelCore.probeHost(pr.id),
                        TunnelCore.probePort(pr.id), 4000);
                out.put(pr.id, ms);
            }, "tunnel-probe-" + pr.id);
            t.setDaemon(true);
            threads.add(t);
            t.start();
        }
        long deadline = System.currentTimeMillis() + 5000;
        for (Thread t : threads) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) break;
            try { t.join(remain); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return out;
    }

    /** TCP connect time to host:port (IPv4 first), -1 if unreachable. */
    static long probeTcp(String host, int port, int timeoutMs) {
        if (host == null) return -1;
        try {
            java.net.InetAddress[] addrs =
                    java.net.InetAddress.getAllByName(host);
            java.util.List<java.net.InetAddress> ordered =
                    new java.util.ArrayList<>();
            for (java.net.InetAddress a : addrs) {
                if (a instanceof java.net.Inet4Address) ordered.add(a);
            }
            for (java.net.InetAddress a : addrs) {
                if (!(a instanceof java.net.Inet4Address)) ordered.add(a);
            }
            for (java.net.InetAddress a : ordered) {
                long t0 = System.currentTimeMillis();
                try (java.net.Socket sock = new java.net.Socket()) {
                    sock.setTcpNoDelay(true);
                    sock.connect(new java.net.InetSocketAddress(a, port),
                            timeoutMs);
                    return Math.max(1, System.currentTimeMillis() - t0);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return -1;
    }

    /**
     * v2.6.3 health loop: probe the public URL every 45s, keep the
     * latency rating fresh, auto-switch after 3 consecutive failures,
     * and renew before a free channel expires (Pinggy ~60min,
     * Serveo ~10min) so visitors are not cut off mid-visit; the log
     * and notification announce the new URL.
     */
    private void startHealthLoop(int gen) {
        Thread t = new Thread(() -> {
            int failures = 0;
            while (tunnelGenCurrent(gen)
                    && tunnelState == TunnelState.ON) {
                // v3.6.0 adaptive interval: soon after connect /
                // after a failure, relaxed when stable+fast.
                long age = tunnelConnectedAt > 0
                        ? System.currentTimeMillis() - tunnelConnectedAt
                        : -1;
                long interval = TunnelCore.healthIntervalMs(
                        failures, tunnelLatencyMs, age);
                try { Thread.sleep(interval); }
                catch (InterruptedException e) { return; }
                if (!tunnelGenCurrent(gen)
                        || tunnelState != TunnelState.ON) return;
                try {
                String id = tunnelProviderId;
                long renew = TunnelCore.renewAfterMs(id);
                if (renew > 0 && tunnelConnectedAt > 0
                        && System.currentTimeMillis() - tunnelConnectedAt
                                > renew) {
                    AppState.appendLog(this, "免费外网网址快到期了，"
                            + "正在提前换新网址（换好后记得重新发给别人）…");
                    Notify.channel(this, "外网网址即将到期",
                            "当前网址 " + tunnelUrl + " 快到期了，"
                                    + "正在提前换新网址，换好后会再通知你，"
                                    + "记得把新网址重新发给别人。",
                            tunnelUrl);
                    restartTunnelFromHealth(gen, null);
                    return;
                }
                long ms = probePublicUrl(tunnelUrl);
                if (ms >= 0) {
                    if (failures > 0) {
                        HistoryLog.record(this,
                                com.phoneserver.app.core
                                        .HistoryCore.PROBE,
                                "外网探活恢复（延迟约 " + ms
                                        + " 毫秒，之前连续失败 "
                                        + failures + " 次）");
                    }
                    failures = 0;
                    tunnelHealth = 1;
                    tunnelProbeFailures = 0;
                    tunnelLatencyMs = tunnelLatencyMs < 0 ? ms
                            : (tunnelLatencyMs * 2 + ms) / 3;
                    tunnelLatencyAtMs = System.currentTimeMillis();
                } else {
                    failures++;
                    tunnelHealth = 0;
                    tunnelProbeFailures = failures;
                    AppState.appendLog(this, "外网通道探活失败（第 "
                            + failures + " 次）");
                    HistoryLog.record(this,
                            com.phoneserver.app.core
                                    .HistoryCore.PROBE,
                            "外网探活失败（第 " + failures
                                    + " 次，通道 "
                                    + tunnelProviderLabel + "）");
                    if (TunnelCore.shouldAutoSwitch(failures)) {
                        AppState.appendLog(this,
                                "当前外网通道连续探活失败，自动换一条通道"
                                + "（网址会变，记得重新发给别人）…");
                        boolean custom = "custom".equals(id);
                        Notify.channel(this, "外网通道异常，正在自动恢复",
                                custom
                                        ? "自有域名连续探活失败，正在自动"
                                                + "重连域名隧道，网址不变。"
                                        : "当前通道（" + tunnelProviderLabel
                                                + "）连续探活失败，正在自动"
                                                + "换一条，网址会变，换好后"
                                                + "会再通知你。",
                                tunnelUrl);
                        restartTunnelFromHealth(gen, id);
                        return;
                    }
                }
                refreshQuotaNote();
                // Refresh uptime/latency/counts in the ongoing
                // notification (deduped inside).
                updateNotification();
                } catch (Throwable e) {
                    try {
                        AppState.appendLog(this, "外网探活出错"
                                + "（已拦下）：" + e);
                    } catch (Throwable ignored) { }
                }
            }
        }, "tunnel-health");
        t.setDaemon(true);
        t.start();
    }

    private void restartTunnelFromHealth(int gen, String excludeId) {
        synchronized (this) {
            if (!tunnelGenCurrent(gen)) return;
            tunnelDesired = true;
        }
        stopTunnel("自动换通道/到期续约");
        synchronized (this) {
            tunnelDesired = true;
            tunnelState = TunnelState.OFF;
            startTunnel(excludeId);
        }
    }

    /**
     * v3.5.0 identity probe: GET the fixed probe path on the
     * public URL; round-trip ms only when this app's own server
     * answered with the fixed marker (status 200 + marker).
     * Provider error pages, screening/warning pages and
     * redirects are dead, not alive - the old "any status counts"
     * probe kept dead tunnels (and a fixed domain pointing at
     * them) looking healthy. Pinggy's official no-screen header
     * is sent so a working Pinggy tunnel can still prove it
     * reaches the origin; without the marker it is dead.
     */
    static long probePublicUrl(String url) {
        String probe = TunnelCore.probeUrl(url,
                System.currentTimeMillis());
        if (probe == null) return -1;
        java.net.HttpURLConnection c = null;
        try {
            long t0 = System.currentTimeMillis();
            c = (java.net.HttpURLConnection)
                    new java.net.URL(probe).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "PhoneServer-Health/1.0");
            c.setRequestProperty("X-Pinggy-No-Screen", "1");
            c.setRequestProperty("Cache-Control", "no-cache");
            int code = c.getResponseCode();
            String header = c.getHeaderField(TunnelCore.PROBE_HEADER);
            String body = "";
            java.io.InputStream in = code >= 400
                    ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                try (java.io.InputStream s = in) {
                    java.io.ByteArrayOutputStream out =
                            new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = s.read(buf)) > 0
                            && out.size() < 65536) {
                        out.write(buf, 0, n);
                    }
                    body = new String(out.toByteArray(),
                            java.nio.charset.StandardCharsets.UTF_8);
                } catch (Exception ignored) { }
            }
            if (!TunnelCore.isProbeAlive(code, body, header)) {
                return -1;
            }
            return Math.max(1, System.currentTimeMillis() - t0);
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Warm the PHP pool / OPcache with one local homepage request so
        the first outside visitor does not pay the cold-start cost. */
    private void prewarmHomepage() {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(800);
                int port = AppState.port(this);
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(
                                "http://127.0.0.1:" + port + "/")
                                .openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent",
                        "PhoneServer-Prewarm/1.0");
                int code = c.getResponseCode();
                try (java.io.InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[8192];
                    while (in.read(buf) > 0) { }
                } catch (Exception ignored) { }
                c.disconnect();
                AppState.appendLog(this,
                        "首页已预热（状态 " + code + "），访客打开更快");
            } catch (Exception ignored) { }
        }, "prewarm");
        t.setDaemon(true);
        t.start();
    }

    /** Returns null on success, otherwise the plain-Chinese reason. */
    private String attemptProvider(int gen, TunnelCore.Provider provider,
                                   long timeoutCapMs) {
        long timeoutMs = Math.min(provider.timeoutMs, timeoutCapMs);
        int port = AppState.port(this);
        switch (provider.id) {
            case "pinggy":
                return attemptSsh(gen, provider, SshTunnel.pinggy(), port,
                        timeoutMs);
            case "localhostrun":
                return attemptSsh(gen, provider, SshTunnel.localhostRun(),
                        port, timeoutMs);
            case "serveo":
                return attemptSsh(gen, provider, SshTunnel.serveo(), port,
                        timeoutMs);
            case "cloudflare":
            case "cloudflare-quic": {
                File bin = tunnelBinary();
                if (bin == null || !bin.isFile()) {
                    return "这台手机没有 Cloudflare 通道组件（只支持 64 位 ARM）";
                }
                return runCloudflareAttempt(gen, false, "", "",
                        timeoutMs, provider.id);
            }
            case "tunnelmole": {
                // Free quota is 10 tunnels/hour; the retry chain
                // reruns far more often than that, so space attempts
                // out (TunnelCore gate) instead of burning the quota.
                long now = System.currentTimeMillis();
                // v3.6.0 rolling 1-hour ledger (cap + spacing +
                // server quota block), persisted across restarts.
                java.util.List<Long> ledger =
                        AppState.tunnelmoleLedger(this);
                long wait = TunnelCore.tunnelmoleLedgerWaitMs(ledger,
                        AppState.tunnelmoleBlockedUntil(this), now);
                refreshQuotaNote();
                if (wait > 0) {
                    String note = AppState.tunnelmoleQuotaNote(this);
                    return note.isEmpty()
                            ? TunnelCore.tunnelmoleCooldownNote(wait)
                            : note;
                }
                AppState.setTunnelmoleLedger(this,
                        TunnelCore.ledgerRecord(ledger, now));
                AppState.setTunnelmoleLastAttemptAt(this, now);
                refreshQuotaNote();
                String quotaWarn = AppState.tunnelmoleQuotaNote(this);
                if (!quotaWarn.isEmpty()) {
                    AppState.appendLog(this, quotaWarn);
                }
                TunnelmoleTunnel mole = new TunnelmoleTunnel(port,
                        new TunnelmoleTunnel.Listener() {
                            public void onClosed(String reason) {
                                onTunnelClosed(gen, reason);
                            }
                            public void onLog(String line) {
                                AppState.appendLog(ServerService.this, line);
                            }
                        });
                synchronized (this) { tunnelmoleTunnel = mole; }
                try {
                    mole.connect(timeoutMs);
                } catch (Exception e) {
                    synchronized (this) {
                        if (tunnelmoleTunnel == mole) tunnelmoleTunnel = null;
                    }
                    if (mole.quotaExceeded()) {
                        // Server says quota spent: block ~1 hour
                        // in the ledger, warn visibly.
                        AppState.setTunnelmoleBlockedUntil(this,
                                System.currentTimeMillis()
                                        + 60L * 60 * 1000);
                        refreshQuotaNote();
                        AppState.appendLog(this,
                                AppState.tunnelmoleQuotaNote(this));
                    }
                    mole.close();
                    String msg = e.getMessage();
                    return (msg != null && msg.contains("tunnelmole")
                            ? msg : TunnelCore.friendlySshError(msg))
                            + "（原始错误：" + e.getClass().getSimpleName()
                            + ": " + msg + "）";
                }
                if (!tunnelGenCurrent(gen)) { mole.close(); return "已取消"; }
                onTunnelOn(gen, provider, mole.url());
                return null;
            }
            case "bore": {
                BoreTunnel bore = new BoreTunnel(port,
                        reason -> onTunnelClosed(gen, reason));
                synchronized (this) { boreTunnel = bore; }
                try {
                    bore.connect(timeoutMs);
                } catch (Exception e) {
                    synchronized (this) { if (boreTunnel == bore) boreTunnel = null; }
                    return TunnelCore.friendlySshError(e.getMessage())
                            + "（原始错误：" + e.getClass().getSimpleName()
                            + ": " + e.getMessage() + "）";
                }
                if (!tunnelGenCurrent(gen)) { bore.close(); return "已取消"; }
                onTunnelOn(gen, provider, bore.url());
                return null;
            }
            default:
                return "未知通道";
        }
    }

    private String attemptSsh(int gen, TunnelCore.Provider provider,
                              SshTunnel.Spec spec, int port,
                              long timeoutMs) {
        SshTunnel ssh = new SshTunnel(spec, port, new SshTunnel.Listener() {
            public void onLine(String line) {
                String clean = line.length() > 200
                        ? line.substring(0, 200) : line;
                AppState.appendLog(ServerService.this,
                        provider.label + "：" + clean);
            }
            public void onUrl(String url) {
                if (tunnelGenCurrent(gen) && tunnelState == TunnelState.ON) {
                    String prev = tunnelUrl;
                    tunnelUrl = url;
                    AppState.appendLog(ServerService.this,
                            "外网网址已更新：" + url);
                    if (!url.equals(prev)) {
                        lastAnnouncedUrl = url;
                        Notify.channel(ServerService.this,
                                "外网网址已更新",
                                "新网址：" + url
                                        + "。旧网址已失效，记得重新发给别人。",
                                url);
                    }
                    updateNotification();
                    FreeDomainSync.maybeSync(ServerService.this, url);
                }
            }
            public void onClosed(String reason) {
                onTunnelClosed(gen, reason);
            }
        });
        synchronized (this) { sshTunnel = ssh; }
        try {
            ssh.connect(timeoutMs);
        } catch (Exception e) {
            synchronized (this) { if (sshTunnel == ssh) sshTunnel = null; }
            ssh.close();
            return TunnelCore.friendlySshError(e.getMessage())
                    + "（原始错误：" + e.getClass().getSimpleName()
                    + ": " + e.getMessage() + "）";
        }
        if (!tunnelGenCurrent(gen)) { ssh.close(); return "已取消"; }
        onTunnelOn(gen, provider, ssh.url());
        return null;
    }

    private void onTunnelOn(int gen, TunnelCore.Provider provider, String url) {
        final boolean recovered;
        synchronized (this) {
            if (!tunnelGenCurrent(gen)) return;
            recovered = tunnelRetryAttempt > 0;
            tunnelRetryAttempt = 0;
            tunnelRetryNote = "";
            tunnelFailureNotified = false;
            tunnelState = TunnelState.ON;
            tunnelUrl = url;
            tunnelProviderLabel = provider.label;
            tunnelProviderId = provider.id;
            tunnelLimitNote = provider.limitNote;
            tunnelProgress = "";
            tunnelConnectedAt = System.currentTimeMillis();
        }
        AppState.appendLog(this, "外网访问已开启（" + provider.label + "）："
                + url + "（任何网络都能打开）。" + provider.limitNote + "。");
        HistoryLog.record(this,
                com.phoneserver.app.core.HistoryCore.CHANNEL,
                "外网通道已连上（" + provider.label + "）" + url
                        + (recovered ? "，故障后自动恢复" : ""));
        AppState.setPreferredTunnel(this, provider.id);
        FreeDomainSync.maybeSync(this, url);
        if (recovered) {
            // v2.10.8: came back from an outage the user was told
            // about - always announce, even if this is the first
            // URL of the session (announceTunnelUrl stays silent
            // then, which would leave the failure notice hanging).
            lastAnnouncedUrl = url;
            Notify.channel(this, "外网已自动恢复",
                    "自动重试成功（" + provider.label + "），新网址："
                            + url + "。记得把新网址发给别人。",
                    url);
        } else {
            announceTunnelUrl(url, provider.label);
        }
        updateNotification();
        // First latency reading right away, then the health loop.
        Thread probe = new Thread(() -> {
            long ms = probePublicUrl(url);
            if (tunnelGenCurrent(gen)) {
                tunnelHealth = ms >= 0 ? 1 : 0;
                tunnelProbeFailures = ms >= 0 ? 0 : 1;
            }
            if (ms >= 0 && tunnelGenCurrent(gen)) {
                tunnelLatencyMs = ms;
                tunnelLatencyAtMs = System.currentTimeMillis();
                AppState.appendLog(this, "外网延迟约 " + ms + " 毫秒（"
                        + TunnelCore.ratingFor(ms) + "）");
                updateNotification();
            } else if (tunnelGenCurrent(gen)) {
                AppState.appendLog(this,
                        "外网探活没验到本机网站的标记（通道可能还没通、"
                        + "或被提示页/错误页挡住），会继续探活，"
                        + "连续失败自动换通道");
            }
        }, "tunnel-first-probe");
        probe.setDaemon(true);
        probe.start();
        startHealthLoop(gen);
    }

    /**
     * The active tunnel dropped (expiry, network change, provider cut).
     * Re-run the whole chain for a fresh URL, with a restart budget so
     * rapid flapping ends in a clear failure instead of looping forever.
     */
    private void onTunnelClosed(int gen, String reason) {
        synchronized (this) {
            if (!tunnelGenCurrent(gen)) return;
            if (tunnelState != TunnelState.ON) return;
            if (tunnelConnectedAt > 0
                    && System.currentTimeMillis() - tunnelConnectedAt > 60000) {
                tunnelRestarts = 0;
            }
            tunnelConnectedAt = 0;
            sshTunnel = null;
            boreTunnel = null;
            if (tunnelmoleTunnel != null
                    && tunnelmoleTunnel.quotaExceeded()) {
                AppState.setTunnelmoleBlockedUntil(this,
                        System.currentTimeMillis() + 60L * 60 * 1000);
                refreshQuotaNote();
            }
            tunnelmoleTunnel = null;
            tunnelProcess = null;
            if (tunnelRestarts >= MAX_TUNNEL_RESTARTS || !isRunning()) {
                if (!isRunning()) {
                    tunnelDesired = false;
                    tunnelState = TunnelState.FAILED;
                    tunnelUrl = "";
                    tunnelProgress = "";
                    tunnelError = reason + "。本地服务器没在运行，"
                            + "外网先停了。";
                    AppState.setPublicAccess(this, false);
                    updateNotification();
                    return;
                }
                // v2.10.8: rapid-flap budget spent - fall into the
                // slow backoff retry instead of giving up for good.
                tunnelRestarts = 0;
                tunnelState = TunnelState.FAILED;
                tunnelUrl = "";
                String err = reason + "。已快速重试多次还是断开，"
                        + "改成每隔几分钟自动重试，网络恢复立刻重试。"
                        + "本地服务器不受影响。";
                // scheduleTunnelRetry needs FAILED state set by it;
                // run outside this synchronized block via thread to
                // keep lock ordering simple.
                Thread rt = new Thread(() ->
                        scheduleTunnelRetry(gen, err,
                                "外网通道断开，多次重连没成功。"),
                        "tunnel-retry-schedule");
                rt.setDaemon(true);
                rt.start();
                return;
            }
            tunnelRestarts++;
            tunnelState = TunnelState.CONNECTING;
            tunnelUrl = "";
            tunnelProgress = "外网通道断开了，正在自动重新连接（第 "
                    + tunnelRestarts + "/" + MAX_TUNNEL_RESTARTS
                    + " 次），网址可能会变…";
            AppState.appendLog(this, reason + "。正在自动重新连接外网（第 "
                    + tunnelRestarts + "/" + MAX_TUNNEL_RESTARTS + " 次）…");
            updateNotification();
        }
        Thread t = new Thread(() -> {
            try { Thread.sleep(3000L * Math.max(1, tunnelRestarts)); }
            catch (InterruptedException ignored) { return; }
            synchronized (ServerService.this) {
                if (!tunnelGenCurrent(gen)) return;
                tunnelState = TunnelState.OFF;
                startTunnel();
            }
        }, "tunnel-reconnect");
        t.setDaemon(true);
        t.start();
    }

    /**
     * One cloudflared attempt (quick tunnel or named custom-domain).
     * Returns null on success (reader thread keeps watching), otherwise
     * the plain-Chinese failure reason. For custom mode a failure is
     * terminal and reported directly.
     */
    private String runCloudflareAttempt(int gen, boolean customMode,
                                        String customDomain, String token,
                                        long timeoutMs) {
        return runCloudflareAttempt(gen, customMode, customDomain,
                token, timeoutMs, "cloudflare");
    }

    private String runCloudflareAttempt(int gen, boolean customMode,
                                        String customDomain, String token,
                                        long timeoutMs,
                                        String providerId) {
        File bin = tunnelBinary();
        if (bin == null || !bin.isFile()) {
            String reason = "这台手机里没有外网通道组件（目前只支持 64 位 ARM 手机）";
            if (customMode) failCustomTunnel(gen, reason);
            return reason;
        }
        Process proc;
        try {
            ProcessBuilder pb = new ProcessBuilder(customMode
                    ? TunnelCore.buildNamedCommand(bin.getAbsolutePath())
                    : "cloudflare-quic".equals(providerId)
                    ? TunnelCore.buildCommandQuic(bin.getAbsolutePath(),
                            AppState.port(this))
                    : TunnelCore.buildCommand(bin.getAbsolutePath(),
                            AppState.port(this)));
            if (customMode) {
                // Token via environment only: never argv, never logs.
                pb.environment().put("TUNNEL_TOKEN", token);
            }
            pb.redirectErrorStream(true);
            pb.environment().put("HOME", getFilesDir().getAbsolutePath());
            pb.environment().put("TMPDIR", getCacheDir().getAbsolutePath());
            // A stray proxy env must not hijack the tunnel dial.
            pb.environment().remove("http_proxy");
            pb.environment().remove("https_proxy");
            pb.environment().remove("HTTP_PROXY");
            pb.environment().remove("HTTPS_PROXY");
            pb.environment().remove("all_proxy");
            pb.environment().remove("ALL_PROXY");
            proc = pb.start();
        } catch (Exception e) {
            String reason = ErrorCore.plain("Cloudflare 通道组件启动失败", e);
            if (customMode) failCustomTunnel(gen, reason);
            return reason;
        }
        synchronized (this) { tunnelProcess = proc; }
        Deque<String> lastLines = new ArrayDeque<>();
        String[] friendly = {null};
        boolean[] gotUrl = {false};
        String[] cfUrl = {null};
        boolean[] cfConnected = {false};
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (lastLines.size() >= 12) lastLines.pollFirst();
                    lastLines.addLast(line);
                    String url = customMode ? null
                            : TunnelCore.parsePublicUrl(line);
                    if (url != null) cfUrl[0] = url;
                    if (TunnelCore.isConnectedLine(line)) cfConnected[0] = true;
                    // URL alone is NOT success: cloudflared prints it
                    // before the edge connection (port 7844) is up, and
                    // a blocked 7844 yields a URL that serves 530.
                    if (!customMode && cfUrl[0] != null && cfConnected[0]
                            && !gotUrl[0] && tunnelGenCurrent(gen)) {
                        gotUrl[0] = true;
                        TunnelCore.Provider cf = null;
                        for (TunnelCore.Provider pr : TunnelCore.freeProviders()) {
                            if (pr.id.equals(providerId)) cf = pr;
                        }
                        onTunnelOn(gen, cf, cfUrl[0]);
                    }
                    if (customMode && TunnelCore.isConnectedLine(line)
                            && tunnelGenCurrent(gen)) {
                        gotUrl[0] = true;
                        boolean recovered;
                        synchronized (ServerService.this) {
                            recovered = tunnelRetryAttempt > 0;
                            tunnelRetryAttempt = 0;
                            tunnelRetryNote = "";
                            tunnelFailureNotified = false;
                            tunnelState = TunnelState.ON;
                            tunnelUrl = DomainCore.httpsUrl(customDomain);
                            tunnelProviderLabel = "自有域名";
                            tunnelProviderId = "custom";
                            tunnelLimitNote = "固定网址，重启不变；"
                                    + "访客打开直接进网站，没有提示页";
                            tunnelProgress = "";
                            tunnelConnectedAt = System.currentTimeMillis();
                        }
                        AppState.appendLog(ServerService.this,
                                "外网访问已开启（自有域名，固定网址）："
                                + tunnelUrl);
                        if (recovered) {
                            lastAnnouncedUrl = tunnelUrl;
                            Notify.channel(ServerService.this,
                                    "外网已自动恢复",
                                    "自有域名隧道已重连：" + tunnelUrl,
                                    tunnelUrl);
                        } else {
                            announceTunnelUrl(tunnelUrl, "自有域名");
                        }
                        updateNotification();
                        // v3.6.0: named tunnel gets the same
                        // identity health loop as free channels
                        // (it had none: a dead named tunnel looked
                        // ON forever). Failures restart the named
                        // tunnel, address unchanged.
                        Thread probe = new Thread(() -> {
                            long ms = probePublicUrl(tunnelUrl);
                            if (tunnelGenCurrent(gen)) {
                                tunnelHealth = ms >= 0 ? 1 : 0;
                                tunnelProbeFailures = ms >= 0 ? 0 : 1;
                                if (ms >= 0) tunnelLatencyMs = ms;
                                updateNotification();
                            }
                        }, "tunnel-custom-first-probe");
                        probe.setDaemon(true);
                        probe.start();
                        startHealthLoop(gen);
                    }
                    String fe = TunnelCore.friendlyError(line);
                    if (fe != null) friendly[0] = fe;
                }
            } catch (Exception ignored) { }
            int code = -1;
            try { code = proc.waitFor(); } catch (Exception ignored) { }
            synchronized (ServerService.this) {
                if (tunnelProcess == proc) tunnelProcess = null;
            }
            if (gotUrl[0]) {
                onTunnelClosed(gen, "Cloudflare 通道已断开（代码 " + code + "）");
            }
        }, "cloudflare-reader");
        reader.setDaemon(true);
        reader.start();
        tunnelReader = reader;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (gotUrl[0]) return null;
            if (!tunnelGenCurrent(gen)) {
                killProcess(proc);
                return "已取消";
            }
            if (!proc.isAlive()) break;
            try { Thread.sleep(250); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (gotUrl[0]) return null;
        boolean timedOut = proc.isAlive();
        killProcess(proc);
        String reason = friendly[0] != null ? friendly[0]
                : cfUrl[0] != null && !cfConnected[0]
                ? "拿到了网址但连不上 Cloudflare 边缘节点（7844 端口可能被当前网络/VPN 拦截），网址会打不开"
                : timedOut
                ? "连接 Cloudflare 超时（等了 " + (timeoutMs / 1000)
                        + " 秒没拿到网址），当前网络可能连不上 Cloudflare"
                : "Cloudflare 通道意外退出";
        for (String l : lastLines) {
            AppState.appendLog(this, "Cloudflare 通道日志："
                    + DomainCore.redact(l, token));
        }
        if (customMode) failCustomTunnel(gen, reason);
        return reason;
    }

    private void failCustomTunnel(int gen, String reason) {
        // v3.6.0: transient named-tunnel failures retry with
        // backoff (1/2/5/10 min, network change retries now)
        // instead of parking FAILED until the user notices.
        // Config errors (bad token/domain, no component) stay
        // terminal: retrying cannot fix them.
        if (TunnelCore.namedRetryable(reason) && isRunning()) {
            synchronized (this) {
                if (!tunnelGenCurrent(gen)) return;
                tunnelState = TunnelState.FAILED;
            }
            scheduleTunnelRetry(gen,
                    "自有域名隧道暂时连不上：" + reason,
                    "自有域名隧道暂时连不上，正在自动重试，"
                            + "网址不变。本地服务器还在运行。");
            return;
        }
        synchronized (this) {
            if (!tunnelGenCurrent(gen)) return;
            tunnelDesired = false;
            tunnelState = TunnelState.FAILED;
            tunnelUrl = "";
            tunnelProgress = "";
            tunnelError = reason + "。本地服务器不受影响。";
            AppState.setPublicAccess(this, false);
        }
        AppState.appendLog(this, "外网访问开启失败：" + reason);
        Notify.channel(this, "外网访问开启失败",
                reason + "。本地服务器不受影响。", null);
        updateNotification();
    }

    private static void killProcess(Process p) {
        if (p == null) return;
        try {
            p.destroy();
            Thread killer = new Thread(() -> {
                try {
                    if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                        p.destroyForcibly();
                    }
                } catch (Exception ignored) { }
            }, "tunnel-killer");
            killer.setDaemon(true);
            killer.start();
        } catch (Exception ignored) { }
    }

    private synchronized void stopTunnel(String reason) {
        tunnelGen++;
        tunnelRetryNote = "";
        Thread rt = tunnelRetryThread;
        tunnelRetryThread = null;
        if (rt != null) rt.interrupt();
        tunnelStopping = true;
        Process p = tunnelProcess;
        tunnelProcess = null;
        SshTunnel ssh = sshTunnel;
        sshTunnel = null;
        BoreTunnel bore = boreTunnel;
        boreTunnel = null;
        TunnelmoleTunnel mole = tunnelmoleTunnel;
        tunnelmoleTunnel = null;
        boolean wasActive = tunnelState == TunnelState.ON
                || tunnelState == TunnelState.CONNECTING;
        tunnelState = TunnelState.OFF;
        tunnelUrl = "";
        tunnelProgress = "";
        tunnelProviderLabel = "";
        tunnelLimitNote = "";
        tunnelProviderId = "";
        tunnelLatencyMs = -1;
        tunnelLatencyAtMs = 0;
        tunnelHealth = -1;
        tunnelProbeFailures = 0;
        tunnelRestarts = 0;
        killProcess(p);
        if (ssh != null) ssh.close();
        if (bore != null) bore.close();
        if (mole != null) mole.close();
        if (wasActive) AppState.appendLog(this, "外网访问已关闭（" + reason + "）");
    }

    @Override
    public void onDestroy() {
        tunnelDesired = false;
        unregisterNetworkRetry();
        try { stopTunnel("服务停止"); } catch (Throwable ignored) { }
        try { stopServer(); } catch (Throwable ignored) { }
        try { worker.shutdownNow(); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    // ---- Wake lock / notification ------------------------------------------

    private void acquireWakeLockIfNeeded() {
        releaseWakeLock();
        if (!AppState.keepAwake(this)) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                        "PhoneServer:server");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
                AppState.appendLog(this, "已开启保持唤醒（会更耗电）");
            }
        } catch (Exception ignored) { }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) { }
        wakeLock = null;
    }

    private void createChannel() {
        Notify.ensureChannels(this);
    }

    /**
     * v2.6.4: a new public URL after a previous one means an
     * automatic switch / renewal / reconnect - tell the user, the
     * old URL they shared is dead. The very first URL of a session
     * stays silent (the user just tapped 开启外网访问, or it is the
     * fixed custom domain).
     */
    private void announceTunnelUrl(String url, String providerLabel) {
        String prev = lastAnnouncedUrl;
        lastAnnouncedUrl = url;
        if (prev == null || prev.isEmpty() || prev.equals(url)) return;
        Notify.channel(this, "外网网址已更新",
                "已自动切换到「" + providerLabel + "」，新网址：" + url
                        + "。旧网址已失效，记得重新发给别人。",
                url);
    }

    /** Clean local URL (no parenthetical notes) for copy/open. */
    private String localUrl() {
        int port = AppState.port(this);
        if (AppState.localhostOnly(this)) {
            return "http://127.0.0.1:" + port + "/";
        }
        com.phoneserver.app.core.NetCore.LanPick pick = AppState.lanPick();
        if (pick != null && !pick.vpnOnly) {
            return "http://" + pick.ip + ":" + port + "/";
        }
        return "http://127.0.0.1:" + port + "/";
    }

    private String addressText() {
        if (AppState.localhostOnly(this)) return localUrl();
        com.phoneserver.app.core.NetCore.LanPick pick = AppState.lanPick();
        if (pick != null && !pick.vpnOnly) return localUrl();
        return localUrl() + (pick != null
                ? "（只有 VPN 地址，局域网设备打不开）"
                : "（未检测到局域网 IP）");
    }

    /** URL the 复制网址 / 打开网站 buttons act on. */
    private String bestUrl() {
        return tunnelState == TunnelState.ON && !tunnelUrl.isEmpty()
                ? tunnelUrl : localUrl();
    }

    private static String formatUptime(long ms) {
        long min = ms / 60000;
        if (min < 1) return "不到 1 分钟";
        if (min < 60) return min + " 分钟";
        long h = min / 60;
        if (h < 24) return h + " 小时 " + (min % 60) + " 分钟";
        return (h / 24) + " 天 " + (h % 24) + " 小时";
    }

    private String healthText() {
        if (tunnelState != TunnelState.ON) return null;
        if (tunnelHealth > 0) {
            return "探活正常" + (tunnelLatencyMs >= 0
                    ? "（延迟约 " + tunnelLatencyMs + " 毫秒，"
                            + TunnelCore.ratingFor(tunnelLatencyMs) + "）"
                    : "");
        }
        if (tunnelHealth == 0) {
            return "探活失败 " + Math.max(1, tunnelProbeFailures)
                    + " 次，连续失败会自动换通道";
        }
        return "正在探活…";
    }

    /** One-line summary shown collapsed. */
    private String notificationSummary() {
        String site = runningSiteName.isEmpty()
                ? "站点" : runningSiteName;
        switch (tunnelState) {
            case ON:
                return site + " · 外网 " + tunnelUrl;
            case CONNECTING:
                return site + " · " + (tunnelProgress.isEmpty()
                        ? "外网连接中…" : tunnelProgress);
            case FAILED:
                return tunnelRetryNote.isEmpty()
                        ? site + " · 外网开启失败，打开 APP 看原因"
                        : site + " · " + tunnelRetryNote;
            default:
                return site + " · " + addressText();
        }
    }

    /** Multi-line BigText shown when the notification is expanded. */
    private String notificationText() {
        StringBuilder sb = new StringBuilder();
        sb.append("站点：").append(runningSiteName.isEmpty()
                ? "（未命名）" : runningSiteName);
        switch (tunnelState) {
            case ON:
                sb.append("\n外网：").append(tunnelUrl);
                sb.append("\n通道：").append(tunnelProviderLabel);
                String health = healthText();
                if (health != null) sb.append(" · ").append(health);
                break;
            case CONNECTING:
                sb.append("\n外网：").append(tunnelProgress.isEmpty()
                        ? "连接中…" : tunnelProgress);
                break;
            case FAILED:
                sb.append("\n外网：").append(tunnelRetryNote.isEmpty()
                        ? "开启失败，打开 APP 看原因" : tunnelRetryNote);
                break;
            default:
                sb.append("\n外网：未开启（打开 APP 可开启，"
                        + "任何网络都能访问）");
                break;
        }
        sb.append("\n本机：").append(addressText());
        // v2.10.7: persistent 今日访问 / 总访问 (page visits, static
        // assets and our own probes excluded; see VisitStatsCore).
        sb.append("\n运行 ").append(formatUptime(uptimeMs()))
                .append(" · 今日外部访问 ")
                .append(VisitStats.todayExternal(this))
                .append(" 次 · 总共 ")
                .append(VisitStats.totalExternal(this))
                .append(" 次");
        return sb.toString();
    }

    private Notification buildNotification(String text) {
        return buildNotification(text, text);
    }

    private Notification buildNotification(String summary, String big) {
        Intent stop = new Intent(this, ServerService.class)
                .setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        String url = bestUrl();
        Notification.Builder b = Notify.builder(this,
                Notify.CHANNEL_SERVER)
                .setContentTitle(com.phoneserver.app.core.I18nCore.t(tunnelState == TunnelState.ON
                        ? "VEYR 运行中 · 外网已开启"
                        : "VEYR 运行中"))
                .setContentText(com.phoneserver.app.core.I18nCore.t(summary))
                .setStyle(new Notification.BigTextStyle()
                        .bigText(big)
                        .setSummaryText(runningSiteName))
                .setContentIntent(Notify.openAppIntent(this, 0))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notify.action(this, "复制网址",
                        NotifyActionReceiver.copyIntent(this, url,
                                NOTIF_ID)))
                .addAction(Notify.action(this, "打开网站",
                        NotifyActionReceiver.openIntent(this, url,
                                NOTIF_ID)))
                .addAction(Notify.action(this, "停止", stopPi));
        return b.build();
    }

    private volatile String lastNotifBig = "";

    private void updateNotification() {
        // Notification refresh runs on tunnel/health threads; a
        // failure here must never kill the server process.
        try {
        if (!isRunning()) return;
        String big = notificationText();
        // Content-deduped: callers fire often, the shade only needs
        // an update when something visible actually changed. Uptime
        // / counts move at most once a minute / per request batch.
        if (big.equals(lastNotifBig)) return;
        lastNotifBig = big;
        NotificationManager nm = getSystemService(
                NotificationManager.class);
        if (nm != null) {
            nm.notify(NOTIF_ID,
                    buildNotification(notificationSummary(), big));
        }
        } catch (Throwable ignored) { }
    }
}
