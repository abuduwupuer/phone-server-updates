import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.SiteDiagCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** v6.4.2 ThinkPHP/Laravel public/index.php entry auto-detection. */
public class TestV641 {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static File site(String... files) throws Exception {
        File root = Files.createTempDirectory("v641").toFile();
        for (String f : files) {
            File t = new File(root, f);
            t.getParentFile().mkdirs();
            Files.write(t.toPath(), ("x " + f).getBytes(StandardCharsets.UTF_8));
        }
        return root;
    }

    static String get(HttpServerCore s, String path) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.handleConnection(new ByteArrayInputStream(
                ("GET " + path + " HTTP/1.1\r\nHost: x\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8)), out, "127.0.0.1");
        return out.toString("UTF-8");
    }

    public static void main(String[] args) throws Exception {
        // Mpay shape: think + app/ + config/app.php + public/index.php,
        // no root index -> docroot must become public/.
        File mpay = site("think", "app/AppService.php", "config/app.php",
                "public/index.php", "public/assets/app.css",
                "vendor/autoload.php", "composer.json");
        check("thinkphp public docroot",
                HttpServerCore.effectiveDocRoot(mpay, "")
                        .equals(new File(mpay, "public")));
        // v6.5.0: only an existing custom index wins; a stale
        // setting pointing at a missing file no longer blocks the
        // public/ switch.
        File withHome = site("think", "home.php", "public/index.php");
        check("custom index wins",
                HttpServerCore.effectiveDocRoot(withHome, "home.php")
                        .equals(withHome));
        check("stale custom index does not block public",
                HttpServerCore.effectiveDocRoot(mpay, "home.php")
                        .equals(new File(mpay, "public")));

        File laravel = site("artisan", "public/index.php");
        check("laravel public docroot",
                HttpServerCore.effectiveDocRoot(laravel, "")
                        .equals(new File(laravel, "public")));

        File normal = site("index.php", "public/index.php", "think");
        check("root index wins",
                HttpServerCore.effectiveDocRoot(normal, "").equals(normal));
        File statik = site("index.html", "public/index.php", "think");
        check("root html wins",
                HttpServerCore.effectiveDocRoot(statik, "").equals(statik));
        File plain = site("public/index.php", "readme.txt");
        check("no framework marker stays root",
                HttpServerCore.effectiveDocRoot(plain, "").equals(plain));

        // Diagnosis recognises the entry and says so.
        SiteDiagCore.Diag d = SiteDiagCore.diagnose(mpay);
        check("diag framework ThinkPHP", "ThinkPHP".equals(d.framework));
        check("diag public entry hint",
                d.summary().contains("public/index.php"));

        // End to end: "/" must not answer 这个目录没有首页 any more, and
        // public assets resolve at /assets/... (phpBinary absent here,
        // so the PHP entry itself answers the not-supported page).
        HttpServerCore.Config c = new HttpServerCore.Config();
        c.rootDir = mpay;
        c.port = 18099;
        c.localhostOnly = true;
        c.rewriteTemplate = "thinkphp";
        HttpServerCore s = new HttpServerCore(c, line -> { });
        s.start();
        try {
            String home = get(s, "/");
            check("home not no-index page", !home.contains("这个目录没有首页"));
            String css = get(s, "/assets/app.css");
            check("public asset served", css.startsWith("HTTP/1.1 200"));
            String route = get(s, "/install");
            check("route not no-index page", !route.contains("这个目录没有首页"));
        } finally {
            s.stop();
        }

        String manifest = new String(Files.readAllBytes(
                Paths.get("app/src/main/AndroidManifest.xml")), "UTF-8");
        check("version 6.5.7/125",
                manifest.contains("versionName=\"6.5.7\"")
                        && manifest.contains("versionCode=\"125\""));

        System.out.println("TestV641: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
