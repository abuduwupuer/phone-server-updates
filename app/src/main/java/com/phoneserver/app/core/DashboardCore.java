package com.phoneserver.app.core;

import java.util.List;

/**
 * v2.8.0 dashboard tiles: pure-Java formatting (no Android)
 * behind the home-page numbers — how long the shop has been
 * running, storage used, money in, opening speed, battery,
 * memory — plus the one-line 「今日小结」.
 *
 * Missing-data contract, same everywhere: a negative number (or
 * a zero/negative total for a percentage) means "not measured
 * yet" and renders as {@link #MISSING} ("—"), never as a made-up
 * zero. Zero itself is real data and renders as zero. Money is
 * the one exception: negative cents are a real amount (a refund)
 * and format as such; callers that do not know today's income
 * yet pass a negative sentinel only to {@link #todaySummary},
 * which then leaves income out of the sentence.
 *
 * Thresholds and wording match the rest of the app on purpose:
 * speed ratings follow {@link TunnelCore#ratingFor}, money
 * follows {@link NotifyCore#formatMoney}, sizes follow
 * {@link UpdateCore#formatSize}, run time follows
 * {@link NotifyCore#formatUptime}.
 *
 * All beginner-facing copy here must stay clear of
 * {@link EasyCore#BANNED_EASY_TERMS}; tests scan {@link #allCopy()}.
 */
public final class DashboardCore {

    private DashboardCore() { }

    /** Shown for any metric that has not been measured yet. */
    public static final String MISSING = "—";

    // v3.7.0 metric names say exactly what is counted, so the
    // number cannot be read as more than it is: visits are
    // external page opens, money is only what the app
    // auto-confirmed (manual shop confirmations are not in
    // it), memory is the whole phone (not this app), speed is
    // the tunnel probe round trip with its measure time.
    public static final String LABEL_VISITS = "今日 / 总外部访问";
    public static final String LABEL_PAY = "今日自动确认收款";
    public static final String LABEL_SPEED = "外网打开速度";
    public static final String LABEL_MEMORY = "整机内存占用";
    public static final String LABEL_HEAD_VISITS = "今日外部访问";
    public static final String LABEL_HEAD_SPEED = "打开速度";
    public static final String LABEL_HEAD_PAY = "收款系统";

    // ---- run time ----

    /**
     * Seconds the shop has been up, in plain words:
     * "不到 1 分钟" / "45 分钟" / "3 小时 12 分钟" / "2 天 5 小时".
     * Negative (not started / unknown) is {@link #MISSING}.
     */
    public static String formatUptimeSec(long seconds) {
        if (seconds < 0) return MISSING;
        // Cap before scaling so a wild value cannot overflow.
        long capped = Math.min(seconds, 3650L * 24 * 3600);
        return NotifyCore.formatUptime(capped * 1000L);
    }

    // ---- sizes & counts ----

    /** "512 B" / "1.5 KB" / "20 MB" / "1.2 GB"; negative is —. */
    public static String formatBytes(long bytes) {
        if (bytes < 0) return MISSING;
        return UpdateCore.formatSize(bytes);
    }

    /**
     * Visit-style counts: plain under a 万 ("9999"), then one
     * decimal of 万 ("1.2万", "10万"). Negative is —.
     */
    public static String formatCount(long count) {
        if (count < 0) return MISSING;
        if (count < 10_000) return String.valueOf(count);
        double wan = count / 10_000.0;
        String num = wan >= 100
                ? String.valueOf(Math.round(wan))
                : String.format(java.util.Locale.ROOT, "%.1f", wan);
        if (num.endsWith(".0")) num = num.substring(0, num.length() - 2);
        return num + "万";
    }

    /** v2.10.7 visit tile: "128 · 总 1.2万" (today first,
     *  all-time total after; both persistent, shown even while
     *  the site is stopped). Compact so it fits a half-width
     *  tile on narrow phones without ellipsising. */
    public static String visitText(long today, long total) {
        return formatCount(Math.max(0, today)) + " · 总 "
                + formatCount(Math.max(0, total));
    }

    // ---- money ----

    /** Cents to "¥12.05" (exact cents, never float; a negative
     *  amount keeps its minus, e.g. a refund "-¥3.00"). */
    public static String formatMoneyCents(long cents) {
        return NotifyCore.formatMoney(cents);
    }

    // ---- opening speed ----

