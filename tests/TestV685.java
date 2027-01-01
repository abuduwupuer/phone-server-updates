import com.phoneserver.app.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
public class TestV685 {
 static int pass=0,fail=0;
 static void c(String n,boolean ok){ if(ok){pass++;System.out.println("PASS "+n);}else{fail++;System.out.println("FAIL "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),StandardCharsets.UTF_8);}
 public static void main(String[] a)throws Exception{
  String man=read("app/src/main/AndroidManifest.xml");
  c("version",man.contains("versionName=\"6.9.0\"")&&man.contains("versionCode=\"152\"")&&man.contains("package=\"com.phoneserver.app\""));
  File data=Files.createTempDirectory("diag685").toFile();
  String php=PhpDiagCore.prependPhp("tok123",data,"/site/root");
  c("guard kept",php.contains("hash_equals('tok123'"));
  c("diag switch server var",php.contains("$_SERVER['PHONE_SERVER_DIAG']"));
  c("boot01 proof",php.contains("BOOT_01 REQUEST_START"));
  c("boot02",php.contains("BOOT_02 diag-initialized"));
  c("boot stages infer",php.contains("BOOT_03")&&php.contains("BOOT_10")&&php.contains("BOOT_LAST"));
  c("env snapshot full",php.contains("php_ini_loaded_file")&&php.contains("extension_dir")&&php.contains("SCRIPT_FILENAME")&&php.contains("runtime_perms")&&php.contains("missing_ext"));
  c("trace capped",php.contains("getTrace"));
  c("no query/cookie",!php.contains("QUERY_STRING")&&!php.contains("COOKIE"));
  String entry=PhpDiagCore.diagEntryPhp(data,"/site/root");
  c("diag entry marker",entry.contains("VEYR-DIAG-OK")&&entry.contains("BOOT_DIAG"));
  c("diag entry no framework",!entry.contains("vendor/autoload")&&!entry.contains("think\\\\App"));
  c("diag entry probes",entry.contains("runtime_rename")&&entry.contains("session_start")&&entry.contains("ext_missing"));
  String hs=read("app/src/main/java/com/phoneserver/app/core/HttpServerCore.java");
  c("diag entry token gate",hs.contains("/__veyr_diag")&&hs.contains("diagToken")&&hs.contains("MessageDigest.isEqual"));
  c("self probe",hs.contains("selfProbeMpay")&&hs.contains("loopbackProbe")&&hs.contains("lastSelfProbe"));
  c("java evidence",hs.contains("javaDiagEvidence")&&hs.contains("Java侧实证"));
  c("install gate kept",hs.contains("tryInstallGate"));
  System.out.println("TestV685 pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
