package com.phoneserver.app.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * v2.10.7 访问统计口径与计数状态（纯 Java，可桌面测试）。
 *
 * 口径（界面小字同文案）：数页面访问，不含图片/样式/脚本等
 * 静态文件。一个人打开一个页面只算 1 次左右，而不是把页面里
 * 每张图片、每个 CSS/JS 都算一次。APP 自己的探活（健康检查、
 * 首页预热、本机自检，User-Agent 以 PhoneServer-Health /
 * PhoneServer-Prewarm / PhoneServer-SelfCheck 开头）和收款回调
 * （/api/vmq_notify.php）不计，免得数字虚高。HEAD/OPTIONS
 * （探活与跨域预检）不计。
 *
 * v3.7.0 口径收紧（监控真实性）：只数真正打开的页面——状态码
 * 2xx/3xx 才算，401 输密码页、404、5xx 出错页都不算访问；
 * 并按来源拆外部（外网通道/局域网访客）与本机（自己在手机
 * 上打开），首页大数字是外部访问，本机单独小字标注，不再
 * 把自己预览和顾客访问混成一个数。
 *
 * 计数状态：今日（本地日期，跨天清零）+ 总共（一直累计），
 * 外加外部引擎 access.log 的已读偏移。偏移和计数存在同一份
 * 状态里一起落盘：进程被杀时两者一起回退到上次落盘点，
 * 日志行会被重读计数，不会双算也不会丢已落盘的。
 */
public final class VisitStatsCore {

    private VisitStatsCore() { }

    /** 界面小字，与口径保持一致。 */
    public static final String NOTE = "外部访客打开的页面，不含图片样式文件";

    private static final String[] STATIC_EXT = {
            "css", "js", "mjs", "map", "png", "jpg", "jpeg", "gif",
            "webp", "svg", "ico", "bmp", "avif", "woff", "woff2",
            "ttf", "otf", "eot", "mp3", "mp4", "webm", "ogg", "wav",
            "flac", "mov", "avi", "mkv",
    };

    private static final String[] INTERNAL_UA = {
            "phoneserver-health", "phoneserver-prewarm",
            "phoneserver-selfcheck",
    };

    /** 收款回调是 APP 自己打给商城的，不是访客。 */
    public static final String PAY_CALLBACK_PATH = "/api/vmq_notify.php";

