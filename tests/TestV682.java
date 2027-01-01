import com.phoneserver.app.core.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class TestV682 {
    static int f = 0;
    static void c(String n, boolean b) {
        System.out.println((b ? "PASS " : "FAIL ") + n);
        if (!b) f++;
    }
    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), "UTF-8");
    }
    public static void main(String[] a) throws Exception {
        File dir = Files.createTempDirectory("mpay682").toFile();
        new File(dir, "runtime").mkdirs();
        Map<String, String> env = new LinkedHashMap<>();
        env.put("DB_HOST", "127.0.0.1");
        env.put("DB_PORT", "3306");
        env.put("DB_NAME", "mpay_db");
        env.put("DB_USER", "mpay_db");
        env.put("DB_PASS", "secretpw");
        // Uninstalled: DB name withheld so MPay redirects to /install
        c("not installed", !MpayCore.isInstalled(dir));
        Map<String, String> php = MpayCore.envForPhp(env, dir);
        c("uninstalled withholds db name",
                !php.containsKey("DB_NAME")
                        && !php.containsKey("DB_USER")
                        && !php.containsKey("DB_PASS"));
        c("uninstalled keeps host port prefill",
                "127.0.0.1".equals(php.get("DB_HOST"))
                        && "3306".equals(php.get("DB_PORT")));
        c("input env intact", "mpay_db".equals(env.get("DB_NAME")));
        // Installed: full env injected again
        Files.write(new File(dir, "runtime/install.lock").toPath(),
                "{}".getBytes("UTF-8"));
        c("installed", MpayCore.isInstalled(dir));
        Map<String, String> php2 = MpayCore.envForPhp(env, dir);
        c("installed full env", "mpay_db".equals(php2.get("DB_NAME"))
                && "secretpw".equals(php2.get("DB_PASS")));
        // Stale .env heal: only when uninstalled and not pending
        File dir2 = Files.createTempDirectory("mpay682b").toFile();
        new File(dir2, "runtime").mkdirs();
        Files.write(new File(dir2, ".env").toPath(),
                "DB_NAME=old_db\nDB_USER=old_db\n".getBytes("UTF-8"));
        c("stale env moved", MpayCore.healStaleInstallEnv(dir2)
                && !new File(dir2, ".env").exists()
                && new File(dir2, ".env.before-install.bak").isFile());
        File dir3 = Files.createTempDirectory("mpay682c").toFile();
        new File(dir3, "runtime").mkdirs();
        Files.write(new File(dir3, ".env").toPath(),
                "DB_NAME=old_db\n".getBytes("UTF-8"));
        Files.write(new File(dir3,
                "runtime/install-pending.json").toPath(),
                "{}".getBytes("UTF-8"));
        c("pending keeps env", !MpayCore.healStaleInstallEnv(dir3)
                && new File(dir3, ".env").isFile());
        c("installed keeps env", !MpayCore.healStaleInstallEnv(dir));
        // Diagnostic tail helper
        c("tail lines", "b\nc".equals(
                HttpServerCore.tailLines("a\nb\n\nc\n", 2)));
        // Wiring
        String v2 = read("app/src/main/java/com/phoneserver/app/V2Manager.java");
        c("v2 env guard", v2.contains("MpayCore")
                && v2.contains("envForPhp(cfg.phpEnv, site.filesDir)"));
        String svc = read("app/src/main/java/com/phoneserver/app/ServerService.java");
        c("main env guard", svc.contains("envForPhp(cfg.phpEnv, site.filesDir)"));
        String runner = read("app/src/main/java/com/phoneserver/app/CapabilityRunner.java");
        c("existing uninstalled db setup",
                runner.contains("!MpayCore.isInstalled(site.filesDir)")
                        && runner.contains("还没完成 MPay 安装"));
        c("existing heal", runner.contains("healStaleInstallEnv(existing.filesDir)"));
        String http = read("app/src/main/java/com/phoneserver/app/core/HttpServerCore.java");
        c("diag real error", http.contains("phpDiagnosticText(r.stderr)")
                && http.contains("真实 PHP 错误")
                && http.contains("frameworkLogTail")
                && http.contains("runtime/log"));
        String man = read("app/src/main/AndroidManifest.xml");
        c("version", man.contains("versionName=\"6.8.3\"")
                && man.contains("versionCode=\"146\""));
        if (f > 0) System.exit(1);
        System.out.println("TestV682 OK");
    }
}
