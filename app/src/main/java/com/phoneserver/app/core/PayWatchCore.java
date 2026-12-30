package com.phoneserver.app.core;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * V免签-style personal-QR auto confirmation, pure logic (v2.5.8).
 *
 * The phone watches WeChat / Alipay "money received" notifications,
 * parses channel + amount, and POSTs a signed callback to the site
 * running on this same phone. The shop matches the unique tail amount
 * (order price + 0.01..0.09) to the in-flight order and auto-delivers.
 *
 * Parsing is deliberately strict: only incoming-collection wording
 * triggers, spending / refunds / red packets / transfers never do.
 * A missed notification is recoverable by manual confirmation; a
 * false positive would deliver goods for money never received.
 */
public final class PayWatchCore {

    public static final String PKG_WECHAT = "com.tencent.mm";
    public static final String PKG_ALIPAY = "com.eg.android.AlipayGphone";

    public static final String CHANNEL_WECHAT = "wechat";
    public static final String CHANNEL_ALIPAY = "alipay";

    /** Callback endpoint path on the bound site. */
    public static final String CALLBACK_PATH = "/api/vmq_notify.php";

    private PayWatchCore() { }

    public static final class Receipt {
        public final String channel;     // wechat / alipay
        public final long amountCents;   // exact cents, never float

        public Receipt(String channel, long amountCents) {
            this.channel = channel;
            this.amountCents = amountCents;
        }

        public String amountYuan() {
            return formatCents(amountCents);
        }

        public String channelLabel() {
            return CHANNEL_ALIPAY.equals(channel) ? "支付宝" : "微信";
        }
    }

    public static String formatCents(long cents) {
        long yuan = cents / 100;
        long fen = Math.abs(cents % 100);
        return yuan + "." + (fen < 10 ? "0" : "") + fen;
    }

    // Wording that must never trigger, checked before anything else:
    // money going out, refunds coming back, red packets, transfers,
    // balance interest, bill reminders.
    private static final String[] EXCLUDE = {
            "支出", "付款成功", "你已付款", "已付款给", "支付成功",
            "消费", "扣款", "退款", "退回", "红包", "转账", "提现",
            "还款", "收益", "利息", "账单", "待付款", "未支付",
            "支付失败", "收款失败", "已取消", "工资", "报销",
    };

    // Incoming-collection wording. A receipt must contain one of
    // these AND a parseable amount.
    private static final String[] INCLUDE = {
            "收款", "收钱", "到账", "入账", "已收款", "成功收款",
            "收到付款", "付款到账", "钱已到账", "已到账", "收款到账",
            "到账提醒", "收款提醒", "入账提醒", "余额到账", "存入余额",
    };

    // Amount with an explicit currency marker: ¥0.01 / ￥10 / 0.01元 /
    // 人民币0.01. Bare numbers (times, counts, tail digits of a card)
    // are never taken as the amount.
    private static final Pattern AMOUNT = Pattern.compile(
            "(?:[¥￥]|人民币)\\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?)"
            + "|([0-9]{1,3}(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?)\\s*元"
            // v5.1.1: some vivo/WeChat wordings carry no currency
            // marker ("收款到账 0.01", "金额 0.01 已存入").
            + "|(?:收款|到账|入账|金额)[:：\\s]*([0-9]+\\.[0-9]{1,2})(?![0-9])"
            + "|(?:收款|到账|入账)[:：\\s]*([0-9]+)(?![0-9.])");

    /**
     * Parse one notification. Returns null when it is not a personal
     * QR collection receipt we should act on.
     */
    public static Receipt parse(String pkg, String title, String text) {
        String channel;
        if (PKG_WECHAT.equals(pkg)) {
            channel = CHANNEL_WECHAT;
        } else if (PKG_ALIPAY.equals(pkg)) {
            channel = CHANNEL_ALIPAY;
        } else {
            return null;
        }
        String all = ((title == null ? "" : title) + " "
                + (text == null ? "" : text)).trim();
        if (all.isEmpty()) return null;
        for (String bad : EXCLUDE) {
            if (all.contains(bad)) return null;
        }
        boolean incoming = false;
        for (String good : INCLUDE) {
            if (all.contains(good)) { incoming = true; break; }
        }
        if (!incoming) return null;
        Matcher m = AMOUNT.matcher(all);
        if (!m.find()) return null;
        String num = m.group(1) != null ? m.group(1)
                : m.group(2) != null ? m.group(2)
                : m.group(3) != null ? m.group(3) : m.group(4);
        long cents = parseCents(num);
        if (cents <= 0) return null;
        return new Receipt(channel, cents);
    }


