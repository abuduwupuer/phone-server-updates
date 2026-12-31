import com.phoneserver.app.core.UiPalette;
import java.nio.file.*;
public class TestUi610 {
 static void check(String n, boolean ok){ if(!ok) throw new AssertionError(n); System.out.println("PASS "+n); }
 public static void main(String[] a) throws Exception {
  check("tokens", UiPalette.PAGE_PADDING_DP==16 && UiPalette.CARD_RADIUS_DP==20 && UiPalette.CARD_SPACING_DP==12 && UiPalette.BUTTON_HEIGHT_DP==48 && UiPalette.ICON_SIZE_DP==24);
  check("type", UiPalette.TEXT_PAGE_TITLE==22f && UiPalette.TEXT_BODY==14f && UiPalette.TEXT_AUX==12f && UiPalette.TEXT_METRIC==28f);
  String manifest=Files.readString(Path.of("app/src/main/AndroidManifest.xml"));
  check("version 6.5.0/118", manifest.contains("android:versionName=\"6.5.0\"") && manifest.contains("android:versionCode=\"118\""));
  String ui=Files.readString(Path.of("app/src/main/java/com/phoneserver/app/UiKit.java"));
  String ai=Files.readString(Path.of("app/src/main/java/com/phoneserver/app/AiWorkspaceUi.java"));
  check("short labels", ui.contains("case \"启动服务器\": return \"启动\"") && ui.contains("网站详情"));
  check("ai concise", ai.contains("\"AI 管家\"") && ai.contains("部署、检查、修复。危险操作先确认。") && ai.contains("\"快捷操作\""));
  check("no payment ui", !ui.contains("收款中心") && !ai.contains("收款中心"));
  System.out.println("TestUi610 all pass");
 }
}
