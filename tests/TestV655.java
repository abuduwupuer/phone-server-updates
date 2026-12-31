import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.GuideCore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
/** v6.5.5 fix #1: wizard template entry no longer reads the
 *  deleted faka asset; it generates the blank PHP template. */
public class TestV655 {
    static int passed, failed;
    static void check(String n, boolean ok){ if(ok)passed++; else{failed++;System.out.println("FAIL: "+n);} }
    static String read(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),StandardCharsets.UTF_8);}
    public static void main(String[] a)throws Exception{
        String manifest=read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",manifest.contains("versionName=\"6.6.8\"")&&manifest.contains("versionCode=\"136\""));
        String main=read("app/src/main/java/com/phoneserver/app/MainActivity.java");
        check("no deleted faka asset read",!main.contains("faka-app-ready")&&!main.contains("templates/"));
        check("wizard uses blank template generator",main.contains("CapabilityRunner.deployBlankTemplate(this, true)"));
        check("no faka template promise",!main.contains("发卡商城模板"));
        check("guide copy says blank template",GuideCore.Step.SOURCE.secondary.contains("空白模板")&&GuideCore.Step.SOURCE.body.contains("空白模板"));
        String auto=read("app/src/main/java/com/phoneserver/app/AutoShopUi.java");
        check("autoshop copy honest blank",auto.contains("空白 PHP")&&!auto.contains("现成的网站模板"));
        check("blank php index real",CapabilityCore.blankPhpIndex().contains("<?php"));
        check("template centre still lists blank php",CapabilityCore.templates().stream().anyMatch(t->t.id.equals("php-blank")));
        System.out.println("TestV655 passed="+passed+" failed="+failed);
        if(failed>0)System.exit(1);
    }
}
