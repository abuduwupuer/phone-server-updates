import com.phoneserver.app.core.AiButler2Core;
import com.phoneserver.app.core.AiDiagCore;
import java.nio.file.*;
import java.util.*;

public class TestAiButler2 {
    static int fail=0;
    static void check(String n, boolean ok){ System.out.println((ok?"PASS ":"FAIL ")+n); if(!ok)fail++; }
    public static void main(String[] args) throws Exception {
        String manifest=new String(Files.readAllBytes(Paths.get("app/src/main/AndroidManifest.xml")),"UTF-8");
        check("version 5.4.0/107", manifest.contains("android:versionName=\"5.4.0\"")
            && manifest.contains("android:versionCode=\"107\""));
        // source analysis frameworks
        AiButler2Core.Analysis laravel=AiButler2Core.analyze(
            Arrays.asList("artisan","public/index.php","composer.json",".env.example","database/schema.sql","storage/logs/x"),
            Collections.singletonMap("composer.json","{\"require\":{\"php\":\">=8.2\",\"ext-gd\":\"*\",\"laravel/framework\":\"^11\"}}"));
        check("laravel", laravel.framework.equals("Laravel") && laravel.entry.equals("public/index.php"));
        check("php/ext/sql", laravel.phpRequired.contains("8.2") && laravel.extensions.contains("gd")
            && laravel.sqlFiles.size()==1 && laravel.dbKind.contains("MariaDB"));
        AiButler2Core.Analysis wp=AiButler2Core.analyze(
            Arrays.asList("wp-config.php","index.php","wp-content/themes/a/style.css"), null);
        check("wordpress", wp.framework.equals("WordPress"));
        AiButler2Core.Analysis shop=AiButler2Core.analyze(
            Arrays.asList("index.php","includes/qrpay.php","data/shop.sqlite","install.php"),
            Collections.singletonMap("x","notify_url callback mysql"));
        check("native+callback+installer", shop.framework.contains("PHP") && shop.callback && shop.installer);
        AiButler2Core.Analysis empty=AiButler2Core.analyze(Collections.emptyList(), null);
        check("missing entry", !empty.missing.isEmpty());
        check("dangerous sql", AiButler2Core.dangerousSql("DROP TABLE users;")
            && !AiButler2Core.dangerousSql("CREATE TABLE t(id int); INSERT INTO t VALUES(1);"));
        check("safe db name", AiButler2Core.safeDbName("123-abc.def").startsWith("site_"));
        // tool registry + risk
        check("tools registered", AiButler2Core.tools().size()>=15
            && AiButler2Core.tool("db.create_import")!=null);
        check("low auto", AiButler2Core.decision("ops.patrol",0,false)==AiButler2Core.Decision.AUTO);
        check("medium needs plan", AiButler2Core.decision("site.deploy",1,false)==AiButler2Core.Decision.CONFIRM_PLAN
            && AiButler2Core.decision("site.deploy",1,true)==AiButler2Core.Decision.AUTO);
        check("high blocked", AiButler2Core.decision("db.drop",2,true)==AiButler2Core.Decision.BLOCKED
            && AiButler2Core.decision("shell.exec",2,true)==AiButler2Core.Decision.BLOCKED);
        // plan / diagnosis honesty
        List<String> plan=AiButler2Core.deploymentPlan(laravel,false,false);
        check("plan no fake domain/pay", plan.toString().contains("不伪造域名")
            && plan.toString().contains("不假装已接入"));
        check("domain diagnosis", AiButler2Core.domainDiagnosis(false,true,false).contains("不会伪造"));
        check("pay static not merchant", AiButler2Core.paymentDiagnosis(true,true,true).contains("不是商户接口"));
        // ops + budget + config
        AiDiagCore.Snapshot s=new AiDiagCore.Snapshot();
        s.hasSite=true; s.serverRunning=true; s.tunnelState="ON"; s.storageFreeMb=5000;
        check("ops normal", AiButler2Core.opsFindings(s).get(0).startsWith("巡检正常"));
        s.payManual=2; check("ops manual", AiButler2Core.opsFindings(s).toString().contains("待人工"));
        check("budget", AiButler2Core.budgetExceeded(5,5) && !AiButler2Core.budgetExceeded(5,0));
        check("config error", !AiButler2Core.configError("http://example.com/v1","m").isEmpty()
            && AiButler2Core.configError("https://api.example.com/v1","m").isEmpty());
        // audit sanitizes
        AiButler2Core.Result r=new AiButler2Core.Result();
        r.toolId="ops.patrol"; r.success=true; r.result="token=abc123 https://x.example.com";
        String line=AiButler2Core.auditLine(123,r);
        check("audit sanitized", !line.contains("abc123") && !line.contains("x.example.com"));
        // wiring
        String ui=new String(Files.readAllBytes(Paths.get(
            "app/src/main/java/com/phoneserver/app/AiButler2Ui.java")),"UTF-8");
        String ws=new String(Files.readAllBytes(Paths.get(
            "app/src/main/java/com/phoneserver/app/AiWorkspaceUi.java")),"UTF-8");
        String main=new String(Files.readAllBytes(Paths.get(
            "app/src/main/java/com/phoneserver/app/MainActivity.java")),"UTF-8");
        check("wizard+test+keystore", ui.contains("手动配置") && ui.contains("测试连接")
            && ui.contains("SecureStore.AI_BUTLER_KEY") && ui.contains("maybeShowFirstWizard"));
        check("workspace integrated", ws.contains("AiButler2Ui") && main.contains("maybeShowFirstWizard"));
        check("db import guarded", ui.contains("dangerousSql") && ui.contains("mariaImport")
            && ui.contains("createSnapshot"));
        check("no shell", !ui.contains("Runtime.getRuntime().exec") && !ui.contains("ProcessBuilder"));
        if(fail>0){ System.out.println(fail+" FAILURES"); System.exit(1); }
        System.out.println("ALL PASS");
    }
}
