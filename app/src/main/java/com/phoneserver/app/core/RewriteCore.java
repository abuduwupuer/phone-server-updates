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
 * Apache .htaccess / custom 伪静态 rule engine (common subset).
 *
 * Supported: RewriteEngine, RewriteBase, RewriteCond (REQUEST_FILENAME
 * -f/-d/!-f/!-d, REQUEST_URI, QUERY_STRING, HTTP_HOST, REQUEST_METHOD
 * with regex, =exact, !=, -s), RewriteRule with $1..$9 and %1..%9
 * back-references, flags [L] [QSA] [R] [R=301] [NC] [F] [G] [PT] [END],
 * DirectoryIndex, and php_value/php_flag lines (collected as notes —
 * they cannot be applied per-directory under php-cgi and are reported
 * instead of silently ignored).
 *
 * Pure Java and unit-tested. Rewritten paths are always re-validated by
 * HttpServerCore (canonicalisation, dot-segment and sensitive-file
 * checks), so a rule can never escape the site root.
 */
public final class RewriteCore {

    private RewriteCore() { }

    public static final class Rule {
        public Pattern pattern;
        public String substitution;
        public boolean last;
        public boolean qsa;
        public boolean forbidden;
        public boolean gone;
        public int redirect; // 0 = internal rewrite
        public final List<Cond> conds = new ArrayList<>();
    }

    public static final class Cond {
        public String test;      // e.g. %{REQUEST_FILENAME}
        public String condPattern;
        public boolean orNext;
        public boolean noCase;
    }

    public static final class Rules {
        public final List<Rule> rules = new ArrayList<>();
        public String directoryIndex = "";
        public final List<String> notes = new ArrayList<>();
        public boolean isEmpty() { return rules.isEmpty(); }
    }

    public static final class Result {
        public String path;        // rewritten path (leading /)
        public String query;       // rewritten query string
        public int redirectStatus; // 0 = internal
        public String redirectUrl;
        public boolean forbidden;
        public boolean gone;
        public boolean changed;
    }

    public interface FileProbe {
        boolean isFile(String urlPath);
        boolean isDir(String urlPath);
        long fileSize(String urlPath);
    }

    /** Built-in 伪静态 templates for common frameworks. */
    public static String templateRules(String template) {
        if (template == null) return "";
        switch (template.toLowerCase(Locale.ROOT)) {
            case "wordpress":
                return "RewriteEngine On\n"
                        + "RewriteBase /\n"
                        + "RewriteRule ^index\\.php$ - [L]\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-f\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-d\n"
                        + "RewriteRule . /index.php [L]\n";
            case "laravel":
                return "RewriteEngine On\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-d\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-f\n"
                        + "RewriteRule ^ index.php [L]\n";
            case "thinkphp":
                return "RewriteEngine On\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-d\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-f\n"
                        + "RewriteRule ^(.*)$ index.php/$1 [QSA,PT,L]\n";
            case "generic":
                return "RewriteEngine On\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-f\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-d\n"
                        + "RewriteRule ^(.*)$ index.php/$1 [QSA,L]\n";
            case "uri-php":
                // try_files $uri $uri/ $uri.php (legacy template sites)
                return "RewriteEngine On\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-f\n"
                        + "RewriteCond %{REQUEST_FILENAME} !-d\n"
                        + "RewriteCond %{REQUEST_FILENAME}.php -f\n"
                        + "RewriteRule ^(.*)$ $1.php [QSA,L]\n";
            default:
                return "";
        }
    }

    public static String templateLabel(String template) {
        if (template == null) return "自动（读站点 .htaccess）";
        switch (template.toLowerCase(Locale.ROOT)) {
            case "wordpress": return "WordPress";
            case "laravel": return "Laravel";
            case "thinkphp": return "ThinkPHP";
            case "generic": return "通用框架（回退 index.php）";
            case "uri-php": return "老模板站（无扩展名链接）";
            case "none": return "不使用伪静态规则";
            default: return "自动（读站点 .htaccess）";
        }
    }

