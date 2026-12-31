package com.phoneserver.app.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Registry + classification for collapsible help text (v2.1).
 *
 * User feedback on a real phone: "界面全是字" — every card carried a
 * paragraph of explanation, so status and buttons drowned. Rule now:
 * long explanation/tutorial/risk-detail text is HELP or RISK and is
 * folded by default behind the card header's 「说明」toggle; only
 * status, addresses, errors and one-line risk reminders stay visible
 * (MUST_VISIBLE). Expanded state is remembered per id; the default
 * for every registered section is collapsed.
 *
 * Pure Java so the classification completeness test can scan the UI
 * sources on the desktop JVM and fail if a long static hint is added
 * outside this registry again.
 */
public final class HelpCore {

    public enum Kind {
        /** Status / address / error / empty-state: always on screen. */
        MUST_VISIBLE,
        /** Explanation or tutorial: folded behind 「说明」. */
        HELP,
        /** Risk: one short line visible, detail folded. */
        RISK
    }

    /** Every collapsible section in the six tabs. UI code must use
        exactly these ids (test-enforced), each exactly once. */
    public static final String[] IDS = {
            // 服务器
            "server-address", "server-public", "server-settings",
            "server-php-runtime",
            // 站点
            "sites-settings", "sites-php-settings",
            "sites-backup",
            // 数据库
            "db-manage", "db-sql", "db-backup", "db-env",
            // 域名
            "domain-mode", "domain-free", "domain-custom", "domain-freedns",
            // 日志
            "logs-run",
            // 工具
            "tools-maria", "tools-php-version", "tools-java", "tools-engine",
            "tools-ftp", "tools-editor", "tools-composer",
            "tools-mail", "tools-web-admin",
            "tools-multi-site",
            // v4.1 监控 page
            "monitor-page",
            // v4.1 stage 2 AI workspace / capability centre
            "ai-workspace-quick", "cap-cron",
            // v6.5.1 收款系统 / MPay listener source note
            "cap-mpay",
            // v4.1.6 换手机搬家
            "move-pack",
    };

    private static final Set<String> ID_SET =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList(IDS)));

    /** Static text longer than this (or multi-line) counts as a long
        explanation that must be folded, not shown inline. */
    public static final int LONG_TEXT_CHARS = 42;

    private HelpCore() { }

    public static boolean isRegistered(String id) {
        return id != null && ID_SET.contains(id);
    }

    /** SharedPreferences key remembering one section's expanded state. */
    public static String prefKey(String id) {
        return "helpExpanded:" + id;
    }

    /** Nothing is expanded until the user asks for it. */
    public static boolean defaultExpanded(String id) {
        return false;
    }

    public static boolean isLongHelp(String text) {
        if (text == null) return false;
        String t = text.trim();
        return t.length() > LONG_TEXT_CHARS || t.contains("\n");
    }

    /** HELP always folds; RISK folds its detail (short line stays);
        MUST_VISIBLE never folds, however long the status/error is. */
    public static boolean shouldCollapse(Kind kind, String text) {
        if (kind == Kind.MUST_VISIBLE) return false;
        return isLongHelp(text);
    }
}