    /**
     * Plain speed rating for a measured round-trip, same cut-offs
     * as {@link TunnelCore#ratingFor}: ≤300ms 很快, ≤800ms 正常,
     * ≤2000ms 偏慢, above that 很慢. Negative (not measured) is —.
     */
    public static String latencyRating(long ms) {
        if (ms < 0) return MISSING;
        return TunnelCore.ratingFor(ms);
    }

    /** Short card text: "210 毫秒" / "2.5 秒"; negative is —.
     *  No rating suffix: it overflowed the header/dashboard cards
     *  and overlapped neighbouring metrics (v3.4.5 screenshot). */
    public static String formatLatency(long ms) {
        if (ms < 0) return MISSING;
        if (ms < 1000) return ms + " 毫秒";
        return String.format(java.util.Locale.ROOT, "%.1f 秒", ms / 1000.0);
    }

    /**
     * When a speed reading was taken, plain words relative to
     * now: "刚刚测的" / "3 分钟前测的" / "14:32 测的". A stale
     * latency must never pose as the current speed.
     */
    public static String measuredAtText(long measuredAtMs,
                                        long nowMs) {
        if (measuredAtMs <= 0) return "";
        long age = nowMs - measuredAtMs;
        if (age < 90_000L) return "刚刚测的";
        if (age < 60L * 60_000L) {
            return Math.max(1, age / 60_000L) + " 分钟前测的";
        }
        return new java.text.SimpleDateFormat("HH:mm",
                java.util.Locale.ROOT)
                .format(new java.util.Date(measuredAtMs)) + " 测的";
    }

    /** Speed note line: rating + provider + measure time. */
    public static String speedNoteText(long latencyMs,
                                       String provider,
                                       long measuredAtMs,
                                       long nowMs) {
        if (latencyMs < 0) return "";
        StringBuilder sb = new StringBuilder(latencyRating(latencyMs));
        if (provider != null && !provider.isEmpty()) {
            sb.append(" · ").append(provider);
        }
        String when = measuredAtText(measuredAtMs, nowMs);
        if (!when.isEmpty()) sb.append(" · ").append(when);
        return sb.toString();
    }

    // ---- battery & memory ----

    /** "85%" or "85% · 充电中"; negative is —, over 100 clamps. */
    public static String batteryText(int percent, boolean charging) {
        if (percent < 0) return MISSING;
        int p = Math.min(percent, 100);
        return charging ? p + "% · 充电中" : p + "%";
    }

    /** Whole percent of used/total, 0..100, or -1 when the total
     *  is unknown (≤0) or used is negative. Used over total
     *  clamps to 100 instead of reporting nonsense. */
    public static int percentOf(long used, long total) {
        if (total <= 0 || used < 0) return -1;
        if (used >= total) return 100;
        return (int) Math.round(used * 100.0 / total);
    }

    /** "62%"; unknown total is —. */
    public static String memoryText(long usedBytes, long totalBytes) {
        int p = percentOf(usedBytes, totalBytes);
        return p < 0 ? MISSING : p + "%";
    }

    /** "已用 1.2 GB / 共 2 GB（62%）"; whichever side is unknown
     *  shows —, and with no total the percent is left out. */
    public static String memoryDetailText(long usedBytes,
                                          long totalBytes) {
        int p = percentOf(usedBytes, totalBytes);
        String base = "已用 " + formatBytes(usedBytes)
                + " / 共 " + formatBytes(totalBytes);
        return p < 0 ? base : base + "（" + p + "%）";
    }

    // ---- 今日小结 ----

    /**
     * One sentence about today, built only from what is known:
     * a negative argument means "no data yet" and that part is
     * left out rather than guessed. Zero is real ("还没有访问",
     * "还没收款"). When nothing is known at all, say so plainly.
     *
     * e.g. "今天已有 128 次访问，收款 ¥36.50，打开速度很快
     * （延迟约 210 毫秒）。"
     */
    public static String todaySummary(long visits, long incomeCents,
                                      long latencyMs) {
        StringBuilder sb = new StringBuilder();
        if (visits >= 0) {
            sb.append(visits == 0
                    ? "今天还没有外部访问"
                    : "今天已有 " + formatCount(visits)
                            + " 次外部访问");
        }
        if (incomeCents >= 0) {
            if (sb.length() > 0) sb.append("，");
            else sb.append("今天");
            sb.append(incomeCents == 0
                    ? "还没自动确认收款"
                    : "自动确认收款 " + formatMoneyCents(incomeCents));
        }
        if (latencyMs >= 0) {
            if (sb.length() > 0) sb.append("，");
            else sb.append("今天");
            sb.append("打开速度").append(latencyRating(latencyMs))
                    .append("（延迟约 ").append(latencyMs)
                    .append(" 毫秒）");
        }
        if (sb.length() == 0) {
            return "今天的数据还没出来，等网站有人访问后再看。";
        }
        return sb.append("。").toString();
    }

