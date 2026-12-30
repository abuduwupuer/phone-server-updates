package com.phoneserver.app.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v2.2 beginner ("小白") layer: pure-Java logic behind the easy mode.
 *
 * The beginner success path is exactly three steps:
 *   1. choose the source zip   2. tap start   3. copy the address
 * Everything here exists to keep that path free of choices and jargon:
 * mode memory keys, the wizard state machine, the one-sentence status,
 * automatic defaults (PHP version / database / rewrite template), the
 * first-run guide, the help Q&amp;A, and the copy blacklist the tests
 * enforce on easy-mode text.
 */
public final class EasyCore {

    private EasyCore() { }

    // ---- mode ------------------------------------------------------------

    public static final String PREF_EASY_MODE = "easyMode";
    public static final String PREF_ONBOARDING_SEEN = "onboardingSeenV22";

    /** Easy mode is the default for everyone, including upgrades:
        advanced users flip once and the choice is remembered. */
    public static boolean defaultEasyMode() { return true; }

    public static boolean parseEasyMode(Boolean stored) {
        return stored == null ? defaultEasyMode() : stored;
    }

    /** Panel indices kept stable for saved state: 0 server-advanced,
        1 site-settings, 2 database, 3 domain, 4 logs, 5 tools,
        6 home, 7 my sites, 8 mine (was help), 9 payment,
        10 monitor overview. v4.1 five-tab navigation:
        工作台 / 网站 / 收款 / 监控 / 我的. The old 工具 page (5)
        becomes the 监控 tab (its runtime/files cards and the logs
        panel live under 监控 small tabs; its payment card moves
        under 收款), so no old feature loses its entry. */
    public static final int TAB_HOME = 6;
    public static final int TAB_MY_SITES = 7;
    public static final int TAB_PAY = 9;
    public static final int TAB_MONITOR = 5;
    /** Legacy name: the tools panel is the monitor tab's body. */
    public static final int TAB_TOOLS = TAB_MONITOR;
    public static final int TAB_MINE = 8;
    public static final int TAB_HELP = TAB_MINE;
    /** Monitor overview panel (new in v4.1, not a nav tab itself). */
    public static final int PANEL_MONITOR_OVERVIEW = 10;
    /** v4.1 stage 2 sub-pages (not nav tabs): AI workspace and
        capability centre, reached from workbench/monitor/search. */
    public static final int PANEL_AI_WORKSPACE = 11;
    public static final int PANEL_CAPABILITY = 12;

    public static final int[] NAV_TABS =
            {TAB_HOME, TAB_MY_SITES, TAB_PAY, TAB_MONITOR, TAB_MINE};
    public static final String[] NAV_LABELS =
            {"工作台", "网站", "收款", "监控", "我的"};

    /** One navigation for everyone; the old mode flag no longer
        changes tabs (kept in prefs for migration only). */
    public static int[] visibleTabs(boolean easyMode) {
        return NAV_TABS.clone();
    }

    public static int homeTab(boolean easyMode) { return TAB_HOME; }

    public static boolean isTabVisible(boolean easyMode, int tab) {
        for (int t : NAV_TABS) if (t == tab) return true;
        return false;
    }

    /** Old saved tab -> v4.1 nav tab. Old 工具 (5) and logs (4)
        land on 监控; old 首页 (6) is the 工作台. */
    public static int migrateTab(int old) {
        switch (old) {
            case 0: return TAB_HOME;
            case 1: case 2: case 3: return TAB_MY_SITES;
            case 4: case 5: return TAB_MONITOR;
            case TAB_HOME: case TAB_MY_SITES: case TAB_PAY:
            case TAB_MINE: return old;
            default: return TAB_HOME;
        }
    }

