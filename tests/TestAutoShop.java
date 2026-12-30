import com.phoneserver.app.core.AutoShopCore;
import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.PaySetupCore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** v4.3.1 AI管家全自动开店 pure-logic tests. */
public class TestAutoShop {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    public static void main(String[] args) throws Exception {
        // ---- PHP detection: composer constraint ----
        check("composer >=8.0 picks 8.3",
                "8.3".equals(AutoShopCore.detectPhp(
                        ">=8.0", null, null, false).phpId));
        check("composer ^7.4 picks 7.4",
                "7.4".equals(AutoShopCore.detectPhp(
                        "^7.4", null, null, false).phpId));
        check("composer >=8.4 picks 8.5",
                "8.5".equals(AutoShopCore.detectPhp(
                        ">=8.4", null, null, false).phpId));
        AutoShopCore.PhpPick impossible = AutoShopCore.detectPhp(
                ">=9.0", null, null, false);
        check("composer >=9.0 impossible named",
                !impossible.impossible.isEmpty()
                        && impossible.impossible.contains("9.0"));

        // ---- PHP detection: error text wins over composer ----
        check("error requires PHP >= 8.0 picks 8.3",
                "8.3".equals(AutoShopCore.detectPhp("^7.4",
                        "This package requires PHP >= 8.0",
                        null, false).phpId));
        check("error current+need picks 8.3",
                "8.3".equals(AutoShopCore.detectPhp(null,
                        "PHP 7.4.33 不满足要求，需要 >= 8.0",
                        null, false).phpId));
        check("error chinese need 8.1 picks 8.3",
                "8.3".equals(AutoShopCore.detectPhp(null,
                        "需要 PHP 8.1 以上才能运行", null, false).phpId));
        check("bare current version is not a need",
                AutoShopCore.phpNeedFromError(
                        "当前 PHP 7.4.33 已启动") == null);
        check("error need 8.5 picks 8.5",
                "8.5".equals(AutoShopCore.detectPhp(null,
                        "requires PHP version 8.5 or higher",
                        null, false).phpId));

        // ---- PHP detection: code features ----
        check("enum needs 8.1 -> 8.3",
                "8.3".equals(AutoShopCore.detectPhp(null, null,
                        "enum Suit { case Hearts; }", false).phpId));
        check("match needs 8.0 -> 8.3",
                "8.3".equals(AutoShopCore.detectPhp(null, null,
                        "$x = match($a) { 1 => 'one', default => 'x' };",
                        false).phpId));
        // 7.4-era syntax runs fine on the tuned default; only
        // removed-in-8 functions pin an old site to 7.4.
        AutoShopCore.PhpPick arrow = AutoShopCore.detectPhp(
                null, null, "$f = fn($x) => $x * 2;", false);
        check("arrow fn noted, default runs it",
                "8.3".equals(arrow.phpId)
                        && arrow.reason.contains("7.4"));
        check("removed-in-8 still default 8.3",
                "8.3".equals(AutoShopCore.detectPhp(
                        null, null, null, true).phpId));
        AutoShopCore.PhpPick def = AutoShopCore.detectPhp(
                null, null, null, false);
        check("no signal defaults 8.3 undetected",
                "8.3".equals(def.phpId) && !def.detected);

        // ---- PHP detection: real site dir ----
        File dir = Files.createTempDirectory("autoshop").toFile();
        Files.write(new File(dir, "composer.json").toPath(),
                "{\"require\":{\"php\":\">=8.0\"}}"
                        .getBytes(StandardCharsets.UTF_8));
        check("site composer.json >=8.0 -> 8.3",
                "8.3".equals(
                        AutoShopCore.detectForSite(dir, null).phpId));
        File dir2 = Files.createTempDirectory("autoshop2").toFile();
        Files.write(new File(dir2, "index.php").toPath(),
                "<?php enum E { case A; }".getBytes(
                        StandardCharsets.UTF_8));
        check("site code scan enum -> 8.3",
                "8.3".equals(
                        AutoShopCore.detectForSite(dir2, null).phpId));

