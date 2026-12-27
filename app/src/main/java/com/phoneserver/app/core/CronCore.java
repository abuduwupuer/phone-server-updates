package com.phoneserver.app.core;

import java.io.File;

/**
 * Per-site scheduled PHP script ("cron") due-time logic. Pure Java so
 * the schedule maths is unit-tested; ServerService owns the thread
 * that actually executes the script through the PHP pool/CGI.
 */
public final class CronCore {

    private CronCore() { }

    /** Validate a user-entered cron script path (site-relative .php). */
    public static String validateScript(String script) {
        if (script == null || script.trim().isEmpty()) return null; // off
        String s = script.trim().replace('\\', '/');
        if (s.startsWith("/")) s = s.substring(1);
        if (s.contains("..") || s.contains(":") || s.contains("\0")) {
            return "定时脚本只能填站点里的相对路径，比如 cron.php。";
        }
        if (!s.toLowerCase(java.util.Locale.ROOT).endsWith(".php")) {
            return "定时脚本必须是 .php 文件，比如 cron.php。";
        }
        for (String seg : s.split("/")) {
            if (seg.startsWith(".") && seg.length() > 1) {
                return "定时脚本不能放在隐藏目录里。";
            }
        }
        return null;
    }

    public static String normalizeScript(String script) {
        if (script == null) return "";
        String s = script.trim().replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        return s;
    }

    /** Clamp interval minutes into a sane range (1 minute .. 7 days). */
    public static int sanitizeIntervalMin(int minutes) {
        if (minutes <= 0) return 0; // disabled
        return Math.max(1, Math.min(7 * 24 * 60, minutes));
    }

    public static boolean isDue(long lastRunMs, int intervalMin, long nowMs) {
        int interval = sanitizeIntervalMin(intervalMin);
        if (interval <= 0) return false;
        if (lastRunMs <= 0) return true;
        return nowMs - lastRunMs >= interval * 60000L;
    }

    /** Resolve the script inside the site root, or null when missing /
        escaping the root (symlink-safe via canonical paths). */
    public static File resolveScript(File rootDir, String script) {
        String s = normalizeScript(script);
        if (s.isEmpty() || validateScript(s) != null || rootDir == null) {
            return null;
        }
        try {
            File root = rootDir.getCanonicalFile();
            File f = new File(root, s.replace('/', File.separatorChar))
                    .getCanonicalFile();
            if (!f.getPath().startsWith(root.getPath() + File.separator)) {
                return null;
            }
            return f.isFile() ? f : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static String describe(String script, int intervalMin) {
        String s = normalizeScript(script);
        int interval = sanitizeIntervalMin(intervalMin);
        if (s.isEmpty() || interval <= 0) return "未开启";
        String every = interval < 60
                ? "每 " + interval + " 分钟"
                : interval % (24 * 60) == 0
                        ? "每 " + (interval / (24 * 60)) + " 天"
                        : interval % 60 == 0
                                ? "每 " + (interval / 60) + " 小时"
                                : "每 " + interval + " 分钟";
        return every + "运行 " + s;
    }
}
