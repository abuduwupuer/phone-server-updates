package com.phoneserver.app.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * v3.7.0 visitor identity trust model (V4.0 stage 4).
 *
 * Every tunnel visitor reaches the builtin engine from loopback,
 * so the socket address alone cannot tell visitors apart, and a
 * client-supplied X-Forwarded-For is worthless: anyone opening
 * the tunnel URL directly can write any IP into it (spoofing
 * REMOTE_ADDR in PHP, evading per-IP password throttling and
 * polluting shop logs / IP bans).
 *
 * Trust rules, in order:
 *  1. Non-loopback socket (LAN direct): the socket address IS
 *     the visitor. All forwarded headers are ignored.
 *  2. Loopback + a valid Worker marker: the user's own
 *     Cloudflare Worker (deployed by the app on domain sync)
 *     strips every client-supplied forwarded/visitor header,
 *     then sets X-PhoneServer-Visitor to Cloudflare's
 *     cf-connecting-ip and signs it with a per-install secret
 *     only the app and the Worker know
 *     (X-PhoneServer-Visitor-Sig = HMAC-SHA256(secret, ip)).
 *     A direct-tunnel client cannot forge the signature, so
 *     this IP is the real visitor.
 *  3. Loopback without a valid marker (direct free-tunnel URL,
 *     or a Worker not yet re-synced after the upgrade): the
 *     visitor is UNKNOWN. Client X-Forwarded-For / X-Real-IP /
 *     X-Forwarded-Host are ignored and never reach PHP/Java.
 *     Rate limits fall back to one shared tunnel bucket.
 *  4. Loopback with a loopback Host and no forwarded headers:
 *     the phone itself (owner preview, the app's own payment
 *     callback). Counted as local, not external.
 *
 * X-Forwarded-Proto from loopback is still honoured for scheme
 * detection only: the tunnel process itself sets it
 * (tunnelmole/cloudflared overwrite it), and a spoofed scheme
 * cannot impersonate another visitor. It never affects
 * identity or rate limits.
 */
public final class VisitorCore {

    private VisitorCore() { }

    public static final String VISITOR_HEADER = "x-phoneserver-visitor";
    public static final String VISITOR_SIG_HEADER =
            "x-phoneserver-visitor-sig";

    public enum Source {
        /** Phone itself via loopback Host. */
        LOCAL,
        /** LAN device, socket address is real. */
        LAN,
        /** Own-domain Worker, signature verified: real IP known. */
        WORKER,
        /** Direct tunnel URL: real IP unknown, XFF untrusted. */
        TUNNEL
    }

    public static final class Visitor {
        public final Source source;
        /** Real visitor IP, or "" when unknown (TUNNEL). */
        public final String ip;
        /** Rate-limit bucket key. */
        public final String gateKey;
        /** Failed-password allowance per minute for this bucket. */
        public final int authMaxFails;

        Visitor(Source source, String ip, String gateKey,
                int authMaxFails) {
            this.source = source;
            this.ip = ip;
            this.gateKey = gateKey;
            this.authMaxFails = authMaxFails;
        }

        public boolean external() {
            return source != Source.LOCAL;
        }

        /** REMOTE_ADDR for PHP/Java: real IP when known, else
            loopback (never a client-claimed address). */
        public String remoteAddr(String socketRemote) {
            if (!ip.isEmpty()) return ip;
            return socketRemote == null || socketRemote.isEmpty()
                    ? "127.0.0.1" : socketRemote;
        }
    }

    public static boolean isLoopback(String remote) {
        if (remote == null) return false;
        String r = remote.trim();
        return r.equals("127.0.0.1") || r.startsWith("127.")
                || r.equals("::1") || r.equals("0:0:0:0:0:0:0:1");
    }