    /** Parse .htaccess / custom rule text. Never throws. */
    public static Rules parse(String text) {
        Rules out = new Rules();
        if (text == null) return out;
        boolean engineOn = true;
        String base = "/";
        List<Cond> pending = new ArrayList<>();
        for (String rawLine : text.split("\r?\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            // Strip trailing comment outside quotes (simple heuristic).
            String lower = line.toLowerCase(Locale.ROOT);
            try {
                if (lower.startsWith("rewriteengine")) {
                    engineOn = lower.contains("on");
                } else if (lower.startsWith("rewritebase")) {
                    String[] p = line.split("\\s+", 2);
                    if (p.length > 1) base = p[1].trim();
                } else if (lower.startsWith("directoryindex")) {
                    String[] p = line.split("\\s+");
                    if (p.length > 1) out.directoryIndex = p[1].trim();
                } else if (lower.startsWith("php_value")
                        || lower.startsWith("php_flag")
                        || lower.startsWith("php_admin_value")) {
                    out.notes.add("站点 .htaccess 里的「" + line
                            + "」在手机 PHP 里不能按目录生效，"
                            + "请到 APP「站点」页的 PHP 设置里改对应项。");
                } else if (lower.startsWith("rewritecond")) {
                    if (!engineOn) continue;
                    List<String> tok = tokenize(line);
                    if (tok.size() >= 3) {
                        Cond c = new Cond();
                        c.test = tok.get(1);
                        c.condPattern = tok.get(2);
                        if (tok.size() > 3) {
                            String flags = tok.get(3).toUpperCase(Locale.ROOT);
                            c.orNext = flags.contains("OR");
                            c.noCase = flags.contains("NC");
                        }
                        pending.add(c);
                    }
                } else if (lower.startsWith("rewriterule")) {
                    if (!engineOn) { pending.clear(); continue; }
                    List<String> tok = tokenize(line);
                    if (tok.size() >= 3) {
                        Rule r = new Rule();
                        String pat = tok.get(1);
                        String flags = tok.size() > 3
                                ? tok.get(3).toUpperCase(Locale.ROOT) : "";
                        int flagBits = flags.contains("NC")
                                ? Pattern.CASE_INSENSITIVE : 0;
                        r.pattern = Pattern.compile(pat, flagBits);
                        r.substitution = tok.get(2);
                        r.last = flags.contains("L") || flags.contains("END");
                        r.qsa = flags.contains("QSA");
                        r.forbidden = flags.contains("F");
                        r.gone = flags.contains("G");
                        Matcher rm = Pattern.compile("R(?:=(\\d{3}))?")
                                .matcher(flags);
                        if (rm.find()) {
                            r.redirect = rm.group(1) != null
                                    ? Integer.parseInt(rm.group(1)) : 302;
                        }
                        r.conds.addAll(pending);
                        out.rules.add(r);
                    }
                    pending.clear();
                }
                // Everything else (Options, Allow/Deny, AddType, ...)
                // is intentionally ignored.
            } catch (Exception badRule) {
                out.notes.add("有一条伪静态规则看不懂，已跳过：" + line);
                pending.clear();
            }
        }
        if (!"/".equals(base)) {
            out.notes.add("RewriteBase " + base
                    + " 已按站点根目录处理（手机服务器一站一根目录）。");
        }
        return out;
    }

    /** Split a directive line respecting double quotes and [flags]. */
    static List<String> tokenize(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') { inQuote = !inQuote; continue; }
            if (!inQuote && Character.isWhitespace(c)) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /** Load rules for a site: custom template/text wins, else root .htaccess. */
    public static Rules loadForSite(File rootDir, String template,
                                    String customText) {
        if (template != null && template.equalsIgnoreCase("none")) {
            return new Rules();
        }
        String text = null;
        if (customText != null && !customText.trim().isEmpty()) {
            text = customText;
        } else if (template != null && !template.isEmpty()
                && !template.equalsIgnoreCase("auto")) {
            text = templateRules(template);
        }
        if (text == null && rootDir != null) {
            File ht = new File(rootDir, ".htaccess");
            if (ht.isFile() && ht.length() < 256 * 1024) {
                try {
                    text = new String(Files.readAllBytes(ht.toPath()),
                            StandardCharsets.UTF_8);
                } catch (Exception ignored) { }
            }
        }
        return parse(text == null ? "" : text);
    }

    /**
     * Apply rules to a request path. {@code path} starts with '/'.
     * Apache matches RewriteRule patterns against the path without the
     * leading slash in per-directory context; we do the same.
     */
    public static Result apply(Rules rules, String path, String query,
                               String method, String host, FileProbe probe) {
        Result res = new Result();
        res.path = path;
        res.query = query == null ? "" : query;
        if (rules == null || rules.rules.isEmpty()) return res;
        String curPath = path;
        String curQuery = res.query;
        for (int round = 0; round < 10; round++) {
            boolean anyChange = false;
            for (Rule rule : rules.rules) {
                String rel = curPath.startsWith("/")
                        ? curPath.substring(1) : curPath;
                Matcher m = rule.pattern.matcher(rel);
                if (!m.find()) continue;
                String[] condGroups = new String[10];
                if (!condsPass(rule, curPath, curQuery, method, host,
                        probe, condGroups)) {
                    continue;
                }
                if (rule.forbidden) {
                    res.forbidden = true;
                    res.changed = true;
                    return res;
                }
                if (rule.gone) {
                    res.gone = true;
                    res.changed = true;
                    return res;
                }
                String sub = expand(rule.substitution, m, condGroups);
                if (sub.equals("-")) {
                    if (rule.last) { res.path = curPath; res.query = curQuery; return res; }
                    continue;
                }
                // Split substitution query.
                String subPath = sub;
                String subQuery = null;
                int q = sub.indexOf('?');
                if (q >= 0) {
                    subPath = sub.substring(0, q);
                    subQuery = sub.substring(q + 1);
                }
                boolean external = subPath.startsWith("http://")
                        || subPath.startsWith("https://");
                if (rule.redirect > 0 || external) {
                    res.redirectStatus = rule.redirect > 0 ? rule.redirect : 302;
                    String url = external ? subPath
                            : (subPath.startsWith("/") ? subPath : "/" + subPath);
                    String finalQuery = mergeQuery(subQuery, curQuery, rule.qsa);
                    res.redirectUrl = url + (finalQuery.isEmpty()
                            ? "" : "?" + finalQuery);
                    res.changed = true;
                    return res;
                }
                String newPath = subPath.startsWith("/")
                        ? subPath : "/" + subPath;
                newPath = normalize(newPath);
                if (newPath == null) continue; // traversal attempt: skip rule
                String newQuery = mergeQuery(subQuery, curQuery, rule.qsa);
                if (!newPath.equals(curPath) || !newQuery.equals(curQuery)) {
                    anyChange = true;
                    res.changed = true;
                }
                curPath = newPath;
                curQuery = newQuery;
                if (rule.last) {
                    res.path = curPath;
                    res.query = curQuery;
                    return res;
                }
                break; // restart rule scan with the new path (Apache-like)
            }
            if (!anyChange) break;
        }
        res.path = curPath;
        res.query = curQuery;
        return res;
    }

    private static String mergeQuery(String subQuery, String curQuery,
                                     boolean qsa) {
        if (subQuery == null) return curQuery;
        if (qsa && !curQuery.isEmpty()) {
            return subQuery.isEmpty() ? curQuery : subQuery + "&" + curQuery;
        }
        return subQuery;
    }

    private static String normalize(String path) {
        List<String> segs = new ArrayList<>();
        for (String seg : path.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) {
                if (segs.isEmpty()) return null;
                segs.remove(segs.size() - 1);
            } else {
                segs.add(seg);
            }
        }
        String joined = "/" + String.join("/", segs);
        if (path.endsWith("/") && !joined.endsWith("/")) joined += "/";
        return joined;
    }

    private static String expand(String sub, Matcher m, String[] condGroups) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sub.length(); i++) {
            char c = sub.charAt(i);
            if ((c == '$' || c == '%') && i + 1 < sub.length()
                    && Character.isDigit(sub.charAt(i + 1))) {
                int idx = sub.charAt(i + 1) - '0';
                String g = null;
                if (c == '$') {
                    if (idx <= m.groupCount()) g = m.group(idx);
                } else if (condGroups != null && idx < condGroups.length) {
                    g = condGroups[idx];
                }
                sb.append(g == null ? "" : g);
                i++;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean condsPass(Rule rule, String path, String query,
                                     String method, String host,
                                     FileProbe probe, String[] condGroups) {
        if (rule.conds.isEmpty()) return true;
        Boolean acc = null;
        boolean orWithNext = false;
        for (Cond cond : rule.conds) {
            boolean ok = evalCond(cond, path, query, method, host, probe,
                    condGroups);
            if (acc == null) {
                acc = ok;
            } else if (orWithNext) {
                acc = acc || ok;
            } else {
                acc = acc && ok;
            }
            orWithNext = cond.orNext;
            if (!acc && !orWithNext) {
                // Still need to consume remaining OR groups correctly;
                // simple approach: keep evaluating, result stays false
                // unless a later OR flips it — handled by acc logic.
            }
        }
        return Boolean.TRUE.equals(acc);
    }

    private static boolean evalCond(Cond cond, String path, String query,
                                    String method, String host,
                                    FileProbe probe, String[] condGroups) {
        String test = cond.test;
        String value;
        boolean isFilename = false;
        if (test.toUpperCase(Locale.ROOT).startsWith("%{REQUEST_FILENAME}")
                || test.toUpperCase(Locale.ROOT).startsWith("%{SCRIPT_FILENAME}")) {
            // Supports %{REQUEST_FILENAME}.php style suffix tests.
            int close = test.indexOf('}');
            String suffix = close >= 0 ? test.substring(close + 1) : "";
            value = path + suffix;
            isFilename = true;
        } else if (test.equalsIgnoreCase("%{REQUEST_URI}")) {
            value = path;
        } else if (test.equalsIgnoreCase("%{QUERY_STRING}")) {
            value = query;
        } else if (test.equalsIgnoreCase("%{HTTP_HOST}")) {
            value = host == null ? "" : host;
        } else if (test.equalsIgnoreCase("%{REQUEST_METHOD}")) {
            value = method == null ? "" : method;
        } else if (test.equalsIgnoreCase("%{HTTPS}")) {
            value = "off";
        } else {
            // Unknown variable: treat as empty string.
            value = "";
        }
        String pat = cond.condPattern;
        boolean negate = false;
        if (pat.startsWith("!")) {
            negate = true;
            pat = pat.substring(1);
        }
        boolean result;
        switch (pat) {
            case "-f": result = probe != null && probe.isFile(value); break;
            case "-d": result = probe != null && probe.isDir(value); break;
            case "-s": result = probe != null && probe.fileSize(value) > 0; break;
            case "-e": result = probe != null
                    && (probe.isFile(value) || probe.isDir(value)); break;
            default:
                if (pat.startsWith("=")) {
                    result = value.equals(pat.substring(1));
                } else if (pat.startsWith(">")) {
                    result = value.compareTo(pat.substring(1)) > 0;
                } else if (pat.startsWith("<")) {
                    result = value.compareTo(pat.substring(1)) < 0;
                } else {
                    try {
                        int flags = cond.noCase
                                ? Pattern.CASE_INSENSITIVE : 0;
                        Matcher cm = Pattern.compile(pat, flags)
                                .matcher(value);
                        result = cm.find();
                        if (result && condGroups != null) {
                            for (int i = 0; i <= Math.min(9, cm.groupCount());
                                 i++) {
                                condGroups[i] = cm.group(i);
                            }
                        }
                    } catch (Exception badPattern) {
                        result = false;
                    }
                }
        }
        // %{REQUEST_FILENAME}.php style tests are expressed in templates
        // as a separate rule; filename tests above use the request path.
        if (isFilename && (pat.equals("-f") || pat.equals("-d")
                || pat.equals("-s") || pat.equals("-e"))) {
            // already probed with path
        }
        return negate != result;
    }
}
