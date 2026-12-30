package com.phoneserver.app.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Persistent payment-callback outbox, pure logic (v3.5.0, V4.0
 * stage-1 P0 reliability).
 *
 * Before this, a collection notification lived only in a bare
 * thread: three quick retries, then the event was gone if the
 * process died, the site was down, or the shop rejected the
 * callback. Worse, dedupe was channel+amount inside 90 seconds,
 * so two real payments of the same amount in quick succession
 * could see the second one silently dropped.
 *
 * Now every receipt is first written to a durable outbox (the
 * Android side owns the file; this class owns identity, states,
 * backoff and the on-disk line format):
 *
 *  - Event identity is derived from channel + amount + the
 *    notification's own post time + its Android notification
 *    key, so the same notification re-posted by the system maps
 *    to the same event, while a second real payment (new
 *    notification, even for the identical amount seconds later)
 *    is a different event and is never deduped away.
 *  - The event id doubles as the callback nonce, so retries
 *    across process death stay idempotent on the shop side
 *    (its nonce table answers "duplicate" instead of matching
 *    a second order).
 *  - States: PENDING (waiting / backing off) -> SENDING ->
 *    DONE (shop confirmed), MANUAL (shop processed it but did
 *    not match an order; nonce is burned shop-side, a human
 *    must confirm in the shop admin), FAILED (retry budget
 *    exhausted; kept for the manual "retry now" entry).
 *  - Retryable failures back off exponentially with a cap and
 *    a hard attempt budget, after which the event waits for a
 *    human instead of spinning forever.
 */
public final class PayOutboxCore {

    public enum State { PENDING, SENDING, DONE, FAILED, MANUAL, RESOLVED }

    /** What one callback attempt's shop response means. */
    public enum Outcome {
        /** Shop matched and auto-confirmed (or had already). */
        CONFIRMED,
        /** Shop processed it, no order matched: human needed. */
        MANUAL,
        /** Not processed (or unknown): safe to retry later. */
        RETRYABLE
    }

    /** Hard retry budget before an event waits for a human. */
    public static final int MAX_ATTEMPTS = 28;
    /** A SENDING event older than this is assumed crashed. */
    public static final long SENDING_STALE_MS = 120_000L;
    /** Terminal events kept on disk for the manual-entry list. */
    public static final int MAX_TERMINAL_KEPT = 100;

    private PayOutboxCore() { }

    public static final class Event {
        public String id;
        public String channel;
        public long amountCents;
        public long notifyTimeMs;
        public long createdAtMs;
        public int attempts;
        public long nextRetryAtMs;
        public State state = State.PENDING;
        public String lastError = "";
        /** Shop confirmed (for DONE): counts toward today. */
        public boolean confirmed;
        /** Terminal notification + record already emitted. */
        public boolean notified;
        /** "still retrying" warning already emitted. */
        public boolean warned;
        public String kind = "";      // order / recharge / ""
        public String orderNo = "";
        public String message = "";   // human result line
        // v3.6.0 manual workbench (stage 2). reason: unmatched /
        // ambiguous / late / deliver_failed / failed / rejected /
        // manual_confirmed / "". candidates: comma-joined order
        // numbers the shop says could be this money (ambiguous /
        // late). audit: append-only human trail, one entry per
        // line, so confirm/reject/resend leave a record.
        // resendCount: MANUAL resends use a fresh shop nonce
        // (id + "r" + count) because the original nonce is burned
        // shop-side as unmatched; FAILED resends keep the nonce.
        public String reason = "";
        public String candidates = "";
        public String audit = "";
        public int resendCount = 0;

        /** Shop nonce for the next callback attempt. */
        public String nonce() {
            return resendCount <= 0 ? id : id + "r" + resendCount;
        }

        public boolean needsManual() {
            return state == State.MANUAL || state == State.FAILED;
        }

        public void addAudit(String entry, long nowMs) {
            String line = nowMs + " " + (entry == null ? "" : entry.trim());
            audit = audit == null || audit.isEmpty()
                    ? line : audit + "\n" + line;
            // Keep the trail bounded but never drop the newest.
            String[] lines = audit.split("\n");
            if (lines.length > 20) {
                StringBuilder sb = new StringBuilder();
                for (int i = lines.length - 20; i < lines.length; i++) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(lines[i]);
                }
                audit = sb.toString();
            }
        }

        public boolean terminal() {
            return state == State.DONE || state == State.FAILED
                    || state == State.MANUAL || state == State.RESOLVED;
        }

        public String channelLabel() {
            return PayWatchCore.CHANNEL_ALIPAY.equals(channel)
                    ? "支付宝" : "微信";
        }

