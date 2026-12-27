package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.phoneserver.app.core.DomainCore;
import com.phoneserver.app.core.FreeDomainCore;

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

/** DNSHE free-domain CNAME auto-sync (v3.3.0). Token Keystore-encrypted
 *  via SecureStore, never logged. All network work on caller thread. */
public final class FreeDomainSync {
    private static final String PREFS = "phone_server";
    public static final String SECRET = "dnshe_api_token";
    private static volatile String lastHost = "";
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
        lastHost = "";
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
        String host = FreeDomainCore.tunnelHost(tunnelUrl);
        if (host == null || host.equals(domain(ctx))
                || host.equals(lastHost) || running) return;
        syncAsync(ctx, host, null);
    }

    public interface Done { void onDone(boolean ok, String msg); }

    public static void syncAsync(Context ctx, String host, Done done) {
        if (running) {
            if (done != null) done.onDone(false, "正在同步，稍等一下");
            return;
        }
        running = true;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            String msg; boolean ok;
            try {
                msg = syncNow(app, host); ok = msg.startsWith("已同步");
            } catch (Throwable t) {
                msg = "同步失败：网络连不上 DNSHE，检查网络后点立即同步。";
                ok = false;
            }
            running = false;
            setStatus(app, msg);
            AppState.appendLog(app, "免费域名同步：" + msg);
            if (done != null) done.onDone(ok, msg);
        }, "free-domain-sync").start();
    }

    static String syncNow(Context ctx, String host) throws Exception {
        String domain = domain(ctx);
        String token = SecureStore.get(ctx, SECRET);
        String err = FreeDomainCore.validateFreeDomain(domain);
        if (err != null) return err;
        err = FreeDomainCore.validateApiToken(token);
        if (err != null) return err;
        if (host == null) return "外网网址还没生成，先开启外网访问再同步。";

        Resp zones = req("GET", "/v1/zones?q="
                + URLEncoder.encode(domain, "UTF-8") + "&per_page=20",
                token, null);
        if (zones.code >= 400)
            return FreeDomainCore.plainApiError(zones.code, zones.body);
        String zoneId = FreeDomainCore.findZoneId(zones.body, domain);
        if (zoneId == null) return "没找到这个免费域名，确认域名填对了、"
                + "且在同一个 DNSHE 账号下。";

        Resp recs = req("GET", "/v1/zones/" + zoneId
                + "/records?type=CNAME&per_page=100", token, null);
        if (recs.code >= 400)
            return FreeDomainCore.plainApiError(recs.code, recs.body);
        String[] cur = FreeDomainCore.findAtCname(recs.body);
        if (cur != null && host.equalsIgnoreCase(
                cur[1].endsWith(".") ? cur[1].substring(0, cur[1].length() - 1)
                        : cur[1])) {
            lastHost = host;
            return "已同步：" + domain + " 已指向 " + host + "，不用改";
        }
        Resp w = cur == null
                ? req("POST", "/v1/zones/" + zoneId + "/records", token,
                        FreeDomainCore.recordBody(host))
                : req("PATCH", "/v1/zones/" + zoneId + "/records/" + cur[0],
                        token, FreeDomainCore.recordBody(host));
        if (w.code >= 400)
            return FreeDomainCore.plainApiError(w.code, w.body);
        lastHost = host;
        return "已同步：" + domain + " 现在指向 " + host
                + "，等约1分钟生效";
    }

    private static final class Resp { int code; String body; }

    private static Resp req(String method, String route, String token,
                            String json) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(
                FreeDomainCore.API_BASE + route).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) "
                + "PhoneServer/3.3.0");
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
                        && sb.length() < 200000) sb.append(line);
            }
        }
        c.disconnect();
        r.body = sb.toString();
        return r;
    }
}