    // ---- v4.1.2 header payment cell ----

    /** Payment state for the header cell, worst problem first:
     *  switch off, then notification access missing, then the
     *  listener service not connected, else healthy. "监听正常"
     *  implies the switch is on, so one short value answers both
     *  "is it on" and "is listening healthy". */
    public static String headPayStateText(boolean enabled,
            boolean accessGranted, boolean listenerConnected) {
        if (!enabled) return "未开启";
        if (!accessGranted) return "未授权";
        if (!listenerConnected) return "监听未连";
        return "监听正常";
    }

    /** Note under the payment state: anything still waiting to
     *  be handled (waiting + manual + failed, summed by the
     *  caller) outranks today's auto-confirmed total, because
     *  it needs the user; otherwise today's real amount/count. */
    public static String headPayNoteText(long todayCents,
            int todayCount, int pending) {
        if (pending > 0) return "待处理 " + pending + " 笔";
        return "今日 " + formatMoneyCents(todayCents)
                + " · " + Math.max(0, todayCount) + " 笔";
    }

    /** Every beginner-facing string, for the banned-term scan. */
    public static List<String> allCopy() {
        List<String> out = new java.util.ArrayList<>();
        out.add(MISSING);
        out.add(formatUptimeSec(-1));
        out.add(formatUptimeSec(30));
        out.add(formatUptimeSec(45 * 60));
        out.add(formatUptimeSec(3 * 3600 + 12 * 60));
        out.add(formatUptimeSec(2 * 86400 + 5 * 3600));
        out.add(formatBytes(-1));
        out.add(formatBytes(512));
        out.add(formatBytes(1536));
        out.add(formatBytes(20L * 1024 * 1024));
        out.add(formatCount(-1));
        out.add(formatCount(128));
        out.add(formatCount(12_345));
        out.add(visitText(12, 12_345));
        out.add(VisitStatsCore.NOTE);
        out.add(formatMoneyCents(3650));
        out.add(formatMoneyCents(0));
        out.add(latencyRating(-1));
        out.add(latencyRating(210));
        out.add(latencyRating(500));
        out.add(latencyRating(1200));
        out.add(latencyRating(3000));
        out.add(formatLatency(-1));
        out.add(formatLatency(210));
        out.add(batteryText(-1, false));
        out.add(batteryText(85, false));
        out.add(batteryText(85, true));
        out.add(memoryText(-1, -1));
        out.add(memoryText(62, 100));
        out.add(memoryDetailText(1200L * 1024 * 1024,
                2L * 1024 * 1024 * 1024));
        out.add(memoryDetailText(-1, -1));
        out.add(todaySummary(128, 3650, 210));
        out.add(todaySummary(0, 0, -1));
        out.add(todaySummary(-1, -1, -1));
        out.add(todaySummary(-1, 1200, -1));
        out.add(todaySummary(-1, -1, 900));
        out.add(LABEL_VISITS);
        out.add(LABEL_PAY);
        out.add(LABEL_SPEED);
        out.add(LABEL_MEMORY);
        out.add(LABEL_HEAD_VISITS);
        out.add(LABEL_HEAD_SPEED);
        out.add(LABEL_HEAD_PAY);
        out.add(headPayStateText(false, false, false));
        out.add(headPayStateText(true, false, false));
        out.add(headPayStateText(true, true, false));
        out.add(headPayStateText(true, true, true));
        out.add(headPayNoteText(3650, 3, 0));
        out.add(headPayNoteText(3650, 3, 2));
        out.add(measuredAtText(1_000_000L, 1_030_000L));
        out.add(measuredAtText(1_000_000L, 1_000_000L + 5 * 60_000L));
        out.add(speedNoteText(210, "", 1_000_000L, 1_030_000L));
        return out;
    }
}
