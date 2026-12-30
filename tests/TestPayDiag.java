import com.phoneserver.app.core.PayDiagCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.PayWatchCore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** v5.4.1 收款新手模式 + 智能诊断 + 自动修复. */
public class TestPayDiag {
    static int passed, failed;
    static void check(String name, boolean ok) {
        if (ok) passed++;
        else { failed++; System.out.println("FAIL " + name); }
    }

    static PayDiagCore.Snapshot base() {
        PayDiagCore.Snapshot s = new PayDiagCore.Snapshot();
        s.enabled = s.access = s.connected = true;
        s.wechatInstalled = s.alipayInstalled = true;
        s.wechatQr = s.wechatQrReadable = s.wechatQrSynced = true;
        s.boundSiteName = "商城";
        s.serverRunning = true;
        s.secretSet = true;
        return s;
    }

    public static void main(String[] args) throws Exception {
        String manifest = Files.readString(Path.of(
                "app/src/main/AndroidManifest.xml"));
        check("version 5.4.1/108",
                manifest.contains("android:versionName=\"5.4.1\"")
                        && manifest.contains(
                                "android:versionCode=\"108\""));

        // Connected alone is yellow, never green/normal.
        PayDiagCore.Snapshot y = base();
        check("connected only yellow",
                PayDiagCore.level(y) == PayDiagCore.Level.YELLOW
                        && PayDiagCore.levelLine(y).contains("黄色")
                        && PayDiagCore.levelLine(y)
                                .contains("还没有收到真实到账测试"));
        // Test callback alone still yellow.
        y.testPassedAt = 123;
        check("test callback only yellow",
                PayDiagCore.level(y) == PayDiagCore.Level.YELLOW);
        // Real parsed + confirmed is green.
        PayDiagCore.Snapshot g = base();
        g.wechatHeardAt = g.wechatParsedAt = 100;
        g.wechatParsedCents = 1001;
        g.done = 1;
        g.lastCallbackOkAt = 100;
        check("real confirmed green",
                PayDiagCore.level(g) == PayDiagCore.Level.GREEN
                        && PayDiagCore.levelLine(g).contains("绿色"));
        // Critical failures are red with a named problem.
        PayDiagCore.Snapshot r = base();
        r.connected = false;
        check("disconnected red",
                PayDiagCore.level(r) == PayDiagCore.Level.RED
                        && PayDiagCore.levelLine(r)
                                .contains("监听服务没有真实连接"));
        r = base(); r.access = false;
        check("no access red",
                PayDiagCore.level(r) == PayDiagCore.Level.RED);
        r = base(); r.serverRunning = false;
        check("site stopped red",
                PayDiagCore.level(r) == PayDiagCore.Level.RED);

        // 14 checks, each with a real state label.
        List<PayDiagCore.Check> checks = PayDiagCore.checks(base());
        check("14 checks", checks.size() == 14);
        check("check labels",
                checks.get(0).state == PayDiagCore.CheckState.PASS
                        && checks.get(4).state
                                == PayDiagCore.CheckState.NOT_TESTED
                        && checks.get(6).state
                                == PayDiagCore.CheckState.NOT_TESTED);
        PayDiagCore.Snapshot heard = base();
        heard.wechatHeardAt = 50;
        check("heard ordinary not arrival",
                PayDiagCore.checks(heard).get(4).state
                        == PayDiagCore.CheckState.NOT_DETECTED
                        && PayDiagCore.checks(heard).get(4).line()
                                .contains("普通消息不算"));

        // Notification diagnosis: chat/marketing/spending never
        // count as arrival; real wordings parse with amount.
        check("chat ordinary", PayWatchCore.diagnose(
                PayWatchCore.PKG_WECHAT, "朋友", "晚上吃饭吗")
                .ordinary());
        check("spending excluded", "excluded".equals(
                PayWatchCore.diagnose(PayWatchCore.PKG_WECHAT,
                        "微信支付", "付款成功 ¥10.00").code));
        check("refund excluded", PayWatchCore.parse(
                PayWatchCore.PKG_ALIPAY, "支付宝", "退款到账 ¥10.00")
                == null);
        check("wechat receipt", PayWatchCore.parse(
                PayWatchCore.PKG_WECHAT, "微信收款",
                "收款到账 ¥10.01") != null
                && PayWatchCore.parse(PayWatchCore.PKG_WECHAT,
                        "微信收款", "收款到账 ¥10.01").amountCents
                        == 1001);
        check("alipay receipt bare", PayWatchCore.parse(
                PayWatchCore.PKG_ALIPAY, "支付宝收款",
                "成功收款10.01元") != null);
        check("no amount diagnosed", "no_amount".equals(
                PayWatchCore.diagnose(PayWatchCore.PKG_WECHAT,
                        "微信收款", "收款到账，请查看").code));
        check("wrong pkg", PayWatchCore.parse(
                "com.example", "收款到账", "¥10.00") == null);

        // Flow labels show where an arrival is stuck.
        PayOutboxCore.Event e = PayOutboxCore.newEvent(
                "wechat", 1001, 1, "k", 1);
        check("flow identified",
                "到账已识别".equals(PayDiagCore.flowLabel(e)));
        e.attempts = 1;
        check("flow waiting callback",
                "等待回调".equals(PayDiagCore.flowLabel(e)));
        e.state = PayOutboxCore.State.DONE; e.confirmed = true;
        check("flow callback ok",
                "回调成功".equals(PayDiagCore.flowLabel(e)));
        e.state = PayOutboxCore.State.MANUAL;
        check("flow manual",
                "需要人工处理".equals(PayDiagCore.flowLabel(e)));

        // Guides are plain and channel specific.
        check("guides", PayDiagCore.testGuide("wechat")
                        .contains("测试微信到账监听")
                && PayDiagCore.testGuide("alipay")
                        .contains("不会伪造到账")
                && PayDiagCore.fixGuide("listener")
                        .contains("电池优化")
                && PayDiagCore.fixGuide("site")
                        .contains("商户 ID 和密钥"));

        // UI wiring: cards, detect, tests, beginner mode.
        String ui = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/"
                        + "PayCenterUi.java"));
        check("ui wiring", ui.contains("一键检测收款系统")
                && ui.contains("测试微信到账监听")
                && ui.contains("测试支付宝到账监听")
                && ui.contains("新手模式")
                && ui.contains("手机监听")
                && ui.contains("订单处理")
                && ui.contains("diagSnapshot")
                && ui.contains("retryFailedOutbox"));
        String svc = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/"
                        + "PayWatchService.java"));
        check("service diagnosis", svc.contains("diagnose(")
                && svc.contains("noteParseFail")
                && svc.contains("noteParsed"));

        System.out.println("TestPayDiag: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
