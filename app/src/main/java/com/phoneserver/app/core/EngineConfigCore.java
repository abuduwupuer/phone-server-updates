package com.phoneserver.app.core;

import java.util.List;
import java.util.Locale;

/**
 * Renders nginx/lighttpd/apache configs from the bundled templates
 * (assets/engines/*.tpl) and translates engine -t errors to Chinese.
 * Pure Java/testable; process handling lives in V2Manager.
 */
public final class EngineConfigCore {

    public static final String BUILTIN = "builtin";
    public static final String NGINX = "nginx";
    public static final String LIGHTTPD = "lighttpd";
    public static final String APACHE = "apache";

    private EngineConfigCore() { }

    public static String sanitizeEngine(String e) {
        if (e == null) return BUILTIN;
        String v = e.trim().toLowerCase(Locale.ROOT);
        return (v.equals(NGINX) || v.equals(LIGHTTPD) || v.equals(APACHE))
                ? v : BUILTIN;
    }

    public static String label(String engine) {
        switch (sanitizeEngine(engine)) {
            case NGINX: return "Nginx 1.30.9";
            case LIGHTTPD: return "Lighttpd 1.4.85";
            case APACHE: return "Apache 2.4.72";
            default: return "自研引擎（默认）";
        }
    }

    public static String binaryName(String engine) {
        switch (sanitizeEngine(engine)) {
            case NGINX: return "libnginx.so";
            case LIGHTTPD: return "liblighttpd.so";
            case APACHE: return "libhttpd.so";
            default: return null;
        }
    }

    /**
     * Replace template tokens. phpPorts are the resident FastCGI pool
     * ports; the template's single {{PHP_FCGI_PORT}} is expanded per
     * engine: nginx upstream lines / lighttpd host entries / apache
     * BalancerMembers when the template carries the marker comment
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
                    case LIGHTTPD:
                        sb.append("    (\"host\" => \"127.0.0.1\", \"port\" => ")
                                .append(p).append("),\n");
                        break;
                    case APACHE:
                        sb.append("    BalancerMember fcgi://127.0.0.1:")
                                .append(p).append("\n");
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
