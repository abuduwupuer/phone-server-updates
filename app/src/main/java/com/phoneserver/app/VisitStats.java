package com.phoneserver.app;

import android.content.Context;

import com.phoneserver.app.core.VisitStatsCore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v2.10.7 今日访问 / 总访问：持久化计数。
 *
 * 计数点统一：自研引擎与 Java 反代都经 HttpServerCore 的
 * visitObserver 回调进来；nginx/lighttpd/apache 不经自研引擎，
 * 靠 tail 它们自己的 access.log（增量读、偏移与计数同文件
 * 落盘）补齐。多站点 extra 监听同样挂 observer。
 *
 * 落盘：内存计数，攒满 20 次或距上次落盘 30 秒（有新计数时
 * 检查）就异步写 visit-stats.properties（临时文件+rename）；
 * 停服、切后台（onPause）、搬家打包前强制落盘。进程被系统
 * 直接杀掉时最多丢最后不到 20 次 / 30 秒内的计数，外部引擎
 * 的日志偏移与计数一起回退、重读补上，不双算。
 */
public final class VisitStats {

    private VisitStats() { }

    private static final String FILE_NAME = "visit-stats.properties";
    private static final long FLUSH_EVERY_COUNT = 20;
    private static final long FLUSH_EVERY_MS = 30_000;
    private static final long POLL_THROTTLE_MS = 3_000;
    private static final int LOG_CHUNK_MAX = 4 * 1024 * 1024;
    private static final String[] ENGINES =
            {"nginx", "lighttpd", "apache"};

    private static VisitStatsCore.Counter counter;
    private static File statsFile;
    private static long pendingSinceFlush = 0;
    private static long lastFlushAt = 0;
    private static long lastPollAt = 0;
    private static boolean dirty = false;

