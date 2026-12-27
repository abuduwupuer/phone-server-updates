package com.phoneserver.app.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-Java helpers for DNSHE free-domain CNAME auto-sync (v3.3.0).
 *  API verified against DNSHE docs 2026-12-27: Bearer token,
 *  https://api005.dnshe.com/index.php?m=dns&api_route=/v1/... */
public final class FreeDomainCore {
    public static final String API_BASE =
            "https://api005.dnshe.com/index.php?m=dns&api_route=";
    private FreeDomainCore() { }

    /** Extract tunnel hostname from public URL; null if not usable. */
    public static String tunnelHost(String url) {
        if (url == null) return null;
        String h = DomainCore.normalizeDomain(url);
        String err = DomainCore.validateDomain(h);
        if (err != null && !h.endsWith(".trycloudflare.com")) return null;
        // bore gives host:port style public addresses - normalizeDomain
        // strips the port, but a CNAME cannot carry a port, so reject
        // URLs that had an explicit non-standard port.
        Matcher m = Pattern.compile("^[a-z]+://[^/:]+:(\\d+)")
                .matcher(url.trim().toLowerCase(Locale.ROOT));
        if (m.find()) {
            int port = Integer.parseInt(m.group(1));
            if (port != 80 && port != 443) return null;
        }
        return h;
    }

    public static String validateFreeDomain(String input) {
        String d = DomainCore.normalizeDomain(input);
        String err = DomainCore.validateDomain(d);
        if (err != null) return err.replace("你的域名", "免费域名");
        return null;
    }

    public static String validateApiToken(String token) {
        if (token == null || token.trim().isEmpty())
            return "API 钥匙不能为空。在 DNSHE 网站 API Keys 页面创建后复制粘贴进来。";
        String t = token.trim();
        if (t.length() < 8) return "API 钥匙太短，确认复制完整了。";
        if (t.contains(" ") || t.contains("\n"))
            return "API 钥匙里有空格或换行，请重新复制。";
        return null;
    }

    static String jsonStr(String json, String key) {
        if (json == null) return null;
        Matcher m = Pattern.compile("\"" + Pattern.quote(key)
                + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /** Find zone id whose zone_name/ascii_name equals domain. */
    public static String findZoneId(String zonesJson, String domain) {
        if (zonesJson == null) return null;
        String want = DomainCore.normalizeDomain(domain);
        // Split per-object on "id" occurrences and check name nearby.
        Matcher ids = Pattern.compile("\"id\"\\s*:\\s*\"(\\d{10})\"")
                .matcher(zonesJson);
        while (ids.find()) {
            int start = Math.max(0, ids.start() - 400);
            int end = Math.min(zonesJson.length(), ids.end() + 400);
            String around = zonesJson.substring(start, end);
            String name = jsonStr(around, "zone_name");
            if (name == null) name = jsonStr(around, "ascii_name");
            if (name != null && DomainCore.normalizeDomain(name).equals(want))
                return ids.group(1);
        }
        return null;
    }

    /** Find @ CNAME record id + current value; returns {id,value} or null. */
    public static String[] findAtCname(String recordsJson) {
        if (recordsJson == null) return null;
        Matcher objs = Pattern.compile("\\{[^{}]*\\}").matcher(recordsJson);
        while (objs.find()) {
            String o = objs.group();
            if (!"CNAME".equals(jsonStr(o, "type"))) continue;
            String name = jsonStr(o, "name");
            if (!"@".equals(name) && !"".equals(name)) continue;
            String id = jsonStr(o, "id");
            if (id != null) return new String[]{id,
                    jsonStr(o, "value") == null ? "" : jsonStr(o, "value")};
        }
        return null;
    }

    public static String recordBody(String host) {
        return "{\"name\":\"@\",\"type\":\"CNAME\",\"value\":\"" + host
                + "\",\"ttl\":60,\"line\":\"default\",\"enabled\":true}";
    }

    public static String plainApiError(int code, String body) {
        String ec = jsonStr(body, "code");
        if (code == 401 || code == 403)
            return "API 钥匙不对或没权限。去 DNSHE 网站确认钥匙有效，"
                    + "并勾选读取域名和修改解析的权限。";
        if (code == 404) return "没找到这个免费域名，确认域名填对了、"
                + "且在同一个 DNSHE 账号下。";
        if (code == 409 || "cname_conflict".equals(ec))
            return "域名下已有其他解析记录挡住了。去 DNSHE 网站删掉 @ 的"
                    + "旧记录后点立即同步。";
        if (code == 429) return "请求太频繁被限流，等几分钟再点立即同步。";
        if (code >= 500) return "DNSHE 服务器暂时出错，稍后点立即同步重试。";
        return "同步失败（状态码 " + code + "），稍后重试。";
    }
}
