package com.phoneserver.app.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-Java helpers for DNSHE free-domain CNAME auto-sync.
 *  Free subdomains use the domain_hub API (X-API-Key + X-API-Secret),
 *  NOT the DNS zones Bearer (adns_) API, which does not list them.
 *  Verified against DNSHE free-domain API docs 2026-12-27. */
public final class FreeDomainCore {
    public static final String API_BASE =
            "https://api005.dnshe.com/index.php?m=domain_hub";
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
        return validateCredential(token, "API Key");
    }
    public static String validateCredential(String token, String label) {
        if (token == null || token.trim().isEmpty())
            return label + " 不能为空。在 DNSHE 网站「免费域名管理 → API 管理」"
                    + "创建后，把 Key 和 Secret 两样都复制粘贴进来。";
        String t = token.trim();
        if (t.startsWith("adns_"))
            return "这把钥匙（adns_ 开头）是给自有域名用的，免费域名用不了。"
                    + "去 DNSHE「免费域名管理 → API 管理」重新创建，"
                    + "把 Key（cfsd_ 开头）和 Secret 两样填进来。";
        if (t.length() < 8) return label + " 太短，确认复制完整了。";
        if (t.contains(" ") || t.contains("\n"))
            return label + " 里有空格或换行，请重新复制。";
        return null;
    }

    static String jsonStr(String json, String key) {
        if (json == null) return null;
        Matcher m = Pattern.compile("\"" + Pattern.quote(key)
                + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    static String jsonNum(String json, String key) {
        if (json == null) return null;
        Matcher m = Pattern.compile("\"" + Pattern.quote(key)
                + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /** Find free subdomain id whose full_domain equals domain.
     *  domain_hub list: {"subdomains":[{"id":1,"full_domain":"x.de5.net"}]} */
    public static String findSubdomainId(String listJson, String domain) {
        if (listJson == null) return null;
        String want = DomainCore.normalizeDomain(domain);
        Matcher objs = Pattern.compile("\\{[^{}]*\\}").matcher(listJson);
        while (objs.find()) {
            String o = objs.group();
            String full = jsonStr(o, "full_domain");
            if (full == null) {
                String sub = jsonStr(o, "subdomain");
                String rd = jsonStr(o, "rootdomain");
                if (sub != null && rd != null) full = sub + "." + rd;
            }
            if (full != null && DomainCore.normalizeDomain(full).equals(want)) {
                String id = jsonNum(o, "id");
                if (id == null) id = jsonStr(o, "id");
                if (id != null) return id;
            }
        }
        return null;
    }

    /** Find apex record of given type; name may be "@", "" or full domain.
     *  Returns {id, content} or null. */
    public static String[] findApexRecord(String recordsJson, String domain,
                                          String type) {
        if (recordsJson == null) return null;
        String want = DomainCore.normalizeDomain(domain);
        Matcher objs = Pattern.compile("\\{[^{}]*\\}").matcher(recordsJson);
        while (objs.find()) {
            String o = objs.group();
            if (!type.equalsIgnoreCase(jsonStr(o, "type"))) continue;
            String name = jsonStr(o, "name");
            if (name == null) continue;
            String n = DomainCore.normalizeDomain(name);
            if (!"@".equals(name) && !"".equals(name) && !n.equals(want))
                continue;
            String id = jsonNum(o, "id");
            if (id == null) id = jsonStr(o, "id");
            if (id != null) {
                String content = jsonStr(o, "content");
                if (content == null) content = jsonStr(o, "value");
                return new String[]{id, content == null ? "" : content};
            }
        }
        return null;
    }

    public static String createBody(String subdomainId, String host) {
        return "{\"subdomain_id\":" + subdomainId
                + ",\"type\":\"CNAME\",\"name\":\"@\",\"content\":\""
                + host + "\",\"ttl\":60}";
    }
    public static String modifyBody(String recordId, String host) {
        return "{\"id\":" + recordId + ",\"type\":\"CNAME\""
                + ",\"content\":\"" + host + "\",\"ttl\":60}";
    }
    public static String deleteBody(String recordId) {
        return "{\"id\":" + recordId + "}";
    }

    public static String plainApiError(int code, String body) {
        if (code == 401 || code == 403)
            return "API 钥匙不对（Key 或 Secret）。去 DNSHE「免费域名管理 → API 管理」"
                    + "确认两样都填对了（不是 adns_ 开头那把）。";
        if (code == 404) return "没找到这个免费域名，确认域名填对了、"
                + "且在同一个 DNSHE 账号下。";
        if (code == 409)
            return "域名下已有其他解析记录挡住了。去 DNSHE 网站删掉 @ 的"
                    + "旧记录后点立即同步。";
        if (code == 429) return "请求太频繁被限流，等几分钟再点立即同步。";
        if (code >= 500) return "DNSHE 服务器暂时出错，稍后点立即同步重试。";
        String msg = jsonStr(body, "message");
        if (msg != null && msg.toLowerCase(Locale.ROOT).contains("delegat"))
            return "这个域名的解析已交给外部 DNS，DNSHE 里改不了。"
                    + "去 DNSHE 把 DNS 服务器改回默认再同步。";
        return "同步失败（状态码 " + code + "），稍后重试。";
    }

}
