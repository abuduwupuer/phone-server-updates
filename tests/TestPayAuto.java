import com.phoneserver.app.core.PayAutoCore;

import java.nio.file.Files;
import java.nio.file.Path;

public class TestPayAuto {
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

        PayAutoCore.Spec ali = PayAutoCore.specFor("alipay");
        check("alipay spec", ali != null
                && ali.name.equals("手机收款-支付宝")
                && ali.payType.equals("alipay"));
        PayAutoCore.Spec wx = PayAutoCore.specFor("wechat");
        check("wechat spec", wx != null
                && wx.name.equals("手机收款-微信")
                && wx.payType.equals("wxpay"));
        check("unknown channel null",
                PayAutoCore.specFor("qq") == null);

        String json = PayAutoCore.configJson(
                "https://shop.example/__epay", "10001", "k\"ey",
                "alipay");
        check("config json keys", json.contains("\"api_url\":")
                && json.contains("\"pid\":\"10001\"")
                && json.contains("\"pay_type\":\"alipay\""));
        check("config json escapes quote",
                json.contains("k\\\"ey"));

        check("db file names", PayAutoCore.isDbFileName("faka.sqlite3")
                && PayAutoCore.isDbFileName("data.DB")
                && !PayAutoCore.isDbFileName("index.php"));
        check("channel tables", PayAutoCore.isChannelTable(
                        "shop_payment_channels")
                && PayAutoCore.isChannelTable("payment_channels")
                && !PayAutoCore.isChannelTable("shop_orders"));
        check("config tables", PayAutoCore.isConfigTable(
                        "shop_system_config")
                && !PayAutoCore.isConfigTable("shop_users"));

        check("status no qr", PayAutoCore.statusLine(
                false, false, "", 0).contains("上传收款码"));
        check("status done", PayAutoCore.statusLine(
                true, true, "商城", 2).contains("一体化已开通")
                && PayAutoCore.statusLine(true, true, "商城", 2)
                        .contains("收款码照片"));

        // Wiring: upload triggers auto setup; pay page is pure
        // picked buyer style (green/blue header).
        String watch = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/PayWatch.java"));
        check("upload triggers PayAuto",
                watch.contains("PayAuto.runAsync(ctx)"));
        String epay = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/PayEpay.java"));
        check("pay page picked style", epay.contains("收款码照片")
                && epay.contains("扫码支付")
                && epay.contains("保存二维码")
                && epay.contains("检测支付状态")
                && epay.contains("weixin://dl/scan")
                && epay.contains("alipays://")
                && epay.contains("#07b957")
                && epay.contains("#1677ff"));
        String center = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/PayCenterUi.java"));
        check("pay center integrated card",
                center.contains("收款一体化")
                        && center.contains("PayAuto.lastLine()"));

        System.out.println(fail == 0 ? "ALL PASS" : fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
