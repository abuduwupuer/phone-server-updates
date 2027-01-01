import com.phoneserver.app.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
public class TestV684 {
 static int pass=0,fail=0;
 static void c(String n,boolean ok){ if(ok){pass++;System.out.println("PASS "+n);}else{fail++;System.out.println("FAIL "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),StandardCharsets.UTF_8);}
 public static void main(String[] a)throws Exception{
  String man=read("app/src/main/AndroidManifest.xml");
  c("version",man.contains("versionName=\"6.8.5\"")&&man.contains("versionCode=\"148\"")&&man.contains("package=\"com.phoneserver.app\""));
  File data=Files.createTempDirectory("diag").toFile();
  String php=PhpDiagCore.prependPhp("tok123",data,"/site/root");
  c("guard kept",php.contains("hash_equals('tok123'"));
  c("diag switch lock",php.contains("install.lock")&&php.contains("PHONE_SERVER_DIAG"));
  c("fatal capture",php.contains("register_shutdown_function")&&php.contains("E_COMPILE_ERROR"));
  c("error handler",php.contains("set_error_handler"));
  c("exception handler",php.contains("set_exception_handler"));
  c("fallback log",php.contains("diagnostics/mpay")&&php.contains("runtime/mpay-diagnostic.log")&&php.contains("php://stderr"));
  c("no query/cookie",!php.contains("QUERY_STRING")&&!php.contains("COOKIE"));
  c("redact",php.contains("password|passwd"));
  // writePhpIni always prepends
  File files=Files.createTempDirectory("files").toFile();
  File ini=new File(data,"php.ini");
  PhpCgiCore.Options o=new PhpCgiCore.Options(); o.diagnosticSiteRoot=files.getAbsolutePath();
  PhpCgiCore.writePhpIni(ini,files,data,o);
  String iniText=read(ini.getAbsolutePath());
  c("ini prepend",iniText.contains("auto_prepend_file"));
  c("guard file written",new File(data,"php/guard.php").isFile());
  // opcache clear
  File oc=new File(data,"php/opcache-8.3/sub"); oc.mkdirs();
  Files.write(new File(oc,"x.bin").toPath(),new byte[]{1});
  c("opcache cleared",PhpDiagCore.clearOpcacheFileCache(data)>0&&!new File(data,"php/opcache-8.3").exists());
  String ss=read("app/src/main/java/com/phoneserver/app/ServerService.java");
  String v2=read("app/src/main/java/com/phoneserver/app/V2Manager.java");
  c("main pin 8.3",ss.contains("MPay 需要 PHP 8.3"));
  c("extra pin 8.3",v2.contains("same MPay PHP 8.3 pin"));
  c("diag wired both",ss.contains("diagnosticSiteRoot")&&v2.contains("diagnosticSiteRoot"));
  String hs=read("app/src/main/java/com/phoneserver/app/core/HttpServerCore.java");
  c("diag env after sanitize",hs.contains("PHONE_SERVER_DIAG"));
  c("diag in diagnostic page",hs.contains("独立诊断"));
  System.out.println("TestV684 pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
