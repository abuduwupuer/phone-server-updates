import com.phoneserver.app.core.EngineConfigCore;
import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.JavaProjectCore;
import com.phoneserver.app.core.MultiSiteCore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

/** v6.6.3 audit fix #7: multi-site domain binding was unwired --
 *  siteDomain was only conflict-checked, never Host-routed, and
 *  the Tools inputs were never refilled so 保存 cleared the saved
 *  port/domain. Now every listener shares one binding table and
 *  proxies bound domains to their site; inputs refill and invalid
 *  input never overwrites a working config. */
public class TestV661 {
    static int passed, failed;
    static void check(String n, boolean ok) {
        if (ok) passed++;
        else { failed++; System.out.println("FAIL: " + n); }
    }
    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(new File(p).toPath()),
                StandardCharsets.UTF_8);
    }

    static String capturedHead = "";
    static int capturedPort = -1;

    static JavaProjectCore.BackendConnector fakeBackend() {
        return (port, ct, rt) -> {
            capturedPort = port;
            ByteArrayOutputStream sink = new ByteArrayOutputStream() {
                @Override public void flush() throws IOException {
                    super.flush();
                    capturedHead = toString("UTF-8");
                }
            };
            byte[] resp = ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n"
                    + "Content-Length: 4\r\nConnection: close\r\n\r\nBLOG")
                    .getBytes(StandardCharsets.UTF_8);
            InputStream respIn = new ByteArrayInputStream(resp);
            return new JavaProjectCore.BackendConnection() {
                public InputStream in() { return respIn; }
                public OutputStream out() { return sink; }
                public void close() { }
            };
        };
    }

    static String request(HttpServerCore s, String raw, String remote)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.handleConnection(new ByteArrayInputStream(
                raw.getBytes(StandardCharsets.UTF_8)), out, remote);
        return out.toString("UTF-8");
    }

    public static void main(String[] a) throws Exception {
        String manifest = read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",
                manifest.contains("versionName=\"6.6.4\"")
                && manifest.contains("versionCode=\"132\""));

        // ---- routeByDomain decision table ----
        MultiSiteCore.SiteBinding blog = new MultiSiteCore.SiteBinding(
                "blog", "博客", 18099, "blog.example.com");
        MultiSiteCore.SiteBinding wild = new MultiSiteCore.SiteBinding(
                "wild", "通配", 18098, "*.shop.example.com");
        MultiSiteCore.SiteBinding off = new MultiSiteCore.SiteBinding(
                "off", "停用", 18097, "off.example.com");
        off.enabled = false;
        MultiSiteCore.SiteBinding noPort = new MultiSiteCore.SiteBinding(
                "np", "无端口", 0, "np.example.com");
        java.util.List<MultiSiteCore.SiteBinding> table =
                Arrays.asList(blog, wild, off, noPort);
        check("exact domain routes",
                MultiSiteCore.routeByDomain(table, "blog.example.com") == blog);
        check("exact with port/case routes",
                MultiSiteCore.routeByDomain(table, "Blog.Example.COM:8080") == blog);
        check("wildcard routes",
                MultiSiteCore.routeByDomain(table, "a.shop.example.com") == wild);
        check("wildcard two labels no",
                MultiSiteCore.routeByDomain(table, "a.b.shop.example.com") == null);
        check("unknown host local",
                MultiSiteCore.routeByDomain(table, "other.example.com") == null);
        check("LAN IP local",
                MultiSiteCore.routeByDomain(table, "192.168.1.5:8080") == null);
        check("localhost local",
                MultiSiteCore.routeByDomain(table, "localhost:8080") == null);
        check("disabled not routed",
                MultiSiteCore.routeByDomain(table, "off.example.com") == null);
        check("portless not routed",
                MultiSiteCore.routeByDomain(table, "np.example.com") == null);
        check("empty host local",
                MultiSiteCore.routeByDomain(table, "") == null);

        // ---- live listener behaviour ----
        File root = Files.createTempDirectory("v661").toFile();
        Files.write(new File(root, "index.html").toPath(),
                "MAIN".getBytes(StandardCharsets.UTF_8));
        HttpServerCore.Config cfg = new HttpServerCore.Config();
        cfg.rootDir = root;
        cfg.port = 18080;
        cfg.hostBindings = table;
        cfg.hostRouteConnector = fakeBackend();
        HttpServerCore main = new HttpServerCore(cfg, line -> { });

        capturedPort = -1; capturedHead = "";
        String r = request(main,
                "GET / HTTP/1.1\r\nHost: blog.example.com\r\n"
                + "Connection: close\r\n\r\n", "192.168.1.9");
        check("bound domain on main port goes to its site",
                r.contains("BLOG") && capturedPort == 18099);
        check("loop guard header forwarded",
                capturedHead.toLowerCase().contains("x-veyr-host-route: 1"));
        check("forwarded host is bound domain",
                capturedHead.contains("X-Forwarded-Host: blog.example.com"));

        r = request(main,
                "GET / HTTP/1.1\r\nHost: 192.168.1.5:18080\r\n"
                + "Connection: close\r\n\r\n", "192.168.1.9");
        check("LAN IP still serves main site", r.contains("MAIN"));

        r = request(main,
                "GET / HTTP/1.1\r\nHost: random.trycloudflare.com\r\n"
                + "Connection: close\r\n\r\n", "127.0.0.1");
        check("random tunnel host still serves main site",
                r.contains("MAIN"));

        // Tunnel: wire Host is loopback, fixed domain rides
        // X-Forwarded-Host; routing and PHP host must use it.
        capturedPort = -1; capturedHead = "";
        r = request(main,
                "GET / HTTP/1.1\r\nHost: 127.0.0.1:18080\r\n"
                + "X-Forwarded-Host: blog.example.com\r\n"
                + "Connection: close\r\n\r\n", "127.0.0.1");
        check("tunnel forwarded bound domain routes",
                r.contains("BLOG") && capturedPort == 18099);
        check("tunnel forwarded host preserved to target",
                capturedHead.contains("X-Forwarded-Host: blog.example.com"));

        // Spoofed X-Forwarded-Host from LAN must not reroute.
        r = request(main,
                "GET / HTTP/1.1\r\nHost: 192.168.1.5:18080\r\n"
                + "X-Forwarded-Host: blog.example.com\r\n"
                + "Connection: close\r\n\r\n", "192.168.1.9");
        check("LAN spoofed forwarded host ignored", r.contains("MAIN"));

        // Already-routed request serves locally (no loop).
        r = request(main,
                "GET / HTTP/1.1\r\nHost: blog.example.com\r\n"
                + "X-Veyr-Host-Route: 1\r\nConnection: close\r\n\r\n",
                "127.0.0.1");
        check("routed request not re-routed", r.contains("MAIN"));

        // Main-site password must not gate another site's domain,
        // but still gates unmatched hosts.
        cfg.password = "secret";
        r = request(main,
                "GET / HTTP/1.1\r\nHost: blog.example.com\r\n"
                + "Connection: close\r\n\r\n", "192.168.1.9");
        check("bound domain bypasses receiving site password",
                r.contains("BLOG"));
        r = request(main,
                "GET / HTTP/1.1\r\nHost: 192.168.1.5:18080\r\n"
                + "Connection: close\r\n\r\n", "192.168.1.9");
        check("unmatched host still password gated",
                r.contains("401"));
        cfg.password = "";

        // Live table swap takes effect without restart.
        main.setHostBindings(Collections.emptyList());
        r = request(main,
                "GET / HTTP/1.1\r\nHost: blog.example.com\r\n"
                + "Connection: close\r\n\r\n", "192.168.1.9");
        check("cleared table serves locally", r.contains("MAIN"));

        // ---- nginx vhost generation ----
        String tpl = "http {\n    server {\n        listen 8080;\n"
                + "        listen [::]:8080;\n        server_name _;\n"
                + "        location / { try_files $uri $uri/ $uri.php"
                + " /index.php?$query_string; }\n    }\n}\n";
        EngineConfigCore.Guard g = new EngineConfigCore.Guard();
        g.hostRoutes.put("blog.example.com", 18099);
        g.hostRoutes.put("*.shop.example.com", 18098);
        EngineConfigCore.GuardResult gr =
                EngineConfigCore.applyNginxGuard(tpl, 8080, g);
        check("nginx guard ok", gr.error == null && gr.config != null);
        check("nginx vhost server_name",
                gr.config != null
                && gr.config.contains("server_name blog.example.com;"));
        check("nginx vhost proxies to site port",
                gr.config != null && gr.config.contains(
                        "proxy_pass http://127.0.0.1:18099;"));
        check("nginx wildcard vhost",
                gr.config != null && gr.config.contains(
                        "server_name *.shop.example.com;"));
        check("nginx vhost inside http",
                gr.config != null
                && gr.config.lastIndexOf("server_name blog")
                        < gr.config.lastIndexOf('}'));
        check("host routes count as protection",
                g.anyProtection());
        EngineConfigCore.Guard bad = new EngineConfigCore.Guard();
        bad.hostRoutes.put("evil;root", 18099);
        check("nginx bad domain refused",
                EngineConfigCore.applyNginxGuard(tpl, 8080, bad).error
                        != null);

        // ---- wiring: registry, main, extra, tools refill ----
        String v2 = read("app/src/main/java/com/phoneserver/app/V2Manager.java");
        check("registry built from site configs",
                v2.contains("buildHostBindings")
                && v2.contains("cfg.siteDomain"));
        check("registry pushed live",
                v2.contains("refreshHostBindings")
                && v2.contains("server.setHostBindings(bindings)")
                && v2.contains("ServerService.setHostBindings(bindings)"));
        check("extra listener gets table",
                v2.contains("cfg.hostBindings = buildHostBindings(ctx)"));
        check("nginx guard filled from registry",
                v2.contains("guard.hostRoutes.put(d, b.port)"));
        String svc = read("app/src/main/java/com/phoneserver/app/ServerService.java");
        check("main listener gets table",
                svc.contains("cfg.hostBindings = V2Manager.buildHostBindings(this)"));
        String tools = read("app/src/main/java/com/phoneserver/app/ToolsUi.java");
        check("inputs refilled from saved config",
                tools.contains("multiPortInput.setText(mcfg.sitePort")
                && tools.contains("multiDomainInput.setText(mcfg.siteDomain)"));
        check("invalid input keeps old config",
                tools.contains("原来的配置没动")
                && tools.contains("MultiSiteCore.findConflicts(all)"));
        check("no blank-input overwrite path left",
                !tools.contains("parsePort(sitePort.getText()")
                && !tools.contains("cfg.siteDomain = siteDomain.getText()"));

        System.out.println("TestV661 passed=" + passed
                + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
