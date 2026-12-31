package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v4.1 stage 2: the ten capability items, pure logic.
 *
 * Implemented for real (with tests): cron task centre model,
 * site health-check evaluation, WebDAV backup target
 * validation/classification, deployment template catalog,
 * traffic analysis from real history events, resource
 * thresholds (MonitorCore), SMTP alert de-duplication,
 * one-tap security report, declarative plugins with real effects (template deploy,
 * theme apply, tool link; no code execution). Secure remote management builds on the existing
 * loopback-only Web admin + token sessions; exposing it to the
 * public internet is explicitly 规划中, not faked.
 */
public final class CapabilityCore {

    private CapabilityCore() { }

    public static final String[] ITEMS = {
            "定时任务中心", "网站自动健康检查", "WebDAV 异地备份",
            "安全远程管理", "部署模板中心", "流量分析",
            "资源预警与限制", "SMTP 邮件告警", "一键安全体检报告",
            "插件扩展管理"};

    /** Honest status per item; 规划中 items must say so in UI. */
    public static final String[] ITEM_STATUS = {
            "已实现", "已实现", "已实现",
            "本机管理已实现，公网远程规划中", "已实现", "已实现",
            "已实现", "已实现", "已实现",
            "模板/主题/工具链接已实现，代码插件规划中"};

    // ---- 1. cron task centre (deepens CronCore) ------------------

    public static final int MAX_TASKS = 20;

    public static final class CronTask {
        public String name = "";
        public String script = "";      // relative .php in site
        public int intervalMin = 60;
        public boolean enabled = true;
        /** v6.8.0 audit #20: site this task belongs to. Empty
            only for tasks saved before site binding existed;
            those never run until bound in the UI, so switching
            the current site can no longer run a task's script
            inside the wrong site. */
        public String siteId = "";
        public long lastRunMs = 0;
        public String lastResult = "";  // human line, no secrets
    }

    /** "" = valid, else a plain-Chinese error. */
    public static String validateTask(CronTask t) {
        if (t == null) return "任务是空的。";
        if (t.name == null || t.name.trim().isEmpty()) {
            return "给任务起个名字，方便以后认。";
        }
        if (t.name.trim().length() > 30) return "任务名太长了（30字内）。";
        String err = CronCore.validateScript(t.script);
        if (err != null) return err;
        if (CronCore.normalizeScript(t.script).isEmpty()) {
            return "填要定时运行的 PHP 脚本，比如 cron.php。";
        }
        if (CronCore.sanitizeIntervalMin(t.intervalMin) <= 0) {
            return "间隔至少 1 分钟。";
        }
        return "";
    }

    public static boolean taskDue(CronTask t, long nowMs) {
        return t != null && t.enabled
                && CronCore.isDue(t.lastRunMs, t.intervalMin, nowMs);
    }

    /** True only when the task is bound to exactly this site. */
    public static boolean taskBelongsToSite(CronTask t,
                                            String siteId) {
        return t != null && siteId != null && !siteId.isEmpty()
                && siteId.equals(t.siteId == null ? ""
                        : t.siteId.trim());
    }

    /** Due AND bound to the site that is actually running. */
    public static boolean taskDueForSite(CronTask t, long nowMs,
                                         String siteId) {
        return taskDue(t, nowMs)
                && taskBelongsToSite(t, siteId);
    }

    public static long nextRunMs(CronTask t, long nowMs) {
        if (t == null || !t.enabled) return -1;
        if (t.lastRunMs <= 0) return nowMs;
        return t.lastRunMs
                + CronCore.sanitizeIntervalMin(t.intervalMin) * 60_000L;
    }

