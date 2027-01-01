import com.phoneserver.app.core.MonitorCore;
import java.nio.file.*;
import java.util.List;
/** v6.7.2 audit fix #18: resource warnings had no limit action,
 * and CPU was calling-thread time labelled as whole-app CPU. */
public class TestV672 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  // CPU basis: % of total capacity (all cores), 0..100
  check("one core busy on 8 cores = 13%",
        MonitorCore.cpuPercentOfCapacity(1000,1000,8)==13);
  check("all cores busy = 100%",
        MonitorCore.cpuPercentOfCapacity(8000,1000,8)==100);
  check("over capacity capped 100",
        MonitorCore.cpuPercentOfCapacity(99999,1000,8)==100);
  check("idle = 0", MonitorCore.cpuPercentOfCapacity(0,1000,8)==0);
  check("bad delta unknown",
        MonitorCore.cpuPercentOfCapacity(-1,1000,8)==-1
        && MonitorCore.cpuPercentOfCapacity(10,0,8)==-1);
  check("cores floor 1",
        MonitorCore.cpuPercentOfCapacity(500,1000,0)==50);
  // old samples above 100 (one-core scale) capped for charts
  MonitorCore.Sample old=new MonitorCore.Sample(); old.cpuPct=450;
  check("old cpu sample capped in chart metric",
        MonitorCore.metricValue(old,"cpu")==100);
  // warning line states the basis honestly
  MonitorCore.Sample s=new MonitorCore.Sample();
  s.cpuPct=95; s.memPct=10; s.storageFreeMb=99999;
  MonitorCore.Thresholds t=new MonitorCore.Thresholds();
  List<String> w=MonitorCore.resourceWarnings(s,t);
  check("cpu warning fires at default 80", w.size()==1
        && w.get(0).contains("占整机算力")
        && w.get(0).contains("不含 PHP/数据库子进程"));
  s.cpuPct=79;
  check("below line no warning",
        MonitorCore.resourceWarnings(s,t).isEmpty());
  // limit modes: default warn-only, streak gate, once per episode
  check("warn-only never acts",
        !MonitorCore.limitDue(MonitorCore.LIMIT_WARN_ONLY,99,false));
  check("single spike does not act",
        !MonitorCore.limitDue(MonitorCore.LIMIT_PAUSE_TUNNEL,1,false));
  check("two consecutive checks act",
        MonitorCore.limitDue(MonitorCore.LIMIT_PAUSE_TUNNEL,2,false)
        && MonitorCore.limitDue(MonitorCore.LIMIT_STOP_SERVER,3,false));
  check("already acted does not repeat",
        !MonitorCore.limitDue(MonitorCore.LIMIT_STOP_SERVER,5,true));
  check("junk mode normalizes to warn-only",
        MonitorCore.normalizeLimitMode(77)==MonitorCore.LIMIT_WARN_ONLY
        && MonitorCore.limitLabel(77).contains("只提醒"));
  check("labels honest",
        MonitorCore.limitLabel(MonitorCore.LIMIT_PAUSE_TUNNEL)
            .contains("暂停外网")
        && MonitorCore.limitLabel(MonitorCore.LIMIT_STOP_SERVER)
            .contains("停止服务器"));
  // wiring: process CPU, no thread CPU; limit actions real
  String metrics=read("app/src/main/java/com/phoneserver/app/MetricsStore.java");
  check("metrics uses process cpu time",
        metrics.contains("Process.getElapsedCpuTime()")
        && metrics.contains("cpuPercentOfCapacity")
        && !metrics.contains("Debug.threadCpuTimeNanos() /"));
  String runner=read("app/src/main/java/com/phoneserver/app/CapabilityRunner.java");
  check("runner limit wired to tunnel/server stop",
        runner.contains("PREF_LIMIT_MODE")
        && runner.contains("MonitorCore.limitDue")
        && runner.contains("ServerService.tunnelOff(ctx)")
        && runner.contains("ServerService.stop(ctx)")
        && runner.contains("PREF_LIMIT_ACTED"));
  check("cpu threshold clamped 10..100 default 80",
        runner.contains("PREF_CPU_WARN, 80)")
        && runner.contains("10, 100)"));
  String ui=read("app/src/main/java/com/phoneserver/app/CapabilityUi.java");
  check("ui limit toggle + honest basis",
        ui.contains("超限自动保护")
        && ui.contains("saveLimitMode")
        && ui.contains("占整机算力")
        && !ui.contains("这里不自动停网站"));
  String mon=read("app/src/main/java/com/phoneserver/app/MonitorCenterUi.java");
  check("monitor labels state basis",
        mon.contains("本应用 CPU（占整机算力 %）")
        && mon.contains("不含 PHP/数据库"));
  String manifest=read("app/src/main/AndroidManifest.xml");
  check("version 6.8.0/141",manifest.contains("versionName=\"6.8.3\"")
        &&manifest.contains("versionCode=\"146\""));
  System.out.println("TestV672: "+passed+" passed, "+failed+" failed");
  if(failed>0)System.exit(1);
 }
}
