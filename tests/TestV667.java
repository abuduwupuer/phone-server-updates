import com.phoneserver.app.core.FingerprintCore;
import com.phoneserver.app.core.SecurityCore;
import java.nio.file.*;
/** v6.6.7 audit fix #13: aggregate biometric state was shown as
 * both fingerprint and face enrolled/available. */
public class TestV667 {
 static int passed, failed;
 static void check(String n, boolean ok){ if(ok)passed++; else {failed++;System.out.println("FAIL: "+n);} }
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 public static void main(String[] a)throws Exception{
  String fp=SecurityCore.fingerprintLine(true,true,FingerprintCore.CAP_OK);
  String face=SecurityCore.faceLine(true,true,FingerprintCore.CAP_OK);
  check("both hardware aggregate not claimed both enrolled",
    fp.contains("有硬件")&&fp.contains("不单独告知")&&!fp.contains("：可用")
    &&face.contains("有硬件")&&face.contains("不单独告知")&&!face.contains("：可用"));
  check("single fingerprint can attribute enrolled",
    SecurityCore.fingerprintLine(true,false,FingerprintCore.CAP_OK).contains("可用（已录入）"));
  check("single face can attribute enrolled",
    SecurityCore.faceLine(true,false,FingerprintCore.CAP_OK).contains("可用（已录入）"));
  check("both hardware none enrolled is aggregate wording",
    SecurityCore.fingerprintLine(true,true,FingerprintCore.CAP_NONE_ENROLLED).contains("系统生物识别未录入")
    &&SecurityCore.faceLine(true,true,FingerprintCore.CAP_NONE_ENROLLED).contains("录入指纹或人脸"));
  check("both hardware unavailable not attributed to one modality",
    SecurityCore.fingerprintLine(true,true,FingerprintCore.CAP_HW_UNAVAILABLE).contains("不能单独判断")
    &&SecurityCore.faceLine(true,true,FingerprintCore.CAP_HW_UNAVAILABLE).contains("不能单独判断"));
  check("missing hardware still explicit",
    SecurityCore.fingerprintLine(false,true,FingerprintCore.CAP_OK).contains("没有指纹硬件")
    &&SecurityCore.faceLine(false,true,FingerprintCore.CAP_OK).contains("不支持"));
  check("legacy aggregate wording generic",
    FingerprintCore.capabilityText(FingerprintCore.CAP_OK).contains("不单独区分")
    &&FingerprintCore.statusText(true,true,FingerprintCore.CAP_OK).contains("系统选择"));
  String manifest=read("app/src/main/AndroidManifest.xml");
  check("version 6.6.7/135",manifest.contains("versionName=\"6.6.7\"")&&manifest.contains("versionCode=\"135\""));
  String main=read("app/src/main/java/com/phoneserver/app/MainActivity.java");
  check("security center passes both hardware flags",
    main.contains("fingerprintLine(hasFingerprint, hasFace, cap)")
    &&main.contains("faceLine(hasFace, hasFingerprint, cap)"));
  System.out.println("TestV667: "+passed+" passed, "+failed+" failed");
  if(failed>0)System.exit(1);
 }
}
