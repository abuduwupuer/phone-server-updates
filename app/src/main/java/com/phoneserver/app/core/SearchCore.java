package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v4.1 stage 2: global search + notification centre (pure Java).
 *
 * Search indexes what the user actually has — sites, domains,
 * databases, payment orders, log lines and settings entries —
 * and ranks exact/prefix matches first. The notification centre
 * unifies real events (server/site/payment anomalies, backup
 * failures, network/channel drops, security warnings) from the
 * persisted history plus current-state alerts, de-duplicated,
 * with read state. Nothing here invents entries.
 */
public final class SearchCore {

    private SearchCore() { }

    public static final String CAT_SITE = "网站";
    public static final String CAT_DOMAIN = "域名";
    public static final String CAT_DATABASE = "数据库";
    public static final String CAT_ORDER = "收款订单";
    public static final String CAT_LOG = "日志";
    public static final String CAT_SETTING = "设置";

    public static final class Item {
        public String category = "";
        public String title = "";
        public String detail = "";
        /** Navigation target code the UI understands. */
        public String target = "";

        public Item(String category, String title, String detail,
                    String target) {
            this.category = category == null ? "" : category;
            this.title = title == null ? "" : title;
            this.detail = detail == null ? "" : detail;
            this.target = target == null ? "" : target;
        }
    }

