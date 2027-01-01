import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.MpayCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

/** v6.5.0 MPay optional payment service integration. */
public class TestV650 {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static File site(String... files) throws Exception {
        File root = Files.createTempDirectory("v650").toFile();
        for (String f : files) {
            File t = new File(root, f);
            t.getParentFile().mkdirs();
            Files.write(t.toPath(),
                    ("x " + f).getBytes(StandardCharsets.UTF_8));
        }
        return root;
    }

    static String request(HttpServerCore s, String req) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.handleConnection(new ByteArrayInputStream(
                req.getBytes(StandardCharsets.UTF_8)), out, "127.0.0.1");
        return out.toString("UTF-8");
    }

    public static void main(String[] args) throws Exception {
        String manifest = new String(Files.readAllBytes(
                new File("app/src/main/AndroidManifest.xml").toPath()),
                StandardCharsets.UTF_8);
        check("version 6.6.3/130",
                manifest.contains("android:versionName=\"6.8.5\"")
                        && manifest.contains(
                                "android:versionCode=\"148\""));

        // Detection: marker file wins, plain ThinkPHP is not MPay.
        File mpay = site("think", "public/index.php",
                "app/command/PaymentWatchCommand.php");
        check("mpay markers detected",
                MpayCore.looksLikeMpay(mpay, "whatever"));
        File plain = site("think", "public/index.php",
                "app/AppService.php");
        check("plain thinkphp not mpay",
                !MpayCore.looksLikeMpay(plain, "shop"));
        check("mpay name + public entry detected",
                MpayCore.looksLikeMpay(plain, "Mpay_v1.4.0"));

        Set<Integer> used = new HashSet<>();
        used.add(8080);
        used.add(MpayCore.DEFAULT_PORT);
        check("pickPort skips used",
                MpayCore.pickPort(used) == MpayCore.DEFAULT_PORT + 1);

        check("publicBase under prefix",
                "https://shop.example/__mpay/".equals(
                        MpayCore.publicBase("https://shop.example")));
        check("publicBase empty without url",
                MpayCore.publicBase("").isEmpty());
        String params = MpayCore.mallParamsText(
                "https://shop.example/__mpay/");
        check("mall params gateway + types",
                params.contains("https://shop.example/__mpay/")
                        && params.contains("wxpay")
                        && params.contains("alipay")
                        && params.contains("submit.php"));
        check("mall params no stored key",
                params.contains("不要发给任何人"));
        check("listener steps mention notify key not pid",
                MpayCore.listenerSteps().contains("通知密钥")
                        && MpayCore.listenerSteps()
                                .contains("不是商户 PID/KEY"));
        check("setup steps say default deploy",
                MpayCore.setupSteps().contains("不用上传 MPay 源码"));

        check("proxy path match",
                MpayCore.isProxyPath("/__mpay/submit.php?x=1")
                        && MpayCore.isProxyPath("/__mpay")
                        && !MpayCore.isProxyPath("/__mpayx/")
                        && !MpayCore.isProxyPath("/shop"));
        check("strip prefix",
                "/submit.php?x=1".equals(
                        MpayCore.stripPrefix("/__mpay/submit.php?x=1"))
                        && "/".equals(MpayCore.stripPrefix("/__mpay")));
        check("location rewrite",
                "/__mpay/admin/login".equals(
                        MpayCore.rewriteLocation("/admin/login"))
                        && "https://x.example/a".equals(
                                MpayCore.rewriteLocation(
                                        "https://x.example/a"))
                        && "/__mpay/a".equals(
                                MpayCore.rewriteLocation("/__mpay/a")));
        check("cookie scoped to prefix",
                MpayCore.rewriteCookie("s=1; Path=/; HttpOnly")
                        .contains("Path=/__mpay/"));
        String html = MpayCore.rewriteBodyLinks(
                "<a href=\"/admin\">x</a><img src=\"/assets/a.png\">"
                        + "<a href=\"//cdn.example/a\">y</a>"
                        + "<a href=\"/__mpay/admin\">z</a>");
        check("body links rewritten once",
                html.contains("href=\"/__mpay/admin\"")
                        && html.contains("src=\"/__mpay/assets/a.png\"")
                        && html.contains("href=\"//cdn.example/a\"")
                        && !html.contains("__mpay/__mpay"));

        // End to end: shop on main server, fake MPay backend via
        // in-memory connector (sandbox blocks real TCP in tests;
        // production uses the loopback socket connector).
        com.phoneserver.app.core.JavaProjectCore.BackendConnector
                fakeBackend = (port, connectMs, readMs) -> {
            java.io.PipedInputStream backendReads =
                    new java.io.PipedInputStream(65536);
            java.io.PipedOutputStream toBackend =
                    new java.io.PipedOutputStream(backendReads);
            java.io.PipedInputStream fromBackend =
                    new java.io.PipedInputStream(65536);
            java.io.PipedOutputStream backendWrites =
                    new java.io.PipedOutputStream(fromBackend);
            Thread bt = new Thread(() -> {
                try {
                    byte[] buf = new byte[8192];
                    int n = backendReads.read(buf);
                    String req = new String(buf, 0, Math.max(0, n),
                            StandardCharsets.UTF_8);
                    String body;
                    String head;
                    if (req.contains("GET /install")) {
                        head = "HTTP/1.1 303 See Other\r\n"
                                + "Location: /install/step\r\n"
                                + "Set-Cookie: s=1; Path=/\r\n"
                                + "Content-Length: 0\r\n\r\n";
                        body = "";
                    } else {
                        body = "<html><a href=\"/admin\">"
                                + "后台</a>MPAY-CASHIER</html>";
                        head = "HTTP/1.1 200 OK\r\n"
                                + "Content-Type: text/html; "
                                + "charset=utf-8\r\n"
                                + "Content-Length: "
                                + body.getBytes(StandardCharsets.UTF_8)
                                        .length
                                + "\r\n\r\n";
                    }
                    backendWrites.write((head + body)
                            .getBytes(StandardCharsets.UTF_8));
                    backendWrites.close();
                } catch (Exception ignored) { }
            });
            bt.setDaemon(true);
            bt.start();
            return new com.phoneserver.app.core.JavaProjectCore
                    .BackendConnection() {
                public java.io.InputStream in() { return fromBackend; }
                public java.io.OutputStream out() { return toBackend; }
                public void close() {
                    try { toBackend.close(); } catch (Exception e) { }
                    try { fromBackend.close(); } catch (Exception e) { }
                }
            };
        };
        int backendPort = MpayCore.DEFAULT_PORT;

        File shop = site("index.html");
        Files.write(new File(shop, "index.html").toPath(),
                "SHOP-HOME".getBytes(StandardCharsets.UTF_8));
        HttpServerCore.Config cfg = new HttpServerCore.Config();
        cfg.rootDir = shop;
        cfg.port = 0;
        cfg.mpayProxyPort = backendPort;
        cfg.mpayProxyConnector = fakeBackend;
        HttpServerCore server = new HttpServerCore(cfg, line -> { });
        String home = request(server,
                "GET / HTTP/1.1\r\nHost: shop.example\r\n\r\n");
        check("shop home still served", home.contains("SHOP-HOME"));
        String cashier = request(server,
                "GET /__mpay/ HTTP/1.1\r\nHost: shop.example\r\n\r\n");
        check("cashier via prefix", cashier.contains("MPAY-CASHIER")
                && cashier.contains("href=\"/__mpay/admin\""));
        String install = request(server,
                "GET /__mpay/install HTTP/1.1\r\n"
                        + "Host: shop.example\r\n\r\n");
        check("redirect + cookie rewritten",
                install.contains("Location: /__mpay/install/step")
                        && install.contains("Path=/__mpay/"));

        // Backend down: plain-language 502, shop unaffected.
        HttpServerCore.Config cfg2 = new HttpServerCore.Config();
        cfg2.rootDir = shop;
        cfg2.port = 0;
        cfg2.mpayProxyPort = backendPort;
        cfg2.mpayProxyConnector = (port, c, r) -> {
            throw new java.io.IOException("connection refused");
        };
        HttpServerCore server2 = new HttpServerCore(cfg2, line -> { });
        String down = request(server2,
                "GET /__mpay/ HTTP/1.1\r\nHost: shop.example\r\n\r\n");
        check("mpay down gives chinese 502",
                down.contains("502") && down.contains("MPay"));
        String home2 = request(server2,
                "GET / HTTP/1.1\r\nHost: shop.example\r\n\r\n");
        check("shop unaffected when mpay down",
                home2.contains("SHOP-HOME"));

        System.out.println("TestV650: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
