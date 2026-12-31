import com.phoneserver.app.core.EngineConfigCore;
import com.phoneserver.app.core.MariaDbCore;
import com.phoneserver.app.core.PhpCgiCore;
import com.phoneserver.app.core.PhpVersionCore;
import com.phoneserver.app.core.SiteConfig;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** v2.0 integration core tests: MariaDB strings, PHP versions, engines. */
public class TestV2Integration {
    static int passed = 0;
    static int failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    public static void main(String[] args) throws Exception {
        // MariaDB my.cnf pins paths and low-memory settings
        String cnf = MariaDbCore.myCnf(new File("/data/files/mariadb"), 3306, 64);
        check("my.cnf datadir", cnf.contains("datadir=/data/files/mariadb/data"));
        check("my.cnf loopback only", cnf.contains("bind-address=127.0.0.1"));
        check("my.cnf loose performance_schema",
                cnf.contains("loose-performance_schema=OFF"));
        check("my.cnf buffer pool", cnf.contains("innodb_buffer_pool_size=64M"));
        check("my.cnf utf8mb4", cnf.contains("character-set-server=utf8mb4"));

        // Native password hash known vector: password "password"
        // SHA1(SHA1("password")) = 2470c0c06deE42FD1618BB99005ADCA2EC9D1E19
        check("native password hash",
                MariaDbCore.nativePasswordHash("password")
                        .equals("*2470C0C06DEE42FD1618BB99005ADCA2EC9D1E19"));
        String tail = MariaDbCore.bootstrapTailSql("secret123");
        check("bootstrap sets root hash", tail.contains("global_priv")
                && tail.contains(MariaDbCore.nativePasswordHash("secret123")));
        check("bootstrap drops extra root", tail.contains("DELETE FROM"));
        check("generated password alnum",
                MariaDbCore.generatePassword(24).matches("[A-Za-z0-9]{24}"));

        check("identifier ok", MariaDbCore.validateIdentifier("site1_db") == null);
        check("identifier rejects injection",
                MariaDbCore.validateIdentifier("a`;DROP") != null);
        check("identifier rejects reserved",
                MariaDbCore.validateIdentifier("mysql") != null);
        String create = MariaDbCore.createDatabaseSql("site1", "site1", "abc123");
        check("create db dual host", create.contains("'site1'@'127.0.0.1'")
                && create.contains("'site1'@'localhost'")
                && create.contains("GRANT ALL PRIVILEGES ON `site1`.*"));
        boolean threw = false;
        try {
            MariaDbCore.createDatabaseSql("bad-name", "u", "abc123");
        } catch (IllegalArgumentException e) { threw = true; }
        check("create db rejects bad name", threw);
        check("mysql site heuristic",
                MariaDbCore.looksLikeMysqlSite("mysqli_connect($h)"));
        check("sqlite site not mysql",
                !MariaDbCore.looksLikeMysqlSite("new PDO('sqlite:db')"));

        // PHP versions
        check("php versions count", PhpVersionCore.VERSIONS.size() == 5);
        check("php default 8.3", PhpVersionCore.byId(null).id.equals("8.3"));
        check("php 7.4 binary",
                PhpVersionCore.byId("7.4").binary.equals("libphp74.so"));
        check("php 8.5 opcache builtin",
                PhpVersionCore.byId("8.5").opcache == null);
        check("php eol warning 7.3",
                PhpVersionCore.eolWarning("7.3") != null);
        check("php no eol warning 8.3",
                PhpVersionCore.eolWarning("8.3") == null);
        check("composer single phar php7",
                PhpVersionCore.composerPharFor("7.4").equals("composer.phar"));
        check("composer latest for php8",
                PhpVersionCore.composerPharFor("8.3").equals("composer.phar"));

        // SiteConfig round-trip with v2 fields
        File dir = Files.createTempDirectory("sitecfg").toFile();
        SiteConfig cfg = new SiteConfig();
        cfg.phpVersion = "7.4";
        cfg.sitePort = 8081;
        cfg.siteDomain = "test.local";
        cfg.save(dir);
        SiteConfig loaded = SiteConfig.load(dir);
        check("siteconfig php 7.4 migrated to default 8.3 once",
                loaded.phpVersion.equals("8.3"));
        loaded.phpVersion = "7.4"; loaded.save(dir);
        check("siteconfig manual 7.4 kept after migration",
                SiteConfig.load(dir).phpVersion.equals("7.4"));
        check("siteconfig port roundtrip", loaded.sitePort == 8081);
        check("siteconfig domain roundtrip",
                loaded.siteDomain.equals("test.local"));

        // php.ini per-version opcache dir + sendmail + mysqli socket
        File siteDir = Files.createTempDirectory("site").toFile();
        File files = new File(siteDir, "files");
        File data = new File(siteDir, "data");
        files.mkdirs(); data.mkdirs();
        PhpCgiCore.Options opt = new PhpCgiCore.Options();
        opt.phpVersion = "7.4";
        opt.opcachePath = "/native/libopcache74.so";
        opt.sendmailPath = "/native/libmsmtp.so -C /files/msmtprc -t";
        opt.mysqliSocket = "/files/mariadb/run/mariadb.sock";
        File ini = new File(siteDir, "php.ini");
        PhpCgiCore.writePhpIni(ini, files, data, opt);
        String iniText = new String(Files.readAllBytes(ini.toPath()),
                StandardCharsets.UTF_8);
        check("ini zend_extension per version",
                iniText.contains("zend_extension = /native/libopcache74.so"));
        check("ini opcache dir per version",
                iniText.contains("opcache-7.4"));
        check("ini sendmail_path", iniText.contains("sendmail_path = /native/libmsmtp.so"));
        check("ini mysqli socket",
                iniText.contains("mysqli.default_socket = /files/mariadb/run/mariadb.sock"));

        // Engine config render + validate + error translation
        String tpl = "listen {{PORT}}; root {{SITE_ROOT}}; "
                + "fastcgi_pass 127.0.0.1:{{PHP_FCGI_PORT}}; "
                + "token {{PHP_TOKEN}}; files {{FILES_DIR}}; "
                + "body {{MAX_BODY_MB}}m;";
        String rendered = EngineConfigCore.render(EngineConfigCore.NGINX, tpl,
                "/files", "/files/sites/a/files", 8080,
                Arrays.asList(19001, 19002), 64, "abc123");
        check("engine render tokens", !rendered.contains("{{")
                && rendered.contains("listen 8080")
                && rendered.contains("127.0.0.1:19001")
                && rendered.contains("token abc123"));
        check("engine validate ok",
                EngineConfigCore.validateRendered("nginx", rendered, 8080) == null);
        check("engine validate leftover token",
                EngineConfigCore.validateRendered("nginx", tpl, 8080) != null);
        check("engine sanitize", EngineConfigCore.sanitizeEngine("NGINX")
                .equals("nginx")
                && EngineConfigCore.sanitizeEngine("apache").equals("builtin")
                && EngineConfigCore.sanitizeEngine("lighttpd").equals("builtin")
                && EngineConfigCore.sanitizeEngine("bogus").equals("builtin"));
        check("engine error port busy",
                EngineConfigCore.explainEngineError("nginx",
                        "bind() to 0.0.0.0:8080 failed (98: Address already in use)")
                        .contains("端口被占用"));
        check("engine error syntax",
                EngineConfigCore.explainEngineError("apache",
                        "Syntax error on line 3: Invalid command 'Foo'")
                        .contains("不认识"));

        // Real bundled template renders cleanly (only nginx ships;
        // Apache/Lighttpd removed in v6.5.7).
        List<String[]> templates = Arrays.<String[]>asList(
                new String[]{"nginx", "nginx.conf.tpl"});
        for (String[] t : templates) {
            File tplFile = new File(
                    "app/src/main/assets/engines/" + t[1]);
            if (!tplFile.isFile()) {
                tplFile = new File(System.getProperty("user.dir")
                        + "/app/src/main/assets/engines/" + t[1]);
            }
            String text = new String(Files.readAllBytes(tplFile.toPath()),
                    StandardCharsets.UTF_8);
            String out = EngineConfigCore.render(t[0], text,
                    "/data/files", "/data/files/sites/a/files", 8080,
                    Arrays.asList(19001), 64, "deadbeef");
            check("template " + t[0] + " renders + validates",
                    EngineConfigCore.validateRendered(t[0], out, 8080) == null
                            && out.contains("PHONE_SERVER_TOKEN"));
        }

        System.out.println("结果: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
