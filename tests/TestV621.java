import java.nio.file.*;
public class TestV621{
 static int fail=0;
 static void check(String n,boolean ok){System.out.println((ok?"PASS ":"FAIL ")+n);if(!ok)fail++;}
 static String read(String f)throws Exception{return Files.readString(Path.of("app/src/main/java/com/phoneserver/app/"+f));}
 public static void main(String[] a)throws Exception{
  String m=Files.readString(Path.of("app/src/main/AndroidManifest.xml"));
  check("version 6.6.3/130",m.contains("versionName=\"6.7.4\"")&&m.contains("versionCode=\"142\""));
  String ui=read("UiKit.java");
  check("eye helper",ui.contains("addSecretEye")&&ui.contains("ic_menu_view")
    &&ui.contains("TYPE_TEXT_VARIATION_VISIBLE_PASSWORD")&&ui.contains("clearOnHide"));
  check("domain tokens eye",read("DomainUi.java").contains("SecureStore.TUNNEL_TOKEN")
    &&read("DomainUi.java").contains("FreeDomainSync.SECRET")
    &&read("DomainUi.java").split("addSecretEye").length>=3);
  check("db pass eye keep",read("DatabaseUi.java").contains("addSecretEye(activity, e, null, false)"));
  check("ai key eye",read("AiWorkspaceUi.java").contains("AI_BUTLER_KEY")
    &&read("AiButler2Ui.java").contains("addSecretEye"));
  check("webdav ftp smtp eye",read("CapabilityUi.java").contains("WEBDAV_PASSWORD")
    &&read("ToolsUi.java").contains("FTP_PASSWORD")&&read("ToolsUi.java").contains("SMTP_PASSWORD"));
  check("access+lock+move eye",read("MainActivity.java").contains("sitePasswordKey")
    &&read("AccountUi.java").split("addSecretEye").length>=8);
  check("no payment",!ui.contains("PayWatch")&&!ui.contains("__epay"));
  if(fail>0)System.exit(1);
  System.out.println("TestV621 OK");
 }
}
