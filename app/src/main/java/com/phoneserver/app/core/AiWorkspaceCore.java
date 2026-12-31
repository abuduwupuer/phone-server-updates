package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v4.1 stage 2: AI workspace logic (pure Java).
 *
 * The workspace is a conversation + quick-diagnosis page on top
 * of AiDiagCore. Safety boundaries are unchanged and enforced
 * here: local rules answer offline, the user's own AI is opt-in
 * (default off, key in Keystore at the Android layer), only the
 * whitelisted sanitized snapshot may leave the phone, and the
 * assistant only ever gives steps — it cannot run shell
 * commands, change settings or delete data.
 * Requests that ask it to do those things are refused locally
 * before anything is sent anywhere.
 */
public final class AiWorkspaceCore {

    private AiWorkspaceCore() { }

    /** Quick-diagnosis chips, in display order. */
    public static final String[] QUICK_LABELS = {
            "全面体检", "网站", "PHP", "数据库", "隧道", "安全"};

    public static final String[] QUICK_CATEGORIES = {
            AiDiagCore.CAT_ALL, AiDiagCore.CAT_WEBSITE,
            AiDiagCore.CAT_PHP, AiDiagCore.CAT_DATABASE,
            AiDiagCore.CAT_TUNNEL,
            AiDiagCore.CAT_SECURITY};

    public static String quickCategory(int index) {
        if (index < 0 || index >= QUICK_CATEGORIES.length) {
            return AiDiagCore.CAT_ALL;
        }
        return QUICK_CATEGORIES[index];
    }

    /** Overall risk from findings: 高 > 中 > 低 > 正常. */
    public static String riskLevel(List<AiDiagCore.Finding> findings) {
        String risk = "正常";
        if (findings == null) return risk;
        for (AiDiagCore.Finding f : findings) {
            if ("高".equals(f.severity)) return "高";
            if ("中".equals(f.severity)) risk = "中";
            else if ("低".equals(f.severity) && "正常".equals(risk)) {
                risk = "低";
            }
        }
        return risk;
    }

    public static String riskSummary(String risk) {
        if ("高".equals(risk)) {
            return "有需要尽快处理的问题，按下面步骤逐项修。";
        }
        if ("中".equals(risk)) {
            return "能用，但有几项建议尽快处理。";
        }
        if ("低".equals(risk)) return "基本正常，有小提醒。";
        return "当前检查没发现问题。";
    }

    public static int countSeverity(List<AiDiagCore.Finding> findings,
                                    String severity) {
        int n = 0;
        if (findings != null) {
            for (AiDiagCore.Finding f : findings) {
                if (severity.equals(f.severity)) n++;
            }
        }
        return n;
    }

    // ---- conversation routing ------------------------------------

    private static final String[] REFUSAL_KEYS = {
            "执行命令", "运行命令", "shell", "终端命令", "帮我删",
            "删除数据", "清空数据库",
            "重启服务器", "帮我重启", "停止服务器", "启动服务器",
            "改设置", "修改配置", "发密钥", "告诉我密码",
            "把密码发", "把密钥发", "root权限", "提权"};