    /** Panels stacked (grouped) under each nav tab. Every old panel
        appears exactly once (0 stays the advanced sub-page under
        我的): nothing is lost in the five-tab merge. */
    public static int[] panelsForTab(int tab) {
        switch (tab) {
            case TAB_MY_SITES: return new int[]{7, 1, 2, 3};
            case TAB_PAY: return new int[]{9};
            case TAB_MONITOR: return new int[]{10, 5, 4};
            case TAB_MINE: return new int[]{8};
            case TAB_HOME: default: return new int[]{6};
        }
    }

    // ---- wizard state machine ---------------------------------------------

    public enum Step {
        /** No real site yet: step 1, choose the zip. */
        CHOOSE_ZIP,
        /** Site deployed, server stopped: step 2, tap start. */
        START_SITE,
        /** Running, only this phone / same Wi-Fi can open it. */
        RUNNING_LOCAL,
        /** Public address is being created. */
        PUBLIC_CONNECTING,
        /** Running and anyone with the address can open it: step 3. */
        RUNNING_PUBLIC,
        /** Running, but creating the public address failed. */
        PUBLIC_FAILED
    }

    /**
     * @param hasRealSite a user site is deployed (the bundled sample
     *                    site alone does not count: the beginner still
     *                    needs step 1)
     * @param publicState OFF / CONNECTING / ON / FAILED (tunnel state)
     */
    public static Step wizardStep(boolean hasRealSite, boolean running,
                                  String publicState) {
        if (!hasRealSite) return Step.CHOOSE_ZIP;
        if (!running) return Step.START_SITE;
        if ("ON".equals(publicState)) return Step.RUNNING_PUBLIC;
        if ("CONNECTING".equals(publicState)) return Step.PUBLIC_CONNECTING;
        if ("FAILED".equals(publicState)) return Step.PUBLIC_FAILED;
        return Step.RUNNING_LOCAL;
    }

    /** Which of the three numbered steps is current (1-based). */
    public static int stepNumber(Step s) {
        switch (s) {
            case CHOOSE_ZIP: return 1;
            case START_SITE: return 2;
            default: return 3;
        }
    }

    /** One sentence at the top of the home page: where am I now. */
    public static String statusSentence(Step s, String siteName) {
        String name = siteName == null || siteName.isEmpty()
                ? "网站" : "「" + siteName + "」";
        switch (s) {
            case CHOOSE_ZIP:
                return "还没放网站进来，先选你的源码 zip。";
            case START_SITE:
                return name + "已经放好了，还没启动。";
            case RUNNING_LOCAL:
                return name + "正在运行，你自己和同一 Wi-Fi 的人能打开。";
            case PUBLIC_CONNECTING:
                return name + "正在运行，正在给它生成别人也能打开的网址…";
            case RUNNING_PUBLIC:
                return name + "正在运行，别人可以用下面的网址打开。";
            case PUBLIC_FAILED:
            default:
                return name + "正在运行，但给别人用的网址没生成成功。";
        }
    }

    public static boolean statusIsGood(Step s) {
        return s == Step.RUNNING_LOCAL || s == Step.RUNNING_PUBLIC;
    }

    /** The one big button for this state. */
    public static String primaryButtonText(Step s) {
        switch (s) {
            case CHOOSE_ZIP: return "第 1 步：选择源码 zip";
            case START_SITE: return "第 2 步：启动网站";
            case RUNNING_LOCAL: return "让别人也能打开";
            case PUBLIC_CONNECTING: return "正在生成网址…（点这里取消）";
            case RUNNING_PUBLIC: return "复制网址，发给别人";
            case PUBLIC_FAILED:
            default: return "再试一次生成网址";
        }
    }

