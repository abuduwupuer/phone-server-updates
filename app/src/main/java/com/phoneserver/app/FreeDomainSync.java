package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.phoneserver.app.core.DomainCore;
import com.phoneserver.app.core.FreeDomainCore;
import com.phoneserver.app.core.TunnelCore;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Free-domain redirect auto-sync via Cloudflare (v3.4.3).
 *  Domain is hosted on Cloudflare; sync keeps a Single Redirect rule
 *  https://domain/* -> current tunnel origin + path (302, query kept),
 *  and a proxied apex record so the rule runs. Token Keystore-encrypted
 *  via SecureStore, never logged. Network on caller thread. */
public final class FreeDomainSync {
    private static final String PREFS = "phone_server";
    public static final String SECRET = "cloudflare_api_token";
    // legacy DNSHE keys, removed on delete for cleanliness
    public static final String SECRET2 = "dnshe_api_secret";
    public static final String LEGACY_SECRET = "dnshe_api_key";
    private static volatile String lastOrigin = "";
    private static volatile boolean running = false;

    private FreeDomainSync() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
    public static String domain(Context c) {
        return prefs(c).getString("freeDomain", "");
    }
    public static void setDomain(Context c, String d) {
        prefs(c).edit().putString("freeDomain",
                DomainCore.normalizeDomain(d)).apply();
        lastOrigin = "";
    }
    public static boolean configured(Context c) {
        return !domain(c).isEmpty() && SecureStore.has(c, SECRET);
    }
    public static String status(Context c) {
        return prefs(c).getString("freeDomainStatus", "还没同步过");
    }
    private static void setStatus(Context c, String s) {
        String time = new SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA)
                .format(new Date());
        prefs(c).edit().putString("freeDomainStatus",
                time + " " + s).apply();
    }

    /** Called when tunnel URL appears/changes. No-op if unconfigured. */
    public static void maybeSync(Context ctx, String tunnelUrl) {
        if (!configured(ctx)) return;
        // v3.4.10: never point the fixed domain at a warning-page
        // channel. Keep the last good Worker target untouched; the
        // tunnel chain retries no-screen channels on its own.
        if (TunnelCore.isWarningTunnelUrl(tunnelUrl)) {
            AppState.appendLog(ctx, "固定域名保持上次可用通道，"
                    + "不切换到有提示页的通道（" + tunnelUrl + "）");
            return;
        }
        String origin = FreeDomainCore.tunnelOrigin(tunnelUrl);
        if (origin == null || origin.contains(domain(ctx))
                || origin.equals(lastOrigin) || running) return;
        syncAsync(ctx, origin, null);
    }

    public interface Done { void onDone(boolean ok, String msg); }

    public static void syncAsync(Context ctx, String origin, Done done) {
        if (running) {
            if (done != null) done.onDone(false, "正在同步，稍等一下");
            return;
        }
        running = true;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            String msg; boolean ok;
            try {
                msg = syncNow(app, origin); ok = msg.startsWith("已同步");
            } catch (Throwable t) {
                msg = "同步失败：网络连不上 Cloudflare，检查网络后点立即同步。";
                ok = false;
            }
            running = false;
            setStatus(app, msg);
            AppState.appendLog(app, "免费域名同步：" + msg);
            if (done != null) done.onDone(ok, msg);
        }, "free-domain-sync").start();
    }

    static String syncNow(Context ctx, String origin) throws Exception {
        String domain = domain(ctx);
        String token = SecureStore.get(ctx, SECRET);
        String err = FreeDomainCore.validateFreeDomain(domain);
        if (err != null) return err;
        err = FreeDomainCore.validateCfToken(token);
        if (err != null) return err;
        if (origin == null) return "外网网址还没生成，先开启外网访问再同步。";
        if (TunnelCore.isWarningTunnelUrl(origin))
            return "当前通道有提示页，固定域名保持上次可用通道，"
                    + "等无提示页通道连上会自动同步。";

        Resp z = req("GET", "/zones?name="
                + URLEncoder.encode(domain, "UTF-8"), token, null);
        if (z.code >= 400) return FreeDomainCore.plainCfError(z.code, z.body);
        String[] zone = FreeDomainCore.findZone(z.body, domain);
        if (zone == null)
            return "Cloudflare 里没找到这个域名，确认域名已添加到 "
                    + "Cloudflare、Token 区域资源选了它。";
        String zoneId = zone[0];

        // Redirect rules only run on proxied traffic: ensure apex record.
        Resp recs = req("GET", "/zones/" + zoneId + "/dns_records?name="
                + URLEncoder.encode(domain, "UTF-8") + "&per_page=100",
                token, null);
        if (recs.code >= 400)
            return FreeDomainCore.plainCfError(recs.code, recs.body);
        String[] rec = FreeDomainCore.findCfApexRecord(recs.body, domain);
        if (rec == null) {
            Resp w = req("POST", "/zones/" + zoneId + "/dns_records",
                    token, FreeDomainCore.dummyRecordBody(domain));
            if (w.code >= 400)
                return FreeDomainCore.plainCfError(w.code, w.body);
        } else if (!"1".equals(rec[2])) {
            Resp w = req("PATCH", "/zones/" + zoneId + "/dns_records/"
                    + rec[0], token, "{\"proxied\":true}");
            if (w.code >= 400)
                return FreeDomainCore.plainCfError(w.code, w.body);
        }

        // v3.4.8: Worker reverse proxy first - address bar stays on the
        // free domain so login cookies survive tunnel changes.
        String acct = FreeDomainCore.findAccountId(z.body, domain);
        String workerErr = null;
        if (acct != null) {
            ensureWorkersSubdomain(acct, token, domain);
            Resp up = reqMultipart("/accounts/" + acct
                    + "/workers/scripts/" + FreeDomainCore.WORKER_NAME,
                    token, FreeDomainCore.workerMetadata(origin),
                    FreeDomainCore.workerScript());
            if (up.code >= 400) {
                workerErr = FreeDomainCore.plainWorkerError("上传 Worker 脚本", up.code, up.body);
            } else {
                Resp routes = req("GET", "/zones/" + zoneId
                        + "/workers/routes", token, null);
                if (routes.code >= 400) {
                    workerErr = FreeDomainCore.plainWorkerError("读取 Workers 路由", routes.code, routes.body);
                } else if (FreeDomainCore.findOurRouteId(
                        routes.body, domain) == null) {
                    Resp rw = req("POST", "/zones/" + zoneId
                            + "/workers/routes", token,
                            FreeDomainCore.routeBody(domain));
                    if (rw.code >= 400)
                        workerErr = FreeDomainCore.plainWorkerError("创建 Workers 路由", rw.code, rw.body);
                }
            }
            if (workerErr == null) {
                // Remove old redirect rule or it fires before the Worker.
                String epOld = "/zones/" + zoneId + "/rulesets/phases/"
                        + "http_request_dynamic_redirect/entrypoint";
                Resp curOld = req("GET", epOld, token, null);
                if (curOld.code < 400) {
                    String rsId = FreeDomainCore.rulesetId(curOld.body);
                    String ruleId = FreeDomainCore.findOurRuleId(curOld.body);
                    if (rsId != null && ruleId != null)
                        req("DELETE", "/zones/" + zoneId + "/rulesets/"
                                + rsId + "/rules/" + ruleId, token, null);
                }
                lastOrigin = origin;
                prefs(ctx).edit().putString("freeDomainLastGoodOrigin", origin).apply();
                String pending = "active".equals(zone[1]) ? ""
                        : "（域名还在等 DNS 生效）";
                return "已同步：" + domain + " 直接进商城，地址栏不变，"
                        + "登录状态不会丢" + pending;
            }
        } else {
            workerErr = "没读到 Cloudflare 帐户信息";
        }

        String ep = "/zones/" + zoneId
                + "/rulesets/phases/http_request_dynamic_redirect/entrypoint";
        Resp cur = req("GET", ep, token, null);
        Resp w;
        if (cur.code == 404) {
            w = req("PUT", ep, token,
                    FreeDomainCore.entrypointBody(domain, origin));
        } else if (cur.code >= 400) {
            return FreeDomainCore.plainCfError(cur.code, cur.body);
        } else {
            String rsId = FreeDomainCore.rulesetId(cur.body);
            String ruleId = FreeDomainCore.findOurRuleId(cur.body);
            if (rsId == null)
                return "同步失败：没读到 Cloudflare 跳转规则，稍后重试。";
            String body = FreeDomainCore.redirectRuleBody(domain, origin);
            w = ruleId != null
                    ? req("PATCH", "/zones/" + zoneId + "/rulesets/" + rsId
                            + "/rules/" + ruleId, token, body)
                    : req("POST", "/zones/" + zoneId + "/rulesets/" + rsId
                            + "/rules", token, body);
        }
        if (w.code >= 400)
            return FreeDomainCore.plainCfError(w.code, w.body);
        lastOrigin = origin;
        prefs(ctx).edit().putString("freeDomainLastGoodOrigin", origin).apply();
        String pending = "active".equals(zone[1]) ? ""
                : "（域名还在等 DNS 生效，生效后自动能打开）";
        return "已同步（跳转模式）：" + domain + " 打开会跳到 " + origin
                + "。" + workerErr + pending;
    }

    /** Best effort: a fresh account may have no workers.dev subdomain,
     *  which can block Worker deployment. Register one if missing;
     *  failures here are ignored, the upload result decides. */
    private static void ensureWorkersSubdomain(String acct, String token,
                                               String domain) {
        try {
            Resp cur = req("GET", "/accounts/" + acct
                    + "/workers/subdomain", token, null);
            if (cur.code < 400 && cur.body.contains("\"subdomain\""))
                return;
            if (cur.code == 404 || cur.code < 400)
                req("PUT", "/accounts/" + acct + "/workers/subdomain",
                        token, "{\"subdomain\":\""
                        + FreeDomainCore.workersSubdomainName(domain)
                        + "\"}");
        } catch (Exception ignored) { }
    }

    private static final class Resp { int code; String body; }

    private static Resp req(String method, String path, String token,
                            String json) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(
                FreeDomainCore.CF_API + path).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token.trim());
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) "
                + "PhoneServer/3.4.11");
        if (json != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = c.getOutputStream()) {
                os.write(json.getBytes(StandardCharsets.UTF_8));
            }
        }
        Resp r = new Resp();
        r.code = c.getResponseCode();
        InputStream in = r.code >= 400 ? c.getErrorStream()
                : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (in != null) {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null
                        && sb.length() < 400000) sb.append(line);
            }
        }
        c.disconnect();
        r.body = sb.toString();
        return r;
    }

    private static Resp reqMultipart(String path, String token,
            String metadata, String script) throws Exception {
        String boundary = "----PhoneServerBoundary7MA4YWxk";
        HttpURLConnection c = (HttpURLConnection) new URL(
                FreeDomainCore.CF_API + path).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(20000);
        c.setRequestMethod("PUT");
        c.setRequestProperty("Authorization", "Bearer " + token.trim());
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Content-Type",
                "multipart/form-data; boundary=" + boundary);
        c.setDoOutput(true);
        String body = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"metadata\"\r\n"
                + "Content-Type: application/json\r\n\r\n"
                + metadata + "\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"worker.js\";"
                + " filename=\"worker.js\"\r\n"
                + "Content-Type: application/javascript+module\r\n\r\n"
                + script + "\r\n"
                + "--" + boundary + "--\r\n";
        try (OutputStream os = c.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        Resp r = new Resp();
        r.code = c.getResponseCode();
        InputStream in = r.code >= 400 ? c.getErrorStream()
                : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (in != null) {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null
                        && sb.length() < 400000) sb.append(line);
            }
        }
        c.disconnect();
        r.body = sb.toString();
        return r;
    }
}
