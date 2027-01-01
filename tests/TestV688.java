import com.phoneserver.app.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
public class TestV688 {
 static int pass=0,fail=0;
 static void c(String n,boolean ok){ if(ok){pass++;System.out.println("PASS "+n);}else{fail++;System.out.println("FAIL "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),StandardCharsets.UTF_8);}
 public static void main(String[] a)throws Exception{
  String man=read("app/src/main/AndroidManifest.xml");
  c("version",man.contains("versionName=\"6.9.0\"")&&man.contains("versionCode=\"152\"")&&man.contains("package=\"com.phoneserver.app\""));
  String poly=PhpDiagCore.globPolyfillPhp();
  c("namespace think glob",poly.contains("namespace think {")&&poly.contains("function_exists('think\\\\glob')"));
  c("namespace route glob",poly.contains("namespace think\\route {"));
  c("namespace app install glob",poly.contains("app\\service\\system\\install"));
  c("impl no fnmatch",poly.contains("__veyr_glob_impl")&&poly.contains("__veyr_glob_match")&&!poly.contains("fnmatch"));
  c("global conditional",poly.contains("if (!function_exists('glob'))"));
  String prepend=PhpDiagCore.prependPhp("tok123",new File("/tmp"),"/site/root");
  c("prepend compat markers",prepend.contains("COMPAT_GLOB_FILE_LOADED")&&prepend.contains("COMPAT_GLOB_FUNCTION_EXISTS")&&prepend.contains("COMPAT_GLOB_TEST_PASSED")&&prepend.contains("COMPAT_GLOB_DIRECTORY_SCAN_PASSED"));
  c("prepend think glob before boot",prepend.indexOf("namespace think {")>=0&&prepend.indexOf("namespace think {")<prepend.indexOf("BOOT_01"));
  c("prepend namespace wrapped",prepend.startsWith("<?php")&&prepend.contains("namespace {\n"));
  String cgi=read("app/src/main/java/com/phoneserver/app/core/PhpCgiCore.java");
  c("guard versioned",cgi.contains("guard-v688.php")&&cgi.contains("clearOpcacheFileCache(dataDir)"));
  String diag=PhpDiagCore.diagEntryPhp(new File("/tmp"),"/site/root");
  c("diag think glob",diag.contains("think_glob_exists=")&&diag.contains("compat_glob_file_loaded=v688"));
  System.out.println("TestV688 pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
