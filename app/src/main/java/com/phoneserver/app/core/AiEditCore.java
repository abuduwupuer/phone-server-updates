package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** V5.1 AI source editing: pure logic.
 *  The user's own AI proposes whole-file edits in a strict marker
 *  format; nothing is written until local validation, a preview,
 *  explicit user confirmation, backup, then apply + test, with
 *  rollback. Secrets are never sent: files that look like they hold
 *  credentials are excluded from the prompt, and any reply that
 *  contains a redaction placeholder is rejected. */
public final class AiEditCore {
    private AiEditCore() { }

    public static final int MAX_FILES = 10;
    public static final int MAX_FILE_CHARS = 200_000;
    public static final int MAX_TOTAL_CHARS = 600_000;
    public static final int MAX_PROMPT_FILE_CHARS = 60_000;
    public static final int MAX_PROMPT_TOTAL_CHARS = 120_000;
    public static final int MAX_PROMPT_FILES = 6;

    public static final class Edit {
        public String path = "";
        public String content = "";
        public boolean isNew;
        public int oldLines, newLines, addedLines, removedLines;
        public final List<String> warnings = new ArrayList<>();
    }

    public static final class Proposal {
        public String summary = "";
        public final List<Edit> edits = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
        public boolean ok() { return errors.isEmpty() && !edits.isEmpty(); }
    }

    private static final String[] ALLOWED_EXT = {
        ".php", ".html", ".htm", ".css", ".js", ".json", ".txt",
        ".md", ".xml", ".ini", ".tpl", ".vue", ".svg"
    };
    private static final String[] BLOCKED_SEGMENTS = {
        "vendor", "node_modules", ".git", "__pycache__"
    };
    private static final Pattern SECRET_ASSIGN = Pattern.compile(
        "(?i)(password|passwd|secret|token|api[_-]?key|app[_-]?key|"
        + "private[_-]?key|access[_-]?key)\\s*[:=]>?\\s*['\"][^'\"]{4,}['\"]");
    private static final Pattern DANGEROUS = Pattern.compile(
        "(?i)\\b(eval|shell_exec|passthru|proc_open|popen)\\s*\\(|"
        + "\\bexec\\s*\\(|\\bsystem\\s*\\(|base64_decode\\s*\\(\\s*\\$|"
        + "DROP\\s+TABLE|TRUNCATE\\s+TABLE|DELETE\\s+FROM|"
        + "\\bunlink\\s*\\(|rm\\s+-rf");
    private static final Pattern PAY_RELATED = Pattern.compile(
        "(?i)pay|qrpay|wechat|alipay|收款|支付|订单|order|callback|notify");

    /** Path the AI may edit, relative to the site root. "" = ok. */
    public static String pathError(String raw) {
        if (raw == null) return "路径为空";
        String p = raw.trim().replace('\\', '/');
        if (p.isEmpty() || p.length() > 240) return "路径不对：" + raw;
        if (p.startsWith("/") || p.contains("..") || p.contains(":")
                || p.contains("\n") || p.contains("\0"))
            return "路径不安全，已拒绝：" + raw;
        String low = p.toLowerCase(Locale.ROOT);
        for (String seg : low.split("/"))
            for (String b : BLOCKED_SEGMENTS)
                if (seg.equals(b)) return "不改第三方/版本库目录：" + raw;
        String name = low.substring(low.lastIndexOf('/') + 1);
        if (name.equals(".env") || name.startsWith(".env.")
                || name.endsWith(".key") || name.endsWith(".pem")
                || name.endsWith(".keystore") || name.endsWith(".sql")
                || name.endsWith(".db") || name.endsWith(".sqlite")
                || name.equals("composer.lock"))
            return "这类文件不让 AI 改（密钥/数据库/锁文件）：" + raw;
        boolean okExt = false;
        for (String ext : ALLOWED_EXT) if (low.endsWith(ext)) okExt = true;
        if (!okExt) return "只改代码/样式/文本文件，已拒绝：" + raw;
        return "";
    }

    public static boolean looksSecret(String content) {
        return content != null && SECRET_ASSIGN.matcher(content).find();
    }

    public static boolean isPayRelated(String path, String content) {
        return PAY_RELATED.matcher(path == null ? "" : path).find()
            || (content != null && content.length() < 200_000
                && PAY_RELATED.matcher(content).find());
    }

    /** Score candidate files for the prompt: name/keyword hits win,
     *  entry/style/payment files get a boost. */
    public static int scoreFile(String path, String requirement) {
        String low = path.toLowerCase(Locale.ROOT);
        int score = 0;
        if (low.endsWith("index.php") || low.endsWith("index.html")) score += 30;
        if (low.endsWith(".css")) score += 18;
        if (low.contains("pay") || low.contains("qr")) score += 16;
        if (low.contains("header") || low.contains("footer")
                || low.contains("template") || low.contains("theme")) score += 12;
        if (low.endsWith(".php")) score += 8;
        String req = requirement == null ? "" : requirement.toLowerCase(Locale.ROOT);
        for (String kw : new String[]{"收款", "支付", "二维码", "pay", "qr",
                "颜色", "样式", "界面", "首页", "标题", "按钮", "商品",
                "订单", "登录", "注册", "css", "手机", "导航"}) {
            if (req.contains(kw)) {
                if (kw.equals("css") || kw.equals("颜色") || kw.equals("样式")
                        || kw.equals("界面")) { if (low.endsWith(".css")) score += 25; }
                else if (low.contains(kw)) score += 25;
                else if ((kw.equals("收款") || kw.equals("支付")
                        || kw.equals("二维码")) && low.contains("pay")) score += 25;
                else if (kw.equals("首页") && low.contains("index")) score += 25;
            }
        }
        int depth = low.split("/").length;
        score -= Math.max(0, depth - 2) * 3;
        return score;
    }

