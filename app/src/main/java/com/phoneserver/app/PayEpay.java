package com.phoneserver.app;

import android.content.Context;

import com.phoneserver.app.core.EpayAccessCore;
import com.phoneserver.app.core.EpayCore;
import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.PayWatchCore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * v5.2.0: the phone as a built-in 易支付（彩虹）gateway.
 *
 * Two steps for the owner: 1) 开通到账通知检测， 2) 上传收款码.
 * Then copy 驱动/API地址/商户ID/商户密钥/支付类型 into the
 * shop backend's 支付通道 page. The shop creates orders against
 * /__epay/submit.php or /__epay/mapi.php exactly like a real
 * epay provider; the buyer sees the owner's own collection QR
 * with a unique payable amount; the existing notification
 * listener matches the arrival and we send the signed
 * TRADE_SUCCESS notify to the shop. No third-party payment
 * platform in between, so confirmation is as fast as the
 * arrival notification itself.
 */
public final class PayEpay {

    private static final String PREF_PID = "epayPid";
    private static final Object LOCK = new Object();
    private static final Random RANDOM = new Random();

    private PayEpay() { }

    // ---- merchant parameters shown to the owner ----

    public static String pid(Context ctx) {
        String pid = AppState.prefs(ctx).getString(PREF_PID, "");
        if (pid == null || pid.isEmpty()) {
            pid = String.valueOf(10000 + RANDOM.nextInt(90000));
            AppState.prefs(ctx).edit().putString(PREF_PID, pid).apply();
        }
        return pid;
    }

    /** Merchant key = the existing payment secret (one secret). */
    public static String key(Context ctx) {
        return PayWatch.ensureSecret(ctx);
    }

    /**
     * Public API base for external shop backends: fixed domain
     * first, then the live tunnel. "" when no public address —
     * never localhost dressed up as external material (v5.4.0).
     */
    public static String publicApiBase(Context ctx) {
        return EpayAccessCore.publicApiBase(
                FreeDomainSync.domain(ctx), ServerService.tunnelUrl());
    }

    /** API base for internal links; falls back to this phone. */
    public static String apiBase(Context ctx) {
        String pub = publicApiBase(ctx);
        if (!pub.isEmpty()) return pub;
        return "http://127.0.0.1:" + AppState.port(ctx)
                + EpayCore.PATH_PREFIX;
    }

    /** Both channels' copyable material (real key included). */
    public static String allParamsText(Context ctx) {
        String api = publicApiBase(ctx);
        if (api.isEmpty()) return EpayAccessCore.NO_PUBLIC;
        return EpayAccessCore.materialsText(EpayCore.TYPE_WXPAY,
                        api, pid(ctx), key(ctx), true)
                + "\n\n"
                + EpayAccessCore.materialsText(EpayCore.TYPE_ALIPAY,
                        api, pid(ctx), key(ctx), true);
    }

    // ---- order store ----

    private static File storeFile(Context ctx) {
        return new File(ctx.getFilesDir(), "epay-orders.txt");
    }