    /** True when the user asks the assistant to act, not advise. */
    public static boolean asksToExecute(String message) {
        if (message == null) return false;
        String m = message.toLowerCase(java.util.Locale.ROOT)
                .replace(" ", "");
        for (String k : REFUSAL_KEYS) {
            if (m.contains(k.toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public static final String REFUSAL_TEXT =
            "这个我不能替你做：AI 工作空间只做只读诊断、给操作步骤，"
            + "不执行命令、不改设置、不删数据，"
            + "也不会发送或索要密钥和密码。需要动手的地方"
            + "我会写成步骤，由你确认后自己操作。你可以问我"
            + "「网站为什么打不开」「数据库为什么连不上」这类问题。";

    /** v6.6.9 audit fix #15: honest scope. This chat is local
        keyword-routed diagnosis, not a general chatbot; saying
        so up front instead of pretending to understand anything. */
    public static final String SCOPE_TEXT =
            "这里是本地诊断对话，不是通用聊天：我按关键词看"
            + "网站、PHP、数据库、外网/域名、安全和 MPay 收款，"
            + "给原因和步骤。闲聊、写文章这类我答不了；"
            + "配了你自己的 AI 后，点「全面体检 + AI 补充」"
            + "才联网补充。";

    /** Reply for questions outside the diagnosis topics: do not
        run a fake full diagnosis for unrelated text. */
    public static final String UNKNOWN_TOPIC_TEXT =
            "这个问题不在我的诊断范围里，我是本地关键词诊断，"
            + "不是通用聊天，硬答就是糊弄你。可以问我："
            + "「网站为什么打不开」「数据库连不上」"
            + "「外网/域名打不开」「MPay 收款怎么弄」，"
            + "或点上面的快捷诊断。";

    /** v6.6.9 audit fix #15: payment answer must match the MPay
        tab. The old built-in collection was removed in v6.0.0,
        but payment came back as the optional MPay service
        (v6.5.0+) with its own tab and the listener assistant;
        answering a bare "收款已移除" contradicted that page. */
    public static final String PAYMENT_GUIDANCE_TEXT =
            "收款现在走 MPay，不再是旧的内置收款：\n"
            + "1. 底部点「MPay」页，看三行状态（商城 / MPay / "
            + "监听助手），下一步会写明。\n"
            + "2. 还没部署 MPay 的，回工作台上传你的 MPay 源码 "
            + "zip 部署成网站（VEYR 不内置 MPay 代码和账号）。\n"
            + "3. 在 MPay 页单独点「启动 MPay」，装好后在 MPay "
            + "后台加微信/支付宝收款通道、上传收款码。\n"
            + "4. 监听助手在 MPay 页一键下载安装，填通道的"
            + "通知地址和通知密钥（不是商户 PID/KEY），"
            + "微信/支付宝要开到账通知。\n"
            + "5. 点「复制商城支付参数」填到商城支付通道，"
            + "PID/KEY 填 MPay 后台应用里的。\n"
            + "最后小额真付一笔，核对助手日志、MPay 订单和"
            + "真实到账；没真付验过之前不能保证自动确认。";

    /** True when the question is about payment/collection, so
        the UI can answer with {@link #PAYMENT_GUIDANCE_TEXT}
        instead of running a diagnosis. */
    public static boolean isPaymentQuestion(String message) {
        if (message == null) return false;
        String m = message.toLowerCase(java.util.Locale.ROOT);
        return containsAny(m, "收款", "到账", "支付", "订单没确认",
                "微信支付", "支付宝", "paywatch", "epay",
                "mpay", "监听助手", "收款码", "收银台");
    }

    /** True when the question matches a topic this local
        diagnosis actually covers. Unrelated text must get
        {@link #UNKNOWN_TOPIC_TEXT}, not a fake full check. */
    public static boolean isKnownTopic(String message) {
        if (message == null) return false;
        String m = message.toLowerCase(java.util.Locale.ROOT);
        if (isPaymentQuestion(m) || asksToExecute(m)) return true;
        return containsAny(m,
                "数据库", "mysql", "mariadb", "sqlite", "表不存在",
                "php", "白屏", "500", "报错", "语法",
                "外网", "隧道", "域名", "警告页", "打不开网址",
                "别人打不开", "通道", "安全", "密码", "被攻击",
                "跨域", "cors", "漏洞", "网站", "打不开", "启动",
                "页面", "全面", "体检", "检查", "诊断", "状态",
                "服务器", "备份", "更新", "搬家", "部署", "建站",
                "开店", "端口", "证书", "https", "慢", "卡");
    }

    /** Map a free-text question to a diagnosis category. */
    public static String categoryForQuestion(String message) {
        if (message == null) return AiDiagCore.CAT_ALL;
        String m = message.toLowerCase(java.util.Locale.ROOT);
        if (containsAny(m, "数据库", "mysql", "mariadb", "sqlite",
                "表不存在")) {
            return AiDiagCore.CAT_DATABASE;
        }
        if (containsAny(m, "php", "白屏", "500", "报错", "语法")) {
            return AiDiagCore.CAT_PHP;
        }
        if (containsAny(m, "外网", "隧道", "域名", "警告页", "打不开网址",
                "别人打不开", "通道")) {
            return AiDiagCore.CAT_TUNNEL;
        }
        if (containsAny(m, "安全", "密码", "被攻击", "跨域", "cors",
                "漏洞")) {
            return AiDiagCore.CAT_SECURITY;
        }
        if (containsAny(m, "网站", "打不开", "启动", "页面")) {
            return AiDiagCore.CAT_WEBSITE;
        }
        return AiDiagCore.CAT_ALL;
    }

    private static boolean containsAny(String text, String... keys) {
        for (String k : keys) if (text.contains(k)) return true;
        return false;
    }

    /** Strip secrets/identifiers from a question before it may be
        shown in history or sent to the user's AI. */
    public static String sanitizeQuestion(String message) {
        return AiDiagCore.sanitize(message == null ? "" : message);
    }

    // ---- diagnosis history (sanitized, capped) -------------------

    public static final int MAX_HISTORY = 30;

    public static final class HistoryEntry {
        public long atMs;
        public String category = AiDiagCore.CAT_ALL;
        public String risk = "正常";
        public String title = "";   // first finding title, sanitized
        public boolean aiUsed;
    }

    /** One line: atMs|category|risk|aiUsed|title (title sanitized,
        separators stripped so the format cannot be broken). */
    public static String encodeHistory(List<HistoryEntry> entries) {
        StringBuilder sb = new StringBuilder();
        if (entries == null) return "";
        int n = Math.min(entries.size(), MAX_HISTORY);
        for (int i = 0; i < n; i++) {
            HistoryEntry e = entries.get(i);
            if (e == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.atMs).append('|')
                    .append(cleanField(e.category)).append('|')
                    .append(cleanField(e.risk)).append('|')
                    .append(e.aiUsed ? '1' : '0').append('|')
                    .append(AiDiagCore.sanitize(e.title)
                            .replace("|", " "));
        }
        return sb.toString();
    }

    public static List<HistoryEntry> decodeHistory(String raw) {
        List<HistoryEntry> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String[] p = line.split("\\|", 5);
            if (p.length < 5) continue;
            HistoryEntry e = new HistoryEntry();
            try {
                e.atMs = Long.parseLong(p[0].trim());
            } catch (NumberFormatException ex) {
                continue;
            }
            e.category = cleanField(p[1]);
            e.risk = cleanField(p[2]);
            e.aiUsed = "1".equals(p[3].trim());
            e.title = AiDiagCore.sanitize(p[4]);
            out.add(e);
            if (out.size() >= MAX_HISTORY) break;
        }
        return out;
    }

    /** Prepend one entry, cap the list. Returns a new list. */
    public static List<HistoryEntry> addHistory(
            List<HistoryEntry> entries, HistoryEntry entry) {
        List<HistoryEntry> out = new ArrayList<>();
        if (entry != null) out.add(entry);
        if (entries != null) out.addAll(entries);
        while (out.size() > MAX_HISTORY) out.remove(out.size() - 1);
        return out;
    }

    private static String cleanField(String v) {
        if (v == null) return "";
        return v.replace("|", "").replace("\n", "").trim();
    }
}
