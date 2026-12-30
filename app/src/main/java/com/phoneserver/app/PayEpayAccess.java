package com.phoneserver.app;

import android.content.Context;

import com.phoneserver.app.core.EpayAccessCore;
import com.phoneserver.app.core.EpayCore;
import com.phoneserver.app.core.PayWatchCore;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v5.4.0: real access tests for the generated 易支付 material.
 *
 * Every check makes a real HTTP request to the public API base
 * exactly as the shop's 易支付（彩虹）driver would: order query,
 * signed mapi order creation (0.01 test orders, unpaid, expire
 * in 15 minutes), pay page + QR fetch, tampered-signature
 * rejection, and a signed TRADE_SUCCESS sent to our own
 * test-callback receiver to prove the notify format/signature.
 * Nothing here marks an order paid or fakes a payment: the
 * final proof is still one small real payment.
 */
public final class PayEpayAccess {

    public interface Callback {
        void onResult(String text);
    }

    private PayEpayAccess() { }

    /** which: all/api/identity/sign/wxpay/alipay/order/callback */
    public static void runAsync(Context ctx, String which,
            Callback cb) {
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            String text;
            try {
                text = run(app, which);
            } catch (Exception e) {
                text = EpayAccessCore.resultLine("接入测试", false,
                        "出错：" + e.getMessage());
            }
            cb.onResult(text);
        }, "epay-access-test").start();
    }

    private static String run(Context ctx, String which) {
        List<String> lines = new ArrayList<>();
        String api = PayEpay.publicApiBase(ctx);
        if (api.isEmpty()) {
            lines.add(EpayAccessCore.resultLine("公网API地址", false,
                    EpayAccessCore.NO_PUBLIC));
            return join(lines);
        }
        String pid = PayEpay.pid(ctx);
        String key = PayEpay.key(ctx);
        boolean all = "all".equals(which);
        EpayCore.Order testOrder = null;

        if (all || "api".equals(which)) {
            Resp r = get(api + "/api.php?act=order&pid=" + pid
                    + "&key=wrongkey&out_trade_no=NOPE");
            lines.add(EpayAccessCore.resultLine("测试 API 连接",
                    r.code == 200 && r.body.contains("商户信息不对"),
                    r.code == 200
                            ? api + " 能打开，网关有响应"
                            : "HTTP " + r.code + " " + r.error
                                    + "，检查外网/域名是否真的通"));
        }
        if (all || "identity".equals(which)) {
            Resp r = get(api + "/api.php?act=order&pid=" + pid
                    + "&key=" + EpayCore.urlEncode(key)
                    + "&out_trade_no=NOPE" + System.currentTimeMillis());
            lines.add(EpayAccessCore.resultLine("测试商户身份",
                    r.code == 200 && r.body.contains("订单不存在"),
                    r.body.contains("订单不存在")
                            ? "商户ID和密钥被网关接受"
                            : "网关回：" + trim(r.body)));
        }
        if (all || "sign".equals(which)) {
            Map<String, String> p = EpayAccessCore.testOrderParams(
                    EpayCore.TYPE_ALIPAY, pid, key,
                    "TESTSIGN" + System.currentTimeMillis(),
                    api + "/test-callback", api);
            boolean local = EpayCore.verify(p, key);
            p.put("money", "9.99"); // tamper after signing
            Resp r = post(api + "/mapi.php", EpayCore.buildQuery(p));
            lines.add(EpayAccessCore.resultLine("测试签名",
                    local && r.body.contains("\"code\":-1"),
                    local
                            ? "MD5签名正确，篡改金额的请求被网关拒绝"
                            : "本地签名校验失败"));
        }
        if (all || "wxpay".equals(which)) {
            testOrder = channelTest(ctx, api, pid, key,
                    EpayCore.TYPE_WXPAY, "测试微信通道", lines);
        }
        if (all || "alipay".equals(which)) {
            EpayCore.Order o = channelTest(ctx, api, pid, key,
                    EpayCore.TYPE_ALIPAY, "测试支付宝通道", lines);
            if (o != null) testOrder = o;
        }
        if (all || "order".equals(which)) {
            String type = PayWatch.hasQr(ctx,
                    PayWatchCore.CHANNEL_ALIPAY)
                    ? EpayCore.TYPE_ALIPAY : EpayCore.TYPE_WXPAY;
            String out = "TESTORDER" + System.currentTimeMillis();
            Map<String, String> p = EpayAccessCore.testOrderParams(
                    type, pid, key, out, api + "/test-callback", api);
            Resp r = post(api + "/mapi.php", EpayCore.buildQuery(p));
            boolean created = r.body.contains("\"code\":1");
            Resp q = get(api + "/api.php?act=order&pid=" + pid
                    + "&key=" + EpayCore.urlEncode(key)
                    + "&out_trade_no=" + out);
            boolean queried = q.body.contains("\"status\":0")
                    && q.body.contains(out);
            lines.add(EpayAccessCore.resultLine("测试订单下单",
                    created && queried,
                    created
                            ? "0.01测试订单已创建并能查单（未支付，"
                                    + "15分钟过期）"
                            : "下单回：" + trim(r.body)
                                    + "（先上传对应收款码）"));
            if (created && testOrder == null) {
                testOrder = new EpayCore.Order();
                testOrder.tradeNo = jsonField(r.body, "trade_no");
                testOrder.outTradeNo = out;
                testOrder.type = type;
                testOrder.name = "Phone Server 接入测试";
                testOrder.moneyCents = 1;
            }
        }
        if (all || "callback".equals(which)) {
            if (testOrder == null) {
                // Need a real test order first.
                String type = PayWatch.hasQr(ctx,
                        PayWatchCore.CHANNEL_ALIPAY)
                        ? EpayCore.TYPE_ALIPAY : EpayCore.TYPE_WXPAY;
                String out = "TESTCB" + System.currentTimeMillis();
                Map<String, String> p =
                        EpayAccessCore.testOrderParams(type, pid, key,
                                out, api + "/test-callback", api);
                Resp r = post(api + "/mapi.php",
                        EpayCore.buildQuery(p));
                if (r.body.contains("\"code\":1")) {
                    testOrder = new EpayCore.Order();
                    testOrder.tradeNo = jsonField(r.body, "trade_no");
                    testOrder.outTradeNo = out;
                    testOrder.type = type;
                    testOrder.name = "Phone Server 接入测试";
                    testOrder.moneyCents = 1;
                }
            }
            if (testOrder == null) {
                lines.add(EpayAccessCore.resultLine("测试回调", false,
                        "测试订单没创建成功，先上传收款码再测"));
            } else {
                Map<String, String> notify = EpayCore.notifyParams(
                        testOrder, pid, key);
                Resp r = get(api + "/test-callback?"
                        + EpayCore.buildQuery(notify));
                Map<String, String> bad =
                        new LinkedHashMap<>(notify);
                bad.put("money", "9.99");
                Resp rb = get(api + "/test-callback?"
                        + EpayCore.buildQuery(bad));
                lines.add(EpayAccessCore.resultLine("测试回调",
                        "success".equals(r.body.trim())
                                && !"success".equals(rb.body.trim()),
                        "签名通知格式正确、篡改通知被拒绝；"
                                + "真实付款回调要真付一笔小额才算数，"
                                + "这里没有把订单改成已支付"));
            }
        }
        lines.add("说明：以上是真实接口请求，不是模拟成功；"
                + "最后请在网站下一笔小额真实订单，"
                + "付款后看订单是否自动确认。");
        return join(lines);
    }

    private static EpayCore.Order channelTest(Context ctx, String api,
            String pid, String key, String type, String label,
            List<String> lines) {
        String channel = EpayCore.channelOfType(type);
        if (!PayWatch.hasQr(ctx, channel)) {
            lines.add(EpayAccessCore.resultLine(label, false,
                    "还没上传" + (EpayCore.TYPE_WXPAY.equals(type)
                            ? "微信" : "支付宝") + "收款码"));
            return null;
        }
        String out = "TEST" + type.toUpperCase()
                + System.currentTimeMillis();
        Map<String, String> p = EpayAccessCore.testOrderParams(
                type, pid, key, out, api + "/test-callback", api);
        Resp r = post(api + "/mapi.php", EpayCore.buildQuery(p));
        if (!r.body.contains("\"code\":1")) {
            lines.add(EpayAccessCore.resultLine(label, false,
                    "下单回：" + trim(r.body)));
            return null;
        }
        String payurl = jsonField(r.body, "payurl");
        Resp page = get(payurl);
        String expect = EpayCore.TYPE_WXPAY.equals(type)
                ? "微信支付" : "支付宝支付";
        Resp qr = get(api + "/qr?channel=" + channel);
        boolean ok = page.body.contains(expect)
                && page.body.contains("扫码支付") && qr.bytes > 0;
        lines.add(EpayAccessCore.resultLine(label, ok,
                ok ? "测试订单、付款页和收款码都能打开"
                        : "付款页或收款码打开失败 HTTP "
                                + page.code + "/" + qr.code));
        EpayCore.Order o = new EpayCore.Order();
        o.tradeNo = jsonField(r.body, "trade_no");
        o.outTradeNo = out;
        o.type = type;
        o.name = "Phone Server 接入测试";
        o.moneyCents = 1;
        return o;
    }

    private static String jsonField(String json, String field) {
        String needle = "\"" + field + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) return "";
        int from = i + needle.length();
        int to = json.indexOf('"', from);
        return to > from ? json.substring(from, to) : "";
    }

    private static String trim(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > 80 ? s.substring(0, 80) : s;
    }

    private static String join(List<String> lines) {
        return String.join("\n", lines);
    }

    private static final class Resp {
        int code = -1;
        String body = "";
        String error = "";
        int bytes;
    }

    private static Resp get(String url) {
        return request(url, null);
    }

    private static Resp post(String url, String form) {
        return request(url, form);
    }

    private static Resp request(String url, String form) {
        Resp r = new Resp();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", "PhoneServer-AccessTest");
            if (form != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type",
                        "application/x-www-form-urlencoded");
                c.getOutputStream().write(
                        form.getBytes(StandardCharsets.UTF_8));
            }
            r.code = c.getResponseCode();
            try (InputStream in = r.code >= 400
                    ? c.getErrorStream() : c.getInputStream()) {
                if (in != null) {
                    java.io.ByteArrayOutputStream bos =
                            new java.io.ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) >= 0) {
                        bos.write(chunk, 0, n);
                    }
                    byte[] buf = bos.toByteArray();
                    r.bytes = buf.length;
                    r.body = new String(buf, StandardCharsets.UTF_8);
                }
            }
        } catch (Exception e) {
            r.error = e.getClass().getSimpleName() + ": "
                    + e.getMessage();
        } finally {
            if (c != null) c.disconnect();
        }
        return r;
    }
}
