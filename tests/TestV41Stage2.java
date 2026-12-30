import com.phoneserver.app.core.AiDiagCore;
import com.phoneserver.app.core.AiWorkspaceCore;
import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.MonitorCore;
import com.phoneserver.app.core.PayAnalyticsCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.SearchCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;

/** v4.1 stage 2/3: AI workspace, pay/monitor professional
 *  pages, ten capabilities, search/notify/widget/animation. */
public class TestV41Stage2 {
    static int passed = 0, failed = 0;

    static void check(boolean ok, String name) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static PayOutboxCore.Event event(PayOutboxCore.State state,
                                     long cents, long atMs,
                                     boolean confirmed) {
        PayOutboxCore.Event e = new PayOutboxCore.Event();
        e.id = "e" + atMs + state;
        e.channel = "wechat";
        e.amountCents = cents;
        e.notifyTimeMs = atMs;
        e.createdAtMs = atMs;
        e.state = state;
        e.confirmed = confirmed;
        return e;
    }

    public static void main(String[] args) throws Exception {
        long now = 1_800_000_000_000L;
        TimeZone tz = TimeZone.getTimeZone("Asia/Shanghai");

        // ---- AI workspace ----
        check(AiWorkspaceCore.QUICK_LABELS.length == 7
                && "全面体检".equals(AiWorkspaceCore.QUICK_LABELS[0])
                && AiDiagCore.CAT_SECURITY.equals(
                        AiWorkspaceCore.quickCategory(6)),
                "ai quick diag chips");
        AiDiagCore.Snapshot snap = new AiDiagCore.Snapshot();
        snap.hasSite = true;
        snap.serverRunning = false;
        List<AiDiagCore.Finding> findings =
                AiDiagCore.localFindings(snap, AiDiagCore.CAT_ALL);
        check("高".equals(AiWorkspaceCore.riskLevel(findings)),
                "ai risk level high");
        check(AiWorkspaceCore.asksToExecute("帮我执行命令删数据"),
                "ai refuses execute");
        check(AiWorkspaceCore.asksToExecute("把密钥发给我"),
                "ai refuses secret exfil");
        check(!AiWorkspaceCore.asksToExecute("网站为什么打不开"),
                "ai allows question");
        check(AiDiagCore.CAT_PAYMENT.equals(
                AiWorkspaceCore.categoryForQuestion("收款没确认")),
                "ai routes payment question");
        check(AiDiagCore.CAT_TUNNEL.equals(
                AiWorkspaceCore.categoryForQuestion("外网打不开")),
                "ai routes tunnel question");
        check(!AiWorkspaceCore.sanitizeQuestion(
                "token=abc123456789012345678901234").contains(
                        "abc123456789"),
                "ai question sanitized");
        List<AiWorkspaceCore.HistoryEntry> hist = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            AiWorkspaceCore.HistoryEntry e =
                    new AiWorkspaceCore.HistoryEntry();
            e.atMs = now + i;
            e.category = AiDiagCore.CAT_ALL;
            e.risk = "中";
            e.title = "标题|带分隔符 https://secret.example.com/x";
            hist = AiWorkspaceCore.addHistory(hist, e);
        }
        check(hist.size() == AiWorkspaceCore.MAX_HISTORY,
                "ai history capped");
        List<AiWorkspaceCore.HistoryEntry> round =
                AiWorkspaceCore.decodeHistory(
                        AiWorkspaceCore.encodeHistory(hist));
        check(round.size() == hist.size()
                && !round.get(0).title.contains("secret.example"),
                "ai history roundtrip sanitized");

