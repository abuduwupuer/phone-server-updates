import com.phoneserver.app.core.PhpCgiCore;
import com.phoneserver.app.core.PhpVersionCore;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.io.File;
/** v6.6.3 audit fix #6: phpinfo/extensions were fake for any
 *  site not on PHP 8.3 — PhpUi always ran libphp.so (8.3) and
 *  showed a hard-coded extension list. Now both run the current
 *  site's selected PHP binary (phpinfo -i / modules -m). */
public class TestV660 {
    static int passed, failed;
    static void check(String n, boolean ok){ if(ok)passed++; else{failed++;System.out.println("FAIL: "+n);} }
    static String read(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),StandardCharsets.UTF_8);}
    public static void main(String[] a)throws Exception{
        String manifest=read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",manifest.contains("versionName=\"6.7.0\"")&&manifest.contains("versionCode=\"138\""));

        // Every site version maps to its own real binary.
        check("7.4 binary", "libphp74.so".equals(PhpVersionCore.byId("7.4").binary));
        check("8.2 binary", "libphp82.so".equals(PhpVersionCore.byId("8.2").binary));
        check("8.3 binary", "libphp.so".equals(PhpVersionCore.byId("8.3").binary));
        check("8.5 binary", "libphp85.so".equals(PhpVersionCore.byId("8.5").binary));
        check("full versions differ",
            !"8.3.38".equals(PhpVersionCore.byId("7.4").full)
            && "7.4.33".equals(PhpVersionCore.byId("7.4").full));

        // Modules text really executes the given binary with -m.
        Path dir=Files.createTempDirectory("phpmod");
        Path fake=dir.resolve("php-cgi");
        Files.write(fake,("#!/bin/sh\n"
            +"if [ \"$1\" = \"-m\" ]; then printf '[PHP Modules]\\nCore\\njson\\n\\n[Zend Modules]\\n'; exit 0; fi\n"
            +"echo wrong-args; exit 1\n").getBytes(StandardCharsets.UTF_8));
        fake.toFile().setExecutable(true);
        String mods=PhpCgiCore.phpModulesText(fake.toFile(), null);
        check("modules from binary", mods.contains("[PHP Modules]")
            && mods.contains("json") && !mods.contains("wrong-args"));
        String missing=PhpCgiCore.phpModulesText(new File(dir.toFile(),"nope"), null);
        check("missing binary honest", missing.contains("没能运行"));

        // Wiring: PhpUi resolves site version, no fixed 8.3 binary
        // and no hard-coded extension list remain there.
        String ui=read("app/src/main/java/com/phoneserver/app/PhpUi.java");
        check("site version resolved", ui.contains("sitePhpVersion(site)")
            && ui.contains("PhpVersionCore.byId(cfg.phpVersion)"));
        check("binary by version", ui.contains("V2Manager.phpBinary(activity, ver.id)"));
        check("no fixed libphp", !ui.contains("\"libphp.so\""));
        check("no static extensions", !ui.contains("PhpCgiCore.EXTENSIONS")
            && !ui.contains("PhpCgiCore.PHP_VERSION"));
        check("real modules call", ui.contains("PhpCgiCore.phpModulesText(bin, ini)"));
        check("title shows version", ui.contains("\"phpinfo · PHP \" + ver.full")
            && ui.contains("\"PHP \" + ver.full + \" 扩展清单\""));
        String core=read("app/src/main/java/com/phoneserver/app/core/PhpCgiCore.java");
        check("core runs -m", core.contains("cmd.add(\"-m\")"));

        System.out.println("TestV660 passed="+passed+" failed="+failed);
        if(failed>0)System.exit(1);
    }
}
