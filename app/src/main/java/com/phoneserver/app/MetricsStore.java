package com.phoneserver.app;

import android.app.ActivityManager;
import android.content.Context;
import android.net.TrafficStats;
import android.os.Process;
import android.os.StatFs;

import com.phoneserver.app.core.MonitorCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.util.List;

/**
 * v4.1 stage 2: real metric collection + persistence.
 *
 * One sample per minute at most (callers throttle; collect()
 * itself refuses more often). Unknown readings stay -1 and are
 * shown as 暂不可用 — never estimated. Samples persist in
 * prefs via MonitorCore encode/decode, pruned to 30 days.
 * Also writes the widget snapshot (server/site state).
 */
public final class MetricsStore {

    private MetricsStore() { }

    static final String PREF_SAMPLES = "monitor_samples_v41";
    private static long lastCollectMs = 0;
    private static long lastCpuMs = -1;
    private static long lastCpuAtMs = 0;

    public static List<MonitorCore.Sample> samples(Context ctx) {
        return MonitorCore.prune(MonitorCore.decode(
                AppState.safeString(ctx, PREF_SAMPLES, "")),
                System.currentTimeMillis());
    }

    /** Collect one sample if a minute has passed. Returns the
        current reading either way (for live display). */
    public static synchronized MonitorCore.Sample collect(
            Context ctx, boolean force) {
        MonitorCore.Sample s = readNow(ctx);
        long now = System.currentTimeMillis();
        if (!force && now - lastCollectMs < 55_000L) return s;
        lastCollectMs = now;
        try {
            List<MonitorCore.Sample> all = samples(ctx);
            all.add(s);
            all = MonitorCore.prune(all, now);
            AppState.prefs(ctx).edit().putString(PREF_SAMPLES,
                    MonitorCore.encode(all)).apply();
        } catch (Throwable ignored) {
            // Sampling must never break serving or the UI.
        }
        writeWidgetSnapshot(ctx);
        return s;
    }

    /** Live reading without persisting. */
    public static synchronized MonitorCore.Sample readNow(Context ctx) {
        MonitorCore.Sample s = new MonitorCore.Sample();
        s.atMs = System.currentTimeMillis();
        s.serverRunning = ServerService.isRunning();
        s.mariaRunning = V2Manager.mariaRunning();
        s.tunnelOn = ServerService.tunnelState()
                == ServerService.TunnelState.ON;
        s.latencyMs = s.tunnelOn
                ? ServerService.tunnelLatencyMs() : -1;
        try {
            s.visitsToday = VisitStats.todayExternal(ctx);
        } catch (Throwable ignored) { }
        try {
            ActivityManager am = (ActivityManager) ctx
                    .getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi =
                        new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem > 0) {
                    s.memPct = (int) Math.round(
                            (mi.totalMem - mi.availMem) * 100.0
                                    / mi.totalMem);
                }
            }
        } catch (Throwable ignored) { }
        try {
            StatFs fs = new StatFs(ctx.getFilesDir()
                    .getAbsolutePath());
            s.storageFreeMb = fs.getAvailableBytes() / (1024 * 1024);
        } catch (Throwable ignored) { }
        try {
            int uid = Process.myUid();
            long rx = TrafficStats.getUidRxBytes(uid);
            long tx = TrafficStats.getUidTxBytes(uid);
            if (rx != TrafficStats.UNSUPPORTED) s.netRxBytes = rx;
            if (tx != TrafficStats.UNSUPPORTED) s.netTxBytes = tx;
        } catch (Throwable ignored) { }
        try {
            // v6.7.2 audit #18: whole own-process CPU time
            // (Process.getElapsedCpuTime), as % of total device
            // capacity -- same basis as the dashboard. The old
            // Debug.threadCpuTimeNanos() measured only the
            // calling thread yet was labelled whole-app CPU.
            // Child PHP/MariaDB processes are not included.
            long cpuMs = Process.getElapsedCpuTime();
            long now = System.currentTimeMillis();
            if (lastCpuMs >= 0 && now > lastCpuAtMs) {
                s.cpuPct = MonitorCore.cpuPercentOfCapacity(
                        cpuMs - lastCpuMs, now - lastCpuAtMs,
                        Runtime.getRuntime()
                                .availableProcessors());
            }
            lastCpuMs = cpuMs;
            lastCpuAtMs = now;
        } catch (Throwable ignored) { }
        return s;
    }

    /** Snapshot the home-screen widget reads (no secrets). */
    public static void writeWidgetSnapshot(Context ctx) {
        try {
            String siteName = "";
            try {
                SiteStore store = new SiteStore(ctx.getFilesDir(),
                        AppState.phpRuntimeAvailable(ctx),
                        AppState.javaRuntimeAvailable(ctx));
                SiteStore.Site site = store.loadSite(
                        AppState.currentSiteId(ctx));
                if (site != null) siteName = site.name;
            } catch (Throwable ignored) { }
            AppState.prefs(ctx).edit()
                    .putBoolean("widget_server_on",
                            ServerService.isRunning())
                    .putBoolean("widget_tunnel_on",
                            ServerService.tunnelState()
                                    == ServerService.TunnelState.ON)
                    .putString("widget_site", siteName)
                    .putLong("widget_at", System.currentTimeMillis())
                    .apply();
            StatusWidgetProvider.refreshAll(ctx);
        } catch (Throwable ignored) { }
    }

    static File samplesFileHint(Context ctx) {
        return new File(ctx.getFilesDir(), "monitor-samples");
    }
}
