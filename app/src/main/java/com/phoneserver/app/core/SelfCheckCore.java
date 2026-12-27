package com.phoneserver.app.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java logic behind the in-app "本机自检" (self check) and the
 * empty-PHP-output diagnostic page. The Android layer performs the real
 * loopback HTTP request; everything that interprets the response lives
 * here so the desktop tests cover it.
 */
public final class SelfCheckCore {

    private SelfCheckCore() { }

    /** Parsed loopback response to GET /. */
    public static final class Probe {
        public boolean connected = false;
        public String connectError = "";
        public int status = -1;
        public String contentType = "";
        public String location = "";
        public int bodyBytes = 0;
        /** First chunk of the body as text (for sniffing), may be "". */
        public String bodySnippet = "";
        public boolean phpDiagnosticPage = false;
    }

    /** Parse a raw HTTP/1.1 response (headers + body bytes). */
    public static Probe parseResponse(byte[] raw) {
        Probe p = new Probe();
        if (raw == null || raw.length == 0) {
            p.connectError = "服务器没有返回任何内容";
            return p;
        }
        String head = new String(raw, 0, Math.min(raw.length, 65536),
                StandardCharsets.UTF_8);
        int split = head.indexOf("\r\n\r\n");
        int sep = 4;
        if (split < 0) { split = head.indexOf("\n\n"); sep = 2; }
        String headPart = split >= 0 ? head.substring(0, split) : head;
        String[] lines = headPart.split("\r?\n");
        if (lines.length == 0 || !lines[0].startsWith("HTTP/")) {
            p.connectError = "服务器返回的内容不是 HTTP 响应";
            return p;
        }
        String[] first = lines[0].split(" ");
        if (first.length < 2) {
            p.connectError = "服务器返回的状态行看不懂";
            return p;
        }
        try { p.status = Integer.parseInt(first[1]); }
        catch (NumberFormatException e) {
            p.connectError = "服务器返回的状态码看不懂";
            return p;
        }
        p.connected = true;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            String name = lines[i].substring(0, colon).trim()
                    .toLowerCase(Locale.ROOT);
            String value = lines[i].substring(colon + 1).trim();
            if (name.equals("content-type")) p.contentType = value;
            else if (name.equals("location")) p.location = value;
        }
        int bodyStart = split >= 0 ? split + sep : raw.length;
        // bodyStart was computed on the decoded head; headers are ASCII
        // in practice, but re-locate the separator in raw bytes to be safe.
        int rawSplit = indexOfHeaderEnd(raw);
        if (rawSplit >= 0) bodyStart = rawSplit;
        p.bodyBytes = Math.max(0, raw.length - bodyStart);
        int snippetLen = Math.min(p.bodyBytes, 262144);
        p.bodySnippet = snippetLen > 0
                ? new String(raw, bodyStart, snippetLen, StandardCharsets.UTF_8)
                : "";
        p.phpDiagnosticPage = p.bodySnippet.contains("PHP 已执行但没有输出");
        return p;
    }

    private static int indexOfHeaderEnd(byte[] raw) {
        for (int i = 0; i + 3 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n'
                    && raw[i + 2] == '\r' && raw[i + 3] == '\n') return i + 4;
        }
        for (int i = 0; i + 1 < raw.length; i++) {
            if (raw[i] == '\n' && raw[i + 1] == '\n') return i + 2;
        }
        return -1;
    }

    /**
     * Build the Chinese self-check report. {@code phpSite} = current site
     * is PHP; {@code phpReady} = bundled PHP component exists;
     * {@code lastPhpError} = newest PHP error log line or "".
     */
    public static String diagnose(boolean serverRunning, Probe probe,
                                  boolean phpSite, boolean phpReady,
                                  String lastPhpError) {
        StringBuilder sb = new StringBuilder();
        if (!serverRunning) {
            sb.append("服务器现在没有在运行，所以浏览器打开地址什么都没有。\n");
            sb.append("下一步：先点「启动服务器」，状态变成「运行中」后再打开地址。");
            return sb.toString();
        }
        sb.append("服务器正在运行（端口在监听）。\n");
        if (probe == null || !probe.connected) {
            sb.append("但本机请求首页失败：")
                    .append(probe == null ? "没有结果" : probe.connectError)
                    .append("。\n下一步：点「重启服务器」再自检一次；"
                            + "还不行就把「日志」页截图发给开发者。");
            return sb.toString();
        }
        sb.append("首页返回状态码 ").append(probe.status)
                .append("，内容 ").append(probe.bodyBytes).append(" 字节");
        if (!probe.contentType.isEmpty()) {
            sb.append("，类型 ").append(probe.contentType);
        }
        sb.append("。\n");
        if (phpSite) {
            sb.append(phpReady
                    ? "这个站点是 PHP 站点，APP 内置 PHP 已就绪。\n"
                    : "这个站点是 PHP 站点，但这台手机架构不支持内置 PHP，PHP 页面运行不了。\n");
        }
        if (probe.status >= 300 && probe.status < 400) {
            sb.append("首页在跳转到：")
                    .append(probe.location.isEmpty() ? "（没写跳转地址）" : probe.location)
                    .append("。很多 PHP 站点第一次打开会跳到安装页，这是正常的；"
                            + "如果浏览器一直空白，可能是跳转地址不对，"
                            + "看 PHP 错误日志确认。");
        } else if (probe.phpDiagnosticPage) {
            sb.append("PHP 程序运行了但没有输出任何内容，所以浏览器是空白的。"
                    + "常见原因：站点还没安装、数据库没配好、程序提前结束了。\n"
                    + "下一步：看下面的 PHP 错误；需要 MySQL 的站点去「数据库」页"
                    + "填连接配置；有安装目录的站点按它的说明打开安装页。");
        } else if (probe.bodyBytes == 0) {
            sb.append("首页返回了空内容，浏览器会显示空白。"
                    + (phpSite
                        ? "多半是 PHP 程序没输出：可能还没安装、数据库没配好。"
                        : "检查站点首页文件是不是空的。")
                    + "\n下一步：看 PHP 错误日志，或确认源码 zip 里有完整的首页文件。");
        } else if (probe.status == 401) {
            sb.append("站点设了访问密码，浏览器会先让你输密码，这是正常的。");
        } else if (probe.status == 403) {
            sb.append("首页被拒绝访问（403）。常见原因：目录里没有首页文件，"
                    + "或首页文件被当成敏感文件拦了。检查源码根目录有没有 "
                    + "index.php / index.html。");
        } else if (probe.status == 404) {
            sb.append("首页不存在（404）。检查源码 zip 解压后根目录有没有 "
                    + "index.php / index.html，是不是多套了一层文件夹。");
        } else if (probe.status >= 500) {
            sb.append("服务器内部出错（").append(probe.status)
                    .append("）。下一步：看 PHP 错误日志和「日志」页，"
                            + "把报错截图发给开发者。");
        } else if (probe.status >= 200 && probe.status < 300) {
            sb.append("首页有正常内容，本机访问是通的。"
                    + "如果浏览器里还是空白，关掉浏览器重新打开本机地址，"
                    + "或换个浏览器试。外网打不开则是外网通道的问题，"
                    + "和本地服务器无关。");
        }
        if (lastPhpError != null && !lastPhpError.trim().isEmpty()) {
            String err = lastPhpError.trim();
            if (err.length() > 300) err = err.substring(0, 300);
            sb.append("\n最近一条 PHP 错误：").append(err);
        } else if (phpSite) {
            sb.append("\nPHP 错误日志暂时没有记录。");
        }
        return sb.toString();
    }

    private static final Pattern REF_PATTERN = Pattern.compile(
            "(?i)(?:href|src)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')"
                    + "|url\\(\\s*(?:\"([^\"]*)\"|'([^']*)'|([^)'\"]+))\\s*\\)");

    /**
     * Local CSS/JS/image/link references from homepage HTML, resolved
     * against the page path the way a browser resolves them. This is
     * what catches "page shows but no style / link does nothing":
     * relative assets 404ing under a pretty URL, or extensionless
     * links landing back on the homepage. External/data/anchor refs
     * are skipped; result is de-duplicated, CSS/JS first.
     */
    public static List<String> extractLocalRefs(String html, String basePath) {
        LinkedHashSet<String> assets = new LinkedHashSet<>();
        LinkedHashSet<String> links = new LinkedHashSet<>();
        if (html == null) return new ArrayList<>();
        String base = (basePath == null || basePath.isEmpty()) ? "/" : basePath;
        String baseDir = base.endsWith("/")
                ? base : base.substring(0, base.lastIndexOf('/') + 1);
        Matcher m = REF_PATTERN.matcher(html);
        while (m.find()) {
            String ref = null;
            for (int g = 1; g <= 5; g++) {
                if (m.group(g) != null) { ref = m.group(g).trim(); break; }
            }
            if (ref == null || ref.isEmpty() || ref.startsWith("#")
                    || ref.startsWith("//")) continue;
            String low = ref.toLowerCase(Locale.ROOT);
            if (low.startsWith("http://") || low.startsWith("https://")
                    || low.startsWith("data:") || low.startsWith("javascript:")
                    || low.startsWith("mailto:") || low.startsWith("tel:")) {
                continue;
            }
            int hash = ref.indexOf('#');
            if (hash >= 0) ref = ref.substring(0, hash);
            if (ref.isEmpty()) continue;
            String resolved = ref.startsWith("/")
                    ? normalizePath(ref) : normalizePath(baseDir + ref);
            if (resolved == null || resolved.equals(base)) continue;
            String pathOnly = resolved;
            int q = pathOnly.indexOf('?');
            if (q >= 0) pathOnly = pathOnly.substring(0, q);
            String pl = pathOnly.toLowerCase(Locale.ROOT);
            if (pl.endsWith(".css") || pl.endsWith(".js")
                    || pl.endsWith(".png") || pl.endsWith(".jpg")
                    || pl.endsWith(".jpeg") || pl.endsWith(".gif")
                    || pl.endsWith(".svg") || pl.endsWith(".webp")
                    || pl.endsWith(".ico") || pl.endsWith(".woff")
                    || pl.endsWith(".woff2")) {
                assets.add(resolved);
            } else {
                links.add(resolved);
            }
        }
        List<String> out = new ArrayList<>(assets);
        out.addAll(links);
        return out;
    }

    private static String normalizePath(String path) {
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) { query = path.substring(q); path = path.substring(0, q); }
        ArrayList<String> parts = new ArrayList<>();
        for (String seg : path.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
            } else {
                parts.add(seg);
            }
        }
        String joined = "/" + String.join("/", parts);
        if (path.endsWith("/") && !joined.endsWith("/")) joined += "/";
        return joined + query;
    }

    /**
     * Chinese summary of probed homepage references. Each row is
     * {path, status, bytes}; status -1 means the probe itself failed.
     */
    public static String assetReport(List<String[]> rows) {
        if (rows == null || rows.isEmpty()) {
            return "\n首页资源检查：首页里没找到本地 CSS/JS/图片/链接引用。";
        }
        int ok = 0;
        StringBuilder bad = new StringBuilder();
        for (String[] row : rows) {
            int status;
            try { status = Integer.parseInt(row[1]); }
            catch (Exception e) { status = -1; }
            if (status >= 200 && status < 400) {
                ok++;
            } else {
                bad.append("\n· ").append(row[0]).append(" → ")
                        .append(status < 0 ? "连不上" : "状态码 " + status);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("\n首页资源/链接检查：共查 ").append(rows.size())
                .append(" 个，正常 ").append(ok).append(" 个");
        if (bad.length() == 0) {
            sb.append("，全部能打开。页面没样式/链接没反应就不是资源路径问题，"
                    + "可能是浏览器缓存，关掉浏览器重开试试。");
        } else {
            sb.append("，以下打不开（页面没样式或链接没反应多半是这个原因）：")
                    .append(bad)
                    .append("\n下一步：把这份自检结果截图发给开发者，"
                            + "并确认源码 zip 里这些文件都在、路径大小写没写错。");
        }
        return sb.toString();
    }

    /**
     * True when an empty PHP response should be replaced with the Chinese
     * diagnostic page: browser page loads (GET/HEAD, wants HTML) only.
     * API / form / AJAX calls keep the original empty response untouched.
     */
    /**
     * PHP performance/extension section of the self-check report.
     * {@code homepageMs} is the measured loopback homepage time (-1 =
     * not measured). Pure text so it is unit-testable.
     */
    public static String phpReport(boolean phpSite, boolean runtimeReady,
                                   boolean poolOn, boolean opcacheOn,
                                   long homepageMs, String diagSummary) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n\n【PHP 检查】\n");
        if (!phpSite) {
            sb.append("当前站点不是 PHP 站点，跳过 PHP 检查。");
            return sb.toString();
        }
        if (!runtimeReady) {
            sb.append("这台手机没有 PHP 运行组件（只支持 64 位 ARM），"
                    + "PHP 页面打不开。");
            return sb.toString();
        }
        sb.append("PHP ").append(PhpCgiCore.PHP_VERSION).append(" 已就绪；");
        sb.append(poolOn ? "常驻进程池开着（打开页面不用冷启动）；"
                : "常驻进程池关着（每请求冷启动，建议在「站点」页 PHP 设置里打开）；");
        sb.append(opcacheOn ? "OPcache 开着。" : "OPcache 关着（建议打开）。");
        if (homepageMs >= 0) {
            sb.append("\n首页本机响应耗时约 ").append(homepageMs).append("ms");
            if (homepageMs < 300) sb.append("，很快。");
            else if (homepageMs < 1500) sb.append("，正常。");
            else sb.append("，偏慢：可能是程序计算量大、连不上数据库，"
                    + "或同时访问的人多。可看「日志」页的慢请求记录。");
        }
        sb.append("\n已带扩展：").append(PhpCgiCore.EXTENSIONS).append("。");
        sb.append("\n").append(PhpCgiCore.MISSING_EXTENSIONS).append("。");
        if (diagSummary != null && !diagSummary.trim().isEmpty()) {
            sb.append("\n站点诊断：").append(diagSummary.trim());
        }
        return sb.toString();
    }

    public static boolean shouldShowEmptyPhpDiagnostic(
            String method, String acceptHeader, int status, int bodyBytes,
            boolean hasLocation) {
        if (bodyBytes > 0 || hasLocation) return false;
        if (status != 200) return false;
        if (!"GET".equals(method) && !"HEAD".equals(method)) return false;
        if (acceptHeader == null || acceptHeader.isEmpty()) return true;
        String a = acceptHeader.toLowerCase(Locale.ROOT);
        return a.contains("text/html") || a.contains("*/*");
    }
}
