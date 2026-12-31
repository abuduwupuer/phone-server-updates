import com.phoneserver.app.core.EngineConfigCore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.util.Collections;
/** v6.5.7 fix #2: nginx carries the same protections as builtin
 *  (password, localhost-only, site settings, DB env, rewrite
 *  template, /__mpay/ proxy) or refuses to start. */
public class TestV656 {
    static int passed, failed;
    static void check(String n, boolean ok){ if(ok)passed++; else{failed++;System.out.println("FAIL: "+n);} }
    static String read(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),StandardCharsets.UTF_8);}
    public static void main(String[] a)throws Exception{
        String manifest=read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",manifest.contains("versionName=\"6.6.7\"")&&manifest.contains("versionCode=\"135\""));
        String tpl=read("app/src/main/assets/engines/nginx.conf.tpl");
        String base=EngineConfigCore.render("nginx",tpl,"/data/files","/data/site/public",18081,
                Collections.singletonList(19001),64,"tok123");

        EngineConfigCore.Guard g=new EngineConfigCore.Guard();
        g.localhostOnly=true;
        g.htpasswdPath="/data/files/engines/nginx/conf/.htpasswd";
        g.directoryListing=true;
        g.indexFile="home.php";
        g.custom404="lost.html";
        g.cors=true;
        g.rewriteTemplate="thinkphp";
        g.mpayPort=18082;
        g.phpEnv.put("DB_NAME","shop");
        g.phpEnv.put("DB_PASS","abc123");
        EngineConfigCore.GuardResult r=EngineConfigCore.applyNginxGuard(base,18081,g);
        check("guard applies",r.error==null&&r.config!=null);
        String c=r.config;
        check("localhost bind",c.contains("listen 127.0.0.1:18081;")&&!c.contains("[::]:18081"));
        check("auth basic",c.contains("auth_basic \"PhoneServer\";")&&c.contains("auth_basic_user_file /data/files/engines/nginx/conf/.htpasswd;"));
        check("probe auth off",c.contains("location = /__phoneserver_probe__ {\n            auth_basic off;"));
        check("autoindex on",c.contains("autoindex on;"));
        check("index file",c.contains("index home.php index.php"));
        check("custom 404",c.contains("error_page 404 /lost.html;"));
        check("cors",c.contains("Access-Control-Allow-Origin"));
        check("thinkphp try_files",c.contains("try_files $uri $uri/ /index.php$uri?$query_string;"));
        check("mpay proxy",c.contains("location ^~ /__mpay/")&&c.contains("proxy_pass http://127.0.0.1:18082/;"));
        check("mpay redirect",c.contains("location = /__mpay {"));
        check("db env params",c.contains("fastcgi_param DB_NAME \"shop\";")&&c.contains("fastcgi_param DB_PASS \"abc123\";"));
        check("braces balanced",EngineConfigCore.validateRendered("nginx",c,18081)==null);

        // No password / not localhost: no auth, wildcard listen kept.
        EngineConfigCore.Guard open=new EngineConfigCore.Guard();
        EngineConfigCore.GuardResult r2=EngineConfigCore.applyNginxGuard(base,18081,open);
        check("open site no auth",r2.error==null&&!r2.config.contains("auth_basic \""));
        check("open site wildcard listen",r2.config.contains("listen 18081;"));
        check("autoindex off default",r2.config.contains("autoindex off;"));
        check("auto template kept",r2.config.contains("try_files $uri $uri/ $uri.php /index.php?$query_string;"));

        // SPA + none templates.
        EngineConfigCore.Guard spa=new EngineConfigCore.Guard(); spa.spaMode=true;
        check("spa try_files",EngineConfigCore.applyNginxGuard(base,18081,spa).config
                .contains("try_files $uri $uri/ /index.html;"));
        EngineConfigCore.Guard none=new EngineConfigCore.Guard(); none.rewriteTemplate="none";
        check("none try_files",EngineConfigCore.applyNginxGuard(base,18081,none).config
                .contains("try_files $uri $uri/ =404;"));

        // Fail closed: unsafe env value, missing server block.
        EngineConfigCore.Guard bad=new EngineConfigCore.Guard();
        bad.phpEnv.put("DB_PASS","a$b");
        check("unsafe env refused",EngineConfigCore.applyNginxGuard(base,18081,bad).error!=null);
        check("no server block refused",EngineConfigCore.applyNginxGuard("http {}",18081,g).error!=null);

        // htpasswd format.
        String line=EngineConfigCore.htpasswdLine("user","secret");
        check("htpasswd sha",line.startsWith("user:{SHA}")&&line.endsWith("\n")&&!line.contains("secret"));

        // Wiring: V2Manager resolves protections and fails closed.
        String v2=read("app/src/main/java/com/phoneserver/app/V2Manager.java");
        check("v2 applies guard",v2.contains("applyNginxGuard(config, port, guard)"));
        check("v2 custom rewrites refused",v2.contains("自定义伪静态规则，Nginx 没法保证"));
        check("v2 custom config+protection refused",v2.contains("guard.anyProtection()"));
        check("v2 site password fail closed",v2.contains("站点密码已开启但读不到保存的密码，\"\n                                + \"Nginx 没有启动"));
        check("v2 effective docroot",v2.contains("HttpServerCore.effectiveDocRoot("));
        check("v2 configured mpay port",v2.contains("configuredMpayPort(ctx)"));
        String tools=read("app/src/main/java/com/phoneserver/app/ToolsUi.java");
        check("tools copy honest",tools.contains("用户名填 user 或 admin")&&tools.contains("不会裸奔"));
        System.out.println("TestV656 passed="+passed+" failed="+failed);
        if(failed>0)System.exit(1);
    }
}
