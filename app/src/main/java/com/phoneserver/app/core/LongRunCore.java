package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v6.9.0 个人商城长期运行模式 (pure logic, desktop-testable).
 * Reuses existing wiring: foreground service, boot autostart,
 * battery-optimisation guide, bundled cloudflared named tunnel,
 * MariaDB on 127.0.0.1, whole-site snapshots. This core only adds
 * the conservative resource profile + honest health/backup rules.
 * It never claims the process can never be killed by Android.
 */
public final class LongRunCore {
    private LongRunCore() { }

    public static final String PREF_MODE = "longrun_mode";
    public static final String PREF_WORKERS = "longrun_php_workers";
    public static final int DEFAULT_WORKERS = 2;
    public static final int DEFAULT_MEMORY_MB = 256;
    public static final int DB_BUFFER_POOL_MB = 64;
    public static final double TEMP_WARN_C = 45.0;
    public static final double TEMP_STOP_C = 50.0;
    public static final long DISK_WARN_MB = 2048;
    public static final long DISK_CRITICAL_MB = 500;
    public static final long DAILY_MS = 24L * 3600_000L;
    public static final long WEEKLY_MS = 7L * DAILY_MS;
    public static final int MAX_RECOVERIES = 3;

    /** PHP resident processes: personal-shop profile is 2-3 only. */
    public static int clampWorkers(int v) {
        return v <= 2 ? 2 : 3;
    }

    /** memory_limit default 256MB; a site value already chosen by
        the user is kept (clamped to the existing 64..1024 range). */
    public static int effectiveMemoryMb(int siteMb) {
        if (siteMb <= 0) return DEFAULT_MEMORY_MB;
        return Math.max(64, Math.min(1024, siteMb));
    }

    /** 0 normal / 1 warn / 2 stop high load / -1 unknown.
        Input is Android battery temperature in tenths of °C. */
    public static int tempLevel(int tenthsC) {
        if (tenthsC <= 0) return -1;
        double c = tenthsC / 10.0;
        if (c >= TEMP_STOP_C) return 2;
        if (c >= TEMP_WARN_C) return 1;
        return 0;
    }

    public static String tempText(int tenthsC) {
        if (tenthsC <= 0) return "温度暂不可用（系统未提供）";
        return String.format(Locale.ROOT, "电池温度 %.1f°C", tenthsC / 10.0);
    }

    /** 0 ok / 1 warn / 2 critical / -1 unknown. */
    public static int diskLevel(long freeMb) {
        if (freeMb < 0) return -1;
        if (freeMb < DISK_CRITICAL_MB) return 2;
        if (freeMb < DISK_WARN_MB) return 1;
        return 0;
    }

    /** Finite recovery: at most MAX_RECOVERIES automatic restarts
        in a rolling hour, then stop and tell the user (no loop). */
    public static boolean recoveryAllowed(int attemptsInHour) {
        return attemptsInHour >= 0 && attemptsInHour < MAX_RECOVERIES;
    }

    public static long recoveryBackoffMs(int attempt) {
        int a = Math.max(0, Math.min(4, attempt));
        return Math.min(600_000L, 30_000L << a);
    }

    public static boolean dailyDbDue(long lastMs, long nowMs) {
        return lastMs <= 0 || nowMs - lastMs >= DAILY_MS;
    }

    public static boolean weeklyFullDue(long lastMs, long nowMs) {
        return lastMs <= 0 || nowMs - lastMs >= WEEKLY_MS;
    }

    /** Strip token/password-shaped values before any log line. */
    public static String redact(String line) {
        if (line == null) return "";
        return line.replaceAll("(?i)(token|password|passwd|secret|key)"
                + "(\\s*[:=]\\s*)\\S+", "$1$2***")
                .replaceAll("eyJ[A-Za-z0-9_\\-]{20,}", "***");
    }

    /** Constant-time-ish CSRF/session token comparison. */
    public static boolean tokenMatches(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        int diff = a.length() ^ b.length();
        int n = Math.max(a.length(), b.length());
        for (int i = 0; i < n; i++) {
            char ca = i < a.length() ? a.charAt(i) : 0;
            char cb = i < b.length() ? b.charAt(i) : 0;
            diff |= ca ^ cb;
        }
        return diff == 0;
    }

    /** Simple fixed-window rate limit decision for admin actions. */
    public static boolean rateAllowed(int countInWindow, int limit) {
        return limit > 0 && countInWindow < limit;
    }