        public String amountYuan() {
            return PayWatchCore.formatCents(amountCents);
        }
    }

    /**
     * Stable event id for one notification. Same notification
     * re-posted (same key + post time) -> same id. A different
     * notification for the same amount -> different id, so real
     * same-amount payments are never merged. When the caller
     * has no notification key/time (legacy path), the receive
     * time the caller passes still separates distinct events.
     */
    public static String eventId(String channel, long amountCents,
                                 long notifyTimeMs, String notifKey) {
        String material = channel + "|" + amountCents + "|"
                + notifyTimeMs + "|" + (notifKey == null ? "" : notifKey);
        try {
            byte[] raw = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                sb.append(String.format(Locale.US, "%02x", raw[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            // SHA-256 is guaranteed on Android/JVM; never throw on
            // the notification path.
            return Integer.toHexString(material.hashCode());
        }
    }

    public static Event newEvent(String channel, long amountCents,
                                 long notifyTimeMs, String notifKey,
                                 long nowMs) {
        Event e = new Event();
        e.id = eventId(channel, amountCents, notifyTimeMs, notifKey);
        e.channel = channel;
        e.amountCents = amountCents;
        e.notifyTimeMs = notifyTimeMs;
        e.createdAtMs = nowMs;
        e.attempts = 0;
        e.nextRetryAtMs = nowMs;
        e.state = State.PENDING;
        return e;
    }

    /**
     * Backoff after the n-th failed attempt (1-based):
     * 5s, 10s, 20s, ... doubling to a 30-minute cap. With
     * MAX_ATTEMPTS the whole budget spans a few hours, long
     * enough for the site / phone to come back, short enough
     * that a human entry appears the same day.
     */
    // v5.1.1: fast early retries. The old 5s-doubling schedule
    // reached minutes within a few transient failures (PHP busy
    // serving the checkout page), so a paid order could sit
    // unconfirmed for 10 minutes. Now the first minute retries
    // every few seconds, then stretches out; budget raised so
    // total coverage stays hours.
    private static final long[] BACKOFF_MS = {
            1_000L, 2_000L, 3_000L, 5_000L, 8_000L, 13_000L,
            21_000L, 34_000L, 55_000L, 90_000L, 150_000L,
            240_000L, 300_000L};
    public static long backoffMs(int failedAttempts) {
        if (failedAttempts <= 0) return 0;
        return BACKOFF_MS[Math.min(failedAttempts - 1,
                BACKOFF_MS.length - 1)];
    }

    /** Due to be (re)sent at {@code nowMs}? */
    public static boolean isDue(Event e, long nowMs) {
        if (e == null) return false;
        if (e.state == State.PENDING) return nowMs >= e.nextRetryAtMs;
        // Crashed mid-send (process death): reclaim after a grace
        // period. The shop nonce makes the resend idempotent.
        if (e.state == State.SENDING) {
            return nowMs - e.nextRetryAtMs >= SENDING_STALE_MS;
        }
        return false;
    }

    /** Earliest time any event becomes due, or -1 when none wait. */
    public static long nextDueAtMs(List<Event> events, long nowMs) {
        long best = -1;
        for (Event e : events) {
            long at;
            if (e.state == State.PENDING) {
                at = Math.max(e.nextRetryAtMs, nowMs);
            } else if (e.state == State.SENDING) {
                at = Math.max(e.nextRetryAtMs + SENDING_STALE_MS, nowMs);
            } else {
                continue;
            }
            if (best < 0 || at < best) best = at;
        }
        return best;
    }

    /** Mark an event as being sent; persisted before the POST. */
    public static void markSending(Event e, long nowMs) {
        e.state = State.SENDING;
        // nextRetryAtMs doubles as "sending since" for stale
        // reclaim while in SENDING.
        e.nextRetryAtMs = nowMs;
    }

    /**
     * Apply one attempt's outcome. Returns the new state.
     * RETRYABLE consumes one attempt; exhausting the budget
     * lands in FAILED (manual retry entry), never drops.
     */
    public static State applyOutcome(Event e, Outcome outcome,
                                     String message, long nowMs) {
        e.message = message == null ? "" : message;
        switch (outcome) {
            case CONFIRMED:
                e.state = State.DONE;
                e.confirmed = true;
                e.lastError = "";
                break;
            case MANUAL:
                e.state = State.MANUAL;
                e.lastError = e.message;
                break;
            default:
                e.attempts++;
                e.lastError = e.message;
                if (e.attempts >= MAX_ATTEMPTS) {
                    e.state = State.FAILED;
                    if (e.reason == null || e.reason.isEmpty()) {
                        e.reason = "failed";
                    }
                } else {
                    e.state = State.PENDING;
                    e.nextRetryAtMs = nowMs + backoffMs(e.attempts);
                }
                break;
        }
        return e.state;
    }

    /**
     * Defer without consuming an attempt (site not running yet,
     * secret not configured): the event simply waits.
     */
    public static void defer(Event e, String reason, long nowMs,
                             long delayMs) {
        e.state = State.PENDING;
        e.lastError = reason == null ? "" : reason;
        e.nextRetryAtMs = nowMs + Math.max(1_000L, delayMs);
    }

    /** Manual retry entry: FAILED (or MANUAL) back to PENDING. */
    public static void requeue(Event e, long nowMs) {
        e.state = State.PENDING;
        e.attempts = 0;
        e.nextRetryAtMs = nowMs;
        e.notified = false;
        e.warned = false;
    }

    /**
     * Workbench resend (v3.6.0). MANUAL means the shop already
     * recorded this nonce as unmatched/ambiguous/late/failed, so
     * resending the same nonce would only bounce off its
     * duplicate table: use a fresh nonce so the shop re-matches
     * (e.g. the order was created after the money arrived).
     * FAILED means delivery is unknown (network), so the nonce
     * MUST stay the same or a lost-but-matched callback could
     * match a second same-amount order.
     */
    public static void resend(Event e, long nowMs) {
        boolean freshNonce = e.state == State.MANUAL;
        if (freshNonce) e.resendCount++;
        e.addAudit(freshNonce
                ? "人工重发（新编号重新匹配，第 " + e.resendCount + " 次）"
                : "人工重发（原编号，防重复确认）", nowMs);
        requeue(e, nowMs);
    }

    /** Workbench: human picked an order and shop confirmed it. */
    public static void resolveConfirmed(Event e, String orderNo,
                                        long nowMs) {
        e.state = State.RESOLVED;
        e.confirmed = true;
        e.orderNo = orderNo == null ? "" : orderNo;
        e.reason = "manual_confirmed";
        e.message = "已人工确认到订单 " + e.orderNo;
        e.lastError = "";
        e.addAudit("人工选订单确认：" + e.orderNo, nowMs);
    }

    /** Workbench: human rejected (not our money / refunded...). */
    public static void resolveRejected(Event e, long nowMs) {
        e.state = State.RESOLVED;
        e.confirmed = false;
        e.reason = "rejected";
        e.message = "已人工驳回（不确认任何订单）";
        e.lastError = "";
        e.addAudit("人工驳回", nowMs);
    }

    /** Plain-Chinese label for a manual reason. */
    public static String reasonLabel(String reason) {
        if (reason == null) return "";
        switch (reason) {
            case "ambiguous": return "有多个同金额订单，分不清是哪一笔";
            case "late": return "订单尾数已过期才到账（迟付）";
            case "deliver_failed": return "匹配到订单但发卡/入账失败";
            case "unmatched": return "商城没匹配到订单";
            case "failed": return "多次重试没连上商城";
            case "rejected": return "已人工驳回";
            case "manual_confirmed": return "已人工确认";
            default: return "";
        }
    }

    /**
     * Reason code from a shop response body, "" when none.
     * Ambiguous/late carry candidate order numbers so the
     * workbench can offer a pick instead of blind typing.
     */
    public static String reasonOf(String resp) {
        if (resp == null) return "";
        if (resp.contains("\"reason\":\"ambiguous\"")
                || resp.contains("\"reason\": \"ambiguous\"")) {
            return "ambiguous";
        }
        if (resp.contains("\"reason\":\"late\"")
                || resp.contains("\"reason\": \"late\"")) {
            return "late";
        }
        if (resp.contains("deliver_failed")) return "deliver_failed";
        if (resp.contains("\"matched\":false")
                || resp.contains("\"matched\": false")) {
            return "unmatched";
        }
        return "";
    }

    /** Candidate order numbers from "candidates":["A","B"]. */
    public static String candidatesOf(String resp) {
        if (resp == null) return "";
        int i = resp.indexOf("\"candidates\"");
        if (i < 0) return "";
        int open = resp.indexOf('[', i);
        int close = open < 0 ? -1 : resp.indexOf(']', open);
        if (open < 0 || close < 0) return "";
        String inside = resp.substring(open + 1, close);
        StringBuilder sb = new StringBuilder();
        for (String part : inside.split(",")) {
            String v = part.trim().replace("\"", "");
            if (!v.isEmpty() && v.matches("[A-Za-z0-9_-]+")) {
                if (sb.length() > 0) sb.append(',');
                sb.append(v);
            }
        }
        return sb.toString();
    }

    /**
     * Classify a shop callback response body. Unknown / empty /
     * error bodies are RETRYABLE: the nonce is stable, so a
     * resend can only ever get the shop's duplicate answer,
     * never a double delivery.
     */
    public static Outcome classify(String resp) {
        if (resp == null) return Outcome.RETRYABLE;
        if (PayQrCore.isDuplicateResponse(resp)) {
            // Same event already processed shop-side.
            return resp.contains("\"matched\":true")
                    || resp.contains("\"matched\": true")
                    ? Outcome.CONFIRMED : Outcome.MANUAL;
        }
        if (PayQrCore.isAutoConfirmedResponse(resp)) {
            return Outcome.CONFIRMED;
        }
        if (resp.contains("\"matched\":false")
                || resp.contains("\"matched\": false")
                || resp.contains("deliver_failed")) {
            // Shop recorded the nonce as unmatched/failed; a
            // resend would only bounce off the duplicate table.
            return Outcome.MANUAL;
        }
        // bad_sign / vmq_disabled / stale / bad_params / anything
        // else: not recorded shop-side, retry after backoff (the
        // user may fix the secret / switch meanwhile).
        return Outcome.RETRYABLE;
    }

    // ---- on-disk line format (one event per line) ----
    // v1|id|channel|cents|notifyMs|createdMs|attempts|nextRetryMs|
    // state|confirmed|notified|warned|kind|orderNo|b64(message)|
    // b64(lastError)
    // v2 = v1 fields + |reason|candidates|resendCount|b64(audit)
    // (v3.6.0 workbench). v1 lines from 3.5.0 still decode.

    public static String encode(List<Event> events) {
        StringBuilder sb = new StringBuilder();
        for (Event e : events) {
            sb.append("v2|").append(e.id)
                    .append('|').append(e.channel)
                    .append('|').append(e.amountCents)
                    .append('|').append(e.notifyTimeMs)
                    .append('|').append(e.createdAtMs)
                    .append('|').append(e.attempts)
                    .append('|').append(e.nextRetryAtMs)
                    .append('|').append(e.state.name())
                    .append('|').append(e.confirmed ? '1' : '0')
                    .append('|').append(e.notified ? '1' : '0')
                    .append('|').append(e.warned ? '1' : '0')
                    .append('|').append(safe(e.kind))
                    .append('|').append(safe(e.orderNo))
                    .append('|').append(b64(e.message))
                    .append('|').append(b64(e.lastError))
                    .append('|').append(safe(e.reason))
                    .append('|').append(safe(e.candidates))
                    .append('|').append(e.resendCount)
                    .append('|').append(b64(e.audit))
                    .append('\n');
        }
        return sb.toString();
    }

    /** Tolerant decode: bad lines are skipped, never fatal. */
    public static List<Event> decode(String text) {
        List<Event> out = new ArrayList<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            Event e = decodeLine(line.trim());
            if (e != null) out.add(e);
        }
        return out;
    }

    private static Event decodeLine(String line) {
        if (line.isEmpty()) return null;
        String[] p = line.split("\\|", -1);
        if (p.length < 16 || !("v1".equals(p[0]) || "v2".equals(p[0]))) return null;
        try {
            Event e = new Event();
            e.id = p[1];
            e.channel = p[2];
            e.amountCents = Long.parseLong(p[3]);
            e.notifyTimeMs = Long.parseLong(p[4]);
            e.createdAtMs = Long.parseLong(p[5]);
            e.attempts = Integer.parseInt(p[6]);
            e.nextRetryAtMs = Long.parseLong(p[7]);
            e.state = State.valueOf(p[8]);
            e.confirmed = "1".equals(p[9]);
            e.notified = "1".equals(p[10]);
            e.warned = "1".equals(p[11]);
            e.kind = p[12];
            e.orderNo = p[13];
            e.message = unb64(p[14]);
            e.lastError = unb64(p[15]);
            if (p.length >= 20) {
                e.reason = p[16];
                e.candidates = p[17];
                try { e.resendCount = Integer.parseInt(p[18]); }
                catch (Exception ignored) { e.resendCount = 0; }
                e.audit = unb64(p[19]);
            }
            if (e.id.isEmpty() || e.amountCents <= 0) return null;
            return e;
        } catch (Exception bad) {
            return null;
        }
    }

    /**
     * Bound the file: every non-terminal event is kept forever
     * (money must not fall out of the queue); terminal events
     * keep only the newest {@link #MAX_TERMINAL_KEPT}.
     */
    public static List<Event> prune(List<Event> events) {
        int terminal = 0;
        for (Event e : events) if (e.terminal()) terminal++;
        if (terminal <= MAX_TERMINAL_KEPT) return events;
        // Events are appended in arrival order; drop oldest
        // terminal ones first.
        int drop = terminal - MAX_TERMINAL_KEPT;
        List<Event> out = new ArrayList<>();
        for (Event e : events) {
            if (e.terminal() && drop > 0) {
                drop--;
                continue;
            }
            out.add(e);
        }
        return out;
    }

    // ---- v3.7.0 收款中心统计 (real outbox numbers) ----

    /**
     * Live counts from the durable outbox, for the payment
     * centre statistics block. Every number is a count of
     * real recorded receipts in that state right now - never
     * an estimate. 待匹配 = shop processed but matched no
     * order (MANUAL); 回调失败 = retry budget exhausted
     * (FAILED); 异常 = both together (needs a human);
     * 等待确认 = still retrying automatically.
     */
    public static final class Stats {
        public int waiting;       // PENDING + SENDING
        public int manual;        // MANUAL 待匹配/待人工
        public int failed;        // FAILED 回调失败
        public int doneKept;      // DONE still on disk
        public int manualResolved; // RESOLVED via workbench confirm
        public long waitingCents;
        public long manualCents;
        public long failedCents;

        public int anomaly() { return manual + failed; }
        public long anomalyCents() {
            return manualCents + failedCents;
        }
    }

    public static Stats stats(List<Event> events) {
        Stats st = new Stats();
        if (events == null) return st;
        for (Event e : events) {
            if (e == null) continue;
            switch (e.state) {
                case PENDING:
                case SENDING:
                    st.waiting++;
                    st.waitingCents += e.amountCents;
                    break;
                case MANUAL:
                    st.manual++;
                    st.manualCents += e.amountCents;
                    break;
                case FAILED:
                    st.failed++;
                    st.failedCents += e.amountCents;
                    break;
                case DONE:
                    st.doneKept++;
                    break;
                case RESOLVED:
                    if (e.confirmed) st.manualResolved++;
                    break;
                default:
                    break;
            }
        }
        return st;
    }

    /**
     * Statistics block text for the payment centre. Today
     * totals come from PayQrCore.Today (auto-confirmed only,
     * with the channel split when it covers every receipt);
     * the rest is the live outbox state. Listening status is
     * composed by the UI from real phone state and appended.
     */
    public static String statsText(PayQrCore.Today today,
                                   Stats st) {
        StringBuilder sb = new StringBuilder();
        sb.append("今日自动确认：").append(today.count)
                .append(" 笔，共 ¥").append(today.amountYuan());
        if (today.count > 0 && today.channelSplitComplete()) {
            sb.append("\n其中微信 ").append(today.wechatCount)
                    .append(" 笔 ¥")
                    .append(PayWatchCore.formatCents(
                            today.wechatCents))
                    .append("，支付宝 ").append(today.alipayCount)
                    .append(" 笔 ¥")
                    .append(PayWatchCore.formatCents(
                            today.alipayCents));
        } else if (today.count > 0) {
            sb.append("（分渠道统计从本次更新后开始记）");
        }
        sb.append("\n待匹配（商城没匹配到订单）：")
                .append(st.manual).append(" 笔");
        if (st.manual > 0) {
            sb.append("，共 ¥").append(
                    PayWatchCore.formatCents(st.manualCents));
        }
        sb.append("\n回调失败（多次重试没连上商城）：")
                .append(st.failed).append(" 笔");
        if (st.failed > 0) {
            sb.append("，共 ¥").append(
                    PayWatchCore.formatCents(st.failedCents));
        }
        sb.append("\n异常待处理合计：").append(st.anomaly())
                .append(" 笔");
        if (st.manualResolved > 0) {
            sb.append("\n已人工确认（不算进上面的自动确认）：")
                    .append(st.manualResolved).append(" 笔");
        }
        sb.append("\n等待自动确认：").append(st.waiting)
                .append(" 笔");
        if (st.waiting > 0) {
            sb.append("，共 ¥").append(
                    PayWatchCore.formatCents(st.waitingCents));
        }
        return sb.toString();
    }

    private static String safe(String s) {
        if (s == null) return "";
        return s.replace('|', ' ').replace('\n', ' ').trim();
    }

    private static String b64(String s) {
        if (s == null || s.isEmpty()) return "";
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String unb64(String s) {
        if (s == null || s.isEmpty()) return "";
        try {
            return new String(Base64.getUrlDecoder().decode(s),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
