import com.phoneserver.app.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
public class TestV687 {
 static int pass=0,fail=0;
 static void c(String n,boolean ok){ if(ok){pass++;System.out.println("PASS "+n);}else{fail++;System.out.println("FAIL "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),StandardCharsets.UTF_8);}
 public static void main(String[] a)throws Exception{
  String man=read("app/src/main/AndroidManifest.xml");
  c("version",man.contains("versionName=\"6.9.0\"")&&man.contains("versionCode=\"152\"")&&man.contains("package=\"com.phoneserver.app\""));
  String poly=PhpDiagCore.globPolyfillPhp();
  c("polyfill conditional",poly.contains("if (!function_exists('glob'))")&&poly.contains("function glob($pattern, $flags = 0)"));
  c("polyfill constants",poly.contains("'GLOB_ONLYDIR'=>8192")&&poly.contains("'GLOB_BRACE'=>1024")&&poly.contains("'GLOB_NOCHECK'=>16"));
  c("polyfill onlydir mark nocheck brace",poly.contains("8192")&&poly.contains("is_dir($hit)")&&poly.contains("1024")&&poly.contains("scandir")&&poly.contains("__veyr_glob_match"));
  c("polyfill empty no match",poly.contains("return $out;")&&poly.contains("if (!$dirs) break;"));
  String prepend=PhpDiagCore.prependPhp("tok123",new File("/tmp"),"/site/root");
  c("prepend has polyfill before diag",prepend.indexOf("function glob(")>=0&&prepend.indexOf("function glob(")<prepend.indexOf("BOOT_01"));
  c("prepend env glob",prepend.contains("glob_user=")&&prepend.contains("glob_onlydir_const="));
  String diag=PhpDiagCore.diagEntryPhp(new File("/tmp"),"/site/root");
  c("diag glob lines",diag.contains("glob_exists=")&&diag.contains("glob_selftest=")&&diag.contains("disable_functions="));
  String cgi=read("app/src/main/java/com/phoneserver/app/core/PhpCgiCore.java");
  boolean globDisabled=false;
  for(String line:cgi.split("\n")){ if(line.contains("disable_functions =")&&(line.contains(",glob")||line.contains("= glob"))) globDisabled=true; }
  c("glob not in disable_functions",!globDisabled&&cgi.contains("glob must never be added"));
  c("other disables kept",cgi.contains("disable_functions = exec,shell_exec,system,")&&cgi.contains("show_source"));
  String diagSrc=read("app/src/main/java/com/phoneserver/app/core/PhpDiagCore.java");
  c("root cause documented",diagSrc.contains("php_glob")||diagSrc.contains("glob compat")&&diagSrc.contains("think\\glob"));
  System.out.println("TestV687 pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
