import com.phoneserver.app.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
public class TestV690 {
 static int pass=0,fail=0;
 static void c(String n,boolean ok){ if(ok){pass++;System.out.println("PASS "+n);}else{fail++;System.out.println("FAIL "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),StandardCharsets.UTF_8);}
 public static void main(String[] a)throws Exception{
  String man=read("app/src/main/AndroidManifest.xml");
  c("version",man.contains("versionName=\"6.9.0\"")&&man.contains("versionCode=\"152\"")&&man.contains("package=\"com.phoneserver.app\""));
  c("workers 2-3",LongRunCore.clampWorkers(0)==2&&LongRunCore.clampWorkers(2)==2&&LongRunCore.clampWorkers(3)==3&&LongRunCore.clampWorkers(99)==3);
  c("memory default 256",LongRunCore.effectiveMemoryMb(0)==256&&LongRunCore.effectiveMemoryMb(256)==256&&LongRunCore.effectiveMemoryMb(99999)==1024);
  c("db conservative",LongRunCore.DB_BUFFER_POOL_MB==64&&MariaDbCore.myCnf(new File("/tmp/m"),3306,64).contains("bind-address=127.0.0.1"));
  c("temp levels",LongRunCore.tempLevel(-1)==-1&&LongRunCore.tempLevel(400)==0&&LongRunCore.tempLevel(450)==1&&LongRunCore.tempLevel(500)==2);
  c("disk levels",LongRunCore.diskLevel(-1)==-1&&LongRunCore.diskLevel(300)==2&&LongRunCore.diskLevel(1000)==1&&LongRunCore.diskLevel(9000)==0);
  c("finite recovery",LongRunCore.recoveryAllowed(2)&&!LongRunCore.recoveryAllowed(3)&&LongRunCore.recoveryBackoffMs(0)==30000&&LongRunCore.recoveryBackoffMs(99)<=600000);
  long now=10L*LongRunCore.WEEKLY_MS;
  c("backup due",LongRunCore.dailyDbDue(0,now)&&!LongRunCore.dailyDbDue(now-1000,now)&&LongRunCore.weeklyFullDue(now-LongRunCore.WEEKLY_MS,now)&&!LongRunCore.weeklyFullDue(now-1000,now));
  c("redact",!LongRunCore.redact("token=abc123 password: xyz eyJ123456789012345678901234").contains("abc123"));
  c("csrf token",LongRunCore.tokenMatches("abc","abc")&&!LongRunCore.tokenMatches("abc","abd")&&!LongRunCore.tokenMatches("",""));
  c("rate limit",LongRunCore.rateAllowed(4,5)&&!LongRunCore.rateAllowed(5,5));
  LongRunCore.Status s=new LongRunCore.Status();
  s.modeOn=true;s.webRunning=true;s.dbRunning=true;s.cloudflaredBundled=true;
  s.domain="shop.example.com";s.siteRoot="/data/sites/x/files";s.logDir="/data/sites/x/data/php";
  s.tempTenthsC=510;s.diskFreeMb=300;
  String lines=String.join("\n",LongRunCore.statusLines(s,now));
  c("status independent",lines.contains("Web：运行中")&&lines.contains("PHP：")&&lines.contains("数据库 MariaDB：运行中")&&lines.contains("Cloudflare Tunnel："));
  c("status honest",lines.contains("不暴露公网")&&lines.contains("不需要开放路由器")&&lines.contains("NOT TESTED")&&lines.contains("不承诺永不被杀"));
  c("status temp disk",lines.contains("停高负载")&&lines.contains("空间不足告警"));
  c("status paths ports",lines.contains("/data/sites/x/files")&&lines.contains("8080")&&lines.contains("3306")&&lines.contains("shop.example.com → 127.0.0.1:8080"));
  String svc=read("app/src/main/java/com/phoneserver/app/ServerService.java");
  c("wired pool+guard",svc.contains("LongRunCore.PREF_MODE")&&svc.contains("checkLongRunAnomaly")&&svc.contains("温度过高停高负载"));
  String bak=read("app/src/main/java/com/phoneserver/app/BackupManager.java");
  c("wired backups",bak.contains("maybeLongRunBackups")&&bak.contains("每周完整备份")&&bak.contains("writeDbOnlyBackup"));
  String ui=read("app/src/main/java/com/phoneserver/app/MainActivity.java");
  c("wired ui",ui.contains("个人商城长期运行模式")&&ui.contains("showLongRunHealth")&&ui.contains("一键健康检查（长期运行）"));
  String dom=read("app/src/main/java/com/phoneserver/app/DomainUi.java");
  c("tunnel token existing",dom.contains("Cloudflare 隧道 Token")&&svc.contains("TUNNEL_TOKEN"));
  c("mpay tab kept",read("app/src/main/java/com/phoneserver/app/core/MpayCore.java").length()>0&&ui.contains("MPay"));
  c("glob kept",PhpDiagCore.globPolyfillPhp().contains("namespace think {"));
  System.out.println("TestV690 pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