        // ---- domain plan: never fake a fixed address ----
        check("configured syncs",
                AutoShopCore.domainPlan(true)
                        == AutoShopCore.DomainPlan.SYNC_CONFIGURED);
        check("unconfigured free+guide",
                AutoShopCore.domainPlan(false)
                        == AutoShopCore.DomainPlan.FREE_NOW_GUIDE_ONCE);
        check("unconfigured detail honest",
                AutoShopCore.domainDetail(false, "", false, "")
                        .contains("还没配固定网址"));
        check("share uses fixed only when synced",
                "https://shop.example.com".equals(
                        AutoShopCore.shareAddress(true, true,
                                "shop.example.com",
                                "https://free.example.net"))
                        && "https://free.example.net".equals(
                                AutoShopCore.shareAddress(true, false,
                                        "shop.example.com",
                                        "https://free.example.net"))
                        && "https://free.example.net".equals(
                                AutoShopCore.shareAddress(false, false,
                                        "", "https://free.example.net")));

        // ---- payment plan split ----
        boolean[] done = new boolean[PaySetupCore.itemCount()];
        boolean[] skipped = new boolean[PaySetupCore.itemCount()];
        AutoShopCore.PayPlan plan = AutoShopCore.payPlan(done, skipped);
        check("listener access is user's switch",
                plan.needUser.contains(
                        PaySetupCore.Item.LISTENER_ACCESS));
        check("bind site auto",
                plan.autoFixed.contains(PaySetupCore.Item.BIND_SITE));
        check("no qr detail guides upload",
                AutoShopCore.payDetail(false, plan)
                        .contains("上传收款码"));
        for (int i = 0; i < done.length; i++) done[i] = true;
        check("all done settled",
                AutoShopCore.payPlan(done, skipped).allSettled());
        check("all done detail asks real test payment",
                AutoShopCore.payDetail(true,
                        AutoShopCore.payPlan(done, skipped))
                        .contains("小额测试单"));

        // ---- steps / progress / copy ----
        check("7 steps in order",
                AutoShopCore.Step.values().length == 7
                        && AutoShopCore.Step.values()[0]
                                == AutoShopCore.Step.DEPLOY
                        && AutoShopCore.Step.values()[6]
                                == AutoShopCore.Step.DONE);
        check("step line mark",
                AutoShopCore.stepLine(AutoShopCore.Step.PHP,
                        AutoShopCore.State.OK, "已选 8.3")
                        .startsWith("✓"));
        check("progress text",
                "已完成 3 / 7 步".equals(
                        AutoShopCore.progressText(3, 7)));
        check("failure names reason+next+resume",
                AutoShopCore.failureText(AutoShopCore.Step.PUBLIC,
                        "网址没生成", "换个网络再试")
                        .contains("下一步")
                        && AutoShopCore.failureText(
                                AutoShopCore.Step.PUBLIC, "x", "y")
                                .contains(AutoShopCore.ENTRY_LABEL));
        check("finish body has address + free warning",
                AutoShopCore.finishBody("小店",
                        "https://free.example.net", false, null)
                        .contains("https://free.example.net")
                        && AutoShopCore.finishBody("小店",
                                "https://free.example.net", false, null)
                                .contains("免费生成的网址"));
        check("copy has no banned easy terms",
                EasyCore.bannedTermIn(AutoShopCore.allCopy()) == null);

        // ---- wiring in Android layer ----
        String main = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app/"
                        + "MainActivity.java")), StandardCharsets.UTF_8);
        String ui = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app/AutoShopUi.java")),
                StandardCharsets.UTF_8);
        String ws = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app/"
                        + "AiWorkspaceUi.java")), StandardCharsets.UTF_8);
        check("entry in guide card + AI card",
                main.contains("AutoShopUi.start(this)"));
        check("entry in AI workspace",
                ws.contains("AutoShopCore.ENTRY_LABEL"));
        check("deploy resume hook",
                main.contains("AutoShopUi.onDeployDone(this)"));
        check("orchestration covers chain",
                ui.contains("detectForSite")
                        && ui.contains("ServerService.tunnelOn")
                        && ui.contains("FreeDomainSync.syncAsync")
                        && ui.contains("PayHeal.autoSetup")
                        && ui.contains("PayWatch.testCallback")
                        && ui.contains("Notify.channel"));
        String manifest = new String(Files.readAllBytes(Paths.get(
                "app/src/main/AndroidManifest.xml")),
                StandardCharsets.UTF_8);
        check("version 5.2.0/104",
                manifest.contains("android:versionName=\"5.2.0\"")
                        && manifest.contains(
                                "android:versionCode=\"104\""));

        System.out.println("TestAutoShop: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