    /** One plain sentence under the big button: what happens next. */
    public static String stepHint(Step s) {
        switch (s) {
            case CHOOSE_ZIP:
                return "选好以后 APP 会自己解压、自己配好，你什么都不用填。";
            case START_SITE:
                return "点一下就能打开网站，不用填任何设置。";
            case RUNNING_LOCAL:
                return "现在只有你和同一 Wi-Fi 的人能打开。点上面按钮，"
                        + "不在同一 Wi-Fi 的人也能打开。";
            case PUBLIC_CONNECTING:
                return "一般十几秒到一分钟，网址出来会直接显示在下面。";
            case RUNNING_PUBLIC:
                return "把网址发给别人，对方用浏览器就能打开。"
                        + "这台手机要一直开机、联网。";
            case PUBLIC_FAILED:
            default:
                return "多半是当前网络连不上免费的办法。换个网络再试，"
                        + "或者点「检查一下」看卡在哪。";
        }
    }

    public static final String[] STEP_LABELS = {
            "选源码 zip", "点启动", "复制网址发给别人"};

    // ---- upload entry (v2.5.1) -------------------------------------------
    //
    // Real-device feedback: "简易版没有上传源码的功能". Root cause: the
    // home big button only meant "upload" in CHOOSE_ZIP; once any site
    // existed it became start / public / copy, so the upload entry
    // vanished from home exactly when the user wanted another site.
    // The upload entry is therefore NOT part of the wizard state: it
    // is always visible on easy home and on 我的网站, in every step.

    /** Upload entry is visible in every wizard step, unconditionally. */
    public static boolean uploadEntryVisible(Step s) {
        return s != null;
    }

    /** Persistent upload button label; wording tracks whether a site
        already exists, but it always says 上传 + 源码 zip plainly. */
    public static String uploadButtonText(boolean hasRealSite) {
        return hasRealSite ? "上传新源码 zip" : "上传源码 zip";
    }

    /** Upload flow phases, kept in easy mode end to end. */
    public enum UploadPhase {
        IDLE, PICKING, IMPORTING, DONE, FAILED, CANCELLED
    }

    public enum UploadEvent {
        PICK, SELECTED, PICK_CANCELLED, SUCCEEDED, FAILED,
        CANCELLED, TIMED_OUT, RESET
    }

    /** Upload state machine: every phase can get back to picking a
        file again (retry), and no phase is a dead end. */
    public static UploadPhase nextUploadPhase(UploadPhase phase,
                                              UploadEvent event) {
        if (phase == null) phase = UploadPhase.IDLE;
        if (event == null) return phase;
        switch (event) {
            case PICK:
                return phase == UploadPhase.IMPORTING
                        ? phase : UploadPhase.PICKING;
            case SELECTED:
                return phase == UploadPhase.PICKING
                        ? UploadPhase.IMPORTING : phase;
            case PICK_CANCELLED:
                return phase == UploadPhase.PICKING
                        ? UploadPhase.IDLE : phase;
            case SUCCEEDED:
                return phase == UploadPhase.IMPORTING
                        ? UploadPhase.DONE : phase;
            case FAILED:
            case TIMED_OUT:
                return phase == UploadPhase.IMPORTING
                        ? UploadPhase.FAILED : phase;
            case CANCELLED:
                return phase == UploadPhase.IMPORTING
                        ? UploadPhase.CANCELLED : phase;
            case RESET:
            default:
                return UploadPhase.IDLE;
        }
    }

    /** Zip local-file / empty-archive / spanned-archive signatures.
        The picker must not filter by MIME (some file managers report
        zip files with odd types and the file disappears), so the app
        accepts any file and validates the content here instead. */
    public static boolean isZipMagic(byte[] head) {
        if (head == null || head.length < 4) return false;
        if (head[0] != 'P' || head[1] != 'K') return false;
        return (head[2] == 3 && head[3] == 4)
                || (head[2] == 5 && head[3] == 6)
                || (head[2] == 7 && head[3] == 8);
    }

    /** Plain-language rejection for a non-zip pick, or null if fine. */
    public static String zipPickError(String displayName, byte[] head) {
        if (isZipMagic(head)) return null;
        String name = displayName == null || displayName.isEmpty()
                ? "这个文件" : "「" + displayName + "」";
        return name + "不是 zip 压缩包。"
                + "点「重新选择」，选网站源码的 .zip 文件。";
    }

