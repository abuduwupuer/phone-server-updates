import com.phoneserver.app.core.HttpServerCore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
public class TestV683 {
    static int f = 0;
    static void c(String n, boolean b) {
        System.out.println((b ? "PASS " : "FAIL ") + n);
        if (!b) f++;
    }
    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), "UTF-8");
    }
    static String get(HttpServerCore s, String path) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.handleConnection(new ByteArrayInputStream(
                ("GET " + path + " HTTP/1.1\r\nHost: x\r\nAccept: text/html\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8)), out, "127.0.0.1");
        return out.toString("UTF-8");
    }
    public static void main(String[] a) throws Exception {
        // MPay-shaped project, uninstalled, stale .env + compiled view
        File root = Files.createTempDirectory("mpay683").toFile();
        for (String p : new String[]{"think", "app/AppService.php",
                "config/app.php", "public/index.php",
                "runtime/temp/compiled.php", "runtime/config.php"}) {
            File t = new File(root, p);
            t.getParentFile().mkdirs();
            Files.write(t.toPath(), "x".getBytes("UTF-8"));
        }
        Files.write(new File(root, ".env").toPath(),
                "DB_NAME = \"old_db\"\n".getBytes("UTF-8"));
        // runtime heal: probe dirs created, caches cleared, lock kept
        java.util.List<String> bad =
                HttpServerCore.ensureFrameworkRuntimeDirs(root);
        c("runtime dirs writable", bad.isEmpty()
                && HttpServerCore.probeWritable(new File(root, "runtime/temp"))
                && HttpServerCore.probeWritable(new File(root, "runtime/log"))
                && HttpServerCore.probeWritable(new File(root, "runtime/session/mpay"))
                && HttpServerCore.probeWritable(new File(root, "runtime/access")));
        c("stale compiled view cleared",
                !new File(root, "runtime/temp/compiled.php").exists());
        c("stale config cache cleared",
                !new File(root, "runtime/config.php").exists());
        // install gate: / and /admin -> 303 /install while uninstalled
        HttpServerCore.Config cfg = new HttpServerCore.Config();
        cfg.rootDir = new File(root, "public");
        cfg.port = 0;
        cfg.siteName = "Mpay_v1.4.0";
        cfg.installGateRoot = root;
        HttpServerCore s = new HttpServerCore(cfg, line -> { });
        String home = get(s, "/");
        c("uninstalled root redirects install",
                home.startsWith("HTTP/1.1 303")
                        && home.contains("Location: /install"));
        String admin = get(s, "/admin");
        c("uninstalled admin redirects install",
                admin.startsWith("HTTP/1.1 303")
                        && admin.contains("Location: /install"));
        String inst = get(s, "/install");
        c("install path not gated", !inst.contains("Location: /install"));
        // installed: gate opens with no restart
        Files.write(new File(root, "runtime/install.lock").toPath(),
                "{}".getBytes("UTF-8"));
        String home2 = get(s, "/");
        c("installed root not gated",
                !home2.contains("Location: /install"));
        // wiring
        String svc = read("app/src/main/java/com/phoneserver/app/ServerService.java");
        String v2 = read("app/src/main/java/com/phoneserver/app/V2Manager.java");
        c("gate wired both paths",
                svc.contains("cfg.installGateRoot = site.filesDir")
                        && v2.contains("cfg.installGateRoot = site.filesDir"));
        String http = read("app/src/main/java/com/phoneserver/app/core/HttpServerCore.java");
        c("probe heal wired", http.contains("probeWritable")
                && http.contains("runtime/session/mpay")
                && http.contains("tryInstallGate"));
        String man = read("app/src/main/AndroidManifest.xml");
        c("version", man.contains("versionName=\"6.8.6\"")
                && man.contains("versionCode=\"149\""));
        if (f > 0) System.exit(1);
        System.out.println("TestV683 OK");
    }
}
