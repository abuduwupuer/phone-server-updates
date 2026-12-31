import com.phoneserver.app.core.*;
import java.nio.file.*;
public class TestV620{
 static int fail=0;
 static void check(String n,boolean ok){System.out.println((ok?"PASS ":"FAIL ")+n);if(!ok)fail++;}
 public static void main(String[] a)throws Exception{
  String m=Files.readString(Path.of("app/src/main/AndroidManifest.xml"));
  check("version 6.6.3/130",m.contains("versionName=\"6.8.1\"")&&m.contains("versionCode=\"144\""));
  check("net fast",HoloCore.Engine.netTargetFor(true,200)>1.3);
  check("net normal",HoloCore.Engine.netTargetFor(true,600)==1.0);
  check("net slow",HoloCore.Engine.netTargetFor(true,3000)<0.5);
  check("net off",HoloCore.Engine.netTargetFor(false,-1)<0.2);
  HoloCore.Engine e=new HoloCore.Engine();e.setState(HoloCore.RUNNING,false);
  for(int i=0;i<200;i++)e.step(0.016);
  double before=e.netFactor();e.setNetwork(false,-1);e.step(0.016);
  check("net smooth not jump",e.netFactor()<before&&e.netFactor()>0.5);
  check("i18n size",I18nCore.size()>=60);
  I18nCore.setCurrent("en");check("en home","Home".equals(I18nCore.t("工作台")));
  check("en fallback","未知词".equals(I18nCore.t("未知词")));
  I18nCore.setCurrent("ja");check("ja server","サーバー".equals(I18nCore.t("服务器")));
  I18nCore.setCurrent("zh-TW");check("tw sites","網站".equals(I18nCore.t("网站")));
  I18nCore.setCurrent("zh");check("zh identity","工作台".equals(I18nCore.t("工作台")));
  check("system en","en".equals(I18nCore.fromSystem("en","US")));
  check("system tw","zh-TW".equals(I18nCore.fromSystem("zh","TW")));
  String ui=Files.readString(Path.of("app/src/main/java/com/phoneserver/app/UiKit.java"));
  check("vector core",ui.contains("drawServerCore")&&ui.contains("setNetwork"));
  check("no payment",!ui.contains("PayWatch")&&!ui.contains("__epay"));
  String main=Files.readString(Path.of("app/src/main/java/com/phoneserver/app/MainActivity.java"));
  check("lang card+net bind",main.contains("I18nCore.CODES")&&main.contains("heroVisual.setNetwork"));
  if(fail>0)System.exit(1);
  System.out.println("TestV620 OK");
 }
}
