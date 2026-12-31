import com.phoneserver.app.core.AiWorkspaceCore;
import java.nio.file.*;
/** v6.7.0 audit fix #15: AI chat is keyword diagnosis, not a
 * general chatbot, and payment answers said "removed" while
 * the MPay tab exists. */
public class TestV669 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  String pay=AiWorkspaceCore.PAYMENT_GUIDANCE_TEXT;
  check("payment answer points to MPay tab", pay.contains("MPay")&&pay.contains("底部"));
  check("payment answer no bare removed claim", !pay.contains("已移除收款功能"));
  check("payment answer covers listener+params", pay.contains("监听助手")&&pay.contains("复制商城支付参数"));
  check("payment answer honest about real-pay check", pay.contains("小额真付")&&pay.contains("不能保证自动确认"));
  check("mpay question routed to payment", AiWorkspaceCore.isPaymentQuestion("MPay 怎么收款"));
  check("listener question routed to payment", AiWorkspaceCore.isPaymentQuestion("监听助手怎么装"));
  check("scope says not general chat", AiWorkspaceCore.SCOPE_TEXT.contains("不是通用聊天"));
  check("unknown topic refused honestly", !AiWorkspaceCore.isKnownTopic("帮我写一首诗")
        && AiWorkspaceCore.UNKNOWN_TOPIC_TEXT.contains("不是通用聊天"));
  check("known topics still diagnosed", AiWorkspaceCore.isKnownTopic("网站为什么打不开")
        && AiWorkspaceCore.isKnownTopic("数据库连不上")
        && AiWorkspaceCore.isKnownTopic("外网域名打不开"));
  String ui=read("app/src/main/java/com/phoneserver/app/AiWorkspaceUi.java");
  check("ui uses guidance not removed text", ui.contains("PAYMENT_GUIDANCE_TEXT")&&!ui.contains("PAYMENT_REMOVED_TEXT"));
  check("ui shows scope and unknown branch", ui.contains("SCOPE_TEXT")&&ui.contains("UNKNOWN_TOPIC_TEXT"));
  String manifest=read("app/src/main/AndroidManifest.xml");
  check("version 6.7.0/137",manifest.contains("versionName=\"6.7.1\"")&&manifest.contains("versionCode=\"139\""));
  System.out.println("TestV669: "+passed+" passed, "+failed+" failed");
  if(failed>0)System.exit(1);
 }
}
