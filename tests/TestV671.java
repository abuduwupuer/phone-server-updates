import com.phoneserver.app.core.CapabilityCore;
import java.nio.file.*;
import java.util.List;
/** v6.7.2 audit fix #17: WebDAV was manual-upload only, no
 * auto upload and no in-app restore of the uploaded copy. */
public class TestV671 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  long now=1_800_000_000_000L, MIN=60_000L;
  // auto-due logic
  check("auto off never due", !CapabilityCore.webDavAutoDue(false,"20270101-010000-shop.zip","",0,now));
  check("no snapshot not due", !CapabilityCore.webDavAutoDue(true,"","",0,now)
        && !CapabilityCore.webDavAutoDue(true,null,"",0,now));
  check("new snapshot due", CapabilityCore.webDavAutoDue(true,"20270101-010000-shop.zip","20261231-010000-shop.zip",0,now));
  check("already uploaded not due", !CapabilityCore.webDavAutoDue(true,"20270101-010000-shop.zip","20270101-010000-shop.zip",0,now));
  check("retry gate holds 30min", !CapabilityCore.webDavAutoDue(true,"20270101-010000-shop.zip","",now-10*MIN,now)
        && CapabilityCore.webDavAutoDue(true,"20270101-010000-shop.zip","",now-31*MIN,now));
  // PROPFIND parsing: namespaces, encoded names, junk filtered, newest first
  String xml="<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\">"
    +"<d:response><d:href>/dav/</d:href></d:response>"
    +"<d:response><d:href>/dav/20261230-120000-%E5%95%86%E5%BA%97.zip</d:href></d:response>"
    +"<d:response><d:href>https://nas.example/dav/20270101-090000-shop.zip</d:href></d:response>"
    +"<d:response><d:href>/dav/readme.txt</d:href></d:response>"
    +"<d:response><d:href>/dav/20270101-090000-shop.zip</d:href></d:response>"
    +"<d:response><d:href>/dav/..%2Fevil.zip</d:href></d:response>"
    +"</d:multistatus>";
  List<String> names=CapabilityCore.parseWebDavBackups(xml);
  check("listing keeps zips newest first deduped", names.size()==2
        && names.get(0).equals("20270101-090000-shop.zip")
        && names.get(1).endsWith(".zip") && names.get(1).startsWith("20261230"));
  check("listing empty/garbage safe", CapabilityCore.parseWebDavBackups(null).isEmpty()
        && CapabilityCore.parseWebDavBackups("<html>no</html>").isEmpty());
  check("traversal name dropped", !names.toString().contains("evil"));
  // wiring
  String runner=read("app/src/main/java/com/phoneserver/app/CapabilityRunner.java");
  check("runner auto+list+restore wired", runner.contains("maybeAutoWebDav")
        && runner.contains("listWebDavBackups") && runner.contains("\"PROPFIND\"")
        && runner.contains("downloadAndRestoreWebDav")
        && runner.contains("BackupManager.restore(")
        && runner.contains("PREF_WEBDAV_UPLOADED"));
  String ui=read("app/src/main/java/com/phoneserver/app/CapabilityUi.java");
  check("ui auto toggle + restore pick", ui.contains("开自动上传")
        && ui.contains("从 WebDAV 恢复") && ui.contains("webDavRestorePick")
        && ui.contains("恢复前会自动备份"));
  String svc=read("app/src/main/java/com/phoneserver/app/ServerService.java");
  String main=read("app/src/main/java/com/phoneserver/app/MainActivity.java");
  check("tick + app-open trigger auto upload",
        svc.contains("CapabilityRunner.maybeAutoWebDav(this)")
        && main.contains("CapabilityRunner.maybeAutoWebDav(this)"));
  String manifest=read("app/src/main/AndroidManifest.xml");
  check("version 6.7.2/139",manifest.contains("versionName=\"6.8.2\"")
        &&manifest.contains("versionCode=\"145\""));
  System.out.println("TestV671: "+passed+" passed, "+failed+" failed");
  if(failed>0)System.exit(1);
 }
}