    // ---- automatic defaults ------------------------------------------------

    /**
     * Recommend a bundled PHP version from what the source declares.
     * Order: an explicit composer.json php constraint wins; known old
     * code (functions removed in PHP 8) goes to 7.4; everything else
     * gets the default 8.3. Never returns an unbundled version.
     */
    public static String recommendPhpVersion(String composerPhpConstraint,
                                             boolean usesRemovedInPhp8,
                                             String framework) {
        String fromConstraint = pickForConstraint(composerPhpConstraint);
        if (fromConstraint != null) return fromConstraint;
        // v4.3.0: new sites default to PHP 8.3 (8.0+). Only an
        // explicit composer constraint above may pick an older version;
        // old-code hints no longer silently downgrade a new site.
        return PhpVersionCore.DEFAULT_ID;
    }

    /** Highest bundled version satisfying a simple constraint, or null
        when there is no usable constraint. Supports ^, ~, >=, >, <=,
        <, exact and x.y.* forms, |-separated alternatives. */
    static String pickForConstraint(String constraint) {
        if (constraint == null || constraint.trim().isEmpty()) return null;
        String best = null;
        for (PhpVersionCore.Version v : PhpVersionCore.VERSIONS) {
            if (satisfies(v.id, constraint)) {
                // Prefer the default when it satisfies: newest is not
                // automatically best for an old site, and 8.3 is the
                // version the rest of the app is tuned for.
                if (PhpVersionCore.DEFAULT_ID.equals(v.id)) return v.id;
                if (best == null
                        || compareVersion(v.id, best) > 0) best = v.id;
            }
        }
        return best;
    }

    static boolean satisfies(String version, String constraint) {
        for (String alt : constraint.split("\\|\\|?")) {
            boolean ok = true;
            boolean any = false;
            for (String part : alt.trim().split("[,\\s]+")) {
                if (part.isEmpty()) continue;
                any = true;
                if (!satisfiesOne(version, part)) { ok = false; break; }
            }
            if (any && ok) return true;
        }
        return false;
    }

    private static boolean satisfiesOne(String version, String part) {
        String p = part.trim();
        if (p.equals("*") || p.equalsIgnoreCase("x")) return true;
        if (p.startsWith("^")) {
            String base = p.substring(1);
            // ^7.4 := >=7.4 <8.0 ; ^8.1 := >=8.1 <9.0
            return compareVersion(version, base) >= 0
                    && major(version) == major(base);
        }
        if (p.startsWith("~")) {
            String base = p.substring(1);
            return compareVersion(version, base) >= 0
                    && major(version) == major(base)
                    && minor(version) >= minor(base);
        }
        if (p.startsWith(">=")) return compareVersion(version, p.substring(2)) >= 0;
        if (p.startsWith("<=")) return compareVersion(version, p.substring(2)) <= 0;
        if (p.startsWith(">")) return compareVersion(version, p.substring(1)) > 0;
        if (p.startsWith("<")) return compareVersion(version, p.substring(1)) < 0;
        if (p.startsWith("=")) p = p.substring(1);
        if (p.endsWith(".*") || p.endsWith(".x")) {
            String base = p.substring(0, p.length() - 2);
            return version.equals(base) || version.startsWith(base + ".");
        }
        return compareVersion(version, p) == 0;
    }

