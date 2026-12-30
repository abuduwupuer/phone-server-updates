package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * v4.1 stage 2: payment-page analytics (pure Java).
 *
 * Truth rules: the trend is built only from real auto-confirmed
 * (DONE) outbox events still on disk — manual confirmations
 * (RESOLVED) never enter the auto statistics or the trend, and
 * when there is no real data the page shows an empty state
 * instead of a fabricated curve. Today's headline numbers come
 * from PayQrCore.Today (auto-confirmed only) at the UI layer.
 */
public final class PayAnalyticsCore {

    private PayAnalyticsCore() { }

    // Order filters shown on the payment page.
    public static final String[] FILTER_LABELS = {
            "全部", "待匹配", "已核验", "已完成", "待人工", "异常"};

    public static final int FILTER_ALL = 0;
    public static final int FILTER_WAITING = 1;   // 待匹配
    public static final int FILTER_VERIFIED = 2;  // 已核验 (auto)
    public static final int FILTER_DONE = 3;      // 已完成 (auto+manual)
    public static final int FILTER_MANUAL = 4;    // 待人工
    public static final int FILTER_ANOMALY = 5;   // 异常

    public static boolean matchesFilter(PayOutboxCore.Event e,
                                        int filter) {
        if (e == null) return false;
        switch (filter) {
            case FILTER_WAITING:
                return e.state == PayOutboxCore.State.PENDING
                        || e.state == PayOutboxCore.State.SENDING;
            case FILTER_VERIFIED:
                // Verified by the shop automatically; a manual
                // confirmation is finished but not "verified".
                return e.state == PayOutboxCore.State.DONE
                        && e.confirmed;
            case FILTER_DONE:
                return e.state == PayOutboxCore.State.DONE
                        || e.state == PayOutboxCore.State.RESOLVED;
            case FILTER_MANUAL:
                return e.state == PayOutboxCore.State.MANUAL;
            case FILTER_ANOMALY:
                return e.state == PayOutboxCore.State.FAILED
                        || e.state == PayOutboxCore.State.MANUAL;
            case FILTER_ALL:
            default:
                return true;
        }
    }

    public static List<PayOutboxCore.Event> filter(
            List<PayOutboxCore.Event> events, int filter) {
        List<PayOutboxCore.Event> out = new ArrayList<>();
        if (events == null) return out;
        for (PayOutboxCore.Event e : events) {
            if (matchesFilter(e, filter)) out.add(e);
        }
        return out;
    }

    public static int countFor(List<PayOutboxCore.Event> events,
                               int filter) {
        return filter(events, filter).size();
    }

    /** Human state label for one transaction row. */
    public static String stateLabel(PayOutboxCore.Event e) {
        if (e == null) return "";
        switch (e.state) {
            case PENDING:
            case SENDING:
                return "待匹配";
            case DONE:
                return e.confirmed ? "已核验 · 自动确认" : "已完成";
            case RESOLVED:
                return "已完成 · 人工确认";
            case MANUAL:
                return "待人工处理";
            case FAILED:
                return "回调失败";
            default:
                return "";
        }
    }


    // ---- v4.1.3 plain-language payment page ----------------------
    // One sentence a beginner understands, worst problem first.
    // Same precedence as the header cell: switch off, then
    // notification access missing, then listener disconnected.
    public static String plainStatusLine(boolean enabled,
            boolean accessGranted, boolean listenerConnected) {
        if (!enabled) return "收款还没打开，顾客付了钱不会自动确认。";
        if (!accessGranted) return "还没允许 APP 看到账通知，收了钱它也不知道。";
        if (!listenerConnected) return "收款没连上，暂时听不到到账通知。";
        return "监听已连接，但还没有收到真实到账测试，暂时不能说收款正常。请测一笔小额到账。";
    }

