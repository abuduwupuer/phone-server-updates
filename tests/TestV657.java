import com.phoneserver.app.core.EngineConfigCore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
/** v6.5.7 fix #3: Apache/Lighttpd fake retention removed. Their
 *  binaries were excluded from the APK while copy claimed they were
 *  retained for compatibility. Now: legacy stored values migrate to
 *  builtin (persisted + logged), labels say removed, no templates or
 *  binaries ship, nginx/builtin unchanged. */
public class TestV657 {
    static int passed, failed;
    static void check(String n, boolean ok){ if(ok)passed++; else{failed++;System.out.println("FAIL: "+n);} }
    static String read(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),StandardCharsets.UTF_8);}
    public static void main(String[] a)throws Exception{
        String manifest=read("app/src/main/AndroidManifest.xml");
        check("version 6.5.9/127",manifest.contains("versionName=\"6.5.9\"")&&manifest.contains("versionCode=\"127\""));

        // Legacy values migrate to builtin, never a missing binary.
        check("apache -> builtin",EngineConfigCore.sanitizeEngine("apache").equals("builtin"));
        check("lighttpd -> builtin",EngineConfigCore.sanitizeEngine("Lighttpd").equals("builtin"));
        check("nginx kept",EngineConfigCore.sanitizeEngine("nginx").equals("nginx"));
        check("builtin kept",EngineConfigCore.sanitizeEngine("builtin").equals("builtin"));
        check("removed detected",EngineConfigCore.isRemovedEngine("apache")
                &&EngineConfigCore.isRemovedEngine(" lighttpd ")
                &&!EngineConfigCore.isRemovedEngine("nginx")
                &&!EngineConfigCore.isRemovedEngine(null));
        check("no binary for removed",EngineConfigCore.binaryName("apache")==null
                &&EngineConfigCore.binaryName("lighttpd")==null
                &&"libnginx.so".equals(EngineConfigCore.binaryName("nginx")));
        check("label honest",EngineConfigCore.label("apache").contains("已移除")
                &&EngineConfigCore.label("lighttpd").contains("自动改用自研引擎")
                &&!EngineConfigCore.label("apache").contains("2.4.72"));

        // Nothing fake ships: templates/mime/binaries gone, nginx stays.
        check("httpd tpl gone",!new File("app/src/main/assets/engines/httpd.conf.tpl").exists());
        check("lighttpd tpl gone",!new File("app/src/main/assets/engines/lighttpd.conf.tpl").exists());
        check("apache mime gone",!new File("app/src/main/assets/engines/apache-mime.types").exists());
        check("nginx tpl stays",new File("app/src/main/assets/engines/nginx.conf.tpl").isFile());
        check("libhttpd gone",!new File("app/src/main/jniLibs/arm64-v8a/libhttpd.so").exists());
        check("liblighttpd gone",!new File("app/src/main/jniLibs/arm64-v8a/liblighttpd.so").exists());
        check("libnginx stays",new File("app/src/main/jniLibs/arm64-v8a/libnginx.so").isFile());

        // Wiring: migration persisted + logged, start refuses removed,
        // copy no longer claims retention, build script has no
        // check-then-exclude for the removed binaries.
        String v2=read("app/src/main/java/com/phoneserver/app/V2Manager.java");
        check("migration persisted",v2.contains("isRemovedEngine(stored)")
                &&v2.contains(".putString(\"engine\", EngineConfigCore.BUILTIN)"));
        check("migration logged",v2.contains("已自动切换，网站照常启动"));
        check("start refuses removed",v2.contains("isRemovedEngine(engine)"));
        check("no apache branches",!v2.contains("apache-mime")&&!v2.contains("httpd.conf.tpl")
                &&!v2.contains("EngineConfigCore.LIGHTTPD:")&&!v2.contains("EngineConfigCore.APACHE:"));
        String tools=read("app/src/main/java/com/phoneserver/app/ToolsUi.java");
        check("copy honest",tools.contains("旧引擎 Lighttpd/Apache 已移除")
                &&!tools.contains("为兼容已配置站点保留、不删除"));
        String build=read("scripts/build-apk.sh");
        check("build no fake bundle",!build.contains("libhttpd")&&!build.contains("liblighttpd"));
        String readme=read("README.md");
        check("readme honest",readme.contains("Lighttpd/Apache 已移除")
                &&!readme.contains("Nginx / Lighttpd / Apache 可切换"));
        System.out.println("TestV657 passed="+passed+" failed="+failed);
        if(failed>0)System.exit(1);
    }
}