    /** Why a notification was / was not taken as a receipt (v5.4.1). */
    public static final class Diagnosis {
        public final String code;    // ok/not_pay_app/empty/excluded/no_incoming/no_amount
        public final String reason;  // plain Chinese, no notification text
        public final Receipt receipt;
        Diagnosis(String code, String reason, Receipt receipt) {
            this.code = code; this.reason = reason; this.receipt = receipt;
        }
        public boolean ok() { return receipt != null; }
        /** Ordinary chat/marketing: heard, but not a parse failure. */
        public boolean ordinary() { return "no_incoming".equals(code); }
    }

    public static Diagnosis diagnose(String pkg, String title, String text) {
        String channel;
        if (PKG_WECHAT.equals(pkg)) channel = CHANNEL_WECHAT;
        else if (PKG_ALIPAY.equals(pkg)) channel = CHANNEL_ALIPAY;
        else return new Diagnosis("not_pay_app", "不是微信或支付宝的通知", null);
        String all = ((title == null ? "" : title) + " "
                + (text == null ? "" : text)).trim();
        if (all.isEmpty()) {
            return new Diagnosis("empty", "通知里没有文字，读不到金额", null);
        }
        for (String bad : EXCLUDE) {
            if (all.contains(bad)) {
                return new Diagnosis("excluded",
                        "这是支出/退款/红包/转账一类通知，不是收款到账，已忽略", null);
            }
        }
        boolean incoming = false;
        for (String good : INCLUDE) {
            if (all.contains(good)) { incoming = true; break; }
        }
        if (!incoming) {
            return new Diagnosis("no_incoming",
                    "普通消息，不是到账通知", null);
        }
        Matcher m = AMOUNT.matcher(all);
        if (!m.find()) {
            return new Diagnosis("no_amount",
                    "像是到账通知，但没读出金额，请检查到账通知是否完整显示", null);
        }
        String num = m.group(1) != null ? m.group(1)
                : m.group(2) != null ? m.group(2)
                : m.group(3) != null ? m.group(3) : m.group(4);
        long cents = parseCents(num);
        if (cents <= 0) {
            return new Diagnosis("no_amount",
                    "像是到账通知，但金额读不出来", null);
        }
        return new Diagnosis("ok", "已识别到账金额",
                new Receipt(channel, cents));
    }

    /** "1,234.5" -> 123450. Exact string math, no float. */
    public static long parseCents(String num) {
        if (num == null) return -1;
        String s = num.replace(",", "").trim();
        if (s.isEmpty()) return -1;
        int dot = s.indexOf('.');
        if (dot != s.lastIndexOf('.')) return -1;
        try {
            String whole = dot < 0 ? s : s.substring(0, dot);
            String frac = dot < 0 ? "00" : s.substring(dot + 1);
            if (whole.isEmpty() && dot < 0) return -1;
            if (frac.length() == 1) frac = frac + "0";
            if (frac.length() != 2 || !digits(frac)) return -1;
            if (!whole.isEmpty() && !digits(whole)) return -1;
            long yuan = whole.isEmpty() ? 0L : Long.parseLong(whole);
            if (yuan < 0) return -1;
            // Payment amounts are stored as integer fen. Use exact arithmetic:
            // malformed/oversized notifications must never wrap into a small,
            // apparently valid amount and accidentally match an order.
            return Math.addExact(Math.multiplyExact(yuan, 100L),
                    Long.parseLong(frac));
        } catch (NumberFormatException | ArithmeticException e) {
            return -1;
        }
    }

    private static boolean digits(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    // ---- signed callback ----

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Fresh shared secret the user pastes into the shop admin. */
    public static String generateSecret() {
        byte[] b = new byte[18];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder("vmq_");
        for (byte v : b) sb.append(String.format(Locale.US, "%02x", v));
        return sb.toString();
    }

    public static String generateNonce() {
        byte[] b = new byte[12];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte v : b) sb.append(String.format(Locale.US, "%02x", v));
        return sb.toString();
    }

    /** Canonical string both sides sign: channel|amountCents|ts|nonce. */
    public static String canonical(String channel, long amountCents,
                                   long timestampSec, String nonce) {
        return channel + "|" + amountCents + "|" + timestampSec + "|" + nonce;
    }

    public static String sign(String secret, String channel, long amountCents,
                              long timestampSec, String nonce) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(canonical(channel, amountCents,
                    timestampSec, nonce).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte v : raw) sb.append(String.format(Locale.US, "%02x", v));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Form body for the callback POST (values are URL-safe already). */
    public static String callbackBody(String secret, String channel,
                                      long amountCents, long timestampSec,
                                      String nonce, boolean test) {
        StringBuilder sb = new StringBuilder();
        sb.append("channel=").append(channel);
        sb.append("&amount=").append(formatCents(amountCents));
        sb.append("&amount_cents=").append(amountCents);
        sb.append("&timestamp=").append(timestampSec);
        sb.append("&nonce=").append(nonce);
        sb.append("&sign=").append(sign(secret, channel, amountCents,
                timestampSec, nonce));
        if (test) sb.append("&test=1");
        return sb.toString();
    }