    /** Pick prompt files within budget; secret-looking files excluded. */
    public static Map<String, String> pickPromptFiles(
            Map<String, String> candidates, String requirement,
            List<String> excluded) {
        List<Map.Entry<String, String>> list =
            new ArrayList<>(candidates.entrySet());
        list.sort((a, b) -> Integer.compare(
            scoreFile(b.getKey(), requirement),
            scoreFile(a.getKey(), requirement)));
        Map<String, String> out = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, String> e : list) {
            if (out.size() >= MAX_PROMPT_FILES) break;
            String content = e.getValue() == null ? "" : e.getValue();
            if (content.length() > MAX_PROMPT_FILE_CHARS) continue;
            if (looksSecret(content)) {
                if (excluded != null) excluded.add(e.getKey());
                continue;
            }
            if (total + content.length() > MAX_PROMPT_TOTAL_CHARS) continue;
            out.put(e.getKey(), content);
            total += content.length();
        }
        return out;
    }

    public static String buildEditPrompt(String requirement,
            List<String> allPaths, Map<String, String> files) {
        StringBuilder s = new StringBuilder();
        s.append("你是网站源码编辑助手。用户需求：")
         .append(requirement == null ? "" : requirement.trim()).append("\n\n");
        s.append("规则：\n")
         .append("1. 只改实现需求必需的文件，最多 ").append(MAX_FILES)
         .append(" 个；保持原有功能、收款逻辑和数据结构不被破坏。\n")
         .append("2. 不要写死任何密码、密钥、令牌；不要加 eval/shell 执行、删表删数据代码。\n")
         .append("3. 严格按下面格式输出，不要用 markdown 代码块包裹文件内容：\n")
         .append("SUMMARY: 一句话说明改了什么\n")
         .append("===FILE: 相对路径===\n<文件完整新内容>\n===END===\n")
         .append("每个文件重复一次。路径只能是网站内相对路径。\n")
         .append("4. 给出文件完整内容，不要省略、不要用 … 代替。\n\n");
        s.append("网站文件清单（节选）：\n");
        int shown = 0;
        for (String p : allPaths) {
            if (shown++ >= 200) { s.append("…\n"); break; }
            s.append("- ").append(p).append("\n");
        }
        s.append("\n相关文件当前内容：\n");
        for (Map.Entry<String, String> e : files.entrySet()) {
            s.append("\n===CURRENT: ").append(e.getKey()).append("===\n")
             .append(e.getValue()).append("\n===ENDCURRENT===\n");
        }
        if (files.isEmpty())
            s.append("（没有可发送的现有文件，可新建文件实现需求。）\n");
        return s.toString();
    }

    /** OpenAI-compatible request for editing (larger output budget). */
    public static String buildEditRequestJson(String model, String prompt) {
        StringBuilder sb = new StringBuilder("{");
        String m = model == null ? "" : model.trim();
        if (!m.isEmpty() && m.length() <= 120
                && !m.contains("\"") && !m.contains("\n"))
            sb.append("\"model\":\"").append(jsonEscape(m)).append("\",");
        sb.append("\"temperature\":0.2,\"max_tokens\":8000,\"messages\":[")
          .append("{\"role\":\"system\",\"content\":\"")
          .append(jsonEscape("网站源码编辑助手：按用户要求改功能/设计/收款相关代码，"
              + "严格按指定标记格式输出完整文件，不索要密钥，不写死密钥。"))
          .append("\"},{\"role\":\"user\",\"content\":\"")
          .append(jsonEscape(prompt == null ? "" : prompt))
          .append("\"}]}");
        return sb.toString();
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
                    if (c < 0x20) sb.append(String.format(
                        Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Extract assistant text, large cap for whole-file edits. */
    public static String parseEditResponse(String json) {
        if (json == null || json.isEmpty()) return "";
        String content = extractAfter(json, "\"content\"");
        if (content.isEmpty()) content = extractAfter(json, "\"text\"");
        if (content.length() > 400_000)
            content = content.substring(0, 400_000);
        return content.trim();
    }

    private static String extractAfter(String json, String key) {
        int at = json.indexOf(key);
        if (at < 0) return "";
        int colon = json.indexOf(':', at + key.length());
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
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
            } else sb.append(c);
        }
        return "";
    }

    /** Parse + validate an AI proposal against current contents. */
    public static Proposal parseProposal(String aiText,
            Map<String, String> currentByPath) {
        Proposal p = new Proposal();
        if (aiText == null || aiText.trim().isEmpty()) {
            p.errors.add("AI 没有返回内容。");
            return p;
        }
        String text = aiText.replace("\r\n", "\n");
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.startsWith("SUMMARY:")) {
                p.summary = t.substring("SUMMARY:".length()).trim();
                break;
            }
        }
        int total = 0;
        int idx = 0;
        while (true) {
            int start = text.indexOf("===FILE:", idx);
            if (start < 0) break;
            int headEnd = text.indexOf("===", start + 8);
            if (headEnd < 0) { p.errors.add("AI 返回格式不对（文件头没闭合）。"); break; }
            String path = text.substring(start + 8, headEnd).trim()
                .replace('\\', '/');
            int contentStart = text.indexOf('\n', headEnd);
            if (contentStart < 0) { p.errors.add("AI 返回格式不对。"); break; }
            int end = text.indexOf("\n===END===", contentStart);
            if (end < 0) {
                p.errors.add("文件 " + path + " 内容没写完（缺结束标记），"
                    + "可能被模型截断，换个小一点的需求再试。");
                break;
            }
            String content = text.substring(contentStart + 1, end);
            if (!content.endsWith("\n")) content += "\n";
            idx = end + 9;
            String err = pathError(path);
            if (!err.isEmpty()) { p.errors.add(err); continue; }
            if (content.length() > MAX_FILE_CHARS) {
                p.errors.add("文件太大，已拒绝：" + path); continue;
            }
            total += content.length();
            if (total > MAX_TOTAL_CHARS) {
                p.errors.add("改动总大小超限，已拒绝后面的文件。"); break;
            }
            if (content.contains("[已隐藏]") || content.contains("[REDACTED]")) {
                p.errors.add("文件 " + path + " 含隐藏占位符，"
                    + "应用会弄丢原配置，已拒绝。");
                continue;
            }
            Edit e = new Edit();
            e.path = path;
            e.content = content;
            String old = currentByPath == null ? null
                : currentByPath.get(path);
            e.isNew = old == null;
            diffStats(e, old == null ? "" : old, content);
            if (!e.isNew && content.equals(old)) {
                e.warnings.add("内容和现在一样，应用了也没变化");
            }
            if (DANGEROUS.matcher(content).find()
                    && (old == null || !DANGEROUS.matcher(old).find()))
                e.warnings.add("新增了执行命令/删数据类代码，确认前请看清");
            if (looksSecret(content)
                    && (old == null || !looksSecret(old)))
                e.warnings.add("新内容里像写了密码/密钥，不要把真密钥写进源码");
            if (isPayRelated(path, content))
                e.warnings.add("涉及收款/订单相关代码，应用后请真付一笔小额测试");
            if (path.toLowerCase(Locale.ROOT).endsWith(".php")
                    && !content.contains("<?php")
                    && !content.toLowerCase(Locale.ROOT).contains("<html")
                    && !content.toLowerCase(Locale.ROOT).contains("<!doctype"))
                e.warnings.add("PHP 文件里没看到 <?php 或网页标签，可能写错了");
            p.edits.add(e);
            if (p.edits.size() > MAX_FILES) {
                p.errors.add("一次最多改 " + MAX_FILES + " 个文件。");
                p.edits.remove(p.edits.size() - 1);
                break;
            }
        }
        if (p.edits.isEmpty() && p.errors.isEmpty())
            p.errors.add("AI 返回里没有可应用的文件改动，"
                + "把需求说具体一点再试。");
        return p;
    }

    static void diffStats(Edit e, String oldText, String newText) {
        String[] a = oldText.isEmpty() ? new String[0] : oldText.split("\n", -1);
        String[] b = newText.isEmpty() ? new String[0] : newText.split("\n", -1);
        e.oldLines = a.length;
        e.newLines = b.length;
        int pre = 0;
        while (pre < a.length && pre < b.length && a[pre].equals(b[pre])) pre++;
        int suf = 0;
        while (suf < a.length - pre && suf < b.length - pre
                && a[a.length - 1 - suf].equals(b[b.length - 1 - suf])) suf++;
        e.removedLines = a.length - pre - suf;
        e.addedLines = b.length - pre - suf;
    }

    public static String previewText(Proposal p) {
        StringBuilder s = new StringBuilder();
        if (!p.summary.isEmpty()) s.append(p.summary).append("\n\n");
        for (Edit e : p.edits) {
            s.append(e.isNew ? "新建 " : "修改 ").append(e.path)
             .append("（").append(e.oldLines).append(" → ")
             .append(e.newLines).append(" 行，+").append(e.addedLines)
             .append(" / -").append(e.removedLines).append("）\n");
            for (String w : e.warnings) s.append("  注意：").append(w).append("\n");
        }
        for (String err : p.errors) s.append("已拒绝：").append(err).append("\n");
        s.append("\n应用前会自动整站备份并逐文件留底，应用后测首页，"
            + "测出 500 且改前正常会自动回滚；也可手动回滚上次改动。");
        return s.toString().trim();
    }
}