    /** Button under the status line; empty when healthy. */
    public static String plainFixLabel(boolean enabled,
            boolean accessGranted, boolean listenerConnected) {
        if (!enabled) return "点这里打开收款";
        if (!accessGranted) return "点这里去允许";
        if (!listenerConnected) return "点这里修";
        return "";
    }

    public static boolean plainHealthy(boolean enabled,
            boolean accessGranted, boolean listenerConnected) {
        return enabled && accessGranted && listenerConnected;
    }

    /** Plain filter labels for the page (same order as FILTER_*). */
    public static final String[] PLAIN_FILTER_LABELS = {
            "全部", "等确认", "自动确认", "已完成", "要你处理", "有问题"};

    /** Plain per-transaction state, no jargon. */
    public static String plainStateLabel(PayOutboxCore.Event e) {
        if (e == null) return "";
        switch (e.state) {
            case PENDING:
            case SENDING:
                return "等商城确认";
            case DONE:
                return e.confirmed ? "已自动确认" : "已完成";
            case RESOLVED:
                return "已完成（你手动确认的）";
            case MANUAL:
                return "要你确认";
            case FAILED:
                return "通知商城失败，会自动重试";
            default:
                return "";
        }
    }

    /** Pending summary in plain words; empty when nothing waits. */
    public static String plainPendingLine(int waiting, int manual,
            int failed) {
        StringBuilder sb = new StringBuilder();
        if (manual > 0) sb.append("要你确认 ").append(manual).append(" 笔");
        if (failed > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("通知商城失败 ").append(failed)
                    .append(" 笔（会自动重试）");
        }
        if (waiting > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("等商城确认 ").append(waiting).append(" 笔");
        }
        return sb.toString();
    }

    // ---- trend (real DONE events only) ---------------------------

    public static final class DayBucket {
        public String label = "";   // MM-dd
        public long cents;
        public int count;
    }

    /**
     * Last {@code days} daily buckets ending today, from DONE
     * (auto-confirmed) events only. RESOLVED (manual) events are
     * excluded so manual work never inflates auto statistics.
     * Returns an empty list when there is no real data at all —
     * the UI must show an empty state, not a zero/flat curve
     * pretending to be a trend.
     */
    public static List<DayBucket> dailyTrend(
            List<PayOutboxCore.Event> events, int days,
            long nowMs, TimeZone tz) {
        List<DayBucket> out = new ArrayList<>();
        if (events == null || days <= 0) return out;
        if (tz == null) tz = TimeZone.getDefault();
        long[] starts = new long[days];
        Calendar cal = Calendar.getInstance(tz);
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long todayStart = cal.getTimeInMillis();
        for (int i = 0; i < days; i++) {
            cal.setTimeInMillis(todayStart);
            cal.add(Calendar.DAY_OF_YEAR, i - (days - 1));
            starts[i] = cal.getTimeInMillis();
            DayBucket b = new DayBucket();
            b.label = String.format(java.util.Locale.ROOT, "%02d-%02d",
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.DAY_OF_MONTH));
            out.add(b);
        }
        long windowEnd = todayStart + 24L * 3600_000L;
        boolean any = false;
        for (PayOutboxCore.Event e : events) {
            if (e == null || e.state != PayOutboxCore.State.DONE) {
                continue; // manual/unfinished never in auto trend
            }
            long at = e.notifyTimeMs > 0 ? e.notifyTimeMs
                    : e.createdAtMs;
            if (at < starts[0] || at >= windowEnd) continue;
            int idx = days - 1;
            for (int i = 0; i < days; i++) {
                long end = i + 1 < days ? starts[i + 1] : windowEnd;
                if (at >= starts[i] && at < end) { idx = i; break; }
            }
            out.get(idx).cents += Math.max(0, e.amountCents);
            out.get(idx).count++;
            any = true;
        }
        return any ? out : new ArrayList<>();
    }

    public static long maxCents(List<DayBucket> buckets) {
        long max = 0;
        if (buckets != null) {
            for (DayBucket b : buckets) max = Math.max(max, b.cents);
        }
        return max;
    }
}
