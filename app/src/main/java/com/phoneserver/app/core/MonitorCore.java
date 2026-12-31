package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v4.1 stage 2: monitor samples + time-range aggregation
 * (pure Java).
 *
 * Truth rule: charts are drawn only from samples this app
 * actually collected and persisted. A metric that could not be
 * read is stored as -1 (unknown) and excluded from averages;
 * a range with no samples renders "暂不可用", never a fake line.
 * Samples are kept for 30 days, capped, one per minute at most
 * (the Android layer throttles collection).
 */
public final class MonitorCore {

    private MonitorCore() { }

    public static final long KEEP_MS = 30L * 24 * 3600_000L;
    public static final int MAX_SAMPLES = 5000;

    public static final String[] RANGE_LABELS = {
            "1小时", "24小时", "7天", "30天"};
    public static final long[] RANGE_MS = {
            3600_000L, 24L * 3600_000L, 7L * 24 * 3600_000L,
            30L * 24 * 3600_000L};

    public static long rangeMs(int rangeIndex) {
        if (rangeIndex < 0 || rangeIndex >= RANGE_MS.length) {
            return RANGE_MS[1];
        }
        return RANGE_MS[rangeIndex];
    }

    /** One collected sample. -1 = could not be read. */
    public static final class Sample {
        public long atMs;
        public int cpuPct = -1;        // this app process, % of
        // total device capacity (all cores); child PHP/MariaDB
        // processes are not included
        public int memPct = -1;        // whole device
        public long storageFreeMb = -1;
        public long netRxBytes = -1;   // cumulative, this app uid
        public long netTxBytes = -1;
        public long latencyMs = -1;    // tunnel open latency
        public long visitsToday = -1;  // external visits today
        public boolean serverRunning;
        public boolean mariaRunning;
        public boolean tunnelOn;
    }

