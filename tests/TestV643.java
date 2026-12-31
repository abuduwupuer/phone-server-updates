import com.phoneserver.app.core.HttpServerCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** v6.5.0 Mpay/ThinkPHP compat: stale index setting, runtime dirs. */
public class TestV643 {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static File site(String... files) throws Exception {
        File root = Files.createTempDirectory("v643").toFile();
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
                ("GET " + path + " HTTP/1.1\r\nHost: x\r\n"
                        + "Accept: text/html\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8)), out, "127.0.0.1");
        return out.toString("UTF-8");
    }

    public static void main(String[] args) throws Exception {
        // Mpay shape, deployed before the public/ switch: saved
        // indexFile=index.php but root has no index.php.
        File mpay = site("think", "app/AppService.php", "config/app.php",
                "public/index.php", "public/assets/app.css",
                "vendor/autoload.php", "composer.json");
        check("stale index.php setting still switches to public",
                HttpServerCore.effectiveDocRoot(mpay, "index.php")
                        .equals(new File(mpay, "public")));
        check("explicit public/index.php switches to public",
                HttpServerCore.effectiveDocRoot(mpay, "public/index.php")
                        .equals(new File(mpay, "public")));
        check("framework root detected",
                HttpServerCore.isFrameworkRoot(mpay));

        // A real custom index at root still wins.
        File custom = site("think", "home.php", "public/index.php");
        check("existing custom index wins",
                HttpServerCore.effectiveDocRoot(custom, "home.php")
                        .equals(custom));

        // Runtime dirs: missing ones are recreated writable.
        check("runtime missing before heal",
                !new File(mpay, "runtime").isDirectory());
        java.util.List<String> bad =
                HttpServerCore.ensureFrameworkRuntimeDirs(mpay);
        check("runtime dirs healed", bad.isEmpty()
                && new File(mpay, "runtime/cache").isDirectory()
                && new File(mpay, "runtime/log").isDirectory()
                && new File(mpay, "runtime/session").isDirectory()
                && new File(mpay, "runtime/temp").isDirectory()
                && new File(mpay, "public/storage").isDirectory()
                && new File(mpay, "runtime").canWrite());

        // End to end with the stale setting: "/" and /install must
        // not answer 这个目录没有首页, assets resolve, runtime healed
        // by start() itself.
        File mpay2 = site("think", "app/AppService.php", "config/app.php",
                "public/index.php", "public/assets/app.css");
        HttpServerCore.Config c = new HttpServerCore.Config();
        c.rootDir = mpay2;
        c.port = 18098;
        c.localhostOnly = true;
        c.indexFile = "index.php";
        c.rewriteTemplate = "thinkphp";
        HttpServerCore s = new HttpServerCore(c, line -> { });
        s.start();
        try {
            check("start heals runtime",
                    new File(mpay2, "runtime/session").isDirectory());
            String home = get(s, "/");
            check("home not no-index page", !home.contains("这个目录没有首页"));
            String route = get(s, "/install");
            check("install route not no-index page",
                    !route.contains("这个目录没有首页"));
            String css = get(s, "/assets/app.css");
            check("public asset served", css.startsWith("HTTP/1.1 200"));
        } finally {
            s.stop();
        }

        String manifest = new String(Files.readAllBytes(
                Paths.get("app/src/main/AndroidManifest.xml")), "UTF-8");
        check("version 6.5.9/127",
                manifest.contains("versionName=\"6.5.9\"")
                        && manifest.contains("versionCode=\"127\""));

        System.out.println("TestV643: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
