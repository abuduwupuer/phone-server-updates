package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * v4.0.0 AI 智能管家 — read-only diagnosis core (pure Java).
 *
 * Hard boundaries, enforced here and in AiButlerUi:
 *  - READ ONLY. This core only turns an already-collected,
 *    whitelisted snapshot into (a) local rule findings and
 *    (b) a sanitized prompt for the user's own AI endpoint.
 *    It has no API that can start/stop/restart anything, edit
 *    files, change settings, confirm payments or run code.
 *    Every suggested action is text steps for the human.
 *  - WHITELIST ONLY. The snapshot carries categories, booleans
 *    and counts (server on/off, tunnel state, pending-payment
 *    count, history counts) plus sanitized recent event/log
 *    lines. It never carries site names, domains, URLs, IPs,
 *    order numbers, amounts, file paths or any secret. The
 *    Android layer must not read other secrets to build it;
 *    sanitize() is the second line of defence for log text.
 *  - OFF BY DEFAULT / FAIL-SAFE. No AI configuration means the
 *    local rules still answer. An unreachable or broken AI
 *    endpoint only loses the AI paragraph; serving, tunnels
 *    and payments never depend on this code.
 */
public final class AiDiagCore {

    private AiDiagCore() { }

    // Diagnosis categories (UI chips).
    public static final String CAT_ALL = "all";
    public static final String CAT_WEBSITE = "website";
    public static final String CAT_PHP = "php";
    public static final String CAT_DATABASE = "database";
    public static final String CAT_PAYMENT = "payment";
    public static final String CAT_TUNNEL = "tunnel";
    public static final String CAT_SECURITY = "security";

    public static final String[] CATEGORIES = {
            CAT_ALL, CAT_WEBSITE, CAT_PHP, CAT_DATABASE,
            CAT_PAYMENT, CAT_TUNNEL, CAT_SECURITY};

    public static String categoryLabel(String cat) {
        if (cat == null) return "全面诊断";
        switch (cat) {
            case CAT_WEBSITE: return "网站打不开";
            case CAT_PHP: return "PHP 出错";
            case CAT_DATABASE: return "数据库";
            case CAT_PAYMENT: return "收款未确认";
            case CAT_TUNNEL: return "隧道 / 外网";
            case CAT_SECURITY: return "安全检查";
            default: return "全面诊断";
        }
    }

    /** What the butler is allowed to look at. Shown in the UI. */
    public static final String[] READ_ONLY_WHITELIST = {
            "服务器 / 外网通道的开关状态与通道类别、延迟档位",
            "当前网站类型（PHP / Java / 静态）与 PHP 版本号",
            "数据库类型与 MariaDB 是否在运行",
            "收款监听开关、通知使用权、待处理 / 回调失败笔数",
            "近 24 小时历史事件计数（访问/收款/通道/探活/备份/异常）",
            "最近的历史事件与运行记录（发送前自动脱敏）",
            "是否配了固定域名、是否设了访问密码（只看有无，不读内容）",
    };

    public static final String READ_ONLY_PROMISE =
            "只读诊断：管家只看上面这些状态，不会自己启动、停止、"
            + "重启或修改任何东西，也不会读你的密码和密钥。"
            + "需要动手的地方只会写成步骤，由你自己确认后操作。";

    /**
     * Whitelisted snapshot. Every field is a category, boolean
     * or count; free text only via sanitized event/log lines.
     */
    public static final class Snapshot {
        public String appVersion = "";
        public boolean hasSite;
        public String siteType = "UNKNOWN";   // PHP/JAVA/STATIC/...
        public String phpVersion = "";        // e.g. 8.3
        public boolean serverRunning;
        public String tunnelState = "OFF";    // OFF/CONNECTING/ON/FAILED
        public String tunnelProvider = "";    // category label only
        public boolean tunnelVisitorScreen;   // warning-page channel
        public long tunnelLatencyMs = -1;
        public boolean fixedDomainConfigured;
        public boolean accessPasswordSet;     // presence only
        public boolean corsEnabled;
        public boolean legacyCompat;
        public boolean mariaRunning;
        public boolean mariaInitialized;
        public String dbKind = "unknown";     // sqlite/mysql/unknown
        public boolean payEnabled;
        public boolean payListenerConnected;
        public boolean payNotificationAccess;
        public boolean payBoundSiteMissing;
        public int payWaiting;
        public int payManual;
        public int payFailed;
        public int payTodayConfirmed;
        public long storageFreeMb = -1;
        public int historyVisits24h;
        public int historyPay24h;
        public int historyChannel24h;
        public int historyProbeFail24h;
        public int historyBackup24h;
        public int historyAnomaly24h;
        public final List<String> recentEvents = new ArrayList<>();
        public final List<String> recentLogs = new ArrayList<>();
    }

