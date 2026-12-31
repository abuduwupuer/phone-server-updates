package com.phoneserver.app.core;

import java.util.List;
import java.util.Locale;

/**
 * Renders the nginx config from the bundled template
 * (assets/engines/nginx.conf.tpl) and translates engine -t errors
 * to Chinese. Apache/Lighttpd were removed (their binaries are not
 * bundled); legacy stored values migrate to the builtin engine.
 * Pure Java/testable; process handling lives in V2Manager.
 */
public final class EngineConfigCore {

    public static final String BUILTIN = "builtin";
    public static final String NGINX = "nginx";
    public static final String LIGHTTPD = "lighttpd";
    public static final String APACHE = "apache";

    private EngineConfigCore() { }

    /** Legacy engines whose binaries are no longer bundled. */
    public static boolean isRemovedEngine(String e) {
        if (e == null) return false;
        String v = e.trim().toLowerCase(Locale.ROOT);
        return v.equals(LIGHTTPD) || v.equals(APACHE);
    }

    public static String sanitizeEngine(String e) {
        if (e == null) return BUILTIN;
        String v = e.trim().toLowerCase(Locale.ROOT);
        // Only builtin + nginx ship. Apache/Lighttpd (and anything
        // unknown) migrate to builtin instead of failing to start.
        return v.equals(NGINX) ? v : BUILTIN;
    }

    public static String label(String engine) {
        if (isRemovedEngine(engine)) {
            return (engine.trim().equalsIgnoreCase(APACHE)
                    ? "Apache" : "Lighttpd") + "（已移除，自动改用自研引擎）";
        }
        switch (sanitizeEngine(engine)) {
            case NGINX: return "Nginx 1.30.9";
            default: return "自研引擎（默认）";
        }
    }

    public static String binaryName(String engine) {
        switch (sanitizeEngine(engine)) {
            case NGINX: return "libnginx.so";
            default: return null;
        }
    }

    /**
     * Replace template tokens. phpPorts are the resident FastCGI pool
     * ports; the template's single {{PHP_FCGI_PORT}} is expanded per
     * engine: nginx upstream lines when the template carries the
     * marker comment
     * "# {{PHP_POOL_EXPAND}}", otherwise the first port is used.
     */
    public static String render(String engine, String template,
                                String filesDir, String siteRoot, int port,
                                List<Integer> phpPorts, int maxBodyMb) {
        return render(engine, template, filesDir, siteRoot, port, phpPorts,
                maxBodyMb, "");
    }

    public static String render(String engine, String template,
                                String filesDir, String siteRoot, int port,
                                List<Integer> phpPorts, int maxBodyMb,
                                String phpToken) {
        String out = template
                .replace("{{FILES_DIR}}", filesDir)
                .replace("{{SITE_ROOT}}", siteRoot)
                .replace("{{PORT}}", String.valueOf(port));
        int first = (phpPorts == null || phpPorts.isEmpty()) ? 19000
                : phpPorts.get(0);
        out = out.replace("{{PHP_FCGI_PORT}}", String.valueOf(first));
        if (out.contains("{{PHP_POOL_EXPAND}}") && phpPorts != null) {
            StringBuilder sb = new StringBuilder();
            for (int p : phpPorts) {
                switch (sanitizeEngine(engine)) {
                    case NGINX:
                        sb.append("    server 127.0.0.1:").append(p)
                                .append(";\n");
                        break;
                    default:
                        break;
                }
            }
            out = out.replace("# {{PHP_POOL_EXPAND}}", sb.toString().trim());
            out = out.replace("{{PHP_POOL_EXPAND}}", sb.toString().trim());
        }
        out = out.replace("{{PHP_TOKEN}}",
                phpToken == null ? "" : phpToken.replaceAll("[^A-Za-z0-9]", ""));
        out = out.replace("{{MAX_BODY_MB}}",
                String.valueOf(Math.max(1, maxBodyMb)));
        return out;
    }

    /** Structural validation before handing the config to the engine. */
    public static String validateRendered(String engine, String config,
                                          int port) {
        if (config == null || config.trim().isEmpty()) {
            return "生成的配置是空的，已取消启动。";
        }
        if (config.contains("{{")) {
            return "配置里还有没替换的占位符，已取消启动（这是 APP 的问题，请把日志发回来）。";
        }
        if (!config.contains(String.valueOf(port))) {
            return "配置里找不到监听端口 " + port + "，已取消启动。";
        }
        int open = 0;
        for (int i = 0; i < config.length(); i++) {
            char c = config.charAt(i);
            if (c == '{') open++;
            if (c == '}') open--;
            if (open < 0) return "配置大括号不配平，已取消启动。";
        }
        if (open != 0) return "配置大括号不配平，已取消启动。";
        return null;
    }