    /** Plausible IPv4/IPv6 literal (no hostnames, no junk). */
    public static boolean isIpLiteral(String s) {
        if (s == null) return false;
        String v = s.trim();
        if (v.length() < 3 || v.length() > 45) return false;
        if (!v.matches("[0-9a-fA-F.:]+")) return false;
        if (v.contains(":")) return v.contains("::")
                || v.split(":").length >= 3;
        String[] parts = v.split("\\.");
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return false;
            try {
                int n = Integer.parseInt(p);
                if (n < 0 || n > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /** HMAC-SHA256 hex of the visitor IP under the install secret. */
    public static String sign(String secret, String ip) {
        if (secret == null || secret.isEmpty() || ip == null) {
            return "";
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            byte[] raw = mac.doFinal(
                    ip.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : raw) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    static boolean signatureOk(String secret, String ip, String sig) {
        if (secret == null || secret.isEmpty()
                || sig == null || sig.isEmpty()) return false;
        String expected = sign(secret, ip);
        if (expected.isEmpty()) return false;
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sig.trim().toLowerCase(Locale.ROOT)
                        .getBytes(StandardCharsets.UTF_8));
    }

    private static String header(Map<String, String> headers,
                                 String name) {
        if (headers == null) return "";
        String v = headers.get(name);
        return v == null ? "" : v.trim();
    }

    private static boolean loopbackHost(String host) {
        if (host == null || host.isEmpty()) return true;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            h = end > 0 ? h.substring(1, end) : h;
        } else {
            int colon = h.indexOf(':');
            if (colon > 0) h = h.substring(0, colon);
        }
        return h.equals("localhost") || isLoopback(h);
    }

    /**
     * Resolve who this request really is. {@code headers} keys
     * are lower-case (the engine's parser normalises them);
     * {@code secret} is the per-install Worker secret, "" when
     * no fixed domain was ever synced.
     */
    public static Visitor resolve(String socketRemote,
                                  Map<String, String> headers,
                                  String secret) {
        String remote = socketRemote == null ? "" : socketRemote.trim();
        if (!isLoopback(remote)) {
            String ip = isIpLiteral(remote) ? remote : "";
            return new Visitor(Source.LAN, ip,
                    "lan:" + (ip.isEmpty() ? remote : ip), 20);
        }
        String claimed = header(headers, VISITOR_HEADER);
        String sig = header(headers, VISITOR_SIG_HEADER);
        if (isIpLiteral(claimed)
                && signatureOk(secret, claimed, sig)) {
            return new Visitor(Source.WORKER, claimed,
                    "visitor:" + claimed, 20);
        }
        // Local = phone itself: loopback Host and the request did
        // not come through any proxy hop. A tunnel request always
        // carries the public Host (and usually forwarded headers),
        // so it can never pose as local to dodge limits/counts.
        boolean forwarded = !header(headers, "x-forwarded-for").isEmpty()
                || !header(headers, "x-forwarded-host").isEmpty()
                || !header(headers, "x-real-ip").isEmpty()
                || !claimed.isEmpty();
        if (!forwarded && loopbackHost(header(headers, "host"))) {
            return new Visitor(Source.LOCAL, "127.0.0.1",
                    "local", 60);
        }
        return new Visitor(Source.TUNNEL, "", "tunnel:shared", 60);
    }

    /** Headers a client must never inject into PHP/Java. */
    public static boolean isSpoofableHeader(String lowerName) {
        return lowerName.equals("x-forwarded-for")
                || lowerName.equals("x-forwarded-host")
                || lowerName.equals("x-real-ip")
                || lowerName.equals(VISITOR_HEADER)
                || lowerName.equals(VISITOR_SIG_HEADER)
                || lowerName.equals("cf-connecting-ip");
    }

    /**
     * Payment-callback attempts allowed per minute for this
     * visitor. The app's own callback arrives LOCAL and keeps a
     * high cap (runaway guard only); a known external visitor
     * gets a small budget (a real shop callback never comes
     * from a browser); unknown tunnel visitors share one bucket
     * so flooding the callback cannot burn PHP workers.
     */
    public static int callbackMaxPerMinute(Visitor v) {
        if (v == null) return 60;
        switch (v.source) {
            case LOCAL: return 600;
            case TUNNEL: return 60;
            default: return 30;
        }
    }

    public static boolean isPayCallbackPath(String rawPath) {
        String path = VisitStatsCore.pathOnly(rawPath)
                .toLowerCase(Locale.ROOT);
        return path.equals(VisitStatsCore.PAY_CALLBACK_PATH)
                || path.endsWith(VisitStatsCore.PAY_CALLBACK_PATH);
    }
}
