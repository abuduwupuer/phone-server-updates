import com.phoneserver.app.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.zip.*;
public class TestV686 {
 static int pass=0,fail=0;
 static void c(String n,boolean ok){ if(ok){pass++;System.out.println("PASS "+n);}else{fail++;System.out.println("FAIL "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),StandardCharsets.UTF_8);}
 public static void main(String[] a)throws Exception{
  String man=read("app/src/main/AndroidManifest.xml");
  c("version",man.contains("versionName=\"6.8.6\"")&&man.contains("versionCode=\"149\"")&&man.contains("package=\"com.phoneserver.app\""));
  // status source classification via parseCgiOutput through FastCGI-free path:
  // use reflection-free check on source + Result defaults
  PhpCgiCore.Result r=new PhpCgiCore.Result();
  c("status source default", "default-200".equals(r.statusSource));
  String cgi=read("app/src/main/java/com/phoneserver/app/core/PhpCgiCore.java");
  c("php status header source",cgi.contains("php-status-header")&&cgi.contains("rawHeaderNames"));
  String hs=read("app/src/main/java/com/phoneserver/app/core/HttpServerCore.java");
  c("classify500",hs.contains("classify500")&&hs.contains("A/C PHP")&&hs.contains("D PHP空输出"));
  c("evidence body headers",hs.contains("php正文字节")&&hs.contains("php响应头")&&hs.contains("状态来源"));
  c("req id env",hs.contains("PHONE_SERVER_REQ_ID"));
  c("tp probe route",hs.contains("/__veyr_tp")&&hs.contains("VEYR-TP-OK"));
  c("self probe ABCD",hs.contains("A普通PHP")&&hs.contains("C最小ThinkPHP")&&hs.contains("D/install")&&hs.contains("安装表单已显示"));
  String diag=PhpDiagCore.prependPhp("tok123",new File("/tmp"),"/site/root");
  c("diag req stage",diag.contains("REQUEST_START")&&diag.contains("PHONE_SERVER_REQ_ID"));
  c("diag response send ob",diag.contains("RESPONSE_SEND")&&diag.contains("ob_start"));
  String tp=PhpDiagCore.tpEntryPhp(new File("/tmp"),"/site/root");
  c("tp entry stages",tp.contains("VEYR-TP-OK")&&tp.contains("COMPOSER_LOAD")&&tp.contains("THINKPHP_BOOTSTRAP")&&tp.contains("vendor/autoload.php"));
  c("tp entry no db",!tp.contains("DB_PASS")&&!tp.contains("install.lock"));
  // repair: build template zip in memory, site missing/corrupt
  File site=Files.createTempDirectory("mpay686").toFile();
  new File(site,"view/install").mkdirs();
  Files.write(new File(site,"view/install/index.html").toPath(),"CORRUPT".getBytes(StandardCharsets.UTF_8));
  new File(site,"runtime").mkdirs();
  Files.write(new File(site,"runtime/install.lock").toPath(),"{}".getBytes(StandardCharsets.UTF_8));
  Files.write(new File(site,".env").toPath(),"DB_NAME=keepme\n".getBytes(StandardCharsets.UTF_8));
  ByteArrayOutputStream bos=new ByteArrayOutputStream();
  try(ZipOutputStream z=new ZipOutputStream(bos)){
    z.putNextEntry(new ZipEntry("view/install/index.html")); z.write("GOOD".getBytes(StandardCharsets.UTF_8)); z.closeEntry();
    z.putNextEntry(new ZipEntry("app/http/install/controller/InstallController.php")); z.write("<?php //ctl".getBytes(StandardCharsets.UTF_8)); z.closeEntry();
    z.putNextEntry(new ZipEntry(".env")); z.write("DB_NAME=evil\n".getBytes(StandardCharsets.UTF_8)); z.closeEntry();
    z.putNextEntry(new ZipEntry("runtime/install.lock")); z.write("evil".getBytes(StandardCharsets.UTF_8)); z.closeEntry();
  }
  MpayCore.RepairReport rep=MpayCore.repairFromTemplate(new ByteArrayInputStream(bos.toByteArray()),site,true);
  c("repair checked critical only",rep.checked==2);
  c("repair replaced differing",rep.replacedDiffering==1&&"GOOD".equals(read(new File(site,"view/install/index.html").getPath())));
  c("repair restored missing",rep.restoredMissing==1&&new File(site,"app/http/install/controller/InstallController.php").isFile());
  c("repair backup kept",new File(site,"runtime/veyr-repair-backup/view/install/index.html").isFile());
  c("repair env untouched",read(new File(site,".env").getPath()).contains("keepme"));
  c("repair lock untouched",read(new File(site,"runtime/install.lock").getPath()).equals("{}"));
  // installed mode: differing not replaced
  Files.write(new File(site,"view/install/index.html").toPath(),"CUSTOM".getBytes(StandardCharsets.UTF_8));
  MpayCore.RepairReport rep2=MpayCore.repairFromTemplate(new ByteArrayInputStream(bos.toByteArray()),site,false);
  c("installed only missing",rep2.replacedDiffering==0&&"CUSTOM".equals(read(new File(site,"view/install/index.html").getPath())));
  String cap=read("app/src/main/java/com/phoneserver/app/CapabilityRunner.java");
  c("repair wired ensure",cap.contains("repairMpaySite(ctx, existing)"));
  String v2=read("app/src/main/java/com/phoneserver/app/V2Manager.java");
  c("extra pool token",v2.contains("cfg.phpToken = opt.poolToken"));
  System.out.println("TestV686 pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