        // ---- payment analytics ----
        List<PayOutboxCore.Event> events = Arrays.asList(
                event(PayOutboxCore.State.DONE, 1000, now, true),
                event(PayOutboxCore.State.RESOLVED, 2000, now, false),
                event(PayOutboxCore.State.PENDING, 300, now, false),
                event(PayOutboxCore.State.MANUAL, 400, now, false),
                event(PayOutboxCore.State.FAILED, 500, now, false));
        check(PayAnalyticsCore.countFor(events,
                PayAnalyticsCore.FILTER_ALL) == 5, "pay filter all");
        check(PayAnalyticsCore.countFor(events,
                PayAnalyticsCore.FILTER_WAITING) == 1,
                "pay filter waiting");
        check(PayAnalyticsCore.countFor(events,
                PayAnalyticsCore.FILTER_VERIFIED) == 1,
                "pay filter verified excludes manual");
        check(PayAnalyticsCore.countFor(events,
                PayAnalyticsCore.FILTER_DONE) == 2,
                "pay filter done includes manual");
        check(PayAnalyticsCore.countFor(events,
                PayAnalyticsCore.FILTER_MANUAL) == 1,
                "pay filter manual");
        check(PayAnalyticsCore.countFor(events,
                PayAnalyticsCore.FILTER_ANOMALY) == 2,
                "pay filter anomaly");
        List<PayAnalyticsCore.DayBucket> trend =
                PayAnalyticsCore.dailyTrend(events, 7, now, tz);
        long trendCents = 0;
        for (PayAnalyticsCore.DayBucket b : trend) {
            trendCents += b.cents;
        }
        check(trend.size() == 7 && trendCents == 1000,
                "pay trend auto only, manual excluded");
        check(PayAnalyticsCore.dailyTrend(
                Arrays.asList(event(PayOutboxCore.State.RESOLVED,
                        2000, now, false)), 7, now, tz).isEmpty(),
                "pay trend empty state no fake curve");
        check("已完成 · 人工确认".equals(PayAnalyticsCore.stateLabel(
                events.get(1))), "pay manual label distinct");