    public static final class Finding {
        public final String severity; // 高 / 中 / 低 / 正常
        public final String title;
        public final String evidence;
        public final String steps;

        Finding(String severity, String title, String evidence,
                String steps) {
            this.severity = severity;
            this.title = title;
            this.evidence = evidence;
            this.steps = steps;
        }
    }

    // ---- sanitization -------------------------------------------------

    private static final Pattern URL = Pattern.compile(
            "(?i)\\b(?:https?|wss?|ftp)://\\S+");
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern IPV4 = Pattern.compile(
            "\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d+)?\\b");
    private static final Pattern DOMAIN = Pattern.compile(
            "(?i)\\b(?:[a-z0-9-]+\\.)+(?:com|net|org|cn|io|me|top|"
            + "xyz|site|online|app|dev|de5\\.net|workers\\.dev|"
            + "trycloudflare\\.com|pinggy\\.link|loca\\.lt|"
            + "localhost\\.run|serveo\\.net|bore\\.pub|"
            + "tunnelmole\\.net)\\b(?::\\d+)?(?:/\\S*)?");
    private static final Pattern SECRET_KV = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|token|api[_-]?key|"
            + "access[_-]?key|authorization|cookie|session|"
            + "app[_-]?key|private[_-]?key)\\b\\s*[:=]\\s*\\S+");
    private static final Pattern BEARER = Pattern.compile(
            "(?i)\\bbearer\\s+\\S+");
    private static final Pattern LONG_TOKEN = Pattern.compile(
            "\\b[A-Za-z0-9_\\-+/=]{24,}\\b");
    private static final Pattern LONG_HEX = Pattern.compile(
            "\\b[0-9a-fA-F]{16,}\\b");
    private static final Pattern UUID = Pattern.compile(
            "(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}"
            + "-[0-9a-f]{12}\\b");
    private static final Pattern PHONE = Pattern.compile(
            "\\b1[3-9]\\d{9}\\b");
    private static final Pattern LONG_DIGITS = Pattern.compile(
            "\\b\\d{10,}\\b");
    private static final Pattern AMOUNT = Pattern.compile(
            "(?:¥|￥|RMB|CNY)\\s*\\d+(?:\\.\\d+)?");
    private static final Pattern ABS_PATH = Pattern.compile(
            "(?:/[A-Za-z0-9._\\-]+){2,}");
    private static final Pattern WIN_PATH = Pattern.compile(
            "[A-Za-z]:\\\\\\S+");

    /**
     * Strip anything that could identify the user, their site,
     * their customers or a secret from one log/event line.
     * Conservative on purpose: losing a detail is fine, leaking
     * one is not.
     */
    public static String sanitize(String line) {
        if (line == null) return "";
        String s = line.replace('\n', ' ').replace('\r', ' ')
                .replaceAll("[\\x00-\\x1F\\x7F]", " ");
        s = URL.matcher(s).replaceAll("[网址已隐藏]");
        s = EMAIL.matcher(s).replaceAll("[邮箱已隐藏]");
        s = SECRET_KV.matcher(s).replaceAll("$1=[已隐藏]");
        s = BEARER.matcher(s).replaceAll("Bearer [已隐藏]");
        s = UUID.matcher(s).replaceAll("[编号已隐藏]");
        s = DOMAIN.matcher(s).replaceAll("[域名已隐藏]");
        s = IPV4.matcher(s).replaceAll("[IP已隐藏]");
        s = WIN_PATH.matcher(s).replaceAll("[路径已隐藏]");
        s = ABS_PATH.matcher(s).replaceAll("[路径已隐藏]");
        s = AMOUNT.matcher(s).replaceAll("[金额已隐藏]");
        s = PHONE.matcher(s).replaceAll("[号码已隐藏]");
        s = LONG_HEX.matcher(s).replaceAll("[长串已隐藏]");
        s = LONG_TOKEN.matcher(s).replaceAll("[长串已隐藏]");
        s = LONG_DIGITS.matcher(s).replaceAll("[长数字已隐藏]");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > 220) s = s.substring(0, 220) + "…";
        return s;
    }

    public static List<String> sanitizeLines(List<String> lines,
                                             int cap) {
        List<String> out = new ArrayList<>();
        if (lines == null) return out;
        int from = Math.max(0, lines.size() - cap);
        for (int i = from; i < lines.size(); i++) {
            String s = sanitize(lines.get(i));
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static String safeCategory(String v, String fallback) {
        if (v == null) return fallback;
        String s = v.trim().toUpperCase(Locale.ROOT);
        return s.matches("[A-Z0-9_\\-]{1,24}") ? s : fallback;
    }

    private static String safeVersion(String v) {
        if (v == null) return "";
        String s = v.trim();
        return s.matches("[0-9.]{1,12}") ? s : "";
    }

    private static String latencyBucket(long ms) {
        if (ms < 0) return "未测";
        if (ms < 300) return "很快(<300ms)";
        if (ms < 800) return "正常(300-800ms)";
        if (ms < 2000) return "偏慢(0.8-2s)";
        return "很慢(>2s)";
    }

    // ---- local rule diagnosis ------------------------------------------

    private static boolean wanted(String cat, String... cats) {
        if (cat == null || CAT_ALL.equals(cat)) return true;
        for (String c : cats) if (c.equals(cat)) return true;
        return false;
    }

    private static boolean logsContain(Snapshot s, String... keys) {
        List<String> all = new ArrayList<>(s.recentLogs);
        all.addAll(s.recentEvents);
        for (String line : all) {
            String low = line.toLowerCase(Locale.ROOT);
            for (String k : keys) {
                if (low.contains(k.toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Rule findings from real state. Never empty. */
    public static List<Finding> localFindings(Snapshot s,
                                              String cat) {
        List<Finding> out = new ArrayList<>();
        if (s == null) s = new Snapshot();

        if (wanted(cat, CAT_WEBSITE, CAT_TUNNEL, CAT_PHP)) {
            if (!s.hasSite) {
                out.add(new Finding("高", "还没有网站",
                        "当前没有选中的网站。",
                        "1) 工作台点「上传源码」选网站 zip；"
                        + "2) 放好后点「启动网站」；"
                        + "3) 再开外网把网址发给别人。"));
            } else if (!s.serverRunning) {
                out.add(new Finding("高", "网站没有启动",
                        "服务器当前是停止状态，别人和本机都打不开。",
                        "1) 回工作台点「启动网站」；"
                        + "2) 启动后先在本机打开看看；"
                        + "3) 本机能开再开外网。"));
            }
        }

        if (wanted(cat, CAT_TUNNEL, CAT_WEBSITE)) {
            if (s.serverRunning && "OFF".equals(s.tunnelState)) {
                out.add(new Finding("中", "外网没有打开",
                        "网站在本机运行，但外网通道是关的，"
                        + "不在同一 Wi-Fi 的人打不开。",
                        "1) 工作台点「开外网」；"
                        + "2) 等生成网址后复制发给别人；"
                        + "3) 配了固定域名时等它同步完成再测。"));
            } else if ("FAILED".equals(s.tunnelState)) {
                out.add(new Finding("高", "外网通道连不上",
                        "通道状态为失败"
                        + (s.historyChannel24h > 0
                                ? "，近 24 小时有 "
                                        + s.historyChannel24h
                                        + " 次通道事件" : "")
                        + "。免费通道在当前网络下可能被拦或额度用完。",
                        "1) 先关 VPN 再试（VPN 会让通道绕路）；"
                        + "2) 首页关外网再开外网重连；"
                        + "3) 还不行点「测速换最快的网址」换通道；"
                        + "4) 监控→监控记录看通道失败原因那一行。"));
            } else if ("CONNECTING".equals(s.tunnelState)) {
                out.add(new Finding("低", "外网正在连接",
                        "通道还在连接中，网址可能还没生成或刚生成。",
                        "等 10~30 秒再打开网址；超过 2 分钟没好，"
                        + "关外网再开一次。"));
            } else if ("ON".equals(s.tunnelState)
                    && s.tunnelLatencyMs >= 2000) {
                out.add(new Finding("中", "外网打开很慢",
                        "最近一次延迟档位：" + latencyBucket(
                                s.tunnelLatencyMs)
                        + "。免费通道服务器在国外，慢多半是通道和网络。",
                        "1) 点「测速换最快的网址」换一条；"
                        + "2) 关 VPN 对比一次；"
                        + "3) 手机尽量连稳定的 Wi-Fi 并插电。"));
            }
            if (s.fixedDomainConfigured && s.tunnelVisitorScreen) {
                out.add(new Finding("高", "固定域名落到了警告页通道",
                        "已配固定域名，但当前通道是带提示页的那类，"
                        + "访客会先看到警告页而不是商城。",
                        "1) 首页关外网再开外网，等无警告通道连上；"
                        + "2) 等固定域名同步完成后再打开域名；"
                        + "3) 还出现警告页，把监控→监控记录里通道那行截图留存。"));
            }
            if (s.historyProbeFail24h >= 3) {
                out.add(new Finding("中", "外网探活多次失败",
                        "近 24 小时探活失败/恢复事件 "
                                + s.historyProbeFail24h + " 次，"
                                + "说明通道时断时续。",
                        "1) 检查手机网络和 VPN；"
                        + "2) 关电池优化、允许后台运行；"
                        + "3) 换一条通道后观察半小时。"));
            }
        }

        if (wanted(cat, CAT_PHP, CAT_WEBSITE)) {
            if (logsContain(s, "fatal error", "parse error",
                    "syntax error")) {
                out.add(new Finding("高", "PHP 有致命/语法错误",
                        "最近记录里出现 PHP Fatal/Parse error，"
                        + "页面多半白屏或 500。",
                        "1) 监控→运行环境确认 PHP 版本和源码要求一致"
                        + "（老源码试 7.4，新源码用 8.2 以上）；"
                        + "2) 看 PHP 出错记录定位到文件行号；"
                        + "3) 改代码前先导出整站备份。"));
            } else if (logsContain(s, "warning:", "notice:",
                    "deprecated")) {
                out.add(new Finding("低", "PHP 有警告（一般不影响打开）",
                        "记录里有 Warning/Notice/Deprecated，"
                        + "多为版本兼容提醒。",
                        "页面能正常用可先不管；页面异常时试着换一个"
                        + "PHP 版本再重启网站对比。"));
            }
            if ("PHP".equals(safeCategory(s.siteType, ""))
                    && ("7.3".equals(s.phpVersion)
                            || "7.4".equals(s.phpVersion))) {
                out.add(new Finding("中", "PHP 版本已停止安全更新",
                        "当前站点用 PHP " + s.phpVersion
                                + "（EOL），只适合临时跑老源码。",
                        "源码支持的话切到 8.2 以上再重启；"
                        + "必须用旧版时给站点设访问密码，"
                        + "不要长期开外网。"));
            }
        }

        if (wanted(cat, CAT_DATABASE, CAT_WEBSITE)) {
            if (logsContain(s, "数据库连接失败", "can't connect",
                    "connection refused", "access denied for user",
                    "unknown database", "no such table",
                    "database is locked")) {
                out.add(new Finding("高", "数据库连接/表有问题",
                        "最近记录里有数据库连接失败或表不存在一类报错。",
                        "1) 监控→运行环境看 MariaDB 是否在运行，"
                        + "没运行先启动；"
                        + "2) SQLite 站点在网站→数据库确认数据文件还在；"
                        + "3) 恢复备份前先导出当前整站备份，"
                        + "不要直接覆盖。"));
            } else if ("mysql".equals(s.dbKind) && !s.mariaRunning) {
                out.add(new Finding("高", "站点需要 MySQL 但 MariaDB 没运行",
                        "站点用 MySQL 数据库，MariaDB 当前停止，"
                        + "页面会报连接失败。",
                        "1) 监控→运行环境启动 MariaDB；"
                        + "2) 等它就绪后重启网站；"
                        + "3) 还报错看监控→监控记录里数据库那行。"));
            } else if ("mysql".equals(s.dbKind) && s.mariaRunning) {
                out.add(new Finding("正常", "MariaDB 正在运行",
                        "站点数据库类型 MySQL，MariaDB 运行中。",
                        "页面仍报错时看 PHP 出错记录，"
                        + "多半是站点配置里的库名/账号对不上。"));
            } else if ("sqlite".equals(s.dbKind)) {
                out.add(new Finding("正常", "站点用 SQLite",
                        "SQLite 不需要单独启动数据库服务。",
                        "数据异常时在网站→数据库看表，"
                        + "改数据前先导出备份。"));
            }
        }

        if (wanted(cat, CAT_PAYMENT)) {
            if (!s.payEnabled) {
                out.add(new Finding("中", "收款监听没打开",
                        "自动确认开关是关的，付款后不会自动发卡。",
                        "1) 收款中心打开「开启收款监听」；"
                        + "2) 按开通检查逐项开好；"
                        + "3) 真付一笔小额测试单确认自动发卡。"));
            } else {
                if (!s.payNotificationAccess) {
                    out.add(new Finding("高", "没给通知使用权",
                            "APP 读不到微信/支付宝到账通知，"
                            + "付了也不会自动确认。",
                            "收款中心点「开通知使用权」，"
                            + "在系统设置里允许本 APP 读取通知，"
                            + "回来点「刷新检查」。"));
                } else if (!s.payListenerConnected) {
                    out.add(new Finding("中", "收款监听未连接",
                            "通知使用权已给，但监听服务当前没连上。",
                            "1) 关再开一次收款监听开关；"
                            + "2) 关电池优化、允许自启动；"
                            + "3) 回收款中心看监听状态变正常。"));
                }
                if (s.payBoundSiteMissing) {
                    out.add(new Finding("高", "收款绑定的网站被删了",
                            "收款暂停中，到账会先保存在待处理里，"
                            + "不会确认到别的商城。",
                            "收款中心重新选择绑定网站，"
                            + "绑好后待处理会自动补发。"));
                }
                if (s.payManual > 0) {
                    out.add(new Finding("高", "有待人工处理的收款",
                            "待匹配/待人工 " + s.payManual
                                    + " 笔：金额对不上、迟付或分不清订单时"
                                    + "不会自动发卡，这是防误配。",
                            "收款中心→待人工处理逐笔核对："
                            + "确认是订单款就选订单确认，"
                            + "不是就驳回；不要重复确认同一笔。"));
                }
                if (s.payFailed > 0) {
                    out.add(new Finding("高", "有回调失败的收款",
                            "回调失败 " + s.payFailed
                                    + " 笔：多次没连上商城或发卡失败。",
                            "1) 先确认网站在运行、能打开；"
                            + "2) 收款中心对待处理点重发；"
                            + "3) 还失败看商城后台订单状态再手动确认。"));
                }
                if (s.payWaiting > 0) {
                    out.add(new Finding("低", "有收款在等待自动确认",
                            "等待中 " + s.payWaiting
                                    + " 笔，正在重试回调商城。",
                            "等 1~2 分钟看是否自动确认；"
                            + "网站没开时先启动网站。"));
                }
                if (s.payManual == 0 && s.payFailed == 0
                        && s.payWaiting == 0
                        && s.payNotificationAccess
                        && s.payListenerConnected
                        && !s.payBoundSiteMissing) {
                    out.add(new Finding("正常", "收款链路当前正常",
                            "监听已连接、无待处理，今日自动确认 "
                                    + s.payTodayConfirmed + " 笔。",
                            "新订单付款后应自动发卡；"
                            + "没确认时先看微信/支付宝到账通知有没有来。"));
                }
            }
        }

        if (wanted(cat, CAT_SECURITY)) {
            if ("ON".equals(s.tunnelState) && !s.accessPasswordSet
                    && !s.fixedDomainConfigured) {
                out.add(new Finding("低", "外网网址谁拿到都能打开",
                        "外网已开、没设访问密码、也没配固定域名，"
                        + "网址只适合发给顾客，不要发到公开地方。",
                        "商城类站点靠商城自己的账号体系即可；"
                        + "后台类站点建议在网站设置里设访问密码。"));
            }
            if (s.corsEnabled) {
                out.add(new Finding("中", "站点跨域（CORS）开着",
                        "任何网站都能跨域读这个站点接口，"
                        + "商城/后台类站点不要开。",
                        "网站→我的网站→这个网站的设置里关掉跨域，"
                        + "保存后重启网站。"));
            }
            if (s.legacyCompat) {
                out.add(new Finding("中", "PHP 兼容放宽开着",
                        "legacyCompat 放宽了危险函数限制，"
                        + "只为跑老源码临时开。",
                        "源码能跑就关掉它再重启；"
                        + "来路不明的源码不要开外网。"));
            }
            if (s.historyAnomaly24h > 0) {
                out.add(new Finding("中", "近 24 小时有异常事件",
                        "异常事件 " + s.historyAnomaly24h
                                + " 次（通道全灭/额度/备份/数据库等）。",
                        "监控→监控记录看历史事件里异常那几行，"
                        + "按时间对上当时发生了什么。"));
            }
            if (out.isEmpty() || allNormal(out)) {
                out.add(new Finding("正常", "没发现明显安全问题",
                        "访问密码/跨域/兼容放宽/异常事件都无明显风险项。",
                        "继续保持：备份文件像密码一样保管，"
                        + "密钥不要截图发给别人。"));
            }
        }

        if (s.storageFreeMb >= 0 && s.storageFreeMb < 500
                && wanted(cat, CAT_ALL, CAT_WEBSITE, CAT_DATABASE)) {
            out.add(new Finding("中", "手机剩余空间偏低",
                    "剩余约 " + s.storageFreeMb
                            + "MB，备份、构建和日志都可能失败。",
                    "清理不用的大文件；导出整站备份到电脑后，"
                    + "删掉手机里旧的备份包。"));
        }

        if (out.isEmpty()) {
            out.add(new Finding("正常", "没发现明显问题",
                    "按当前状态和最近记录，"
                    + categoryLabel(cat) + "没有命中故障规则。",
                    "问题还在时：先在本机打开网站确认，"
                    + "再看监控→监控记录最新几行，"
                    + "把时间和现象记下来再诊断一次。"));
        }
        return out;
    }

    private static boolean allNormal(List<Finding> findings) {
        for (Finding f : findings) {
            if (!"正常".equals(f.severity)) return false;
        }
        return true;
    }

    public static String localReport(Snapshot s, String cat) {
        StringBuilder sb = new StringBuilder();
        sb.append("本地规则诊断（").append(categoryLabel(cat))
                .append("）\n");
        sb.append("依据：真实状态 + 近 24 小时历史事件计数"
                + "（访问 ").append(s == null ? 0 : s.historyVisits24h)
                .append(" / 收款 ").append(s == null ? 0 : s.historyPay24h)
                .append(" / 通道 ").append(s == null ? 0 : s.historyChannel24h)
                .append(" / 异常 ").append(s == null ? 0 : s.historyAnomaly24h)
                .append("）。\n");
        int i = 1;
        for (Finding f : localFindings(s, cat)) {
            sb.append("\n").append(i++).append(". [")
                    .append(f.severity).append("] ")
                    .append(f.title).append("\n   依据：")
                    .append(f.evidence).append("\n   你来操作：")
                    .append(f.steps).append("\n");
        }
        sb.append("\n").append(READ_ONLY_PROMISE);
        return sb.toString();
    }

    // ---- AI prompt / request --------------------------------------------

    /**
     * Sanitized, whitelist-only payload for the user's AI.
     * Contains no names, domains, URLs, IPs, amounts or secrets.
     */
    public static String buildPrompt(Snapshot s, String cat) {
        if (s == null) s = new Snapshot();
        StringBuilder sb = new StringBuilder();
        sb.append("你是手机服务器 APP 的只读故障诊断助手。")
                .append("用户问题类别：").append(categoryLabel(cat))
                .append("。\n")
                .append("规则：只做诊断和给操作步骤，绝不声称已经执行、")
                .append("启动、停止、重启、修改或确认过任何东西；")
                .append("不要索要密码、密钥、域名、订单号；")
                .append("证据不足就明说缺什么、让用户看哪个页面；")
                .append("用中文，按「最可能原因 / 依据 / 你来操作的步骤"
                + "（编号）/ 怎么确认修好了」输出，简洁。\n\n")
                .append("脱敏状态（白名单字段）：\n")
                .append("- APP版本: ").append(safeVersion(s.appVersion))
                .append("\n- 有网站: ").append(s.hasSite)
                .append("\n- 网站类型: ")
                .append(safeCategory(s.siteType, "UNKNOWN"))
                .append("\n- PHP版本: ").append(safeVersion(s.phpVersion))
                .append("\n- 服务器运行: ").append(s.serverRunning)
                .append("\n- 外网通道状态: ")
                .append(safeCategory(s.tunnelState, "OFF"))
                .append("\n- 通道类别: ")
                .append(sanitize(s.tunnelProvider))
                .append("\n- 通道带警告页: ")
                .append(s.tunnelVisitorScreen)
                .append("\n- 外网延迟档位: ")
                .append(latencyBucket(s.tunnelLatencyMs))
                .append("\n- 配了固定域名: ")
                .append(s.fixedDomainConfigured)
                .append("\n- 设了访问密码(只看有无): ")
                .append(s.accessPasswordSet)
                .append("\n- 跨域开着: ").append(s.corsEnabled)
                .append("\n- PHP兼容放宽: ").append(s.legacyCompat)
                .append("\n- 数据库类型: ")
                .append(safeCategory(s.dbKind, "unknown"))
                .append("\n- MariaDB运行: ").append(s.mariaRunning)
                .append("\n- 收款监听开: ").append(s.payEnabled)
                .append("\n- 收款监听已连接: ")
                .append(s.payListenerConnected)
                .append("\n- 通知使用权已给: ")
                .append(s.payNotificationAccess)
                .append("\n- 收款绑定站被删: ")
                .append(s.payBoundSiteMissing)
                .append("\n- 收款等待/待人工/回调失败笔数: ")
                .append(s.payWaiting).append("/")
                .append(s.payManual).append("/")
                .append(s.payFailed)
                .append("\n- 今日自动确认笔数: ")
                .append(s.payTodayConfirmed)
                .append("\n- 手机剩余空间档位: ")
                .append(s.storageFreeMb < 0 ? "未知"
                        : s.storageFreeMb < 500 ? "偏低(<500MB)"
                        : s.storageFreeMb < 2048 ? "一般"
                        : "充足")
                .append("\n- 近24h历史计数 访问/收款/通道/探活/备份/异常: ")
                .append(s.historyVisits24h).append("/")
                .append(s.historyPay24h).append("/")
                .append(s.historyChannel24h).append("/")
                .append(s.historyProbeFail24h).append("/")
                .append(s.historyBackup24h).append("/")
                .append(s.historyAnomaly24h)
                .append("\n\n最近历史事件（已脱敏）：\n");
        List<String> events = sanitizeLines(s.recentEvents, 30);
        if (events.isEmpty()) sb.append("（无）\n");
        for (String e : events) sb.append("- ").append(e).append("\n");
        sb.append("\n最近运行记录（已脱敏）：\n");
        List<String> logs = sanitizeLines(s.recentLogs, 40);
        if (logs.isEmpty()) sb.append("（无）\n");
        for (String l : logs) sb.append("- ").append(l).append("\n");
        sb.append("\n本地规则已命中：\n");
        for (Finding f : localFindings(s, cat)) {
            sb.append("- [").append(f.severity).append("] ")
                    .append(f.title).append("：")
                    .append(f.evidence).append("\n");
        }
        return sb.toString();
    }

    /**
     * Validate/normalize a user-configured OpenAI-compatible
     * endpoint. https required; plain http only for loopback
     * (a model running on the same phone/computer). Returns
     * "" when invalid. Accepts a base like https://host/v1 or
     * a full .../chat/completions URL.
     */
    public static String normalizeApiUrl(String raw) {
        if (raw == null) return "";
        String u = raw.trim();
        if (u.isEmpty() || u.length() > 500) return "";
        String low = u.toLowerCase(Locale.ROOT);
        boolean https = low.startsWith("https://");
        boolean loopbackHttp = low.startsWith("http://127.0.0.1")
                || low.startsWith("http://localhost")
                || low.startsWith("http://[::1]");
        if (!https && !loopbackHttp) return "";
        if (u.contains(" ") || u.contains("\n") || u.contains("@")) {
            return "";
        }
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.toLowerCase(Locale.ROOT)
                .endsWith("/chat/completions")) return u;
        return u + "/chat/completions";
    }

    public static String apiUrlError(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "还没填 API 地址。填你自己的 AI 服务地址，"
                    + "比如 https://服务商域名/v1。";
        }
        if (normalizeApiUrl(raw).isEmpty()) {
            return "API 地址不对：要用 https 开头"
                    + "（本机模型可用 http://127.0.0.1:端口/v1），"
                    + "不要带账号密码。";
        }
        return "";
    }

    private static String jsonEscape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT,
                                "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    /** OpenAI-compatible chat-completions request body. */
    public static String buildRequestJson(String model,
                                          String prompt) {
        String m = model == null ? "" : model.trim();
        StringBuilder sb = new StringBuilder("{");
        if (!m.isEmpty() && m.length() <= 120
                && !m.contains("\"") && !m.contains("\n")) {
            sb.append("\"model\":\"").append(jsonEscape(m))
                    .append("\",");
        }
        sb.append("\"temperature\":0.2,\"max_tokens\":900,")
                .append("\"messages\":[")
                .append("{\"role\":\"system\",\"content\":\"")
                .append(jsonEscape("只读诊断助手：只给原因、依据和"
                        + "用户自己操作的步骤，绝不声称已执行任何"
                        + "操作，不索要密码密钥。"))
                .append("\"},")
                .append("{\"role\":\"user\",\"content\":\"")
                .append(jsonEscape(prompt == null ? "" : prompt))
                .append("\"}]}");
        return sb.toString();
    }

    /**
     * Extract assistant text from an OpenAI-compatible reply.
     * Small purpose-built JSON string reader (no dependency);
     * returns "" when the shape is not recognized.
     */
    public static String parseResponse(String json) {
        if (json == null || json.isEmpty()) return "";
        String content = extractJsonStringAfter(json, "\"content\"");
        if (content.isEmpty()) {
            content = extractJsonStringAfter(json, "\"text\"");
        }
        if (content.length() > 8000) {
            content = content.substring(0, 8000) + "\n…（已截断）";
        }
        return content.trim();
    }

    private static String extractJsonStringAfter(String json,
                                                 String key) {
        int at = json.indexOf(key);
        if (at < 0) return "";
        int colon = json.indexOf(':', at + key.length());
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < json.length()
                && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != '"') return "";
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') return sb.toString();
            if (c == '\\' && i < json.length()) {
                char e = json.charAt(i++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (i + 4 <= json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(
                                        json.substring(i, i + 4), 16));
                            } catch (NumberFormatException ignored) { }
                            i += 4;
                        }
                        break;
                    default: sb.append(e); break;
                }
            } else {
                sb.append(c);
            }
        }
        return "";
    }
}