    /**
     * Does this request count as one visit? Same rule for the
     * builtin engine, the Java reverse proxy (both go through
     * HttpServerCore) and nginx/lighttpd/apache access logs, so
     * switching engines does not change what the number means.
     */
    public static boolean shouldCount(String method, String rawPath,
                                      String userAgent) {
        if (method == null) return false;
        String m = method.trim().toUpperCase(Locale.ROOT);
        if (!m.equals("GET") && !m.equals("POST") && !m.equals("PUT")
                && !m.equals("DELETE") && !m.equals("PATCH")) {
            return false;
        }
        if (userAgent != null) {
            String ua = userAgent.trim().toLowerCase(Locale.ROOT);
            for (String p : INTERNAL_UA) {
                if (ua.startsWith(p)) return false;
            }
        }
        String path = pathOnly(rawPath);
        if (path.isEmpty()) return false;
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.equals(PAY_CALLBACK_PATH)
                || lower.endsWith(PAY_CALLBACK_PATH)) {
            return false;
        }
        if (lower.endsWith("/robots.txt") || lower.equals("/robots.txt")
                || lower.endsWith("/favicon.ico")) {
            return false;
        }
        int slash = lower.lastIndexOf('/');
        int dot = lower.lastIndexOf('.');
        if (dot > slash && dot < lower.length() - 1) {
            String ext = lower.substring(dot + 1);
            for (String e : STATIC_EXT) {
                if (ext.equals(e)) return false;
            }
        }
        return true;
    }

    /**
     * v3.7.0: only a page that actually opened counts. 2xx and
     * 3xx (redirects, 304 cache hits) are visits; 401 password
     * prompts, 403/404 and 5xx error pages are not - counting
     * them inflated the number exactly when the shop was
     * broken or locked.
     */
    public static boolean shouldCountStatus(int status) {
        return status >= 200 && status < 400;
    }

    /** Full rule: page-like request AND it actually opened. */
    public static boolean shouldCount(String method, String rawPath,
                                      String userAgent, int status) {
        return shouldCountStatus(status)
                && shouldCount(method, rawPath, userAgent);
    }

    /** Path without query/fragment; "" for null. */
    public static String pathOnly(String rawPath) {
        if (rawPath == null) return "";
        String p = rawPath.trim();
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int h = p.indexOf('#');
        if (h >= 0) p = p.substring(0, h);
        return p;
    }

    /**
     * Parse one combined-format access log line (nginx default,
     * apache combined, lighttpd default all share this shape):
     *   ip - user [date] "METHOD path HTTP/x" status bytes
     *   "referer" "user-agent"
     * Returns {method, path, userAgent, status, ip} (status/ip
     * "" when absent) or null when the line is not a request
     * line we understand (never throws). v3.7.0: status feeds
     * the same 2xx/3xx rule as the builtin engine.
     */
    public static String[] parseAccessLogLine(String line) {
        if (line == null) return null;
        int firstQ = line.indexOf('"');
        if (firstQ < 0) return null;
        int secondQ = line.indexOf('"', firstQ + 1);
        if (secondQ < 0) return null;
        String request = line.substring(firstQ + 1, secondQ).trim();
        String[] parts = request.split("\\s+");
        if (parts.length < 2) return null;
        String ua = "";
        int lastQ = line.lastIndexOf('"');
        if (lastQ > secondQ) {
            int uaStart = line.lastIndexOf('"', lastQ - 1);
            if (uaStart > secondQ) {
                ua = line.substring(uaStart + 1, lastQ);
            }
        }
        String status = "";
        String tail = line.substring(secondQ + 1).trim();
        String[] tailParts = tail.split("\\s+");
        if (tailParts.length > 0
                && tailParts[0].matches("\\d{3}")) {
            status = tailParts[0];
        }
        String ip = "";
        int sp = line.indexOf(' ');
        if (sp > 0) {
            String first = line.substring(0, sp).trim();
            if (VisitorCore.isIpLiteral(first)) ip = first;
        }
        return new String[]{parts[0], parts[1], ua, status, ip};
    }

    /** Local calendar day "yyyy-MM-dd" for a timestamp. */
    public static String dayString(long ms, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd",
                Locale.ROOT);
        if (tz != null) f.setTimeZone(tz);
        return f.format(new Date(ms));
    }

    /**
     * Mutable counter state. All methods synchronized: HTTP worker
     * threads, the engine-log poller and the UI read it at once.
     */
    public static final class Counter {
        private String date = "";
        private long today = 0;
        private long total = 0;
        // v3.7.0 breakdown: external (tunnel/LAN visitors) vs
        // local (owner previewing on the phone itself).
        // today/total stay the sum for compatibility.
        private long todayExternal = 0;
        private long totalExternal = 0;
        private long todayLocal = 0;
        private long totalLocal = 0;
        private final Map<String, Long> logOffsets = new HashMap<>();

        public synchronized void add(long n, String todayStr) {
            add(n, todayStr, true);
        }

        public synchronized void add(long n, String todayStr,
                                     boolean external) {
            if (n <= 0) return;
            rolloverLocked(todayStr);
            today += n;
            total += n;
            if (external) {
                todayExternal += n;
                totalExternal += n;
            } else {
                todayLocal += n;
                totalLocal += n;
            }
        }

        public synchronized long todayExternalOn(String todayStr) {
            rolloverLocked(todayStr);
            return todayExternal;
        }

        public synchronized long todayLocalOn(String todayStr) {
            rolloverLocked(todayStr);
            return todayLocal;
        }

        public synchronized long totalExternal() {
            return totalExternal;
        }

        public synchronized long totalLocal() { return totalLocal; }

        /** Today count as of the given local day (0 after midnight
         *  even if nothing has been counted yet today). */
        public synchronized long todayOn(String todayStr) {
            rolloverLocked(todayStr);
            return today;
        }

        public synchronized long total() { return total; }

        public synchronized String date() { return date; }

        private void rolloverLocked(String todayStr) {
            if (todayStr == null || todayStr.isEmpty()) return;
            if (!todayStr.equals(date)) {
                date = todayStr;
                today = 0;
                todayExternal = 0;
                todayLocal = 0;
            }
        }

        /** Stored access-log offset for an engine, -1 = never seen
         *  (caller baselines to current file size so pre-feature
         *  log history is not suddenly counted). */
        public synchronized long logOffset(String engine) {
            Long v = logOffsets.get(engine);
            return v == null ? -1 : v;
        }

        public synchronized void setLogOffset(String engine,
                                              long offset) {
            if (engine != null && offset >= 0) {
                logOffsets.put(engine, offset);
            }
        }

        /** Merge counts carried in a move package: never rewind.
         *  Total takes the larger; today only merges when the
         *  package was packed today (same local day). Log offsets
         *  are per-device and never imported. */
        public synchronized void mergeImported(String impDate,
                                               long impToday,
                                               long impTotal,
                                               String todayStr) {
            rolloverLocked(todayStr);
            if (impTotal > total) {
                // Imported counts predate the breakdown: credit
                // the difference to external (they were counted
                // as visits, mostly tunnel visitors).
                totalExternal += impTotal - total;
                total = impTotal;
            }
            if (todayStr != null && todayStr.equals(impDate)
                    && impToday > today) {
                todayExternal += impToday - today;
                today = impToday;
            }
            if (total < today) total = today;
        }

        /** Properties-style text; offsets ride along so counts and
         *  log positions persist (and roll back) together. */
        public synchronized String serialize() {
            StringBuilder sb = new StringBuilder();
            sb.append("date=").append(date).append('\n');
            sb.append("today=").append(today).append('\n');
            sb.append("total=").append(total).append('\n');
            sb.append("todayExternal=").append(todayExternal)
                    .append('\n');
            sb.append("totalExternal=").append(totalExternal)
                    .append('\n');
            sb.append("todayLocal=").append(todayLocal).append('\n');
            sb.append("totalLocal=").append(totalLocal).append('\n');
            for (Map.Entry<String, Long> e : logOffsets.entrySet()) {
                sb.append("offset.").append(e.getKey()).append('=')
                        .append(e.getValue()).append('\n');
            }
            return sb.toString();
        }

        /** Tolerant parse: bad lines/values are skipped, never
         *  throws (a damaged stats file must not crash the app;
         *  worst case counting restarts from what parsed). */
        public static Counter parse(String text) {
            Counter c = new Counter();
            if (text == null) return c;
            for (String line : text.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                try {
                    switch (key) {
                        case "date":
                            if (value.matches("\\d{4}-\\d{2}-\\d{2}")) {
                                c.date = value;
                            }
                            break;
                        case "today":
                            c.today = Math.max(0, Long.parseLong(value));
                            break;
                        case "total":
                            c.total = Math.max(0, Long.parseLong(value));
                            break;
                        case "todayExternal":
                            c.todayExternal = Math.max(0,
                                    Long.parseLong(value));
                            break;
                        case "totalExternal":
                            c.totalExternal = Math.max(0,
                                    Long.parseLong(value));
                            break;
                        case "todayLocal":
                            c.todayLocal = Math.max(0,
                                    Long.parseLong(value));
                            break;
                        case "totalLocal":
                            c.totalLocal = Math.max(0,
                                    Long.parseLong(value));
                            break;
                        default:
                            if (key.startsWith("offset.")
                                    && key.length() > 7) {
                                long off = Long.parseLong(value);
                                if (off >= 0) {
                                    c.logOffsets.put(
                                            key.substring(7), off);
                                }
                            }
                            break;
                    }
                } catch (Exception ignored) { }
            }
            if (c.total < c.today) c.total = c.today;
            // Pre-v3.7.0 file (no breakdown keys): old counts
            // were all shown as visits, so keep them as
            // external rather than zeroing the headline after
            // upgrade. Local previews split out from now on.
            if (c.totalExternal == 0 && c.totalLocal == 0
                    && c.total > 0) {
                c.totalExternal = c.total;
            }
            if (c.todayExternal == 0 && c.todayLocal == 0
                    && c.today > 0) {
                c.todayExternal = c.today;
            }
            if (c.totalExternal < c.todayExternal) {
                c.totalExternal = c.todayExternal;
            }
            return c;
        }
    }
}
