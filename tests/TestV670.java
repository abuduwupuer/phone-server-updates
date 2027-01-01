import com.phoneserver.app.core.AiButler2Core;
import com.phoneserver.app.core.BackupCore;
import java.io.File;
import java.nio.file.*;
/** v6.7.0 audit fix #16: AI ops settings partially ineffective:
 * patrol only ran on page open, backup interval was fixed daily,
 * auto-fix tiers 1/2 behaved the same. */
public class TestV670 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  long now=1_800_000_000_000L, H=3600_000L;
  // patrol due logic
  check("patrol off never due", !AiButler2Core.patrolDue(0,0,now));
  check("patrol never run due", AiButler2Core.patrolDue(0,24,now));
  check("patrol not yet due", !AiButler2Core.patrolDue(now-23*H,24,now));
  check("patrol due at interval", AiButler2Core.patrolDue(now-24*H,24,now));
  check("patrol short interval honoured", AiButler2Core.patrolDue(now-2*H,1,now)
        && !AiButler2Core.patrolDue(now-2*H,24,now));
  // backup due logic follows user interval, not fixed day
  check("backup off never due", !AiButler2Core.backupDue(0,0,now));
  check("backup none yet due", AiButler2Core.backupDue(0,24,now));
  check("backup 6h interval due at 7h", AiButler2Core.backupDue(now-7*H,6,now));
  check("backup 72h interval not due at 25h", !AiButler2Core.backupDue(now-25*H,72,now));
  File snap=File.createTempFile("snap",".zip"); snap.setLastModified(now-25*H);
  check("snapshotDue interval overload", BackupCore.snapshotDue(snap,now,24*H)
        && !BackupCore.snapshotDue(snap,now,72*H)
        && !BackupCore.snapshotDue(snap,now,0)
        && BackupCore.snapshotDue(null,now,24*H)
        && !BackupCore.snapshotDue(null,now,0));
  snap.delete();
  // auto-fix tiers really differ
  check("tier0 blocks medium", AiButler2Core.decision("site.deploy",0,true)
        ==AiButler2Core.Decision.BLOCKED);
  check("tier1 confirms plan", AiButler2Core.decision("site.deploy",1,false)
        ==AiButler2Core.Decision.CONFIRM_PLAN
        && AiButler2Core.decision("site.deploy",1,true)==AiButler2Core.Decision.AUTO);
  check("tier2 medium auto no confirm", AiButler2Core.decision("site.deploy",2,false)
        ==AiButler2Core.Decision.AUTO);
  check("low auto all tiers, high blocked all tiers",
        AiButler2Core.decision("ops.patrol",0,false)==AiButler2Core.Decision.AUTO
        && AiButler2Core.decision("db.drop",2,true)==AiButler2Core.Decision.BLOCKED);
  // wiring: background tick, decoupled checks, interval in backup
  String svc=read("app/src/main/java/com/phoneserver/app/ServerService.java");
  check("server tick runs ops check in background",
        svc.contains("AiButler2Ui.maybeOpsCheck(this)"));
  String ui=read("app/src/main/java/com/phoneserver/app/AiButler2Ui.java");
  check("ops check decoupled + busy guard + save triggers check",
        ui.contains("maybeOpsCheck(Context ctx)")
        && ui.contains("PATROL_BUSY")
        && ui.contains("立即按新间隔检查一次")
        && !ui.contains("maybePatrol"));
  check("tier2 skips confirm dialog, confirm decision not executed",
        ui.contains("if (autofix >= 2) { executePlan(); return; }")
        && ui.contains("Decision.CONFIRM_PLAN"));
  check("ops text honest about background scope",
        ui.contains("服务器运行中会在后台按间隔巡检和备份"));
  String bm=read("app/src/main/java/com/phoneserver/app/BackupManager.java");
  check("backup manager honours interval and off",
        bm.contains("AiButler2Ui.PREF_BACKUP_H")
        && bm.contains("backupH * 3600_000L")
        && bm.contains("if (backupH <= 0) return;")
        && !bm.contains("每天自动备份"));
  String manifest=read("app/src/main/AndroidManifest.xml");
  check("version 6.7.0/138",manifest.contains("versionName=\"6.8.6\"")
        &&manifest.contains("versionCode=\"149\""));
  System.out.println("TestV670: "+passed+" passed, "+failed+" failed");
  if(failed>0)System.exit(1);
 }
}
