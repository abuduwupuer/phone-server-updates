package com.phoneserver.app.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-Java helpers for free-domain auto-sync.
 *  v3.4.3: domain hosted on Cloudflare; sync updates a Single Redirect
 *  rule (http_request_dynamic_redirect phase) via Rulesets API so
 *  https://domain/* jumps to the current tunnel URL, path preserved.
 *  Verified against Cloudflare docs 2026-12-28: free plan includes
 *  10 Single Redirect rules; token needs Zone > Single Redirect > Edit
 *  (plus Zone Read to find the zone, DNS Edit to keep a proxied record,
 *  since redirect rules only run on proxied traffic).
 *  Older DNSHE domain_hub helpers kept for reference/tests. */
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


    // ---- Cloudflare Single Redirect sync (v3.4.3) ----
    public static final String CF_API = "https://api.cloudflare.com/client/v4";
    public static final String RULE_REF = "phoneserver_redirect";

    public static String validateCfToken(String token) {
        if (token == null || token.trim().isEmpty())
            return "还没填 Cloudflare API Token。在 Cloudflare 网站右上角"
                    + "头像 → 我的个人资料 → API 令牌 → 创建令牌，权限选"
                    + "帐户 Workers Scripts 编辑、区域 Workers Routes 编辑、"
                    + "区域 DNS 编辑、区域 区域 读取、区域 Single Redirect 编辑，"
                    + "区域资源选你的域名，创建后复制粘贴进来。";
        String t = token.trim();
        if (t.startsWith("cfsd_") || t.startsWith("adns_"))
            return "这是 DNSHE 的钥匙，Cloudflare 用不了。要填 Cloudflare "
                    + "网站「API 令牌」里创建的 Token。";
        if (t.length() < 20) return "Token 太短，确认复制完整了。";
        if (t.contains(" ") || t.contains("\n"))
            return "Token 里有空格或换行，请重新复制。";
        return null;
    }

    /** Origin (scheme://host[:port]) of tunnel URL, null if unusable. */
    public static String tunnelOrigin(String url) {
        if (url == null) return null;
        Matcher m = Pattern.compile("^(https?)://([^/:\\s]+)(:(\\d+))?")
                .matcher(url.trim().toLowerCase(Locale.ROOT));
        if (!m.find()) return null;
        String host = m.group(2);
        if (DomainCore.validateDomain(host) != null
                && !host.endsWith(".trycloudflare.com")) return null;
        return m.group(1) + "://" + host
                + (m.group(4) != null ? ":" + m.group(4) : "");
    }

    /** Zone id + status from GET /zones?name= response; null if absent. */
    public static String[] findZone(String json, String domain) {
        if (json == null) return null;
        String want = DomainCore.normalizeDomain(domain);
        // result array objects may nest; scan name occurrences
        Matcher m = Pattern.compile(
                "\"id\"\\s*:\\s*\"([0-9a-f]{32})\"[^}]*?\"name\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(json);
        while (m.find()) {
            if (DomainCore.normalizeDomain(m.group(2)).equals(want)) {
                String tail = json.substring(m.start(),
                        Math.min(json.length(), m.start() + 2000));
                String status = jsonStr(tail, "status");
                return new String[]{m.group(1),
                        status == null ? "" : status};
            }
        }
        return null;
    }

    /** Apex A/AAAA/CNAME record from CF dns_records list.
     *  Returns {id, type, proxied} or null. */
    public static String[] findCfApexRecord(String json, String domain) {
        if (json == null) return null;
        String want = DomainCore.normalizeDomain(domain);
        Matcher objs = Pattern.compile(
                "\"id\"\\s*:\\s*\"([0-9a-f]{32})\"").matcher(json);
        while (objs.find()) {
            String seg = json.substring(objs.start(),
                    Math.min(json.length(), objs.start() + 1200));
            String name = jsonStr(seg, "name");
            String type = jsonStr(seg, "type");
            if (name == null || type == null) continue;
            if (!DomainCore.normalizeDomain(name).equals(want)) continue;
            if (!type.equals("A") && !type.equals("AAAA")
                    && !type.equals("CNAME")) continue;
            boolean proxied = seg.contains("\"proxied\":true")
                    || seg.contains("\"proxied\": true");
            return new String[]{objs.group(1), type,
                    proxied ? "1" : "0"};
        }
        return null;
    }

    /** Ruleset id from entrypoint GET response (result.id). */
    public static String rulesetId(String json) {
        if (json == null) return null;
        int i = json.indexOf("\"result\"");
        String seg = i >= 0 ? json.substring(i) : json;
        return jsonStr(seg, "id");
    }

    /** Our rule id (matched by ref) from entrypoint response, or null. */
    public static String findOurRuleId(String json) {
        if (json == null) return null;
        int i = json.indexOf("\"" + RULE_REF + "\"");
        if (i < 0) return null;
        String before = json.substring(Math.max(0, i - 600), i);
        Matcher m = Pattern.compile(
                "\"id\"\\s*:\\s*\"([0-9a-f]{32})\"").matcher(before);
        String id = null;
        while (m.find()) id = m.group(1);
        if (id != null) return id;
        String after = json.substring(i,
                Math.min(json.length(), i + 600));
        return jsonStr(after, "id");
    }

    public static String redirectRuleBody(String domain, String origin) {
        String d = DomainCore.normalizeDomain(domain);
        return "{\"ref\":\"" + RULE_REF + "\","
                + "\"description\":\"PhoneServer free domain redirect\","
                + "\"expression\":\"(http.host eq \\\"" + d + "\\\")\","
                + "\"action\":\"redirect\","
                + "\"action_parameters\":{\"from_value\":{"
                + "\"target_url\":{\"expression\":\"concat(\\\""
                + origin + "\\\", http.request.uri.path)\"},"
                + "\"status_code\":302,\"preserve_query_string\":true}}}";
    }

    public static String entrypointBody(String domain, String origin) {
        return "{\"rules\":[" + redirectRuleBody(domain, origin) + "]}";
    }

    public static String dummyRecordBody(String domain) {
        return "{\"type\":\"A\",\"name\":\""
                + DomainCore.normalizeDomain(domain)
                + "\",\"content\":\"192.0.2.1\",\"ttl\":1,"
                + "\"proxied\":true}";
    }

    public static String plainCfError(int code, String body) {
        if (code == 401 || code == 403)
            return "Cloudflare Token 不对或权限不够。确认 Token 权限有"
                    + "帐户 Workers Scripts 编辑、区域 Workers Routes 编辑、"
                    + "DNS 编辑、区域 读取，区域资源选的是这个域名。";
        if (code == 404)
            return "没找到这个域名，确认域名已添加到 Cloudflare、"
                    + "且 Token 选的区域资源包含它。";
        if (code == 429) return "请求太频繁被限流，等几分钟再点立即同步。";
        if (code >= 500) return "Cloudflare 服务器暂时出错，稍后重试。";
        return "同步失败（状态码 " + code + "），稍后重试。";
    }

    // ---- Cloudflare Worker reverse proxy (v3.4.8) ----
    // Address bar stays on the free domain, so login cookies bind to it
    // and survive tunnel URL changes. Worker forwards to TARGET binding.
    public static final String WORKER_NAME = "phoneserver-proxy";

    /** Account id from zones response (result[0].account.id), or null. */
    public static String findAccountId(String json, String domain) {
        String[] zone = findZone(json, domain);
        if (zone == null) return null;
        int i = json.indexOf("\"account\"");
        if (i < 0) return null;
        String seg = json.substring(i, Math.min(json.length(), i + 400));
        String id = jsonStr(seg, "id");
        return id != null && id.matches("[0-9a-f]{32}") ? id : null;
    }

    public static String workerMetadata(String origin) {
        return workerMetadata(origin, "");
    }

    /**
     * Worker bindings: TARGET origin + (v3.7.0) VISITOR_SECRET,
     * the per-install secret the Worker uses to sign the real
     * visitor IP (see VisitorCore). The secret lives only in
     * the app's Keystore and this Worker binding on the user's
     * own Cloudflare account; it is never logged.
     */
    public static String workerMetadata(String origin,
                                        String visitorSecret) {
        String secret = visitorSecret == null ? ""
                : visitorSecret.trim();
        String bindings = "{\"type\":\"plain_text\","
                + "\"name\":\"TARGET\",\"text\":\"" + origin + "\"}";
        if (secret.matches("[0-9a-fA-F]{32,128}")) {
            bindings += ",{\"type\":\"plain_text\","
                    + "\"name\":\"VISITOR_SECRET\",\"text\":\""
                    + secret + "\"}";
        }
        return "{\"main_module\":\"worker.js\","
                + "\"compatibility_date\":\"2024-11-01\","
                + "\"bindings\":[" + bindings + "]}";
    }

    public static String workerScript() {
        return "export default {\n"
            + "async fetch(req, env) {\n"
            + "const pub = new URL(req.url);\n"
            + "const origin = new URL(env.TARGET);\n"
            + "const url = new URL(req.url);\n"
            + "url.protocol = origin.protocol;\n"
            + "url.host = origin.host;\n"
            + "const headers = new Headers(req.headers);\n"
            // v3.7.0 visitor trust: strip every client-claimed
            // forwarded/visitor header first (a visitor must not
            // be able to write their own X-Forwarded-For), then
            // inject the real IP from Cloudflare plus an HMAC
            // signature only this Worker and the app can produce.
            // Direct-tunnel requests carry no valid signature, so
            // the app ignores their claimed IP.
            + "for (const h of ['x-forwarded-for','x-real-ip',"
            + "'x-phoneserver-visitor','x-phoneserver-visitor-sig'])"
            + " headers.delete(h);\n"
            + "headers.set('X-Forwarded-Host', pub.host);\n"
            + "headers.set('X-Forwarded-Proto', 'https');\n"
            + "const visitorIp = req.headers.get('cf-connecting-ip') || '';\n"
            + "headers.delete('cf-connecting-ip');\n"
            + "if (visitorIp && env.VISITOR_SECRET) {\n"
            + "headers.set('X-Forwarded-For', visitorIp);\n"
            + "headers.set('X-PhoneServer-Visitor', visitorIp);\n"
            + "const key = await crypto.subtle.importKey('raw',"
            + " new TextEncoder().encode(env.VISITOR_SECRET),"
            + " {name:'HMAC', hash:'SHA-256'}, false, ['sign']);\n"
            + "const sig = await crypto.subtle.sign('HMAC', key,"
            + " new TextEncoder().encode(visitorIp));\n"
            + "headers.set('X-PhoneServer-Visitor-Sig',"
            + " [...new Uint8Array(sig)]"
            + ".map(b => b.toString(16).padStart(2,'0')).join(''));\n"
            + "}\n"
            // Double insurance: Pinggy's official screening bypass
            // header (pinggy.io/docs/http_tunnels/screening). The app
            // no longer points the Worker at Pinggy when a fixed
            // domain is set, but a legacy TARGET must still not show
            // the Enter-site page through the user's own domain.
            + "if (origin.host.includes('pinggy'))"
            + " headers.set('X-Pinggy-No-Screen', '1');\n"
            + "let resp;\n"
            + "try {\n"
            + "resp = await fetch(url.toString(), {method: req.method,"
            + " headers, body: (req.method==='GET'||req.method==='HEAD')"
            + " ? undefined : req.body, redirect: 'manual',"
            + " duplex: 'half'});\n"
            + "} catch (e) {\n"
            + "return new Response('网站暂时连不上，请稍后再试。',"
            + " {status: 502, headers: {'content-type':"
            + " 'text/plain; charset=utf-8'}});\n"
            + "}\n"
            + "const out = new Headers(resp.headers);\n"
            + "const fixUrl = s => s"
            + ".replace(/https?:\\/\\/(?:127\\.0\\.0\\.1|localhost|0\\.0\\.0)(?::\\d+)?/gi, pub.origin)"
            + ".replace(/\\/\\/(?:127\\.0\\.0\\.1|localhost|0\\.0\\.0)(?::\\d+)?/gi, '//' + pub.host);\n"
            + "const loc = out.get('location');\n"
            + "if (loc) {\n"
            + "if (loc.startsWith(origin.origin))"
            + " out.set('location', pub.origin + loc.slice(origin.origin.length));\n"
            + "else if (loc.startsWith('//' + origin.host))"
            + " out.set('location', '//' + pub.host + loc.slice(origin.host.length + 2));\n"
            + "else out.set('location', fixUrl(loc));\n"
            + "}\n"
            + "const cookies = resp.headers.getSetCookie"
            + " ? resp.headers.getSetCookie() : [];\n"
            + "if (cookies.length) {\n"
            + "out.delete('set-cookie');\n"
            + "for (const c of cookies) {\n"
            + "let v = c.replace(/;\\s*Domain=[^;]*/i, '');\n"
            + "if (!/;\\s*Path=/i.test(v)) v += '; Path=/';\n"
            + "out.append('set-cookie', v);\n"
            + "}\n"
            + "}\n"
            + "const ct = out.get('content-type') || '';\n"
            + "if (/(text\\/html|text\\/css|javascript|application\\/json|text\\/plain)/.test(ct) && resp.body) {\n"
            + "let text = await resp.text();\n"
            + "text = text.split(origin.origin).join(pub.origin);\n"
            + "text = text.split('//' + origin.host).join('//' + pub.host);\n"
            + "text = fixUrl(text);\n"
            + "out.delete('content-length');\n"
            + "return new Response(text, {status: resp.status,"
            + " statusText: resp.statusText, headers: out});\n"
            + "}\n"
            + "return new Response(resp.body, {status: resp.status,"
            + " statusText: resp.statusText, headers: out});\n"
            + "}\n"
            + "};\n";
    }

    public static String routePattern(String domain) {
        return DomainCore.normalizeDomain(domain) + "/*";
    }

    public static String routeBody(String domain) {
        return "{\"pattern\":\"" + routePattern(domain)
                + "\",\"script\":\"" + WORKER_NAME + "\"}";
    }

    /** Existing route id for our pattern+script, or null. */
    public static String findOurRouteId(String json, String domain) {
        if (json == null) return null;
        String pat = routePattern(domain);
        Matcher m = Pattern.compile(
                "\"id\"\\s*:\\s*\"([0-9a-f]{32})\"").matcher(json);
        while (m.find()) {
            String seg = json.substring(m.start(),
                    Math.min(json.length(), m.start() + 500));
            if (pat.equals(jsonStr(seg, "pattern"))
                    && WORKER_NAME.equals(jsonStr(seg, "script")))
                return m.group(1);
        }
        return null;
    }

    public static String plainWorkerError(int code) {
        return plainWorkerError("部署 Worker", code, null);
    }

    /** Stage + Cloudflare error code/message, so a 403 is diagnosable.
     *  Note: "workers编辑器/Individual Workers Editor" only edits one
     *  existing Worker and cannot create ours; the group that can is
     *  account-level "Workers Scripts" Edit. */
    public static String plainWorkerError(String stage, int code,
                                          String body) {
        String detail = cfErrorDetail(body);
        String suffix = "（" + stage + "失败，状态码 " + code
                + (detail.isEmpty() ? "" : "，" + detail) + "）";
        if (code == 401 || code == 403)
            return "Token 缺 Worker 权限：去 Cloudflare 编辑这个 Token，"
                    + "帐户策略搜 Workers Scripts 勾编辑（不是 workers编辑器，"
                    + "那个只能改已有 Worker、建不了新的），区域策略搜 "
                    + "Workers Routes 勾编辑，保存后回 APP 点立即同步。"
                    + suffix;
        return plainCfError(code, body) + suffix;
    }

    /** First CF error code+message from an API error body, or "". */
    public static String cfErrorDetail(String body) {
        if (body == null) return "";
        int i = body.indexOf("\"errors\"");
        String seg = i >= 0 ? body.substring(i,
                Math.min(body.length(), i + 600)) : body;
        Matcher m = Pattern.compile("\"code\"\\s*:\\s*(\\d+)")
                .matcher(seg);
        String msg = jsonStr(seg, "message");
        StringBuilder sb = new StringBuilder();
        if (m.find()) sb.append("错误码 ").append(m.group(1));
        if (msg != null && !msg.isEmpty()) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(msg.length() > 120 ? msg.substring(0, 120) : msg);
        }
        return sb.toString();
    }

    /** workers.dev subdomain name to auto-register if account has none. */
    public static String workersSubdomainName(String domain) {
        String d = DomainCore.normalizeDomain(domain);
        int h = Math.abs(d.hashCode());
        return "phoneserver-" + Integer.toString(h, 36);
    }

    // ---- v3.5.0 latest-target sync queue + reconcile ----
    // The old maybeSync dropped a new tunnel origin whenever a
    // sync was already running ("running" -> return), so the
    // fixed domain could keep pointing at the previous, dead
    // tunnel until some later event happened to re-trigger it.
    // This queue always remembers the LATEST desired origin:
    // when the in-flight sync finishes, a newer desired origin
    // is synced next; failures retry with capped backoff; a
    // newer origin supersedes the backoff immediately.

    public static final class SyncQueue {
        private String desired;
        private String inFlight;
        private String lastGood;
        /** Desired origin confirmed synced+reconciled. A forced
            re-sync of the last-good origin that fails clears
            this, so the retry still happens. */
        private boolean desiredConfirmed;
        private int failures;
        private long nextRetryAtMs;

        /** Backoff after n consecutive failures: 15s..15min cap. */
        public static long backoffMs(int failures) {
            if (failures <= 0) return 0;
            long ms = 15_000L << Math.min(failures - 1, 6);
            return Math.min(ms, 15L * 60_000L);
        }

        /**
         * Offer a (possibly new) desired origin. Returns the
         * origin to start syncing now, or null when it is
         * already synced / queued behind the in-flight sync /
         * waiting out a backoff (the caller arms a timer for
         * {@link #nextRetryAtMs()}).
         */
        public synchronized String offer(String origin, long nowMs) {
            return offer(origin, nowMs, false);
        }

        /**
         * @param force manual "sync now": sync even when the
         *        origin equals the last good one (reconcile),
         *        and ignore the failure backoff.
         */
        public synchronized String offer(String origin, long nowMs,
                                         boolean force) {
            if (origin == null || origin.isEmpty()) return null;
            if (!origin.equals(desired) || force) {
                desiredConfirmed = false;
            }
            desired = origin;
            if (inFlight != null) return null; // latest wins, queued
            if (!force && origin.equals(lastGood)
                    && desiredConfirmed) return null;
            if (!force && nowMs < nextRetryAtMs
                    && origin.equals(lastAttempted)) return null;
            inFlight = origin;
            lastAttempted = origin;
            return origin;
        }

        private String lastAttempted;

        /**
         * The in-flight sync finished. Returns the next origin
         * to sync immediately (a newer desired origin, or a
         * forced re-sync), or null. On failure the caller arms
         * a retry timer for {@link #nextRetryAtMs()}; a newer
         * desired origin is NOT held back by the backoff.
         */
        public synchronized String complete(String origin, boolean ok,
                                            long nowMs) {
            if (origin != null && origin.equals(inFlight)) {
                inFlight = null;
            }
            if (ok) {
                lastGood = origin;
                failures = 0;
                nextRetryAtMs = 0;
                if (origin != null && origin.equals(desired)) {
                    desiredConfirmed = true;
                }
            } else {
                failures++;
                nextRetryAtMs = nowMs + backoffMs(failures);
                if (origin != null && origin.equals(desired)) {
                    desiredConfirmed = false;
                }
            }
            if (desired != null && !desiredConfirmed
                    && (ok || !desired.equals(origin))) {
                inFlight = desired;
                lastAttempted = desired;
                return desired;
            }
            return null;
        }

        /**
         * Retry timer fired: returns the origin to sync when a
         * failed desired origin is due, else null.
         */
        public synchronized String retryDue(long nowMs) {
            if (inFlight != null || desired == null) return null;
            if (desiredConfirmed) return null;
            if (nowMs < nextRetryAtMs) return null;
            inFlight = desired;
            lastAttempted = desired;
            return desired;
        }

        /** Forget everything (domain changed / config cleared). */
        public synchronized void reset() {
            desired = null;
            inFlight = null;
            lastGood = null;
            desiredConfirmed = false;
            lastAttempted = null;
            failures = 0;
            nextRetryAtMs = 0;
        }

        public synchronized String desired() { return desired; }
        public synchronized String inFlight() { return inFlight; }
        public synchronized String lastGood() { return lastGood; }
        public synchronized int failures() { return failures; }
        public synchronized long nextRetryAtMs() { return nextRetryAtMs; }
        public synchronized boolean busy() { return inFlight != null; }
        /** Desired origin not yet confirmed synced. */
        public synchronized boolean pending() {
            return desired != null && !desiredConfirmed;
        }
    }

    /**
     * TARGET binding read back from the Worker script settings
     * response, or null when absent/unparseable.
     */
    public static String workerTargetFromSettings(String json) {
        if (json == null) return null;
        int i = json.indexOf("\"TARGET\"");
        if (i < 0) return null;
        String seg = json.substring(i,
                Math.min(json.length(), i + 400));
        return jsonStr(seg, "text");
    }

    /**
     * True when the redirect entrypoint read-back contains our
     * rule pointing at {@code origin}. The rule body embeds the
     * origin in a concat expression; JSON escaping of slashes
     * is normalised before comparing.
     */
    public static boolean redirectPointsAt(String entrypointJson,
                                           String origin) {
        if (entrypointJson == null || origin == null) return false;
        if (!entrypointJson.contains(RULE_REF)) return false;
        String flat = entrypointJson.replace("\\/", "/")
                .replace("\\\"", "\"");
        return flat.contains("concat(\"" + origin + "\"");
    }
}