    private static List<EpayCore.Order> loadLocked(Context ctx) {
        List<EpayCore.Order> out = new ArrayList<>();
        File f = storeFile(ctx);
        if (!f.isFile()) return out;
        try (FileInputStream in = new FileInputStream(f)) {
            String text = new String(readAll(in),
                    StandardCharsets.UTF_8);
            for (String line : text.split("\n")) {
                EpayCore.Order o = EpayCore.Order.decode(line.trim());
                if (o != null) out.add(o);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static void saveLocked(Context ctx,
            List<EpayCore.Order> orders) {
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        for (EpayCore.Order o : orders) {
            // Keep paid orders a day for status queries; drop
            // expired unpaid ones.
            if (o.expired(now)) continue;
            if (o.paid && now - o.paidAtMs > 24L * 3600_000L) continue;
            sb.append(o.encode()).append('\n');
        }
        try (FileOutputStream out = new FileOutputStream(
                storeFile(ctx))) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    // ---- arrival matching (called from PayWatch) ----

    /** Match an arrival notification to a pending epay order. */
    public static void onArrival(Context ctx, String channel,
            long amountCents) {
        EpayCore.Order matched = null;
        synchronized (LOCK) {
            List<EpayCore.Order> orders = loadLocked(ctx);
            long now = System.currentTimeMillis();
            for (EpayCore.Order o : orders) {
                if (!o.paid && !o.expired(now)
                        && o.channel.equals(channel)
                        && o.payCents == amountCents) {
                    o.paid = true;
                    o.paidAtMs = now;
                    matched = o;
                    break;
                }
            }
            if (matched != null) saveLocked(ctx, orders);
        }
        if (matched != null) {
            AppState.appendLog(ctx, "易支付订单 " + matched.outTradeNo
                    + " 已到账 ¥" + EpayCore.centsToMoney(amountCents)
                    + "，正在通知网站确认。");
            notifyShop(ctx.getApplicationContext(), matched);
        }
    }

    private static void notifyShop(Context ctx, EpayCore.Order o) {
        if (o.notifyUrl == null || o.notifyUrl.isEmpty()) return;
        new Thread(() -> {
            String url = o.notifyUrl
                    + (o.notifyUrl.contains("?") ? "&" : "?")
                    + EpayCore.buildQuery(EpayCore.notifyParams(
                            o, pid(ctx), key(ctx)));
            long[] waits = {0, 2000, 5000, 15000, 30000, 60000};
            for (long wait : waits) {
                try {
                    if (wait > 0) Thread.sleep(wait);
                    HttpURLConnection c = (HttpURLConnection)
                            new URL(url).openConnection();
                    c.setConnectTimeout(5000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("User-Agent", "PhoneServer-Epay");
                    int code = c.getResponseCode();
                    String resp = "";
                    try (java.io.InputStream in = code >= 400
                            ? c.getErrorStream() : c.getInputStream()) {
                        if (in != null) {
                            resp = new String(readAll(in),
                                    StandardCharsets.UTF_8);
                        }
                    }
                    c.disconnect();
                    if (code == 200 && resp.trim().equalsIgnoreCase(
                            "success")) {
                        synchronized (LOCK) {
                            List<EpayCore.Order> orders =
                                    loadLocked(ctx);
                            for (EpayCore.Order cur : orders) {
                                if (cur.tradeNo.equals(o.tradeNo)) {
                                    cur.notified = true;
                                }
                            }
                            saveLocked(ctx, orders);
                        }
                        AppState.appendLog(ctx, "易支付订单 "
                                + o.outTradeNo + " 网站已确认。");
                        return;
                    }
                } catch (Exception ignored) { }
            }
            AppState.appendLog(ctx, "易支付订单 " + o.outTradeNo
                    + " 通知网站没成功，网站查单时仍能看到已支付。");
        }, "epay-notify").start();
    }

    // ---- HTTP gateway ----

    public static HttpServerCore.EpayHandler handler(Context ctx) {
        Context app = ctx.getApplicationContext();
        return (method, path, query, body, headers) -> {
            try {
                return handle(app, method, path, query, body);
            } catch (Exception e) {
                return text(500, "error");
            }
        };
    }

    private static HttpServerCore.EpayResponse handle(Context ctx,
            String method, String path, String query, byte[] body) {
        String sub = path.substring(EpayCore.PATH_PREFIX.length());
        Map<String, String> params = EpayCore.parseForm(query);
        if (body != null && body.length > 0) {
            params.putAll(EpayCore.parseForm(
                    new String(body, StandardCharsets.UTF_8)));
        }
        if (sub.equals("/submit.php") || sub.equals("/submit")
                || sub.equals("") || sub.equals("/")) {
            EpayCore.Order o = createOrder(ctx, params);
            if (o == null) return html(400, errorPage(params));
            return html(200, payPage(ctx, o));
        }
        if (sub.equals("/mapi.php") || sub.equals("/mapi")) {
            EpayCore.Order o = createOrder(ctx, params);
            if (o == null) {
                return json("{\"code\":-1,\"msg\":\"参数或签名不对\"}");
            }
            String base = apiBase(ctx);
            return json("{\"code\":1,\"msg\":\"success\",\"trade_no\":\""
                    + o.tradeNo + "\",\"payurl\":\"" + base
                    + "/pay?trade_no=" + o.tradeNo
                    + "\",\"qrcode\":\"" + base + "/qr?channel="
                    + o.channel + "\",\"money\":\""
                    + EpayCore.centsToMoney(o.payCents) + "\"}");
        }
        if (sub.equals("/pay")) {
            EpayCore.Order o = find(ctx, params.get("trade_no"));
            if (o == null) return html(404, simplePage("订单不存在或已过期"));
            return html(200, payPage(ctx, o));
        }
        if (sub.equals("/qr")) {
            String channel = params.getOrDefault("channel", "");
            File qr = PayWatch.qrFile(ctx, channel);
            if (qr == null) return text(404, "no qr");
            try {
                byte[] bytes = java.nio.file.Files.readAllBytes(
                        qr.toPath());
                String name = qr.getName().toLowerCase();
                String type = name.endsWith(".png") ? "image/png"
                        : name.endsWith(".webp") ? "image/webp"
                        : "image/jpeg";
                return new HttpServerCore.EpayResponse(200, type, bytes);
            } catch (Exception e) {
                return text(500, "error");
            }
        }
        if (sub.equals("/status")) {
            EpayCore.Order o = find(ctx, params.get("trade_no"));
            if (o == null) return json("{\"paid\":false}");
            String ret = "";
            if (o.paid && o.returnUrl != null && !o.returnUrl.isEmpty()) {
                ret = o.returnUrl
                        + (o.returnUrl.contains("?") ? "&" : "?")
                        + EpayCore.buildQuery(EpayCore.notifyParams(
                                o, pid(ctx), key(ctx)));
            }
            return json("{\"paid\":" + o.paid + ",\"return_url\":\""
                    + ret.replace("\\", "\\\\").replace("\"", "\\\"")
                    + "\"}");
        }
        if (sub.equals("/test-callback")) {
            // v5.4.0 access test receiver: verifies the signed
            // TRADE_SUCCESS format a shop would receive. It does
            // not mark any order paid — real payment callbacks
            // only fire after a real arrival notification.
            if (!pid(ctx).equals(params.get("pid"))
                    || !EpayCore.verify(params, key(ctx))
                    || !"TRADE_SUCCESS".equals(
                            params.get("trade_status"))) {
                return text(400, "fail");
            }
            return text(200, "success");
        }
        if (sub.equals("/api.php")) {
            // Order query some drivers use: act=order&pid&key&out_trade_no
            if (!key(ctx).equals(params.get("key"))
                    || !pid(ctx).equals(params.get("pid"))) {
                return json("{\"code\":-1,\"msg\":\"商户信息不对\"}");
            }
            EpayCore.Order o = findByOut(ctx, params.get("out_trade_no"));
            if (o == null) {
                return json("{\"code\":-1,\"msg\":\"订单不存在\"}");
            }
            return json("{\"code\":1,\"trade_no\":\"" + o.tradeNo
                    + "\",\"out_trade_no\":\"" + o.outTradeNo
                    + "\",\"type\":\"" + o.type + "\",\"money\":\""
                    + EpayCore.centsToMoney(o.moneyCents)
                    + "\",\"status\":" + (o.paid ? 1 : 0) + "}");
        }
        return text(404, "not found");
    }

    private static EpayCore.Order createOrder(Context ctx,
            Map<String, String> p) {
        if (!pid(ctx).equals(p.get("pid"))) return null;
        if (!EpayCore.verify(p, key(ctx))) return null;
        String channel = EpayCore.channelOfType(p.getOrDefault(
                "type", ""));
        if (channel.isEmpty()) return null;
        if (!PayWatch.hasQr(ctx, channel)) return null;
        long cents = EpayCore.moneyToCents(p.get("money"));
        String outTradeNo = p.getOrDefault("out_trade_no", "");
        if (cents < 0 || outTradeNo.isEmpty()) return null;
        synchronized (LOCK) {
            List<EpayCore.Order> orders = loadLocked(ctx);
            long now = System.currentTimeMillis();
            for (EpayCore.Order o : orders) {
                if (o.outTradeNo.equals(outTradeNo) && !o.expired(now)) {
                    return o; // same order re-submitted
                }
            }
            List<EpayCore.Order> pending = new ArrayList<>();
            for (EpayCore.Order o : orders) {
                if (!o.paid && !o.expired(now)) pending.add(o);
            }
            long payCents = EpayCore.allocatePayCents(cents, pending,
                    channel);
            if (payCents < 0) return null;
            EpayCore.Order o = new EpayCore.Order();
            o.tradeNo = now + String.format("%04d",
                    RANDOM.nextInt(10000));
            o.outTradeNo = outTradeNo;
            o.type = p.get("type");
            o.channel = channel;
            o.name = p.getOrDefault("name", "商品");
            o.moneyCents = cents;
            o.payCents = payCents;
            o.notifyUrl = p.getOrDefault("notify_url", "");
            o.returnUrl = p.getOrDefault("return_url", "");
            o.createdAtMs = now;
            orders.add(o);
            saveLocked(ctx, orders);
            return o;
        }
    }

    private static EpayCore.Order find(Context ctx, String tradeNo) {
        if (tradeNo == null) return null;
        synchronized (LOCK) {
            for (EpayCore.Order o : loadLocked(ctx)) {
                if (o.tradeNo.equals(tradeNo)) return o;
            }
        }
        return null;
    }

    private static EpayCore.Order findByOut(Context ctx, String out) {
        if (out == null) return null;
        synchronized (LOCK) {
            for (EpayCore.Order o : loadLocked(ctx)) {
                if (o.outTradeNo.equals(out)) return o;
            }
        }
        return null;
    }

    // ---- pages ----

    private static String payPage(Context ctx, EpayCore.Order o) {
        // v5.3.1: buyer pay page in the style the owner picked -
        // WeChat green / Alipay blue header, big amount, scan/save
        // tabs, QR photo, open-app + check-status buttons. Still
        // the owner's own uploaded QR and automatic confirmation.
        boolean wx = PayWatchCore.CHANNEL_WECHAT.equals(o.channel);
        String label = wx ? "微信" : "支付宝";
        String money = EpayCore.centsToMoney(o.payCents);
        String head = wx
                ? "linear-gradient(120deg,#07b957,#25d366)"
                : "linear-gradient(120deg,#0f6fe8,#3d9bff)";
        String accent = wx ? "#07b957" : "#1677ff";
        String openApp = wx ? "weixin://dl/scan"
                : "alipays://platformapi/startapp?appId=10000007";
        String qrUrl = EpayCore.PATH_PREFIX + "/qr?channel=" + o.channel;
        return "<!doctype html><html lang=\"zh\"><head><meta charset="
                + "\"utf-8\"><meta name=\"viewport\" content=\"width="
                + "device-width,initial-scale=1\"><title>" + label
                + "支付</title><style>"
                + "*{box-sizing:border-box}body{font-family:-apple-system,"
                + "'PingFang SC','Microsoft YaHei',sans-serif;margin:0;"
                + "background:#f4f6f9;color:#1c2430}"
                + ".head{background:" + head + ";color:#fff;padding:26px "
                + "22px 54px;display:flex;align-items:center;"
                + "justify-content:space-between}"
                + ".badge{width:74px;height:74px;background:#fff;"
                + "border-radius:50% 50% 50% 12px;display:flex;"
                + "align-items:center;justify-content:center;"
                + "font-size:40px;font-weight:800;color:" + accent + "}"
                + ".htitle{font-size:34px;font-weight:700;letter-spacing:4px}"
                + ".card{background:#fff;border-radius:22px 22px 0 0;"
                + "margin:-34px auto 0;max-width:560px;padding:26px 22px "
                + "34px;min-height:70vh}"
                + ".money{font-size:46px;font-weight:800;margin:2px 0 20px}"
                + ".tabs{display:flex;border:1px solid #e5e9f0;"
                + "border-radius:12px;overflow:hidden;margin-bottom:22px}"
                + ".tab{flex:1;text-align:center;padding:15px 0;"
                + "font-size:18px;color:#5b6575;background:#fff;"
                + "text-decoration:none}"
                + ".tab.on{background:#eef1f6;color:#1c2430;font-weight:700}"
                + ".scan{text-align:center;font-size:21px;font-weight:600;"
                + "margin:6px 0 18px}"
                + ".qr{text-align:center}.qr img{width:min(88vw,430px);"
                + "border:1px solid #e5e9f0;border-radius:8px;padding:10px;"
                + "background:#fff}"
                + ".btns{display:flex;gap:14px;margin:24px 0 8px}"
                + ".btn{flex:1;text-align:center;background:#f2f5f9;"
                + "border:0;border-radius:12px;padding:16px 0;font-size:18px;"
                + "color:#33404f;text-decoration:none;cursor:pointer}"
                + ".tip{text-align:center;color:#7a8494;font-size:15px;"
                + "line-height:1.8;margin-top:14px}"
                + "#st{text-align:center;color:" + accent + ";font-size:17px;"
                + "font-weight:600;margin-top:10px}"
                + "</style></head><body>"
                + "<div class=\"head\"><div class=\"badge\">&#10003;</div>"
                + "<div class=\"htitle\">" + label + "支付</div></div>"
                + "<div class=\"card\">"
                + "<div class=\"money\">¥" + money + "</div>"
                + "<div class=\"tabs\"><span class=\"tab on\">扫码支付</span>"
                + "<a class=\"tab\" href=\"" + qrUrl + "\" download=\""
                + label + "收款码\">保存二维码</a></div>"
                + "<div class=\"scan\">请使用" + label
                + "APP扫描二维码支付</div>"
                + "<div class=\"qr\"><img src=\"" + qrUrl
                + "\" alt=\"收款码照片\"></div>"
                + "<div class=\"btns\"><a class=\"btn\" href=\"" + openApp
                + "\">打开" + label + "APP</a>"
                + "<button class=\"btn\" onclick=\"check(true)\">"
                + "检测支付状态</button></div>"
                + "<div class=\"tip\">请付 ¥" + money
                + "（金额带尾数，别改）；长按二维码也可保存到相册，"
                + "再到" + label + "扫一扫相册付款。</div>"
                + "<div id=\"st\">等待付款…</div></div>"
                + "<script>var done=false;"
                + "function check(manual){if(done)return;"
                + "fetch('" + EpayCore.PATH_PREFIX + "/status?trade_no="
                + o.tradeNo + "').then(function(r){return r.json()})"
                + ".then(function(d){if(d.paid){done=true;"
                + "document.getElementById('st').textContent="
                + "'支付成功，正在返回…';if(d.return_url)"
                + "location.href=d.return_url;}"
                + "else if(manual){document.getElementById('st')"
                + ".textContent='还没检测到付款，付完稍等几秒再点';}})"
                + ".catch(function(){if(manual)"
                + "document.getElementById('st').textContent="
                + "'检测失败，检查网络后重试';});}"
                + "setInterval(function(){check(false)},1500);"
                + "</script></body></html>";
    }

    private static String errorPage(Map<String, String> p) {
        return simplePage("支付参数不对或该渠道还没上传收款码，"
                + "请联系商家。");
    }

    private static String simplePage(String msg) {
        return "<!doctype html><html lang=\"zh\"><head><meta charset="
                + "\"utf-8\"><meta name=\"viewport\" content=\"width="
                + "device-width,initial-scale=1\"></head><body style="
                + "\"font-family:sans-serif;text-align:center;padding:"
                + "40px\"><p>" + escape(msg) + "</p></body></html>";
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;")
                .replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static HttpServerCore.EpayResponse html(int status,
            String body) {
        return new HttpServerCore.EpayResponse(status,
                "text/html; charset=utf-8",
                body.getBytes(StandardCharsets.UTF_8));
    }

    private static HttpServerCore.EpayResponse json(String body) {
        return new HttpServerCore.EpayResponse(200,
                "application/json; charset=utf-8",
                body.getBytes(StandardCharsets.UTF_8));
    }

    private static HttpServerCore.EpayResponse text(int status,
            String body) {
        return new HttpServerCore.EpayResponse(status,
                "text/plain; charset=utf-8",
                body.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readAll(java.io.InputStream in)
            throws java.io.IOException {
        java.io.ByteArrayOutputStream buf =
                new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = in.read(chunk)) >= 0) buf.write(chunk, 0, n);
        return buf.toByteArray();
    }

    // Referenced so the channel constants stay in one place.
    @SuppressWarnings("unused")
    private static final String[] CHANNELS = {
            PayWatchCore.CHANNEL_WECHAT, PayWatchCore.CHANNEL_ALIPAY};
}
