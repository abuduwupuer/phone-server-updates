import com.phoneserver.app.core.I18nCore;
import java.nio.file.*;
/** v6.6.8 audit fix #14: four-language coverage was ~79 short labels;
 * dialogs/status/notifications stayed Chinese with no honest note. */
public class TestV668 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  check("dictionary substantially expanded", I18nCore.size()>=280);
  I18nCore.setCurrent("en");
  check("dialog buttons translated","Got it".equals(I18nCore.t("知道了"))&&"Close".equals(I18nCore.t("关闭")));
  check("composite status phrase translated", I18nCore.t("状态：运行中").contains("Running")&&!I18nCore.t("状态：运行中").contains("运行中"));
  check("composite site line partially translated", I18nCore.t("当前网站「商城」").contains("Current site"));
  check("coverage note honest in English", I18nCore.coverageNote().contains("remain in Chinese"));
  I18nCore.setCurrent("ja");
  check("japanese dialog translated","了解".equals(I18nCore.t("知道了")));
  check("japanese composite translated", I18nCore.t("状態：运行中".replace("状態","状态")).contains("稼働中"));
  I18nCore.setCurrent("zh-TW");
  check("traditional translated","複製網址".equals(I18nCore.t("复制网址")));
  I18nCore.setCurrent("zh");
  check("zh unchanged","知道了".equals(I18nCore.t("知道了")));
  check("unknown never blank", I18nCore.t("不存在的词xyz").length()>0);
  String manifest=read("app/src/main/AndroidManifest.xml");
  check("version 6.6.8/136",manifest.contains("versionName=\"6.8.2\"")&&manifest.contains("versionCode=\"145\""));
  String main=read("app/src/main/java/com/phoneserver/app/MainActivity.java");
  check("language page shows coverage note", main.contains("I18nCore.coverageNote()"));
  String notify=read("app/src/main/java/com/phoneserver/app/Notify.java");
  check("notifications go through i18n", notify.contains("I18nCore.t(title)")&&notify.contains("I18nCore.t(text)"));
  System.out.println("TestV668: "+passed+" passed, "+failed+" failed");
  if(failed>0)System.exit(1);
 }
}
