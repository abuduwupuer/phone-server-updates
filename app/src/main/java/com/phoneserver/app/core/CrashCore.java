package com.phoneserver.app.core;

import java.util.List;

/**
 * v6.5.2 crash-aftermath logic (pure): a recorded crash stays
 * pending until the user opens the run log or dismisses the
 * workbench banner. Old versions only wrote the crash into the
 * run log, so the log is also scanned as a fallback.
 */
public final class CrashCore {

    private CrashCore() { }

    public static final String LOG_MARKER = "APP 崩溃了";

    /** Show the banner when a crash is newer than the last ack. */
    public static boolean shouldShow(long crashAtMs, long ackAtMs) {
        return crashAtMs > 0 && crashAtMs > ackAtMs;
    }

    /** Last crash line in the run log, or "" when none. */
    public static String lastCrashLine(List<String> lines) {
        if (lines == null) return "";
        for (int i = lines.size() - 1; i >= 0; i--) {
            String l = lines.get(i);
            if (l != null && l.contains(LOG_MARKER)) return l;
        }
        return "";
    }

    /** One short banner sentence; never leaks a stack trace. */
    public static String bannerText(String summary) {
        String s = summary == null ? "" : summary.trim();
        if (s.length() > 80) s = s.substring(0, 80) + "…";
        return s.isEmpty()
                ? "上次打开时 APP 崩溃过。点「看运行记录」截图发我。"
                : "上次崩溃：" + s + "。点「看运行记录」截图发我。";
    }
}
