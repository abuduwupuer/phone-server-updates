package com.phoneserver.app.core;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v3.7.0 persisted history events (V4.0 stage 5).
 *
 * Before this, "what happened" lived in three places that each
 * forgot differently: the scrolling server log (rotated at
 * 512KB, mixed with debug lines), in-memory tunnel state (gone
 * on process death). There was no durable answer to "when
 * did the tunnel die last night / did anyone visit".
 *
 * Now the events that matter are appended to one small
 * history file, one line each:
 *   epochMs|type|detail
 * Types: visit / channel / probe / backup / maria /
 * anomaly. The file is capped (newest {@link #MAX_LINES}
 * lines kept); visit lines are only written for counted page
 * visits, probe lines only for failures/recoveries, so a busy
 * site still keeps days of history. Details are single-line
 * and length-capped; secrets are redacted by the Android
 * layer before anything reaches disk (same as the server log).
 */
public final class HistoryCore {

    private HistoryCore() { }

    public static final int MAX_LINES = 2000;
    public static final int MAX_DETAIL = 220;

    public static final String VISIT = "visit";
    public static final String CHANNEL = "channel";
    public static final String PROBE = "probe";
    public static final String BACKUP = "backup";
    public static final String MARIA = "maria";
    public static final String ANOMALY = "anomaly";

    private static String typeLabel(String type) {
        if (type == null) return "事件";
        switch (type) {
            case VISIT: return "访问";
            case CHANNEL: return "通道";
            case PROBE: return "探活";
            case BACKUP: return "备份";
            case MARIA: return "数据库";
            case ANOMALY: return "异常";
            default: return "事件";
        }
    }

    /** One history line, or "" when there is nothing to record. */
    public static String format(long atMs, String type, String detail) {
        String d = detail == null ? "" : detail
                .replace('\n', ' ').replace('\r', ' ')
                .replace('|', ' ').trim();
        if (d.isEmpty()) return "";
        if (d.length() > MAX_DETAIL) d = d.substring(0, MAX_DETAIL);
        String t = type == null || type.isEmpty() ? ANOMALY : type;
        return atMs + "|" + t + "|" + d;
    }

    /** {epochMs, type, detail} or null for a junk line. */
    public static String[] parse(String line) {
        if (line == null) return null;
        int first = line.indexOf('|');
        int second = first < 0 ? -1 : line.indexOf('|', first + 1);
        if (first <= 0 || second < 0) return null;
        String ts = line.substring(0, first).trim();
        try {
            Long.parseLong(ts);
        } catch (NumberFormatException e) {
            return null;
        }
        return new String[]{ts,
                line.substring(first + 1, second).trim(),
                line.substring(second + 1).trim()};
    }

    /** Keep only the newest {@link #MAX_LINES} valid lines. */
    public static List<String> prune(List<String> lines) {
        List<String> valid = new ArrayList<>();
        if (lines != null) {
            for (String l : lines) {
                if (parse(l) != null) valid.add(l);
            }
        }
        if (valid.size() <= MAX_LINES) return valid;
        return new ArrayList<>(valid.subList(
                valid.size() - MAX_LINES, valid.size()));
    }

    /** Human line for the record page: "[12-29 21:03] 通道 …". */
    public static String display(String line) {
        String[] p = parse(line);
        if (p == null) return "";
        long at = Long.parseLong(p[0]);
        String when = new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
                .format(new Date(at));
        return "[" + when + "] " + typeLabel(p[1]) + " " + p[2];
    }

    /** Newest-first human lines, capped for display. */
    public static List<String> displayLines(List<String> lines,
                                            int cap) {
        List<String> out = new ArrayList<>();
        if (lines == null) return out;
        for (int i = lines.size() - 1; i >= 0 && out.size() < cap; i--) {
            String d = display(lines.get(i));
            if (!d.isEmpty()) out.add(d);
        }
        return out;
    }

    /** A visit detail written for the owner's own preview. */
    public static boolean isLocalVisitDetail(String detail) {
        return detail != null
                && detail.trim().startsWith("本机打开");
    }

    /**
     * Count page visits since a timestamp, split by source.
     * v6.7.3 (audit #19): traffic labelled "external visitors"
     * must not include the owner's local previews, which are
     * recorded with a 本机打开 detail. Legacy visit lines from
     * before the split have no such marker and stay external,
     * matching how the persisted counter migrated them.
     */
    public static long countVisitsSince(List<String> lines,
                                        long sinceMs,
                                        boolean external) {
        long n = 0;
        if (lines == null) return 0;
        for (String l : lines) {
            String[] p = parse(l);
            if (p != null && p[1].equals(VISIT)
                    && Long.parseLong(p[0]) >= sinceMs
                    && isLocalVisitDetail(p[2]) != external) n++;
        }
        return n;
    }

    /** Count of events of one type since a timestamp. */
    public static long countSince(List<String> lines, String type,
                                  long sinceMs) {
        long n = 0;
        if (lines == null) return 0;
        for (String l : lines) {
            String[] p = parse(l);
            if (p != null && p[1].equals(type)
                    && Long.parseLong(p[0]) >= sinceMs) n++;
        }
        return n;
    }
}
