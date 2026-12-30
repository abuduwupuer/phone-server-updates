package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v2.6.4 notification copy: pure-Java logic for everything the app
 * tells the user through Android notifications — the always-on
 * server status, the public address changing or
 * about to expire, backups finishing, the server stopping, and the
 * periodic "still alive" heartbeat line.
 *
 * This class only owns channel ids and wording. Creating the
 * channels and posting the notifications is the Android layer's
 * job. All copy is beginner-facing, so it must stay clear of
 * {@link EasyCore#BANNED_EASY_TERMS}; the tests scan
 * {@link #allCopy()} for that. Caller-supplied text (a stop reason,
 * a site name) is passed through as-is, except that a stop reason
 * containing a banned term is dropped instead of shown unexplained.
 */
public final class NotifyCore {

    private NotifyCore() { }

    // ---- notification channels -------------------------------------------

    // v2.10.9: channel ids gained a _v2 suffix. vivo OriginOS
    // appeared to cache the old channels' green themed icon;
    // fresh ids force the shade to re-read the app icon. The
    // Android layer migrates user channel settings and deletes
    // the old ids. In-app switches are preferences, unaffected.
    /** Always-on "server is running" status. */
    public static final String CHANNEL_SERVER_STATUS = "server_status_v2";
    /** Public address changed or about to expire. */
    public static final String CHANNEL_CHANNEL_EVENT = "channel_event_v2";
    /** Backup done, server stopped, and other system news. */
    public static final String CHANNEL_SYSTEM_EVENT = "system_event_v2";

    /** Every channel id, in creation order. */
    public static final String[] ALL_CHANNEL_IDS = {
            CHANNEL_SERVER_STATUS, CHANNEL_CHANNEL_EVENT,
            CHANNEL_SYSTEM_EVENT};

    /** Beginner-facing channel name shown in the phone's settings. */
    public static String channelName(String channelId) {
        if (CHANNEL_SERVER_STATUS.equals(channelId)) return "服务器状态";
        if (CHANNEL_CHANNEL_EVENT.equals(channelId)) return "网址变化提醒";
        if (CHANNEL_SYSTEM_EVENT.equals(channelId)) return "重要提醒";
        return "提醒";
    }

    // ---- small formatters ---------------------------------------------------

    /**
     * How long the server has been up, in plain Chinese:
     * "不到 1 分钟" / "5 分钟" / "2 小时" / "2 小时 5 分钟" /
     * "3 天" / "3 天 4 小时". Negative input reads as just started.
     */
    public static String formatUptime(long ms) {
        if (ms < 60_000L) return "不到 1 分钟";
        long minutes = ms / 60_000L;
        if (minutes < 60) return minutes + " 分钟";
        long hours = minutes / 60;
        if (hours < 24) {
            long rest = minutes % 60;
            return rest == 0 ? hours + " 小时"
                    : hours + " 小时 " + rest + " 分钟";
        }
        long days = hours / 24;
        long restHours = hours % 24;
        return restHours == 0 ? days + " 天"
                : days + " 天 " + restHours + " 小时";
    }

    /** Cents to "¥12.05" (exact cents, never float). */
    public static String formatMoney(long cents) {
        long abs = Math.abs(cents);
        long yuan = abs / 100;
        long fen = abs % 100;
        return (cents < 0 ? "-¥" : "¥") + yuan + "."
                + (fen < 10 ? "0" : "") + fen;
    }

    // ---- public address -------------------------------------------------------

    /** The free public address was replaced; the old one is dead. */
    public static String channelSwitchedText(String newUrl) {
        String url = newUrl == null ? "" : newUrl.trim();
        if (url.isEmpty()) {
            return "网址正在重新生成，好了会再提醒你。";
        }
        return "网址已更新：" + url
                + "。旧网址不能用了，把新网址发给别人。";
    }

    /** The free public address is about to expire and be replaced. */
    public static String expiryText(int minutes) {
        if (minutes <= 0) {
            return "免费网址马上要到期了，正在帮你换新的，换好会提醒你。";
        }
        return "免费网址还有 " + minutes
                + " 分钟到期，APP 会提前帮你换新的，不用你管。";
    }

    // ---- backup / stopped ------------------------------------------------------

    /** A backup finished. Site name may be null/empty. */
    public static String backupDoneText(String siteName) {
        String name = siteName == null ? "" : siteName.trim();
        String head = name.isEmpty() ? "网站备份好了"
                : "「" + name + "」备份好了";
        return head + "。以后手机出问题，也能把网站和数据找回来。";
    }

    /**
     * The server stopped and the site is unreachable. The reason is
     * shown only when it is plain enough for a beginner; jargon
     * reasons are dropped rather than shown unexplained.
     */
    public static String serverStoppedText(String reason) {
        String r = reason == null ? "" : reason.trim();
        String head = "服务器停了";
        if (!r.isEmpty() && EasyCore.bannedTermIn(r) == null) {
            head += "（" + r + "）";
        }
        return head + "，网站现在打不开。打开 APP 点「启动网站」就能恢复。";
    }

    // ---- heartbeat ---------------------------------------------------------------

    /**
     * One "still alive" line: does the site open, and how fast.
     *
     * @param latencyMs how long the site took to open, &lt; 0
     *                  when not measured yet
     * @param nowMs     kept for signature stability / future use
     */
    public static String heartbeatText(boolean healthOk,
                                       long latencyMs,
                                       long nowMs) {
        StringBuilder sb = new StringBuilder("服务器运行中 · ");
        if (!healthOk) {
            sb.append("网站现在打不开，请打开 APP 看一下");
        } else if (latencyMs < 0) {
            sb.append("网站能打开，速度还没测");
        } else {
            sb.append("网站能打开（约 ").append(latencyMs).append(" 毫秒）");
        }
        return sb.toString();
    }

    /** "刚刚" / "5 分钟前" / "2 小时前" / "3 天前"; future = 刚刚. */
    static String agoText(long diffMs) {
        if (diffMs < 60_000L) return "刚刚";
        long minutes = diffMs / 60_000L;
        if (minutes < 60) return minutes + " 分钟前";
        long hours = minutes / 60;
        if (hours < 24) return hours + " 小时前";
        return (hours / 24) + " 天前";
    }

    // ---- always-on status ---------------------------------------------------------

    /**
     * Lines for the always-on status notification, top to bottom:
     * what is running, the address to share, speed + uptime, and
     * today's visits. Unknown values (null url, negative
     * latency or counts) read as "not yet" instead of fake numbers.
     */
    public static List<String> persistentLines(String siteName,
                                               String publicUrl,
                                               long latencyMs,
                                               long uptimeMs,
                                               int todayVisits) {
        List<String> lines = new ArrayList<>();
        String name = siteName == null ? "" : siteName.trim();
        lines.add(name.isEmpty() ? "网站正在运行"
                : "「" + name + "」正在运行");

        String url = publicUrl == null ? "" : publicUrl.trim();
        lines.add(url.isEmpty() ? "网址还没生成好，打开 APP 看一下" : url);

        String speed = latencyMs < 0 ? "打开速度还没测"
                : "打开速度约 " + latencyMs + " 毫秒";
        lines.add(speed + " · 已运行 " + formatUptime(uptimeMs));

        StringBuilder today = new StringBuilder("今天");
        boolean any = false;
        if (todayVisits >= 0) {
            today.append("访问 ").append(todayVisits).append(" 次");
            any = true;
        }
        lines.add(any ? today.toString() : "今天的情况打开 APP 就能看到");
        return lines;
    }

    /** {@link #persistentLines} joined with newlines. */
    public static String persistentText(String siteName, String publicUrl,
                                        long latencyMs, long uptimeMs,
                                        int todayVisits) {
        StringBuilder sb = new StringBuilder();
        for (String line : persistentLines(siteName, publicUrl, latencyMs,
                uptimeMs, todayVisits)) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    /** Every beginner-facing string here, for the banned-term scan. */
    public static List<String> allCopy() {
        List<String> out = new ArrayList<>();
        for (String id : ALL_CHANNEL_IDS) out.add(channelName(id));
        out.add(formatUptime(0));
        out.add(formatUptime(5 * 60_000L));
        out.add(formatUptime(2 * 3_600_000L + 5 * 60_000L));
        out.add(formatUptime(3 * 86_400_000L + 4 * 3_600_000L));
        out.add(channelSwitchedText("https://example.com"));
        out.add(channelSwitchedText(null));
        out.add(expiryText(10));
        out.add(expiryText(0));
        out.add(backupDoneText("我的网站"));
        out.add(backupDoneText(null));
        out.add(serverStoppedText(null));
        out.add(serverStoppedText("手机没电关机了"));
        long now = 1_700_000_000_000L;
        out.add(heartbeatText(true, 120, now));
        out.add(heartbeatText(false, -1, now));
        out.addAll(persistentLines("我的网站", "https://example.com",
                120, 2 * 3_600_000L, 12));
        out.addAll(persistentLines(null, null, -1, 0, -1));
        return out;
    }
}