    // name|script|interval|enabled|lastRun|lastResult|siteId
    // (sanitized; siteId absent in pre-v6.8.0 rows = unbound)
    public static String encodeTasks(List<CronTask> tasks) {
        StringBuilder sb = new StringBuilder();
        if (tasks == null) return "";
        int n = Math.min(tasks.size(), MAX_TASKS);
        for (int i = 0; i < n; i++) {
            CronTask t = tasks.get(i);
            if (t == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(clean(t.name)).append('|')
                    .append(clean(CronCore.normalizeScript(t.script)))
                    .append('|')
                    .append(CronCore.sanitizeIntervalMin(t.intervalMin))
                    .append('|').append(t.enabled ? '1' : '0')
                    .append('|').append(t.lastRunMs).append('|')
                    .append(AiDiagCore.sanitize(t.lastResult)
                            .replace("|", " "))
                    .append('|').append(clean(t.siteId));
        }
        return sb.toString();
    }

    public static List<CronTask> decodeTasks(String raw) {
        List<CronTask> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String[] p = line.split("\\|", 7);
            if (p.length < 5) continue;
            CronTask t = new CronTask();
            t.name = p[0].trim();
            t.script = p[1].trim();
            try {
                t.intervalMin = Integer.parseInt(p[2].trim());
                t.lastRunMs = Long.parseLong(p[4].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            t.enabled = "1".equals(p[3].trim());
            t.lastResult = p.length > 5 ? p[5].trim() : "";
            t.siteId = p.length > 6 ? p[6].trim() : "";
            if (!validateTask(t).isEmpty()) continue;
            out.add(t);
            if (out.size() >= MAX_TASKS) break;
        }
        return out;
    }

    private static String clean(String v) {
        return v == null ? ""
                : v.replace("|", "").replace("\n", "").trim();
    }

    // ---- 2. site health check ------------------------------------

    public enum Health { OK, DEGRADED, DOWN, UNKNOWN }

    /** Judge one probe. status -1 = could not connect. */
    public static Health judgeHealth(boolean serverRunning,
                                     int httpStatus,
                                     long latencyMs) {
        if (!serverRunning) return Health.DOWN;
        if (httpStatus < 0) return Health.DOWN;
        if (httpStatus >= 500) return Health.DOWN;
        if (httpStatus >= 400) return Health.DEGRADED;
        if (latencyMs > 5000) return Health.DEGRADED;
        return Health.OK;
    }

    public static String healthLabel(Health h) {
        switch (h) {
            case OK: return "正常";
            case DEGRADED: return "能打开但不正常";
            case DOWN: return "打不开";
            default: return "暂不可用";
        }
    }

    /** Notify only on transitions, so a long outage is one
        alert and recovery is announced once. */
    public static boolean healthTransitionWorthNotifying(
            Health before, Health after) {
        if (before == null || after == null || before == after) {
            return false;
        }
        return after == Health.DOWN
                || (before == Health.DOWN && after == Health.OK);
    }

    /** v6.8.0 audit #20: health checks must keep running when
        the server process is gone (that is exactly when the
        alert matters), driven by an alarm instead of only the
        in-server tick. A server the user stopped on purpose
        (wasRunning=false) stays silent; a server that was
        supposed to be up but is not probes as DOWN. */
    public static boolean healthShouldProbe(boolean enabled,
                                            boolean serverRunning,
                                            boolean wasRunning) {
        return enabled && (serverRunning || wasRunning);
    }

    /** Next alarm time: last check + interval, but never in
        the past and never more than a few seconds out when a
        check is already overdue / has never run. */
    public static long nextHealthCheckMs(long lastMs,
                                         int intervalMin,
                                         long nowMs) {
        int iv = Math.max(1, Math.min(1440, intervalMin));
        if (lastMs <= 0) return nowMs + 10_000L;
        long next = lastMs + iv * 60_000L;
        return next <= nowMs ? nowMs + 10_000L : next;
    }

    public static boolean healthDue(long lastMs, int intervalMin,
                                    long nowMs) {
        int iv = Math.max(1, Math.min(1440, intervalMin));
        return lastMs <= 0 || nowMs - lastMs >= iv * 60_000L;
    }

    // ---- home-screen widget freshness (audit #20) ------------

    /** Snapshot older than this must not claim 运行中. The
        running server rewrites it about once a minute. */
    public static final long WIDGET_FRESH_MS = 180_000L;

    public static boolean widgetSnapshotFresh(long snapshotAtMs,
                                              long nowMs) {
        return snapshotAtMs > 0 && nowMs >= snapshotAtMs
                && nowMs - snapshotAtMs <= WIDGET_FRESH_MS;
    }

    /** Honest widget server line: live state wins; a fresh
        snapshot is labelled with its age; a stale snapshot
        says unknown instead of repeating 运行中 forever. */
    public static String widgetServerLine(boolean liveRunning,
                                          boolean liveTunnelOn,
                                          long snapshotAtMs,
                                          boolean snapshotOn,
                                          boolean snapshotTunnelOn,
                                          long nowMs) {
        if (liveRunning) {
            return "服务器：运行中"
                    + (liveTunnelOn ? " · 外网已开" : "");
        }
        if (!widgetSnapshotFresh(snapshotAtMs, nowMs)) {
            return snapshotAtMs > 0
                    ? "服务器：状态未知（点开确认）"
                    : "服务器：未知";
        }
        long ageSec = Math.max(0, (nowMs - snapshotAtMs) / 1000);
        String age = ageSec < 60 ? "刚刚更新"
                : (ageSec / 60) + "分钟前更新";
        return "服务器：" + (snapshotOn
                ? "运行中" + (snapshotTunnelOn ? " · 外网已开" : "")
                : "已停止") + "（" + age + "）";
    }

    // ---- 3. WebDAV off-site backup --------------------------------

    /**
     * Validate a WebDAV base URL. https is required, except
     * loopback / private-LAN http (a NAS at home) which the user
     * must type explicitly. Credentials in the URL are refused —
     * they belong in the encrypted store, not in a saved string
     * that logs and screenshots can leak.
     */
    public static String webDavUrlError(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "填 WebDAV 地址，比如 https://你的网盘/dav/。";
        }
        String url = raw.trim();
        String low = url.toLowerCase(Locale.ROOT);
        if (!low.startsWith("https://") && !low.startsWith("http://")) {
            return "地址要以 https:// 开头。";
        }
        if (url.contains("@")) {
            return "不要把账号密码写进地址里，在下面单独填。";
        }
        String host = hostOf(url);
        if (host.isEmpty()) return "地址里没有服务器名，检查一下。";
        if (low.startsWith("http://") && !isPrivateHost(host)) {
            return "公网 WebDAV 必须用 https，明文 http 会泄露"
                    + "账号和备份。家里 NAS 的局域网地址可以用 http。";
        }
        return "";
    }

    public static String hostOf(String url) {
        if (url == null) return "";
        String s = url.trim();
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int colon = s.lastIndexOf(':');
        if (colon > 0 && s.indexOf(']') < 0) s = s.substring(0, colon);
        return s.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isPrivateHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.equals("localhost") || h.equals("127.0.0.1")
                || h.equals("::1") || h.endsWith(".local")) {
            return true;
        }
        String[] p = h.split("\\.");
        if (p.length != 4) return false;
        try {
            int a = Integer.parseInt(p[0]);
            int b = Integer.parseInt(p[1]);
            return a == 10 || (a == 172 && b >= 16 && b <= 31)
                    || (a == 192 && b == 168);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Join base + file name with exactly one slash; the file
        name is reduced to its base name (no path traversal). */
    public static String webDavTargetUrl(String base, String fileName) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        String name = fileName == null ? "backup.zip" : fileName;
        int slash = Math.max(name.lastIndexOf('/'),
                name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        if (name.isEmpty() || name.contains("..")) name = "backup.zip";
        return b + "/" + name.replace(" ", "%20");
    }

    public static String webDavResultText(int httpStatus) {
        if (httpStatus == 200 || httpStatus == 201
                || httpStatus == 204) {
            return "已上传到 WebDAV。";
        }
        if (httpStatus == 401 || httpStatus == 403) {
            return "WebDAV 拒绝了（" + httpStatus
                    + "）：账号或应用密码不对。";
        }
        if (httpStatus == 404) {
            return "WebDAV 目录不存在（404）：先在网盘里建好这个目录。";
        }
        if (httpStatus == 507) return "WebDAV 空间不足（507）。";
        if (httpStatus < 0) return "连不上 WebDAV，检查地址和网络。";
        return "WebDAV 返回错误（" + httpStatus + "）。";
    }

    // v6.7.1 audit #17: WebDAV was manual-upload only. Auto
    // upload + remote restore logic lives here, pure + tested.

    /** Retry gate for a failed auto upload of the same backup. */
    public static final long WEBDAV_AUTO_RETRY_MS = 30 * 60_000L;

    /**
     * Auto upload is due only when the user turned it on, a
     * snapshot exists, it is not the one already uploaded, and
     * the last attempt (success or failure) is not too recent.
     * Name-based, so clock changes cannot fake "already sent".
     */
    public static boolean webDavAutoDue(boolean autoOn,
            String latestSnapName, String uploadedName,
            long lastAttemptMs, long now) {
        if (!autoOn) return false;
        if (latestSnapName == null || latestSnapName.isEmpty()) {
            return false;
        }
        if (latestSnapName.equals(uploadedName)) return false;
        return lastAttemptMs <= 0
                || now - lastAttemptMs >= WEBDAV_AUTO_RETRY_MS;
    }

    /**
     * Parse a WebDAV PROPFIND (Depth: 1) multistatus body into
     * backup file names, newest first. Snapshot names start
     * with a yyyyMMdd-HHmmss timestamp, so reverse name order
     * is reverse time order. Only plain .zip base names are
     * kept; anything with a path or traversal is dropped, so a
     * hostile listing cannot point restore outside the folder.
     */
    public static List<String> parseWebDavBackups(String xml) {
        List<String> out = new ArrayList<>();
        if (xml == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?is)<(?:[^:>]+:)?href[^>]*>(.*?)"
                        + "</(?:[^:>]+:)?href>")
                .matcher(xml);
        while (m.find()) {
            String href = m.group(1).trim()
                    .replace("&amp;", "&");
            String name = href;
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
            try {
                name = java.net.URLDecoder.decode(name, "UTF-8");
            } catch (Exception ignored) { }
            if (!name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                continue;
            }
            if (name.contains("/") || name.contains("\\")
                    || name.contains("..") || name.length() < 5) {
                continue;
            }
            if (!out.contains(name)) out.add(name);
        }
        java.util.Collections.sort(out,
                java.util.Collections.reverseOrder());
        return out;
    }

    // ---- 5. deployment templates ----------------------------------

    public static final class Template {
        public final String id;
        public final String name;
        public final String note;
        public final boolean bundled; // ships inside the APK

        Template(String id, String name, String note,
                 boolean bundled) {
            this.id = id;
            this.name = name;
            this.note = note;
            this.bundled = bundled;
        }
    }

    /** Only templates that really deploy from this app. */
    public static List<Template> templates() {
        List<Template> out = new ArrayList<>();
        out.add(new Template("php-blank", "空白 PHP 网站",
                "生成一个最小 PHP 首页，适合自己写代码或再上传源码。", true));
        out.add(new Template("static-blank", "空白静态网站",
                "生成一个最小 HTML 首页，不需要数据库。", true));
        return out;
    }

    public static String blankPhpIndex() {
        return "<?php\n"
                + "header('Content-Type: text/html; charset=utf-8');\n"
                + "?>\n<!DOCTYPE html>\n<html lang=\"zh-CN\">\n"
                + "<head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,"
                + "initial-scale=1\"><title>我的网站</title></head>\n"
                + "<body><h1>网站已启动</h1>"
                + "<p>这是空白 PHP 模板，把你的源码上传进来即可。</p>"
                + "</body></html>\n";
    }

    public static String blankStaticIndex() {
        return "<!DOCTYPE html>\n<html lang=\"zh-CN\">\n"
                + "<head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,"
                + "initial-scale=1\"><title>我的网站</title></head>\n"
                + "<body><h1>网站已启动</h1>"
                + "<p>这是空白静态模板，把你的网页文件上传进来即可。</p>"
                + "</body></html>\n";
    }

    // ---- 6. traffic analysis (real history events) ----------------

    public static final class Traffic {
        /** External visitors only (never local previews). */
        public long visits1h;
        public long visits24h;
        public long visits7d;
        /** Owner's own local opens, shown separately. */
        public long local1h;
        public long local24h;
        public long local7d;
        public long channel24h;
        public long anomaly24h;
    }

    /**
     * Counts from persisted history lines; no invented data.
     * v6.7.3 (audit #19): visits are external-only and local
     * opens are split out. Note the history file itself is
     * capped, so the UI reads rolling windows from the
     * persisted minute buckets in VisitStatsCore.Counter;
     * this history count remains for channel/anomaly events
     * and as the migration source for those buckets.
     */
    public static Traffic traffic(List<String> historyLines,
                                  long nowMs) {
        Traffic t = new Traffic();
        if (historyLines == null) return t;
        t.visits1h = HistoryCore.countVisitsSince(historyLines,
                nowMs - 3600_000L, true);
        t.visits24h = HistoryCore.countVisitsSince(historyLines,
                nowMs - 24L * 3600_000L, true);
        t.visits7d = HistoryCore.countVisitsSince(historyLines,
                nowMs - 7L * 24 * 3600_000L, true);
        t.local1h = HistoryCore.countVisitsSince(historyLines,
                nowMs - 3600_000L, false);
        t.local24h = HistoryCore.countVisitsSince(historyLines,
                nowMs - 24L * 3600_000L, false);
        t.local7d = HistoryCore.countVisitsSince(historyLines,
                nowMs - 7L * 24 * 3600_000L, false);
        t.channel24h = HistoryCore.countSince(historyLines,
                HistoryCore.CHANNEL, nowMs - 24L * 3600_000L);
        t.anomaly24h = HistoryCore.countSince(historyLines,
                HistoryCore.ANOMALY, nowMs - 24L * 3600_000L);
        return t;
    }

    // ---- 8. SMTP alert de-duplication ------------------------------

    public static final long ALERT_COOLDOWN_MS = 30L * 60_000L;

    /** Same alert kind at most once per cooldown window. */
    public static boolean alertDue(long lastSentMs, long nowMs) {
        return lastSentMs <= 0
                || nowMs - lastSentMs >= ALERT_COOLDOWN_MS;
    }

    public static String alertSubject(String kind) {
        return "[手机服务器告警] " + (kind == null ? "异常" : kind);
    }

    // ---- 9. one-tap security report --------------------------------

    /**
     * Plain-text report from diagnosis findings. Sanitized:
     * finding text comes from AiDiagCore rules (no secrets), and
     * every line passes sanitize() again before it can be shared.
     */
    public static String securityReport(
            List<AiDiagCore.Finding> findings, long nowMs) {
        StringBuilder sb = new StringBuilder();
        sb.append("手机服务器安全体检报告\n");
        sb.append("时间：").append(new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
                .format(new java.util.Date(nowMs))).append('\n');
        String risk = AiWorkspaceCore.riskLevel(findings);
        sb.append("总体风险：").append(risk).append("（")
                .append(AiWorkspaceCore.riskSummary(risk))
                .append("）\n");
        if (findings == null || findings.isEmpty()) {
            sb.append("\n没有检查结果，先跑一次全面体检。\n");
        } else {
            int i = 1;
            for (AiDiagCore.Finding f : findings) {
                sb.append('\n').append(i++).append(". [")
                        .append(f.severity).append("] ")
                        .append(AiDiagCore.sanitize(f.title))
                        .append("\n   依据：")
                        .append(AiDiagCore.sanitize(f.evidence))
                        .append("\n   建议：")
                        .append(AiDiagCore.sanitize(f.steps))
                        .append('\n');
            }
        }
        sb.append("\n说明：本报告只读检查生成，不含密码、密钥、域名和"
                + "订单信息；建议步骤需你自己确认后操作。\n");
        return sb.toString();
    }

    // ---- 10. declarative plugins with real effects -----------------
    //
    // v6.5.8 audit fix #4: a plugin used to be only a stored
    // manifest + enabled flag — template/theme/tool-link plugins
    // did nothing at all. Now every accepted plugin must carry a
    // payload that the app really applies:
    //   template  -> deployable as a NEW site (title/body page)
    //   theme     -> applied to the real appearance prefs
    //   tool-link -> an https link the card really opens
    // Legacy entries stored without a payload are kept visible
    // but forced disabled and labelled as having no content;
    // they can never be enabled again. Code plugins stay 规划中.

    public static final String[] PLUGIN_TYPES = {
            "template", "theme", "tool-link"};

    public static final class Plugin {
        public String id = "";
        public String name = "";
        public String version = "";
        public String type = "";
        public String description = "";
        public boolean enabled = true;
        /** Canonical payload; "" only for legacy no-content rows. */
        public String payload = "";
    }

    public static boolean pluginIsLegacy(Plugin p) {
        return p == null || p.payload == null
                || p.payload.trim().isEmpty();
    }

    private static boolean isDangerousKey(String k) {
        return k.equals("exec") || k.equals("shell")
                || k.equals("command") || k.equals("script")
                || k.equals("code") || k.equals("file")
                || k.equals("path") || k.equals("jar")
                || k.equals("class") || k.equals("dex");
    }

    /**
     * Validate a plugin manifest (simple key=value lines) and
     * build its canonical payload. A manifest without the
     * payload its type needs is refused, so "installed" always
     * means "does something". Returns "" when valid.
     */
    public static String validatePluginManifest(String text,
                                                Plugin out) {
        if (text == null || text.trim().isEmpty()) {
            return "插件说明是空的。";
        }
        Plugin p = out == null ? new Plugin() : out;
        p.payload = "";
        String url = "", kind = "", title = "", body = "";
        String theme = "", accent = "";
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim()
                    .toLowerCase(Locale.ROOT);
            String v = line.substring(eq + 1).trim();
            if (isDangerousKey(k)
                    || v.toLowerCase(Locale.ROOT)
                            .startsWith("<?php")) {
                return "这个插件要求运行代码，出于安全不能安装；"
                        + "代码插件还在规划中。现在只支持带实际内容"
                        + "的模板/主题/工具链接插件。";
            }
            switch (k) {
                case "id": p.id = v; break;
                case "name": p.name = v; break;
                case "version": p.version = v; break;
                case "type": p.type = v.toLowerCase(Locale.ROOT); break;
                case "description": p.description = v; break;
                case "url": case "link": url = v; break;
                case "kind": case "template": kind = v; break;
                case "title": title = v; break;
                case "body": case "content": body = v; break;
                case "theme": case "mode": theme = v; break;
                case "accent": accent = v; break;
                default:
                    return "插件说明里有不认识的项「" + k
                            + "」，删掉再装。支持：id/name/version/"
                            + "type/description，模板加 kind/title/body，"
                            + "主题加 theme/accent，工具链接加 url。";
            }
        }
        if (!p.id.matches("[a-z0-9][a-z0-9\\-]{1,40}")) {
            return "插件 id 不合格：小写字母/数字/连字符，2~41 位。";
        }
        if (p.name.isEmpty() || p.name.length() > 40) {
            return "插件要有名字（40字内）。";
        }
        boolean typeOk = false;
        for (String t : PLUGIN_TYPES) if (t.equals(p.type)) typeOk = true;
        if (!typeOk) {
            return "插件类型只支持 template / theme / tool-link。";
        }
        if (p.version.isEmpty()) p.version = "1.0";
        if (p.description.length() > 200) {
            p.description = p.description.substring(0, 200);
        }
        String err = buildPayload(p, url, kind, title, body,
                theme, accent);
        if (!err.isEmpty()) return err;
        return validatePluginPayload(p.type, p.payload);
    }