    static int compareVersion(String a, String b) {
        int[] x = parseVersion(a);
        int[] y = parseVersion(b);
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
        }
        return 0;
    }

    private static int[] parseVersion(String v) {
        int[] out = new int[3];
        if (v == null) return out;
        String[] parts = v.trim().split("\\.");
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            String digits = parts[i].replaceAll("[^0-9]", "");
            try { out[i] = digits.isEmpty() ? 0 : Integer.parseInt(digits); }
            catch (NumberFormatException ignored) { out[i] = 0; }
        }
        return out;
    }

    private static int major(String v) { return parseVersion(v)[0]; }
    private static int minor(String v) { return parseVersion(v)[1]; }

    /** Functions removed in PHP 8 that old Chinese site packages still
        call; seeing one means the site wants PHP 7.4. */
    private static final String[] REMOVED_IN_PHP8 = {
            "get_magic_quotes_gpc(", "each(", "create_function(",
            "money_format(", "fgetss("};

    public static boolean usesRemovedInPhp8(String phpSource) {
        if (phpSource == null) return false;
        String s = phpSource.toLowerCase(Locale.ROOT);
        for (String fn : REMOVED_IN_PHP8) if (s.contains(fn)) return true;
        return false;
    }

    /** Read composer.json's require.php, bounded. Null when absent. */
    public static String composerPhpConstraint(File siteRoot) {
        if (siteRoot == null) return null;
        File f = new File(siteRoot, "composer.json");
        if (!f.isFile() || f.length() > 512 * 1024) return null;
        try {
            String text = new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
            Matcher m = Pattern.compile(
                    "\"php\"\\s*:\\s*\"([^\"]+)\"").matcher(text);
            return m.find() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Bounded scan of top-level PHP files for removed functions. */
    public static boolean siteUsesRemovedInPhp8(File siteRoot) {
        if (siteRoot == null || !siteRoot.isDirectory()) return false;
        List<File> queue = new ArrayList<>();
        queue.add(siteRoot);
        int scanned = 0;
        while (!queue.isEmpty() && scanned < 60) {
            File dir = queue.remove(queue.size() - 1);
            File[] kids = dir.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k.isDirectory()) {
                    String n = k.getName();
                    if (!n.equals("vendor") && !n.startsWith(".")) {
                        queue.add(k);
                    }
                } else if (k.getName().toLowerCase(Locale.ROOT)
                        .endsWith(".php") && k.length() <= 256 * 1024) {
                    scanned++;
                    try {
                        String text = new String(
                                Files.readAllBytes(k.toPath()),
                                StandardCharsets.UTF_8);
                        if (usesRemovedInPhp8(text)) return true;
                    } catch (Exception ignored) { }
                    if (scanned >= 60) break;
                }
            }
        }
        return false;
    }

    /** Rewrite template chosen automatically per framework. */
    public static String autoRewriteTemplate(String framework) {
        if ("WordPress".equals(framework)) return "wordpress";
        if ("Laravel".equals(framework)) return "laravel";
        if ("ThinkPHP".equals(framework)) return "thinkphp";
        return "auto";
    }

    /**
     * Deterministic database/user name for a site, so redeploying the
     * same site reuses its database instead of piling up new ones.
     * Always a valid MariaDB identifier (see MariaDbCore).
     */
    public static String autoDbName(String siteId, String siteName) {
        String base = siteName == null ? "" : siteName
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (base.isEmpty() || Character.isDigit(base.charAt(0))) {
            base = "site" + (base.isEmpty() ? "" : "_" + base);
        }
        String suffix = siteId == null ? ""
                : siteId.toLowerCase(Locale.ROOT)
                        .replaceAll("[^a-z0-9]", "");
        if (suffix.length() > 6) suffix = suffix.substring(0, 6);
        String name = suffix.isEmpty() ? base : base + "_" + suffix;
        if (name.length() > 32) name = name.substring(0, 32);
        return name.replaceAll("_+$", "");
    }

    /** One plain sentence telling the user what was decided for them. */
    public static String autoDecisionNote(String phpVersion,
                                          boolean databaseCreated,
                                          String rewriteTemplate) {
        StringBuilder sb = new StringBuilder();
        sb.append("已自动配好：运行环境用 PHP ").append(phpVersion);
        if (databaseCreated) {
            sb.append("，网站存数据的地方（数据库）也建好了");
        }
        if (rewriteTemplate != null && !"auto".equals(rewriteTemplate)) {
            sb.append("，网址规则按这个网站的类型配好了");
        }
        sb.append("。想改的话在「高级功能」里改。");
        return sb.toString();
    }

    // ---- copy rules ---------------------------------------------------------

    /**
     * Terms that must not appear unexplained in easy-mode copy. The
     * test scans the easy UI source block plus every string in this
     * class's guide/FAQ/wizard copy. Advanced pages may use them.
     */
    public static final String[] BANNED_EASY_TERMS = {
            "伪静态", "进程池", "OPcache", "Token", "局域网", "端口",
            "FastCGI", "CGI", "环境变量", "域名", "通道", "部署",
            "运行时", "扩展", "SQL", "MariaDB", "SQLite", "MySQL",
            "FTP", "Composer", "cron", "定时任务", "日志", "引擎",
            "服务器设置", "重启服务器", "外网访问", "自检", "诊断"};

    /** First banned term found in text, or null when clean. */
    public static String bannedTermIn(String text) {
        if (text == null) return null;
        for (String term : BANNED_EASY_TERMS) {
            if (text.contains(term)) return term;
        }
        return null;
    }

    /** Uniform error format: what happened + where to tap. */
    public static String errorText(String problem, String tapWhere) {
        String p = problem == null ? "" : problem.trim();
        if (!p.endsWith("。") && !p.endsWith("！")) p += "。";
        return p + tapWhere;
    }

    // ---- first-run guide ------------------------------------------------------

    public static final String[][] ONBOARDING = {
            {"这台手机就是你的网站",
             "不用买服务器。把网站源码 zip 放进来，这台手机就能把网站打开给别人看。"},
            {"只要三步",
             "1. 选源码 zip\n2. 点启动\n3. 复制网址发给别人\n"
                     + "中间要配的东西，APP 会自己配好。"},
            {"先知道三件事",
             "手机要一直开机、联网，关机网站就停。\n"
                     + "免费网址每次重新开启都会变。\n"
                     + "网站是公开的，知道网址的人都能打开，"
                     + "重要网站记得在高级功能里设访问密码。"},
    };

    // ---- help Q&A ---------------------------------------------------------------

    public static final class Faq {
        public final String question;
        public final String answer;
        public final String actionLabel;  // "" = no button
        public final String actionId;     // handled by MainActivity
        Faq(String q, String a, String label, String id) {
            question = q; answer = a; actionLabel = label; actionId = id;
        }
    }

    public static final Faq[] FAQS = {
            new Faq("网址打不开怎么办？",
                    "先确认工作台显示「正在运行」。还打不开就点下面的检查，"
                            + "它会告诉你卡在哪一步。",
                    "检查一下", "self-check"),
            new Faq("我能打开，别人打不开？",
                    "别人不在你家 Wi-Fi 时，要先在工作台点「让别人也能打开」，"
                            + "等网址生成出来再发给对方。只发你自己看的那个网址，"
                            + "别人是打不开的。",
                    "去工作台开启", "go-home"),
            new Faq("网站打开是空白的？",
                    "多半是网站还没装好，或者它存数据的地方没配好。"
                            + "点下面的检查看提示；还不行就把检查结果截图发给帮你的人。",
                    "检查一下", "self-check"),
            new Faq("忘记网站后台密码了？",
                    "后台密码是网站自己的，不是这个 APP 的。"
                            + "源码包里一般有说明；没有的话要改网站存数据的地方，"
                            + "在高级功能里能看到。",
                    "打开高级功能", "advanced"),
            new Faq("手机要一直开着吗？",
                    "要。网站就住在这台手机里，关机、断网、没电，网站就停。"
                            + "长期开着建议插着电。",
                    "", ""),
            new Faq("费电吗？会不会很烫？",
                    "没人访问时几乎不费电；有人打开网站时会多用一点。"
                            + "一直插电又一直有人访问，手机会发热，这是正常的。",
                    "电池设置", "battery"),
            new Faq("网址为什么每次都不一样？",
                    "免费网址是临时生成的，重新开启就会换一个。"
                            + "想要一直不变的网址，需要你自己的网址名字，"
                            + "在高级功能里配。",
                    "打开高级功能", "advanced"),
            new Faq("换了新源码，怎么更新网站？",
                    "在「我的网站」里点「换新源码」，选新的 zip 就行，"
                            + "网站里存的数据不会丢。",
                    "去我的网站", "go-sites"),
            new Faq("商品、用户、订单会不会丢？怎么备份？",
                    "覆盖安装新版本、换新源码都不会丢。"
                            + "但卸载这个 APP、或者清除它的全部数据，"
                            + "网站和数据就没了，所以不要卸载、不要清数据。"
                            + "重要数据先备份：工作台点「备份恢复」，"
                            + "再点「导出整站备份」，存到手机「下载」里，"
                            + "或者发给自己留一份。以后点「导入备份恢复」"
                            + "选那个文件，商品、用户、订单就都回来了。"
                            + "APP 每天启动时还会自己留一份备份，"
                            + "在「备份 / 恢复」里能看到。",
                    "去工作台备份", "go-home"),
            new Faq("换手机怎么办？东西能跟过去吗？",
                    "这个 APP 是单机版，没有云账号，登录也不会把"
                            + "东西同步到新手机。换手机用「换手机搬家」："
                            + "旧手机在「我的 → 换手机搬家」点"
                            + "「打包发到新手机」，把搬家包发过去；"
                            + "新手机装好这个 APP，在同一个地方点"
                            + "「从旧手机导入」选那个文件，全部网站、"
                            + "商品、订单、收款码、固定网址、密钥和设置"
                            + "就都回来了，不用重新做、不用重新填，"
                            + "固定网址和收款会自动恢复。打包时设了搬家"
                            + "密码的话，导入时要输同样的密码；不设"
                            + "密码密钥是明文，打包前会警告你。",
                    "去换手机搬家", "go-mine"),
    };

    /** Every easy-mode string that must stay jargon-free, for tests. */
    public static List<String> allEasyCopy() {
        List<String> out = new ArrayList<>();
        for (Step s : Step.values()) {
            out.add(statusSentence(s, "示例"));
            out.add(primaryButtonText(s));
            out.add(stepHint(s));
        }
        for (String label : STEP_LABELS) out.add(label);
        for (String[] page : ONBOARDING) {
            out.add(page[0]);
            out.add(page[1]);
        }
        for (Faq f : FAQS) {
            out.add(f.question);
            out.add(f.answer);
            out.add(f.actionLabel);
        }
        out.add(uploadButtonText(false));
        out.add(uploadButtonText(true));
        out.add(zipPickError("示例.txt", new byte[]{1, 2, 3, 4}));
        out.add(autoDecisionNote("8.3", true, "wordpress"));
        out.add(autoDecisionNote("7.4", false, "auto"));
        // v2.5.3 admin + database entries.
        out.add("进入网站后台");
        out.add("看数据库");
        out.add("网站后台和数据");
        // v2.6.0 backup entries.
        out.add("备份 / 恢复");
        out.add("导出整站备份");
        out.add("导入备份恢复");
        out.add("发给自己留一份");
        out.add("覆盖安装不会丢，不要卸载、不要清数据。");
        // v2.9.1 app lock + move pack entries.
        out.add("应用锁（可选）");
        out.add("换手机搬家");
        out.add("打包发到新手机");
        out.add("从旧手机导入");
        out.add(AdminCore.dbSummarySentence("faka.sqlite3", 356352, 37));
        out.add(AdminCore.namedDbSummarySentence("faka", 37));
        out.add(AdminCore.friendlyTableLabel("shop_users"));
        return out;
    }
}