    // ---- v6.5.6: nginx must carry the same protections as builtin ----
    // Audit fix #2: switching to nginx used to silently drop the
    // access/site password, localhost-only, site settings, DB env,
    // rewrite template and the /__mpay/ proxy. applyNginxGuard
    // injects them into the rendered config; anything it cannot
    // guarantee returns an error so the caller falls back to the
    // builtin engine instead of serving unprotected (fail closed).

    public static final class Guard {
        public boolean localhostOnly;
        public String htpasswdPath = ""; // empty = no password
        public boolean directoryListing;
        public String indexFile = "";
        public boolean spaMode;
        public String custom404 = "404.html";
        public boolean cors;
        public String rewriteTemplate = "auto";
        public int mpayPort;             // 0 = no MPay proxy
        /** v6.6.1: bound domain -> that site's own port. Each
            becomes an nginx vhost on the main port proxying to
            the site, mirroring builtin Host routing. */
        public java.util.Map<String, Integer> hostRoutes =
                new java.util.LinkedHashMap<>();
        public java.util.Map<String, String> phpEnv =
                new java.util.LinkedHashMap<>();
        public boolean anyProtection() {
            return localhostOnly || !htpasswdPath.isEmpty()
                    || mpayPort > 0 || !phpEnv.isEmpty()
                    || !hostRoutes.isEmpty();
        }
    }

    public static final class GuardResult {
        public String config; // null when error != null
        public String error;
    }