    /** Ranked search; empty query returns everything (capped). */
    public static List<Item> search(List<Item> index, String query,
                                    int cap) {
        List<Item> out = new ArrayList<>();
        if (index == null) return out;
        String q = query == null ? ""
                : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            for (Item item : index) {
                if (item != null) out.add(item);
                if (out.size() >= cap) break;
            }
            return out;
        }
        List<Item> exact = new ArrayList<>();
        List<Item> prefix = new ArrayList<>();
        List<Item> contains = new ArrayList<>();
        for (Item item : index) {
            if (item == null) continue;
            String title = item.title.toLowerCase(Locale.ROOT);
            String hay = (item.category + " " + item.title + " "
                    + item.detail).toLowerCase(Locale.ROOT);
            if (title.equals(q)) exact.add(item);
            else if (title.startsWith(q)) prefix.add(item);
            else if (hay.contains(q)) contains.add(item);
        }
        out.addAll(exact);
        out.addAll(prefix);
        out.addAll(contains);
        while (out.size() > cap) out.remove(out.size() - 1);
        return out;
    }

    /** Settings entries that really exist in the app. */
    public static List<Item> settingItems() {
        List<Item> out = new ArrayList<>();
        String[][] rows = {
                {"外观主题与强调色", "我的 → 外观", "mine-appearance"},
                {"轻量动画开关", "我的 → 外观", "mine-appearance"},
                {"应用锁", "我的 → 常用", "mine-common"},
                {"换手机搬家", "我的 → 常用", "mine-common"},
                {"检查更新", "我的 → 常用", "mine-common"},
                {"固定域名与外网", "网站 → 域名", "sites-domain"},
                {"数据库管理", "网站 → 数据库", "sites-db"},
                {"整站备份与恢复", "网站 → 备份", "sites-backup"},
                {"收款中心与开通检查", "收款页", "pay"},
                {"AI 工作空间", "工作台 → AI 智能管家", "ai"},
                {"能力中心（定时/WebDAV/告警等）", "工作台入口", "capability"},
                {"监控与运行环境", "监控 → 运行环境", "monitor-runtime"},
                {"文件与代码编辑器", "监控 → 文件", "monitor-files"},
                {"监控记录与日志", "监控 → 监控记录", "monitor-logs"},
                {"服务器高级设置", "我的 → 关于", "advanced"},
        };
        for (String[] r : rows) {
            out.add(new Item(CAT_SETTING, r[0], r[1], r[2]));
        }
        return out;
    }

    // ---- notification centre --------------------------------------

    public static final String N_SERVER = "服务器";
    public static final String N_SITE = "网站";
    public static final String N_PAY = "收款异常";
    public static final String N_BACKUP = "备份失败";
    public static final String N_NETWORK = "网络中断";
    public static final String N_SECURITY = "安全警告";

    public static final class Notice {
        public String id = "";       // stable de-dupe key
        public String category = "";
        public String title = "";
        public long atMs;
        public boolean read;
    }

    /**
     * Build notices from persisted history lines. Only anomaly-
     * class events become notices (visits/normal pay stay out).
     * Newest first, de-duplicated by type+minute+detail.
     */
    public static List<Notice> noticesFromHistory(
            List<String> historyLines, int cap) {
        List<Notice> out = new ArrayList<>();
        if (historyLines == null) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = historyLines.size() - 1; i >= 0; i--) {
            String[] p = HistoryCore.parse(historyLines.get(i));
            if (p == null) continue;
            String type = p[1];
            String detail = p[2] == null ? "" : p[2];
            String category = categoryFor(type, detail);
            if (category == null) continue;
            long at;
            try {
                at = Long.parseLong(p[0].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            String id = type + "|" + (at / 60_000L) + "|"
                    + detail.hashCode();
            if (!seen.add(id)) continue;
            Notice n = new Notice();
            n.id = id;
            n.category = category;
            n.title = detail;
            n.atMs = at;
            out.add(n);
            if (out.size() >= cap) break;
        }
        return out;
    }

    private static String categoryFor(String type, String detail) {
        String d = detail == null ? "" : detail;
        if (HistoryCore.ANOMALY.equals(type)) {
            if (d.contains("备份")) return N_BACKUP;
            if (d.contains("收款") || d.contains("回调")
                    || d.contains("发卡")) return N_PAY;
            if (d.contains("通道") || d.contains("外网")
                    || d.contains("网络") || d.contains("额度")) {
                return N_NETWORK;
            }
            if (d.contains("密码") || d.contains("安全")
                    || d.contains("警告页")) return N_SECURITY;
            return N_SERVER;
        }
        if (HistoryCore.CHANNEL.equals(type)
                && (d.contains("失败") || d.contains("断")
                        || d.contains("失效") || d.contains("冷却"))) {
            return N_NETWORK;
        }
        if (HistoryCore.PROBE.equals(type)
                && (d.contains("失败") || d.contains("打不开"))) {
            return N_SITE;
        }
        if (HistoryCore.BACKUP.equals(type)
                && d.contains("失败")) {
            return N_BACKUP;
        }
        if (HistoryCore.PAY.equals(type)
                && (d.contains("失败") || d.contains("待人工")
                        || d.contains("异常"))) {
            return N_PAY;
        }
        return null;
    }

    /** Current-state alert (e.g. pay manual waiting now). */
    public static Notice currentAlert(String category, String title,
                                      long nowMs) {
        Notice n = new Notice();
        n.category = category;
        n.title = title;
        n.atMs = nowMs;
        n.id = "current|" + category + "|" + title.hashCode();
        return n;
    }

    /** Merge current alerts ahead of history, de-duplicated. */
    public static List<Notice> merge(List<Notice> current,
                                     List<Notice> history,
                                     int cap) {
        List<Notice> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (current != null) {
            for (Notice n : current) {
                if (n != null && seen.add(n.id)) out.add(n);
            }
        }
        if (history != null) {
            for (Notice n : history) {
                if (n != null && seen.add(n.id)) out.add(n);
            }
        }
        while (out.size() > cap) out.remove(out.size() - 1);
        return out;
    }

    public static int unreadCount(List<Notice> notices,
                                  java.util.Set<String> readIds) {
        int n = 0;
        if (notices == null) return 0;
        for (Notice notice : notices) {
            if (notice != null
                    && (readIds == null || !readIds.contains(notice.id))) {
                n++;
            }
        }
        return n;
    }

    /** Persist read ids as newline text, capped. */
    public static String encodeReadIds(java.util.Set<String> ids) {
        StringBuilder sb = new StringBuilder();
        if (ids == null) return "";
        int n = 0;
        for (String id : ids) {
            if (id == null || id.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(id.replace("\n", ""));
            if (++n >= 200) break;
        }
        return sb.toString();
    }

    public static java.util.Set<String> decodeReadIds(String raw) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String id = line.trim();
            if (!id.isEmpty()) out.add(id);
        }
        return out;
    }
}
