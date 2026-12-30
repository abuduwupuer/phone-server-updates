import com.phoneserver.app.core.EpayCore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class TestEpay {
    static int fail = 0;
    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) fail++;
    }

    public static void main(String[] args) throws Exception {
        String manifest = Files.readString(Path.of(
                "app/src/main/AndroidManifest.xml"));
        check("version 5.4.0/107",
                manifest.contains("android:versionName=\"5.4.0\"")
                        && manifest.contains(
                                "android:versionCode=\"107\""));

        // Signing: known epay-style vector.
        Map<String, String> p = new LinkedHashMap<>();
        p.put("pid", "10001");
        p.put("type", "alipay");
        p.put("out_trade_no", "ORDER1");
        p.put("notify_url", "https://shop.example/notify");
        p.put("return_url", "https://shop.example/return");
        p.put("name", "商品");
        p.put("money", "10.00");
        String sign = EpayCore.sign(p, "testkey");
        check("sign is md5 hex", sign.matches("[0-9a-f]{32}"));
        p.put("sign", sign);
        p.put("sign_type", "MD5");
        check("verify ok", EpayCore.verify(p, "testkey"));
        check("verify wrong key fails",
                !EpayCore.verify(p, "otherkey"));
        p.put("money", "0.01");
        check("verify tampered fails",
                !EpayCore.verify(p, "testkey"));
        p.put("money", "10.00");

        // Money parsing.
        check("money 10.00", EpayCore.moneyToCents("10.00") == 1000);
        check("money 0.1", EpayCore.moneyToCents("0.1") == 10);
        check("money bad", EpayCore.moneyToCents("abc") < 0);
        check("money zero", EpayCore.moneyToCents("0.00") < 0);
        check("centsToMoney", "10.01".equals(
                EpayCore.centsToMoney(1001)));

        // Unique tail allocation.
        List<EpayCore.Order> pending = new ArrayList<>();
        long first = EpayCore.allocatePayCents(1000, pending, "alipay");
        check("first tail 1", first == 1001);
        EpayCore.Order o1 = new EpayCore.Order();
        o1.channel = "alipay"; o1.payCents = first;
        pending.add(o1);
        long second = EpayCore.allocatePayCents(1000, pending, "alipay");
        check("second tail differs", second == 1002);
        check("other channel independent",
                EpayCore.allocatePayCents(1000, pending, "wechat")
                        == 1001);

        // Order encode/decode round trip.
        EpayCore.Order o = new EpayCore.Order();
        o.tradeNo = "123"; o.outTradeNo = "ORDER1";
        o.type = "alipay"; o.channel = "alipay"; o.name = "商 品";
        o.moneyCents = 1000; o.payCents = 1001;
        o.notifyUrl = "https://shop.example/notify?a=1&b=2";
        o.returnUrl = "https://shop.example/return";
        o.createdAtMs = 1000; o.paid = true; o.paidAtMs = 2000;
        EpayCore.Order back = EpayCore.Order.decode(o.encode());
        check("order round trip", back != null
                && back.outTradeNo.equals("ORDER1")
                && back.payCents == 1001 && back.paid
                && back.notifyUrl.contains("a=1&b=2"));

        // Notify params verify with the merchant key.
        Map<String, String> n = EpayCore.notifyParams(o, "10001",
                "testkey");
        check("notify status", "TRADE_SUCCESS".equals(
                n.get("trade_status")));
        check("notify sign verifies", EpayCore.verify(n, "testkey"));
        check("notify money is order money", "10.00".equals(
                n.get("money")));

        // Wiring: gateway installed, arrival matched, two-step UI.
        String server = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/"
                        + "ServerService.java"));
        String v2 = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/V2Manager.java"));
        String http = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/core/"
                        + "HttpServerCore.java"));
        String payWatch = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/PayWatch.java"));
        String ui = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/PayCenterUi.java"));
        check("handler wired main", server.contains("epayHandler"));
        check("handler wired multi-site", v2.contains("epayHandler"));
        check("http intercepts epay path",
                http.contains("EpayCore.PATH_PREFIX"));
        check("arrival matches epay orders",
                payWatch.contains("PayEpay.onArrival"));
        check("integrated UI", ui.contains("收款一体化：上传收款码就行")
                && ui.contains("生成网站支付接入资料")
                && ui.contains("易支付(彩虹)"));

        if (fail > 0) {
            System.out.println("TestEpay FAILURES=" + fail);
            System.exit(1);
        }
        System.out.println("TestEpay ALL PASS");
    }
}