    private static final ExecutorService FLUSHER =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "visit-stats-flush");
                t.setDaemon(true);
                return t;
            });

    private static synchronized VisitStatsCore.Counter ensure(
            Context ctx) {
        if (counter == null) {
            statsFile = new File(ctx.getFilesDir(), FILE_NAME);
            VisitStatsCore.Counter loaded =
                    new VisitStatsCore.Counter();
            try {
                if (statsFile.isFile()) {
                    byte[] buf = new byte[(int) Math.min(
                            statsFile.length(), 64 * 1024)];
                    try (FileInputStream in =
                                 new FileInputStream(statsFile)) {
                        int n = 0;
                        while (n < buf.length) {
                            int r = in.read(buf, n, buf.length - n);
                            if (r < 0) break;
                            n += r;
                        }
                        loaded = VisitStatsCore.Counter.parse(
                                new String(buf, 0, n,
                                        StandardCharsets.UTF_8));
                    }
                }
            } catch (Throwable ignored) {
                // Damaged stats file: start fresh, never crash.
            }
            counter = loaded;
            lastFlushAt = System.currentTimeMillis();
            // v6.7.3 (audit #19): one-time seed of the rolling
            // traffic buckets from the visit lines still in the
            // capped history, so the 1h/24h/7d numbers survive
            // the upgrade instead of restarting from zero.
            if (!counter.bucketsSeeded()) {
                try {
                    java.util.List<String> history =
                            HistoryLog.readLines(ctx,
                                    com.phoneserver.app.core
                                            .HistoryCore.MAX_LINES);
                    counter.seedBucketsFromHistory(history,
                            System.currentTimeMillis());
                } catch (Throwable ignored) {
                    counter.seedBucketsFromHistory(null,
                            System.currentTimeMillis());
                }
                dirty = true;
                final String snapshot = counter.serialize();
                final File file = statsFile;
                FLUSHER.execute(
                        () -> writeSnapshot(file, snapshot));
            }
        }
        return counter;
    }

    private static String todayStr() {
        return VisitStatsCore.dayString(System.currentTimeMillis(),
                TimeZone.getDefault());
    }

    /**
     * One completed HTTP request from the builtin engine / Java
     * proxy / extra-site listeners. v3.7.0: only pages that
     * actually opened (2xx/3xx) count, split external vs local;
     * counted visits also land in the persisted history.
     */
    public static void recordRequest(Context ctx, String method,
                                     String path, String userAgent,
                                     int status,
                                     com.phoneserver.app.core
                                             .VisitorCore.Source source) {
        try {
            if (!VisitStatsCore.shouldCount(method, path,
                    userAgent, status)) {
                return;
            }
            boolean external = source == null
                    || source != com.phoneserver.app.core
                            .VisitorCore.Source.LOCAL;
            synchronized (VisitStats.class) {
                String today = todayStr();
                ensure(ctx).addAt(1, today, today, external,
                        System.currentTimeMillis());
                pendingSinceFlush++;
                dirty = true;
                maybeFlushLocked();
            }
            HistoryLog.record(ctx,
                    com.phoneserver.app.core.HistoryCore.VISIT,
                    (external ? "外部访问 " : "本机打开 ")
                            + method + " "
                            + VisitStatsCore.pathOnly(path)
                            + " -> " + status);
        } catch (Throwable ignored) {
            // Counting must never break serving.
        }
    }

    /** Observer to hand to HttpServerCore.Config. */
    public static com.phoneserver.app.core.HttpServerCore
            .RequestObserver observer(Context ctx) {
        final Context app = ctx.getApplicationContext();
        return new com.phoneserver.app.core.HttpServerCore
                .RequestObserver() {
            @Override
            public void onRequest(String method, String path,
                                  String ua) {
                // Legacy entry: no status known, do not count
                // (the engine always calls onComplete now).
            }

            @Override
            public void onComplete(String method, String path,
                                   String ua, int status,
                                   com.phoneserver.app.core
                                           .VisitorCore.Source source) {
                recordRequest(app, method, path, ua, status,
                        source);
            }
        };
    }

    /** Today's external page visits (the headline number). */
    public static long todayExternal(Context ctx) {
        try {
            pollLater(ctx);
            synchronized (VisitStats.class) {
                return ensure(ctx).todayExternalOn(todayStr());
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Today's local (owner preview) page opens. */
    public static long todayLocal(Context ctx) {
        try {
            synchronized (VisitStats.class) {
                return ensure(ctx).todayLocalOn(todayStr());
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static long totalExternal(Context ctx) {
        try {
            pollLater(ctx);
            synchronized (VisitStats.class) {
                return ensure(ctx).totalExternal();
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * Rolling 1h/24h/7d traffic from the persisted minute
     * buckets (external visitors split from local opens).
     * v6.7.3: this replaces counting the capped history
     * file, which mixed local previews into "external" and
     * truncated the 7-day window at 2000 mixed events.
     * Channel/anomaly fields stay zero here; callers fill
     * them from history events.
     */
    public static com.phoneserver.app.core.CapabilityCore.Traffic
            rollingTraffic(Context ctx, long nowMs) {
        com.phoneserver.app.core.CapabilityCore.Traffic t =
                new com.phoneserver.app.core.CapabilityCore
                        .Traffic();
        try {
            pollLater(ctx);
            long[] w;
            synchronized (VisitStats.class) {
                w = ensure(ctx).rollingWindows(nowMs);
            }
            t.visits1h = w[0];
            t.visits24h = w[1];
            t.visits7d = w[2];
            t.local1h = w[3];
            t.local24h = w[4];
            t.local7d = w[5];
        } catch (Throwable ignored) { }
        return t;
    }

    /** Log parsing off the caller; counts catch up on the next tick. */
    private static void pollLater(Context ctx) {
        Context app = ctx.getApplicationContext();
        FLUSHER.execute(() -> pollEngineLogs(app, false));
    }

    public static long today(Context ctx) {
        try {
            pollLater(ctx);
            synchronized (VisitStats.class) {
                return ensure(ctx).todayOn(todayStr());
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static long total(Context ctx) {
        try {
            pollLater(ctx);
            synchronized (VisitStats.class) {
                return ensure(ctx).total();
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Force a write now (stop server / move-pack export). Runs
     *  the write on the caller thread; callers are worker threads. */
    public static void flushNow(Context ctx) {
        String snapshot;
        File file;
        synchronized (VisitStats.class) {
            ensure(ctx);
            snapshot = counter.serialize();
            file = statsFile;
            pendingSinceFlush = 0;
            lastFlushAt = System.currentTimeMillis();
            dirty = false;
        }
        writeSnapshot(file, snapshot);
    }

    /** Async flush for UI-thread callers (onPause). */
    public static void flushAsync(Context ctx) {
        final Context app = ctx.getApplicationContext();
        FLUSHER.execute(() -> {
            try { flushNow(app); } catch (Throwable ignored) { }
        });
    }

    private static void maybeFlushLocked() {
        long now = System.currentTimeMillis();
        if (!dirty) return;
        if (pendingSinceFlush < FLUSH_EVERY_COUNT
                && now - lastFlushAt < FLUSH_EVERY_MS) {
            return;
        }
        final String snapshot = counter.serialize();
        final File file = statsFile;
        pendingSinceFlush = 0;
        lastFlushAt = now;
        dirty = false;
        FLUSHER.execute(() -> writeSnapshot(file, snapshot));
    }

    private static void writeSnapshot(File file, String snapshot) {
        if (file == null || snapshot == null) return;
        try {
            File tmp = new File(file.getParentFile(),
                    FILE_NAME + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(snapshot.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                // Same-dir rename should not fail; fall back to a
                // direct write so counts still land.
                try (FileOutputStream out =
                             new FileOutputStream(file)) {
                    out.write(snapshot.getBytes(
                            StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
            // Next flush retries; in-memory counts are intact.
        }
    }

    // ---- external engine access.log tailing -----------------------

    private static File accessLog(Context ctx, String engine) {
        return new File(ctx.getFilesDir(),
                "engines/" + engine + "/logs/access.log");
    }

    /**
     * Baseline an engine's log before it starts: history already
     * in the file (from before this feature, or while the app was
     * dead and counts already flushed) must not be counted again.
     * Only the first sight baselines; later starts keep the stored
     * offset so lines written while we were not polling count.
     */
    public static void initEngineBaseline(Context ctx, String engine) {
        try {
            synchronized (VisitStats.class) {
                VisitStatsCore.Counter c = ensure(ctx);
                if (c.logOffset(engine) >= 0) return;
                File log = accessLog(ctx, engine);
                c.setLogOffset(engine,
                        log.isFile() ? log.length() : 0);
                dirty = true;
                maybeFlushLocked();
            }
        } catch (Throwable ignored) { }
    }

    /**
     * Read new complete lines from each external engine's
     * access.log and count the page visits among them. Throttled
     * for UI refresh callers; force=true on engine/server stop.
     */
    public static void pollEngineLogs(Context ctx, boolean force) {
        try {
            synchronized (VisitStats.class) {
                long now = System.currentTimeMillis();
                if (!force && now - lastPollAt < POLL_THROTTLE_MS) {
                    return;
                }
                lastPollAt = now;
                VisitStatsCore.Counter c = ensure(ctx);
                boolean changed = false;
                for (String engine : ENGINES) {
                    File log = accessLog(ctx, engine);
                    if (!log.isFile()) continue;
                    long size = log.length();
                    long offset = c.logOffset(engine);
                    if (offset < 0) {
                        // First sight: baseline, do not count the
                        // pre-existing history.
                        c.setLogOffset(engine, size);
                        changed = true;
                        continue;
                    }
                    if (size < offset) offset = 0; // truncated/rotated
                    if (size == offset) continue;
                    long want = Math.min(size - offset, LOG_CHUNK_MAX);
                    byte[] buf = new byte[(int) want];
                    int read = 0;
                    try (RandomAccessFile raf =
                                 new RandomAccessFile(log, "r")) {
                        raf.seek(offset);
                        while (read < buf.length) {
                            int r = raf.read(buf, read,
                                    buf.length - read);
                            if (r < 0) break;
                            read += r;
                        }
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (read <= 0) continue;
                    // Only complete lines; a partial last line is
                    // re-read next poll.
                    int lastNl = -1;
                    for (int i = read - 1; i >= 0; i--) {
                        if (buf[i] == '\n') { lastNl = i; break; }
                    }
                    if (lastNl < 0) continue;
                    String text = new String(buf, 0, lastNl + 1,
                            StandardCharsets.UTF_8);
                    long counted = 0;
                    String today = todayStr();
                    for (String line : text.split("\n")) {
                        String[] req = VisitStatsCore
                                .parseAccessLogLine(line);
                        if (req == null) continue;
                        int status = 0;
                        try {
                            status = Integer.parseInt(req[3]);
                        } catch (Exception ignored) { }
                        // v3.7.0: same 2xx/3xx rule as the
                        // builtin engine. External engines sit
                        // behind the tunnel (remote is loopback
                        // for real visitors too), so their
                        // counted visits are external; the
                        // owner's local preview through an
                        // external engine cannot be told apart
                        // and is included - documented caliber.
                        if (VisitStatsCore.shouldCount(
                                req[0], req[1], req[2], status)) {
                            // Real event time from the log line
                            // (poll time only as fallback), so
                            // rolling windows and today stay
                            // honest after a backlog read.
                            long at = req.length > 5
                                    ? VisitStatsCore
                                            .parseAccessLogTimeMs(
                                                    req[5])
                                    : -1;
                            if (at <= 0) at = now;
                            c.addAt(1,
                                    VisitStatsCore.dayString(at,
                                            TimeZone.getDefault()),
                                    today, true, at);
                            counted++;
                        }
                    }
                    if (counted > 0) {
                        pendingSinceFlush += counted;
                    }
                    c.setLogOffset(engine, offset + lastNl + 1);
                    changed = true;
                }
                if (changed) {
                    dirty = true;
                    if (force) {
                        // Stop path: persist counts+offsets together
                        // before the process can be reaped.
                        final String snapshot = c.serialize();
                        final File file = statsFile;
                        pendingSinceFlush = 0;
                        lastFlushAt = now;
                        dirty = false;
                        FLUSHER.execute(
                                () -> writeSnapshot(file, snapshot));
                    } else {
                        maybeFlushLocked();
                    }
                }
            }
        } catch (Throwable ignored) {
            // Log tailing must never break the UI or serving.
        }
    }

    // ---- move package carry-over ----------------------------------

    /** Snapshot for the move package (flush first so the pack and
     *  the on-disk state agree). Returns {date, today, total}. */
    public static String[] exportSnapshot(Context ctx) {
        flushNow(ctx);
        synchronized (VisitStats.class) {
            VisitStatsCore.Counter c = ensure(ctx);
            return new String[]{c.date(),
                    String.valueOf(c.todayOn(todayStr())),
                    String.valueOf(c.total())};
        }
    }

    /** Merge counts from a move package (never rewinds). */
    public static void importSnapshot(Context ctx, String date,
                                      long todayCount, long totalCount) {
        try {
            synchronized (VisitStats.class) {
                ensure(ctx).mergeImported(date, todayCount,
                        totalCount, todayStr());
                dirty = true;
            }
            flushNow(ctx);
        } catch (Throwable ignored) { }
    }
}
