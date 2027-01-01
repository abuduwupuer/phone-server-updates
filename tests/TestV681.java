import com.phoneserver.app.core.*;import java.io.*;import java.nio.file.*;import java.util.zip.*;
public class TestV681{static int f=0;static void c(String n,boolean b){System.out.println((b?"PASS ":"FAIL ")+n);if(!b)f++;}
static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
public static void main(String[]a)throws Exception{
 // bundled MPay template exists and is a real MPay package
 File zip=new File("app/src/main/assets/templates/mpay-v1.4.0.zip");
 c("template bundled",zip.isFile()&&zip.length()>1000000);
 boolean pub=false,watch=false,install=false;
 try(ZipFile z=new ZipFile(zip)){java.util.Enumeration<? extends ZipEntry> e=z.entries();
  while(e.hasMoreElements()){String n=e.nextElement().getName();
   if(n.equals("public/index.php"))pub=true;
   if(n.equals("app/command/PaymentWatchCommand.php"))watch=true;
   if(n.startsWith("view/install/"))install=true;}}
 c("template is mpay",pub&&watch&&install);
 String runner=read("app/src/main/java/com/phoneserver/app/CapabilityRunner.java");
 c("ensure deploys template",runner.contains("ensureMpaySite")&&runner.contains("MPAY_TEMPLATE_ASSET")&&runner.contains("templates/mpay-v1.4.0.zip"));
 c("existing reused",runner.contains("SiteStore.Site existing = findMpaySite(ctx);"));
 c("php83 thinkphp",runner.contains("cfg.phpVersion = \"8.3\"")&&runner.contains("cfg.rewriteTemplate = \"thinkphp\""));
 c("db auto setup",runner.contains("setupMpayDatabase")&&runner.contains("createDatabaseSql"));
 c("start ensures not refuses",runner.contains("ensureMpaySite(ctx, deployNote)")&&!runner.contains("先回工作台上传你的 MPay"));
 c("start catch throwable",runner.contains("catch (Throwable e)")&&runner.contains("MPay 启动失败（已拦下"));
 String v2=read("app/src/main/java/com/phoneserver/app/V2Manager.java");
 c("v2 catch throwable",v2.contains("class-load Errors (VerifyError)"));
 String http=read("app/src/main/java/com/phoneserver/app/core/HttpServerCore.java");
 c("host route extracted",http.contains("private ProxyOutcome tryHostRoute"));
 c("mpay proxy extracted",http.contains("private ProxyOutcome tryMpayProxy"));
 c("serveSite extracted registers",http.contains("private ServeResult serveSite"));
 String core=read("app/src/main/java/com/phoneserver/app/core/MpayCore.java");
 c("next step no upload",core.contains("不用再上传源码")&&!core.contains("回工作台上传你的 MPay"));
 String man=read("app/src/main/AndroidManifest.xml");
 c("version",man.contains("versionName=\"6.8.6\"")&&man.contains("versionCode=\"149\""));
 if(f>0)System.exit(1);System.out.println("TestV681 OK");
}}