    private static String buildPayload(Plugin p, String url,
            String kind, String title, String body,
            String theme, String accent) {
        if ("tool-link".equals(p.type)) {
            if (url.isEmpty()) {
                return "工具链接插件要有 url=https://… 这一行，"
                        + "没有链接装了也打不开，不装假插件。";
            }
            p.payload = url;
            return "";
        }
        if ("theme".equals(p.type)) {
            int mode = parseThemeMode(theme);
            int acc = parseAccent(accent);
            if (!theme.isEmpty() && mode == -2) {
                return "theme 只支持 system / light / dark"
                        + "（跟随系统/浅色/深色）。";
            }
            if (!accent.isEmpty() && acc == -2) {
                return "accent 只支持 0~5 或青蓝/靛蓝/翡翠/"
                        + "琥珀/玫红/紫罗兰。";
            }
            if (mode < 0 && acc < 0) {
                return "主题插件至少要有一行 theme=dark 或 "
                        + "accent=紫罗兰，没有外观内容不装假插件。";
            }
            p.payload = mode + "," + acc;
            return "";
        }
        // template
        String k = kind.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty() || k.equals("php")
                || k.equals("php-blank")) {
            k = "php";
        } else if (k.equals("static")
                || k.equals("static-blank")
                || k.equals("html")) {
            k = "static";
        } else {
            return "模板 kind 只支持 php / static。";
        }
        if (title.isEmpty() || title.length() > 60) {
            return "模板插件要有 title=网站标题（60字内），"
                    + "没有内容不装假插件。";
        }
        if (body.isEmpty() || body.length() > 500) {
            return "模板插件要有 body=首页文字（500字内），"
                    + "没有内容不装假插件。";
        }
        p.payload = k + "\n" + title + "\n" + body;
        return "";
    }

    /** -1 = unset, -2 = invalid, else UiPalette theme mode. */
    public static int parseThemeMode(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (v.equals("system") || v.equals("跟随系统")) {
            return UiPalette.THEME_SYSTEM;
        }
        if (v.equals("light") || v.equals("浅色")) {
            return UiPalette.THEME_LIGHT;
        }
        if (v.equals("dark") || v.equals("深色")) {
            return UiPalette.THEME_DARK;
        }
        return -2;
    }

    /** -1 = unset, -2 = invalid, else accent index 0~5. */
    public static int parseAccent(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        String v = raw.trim();
        for (int i = 0; i < UiPalette.ACCENT_LABELS.length; i++) {
            if (UiPalette.ACCENT_LABELS[i].equals(v)) return i;
        }
        try {
            int n = Integer.parseInt(v);
            return n >= 0 && n < UiPalette.ACCENTS.length
                    ? n : -2;
        } catch (NumberFormatException e) {
            return -2;
        }
    }

    /** Validate a canonical payload (also used on decode). */
    public static String validatePluginPayload(String type,
                                               String payload) {
        if (payload == null || payload.trim().isEmpty()) {
            return "插件没有实际内容。";
        }
        if ("tool-link".equals(type)) {
            String url = payload.trim();
            if (!url.toLowerCase(Locale.ROOT)
                    .startsWith("https://")
                    || url.contains(" ") || url.contains("@")
                    || url.length() > 500
                    || hostOf(url).isEmpty()
                    || !hostOf(url).contains(".")) {
                return "工具链接 url 要是 https:// 开头的"
                        + "完整网址，不能带账号密码。";
            }
            return "";
        }
        if ("theme".equals(type)) {
            String[] parts = payload.trim().split(",", 2);
            if (parts.length != 2) return "主题插件内容不对。";
            try {
                int mode = Integer.parseInt(parts[0].trim());
                int acc = Integer.parseInt(parts[1].trim());
                boolean modeOk = mode == -1
                        || mode == UiPalette.THEME_SYSTEM
                        || mode == UiPalette.THEME_LIGHT
                        || mode == UiPalette.THEME_DARK;
                boolean accOk = acc == -1
                        || (acc >= 0
                                && acc < UiPalette.ACCENTS.length);
                if (!modeOk || !accOk
                        || (mode < 0 && acc < 0)) {
                    return "主题插件内容不对。";
                }
            } catch (NumberFormatException e) {
                return "主题插件内容不对。";
            }
            return "";
        }
        if ("template".equals(type)) {
            String[] parts = payload.split("\n", 3);
            if (parts.length != 3
                    || !(parts[0].equals("php")
                            || parts[0].equals("static"))
                    || parts[1].trim().isEmpty()
                    || parts[1].length() > 60
                    || parts[2].trim().isEmpty()
                    || parts[2].length() > 500) {
                return "模板插件内容不对，要有 kind/title/body。";
            }
            return "";
        }
        return "插件类型不对。";
    }

    public static int pluginThemeMode(Plugin p) {
        if (p == null || !"theme".equals(p.type)
                || pluginIsLegacy(p)) return -1;
        try {
            return Integer.parseInt(
                    p.payload.split(",", 2)[0].trim());
        } catch (Exception e) { return -1; }
    }

    public static int pluginAccent(Plugin p) {
        if (p == null || !"theme".equals(p.type)
                || pluginIsLegacy(p)) return -1;
        try {
            return Integer.parseInt(
                    p.payload.split(",", 2)[1].trim());
        } catch (Exception e) { return -1; }
    }

    public static boolean pluginTemplateIsPhp(Plugin p) {
        return p != null && "template".equals(p.type)
                && !pluginIsLegacy(p)
                && p.payload.startsWith("php\n");
    }

    private static String escapeHtml(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** The page a template plugin really deploys. Title/body
        are escaped text only — a template plugin can never
        smuggle PHP/JS into the generated site. */
    public static String pluginTemplateIndex(Plugin p) {
        String title = "我的网站";
        String body = "";
        if (p != null && !pluginIsLegacy(p)) {
            String[] parts = p.payload.split("\n", 3);
            if (parts.length == 3) {
                title = parts[1].trim();
                body = parts[2].trim();
            }
        }
        String page = "<!DOCTYPE html>\n<html lang=\"zh-CN\">\n"
                + "<head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,"
                + "initial-scale=1\"><title>"
                + escapeHtml(title) + "</title></head>\n"
                + "<body><h1>" + escapeHtml(title) + "</h1>"
                + "<p>" + escapeHtml(body) + "</p>"
                + "</body></html>\n";
        if (pluginTemplateIsPhp(p)) {
            return "<?php\n"
                    + "header('Content-Type: text/html; "
                    + "charset=utf-8');\n?>\n" + page;
        }
        return page;
    }

    /** What enabling/using this plugin really does, for the UI. */
    public static String pluginEffectLine(Plugin p) {
        if (pluginIsLegacy(p)) {
            return "旧版插件没有实际内容，已自动停用；"
                    + "卸载后按新格式（带 url/theme/title+body）"
                    + "重新安装才有效。";
        }
        if ("tool-link".equals(p.type)) {
            return "打开工具链接：" + p.payload.trim();
        }
        if ("theme".equals(p.type)) {
            StringBuilder sb = new StringBuilder("应用外观：");
            int mode = pluginThemeMode(p);
            int acc = pluginAccent(p);
            if (mode >= 0) {
                sb.append(UiPalette.THEME_LABELS[mode]);
            }
            if (acc >= 0) {
                if (mode >= 0) sb.append(" + ");
                sb.append(UiPalette.ACCENT_LABELS[acc])
                        .append("强调色");
            }
            return sb.toString();
        }
        String[] parts = p.payload.split("\n", 3);
        return "部署为新网站（"
                + (pluginTemplateIsPhp(p) ? "PHP" : "静态")
                + "）：「" + (parts.length == 3
                        ? parts[1].trim() : p.name) + "」";
    }

    public static String pluginActionLabel(Plugin p) {
        if (pluginIsLegacy(p)) return "";
        if ("tool-link".equals(p.type)) return "打开工具";
        if ("theme".equals(p.type)) return "应用主题";
        return "部署为新网站";
    }

    public static String pluginTypeLabel(String type) {
        if ("template".equals(type)) return "部署模板";
        if ("theme".equals(type)) return "外观主题";
        if ("tool-link".equals(type)) return "工具链接";
        return type == null ? "" : type;
    }

    // id|name|version|type|enabled|description|urlEncodedPayload
    public static String encodePlugins(List<Plugin> plugins) {
        StringBuilder sb = new StringBuilder();
        if (plugins == null) return "";
        for (Plugin p : plugins) {
            if (p == null) continue;
            if (sb.length() > 0) sb.append('\n');
            String payload = p.payload == null ? "" : p.payload;
            String encoded;
            try {
                encoded = java.net.URLEncoder.encode(
                        payload, "UTF-8");
            } catch (Exception e) {
                encoded = "";
            }
            sb.append(clean(p.id)).append('|').append(clean(p.name))
                    .append('|').append(clean(p.version)).append('|')
                    .append(clean(p.type)).append('|')
                    .append(p.enabled && !payload.isEmpty()
                            ? '1' : '0').append('|')
                    .append(clean(p.description)).append('|')
                    .append(encoded);
        }
        return sb.toString();
    }

    public static List<Plugin> decodePlugins(String raw) {
        List<Plugin> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String[] parts = line.split("\\|", 7);
            if (parts.length < 5) continue;
            Plugin plugin = new Plugin();
            plugin.id = parts[0].trim();
            plugin.name = parts[1].trim();
            plugin.version = parts[2].trim();
            plugin.type = parts[3].trim();
            plugin.enabled = "1".equals(parts[4].trim());
            plugin.description = parts.length > 5
                    ? parts[5].trim() : "";
            plugin.payload = "";
            if (parts.length > 6 && !parts[6].trim().isEmpty()) {
                try {
                    plugin.payload = java.net.URLDecoder.decode(
                            parts[6].trim(), "UTF-8");
                } catch (Exception e) {
                    continue;
                }
            }
            // Basic identity must hold for every row.
            if (!plugin.id.matches("[a-z0-9][a-z0-9\\-]{1,40}")
                    || plugin.name.isEmpty()
                    || plugin.name.length() > 40) {
                continue;
            }
            boolean typeOk = false;
            for (String t : PLUGIN_TYPES) {
                if (t.equals(plugin.type)) typeOk = true;
            }
            if (!typeOk) continue;
            if (plugin.payload.isEmpty()) {
                // Legacy no-content row: keep it visible so the
                // user can uninstall it, but never enabled.
                plugin.enabled = false;
            } else if (!validatePluginPayload(
                    plugin.type, plugin.payload).isEmpty()) {
                continue;
            }
            out.add(plugin);
        }
        return out;
    }
}