    // ---- v2 signed callback (v3.5.0) ----
    // The legacy canonical string did not cover the test flag, so
    // a captured test callback could be flipped into a real one
    // (and a real one neutralised) without breaking the signature.
    // v2 signs channel|cents|ts|nonce|test|eventId. The nonce is
    // the stable outbox event id, so every retry of one receipt
    // is the same idempotent callback shop-side, while the
    // timestamp (and signature) is refreshed per attempt to stay
    // inside the shop's freshness window.
    //
    // Compatibility: shops installed from older templates verify
    // only the legacy form and answer bad_sign to v2; the sender
    // then retries once with the legacy body (same nonce), so an
    // already-running shop keeps auto-confirming after an APP
    // update. New templates verify v2 whenever event_id is sent.

    /** Canonical v2 string: covers the test flag and event id. */
    public static String canonicalV2(String channel, long amountCents,
                                     long timestampSec, String nonce,
                                     boolean test, String eventId) {
        return "v2|" + channel + "|" + amountCents + "|" + timestampSec
                + "|" + nonce + "|" + (test ? "1" : "0")
                + "|" + (eventId == null ? "" : eventId);
    }

    public static String signV2(String secret, String channel,
                                long amountCents, long timestampSec,
                                String nonce, boolean test,
                                String eventId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(canonicalV2(channel, amountCents,
                    timestampSec, nonce, test, eventId)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte v : raw) sb.append(String.format(Locale.US, "%02x", v));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** v2 form body: test is always sent (0/1) and signed. */
    public static String callbackBodyV2(String secret, String channel,
                                        long amountCents,
                                        long timestampSec, String nonce,
                                        boolean test, String eventId) {
        StringBuilder sb = new StringBuilder();
        sb.append("channel=").append(channel);
        sb.append("&amount=").append(formatCents(amountCents));
        sb.append("&amount_cents=").append(amountCents);
        sb.append("&timestamp=").append(timestampSec);
        sb.append("&nonce=").append(nonce);
        sb.append("&event_id=").append(eventId == null ? "" : eventId);
        sb.append("&test=").append(test ? "1" : "0");
        sb.append("&sign=").append(signV2(secret, channel, amountCents,
                timestampSec, nonce, test, eventId));
        return sb.toString();
    }

    /**
     * Dedupe key for the same receipt delivered twice by Android
     * (notification re-posted / grouped summary). Same channel+amount
     * inside a short window is one receipt; the shop side is also
     * idempotent by nonce and by order state.
     */
    public static String dedupeKey(Receipt r, long nowMs, long windowMs) {
        // Keep this public helper total: a bad caller-supplied window must
        // not throw ArithmeticException on the notification listener thread.
        long safeWindow = windowMs > 0 ? windowMs : 1L;
        return r.channel + "|" + r.amountCents + "|" + (nowMs / safeWindow);
    }

    // ---- v3 signed manual action (v3.6.0 workbench) ----
    // Confirm-to-order / reject from the APP workbench. The
    // action and the picked order number are inside the
    // signature, so a captured plain callback cannot be turned
    // into a manual confirm for a different order.

    public static String canonicalV3(String channel, long amountCents,
                                     long timestampSec, String nonce,
                                     boolean test, String eventId,
                                     String action, String orderNo) {
        return "v3|" + channel + "|" + amountCents + "|" + timestampSec
                + "|" + nonce + "|" + (test ? "1" : "0")
                + "|" + (eventId == null ? "" : eventId)
                + "|" + (action == null ? "" : action)
                + "|" + (orderNo == null ? "" : orderNo);
    }

    public static String signV3(String secret, String channel,
                                long amountCents, long timestampSec,
                                String nonce, boolean test,
                                String eventId, String action,
                                String orderNo) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(canonicalV3(channel, amountCents,
                    timestampSec, nonce, test, eventId, action, orderNo)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte v : raw) sb.append(String.format(Locale.US, "%02x", v));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Manual-action body; order_no is [A-Za-z0-9_-] by shop rules. */
    public static String manualBody(String secret, String channel,
                                    long amountCents, long timestampSec,
                                    String nonce, String eventId,
                                    String action, String orderNo) {
        String safeOrder = orderNo == null ? ""
                : orderNo.replaceAll("[^A-Za-z0-9_-]", "");
        StringBuilder sb = new StringBuilder();
        sb.append("channel=").append(channel);
        sb.append("&amount=").append(formatCents(amountCents));
        sb.append("&amount_cents=").append(amountCents);
        sb.append("&timestamp=").append(timestampSec);
        sb.append("&nonce=").append(nonce);
        sb.append("&event_id=").append(eventId == null ? "" : eventId);
        sb.append("&test=0");
        sb.append("&action=").append(action == null ? "" : action);
        sb.append("&order_no=").append(safeOrder);
        sb.append("&sign=").append(signV3(secret, channel, amountCents,
                timestampSec, nonce, false, eventId, action, safeOrder));
        return sb.toString();
    }
}
