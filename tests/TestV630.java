import java.nio.file.*;
public class TestV630{
 static int fail=0;
 static void check(String n,boolean ok){System.out.println((ok?"PASS ":"FAIL ")+n);if(!ok)fail++;}
 public static void main(String[] a)throws Exception{
  String m=Files.readString(Path.of("app/src/main/AndroidManifest.xml"));
  check("version 6.6.3/130 package unchanged",m.contains("versionName=\"6.8.7\"")&&m.contains("versionCode=\"150\"")&&m.contains("package=\"com.phoneserver.app\""));
  String s=Files.readString(Path.of("app/src/main/res/values/strings.xml"));
  check("app name VEYR Server",s.contains("<string name=\"app_name\">VEYR Server</string>"));
  String main=Files.readString(Path.of("app/src/main/java/com/phoneserver/app/MainActivity.java"));
  check("brand header+about",main.contains("\"VEYR Server\"")&&main.contains("MOBILE SERVER · AI OPERATIONS"));
  check("splash",Files.exists(Path.of("app/src/main/res/drawable/splash_bg.xml"))&&Files.exists(Path.of("app/src/main/res/drawable-nodpi/veyr_splash.png")));
  check("adaptive icons",Files.exists(Path.of("app/src/main/res/drawable-nodpi/ic_launcher_fg.png"))&&Files.exists(Path.of("app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png")));
  check("no payment",!main.contains("PayWatch")&&!main.contains("__epay"));
  if(fail>0)System.exit(1);
  System.out.println("TestV630 OK");
 }
}