    // at|cpu|mem|freeMb|rx|tx|latency|visits|flags(server,maria,tunnel)
    public static String encode(List<Sample> samples) {
        StringBuilder sb = new StringBuilder();
        if (samples == null) return "";
        for (Sample s : samples) {
            if (s == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(s.atMs).append('|').append(s.cpuPct).append('|')
                    .append(s.memPct).append('|')
                    .append(s.storageFreeMb).append('|')
                    .append(s.netRxBytes).append('|')
                    .append(s.netTxBytes).append('|')
                    .append(s.latencyMs).append('|')
                    .append(s.visitsToday).append('|')
                    .append(s.serverRunning ? '1' : '0')
                    .append(s.mariaRunning ? '1' : '0')
                    .append(s.tunnelOn ? '1' : '0');
        }
        return sb.toString();
    }

    public static List<Sample> decode(String raw) {
        List<Sample> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length < 9) continue;
            try {
                Sample s = new Sample();
                s.atMs = Long.parseLong(p[0].trim());
                s.cpuPct = Integer.parseInt(p[1].trim());
                s.memPct = Integer.parseInt(p[2].trim());
                s.storageFreeMb = Long.parseLong(p[3].trim());
                s.netRxBytes = Long.parseLong(p[4].trim());
                s.netTxBytes = Long.parseLong(p[5].trim());
                s.latencyMs = Long.parseLong(p[6].trim());
                s.visitsToday = Long.parseLong(p[7].trim());
                String f = p[8].trim();
                s.serverRunning = f.length() > 0 && f.charAt(0) == '1';
                s.mariaRunning = f.length() > 1 && f.charAt(1) == '1';
                s.tunnelOn = f.length() > 2 && f.charAt(2) == '1';
                out.add(s);
            } catch (NumberFormatException ignored) {
                // skip a damaged line, keep the rest
            }
        }
        return out;
    }

    /** Drop samples older than 30 days and cap the count
        (oldest first). Input order is oldest -> newest. */
    public static List<Sample> prune(List<Sample> samples, long nowMs) {
        List<Sample> out = new ArrayList<>();
        if (samples == null) return out;
        for (Sample s : samples) {
            if (s != null && nowMs - s.atMs <= KEEP_MS) out.add(s);
        }
        while (out.size() > MAX_SAMPLES) out.remove(0);
        return out;
    }

    public static List<Sample> inRange(List<Sample> samples,
                                       int rangeIndex, long nowMs) {
        List<Sample> out = new ArrayList<>();
        if (samples == null) return out;
        long from = nowMs - rangeMs(rangeIndex);
        for (Sample s : samples) {
            if (s != null && s.atMs >= from && s.atMs <= nowMs) {
                out.add(s);
            }
        }
        return out;
    }

    /**
     * Average a metric into {@code buckets} time buckets.
     * Unknown (-1) readings are excluded; a bucket with no real
     * reading is -1 so the chart can leave a gap instead of
     * inventing a value. metric: cpu/mem/latency/free.
     */
    public static double[] bucketAverages(List<Sample> samples,
                                          int rangeIndex, long nowMs,
                                          int buckets, String metric) {
        double[] out = new double[Math.max(1, buckets)];
        java.util.Arrays.fill(out, -1);
        if (samples == null || samples.isEmpty()) return out;
        long span = rangeMs(rangeIndex);
        long from = nowMs - span;
        double[] sum = new double[out.length];
        int[] n = new int[out.length];
        for (Sample s : samples) {
            if (s == null || s.atMs < from || s.atMs > nowMs) continue;
            double v = metricValue(s, metric);
            if (v < 0) continue;
            int idx = (int) ((s.atMs - from) * out.length / span);
            if (idx >= out.length) idx = out.length - 1;
            if (idx < 0) idx = 0;
            sum[idx] += v;
            n[idx]++;
        }
        for (int i = 0; i < out.length; i++) {
            if (n[i] > 0) out[i] = sum[i] / n[i];
        }
        return out;
    }

    public static double metricValue(Sample s, String metric) {
        if (s == null || metric == null) return -1;
        switch (metric) {
            case "cpu": return Math.min(100, s.cpuPct);
            case "mem": return s.memPct;
            case "latency": return s.latencyMs;
            case "free": return s.storageFreeMb;
            default: return -1;
        }
    }

    public static boolean hasAny(double[] buckets) {
        if (buckets == null) return false;
        for (double v : buckets) if (v >= 0) return true;
        return false;
    }

    /** Network bytes moved inside the range, from cumulative
        counters. -1 when fewer than two real readings. */
    public static long[] networkDelta(List<Sample> inRange) {
        long firstRx = -1, lastRx = -1, firstTx = -1, lastTx = -1;
        if (inRange != null) {
            for (Sample s : inRange) {
                if (s == null) continue;
                if (s.netRxBytes >= 0) {
                    if (firstRx < 0) firstRx = s.netRxBytes;
                    lastRx = s.netRxBytes;
                }
                if (s.netTxBytes >= 0) {
                    if (firstTx < 0) firstTx = s.netTxBytes;
                    lastTx = s.netTxBytes;
                }
            }
        }
        long rx = firstRx >= 0 && lastRx >= firstRx
                ? lastRx - firstRx : -1;
        long tx = firstTx >= 0 && lastTx >= firstTx
                ? lastTx - firstTx : -1;
        return new long[]{rx, tx};
    }

    /** Share of samples in range with the server running,
        -1 when no samples. */
    public static int runningPercent(List<Sample> inRange) {
        if (inRange == null || inRange.isEmpty()) return -1;
        int on = 0;
        for (Sample s : inRange) if (s != null && s.serverRunning) on++;
        return on * 100 / inRange.size();
    }

    // ---- resource thresholds (预警) ------------------------------

    public static final class Thresholds {
        public int memPct = 90;          // warn at/above
        public long storageFreeMb = 500; // warn below
        public int cpuPct = 80;          // warn at/above, % of
        // total device capacity (all cores)
    }

    /** Warning lines for the current reading; empty = healthy.
        Unknown readings never warn. */
    public static List<String> resourceWarnings(Sample s,
                                                Thresholds t) {
        List<String> out = new ArrayList<>();
        if (s == null || t == null) return out;
        if (s.memPct >= 0 && s.memPct >= t.memPct) {
            out.add("整机内存占用 " + s.memPct + "%，已到预警线 "
                    + t.memPct + "%，网站可能变慢或被系统杀掉。");
        }
        if (s.storageFreeMb >= 0
                && s.storageFreeMb < t.storageFreeMb) {
            out.add("手机剩余空间约 " + s.storageFreeMb
                    + "MB，低于预警线 " + t.storageFreeMb
                    + "MB，备份和上传可能失败。");
        }
        if (s.cpuPct >= 0 && s.cpuPct >= t.cpuPct) {
            out.add("本应用 CPU 占用 " + s.cpuPct
                    + "%（占整机算力，不含 PHP/数据库子进程），已到预警线 "
                    + t.cpuPct + "%，可能有脚本在死循环。");
        }
        return out;
    }

    // ---- v6.7.2 audit #18: CPU basis + real limit action -------
    // CPU used to be Debug.threadCpuTimeNanos() (calling thread
    // only, % of one core, capped 999) labelled as whole-app CPU,
    // while the dashboard showed own-process share of total
    // capacity. One basis everywhere now: own process CPU time
    // over wall time over core count, 0..100.

    /** Own-process CPU as % of total device capacity.
        -1 when the delta cannot be trusted. */
    public static int cpuPercentOfCapacity(long cpuDeltaMs,
                                           long wallMs,
                                           int cores) {
        if (cpuDeltaMs < 0 || wallMs <= 0) return -1;
        int c = Math.max(1, cores);
        double pct = cpuDeltaMs * 100.0 / (wallMs * (double) c);
        return (int) Math.max(0, Math.min(100, Math.round(pct)));
    }

    // Resource limit action the user can opt into. Default is
    // warn-only; nothing is stopped unless the user picks it.
    public static final int LIMIT_WARN_ONLY = 0;
    public static final int LIMIT_PAUSE_TUNNEL = 1;
    public static final int LIMIT_STOP_SERVER = 2;
    /** Consecutive over-threshold checks before acting, so a
        single spike never triggers the limit. Checks run about
        every 5 minutes while the server is up. */
    public static final int LIMIT_STREAK_NEEDED = 2;

    public static int normalizeLimitMode(int mode) {
        return mode == LIMIT_PAUSE_TUNNEL
                || mode == LIMIT_STOP_SERVER ? mode : LIMIT_WARN_ONLY;
    }

    public static String limitLabel(int mode) {
        switch (normalizeLimitMode(mode)) {
            case LIMIT_PAUSE_TUNNEL:
                return "连续超限暂停外网";
            case LIMIT_STOP_SERVER:
                return "连续超限停止服务器";
            default:
                return "只提醒，不自动限制";
        }
    }

    /** True when the opted-in limit should act now. */
    public static boolean limitDue(int mode, int streak,
                                   boolean alreadyActed) {
        return normalizeLimitMode(mode) != LIMIT_WARN_ONLY
                && streak >= LIMIT_STREAK_NEEDED && !alreadyActed;
    }
}
