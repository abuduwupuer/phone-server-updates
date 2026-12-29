package com.phoneserver.app.core;

/**
 * v2.9.1: each of the four bottom pages carries a row of small
 * tabs at the top. Tapping one shows only that group, so no page
 * is one long scroll. Every existing feature belongs to exactly
 * one small tab; nothing is removed. The last small tab of each
 * page is remembered.
 */
public final class SubTabCore {

    private SubTabCore() { }

    // Small-tab indices per bottom page.
    public static final int HOME_WORKBENCH = 0;
    public static final int HOME_ADDRESS = 1;
    public static final int HOME_GUIDE = 2;

    public static final int SITES_MINE = 0;
    public static final int SITES_DB = 1;
    public static final int SITES_DOMAIN = 2;
    public static final int SITES_BACKUP = 3;

    public static final int TOOLS_PAY = 0;
    public static final int TOOLS_RUNTIME = 1;
    public static final int TOOLS_FILES = 2;
    public static final int TOOLS_LOGS = 3;

    public static final int MINE_COMMON = 0;
    public static final int MINE_CHECK = 1;
    public static final int MINE_HELP = 2;
    public static final int MINE_ABOUT = 3;

    /** Labels for a bottom page (EasyCore TAB_*), in display order. */
    public static String[] labels(int tab) {
        switch (tab) {
            case EasyCore.TAB_HOME:
                return new String[]{"工作台", "网址", "向导"};
            case EasyCore.TAB_MY_SITES:
                return new String[]{"我的网站", "数据库", "域名", "备份"};
            case EasyCore.TAB_TOOLS:
                return new String[]{"收款中心", "运行环境", "文件", "监控记录"};
            case EasyCore.TAB_MINE:
                return new String[]{"常用", "检查", "帮助", "关于"};
            default:
                return new String[0];
        }
    }

    public static int count(int tab) {
        return labels(tab).length;
    }

    /** Clamp a saved index into range (0 when unknown). */
    public static int clamp(int tab, int index) {
        int n = count(tab);
        if (n == 0 || index < 0 || index >= n) return 0;
        return index;
    }

    /** Preference key remembering the last small tab of a page. */
    public static String prefKey(int tab) {
        return "subtab_" + tab;
    }
}
