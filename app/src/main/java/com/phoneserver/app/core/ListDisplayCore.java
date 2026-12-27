package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v2.9.2: lists and log boxes grow with their content instead of
 * starting out long. Empty means one short line; a few entries
 * show in full; many entries show only the newest few until the
 * user taps to expand, so no page starts as one long scroll of
 * mostly-nothing.
 */
public final class ListDisplayCore {

    private ListDisplayCore() { }

    /** Log lines shown before the user expands. */
    public static final int LOG_COLLAPSED = 8;
    /** Hard cap even when expanded (newest kept). */
    public static final int LOG_EXPANDED = 80;
    /** Receipt records shown before expanding. */
    public static final int RECORDS_COLLAPSED = 5;
    /** Database tables shown before expanding. */
    public static final int TABLES_COLLAPSED = 10;

    /** Drop blank lines: they are height with nothing in it. */
    public static List<String> nonBlank(List<String> lines) {
        List<String> out = new ArrayList<>();
        if (lines == null) return out;
        for (String l : lines) {
            if (l != null && !l.trim().isEmpty()) out.add(l);
        }
        return out;
    }

    /**
     * The slice to show: collapsed keeps the newest {@code limit}
     * entries (lists here are oldest-first), expanded keeps up to
     * {@code expandedLimit}. Never returns more than asked.
     */
    public static <T> List<T> visible(List<T> items, boolean expanded,
                                      int limit, int expandedLimit) {
        if (items == null || items.isEmpty()) return new ArrayList<>();
        int cap = expanded ? expandedLimit : limit;
        if (cap <= 0) cap = limit;
        if (items.size() <= cap) return new ArrayList<>(items);
        return new ArrayList<>(
                items.subList(items.size() - cap, items.size()));
    }

    /** Same cap for newest-first lists (receipt records). */
    public static <T> List<T> headVisible(List<T> items,
                                          boolean expanded,
                                          int limit,
                                          int expandedLimit) {
        if (items == null || items.isEmpty()) return new ArrayList<>();
        int cap = expanded ? expandedLimit : limit;
        if (cap <= 0) cap = limit;
        if (items.size() <= cap) return new ArrayList<>(items);
        return new ArrayList<>(items.subList(0, cap));
    }

    /** True when an expand/collapse toggle is worth showing. */
    public static boolean needsToggle(int total, int limit) {
        return total > limit;
    }

    /** Toggle button copy, e.g. 展开全部 80 条 / 收起，只看最近 8 条. */
    public static String toggleLabel(int total, boolean expanded,
                                     int limit) {
        return expanded ? "收起，只看最近 " + limit + " 条"
                : "展开全部 " + total + " 条";
    }

    /**
     * Log box text: empty is one short line, otherwise exactly the
     * visible lines joined, with no trailing blank line padding
     * the box taller than its content.
     */
    public static String logText(List<String> lines, boolean expanded) {
        List<String> clean = nonBlank(lines);
        if (clean.isEmpty()) return "暂无记录";
        return String.join("\n",
                visible(clean, expanded, LOG_COLLAPSED, LOG_EXPANDED));
    }

    /** Lines the log box will occupy (empty state counts as one). */
    public static int logLineCount(List<String> lines, boolean expanded) {
        List<String> clean = nonBlank(lines);
        if (clean.isEmpty()) return 1;
        return visible(clean, expanded, LOG_COLLAPSED,
                LOG_EXPANDED).size();
    }
}