        // ---- monitor ----
        List<MonitorCore.Sample> samples = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            MonitorCore.Sample s = new MonitorCore.Sample();
            s.atMs = now - (9 - i) * 60_000L;
            s.cpuPct = 10 + i;
            s.memPct = i == 0 ? -1 : 50;
            s.storageFreeMb = 1000;
            s.netRxBytes = 1000L * i;
            s.netTxBytes = 500L * i;
            s.latencyMs = 200;
            s.serverRunning = i > 0;
            samples.add(s);
        }
        List<MonitorCore.Sample> decoded = MonitorCore.decode(
                MonitorCore.encode(samples));
        check(decoded.size() == 10
                && decoded.get(3).cpuPct == 13
                && decoded.get(9).serverRunning,
                "monitor sample roundtrip");
        check(MonitorCore.inRange(samples, 0, now).size() == 10
                && MonitorCore.inRange(samples, 0,
                        now - 2 * 3600_000L).isEmpty(),
                "monitor range filter");
        double[] cpu = MonitorCore.bucketAverages(samples, 0, now,
                10, "cpu");
        check(MonitorCore.hasAny(cpu), "monitor chart has data");
        check(!MonitorCore.hasAny(MonitorCore.bucketAverages(
                new ArrayList<>(), 1, now, 24, "cpu")),
                "monitor chart empty = unavailable");
        long[] net = MonitorCore.networkDelta(samples);
        check(net[0] == 9000 && net[1] == 4500,
                "monitor network delta");
        check(MonitorCore.runningPercent(samples) == 90,
                "monitor running percent");
        check(MonitorCore.prune(samples,
                now + 31L * 24 * 3600_000L).isEmpty(),
                "monitor prune 30d");
        MonitorCore.Sample hot = new MonitorCore.Sample();
        hot.memPct = 95;
        hot.storageFreeMb = 100;
        hot.cpuPct = -1;
        check(MonitorCore.resourceWarnings(hot,
                new MonitorCore.Thresholds()).size() == 2,
                "resource warnings, unknown never warns");

        // ---- ten capabilities ----
        check(CapabilityCore.ITEMS.length == 10
                && CapabilityCore.ITEM_STATUS[3].contains("规划中")
                && CapabilityCore.ITEM_STATUS[9].contains("规划中"),
                "ten items honest status");
        CapabilityCore.CronTask task = new CapabilityCore.CronTask();
        task.name = "清理";
        task.script = "cron.php";
        task.intervalMin = 60;
        check(CapabilityCore.validateTask(task).isEmpty(),
                "cron task valid");
        task.script = "../evil.php";
        check(!CapabilityCore.validateTask(task).isEmpty(),
                "cron task traversal refused");
        task.script = "cron.php";
        task.lastRunMs = now;
        check(!CapabilityCore.taskDue(task, now + 1000)
                && CapabilityCore.taskDue(task, now + 3600_000L),
                "cron task due maths");
        List<CapabilityCore.CronTask> tasks =
                CapabilityCore.decodeTasks(CapabilityCore
                        .encodeTasks(Arrays.asList(task)));
        check(tasks.size() == 1
                && "清理".equals(tasks.get(0).name),
                "cron tasks roundtrip");
        check(CapabilityCore.judgeHealth(true, 200, 100)
                == CapabilityCore.Health.OK
                && CapabilityCore.judgeHealth(true, 500, 100)
                        == CapabilityCore.Health.DOWN
                && CapabilityCore.judgeHealth(false, 200, 100)
                        == CapabilityCore.Health.DOWN
                && CapabilityCore.judgeHealth(true, 404, 100)
                        == CapabilityCore.Health.DEGRADED,
                "health judge");
        check(CapabilityCore.healthTransitionWorthNotifying(
                CapabilityCore.Health.OK, CapabilityCore.Health.DOWN)
                && !CapabilityCore.healthTransitionWorthNotifying(
                        CapabilityCore.Health.DOWN,
                        CapabilityCore.Health.DOWN),
                "health notify transitions only");
        check(CapabilityCore.webDavUrlError(
                "https://dav.example.com/backup/").isEmpty(),
                "webdav https ok");
        check(!CapabilityCore.webDavUrlError(
                "http://dav.example.com/backup/").isEmpty(),
                "webdav public http refused");
        check(CapabilityCore.webDavUrlError(
                "http://192.168.1.10:5005/dav/").isEmpty(),
                "webdav LAN http ok");
        check(!CapabilityCore.webDavUrlError(
                "https://user:pass@dav.example.com/").isEmpty(),
                "webdav credentials in url refused");
        check("https://dav.example.com/dav/backup.zip".equals(
                CapabilityCore.webDavTargetUrl(
                        "https://dav.example.com/dav/",
                        "../../backup.zip")),
                "webdav target traversal stripped");
        check(CapabilityCore.templates().size() == 3
                && CapabilityCore.blankPhpIndex().contains("<?php"),
                "templates real catalog");
        List<String> history = Arrays.asList(
                HistoryCore.format(now - 1000, HistoryCore.VISIT,
                        "外部访问 /"),
                HistoryCore.format(now - 2000, HistoryCore.VISIT,
                        "外部访问 /"),
                HistoryCore.format(now - 3L * 24 * 3600_000L,
                        HistoryCore.VISIT, "外部访问 /"),
                HistoryCore.format(now - 1000, HistoryCore.ANOMALY,
                        "通道失败"));
        CapabilityCore.Traffic traffic =
                CapabilityCore.traffic(history, now);
        check(traffic.visits24h == 2 && traffic.visits7d == 3
                && traffic.anomaly24h == 1, "traffic real counts");
        check(CapabilityCore.alertDue(0, now)
                && !CapabilityCore.alertDue(now, now + 1000)
                && CapabilityCore.alertDue(now,
                        now + CapabilityCore.ALERT_COOLDOWN_MS),
                "smtp alert cooldown");
        String report = CapabilityCore.securityReport(findings, now);
        check(report.contains("总体风险：高")
                && report.contains("不含密码"),
                "security report");
        CapabilityCore.Plugin plugin = new CapabilityCore.Plugin();
        check(CapabilityCore.validatePluginManifest(
                "id=my-tool\nname=我的工具\ntype=tool-link\n"
                        + "description=说明", plugin).isEmpty()
                && "my-tool".equals(plugin.id),
                "safe plugin accepted");
        check(!CapabilityCore.validatePluginManifest(
                "id=evil\nname=坏\ntype=tool-link\n"
                        + "exec=rm -rf", new CapabilityCore.Plugin())
                .isEmpty(),
                "code plugin refused");
        check(CapabilityCore.decodePlugins(CapabilityCore
                .encodePlugins(Arrays.asList(plugin))).size() == 1,
                "plugins roundtrip");

        // ---- search + notify centre ----
        List<SearchCore.Item> index = new ArrayList<>();
        index.add(new SearchCore.Item(SearchCore.CAT_SITE,
                "我的商城", "PHP 网站", "sites"));
        index.add(new SearchCore.Item(SearchCore.CAT_ORDER,
                "微信 ¥10.01 订单 A123", "待人工处理", "pay"));
        index.addAll(SearchCore.settingItems());
        check(SearchCore.search(index, "商城", 10).size() >= 1
                && "我的商城".equals(
                        SearchCore.search(index, "商城", 10)
                                .get(0).title),
                "search finds site first");
        check(SearchCore.search(index, "A123", 10).size() == 1,
                "search finds order");
        check(SearchCore.search(index, "不存在的东西xyz", 10)
                .isEmpty(), "search empty honest");
        List<String> noticeHistory = Arrays.asList(
                HistoryCore.format(now - 1000, HistoryCore.VISIT,
                        "外部访问"),
                HistoryCore.format(now - 2000, HistoryCore.ANOMALY,
                        "每天自动备份失败"),
                HistoryCore.format(now - 3000, HistoryCore.ANOMALY,
                        "通道全灭，外网打不开"),
                HistoryCore.format(now - 4000, HistoryCore.PAY,
                        "收款回调失败"));
        List<SearchCore.Notice> notices =
                SearchCore.noticesFromHistory(noticeHistory, 60);
        check(notices.size() == 3, "notices anomalies only");
        boolean hasBackup = false, hasNetwork = false, hasPay = false;
        for (SearchCore.Notice n : notices) {
            hasBackup |= SearchCore.N_BACKUP.equals(n.category);
            hasNetwork |= SearchCore.N_NETWORK.equals(n.category);
            hasPay |= SearchCore.N_PAY.equals(n.category);
        }
        check(hasBackup && hasNetwork && hasPay,
                "notice categories unified");
        java.util.Set<String> read = new java.util.HashSet<>();
        read.add(notices.get(0).id);
        check(SearchCore.unreadCount(notices, read) == 2
                && SearchCore.decodeReadIds(
                        SearchCore.encodeReadIds(read)).size() == 1,
                "notice read state");

        // ---- source wiring (widget/shortcuts/pages/animation) ----
        String manifest = read(
                "app/src/main/AndroidManifest.xml");
        check(manifest.contains("StatusWidgetProvider")
                && manifest.contains("@xml/shortcuts")
                && manifest.contains("android:versionName=\"5.4.1\"")
                && manifest.contains("android:versionCode=\"108\""),
                "manifest widget+shortcuts, version kept");
        String main = read("app/src/main/java/com/phoneserver/"
                + "app/MainActivity.java");
        check(main.contains("PANEL_AI_WORKSPACE")
                && main.contains("PANEL_CAPABILITY")
                && main.contains("SearchNotifyUi.showSearch")
                && main.contains("SearchNotifyUi"
                        + ".showNotifications")
                && main.contains("轻量动画"),
                "main entries ai/capability/search/notify/anim");
        check(main.contains("Phone Server 手机服务器")
                && main.contains("brandName.setSingleLine(true)"),
                "brand one compact line, never vertical squeeze");
        check(main.contains("buildHeadPayCell()")
                && main.contains("DashboardCore.LABEL_HEAD_PAY")
                && main.contains("PayWatch.enabled(this)")
                && main.contains("PayWatch.listenerConnected()")
                && main.contains("PayWatch.todaySummary(this)")
                && main.contains("PayWatch.payStats(this)")
                && main.contains("stats.waiting + stats.manual"
                        + " + stats.failed")
                && main.contains("showTab(EasyCore.TAB_PAY)")
                && main.contains("收款系统状态，点进收款中心"),
                "v4.1.2 header pay cell real data + tap to pay centre");
        check(main.contains("LABEL_HEAD_SPEED, true, 1f")
                && main.contains("LABEL_HEAD_VISITS, false, 1f")
                && main.contains("cell.setMinimumHeight(dp(48))")
                && main.contains("nameView.setSingleLine(true)"),
                "v4.1.5 header metrics equal width, pay strip full");
        check(!main.contains("AiButlerUi.show(this)"),
                "ai dialog replaced by workspace page");
        String uiKit = read("app/src/main/java/com/phoneserver/"
                + "app/UiKit.java");
        check(uiKit.contains("PREF_ANIMATIONS")
                && uiKit.contains("animationsOn"),
                "animation toggle wired");
        String payUi = read("app/src/main/java/com/phoneserver/"
                + "app/PayCenterUi.java");
        check(payUi.contains("不画假曲线")
                && payUi.contains("人工确认不计入"),
                "pay page truth copy");
        // v4.1.3 plain payment page: status first, pending
        // before today's money, rest folded in plain groups.
        check(payUi.contains("收款状态")
                && payUi.contains("要你处理的事")
                && payUi.contains("今天收到")
                && payUi.contains("foldGroup(root, \"交易记录\"")
                && payUi.contains("foldGroup(root, \"一键开通\"")
                && payUi.contains("foldGroup(root, \"高级设置\"")
                && payUi.indexOf("收款状态")
                        < payUi.indexOf("要你处理的事")
                && payUi.indexOf("要你处理的事")
                        < payUi.indexOf("今天收到"),
                "v4.1.4 pay page plain order + folded groups");
        check(com.phoneserver.app.core.PayAnalyticsCore
                        .plainStatusLine(false, false, false)
                        .contains("还没打开")
                && com.phoneserver.app.core.PayAnalyticsCore
                        .plainStatusLine(true, false, false)
                        .contains("还没允许")
                && com.phoneserver.app.core.PayAnalyticsCore
                        .plainStatusLine(true, true, false)
                        .contains("没连上")
                && com.phoneserver.app.core.PayAnalyticsCore
                        .plainStatusLine(true, true, true)
                        .contains("还没有收到真实到账测试")
                && "点这里修".equals(com.phoneserver.app.core
                        .PayAnalyticsCore.plainFixLabel(true, true,
                                false))
                && com.phoneserver.app.core.PayAnalyticsCore
                        .plainFixLabel(true, true, true).isEmpty()
                && com.phoneserver.app.core.PayAnalyticsCore
                        .plainPendingLine(1, 2, 3).contains("要你确认 2 笔")
                && com.phoneserver.app.core.PayAnalyticsCore
                        .plainPendingLine(0, 0, 0).isEmpty(),
                "v4.1.3 plain pay status/fix/pending copy");
        String monitorUi = read("app/src/main/java/com/"
                + "phoneserver/app/MonitorCenterUi.java");
        check(monitorUi.contains("暂不可用")
                && monitorUi.contains("RANGE_LABELS"),
                "monitor truth copy + ranges");
        String aiUi = read("app/src/main/java/com/phoneserver/"
                + "app/AiWorkspaceUi.java");
        check(aiUi.contains("快捷诊断")
                && aiUi.contains("历史诊断")
                && aiUi.contains("AI 服务配置")
                && aiUi.contains("REFUSAL_TEXT"),
                "ai workspace sections");
        String capUi = read("app/src/main/java/com/phoneserver/"
                + "app/CapabilityUi.java");
        check(capUi.contains("规划中")
                && capUi.contains("WebDAV")
                && capUi.contains("插件"),
                "capability page honest planning");

        // ---- v4.1.4 payment self-heal + one-tap setup ----
        com.phoneserver.app.core.PayHealCore.Action healA =
                com.phoneserver.app.core.PayHealCore.nextAction(
                        true, true, false, 0);
        check(healA == com.phoneserver.app.core.PayHealCore
                        .Action.REBIND
                && com.phoneserver.app.core.PayHealCore.nextAction(
                        true, true, false, 3)
                        == com.phoneserver.app.core.PayHealCore
                                .Action.TOGGLE_COMPONENT
                && com.phoneserver.app.core.PayHealCore.nextAction(
                        true, true, false, 4)
                        == com.phoneserver.app.core.PayHealCore
                                .Action.NEED_USER
                && com.phoneserver.app.core.PayHealCore.nextAction(
                        true, true, true, 0)
                        == com.phoneserver.app.core.PayHealCore
                                .Action.NONE
                && com.phoneserver.app.core.PayHealCore.nextAction(
                        false, true, false, 0)
                        == com.phoneserver.app.core.PayHealCore
                                .Action.NONE
                && com.phoneserver.app.core.PayHealCore.nextAction(
                        true, false, false, 0)
                        == com.phoneserver.app.core.PayHealCore
                                .Action.NEED_USER,
                "v4.1.4 heal escalation rebind->toggle->user");
        check(com.phoneserver.app.core.PayHealCore
                        .delayBeforeAttempt(0) == 0
                && com.phoneserver.app.core.PayHealCore
                        .delayBeforeAttempt(1) == 10_000L
                && com.phoneserver.app.core.PayHealCore
                        .delayBeforeAttempt(9)
                        == com.phoneserver.app.core.PayHealCore
                                .SLOW_RETRY_MS
                && com.phoneserver.app.core.PayHealCore.healDue(
                        100_000L, 0L, 0)
                && !com.phoneserver.app.core.PayHealCore.healDue(
                        105_000L, 100_000L, 1),
                "v4.1.4 heal backoff + slow retry");
        boolean[] noneDone = new boolean[
                com.phoneserver.app.core.PaySetupCore.itemCount()];
        boolean[] noneSkip = new boolean[
                com.phoneserver.app.core.PaySetupCore.itemCount()];
        java.util.List<com.phoneserver.app.core.PayHealCore.Step>
                steps = com.phoneserver.app.core.PayHealCore
                        .remainingEssentialSteps(noneDone, noneSkip);
        check(steps.size() == 3
                && steps.get(0) == com.phoneserver.app.core
                        .PayHealCore.Step.UPLOAD_QR
                && steps.get(1) == com.phoneserver.app.core
                        .PayHealCore.Step.ALLOW_ACCESS
                && steps.get(2) == com.phoneserver.app.core
                        .PayHealCore.Step.PASTE_SECRET,
                "v4.1.4 essential steps only, auto items hidden");
        boolean[] qrDone = noneDone.clone();
        qrDone[com.phoneserver.app.core.PaySetupCore.Item
                .QR_WECHAT.ordinal()] = true;
        qrDone[com.phoneserver.app.core.PaySetupCore.Item
                .LISTENER_ACCESS.ordinal()] = true;
        qrDone[com.phoneserver.app.core.PaySetupCore.Item
                .SECRET_TESTED.ordinal()] = true;
        steps = com.phoneserver.app.core.PayHealCore
                .remainingEssentialSteps(qrDone, noneSkip);
        check(steps.size() == 1 && steps.get(0)
                        == com.phoneserver.app.core.PayHealCore
                                .Step.WECHAT_NOTICE,
                "v4.1.4 notice step only for uploaded channel");
        check(com.phoneserver.app.core.PayHealCore.tierOf(
                        com.phoneserver.app.core.PaySetupCore.Item
                                .LISTENER_ON)
                        == com.phoneserver.app.core.PayHealCore
                                .Tier.AUTO
                && com.phoneserver.app.core.PayHealCore.tierOf(
                        com.phoneserver.app.core.PaySetupCore.Item
                                .BATTERY)
                        == com.phoneserver.app.core.PayHealCore
                                .Tier.ADVANCED
                && com.phoneserver.app.core.PayHealCore.statusLine(
                        true, true, false, true, false)
                        .contains("正在自动修复")
                && com.phoneserver.app.core.PayHealCore.statusLine(
                        true, true, false, false, true)
                        .contains("自动修复没成功")
                && "一键开通收款".equals(
                        com.phoneserver.app.core.PayHealCore
                                .fixLabel(false, false, false,
                                        false, false))
                && com.phoneserver.app.core.PayHealCore.fixLabel(
                        true, true, true, false, false).isEmpty(),
                "v4.1.4 tiers + heal status copy");
        boolean healCopyClean = true;
        for (String copy : com.phoneserver.app.core.PayHealCore
                .allCopy()) {
            if (com.phoneserver.app.core.EasyCore
                    .bannedTermIn(copy) != null) {
                healCopyClean = false;
            }
        }
        check(healCopyClean, "v4.1.4 heal copy no banned terms");
        String heal = read("app/src/main/java/com/phoneserver/"
                + "app/PayHeal.java");
        String listener = read("app/src/main/java/com/phoneserver/"
                + "app/PayWatchService.java");
        String boot = read("app/src/main/java/com/phoneserver/"
                + "app/BootReceiver.java");
        String centre = read("app/src/main/java/com/phoneserver/"
                + "app/PayWatchUi.java");
        check(heal.contains("requestRebind")
                && heal.contains("COMPONENT_ENABLED_STATE_DISABLED")
                && heal.contains("startWatchdog")
                && heal.contains("autoFix")
                && listener.contains("PayHeal.ensureConnected")
                && boot.contains("PayHeal.ensureConnected")
                && centre.contains("高级设置")
                && centre.contains("View.GONE")
                && payUi.contains("PayHeal.autoFix"),
                "v4.1.4 heal wiring + advanced fold");

        System.out.println("TestV41Stage2: " + passed
                + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)),
                StandardCharsets.UTF_8);
    }
}
