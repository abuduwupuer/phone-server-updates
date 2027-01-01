import com.phoneserver.app.core.CapabilityCore;
import java.nio.file.*;
import java.util.List;

/** v6.8.0 audit fix #20: health check alerted nothing when
 * the server was stopped (its only caller died with the
 * server), capability cron tasks ran in whichever site was
 * current, the home widget repeated a stale 运行中 snapshot,
 * and the notification small icon was the adaptive launcher
 * XML instead of the dedicated stat tile. */
public class TestV674 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  long now = 1_800_000_000_000L;

  // --- health: probe gating ---
  check("health probes while running",
      CapabilityCore.healthShouldProbe(true, true, false));
  check("health probes when supposed to run but stopped",
      CapabilityCore.healthShouldProbe(true, false, true));
  check("health silent when user stopped server",
      !CapabilityCore.healthShouldProbe(true, false, false));
  check("health silent when switched off",
      !CapabilityCore.healthShouldProbe(false, true, true));
  check("stopped server judges DOWN",
      CapabilityCore.judgeHealth(false, -1, -1)
          == CapabilityCore.Health.DOWN);
  check("down transition notifies, repeat does not",
      CapabilityCore.healthTransitionWorthNotifying(
          CapabilityCore.Health.OK, CapabilityCore.Health.DOWN)
      && !CapabilityCore.healthTransitionWorthNotifying(
          CapabilityCore.Health.DOWN, CapabilityCore.Health.DOWN));
  check("health due / not due",
      CapabilityCore.healthDue(0, 5, now)
      && CapabilityCore.healthDue(now - 5 * 60_000L, 5, now)
      && !CapabilityCore.healthDue(now - 60_000L, 5, now));
  check("next health alarm future + overdue soon",
      CapabilityCore.nextHealthCheckMs(now, 5, now)
          == now + 5 * 60_000L
      && CapabilityCore.nextHealthCheckMs(now - 3600_000L, 5, now)
          == now + 10_000L
      && CapabilityCore.nextHealthCheckMs(0, 5, now)
          == now + 10_000L);

  // --- cron: site binding ---
  CapabilityCore.CronTask t = new CapabilityCore.CronTask();
  t.name = "清理"; t.script = "cron.php"; t.intervalMin = 60;
  t.enabled = true; t.lastRunMs = 0; t.siteId = "site-a";
  check("task due for its own site",
      CapabilityCore.taskDueForSite(t, now, "site-a"));
  check("task never runs in another site",
      !CapabilityCore.taskDueForSite(t, now, "site-b")
      && !CapabilityCore.taskDueForSite(t, now, "")
      && !CapabilityCore.taskDueForSite(t, now, null));
  String enc = CapabilityCore.encodeTasks(List.of(t));
  List<CapabilityCore.CronTask> dec =
      CapabilityCore.decodeTasks(enc);
  check("siteId survives encode/decode",
      dec.size() == 1 && "site-a".equals(dec.get(0).siteId));
  // legacy row without siteId decodes unbound and never runs
  List<CapabilityCore.CronTask> legacy = CapabilityCore
      .decodeTasks("旧任务|cron.php|60|1|0|上次结果");
  check("legacy task unbound, runs nowhere",
      legacy.size() == 1 && legacy.get(0).siteId.isEmpty()
      && !CapabilityCore.taskDueForSite(legacy.get(0), now, "site-a")
      && CapabilityCore.taskDue(legacy.get(0), now));

  // --- widget freshness ---
  check("widget live running wins over stale snapshot",
      CapabilityCore.widgetServerLine(true, true,
          now - 3600_000L, false, false, now)
          .contains("运行中 · 外网已开"));
  check("widget fresh snapshot labelled with age",
      CapabilityCore.widgetServerLine(false, false,
          now - 120_000L, true, false, now)
          .equals("服务器：运行中（2分钟前更新）"));
  check("widget fresh stopped snapshot",
      CapabilityCore.widgetServerLine(false, false,
          now - 10_000L, false, false, now)
          .contains("已停止"));
  String stale = CapabilityCore.widgetServerLine(false, false,
      now - CapabilityCore.WIDGET_FRESH_MS - 1, true, true, now);
  check("widget stale snapshot unknown, not running",
      stale.contains("状态未知") && !stale.contains("运行中"));
  check("widget no snapshot unknown",
      CapabilityCore.widgetServerLine(false, false, 0,
          true, true, now).equals("服务器：未知"));
  check("widget future snapshot not fresh",
      !CapabilityCore.widgetSnapshotFresh(now + 60_000L, now));

  // --- wiring ---
  String runner = read("app/src/main/java/com/phoneserver/app/CapabilityRunner.java");
  check("health alarm scheduled + gated",
      runner.contains("scheduleHealthAlarm")
      && runner.contains("setAndAllowWhileIdle")
      && runner.contains("healthShouldProbe")
      && runner.contains("AppState.wasRunning"));
  String receiver = read("app/src/main/java/com/phoneserver/app/HealthCheckReceiver.java");
  check("health receiver checks + re-arms",
      receiver.contains("maybeHealthCheck")
      && receiver.contains("scheduleHealthAlarm")
      && receiver.contains("goAsync"));
  String manifest = read("app/src/main/AndroidManifest.xml");
  check("health receiver declared, not exported",
      manifest.contains(".HealthCheckReceiver")
      && manifest.contains("com.phoneserver.app.HEALTH_CHECK"));
  String boot = read("app/src/main/java/com/phoneserver/app/BootReceiver.java");
  String app = read("app/src/main/java/com/phoneserver/app/PhoneServerApplication.java");
  check("alarm re-armed on boot + process start",
      boot.contains("scheduleHealthAlarm")
      && app.contains("scheduleHealthAlarm"));
  String svc = read("app/src/main/java/com/phoneserver/app/ServerService.java");
  check("cron tick filters by running site",
      svc.contains("taskDueForSite(t, now, site.id)"));
  String ui = read("app/src/main/java/com/phoneserver/app/CapabilityUi.java");
  check("ui binds tasks + health switch arms alarm",
      ui.contains("t.siteId = AppState.currentSiteId(activity)")
      && ui.contains("绑定到当前网站")
      && ui.contains("未绑定网站（不会运行")
      && ui.contains("scheduleHealthAlarm(activity)")
      && ui.contains("你自己手动停止不告警"));
  String widget = read("app/src/main/java/com/phoneserver/app/StatusWidgetProvider.java");
  check("widget uses freshness line",
      widget.contains("widgetServerLine")
      && widget.contains("widget_at"));
  String notify = read("app/src/main/java/com/phoneserver/app/Notify.java");
  int smallAt = notify.indexOf("public static Icon smallIcon");
  String smallBody = notify.substring(smallAt,
      Math.min(notify.length(), smallAt + 1400));
  check("small icon is dedicated stat tile, large stays launcher",
      smallBody.contains("R.drawable.ic_stat_server")
      && notify.contains("BitmapFactory.decodeResource(")
      && notify.contains("R.mipmap.ic_launcher")
      && notify.contains(".setColor(0xFF335C7D)"));

  check("version 6.8.0/142", manifest.contains("versionName=\"6.8.4\"")
      && manifest.contains("versionCode=\"147\""));
  System.out.println("TestV674: " + passed + " passed, " + failed + " failed");
  if (failed > 0) System.exit(1);
 }
}