    public static final class Status {
        public boolean modeOn;
        public boolean webRunning;
        public boolean phpRunning;
        public boolean dbRunning;
        public boolean tunnelOn;
        public boolean cloudflaredBundled;
        public boolean batteryExempt;
        public boolean autostartOn;
        public int workers = DEFAULT_WORKERS;
        public int memoryMb = DEFAULT_MEMORY_MB;
        public int webPort = 8080;
        public int dbPort = 3306;
        public int tempTenthsC = -1;
        public long diskFreeMb = -1;
        public long uptimeMs = 0;
        public long lastDbBackupMs = 0;
        public long lastFullBackupMs = 0;
        public String domain = "";
        public String tunnelError = "";
        public String siteRoot = "";
        public String logDir = "";
        public String cpuMemText = "";
    }

    private static String yn(boolean b, String yes, String no) {
        return b ? yes : no;
    }

    /** Independent Web/PHP/DB/Tunnel status + visible paths/ports.
        Unknowns are stated, never faked green. */
    public static List<String> statusLines(Status s, long nowMs) {
        List<String> out = new ArrayList<>();
        if (s == null) s = new Status();
        out.add("个人商城长期运行模式：" + yn(s.modeOn, "已开启", "未开启")
                + "（PHP 常驻进程 " + clampWorkers(s.workers)
                + " 个，memory_limit " + effectiveMemoryMb(s.memoryMb)
                + "MB，数据库缓存保守 " + DB_BUFFER_POOL_MB + "MB）");
        out.add("Web：" + yn(s.webRunning, "运行中", "未运行")
                + "，本机端口 " + s.webPort);
        out.add("PHP：" + yn(s.phpRunning, "运行中", "未运行/每请求启动"));
        out.add("数据库 MariaDB：" + yn(s.dbRunning, "运行中", "未运行")
                + "，只听 127.0.0.1:" + s.dbPort
                + "，不暴露公网，不需要开放路由器端口");
        out.add("Cloudflare Tunnel：" + yn(s.tunnelOn, "已连接", "未连接")
                + (s.cloudflaredBundled
                        ? "（cloudflared 已内置，Token 在域名页填写，加密保存不写日志）"
                        : "（未内置 cloudflared 二进制，不能假装连通）")
                + (s.domain.isEmpty() ? ""
                        : "，域名 " + s.domain + " → 127.0.0.1:" + s.webPort)
                + (s.tunnelError.isEmpty() ? ""
                        : "，失败原因：" + redact(s.tunnelError)));
        out.add(tempText(s.tempTenthsC)
                + (tempLevel(s.tempTenthsC) == 2
                        ? "，已达停高负载线：自动暂停外网通道降温，本地商城与数据库不强杀"
                        : tempLevel(s.tempTenthsC) == 1
                        ? "，偏高，注意通风/充电发热" : ""));
        out.add(s.diskFreeMb < 0 ? "磁盘剩余：暂不可用"
                : "磁盘剩余约 " + s.diskFreeMb + "MB"
                + (diskLevel(s.diskFreeMb) == 2
                        ? "，空间不足告警：备份/上传可能失败，请清理"
                        : diskLevel(s.diskFreeMb) == 1
                        ? "，偏低，建议清理旧备份" : ""));
        if (!s.cpuMemText.isEmpty()) out.add(s.cpuMemText);
        out.add("已运行 " + NotifyCore.formatUptime(Math.max(0, s.uptimeMs))
                + "；前台服务运行中，电池优化豁免："
                + yn(s.batteryExempt, "已豁免", "未豁免（请到电池优化设置允许后台）")
                + "；开机自启：" + yn(s.autostartOn, "已开", "未开"));
        out.add("网站根目录：" + (s.siteRoot.isEmpty() ? "未选网站" : s.siteRoot));
        out.add("日志目录：" + (s.logDir.isEmpty() ? "APP 私有目录" : s.logDir)
                + "（备份与日志不通过公网提供下载）");
        out.add("备份：每日数据库备份"
                + (s.lastDbBackupMs > 0
                        ? "上次 " + BackupCore.formatWhen(s.lastDbBackupMs)
                        : "尚未做过")
                + "；每周完整备份"
                + (s.lastFullBackupMs > 0
                        ? "上次 " + BackupCore.formatWhen(s.lastFullBackupMs)
                        : "尚未做过")
                + "，失败会通知告警");
        out.add("说明：安卓系统仍可能杀进程，本模式只能降低概率、"
                + "有限次自动恢复（每小时最多 " + MAX_RECOVERIES
                + " 次，防无限重启），不承诺永不被杀。"
                + "24/168 小时、锁屏、断网恢复等真机稳定性 NOT TESTED。");
        return out;
    }
}
