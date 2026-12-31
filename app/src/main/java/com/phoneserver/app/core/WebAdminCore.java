package com.phoneserver.app.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local web-admin core (pure logic, desktop-testable): login-token issue /
 * verification, brute-force lockout, status & log JSON, and the admin page
 * HTML itself.
 *
 * The app layer owns the socket: it should bind 127.0.0.1 only (this page
 * controls the server), route GET / to {@link #renderLoginPage} or
 * {@link #renderDashboard}, POST /login to {@link TokenManager#check},
 * and GET /api/status + /api/logs to the JSON builders, always sending
 * {@link #securityHeaders()}. Nothing here opens a port by itself.
 *
 * Tokens are random 256-bit values; only their SHA-256 hash is kept, so a
 * leaked settings file does not hand out a working login.
 */
public final class WebAdminCore {

    private WebAdminCore() { }

    // ------------------------------------------------------------------
    // Tokens
    // ------------------------------------------------------------------

    private static final SecureRandom RANDOM = new SecureRandom();

    /** New random token (base64url, 43 chars). Show/store hash only. */
    public static String generateToken() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public static String hashToken(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(
                    (token == null ? "" : token).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Constant-time check of a presented token against a stored hash. */
    public static boolean verifyToken(String presented, String storedHash) {
        if (presented == null || presented.isEmpty()
                || storedHash == null || storedHash.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                hashToken(presented).getBytes(StandardCharsets.UTF_8),
                storedHash.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * One active session token with expiry. The app creates a session
     * after the user proves the admin password in-app (or enters the
     * one-time code shown in the app), hands the raw token to the browser
     * as a cookie, and checks it on every request.
     */
    public static final class TokenManager {
        private String storedHash = "";
        private long expiresAtMs = 0;

        /** Issue a fresh token; any previous one stops working. */
        public synchronized String issue(long ttlMs, long nowMs) {
            String raw = generateToken();
            storedHash = hashToken(raw);
            expiresAtMs = nowMs + Math.max(60_000L, ttlMs);
            return raw;
        }

        public synchronized boolean check(String presented, long nowMs) {
            if (nowMs > expiresAtMs) return false;
            return verifyToken(presented, storedHash);
        }

        public synchronized void revoke() {
            storedHash = "";
            expiresAtMs = 0;
        }

        public synchronized boolean hasSession(long nowMs) {
            return !storedHash.isEmpty() && nowMs <= expiresAtMs;
        }
    }

    /** Failed-login lockout: after maxAttempts, refuse for lockMs. */
    public static final class LoginGuard {
        private final int maxAttempts;
        private final long lockMs;
        private int failures = 0;
        private long lockedUntilMs = 0;

        public LoginGuard(int maxAttempts, long lockMs) {
            this.maxAttempts = Math.max(1, maxAttempts);
            this.lockMs = Math.max(1_000L, lockMs);
        }

        public synchronized boolean isLocked(long nowMs) {
            return nowMs < lockedUntilMs;
        }

        public synchronized long lockedRemainingMs(long nowMs) {
            return Math.max(0, lockedUntilMs - nowMs);
        }

        /** Record a failure; returns true when this failure triggered a lock. */
        public synchronized boolean recordFailure(long nowMs) {
            failures++;
            if (failures >= maxAttempts) {
                lockedUntilMs = nowMs + lockMs;
                failures = 0;
                return true;
            }
            return false;
        }

        public synchronized void recordSuccess() {
            failures = 0;
            lockedUntilMs = 0;
        }
    }

    // ------------------------------------------------------------------
    // Request helpers for the app layer
    // ------------------------------------------------------------------

    /** Extract "Bearer xxx" from an Authorization header, or null. */
    public static String parseBearer(String authorizationHeader) {
        if (authorizationHeader == null) return null;
        String h = authorizationHeader.trim();
        if (h.length() > 7 && h.substring(0, 7).equalsIgnoreCase("Bearer ")) {
            String token = h.substring(7).trim();
            return token.isEmpty() ? null : token;
        }
        return null;
    }

    /** Read one cookie value from a Cookie header, or null. */
    public static String cookieValue(String cookieHeader, String name) {
        if (cookieHeader == null || name == null) return null;
        for (String part : cookieHeader.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq > 0 && p.substring(0, eq).trim().equals(name)) {
                String v = p.substring(eq + 1).trim();
                return v.isEmpty() ? null : v;
            }
        }
        return null;
    }

    public static final String SESSION_COOKIE = "ps_admin";

    /** Set-Cookie value: HttpOnly + SameSite=Strict, scoped to the admin. */
    public static String sessionCookie(String token, long maxAgeSec) {
        return SESSION_COOKIE + "=" + token
                + "; Path=/; HttpOnly; SameSite=Strict; Max-Age="
                + Math.max(0, maxAgeSec);
    }

    public static String clearSessionCookie() {
        return SESSION_COOKIE + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0";
    }

    /**
     * True only for the dashboard logout form: POST /logout
     * (query string allowed). GET must not log out, so a stray
     * link or prefetch cannot end the session; look-alike paths
     * such as /logoutx are not logout either. The app layer
     * revokes the session and clears the cookie on this request
     * (v6.5.9: the route was missing, so the button did nothing
     * and the session stayed valid).
     */
    public static boolean isLogoutRequest(String method, String path) {
        if (method == null || path == null) return false;
        if (!"POST".equalsIgnoreCase(method.trim())) return false;
        String p = path.trim();
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        return "/logout".equals(p);
    }

    /** True for loopback peers — the admin must refuse anything else. */
    public static boolean isLoopback(String ip) {
        if (ip == null) return false;
        String s = ip.trim();
        return s.equals("127.0.0.1") || s.startsWith("127.")
                || s.equals("::1") || s.equals("0:0:0:0:0:0:0:1")
                || s.equalsIgnoreCase("localhost");
    }

    public static Map<String, String> securityHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        // The page is fully self-contained; inline style/script are ours.
        h.put("Content-Security-Policy",
                "default-src 'self'; style-src 'unsafe-inline'; "
                        + "script-src 'unsafe-inline'; img-src 'self' data:; "
                        + "frame-ancestors 'none'; base-uri 'none'");
        h.put("X-Content-Type-Options", "nosniff");
        h.put("X-Frame-Options", "DENY");
        h.put("Referrer-Policy", "no-referrer");
        h.put("Cache-Control", "no-store");
        return h;
    }

    // ------------------------------------------------------------------
    // Status model + JSON
    // ------------------------------------------------------------------

    public static final class Status {
        public String siteName = "";
        public boolean running = false;
        public int port = 0;
        public String publicUrl = "";
        public String lanUrl = "";
        public String phpVersion = "";
        public String dbType = "";      // e.g. SQLite / MySQL
        public long uptimeSec = 0;
        public int siteCount = 0;
        public boolean ftpOn = false;
        public int ftpPort = 0;
        public List<String> recentLogs = null;
    }

    public static String statusJson(Status s) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        appendJsonString(sb, "siteName", s.siteName).append(',');
        sb.append("\"running\":").append(s.running).append(',');
        sb.append("\"port\":").append(s.port).append(',');
        appendJsonString(sb, "publicUrl", s.publicUrl).append(',');
        appendJsonString(sb, "lanUrl", s.lanUrl).append(',');
        appendJsonString(sb, "phpVersion", s.phpVersion).append(',');
        appendJsonString(sb, "dbType", s.dbType).append(',');
        sb.append("\"uptimeSec\":").append(s.uptimeSec).append(',');
        sb.append("\"siteCount\":").append(s.siteCount).append(',');
        sb.append("\"ftpOn\":").append(s.ftpOn).append(',');
        sb.append("\"ftpPort\":").append(s.ftpPort).append(',');
        sb.append("\"logs\":").append(logsJsonArray(s.recentLogs));
        sb.append('}');
        return sb.toString();
    }

    public static String logsJson(List<String> logs) {
        return "{\"logs\":" + logsJsonArray(logs) + "}";
    }

    private static String logsJsonArray(List<String> logs) {
        StringBuilder sb = new StringBuilder("[");
        if (logs != null) {
            for (int i = 0; i < logs.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(jsonEscape(logs.get(i))).append('"');
            }
        }
        return sb.append(']').toString();
    }

    private static StringBuilder appendJsonString(StringBuilder sb,
                                                  String key, String value) {
        return sb.append('"').append(key).append("\":\"")
                .append(jsonEscape(value)).append('"');
    }

    public static String jsonEscape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '<': sb.append("\\u003c"); break; // safe inside <script>
                case '>': sb.append("\\u003e"); break;
                case '&': sb.append("\\u0026"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    // ------------------------------------------------------------------
    // Pages (self-contained, no external assets, works offline)
    // ------------------------------------------------------------------

    private static final String CSS =
            "*{box-sizing:border-box}body{margin:0;font-family:-apple-system,"
            + "'PingFang SC','Microsoft YaHei',sans-serif;background:#f4f6f8;"
            + "color:#1c2733}main{max-width:720px;margin:0 auto;padding:20px 16px 40px}"
            + "h1{font-size:20px;margin:8px 0 16px}.card{background:#fff;"
            + "border:1px solid #e2e8f0;border-radius:12px;padding:16px;"
            + "margin-bottom:12px}.row{display:flex;justify-content:space-between;"
            + "padding:6px 0;border-bottom:1px solid #eef2f6}.row:last-child{"
            + "border-bottom:none}.k{color:#64748b}.v{font-weight:600;"
            + "word-break:break-all;text-align:right}.on{color:#16a34a}"
            + ".off{color:#dc2626}pre{background:#0f172a;color:#dbeafe;"
            + "border-radius:10px;padding:12px;overflow:auto;font-size:12px;"
            + "max-height:320px;white-space:pre-wrap;word-break:break-all}"
            + "input{width:100%;padding:12px;border:1px solid #cbd5e1;"
            + "border-radius:10px;font-size:16px;margin:8px 0}"
            + "button{width:100%;padding:12px;border:none;border-radius:10px;"
            + "background:#2563eb;color:#fff;font-size:16px;cursor:pointer}"
            + ".err{color:#dc2626;margin:8px 0}.hint{color:#64748b;font-size:13px;"
            + "line-height:1.6}a{color:#2563eb;word-break:break-all}"
            + "@media(prefers-color-scheme:dark){body{background:#0b1220;"
            + "color:#e2e8f0}.card{background:#111c2e;border-color:#1e293b}"
            + ".row{border-color:#1e293b}input{background:#0b1220;color:#e2e8f0;"
            + "border-color:#334155}}";

    private static String page(String title, String bodyHtml) {
        return "<!DOCTYPE html>\n<html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + escapeHtml(title) + "</title><style>" + CSS
                + "</style></head><body><main>" + bodyHtml + "</main></body></html>";
    }

    /** Login page. The form posts the token/code to /login (app layer). */
    public static String renderLoginPage(String error) {
        StringBuilder sb = new StringBuilder();
        sb.append("<h1>手机服务器管理</h1><div class=\"card\">");
        if (error != null && !error.isEmpty()) {
            sb.append("<p class=\"err\">").append(escapeHtml(error)).append("</p>");
        }
        sb.append("<form method=\"post\" action=\"/login\">")
                .append("<label>管理令牌</label>")
                .append("<input name=\"token\" type=\"password\" autocomplete=\"off\" "
                        + "placeholder=\"粘贴 APP 里显示的管理令牌\">")
                .append("<button type=\"submit\">登录</button></form>")
                .append("<p class=\"hint\">令牌在手机 APP 的「Web 管理」里查看，"
                        + "只在本机（127.0.0.1）可用。不要把令牌发给任何人。</p>")
                .append("</div>");
        return page("登录 · 手机服务器管理", sb.toString());
    }

    /** Dashboard. Status values are HTML-escaped; JS refreshes from
        /api/status every 5s using the session cookie. */
    public static String renderDashboard(Status s) {
        StringBuilder sb = new StringBuilder();
        sb.append("<h1>手机服务器管理</h1><div class=\"card\">");
        row(sb, "站点", escapeHtml(s.siteName));
        row(sb, "服务器状态", s.running
                ? "<span class=\"on\">运行中</span>"
                : "<span class=\"off\">已停止</span>");
        row(sb, "本机端口", String.valueOf(s.port));
        if (s.lanUrl != null && !s.lanUrl.isEmpty()) {
            row(sb, "局域网地址", link(s.lanUrl));
        }
        if (s.publicUrl != null && !s.publicUrl.isEmpty()) {
            row(sb, "外网地址", link(s.publicUrl));
        }
        if (s.phpVersion != null && !s.phpVersion.isEmpty()) {
            row(sb, "PHP", escapeHtml(s.phpVersion));
        }
        if (s.dbType != null && !s.dbType.isEmpty()) {
            row(sb, "数据库", escapeHtml(s.dbType));
        }
        row(sb, "站点数量", String.valueOf(s.siteCount));
        row(sb, "运行时长", formatUptime(s.uptimeSec));
        row(sb, "FTP", s.ftpOn ? "开启（端口 " + s.ftpPort + "）" : "关闭");
        sb.append("</div>");
        sb.append("<div class=\"card\"><div class=\"k\">最近日志</div><pre id=\"logs\">");
        if (s.recentLogs != null) {
            for (String line : s.recentLogs) {
                sb.append(escapeHtml(line)).append('\n');
            }
        }
        sb.append("</pre></div>");
        sb.append("<form method=\"post\" action=\"/logout\">"
                + "<button type=\"submit\">退出登录</button></form>");
        sb.append("<script>"
                + "function refresh(){fetch('/api/logs',{credentials:'same-origin'})"
                + ".then(function(r){return r.json()})"
                + ".then(function(d){var el=document.getElementById('logs');"
                + "el.textContent=(d.logs||[]).join('\\n');})"
                + ".catch(function(){});}"
                + "setInterval(refresh,5000);"
                + "</script>");
        return page("手机服务器管理", sb.toString());
    }

    private static void row(StringBuilder sb, String key, String valueHtml) {
        sb.append("<div class=\"row\"><span class=\"k\">")
                .append(escapeHtml(key))
                .append("</span><span class=\"v\">")
                .append(valueHtml)
                .append("</span></div>");
    }

    private static String link(String url) {
        // Only http(s) links become anchors; anything else is plain text.
        String u = url.trim();
        if (u.startsWith("http://") || u.startsWith("https://")) {
            return "<a href=\"" + escapeHtml(u) + "\">" + escapeHtml(u) + "</a>";
        }
        return escapeHtml(u);
    }

    public static String formatUptime(long sec) {
        if (sec < 60) return sec + " 秒";
        if (sec < 3600) return (sec / 60) + " 分钟";
        if (sec < 86400) return (sec / 3600) + " 小时 " + ((sec % 3600) / 60) + " 分钟";
        return (sec / 86400) + " 天 " + ((sec % 86400) / 3600) + " 小时";
    }
}