    /** nginx auth_basic user file line ({SHA} = base64 SHA-1). */
    public static String htpasswdLine(String user, String password) {
        try {
            byte[] digest = java.security.MessageDigest
                    .getInstance("SHA-1").digest(password
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return user + ":{SHA}" + java.util.Base64.getEncoder()
                    .encodeToString(digest) + "\n";
        } catch (Exception e) {
            return "";
        }
    }

    static String tryFilesFor(Guard g) {
        String tpl = g.rewriteTemplate == null ? "auto"
                : g.rewriteTemplate.trim().toLowerCase(Locale.ROOT);
        if (g.spaMode) {
            String idx = g.indexFile == null || g.indexFile.trim().isEmpty()
                    ? "index.html" : g.indexFile.trim();
            return "try_files $uri $uri/ /" + idx + ";";
        }
        switch (tpl) {
            case "wordpress":
            case "laravel":
            case "generic":
                return "try_files $uri $uri/ /index.php?$query_string;";
            case "thinkphp":
                return "try_files $uri $uri/ /index.php$uri?$query_string;";
            case "uri-php":
                return "try_files $uri $uri/ $uri.php =404;";
            case "none":
                return "try_files $uri $uri/ =404;";
            default:
                return null; // auto: keep the template's combined rule
        }
    }

    private static boolean safeNginxValue(String v) {
        if (v == null) return false;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '$' || c == '"' || c == '\'' || c == ';'
                    || c == '{' || c == '}' || c == '\\'
                    || c < 0x20 || c == 0x7f) return false;
        }
        return true;
    }

    public static GuardResult applyNginxGuard(String config, int port,
                                              Guard g) {
        GuardResult r = new GuardResult();
        if (config == null || g == null) {
            r.error = "Nginx 配置生成失败，已取消启动。";
            return r;
        }
        String out = config;
        // 1) localhost-only: bind loopback, drop the IPv6 wildcard.
        if (g.localhostOnly) {
            String before = out;
            out = out.replaceAll("(?m)^([ \\t]*)listen[ \\t]+\\[::\\]:"
                    + port + "[ \\t]*;[ \\t]*\\r?\\n", "");
            out = out.replaceAll("(?m)^([ \\t]*)listen[ \\t]+" + port
                    + "[ \\t]*;", "$1listen 127.0.0.1:" + port + ";");
            if (out.equals(before)
                    || !out.contains("listen 127.0.0.1:" + port + ";")) {
                r.error = "Nginx 配置里找不到监听行，没法保证「仅本机」，"
                        + "已取消 Nginx 启动。";
                return r;
            }
        }
        // 2) rewrite template / SPA routing.
        String tryFiles = tryFilesFor(g);
        if (tryFiles != null) {
            String combined = "try_files $uri $uri/ $uri.php"
                    + " /index.php?$query_string;";
            if (!out.contains(combined)) {
                r.error = "Nginx 配置里找不到默认伪静态行，没法保证站点"
                        + "伪静态设置，已取消 Nginx 启动。";
                return r;
            }
            out = out.replace(combined, tryFiles);
        }
        // 3) DB/site env as FastCGI params (same names builtin sends).
        if (!g.phpEnv.isEmpty()) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?m)^([ \\t]*)fastcgi_param PHONE_SERVER_TOKEN"
                            + " [^;]*;")
                    .matcher(out);
            if (!m.find()) {
                r.error = "Nginx 配置里找不到 PHP 参数行，没法把数据库"
                        + "环境变量传给网站，已取消 Nginx 启动。";
                return r;
            }
            StringBuilder env = new StringBuilder();
            for (java.util.Map.Entry<String, String> e
                    : g.phpEnv.entrySet()) {
                if (!safeNginxValue(e.getValue())) {
                    r.error = "网站环境变量 " + e.getKey()
                            + " 里有 Nginx 配置没法安全写入的字符，"
                            + "已取消 Nginx 启动（自研引擎不受影响）。";
                    return r;
                }
                env.append("\n").append(m.group(1))
                        .append("fastcgi_param ").append(e.getKey())
                        .append(" \"").append(e.getValue()).append("\";");
            }
            out = out.substring(0, m.end()) + env + out.substring(m.end());
        }
        // 4) server-level guard snippet after the first server {.
        int serverAt = out.indexOf("server {");
        if (serverAt < 0) {
            r.error = "Nginx 配置里找不到 server 段，没法加访问保护，"
                    + "已取消 Nginx 启动。";
            return r;
        }
        StringBuilder snip = new StringBuilder();
        snip.append("\n        # v6.5.6 guard: same protections as builtin\n");
        if (!g.htpasswdPath.isEmpty()) {
            if (!safeNginxValue(g.htpasswdPath)) {
                r.error = "密码文件路径不安全，已取消 Nginx 启动。";
                return r;
            }
            snip.append("        auth_basic \"PhoneServer\";\n");
            snip.append("        auth_basic_user_file ")
                    .append(g.htpasswdPath).append(";\n");
        }
        snip.append("        autoindex ")
                .append(g.directoryListing ? "on" : "off").append(";\n");
        // indexFile is applied by replacing the template index line
        // below (a second index directive would not reliably win).
        if (g.custom404 != null && !g.custom404.trim().isEmpty()
                && safeNginxValue(g.custom404.trim())
                && !g.custom404.trim().contains("..")
                && !g.custom404.trim().toLowerCase(Locale.ROOT)
                        .endsWith(".php")) {
            snip.append("        error_page 404 /")
                    .append(g.custom404.trim()).append(";\n");
        }
        if (g.cors) {
            snip.append("        add_header Access-Control-Allow-Origin"
                    + " \"*\" always;\n");
            snip.append("        add_header Access-Control-Allow-Methods"
                    + " \"GET, HEAD, POST, PUT, DELETE, OPTIONS\" always;\n");
            snip.append("        add_header Access-Control-Allow-Headers"
                    + " \"*\" always;\n");
        }
        if (g.mpayPort > 0) {
            snip.append("        location = /__mpay {\n"
                    + "            return 301 /__mpay/;\n"
                    + "        }\n");
            snip.append("        location ^~ /__mpay/ {\n"
                    + "            proxy_pass http://127.0.0.1:")
                    .append(g.mpayPort).append("/;\n"
                    + "            proxy_set_header Host $host;\n"
                    + "            proxy_set_header X-Real-IP $remote_addr;\n"
                    + "            proxy_set_header X-Forwarded-For"
                    + " $proxy_add_x_forwarded_for;\n"
                    + "            proxy_set_header X-Forwarded-Proto"
                    + " $scheme;\n"
                    + "            proxy_set_header X-Forwarded-Prefix"
                    + " /__mpay;\n"
                    + "            proxy_redirect / /__mpay/;\n"
                    + "            proxy_cookie_path / /__mpay/;\n"
                    + "            proxy_read_timeout 120s;\n"
                    + "            proxy_send_timeout 120s;\n"
                    + "        }\n");
        }
        if (g.indexFile != null && !g.indexFile.trim().isEmpty()
                && safeNginxValue(g.indexFile.trim())
                && !g.indexFile.trim().contains("..")) {
            out = out.replace("index index.php index.html index.htm;",
                    "index " + g.indexFile.trim()
                            + " index.php index.html index.htm;");
            serverAt = out.indexOf("server {");
        }
        int insertAt = serverAt + "server {".length();
        out = out.substring(0, insertAt) + snip + out.substring(insertAt);
        // 5) tunnel probe stays reachable without the password,
        //    same as builtin (it only returns a fixed marker).
        if (!g.htpasswdPath.isEmpty()) {
            out = out.replace("location = /__phoneserver_probe__ {",
                    "location = /__phoneserver_probe__ {\n"
                            + "            auth_basic off;");
        }
        // 6) v6.6.1: multi-site domain vhosts. A bound domain
        // arriving on the main port proxies to that site's own
        // listener (which applies its own settings); unmatched
        // hosts keep hitting the main server block above.
        if (!g.hostRoutes.isEmpty()) {
            StringBuilder vhosts = new StringBuilder();
            for (java.util.Map.Entry<String, Integer> e
                    : g.hostRoutes.entrySet()) {
                String domain = MultiSiteCore
                        .normalizeDomainBinding(e.getKey());
                int target = e.getValue() == null ? 0 : e.getValue();
                if (domain.isEmpty() || target <= 0 || target == port
                        || !safeNginxValue(domain)
                        || !domain.matches(
                                "\\*?\\.?[a-z0-9][a-z0-9.\\-]*")) {
                    r.error = "绑定的域名 " + e.getKey()
                            + " 没法安全写进 Nginx 配置，"
                            + "已取消 Nginx 启动（自研引擎不受影响）。";
                    return r;
                }
                vhosts.append("\n    # v6.6.1 domain binding -> site port ")
                        .append(target).append("\n    server {\n");
                if (g.localhostOnly) {
                    vhosts.append("        listen 127.0.0.1:")
                            .append(port).append(";\n");
                } else {
                    vhosts.append("        listen ").append(port)
                            .append(";\n        listen [::]:")
                            .append(port).append(";\n");
                }
                vhosts.append("        server_name ").append(domain)
                        .append(";\n        location / {\n"
                        + "            proxy_pass http://127.0.0.1:")
                        .append(target).append(";\n"
                        + "            proxy_set_header Host $host;\n"
                        + "            proxy_set_header X-Forwarded-Host"
                        + " $host;\n"
                        + "            proxy_set_header X-Real-IP"
                        + " $remote_addr;\n"
                        + "            proxy_set_header X-Forwarded-For"
                        + " $proxy_add_x_forwarded_for;\n"
                        + "            proxy_set_header X-Forwarded-Proto"
                        + " $scheme;\n"
                        + "            proxy_set_header X-Veyr-Host-Route"
                        + " 1;\n"
                        + "            proxy_read_timeout 120s;\n"
                        + "            proxy_send_timeout 120s;\n"
                        + "        }\n    }\n");
            }
            int lastBrace = out.lastIndexOf('}');
            if (lastBrace < 0) {
                r.error = "Nginx 配置结构不对，没法加域名分流，"
                        + "已取消 Nginx 启动。";
                return r;
            }
            out = out.substring(0, lastBrace) + vhosts
                    + out.substring(lastBrace);
        }
        r.config = out;
        return r;
    }

    /** Translate common engine config-check errors into plain Chinese. */
    public static String explainEngineError(String engine, String stderr) {
        String s = stderr == null ? "" : stderr;
        String low = s.toLowerCase(Locale.ROOT);
        String head;
        if (low.contains("address already in use")
                || low.contains("bind()") && low.contains("failed")) {
            head = "端口被占用了。换一个端口，或者先停掉正在运行的服务器再试。";
        } else if (low.contains("permission denied")) {
            head = "没有权限写配置或日志目录。重启 APP 再试；还不行就把下面原文发回来。";
        } else if (low.contains("unknown directive")
                || low.contains("invalid command")
                || low.contains("syntax error")) {
            head = label(engine) + " 不认识配置里的某一行（可能是你改的自定义配置写错了）。"
                    + "恢复默认配置再试。";
        } else if (low.contains("no such file")) {
            head = "配置里指向的文件或目录不存在（站点目录可能被删了）。重新选择站点再试。";
        } else {
            head = label(engine) + " 启动检查没通过，服务器没有启动，自研引擎不受影响。";
        }
        String tail = s.trim();
        if (tail.length() > 600) tail = tail.substring(tail.length() - 600);
        return tail.isEmpty() ? head : head + "\n\n原文：\n" + tail;
    }
}
