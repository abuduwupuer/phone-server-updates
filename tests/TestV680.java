import com.phoneserver.app.core.*;import java.io.*;import java.nio.file.*;
public class TestV680{static int f=0;static void c(String n,boolean b){System.out.println((b?"PASS ":"FAIL ")+n);if(!b)f++;}
static File dir(String n)throws Exception{File d=Files.createTempDirectory(n).toFile();return d;}
static void w(File d,String n,String t)throws Exception{File f=new File(d,n);f.getParentFile().mkdirs();Files.write(f.toPath(),t.getBytes("UTF-8"));}
public static void main(String[]a)throws Exception{
 File tp=dir("tp");w(tp,"think","");w(tp,"public/index.php","<?php");w(tp,"composer.json","{\"require\":{\"php\":\"^8.2\",\"ext-gd\":\"*\"}}");w(tp,"config/database.php","<?php return ['type'=>'mysql'];");new File(tp,"runtime").mkdirs();
 AdaptCore.Plan p=AdaptCore.scan(tp);c("think public",p.publicEntry&&"ThinkPHP".equals(p.framework));c("php from constraint lowest", "8.2".equals(p.phpVersion));c("ext gd",p.extensions.contains("gd"));c("mysql",p.needsMysql);c("rewrite think", "thinkphp".equals(p.rewrite));
 SiteConfig cfg=new SiteConfig();cfg.phpVersion="7.3";AdaptCore.applyAuto(cfg,p);c("apply auto", "8.2".equals(cfg.phpVersion)&&"auto".equals(cfg.adaptMode));
 File plain=dir("plain");w(plain,"index.php","<?php echo 1;");AdaptCore.Plan q=AdaptCore.scan(plain);
 c("unknown php no default",q.phpVersion.isEmpty()&&q.report().contains("不自动选"));c("unknown rewrite",q.rewrite.isEmpty());c("unknown db",!q.needsMysql);
 SiteConfig c2=new SiteConfig();c2.phpVersion="7.4";c2.rewriteTemplate="wordpress";AdaptCore.applyAuto(c2,q);c("auto keeps unknown untouched","7.4".equals(c2.phpVersion)&&"wordpress".equals(c2.rewriteTemplate));
 File old=dir("old");w(old,"index.php","<?php each($a);");c("removed func 7.4","7.4".equals(AdaptCore.scan(old).phpVersion));
 File st=dir("st");w(st,"index.html","hi");c("static","静态网站".equals(AdaptCore.scan(st).runtime));
 String main=new String(Files.readAllBytes(Paths.get("app/src/main/java/com/phoneserver/app/MainActivity.java")),"UTF-8");
 c("choice dialog",main.contains("1 用户自行配置")&&main.contains("2 系统全自动适配")&&main.contains("源码查完了"));
 c("manual no db",main.contains("if (auto && plan.needsMysql"));
 String man=new String(Files.readAllBytes(Paths.get("app/src/main/AndroidManifest.xml")),"UTF-8");
 c("version",man.contains("versionName=\"6.8.1\"")&&man.contains("versionCode=\"144\""));
 if(f>0)System.exit(1);System.out.println("TestV680 OK");
}}
