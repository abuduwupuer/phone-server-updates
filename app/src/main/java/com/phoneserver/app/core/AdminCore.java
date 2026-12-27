package com.phoneserver.app.core;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v2.5.3: find a site's own admin （后台） entrance so one tap in the
 * app opens the site's admin login page, plus the plain-language
 * helpers behind the easy-mode database viewer.
 *
 * Detection is file-structure only (no network, no executing site
 * code): well-known login paths first, then a bounded scan of
 * top-level admin-ish directories/files. The 发卡商城 package ships
 * admin/login.php next to admin/index.php; the login page must win,
 * which is why exact login candidates are checked before directory
 * indexes.
 */
public final class AdminCore {

    private AdminCore() { }

    /** Exact login pages, best first. Returned as-is when the file
        exists under the site root. */
    private static final String[] LOGIN_CANDIDATES = {
            "admin/login.php",
            "admin.php",
            "wp-admin/index.php",
            "backend/login.php",
            "manage/login.php",
            "manager/login.php",
            "houtai/login.php",
            "admin_login.php",
            "login_admin.php",
            "dede/login.php",
    };

    /** Directory entrances: dir exists and has an index page.
        Returned with a trailing slash. */
    private static final String[] DIR_CANDIDATES = {
            "admin",
            "wp-admin",
            "backend",
            "manage",
            "manager",
            "houtai",
            "administrator",
    };

    private static final String[] INDEX_NAMES = {
            "index.php", "index.html", "index.htm", "default.php"};

    /**
     * Detect the admin entrance path relative to the site root
     * (no leading slash), or null when nothing looks like an admin.
     */
    public static String detectAdminPath(File siteRoot) {
        if (siteRoot == null || !siteRoot.isDirectory()) return null;
        for (String c : LOGIN_CANDIDATES) {
            if (new File(siteRoot, c).isFile()) {
                return "wp-admin/index.php".equals(c) ? "wp-admin/" : c;
            }
        }
        for (String d : DIR_CANDIDATES) {
            File dir = new File(siteRoot, d);
            if (dir.isDirectory() && hasIndex(dir)) return d + "/";
        }
        // Bounded structure scan: any top-level directory whose name
        // says admin/manage/backend/houtai and that holds a login or
        // index page; any top-level *admin*.php file.
        File[] kids = siteRoot.listFiles();
        if (kids == null) return null;
        List<File> dirs = new ArrayList<>();
        for (File k : kids) {
            String name = k.getName();
            String lower = name.toLowerCase(Locale.ROOT);
            if (k.isDirectory()) {
                if (isAdminishName(lower)) dirs.add(k);
            } else if (lower.endsWith(".php") && lower.contains("admin")) {
                return name;
            }
        }
        for (File dir : dirs) {
            if (new File(dir, "login.php").isFile()) {
                return dir.getName() + "/login.php";
            }
            if (hasIndex(dir)) return dir.getName() + "/";
        }
        return null;
    }

    private static boolean isAdminishName(String lowerName) {
        return lowerName.contains("admin") || lowerName.contains("manage")
                || lowerName.contains("backend") || lowerName.contains("houtai");
    }

    private static boolean hasIndex(File dir) {
        for (String idx : INDEX_NAMES) {
            if (new File(dir, idx).isFile()) return true;
        }
        return false;
    }

