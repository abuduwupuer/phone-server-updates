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
    // v3.5.0: latest-target queue. A new tunnel origin offered
    // while a sync is running is remembered and synced next,
    // never dropped; failures retry with capped backoff.
    private static final FreeDomainCore.SyncQueue QUEUE =
            new FreeDomainCore.SyncQueue();
    private static final java.util.concurrent.ScheduledExecutorService
            EXEC = java.util.concurrent.Executors
            .newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "free-domain-sync");
                t.setDaemon(true);
                return t;
            });
    private static final java.util.List<Done> CALLBACKS =
            new java.util.ArrayList<>();
    private static volatile java.util.concurrent.ScheduledFuture<?>
            retryWake;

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
        QUEUE.reset();
    }
    /**
     * v3.7.0 per-install Worker visitor secret: generated once,
     * Keystore-encrypted, deployed as a Worker binding on sync
     * and handed to the HTTP engine to verify the signed
     * real-visitor marker. "" only if generation/storage fails
     * (then no marker is trusted - safe default).
     */
    public static String visitorSecret(Context ctx) {
        String existing = SecureStore.get(ctx,
                SecureStore.WORKER_VISITOR_SECRET);
        if (existing != null && existing.length() >= 32) {
            return existing;
        }
        byte[] raw = new byte[32];
        new java.security.SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        String secret = sb.toString();
        return SecureStore.put(ctx,
                SecureStore.WORKER_VISITOR_SECRET, secret)
                ? secret : "";
    }

    public static boolean configured(Context c) {
        return !domain(c).isEmpty() && SecureStore.has(c, SECRET);
    }
    /** v6.6.2: true only if last sync succeeded for current origin. */
    public static boolean syncedForCurrent(Context c, String tunnelUrl) {
        return configured(c) && DomainCore.fixedDomainUsable(
                prefs(c).getBoolean("freeDomainSyncOk", false),
                prefs(c).getString("freeDomainSyncOrigin", ""),
                tunnelUrl);
    }
    private static void recordOutcome(Context c, boolean ok,
            String origin) {
        prefs(c).edit().putBoolean("freeDomainSyncOk", ok)
                .putString("freeDomainSyncOrigin",
                        ok && origin != null ? origin : "")
                .apply();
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
            recordOutcome(ctx, false, null);
            AppState.appendLog(ctx, "固定域名保持上次可用通道，"
                    + "不切换到有提示页的通道（" + tunnelUrl + "）");
            return;
        }
        String origin = FreeDomainCore.tunnelOrigin(tunnelUrl);
        if (origin == null || origin.contains(domain(ctx))) return;
        // v3.5.0: latest target wins. If a sync is already
        // running this origin is queued and synced right after,
        // instead of being dropped (the old race left the domain
        // pointing at the previous dead tunnel).
        String start = QUEUE.offer(origin, System.currentTimeMillis());
        if (start != null) {
            startSync(ctx.getApplicationContext(), start);
        } else if (QUEUE.pending()) {
            scheduleRetry(ctx.getApplicationContext());
        }
    }

    public interface Done { void onDone(boolean ok, String msg); }

    /** Manual "sync now": forces a sync + reconcile even when the
        origin is unchanged, and ignores the failure backoff. */
    public static void syncAsync(Context ctx, String origin, Done done) {
        Context app = ctx.getApplicationContext();
        if (done != null) {
            synchronized (CALLBACKS) { CALLBACKS.add(done); }
        }
        String start = QUEUE.offer(origin,
                System.currentTimeMillis(), true);
        if (start != null) {
            startSync(app, start);
        } else if (!QUEUE.busy() && !QUEUE.pending()) {
            // Already synced and reconciled for this origin.
            fireCallbacks(true, status(app));
        }
        // else: queued behind the in-flight sync; callbacks fire
        // when the queue settles on the latest origin.
    }

    private static void startSync(Context app, String origin) {
        try {
            EXEC.execute(() -> runSync(app, origin));
        } catch (Throwable ignored) { }
    }

    private static void runSync(Context app, String origin) {
        Outcome outcome;
        try {
            outcome = syncNow(app, origin);
        } catch (Throwable t) {
            outcome = new Outcome(false,
                    "同步失败：网络连不上 Cloudflare，"
                    + "稍后会自动重试，也可以点立即同步。", true);
        }
        String next = QUEUE.complete(origin, outcome.ok,
                System.currentTimeMillis());
        String msg = outcome.msg;
        if (!outcome.ok && outcome.retryable && next == null) {
            long waitMin = Math.max(1,
                    (QUEUE.nextRetryAtMs()
                            - System.currentTimeMillis()) / 60000);
            msg = msg + "（第 " + QUEUE.failures()
                    + " 次没成功，约 " + waitMin
                    + " 分钟后自动重试）";
        }
        recordOutcome(app, outcome.ok, origin);
        setStatus(app, msg);
        AppState.appendLog(app, "免费域名同步：" + msg);
        if (next != null) {
            // A newer tunnel origin arrived mid-sync: sync it now.
            AppState.appendLog(app, "免费域名同步：通道已更新为 "
                    + next + "，接着同步最新通道");
            startSync(app, next);
            return;
        }
        if (!outcome.ok && outcome.retryable && QUEUE.pending()) {
            scheduleRetry(app);
        }
        fireCallbacks(outcome.ok, msg);
    }

    private static void scheduleRetry(Context app) {
        long delay = QUEUE.nextRetryAtMs()
                - System.currentTimeMillis();
        synchronized (QUEUE) {
            if (retryWake != null) retryWake.cancel(false);
            retryWake = EXEC.schedule(() -> {
                String due = QUEUE.retryDue(
                        System.currentTimeMillis());
                if (due != null) {
                    if (configured(app)) {
                        startSync(app, due);
                    } else {
                        QUEUE.reset();
                    }
                } else if (QUEUE.pending()) {
                    scheduleRetry(app);
                }
            }, Math.max(1_000L, delay),
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    private static void fireCallbacks(boolean ok, String msg) {
        java.util.List<Done> copy;
        synchronized (CALLBACKS) {
            if (CALLBACKS.isEmpty()) return;
            copy = new java.util.ArrayList<>(CALLBACKS);
            CALLBACKS.clear();
        }
        for (Done d : copy) {
            try { d.onDone(ok, msg); } catch (Throwable ignored) { }
        }
    }

    private static final class Outcome {
        final boolean ok;
        final String msg;
        final boolean retryable;
        Outcome(boolean ok, String msg, boolean retryable) {
            this.ok = ok;
            this.msg = msg;
            this.retryable = retryable;
        }
        static Outcome fail(String msg) {
            return new Outcome(false, msg, true);
        }
        static Outcome fatal(String msg) {
            return new Outcome(false, msg, false);
        }
        static Outcome ok(String msg) {
            return new Outcome(true, msg, false);
        }
    }

    static Outcome syncNow(Context ctx, String origin) throws Exception {
        String domain = domain(ctx);
        String token = SecureStore.get(ctx, SECRET);
        String err = FreeDomainCore.validateFreeDomain(domain);
        if (err != null) return Outcome.fatal(err);
        err = FreeDomainCore.validateCfToken(token);
        if (err != null) return Outcome.fatal(err);
        if (origin == null) return Outcome.fatal("外网网址还没生成，先开启外网访问再同步。");
        if (TunnelCore.isWarningTunnelUrl(origin))
            return Outcome.fatal("当前通道有提示页，固定域名保持上次可用通道，"
                    + "等无提示页通道连上会自动同步。");

        Resp z = req("GET", "/zones?name="
                + URLEncoder.encode(domain, "UTF-8"), token, null);
        if (z.code >= 400) return Outcome.fail(FreeDomainCore.plainCfError(z.code, z.body));
        String[] zone = FreeDomainCore.findZone(z.body, domain);
        if (zone == null)
            return Outcome.fail("Cloudflare 里没找到这个域名，确认域名已添加到 "
                    + "Cloudflare、Token 区域资源选了它。");
        String zoneId = zone[0];

        // Redirect rules only run on proxied traffic: ensure apex record.
        Resp recs = req("GET", "/zones/" + zoneId + "/dns_records?name="
                + URLEncoder.encode(domain, "UTF-8") + "&per_page=100",
                token, null);
        if (recs.code >= 400)
            return Outcome.fail(FreeDomainCore.plainCfError(recs.code, recs.body));
        String[] rec = FreeDomainCore.findCfApexRecord(recs.body, domain);
        if (rec == null) {
            Resp w = req("POST", "/zones/" + zoneId + "/dns_records",
                    token, FreeDomainCore.dummyRecordBody(domain));
            if (w.code >= 400)
                return Outcome.fail(FreeDomainCore.plainCfError(w.code, w.body));
        } else if (!"1".equals(rec[2])) {
            Resp w = req("PATCH", "/zones/" + zoneId + "/dns_records/"
                    + rec[0], token, "{\"proxied\":true}");
            if (w.code >= 400)
                return Outcome.fail(FreeDomainCore.plainCfError(w.code, w.body));
        }

        // v3.4.8: Worker reverse proxy first - address bar stays on the
        // free domain so login cookies survive tunnel changes.
        String acct = FreeDomainCore.findAccountId(z.body, domain);
        String workerErr = null;
        if (acct != null) {
            ensureWorkersSubdomain(acct, token, domain);
            Resp up = reqMultipart("/accounts/" + acct
                    + "/workers/scripts/" + FreeDomainCore.WORKER_NAME,
                    token, FreeDomainCore.workerMetadata(origin,
                            visitorSecret(ctx)),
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
                // v3.5.0 reconcile: read the Worker TARGET back
                // and probe the fixed domain end-to-end before
                // calling this synced. A write that Cloudflare
                // accepted but that does not reach this phone is
                // a failure the queue retries, not a success.
                String mismatch = reconcileWorker(acct, token,
                        domain, origin, "active".equals(zone[1]));
                if (mismatch != null) return Outcome.fail(mismatch);
                prefs(ctx).edit().putString("freeDomainLastGoodOrigin", origin).apply();
                String pending = "active".equals(zone[1]) ? ""
                        : "（域名还在等 DNS 生效）";
                return Outcome.ok("已同步：" + domain
                        + " 直接进商城，地址栏不变，"
                        + "登录状态不会丢" + pending);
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
            return Outcome.fail(FreeDomainCore.plainCfError(cur.code, cur.body));
        } else {
            String rsId = FreeDomainCore.rulesetId(cur.body);
            String ruleId = FreeDomainCore.findOurRuleId(cur.body);
            if (rsId == null)
                return Outcome.fail("同步失败：没读到 Cloudflare 跳转规则，稍后重试。");
            String body = FreeDomainCore.redirectRuleBody(domain, origin);
            w = ruleId != null
                    ? req("PATCH", "/zones/" + zoneId + "/rulesets/" + rsId
                            + "/rules/" + ruleId, token, body)
                    : req("POST", "/zones/" + zoneId + "/rulesets/" + rsId
                            + "/rules", token, body);
        }
        if (w.code >= 400)
            return Outcome.fail(FreeDomainCore.plainCfError(w.code, w.body));
        // v3.5.0 reconcile read-back for redirect mode too.
        String mismatch = reconcileRedirect(zoneId, token, domain,
                origin, "active".equals(zone[1]));
        if (mismatch != null) return Outcome.fail(mismatch);
        prefs(ctx).edit().putString("freeDomainLastGoodOrigin", origin).apply();
        String pending = "active".equals(zone[1]) ? ""
                : "（域名还在等 DNS 生效，生效后自动能打开）";
        return Outcome.ok("已同步（跳转模式）：" + domain
                + " 打开会跳到 " + origin
                + "。" + workerErr + pending);
    }

    /**
     * Read-back reconcile for Worker mode. Returns null when the
     * synced state is confirmed, else a human failure the queue
     * retries with backoff. Two checks: the Worker TARGET
     * binding read back from Cloudflare must equal the origin
     * (when the settings endpoint answers), and - once the zone
     * is active - the fixed domain's probe path must return this
     * app's identity marker end-to-end.
     */
    private static String reconcileWorker(String acct, String token,
                                          String domain, String origin,
                                          boolean zoneActive) {
        try {
            Resp settings = req("GET", "/accounts/" + acct
                    + "/workers/scripts/" + FreeDomainCore.WORKER_NAME
                    + "/settings", token, null);
            if (settings.code < 400) {
                String target = FreeDomainCore
                        .workerTargetFromSettings(settings.body);
                if (target != null && !target.equals(origin)) {
                    return "已写入 Cloudflare，但回读发现固定域名"
                            + "还指向旧通道（" + target + "），"
                            + "稍后自动重新同步。";
                }
            }
        } catch (Exception ignored) {
            // Settings read-back is best-effort; the domain probe
            // below is the deciding check when the zone is active.
        }
        if (zoneActive && !probeDomainMarker(domain)) {
            return "已写入 Cloudflare，但打开固定域名还没验到"
                    + "本机商城（可能还在生效、或通道已失效），"
                    + "稍后自动重新同步。";
        }
        return null;
    }

    /** Read-back reconcile for redirect mode. */
    private static String reconcileRedirect(String zoneId,
                                            String token,
                                            String domain,
                                            String origin,
                                            boolean zoneActive) {
        try {
            String ep = "/zones/" + zoneId + "/rulesets/phases/"
                    + "http_request_dynamic_redirect/entrypoint";
            Resp cur = req("GET", ep, token, null);
            if (cur.code < 400 && !FreeDomainCore
                    .redirectPointsAt(cur.body, origin)) {
                return "已写入 Cloudflare，但回读发现跳转规则"
                        + "还没指向最新通道，稍后自动重新同步。";
            }
        } catch (Exception ignored) { }
        if (zoneActive && !probeDomainRedirect(domain, origin)) {
            return "已写入 Cloudflare，但打开固定域名还没跳到"
                    + "最新通道（可能还在生效），稍后自动重新同步。";
        }
        return null;
    }

    /** Probe https://domain/__phoneserver_probe__ for the marker,
        a few attempts to ride out propagation delay. */
    private static boolean probeDomainMarker(String domain) {
        for (int i = 0; i < 3; i++) {
            if (i > 0) {
                try { Thread.sleep(2000); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            Resp r = probeDomain(domain);
            if (r != null && TunnelCore.isProbeAlive(r.code, r.body,
                    r.probeHeader)) {
                return true;
            }
        }
        return false;
    }

    private static boolean probeDomainRedirect(String domain,
                                               String origin) {
        for (int i = 0; i < 3; i++) {
            if (i > 0) {
                try { Thread.sleep(2000); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            Resp r = probeDomain(domain);
            if (r != null && r.code >= 300 && r.code < 400
                    && r.location != null
                    && (r.location.equals(origin)
                            || r.location.startsWith(origin + "/"))) {
                return true;
            }
        }
        return false;
    }

    private static Resp probeDomain(String domain) {
        HttpURLConnection c = null;
        try {
            String url = TunnelCore.probeUrl("https://" + domain,
                    System.currentTimeMillis());
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent",
                    "PhoneServer-Health/1.0");
            c.setRequestProperty("X-Pinggy-No-Screen", "1");
            Resp r = new Resp();
            r.code = c.getResponseCode();
            r.probeHeader = c.getHeaderField(TunnelCore.PROBE_HEADER);
            r.location = c.getHeaderField("Location");
            InputStream in = r.code >= 400
                    ? c.getErrorStream() : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(in,
                                StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null
                            && sb.length() < 65536) sb.append(line);
                }
            }
            r.body = sb.toString();
            return r;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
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

    private static final class Resp {
        int code;
        String body;
        String probeHeader;
        String location;
    }

    private static Resp req(String method, String path, String token,
                            String json) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(
                FreeDomainCore.CF_API + path).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token.trim());
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) "
                + "PhoneServer/3.5.0");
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
