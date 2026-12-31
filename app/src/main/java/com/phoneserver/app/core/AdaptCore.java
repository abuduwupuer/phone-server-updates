package com.phoneserver.app.core;
import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;
import java.util.*;import java.util.regex.*;
/** v6.8.0 evidence-based adaptation. No evidence = unknown, never a default. */
public final class AdaptCore{
 private AdaptCore(){}
 public static final class Plan{
  public String runtime="未查明",framework="",entry="",phpConstraint="",phpVersion="",phpEvidence="",database="未查明",rewrite="",rewriteEvidence="",installPath="";
  public boolean needsMysql,hasSqlite,composerMissingVendor,publicEntry;
  public final List<String> extensions=new ArrayList<>(),writable=new ArrayList<>(),evidence=new ArrayList<>(),unknowns=new ArrayList<>(),actions=new ArrayList<>();
  public String report(){
   StringBuilder s=new StringBuilder("源码检查结果（只按查到的实际情况，不套默认）\n");
   s.append("类型：").append(runtime).append(framework.isEmpty()?"":" / "+framework).append("\n入口：").append(entry.isEmpty()?"未查明":entry);
   s.append("\nPHP：").append(phpVersion.isEmpty()?"未查明，不自动选版本":"选 "+phpVersion+"（"+phpEvidence+"）");
   if(!extensions.isEmpty())s.append("\nPHP扩展要求：").append(String.join(", ",extensions));
   s.append("\n数据库：").append(database).append("\n伪静态：").append(rewrite.isEmpty()?"未查明，不自动套模板":rewrite+"（"+rewriteEvidence+"）");
   if(!installPath.isEmpty())s.append("\n安装入口：").append(installPath);
   if(composerMissingVendor)s.append("\n依赖：composer.json 存在但 vendor 缺失，需安装依赖");
   if(!writable.isEmpty())s.append("\n需可写目录：").append(String.join(", ",writable));
   if(!unknowns.isEmpty()){s.append("\n待确认（不会默认）：");for(String u:unknowns)s.append("\n· ").append(u);}
   return s.toString();
  }
 }
 public static Plan scan(File root){
  Plan p=new Plan();if(root==null||!root.isDirectory()){p.unknowns.add("源码目录读不到");return p;}
  SiteDiagCore.Diag d=SiteDiagCore.diagnose(root);p.framework=d.framework;p.installPath=d.installPath;p.needsMysql=d.needsMysql;p.hasSqlite=d.hasSqlite;p.composerMissingVendor=d.composerMissingVendor;
  boolean php=new File(root,"index.php").isFile()||new File(root,"public/index.php").isFile()||new File(root,"composer.json").isFile();
  if(new File(root,"pom.xml").isFile()||new File(root,"build.gradle").isFile())p.runtime="Java";
  else if(php)p.runtime="PHP";
  else if(new File(root,"package.json").isFile())p.runtime="Node.js（APP不能直接运行）";
  else if(new File(root,"requirements.txt").isFile()||new File(root,"manage.py").isFile())p.runtime="Python（APP不能直接运行）";
  else if(new File(root,"index.html").isFile())p.runtime="静态网站";
  else p.unknowns.add("运行类型：没查到 PHP/Java/静态入口");
  if(new File(root,"public/index.php").isFile()&&!new File(root,"index.php").isFile()){p.entry="public/index.php";p.publicEntry=true;}
  else if(new File(root,"index.php").isFile())p.entry="index.php";
  else if(new File(root,"index.html").isFile())p.entry="index.html";
  else if(!p.installPath.isEmpty())p.entry=p.installPath.substring(1);
  else p.unknowns.add("入口文件");
  String composer=read(new File(root,"composer.json"),512*1024);
  p.phpConstraint=EasyCore.composerPhpConstraint(root);
  if(p.phpConstraint==null){Matcher m=Pattern.compile("\"platform\"\\s*:\\s*\\{[^}]*\"php\"\\s*:\\s*\"([^\"]+)\"").matcher(composer);if(m.find())p.phpConstraint=m.group(1);}
  if(p.phpConstraint==null){String readme=read(new File(root,"readme.txt"),256*1024)+read(new File(root,"README.md"),256*1024);Matcher m=Pattern.compile("(?i)(?:requires php|php\\s*>=|php版本[^0-9]*)([0-9]+\\.[0-9]+)").matcher(readme);if(m.find())p.phpConstraint=">="+m.group(1);}
  if(p.phpConstraint!=null&&!p.phpConstraint.trim().isEmpty()){
   // Lowest bundled satisfying version: derived from constraint, not app default.
   for(PhpVersionCore.Version v:PhpVersionCore.VERSIONS)if(EasyCore.satisfies(v.id,p.phpConstraint)){p.phpVersion=v.id;break;}
   p.phpEvidence="源码声明 PHP "+p.phpConstraint;
   if(p.phpVersion.isEmpty())p.unknowns.add("PHP版本：源码要求 "+p.phpConstraint+"，内置版本都不满足");
  }else if("PHP".equals(p.runtime)&&EasyCore.siteUsesRemovedInPhp8(root)){p.phpVersion="7.4";p.phpEvidence="源码用了 PHP8 已移除函数";}
  else if("PHP".equals(p.runtime))p.unknowns.add("PHP版本：源码没声明要求，手动选或看安装页提示");
  Matcher em=Pattern.compile("\"ext-([a-zA-Z0-9_-]+)\"\\s*:").matcher(composer);while(em.find())if(!p.extensions.contains(em.group(1)))p.extensions.add(em.group(1));
  if(p.needsMysql&&p.hasSqlite)p.database="MySQL与SQLite都有痕迹，需确认";
  else if(p.needsMysql)p.database="MySQL（查到连接/安装证据）";
  else if(p.hasSqlite)p.database="SQLite（查到配置/数据库文件）";
  else if("PHP".equals(p.runtime))p.unknowns.add("数据库：没查到 MySQL/SQLite 明确证据，不自动建库");
  else p.database="不适用/未查明";
  if(new File(root,".htaccess").isFile()){RewriteCore.Rules r=RewriteCore.loadForSite(root,"auto","");if(!r.rules.isEmpty()){p.rewrite="auto";p.rewriteEvidence="读取源码 .htaccess "+r.rules.size()+" 条";}}
  if(p.rewrite.isEmpty()&&!p.framework.isEmpty()&&!"PHP".equals(p.framework)){p.rewrite=EasyCore.autoRewriteTemplate(p.framework);p.rewriteEvidence="查到 "+p.framework+" 框架标志";}
  if(p.rewrite.isEmpty()&&"PHP".equals(p.runtime))p.unknowns.add("伪静态：没查到 .htaccess/框架标志，不自动套模板");
  for(String n:new String[]{"runtime","storage","cache","uploads","upload","data","public/storage","bootstrap/cache"})if(new File(root,n).isDirectory())p.writable.add(n);
  p.evidence.add(p.report());return p;
 }
 static String read(File f,int max){try{if(f.isFile()&&f.length()<=max)return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);}catch(Exception ignored){}return "";}
 /** Apply only evidenced items. Returns applied descriptions. */
 public static List<String> applyAuto(SiteConfig cfg,Plan p){
  List<String> done=new ArrayList<>();cfg.adaptMode="auto";
  if(!p.phpVersion.isEmpty()){cfg.phpVersion=p.phpVersion;cfg.phpDefault83Migrated=true;done.add("PHP "+p.phpVersion);}
  if(!p.rewrite.isEmpty()){cfg.rewriteTemplate=p.rewrite;done.add("伪静态 "+p.rewrite);}
  if(p.publicEntry)done.add("入口 public/index.php（启动自动切 public）");
  if(p.needsMysql&&!p.hasSqlite)done.add("MySQL 建库");
  if(p.hasSqlite&&!p.needsMysql)done.add("SQLite 不建 MySQL 库");
  return done;
 }
 public static String choiceText(Plan p){return p.report()+"\n\n选一种：\n1 用户自行配置适配：APP不自动改PHP/伪静态/数据库，你去服务器页自己选。\n2 系统全自动适配：只按上面查到的实际情况配，查不到的不默认、不乱配，会列待确认。";}
}