    /**
     * Normalize a path the user typed by hand. Accepts "admin",
     * "/admin/login.php" or a full pasted address like
     * "http://127.0.0.1:8080/admin/login.php" (only the path part is
     * kept). Returns null for anything unsafe or empty: no "..", no
     * backslashes, no scheme tricks, no spaces.
     */
    public static String normalizeAdminPath(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty()) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            int hostEnd = s.indexOf('/', s.indexOf("://") + 3);
            if (hostEnd < 0) return null;
            s = s.substring(hostEnd + 1);
        }
        while (s.startsWith("/")) s = s.substring(1);
        if (s.isEmpty() || s.length() > 200) return null;
        if (s.contains("..") || s.contains("\\") || s.contains(" ")
                || s.contains("://") || s.startsWith(".")) {
            return null;
        }
        // Letters, digits and the punctuation real admin paths use.
        if (!s.matches("[A-Za-z0-9._\\-/]+(\\?[A-Za-z0-9._\\-=&%]*)?")) {
            return null;
        }
        return s;
    }

    /** Join a base address (with or without trailing slash) and an
        admin path into one openable URL. */
    public static String adminUrl(String baseAddress, String adminPath) {
        if (baseAddress == null || adminPath == null) return null;
        String base = baseAddress.endsWith("/")
                ? baseAddress : baseAddress + "/";
        String path = adminPath;
        while (path.startsWith("/")) path = path.substring(1);
        return base + path;
    }

    // ---- easy database viewer copy -------------------------------------
    //
    // Easy mode never shows raw table names alone: known tables get a
    // Chinese name first, original name kept after it so nothing is
    // hidden. Prefixes like shop_ / wp_ are stripped before lookup.

    private static final String[][] TABLE_LABELS = {
            {"users", "用户"}, {"user", "用户"}, {"members", "会员"},
            {"orders", "订单"}, {"order", "订单"},
            {"products", "商品"}, {"goods", "商品"}, {"items", "商品"},
            {"cards", "卡密"}, {"card", "卡密"}, {"coupons", "优惠券"},
            {"categories", "分类"}, {"category", "分类"},
            {"admins", "管理员"}, {"admin", "管理员"},
            {"settings", "设置"}, {"config", "设置"}, {"options", "设置"},
            {"posts", "文章"}, {"comments", "评论"},
            {"payments", "支付记录"}, {"recharges", "充值记录"},
            {"money_logs", "余额记录"}, {"balance_logs", "余额记录"},
            {"withdrawals", "提现记录"}, {"banners", "轮播图"},
            {"notices", "公告"}, {"announcements", "公告"},
            {"groups", "分组"}, {"levels", "等级"},
            {"subsites", "分站"}, {"logs", "记录"},
    };

    /** "用户（shop_users）" for known tables, plain name otherwise. */
    public static String friendlyTableLabel(String tableName) {
        if (tableName == null || tableName.isEmpty()) return "";
        String core = tableName.toLowerCase(Locale.ROOT);
        int us = core.indexOf('_');
        if (us > 0 && us < core.length() - 1) {
            String stripped = core.substring(us + 1);
            for (String[] pair : TABLE_LABELS) {
                if (pair[0].equals(stripped)) {
                    return pair[1] + "（" + tableName + "）";
                }
            }
        }
        for (String[] pair : TABLE_LABELS) {
            if (pair[0].equals(core)) {
                return pair[1] + "（" + tableName + "）";
            }
        }
        return tableName;
    }

    /**
     * One plain sentence: where this site's data lives. Easy mode
     * wording (no engine jargon): the file name / database name is
     * shown, the technology name is not.
     */
    public static String dbSummarySentence(String fileName, long sizeBytes,
                                           int tableCount) {
        StringBuilder sb = new StringBuilder("这台手机里存着它的数据");
        if (fileName != null && !fileName.isEmpty()) {
            sb.append("：文件 ").append(fileName);
            if (sizeBytes > 0) {
                sb.append("，").append(HttpServerCore.humanSize(sizeBytes));
            }
            if (tableCount >= 0) {
                sb.append("，一共 ").append(tableCount).append(" 张表");
            }
            
        }
        sb.append("。");
        return sb.toString();
    }

    /** Same, for a named database in the built-in database service. */
    public static String namedDbSummarySentence(String dbName,
                                                int tableCount) {
        StringBuilder sb = new StringBuilder("这台手机里存着它的数据，在数据库「");
        sb.append(dbName == null ? "" : dbName).append("」里");
        if (tableCount >= 0) {
            sb.append("，一共 ").append(tableCount).append(" 张表");
        }
        sb.append("。");
        return sb.toString();
    }
}
