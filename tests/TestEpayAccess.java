import com.phoneserver.app.core.EpayAccessCore;
import com.phoneserver.app.core.EpayCore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class TestEpayAccess {
    static int fail = 0;
    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) fail++;
    }

    public static void main(String[] args) throws Exception {
        String manifest = Files.readString(Path.of(
                "app/src/main/AndroidManifest.xml"));
        check("version 5.4.1/108",
                manifest.contains("android:versionName=\"5.4.1\"")
                        && manifest.contains(
                                "android:versionCode=\"108\""));

        // Public API base: domain first, then tunnel, never local.
        check("domain wins", EpayAccessCore.publicApiBase(
                "shop.example.com", "https://abc.tunnelmole.net")
                .equals("https://shop.example.com/__epay"));
        check("tunnel fallback", EpayAccessCore.publicApiBase("",
                "https://abc.tunnelmole.net/")
                .equals("https://abc.tunnelmole.net/__epay"));
        check("no public empty", EpayAccessCore.publicApiBase("", "")
                .isEmpty());
        check("localhost rejected", !EpayAccessCore.isPublicApiBase(
                "http://127.0.0.1:8080/__epay"));
        check("lan rejected", !EpayAccessCore.isPublicApiBase(
                "http://192.168.1.5:8080/__epay"));
        check("172 private rejected",
                !EpayAccessCore.isPublicApiBase(
                        "http://172.20.1.5/__epay"));
        check("public ok", EpayAccessCore.isPublicApiBase(
                "https://shop.example.com/__epay"));
        check("wrong path rejected",
                !EpayAccessCore.isPublicApiBase(
                        "https://shop.example.com/pay"));

        // Two independent channel materials.
        String api = "https://shop.example.com/__epay";
        String wx = EpayAccessCore.materialsText(
                EpayCore.TYPE_WXPAY, api, "10001", "secretkey123",
                true);
        String ali = EpayAccessCore.materialsText(
                EpayCore.TYPE_ALIPAY, api, "10001", "secretkey123",
                true);
        check("wx material", wx.contains("【微信支付接入资料】")
                && wx.contains("名称：Phone Server 微信支付")
                && wx.contains("驱动：易支付(彩虹)")
                && wx.contains("API地址：" + api)
                && wx.contains("商户ID：10001")
                && wx.contains("商户密钥：secretkey123")
                && wx.contains("支付类型：wxpay")
                && wx.contains("排序：0")
                && wx.contains("状态：启用"));
        check("ali material", ali.contains("【支付宝支付接入资料】")
                && ali.contains("名称：Phone Server 支付宝支付")
                && ali.contains("支付类型：alipay"));
        String masked = EpayAccessCore.materialsText(
                EpayCore.TYPE_ALIPAY, api, "10001", "secretkey123",
                false);
        check("key masked", !masked.contains("secretkey123")
                && masked.contains("••••"));
        check("no public no fake material",
                EpayAccessCore.materialsText(EpayCore.TYPE_ALIPAY,
                        "http://127.0.0.1:8080/__epay", "10001",
                        "secretkey123", true)
                        .equals(EpayAccessCore.NO_PUBLIC));
        check("field values", "wxpay".equals(
                EpayAccessCore.fieldValue("type",
                        EpayCore.TYPE_WXPAY, api, "10001", "k"))
                && api.equals(EpayAccessCore.fieldValue("api",
                        EpayCore.TYPE_WXPAY, api, "10001", "k"))
                && "启用".equals(EpayAccessCore.fieldValue("status",
                        EpayCore.TYPE_WXPAY, api, "10001", "k")));

        // Test order params sign like a real driver.
        Map<String, String> p = EpayAccessCore.testOrderParams(
                EpayCore.TYPE_WXPAY, "10001", "secretkey123",
                "TEST1", api + "/test-callback", api);
        check("test order signed", EpayCore.verify(p, "secretkey123")
                && "0.01".equals(p.get("money"))
                && "wxpay".equals(p.get("type")));
        check("tutorial steps",
                EpayAccessCore.tutorialText().contains("第十一步")
                && EpayAccessCore.tutorialText()
                        .contains("易支付（彩虹）"));

        // Wiring: UI button, tests, callback receiver.
        String ui = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/PayCenterUi.java"));
        String epay = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/PayEpay.java"));
        String access = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/"
                        + "PayEpayAccess.java"));
        check("generate button", ui.contains("生成网站支付接入资料")
                && ui.contains("一键复制全部资料")
                && ui.contains("显示商户密钥")
                && ui.contains("查看接入教程")
                && ui.contains("重新检测连接"));
        check("seven tests", ui.contains("测试 API 连接")
                && ui.contains("测试商户身份")
                && ui.contains("测试签名")
                && ui.contains("测试微信通道")
                && ui.contains("测试支付宝通道")
                && ui.contains("测试订单下单")
                && ui.contains("测试回调"));
        check("public base no localhost material",
                epay.contains("publicApiBase")
                && epay.contains("/test-callback"));
        check("tests are real http", access.contains("/mapi.php")
                && access.contains("/api.php")
                && access.contains("/test-callback"));

        if (fail > 0) {
            System.out.println("TestEpayAccess FAILURES=" + fail);
            System.exit(1);
        }
        System.out.println("TestEpayAccess ALL PASS");
    }
}
