package com.phoneserver.app.core;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v5.2.0: 易支付（彩虹）compatible gateway core, pure Java.
 *
 * The phone itself becomes the epay gateway the shop already
 * knows how to talk to: the shop backend only needs 驱动=易支付，
 * API地址， 商户ID, 商户密钥， 支付类型. Signing follows the
 * public epay convention: sort params by name, drop sign /
 * sign_type / empty values, join k=v with &, append the merchant
 * key, MD5 hex lowercase.
 *
 * Orders get a unique payable amount (order money + a few cents
 * tail not used by any other pending order on that channel) so
 * the existing arrival-notification listener can match a payment
 * to exactly one order, same idea as the V免签 flow.
 */
public final class EpayCore {

    public static final String PATH_PREFIX = "/__epay";
    public static final String TYPE_ALIPAY = "alipay";
    public static final String TYPE_WXPAY = "wxpay";
    public static final long ORDER_TTL_MS = 15L * 60_000L;

    private EpayCore() { }

    public static String channelOfType(String type) {
        if (TYPE_ALIPAY.equals(type)) return PayWatchCore.CHANNEL_ALIPAY;
        if (TYPE_WXPAY.equals(type)) return PayWatchCore.CHANNEL_WECHAT;
        return "";
    }

    public static String typeOfChannel(String channel) {
        return PayWatchCore.CHANNEL_ALIPAY.equals(channel)
                ? TYPE_ALIPAY : TYPE_WXPAY;
    }

    // ---- signing ----

    public static String sign(Map<String, String> params, String key) {
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, String> e : params.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || v == null || v.isEmpty()) continue;
            if ("sign".equals(k) || "sign_type".equals(k)) continue;
            names.add(k);
        }
        Collections.sort(names);
        StringBuilder sb = new StringBuilder();
        for (String k : names) {
            if (sb.length() > 0) sb.append('&');
            sb.append(k).append('=').append(params.get(k));
        }
        sb.append(key == null ? "" : key);
        return md5Hex(sb.toString());
    }

    public static boolean verify(Map<String, String> params, String key) {
        String given = params.get("sign");
        if (given == null || given.isEmpty() || key == null
                || key.isEmpty()) return false;
        String expect = sign(params, key);
        // Constant-time-ish compare.
        if (expect.length() != given.length()) return false;
        int diff = 0;
        for (int i = 0; i < expect.length(); i++) {
            diff |= expect.charAt(i) ^ Character.toLowerCase(given.charAt(i));
        }
        return diff == 0;
    }

    public static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    // ---- form parsing / building ----

    public static Map<String, String> parseForm(String s) {
        Map<String, String> out = new LinkedHashMap<>();
        if (s == null || s.isEmpty()) return out;
        for (String pair : s.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            out.put(urlDecode(k), urlDecode(v));
        }
        return out;
    }

    public static String buildQuery(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(urlEncode(e.getKey())).append('=')
                    .append(urlEncode(e.getValue() == null
                            ? "" : e.getValue()));
        }
        return sb.toString();
    }

    public static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    public static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s == null ? "" : s;
        }
    }

    // ---- money ----

    /** "12.30" -> 1230 cents; -1 when unparseable / not positive. */
    public static long moneyToCents(String money) {
        if (money == null) return -1;
        String m = money.trim();
        if (!m.matches("\\d{1,9}(\\.\\d{1,2})?")) return -1;
        int dot = m.indexOf('.');
        long yuan = Long.parseLong(dot >= 0 ? m.substring(0, dot) : m);
        long cents = 0;
        if (dot >= 0) {
            String frac = m.substring(dot + 1);
            cents = Long.parseLong(frac) * (frac.length() == 1 ? 10 : 1);
        }
        long total = yuan * 100 + cents;
        return total > 0 ? total : -1;
    }

    public static String centsToMoney(long cents) {
        return (cents / 100) + "." + String.format("%02d",
                Math.abs(cents % 100));
    }

    /**
     * Unique payable cents: order cents plus the smallest tail
     * (0..99) not already used by a pending order on this
     * channel. -1 when every tail is taken (100 same-price
     * pending orders — practically never).
     */
    public static long allocatePayCents(long orderCents,
            List<Order> pending, String channel) {
        boolean[] used = new boolean[100];
        for (Order o : pending) {
            if (!channel.equals(o.channel)) continue;
            long tail = o.payCents - orderCents;
            if (tail >= 0 && tail < 100) used[(int) tail] = true;
            if (o.payCents >= orderCents
                    && o.payCents < orderCents + 100) {
                used[(int) (o.payCents - orderCents)] = true;
            }
        }
        // Prefer a small non-zero tail so the amount the buyer
        // pays is visibly unique; 0 only when nothing else free.
        for (int tail = 1; tail < 100; tail++) {
            if (!used[tail]) return orderCents + tail;
        }
        return used[0] ? -1 : orderCents;
    }

    // ---- order record ----

    public static final class Order {
        public String tradeNo = "";
        public String outTradeNo = "";
        public String type = "";
        public String channel = "";
        public String name = "";
        public long moneyCents;
        public long payCents;
        public String notifyUrl = "";
        public String returnUrl = "";
        public long createdAtMs;
        public boolean paid;
        public long paidAtMs;
        public boolean notified;

        public boolean expired(long nowMs) {
            return !paid && nowMs - createdAtMs > ORDER_TTL_MS;
        }

        /** One-line storage: tab separated, fields URL-encoded. */
        public String encode() {
            String[] f = {tradeNo, outTradeNo, type, channel, name,
                    String.valueOf(moneyCents),
                    String.valueOf(payCents), notifyUrl, returnUrl,
                    String.valueOf(createdAtMs),
                    paid ? "1" : "0", String.valueOf(paidAtMs),
                    notified ? "1" : "0"};
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < f.length; i++) {
                if (i > 0) sb.append('\t');
                sb.append(urlEncode(f[i]));
            }
            return sb.toString();
        }

        public static Order decode(String line) {
            if (line == null) return null;
            String[] f = line.split("\t", -1);
            if (f.length < 13) return null;
            try {
                Order o = new Order();
                o.tradeNo = urlDecode(f[0]);
                o.outTradeNo = urlDecode(f[1]);
                o.type = urlDecode(f[2]);
                o.channel = urlDecode(f[3]);
                o.name = urlDecode(f[4]);
                o.moneyCents = Long.parseLong(f[5]);
                o.payCents = Long.parseLong(f[6]);
                o.notifyUrl = urlDecode(f[7]);
                o.returnUrl = urlDecode(f[8]);
                o.createdAtMs = Long.parseLong(f[9]);
                o.paid = "1".equals(f[10]);
                o.paidAtMs = Long.parseLong(f[11]);
                o.notified = "1".equals(f[12]);
                return o.tradeNo.isEmpty() ? null : o;
            } catch (Exception e) {
                return null;
            }
        }
    }

    /** Signed notify/return params the shop verifies with the key. */
    public static Map<String, String> notifyParams(Order o, String pid,
            String key) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("pid", pid);
        p.put("trade_no", o.tradeNo);
        p.put("out_trade_no", o.outTradeNo);
        p.put("type", o.type);
        p.put("name", o.name);
        p.put("money", centsToMoney(o.moneyCents));
        p.put("trade_status", "TRADE_SUCCESS");
        p.put("sign", sign(p, key));
        p.put("sign_type", "MD5");
        return p;
    }

    /** Plain-language two-step status for the payment page. */
    public static String stepLine(boolean stepDone, String label) {
        return (stepDone ? "✓ " : "○ ") + label;
    }
}
