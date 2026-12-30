import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.TunnelCore;
import com.phoneserver.app.core.TunnelmoleTunnel;
import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.DomainCore;
import com.phoneserver.app.core.FreeDomainCore;
import com.phoneserver.app.core.QrCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.TextCore;
import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.AdminCore;
import com.phoneserver.app.core.AdminLoginCore;
import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.PayWatchCore;
import com.phoneserver.app.core.HelpCore;
import com.phoneserver.app.core.UiPalette;
import com.phoneserver.app.core.NetCore;
import com.phoneserver.app.core.SelfCheckCore;
import com.phoneserver.app.core.SetupCore;
import com.phoneserver.app.core.NotifyCore;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Desktop JVM tests for the exact server core that ships in the APK. */
public class TestMain {
    static int passed = 0, failed = 0;

    /** HSV saturation of an ARGB color (0 = pure gray). */
    static double saturation(int argb) {
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        int mx = Math.max(r, Math.max(g, b));
        int mn = Math.min(r, Math.min(g, b));
        return mx == 0 ? 0 : (mx - mn) / (double) mx;
    }

    static void check(String name, boolean cond, String detail) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name + " :: " + detail); }
    }

    static class Resp {
        int status; String body; Map<String, String> headers = new HashMap<>();
    }

    /** Feed a raw HTTP request through the server core (no real socket:
        this sandbox intercepts TCP, and the stream path is the same code). */
    static Resp request(HttpServerCore server, String method, String path,
                        Map<String, String> headers, String body) throws Exception {
        StringBuilder req = new StringBuilder();
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        req.append("Host: 127.0.0.1\r\n");
        if (headers != null) headers.forEach((k, v) ->
                req.append(k).append(": ").append(v).append("\r\n"));
        byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (bodyBytes.length > 0) req.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        req.append("\r\n");
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        raw.write(req.toString().getBytes(StandardCharsets.UTF_8));
        raw.write(bodyBytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        server.handleConnection(new ByteArrayInputStream(raw.toByteArray()), out, "127.0.0.1");
        String text = out.toString(StandardCharsets.UTF_8);
        Resp r = new Resp();
        int split = text.indexOf("\r\n\r\n");
        String head = split >= 0 ? text.substring(0, split) : text;
        r.body = split >= 0 ? text.substring(split + 4) : "";
        String[] lines = head.split("\r\n");
        r.status = Integer.parseInt(lines[0].split(" ")[1]);
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) r.headers.put(lines[i].substring(0, colon).trim().toLowerCase(),
                    lines[i].substring(colon + 1).trim());
        }
        return r;
    }

    static Resp get(HttpServerCore server, String path, Map<String, String> headers) throws Exception {
        return request(server, "GET", path, headers, null);
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("phoneserver-test");
        SiteStore store = new SiteStore(tmp.toFile());

        // 1. Sample site creation + detection
        SiteStore.Site sample = store.createSampleSite();
        check("sample site created", sample != null && sample.fileCount >= 4,
                String.valueOf(sample == null ? null : sample.fileCount));
        check("sample is STATIC canRun", "STATIC".equals(sample.type) && sample.canRun, sample.type);

        // 2. Zip import: nested folder unwrapping + static detection
        ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zipBytes)) {
            add(z, "mysite/index.html", "<h1>Hello Phone</h1>");
            add(z, "mysite/style.css", "body{color:red}");
            add(z, "mysite/.env", "SECRET=should-not-leak");
            add(z, "mysite/data.sql", "CREATE TABLE t(x);");
            add(z, "mysite/big.bin", "0123456789".repeat(1000));
            add(z, "../evil.txt", "evil");
            add(z, "mysite/sub/page.html", "<p>sub</p>");
        }
        SiteStore.ImportResult imp = store.importZip(
                new ByteArrayInputStream(zipBytes.toByteArray()), "mysite.zip", null);
        check("zip import nested root", new File(imp.site.filesDir, "index.html").isFile(),
                Arrays.toString(imp.site.filesDir.list()));
        check("zip traversal blocked", !new File(tmp.toFile(), "evil.txt").exists()
                && imp.warnings.stream().anyMatch(w -> w.contains("越界")),
                imp.warnings.toString());
        check("imported type STATIC", "STATIC".equals(imp.site.type), imp.site.type);

        // 3. PHP detection
        ByteArrayOutputStream phpZip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(phpZip)) {
            add(z, "index.php", "<?php echo 'secret-code'; ?>");
            add(z, "logo.png", "fakepng");
        }
        SiteStore.ImportResult phpImp = store.importZip(
                new ByteArrayInputStream(phpZip.toByteArray()), "phpsite.zip", null);
        check("php detected runnable (bundled runtime)", "PHP".equals(phpImp.site.type) && phpImp.site.canRun,
                phpImp.site.type);

        // 4. Redeploy preserves data/
        File keep = new File(imp.site.dataDir, "keep.txt");
        Files.writeString(keep.toPath(), "keep-me");
        ByteArrayOutputStream zip2 = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip2)) {
            add(z, "index.html", "<h1>v2</h1>");
        }
        SiteStore.ImportResult re = store.importZip(
                new ByteArrayInputStream(zip2.toByteArray()), "", imp.site.id);
        check("redeploy replaces files", Files.readString(
                new File(re.site.filesDir, "index.html").toPath()).contains("v2"), "");
        check("redeploy preserves data", keep.isFile()
                && Files.readString(keep.toPath()).equals("keep-me"), "");

        // Restore rich site for HTTP tests (re-import first zip as new site)
        SiteStore.ImportResult web = store.importZip(
                new ByteArrayInputStream(zipBytes.toByteArray()), "web.zip", null);

        // 5. HTTP server behaviour
        int port = 18080 + new Random().nextInt(1000);
        HttpServerCore.Config cfg = new HttpServerCore.Config();
        cfg.rootDir = web.site.filesDir;
        cfg.port = port;
        cfg.localhostOnly = true;
        cfg.siteName = "测试站点";
        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        HttpServerCore server = new HttpServerCore(cfg, logs::add);
        server.start();
        check("server binds and runs", server.isRunning(), "");
        try {
            Resp r = get(server, "/", null);
            check("GET / serves index", r.status == 200 && r.body.contains("Hello Phone"),
                    r.status + " " + r.body);
            r = get(server, "/style.css", null);
            check("CSS mime", r.status == 200 && header(r, "Content-Type").contains("text/css"),
                    header(r, "Content-Type"));
            r = get(server, "/nope.html", null);
            check("404 page", r.status == 404 && r.body.contains("404"), String.valueOf(r.status));
            r = get(server, "/.env", null);
            check(".env blocked, no leak", r.status == 403 && !r.body.contains("should-not-leak"),
                    r.status + " " + r.body);
            r = get(server, "/data.sql", null);
            check(".sql blocked", r.status == 403, String.valueOf(r.status));
            r = get(server, "/%2e%2e/%2e%2e/etc/passwd", null);
            check("traversal blocked", r.status == 403 || r.status == 404,
                    String.valueOf(r.status));
            r = get(server, "/sub/", null);
            check("dir without index 403 (listing off)", r.status == 403, String.valueOf(r.status));
            r = get(server, "/sub/page.html", null);
            check("sub page ok", r.status == 200 && r.body.contains("sub"), String.valueOf(r.status));
            // Range
            r = get(server, "/big.bin", Map.of("Range", "bytes=0-9"));
            check("range 206", r.status == 206 && r.body.equals("0123456789"),
                    r.status + " len=" + r.body.length());
            check("content-range header", header(r, "Content-Range").contains("bytes 0-9/10000"),
                    header(r, "Content-Range"));
            // ETag / 304
            Resp first = get(server, "/style.css", null);
            String etag = header(first, "ETag");
            r = get(server, "/style.css", Map.of("If-None-Match", etag));
            check("etag 304", r.status == 304, String.valueOf(r.status));
            // HEAD
            Resp hr = request(server, "HEAD", "/", null, null);
            check("HEAD ok no body", hr.status == 200 && hr.body.isEmpty()
                    && Integer.parseInt(hr.headers.getOrDefault("content-length", "0")) > 0,
                    hr.status + " bodyLen=" + hr.body.length());
            // POST -> 405
            Resp pr = request(server, "POST", "/", null, "a=b");
            check("POST 405", pr.status == 405, String.valueOf(pr.status));
            check("request count tracked", server.getRequestCount() >= 10,
                    String.valueOf(server.getRequestCount()));
            check("access log written", logs.stream().anyMatch(l -> l.contains("GET / -> 200")),
                    logs.toString());
        } finally {
            server.stop();
        }

        // 6. PHP site over HTTP: 501 explanation, no source leak, static ok
        int port2 = port + 1;
        HttpServerCore.Config cfg2 = new HttpServerCore.Config();
        cfg2.rootDir = phpImp.site.filesDir;
        cfg2.port = port2;
        cfg2.localhostOnly = true;
        cfg2.siteName = "PHP站";
        HttpServerCore server2 = new HttpServerCore(cfg2, s -> { });
        server2.start();
        try {
            Resp r = get(server2, "/", null);
            check("php index 501 no leak", r.status == 501
                    && !r.body.contains("secret-code") && r.body.contains("PHP"),
                    r.status + " " + r.body);
            r = get(server2, "/index.php", null);
            check("php file 501 no leak", r.status == 501 && !r.body.contains("secret-code"),
                    String.valueOf(r.status));
            r = get(server2, "/logo.png", null);
            check("php site static asset ok", r.status == 200, String.valueOf(r.status));
        } finally {
            server2.stop();
        }

        // 7. Password auth
        int port3 = port + 2;
        HttpServerCore.Config cfg3 = new HttpServerCore.Config();
        cfg3.rootDir = web.site.filesDir;
        cfg3.port = port3;
        cfg3.localhostOnly = true;
        cfg3.password = "s3cret";
        HttpServerCore server3 = new HttpServerCore(cfg3, s -> { });
        server3.start();
        try {
            Resp r = get(server3, "/", null);
            check("auth required 401", r.status == 401, String.valueOf(r.status));
            String cred = Base64.getEncoder().encodeToString(
                    "admin:s3cret".getBytes(StandardCharsets.UTF_8));
            r = get(server3, "/", Map.of("Authorization", "Basic " + cred));
            check("auth ok 200", r.status == 200, String.valueOf(r.status));
            String bad = Base64.getEncoder().encodeToString(
                    "admin:wrong".getBytes(StandardCharsets.UTF_8));
            r = get(server3, "/", Map.of("Authorization", "Basic " + bad));
            check("auth wrong 401", r.status == 401, String.valueOf(r.status));
        } finally {
            server3.stop();
        }

        // Tunnel (public access) parsing logic
        check("tunnel url parsed",
                "https://happy-river-abc.trycloudflare.com".equals(TunnelCore.parsePublicUrl(
                        "INF |  https://happy-river-abc.trycloudflare.com    |")),
                String.valueOf(TunnelCore.parsePublicUrl("https://happy-river-abc.trycloudflare.com")));
        check("tunnel api host rejected",
                TunnelCore.parsePublicUrl(
                        "failed: Post \"https://api.trycloudflare.com/tunnel\"") == null,
                "api host must not be shown as site url");
        check("tunnel no url in plain line",
                TunnelCore.parsePublicUrl("Requesting new quick Tunnel...") == null, "");
        check("tunnel command http2 local",
                TunnelCore.buildCommand("/x/libcloudflared.so", 8080).toString()
                        .contains("http://127.0.0.1:8080")
                        && TunnelCore.buildCommand("/x/libcloudflared.so", 8080)
                        .contains("http2"),
                TunnelCore.buildCommand("/x/libcloudflared.so", 8080).toString());
        check("tunnel friendly error dns",
                TunnelCore.friendlyError("dial tcp: lookup api.trycloudflare.com: no such host") != null,
                "");
        check("tunnel friendly error none for normal line",
                TunnelCore.friendlyError("INF Connection established connIndex=0") == null, "");
        check("tunnel connected line",
                TunnelCore.isConnectedLine("INF Connection established connIndex=0"), "");

        // ---- v1.2: domain config ----
        check("domain normalize strips scheme/path/port",
                "www.example.com".equals(DomainCore.normalizeDomain(
                        "https://WWW.Example.com:8443/path?q=1")),
                DomainCore.normalizeDomain("https://WWW.Example.com:8443/path"));
        check("domain valid", DomainCore.isValidDomain("www.example.com")
                && DomainCore.isValidDomain("example.cn")
                && DomainCore.isValidDomain("a-b.example.co.uk"), "");
        check("domain invalid rejected", !DomainCore.isValidDomain("")
                && !DomainCore.isValidDomain("localhost")
                && !DomainCore.isValidDomain("192.168.1.1")
                && !DomainCore.isValidDomain("-bad.example.com")
                && !DomainCore.isValidDomain("foo.trycloudflare.com"), "");

        // ---- v3.3.0: DNSHE free-domain auto-sync ----
        check("freedns tunnel host extract",
                "abc-def.trycloudflare.com".equals(FreeDomainCore.tunnelHost(
                        "https://abc-def.trycloudflare.com/path"))
                && "x-123.a.pinggy.link".equals(FreeDomainCore.tunnelHost(
                        "https://x-123.a.pinggy.link"))
                && "me.lhr.life".equals(FreeDomainCore.tunnelHost(
                        "https://me.lhr.life")), "");
        check("freedns bore port rejected",
                FreeDomainCore.tunnelHost("http://bore.pub:12345") == null
                && FreeDomainCore.tunnelHost("") == null
                && FreeDomainCore.tunnelHost(null) == null, "");
        check("freedns validate",
                FreeDomainCore.validateFreeDomain("guaguashangcheng.de5.net") == null
                && FreeDomainCore.validateFreeDomain("bad") != null
                && FreeDomainCore.validateCredential("cfsd_12345678", "API Key") == null
                && FreeDomainCore.validateCredential("adns_12345678", "API Key") != null
                && FreeDomainCore.validateCredential("", "API Secret") != null, "");
        String subs = "{\"success\":true,\"count\":2,\"subdomains\":["
                + "{\"id\":7,\"subdomain\":\"other\",\"rootdomain\":\"de5.net\","
                + "\"full_domain\":\"other.de5.net\",\"status\":\"active\"},"
                + "{\"id\":42,\"subdomain\":\"guaguashangcheng\","
                + "\"rootdomain\":\"de5.net\","
                + "\"full_domain\":\"guaguashangcheng.de5.net\","
                + "\"status\":\"active\"}]}";
        check("freedns subdomain find",
                "42".equals(FreeDomainCore.findSubdomainId(subs,
                        "guaguashangcheng.de5.net"))
                && FreeDomainCore.findSubdomainId(subs, "nope.de5.net") == null, "");
        String recs = "{\"success\":true,\"records\":["
                + "{\"id\":738492016583241,\"name\":\"guaguashangcheng.de5.net\","
                + "\"type\":\"CNAME\",\"content\":\"cloud11808.sfycn.cn\","
                + "\"ttl\":600},"
                + "{\"id\":9,\"name\":\"www.guaguashangcheng.de5.net\","
                + "\"type\":\"CNAME\",\"content\":\"x.example.com\"}]}";
        String[] cur = FreeDomainCore.findApexRecord(recs,
                "guaguashangcheng.de5.net", "CNAME");
        check("freedns record find", cur != null
                && "738492016583241".equals(cur[0])
                && "cloud11808.sfycn.cn".equals(cur[1])
                && FreeDomainCore.findApexRecord("{}", "a.de5.net", "CNAME") == null
                && FreeDomainCore.findApexRecord(recs,
                        "guaguashangcheng.de5.net", "A") == null, "");
        check("freedns bodies",
                FreeDomainCore.createBody("42", "h.example.com")
                        .contains("\"subdomain_id\":42")
                && FreeDomainCore.createBody("42", "h.example.com")
                        .contains("\"content\":\"h.example.com\"")
                && FreeDomainCore.modifyBody("738492016583241", "h.example.com")
                        .contains("\"id\":738492016583241")
                && FreeDomainCore.deleteBody("9").contains("\"id\":9"), "");
        // ---- v3.4.3: Cloudflare Single Redirect sync (mock API) ----
        check("cf token validate",
                FreeDomainCore.validateCfToken("cfat_1234567890abcdefghij") == null
                && FreeDomainCore.validateCfToken("cfsd_12345678") != null
                && FreeDomainCore.validateCfToken("adns_12345678") != null
                && FreeDomainCore.validateCfToken("") != null
                && FreeDomainCore.validateCfToken("short") != null, "");
        check("cf tunnel origin",
                "https://x-1.a.pinggy.link".equals(FreeDomainCore.tunnelOrigin(
                        "https://x-1.a.pinggy.link/path?q=1"))
                && "http://bore.pub:12345".equals(FreeDomainCore.tunnelOrigin(
                        "http://bore.pub:12345"))
                && FreeDomainCore.tunnelOrigin("") == null
                && FreeDomainCore.tunnelOrigin(null) == null, "");
        String zoneJson = "{\"success\":true,\"result\":[{\"id\":\""
                + "0123456789abcdef0123456789abcdef"
                + "\",\"name\":\"guaguashangcheng.de5.net\","
                + "\"status\":\"active\",\"paused\":false}]}";
        String[] zone = FreeDomainCore.findZone(zoneJson,
                "guaguashangcheng.de5.net");
        check("cf zone find", zone != null
                && "0123456789abcdef0123456789abcdef".equals(zone[0])
                && "active".equals(zone[1])
                && FreeDomainCore.findZone(zoneJson, "nope.de5.net") == null,
                "");
        String dnsJson = "{\"success\":true,\"result\":[{\"id\":\""
                + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                + "\",\"name\":\"guaguashangcheng.de5.net\","
                + "\"type\":\"CNAME\",\"content\":\"old.pinggy.link\","
                + "\"proxied\":true,\"ttl\":1}]}";
        String[] cfRec = FreeDomainCore.findCfApexRecord(dnsJson,
                "guaguashangcheng.de5.net");
        check("cf apex record proxied", cfRec != null
                && "CNAME".equals(cfRec[1]) && "1".equals(cfRec[2])
                && FreeDomainCore.findCfApexRecord("{\"result\":[]}",
                        "guaguashangcheng.de5.net") == null, "");
        String epJson = "{\"success\":true,\"result\":{\"id\":\""
                + "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                + "\",\"phase\":\"http_request_dynamic_redirect\","
                + "\"rules\":[{\"id\":\"cccccccccccccccccccccccccccccccc"
                + "\",\"ref\":\"phoneserver_redirect\","
                + "\"action\":\"redirect\"}]}}";
        check("cf ruleset + our rule find",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb".equals(
                        FreeDomainCore.rulesetId(epJson))
                && "cccccccccccccccccccccccccccccccc".equals(
                        FreeDomainCore.findOurRuleId(epJson))
                && FreeDomainCore.findOurRuleId("{\"result\":{}}") == null,
                "");
        String ruleBody = FreeDomainCore.redirectRuleBody(
                "guaguashangcheng.de5.net", "https://x-1.a.pinggy.link");
        check("cf redirect rule body",
                ruleBody.contains("\"ref\":\"phoneserver_redirect\"")
                && ruleBody.contains("http.host eq \\\"guaguashangcheng.de5.net\\\"")
                && ruleBody.contains("concat(\\\"https://x-1.a.pinggy.link\\\"")
                && ruleBody.contains("http.request.uri.path")
                && ruleBody.contains("\"status_code\":302")
                && ruleBody.contains("\"preserve_query_string\":true")
                && FreeDomainCore.entrypointBody("a.de5.net",
                        "https://h.example.com").startsWith("{\"rules\":["),
                ruleBody);
        check("cf error plain chinese",
                FreeDomainCore.plainCfError(403, "{}").contains("权限")
                && FreeDomainCore.plainCfError(404, "{}").contains("域名"),
                "");
        // ---- v3.4.9: Worker reverse proxy ----
        String zoneAcct = "{\"result\":[{\"id\":\""
                + "0123456789abcdef0123456789abcdef"
                + "\",\"name\":\"guaguashangcheng.de5.net\","
                + "\"status\":\"active\",\"account\":{\"id\":\""
                + "fedcba9876543210fedcba9876543210\",\"name\":\"a\"}}]}";
        check("cf account id find",
                "fedcba9876543210fedcba9876543210".equals(
                        FreeDomainCore.findAccountId(zoneAcct,
                                "guaguashangcheng.de5.net"))
                && FreeDomainCore.findAccountId("{}", "a.de5.net") == null,
                "");
        String meta = FreeDomainCore.workerMetadata(
                "https://x.tunnelmole.net");
        check("worker metadata target binding",
                meta.contains("\"main_module\":\"worker.js\"")
                && meta.contains("\"name\":\"TARGET\"")
                && meta.contains("https://x.tunnelmole.net"), meta);
        String ws = FreeDomainCore.workerScript();
        check("worker script proxy rewrites",
                ws.contains("env.TARGET")
                && ws.contains("getSetCookie")
                && ws.contains("Domain=")
                && ws.contains("location")
                && ws.contains("X-Forwarded-Host")
                && ws.contains("text/html")
                && ws.contains("redirect: 'manual'")
                && ws.contains("req.body"), "");
        String routesJson = "{\"result\":[{\"id\":\""
                + "dddddddddddddddddddddddddddddddd"
                + "\",\"pattern\":\"guaguashangcheng.de5.net/*\","
                + "\"script\":\"phoneserver-proxy\"}]}";
        check("worker route find + body",
                "dddddddddddddddddddddddddddddddd".equals(
                        FreeDomainCore.findOurRouteId(routesJson,
                                "guaguashangcheng.de5.net"))
                && FreeDomainCore.findOurRouteId("{\"result\":[]}",
                        "guaguashangcheng.de5.net") == null
                && FreeDomainCore.routeBody("guaguashangcheng.de5.net")
                        .contains("phoneserver-proxy"), "");
        check("worker error plain chinese",
                FreeDomainCore.plainWorkerError(403)
                        .contains("Workers Scripts"), "");
        String werr = FreeDomainCore.plainWorkerError("上传 Worker 脚本",
                403, "{\"errors\":[{\"code\":10000,"
                + "\"message\":\"Authentication error\"}]}");
        check("worker error shows stage and cf code",
                werr.contains("上传 Worker 脚本") && werr.contains("10000")
                && werr.contains("不是 workers编辑器"), werr);
        check("worker script pinggy no-screen header",
                ws.contains("X-Pinggy-No-Screen")
                && ws.contains("origin.host.includes('pinggy')"), "");
        check("workers subdomain name valid",
                FreeDomainCore.workersSubdomainName(
                        "guaguashangcheng.de5.net")
                        .matches("phoneserver-[a-z0-9]+"), "");
        check("freedns error plain chinese",
                FreeDomainCore.plainApiError(401, "{}").contains("钥匙")
                && FreeDomainCore.plainApiError(409, "{}").contains("旧记录"), "");
        String fakeToken = "eyJhIjoiZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyIn0";
        check("token mask hides middle",
                !DomainCore.maskToken(fakeToken).contains("Zm9vYmFyZm9v")
                        && DomainCore.maskToken(fakeToken).contains("••••"),
                DomainCore.maskToken(fakeToken));
        check("token redacted from logs",
                !DomainCore.redact("starting with " + fakeToken, fakeToken)
                        .contains(fakeToken), "");
        check("token validation", DomainCore.validateToken(fakeToken) == null
                && DomainCore.validateToken("short") != null
                && DomainCore.validateToken("") != null, "");
        check("named tunnel command has no token",
                !TunnelCore.buildNamedCommand("/x/libcloudflared.so").toString()
                        .contains(fakeToken)
                        && TunnelCore.buildNamedCommand("/x/libcloudflared.so")
                        .contains("run"), "");
        check("named tunnel token error friendly",
                TunnelCore.friendlyError("ERR invalid tunnel secret") != null
                        && TunnelCore.friendlyError("ERR invalid tunnel secret")
                        .contains("Token"), "");

        // ---- v1.2: QR codes ----
        boolean[][] qr = QrCore.encode("https://www.example.com", 64);
        int black = 0;
        for (boolean[] row : qr) for (boolean b : row) if (b) black++;
        check("qr generated with modules", qr.length >= 21 && black > 100,
                qr.length + "x" + qr[0].length + " black=" + black);
        boolean[][] qr2 = QrCore.encode("https://other.example.com", 64);
        boolean differs = qr.length != qr2.length;
        if (!differs) {
            outer:
            for (int y = 0; y < qr.length; y++) {
                for (int x = 0; x < qr[y].length; x++) {
                    if (qr[y][x] != qr2[y][x]) { differs = true; break outer; }
                }
            }
        }
        check("qr differs per url", differs, "");

        // ---- v1.2: database discovery / sample db ----
        File sampleDb = new File(sample.dataDir, "sample.db");
        check("sample database created", sampleDb.isFile()
                && DbCore.isSqliteFile(sampleDb), String.valueOf(sampleDb.length()));
        String sampleBytes = new String(Files.readAllBytes(sampleDb.toPath()),
                StandardCharsets.ISO_8859_1);
        check("sample db has users/messages tables",
                sampleBytes.contains("users") && sampleBytes.contains("messages")
                        && sampleBytes.contains("settings"), "");
        List<DbCore.DbFile> found = DbCore.discover(
                store.siteDirOf(sample), sample.filesDir, sample.dataDir);
        check("database discovery finds sample", found.size() == 1
                && found.get(0).inDataDir
                && found.get(0).relativePath.contains("sample.db"),
                found.toString());
        File fakeDb = new File(web.site.filesDir, "fake.db");
        Files.writeString(fakeDb.toPath(), "not a database");
        File realCopy = new File(web.site.filesDir, "real.sqlite3");
        Files.copy(sampleDb.toPath(), realCopy.toPath());
        List<DbCore.DbFile> foundWeb = DbCore.discover(
                store.siteDirOf(web.site), web.site.filesDir, web.site.dataDir);
        check("discovery ignores non-sqlite .db", foundWeb.size() == 1
                && foundWeb.get(0).name.equals("real.sqlite3"),
                String.valueOf(foundWeb.size()));

        // ---- v1.2: SQL classification / browse query ----
        check("sql classify read", DbCore.classifySql("SELECT * FROM users")
                == DbCore.SqlKind.READ
                && DbCore.classifySql("WITH x AS (SELECT 1) SELECT * FROM x")
                == DbCore.SqlKind.READ
                && DbCore.classifySql("PRAGMA table_info(users)")
                == DbCore.SqlKind.READ, "");
        check("sql classify write", DbCore.classifySql("UPDATE users SET name='x'")
                == DbCore.SqlKind.WRITE
                && DbCore.classifySql("DELETE FROM users WHERE id=1")
                == DbCore.SqlKind.WRITE
                && DbCore.classifySql("INSERT INTO users(name) VALUES('x')")
                == DbCore.SqlKind.WRITE, "");
        check("sql classify ddl/dangerous",
                DbCore.classifySql("CREATE TABLE t(x)") == DbCore.SqlKind.DDL
                && DbCore.classifySql("DROP TABLE users") == DbCore.SqlKind.DANGEROUS
                && DbCore.classifySql("SELECT 1; DROP TABLE users")
                == DbCore.SqlKind.DANGEROUS
                && DbCore.classifySql("") == DbCore.SqlKind.EMPTY, "");
        DbCore.SqlAndArgs browse = DbCore.buildBrowseQuery(
                "users", Arrays.asList("id", "name"), "张", 20, 40);
        check("browse query paged+search", browse.sql.contains("LIMIT 20 OFFSET 40")
                && browse.sql.contains("LIKE ?") && browse.args.size() == 2
                && browse.args.get(0).equals("%张%"), browse.sql);
        check("quote ident escapes", "\"a\"\"b\"".equals(DbCore.quoteIdent("a\"b")), "");

        // ---- v1.2: backup / import ----
        File backupDir = new File(sample.dataDir, "db-backups");
        File b1 = DbCore.backupDatabase(sampleDb, backupDir, 2);
        Thread.sleep(1100);
        File b2 = DbCore.backupDatabase(sampleDb, backupDir, 2);
        Thread.sleep(1100);
        File b3 = DbCore.backupDatabase(sampleDb, backupDir, 2);
        check("backup rotation keeps newest", DbCore.listBackups(backupDir, DbCore.backupBaseName(sampleDb))
                .size() == 2 && b3.isFile() && !b1.exists(), "");
        File targetDb = new File(tmp.toFile(), "target.db");
        Files.copy(sampleDb.toPath(), targetDb.toPath());
        File invalidImport = new File(tmp.toFile(), "invalid.db");
        Files.writeString(invalidImport.toPath(), "garbage");
        boolean importRejected = false;
        try {
            DbCore.importDatabase(invalidImport, targetDb, backupDir);
        } catch (IOException e) {
            importRejected = true;
        }
        check("invalid db import rejected, original kept", importRejected
                && DbCore.isSqliteFile(targetDb), "");
        File autoBackup = DbCore.importDatabase(b3, targetDb, backupDir);
        check("db import replaces with auto-backup", autoBackup != null
                && autoBackup.isFile() && DbCore.isSqliteFile(targetDb), "");

        // ---- v1.2: env config ----
        LinkedHashMap<String, String> env = DbCore.parseEnv(
                "# comment\nDB_HOST=1.2.3.4\nexport DB_NAME=my_db\nDB_PASS=\"s3cret-value\"\nBAD LINE\nAPP_ENV=production\n");
        check("env parse", env.size() == 4 && "1.2.3.4".equals(env.get("DB_HOST"))
                && "s3cret-value".equals(env.get("DB_PASS")), env.toString());
        check("env serialize roundtrip",
                DbCore.parseEnv(DbCore.serializeEnv(env)).equals(env), "");
        check("env password masked", !DbCore.maskValue("DB_PASS", "s3cret-value")
                .contains("cret") && DbCore.maskValue("DB_HOST", "1.2.3.4")
                .equals("1.2.3.4"), DbCore.maskValue("DB_PASS", "s3cret-value"));
        check("tcp probe honest errors",
                DbCore.tcpProbe("", 3306, 500).contains("还没填")
                && DbCore.tcpProbe("127.0.0.1", 0, 500).contains("端口不对"), "");

        // ---- v1.2: site config ----
        SiteConfig sc = new SiteConfig();
        sc.indexFile = "home.html";
        sc.spaMode = true;
        sc.custom404 = "lost.html";
        sc.cors = true;
        sc.useSitePassword = true;
        sc.save(store.siteDirOf(web.site));
        SiteConfig loaded = SiteConfig.load(store.siteDirOf(web.site));
        check("site config save/load", loaded.spaMode && loaded.cors
                && loaded.useSitePassword && "home.html".equals(loaded.indexFile)
                && "lost.html".equals(loaded.custom404), "");
        check("site config file validation",
                SiteConfig.validateRelativeFile("index.html", false) == null
                && SiteConfig.validateRelativeFile("../secret", false) != null
                && SiteConfig.validateRelativeFile("", true) == null, "");
        check("rename site", store.renameSite(web.site.id, "改名站点")
                && "改名站点".equals(store.loadSite(web.site.id).name), "");

        // ---- v1.2: HTTP site-config features ----
        Files.writeString(new File(web.site.filesDir, "home.html").toPath(),
                "<h1>SPA Home</h1>");
        Files.writeString(new File(web.site.filesDir, "lost.html").toPath(),
                "<h1>Lost Page</h1>");
        HttpServerCore.Config cfg4 = new HttpServerCore.Config();
        cfg4.rootDir = web.site.filesDir;
        cfg4.port = port + 3;
        cfg4.localhostOnly = true;
        cfg4.siteName = "配置站";
        cfg4.indexFile = "home.html";
        cfg4.spaMode = true;
        cfg4.custom404 = "lost.html";
        cfg4.cors = true;
        HttpServerCore server4 = new HttpServerCore(cfg4, s -> { });
        server4.start();
        try {
            Resp r = get(server4, "/", null);
            check("custom index served", r.status == 200 && r.body.contains("SPA Home"),
                    r.status + " " + r.body);
            r = get(server4, "/some/spa/route", null);
            check("spa fallback to index", r.status == 200 && r.body.contains("SPA Home"),
                    String.valueOf(r.status));
            r = get(server4, "/missing.png", null);
            check("custom 404 for assets", r.status == 404 && r.body.contains("Lost Page"),
                    r.status + " " + r.body);
            r = get(server4, "/real.sqlite3", null);
            check("database file never served", r.status == 403, String.valueOf(r.status));
            r = get(server4, "/fake.db", null);
            check(".db blocked even if fake", r.status == 403, String.valueOf(r.status));
            r = request(server4, "OPTIONS", "/", null, null);
            check("cors preflight 204", r.status == 204
                    && header(r, "Access-Control-Allow-Origin").equals("*"),
                    r.status + " " + r.headers);
            r = get(server4, "/style.css", null);
            check("cors header on files",
                    header(r, "Access-Control-Allow-Origin").equals("*"), r.headers.toString());
        } finally {
            server4.stop();
        }

        // ---- v1.2: site backup export/import roundtrip ----
        ByteArrayOutputStream backupZip = new ByteArrayOutputStream();
        store.exportSiteZip(store.loadSite(web.site.id), backupZip);
        String backupText = new String(backupZip.toByteArray(),
                StandardCharsets.ISO_8859_1);
        check("backup zip contains files+data+config",
                backupText.contains("files/index.html")
                && backupText.contains("site-config.properties")
                && backupText.contains("meta.properties"), "");
        SiteStore.ImportResult restored = store.importBackupZip(
                new ByteArrayInputStream(backupZip.toByteArray()), "backup.zip");
        check("backup restore roundtrip", restored.site != null
                && new File(restored.site.filesDir, "index.html").isFile()
                && SiteConfig.load(store.siteDirOf(restored.site)).spaMode, "");
        boolean badBackupRejected = false;
        try {
            ByteArrayOutputStream bad = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(bad)) {
                add(z, "index.html", "<h1>not a backup</h1>");
            }
            store.importBackupZip(new ByteArrayInputStream(bad.toByteArray()), "bad.zip");
        } catch (IOException e) {
            badBackupRejected = true;
        }
        check("non-backup zip rejected by restore", badBackupRejected, "");

        // v1.3.1 regression: loadSite must use meta-cached stats, not walk
        // the site tree on every call (that ran 1x/second on the UI thread
        // and froze scrolling on real phones).
        SiteStore.Site statsSite = store.loadSite(web.site.id);
        int cachedCount = statsSite.fileCount;
        Files.write(statsSite.filesDir.toPath().resolve("extra-after-import.txt"),
                "x".getBytes(StandardCharsets.UTF_8));
        SiteStore.Site reloaded = store.loadSite(web.site.id);
        check("site stats cached in meta (no tree walk per load)",
                reloaded.fileCount == cachedCount && cachedCount > 0,
                cachedCount + " -> " + reloaded.fileCount);
        String metaText = new String(Files.readAllBytes(
                store.siteDirOf(web.site).toPath().resolve("meta.properties")),
                StandardCharsets.UTF_8);
        check("meta persists fileCount/totalBytes",
                metaText.contains("fileCount") && metaText.contains("totalBytes"), "");



        // ---- v1.3.2: Chinese labels must survive cleanLabel ----
        // (v1.3 stripped cp > 0x2500 = all Chinese: blank buttons/nav)
        check("cleanLabel keeps Chinese buttons",
                TextCore.cleanLabel("复制地址").equals("复制地址")
                && TextCore.cleanLabel("服务器").equals("服务器")
                && TextCore.cleanLabel("域名设置").equals("域名设置"), "");
        check("cleanLabel keeps hint opening",
                TextCore.cleanLabel("不用同一个 Wi-Fi：开启后生成网址")
                        .startsWith("不用同一个"), "");
        check("cleanLabel strips emoji only",
                TextCore.cleanLabel("\uD83C\uDF0D 外网访问").equals("外网访问")
                && TextCore.cleanLabel("\u2B06 上传源码").equals("上传源码")
                && TextCore.cleanLabel("\u25B6 启动服务器").equals("启动服务器")
                && TextCore.cleanLabel("v1.3.2").equals("v1.3.2"), "");

        // ---- v1.3.2: contrast pairs (light + dark, incl. disabled) ----
        check("contrast light text/muted on card",
                UiPalette.contrastRatio(UiPalette.LIGHT_TEXT, UiPalette.LIGHT_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_MUTED, UiPalette.LIGHT_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_MUTED, UiPalette.LIGHT_BG_TOP) >= 4.5, "");
        check("contrast dark text/muted on card",
                UiPalette.contrastRatio(UiPalette.DARK_TEXT, UiPalette.DARK_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_MUTED, UiPalette.DARK_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_MUTED, UiPalette.DARK_BG_TOP) >= 4.5, "");
        check("contrast semantic text light",
                UiPalette.contrastRatio(UiPalette.LIGHT_ACCENT, UiPalette.LIGHT_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_ACCENT_BLUE, UiPalette.LIGHT_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_SUCCESS, UiPalette.LIGHT_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_WARNING, UiPalette.LIGHT_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_DANGER, UiPalette.LIGHT_CARD) >= 4.5, "");
        check("contrast semantic text dark",
                UiPalette.contrastRatio(UiPalette.DARK_ACCENT, UiPalette.DARK_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_ACCENT_BLUE, UiPalette.DARK_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_SUCCESS, UiPalette.DARK_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_WARNING, UiPalette.DARK_CARD) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_DANGER, UiPalette.DARK_CARD) >= 4.5, "");
        check("contrast input text/hint both modes",
                UiPalette.contrastRatio(UiPalette.LIGHT_TEXT, UiPalette.LIGHT_INPUT_BG) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_MUTED, UiPalette.LIGHT_INPUT_BG) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_TEXT, UiPalette.DARK_INPUT_BG) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_MUTED, UiPalette.DARK_INPUT_BG) >= 4.5, "");
        // ---- v4.1 glass design: gradients + translucent cards,
        // every stop / effective color still AA ----
        boolean gradOk = true;
        for (int[] g : new int[][]{UiPalette.GRADIENT_SIGNATURE,
                UiPalette.GRADIENT_ORANGE, UiPalette.GRADIENT_PURPLE,
                UiPalette.GRADIENT_RED, UiPalette.GRADIENT_BLUE}) {
            for (int stop : g) {
                if (UiPalette.contrastRatio(UiPalette.WHITE, stop) < 4.5) {
                    gradOk = false;
                }
            }
        }
        check("v4.1 gradient stops carry white text AA", gradOk, "");
        check("v4.1 hero glass effective color AA both modes",
                UiPalette.contrastRatio(UiPalette.LIGHT_TEXT,
                        UiPalette.blendOver(UiPalette.HERO_LIGHT[0],
                                UiPalette.LIGHT_BG_TOP)) >= 4.5
                && UiPalette.contrastRatio(UiPalette.LIGHT_MUTED,
                        UiPalette.blendOver(UiPalette.HERO_LIGHT[1],
                                UiPalette.LIGHT_BG_BOTTOM)) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_TEXT,
                        UiPalette.blendOver(UiPalette.HERO_DARK[0],
                                UiPalette.DARK_BG_TOP)) >= 4.5
                && UiPalette.contrastRatio(UiPalette.DARK_MUTED,
                        UiPalette.blendOver(UiPalette.HERO_DARK[1],
                                UiPalette.DARK_BG_BOTTOM)) >= 4.5, "");
        boolean accentOk = UiPalette.ACCENTS.length
                == UiPalette.ACCENT_LABELS.length
                && UiPalette.ACCENTS.length >= 4
                && UiPalette.ACCENTS.length <= 8;
        for (int i = 0; i < UiPalette.ACCENTS.length; i++) {
            accentOk &= UiPalette.contrastRatio(UiPalette.WHITE,
                    UiPalette.accentFill(i)) >= 4.5
                    && UiPalette.contrastRatio(
                            UiPalette.accentText(i, false),
                            UiPalette.LIGHT_CARD) >= 4.5
                    && UiPalette.contrastRatio(
                            UiPalette.accentText(i, true),
                            UiPalette.DARK_CARD) >= 4.5
                    && UiPalette.contrastRatio(UiPalette.WHITE,
                            UiPalette.accentGradient(i)[1]) >= 4.5;
        }
        check("v4.1 limited accents all AA", accentOk
                && UiPalette.clampAccent(99) == 0
                && UiPalette.clampAccent(-1) == 0, "");
        check("v4.1 theme resolve deep/light/system",
                UiPalette.resolveDark(UiPalette.THEME_DARK, false)
                && !UiPalette.resolveDark(UiPalette.THEME_LIGHT, true)
                && UiPalette.resolveDark(UiPalette.THEME_SYSTEM, true)
                && !UiPalette.resolveDark(UiPalette.THEME_SYSTEM, false)
                && UiPalette.clampThemeMode(99)
                        == UiPalette.THEME_SYSTEM
                && UiPalette.THEME_LABELS.length == 3, "");
        check("v2.5 single primary hue (legacy accents collapse)",
                UiPalette.LIGHT_ACCENT_BLUE == UiPalette.LIGHT_ACCENT
                && UiPalette.LIGHT_ACCENT_VIOLET == UiPalette.LIGHT_ACCENT
                && UiPalette.DARK_ACCENT_BLUE == UiPalette.DARK_ACCENT
                && UiPalette.DARK_ACCENT_VIOLET == UiPalette.DARK_ACCENT
                && UiPalette.LIGHT_ACCENT == UiPalette.PRIMARY_FILL, "");
        check("v4.1 neutral text (low saturation)",
                saturation(UiPalette.LIGHT_TEXT) < 0.08
                && saturation(UiPalette.DARK_TEXT) < 0.08
                && saturation(UiPalette.LIGHT_MUTED) < 0.15
                && saturation(UiPalette.DARK_MUTED) < 0.15, "");
        check("v2.5 type scale caps poster letters",
                UiPalette.TEXT_MAX <= 20f
                && UiPalette.normalizeTextSize(24f) == 20f
                && UiPalette.normalizeTextSize(19f) == 17f
                && UiPalette.normalizeTextSize(17f) == 16f
                && UiPalette.normalizeTextSize(16.5f) == 15.5f
                && UiPalette.normalizeTextSize(14.5f) == 14f
                && UiPalette.normalizeTextSize(13f) == 13f
                && UiPalette.TEXT_CARD_TITLE <= 16f
                && UiPalette.TEXT_BODY <= 14f, "");
        check("contrast white on primary fill",
                UiPalette.contrastRatio(UiPalette.WHITE,
                        UiPalette.PRIMARY_FILL) >= 4.5, "");
        check("contrast log text on log bg",
                UiPalette.contrastRatio(UiPalette.LOG_TEXT, UiPalette.LOG_BG) >= 4.5, "");

        // ---- v1.3.2: domain empty-state honesty ----
        check("custom mode empty domain is not configured",
                !DomainCore.isCustomConfigured("custom", "")
                && !DomainCore.isCustomConfigured("custom", null)
                && DomainCore.isCustomConfigured("custom", "www.example.com")
                && !DomainCore.isCustomConfigured("free", "www.example.com"), "");
        check("public off hint never claims empty domain",
                !DomainCore.publicOffHint("custom", "").contains("已配置固定域名：，")
                && DomainCore.publicOffHint("custom", "").contains("临时网址")
                && DomainCore.publicOffHint("custom", "www.example.com")
                        .contains("已配置固定域名：www.example.com")
                && DomainCore.publicOffHint("free", "").contains("临时网址"), "");

        // ---- v1.3.2: LAN IP selection (VPN must not win) ----
        NetCore.LanPick wifiVsVpn = NetCore.pickLan(Arrays.asList(
                new NetCore.Iface("tun0", true, false, false,
                        Arrays.asList("10.107.47.160")),
                new NetCore.Iface("wlan0", true, false, false,
                        Arrays.asList("192.168.1.10"))));
        check("lan pick prefers wifi over vpn",
                wifiVsVpn != null && wifiVsVpn.ip.equals("192.168.1.10")
                && !wifiVsVpn.vpnOnly, String.valueOf(wifiVsVpn == null ? null : wifiVsVpn.ip));
        NetCore.LanPick vpnOnly = NetCore.pickLan(Arrays.asList(
                new NetCore.Iface("tun0", true, false, false,
                        Arrays.asList("10.107.47.160")),
                new NetCore.Iface("rmnet0", true, false, false,
                        Arrays.asList("10.55.1.2"))));
        check("lan pick flags vpn-only honestly",
                vpnOnly != null && vpnOnly.vpnOnly
                && vpnOnly.ip.equals("10.107.47.160"), "");
        NetCore.LanPick eth = NetCore.pickLan(Arrays.asList(
                new NetCore.Iface("eth0", true, false, false,
                        Arrays.asList("172.20.1.5")),
                new NetCore.Iface("wlan0", false, false, false,
                        Arrays.asList("192.168.1.10"))));
        check("lan pick ethernet when wifi down",
                eth != null && eth.ip.equals("172.20.1.5") && !eth.vpnOnly, "");
        check("private ipv4 ranges",
                NetCore.isPrivateIpv4("192.168.0.1")
                && NetCore.isPrivateIpv4("172.16.0.1")
                && NetCore.isPrivateIpv4("172.31.255.1")
                && !NetCore.isPrivateIpv4("172.32.0.1")
                && !NetCore.isPrivateIpv4("8.8.8.8")
                && !NetCore.isPrivateIpv4("999.1.1.1"), "");


        // ---- PHP CGI integration (fake php-cgi script) ----
        {
            Path phpRoot = Files.createTempDirectory("php-site");
            Files.writeString(phpRoot.resolve("index.php"), "<?php echo 'x';");
            Files.writeString(phpRoot.resolve("style.css"), "body{}");
            Files.createDirectories(phpRoot.resolve("index"));
            Files.writeString(phpRoot.resolve("index/index.php"), "<?php echo 'u';");
            Files.writeString(phpRoot.resolve("index/login.php"), "<?php echo 'l';");
            Files.writeString(phpRoot.resolve("README-APP.txt"), "secret");
            Files.writeString(phpRoot.resolve("nginx.htaccess"), "try_files");
            Path fakeCgi = phpRoot.resolve("fake-php-cgi.sh");
            Files.writeString(fakeCgi, "#!/bin/sh\n"
                    + "body=$(cat)\n"
                    + "case \"$QUERY_STRING\" in\n"
                    + "  *redir*) printf 'Status: 302 Found\r\nLocation: /target\r\n\r\n' ; exit 0;;\n"
                    + "  *slow*) sleep 5 ;;\n"
                    + "  *crash*) echo 'boom' >&2 ; exit 3;;\n"
                    + "  *empty*) printf 'Content-Type: text/html\r\n\r\n' ; exit 0;;\n"
                    + "esac\n"
                    + "printf 'Content-Type: text/html; charset=utf-8\r\n'\n"
                    + "printf 'Set-Cookie: PHPSESSID=abc123; path=/\r\n'\n"
                    + "printf 'X-Custom: yes\r\n\r\n'\n"
                    + "printf 'method=%s script=%s pathinfo=%s qs=%s body=%s dbhost=%s cookie=%s' "
                    + "\"$REQUEST_METHOD\" \"$SCRIPT_NAME\" \"$PATH_INFO\" \"$QUERY_STRING\" "
                    + "\"$body\" \"$DB_HOST\" \"$HTTP_COOKIE\"\n");
            fakeCgi.toFile().setExecutable(true);
            HttpServerCore.Config pcfg = new HttpServerCore.Config();
            pcfg.rootDir = phpRoot.toFile();
            pcfg.siteName = "PHP测试站";
            pcfg.phpBinary = fakeCgi.toFile();
            pcfg.phpDataDir = phpRoot.toFile();
            pcfg.phpFallback = true;
            pcfg.phpTimeoutMs = 1500;
            pcfg.phpEnv = new LinkedHashMap<>();
            pcfg.phpEnv.put("DB_HOST", "db.example.com");
            pcfg.phpEnv.put("BAD-NAME", "nope");
            HttpServerCore phpServer = new HttpServerCore(pcfg, line -> { });

            Resp r = get(phpServer, "/index.php?a=1", Map.of("Cookie", "uid=7"));
            check("php GET runs via CGI", r.status == 200
                    && r.body.contains("method=GET") && r.body.contains("qs=a=1")
                    && r.body.contains("dbhost=db.example.com")
                    && r.body.contains("cookie=uid=7"), r.status + " " + r.body);
            check("php Set-Cookie passthrough",
                    header(r, "set-cookie").contains("PHPSESSID=abc123"), r.headers.toString());
            r = request(phpServer, "POST", "/index.php",
                    Map.of("Content-Type", "application/x-www-form-urlencoded"),
                    "user=tom&pass=123");
            check("php POST form body", r.status == 200
                    && r.body.contains("method=POST")
                    && r.body.contains("body=user=tom&pass=123"), r.body);
            r = get(phpServer, "/", null);
            check("php directory index.php", r.status == 200
                    && r.body.contains("script=/index.php"), r.status + " " + r.body);
            r = get(phpServer, "/index.php/course/42?x=2", null);
            check("php PATH_INFO routing", r.status == 200
                    && r.body.contains("pathinfo=/course/42"), r.body);
            r = get(phpServer, "/course/42", null);
            check("php pretty-url fallback", r.status == 200
                    && r.body.contains("script=/index.php")
                    && r.body.contains("pathinfo=/course/42"), r.body);
            r = get(phpServer, "/index/index", null);
            check("php try_files uri.php subdir", r.status == 200
                    && r.body.contains("script=/index/index.php")
                    && r.body.contains("pathinfo= "), r.body);
            r = get(phpServer, "/index/login?from=home", null);
            check("php try_files uri.php query", r.status == 200
                    && r.body.contains("script=/index/login.php")
                    && r.body.contains("qs=from=home"), r.body);
            r = request(phpServer, "POST", "/index/login",
                    Map.of("Content-Type", "application/x-www-form-urlencoded"),
                    "user=admin");
            check("php try_files uri.php POST", r.status == 200
                    && r.body.contains("script=/index/login.php")
                    && r.body.contains("body=user=admin"), r.body);
            r = get(phpServer, "/missing.css", null);
            check("php try_files not for missing asset", r.status == 404, r.status + "");
            r = get(phpServer, "/README-APP.txt", null);
            check("readme-app credentials blocked", r.status == 403, r.status + "");
            r = get(phpServer, "/nginx.htaccess", null);
            check("htaccess blocked", r.status == 403, r.status + "");
            r = get(phpServer, "/index.php?redir=1", null);
            check("php redirect 302", r.status == 302
                    && "/target".equals(header(r, "location")), r.status + "");
            r = get(phpServer, "/style.css", null);
            check("php site static still static", r.status == 200
                    && r.body.contains("body{}"), r.body);
            r = get(phpServer, "/missing.png", null);
            check("php fallback not for assets", r.status == 404, r.status + "");
            long t0 = System.currentTimeMillis();
            r = get(phpServer, "/index.php?slow=1", null);
            check("php timeout 504 no hang", r.status == 504
                    && System.currentTimeMillis() - t0 < 4500, r.status + "");
            r = get(phpServer, "/index.php?crash=1", null);
            check("php crash 502 chinese", r.status == 502
                    && r.body.contains("PHP"), r.status + " " + r.body);
            r = get(phpServer, "/index.php?empty=1",
                    Map.of("Accept", "text/html,application/xhtml+xml"));
            check("php empty output diagnostic page", r.status == 200
                    && r.body.contains("PHP 已执行但没有输出")
                    && r.body.contains("本机自检"), r.status + " " + r.body);
            r = request(phpServer, "POST", "/index.php?empty=1",
                    Map.of("Content-Type", "application/json",
                            "Accept", "application/json"), "{}");
            check("php empty api response untouched", r.status == 200
                    && r.body.isEmpty(), r.status + " len=" + r.body.length());
            r = get(phpServer, "/index.php?empty=1",
                    Map.of("Accept", "application/json"));
            check("php empty json accept untouched", r.status == 200
                    && r.body.isEmpty(), r.status + " len=" + r.body.length());

            // php.ini generation
            File ini = new File(phpRoot.toFile(), "php.ini");
            com.phoneserver.app.core.PhpCgiCore.writePhpIni(ini,
                    phpRoot.toFile(), phpRoot.toFile(), false);
            String iniText = Files.readString(ini.toPath());
            check("php.ini generated safe defaults",
                    iniText.contains("display_errors = Off")
                    && iniText.contains("date.timezone = Asia/Shanghai")
                    && iniText.contains("open_basedir")
                    && iniText.contains("disable_functions = exec")
                    && !iniText.contains("ini_set,")
                    && new File(phpRoot.toFile(), "php/sessions").isDirectory(),
                    iniText);
        }


        // ---- v1.4.1 audit regressions ----
        {
            Path auditRoot = Files.createDirectories(tmp.resolve("audit-site"));
            Files.writeString(auditRoot.resolve("index.html"), "<h1>audit</h1>");
            Files.writeString(auditRoot.resolve("a+b.txt"), "plus-file");
            Files.writeString(auditRoot.resolve("backup.zip"), "zipdata");
            Files.writeString(auditRoot.resolve("config.php.bak"), "bak");
            Files.writeString(auditRoot.resolve("x.phps"), "<?php secret");
            Files.writeString(auditRoot.resolve("dump.sql.gz"), "gz");
            Files.writeString(auditRoot.resolve("composer.json"), "{}");
            Files.createDirectories(auditRoot.resolve("sub"));
            Files.writeString(auditRoot.resolve("sub/index.html"), "<p>sub</p>");
            Path outside = tmp.resolve("outside-secret.txt");
            Files.writeString(outside, "OUTSIDE-SECRET");
            Files.createDirectories(auditRoot.resolve("linkdir"));
            try {
                Files.createSymbolicLink(
                        auditRoot.resolve("linkdir/index.html"), outside);
            } catch (Exception ignored) { }
            HttpServerCore.Config acfg = new HttpServerCore.Config();
            acfg.rootDir = auditRoot.toFile();
            acfg.port = 18099;
            HttpServerCore audit = new HttpServerCore(acfg, line -> { });
            Resp r;
            r = get(audit, "/backup.zip", null);
            check("audit backup zip blocked", r.status == 403, r.status + "");
            r = get(audit, "/x.phps", null);
            check("audit phps blocked", r.status == 403 && !r.body.contains("secret"),
                    r.status + "");
            r = get(audit, "/dump.sql.gz", null);
            check("audit sql.gz blocked", r.status == 403, r.status + "");
            r = get(audit, "/composer.json", null);
            check("audit composer.json blocked", r.status == 403, r.status + "");
            r = get(audit, "/a+b.txt", null);
            check("audit plus filename", r.status == 200
                    && r.body.contains("plus-file"), r.status + " " + r.body);
            r = get(audit, "/sub", null);
            check("audit dir redirect slash", r.status == 301
                    && header(r, "location").endsWith("/sub/"),
                    r.status + " " + header(r, "location"));
            r = get(audit, "/linkdir/", null);
            check("audit symlinked index blocked", r.status != 200
                    && !r.body.contains("OUTSIDE-SECRET"), r.status + " " + r.body);
            // Raw malformed requests
            String rawDup = "GET / HTTP/1.1\r\nHost: a\r\nContent-Length: 3\r\n"
                    + "Content-Length: 5\r\n\r\nabc";
            ByteArrayOutputStream o1 = new ByteArrayOutputStream();
            audit.handleConnection(new ByteArrayInputStream(
                    rawDup.getBytes(StandardCharsets.UTF_8)), o1, "127.0.0.1");
            check("audit duplicate CL rejected",
                    o1.toString(StandardCharsets.UTF_8).startsWith("HTTP/1.1 400"),
                    o1.toString(StandardCharsets.UTF_8));
            String rawTe = "POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 3\r\n"
                    + "Transfer-Encoding: chunked\r\n\r\n0\r\n\r\n";
            ByteArrayOutputStream o2 = new ByteArrayOutputStream();
            audit.handleConnection(new ByteArrayInputStream(
                    rawTe.getBytes(StandardCharsets.UTF_8)), o2, "127.0.0.1");
            check("audit CL+TE rejected",
                    o2.toString(StandardCharsets.UTF_8).startsWith("HTTP/1.1 400"),
                    o2.toString(StandardCharsets.UTF_8));
            String rawLong = "GET / HTTP/1.1\r\nHost: a\r\nX-Big: "
                    + "x".repeat(9000) + "\r\n\r\n";
            ByteArrayOutputStream o3 = new ByteArrayOutputStream();
            audit.handleConnection(new ByteArrayInputStream(
                    rawLong.getBytes(StandardCharsets.UTF_8)), o3, "127.0.0.1");
            check("audit oversized header 431",
                    o3.toString(StandardCharsets.UTF_8).startsWith("HTTP/1.1 431"),
                    o3.toString(StandardCharsets.UTF_8));
            // POST huge body to static file refused without buffering route
            r = request(audit, "POST", "/index.html",
                    Map.of("Content-Type", "text/plain"), "x".repeat(1000));
            check("audit static POST 405", r.status == 405, r.status + "");
        }
        {
            // Zip with sibling content must not discard files
            ByteArrayOutputStream zb = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(zb)) {
                add(z, "site/index.html", "<h1>inner</h1>");
                add(z, "assets/logo.txt", "logo");
                add(z, "readme.txt", "readme");
            }
            SiteStore.ImportResult imp2 = store.importZip(
                    new ByteArrayInputStream(zb.toByteArray()), "sibling.zip", null);
            check("audit zip siblings kept",
                    new File(imp2.site.filesDir, "assets/logo.txt").isFile()
                    && new File(imp2.site.filesDir, "readme.txt").isFile()
                    && new File(imp2.site.filesDir, "site/index.html").isFile(),
                    Arrays.toString(imp2.site.filesDir.list()));
            // GBK file names
            ByteArrayOutputStream gb = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(gb,
                    java.nio.charset.Charset.forName("GBK"))) {
                add(z, "index.html", "<h1>gbk</h1>");
                add(z, "中文页面.html", "<p>中文</p>");
            }
            SiteStore.ImportResult imp3 = store.importZip(
                    new ByteArrayInputStream(gb.toByteArray()), "gbk.zip", null,
                    java.nio.charset.Charset.forName("GBK"));
            check("audit gbk zip names",
                    new File(imp3.site.filesDir, "中文页面.html").isFile(),
                    Arrays.toString(imp3.site.filesDir.list()));
            // deleteRecursively must not follow symlinks
            Path victim = Files.createDirectories(tmp.resolve("victim"));
            Files.writeString(victim.resolve("keep.txt"), "keep");
            Path linkParent = Files.createDirectories(tmp.resolve("linkparent"));
            try {
                Files.createSymbolicLink(linkParent.resolve("link"), victim);
                SiteStore.deleteRecursively(linkParent.toFile());
                check("audit delete keeps symlink target",
                        Files.exists(victim.resolve("keep.txt")), "target deleted!");
            } catch (Exception e) {
                check("audit delete keeps symlink target", false, e.toString());
            }
            // Reserved env keys stripped
            Map<String, String> envIn = new HashMap<>();
            envIn.put("DB_HOST", "db.example.com");
            envIn.put("LD_PRELOAD", "/tmp/evil.so");
            envIn.put("SCRIPT_FILENAME", "/etc/passwd");
            envIn.put("PHPRC", "/tmp");
            Map<String, String> envOut =
                    com.phoneserver.app.core.PhpCgiCore.sanitizeEnv(envIn);
            check("audit reserved env stripped",
                    envOut.size() == 1 && envOut.containsKey("DB_HOST"),
                    envOut.toString());
            check("audit sql load_extension dangerous",
                    DbCore.classifySql("SELECT load_extension('x')")
                            == DbCore.SqlKind.DANGEROUS, "");
            check("audit sql with replace write",
                    DbCore.classifySql("WITH t AS (SELECT 1) REPLACE INTO a SELECT * FROM t")
                            == DbCore.SqlKind.WRITE, "");
            check("audit multi statement",
                    DbCore.hasMultipleStatements("SELECT 1; SELECT 2"), "");
            check("audit semicolon in string",
                    !DbCore.hasMultipleStatements("SELECT 'a;b';"), "");
            check("audit sensitive AUTH/DSN",
                    DbCore.isSensitiveKey("API_AUTH") && DbCore.isSensitiveKey("DB_DSN"), "");
            check("audit like escape",
                    DbCore.escapeLike("50%_\\").equals("50\\%\\_\\\\"),
                    DbCore.escapeLike("50%_\\"));
        }


        // ---- v1.4.2 legacy meta migration regressions ----
        {
            // Site imported before PHP runtime existed: persisted
            // canRun=false + old note, no detection stamp.
            Path legacyBase = Files.createTempDirectory("phoneserver-legacy");
            Path legacyFiles = legacyBase.resolve("sites/legacy-php/files");
            Files.createDirectories(legacyFiles);
            Files.createDirectories(legacyBase.resolve("sites/legacy-php/data"));
            Files.writeString(legacyFiles.resolve("index.php"),
                    "<?php echo 'hi'; ?>");
            Files.writeString(legacyFiles.resolve("style.css"), "body{}");
            Properties lp = new Properties();
            lp.setProperty("name", "29网课模板 (2)");
            lp.setProperty("type", "PHP");
            lp.setProperty("typeLabel", "PHP 网站");
            lp.setProperty("note", "检测到 PHP 源码。当前版本还没有内置 "
                    + "PHP 解释器，PHP 页面暂时跑不起来，静态文件可以正常访问。"
                    + "后续版本接入 PHP 运行时后就能完整运行。");
            lp.setProperty("canRun", "false");
            lp.setProperty("fileCount", "608");
            lp.setProperty("totalBytes", "22544384");
            lp.setProperty("createdAt", "123456789");
            Path legacyMeta = legacyBase.resolve(
                    "sites/legacy-php/meta.properties");
            try (Writer w = Files.newBufferedWriter(legacyMeta,
                    StandardCharsets.UTF_8)) {
                lp.store(w, "legacy");
            }
            SiteStore legacyStore = new SiteStore(legacyBase.toFile(), true);
            SiteStore.Site migrated = legacyStore.loadSite("legacy-php");
            check("legacy php meta migrates to runnable",
                    migrated != null && migrated.canRun
                            && "PHP".equals(migrated.type),
                    migrated == null ? "null" : migrated.type + "/" + migrated.canRun);
            check("legacy php note has no stale wording",
                    migrated != null && !migrated.note.contains("还没有内置")
                            && !migrated.note.contains("暂时跑不起来")
                            && migrated.note.contains("已内置 PHP"),
                    migrated == null ? "null" : migrated.note);
            check("legacy php stats recomputed",
                    migrated != null && migrated.fileCount == 2,
                    migrated == null ? "null" : String.valueOf(migrated.fileCount));
            Properties mp = new Properties();
            try (Reader r = Files.newBufferedReader(legacyMeta,
                    StandardCharsets.UTF_8)) {
                mp.load(r);
            }
            check("legacy meta persisted fresh verdict",
                    "true".equals(mp.getProperty("canRun"))
                            && mp.getProperty("detectionVersion") != null
                            && "true".equals(mp.getProperty("phpRuntimeAvailable"))
                            && "29网课模板 (2)".equals(mp.getProperty("name"))
                            && "123456789".equals(mp.getProperty("createdAt")),
                    mp.toString());
            // Second load: current stamp, no rescan needed, still runnable.
            SiteStore.Site again = legacyStore.loadSite("legacy-php");
            check("migrated php stays runnable",
                    again != null && again.canRun, "");

            // Same legacy site on a device without the PHP component:
            // accurate architecture warning, still not runnable.
            SiteStore noPhpStore = new SiteStore(legacyBase.toFile(), false);
            SiteStore.Site noPhp = noPhpStore.loadSite("legacy-php");
            check("php site on unsupported arch warns accurately",
                    noPhp != null && !noPhp.canRun
                            && noPhp.note.contains("64 位 ARM")
                            && !noPhp.note.contains("还没有内置"),
                    noPhp == null ? "null" : noPhp.note);

            // Legacy Node site keeps its accurate warning after migration.
            Path nodeFiles = legacyBase.resolve("sites/legacy-node/files");
            Files.createDirectories(nodeFiles);
            Files.createDirectories(legacyBase.resolve("sites/legacy-node/data"));
            Files.writeString(nodeFiles.resolve("package.json"), "{}");
            Properties np = new Properties();
            np.setProperty("name", "node-old");
            np.setProperty("type", "NODE");
            np.setProperty("typeLabel", "Node.js 项目");
            np.setProperty("note", "旧说明");
            np.setProperty("canRun", "false");
            np.setProperty("createdAt", "1");
            try (Writer w = Files.newBufferedWriter(
                    legacyBase.resolve("sites/legacy-node/meta.properties"),
                    StandardCharsets.UTF_8)) {
                np.store(w, "legacy");
            }
            SiteStore.Site node = legacyStore.loadSite("legacy-node");
            check("legacy node keeps accurate warning",
                    node != null && !node.canRun
                            && node.note.contains("Node"),
                    node == null ? "null" : node.note);

            // Legacy Java site (pre-v2.3 "不能直接运行" verdict) migrates
            // to runnable now that OpenJDK is bundled.
            Path javaFiles = legacyBase.resolve("sites/legacy-java/files");
            Files.createDirectories(javaFiles);
            Files.createDirectories(legacyBase.resolve("sites/legacy-java/data"));
            Files.writeString(javaFiles.resolve("pom.xml"), "<project/>");
            Properties jp = new Properties();
            jp.setProperty("name", "roncoo-old");
            jp.setProperty("type", "JAVA");
            jp.setProperty("typeLabel", "Java 项目");
            jp.setProperty("note", "检测到 Java 项目。当前版本不能直接运行 Java 后端；");
            jp.setProperty("canRun", "false");
            jp.setProperty("createdAt", "1");
            try (Writer w = Files.newBufferedWriter(
                    legacyBase.resolve("sites/legacy-java/meta.properties"),
                    StandardCharsets.UTF_8)) {
                jp.store(w, "legacy");
            }
            SiteStore.Site javaSite = legacyStore.loadSite("legacy-java");
            check("legacy java site migrates to runnable",
                    javaSite != null && javaSite.canRun
                            && javaSite.note.contains("OpenJDK 17")
                            && !javaSite.note.contains("不能直接运行"),
                    javaSite == null ? "null" : javaSite.note);
            SiteStore noJavaStore = new SiteStore(legacyBase.toFile(), true, false);
            SiteStore.Site noJava = noJavaStore.loadSite("legacy-java");
            check("java site on unsupported arch warns accurately",
                    noJava != null && !noJava.canRun
                            && noJava.note.contains("64 位 ARM"),
                    noJava == null ? "null" : noJava.note);

            // Persisted-settings sanitizers + site-config fallback.
            check("settings port sanitized",
                    com.phoneserver.app.core.SettingsCore.sanitizePort(80) == 8080
                            && com.phoneserver.app.core.SettingsCore.sanitizePort(70000) == 8080
                            && com.phoneserver.app.core.SettingsCore.sanitizePort(8081) == 8081,
                    "");
            check("settings domain mode sanitized",
                    "free".equals(com.phoneserver.app.core.SettingsCore
                            .sanitizeDomainMode("bogus"))
                            && "custom".equals(com.phoneserver.app.core.SettingsCore
                                    .sanitizeDomainMode("custom")),
                    "");
            Path cfgDir = Files.createTempDirectory("phoneserver-cfg");
            Files.writeString(cfgDir.resolve("site-config.properties"),
                    "indexFile=../evil.php\ncustom404=/etc/passwd\nspaMode=true\n");
            SiteConfig badCfg = SiteConfig.load(cfgDir.toFile());
            check("site config invalid persisted values fall back",
                    badCfg.indexFile.isEmpty()
                            && "404.html".equals(badCfg.custom404)
                            && badCfg.spaMode,
                    badCfg.indexFile + "/" + badCfg.custom404);
        }


        // ---- v1.5: multi-provider tunnels + self check ----
        {
            java.util.List<TunnelCore.Provider> providers =
                    TunnelCore.freeProviders();
            check("free providers no-screen first pinggy fallback",
                    providers.size() == 6
                            && providers.get(0).id.equals("localhostrun")
                            && providers.get(1).id.equals("cloudflare")
                            && providers.get(2).id.equals("tunnelmole")
                            && providers.get(3).id.equals("bore")
                            && providers.get(4).id.equals("serveo")
                            && providers.get(5).id.equals("pinggy")
                            && !providers.get(0).visitorScreen
                            && !providers.get(1).visitorScreen
                            && !providers.get(2).visitorScreen
                            && !providers.get(3).visitorScreen
                            && providers.get(4).visitorScreen
                            && providers.get(5).visitorScreen
                            && providers.stream().allMatch(pr -> pr.timeoutMs > 0
                                    && !pr.limitNote.isEmpty()),
                    providers.toString());
            check("screen notes plain chinese",
                    TunnelCore.providerById("pinggy").screenNote()
                            .contains("Enter site")
                            && TunnelCore.providerById("pinggy").limitNote
                                    .contains("Enter site")
                            && TunnelCore.providerById("cloudflare")
                                    .screenNote().contains("没有提示页")
                            && TunnelCore.providerById("nope") == null
                            && TunnelCore.providerById(null) == null,
                    "");
            check("rotated providers switch channel wraps",
                    TunnelCore.rotatedProviders("pinggy").get(0).id
                            .equals("localhostrun")
                            && TunnelCore.rotatedProviders("pinggy").size() == 6
                            && TunnelCore.rotatedProviders("tunnelmole")
                                    .get(0).id.equals("bore")
                            && TunnelCore.rotatedProviders("bore").get(0).id
                                    .equals("serveo")
                            && TunnelCore.rotatedProviders(null).get(0).id
                                    .equals("localhostrun")
                            && TunnelCore.rotatedProviders("localhostrun")
                                    .get(0).id.equals("cloudflare"),
                    "");
            check("attempt progress mentions screen",
                    TunnelCore.attemptProgress(0, 6, providers.get(0))
                            .contains("访客直接进网站")
                            && TunnelCore.attemptProgress(5, 6, providers.get(5))
                                    .contains("提示页"),
                    "");
            // v2.10.8: all-channels-failed auto-retry backoff
            // 1/2/5/10 minutes, capped; note names attempt + delay.
            check("tunnel retry backoff 1/2/5/10 capped",
                    TunnelCore.retryDelayMs(1) == 60000L
                            && TunnelCore.retryDelayMs(2) == 120000L
                            && TunnelCore.retryDelayMs(3) == 300000L
                            && TunnelCore.retryDelayMs(4) == 600000L
                            && TunnelCore.retryDelayMs(99) == 600000L
                            && TunnelCore.retryDelayMs(0) == 60000L,
                    "");
            check("tunnel retry note explains auto retry",
                    TunnelCore.retryNote(2, TunnelCore.retryDelayMs(2))
                            .contains("自动重试")
                            && TunnelCore.retryNote(2,
                                    TunnelCore.retryDelayMs(2))
                                    .contains("2 分钟")
                            && TunnelCore.retryNote(2,
                                    TunnelCore.retryDelayMs(2))
                                    .contains("第 2 次")
                            && TunnelCore.failureSummary(
                                    java.util.List.of("x：y"))
                                    .contains("不用手动重试"),
                    "");
            {
                // Wiring: failure schedules retry (not terminal),
                // network callback retries immediately, success
                // after outage announces, icon is bitmap full-color
                // with no setColor tint path.
                Path base = Path.of("app/src/main/java/com/phoneserver/app");
                if (!Files.exists(base)) {
                    base = Path.of("/home/hatch/workspace/projects"
                            + "/phone-server-app/app/src/main/java/com"
                            + "/phoneserver/app");
                }
                String svc = Files.readString(
                        base.resolve("ServerService.java"));
                String notify = Files.readString(
                        base.resolve("Notify.java"));
                check("tunnel retry wiring present",
                        svc.contains("scheduleTunnelRetry(gen, summary")
                                && svc.contains("registerDefaultNetworkCallback")
                                && svc.contains("retryTunnelNow(tunnelGen")
                                && svc.contains("外网已自动恢复")
                                && svc.contains("tunnelFailureNotified"),
                        "");
                // v2.10.9 supersedes: small icon is the launcher
                // mipmap resource, setColor steady blue is back,
                // channels renamed _v2 with migration.
                check("notify small icon mipmap + blue + _v2 channels",
                        notify.contains(
                                "Icon.createWithResource(ctx, "
                                        + "R.mipmap.ic_launcher)")
                                && notify.contains(
                                        ".setColor(0xFF335C7D)")
                                && notify.contains(
                                        "\"server_status_v2\"")
                                && notify.contains(
                                        "migrateLegacyChannels"),
                        "");
            }
            // Pinned SSH host keys must match provider-published
            // fingerprints (v1.5.1 Pinggy key was truncated in
            // transcription, so pinning always rejected it).
            {
                Path sshPath = Path.of(
                        "app/src/main/java/com/phoneserver/app/SshTunnel.java");
                if (!Files.exists(sshPath)) {
                    sshPath = Path.of("/home/hatch/workspace/projects"
                            + "/phone-server-app/app/src/main/java/com"
                            + "/phoneserver/app/SshTunnel.java");
                }
                String sshSrc = Files.readString(sshPath);
                java.util.regex.Matcher km = java.util.regex.Pattern
                        .compile("\"(AAAA[^\"]+)\"").matcher(sshSrc);
                java.util.List<String> fps = new java.util.ArrayList<>();
                while (km.find()) {
                    byte[] blob = java.util.Base64.getDecoder()
                            .decode(km.group(1));
                    fps.add("SHA256:" + java.util.Base64.getEncoder()
                            .withoutPadding().encodeToString(
                                    java.security.MessageDigest
                                            .getInstance("SHA-256")
                                            .digest(blob)));
                }
                check("pinned ssh host keys match official fingerprints",
                        fps.contains("SHA256:nFd5rfJMGuZXvfeRzJ/BtT3TfksAxTWMajcrHRcI7AM")
                                && fps.contains("SHA256:FV8IMJ4IYjYUTnd6on7PqbRjaZf4c1EhhEBgeUdE94I")
                                && fps.contains("SHA256:07jcXlJ4SkBnyTmaVnmTpXuBiRx2+Q2adxbttO9gt0M")
                                && sshSrc.contains("setPortForwardingR(\"\"")
                                && !sshSrc.contains("s.setTimeout("),
                        fps.toString());
            }
            check("pinggy url parsed",
                    "https://abc-1-2-3-4.a.free.pinggy.link".equals(
                            TunnelCore.parseProviderUrl("pinggy",
                                    "https://abc-1-2-3-4.a.free.pinggy.link"))
                            && "https://x9.run.pinggy-free.link".equals(
                            TunnelCore.parseProviderUrl("pinggy",
                                    "  https://x9.run.pinggy-free.link  ")),
                    "");
            check("pinggy banner url rejected",
                    TunnelCore.parseProviderUrl("pinggy",
                            "see https://pinggy.io/docs") == null, "");
            check("localhost.run url parsed, admin rejected",
                    "https://a1b2c3.lhr.life".equals(
                            TunnelCore.parseProviderUrl("localhostrun",
                                    "a1b2c3.lhr.life tunneled, https://a1b2c3.lhr.life"))
                            && TunnelCore.parseProviderUrl("localhostrun",
                                    "https://admin.localhost.run") == null,
                    "");
            check("serveo url parsed, site rejected",
                    "https://abc123.serveousercontent.com".equals(
                            TunnelCore.parseProviderUrl("serveo",
                                    "Forwarding HTTP traffic from https://abc123.serveousercontent.com"))
                            && TunnelCore.parseProviderUrl("serveo",
                                    "https://serveo.net/docs") == null,
                    "");
            check("bore frames parse",
                    "hello:12345".equals(TunnelCore.parseBoreFrame("{\"Hello\":12345}"))
                            && "heartbeat".equals(TunnelCore.parseBoreFrame("\"Heartbeat\""))
                            && TunnelCore.parseBoreFrame(
                                    "{\"Connection\":\"123e4567-e89b-12d3-a456-426614174000\"}")
                                    .startsWith("conn:")
                            && "challenge".equals(TunnelCore.parseBoreFrame(
                                    "{\"Challenge\":\"123e4567-e89b-12d3-a456-426614174000\"}"))
                            && TunnelCore.boreHelloFrame().equals("{\"Hello\":0}"),
                    "");
            // ---- v3.4.6: tunnelmole channel ----
            check("tunnelmole provider no-screen + quota note",
                    TunnelCore.providerById("tunnelmole") != null
                            && !TunnelCore.providerById("tunnelmole")
                                    .visitorScreen
                            && TunnelCore.providerById("tunnelmole")
                                    .screenNote().contains("没有提示页")
                            && TunnelCore.providerById("tunnelmole")
                                    .limitNote.contains("12 小时")
                            && TunnelCore.providerById("tunnelmole")
                                    .limitNote.contains("每小时最多开 10 次")
                            && "https://abc-123.tunnelmole.net".equals(
                                    TunnelCore.parseProviderUrl("tunnelmole",
                                            "x https://abc-123.tunnelmole.net y"))
                            && TunnelCore.parseProviderUrl("tunnelmole",
                                    "https://tunnelmole.com/pricing") == null,
                    "");
            check("tunnelmole quota gate spaces attempts 5min",
                    TunnelCore.tunnelmoleWaitMs(0, 1000000L) == 0
                            && TunnelCore.tunnelmoleWaitMs(1000000L, 1000000L)
                                    == 300000L
                            && TunnelCore.tunnelmoleWaitMs(1000000L,
                                    1000000L + 299999L) == 1
                            && TunnelCore.tunnelmoleWaitMs(1000000L,
                                    1000000L + 300000L) == 0
                            && TunnelCore.tunnelmoleCooldownNote(600000L)
                                    .contains("冷却")
                            && TunnelCore.tunnelmoleCooldownNote(600000L)
                                    .contains("10 次"),
                    "");
            check("tunnelmole ws accept key rfc6455 example",
                    "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=".equals(
                            TunnelmoleTunnel.acceptKey(
                                    "dGhlIHNhbXBsZSBub25jZQ==")),
                    TunnelmoleTunnel.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="));
            {
                byte[] tmMask = {1, 2, 3, 4};
                boolean tmFrames = true;
                for (int tmLen : new int[]{0, 5, 125, 126, 200, 65535,
                        65536, 70000}) {
                    byte[] tmPayload = new byte[tmLen];
                    for (int i = 0; i < tmLen; i++) {
                        tmPayload[i] = (byte) (i % 251);
                    }
                    byte[] tmWire = TunnelmoleTunnel.encodeFrame(
                            1, tmPayload, tmMask);
                    // Client frames must be masked.
                    if ((tmWire[1] & 0x80) == 0) tmFrames = false;
                    TunnelmoleTunnel.Frame tmDecoded =
                            TunnelmoleTunnel.decodeFrame(
                                    new ByteArrayInputStream(tmWire));
                    if (!tmDecoded.fin || tmDecoded.opcode != 1
                            || !Arrays.equals(tmPayload, tmDecoded.payload)) {
                        tmFrames = false;
                    }
                }
                // Unmasked server frame + ping frame decode.
                TunnelmoleTunnel.Frame tmPing = TunnelmoleTunnel.decodeFrame(
                        new ByteArrayInputStream(
                                serverFrame(true, 9, "hi".getBytes(
                                        StandardCharsets.UTF_8))));
                tmFrames = tmFrames && tmPing.opcode == 9
                        && "hi".equals(new String(tmPing.payload,
                                StandardCharsets.UTF_8));
                check("tunnelmole ws frame codec sizes+mask+ping",
                        tmFrames, "");
            }
            {
                Map<String, Object> tmInit = TunnelmoleTunnel
                        .parseJsonObject(TunnelmoleTunnel
                                .buildInitialiseMessage("client-1"));
                Map<String, Object> tmMsg = TunnelmoleTunnel.parseJsonObject(
                        "{\"type\":\"forwardedRequest\",\"requestId\":\"r1\","
                        + "\"url\":\"https://a.tunnelmole.net/x?y=1\","
                        + "\"method\":\"POST\",\"body\":\"YT0x\","
                        + "\"headers\":{\"host\":\"a.tunnelmole.net\","
                        + "\"x-list\":[\"1\",\"2\"],\"n\":42}}");
                String tmResp = TunnelmoleTunnel.buildForwardedResponse(
                        "r1", "https://a.tunnelmole.net/x?y=1", 201,
                        Map.of("content-type", "text/html"),
                        "你好\"x\"".getBytes(StandardCharsets.UTF_8));
                Map<String, Object> tmRespMap =
                        TunnelmoleTunnel.parseJsonObject(tmResp);
                check("tunnelmole json messages roundtrip",
                        "initialise".equals(tmInit.get("type"))
                                && "client-1".equals(tmInit.get("clientId"))
                                && tmInit.get("connectionInfo") instanceof Map
                                && "forwardedRequest".equals(tmMsg.get("type"))
                                && ((Map<?, ?>) tmMsg.get("headers"))
                                        .get("x-list") instanceof List
                                && "forwardedResponse".equals(
                                        tmRespMap.get("type"))
                                && ((Number) tmRespMap.get("statusCode"))
                                        .intValue() == 201
                                && "你好\"x\"".equals(new String(
                                        Base64.getDecoder().decode(
                                                (String) tmRespMap.get("body")),
                                        StandardCharsets.UTF_8))
                                && "/x?y=1".equals(TunnelmoleTunnel
                                        .requestTarget(
                                                "https://a.tunnelmole.net/x?y=1"))
                                && "/".equals(TunnelmoleTunnel.requestTarget(
                                        "https://a.tunnelmole.net"))
                                && "/p".equals(TunnelmoleTunnel
                                        .requestTarget("/p")),
                        tmResp);
            }
            check("tunnelmole error messages chinese",
                    TunnelmoleTunnel.errorReasonForMessage(Map.of(
                            "type", "hostnameAlreadyTaken"))
                            .contains("已被占用")
                            && TunnelmoleTunnel.errorReasonForMessage(Map.of(
                                    "type", "tooManyDomains"))
                                    .contains("免费额度已用完")
                            && TunnelmoleTunnel.errorReasonForMessage(Map.of(
                                    "type", "clientMessage",
                                    "message", "hello"))
                                    .contains("hello")
                            && TunnelmoleTunnel.errorReasonForMessage(Map.of(
                                    "type", "clientDisconnect"))
                                    .contains("断开")
                            && TunnelmoleTunnel.errorReasonForMessage(Map.of(
                                    "type", "hostnameAssigned")) == null,
                    "");
            {
                // Local site down -> readable 502, not a hang.
                java.net.ServerSocket tmDead = new java.net.ServerSocket(
                        0, 50, java.net.InetAddress.getByName("::1"));
                int tmDeadPort = tmDead.getLocalPort();
                tmDead.close();
                Map<String, Object> tmReq = new LinkedHashMap<>();
                tmReq.put("type", "forwardedRequest");
                tmReq.put("requestId", "r-dead");
                tmReq.put("url", "https://a.tunnelmole.net/");
                tmReq.put("method", "GET");
                tmReq.put("headers", Map.of("host", "a.tunnelmole.net"));
                tmReq.put("body", "");
                Map<String, Object> tmOut = TunnelmoleTunnel
                        .parseJsonObject(TunnelmoleTunnel
                                .handleForwardedRequest(tmReq, "::1",
                                        tmDeadPort));
                check("tunnelmole local down gives 502",
                        ((Number) tmOut.get("statusCode")).intValue() == 502
                                && "r-dead".equals(tmOut.get("requestId")),
                        tmOut.toString());
            }
            {
                // End to end against a fake tunnelmole server + fake
                // local site on loopback: handshake, initialise,
                // hostnameAssigned, ping->pong, fragmented
                // forwardedRequest, chunked local response with two
                // Set-Cookie headers, forwardedResponse.
                // IPv6 loopback: this sandbox intercepts IPv4 TCP.
                java.net.ServerSocket tmLocal = new java.net.ServerSocket(
                        0, 50, java.net.InetAddress.getByName("::1"));
                java.net.ServerSocket tmWs = new java.net.ServerSocket(
                        0, 50, java.net.InetAddress.getByName("::1"));
                String[] tmLocalRequest = {""};
                String[] tmInitSeen = {""};
                String[] tmPongSeen = {""};
                String[] tmResponseSeen = {""};
                String[] tmServerError = {""};
                Thread tmLocalThread = new Thread(() -> {
                    try (java.net.Socket c = tmLocal.accept()) {
                        c.setSoTimeout(10000);
                        InputStream cin = c.getInputStream();
                        String head = readHttpHeadTest(cin);
                        int tmLen = 0;
                        for (String line : head.split("\r\n")) {
                            if (line.toLowerCase().startsWith(
                                    "content-length:")) {
                                tmLen = Integer.parseInt(
                                        line.substring(15).trim());
                            }
                        }
                        byte[] tmBody = cin.readNBytes(tmLen);
                        tmLocalRequest[0] = head + new String(tmBody,
                                StandardCharsets.UTF_8);
                        String chunk = "5\r\nhello\r\n0\r\n\r\n";
                        c.getOutputStream().write((
                                "HTTP/1.1 200 OK\r\n"
                                + "Content-Type: text/plain\r\n"
                                + "Set-Cookie: a=1; Path=/\r\n"
                                + "Set-Cookie: b=2; Path=/\r\n"
                                + "Transfer-Encoding: chunked\r\n\r\n"
                                + chunk).getBytes(StandardCharsets.UTF_8));
                        c.getOutputStream().flush();
                    } catch (Exception e) {
                        tmServerError[0] = "local: " + e;
                    }
                });
                tmLocalThread.setDaemon(true);
                tmLocalThread.start();
                Thread tmWsThread = new Thread(() -> {
                    try (java.net.Socket c = tmWs.accept()) {
                        c.setSoTimeout(10000);
                        InputStream cin = new BufferedInputStream(
                                c.getInputStream());
                        OutputStream cout = c.getOutputStream();
                        String head = readHttpHeadTest(cin);
                        String tmKey = "";
                        for (String line : head.split("\r\n")) {
                            if (line.toLowerCase().startsWith(
                                    "sec-websocket-key:")) {
                                tmKey = line.substring(18).trim();
                            }
                        }
                        cout.write(("HTTP/1.1 101 Switching Protocols\r\n"
                                + "Upgrade: websocket\r\n"
                                + "Connection: Upgrade\r\n"
                                + "Sec-WebSocket-Accept: "
                                + TunnelmoleTunnel.acceptKey(tmKey)
                                + "\r\n\r\n").getBytes(
                                        StandardCharsets.UTF_8));
                        cout.flush();
                        TunnelmoleTunnel.Frame tmInitFrame =
                                TunnelmoleTunnel.decodeFrame(cin);
                        tmInitSeen[0] = new String(tmInitFrame.payload,
                                StandardCharsets.UTF_8);
                        cout.write(serverFrame(true, 1,
                                ("{\"type\":\"hostnameAssigned\","
                                + "\"hostname\":\"test123.tunnelmole.net\"}")
                                .getBytes(StandardCharsets.UTF_8)));
                        cout.write(serverFrame(true, 9,
                                "hi".getBytes(StandardCharsets.UTF_8)));
                        cout.flush();
                        TunnelmoleTunnel.Frame tmPong =
                                TunnelmoleTunnel.decodeFrame(cin);
                        tmPongSeen[0] = tmPong.opcode + ":"
                                + new String(tmPong.payload,
                                        StandardCharsets.UTF_8);
                        String tmFwd = "{\"type\":\"forwardedRequest\","
                                + "\"requestId\":\"req-9\","
                                + "\"url\":\"https://test123.tunnelmole.net"
                                + "/submit?x=1\",\"method\":\"POST\","
                                + "\"headers\":{\"host\":"
                                + "\"test123.tunnelmole.net\","
                                + "\"content-type\":"
                                + "\"application/x-www-form-urlencoded\"},"
                                + "\"body\":\""
                                + Base64.getEncoder().encodeToString(
                                        "a=1".getBytes(
                                                StandardCharsets.UTF_8))
                                + "\"}";
                        byte[] tmFwdBytes = tmFwd.getBytes(
                                StandardCharsets.UTF_8);
                        int tmHalf = tmFwdBytes.length / 2;
                        cout.write(serverFrame(false, 1,
                                Arrays.copyOfRange(tmFwdBytes, 0, tmHalf)));
                        cout.write(serverFrame(true, 0,
                                Arrays.copyOfRange(tmFwdBytes, tmHalf,
                                        tmFwdBytes.length)));
                        cout.flush();
                        TunnelmoleTunnel.Frame tmRespFrame =
                                TunnelmoleTunnel.decodeFrame(cin);
                        tmResponseSeen[0] = new String(tmRespFrame.payload,
                                StandardCharsets.UTF_8);
                        // Wait for the client close frame / EOF.
                        try {
                            TunnelmoleTunnel.decodeFrame(cin);
                        } catch (Exception ignored) { }
                    } catch (Exception e) {
                        tmServerError[0] = "ws: " + e;
                    }
                });
                tmWsThread.setDaemon(true);
                tmWsThread.start();
                String[] tmClosed = {""};
                TunnelmoleTunnel tmMole = new TunnelmoleTunnel(
                        "::1", tmWs.getLocalPort(), false,
                        "::1", tmLocal.getLocalPort(),
                        reason -> tmClosed[0] = reason);
                tmMole.connect(10000);
                tmWsThread.join(10000);
                tmLocalThread.join(10000);
                Map<String, Object> tmRespMap = tmResponseSeen[0].isEmpty()
                        ? Map.of()
                        : TunnelmoleTunnel.parseJsonObject(tmResponseSeen[0]);
                Object tmCookies = tmRespMap.get("headers") instanceof Map
                        ? ((Map<?, ?>) tmRespMap.get("headers"))
                                .get("Set-Cookie") : null;
                check("tunnelmole e2e fake server handshake+forward",
                        "https://test123.tunnelmole.net".equals(tmMole.url())
                                && tmInitSeen[0].contains(
                                        "\"type\":\"initialise\"")
                                && "10:hi".equals(tmPongSeen[0])
                                && tmLocalRequest[0].startsWith(
                                        "POST /submit?x=1 HTTP/1.1")
                                && tmLocalRequest[0].contains(
                                        "X-Forwarded-Host: "
                                        + "test123.tunnelmole.net")
                                && tmLocalRequest[0].endsWith("a=1")
                                && "forwardedResponse".equals(
                                        tmRespMap.get("type"))
                                && "req-9".equals(tmRespMap.get("requestId"))
                                && ((Number) tmRespMap.get("statusCode"))
                                        .intValue() == 200
                                && "hello".equals(new String(
                                        Base64.getDecoder().decode(
                                                (String) tmRespMap.get("body")),
                                        StandardCharsets.UTF_8))
                                && tmCookies instanceof List
                                && ((List<?>) tmCookies).size() == 2,
                        tmServerError[0] + " | " + tmLocalRequest[0]
                                + " | " + tmResponseSeen[0]);
                tmMole.close();
                Thread.sleep(300);
                check("tunnelmole user close no onClosed callback",
                        tmClosed[0].isEmpty(), tmClosed[0]);
                tmLocal.close();
                tmWs.close();
            }
            {
                // Wiring: ServerService attempts tunnelmole behind the
                // quota gate and closes it on stop; UI + diag mention it.
                Path tmBase = Path.of("app/src/main/java/com/phoneserver/app");
                String tmSvc = Files.readString(
                        tmBase.resolve("ServerService.java"));
                String tmMain = Files.readString(
                        tmBase.resolve("MainActivity.java"));
                String tmDiag = Files.readString(
                        tmBase.resolve("TunnelDiag.java"));
                check("tunnelmole wiring service+ui+diag",
                        tmSvc.contains("case \"tunnelmole\"")
                                && tmSvc.contains("tunnelmoleLedgerWaitMs(")
                                && tmSvc.contains("tunnelmoleLedger")
                                && tmSvc.contains("mole.close()")
                                && tmMain.contains("tunnelmole")
                                && tmDiag.contains("service.tunnelmole.com"),
                        "");
            }
            check("ssh error friendly dns/hostkey/timeout",
                    TunnelCore.friendlySshError("java.net.UnknownHostException: x")
                            .contains("DNS")
                            && TunnelCore.friendlySshError("reject HostKey: serveo.net")
                            .contains("身份校验")
                            && TunnelCore.friendlySshError("timeout: socket is not established")
                            .contains("超时")
                            && TunnelCore.friendlySshError("weird raw thing")
                            .contains("weird raw thing"),
                    "");
            String summary = TunnelCore.failureSummary(java.util.List.of(
                    "Pinggy 通道：连接超时", "bore 通道：域名解析失败"));
            check("failure summary lists each provider",
                    summary.contains("Pinggy") && summary.contains("bore")
                            && summary.contains("本地/局域网访问不受影响")
                            && TunnelCore.attemptProgress(1, 6, providers.get(1))
                                    .contains("第 2/6 个通道"),
                    summary);
            check("cloudflare command ipv4 http2",
                    TunnelCore.buildCommand("/x/libcloudflared.so", 8080)
                            .contains("4")
                            && TunnelCore.buildCommand("/x/libcloudflared.so", 8080)
                            .contains("--edge-ip-version"),
                    TunnelCore.buildCommand("/x/libcloudflared.so", 8080).toString());

            SelfCheckCore.Probe ok = SelfCheckCore.parseResponse(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                            + "Content-Length: 5\r\n\r\nhello")
                            .getBytes(StandardCharsets.UTF_8));
            check("selfcheck probe parses status/type/bytes",
                    ok.connected && ok.status == 200 && ok.bodyBytes == 5
                            && ok.contentType.contains("text/html"),
                    ok.status + "/" + ok.bodyBytes);
            String report = SelfCheckCore.diagnose(true, ok, true, true, "");
            check("selfcheck ok report chinese",
                    report.contains("服务器正在运行")
                            && report.contains("状态码 200")
                            && report.contains("5 字节")
                            && report.contains("PHP 已就绪"),
                    report);
            check("selfcheck not running report",
                    SelfCheckCore.diagnose(false, null, true, true, "")
                            .contains("没有在运行"), "");
            SelfCheckCore.Probe empty = SelfCheckCore.parseResponse(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n"
                            + "Content-Length: 0\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
            String emptyReport = SelfCheckCore.diagnose(true, empty, true, true,
                    "PHP Warning: mysqli_connect failed");
            check("selfcheck empty php report with error",
                    emptyReport.contains("空内容")
                            && emptyReport.contains("mysqli_connect"),
                    emptyReport);
            SelfCheckCore.Probe redir = SelfCheckCore.parseResponse(
                    ("HTTP/1.1 302 Found\r\nLocation: /install/\r\n"
                            + "Content-Length: 0\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
            check("selfcheck redirect report",
                    SelfCheckCore.diagnose(true, redir, true, true, "")
                            .contains("/install/"), "");
            java.util.List<String> refs = SelfCheckCore.extractLocalRefs(
                    "<link href=\"index/static/css/style.css\">"
                            + "<script src=\"/index/static/js/app.js\"></script>"
                            + "<img src=\"index/static/picture/logo.png\">"
                            + "<a href=\"/index/index\">开始体验</a>"
                            + "<a href=\"https://example.com/x.css\">外链</a>"
                            + "<a href=\"#top\">锚点</a>", "/");
            check("selfcheck extracts local refs resolved",
                    refs.contains("/index/static/css/style.css")
                            && refs.contains("/index/static/js/app.js")
                            && refs.contains("/index/static/picture/logo.png")
                            && refs.contains("/index/index")
                            && refs.size() == 4,
                    refs.toString());
            String assetReport = SelfCheckCore.assetReport(java.util.List.of(
                    new String[]{"/index/static/css/style.css", "200", "100"},
                    new String[]{"/index/index", "404", "0"}));
            check("selfcheck asset report flags failures",
                    assetReport.contains("正常 1 个")
                            && assetReport.contains("/index/index")
                            && assetReport.contains("404"),
                    assetReport);
            check("empty diagnostic only for browser GET",
                    SelfCheckCore.shouldShowEmptyPhpDiagnostic(
                            "GET", "text/html", 200, 0, false)
                            && !SelfCheckCore.shouldShowEmptyPhpDiagnostic(
                                    "POST", "text/html", 200, 0, false)
                            && !SelfCheckCore.shouldShowEmptyPhpDiagnostic(
                                    "GET", "application/json", 200, 0, false)
                            && !SelfCheckCore.shouldShowEmptyPhpDiagnostic(
                                    "GET", "text/html", 200, 0, true)
                            && !SelfCheckCore.shouldShowEmptyPhpDiagnostic(
                                    "GET", "text/html", 200, 5, false),
                    "");
        }


        // ---- v1.6: PHP optimization (pool/gzip/keep-alive/rewrite/cron) ----
        {
            // Rewrite templates + .htaccess subset
            java.util.Set<String> existingFiles = new java.util.HashSet<>(
                    java.util.List.of("/index.php", "/style.css", "/index/login.php"));
            com.phoneserver.app.core.RewriteCore.FileProbe probe =
                    new com.phoneserver.app.core.RewriteCore.FileProbe() {
                        public boolean isFile(String p) { return existingFiles.contains(p); }
                        public boolean isDir(String p) { return p.equals("/") || p.equals("/index"); }
                        public long fileSize(String p) { return isFile(p) ? 10 : 0; }
                    };
            var wp = com.phoneserver.app.core.RewriteCore.apply(
                    com.phoneserver.app.core.RewriteCore.parse(
                            com.phoneserver.app.core.RewriteCore.templateRules("wordpress")),
                    "/hello-world/", "", "GET", "example.com", probe);
            check("rewrite wordpress fallback", wp.path.equals("/index.php"), wp.path);
            var wpFile = com.phoneserver.app.core.RewriteCore.apply(
                    com.phoneserver.app.core.RewriteCore.parse(
                            com.phoneserver.app.core.RewriteCore.templateRules("wordpress")),
                    "/style.css", "", "GET", "example.com", probe);
            check("rewrite wordpress keeps real file", wpFile.path.equals("/style.css"), wpFile.path);
            var tp = com.phoneserver.app.core.RewriteCore.apply(
                    com.phoneserver.app.core.RewriteCore.parse(
                            com.phoneserver.app.core.RewriteCore.templateRules("thinkphp")),
                    "/user/list", "page=2", "GET", "example.com", probe);
            check("rewrite thinkphp pathinfo+qsa",
                    tp.path.equals("/index.php/user/list") && tp.query.equals("page=2"),
                    tp.path + "?" + tp.query);
            var uriPhp = com.phoneserver.app.core.RewriteCore.apply(
                    com.phoneserver.app.core.RewriteCore.parse(
                            com.phoneserver.app.core.RewriteCore.templateRules("uri-php")),
                    "/index/login", "", "GET", "example.com", probe);
            check("rewrite uri-php extensionless",
                    uriPhp.path.equals("/index/login.php"), uriPhp.path);
            var custom = com.phoneserver.app.core.RewriteCore.apply(
                    com.phoneserver.app.core.RewriteCore.parse(
                            "RewriteEngine On\n"
                            + "RewriteRule ^old/(.*)$ /new/$1 [R=301,L]\n"
                            + "RewriteRule ^secret - [F]\n"
                            + "php_value memory_limit 512M\n"),
                    "/old/page", "a=1", "GET", "example.com", probe);
            check("rewrite custom redirect",
                    custom.redirectStatus == 301
                            && custom.redirectUrl.equals("/new/page?a=1"),
                    String.valueOf(custom.redirectUrl));
            var forb = com.phoneserver.app.core.RewriteCore.apply(
                    com.phoneserver.app.core.RewriteCore.parse(
                            "RewriteRule ^secret - [F]\n"),
                    "/secret", "", "GET", "example.com", probe);
            check("rewrite forbidden flag", forb.forbidden, "");
            var htNotes = com.phoneserver.app.core.RewriteCore.parse(
                    "php_value memory_limit 512M\nDirectoryIndex home.php\n");
            check("htaccess php_value noted + directoryindex",
                    htNotes.notes.size() == 1
                            && htNotes.directoryIndex.equals("home.php"),
                    htNotes.notes.toString());

            // Cron logic
            check("cron due logic",
                    com.phoneserver.app.core.CronCore.isDue(0, 60, 1000)
                            && !com.phoneserver.app.core.CronCore.isDue(1000, 60, 2000)
                            && com.phoneserver.app.core.CronCore.isDue(1000, 60, 1000 + 3600000)
                            && !com.phoneserver.app.core.CronCore.isDue(0, 0, 1000), "");
            check("cron script validation",
                    com.phoneserver.app.core.CronCore.validateScript("cron.php") == null
                            && com.phoneserver.app.core.CronCore.validateScript("../x.php") != null
                            && com.phoneserver.app.core.CronCore.validateScript("x.txt") != null, "");

            // SiteConfig PHP fields roundtrip + clamping
            Path cfgDir = Files.createTempDirectory("site-cfg");
            SiteConfig scfg16 = new SiteConfig();
            scfg16.phpMemoryMb = 512; scfg16.phpUploadMb = 64; scfg16.phpTimeoutSec = 120;
            scfg16.phpTimezone = "UTC"; scfg16.phpOpcache = false; scfg16.phpPool = false;
            scfg16.legacyCompat = true; scfg16.rewriteTemplate = "laravel";
            scfg16.customRewrites = "RewriteRule ^a$ /b [L]";
            scfg16.cronScript = "cron.php"; scfg16.cronIntervalMin = 60;
            scfg16.save(cfgDir.toFile());
            SiteConfig sc2 = SiteConfig.load(cfgDir.toFile());
            check("site php config roundtrip",
                    sc2.phpMemoryMb == 512 && sc2.phpUploadMb == 64
                            && sc2.phpTimeoutSec == 120 && sc2.phpTimezone.equals("UTC")
                            && !sc2.phpOpcache && !sc2.phpPool && sc2.legacyCompat
                            && sc2.rewriteTemplate.equals("laravel")
                            && sc2.cronScript.equals("cron.php")
                            && sc2.cronIntervalMin == 60, "");

            // php.ini from options
            Path iniDir = Files.createTempDirectory("php-ini");
            com.phoneserver.app.core.PhpCgiCore.Options opt =
                    new com.phoneserver.app.core.PhpCgiCore.Options();
            opt.memoryMb = 512; opt.uploadMb = 64; opt.timeoutSec = 120;
            opt.timezone = "UTC"; opt.opcache = true;
            File iniFile = iniDir.resolve("php.ini").toFile();
            com.phoneserver.app.core.PhpCgiCore.writePhpIni(iniFile,
                    iniDir.toFile(), iniDir.toFile(), opt);
            String ini = Files.readString(iniFile.toPath());
            check("php.ini visual settings applied",
                    ini.contains("memory_limit = 512M")
                            && ini.contains("upload_max_filesize = 64M")
                            && ini.contains("post_max_size = 128M")
                            && ini.contains("max_execution_time = 120")
                            && ini.contains("date.timezone = UTC")
                            && ini.contains("opcache.file_cache")
                            && ini.contains("realpath_cache_size")
                            && ini.contains("disable_functions = exec"), ini);
            opt.legacyCompat = true;
            com.phoneserver.app.core.PhpCgiCore.writePhpIni(iniFile,
                    iniDir.toFile(), iniDir.toFile(), opt);
            String ini2 = Files.readString(iniFile.toPath());
            check("php.ini opcache lockfile in private dir",
                    ini.contains("opcache.lockfile_path = "), ini);
            opt.poolToken = "testtoken123";
            com.phoneserver.app.core.PhpCgiCore.writePhpIni(iniFile,
                    iniDir.toFile(), iniDir.toFile(), opt);
            String ini3 = Files.readString(iniFile.toPath());
            String guard = Files.readString(
                    iniDir.resolve("php/guard.php"));
            check("php pool token guard generated",
                    ini3.contains("auto_prepend_file = ")
                            && guard.contains("hash_equals('testtoken123'")
                            && guard.contains("PHONE_SERVER_TOKEN"), guard);
            check("php.ini legacy compat relaxes disable_functions",
                    ini2.contains("disable_functions = pcntl_exec,pcntl_fork,dl")
                            && !ini2.contains("disable_functions = exec"), ini2);

            // Error log search/clear
            Path logData = Files.createTempDirectory("php-log");
            Files.createDirectories(logData.resolve("php"));
            Files.writeString(logData.resolve("php/php-error.log"),
                    "PHP Warning: a\nPHP Fatal error: boom\nPHP Notice: b\n");
            check("php error log search",
                    com.phoneserver.app.core.PhpCgiCore
                            .searchErrorLog(logData.toFile(), "fatal", 10).size() == 1, "");
            check("php error log clear",
                    com.phoneserver.app.core.PhpCgiCore.clearErrorLog(logData.toFile())
                            && com.phoneserver.app.core.PhpCgiCore
                                    .errorLogSize(logData.toFile()) == 0, "");

            // Site diagnosis
            Path diagRoot = Files.createTempDirectory("diag-site");
            Files.writeString(diagRoot.resolve("index.php"), "<?php");
            Files.writeString(diagRoot.resolve("composer.json"), "{}");
            Files.createDirectories(diagRoot.resolve("install"));
            Files.writeString(diagRoot.resolve("install/index.php"), "<?php");
            Files.writeString(diagRoot.resolve("config.php"),
                    "<?php $db='mysql:host=localhost';");
            var diag = com.phoneserver.app.core.SiteDiagCore.diagnose(diagRoot.toFile());
            check("site diag install+composer+mysql",
                    diag.installPath.equals("/install/index.php")
                            && diag.composerMissingVendor && diag.needsMysql,
                    diag.summary());

            // v2.5.2: 自动发卡商城-style package -- config holds only
            // db_host/db_name (no "mysql" word), requirement lives in
            // the install wizard. Must still auto-create the database.
            Path fakaRoot = Files.createTempDirectory("diag-faka");
            Files.writeString(fakaRoot.resolve("index.php"), "<?php");
            Files.createDirectories(fakaRoot.resolve("config"));
            Files.writeString(fakaRoot.resolve("config/database.php"),
                    "<?php return ['db_host'=>'127.0.0.1','db_port'=>'3306',"
                    + "'db_name'=>'','db_user'=>'','db_pass'=>'',"
                    + "'db_prefix'=>'shop_'];");
            Files.createDirectories(fakaRoot.resolve("install"));
            Files.writeString(fakaRoot.resolve("install/index.php"),
                    "<?php $ok = extension_loaded('pdo_mysql');"
                    + " $pdo = new PDO(\"mysql:host=127.0.0.1\");");
            var fakaDiag = com.phoneserver.app.core.SiteDiagCore
                    .diagnose(fakaRoot.toFile());
            check("site diag wizard-only mysql detected",
                    fakaDiag.needsMysql && !fakaDiag.hasSqlite,
                    fakaDiag.summary());

            // Pre-configured SQLite package: config says sqlite, DB
            // layer keeps a MySQL fallback -- must NOT auto-create.
            Path readyRoot = Files.createTempDirectory("diag-ready");
            Files.writeString(readyRoot.resolve("index.php"), "<?php");
            Files.createDirectories(readyRoot.resolve("config"));
            Files.writeString(readyRoot.resolve("config/database.php"),
                    "<?php return ['db_driver'=>'sqlite',"
                    + "'db_path'=>'data/faka.sqlite3','db_prefix'=>'shop_'];");
            Files.createDirectories(readyRoot.resolve("includes"));
            Files.writeString(readyRoot.resolve("includes/database.php"),
                    "<?php $dsn = \"mysql:host=x\"; $s = 'sqlite:';");
            var readyDiag = com.phoneserver.app.core.SiteDiagCore
                    .diagnose(readyRoot.toFile());
            check("site diag sqlite package not mysql",
                    readyDiag.hasSqlite && !readyDiag.needsMysql,
                    readyDiag.summary());

            // Adaptive pool size
            check("adaptive pool size",
                    com.phoneserver.app.core.PhpFastCgi.adaptivePoolSize(64, 4) == 2
                            && com.phoneserver.app.core.PhpFastCgi.adaptivePoolSize(512, 8) == 6
                            && com.phoneserver.app.core.PhpFastCgi.adaptivePoolSize(256, 4) == 4, "");

            // gzip + keep-alive + slow log over the stream path
            Path webRoot = Files.createTempDirectory("gzip-site");
            StringBuilder bigCss = new StringBuilder();
            for (int i = 0; i < 200; i++) bigCss.append("body{color:#123456;margin:0}\n");
            Files.writeString(webRoot.resolve("style.css"), bigCss.toString());
            Files.writeString(webRoot.resolve("index.html"), "<h1>hi</h1>");
            HttpServerCore.Config gcfg = new HttpServerCore.Config();
            gcfg.rootDir = webRoot.toFile();
            gcfg.siteName = "gzip测试";
            java.util.List<String> glogs = new java.util.ArrayList<>();
            HttpServerCore gserver = new HttpServerCore(gcfg, glogs::add);
            // raw bytes so we can inspect gzip body
            String req = "GET /style.css HTTP/1.1\r\nHost: x\r\n"
                    + "Accept-Encoding: gzip\r\nConnection: close\r\n\r\n";
            ByteArrayOutputStream gout = new ByteArrayOutputStream();
            gserver.handleConnection(new ByteArrayInputStream(
                    req.getBytes(StandardCharsets.UTF_8)), gout, "127.0.0.1");
            byte[] graw = gout.toByteArray();
            String ghead = new String(graw, StandardCharsets.ISO_8859_1);
            check("static gzip encoding",
                    ghead.contains("Content-Encoding: gzip")
                            && graw.length < bigCss.length(), ghead.lines().findFirst().orElse(""));
            // keep-alive: two requests, one stream
            String two = "GET /index.html HTTP/1.1\r\nHost: x\r\n\r\n"
                    + "GET /index.html HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n";
            ByteArrayOutputStream kout = new ByteArrayOutputStream();
            gserver.handleConnection(new ByteArrayInputStream(
                    two.getBytes(StandardCharsets.UTF_8)), kout, "127.0.0.1");
            String ktext = kout.toString(StandardCharsets.UTF_8);
            check("http keep-alive two requests one connection",
                    ktext.split("HTTP/1.1 200").length == 3
                            && ktext.contains("Connection: keep-alive"), ktext);
            check("static cache headers",
                    ktext.contains("Cache-Control:"), ktext);

            // Rewrite integration through HTTP core (wordpress template)
            Path wpRoot = Files.createTempDirectory("wp-site");
            Files.writeString(wpRoot.resolve("index.php"), "<?php echo 'wp';");
            Path fakePhp = wpRoot.resolve("fake-php.sh");
            Files.writeString(fakePhp, "#!/bin/sh\n"
                    + "printf 'Content-Type: text/html\\r\\n\\r\\nscript=%s pathinfo=%s' "
                    + "\"$SCRIPT_NAME\" \"$PATH_INFO\"\n");
            fakePhp.toFile().setExecutable(true);
            HttpServerCore.Config wcfg = new HttpServerCore.Config();
            wcfg.rootDir = wpRoot.toFile();
            wcfg.siteName = "wp测试";
            wcfg.phpBinary = fakePhp.toFile();
            wcfg.phpDataDir = wpRoot.toFile();
            wcfg.phpFallback = true;
            wcfg.rewriteTemplate = "wordpress";
            HttpServerCore wserver = new HttpServerCore(wcfg, line -> { });
            Resp wr = get(wserver, "/hello-world/", null);
            check("http rewrite wordpress template",
                    wr.status == 200 && wr.body.contains("script=/index.php"),
                    wr.status + " " + wr.body);

            // FastCGI client protocol over piped streams (this sandbox
            // intercepts Java TCP loopback, so sockets cannot be used
            // here; on device the pool uses TCP loopback).
            {
                PipedInputStream clientIn = new PipedInputStream(65536);
                PipedOutputStream serverOut = new PipedOutputStream(clientIn);
                PipedInputStream serverIn = new PipedInputStream(65536);
                PipedOutputStream clientOut = new PipedOutputStream(serverIn);
                Thread fcgiThread = new Thread(() -> {
                    try {
                        DataInputStream in = new DataInputStream(serverIn);
                        OutputStream out = serverOut;
                        StringBuilder paramsText = new StringBuilder();
                        boolean done = false;
                        while (!done) {
                            byte[] h = in.readNBytes(8);
                            if (h.length < 8) break;
                            int type = h[1] & 0xff;
                            int len = ((h[4] & 0xff) << 8) | (h[5] & 0xff);
                            int pad = h[6] & 0xff;
                            byte[] content = in.readNBytes(len);
                            if (pad > 0) in.readNBytes(pad);
                            if (type == 4 && len > 0) {
                                paramsText.append(new String(content,
                                        StandardCharsets.ISO_8859_1));
                            }
                            if (type == 5 && len == 0) done = true;
                        }
                        String bodyText = "Content-Type: text/html\r\n\r\n"
                                + "fcgi-ok:" + (paramsText.toString()
                                        .contains("SCRIPT_FILENAME")
                                        ? "params" : "noparams");
                        byte[] payload = bodyText.getBytes(StandardCharsets.UTF_8);
                        int padding = (8 - (payload.length % 8)) % 8;
                        out.write(new byte[]{1, 6, 0, 1,
                                (byte) (payload.length >> 8),
                                (byte) payload.length, (byte) padding, 0});
                        out.write(payload);
                        out.write(new byte[padding]);
                        out.write(new byte[]{1, 3, 0, 1, 0, 8, 0, 0});
                        out.write(new byte[8]);
                        out.flush();
                    } catch (Exception e) {
                        System.out.println("FCGI FAKE SERVER ERROR: " + e);
                    }
                });
                fcgiThread.setDaemon(true);
                fcgiThread.start();
                java.util.Map<String, String> fenv = new LinkedHashMap<>();
                fenv.put("REQUEST_METHOD", "GET");
                fenv.put("SCRIPT_FILENAME", "/site/index.php");
                fenv.put("SCRIPT_NAME", "/index.php");
                var fres = com.phoneserver.app.core.PhpFastCgi.requestStreams(
                        clientIn, clientOut, fenv, new byte[0], 5000, null);
                check("fastcgi client protocol",
                        fres.status == 200
                                && new String(fres.body, StandardCharsets.UTF_8)
                                        .contains("fcgi-ok:params"),
                        fres.status + " " + new String(fres.body,
                                StandardCharsets.UTF_8));
            }

            // Host php-cgi FastCGI pool (only when PHP_CGI_BIN is set)
            String hostPhp = System.getenv("PHP_CGI_BIN");
            if (hostPhp != null && new File(hostPhp).isFile()) {
                Path poolRoot = Files.createTempDirectory("pool-site");
                Files.writeString(poolRoot.resolve("index.php"),
                        "<?php echo 'pool-ok-'.(40+2);");
                com.phoneserver.app.core.PhpFastCgi.Pool pool =
                        new com.phoneserver.app.core.PhpFastCgi.Pool(
                                new File(hostPhp), null, poolRoot.toFile(), 2,
                                line -> { });
                int started = pool.start();
                java.util.Map<String, String> penv = new LinkedHashMap<>();
                penv.put("REQUEST_METHOD", "GET");
                penv.put("SCRIPT_FILENAME",
                        poolRoot.resolve("index.php").toString());
                penv.put("SCRIPT_NAME", "/index.php");
                penv.put("QUERY_STRING", "");
                penv.put("CONTENT_TYPE", "");
                penv.put("CONTENT_LENGTH", "0");
                penv.put("REDIRECT_STATUS", "200");
                var pres = started > 0
                        ? pool.execute(penv, new byte[0], 10000) : null;
                var pres2 = started > 0
                        ? pool.execute(penv, new byte[0], 10000) : null;
                pool.close();
                check("fastcgi pool host php reuse",
                        pres != null && pres2 != null
                                && new String(pres.body, StandardCharsets.UTF_8)
                                        .contains("pool-ok-42")
                                && new String(pres2.body, StandardCharsets.UTF_8)
                                        .contains("pool-ok-42"),
                        started + " workers");
            } else {
                System.out.println("SKIP fastcgi pool host php (PHP_CGI_BIN unset)");
            }

            String phpRep = SelfCheckCore.phpReport(true, true, true, true,
                    120, "识别为 PHP 站点。");
            check("selfcheck php report",
                    phpRep.contains("常驻进程池") && phpRep.contains("OPcache")
                            && phpRep.contains("120ms"), phpRep);
        }


        // ---- v2.1: folded help classification + memory ----
        {
            java.util.Set<String> ids = new java.util.HashSet<>(
                    java.util.Arrays.asList(HelpCore.IDS));
            check("help ids unique + registered",
                    ids.size() == HelpCore.IDS.length
                            && HelpCore.IDS.length == 32
                            && ids.stream().allMatch(HelpCore::isRegistered),
                    ids.size() + " ids");
            boolean allCollapsed = true;
            java.util.Set<String> keys = new java.util.HashSet<>();
            for (String id : HelpCore.IDS) {
                if (HelpCore.defaultExpanded(id)) allCollapsed = false;
                keys.add(HelpCore.prefKey(id));
            }
            check("help default collapsed + pref keys unique",
                    allCollapsed && keys.size() == HelpCore.IDS.length, "");
            // Simulate the SharedPreferences round-trip UiKit uses:
            // expand one, "restart" (re-read), others stay folded.
            java.util.Map<String, Boolean> prefs = new java.util.HashMap<>();
            prefs.put(HelpCore.prefKey("server-public"), true);
            check("help expanded state remembered per id",
                    prefs.getOrDefault(HelpCore.prefKey("server-public"),
                            HelpCore.defaultExpanded("server-public"))
                            && !prefs.getOrDefault(
                                    HelpCore.prefKey("domain-custom"),
                                    HelpCore.defaultExpanded("domain-custom")),
                    "");
            check("help classification kinds",
                    HelpCore.shouldCollapse(HelpCore.Kind.HELP,
                            "这是一段超过四十二个字符的长说明文字，用户不想看的时候应该默认折叠起来，想看再点展开。")
                            && HelpCore.shouldCollapse(HelpCore.Kind.RISK,
                                    "风险详情同样是长文字，默认折叠，只留一行短提醒在外面给用户看，点说明才展开全部内容了。")
                            && !HelpCore.shouldCollapse(
                                    HelpCore.Kind.MUST_VISIBLE,
                                    "开启失败：这是一条很长的错误信息，必须一直显示在界面上不能折叠，否则用户看不到失败原因。")
                            && !HelpCore.isLongHelp("未开启"),
                    "");
            check("contrast help toggle neutral on card",
                    UiPalette.contrastRatio(UiPalette.LIGHT_MUTED,
                            UiPalette.LIGHT_CARD) >= 4.5
                            && UiPalette.contrastRatio(
                                    UiPalette.DARK_MUTED,
                                    UiPalette.DARK_CARD) >= 4.5,
                    "");

            // Source completeness: every registered section is wired
            // exactly once in the UI, and no long static hint is added
            // inline outside the folded system. Contextual empty-state
            // / progress hints are MUST_VISIBLE and allowed.
            String[] uiFiles = {"MainActivity.java", "DatabaseUi.java",
                    "DomainUi.java", "PhpUi.java", "ToolsUi.java",
                    "PayCenterUi.java", "MonitorCenterUi.java",
                    "AiWorkspaceUi.java", "CapabilityUi.java"};
            StringBuilder allUi = new StringBuilder();
            for (String f : uiFiles) {
                allUi.append(Files.readString(Path.of(
                        "app/src/main/java/com/phoneserver/app/" + f),
                        StandardCharsets.UTF_8)).append('\n');
            }
            String ui = allUi.toString();
            java.util.Map<String, Integer> wired = new java.util.HashMap<>();
            java.util.regex.Matcher hm = java.util.regex.Pattern.compile(
                    "UiKit\\.(?:help|riskHelp)\\([^,]+,\\s*\\w+,\\s*\"([^\"]+)\"")
                    .matcher(ui);
            while (hm.find()) wired.merge(hm.group(1), 1, Integer::sum);
            check("help sections wired exactly once in UI",
                    wired.keySet().equals(ids)
                            && wired.values().stream()
                                    .allMatch(n -> n == 1),
                    wired.toString());
            java.util.regex.Matcher im = java.util.regex.Pattern.compile(
                    "addView\\(UiKit\\.hint\\(").matcher(ui);
            StringBuilder offenders = new StringBuilder();
            while (im.find()) {
                int end = ui.indexOf("));", im.start());
                String chunk = ui.substring(im.start(),
                        end < 0 ? ui.length() : end);
                java.util.regex.Matcher sm = java.util.regex.Pattern
                        .compile("\"([^\"]*)\"").matcher(chunk);
                int len = 0;
                while (sm.find()) len += sm.group(1).length();
                boolean contextual = chunk.contains("正在")
                        || chunk.contains("还没有")
                        || chunk.contains("没有")
                        || chunk.contains("扫码");
                if (len > HelpCore.LONG_TEXT_CHARS && !contextual) {
                    offenders.append(chunk, 0,
                            Math.min(60, chunk.length())).append(" | ");
                }
            }
            check("no long static hint outside folded help",
                    offenders.length() == 0, offenders.toString());
            check("five nav labels intact in core",
                    java.util.Arrays.equals(EasyCore.NAV_LABELS,
                            new String[]{"工作台", "网站", "收款", "监控", "我的"}),
                    "");
        }


        // ---- v2.2: beginner easy mode ----
        {
            check("easy mode default on, choice remembered",
                    EasyCore.defaultEasyMode()
                            && EasyCore.parseEasyMode(null)
                            && !EasyCore.parseEasyMode(false)
                            && EasyCore.parseEasyMode(true), "");
            check("v4.1 five-tab nav for both old modes",
                    EasyCore.visibleTabs(true).length == 5
                            && EasyCore.visibleTabs(false).length == 5
                            && EasyCore.homeTab(true) == EasyCore.TAB_HOME
                            && EasyCore.homeTab(false) == EasyCore.TAB_HOME
                            && EasyCore.isTabVisible(true, EasyCore.TAB_PAY)
                            && EasyCore.isTabVisible(true,
                                    EasyCore.TAB_MONITOR)
                            && EasyCore.isTabVisible(true, EasyCore.TAB_MINE)
                            && !EasyCore.isTabVisible(true, 2), "");
            check("v4.1 old tabs migrate, every panel grouped once",
                    EasyCore.migrateTab(0) == EasyCore.TAB_HOME
                            && EasyCore.migrateTab(1) == EasyCore.TAB_MY_SITES
                            && EasyCore.migrateTab(2) == EasyCore.TAB_MY_SITES
                            && EasyCore.migrateTab(3) == EasyCore.TAB_MY_SITES
                            && EasyCore.migrateTab(4) == EasyCore.TAB_MONITOR
                            && EasyCore.migrateTab(5) == EasyCore.TAB_MONITOR
                            && EasyCore.migrateTab(6) == EasyCore.TAB_HOME
                            && EasyCore.migrateTab(9) == EasyCore.TAB_PAY
                            && EasyCore.migrateTab(8) == EasyCore.TAB_MINE
                            && EasyCore.migrateTab(99) == EasyCore.TAB_HOME
                            && java.util.Arrays.stream(EasyCore.NAV_TABS)
                                    .flatMap(t -> java.util.Arrays.stream(
                                            EasyCore.panelsForTab(t)))
                                    .sorted().toArray().length == 10
                            && java.util.Arrays.stream(EasyCore.NAV_TABS)
                                    .flatMap(t -> java.util.Arrays.stream(
                                            EasyCore.panelsForTab(t)))
                                    .distinct().count() == 10, "");
            check("wizard three steps",
                    EasyCore.wizardStep(false, false, "OFF")
                            == EasyCore.Step.CHOOSE_ZIP
                            && EasyCore.wizardStep(true, false, "OFF")
                            == EasyCore.Step.START_SITE
                            && EasyCore.wizardStep(true, true, "OFF")
                            == EasyCore.Step.RUNNING_LOCAL
                            && EasyCore.wizardStep(true, true, "CONNECTING")
                            == EasyCore.Step.PUBLIC_CONNECTING
                            && EasyCore.wizardStep(true, true, "ON")
                            == EasyCore.Step.RUNNING_PUBLIC
                            && EasyCore.wizardStep(true, true, "FAILED")
                            == EasyCore.Step.PUBLIC_FAILED
                            && EasyCore.stepNumber(EasyCore.Step.CHOOSE_ZIP) == 1
                            && EasyCore.stepNumber(EasyCore.Step.START_SITE) == 2
                            && EasyCore.stepNumber(
                                    EasyCore.Step.RUNNING_PUBLIC) == 3, "");
            check("status sentence plain + primary button",
                    EasyCore.statusSentence(EasyCore.Step.RUNNING_PUBLIC,
                            "我的站").contains("别人可以用")
                            && EasyCore.primaryButtonText(
                                    EasyCore.Step.CHOOSE_ZIP).contains("第 1 步")
                            && EasyCore.primaryButtonText(
                                    EasyCore.Step.START_SITE).contains("第 2 步")
                            && EasyCore.primaryButtonText(
                                    EasyCore.Step.RUNNING_LOCAL)
                                    .equals("让别人也能打开"), "");
            String banned = null;
            for (String copy : EasyCore.allEasyCopy()) {
                banned = EasyCore.bannedTermIn(copy);
                if (banned != null) break;
            }
            check("easy copy jargon-free", banned == null,
                    String.valueOf(banned));
            String mainSrc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/MainActivity.java"),
                    StandardCharsets.UTF_8);
            int eb0 = mainSrc.indexOf("EASY-UI-BEGIN");
            int eb1 = mainSrc.indexOf("EASY-UI-END");
            String easyBlock = eb0 >= 0 && eb1 > eb0
                    ? mainSrc.substring(eb0, eb1) : "";
            check("easy UI source block jargon-free",
                    !easyBlock.isEmpty()
                            && EasyCore.bannedTermIn(easyBlock) == null,
                    String.valueOf(EasyCore.bannedTermIn(easyBlock)));
            check("five tabs labelled in core",
                    java.util.Arrays.equals(EasyCore.NAV_LABELS,
                            new String[]{"工作台", "网站", "收款", "监控", "我的"}), "");
            check("auto php version defaults",
                    EasyCore.recommendPhpVersion(null, false, "PHP")
                            .equals("8.3")
                            && EasyCore.recommendPhpVersion(null, true, "PHP")
                            .equals("7.4")
                            && EasyCore.recommendPhpVersion("^7.4", false, "PHP")
                            .equals("7.4")
                            && EasyCore.recommendPhpVersion("^8.1", false, "PHP")
                            .equals("8.3")
                            && EasyCore.recommendPhpVersion(">=8.2", false, "PHP")
                            .equals("8.3")
                            && EasyCore.recommendPhpVersion("<8.0", false, "PHP")
                            .equals("7.4")
                            && EasyCore.recommendPhpVersion("^8.5", false, "PHP")
                            .equals("8.5")
                            && EasyCore.recommendPhpVersion(null, false, "Discuz!")
                            .equals("7.4"), "");
            check("removed-in-php8 detection",
                    EasyCore.usesRemovedInPhp8("<?php $a = each($b);")
                            && EasyCore.usesRemovedInPhp8(
                                    "get_magic_quotes_gpc()")
                            && !EasyCore.usesRemovedInPhp8(
                                    "<?php echo str_contains('a','b');"), "");
            check("auto rewrite + db name",
                    EasyCore.autoRewriteTemplate("WordPress")
                            .equals("wordpress")
                            && EasyCore.autoRewriteTemplate("Laravel")
                            .equals("laravel")
                            && EasyCore.autoRewriteTemplate("PHP").equals("auto")
                            && com.phoneserver.app.core.MariaDbCore
                                    .validateIdentifier(
                                            EasyCore.autoDbName(
                                                    "abc123def", "我的网站!"))
                                    == null
                            && EasyCore.autoDbName("abc123def", "Shop")
                                    .equals(EasyCore.autoDbName(
                                            "abc123def", "Shop")), "");
            check("onboarding 3 pages + faq coverage",
                    EasyCore.ONBOARDING.length == 3
                            && EasyCore.FAQS.length >= 7
                            && java.util.Arrays.stream(EasyCore.FAQS)
                                    .anyMatch(f -> f.question.contains("空白"))
                            && java.util.Arrays.stream(EasyCore.FAQS)
                                    .anyMatch(f -> f.question.contains("费电"))
                            && java.util.Arrays.stream(EasyCore.FAQS)
                                    .anyMatch(f -> f.question.contains("后台密码")),
                    "");
            check("error format problem + where to tap",
                    EasyCore.errorText("网址还没生成", "先点按钮。")
                            .equals("网址还没生成。先点按钮。"), "");
            // v2.5.1: easy upload entry must survive every wizard
            // state (real-device bug: it vanished once a site existed).
            boolean uploadEverywhere = true;
            for (EasyCore.Step s : EasyCore.Step.values()) {
                uploadEverywhere &= EasyCore.uploadEntryVisible(s);
            }
            check("easy upload entry visible in every step",
                    uploadEverywhere
                            && EasyCore.uploadButtonText(false)
                                    .equals("上传源码 zip")
                            && EasyCore.uploadButtonText(true)
                                    .equals("上传新源码 zip"), "");
            check("easy upload entry wired on home + my sites",
                    easyBlock.contains("easyUploadBtn")
                            && easyBlock.contains(
                                    "UiKit.secondaryBigButton")
                            && easyBlock.contains("easySitesUploadBtn")
                            && easyBlock.contains("\"上传源码 zip\"")
                            && easyBlock.contains("pickZip(null)")
                            && easyBlock.contains("pickZip(site.id)"),
                    "");
            check("zip picker has no MIME whitelist",
                    !mainSrc.contains("EXTRA_MIME_TYPES")
                            && !mainSrc.contains(
                                    "application/x-zip-compressed"),
                    "");
            check("upload flow state machine",
                    EasyCore.nextUploadPhase(EasyCore.UploadPhase.IDLE,
                            EasyCore.UploadEvent.PICK)
                            == EasyCore.UploadPhase.PICKING
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.PICKING,
                                    EasyCore.UploadEvent.SELECTED)
                            == EasyCore.UploadPhase.IMPORTING
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.PICKING,
                                    EasyCore.UploadEvent.PICK_CANCELLED)
                            == EasyCore.UploadPhase.IDLE
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.IMPORTING,
                                    EasyCore.UploadEvent.SUCCEEDED)
                            == EasyCore.UploadPhase.DONE
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.IMPORTING,
                                    EasyCore.UploadEvent.FAILED)
                            == EasyCore.UploadPhase.FAILED
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.IMPORTING,
                                    EasyCore.UploadEvent.CANCELLED)
                            == EasyCore.UploadPhase.CANCELLED
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.IMPORTING,
                                    EasyCore.UploadEvent.TIMED_OUT)
                            == EasyCore.UploadPhase.FAILED
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.FAILED,
                                    EasyCore.UploadEvent.PICK)
                            == EasyCore.UploadPhase.PICKING
                            && EasyCore.nextUploadPhase(
                                    EasyCore.UploadPhase.IMPORTING,
                                    EasyCore.UploadEvent.PICK)
                            == EasyCore.UploadPhase.IMPORTING,
                    "");
            check("zip content validation, not MIME",
                    EasyCore.isZipMagic(new byte[]{'P', 'K', 3, 4})
                            && EasyCore.isZipMagic(
                                    new byte[]{'P', 'K', 5, 6})
                            && !EasyCore.isZipMagic(
                                    new byte[]{'P', 'K', 1, 2})
                            && !EasyCore.isZipMagic(null)
                            && EasyCore.zipPickError("site.zip",
                                    new byte[]{'P', 'K', 3, 4}) == null
                            && EasyCore.zipPickError("说明.txt",
                                    new byte[]{1, 2, 3, 4})
                                    .contains("不是 zip"),
                    "");
        }


        // ---- v2.5.3: site admin entry + easy database viewer ----
        {
            // 发卡商城 structure: login page must beat directory index.
            Path faka = Files.createTempDirectory("faka-site");
            Files.createDirectories(faka.resolve("admin"));
            Files.writeString(faka.resolve("index.php"), "<?php");
            Files.writeString(faka.resolve("admin/index.php"), "<?php");
            Files.writeString(faka.resolve("admin/login.php"), "<?php");
            check("admin detect faka -> admin/login.php",
                    "admin/login.php".equals(
                            AdminCore.detectAdminPath(faka.toFile())), "");
            Path wp = Files.createTempDirectory("wp-site");
            Files.createDirectories(wp.resolve("wp-admin"));
            Files.writeString(wp.resolve("wp-admin/index.php"), "<?php");
            Path single = Files.createTempDirectory("single-site");
            Files.writeString(single.resolve("admin.php"), "<?php");
            Path backend = Files.createTempDirectory("backend-site");
            Files.createDirectories(backend.resolve("backend"));
            Files.writeString(backend.resolve("backend/login.php"), "<?php");
            Path manage = Files.createTempDirectory("manage-site");
            Files.createDirectories(manage.resolve("manage"));
            Files.writeString(manage.resolve("manage/index.php"), "<?php");
            Path custom = Files.createTempDirectory("custom-site");
            Files.createDirectories(custom.resolve("myadmin"));
            Files.writeString(custom.resolve("myadmin/login.php"), "<?php");
            Path plain = Files.createTempDirectory("plain-site");
            Files.writeString(plain.resolve("index.html"), "<html>");
            check("admin detect wp/single/backend/manage/custom/none",
                    "wp-admin/".equals(AdminCore.detectAdminPath(wp.toFile()))
                            && "admin.php".equals(
                                    AdminCore.detectAdminPath(single.toFile()))
                            && "backend/login.php".equals(
                                    AdminCore.detectAdminPath(backend.toFile()))
                            && "manage/".equals(
                                    AdminCore.detectAdminPath(manage.toFile()))
                            && "myadmin/login.php".equals(
                                    AdminCore.detectAdminPath(custom.toFile()))
                            && AdminCore.detectAdminPath(plain.toFile()) == null
                            && AdminCore.detectAdminPath(null) == null,
                    "");
            check("admin path normalize + reject unsafe",
                    "admin/login.php".equals(
                            AdminCore.normalizeAdminPath("/admin/login.php"))
                            && "admin/login.php".equals(
                                    AdminCore.normalizeAdminPath(
                                            "http://127.0.0.1:8080/admin/login.php"))
                            && "admin".equals(
                                    AdminCore.normalizeAdminPath(" admin "))
                            && AdminCore.normalizeAdminPath("../etc/passwd") == null
                            && AdminCore.normalizeAdminPath(
                                    "javascript:alert(1)") == null
                            && AdminCore.normalizeAdminPath("") == null
                            && AdminCore.normalizeAdminPath("a b.php") == null,
                    "");
            check("admin url join",
                    AdminCore.adminUrl("http://127.0.0.1:8080/",
                                    "admin/login.php")
                            .equals("http://127.0.0.1:8080/admin/login.php")
                            && AdminCore.adminUrl("http://127.0.0.1:8080",
                                    "/wp-admin/")
                            .equals("http://127.0.0.1:8080/wp-admin/"),
                    "");
            check("friendly table labels",
                    AdminCore.friendlyTableLabel("shop_users")
                            .equals("用户（shop_users）")
                            && AdminCore.friendlyTableLabel("shop_orders")
                            .equals("订单（shop_orders）")
                            && AdminCore.friendlyTableLabel("shop_products")
                            .equals("商品（shop_products）")
                            && AdminCore.friendlyTableLabel("shop_cards")
                            .equals("卡密（shop_cards）")
                            && AdminCore.friendlyTableLabel("weird_table")
                            .equals("weird_table"),
                    "");
            String summary = AdminCore.dbSummarySentence(
                    "faka.sqlite3", 356352, 37);
            check("db summary plain, names file + tables",
                    summary.contains("faka.sqlite3")
                            && summary.contains("37 张表")
                            && EasyCore.bannedTermIn(summary) == null
                            && AdminCore.namedDbSummarySentence("faka", 12)
                                    .contains("「faka」"),
                    summary);
            // Seed in files/data vs live copy in the app data dir:
            // the live one (users/orders) must be the one shown.
            Path siteDir = Files.createTempDirectory("db-site");
            Path filesDir = Files.createDirectories(siteDir.resolve("files"));
            Path dataDir = Files.createDirectories(siteDir.resolve("data"));
            byte[] sqliteHead = new byte[64];
            byte[] magic = "SQLite format 3\0"
                    .getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(magic, 0, sqliteHead, 0, magic.length);
            Files.createDirectories(filesDir.resolve("data"));
            Files.write(filesDir.resolve("data/faka.sqlite3"), sqliteHead);
            Files.write(dataDir.resolve("faka.sqlite3"), sqliteHead);
            Files.write(dataDir.resolve("faka.sqlite3-wal"), sqliteHead);
            java.util.List<DbCore.DbFile> liveDbs = DbCore.preferLiveDatabases(
                    DbCore.discover(siteDir.toFile(), filesDir.toFile(),
                            dataDir.toFile()));
            check("data-dir database found, seed duplicate dropped",
                    liveDbs.size() == 1 && liveDbs.get(0).inDataDir
                            && liveDbs.get(0).name.equals("faka.sqlite3"),
                    String.valueOf(liveDbs.size()));
            check("db size includes wal",
                    DbCore.sizeWithWal(dataDir.resolve("faka.sqlite3")
                            .toFile()) == 128,
                    String.valueOf(DbCore.sizeWithWal(
                            dataDir.resolve("faka.sqlite3").toFile())));
            String mainSrc2 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/MainActivity.java"),
                    StandardCharsets.UTF_8);
            int eb0 = mainSrc2.indexOf("EASY-UI-BEGIN");
            int eb1 = mainSrc2.indexOf("EASY-UI-END");
            String easyBlock2 = mainSrc2.substring(eb0, eb1);
            long adminButtons = mainSrc2.lines()
                    .filter(l -> l.contains("\"进入网站后台\"")).count();
            check("admin + database entries wired in sites page",
                    easyBlock2.contains("openSiteAdmin(site)")
                            && easyBlock2.contains("showEasyDatabase(site)")
                            && easyBlock2.contains("\"看数据库\"")
                            && adminButtons >= 2,
                    String.valueOf(adminButtons));
        }

        // ---- v2.5.5: admin auto-login + colorful icon ----
        {
            check("auto-fill only on loopback",
                    AdminLoginCore.isLocalSiteUrl(
                            "http://127.0.0.1:8080/admin/login.php")
                            && AdminLoginCore.isLocalSiteUrl(
                                    "http://localhost:8080/admin/")
                            && !AdminLoginCore.isLocalSiteUrl(
                                    "https://example.com/admin/login.php")
                            && !AdminLoginCore.isLocalSiteUrl(
                                    "http://127.0.0.1.evil.com/admin/")
                            && !AdminLoginCore.isLocalSiteUrl(
                                    "javascript:alert(1)")
                            && !AdminLoginCore.isLocalSiteUrl(null),
                    "");
            check("auto-fill decision: switch/creds/once",
                    AdminLoginCore.shouldAutoFill(
                            "http://127.0.0.1:8080/admin/login.php",
                            true, true, true, false)
                            && !AdminLoginCore.shouldAutoFill(
                                    "http://127.0.0.1:8080/admin/login.php",
                                    false, true, true, false)
                            && !AdminLoginCore.shouldAutoFill(
                                    "http://127.0.0.1:8080/admin/login.php",
                                    true, true, false, false)
                            && !AdminLoginCore.shouldAutoFill(
                                    "http://127.0.0.1:8080/admin/login.php",
                                    true, true, true, true)
                            && !AdminLoginCore.shouldAutoFill(
                                    "https://example.com/admin/",
                                    true, true, true, false),
                    "");
            // 发卡商城 form shape: username + password + hidden CSRF.
            String script = AdminLoginCore.buildAutoFillScript(
                    "admin", "s3cret'pw");
            check("auto-fill script targets faka fields, escapes",
                    script.contains("'username'")
                            && script.contains("'password'")
                            && script.contains("input[type=\"password\"]")
                            && script.contains("s3cret\\'pw")
                            && !script.contains("s3cret'pw")
                            && script.contains("__psAutoLoginDone")
                            && script.contains("return 'captcha'")
                            && script.contains("return 'submitted'")
                            && script.contains("return 'no-password'"),
                    script.substring(0, Math.min(120, script.length())));
            check("captcha field detection",
                    AdminLoginCore.isCaptchaFieldName("captcha")
                            && AdminLoginCore.isCaptchaFieldName("verify_code")
                            && AdminLoginCore.isCaptchaFieldName("验证码")
                            && !AdminLoginCore.isCaptchaFieldName("username")
                            && !AdminLoginCore.isCaptchaFieldName("password")
                            && !AdminLoginCore.isCaptchaFieldName(null),
                    "");
            check("auto-fill result copy plain + jargon-free",
                    AdminLoginCore.resultMessage("captcha")
                                    .contains("验证码")
                            && AdminLoginCore.resultMessage("submitted")
                                    .contains("自动")
                            && AdminLoginCore.resultMessage("no-password")
                                    == null
                            && EasyCore.bannedTermIn(
                                    AdminLoginCore.resultMessage("error"))
                                    == null
                            && EasyCore.bannedTermIn(
                                    AdminLoginCore.STILL_ON_LOGIN_MESSAGE)
                                    == null,
                    "");
            String mainSrc3 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/MainActivity.java"),
                    StandardCharsets.UTF_8);
            int eb2 = mainSrc3.indexOf("EASY-UI-BEGIN");
            int eb3 = mainSrc3.indexOf("EASY-UI-END");
            String easyBlock3 = mainSrc3.substring(eb2, eb3);
            long settingsButtons = mainSrc3.lines()
                    .filter(l -> l.contains("\"后台设置\"")).count();
            check("admin settings entries wired in sites page",
                    easyBlock3.contains(
                                    "showAdminSettings(site, null)")
                            && easyBlock3.contains("adminSetupSeen_")
                            && easyBlock3.contains("直接手动登录")
                            && settingsButtons >= 2
                            && EasyCore.bannedTermIn(easyBlock3) == null,
                    String.valueOf(settingsButtons));
            String webSrc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/AdminWebActivity.java"),
                    StandardCharsets.UTF_8);
            check("admin webview loopback-bound, external to browser",
                    webSrc.contains("isLocalSiteUrl")
                            && webSrc.contains("shouldAutoFill")
                            && webSrc.contains("ACTION_VIEW")
                            && webSrc.contains("浏览器打开")
                            && webSrc.contains("setAllowFileAccess(false)"),
                    "");
            String secureSrc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/SecureStore.java"),
                    StandardCharsets.UTF_8);
            check("admin creds encrypted keys + log redaction",
                    secureSrc.contains("adminUserKey")
                            && secureSrc.contains("adminPassKey")
                            && secureSrc.contains("redactAll"),
                    "");
        }


        // ---- v2.5.8: V免签收款监听解析 + 签名 ----
        {
            String wx = PayWatchCore.PKG_WECHAT;
            String ali = PayWatchCore.PKG_ALIPAY;
            check("paywatch wechat collection formats",
                    PayWatchCore.parse(wx, "微信支付", "微信支付收款0.01元").amountCents == 1
                            && PayWatchCore.parse(wx, "微信收款助手",
                                    "二维码收款到账10.05元").amountCents == 1005
                            && PayWatchCore.parse(wx, "收款到账通知",
                                    "收款到账 ¥99.99，已存入零钱").amountCents == 9999
                            && PayWatchCore.parse(wx, "微信支付",
                                    "你有一笔收款到账，金额1,234.56元").amountCents == 123456
                            && PayWatchCore.parse(wx, "微信收款助手",
                                    "收款通知：顾客已付款3.03元").amountCents == 303,
                    "");
            check("paywatch alipay collection formats",
                    PayWatchCore.parse(ali, "支付宝", "支付宝收款到账0.02元").amountCents == 2
                            && PayWatchCore.parse(ali, "收钱码",
                                    "收钱码收款20.00元").amountCents == 2000
                            && PayWatchCore.parse(ali, "支付宝",
                                    "你已成功收款¥5.50").amountCents == 550
                            && PayWatchCore.parse(ali, "收款到账",
                                    "收款到账人民币7.07元").amountCents == 707,
                    "");
            check("paywatch rejects outgoing/refund/redpacket",
                    PayWatchCore.parse(wx, "微信支付", "付款成功 ¥10.00") == null
                            && PayWatchCore.parse(wx, "微信支付",
                                    "微信支付支出10.00元") == null
                            && PayWatchCore.parse(wx, "微信红包",
                                    "收到红包8.88元") == null
                            && PayWatchCore.parse(wx, "退款到账",
                                    "退款到账10.00元") == null
                            && PayWatchCore.parse(wx, "微信转账",
                                    "收到转账50.00元") == null
                            && PayWatchCore.parse(ali, "支付宝",
                                    "你已付款给商家10.00元") == null
                            && PayWatchCore.parse(ali, "余额宝",
                                    "余额宝收益到账1.23元") == null
                            && PayWatchCore.parse(ali, "支付宝",
                                    "花呗还款提醒：待付款100.00元") == null
                            && PayWatchCore.parse("com.example.other",
                                    "收款到账", "收款到账10.00元") == null
                            && PayWatchCore.parse(wx, "微信支付",
                                    "收款到账通知") == null,
                    "");
            String secret = PayWatchCore.generateSecret();
            String body = PayWatchCore.callbackBody(secret, "wechat",
                    1005, 1700000000L, "abc123", false);
            check("paywatch sign + body",
                    secret.startsWith("vmq_") && secret.length() > 30
                            && body.contains("channel=wechat")
                            && body.contains("amount=10.05")
                            && body.contains("amount_cents=1005")
                            && body.contains("sign=" + PayWatchCore.sign(
                                    secret, "wechat", 1005, 1700000000L,
                                    "abc123"))
                            && !PayWatchCore.sign(secret, "wechat", 1006,
                                    1700000000L, "abc123").equals(
                                    PayWatchCore.sign(secret, "wechat",
                                            1005, 1700000000L, "abc123")),
                    body);
            check("paywatch cents exact",
                    PayWatchCore.parseCents("0.01") == 1
                            && PayWatchCore.parseCents("10") == 1000
                            && PayWatchCore.parseCents("10.5") == 1050
                            && PayWatchCore.formatCents(1005).equals("10.05")
                            && PayWatchCore.formatCents(1000).equals("10.00"),
                    "");
            String manifest = Files.readString(Path.of(
                    "app/src/main/AndroidManifest.xml"),
                    StandardCharsets.UTF_8);
            String payUi = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/PayWatchUi.java"),
                    StandardCharsets.UTF_8);
            check("paywatch listener declared + settings wired",
                    manifest.contains("PayWatchService")
                            && manifest.contains(
                                    "BIND_NOTIFICATION_LISTENER_SERVICE")
                            && manifest.contains("2.5.8")
                            && payUi.contains("ACTION_NOTIFICATION_LISTENER_SETTINGS")
                            && payUi.contains("复制密钥")
                            && payUi.contains("测试回调")
                            && payUi.contains("ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
                    "");
        }


        // ---- v2.6.0: whole-site backup / restore / snapshots ----
        {
            // Faka-like site: files + live db + QR image in data/.
            ByteArrayOutputStream fakaZip = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(fakaZip)) {
                add(z, "index.php", "<?php echo 'mall';");
                add(z, "admin/login.php", "<?php echo 'admin';");
                add(z, "uploads/product.png", "PNGDATA");
            }
            SiteStore.ImportResult faka = store.importZip(
                    new ByteArrayInputStream(fakaZip.toByteArray()),
                    "发卡商城.zip", null);
            File liveDb = new File(faka.site.dataDir, "faka.sqlite3");
            Files.writeString(liveDb.toPath(),
                    "SQLite format 3\0PRODUCT:货源商品 USER:alice ORDER:1001");
            File qrFile = new File(faka.site.dataDir, "pay-qr.png");
            Files.writeString(qrFile.toPath(), "QRCODE");
            // WAL sidecar + nested backups must stay out of the export.
            Files.writeString(new File(faka.site.dataDir,
                    "faka.sqlite3-wal").toPath(), "WALJUNK");
            File nested = new File(faka.site.dataDir, "db-backups");
            nested.mkdirs();
            Files.writeString(new File(nested, "old.bak").toPath(), "OLD");

            com.phoneserver.app.core.BackupCore.ExportOptions opt =
                    new com.phoneserver.app.core.BackupCore.ExportOptions();
            opt.createdAt = 1766620800000L; // 2025-12-25
            opt.appVersion = "2.6.0";
            opt.dbType = "sqlite";
            opt.tableCounts.put("shop_products", 1L);
            opt.tableCounts.put("shop_users", 1L);
            opt.tableCounts.put("shop_orders", 1L);
            File backupFile = new File(tmp.toFile(), "faka-backup.zip");
            try (OutputStream os = Files.newOutputStream(backupFile.toPath())) {
                store.exportSiteZip(faka.site, os, opt);
            }
            String backupEntries = "";
            try (java.util.zip.ZipFile zf =
                         new java.util.zip.ZipFile(backupFile)) {
                java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    backupEntries += en.nextElement().getName() + "\n";
                }
            }
            check("backup contains files+live db+qrFile+manifest",
                    backupEntries.contains("files/index.php")
                            && backupEntries.contains("data/faka.sqlite3")
                            && backupEntries.contains("data/pay-qr.png")
                            && backupEntries.contains(
                                    "backup-manifest.properties")
                            && backupEntries.contains("site-config.properties"),
                    backupEntries);
            check("backup excludes wal + nested backups",
                    !backupEntries.contains("-wal")
                            && !backupEntries.contains("db-backups"),
                    backupEntries);
            com.phoneserver.app.core.BackupCore.Preview pv =
                    com.phoneserver.app.core.BackupCore.inspect(backupFile);
            check("backup preview name/date/counts",
                    pv.siteName.equals("发卡商城")
                            && pv.createdAt == 1766620800000L
                            && pv.tableCounts.get("shop_products") == 1L
                            && pv.tableCounts.get("shop_users") == 1L
                            && pv.tableCounts.get("shop_orders") == 1L
                            && "sqlite".equals(pv.dbType),
                    pv.siteName + " " + pv.tableCounts);
            check("export filename has site + date",
                    com.phoneserver.app.core.BackupCore.exportFileName(
                            "发卡商城", opt.createdAt)
                            .contains("发卡商城-整站备份-2025"),
                    com.phoneserver.app.core.BackupCore.exportFileName(
                            "发卡商城", opt.createdAt));

            // Delete the data, then restore over the same site:
            // product / user / order must come back.
            Files.writeString(liveDb.toPath(), "SQLite format 3\0EMPTY");
            qrFile.delete();
            new File(faka.site.filesDir, "index.php").delete();
            SiteStore.RestoreResult restoredSite =
                    store.restoreBackupZip(backupFile, faka.site.id);
            String dbBack = Files.readString(new File(
                    restoredSite.site.dataDir, "faka.sqlite3").toPath());
            check("restore brings back product/user/order",
                    dbBack.contains("PRODUCT:货源商品")
                            && dbBack.contains("USER:alice")
                            && dbBack.contains("ORDER:1001")
                            && new File(restoredSite.site.dataDir,
                                    "pay-qr.png").isFile()
                            && new File(restoredSite.site.filesDir,
                                    "index.php").isFile()
                            && restoredSite.site.id.equals(faka.site.id),
                    dbBack);

            // Rollback: snapshot current, change data, restore snapshot.
            com.phoneserver.app.core.BackupCore.ExportOptions snapOpt =
                    new com.phoneserver.app.core.BackupCore.ExportOptions();
            snapOpt.dbType = "sqlite";
            snapOpt.reason = "恢复前自动备份";
            File snap = store.createSnapshot(restoredSite.site, snapOpt);
            Files.writeString(new File(restoredSite.site.dataDir,
                    "faka.sqlite3").toPath(), "SQLite format 3\0BROKEN");
            store.restoreBackupZip(snap, faka.site.id);
            check("rollback snapshot restores previous data",
                    Files.readString(new File(restoredSite.site.dataDir,
                            "faka.sqlite3").toPath())
                            .contains("PRODUCT:货源商品"), "");

            // Snapshot rotation keeps newest 5.
            for (int i = 0; i < 7; i++) {
                com.phoneserver.app.core.BackupCore.ExportOptions o =
                        new com.phoneserver.app.core.BackupCore.ExportOptions();
                o.createdAt = System.currentTimeMillis() + i * 1000L;
                store.createSnapshot(restoredSite.site, o);
            }
            check("snapshot rotation keeps 5",
                    store.listSnapshots(faka.site.id).size() == 5,
                    String.valueOf(store.listSnapshots(faka.site.id).size()));
            check("snapshot due logic",
                    com.phoneserver.app.core.BackupCore.snapshotDue(
                            null, System.currentTimeMillis())
                            && !com.phoneserver.app.core.BackupCore.snapshotDue(
                                    store.latestSnapshot(faka.site.id),
                                    System.currentTimeMillis()),
                    "");

            // Wrong package + traversal package are refused plainly.
            File wrong = new File(tmp.toFile(), "wrong.zip");
            try (ZipOutputStream z = new ZipOutputStream(
                    Files.newOutputStream(wrong.toPath()))) {
                add(z, "index.html", "<h1>source not backup</h1>");
            }
            boolean wrongRejected = false;
            try {
                com.phoneserver.app.core.BackupCore.inspect(wrong);
            } catch (java.io.IOException e) {
                wrongRejected = e.getMessage().contains("不是手机服务器的整站备份");
            }
            check("wrong package rejected with plain message",
                    wrongRejected, "");
            File evil = new File(tmp.toFile(), "evil-backup.zip");
            try (ZipOutputStream z = new ZipOutputStream(
                    Files.newOutputStream(evil.toPath()))) {
                add(z, "meta.properties", "name=evil");
                add(z, "files/index.html", "x");
                add(z, "../evil.txt", "evil");
            }
            boolean evilRejected = false;
            try {
                store.restoreBackupZip(evil, faka.site.id);
            } catch (java.io.IOException e) {
                evilRejected = e.getMessage().contains("不安全");
            }
            check("traversal backup rejected, site untouched",
                    evilRejected && Files.readString(new File(
                            restoredSite.site.dataDir, "faka.sqlite3").toPath())
                            .contains("PRODUCT"), "");

            // Backup uploaded as source is refused with directions.
            boolean backupAsSourceRejected = false;
            try {
                store.importZip(new java.io.FileInputStream(backupFile),
                        "faka-backup.zip", faka.site.id);
            } catch (java.io.IOException e) {
                backupAsSourceRejected =
                        e.getMessage().contains("整站备份包");
            }
            check("backup-as-source refused, data preserved",
                    backupAsSourceRejected && Files.readString(new File(
                            restoredSite.site.dataDir, "faka.sqlite3").toPath())
                            .contains("PRODUCT"), "");

            // Redeploy keeps site name + live data.
            ByteArrayOutputStream zip3 = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(zip3)) {
                add(z, "index.php", "<?php echo 'v2';");
            }
            SiteStore.ImportResult re2 = store.importZip(
                    new ByteArrayInputStream(zip3.toByteArray()),
                    "faka-app-ready.zip", faka.site.id);
            check("redeploy keeps name + live db",
                    re2.site.name.equals("发卡商城")
                            && Files.readString(new File(re2.site.dataDir,
                                    "faka.sqlite3").toPath())
                                    .contains("PRODUCT")
                            && re2.warnings.stream().anyMatch(
                                    w -> w.contains("已保留")),
                    re2.site.name + " " + re2.warnings);

            // MariaDB dump rides inside the backup and comes back out.
            File mariaDump = new File(tmp.toFile(), "dump.sql");
            Files.writeString(mariaDump.toPath(),
                    "CREATE TABLE `shop_orders` (id int);\n"
                            + "INSERT INTO `shop_orders` VALUES (1),(2);\n");
            com.phoneserver.app.core.BackupCore.ExportOptions mopt =
                    new com.phoneserver.app.core.BackupCore.ExportOptions();
            mopt.dbType = "mariadb";
            mopt.dbName = "faka";
            mopt.extraFiles.put(
                    com.phoneserver.app.core.BackupCore.MARIA_SQL_ENTRY,
                    mariaDump);
            File mariaBackup = new File(tmp.toFile(), "maria-backup.zip");
            try (OutputStream os =
                         Files.newOutputStream(mariaBackup.toPath())) {
                store.exportSiteZip(re2.site, os, mopt);
            }
            SiteStore.RestoreResult mariaRestored =
                    store.restoreBackupZip(mariaBackup, null);
            check("mariadb sql included + extracted for import",
                    mariaRestored.preview.hasMariaSql
                            && mariaRestored.mariaSqlFile != null
                            && Files.readString(
                                    mariaRestored.mariaSqlFile.toPath())
                                    .contains("shop_orders"),
                    String.valueOf(mariaRestored.mariaSqlFile));
            check("maria dump counts parsed",
                    com.phoneserver.app.core.BackupCore
                            .parseMariaDumpCounts(Files.readString(
                                    mariaDump.toPath()))
                            .get("shop_orders") == 2L, "");

            // SQL dump building + splitting + import validation.
            java.util.Map<String, java.util.List<Object[]>> rows =
                    new java.util.LinkedHashMap<>();
            rows.put("shop_users", java.util.List.of(
                    new Object[]{1L, "o'brien; DROP", null},
                    new Object[]{2L, "alice", 9.5}));
            String dump = com.phoneserver.app.core.BackupCore
                    .buildSqliteDump("faka.sqlite3",
                            java.util.List.of(
                                    "CREATE TABLE shop_users "
                                            + "(id INTEGER, name TEXT, bal REAL)"),
                            rows);
            java.util.List<String> stmts = com.phoneserver.app.core
                    .BackupCore.splitSqlStatements(dump);
            check("sql dump escapes + splits safely",
                    dump.contains("o''brien; DROP")
                            && stmts.size() == 7
                            && stmts.stream().allMatch(
                                    com.phoneserver.app.core.BackupCore
                                            ::isImportableStatement)
                            && !com.phoneserver.app.core.BackupCore
                                    .isImportableStatement(
                                            "ATTACH DATABASE 'x' AS y"),
                    dump + " || " + stmts);

            // UI wiring + version.
            String mainSrc4 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/MainActivity.java"),
                    StandardCharsets.UTF_8);
            int eb4 = mainSrc4.indexOf("EASY-UI-BEGIN");
            int eb5 = mainSrc4.indexOf("EASY-UI-END");
            String easyBlock4 = mainSrc4.substring(eb4, eb5);
            String manifest4 = Files.readString(Path.of(
                    "app/src/main/AndroidManifest.xml"),
                    StandardCharsets.UTF_8);
            check("backup entries wired easy + version 2.6.5",
                    easyBlock4.contains("\"备份 / 恢复\"")
                            && easyBlock4.contains("showBackupDialog(site)")
                            && easyBlock4.contains("导出数据")
                            && easyBlock4.contains("导入数据")
                            && EasyCore.bannedTermIn(easyBlock4) == null
                            && manifest4.contains(
                                    "android:versionName=\"4.2.1\"")
                            && manifest4.contains("BackupFileProvider")
                            && easyBlock4.contains("测速换最快的网址")
                            && mainSrc4.contains("测速换最快（网址会变）")
                            && mainSrc4.contains("tunnelVisitorScreen()"),
                    String.valueOf(EasyCore.bannedTermIn(easyBlock4)));
        }

        // ---- v2.6.1: 收款系统 QR upload core ----
        {
            check("payqr ext/mime/filename normalize",
                    PayQrCore.normalizeExt(".PNG").equals("png")
                            && PayQrCore.normalizeExt("jpeg").equals("jpg")
                            && PayQrCore.normalizeExt("heic").isEmpty()
                            && PayQrCore.normalizeExt(null).isEmpty()
                            && PayQrCore.extForMime("image/jpeg").equals("jpg")
                            && PayQrCore.extForMime("image/png; x=1").equals("png")
                            && PayQrCore.extForMime("image/heic").isEmpty()
                            && PayQrCore.extForFileName("收款码.JPEG").equals("jpg")
                            && PayQrCore.extForFileName("noext").isEmpty(),
                    "");
            byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1};
            byte[] jpg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
            byte[] gif = {'G', 'I', 'F', '8', '9', 'a'};
            byte[] webp = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};
            byte[] heic = {0, 0, 0, 24, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c'};
            check("payqr sniff magic bytes",
                    PayQrCore.sniffExt(png).equals("png")
                            && PayQrCore.sniffExt(jpg).equals("jpg")
                            && PayQrCore.sniffExt(gif).equals("gif")
                            && PayQrCore.sniffExt(webp).equals("webp")
                            && PayQrCore.sniffExt(heic).isEmpty()
                            && PayQrCore.sniffExt(new byte[0]).isEmpty()
                            && PayQrCore.sniffExt(null).isEmpty(),
                    "");
            check("payqr validate size/type human errors",
                    PayQrCore.validateImage("wechat", "png", 1024) == null
                            && PayQrCore.validateImage("wechat", "png",
                                    PayQrCore.MAX_IMAGE_BYTES) == null
                            && PayQrCore.validateImage("wechat", "png",
                                    6L * 1024 * 1024) == null
                            && PayQrCore.validateImage("wechat", "png",
                                    50L * 1024 * 1024) == null
                            && PayQrCore.validateImage("wechat", "png",
                                    PayQrCore.MAX_IMAGE_BYTES + 1)
                                    .contains("200MB")
                            && PayQrCore.validateImage("alipay", "", 1024)
                                    .contains("PNG")
                            && PayQrCore.validateImage("wechat", "png", 0)
                                    != null
                            && PayQrCore.validateImage("other", "png", 1024)
                                    != null,
                    "");
            check("v4.1.7 big QR image compresses, never refused",
                    PayQrCore.MAX_IMAGE_BYTES >= 100L * 1024 * 1024
                            && PayQrCore.needsCompression(
                                    6L * 1024 * 1024, 1080, 2400)
                            && PayQrCore.needsCompression(
                                    500 * 1024, 4000, 3000)
                            && !PayQrCore.needsCompression(
                                    500 * 1024, 1080, 1080)
                            && PayQrCore.scaledDimensions(4000, 3000)[0]
                                    == PayQrCore.MAX_STORED_DIMENSION
                            && PayQrCore.scaledDimensions(4000, 3000)[1]
                                    == 1200
                            && PayQrCore.scaledDimensions(800, 600)[0]
                                    == 800
                            && PayQrCore.sampleSizeFor(8000, 6000) >= 4
                            && PayQrCore.sampleSizeFor(1080, 1080) == 1,
                    "");
            {
                String payWatch = Files.readString(Path.of(
                        "app/src/main/java/com/phoneserver/app/"
                                + "PayWatch.java"),
                        StandardCharsets.UTF_8);
                check("v4.1.7 save path streams + scales + jpeg",
                        payWatch.contains("streamCapped")
                                && payWatch.contains("compressToJpeg")
                                && payWatch.contains("inSampleSize")
                                && payWatch.contains("applyExifRotation")
                                && !payWatch.contains("超过 5MB"),
                        "");
            }
            check("v4.1.8 original bytes accepted without decode",
                    PayQrCore.acceptOriginalBytes("png")
                            && PayQrCore.acceptOriginalBytes("jpg")
                            && PayQrCore.acceptOriginalBytes("webp")
                            && !PayQrCore.acceptOriginalBytes("")
                            && !PayQrCore.acceptOriginalBytes("heic")
                            && PayQrCore.sniffBrand(heic)
                                    .equals("HEIC/HEIF")
                            && PayQrCore.sniffBrand(png).equals("PNG")
                            && PayQrCore.headHex(png, 4)
                                    .equals("89504E47"),
                    "");
            {
                String reason = PayQrCore.decodeFailureReason(
                        6L * 1024 * 1024, "image/heic", heic, -1, -1);
                String payWatch = Files.readString(Path.of(
                        "app/src/main/java/com/phoneserver/app/"
                                + "PayWatch.java"),
                        StandardCharsets.UTF_8);
                String payUi = Files.readString(Path.of(
                        "app/src/main/java/com/phoneserver/app/"
                                + "PayWatchUi.java"),
                        StandardCharsets.UTF_8);
                check("v4.1.8 multi fallback + concrete reason",
                        reason.contains("6.0MB")
                                && reason.contains("image/heic")
                                && reason.contains("HEIC/HEIF")
                                && reason.contains("读不出宽高")
                                && payWatch.contains("acceptOriginalBytes")
                                && payWatch.contains("decodeMulti")
                                && payWatch.contains("ImageDecoder")
                                && payWatch.contains("probeBounds")
                                && !payWatch.contains(
                                        "可能不是图片")
                                && payUi.contains(
                                        "takePersistableUriPermission")
                                && payUi.contains("openFileDescriptor"),
                        reason);
            }
            check("payqr fixed file names",
                    PayQrCore.privateFileName("wechat", "png")
                                    .equals("wechat.png")
                            && PayQrCore.siteFileName("wechat", "png")
                                    .equals("app_wechat.png")
                            && PayQrCore.siteFileName("alipay", "jpeg")
                                    .equals("app_alipay.jpg")
                            && PayQrCore.siteFileName("wechat", "heic")
                                    .isEmpty()
                            && PayQrCore.isValidSiteFileName("wechat",
                                    "app_wechat.webp")
                            && !PayQrCore.isValidSiteFileName("wechat",
                                    "app_alipay.png")
                            && !PayQrCore.isValidSiteFileName("wechat",
                                    "../app_wechat.png")
                            && !PayQrCore.isValidSiteFileName("wechat", ""),
                    "");
            String manifest = PayQrCore.manifestJson("app_wechat.png",
                    "app_alipay.jpg", "张三", 1766620800L);
            check("payqr manifest json exact format",
                    manifest.equals("{\"wechat\":\"app_wechat.png\","
                            + "\"alipay\":\"app_alipay.jpg\","
                            + "\"payee\":\"张三\","
                            + "\"updated_at\":1766620800,"
                            + "\"source\":\"app\"}"),
                    manifest);
            String manifestEmpty = PayQrCore.manifestJson("", null, "  ",
                    1766620800L);
            String manifestBad = PayQrCore.manifestJson(
                    "../../evil.png", "app_wechat.png",
                    "a\"b\\c\nd", -5);
            check("payqr manifest empty/invalid/escaping",
                    manifestEmpty.equals("{\"wechat\":\"\",\"alipay\":\"\","
                            + "\"payee\":\"\",\"updated_at\":1766620800,"
                            + "\"source\":\"app\"}")
                            && manifestBad.equals("{\"wechat\":\"\","
                                    + "\"alipay\":\"\","
                                    + "\"payee\":\"a\\\"b\\\\c\\nd\","
                                    + "\"updated_at\":0,"
                                    + "\"source\":\"app\"}"),
                    manifestEmpty + " || " + manifestBad);
            java.util.TimeZone tz8 =
                    java.util.TimeZone.getTimeZone("GMT+08:00");
            // 2025-12-25 00:30 in GMT+8 == 2025-12-24 16:30 UTC.
            long ms = 1766593800000L;
            PayQrCore.Today t0 = PayQrCore.decodeToday("");
            PayQrCore.Today t1 = PayQrCore.add(t0, "2025-12-25", 1005);
            PayQrCore.Today t2 = PayQrCore.add(t1, "2025-12-25", 200);
            PayQrCore.Today tNext = PayQrCore.add(t2, "2025-12-26", 300);
            check("payqr today totals + cross-day reset",
                    PayQrCore.dayKey(ms, tz8).equals("2025-12-25")
                            && t1.count == 1 && t1.cents == 1005
                            && t2.count == 2 && t2.cents == 1205
                            && t2.amountYuan().equals("12.05")
                            && tNext.count == 1 && tNext.cents == 300
                            && PayQrCore.forDay(t2, "2025-12-26").count == 0
                            && PayQrCore.forDay(t2, "2025-12-25").count == 2
                            && PayQrCore.add(t2, "2025-12-25", 0).count == 2,
                    t2.date + "|" + t2.count + "|" + t2.cents);
            PayQrCore.Today round = PayQrCore.decodeToday(
                    PayQrCore.encodeToday(t2));
            check("payqr today encode/decode tolerant",
                    round.date.equals("2025-12-25") && round.count == 2
                            && round.cents == 1205
                            && PayQrCore.decodeToday(null).count == 0
                            && PayQrCore.decodeToday("garbage").count == 0
                            && PayQrCore.decodeToday("2025-12-25|x|y")
                                    .count == 0
                            && PayQrCore.decodeToday("2025-12-25|-1|-5")
                                    .cents == 0,
                    PayQrCore.encodeToday(t2));
            check("payqr only real match counts as confirmed",
                    PayQrCore.isAutoConfirmedResponse(
                            "{\"ok\":true,\"matched\":true,"
                                    + "\"order_no\":\"A1\"}")
                            && PayQrCore.isAutoConfirmedResponse(
                                    "{\"matched\": true}")
                            && !PayQrCore.isAutoConfirmedResponse(
                                    "{\"matched\":false}")
                            && !PayQrCore.isAutoConfirmedResponse(
                                    "{\"duplicate\":true}")
                            && !PayQrCore.isAutoConfirmedResponse(
                                    "{\"test\":true}")
                            && !PayQrCore.isAutoConfirmedResponse(null),
                    "");
            String payUiSrc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/PayWatchUi.java"),
                    StandardCharsets.UTF_8);
            String paySrc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/PayWatch.java"),
                    StandardCharsets.UTF_8);
            String mainSrc5 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/MainActivity.java"),
                    StandardCharsets.UTF_8);
            String toolsSrc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/ToolsUi.java"),
                    StandardCharsets.UTF_8);
            check("payqr ui + entry + sync wired",
                    payUiSrc.contains("收款中心（上传收款码·自动确认）")
                            && payUiSrc.contains("ACTION_OPEN_DOCUMENT")
                            && payUiSrc.contains("\"image/*\"")
                            && payUiSrc.contains("保存收款人姓名")
                            && payUiSrc.contains("收款统计")
                            && payUiSrc.contains("payStats")
                            && payUiSrc.contains("不用再去商城后台")
                            && payUiSrc.contains("复制密钥")
                            && payUiSrc.contains("测试回调")
                            && paySrc.contains("syncToBoundSite")
                            && paySrc.contains("PayQrCore.SITE_JSON_NAME")
                            && paySrc.contains("PayQrCore.SITE_DIR_NAME")
                            && paySrc.contains("recordConfirmed")
                            && Files.readString(Path.of(
                                    "app/src/main/java/com/"
                                            + "phoneserver/app/"
                                            + "PayCenterUi.java"),
                                    StandardCharsets.UTF_8)
                                    .contains("打开收款中心")
                            && mainSrc5.contains("PayCenterUi")
                            && mainSrc5.contains("PayWatchUi.isQrPickRequest")
                            && mainSrc5.contains("PayWatchUi.onPickResult")
                            && toolsSrc.contains(
                                    "收款中心（上传收款码·自动确认）")
                            && toolsSrc.contains("打开收款中心"),
                    "");
        }

        // ---- v2.6.3: tunnel speed race / health / renew ----
        {
            java.util.Map<String, Long> lat = new java.util.HashMap<>();
            lat.put("pinggy", 120L); lat.put("localhostrun", 900L);
            lat.put("cloudflare", -1L); lat.put("serveo", 200L);
            lat.put("bore", 100L); lat.put("tunnelmole", 1000L);
            java.util.List<TunnelCore.Provider> order =
                    TunnelCore.raceOrder(lat, "", null);
            // v3.4.4 strict tiers: fast Pinggy must NOT beat slower
            // no-screen channels; Pinggy is last resort only.
            check("race no-screen tier first, pinggy last despite speed",
                    order.get(0).id.equals("localhostrun")
                            && order.get(1).id.equals("tunnelmole")
                            && order.get(2).id.equals("cloudflare")
                            && order.get(3).id.equals("bore")
                            && order.get(4).id.equals("serveo")
                            && order.get(order.size() - 1).id
                                    .equals("pinggy"),
                    order.toString());
            java.util.Map<String, Long> lat2 = new java.util.HashMap<>();
            lat2.put("pinggy", 50L); lat2.put("localhostrun", -1L);
            lat2.put("cloudflare", 3000L); lat2.put("serveo", 60L);
            lat2.put("bore", -1L); lat2.put("tunnelmole", -1L);
            java.util.List<TunnelCore.Provider> order2 =
                    TunnelCore.raceOrder(lat2, "pinggy", null);
            check("race preferred pinggy still last, unprobed no-screen before it",
                    order2.get(0).id.equals("cloudflare")
                            && order2.get(order2.size() - 1).id
                                    .equals("pinggy")
                            && order2.get(2).id.equals("tunnelmole")
                            && order2.get(3).id.equals("bore")
                            && order2.get(4).id.equals("serveo"),
                    order2.toString());
            java.util.List<TunnelCore.Provider> excl =
                    TunnelCore.raceOrder(lat, "", "pinggy");
            check("race exclude pushed last",
                    excl.get(excl.size() - 1).id.equals("pinggy")
                            && !excl.get(0).id.equals("pinggy"), "");
            java.util.List<TunnelCore.Provider> fixedOrder =
                    TunnelCore.raceOrder(lat, "pinggy", null, true);
            check("fixed domain race excludes warning channels",
                    fixedOrder.size() == 4
                            && fixedOrder.stream().noneMatch(
                                    pr -> pr.visitorScreen)
                            && TunnelCore.noScreenProviders().size() == 4
                            && TunnelCore.isWarningProviderId("pinggy")
                            && TunnelCore.isWarningProviderId("serveo")
                            && !TunnelCore.isWarningProviderId("tunnelmole"),
                    fixedOrder.toString());
            check("warning tunnel url detection",
                    TunnelCore.isWarningTunnelUrl(
                            "https://x.run.pinggy-free.link")
                            && TunnelCore.isWarningTunnelUrl(
                                    "https://x.serveo.net")
                            && !TunnelCore.isWarningTunnelUrl(
                                    "https://x.tunnelmole.net")
                            && !TunnelCore.isWarningTunnelUrl(null), "");
            check("race preferred bonus within tier only",
                    TunnelCore.raceOrder(lat, "localhostrun", null)
                            .get(0).id.equals("localhostrun"), "");
            check("rating bands",
                    TunnelCore.ratingFor(100).equals("很快")
                            && TunnelCore.ratingFor(500).equals("正常")
                            && TunnelCore.ratingFor(1500).equals("偏慢")
                            && TunnelCore.ratingFor(5000).equals("很慢")
                            && TunnelCore.ratingFor(-1).equals("还没测速"), "");
            check("renew before expiry",
                    TunnelCore.renewAfterMs("pinggy") == 55L * 60 * 1000
                            && TunnelCore.renewAfterMs("serveo")
                                    == 5L * 60 * 1000
                            && TunnelCore.lifetimeMs("tunnelmole")
                                    == 12L * 60 * 60 * 1000
                            && TunnelCore.renewAfterMs("tunnelmole")
                                    == 12L * 60 * 60 * 1000 - 5L * 60 * 1000
                            && TunnelCore.renewAfterMs("cloudflare") == 0,
                    "");
            check("auto switch threshold",
                    !TunnelCore.shouldAutoSwitch(2)
                            && TunnelCore.shouldAutoSwitch(3), "");
            check("probe endpoints",
                    "free.pinggy.io".equals(TunnelCore.probeHost("pinggy"))
                            && TunnelCore.probePort("pinggy") == 443
                            && "service.tunnelmole.com".equals(
                                    TunnelCore.probeHost("tunnelmole"))
                            && TunnelCore.probePort("tunnelmole") == 8083
                            && TunnelCore.probePort("localhostrun") == 22
                            && TunnelCore.probeHost("nope") == null, "");
            String svc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/ServerService.java"),
                    StandardCharsets.UTF_8);
            String ssh = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/SshTunnel.java"),
                    StandardCharsets.UTF_8);
            String http = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/core/HttpServerCore.java"),
                    StandardCharsets.UTF_8);
            check("speed wiring race/health/prewarm/tuning",
                    svc.contains("probeProviders(noScreenOnly)")
                            && svc.contains("raceOrder(")
                            && svc.contains("startHealthLoop(gen)")
                            && svc.contains("prewarmHomepage()")
                            && svc.contains("setPreferredTunnel")
                            && ssh.contains("compression.s2c")
                            && ssh.contains("setTcpNoDelay(true)")
                            && http.contains("BEST_COMPRESSION")
                            && http.contains("gzipCached")
                            && http.contains("setTcpNoDelay(true)"),
                    "");
        }

        // ---- v2.6.4 setupnotify: must-enable checklist + notifications ----
        {
            check("setupnotify items order and copy present",
                    SetupCore.itemCount() == 6
                            && SetupCore.Item.values()[0]
                                    == SetupCore.Item.BATTERY
                            && SetupCore.Item.values()[1]
                                    == SetupCore.Item.NOTIFICATION
                            && SetupCore.Item.values()[2]
                                    == SetupCore.Item.PAY_LISTENER
                            && SetupCore.Item.values()[3]
                                    == SetupCore.Item.AUTOSTART
                            && SetupCore.Item.values()[4]
                                    == SetupCore.Item.WAKE_WIFI
                            && SetupCore.Item.values()[5]
                                    == SetupCore.Item.BACKGROUND_DATA
                            && SetupCore.Item.BATTERY.title
                                    .contains("电池优化")
                            && SetupCore.Item.PAY_LISTENER.title
                                    .contains("到账通知")
                            && java.util.Arrays.stream(
                                            SetupCore.Item.values())
                                    .allMatch(i -> !i.title.isEmpty()
                                            && !i.why.isEmpty()
                                            && !i.actionLabel.isEmpty()),
                    "");
            boolean[] none = new boolean[6];
            boolean[] some = {true, true, false, false, false, false};
            boolean[] all = {true, true, true, true, true, true};
            check("setupnotify missing count and allDone",
                    SetupCore.missingCount(none) == 6
                            && SetupCore.missingCount(some) == 4
                            && SetupCore.missingCount(all) == 0
                            && SetupCore.missingCount(null) == 6
                            && SetupCore.missingCount(
                                    new boolean[]{true}) == 5
                            && SetupCore.missingCount(new boolean[]{
                                    true, true, true, true, true, true,
                                    false}) == 0
                            && !SetupCore.allDone(none)
                            && !SetupCore.allDone(some)
                            && SetupCore.allDone(all)
                            && !SetupCore.allDone(null)
                            && SetupCore.doneCount(some) == 2
                            && SetupCore.isDone(some,
                                    SetupCore.Item.BATTERY)
                            && !SetupCore.isDone(some,
                                    SetupCore.Item.PAY_LISTENER),
                    "");
            check("setupnotify card title and progress",
                    SetupCore.cardTitle(4)
                                    .equals("让服务器稳定运行，还差 4 项")
                            && SetupCore.cardTitle(1)
                                    .equals("让服务器稳定运行，还差 1 项")
                            && SetupCore.cardTitle(0)
                                    .equals("服务器稳定运行设置已就绪")
                            && SetupCore.cardTitle(-1)
                                    .equals("服务器稳定运行设置已就绪")
                            && SetupCore.progressText(some)
                                    .equals("已完成 2/6 项")
                            && SetupCore.progressText(null)
                                    .equals("已完成 0/6 项"),
                    SetupCore.cardTitle(4));
            String setupBanned = null;
            for (String s : SetupCore.allCopy()) {
                String hit = EasyCore.bannedTermIn(s);
                if (hit != null) { setupBanned = hit + " in: " + s; break; }
            }
            check("setupnotify setup copy has no banned terms",
                    setupBanned == null, String.valueOf(setupBanned));
            String notifyBanned = null;
            for (String s : NotifyCore.allCopy()) {
                String hit = EasyCore.bannedTermIn(s);
                if (hit != null) { notifyBanned = hit + " in: " + s; break; }
            }
            check("setupnotify notify copy has no banned terms",
                    notifyBanned == null, String.valueOf(notifyBanned));
            check("setupnotify channel ids and names",
                    NotifyCore.CHANNEL_SERVER_STATUS
                                    .equals("server_status_v2")
                            && NotifyCore.CHANNEL_PAY_EVENT
                                    .equals("pay_event_v2")
                            && NotifyCore.CHANNEL_ORDER_EVENT
                                    .equals("order_event_v2")
                            && NotifyCore.CHANNEL_CHANNEL_EVENT
                                    .equals("channel_event_v2")
                            && NotifyCore.CHANNEL_SYSTEM_EVENT
                                    .equals("system_event_v2")
                            && NotifyCore.ALL_CHANNEL_IDS.length == 5
                            && NotifyCore.channelName("pay_event_v2")
                                    .contains("收款")
                            && NotifyCore.channelName("channel_event_v2")
                                    .contains("网址")
                            && !NotifyCore.channelName("nope").isEmpty(),
                    "");
            check("setupnotify uptime format bands",
                    NotifyCore.formatUptime(0).equals("不到 1 分钟")
                            && NotifyCore.formatUptime(-5)
                                    .equals("不到 1 分钟")
                            && NotifyCore.formatUptime(59_000)
                                    .equals("不到 1 分钟")
                            && NotifyCore.formatUptime(60_000)
                                    .equals("1 分钟")
                            && NotifyCore.formatUptime(59 * 60_000L)
                                    .equals("59 分钟")
                            && NotifyCore.formatUptime(2 * 3_600_000L)
                                    .equals("2 小时")
                            && NotifyCore.formatUptime(
                                    2 * 3_600_000L + 5 * 60_000L)
                                    .equals("2 小时 5 分钟")
                            && NotifyCore.formatUptime(3 * 86_400_000L)
                                    .equals("3 天")
                            && NotifyCore.formatUptime(
                                    3 * 86_400_000L + 4 * 3_600_000L)
                                    .equals("3 天 4 小时"),
                    NotifyCore.formatUptime(2 * 3_600_000L + 5 * 60_000L));
            check("setupnotify money format",
                    NotifyCore.formatMoney(0).equals("¥0.00")
                            && NotifyCore.formatMoney(5).equals("¥0.05")
                            && NotifyCore.formatMoney(1000).equals("¥10.00")
                            && NotifyCore.formatMoney(1205).equals("¥12.05")
                            && NotifyCore.formatMoney(123456)
                                    .equals("¥1234.56")
                            && NotifyCore.formatMoney(-150).equals("-¥1.50")
                            && NotifyCore.formatMoney(-5).equals("-¥0.05"),
                    NotifyCore.formatMoney(1205));
            String payTitle = NotifyCore.paymentTitle("wechat", 1000, "faka");
            String payText = NotifyCore.paymentText("wechat", 1000, "faka");
            check("setupnotify payment wechat faka has channel+money",
                    payTitle.contains("微信") && payTitle.contains("¥10.00")
                            && payTitle.contains("发卡")
                            && payText.contains("微信")
                            && payText.contains("¥10.00")
                            && payText.contains("卡密"),
                    payTitle + " | " + payText);
            check("setupnotify payment alipay recharge and generic",
                    NotifyCore.paymentTitle("alipay", 505, "recharge")
                                    .contains("支付宝")
                            && NotifyCore.paymentTitle("alipay", 505,
                                            "recharge")
                                    .contains("¥5.05")
                            && NotifyCore.paymentText("支付宝", 505, "充值")
                                    .contains("余额")
                            && NotifyCore.paymentTitle(null, 100, null)
                                    .contains("¥1.00")
                            && NotifyCore.paymentText("wechat", 100, "???")
                                    .contains("订单已处理"),
                    NotifyCore.paymentText("alipay", 505, "recharge"));
            check("setupnotify address switched and expiry text",
                    NotifyCore.channelSwitchedText("https://a.example.com")
                                    .contains("https://a.example.com")
                            && NotifyCore.channelSwitchedText(
                                            "https://a.example.com")
                                    .contains("旧网址不能用了")
                            && NotifyCore.channelSwitchedText(null)
                                    .contains("重新生成")
                            && NotifyCore.channelSwitchedText("  ")
                                    .contains("重新生成")
                            && NotifyCore.expiryText(10).contains("10 分钟")
                            && NotifyCore.expiryText(0).contains("马上")
                            && NotifyCore.expiryText(-3).contains("马上"),
                    NotifyCore.expiryText(10));
            check("setupnotify backup and stopped text",
                    NotifyCore.backupDoneText("我的小店")
                                    .contains("我的小店")
                            && NotifyCore.backupDoneText("我的小店")
                                    .contains("备份好了")
                            && NotifyCore.backupDoneText(null)
                                    .contains("网站备份好了")
                            && NotifyCore.serverStoppedText(null)
                                    .contains("服务器停了")
                            && NotifyCore.serverStoppedText("手机没电关机了")
                                    .contains("手机没电关机了")
                            && NotifyCore.serverStoppedText(null)
                                    .contains("启动网站")
                            && !NotifyCore.serverStoppedText(
                                            "进程池已满")
                                    .contains("进程池"),
                    NotifyCore.serverStoppedText("进程池已满"));
            long now = 1_700_000_000_000L;
            String heart = NotifyCore.heartbeatText(
                    true, now - 5 * 60_000L, true, 120, now);
            check("setupnotify heartbeat healthy line",
                    heart.contains("收款监听正常")
                            && heart.contains("5 分钟前")
                            && heart.contains("120 毫秒"),
                    heart);
            check("setupnotify heartbeat problem line",
                    NotifyCore.heartbeatText(false, 0, false, -1, now)
                                    .contains("收款监听没开")
                            && NotifyCore.heartbeatText(false, 0, false,
                                            -1, now)
                                    .contains("还没收到过付款")
                            && NotifyCore.heartbeatText(false, 0, false,
                                            -1, now)
                                    .contains("打不开")
                            && NotifyCore.heartbeatText(true, now, true,
                                            -1, now)
                                    .contains("刚刚")
                            && NotifyCore.heartbeatText(true,
                                            now - 2 * 86_400_000L, true,
                                            80, now)
                                    .contains("2 天前"),
                    NotifyCore.heartbeatText(false, 0, false, -1, now));
            java.util.List<String> lines = NotifyCore.persistentLines(
                    "我的小店", "https://a.example.com", 120,
                    2 * 3_600_000L + 5 * 60_000L, 12, 3, 3000);
            check("setupnotify persistent lines content",
                    lines.size() == 4
                            && lines.get(0).contains("我的小店")
                            && lines.get(0).contains("正在运行")
                            && lines.get(1)
                                    .equals("https://a.example.com")
                            && lines.get(2).contains("120 毫秒")
                            && lines.get(2).contains("2 小时 5 分钟")
                            && lines.get(3).contains("访问 12 次")
                            && lines.get(3).contains("收款 3 笔")
                            && lines.get(3).contains("¥30.00")
                            && NotifyCore.persistentText("我的小店",
                                            "https://a.example.com", 120,
                                            2 * 3_600_000L, 12, 3, 3000)
                                    .contains("\n"),
                    lines.toString());
            java.util.List<String> unknown = NotifyCore.persistentLines(
                    null, null, -1, 0, -1, -1, 0);
            check("setupnotify persistent lines unknown values",
                    unknown.size() == 4
                            && unknown.get(0).equals("网站正在运行")
                            && unknown.get(1).contains("还没生成好")
                            && unknown.get(2).contains("还没测")
                            && unknown.get(2).contains("不到 1 分钟")
                            && !unknown.get(3).contains("-1"),
                    unknown.toString());
        }

        // ---- v2.6.5 in-app update ----
        {
            String sha = "0123456789abcdef0123456789abcdef"
                    + "0123456789abcdef0123456789abcdef";
            String json = "{\"versionCode\":41,"
                    + "\"versionName\":\"2.6.6\","
                    + "\"apkUrl\":\"https://example.com/phone-server.apk\","
                    + "\"sha256\":\"" + sha.toUpperCase() + "\","
                    + "\"size\":135201174,"
                    + "\"notes\":\"修了小问题\\n更快了\","
                    + "\"minVersionCode\":39,"
                    + "\"extra\":{\"nested\":[1,2,{\"x\":\"y\"}]},"
                    + "\"flag\":true}";
            com.phoneserver.app.core.UpdateCore.Manifest mf =
                    com.phoneserver.app.core.UpdateCore
                            .parseManifest(json);
            check("update manifest parse full",
                    mf != null && mf.versionCode == 41
                            && mf.versionName.equals("2.6.6")
                            && mf.apkUrl.startsWith("https://")
                            && mf.sha256.equals(sha)
                            && mf.size == 135201174L
                            && mf.notes.contains("修了小问题")
                            && mf.notes.contains("\n")
                            && mf.minVersionCode == 39
                            && mf.isValid(),
                    mf == null ? "null" : mf.validate());
            com.phoneserver.app.core.UpdateCore.Manifest tolerant =
                    com.phoneserver.app.core.UpdateCore.parseManifest(
                            "\uFEFF { \"version_code\" : \"42\" ,"
                            + " \"url\" : \"https://e.com/a.apk\" ,"
                            + " \"hash\" : \"" + sha + "\" ,"
                            + " \"fileSize\" : \"1000\" } ");
            check("update manifest parse tolerant aliases",
                    tolerant != null && tolerant.versionCode == 42
                            && tolerant.versionName.equals("42")
                            && tolerant.size == 1000
                            && tolerant.isValid(),
                    tolerant == null ? "null" : tolerant.validate());
            check("update manifest parse rejects non-json",
                    com.phoneserver.app.core.UpdateCore
                            .parseManifest("hello") == null
                            && com.phoneserver.app.core.UpdateCore
                                    .parseManifest("") == null
                            && com.phoneserver.app.core.UpdateCore
                                    .parseManifest(null) == null
                            && com.phoneserver.app.core.UpdateCore
                                    .parseManifest("[1,2]") == null
                            && com.phoneserver.app.core.UpdateCore
                                    .parseManifest("{\"a\":}") == null,
                    "");
            com.phoneserver.app.core.UpdateCore.Manifest bad =
                    com.phoneserver.app.core.UpdateCore.parseManifest(
                            "{\"versionCode\":41,"
                            + "\"apkUrl\":\"http://example.com/a.apk\","
                            + "\"sha256\":\"" + sha + "\",\"size\":100}");
            check("update manifest http apk rejected",
                    bad != null && !bad.isValid()
                            && bad.validate().contains("https")
                            && com.phoneserver.app.core.UpdateCore
                                    .decide(40, bad)
                            == com.phoneserver.app.core.UpdateCore
                                    .Decision.INVALID,
                    bad == null ? "null" : bad.validate());
            com.phoneserver.app.core.UpdateCore.Manifest badSha =
                    com.phoneserver.app.core.UpdateCore.parseManifest(
                            "{\"versionCode\":41,"
                            + "\"apkUrl\":\"https://e.com/a.apk\","
                            + "\"sha256\":\"xyz\",\"size\":100}");
            com.phoneserver.app.core.UpdateCore.Manifest huge =
                    com.phoneserver.app.core.UpdateCore.parseManifest(
                            "{\"versionCode\":41,"
                            + "\"apkUrl\":\"https://e.com/a.apk\","
                            + "\"sha256\":\"" + sha + "\",\"size\":"
                            + (com.phoneserver.app.core.UpdateCore
                                    .MAX_APK_BYTES + 1) + "}");
            check("update manifest bad sha and oversize rejected",
                    badSha != null && !badSha.isValid()
                            && huge != null && !huge.isValid()
                            && huge.validate().contains("500"),
                    "");
            check("update decide up-to-date / available / forced",
                    com.phoneserver.app.core.UpdateCore.decide(41, mf)
                            == com.phoneserver.app.core.UpdateCore
                                    .Decision.UP_TO_DATE
                            && com.phoneserver.app.core.UpdateCore
                                    .decide(42, mf)
                            == com.phoneserver.app.core.UpdateCore
                                    .Decision.UP_TO_DATE
                            && com.phoneserver.app.core.UpdateCore
                                    .decide(40, mf)
                            == com.phoneserver.app.core.UpdateCore
                                    .Decision.UPDATE_AVAILABLE
                            && com.phoneserver.app.core.UpdateCore
                                    .decide(38, mf)
                            == com.phoneserver.app.core.UpdateCore
                                    .Decision.UPDATE_FORCED
                            && com.phoneserver.app.core.UpdateCore
                                    .decide(40, null)
                            == com.phoneserver.app.core.UpdateCore
                                    .Decision.INVALID,
                    "");
            check("update version name compare",
                    com.phoneserver.app.core.UpdateCore
                            .compareVersionName("2.6.5", "2.6.6") < 0
                            && com.phoneserver.app.core.UpdateCore
                                    .compareVersionName("2.10.0",
                                            "2.9.9") > 0
                            && com.phoneserver.app.core.UpdateCore
                                    .compareVersionName("2.6",
                                            "2.6.0") == 0,
                    "");
            String enc = java.net.URLEncoder.encode(
                    "https://evil.example.com/manifest.json",
                    "UTF-8");
            check("update deep link triggers check, address ignored",
                    com.phoneserver.app.core.UpdateCore
                            .isUpdateDeepLink("phoneserver://update")
                            && com.phoneserver.app.core.UpdateCore
                                    .isUpdateDeepLink(
                                            "phoneserver://update"
                                                    + "?manifest=" + enc)
                            && com.phoneserver.app.core.UpdateCore
                                    .isUpdateDeepLink(
                                            "https://phoneserver.app"
                                                    + "/update?manifest="
                                                    + enc),
                    "");
            check("update deep link rejects foreign and lookalike",
                    !com.phoneserver.app.core.UpdateCore
                            .isUpdateDeepLink(
                                    "https://evil.com/update"
                                            + "?manifest=" + enc)
                            && !com.phoneserver.app.core.UpdateCore
                                    .isUpdateDeepLink(
                                            "phoneserver://other"
                                                    + "?manifest=" + enc)
                            && !com.phoneserver.app.core.UpdateCore
                                    .isUpdateDeepLink(
                                            "phoneserver://updateevil")
                            && !com.phoneserver.app.core.UpdateCore
                                    .isUpdateDeepLink(null),
                    "");
            check("update https url validation",
                    com.phoneserver.app.core.UpdateCore
                            .isHttpsUrl("https://e.com/a.apk")
                            && !com.phoneserver.app.core.UpdateCore
                                    .isHttpsUrl("http://e.com/a.apk")
                            && com.phoneserver.app.core.UpdateCore
                                    .isHttpsUrl(
                                            "http://127.0.0.1:8080/a.apk")
                            && !com.phoneserver.app.core.UpdateCore
                                    .isHttpsUrl("https://")
                            && !com.phoneserver.app.core.UpdateCore
                                    .isHttpsUrl("https://e.com/a b.apk")
                            && !com.phoneserver.app.core.UpdateCore
                                    .isValidManifestUrl("ftp://e.com/m"),
                    "");
            check("update state machine legal path",
                    com.phoneserver.app.core.UpdateCore.canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase.IDLE,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .CHECKING)
                            && com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .CHECKING,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .AVAILABLE)
                            && com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .AVAILABLE,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .DOWNLOADING)
                            && com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .DOWNLOADING,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .VERIFYING)
                            && com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .VERIFYING,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .READY)
                            && com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .READY,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .INSTALLING),
                    "");
            check("update state machine refuses shortcuts",
                    !com.phoneserver.app.core.UpdateCore.canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase.IDLE,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .INSTALLING)
                            && !com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .DOWNLOADING,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .READY)
                            && !com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .CHECKING,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .DOWNLOADING)
                            && com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .DOWNLOADING,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .FAILED)
                            && com.phoneserver.app.core.UpdateCore
                                    .canTransition(
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .FAILED,
                            com.phoneserver.app.core.UpdateCore.Phase
                                    .DOWNLOADING),
                    "");
            check("update progress and resume decisions",
                    com.phoneserver.app.core.UpdateCore
                            .progressPercent(0, 100) == 0
                            && com.phoneserver.app.core.UpdateCore
                                    .progressPercent(50, 100) == 50
                            && com.phoneserver.app.core.UpdateCore
                                    .progressPercent(150, 100) == 100
                            && com.phoneserver.app.core.UpdateCore
                                    .progressPercent(50, 0) == -1
                            && com.phoneserver.app.core.UpdateCore
                                    .resumeDecision(0, 100)
                            == com.phoneserver.app.core.UpdateCore
                                    .Resume.FRESH
                            && com.phoneserver.app.core.UpdateCore
                                    .resumeDecision(40, 100)
                            == com.phoneserver.app.core.UpdateCore
                                    .Resume.RESUME
                            && com.phoneserver.app.core.UpdateCore
                                    .resumeDecision(100, 100)
                            == com.phoneserver.app.core.UpdateCore
                                    .Resume.VERIFY_EXISTING
                            && com.phoneserver.app.core.UpdateCore
                                    .resumeDecision(101, 100)
                            == com.phoneserver.app.core.UpdateCore
                                    .Resume.FRESH,
                    "");
            check("update address fixed built in, saved ignored",
                    com.phoneserver.app.core.UpdateCore
                            .resolveManifestUrl("")
                            .equals("https://github.com/abuduwupuer"
                                    + "/phone-server-updates/releases"
                                    + "/latest/download/manifest.json")
                            && com.phoneserver.app.core.UpdateCore
                                    .resolveManifestUrl(null)
                                    .equals(com.phoneserver.app.core
                                            .UpdateCore
                                            .DEFAULT_MANIFEST_URL)
                            && com.phoneserver.app.core.UpdateCore
                                    .resolveManifestUrl(
                                            " https://evil.example.com"
                                                    + "/m.json ")
                                    .equals(com.phoneserver.app.core
                                            .UpdateCore
                                            .DEFAULT_MANIFEST_URL)
                            && com.phoneserver.app.core.UpdateCore
                                    .isValidManifestUrl(
                                            com.phoneserver.app.core
                                                    .UpdateCore
                                                    .DEFAULT_MANIFEST_URL),
                    "");
            long nowMs = 1_700_000_000_000L;
            check("update auto check daily gate",
                    com.phoneserver.app.core.UpdateCore.autoCheckDue(
                            true, true, 0, nowMs)
                            && !com.phoneserver.app.core.UpdateCore
                                    .autoCheckDue(true, true,
                                            nowMs - 1000, nowMs)
                            && com.phoneserver.app.core.UpdateCore
                                    .autoCheckDue(true, true,
                                            nowMs - 25L * 3600_000,
                                            nowMs)
                            && !com.phoneserver.app.core.UpdateCore
                                    .autoCheckDue(false, true, 0, nowMs)
                            && !com.phoneserver.app.core.UpdateCore
                                    .autoCheckDue(true, false, 0, nowMs),
                    "");
            check("update size format",
                    com.phoneserver.app.core.UpdateCore
                            .formatSize(512).equals("512 B")
                            && com.phoneserver.app.core.UpdateCore
                                    .formatSize(135201174)
                                    .equals("129 MB")
                            && com.phoneserver.app.core.UpdateCore
                                    .formatSize(1536).equals("1.5 KB"),
                    com.phoneserver.app.core.UpdateCore
                            .formatSize(135201174));
            String updateBanned = null;
            for (String s : com.phoneserver.app.core.UpdateCore
                    .allCopy()) {
                String hit = EasyCore.bannedTermIn(s);
                if (hit != null) {
                    updateBanned = hit + " in: " + s;
                    break;
                }
            }
            check("update copy has no banned terms",
                    updateBanned == null, String.valueOf(updateBanned));
            String mainSrcU = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            String manifestU = Files.readString(Path.of(
                    "app/src/main/AndroidManifest.xml"),
                    StandardCharsets.UTF_8);
            String mgrSrc = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "UpdateManager.java"),
                    StandardCharsets.UTF_8);
            int ebU = mainSrcU.indexOf("EASY-UI-BEGIN");
            int eeU = mainSrcU.indexOf("EASY-UI-END");
            String easyBlockU = mainSrcU.substring(ebU, eeU);
            check("update entries wired easy + manifest + verify",
                    easyBlockU.contains("\"软件更新\"")
                            && easyBlockU.contains("\"检查更新\"")
                            && easyBlockU.contains("buildUpdateCard(root)")
                            && EasyCore.bannedTermIn(easyBlockU) == null
                            && manifestU.contains(
                                    "android:versionName=\"4.2.1\"")
                            && manifestU.contains(
                                    "android:versionCode=\"90\"")
                            && manifestU.contains(
                                    "REQUEST_INSTALL_PACKAGES")
                            && manifestU.contains(
                                    "android:scheme=\"phoneserver\"")
                            && manifestU.contains("UpdateFileProvider")
                            && mgrSrc.contains("sha256Hex")
                            && mgrSrc.contains("certDigest")
                            && mgrSrc.contains("canRequestPackageInstalls")
                            && mgrSrc.contains("snapshotBeforeUpdate")
                            && mgrSrc.contains("\"Range\""),
                    String.valueOf(EasyCore.bannedTermIn(easyBlockU)));
        }


        // ---- v2.6.6 beginner shop-opening guide ----
        {
            com.phoneserver.app.core.GuideCore.Facts gf =
                    new com.phoneserver.app.core.GuideCore.Facts();
            com.phoneserver.app.core.GuideCore.State gs =
                    new com.phoneserver.app.core.GuideCore.State();
            check("guide step order and count",
                    com.phoneserver.app.core.GuideCore.STEPS.length == 13
                            && gs.workStepCount() == 12
                            && com.phoneserver.app.core.GuideCore
                                    .STEPS[0] == com.phoneserver.app
                                    .core.GuideCore.Step.SOURCE
                            && com.phoneserver.app.core.GuideCore
                                    .STEPS[1] == com.phoneserver.app
                                    .core.GuideCore.Step.DOMAIN
                            && com.phoneserver.app.core.GuideCore
                                    .STEPS[2] == com.phoneserver.app
                                    .core.GuideCore.Step.START
                            && com.phoneserver.app.core.GuideCore
                                    .STEPS[10] == com.phoneserver.app
                                    .core.GuideCore.Step.PAY_QR
                            && com.phoneserver.app.core.GuideCore
                                    .STEPS[12] == com.phoneserver.app
                                    .core.GuideCore.Step.DONE
                            && com.phoneserver.app.core.GuideCore
                                    .Step.SOURCE.title.contains("源码")
                            && com.phoneserver.app.core.GuideCore
                                    .Step.PAY_QR.title.contains("收款码"),
                    "");
            check("guide fresh state starts at source",
                    gs.nextUnsettled(0, gf) == 0
                            && gs.settledCount(gf) == 0
                            && gs.progressText(gf).equals("已完成 0/12 步"),
                    gs.progressText(gf));
            // Auto-done from real state skips settled steps.
            gf.hasSite = true;
            gf.running = true;
            gf.setupDone = new boolean[]{true, true, false, false,
                    false, false};
            check("guide auto-done skips settled",
                    com.phoneserver.app.core.GuideCore.autoDone(
                            com.phoneserver.app.core.GuideCore
                                    .Step.SOURCE, gf)
                            && com.phoneserver.app.core.GuideCore
                                    .autoDone(com.phoneserver.app.core
                                            .GuideCore.Step.START, gf)
                            && !com.phoneserver.app.core.GuideCore
                                    .autoDone(com.phoneserver.app.core
                                            .GuideCore.Step.DOMAIN, gf)
                            && gs.nextUnsettled(0, gf) == 1
                            && gs.settledCount(gf) == 4,
                    String.valueOf(gs.nextUnsettled(0, gf)));
            // Branch: no domain -> complete by decision, advance.
            gs.index = 1;
            gs.completeCurrent(gf);
            check("guide complete advances past settled",
                    gs.index == 5
                            && gs.done.contains(com.phoneserver.app
                                    .core.GuideCore.Step.DOMAIN),
                    String.valueOf(gs.index));
            // Skip + back + resume serialisation round-trip.
            gs.skipCurrent(gf);
            check("guide skip advances",
                    gs.index == 6 && gs.skipped.contains(
                            com.phoneserver.app.core.GuideCore.Step
                                    .SETUP_PAY_LISTENER),
                    String.valueOf(gs.index));
            gs.back();
            check("guide back one screen", gs.index == 5,
                    String.valueOf(gs.index));
            com.phoneserver.app.core.GuideCore.State resumed =
                    com.phoneserver.app.core.GuideCore.State.decode(
                            gs.index, gs.encodeDone(),
                            gs.encodeSkipped(), gs.finished);
            check("guide resume round-trip",
                    resumed.index == 5
                            && resumed.done.equals(gs.done)
                            && resumed.skipped.equals(gs.skipped)
                            && !resumed.finished,
                    resumed.encodeDone() + "/" + resumed.encodeSkipped());
            com.phoneserver.app.core.GuideCore.State corrupt =
                    com.phoneserver.app.core.GuideCore.State.decode(
                            999, "SOURCE,BOGUS,DONE", "DOMAIN,SOURCE",
                            true);
            check("guide corrupt state sanitised",
                    corrupt.index == 12
                            && corrupt.done.size() == 1
                            && corrupt.skipped.size() == 1
                            && corrupt.finished,
                    corrupt.encodeDone() + "/"
                            + corrupt.encodeSkipped());
            // Finish: everything settled lands on DONE.
            com.phoneserver.app.core.GuideCore.Facts all =
                    new com.phoneserver.app.core.GuideCore.Facts();
            all.hasSite = all.hasDomain = all.running = true;
            all.setupDone = new boolean[]{true, true, true, true,
                    true, true};
            all.publicOn = all.adminReady = all.hasQr = true;
            all.payEnabled = all.hasBackup = true;
            com.phoneserver.app.core.GuideCore.State fin =
                    new com.phoneserver.app.core.GuideCore.State();
            fin.index = fin.nextUnsettled(0, all);
            check("guide all settled lands on done",
                    fin.index == 12 && fin.settledCount(all) == 12
                            && com.phoneserver.app.core.GuideCore
                                    .summaryLines(all,
                                            "https://x.example", "商城")
                                    .size() == 6,
                    String.valueOf(fin.index));
            fin.restart();
            check("guide restart clears",
                    fin.index == 0 && fin.done.isEmpty()
                            && fin.skipped.isEmpty() && !fin.finished,
                    "");
            String guideBanned = null;
            for (String str : com.phoneserver.app.core.GuideCore
                    .allCopy()) {
                String hit = EasyCore.bannedTermIn(str);
                if (hit != null) {
                    guideBanned = hit + " in: " + str;
                    break;
                }
            }
            check("guide copy has no banned terms",
                    guideBanned == null, String.valueOf(guideBanned));
            String mainSrcG = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            int ebG = mainSrcG.indexOf("EASY-UI-BEGIN");
            int eeG = mainSrcG.indexOf("EASY-UI-END");
            String easyBlockG = mainSrcG.substring(ebG, eeG);
            check("guide entries wired + template bundled",
                    easyBlockG.contains("\"新手开店向导\"")
                            && easyBlockG.contains("buildGuideCard(root)")
                            && easyBlockG.contains("openGuide()")
                            && easyBlockG.contains("maybePromptGuide()")
                            && easyBlockG.contains(
                                    "templates/faka-app-ready.zip")
                            && easyBlockG.contains("renderGuideIntro")
                            && EasyCore.bannedTermIn(easyBlockG) == null
                            && Files.exists(Path.of(
                                    "app/src/main/assets/templates/"
                                            + "faka-app-ready.zip")),
                    String.valueOf(EasyCore.bannedTermIn(easyBlockG)));
        }

        // ---- v2.7: four-tab IA, no feature lost, no dup entries ----
        {
            String main = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            String tools = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/ToolsUi.java"),
                    StandardCharsets.UTF_8);
            String all = main + tools + Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/DatabaseUi.java"),
                    StandardCharsets.UTF_8) + Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/DomainUi.java"),
                    StandardCharsets.UTF_8);
            String[] features = {"上传源码 zip", "进入网站后台",
                    "看数据库", "备份 / 恢复", "固定网址（域名）",
                    "收款中心", "PHP 版本", "Java 网站", "服务器引擎",
                    "传文件（FTP）", "代码编辑器", "Composer",
                    "发邮件（SMTP）", "浏览器管理页", "监控记录（运行日志）",
                    "软件更新", "检查更新", "稳定运行检查", "通知开关",
                    "新手开店向导", "常见问题", "关于", "高级设置",
                    "数据库（MySQL", "多个网站同时开"};
            StringBuilder missing = new StringBuilder();
            for (String f : features) {
                if (!all.contains(f)) missing.append(f).append(" ");
            }
            check("v2.7 feature inventory complete",
                    missing.length() == 0, missing.toString());
            int homeStart = main.indexOf("buildEasyHomePanel");
            int homeEnd = main.indexOf("buildEasySitesPanel");
            String home = main.substring(homeStart, homeEnd);
            check("v2.7 update only in mine, not home",
                    !home.contains("buildUpdateCard")
                            && main.indexOf("buildUpdateCard(root)")
                                    == main.lastIndexOf(
                                            "buildUpdateCard(root)"),
                    "");
            check("v2.7 no mode switch copy",
                    !main.contains("简易模式")
                            && !main.contains("打开高级功能"), "");
        }

        // ---- v2.8.0: dashboard formatting (DashboardCore) ----
        {
            check("dashboard uptime boundaries",
                    com.phoneserver.app.core.DashboardCore
                            .formatUptimeSec(-1).equals("—")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(0)
                                    .equals("不到 1 分钟")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(59)
                                    .equals("不到 1 分钟")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(60)
                                    .equals("1 分钟")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(45 * 60)
                                    .equals("45 分钟")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(3600)
                                    .equals("1 小时")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(3 * 3600 + 12 * 60)
                                    .equals("3 小时 12 分钟")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(86400)
                                    .equals("1 天")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatUptimeSec(2 * 86400 + 5 * 3600)
                                    .equals("2 天 5 小时"),
                    com.phoneserver.app.core.DashboardCore
                            .formatUptimeSec(2 * 86400 + 5 * 3600));
            check("dashboard bytes boundaries",
                    com.phoneserver.app.core.DashboardCore
                            .formatBytes(-1).equals("—")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatBytes(0).equals("0 B")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatBytes(1023).equals("1023 B")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatBytes(1024).equals("1 KB")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatBytes(1536).equals("1.5 KB")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatBytes(20L * 1024 * 1024)
                                    .equals("20 MB")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatBytes(3L * 1024 * 1024 * 1024)
                                    .equals("3 GB"),
                    com.phoneserver.app.core.DashboardCore
                            .formatBytes(1536));
            check("dashboard money cents to yuan",
                    com.phoneserver.app.core.DashboardCore
                            .formatMoneyCents(0).equals("¥0.00")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatMoneyCents(5).equals("¥0.05")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatMoneyCents(3650)
                                    .equals("¥36.50")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatMoneyCents(100000)
                                    .equals("¥1000.00")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatMoneyCents(-300)
                                    .equals("-¥3.00"),
                    com.phoneserver.app.core.DashboardCore
                            .formatMoneyCents(3650));
            check("v4.1.2 header pay cell state + note text",
                    com.phoneserver.app.core.DashboardCore
                            .LABEL_HEAD_PAY.equals("收款系统")
                            && com.phoneserver.app.core.DashboardCore
                                    .headPayStateText(false, true, true)
                                    .equals("未开启")
                            && com.phoneserver.app.core.DashboardCore
                                    .headPayStateText(true, false, true)
                                    .equals("未授权")
                            && com.phoneserver.app.core.DashboardCore
                                    .headPayStateText(true, true, false)
                                    .equals("监听未连")
                            && com.phoneserver.app.core.DashboardCore
                                    .headPayStateText(true, true, true)
                                    .equals("监听正常")
                            && com.phoneserver.app.core.DashboardCore
                                    .headPayNoteText(3650, 3, 0)
                                    .equals("今日 ¥36.50 · 3 笔")
                            && com.phoneserver.app.core.DashboardCore
                                    .headPayNoteText(0, 0, 0)
                                    .equals("今日 ¥0.00 · 0 笔")
                            && com.phoneserver.app.core.DashboardCore
                                    .headPayNoteText(3650, 3, 2)
                                    .equals("待处理 2 笔"),
                    com.phoneserver.app.core.DashboardCore
                            .headPayNoteText(3650, 3, 0));
            check("dashboard latency rating boundaries",
                    com.phoneserver.app.core.DashboardCore
                            .latencyRating(-1).equals("—")
                            && com.phoneserver.app.core.DashboardCore
                                    .latencyRating(0).equals("很快")
                            && com.phoneserver.app.core.DashboardCore
                                    .latencyRating(300).equals("很快")
                            && com.phoneserver.app.core.DashboardCore
                                    .latencyRating(301).equals("正常")
                            && com.phoneserver.app.core.DashboardCore
                                    .latencyRating(800).equals("正常")
                            && com.phoneserver.app.core.DashboardCore
                                    .latencyRating(801).equals("偏慢")
                            && com.phoneserver.app.core.DashboardCore
                                    .latencyRating(2000).equals("偏慢")
                            && com.phoneserver.app.core.DashboardCore
                                    .latencyRating(2001).equals("很慢")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatLatency(-1).equals("—")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatLatency(210)
                                    .equals("210 毫秒")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatLatency(2460)
                                    .equals("2.5 秒"),
                    com.phoneserver.app.core.DashboardCore
                            .formatLatency(210));
            check("dashboard battery + memory percent",
                    com.phoneserver.app.core.DashboardCore
                            .batteryText(-1, false).equals("—")
                            && com.phoneserver.app.core.DashboardCore
                                    .batteryText(0, false).equals("0%")
                            && com.phoneserver.app.core.DashboardCore
                                    .batteryText(85, true)
                                    .equals("85% · 充电中")
                            && com.phoneserver.app.core.DashboardCore
                                    .batteryText(120, false)
                                    .equals("100%")
                            && com.phoneserver.app.core.DashboardCore
                                    .percentOf(1, 0) == -1
                            && com.phoneserver.app.core.DashboardCore
                                    .percentOf(-1, 100) == -1
                            && com.phoneserver.app.core.DashboardCore
                                    .percentOf(0, 100) == 0
                            && com.phoneserver.app.core.DashboardCore
                                    .percentOf(62, 100) == 62
                            && com.phoneserver.app.core.DashboardCore
                                    .percentOf(150, 100) == 100
                            && com.phoneserver.app.core.DashboardCore
                                    .memoryText(-1, -1).equals("—")
                            && com.phoneserver.app.core.DashboardCore
                                    .memoryText(62, 100).equals("62%")
                            && com.phoneserver.app.core.DashboardCore
                                    .memoryDetailText(-1, -1)
                                    .equals("已用 — / 共 —"),
                    com.phoneserver.app.core.DashboardCore
                            .memoryDetailText(1200L * 1024 * 1024,
                                    2L * 1024 * 1024 * 1024));
            check("dashboard count wan formatting",
                    com.phoneserver.app.core.DashboardCore
                            .formatCount(-1).equals("—")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatCount(0).equals("0")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatCount(9999).equals("9999")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatCount(10000).equals("1万")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatCount(12345).equals("1.2万")
                            && com.phoneserver.app.core.DashboardCore
                                    .formatCount(1_000_000)
                                    .equals("100万"),
                    com.phoneserver.app.core.DashboardCore
                            .formatCount(12345));
            // 今日小结: full data, zeros are real, missing omitted.
            check("dashboard today summary full",
                    com.phoneserver.app.core.DashboardCore
                            .todaySummary(128, 3650, 210)
                            .equals("今天已有 128 次外部访问，自动确认收款 ¥36.50，"
                                    + "打开速度很快（延迟约 210 毫秒）。"),
                    com.phoneserver.app.core.DashboardCore
                            .todaySummary(128, 3650, 210));
            check("dashboard today summary zeros + missing omitted",
                    com.phoneserver.app.core.DashboardCore
                            .todaySummary(0, 0, -1)
                            .equals("今天还没有外部访问，还没自动确认收款。")
                            && com.phoneserver.app.core.DashboardCore
                                    .todaySummary(-1, 1200, -1)
                                    .equals("今天自动确认收款 ¥12.00。")
                            && com.phoneserver.app.core.DashboardCore
                                    .todaySummary(50, -1, -1)
                                    .equals("今天已有 50 次外部访问。")
                            && com.phoneserver.app.core.DashboardCore
                                    .todaySummary(-1, -1, 900)
                                    .equals("今天打开速度偏慢"
                                            + "（延迟约 900 毫秒）。")
                            && com.phoneserver.app.core.DashboardCore
                                    .todaySummary(-1, -1, -1)
                                    .contains("还没出来"),
                    com.phoneserver.app.core.DashboardCore
                            .todaySummary(-1, -1, -1));
            String dashBanned = null;
            for (String copy : com.phoneserver.app.core.DashboardCore
                    .allCopy()) {
                String hit = EasyCore.bannedTermIn(copy);
                if (hit != null) dashBanned = hit;
            }
            check("dashboard copy has no banned terms",
                    dashBanned == null, String.valueOf(dashBanned));
        }

        // ---- v2.8 workbench; v2.9.1 ads removed + compact ----
        {
            String main28 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/MainActivity.java"),
                    StandardCharsets.UTF_8);
            int eb28 = main28.indexOf("EASY-UI-BEGIN");
            int ee28 = main28.indexOf("EASY-UI-END");
            String easy28 = main28.substring(eb28, ee28);
            check("workbench wired, ads fully removed, no jargon",
                    easy28.contains("服务器工作台")
                            && easy28.contains("快捷操作")
                            && easy28.contains("buildDashboard(root)")
                            && easy28.contains("buildQuickGrid(root)")
                            && !main28.contains("广告")
                            && !main28.contains("AdManager")
                            && !main28.contains("ad.json")
                            && EasyCore.bannedTermIn(easy28) == null,
                    String.valueOf(EasyCore.bannedTermIn(easy28)));
            // v3.4.11: quick grid ordered by use, upload first.
            int qUp = easy28.indexOf("\"上传源码\", \"启动网站\"");
            check("quick grid upload first, usage order",
                    qUp >= 0
                            && easy28.indexOf("\"打开网站\"", qUp) > qUp
                            && easy28.indexOf("\"进入后台\"", qUp)
                                    > easy28.indexOf("\"打开网站\"", qUp)
                            && easy28.indexOf("\"备份恢复\"", qUp)
                                    > easy28.indexOf("\"收款中心\"", qUp)
                            && easy28.contains("case 8: openInBrowser()")
                            && easy28.contains("case 9: togglePublicAccess()"),
                    String.valueOf(qUp));
            check("small tabs group every page, last one remembered",
                    java.util.Arrays.equals(
                            com.phoneserver.app.core.SubTabCore
                                    .labels(EasyCore.TAB_HOME),
                            new String[]{"工作台", "网址", "向导"})
                            && java.util.Arrays.equals(
                                    com.phoneserver.app.core.SubTabCore
                                            .labels(EasyCore.TAB_MY_SITES),
                                    new String[]{"我的网站", "数据库",
                                            "域名", "备份"})
                            && java.util.Arrays.equals(
                                    com.phoneserver.app.core.SubTabCore
                                            .labels(EasyCore.TAB_MONITOR),
                                    new String[]{"概览", "运行环境",
                                            "文件", "监控记录"})
                            && com.phoneserver.app.core.SubTabCore
                                            .labels(EasyCore.TAB_PAY)
                                            .length == 0
                            && java.util.Arrays.equals(
                                    com.phoneserver.app.core.SubTabCore
                                            .labels(EasyCore.TAB_MINE),
                                    new String[]{"常用", "检查", "外观",
                                            "帮助", "关于"})
                            && com.phoneserver.app.core.SubTabCore
                                    .clamp(EasyCore.TAB_HOME, 99) == 0
                            && com.phoneserver.app.core.SubTabCore
                                    .clamp(EasyCore.TAB_MONITOR, 2) == 2
                            && !com.phoneserver.app.core.SubTabCore
                                    .prefKey(EasyCore.TAB_HOME).equals(
                                            com.phoneserver.app.core
                                                    .SubTabCore.prefKey(
                                                            EasyCore.TAB_MINE))
                            && main28.contains("buildSubTabBars(outer)")
                            && main28.contains("registerPanelSubTabs(idx)")
                            && main28.contains("applySubTabs(idx)")
                            && !main28.contains("buildFeatureSearch")
                            && !main28.contains("collapseWhole"),
                    "subtabs");
            check("v4.1 workbench/pay/monitor/appearance wired",
                    main28.contains("Phone Server")
                            && main28.contains("ServerVisualView")
                            && main28.contains("buildPayPanel")
                            && main28.contains("buildMonitorPanel")
                            && main28.contains("buildAppearanceCard")
                            && main28.contains("buildSitesOverview(root)")
                            && main28.contains("buildPayOverview(root)")
                            && main28.contains("buildAiOverview(root)")
                            && main28.contains("暂不可用")
                            && main28.contains("quick_group_open_")
                            && main28.contains("ICON_WALLET")
                            && main28.contains("ICON_ACTIVITY"),
                    "v41wiring");
        }

        // ---- v2.9.0: local account (AccountCore) ----
        {
            com.phoneserver.app.core.AccountCore.Account acc =
                    new com.phoneserver.app.core.AccountCore.Account();
            acc.nickname = "小布\t店主";
            acc.account = "xiaobu";
            acc.contact = "13800000000";
            acc.passwordRecord = com.phoneserver.app.core.AccountCore
                    .hashSecret("secret123");
            acc.recoveryQuestion =
                    com.phoneserver.app.core.AccountCore
                            .RECOVERY_QUESTIONS[0];
            acc.recoveryRecord = com.phoneserver.app.core.AccountCore
                    .hashSecret(com.phoneserver.app.core.AccountCore
                            .normalizeAnswer(" 乌鲁木齐 "));
            acc.createdAt = 1766620800000L;
            String raw = com.phoneserver.app.core.AccountCore
                    .serialize(acc);
            com.phoneserver.app.core.AccountCore.Account back =
                    com.phoneserver.app.core.AccountCore.parse(raw);
            check("account hash verify + record round trip, no plaintext",
                    back != null
                            && back.nickname.equals("小布\t店主")
                            && back.account.equals("xiaobu")
                            && com.phoneserver.app.core.AccountCore
                                    .verifySecret("secret123",
                                            back.passwordRecord)
                            && !com.phoneserver.app.core.AccountCore
                                    .verifySecret("secret124",
                                            back.passwordRecord)
                            && com.phoneserver.app.core.AccountCore
                                    .verifySecret("乌鲁木齐",
                                            back.recoveryRecord)
                            && !raw.contains("secret123")
                            && acc.passwordRecord.startsWith("pbkdf2$")
                            && com.phoneserver.app.core.AccountCore
                                    .parse("garbage") == null
                            && com.phoneserver.app.core.AccountCore
                                    .parse("") == null,
                    raw);
            check("account register validation",
                    com.phoneserver.app.core.AccountCore.validateRegister(
                            "小布", "xiaobu", "secret123", "secret123",
                            "", "问题？", "答案").isEmpty()
                            && !com.phoneserver.app.core.AccountCore
                                    .validateRegister("", "xiaobu",
                                            "secret123", "secret123",
                                            "", "问题？", "答案").isEmpty()
                            && !com.phoneserver.app.core.AccountCore
                                    .validateRegister("小布", "小布账号",
                                            "secret123", "secret123",
                                            "", "问题？", "答案").isEmpty()
                            && !com.phoneserver.app.core.AccountCore
                                    .validateRegister("小布", "xiaobu",
                                            "12345", "12345",
                                            "", "问题？", "答案").isEmpty()
                            && !com.phoneserver.app.core.AccountCore
                                    .validateRegister("小布", "xiaobu",
                                            "secret123", "secret124",
                                            "", "问题？", "答案").isEmpty()
                            && !com.phoneserver.app.core.AccountCore
                                    .validateRegister("小布", "xiaobu",
                                            "secret123", "secret123",
                                            "not-a-phone", "问题？",
                                            "答案").isEmpty()
                            && com.phoneserver.app.core.AccountCore
                                    .validateContact("a@b.com").isEmpty()
                            && !com.phoneserver.app.core.AccountCore
                                    .validateRegister("小布", "xiaobu",
                                            "secret123", "secret123",
                                            "", "问题？", "答").isEmpty(),
                    "validation");
            long now29 = 1766620800000L;
            String session = com.phoneserver.app.core.AccountCore
                    .sessionRecord(com.phoneserver.app.core.AccountCore
                            .newSessionToken(), now29);
            check("account lockout + session expiry",
                    com.phoneserver.app.core.AccountCore.lockedForMs(
                            4, now29, now29) == 0
                            && com.phoneserver.app.core.AccountCore
                                    .lockedForMs(5, now29, now29) > 0
                            && com.phoneserver.app.core.AccountCore
                                    .lockedForMs(5, now29,
                                            now29 + 61_000) == 0
                            && com.phoneserver.app.core.AccountCore
                                    .sessionValid(session, now29 + 1000)
                            && !com.phoneserver.app.core.AccountCore
                                    .sessionValid(session, now29
                                            + com.phoneserver.app.core
                                                    .AccountCore.SESSION_MS
                                            + 1000)
                            && !com.phoneserver.app.core.AccountCore
                                    .sessionValid("junk", now29),
                    session);
            String main29 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/MainActivity.java"),
                    StandardCharsets.UTF_8);
            String mgr29 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/AccountManager.java"),
                    StandardCharsets.UTF_8);
            String ui29 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/AccountUi.java"),
                    StandardCharsets.UTF_8);
            int eb29 = main29.indexOf("EASY-UI-BEGIN");
            int ee29 = main29.indexOf("EASY-UI-END");
            String easy29 = main29.substring(eb29, ee29);
            String accountBanned = null;
            for (String copy : com.phoneserver.app.core.AccountCore
                    .allCopy()) {
                String hit = EasyCore.bannedTermIn(copy);
                if (hit != null) accountBanned = hit;
            }
            check("v2.9.1 no forced login, optional app lock wired",
                    main29.contains("AccountManager.needsUnlock(this)")
                            && !main29.contains("isLoggedIn(this)) {\n            postLoginInit")
                            && easy29.contains("buildAccountCard(root)")
                            && easy29.contains("应用锁（可选）")
                            && easy29.contains("开启应用锁")
                            && easy29.contains("删除本地账号")
                            && easy29.contains("buildMoveCard(root)")
                            && easy29.contains("换手机搬家")
                            && easy29.contains("从旧手机导入")
                            && !easy29.contains("退出登录")
                            && mgr29.contains("SecureStore")
                            && mgr29.contains("hashSecret")
                            && mgr29.contains("appLockEnabled")
                            && mgr29.contains("deleteAccount")
                            && !mgr29.contains("appendLog")
                            && ui29.contains("解锁")
                            && ui29.contains("忘记密码")
                            && !ui29.contains("注册并进入")
                            && accountBanned == null
                            && EasyCore.bannedTermIn(easy29) == null,
                    String.valueOf(accountBanned) + "/"
                            + EasyCore.bannedTermIn(easy29));
        }

        // ---- v2.9.1: move pack round trip + wrong password ----
        {
            java.io.File dir = Files.createTempDirectory("move-test")
                    .toFile();
            // Two fake whole-site backups via real SiteStore export.
            SiteStore storeA = new SiteStore(new java.io.File(dir, "a"));
            ByteArrayOutputStream shopZip = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(shopZip)) {
                add(z, "index.html", "<h1>shop</h1>");
                add(z, "data-note.txt", "orders-here");
            }
            SiteStore.ImportResult impMove = storeA.importZip(
                    new ByteArrayInputStream(shopZip.toByteArray()),
                    "shop.zip", null);
            java.io.File siteZip = new java.io.File(dir, "site.zip");
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(siteZip)) {
                storeA.exportSiteZip(impMove.site, os);
            }
            com.phoneserver.app.core.MigrationCore.SitePack pack =
                    new com.phoneserver.app.core.MigrationCore.SitePack();
            pack.siteId = impMove.site.id;
            pack.siteName = impMove.site.name;
            pack.backupZip = siteZip;
            java.util.Properties settings = new java.util.Properties();
            settings.setProperty("currentSiteId", impMove.site.id);
            settings.setProperty("pref.port", "Integer:9090");
            java.io.File qrMove = new java.io.File(dir, "wechat.png");
            Files.write(qrMove.toPath(), new byte[]{1, 2, 3});
            for (String pw : new String[]{"", "move-pass-1"}) {
                java.io.File packFile = new java.io.File(dir,
                        pw.isEmpty() ? "move.zip" : "move.psmove");
                try (java.io.OutputStream os =
                             new java.io.FileOutputStream(packFile)) {
                    com.phoneserver.app.core.MigrationCore.pack(os,
                            java.util.List.of(pack), settings,
                            java.util.List.of(qrMove), "2.9.1",
                            1766620800000L, pw);
                }
                boolean enc = com.phoneserver.app.core.MigrationCore
                        .isEncrypted(packFile);
                java.io.File unpacked = new java.io.File(dir,
                        "unpacked-" + (pw.isEmpty() ? "plain" : "enc")
                                + ".zip");
                com.phoneserver.app.core.MigrationCore.unpackToZip(
                        packFile, pw, unpacked);
                com.phoneserver.app.core.MigrationCore.Preview pv =
                        com.phoneserver.app.core.MigrationCore.inspect(
                                unpacked, enc);
                java.io.File inner = new java.io.File(dir,
                        "inner-" + (pw.isEmpty() ? "plain" : "enc")
                                + ".zip");
                com.phoneserver.app.core.MigrationCore.extractSiteZip(
                        unpacked, impMove.site.id, inner);
                SiteStore storeB = new SiteStore(new java.io.File(dir,
                        "b-" + (pw.isEmpty() ? "plain" : "enc")));
                SiteStore.RestoreResult restoredMove =
                        storeB.restoreBackupZip(inner, null);
                java.io.File qrOut = new java.io.File(dir,
                        "qr-" + (pw.isEmpty() ? "plain" : "enc"));
                int qrWritten = com.phoneserver.app.core.MigrationCore
                        .extractPayQr(unpacked, qrOut);
                check("move pack round trip "
                                + (pw.isEmpty() ? "plain" : "encrypted"),
                        enc == !pw.isEmpty()
                                && pv.siteIds.equals(
                                        java.util.List.of(impMove.site.id))
                                && "Integer:9090".equals(pv.settings
                                        .getProperty("pref.port"))
                                && restoredMove.site != null
                                && new java.io.File(restoredMove.site.filesDir,
                                        "index.html").isFile()
                                && qrWritten == 1
                                && new java.io.File(qrOut,
                                        "wechat.png").isFile(),
                        pv.siteNames.toString());
            }
            boolean wrongRejected = false;
            try {
                com.phoneserver.app.core.MigrationCore.unpackToZip(
                        new java.io.File(dir, "move.psmove"),
                        "wrong-pass", new java.io.File(dir, "bad.zip"));
            } catch (java.io.IOException e) {
                wrongRejected = e.getMessage().contains("搬家密码不对");
            }
            boolean faqOk = false;
            for (EasyCore.Faq f : EasyCore.FAQS) {
                if (f.question.contains("换手机")) {
                    faqOk = f.answer.contains("换手机搬家")
                            && f.answer.contains("没有云账号");
                }
            }
            check("move pack wrong password rejected + faq honest",
                    wrongRejected && faqOk
                            && EasyCore.bannedTermIn(
                                    com.phoneserver.app.core
                                            .MigrationCore.moveNote())
                                    == null,
                    "wrongRejected=" + wrongRejected);
        }

        // ---- v4.1.6: move pack big/fast/stable ----
        {
            // Limits: no small fixed cap; judged by free space.
            check("v4.1.6 import ceilings are GB-scale, not 5MB",
                    SiteStore.MAX_TOTAL_UNCOMPRESSED
                            >= 2L * 1024 * 1024 * 1024
                            && SiteStore.MAX_SINGLE_FILE
                            >= 1024L * 1024 * 1024
                            && com.phoneserver.app.core.MigrationCore
                                    .MAX_PACK_UNCOMPRESSED
                            >= 2L * 1024 * 1024 * 1024
                            && SiteStore.MAX_ENTRIES >= 50000,
                    "ceilings");
            check("v4.1.6 progress percent + space shortfall plain",
                    com.phoneserver.app.core.BackupCore
                                    .progressPercent(50, 200) == 25
                            && com.phoneserver.app.core.BackupCore
                                    .progressPercent(999, 200) == 100
                            && com.phoneserver.app.core.BackupCore
                                    .progressPercent(5, 0) == -1
                            && com.phoneserver.app.core.BackupCore
                                    .spaceShortfall(100, 10L << 30)
                                    == null
                            && com.phoneserver.app.core.BackupCore
                                    .spaceShortfall(10L << 30, 1L << 30)
                                    .contains("还差")
                            && com.phoneserver.app.core.BackupCore
                                    .isAlreadyCompressed("a/b.zip")
                            && com.phoneserver.app.core.BackupCore
                                    .isAlreadyCompressed("x.JPG")
                            && !com.phoneserver.app.core.BackupCore
                                    .isAlreadyCompressed("index.php"),
                    "helpers");
            java.io.File dir416 = Files.createTempDirectory("move416")
                    .toFile();
            SiteStore store416 = new SiteStore(
                    new java.io.File(dir416, "a"));
            ByteArrayOutputStream bigZip = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(bigZip)) {
                add(z, "index.html", "<h1>big shop</h1>");
                // 12 MB incompressible file: far past any 5 MB cap.
                z.putNextEntry(new ZipEntry("big.bin"));
                java.util.Random rnd = new java.util.Random(42);
                byte[] chunk = new byte[65536];
                for (int i = 0; i < 192; i++) {
                    rnd.nextBytes(chunk);
                    z.write(chunk);
                }
                z.closeEntry();
            }
            SiteStore.ImportResult imp416 = store416.importZip(
                    new ByteArrayInputStream(bigZip.toByteArray()),
                    "big.zip", null);
            java.io.File siteZip416 = new java.io.File(dir416,
                    "site.zip");
            long[] seenDone = {0};
            com.phoneserver.app.core.BackupCore.Progress prog416 =
                    (stage, done, total) -> {
                        if (done > seenDone[0]) seenDone[0] = done;
                    };
            com.phoneserver.app.core.BackupCore.ExportOptions opt416 =
                    new com.phoneserver.app.core.BackupCore
                            .ExportOptions();
            opt416.progress = prog416;
            opt416.progressTotalBytes = 12L * 1024 * 1024;
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(siteZip416)) {
                store416.exportSiteZip(imp416.site, os, opt416);
            }
            com.phoneserver.app.core.MigrationCore.SitePack pack416 =
                    new com.phoneserver.app.core.MigrationCore
                            .SitePack();
            pack416.siteId = imp416.site.id;
            pack416.siteName = imp416.site.name;
            pack416.backupZip = siteZip416;
            java.io.File pack416File = new java.io.File(dir416,
                    "move416.zip");
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(pack416File)) {
                com.phoneserver.app.core.MigrationCore.pack(os,
                        java.util.List.of(pack416),
                        new java.util.Properties(), java.util.List.of(),
                        "4.1.6", 1766620800000L, "", prog416);
            }
            com.phoneserver.app.core.MigrationCore.Preview pv416 =
                    com.phoneserver.app.core.MigrationCore.inspect(
                            pack416File, false,
                            com.phoneserver.app.core.MigrationCore
                                    .MAX_PACK_UNCOMPRESSED, prog416);
            java.io.File inner416 = new java.io.File(dir416,
                    "inner.zip");
            com.phoneserver.app.core.MigrationCore.extractSiteZip(
                    pack416File, imp416.site.id, inner416);
            SiteStore store416b = new SiteStore(
                    new java.io.File(dir416, "b"));
            SiteStore.RestoreResult restored416 =
                    store416b.restoreBackupZip(inner416, null,
                            prog416, null);
            check("v4.1.6 big (>5MB) pack streams, checksums, restores",
                    pv416.formatVersion >= 2 && pv416.checksumVerified
                            && pv416.totalBytes > 12L * 1024 * 1024
                            && seenDone[0] > 12L * 1024 * 1024
                            && new java.io.File(
                                    restored416.site.filesDir,
                                    "big.bin").length()
                            == 12L * 1024 * 1024,
                    "total=" + pv416.totalBytes);
            // Tampered pack: rewrite one entry, keep checksums.
            java.io.File tampered = new java.io.File(dir416,
                    "tampered.zip");
            try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(
                    pack416File);
                 ZipOutputStream zos = new ZipOutputStream(
                         new java.io.FileOutputStream(tampered))) {
                java.util.Enumeration<? extends ZipEntry> en =
                        zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    zos.putNextEntry(new ZipEntry(e.getName()));
                    if (e.getName().equals(
                            com.phoneserver.app.core.MigrationCore
                                    .SETTINGS)) {
                        zos.write("pref.port=Integer\\:1\n"
                                .getBytes(StandardCharsets.UTF_8));
                    } else {
                        try (java.io.InputStream in =
                                     zf.getInputStream(e)) {
                            in.transferTo(zos);
                        }
                    }
                    zos.closeEntry();
                }
            }
            boolean tamperRejected = false;
            try {
                com.phoneserver.app.core.MigrationCore.inspect(
                        tampered, false);
            } catch (java.io.IOException e) {
                tamperRejected = e.getMessage().contains("校验");
            }
            check("v4.1.6 checksum mismatch refuses whole import",
                    tamperRejected, "tamper");
            // Legacy format-1 pack (no checksums) still imports.
            java.io.File legacy = new java.io.File(dir416,
                    "legacy.zip");
            try (ZipOutputStream zos = new ZipOutputStream(
                    new java.io.FileOutputStream(legacy))) {
                java.util.Properties mf = new java.util.Properties();
                mf.setProperty("format", "1");
                mf.setProperty("createdAt", "1766620800000");
                mf.setProperty("appVersion", "4.1.4");
                mf.setProperty("siteCount", "1");
                mf.setProperty("site.0.id", imp416.site.id);
                mf.setProperty("site.0.name", imp416.site.name);
                zos.putNextEntry(new ZipEntry(
                        com.phoneserver.app.core.MigrationCore
                                .MANIFEST));
                java.io.ByteArrayOutputStream mb =
                        new java.io.ByteArrayOutputStream();
                try (java.io.Writer w =
                             new java.io.OutputStreamWriter(mb,
                                     StandardCharsets.UTF_8)) {
                    mf.store(w, "legacy");
                }
                zos.write(mb.toByteArray());
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry(
                        com.phoneserver.app.core.MigrationCore
                                .SETTINGS));
                zos.write(new byte[0]);
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry(
                        "sites/" + imp416.site.id + ".zip"));
                Files.copy(siteZip416.toPath(), zos);
                zos.closeEntry();
            }
            com.phoneserver.app.core.MigrationCore.Preview pvLegacy =
                    com.phoneserver.app.core.MigrationCore.inspect(
                            legacy, false);
            check("v4.1.6 legacy format-1 pack still imports",
                    pvLegacy.formatVersion == 1
                            && !pvLegacy.checksumVerified
                            && pvLegacy.siteIds.size() == 1,
                    "legacy");
            // Path traversal inside a pack is refused.
            java.io.File evil = new java.io.File(dir416, "evil.zip");
            try (ZipOutputStream zos = new ZipOutputStream(
                    new java.io.FileOutputStream(evil))) {
                add(zos, "../evil.txt", "x");
                add(zos, com.phoneserver.app.core.MigrationCore
                        .MANIFEST, "format=2\n");
            }
            boolean evilRejected = false;
            try {
                com.phoneserver.app.core.MigrationCore.inspect(
                        evil, false);
            } catch (java.io.IOException e) {
                evilRejected = e.getMessage().contains("不安全");
            }
            // Cancel stops packing with a plain message.
            boolean cancelWorks = false;
            com.phoneserver.app.core.BackupCore.Progress cancelled =
                    new com.phoneserver.app.core.BackupCore.Progress() {
                        public void onProgress(String s, long d,
                                               long t) { }
                        public boolean isCancelled() { return true; }
                    };
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(
                                 new java.io.File(dir416,
                                         "cancel.zip"))) {
                com.phoneserver.app.core.MigrationCore.pack(os,
                        java.util.List.of(pack416),
                        new java.util.Properties(), java.util.List.of(),
                        "4.1.6", 1766620800000L, "", cancelled);
            } catch (java.io.IOException e) {
                cancelWorks = e.getMessage().contains("已取消");
            }
            check("v4.1.6 traversal refused + cancel stops packing",
                    evilRejected && cancelWorks,
                    "evil=" + evilRejected + " cancel=" + cancelWorks);
            String main416 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"));
            check("v4.1.6 move UI progress/cancel/result wiring",
                    main416.contains("class MoveProgress")
                            && main416.contains("正在打包搬家包")
                            && main416.contains("正在导入搬家包")
                            && main416.contains(".writing")
                            && main416.contains("校验和核对通过")
                            && main416.contains("move-pack")
                            && !main416.contains(
                                    "1024L * 1024 * 1024)"),
                    "ui416");
        }

        // ---- v4.1.9: move pack carries EVERYTHING ----
        {
            java.io.File dir419 = Files.createTempDirectory("move419")
                    .toFile();
            SiteStore store419 = new SiteStore(
                    new java.io.File(dir419, "a"));
            ByteArrayOutputStream zip419 = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(zip419)) {
                add(z, "index.html", "<h1>shop419</h1>");
            }
            SiteStore.ImportResult imp419 = store419.importZip(
                    new java.io.ByteArrayInputStream(
                            zip419.toByteArray()), "shop.zip", null);
            java.io.File siteZip419 = new java.io.File(dir419,
                    "site.zip");
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(siteZip419)) {
                store419.exportSiteZip(imp419.site, os);
            }
            com.phoneserver.app.core.MigrationCore.SitePack pack419 =
                    new com.phoneserver.app.core.MigrationCore
                            .SitePack();
            pack419.siteId = imp419.site.id;
            pack419.siteName = imp419.site.name;
            pack419.backupZip = siteZip419;
            java.util.Properties settings419 =
                    new java.util.Properties();
            settings419.setProperty("currentSiteId", imp419.site.id);
            settings419.setProperty("allpref.main.freeDomain",
                    "String:shop.example.net");
            settings419.setProperty("allpref.main.paywatch_enabled",
                    "Boolean:true");
            settings419.setProperty("allpref.main.port",
                    "Integer:8080");
            java.util.Properties secrets419 =
                    new java.util.Properties();
            secrets419.setProperty("cloudflare_api_token",
                    "cf-token-419");
            secrets419.setProperty("paywatch_secret", "pay-secret-419");
            secrets419.setProperty("admin_user_" + imp419.site.id,
                    "boss");
            secrets419.setProperty("admin_pass_" + imp419.site.id,
                    "admin-pass-419");
            secrets419.setProperty("site_env_" + imp419.site.id,
                    "DB_NAME=shopdb\nDB_PASS=db-pass-419");
            secrets419.setProperty("mariadb_root_password",
                    "root-pass-419");
            java.io.File outbox419 = new java.io.File(dir419,
                    "pay_outbox.txt");
            Files.writeString(outbox419.toPath(), "pending-receipt");
            java.io.File qr419 = new java.io.File(dir419, "wechat.jpg");
            Files.write(qr419.toPath(), new byte[]{9, 8, 7});

            // Encrypted: secrets round-trip, never plaintext in file.
            java.io.File enc419 = new java.io.File(dir419,
                    "move419.psmove");
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(enc419)) {
                com.phoneserver.app.core.MigrationCore.pack(os,
                        java.util.List.of(pack419), settings419,
                        java.util.List.of(qr419), "4.1.9",
                        1766620800000L, "move-pass-419", null,
                        secrets419, java.util.List.of(outbox419));
            }
            String encRaw = new String(Files.readAllBytes(
                    enc419.toPath()),
                    java.nio.charset.StandardCharsets.ISO_8859_1);
            java.io.File un419 = new java.io.File(dir419, "un.zip");
            com.phoneserver.app.core.MigrationCore.unpackToZip(
                    enc419, "move-pass-419", un419);
            com.phoneserver.app.core.MigrationCore.Preview pv419 =
                    com.phoneserver.app.core.MigrationCore.inspect(
                            un419, true);
            java.io.File appOut419 = new java.io.File(dir419, "app");
            int appWritten = com.phoneserver.app.core.MigrationCore
                    .extractAppData(un419, appOut419);
            check("v4.1.9 encrypted pack carries all secrets+settings",
                    pv419.formatVersion == 3 && pv419.hasSecrets
                            && pv419.checksumVerified
                            && "cf-token-419".equals(pv419.secrets
                                    .getProperty(
                                            "cloudflare_api_token"))
                            && "pay-secret-419".equals(pv419.secrets
                                    .getProperty("paywatch_secret"))
                            && "admin-pass-419".equals(pv419.secrets
                                    .getProperty("admin_pass_"
                                            + imp419.site.id))
                            && pv419.secrets.getProperty("site_env_"
                                    + imp419.site.id)
                                    .contains("db-pass-419")
                            && "String:shop.example.net".equals(
                                    pv419.settings.getProperty(
                                            "allpref.main.freeDomain"))
                            && appWritten == 1
                            && Files.readString(new java.io.File(
                                    appOut419, "pay_outbox.txt")
                                    .toPath())
                                    .equals("pending-receipt")
                            && !encRaw.contains("cf-token-419")
                            && !encRaw.contains("pay-secret-419")
                            && !encRaw.contains("admin-pass-419"),
                    "secrets=" + pv419.secrets.size());
            boolean wrong419 = false;
            try {
                com.phoneserver.app.core.MigrationCore.unpackToZip(
                        enc419, "wrong-pass",
                        new java.io.File(dir419, "bad.zip"));
            } catch (java.io.IOException e) {
                wrong419 = e.getMessage().contains("搬家密码不对");
            }
            // Plain pack: secrets present (UI warns + confirms).
            java.io.File plain419 = new java.io.File(dir419,
                    "move419.zip");
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(plain419)) {
                com.phoneserver.app.core.MigrationCore.pack(os,
                        java.util.List.of(pack419), settings419,
                        java.util.List.of(qr419), "4.1.9",
                        1766620800000L, "", null, secrets419,
                        java.util.List.of(outbox419));
            }
            com.phoneserver.app.core.MigrationCore.Preview pvPlain =
                    com.phoneserver.app.core.MigrationCore.inspect(
                            plain419, false);
            String notePlain = com.phoneserver.app.core.MigrationCore
                    .noteText(1, 1766620800000L, false, true);
            String noteEnc = com.phoneserver.app.core.MigrationCore
                    .noteText(1, 1766620800000L, true, true);
            check("v4.1.9 plain pack + explicit plaintext warning",
                    wrong419 && pvPlain.hasSecrets
                            && notePlain.contains("明文")
                            && notePlain.contains("警告")
                            && noteEnc.contains("AES-GCM")
                            && com.phoneserver.app.core.MigrationCore
                                    .plainPackWarning()
                                    .contains("明文")
                            && com.phoneserver.app.core.MigrationCore
                                    .plainPackWarning()
                                    .contains("Cloudflare"),
                    "plain");
            // Old pack (no secrets entry) still imports, flagged.
            java.io.File old419 = new java.io.File(dir419, "old.zip");
            try (java.io.OutputStream os =
                         new java.io.FileOutputStream(old419)) {
                com.phoneserver.app.core.MigrationCore.pack(os,
                        java.util.List.of(pack419), settings419,
                        java.util.List.of(qr419), "4.1.8",
                        1766620800000L, "");
            }
            com.phoneserver.app.core.MigrationCore.Preview pvOld =
                    com.phoneserver.app.core.MigrationCore.inspect(
                            old419, false);
            check("v4.1.9 old pack without secrets still imports",
                    !pvOld.hasSecrets
                            && pvOld.siteIds.equals(
                                    java.util.List.of(imp419.site.id)),
                    "old");
            // Tampered secrets entry is caught by checksums.
            java.io.File tamper419 = new java.io.File(dir419,
                    "tamper.zip");
            try (java.util.zip.ZipFile zf =
                         new java.util.zip.ZipFile(plain419);
                 ZipOutputStream zos = new ZipOutputStream(
                         new java.io.FileOutputStream(tamper419))) {
                java.util.Enumeration<? extends ZipEntry> en =
                        zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    zos.putNextEntry(new ZipEntry(e.getName()));
                    byte[] body = zf.getInputStream(e).readAllBytes();
                    if (e.getName().equals(com.phoneserver.app.core
                            .MigrationCore.SECRETS)) {
                        body = new String(body,
                                java.nio.charset.StandardCharsets.UTF_8)
                                .replace("cf-token-419", "cf-token-XXX")
                                .getBytes(java.nio.charset
                                        .StandardCharsets.UTF_8);
                    }
                    zos.write(body);
                    zos.closeEntry();
                }
            }
            boolean tamperRejected = false;
            try {
                com.phoneserver.app.core.MigrationCore.inspect(
                        tamper419, false);
            } catch (java.io.IOException e) {
                tamperRejected = e.getMessage().contains("校验");
            }
            String mgr419 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MigrationManager.java"));
            String main419 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"));
            String secure419 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "SecureStore.java"));
            check("v4.1.9 tamper rejected + manager/UI wiring",
                    tamperRejected
                            && mgr419.contains("SecureStore.exportAll")
                            && mgr419.contains("SecureStore.importAll")
                            && mgr419.contains("restoreKeepingId")
                            && mgr419.contains("autoResume")
                            && mgr419.contains("FreeDomainSync")
                            && mgr419.contains("PayHeal.ensureConnected")
                            && mgr419.contains("allpref.")
                            && secure419.contains("exportAll")
                            && main419.contains("plainPackWarning")
                            && main419.contains("我知道风险，继续打包")
                            && main419.contains("packHasSecrets"),
                    "wiring419");
        }

        // ---- v2.9.2: lists grow with content, never start long ----
        {
            java.util.List<String> none = java.util.List.of();
            java.util.List<String> blanks =
                    java.util.List.of("", "  ", "\t");
            java.util.List<String> few =
                    java.util.List.of("一", "二", "三");
            java.util.List<String> many = new java.util.ArrayList<>();
            for (int i = 1; i <= 80; i++) many.add("记录" + i);
            check("log empty is one short line",
                    com.phoneserver.app.core.ListDisplayCore
                            .logText(none, false).equals("暂无记录")
                            && com.phoneserver.app.core.ListDisplayCore
                                    .logText(blanks, false)
                                    .equals("暂无记录")
                            && com.phoneserver.app.core.ListDisplayCore
                                    .logLineCount(none, false) == 1
                            && com.phoneserver.app.core.ListDisplayCore
                                    .logLineCount(blanks, true) == 1,
                    "empty");
            check("log few entries show in full, no padding",
                    com.phoneserver.app.core.ListDisplayCore
                            .logText(few, false).equals("一\n二\n三")
                            && com.phoneserver.app.core.ListDisplayCore
                                    .logLineCount(few, false) == 3
                            && !com.phoneserver.app.core.ListDisplayCore
                                    .needsToggle(3,
                                            com.phoneserver.app.core
                                                    .ListDisplayCore
                                                    .LOG_COLLAPSED),
                    "few");
            check("log many capped collapsed, expanded hard cap",
                    com.phoneserver.app.core.ListDisplayCore
                            .logLineCount(many, false)
                            == com.phoneserver.app.core.ListDisplayCore
                                    .LOG_COLLAPSED
                            && com.phoneserver.app.core.ListDisplayCore
                                    .logText(many, false)
                                    .startsWith("记录73")
                            && com.phoneserver.app.core.ListDisplayCore
                                    .logLineCount(many, true) == 80
                            && com.phoneserver.app.core.ListDisplayCore
                                    .visible(many, true, 8, 80).size()
                                    == 80
                            && com.phoneserver.app.core.ListDisplayCore
                                    .needsToggle(80, 8)
                            && com.phoneserver.app.core.ListDisplayCore
                                    .toggleLabel(80, false, 8)
                                    .contains("80")
                            && com.phoneserver.app.core.ListDisplayCore
                                    .toggleLabel(80, true, 8)
                                    .contains("8"),
                    "cap");
            check("records/tables head cap newest first",
                    com.phoneserver.app.core.ListDisplayCore
                            .headVisible(many, false,
                                    com.phoneserver.app.core
                                            .ListDisplayCore
                                            .RECORDS_COLLAPSED, 30)
                            .equals(java.util.List.of("记录1", "记录2",
                                    "记录3", "记录4", "记录5"))
                            && com.phoneserver.app.core.ListDisplayCore
                                    .headVisible(many, true, 10,
                                            Integer.MAX_VALUE)
                                    .size() == 80
                            && com.phoneserver.app.core.ListDisplayCore
                                    .headVisible(none, false, 5, 30)
                                    .isEmpty(),
                    "head");
            String main292 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            String pay292 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "PayWatchUi.java"),
                    StandardCharsets.UTF_8);
            String db292 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "DatabaseUi.java"),
                    StandardCharsets.UTF_8);
            check("v2.9.2 compact lists wired, no 80-line dump",
                    main292.contains("ListDisplayCore")
                            && main292.contains("logToggleBtn")
                            && !main292.contains(
                                    "readLogLines(this, 80)")
                            && !main292.contains("logs-usage")
                            && pay292.contains("RECORDS_COLLAPSED")
                            && pay292.contains("recordsToggle")
                            && db292.contains("TABLES_COLLAPSED")
                            && db292.contains("tablesExpanded"),
                    "wired");
        }

        // ---- v2.9.3: update download auto-resume, Chinese errors ----
        {
            // Simulated flaky server: stream breaks at fixed offsets,
            // client resumes with Range from what it already has.
            byte[] payload = new byte[100_000];
            for (int i = 0; i < payload.length; i++) {
                payload[i] = (byte) (i * 31 % 251);
            }
            long[] breakAt = {30_000, 55_000, 55_000, 90_000};
            java.io.ByteArrayOutputStream got =
                    new java.io.ByteArrayOutputStream();
            int retriesUsed = 0;
            boolean complete = false;
            for (int attempt = 0;
                    attempt <= com.phoneserver.app.core.UpdateCore
                            .MAX_DOWNLOAD_RETRIES && !complete;
                    attempt++) {
                long have = got.size();
                // Server honours Range: 206 from exactly `have`.
                com.phoneserver.app.core.UpdateCore.RangeAction act =
                        com.phoneserver.app.core.UpdateCore.rangeAction(
                                have, payload.length,
                                have > 0 ? 206 : 200, have);
                if (act == com.phoneserver.app.core.UpdateCore
                        .RangeAction.FRESH) {
                    got.reset();
                    have = 0;
                }
                long limit = attempt < breakAt.length
                        ? breakAt[attempt] : payload.length;
                if (limit > have) {
                    got.write(payload, (int) have,
                            (int) (limit - have));
                }
                if (got.size() == payload.length) {
                    complete = true;
                } else {
                    // Stream cut: must classify retryable + resume.
                    if (!com.phoneserver.app.core.UpdateCore
                            .isRetryableDownloadError(
                                    "java.io.IOException",
                                    "unexpected end of stream", 0)) {
                        break;
                    }
                    retriesUsed++;
                }
            }
            check("update download break-resume simulation completes",
                    complete
                            && java.util.Arrays.equals(
                                    got.toByteArray(), payload)
                            && retriesUsed == 4
                            && retriesUsed <= com.phoneserver.app.core
                                    .UpdateCore.MAX_DOWNLOAD_RETRIES,
                    "retries=" + retriesUsed);
            check("update retry cap and backoff",
                    com.phoneserver.app.core.UpdateCore
                            .MAX_DOWNLOAD_RETRIES >= 5
                            && com.phoneserver.app.core.UpdateCore
                                    .retryBackoffMs(1) == 2_000L
                            && com.phoneserver.app.core.UpdateCore
                                    .retryBackoffMs(2) == 4_000L
                            && com.phoneserver.app.core.UpdateCore
                                    .retryBackoffMs(3) == 8_000L
                            && com.phoneserver.app.core.UpdateCore
                                    .retryBackoffMs(99) == 30_000L,
                    "backoff");
            check("update retryable classification",
                    com.phoneserver.app.core.UpdateCore
                            .isRetryableDownloadError(
                                    "java.net.SocketTimeoutException",
                                    "Read timed out", 0)
                            && com.phoneserver.app.core.UpdateCore
                                    .isRetryableDownloadError(
                                            "java.net.SocketException",
                                            "Connection reset", 0)
                            && com.phoneserver.app.core.UpdateCore
                                    .isRetryableDownloadError("", "", 503)
                            && com.phoneserver.app.core.UpdateCore
                                    .isRetryableDownloadError("", "", 403)
                            && !com.phoneserver.app.core.UpdateCore
                                    .isRetryableDownloadError("", "", 404)
                            && !com.phoneserver.app.core.UpdateCore
                                    .isRetryableDownloadError(
                                            "java.lang.IllegalStateException",
                                            "下载的文件比更新说明里的大", 0),
                    "classify");
            check("update 416 and range actions",
                    com.phoneserver.app.core.UpdateCore.rangeAction(
                            100, 100, 416, -2)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.ALREADY_COMPLETE
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(40, 100, 416, -2)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.DROP_AND_RETRY
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(101, 100, 416, -2)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.DROP_AND_RETRY
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(40, 100, 206, 40)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.APPEND
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(40, 100, 206, 0)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.FRESH
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(40, 100, 206, 10)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.DROP_AND_RETRY
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(40, 100, 200, -1)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.FRESH
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(40, 100, 503, -1)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.RETRY
                            && com.phoneserver.app.core.UpdateCore
                                    .rangeAction(40, 100, 404, -1)
                            == com.phoneserver.app.core.UpdateCore
                                    .RangeAction.FAIL
                            && com.phoneserver.app.core.UpdateCore
                                    .contentRangeStart(
                                            "bytes 40-99/100") == 40
                            && com.phoneserver.app.core.UpdateCore
                                    .contentRangeTotal(
                                            "bytes */100") == 100
                            && com.phoneserver.app.core.UpdateCore
                                    .isRedirect(302)
                            && !com.phoneserver.app.core.UpdateCore
                                    .isRedirect(206),
                    "range");
            String plainBreak = com.phoneserver.app.core.UpdateCore
                    .plainDownloadError("java.io.IOException",
                            "unexpected end of stream", 0);
            String failedText = com.phoneserver.app.core.UpdateCore
                    .downloadFailedText(plainBreak, 40, 100);
            check("update errors chinese, no english leak, percent",
                    plainBreak.contains("网络断了")
                            && !plainBreak.contains("unexpected")
                            && failedText.contains("40%")
                            && failedText.contains("继续下载")
                            && !failedText.contains("stream")
                            && com.phoneserver.app.core.UpdateCore
                                    .plainDownloadError("", "", 404)
                                    .contains("找不到了")
                            && com.phoneserver.app.core.UpdateCore
                                    .plainDownloadError(
                                            "java.net.SocketTimeoutException",
                                            "Read timed out", 0)
                                    .contains("网络太慢")
                            && com.phoneserver.app.core.UpdateCore
                                    .retryingText(2, 5, 40)
                                    .contains("正在自动续传")
                            && com.phoneserver.app.core.UpdateCore
                                    .retryingText(2, 5, 40)
                                    .contains("第 2 / 5 次"),
                    plainBreak + " || " + failedText);
            String mgr293 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "UpdateManager.java"),
                    StandardCharsets.UTF_8);
            String main293 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            check("v2.9.3 resume wired, continue button",
                    mgr293.contains("downloadUrls(m)")
                            && mgr293.contains("openFollowingRedirects")
                            && mgr293.contains("setInstanceFollowRedirects(false)")
                            && mgr293.contains("retryingText")
                            && mgr293.contains("downloadFailedText")
                            && mgr293.contains("logRaw")
                            && main293.contains("onStatus")
                            && main293.contains("\"继续下载\"")
                            && !main293.contains("\"重新下载\""),
                    "wired293");
        }



        // ---- v2.10 收款开通检查 + 快捷直达 + 英文报错清扫 ----
        {
            com.phoneserver.app.core.PaySetupCore.Item[] items =
                    com.phoneserver.app.core.PaySetupCore.Item.values();
            boolean[] none = new boolean[items.length];
            boolean[] all = new boolean[items.length];
            java.util.Arrays.fill(all, true);
            check("pay setup checklist 13 items, none done",
                    items.length == 13
                            && com.phoneserver.app.core.PaySetupCore
                                    .missingCount(none, none) == 13
                            && com.phoneserver.app.core.PaySetupCore
                                    .cardTitle(none, none)
                                    .contains("还差 13 项")
                            && com.phoneserver.app.core.PaySetupCore
                                    .summaryLine(none, none)
                                    .contains("先做：上传微信收款码"),
                    com.phoneserver.app.core.PaySetupCore
                            .summaryLine(none, none));
            check("pay setup all done green",
                    com.phoneserver.app.core.PaySetupCore
                            .allDone(all, none)
                            && com.phoneserver.app.core.PaySetupCore
                                    .cardTitle(all, none)
                                    .equals("收款已开通，可自动确认")
                            && com.phoneserver.app.core.PaySetupCore
                                    .anyChannelReady(all, none),
                    com.phoneserver.app.core.PaySetupCore
                            .cardTitle(all, none));
            boolean[] skipAlipay = new boolean[items.length];
            skipAlipay[com.phoneserver.app.core.PaySetupCore.Item
                    .QR_ALIPAY.ordinal()] = true;
            skipAlipay[com.phoneserver.app.core.PaySetupCore.Item
                    .ALIPAY_NOTICE.ordinal()] = true;
            boolean[] wechatOnly = all.clone();
            wechatOnly[com.phoneserver.app.core.PaySetupCore.Item
                    .QR_ALIPAY.ordinal()] = false;
            wechatOnly[com.phoneserver.app.core.PaySetupCore.Item
                    .ALIPAY_NOTICE.ordinal()] = false;
            check("pay setup single channel via skip is complete",
                    com.phoneserver.app.core.PaySetupCore
                            .allDone(wechatOnly, skipAlipay)
                            && com.phoneserver.app.core.PaySetupCore
                                    .anyChannelReady(wechatOnly, skipAlipay),
                    "wechat only");
            boolean[] skipBoth = skipAlipay.clone();
            skipBoth[com.phoneserver.app.core.PaySetupCore.Item
                    .QR_WECHAT.ordinal()] = true;
            skipBoth[com.phoneserver.app.core.PaySetupCore.Item
                    .WECHAT_NOTICE.ordinal()] = true;
            boolean[] noChannel = all.clone();
            noChannel[com.phoneserver.app.core.PaySetupCore.Item
                    .QR_WECHAT.ordinal()] = false;
            noChannel[com.phoneserver.app.core.PaySetupCore.Item
                    .QR_ALIPAY.ordinal()] = false;
            check("pay setup both channels skipped is not ready",
                    !com.phoneserver.app.core.PaySetupCore
                            .anyChannelReady(noChannel, skipBoth)
                            && com.phoneserver.app.core.PaySetupCore
                                    .cardTitle(noChannel, skipBoth)
                                    .contains("至少上传一个收款码"),
                    com.phoneserver.app.core.PaySetupCore
                            .cardTitle(noChannel, skipBoth));
            check("pay setup non-skippable cannot be skipped away",
                    com.phoneserver.app.core.PaySetupCore
                            .missingCount(none, all) == 9,
                    "missing=" + com.phoneserver.app.core.PaySetupCore
                            .missingCount(none, all));
            String banned210 = null;
            for (String copy : com.phoneserver.app.core.PaySetupCore
                    .allCopy()) {
                String hit = com.phoneserver.app.core.EasyCore
                        .bannedTermIn(copy);
                if (hit != null) banned210 = hit + " in: " + copy;
            }
            check("pay setup copy has no banned terms",
                    banned210 == null
                            && com.phoneserver.app.core.PaySetupCore
                                    .WECHAT_STEPS.contains("二维码收款")
                            && com.phoneserver.app.core.PaySetupCore
                                    .ALIPAY_STEPS.contains("收钱")
                            && com.phoneserver.app.core.PaySetupCore
                                    .TEST_GUIDE.contains("一分不差")
                            && com.phoneserver.app.core.PaySetupCore
                                    .TROUBLESHOOT.contains("手动"),
                    String.valueOf(banned210));
            String plainNet = com.phoneserver.app.core.ErrorCore.plain(
                    "下载失败", new java.io.IOException(
                            "unexpected end of stream"));
            String plainPerm = com.phoneserver.app.core.ErrorCore.plain(
                    "保存失败", new java.io.IOException(
                            "Permission denied"));
            String plainUnknown = com.phoneserver.app.core.ErrorCore
                    .plain("导入失败", new RuntimeException(
                            "zip64 extra field mismatch"));
            String plainChinese = com.phoneserver.app.core.ErrorCore
                    .plain("恢复失败", new RuntimeException(
                            "这个备份文件已损坏"));
            check("error core chinese, no english leak",
                    plainNet.contains("网络中途断了")
                            && !plainNet.contains("stream")
                            && plainPerm.contains("没有权限")
                            && !plainPerm.contains("Permission")
                            && plainUnknown.contains("出了点问题")
                            && !plainUnknown.contains("zip64")
                            && plainChinese.contains("这个备份文件已损坏"),
                    plainNet + " || " + plainUnknown);
            String main210 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            String payUi210 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "PayWatchUi.java"),
                    StandardCharsets.UTF_8);
            String payCheck210 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "PaySetupCheck.java"),
                    StandardCharsets.UTF_8);
            String payWatch210 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "PayWatch.java"),
                    StandardCharsets.UTF_8);
            check("v2.10 eight shortcuts open the thing itself",
                    main210.contains("case 4: showTab(EasyCore.TAB_PAY);")
                            && main210.contains(
                                    "case 7: checkForUpdate(true);")
                            && main210.contains("case 1: pickZip(null);")
                            && main210.contains("openSiteAdmin(site)")
                            && main210.contains("case 3: copyEasyAddress();")
                            && main210.contains("showBackupDialog(site)")
                            && main210.contains("case 6: openGuide();")
                            && main210.contains("startSitePlain()")
                            && !main210.contains(
                                    "case 4: showTab(EasyCore.TAB_TOOLS)")
                            && !main210.contains(
                                    "case 7: showTab(EasyCore.TAB_MINE)")
                            && Files.readString(Path.of(
                                    "app/src/main/java/com/"
                                            + "phoneserver/app/"
                                            + "PayCenterUi.java"),
                                    StandardCharsets.UTF_8)
                                    .contains("打开收款中心")
                            && main210.contains("只有同一 Wi-Fi 的人能打开"),
                    "quick210");
            check("v2.10 pay checklist real detection wired",
                    payUi210.contains("收款开通检查")
                            && payUi210.contains("buildChecklist")
                            && payUi210.contains("com.tencent.mm")
                            && payUi210.contains(
                                    "com.eg.android.AlipayGphone")
                            && payUi210.contains("我开好了")
                            && payUi210.contains("我不用这个")
                            && payUi210.contains("测试一笔怎么做")
                            && payUi210.contains("付了没自动确认")
                            && payCheck210.contains("qrSyncedToSite")
                            && payCheck210.contains(
                                    "notificationAccessGranted")
                            && payCheck210.contains("testPassedAt")
                            && payCheck210.contains("TunnelState.ON")
                            && payCheck210.contains(
                                    "isIgnoringBatteryOptimizations")
                            && payWatch210.contains("qrSyncedToSite")
                            && payWatch210.contains("PREF_TEST_OK_AT")
                            && !payWatch210.contains(
                                    "\"连不上商城\" + lastError"),
                    "paycheck210");
            check("v2.10 no english exception in main toasts",
                    !main210.contains("：\" + e.getMessage()")
                            && !payUi210.contains("e.getMessage()"),
                    "english210");
        }


        // ---- v2.10.1 audit follow-up fixes ----
        {
            check("duplicate callback not double counted",
                    com.phoneserver.app.core.PayQrCore
                            .isAutoConfirmedResponse(
                                    "{\"ok\":true,\"matched\":true}")
                            && !com.phoneserver.app.core.PayQrCore
                                    .isAutoConfirmedResponse(
                                            "{\"duplicate\":true,"
                                                    + "\"matched\":true}")
                            && !com.phoneserver.app.core.PayQrCore
                                    .isAutoConfirmedResponse(
                                            "{\"duplicate\": true,"
                                                    + "\"matched\":true}")
                            && com.phoneserver.app.core.PayQrCore
                                    .isDuplicateResponse(
                                            "{\"duplicate\":true,"
                                                    + "\"matched\":false}"),
                    "dup2101");
            String manifest2101 = Files.readString(Path.of(
                    "app/src/main/AndroidManifest.xml"),
                    StandardCharsets.UTF_8);
            String payWatch2101 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "PayWatch.java"),
                    StandardCharsets.UTF_8);
            String main2101 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            check("v2.10.1 queries + dedupe-after-processed + heartbeat",
                    manifest2101.contains("<queries>")
                            && manifest2101.contains("com.tencent.mm")
                            && manifest2101.contains(
                                    "com.eg.android.AlipayGphone")
                            && payWatch2101.contains("enqueueReceipt")
                            && payWatch2101.contains("PayOutboxCore")
                            && payWatch2101.contains(
                                    "listenerHeartbeatLine")
                            && payWatch2101.contains("还没自动确认")
                            && main2101.contains("refreshDashboard("
                                    + "currentSiteCached())")
                            && main2101.contains("toolsUi.refresh()")
                            && main2101.contains("installCrashLogger")
                            && !main2101.contains("\"v2.6.1\""),
                    "wire2101");
        }

        // ---- v2.10.2 notify icon + update address removed ----
        {
            String main2102 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            String updMgr2102 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "UpdateManager.java"),
                    StandardCharsets.UTF_8);
            String notify2102 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "Notify.java"),
                    StandardCharsets.UTF_8);
            check("v2.10.2 no update address entry in UI",
                    !main2102.contains("粘贴我复制的更新地址")
                            && !main2102.contains("urlEdit")
                            && !main2102.contains("setManifestUrl")
                            && !main2102.contains("github.com")
                            && !main2102.contains("abuduwupuer")
                            && !main2102.contains("manifest.json")
                            && main2102.contains("每天自动检查新版本")
                            && main2102.contains("只用 Wi-Fi 下载更新")
                            && main2102.contains("isUpdateDeepLink"),
                    "ui2102");
            check("v2.10.2 saved update address cleared, fixed only",
                    updMgr2102.contains("remove(KEY_MANIFEST_URL)")
                            && updMgr2102.contains(
                                    "return UpdateCore"
                                            + ".DEFAULT_MANIFEST_URL")
                            && !updMgr2102.contains(
                                    "public static void setManifestUrl"),
                    "mgr2102");
            boolean pngIcons = true;
            for (String d : new String[] {"mdpi", "hdpi", "xhdpi",
                    "xxhdpi", "xxxhdpi"}) {
                java.io.File f = new java.io.File(
                        "app/src/main/res/drawable-" + d
                                + "/ic_stat_server.png");
                pngIcons &= f.isFile() && f.length() > 100;
            }
            // v2.10.8 supersedes: full-color opaque PNG handed as
            // bitmap Icon, no setColor (vivo ignored it, tinted
            // the white silhouette green).
            check("v2.10.2 notify small icon png + steady blue",
                    pngIcons
                            && !new java.io.File("app/src/main/res/"
                                    + "drawable/ic_stat_server.xml")
                                    .exists()
                            && notify2102.contains(
                                    "R.mipmap.ic_launcher")
                            && notify2102.contains(
                                    ".setColor(0xFF335C7D)"),
                    "icon2102");
        }


        // ---- v2.10.3 crash hunt ----
        {
            // Deterministic reproduction: a malformed unicode
            // escape in a .properties file makes Properties.load
            // throw IllegalArgumentException (not IOException).
            // Before v2.10.3 that crashed every page reading the
            // site config / site list.
            Path badCfgDir = Files.createTempDirectory("bad-cfg");
            Files.writeString(
                    badCfgDir.resolve("site-config.properties"),
                    "phpVersion=\\u12G4\nphpMemoryMb=512\n",
                    StandardCharsets.UTF_8);
            SiteConfig badCfg2 = SiteConfig.load(badCfgDir.toFile());
            check("v2.10.3 malformed site-config falls back",
                    "8.3".equals(badCfg2.phpVersion)
                            && badCfg2.phpMemoryMb == 256,
                    badCfg2.phpVersion + "/" + badCfg2.phpMemoryMb);

            Path badBase = Files.createTempDirectory("bad-meta");
            Path badSite = badBase.resolve("sites").resolve("badmeta");
            Files.createDirectories(badSite.resolve("files"));
            Files.createDirectories(badSite.resolve("data"));
            Files.writeString(badSite.resolve("meta.properties"),
                    "name=\\u12G4\ntype=PHP\n",
                    StandardCharsets.UTF_8);
            SiteStore badStore = new SiteStore(badBase.toFile());
            check("v2.10.3 malformed meta.properties no crash",
                    badStore.loadSite("badmeta") == null
                            && badStore.listSites().isEmpty(),
                    "badmeta");

            String appBase = "app/src/main/java/com/phoneserver/app/";
            String manifest2103 = Files.readString(Path.of(
                    "app/src/main/AndroidManifest.xml"),
                    StandardCharsets.UTF_8);
            String app2103 = Files.readString(Path.of(
                    appBase + "PhoneServerApplication.java"),
                    StandardCharsets.UTF_8);
            String adminWeb2103 = Files.readString(Path.of(
                    appBase + "AdminWebActivity.java"),
                    StandardCharsets.UTF_8);
            String svc2103 = Files.readString(Path.of(
                    appBase + "ServerService.java"),
                    StandardCharsets.UTF_8);
            String main2103 = Files.readString(Path.of(
                    appBase + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            String payUi2103 = Files.readString(Path.of(
                    appBase + "PayWatchUi.java"),
                    StandardCharsets.UTF_8);
            String tools2103 = Files.readString(Path.of(
                    appBase + "ToolsUi.java"),
                    StandardCharsets.UTF_8);
            String dbUi2103 = Files.readString(Path.of(
                    appBase + "DatabaseUi.java"),
                    StandardCharsets.UTF_8);
            String appState2103 = Files.readString(Path.of(
                    appBase + "AppState.java"),
                    StandardCharsets.UTF_8);
            String migration2103 = Files.readString(Path.of(
                    appBase + "MigrationManager.java"),
                    StandardCharsets.UTF_8);
            String uiKit2103 = Files.readString(Path.of(
                    appBase + "UiKit.java"),
                    StandardCharsets.UTF_8);
            String v2mgr2103 = Files.readString(Path.of(
                    appBase + "V2Manager.java"),
                    StandardCharsets.UTF_8);
            String javaMgr2103 = Files.readString(Path.of(
                    appBase + "JavaManager.java"),
                    StandardCharsets.UTF_8);
            String paySvc2103 = Files.readString(Path.of(
                    appBase + "PayWatchService.java"),
                    StandardCharsets.UTF_8);
            String upd2103 = Files.readString(Path.of(
                    appBase + "UpdateManager.java"),
                    StandardCharsets.UTF_8);

            check("v2.10.3 crash logger at Application level",
                    manifest2103.contains(
                            "android:versionName=\"4.2.1\"")
                            && manifest2103.contains(
                                    "android:versionCode=\"90\"")
                            && manifest2103.contains(
                                    ".PhoneServerApplication")
                            && app2103.contains(
                                    "setDefaultUncaughtExceptionHandler")
                            && app2103.contains("APP 崩溃了")
                            && app2103.contains(
                                    "prev.uncaughtException"),
                    "applogger2103");
            check("v2.10.3 admin webview renderer death guarded",
                    adminWeb2103.contains("onRenderProcessGone")
                            && adminWeb2103.contains(
                                    "后台页面被系统回收了")
                            && adminWeb2103.contains(
                                    "catch (Throwable e)"),
                    "webview2103");
            check("v2.10.3 foreground service start refusal guarded",
                    svc2103.contains("系统没让服务器在后台启动")
                            && svc2103.contains("catch (Throwable e)")
                            && svc2103.contains(
                                    "外网探活出错"),
                    "fgs2103");
            check("v2.10.3 prefs type poison guarded",
                    appState2103.contains("safeBoolean")
                            && appState2103.contains("safeInt")
                            && appState2103.contains("safeLong")
                            && appState2103.contains("safeString")
                            && appState2103.contains(
                                    "catch (ClassCastException")
                            && migration2103.contains("expectedType")
                            && !main2103.contains(
                                    "AppState.prefs(this).get")
                            && !payUi2103.contains(".getBoolean("),
                    "prefs2103");
            check("v2.10.3 async dialogs check destroyed",
                    payUi2103.contains("测试回调出错（已拦下）")
                            && payUi2103.contains(
                                    "activity.isDestroyed()")
                            && payUi2103.contains(
                                    "收款页刷新出错（已拦下）")
                            && tools2103.contains(
                                    "监控页刷新出错（已拦下）")
                            && main2103.contains(
                                    "打开页面出错（已拦下）"),
                    "async2103");
            check("v2.10.3 clipboard only via guarded helper",
                    uiKit2103.contains(
                            "public static boolean copyText")
                            && uiKit2103.contains("cm.setPrimaryClip")
                            && !main2103.contains("setPrimaryClip")
                            && !payUi2103.contains("setPrimaryClip")
                            && main2103.contains("UiKit.copyText"),
                    "clip2103");
            check("v2.10.3 big-file OOM paths capped/guarded",
                    dbUi2103.contains("当前网站找不到了")
                            && dbUi2103.contains("64L * 1024 * 1024")
                            && main2103.contains("64L * 1024 * 1024")
                            && !main2103.contains(
                                    "256L * 1024 * 1024")
                            && v2mgr2103.contains("RandomAccessFile")
                            && javaMgr2103.contains("RandomAccessFile")
                            && paySvc2103.contains(
                                    "到账处理出错（已拦下")
                            && upd2103.contains(
                                    "更新检查回调出错（已拦下）"),
                    "oom2103");
        }


        // ---- v2.10.4: share-to-WeChat flash-exit (move pack) ----
        {
            // Root cause 1 (deterministic): MigrationCore.pack /
            // unpackToZip held the WHOLE pack in memory (BAOS +
            // toByteArray copy + encrypted copy). Big sites OOM;
            // OutOfMemoryError is an Error, so catch (Exception)
            // in the packing thread never saw it and the app died
            // -- user: "换手机搬家那些打包发给微信好友这类的全是
            // 闪退", the crash he would not name in v2.10.3.
            // Prove streaming with a 16 MB incompressible site zip,
            // plain and encrypted, round-tripped end to end.
            java.io.File dir2104 = Files.createTempDirectory("share2104")
                    .toFile();
            java.io.File bigSite = new java.io.File(dir2104, "big.zip");
            byte[] rnd2104 = new byte[1024 * 1024];
            java.util.Random rng2104 = new java.util.Random(42);
            try (ZipOutputStream z = new ZipOutputStream(
                    new java.io.FileOutputStream(bigSite))) {
                z.putNextEntry(new ZipEntry("files/blob.bin"));
                for (int i = 0; i < 16; i++) {
                    rng2104.nextBytes(rnd2104);
                    z.write(rnd2104);
                }
                z.closeEntry();
            }
            com.phoneserver.app.core.MigrationCore.SitePack bigPack =
                    new com.phoneserver.app.core.MigrationCore.SitePack();
            bigPack.siteId = "bigsite";
            bigPack.siteName = "大网站";
            bigPack.backupZip = bigSite;
            boolean streamOk = true;
            for (String pw : new String[]{"", "move-pass-2104"}) {
                java.io.File packFile = new java.io.File(dir2104,
                        pw.isEmpty() ? "big-move.zip" : "big-move.psmove");
                try (java.io.OutputStream os =
                             new java.io.FileOutputStream(packFile)) {
                    com.phoneserver.app.core.MigrationCore.pack(os,
                            java.util.List.of(bigPack),
                            new java.util.Properties(),
                            java.util.List.of(), "2.10.4",
                            1766620800000L, pw);
                }
                java.io.File unpacked = new java.io.File(dir2104,
                        pw.isEmpty() ? "big-unpacked.zip"
                                : "big-unpacked-enc.zip");
                com.phoneserver.app.core.MigrationCore.unpackToZip(
                        packFile, pw, unpacked);
                com.phoneserver.app.core.MigrationCore.Preview pv =
                        com.phoneserver.app.core.MigrationCore.inspect(
                                unpacked, !pw.isEmpty());
                java.io.File inner = new java.io.File(dir2104,
                        pw.isEmpty() ? "big-inner.zip"
                                : "big-inner-enc.zip");
                com.phoneserver.app.core.MigrationCore.extractSiteZip(
                        unpacked, "bigsite", inner);
                streamOk &= pv.siteIds.equals(
                                java.util.List.of("bigsite"))
                        && inner.length() == bigSite.length()
                        && packFile.length() > 16L * 1024 * 1024;
            }
            check("v2.10.4 move pack streams big sites plain+encrypted",
                    streamOk, "stream2104");
            java.io.File[] bigLeftovers = dir2104.listFiles();
            if (bigLeftovers != null) {
                for (java.io.File f : bigLeftovers) f.delete();
            }
            dir2104.delete();

            String migration2104 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/core/"
                            + "MigrationCore.java"));
            check("v2.10.4 pack/unpack no whole-pack in memory",
                    migration2104.contains("encryptStream")
                            && migration2104.contains("decryptStream")
                            && migration2104.contains("writeZip")
                            && !migration2104.contains("readAll(")
                            && !migration2104.contains(
                                    "zipBytes.toByteArray"),
                    "migration2104");

            // Root cause 2: share grant only on the inner intent
            // (chooser propagation unreliable on vivo), provider
            // rejecting "rw" opens and fixed query columns.
            String shareKit2104 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "ShareKit.java"));
            String main2104 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"));
            String domain2104 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "DomainUi.java"));
            String backupProvider2104 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "BackupFileProvider.java"));
            String updateProvider2104 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "UpdateFileProvider.java"));
            String manifest2104 = Files.readString(Path.of(
                    "app/src/main/AndroidManifest.xml"));
            check("v2.10.4 all shares go through ShareKit",
                    !main2104.contains("ACTION_SEND")
                            && !domain2104.contains("ACTION_SEND")
                            && main2104.contains("ShareKit.shareFile")
                            && main2104.contains("ShareKit.shareText")
                            && domain2104.contains("ShareKit.shareText")
                            && shareKit2104.contains(
                                    "grantUriPermission")
                            && shareKit2104.contains(
                                    "chooser.addFlags")
                            && shareKit2104.contains(
                                    "chooser.setClipData")
                            && shareKit2104.contains(
                                    "catch (Throwable"),
                    "sharekit2104");
            check("v2.10.4 provider accepts rw opens + projection",
                    backupProvider2104.contains(
                                    "mode.startsWith(\"r\")")
                            && updateProvider2104.contains(
                                    "mode.startsWith(\"r\")")
                            && backupProvider2104.contains("projection")
                            && !backupProvider2104.contains(
                                    "\"r\".equals(mode)"),
                    "provider2104");
            check("v2.10.4 provider authorities match manifest",
                    manifest2104.contains(
                            "android:authorities=\"com.phoneserver"
                                    + ".app.backupfiles\"")
                            && backupProvider2104.contains(
                                    "AUTHORITY = \"com.phoneserver"
                                            + ".app.backupfiles\"")
                            && manifest2104.contains(
                                    "android:grantUriPermissions="
                                            + "\"true\"")
                            && manifest2104.contains(
                                    "android:exported=\"false\""),
                    "authority2104");
            check("v2.10.4 packing threads catch Throwable",
                    main2104.contains("打包搬家包失败")
                            && main2104.contains(
                                    "} catch (Throwable e) {")
                            && !main2104.contains(
                                    "ErrorCore.plain(\"打包搬家包失败\", e));\n                });\n            }\n        }, \"move-pack-share\")"),
                    "threads2104");
        }


        // ---- v2.10.5: multi-route update (no VPN needed) ----
        {
            String shaA = "a".repeat(64);
            String shaB = "b".repeat(64);
            java.util.function.IntFunction<String> mfJson = vc ->
                    "{\"versionCode\":" + vc
                    + ",\"versionName\":\"2.10.5\""
                    + ",\"apkUrl\":\"https://github.com/abuduwupuer"
                    + "/phone-server-updates/releases/download"
                    + "/v2.10.5/phone-server-debug.apk\""
                    + ",\"mirrors\":[\"https://gh.monlor.com/https://"
                    + "github.com/abuduwupuer/phone-server-updates"
                    + "/releases/download/v2.10.5/phone-server-debug.apk\""
                    + ",\"http://insecure.example.com/a.apk\""
                    + ",\"https://gh.dpik.top/https://github.com/"
                    + "abuduwupuer/phone-server-updates/releases"
                    + "/download/v2.10.5/phone-server-debug.apk\"]"
                    + ",\"sha256\":\"" + shaA + "\",\"size\":135000000"
                    + ",\"notes\":\"x\",\"minVersionCode\":40}";
            com.phoneserver.app.core.UpdateCore.Manifest mfNew =
                    com.phoneserver.app.core.UpdateCore
                            .parseManifest(mfJson.apply(54));
            com.phoneserver.app.core.UpdateCore.Manifest mfOld =
                    com.phoneserver.app.core.UpdateCore
                            .parseManifest(mfJson.apply(53));
            check("v2.10.5 manifest mirrors parsed, http dropped",
                    mfNew != null && mfNew.isValid()
                            && mfNew.mirrors.size() == 2
                            && mfNew.mirrors.get(0).startsWith(
                                    "https://gh.monlor.com/"),
                    String.valueOf(mfNew == null ? null
                            : mfNew.mirrors));
            com.phoneserver.app.core.UpdateCore.Manifest mfBare =
                    com.phoneserver.app.core.UpdateCore.parseManifest(
                            mfJson.apply(54).replaceAll(
                                    ",\"mirrors\":\\[[^]]*\\]", ""));
            check("v2.10.5 old manifest without mirrors still valid",
                    mfBare != null && mfBare.isValid()
                            && mfBare.mirrors.isEmpty()
                            && com.phoneserver.app.core.UpdateCore
                                    .downloadUrls(mfBare).size() > 3,
                    "bare2105");
            java.util.List<String> routes2105 =
                    com.phoneserver.app.core.UpdateCore
                            .downloadUrls(mfNew);
            check("v2.10.5 download routes mirrors first, direct kept",
                    routes2105.size() >= 4
                            && routes2105.get(0).contains("gh.monlor")
                            && routes2105.contains(mfNew.apkUrl)
                            && routes2105.stream().allMatch(u ->
                                    com.phoneserver.app.core
                                            .UpdateCore.isHttpsUrl(u))
                            && new java.util.HashSet<>(routes2105)
                                    .size() == routes2105.size(),
                    routes2105.toString());
            com.phoneserver.app.core.UpdateCore.Manifest mfTamper =
                    com.phoneserver.app.core.UpdateCore
                            .parseManifest(mfJson.apply(54)
                                    .replace(shaA, shaB));
            check("v2.10.5 pick best manifest max version + sha vote",
                    com.phoneserver.app.core.UpdateCore
                            .pickBestManifest(java.util.Arrays.asList(
                                    mfOld, null, mfTamper, mfNew,
                                    mfNew)) == mfNew
                            && com.phoneserver.app.core.UpdateCore
                                    .pickBestManifest(
                                            java.util.List.of(
                                                    mfOld)) == mfOld
                            && com.phoneserver.app.core.UpdateCore
                                    .pickBestManifest(
                                            java.util.Arrays.asList(
                                                    null, null)) == null,
                    "pick2105");
            java.util.List<String> sources2105 =
                    com.phoneserver.app.core.UpdateCore
                            .manifestSources();
            check("v2.10.5 manifest sources cdn+mirror+direct",
                    sources2105.size() >= 6
                            && sources2105.stream().anyMatch(u ->
                                    u.contains("jsdelivr"))
                            && sources2105.stream().anyMatch(u ->
                                    u.contains("statically"))
                            && sources2105.contains(
                                    com.phoneserver.app.core
                                            .UpdateCore
                                            .DEFAULT_MANIFEST_URL)
                            && sources2105.stream().allMatch(u ->
                                    com.phoneserver.app.core
                                            .UpdateCore.isHttpsUrl(u)),
                    sources2105.toString());
            String mgr2105 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "UpdateManager.java"),
                    StandardCharsets.UTF_8);
            String main2105 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            check("v2.10.5 manager multi-route check + switch resume",
                    mgr2105.contains("fetchManifestMultiRoute")
                            && mgr2105.contains("pickBestManifest")
                            && mgr2105.contains("downloadUrls(m)")
                            && mgr2105.contains("switchingRouteText")
                            && mgr2105.contains("deadRoutes")
                            && mgr2105.contains(
                                    "openFollowingRedirects(routeUrl")
                            && main2105.contains("checkingText()")
                            && !com.phoneserver.app.core.UpdateCore
                                    .switchingRouteText(2, 6, 42)
                                    .contains("github")
                            && !com.phoneserver.app.core.UpdateCore
                                    .checkFailedText()
                                    .contains("http"),
                    "wiring2105");
            check("v2.10.5 verify gate unchanged for mirror bytes",
                    mgr2105.contains("sha256Hex")
                            && mgr2105.contains("certDigest")
                            && mgr2105.contains("verifyFailedText")
                            && !com.phoneserver.app.core.UpdateCore
                                    .parseManifest(mfJson.apply(54)
                                            .replace(shaA, "xyz"))
                                    .isValid(),
                    "verify2105");
        }

        // ---- v2.10.6 share this app; icon redone v2.10.8 ----
        {
            // v2.10.8 icon, artwork replaced v4.2.1 with the
            // user's own image (blue server art + WeChat green
            // badge ~1.5% of pixels): FULL-COLOR opaque tile.
            // Pixel proof per density: alpha 255 everywhere, most
            // pixels blue/purple-dominant, green only the badge.
            // (v2.10.6 claimed a baked tile but pixels were white+
            // transparent; vivo rendered that green.)
            boolean baked = true;
            StringBuilder iconDetail = new StringBuilder();
            for (String d : new String[] {"mdpi", "hdpi", "xhdpi",
                    "xxhdpi", "xxxhdpi"}) {
                java.io.File f = new java.io.File(
                        "app/src/main/res/drawable-" + d
                                + "/ic_stat_server.png");
                java.awt.image.BufferedImage img =
                        javax.imageio.ImageIO.read(f);
                if (img == null) { baked = false; continue; }
                int w = img.getWidth(), h = img.getHeight();
                int total = w * h, opaque = 0, bluePurple = 0,
                        greenDom = 0;
                long sumR = 0, sumG = 0, sumB = 0;
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int px = img.getRGB(x, y);
                        int a = (px >>> 24) & 0xff;
                        int r = (px >> 16) & 0xff;
                        int g = (px >> 8) & 0xff;
                        int b = px & 0xff;
                        if (a == 255) opaque++;
                        if (b > g && b > r) bluePurple++;
                        if (g > r + 30 && g > b + 30) greenDom++;
                        sumR += r; sumG += g; sumB += b;
                    }
                }
                boolean ok = opaque == total
                        && bluePurple > total * 9 / 10
                        && greenDom <= Math.max(2, total / 20)
                        && sumB > sumG && sumB > sumR;
                baked &= ok;
                iconDetail.append(d).append('=')
                        .append("avgRGB(").append(sumR / total)
                        .append(',').append(sumG / total)
                        .append(',').append(sumB / total)
                        .append(") bluePurple=").append(bluePurple)
                        .append('/').append(total)
                        .append(" green=").append(greenDom)
                        .append(' ');
            }
            String notify2106 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/Notify.java"),
                    StandardCharsets.UTF_8);
            String svc2106 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "ServerService.java"),
                    StandardCharsets.UTF_8);
            String upd2106 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "UpdateManager.java"),
                    StandardCharsets.UTF_8);
            check("v2.10.8 notify icon full-color opaque, all unified",
                    baked
                            && notify2106.contains(
                                    "R.mipmap.ic_launcher")
                            && notify2106.contains(
                                    ".setColor(0xFF335C7D)")
                            && svc2106.contains("Notify.builder(this,")
                            && upd2106.contains("Notify.builder(")
                            && !svc2106.contains(
                                    "new Notification.Builder")
                            && !upd2106.contains(
                                    "new Notification.Builder"),
                    iconDetail.toString());
            {
                // v2.10.9 green-icon round 3: no monochrome layer
                // in either adaptive icon, monochrome file gone,
                // channels _v2 in Notify + NotifyCore, migration
                // deletes old ids.
                String launchXml = Files.readString(Path.of(
                        "app/src/main/res/mipmap-anydpi-v26/"
                                + "ic_launcher.xml"),
                        StandardCharsets.UTF_8);
                String roundXml = Files.readString(Path.of(
                        "app/src/main/res/mipmap-anydpi-v26/"
                                + "ic_launcher_round.xml"),
                        StandardCharsets.UTF_8);
                String core2109 = Files.readString(Path.of(
                        "app/src/main/java/com/phoneserver/app/core/"
                                + "NotifyCore.java"),
                        StandardCharsets.UTF_8);
                check("v2.10.9 no monochrome, _v2 channels, migration",
                        !launchXml.contains("<monochrome")
                                && !roundXml.contains("<monochrome")
                                && !new java.io.File(
                                        "app/src/main/res/drawable/"
                                                + "ic_launcher_"
                                                + "monochrome.xml")
                                        .exists()
                                && core2109.contains(
                                        "\"server_status_v2\"")
                                && core2109.contains(
                                        "\"pay_event_v2\"")
                                && notify2106.contains(
                                        "deleteNotificationChannel("
                                                + "LEGACY_CHANNELS_V1")
                                && notify2106.contains(
                                        "old.getImportance()"),
                        "icon2109");
            }

            // Share core: token, naming, routes, expiry.
            com.phoneserver.app.core.AppShareCore share =
                    null; // (static-only core)
            String tok = com.phoneserver.app.core.AppShareCore
                    .newToken(new java.security.SecureRandom());
            String tok2 = com.phoneserver.app.core.AppShareCore
                    .newToken(new java.security.SecureRandom());
            long exp = 1_000_000L;
            check("v2.10.6 share token + route + expiry",
                    tok.length() == 32 && !tok.equals(tok2)
                            && com.phoneserver.app.core.AppShareCore
                                    .tokenMatches(tok, tok)
                            && !com.phoneserver.app.core.AppShareCore
                                    .tokenMatches(tok2, tok)
                            && com.phoneserver.app.core.AppShareCore
                                    .route("/d/" + tok, tok, exp, exp - 1)
                                    == com.phoneserver.app.core
                                            .AppShareCore.ROUTE_PAGE
                            && com.phoneserver.app.core.AppShareCore
                                    .route("/d/" + tok + "/apk?x=1",
                                            tok, exp, exp - 1)
                                    == com.phoneserver.app.core
                                            .AppShareCore.ROUTE_APK
                            && com.phoneserver.app.core.AppShareCore
                                    .route("/d/" + tok, tok, exp, exp)
                                    == com.phoneserver.app.core
                                            .AppShareCore.ROUTE_EXPIRED
                            && com.phoneserver.app.core.AppShareCore
                                    .route("/d/" + tok2, tok, exp, 0)
                                    == com.phoneserver.app.core
                                            .AppShareCore
                                            .ROUTE_NOT_FOUND
                            && com.phoneserver.app.core.AppShareCore
                                    .route("/d/" + tok + "/../sites",
                                            tok, exp, 0)
                                    == com.phoneserver.app.core
                                            .AppShareCore
                                            .ROUTE_NOT_FOUND
                            && com.phoneserver.app.core.AppShareCore
                                    .route("/", tok, exp, 0)
                                    == com.phoneserver.app.core
                                            .AppShareCore
                                            .ROUTE_NOT_FOUND,
                    tok);
            check("v2.10.6 share naming + online qr + page text",
                    com.phoneserver.app.core.AppShareCore
                            .apkFileName("2.10.6")
                            .equals("手机服务器-v2.10.6.apk")
                            && com.phoneserver.app.core.AppShareCore
                                    .apkFileName("../evil")
                                    .equals("手机服务器-v..evil.apk")
                            && com.phoneserver.app.core.AppShareCore
                                    .onlineDownloadUrl().startsWith(
                                            com.phoneserver.app.core
                                                    .UpdateCore
                                                    .MIRROR_PREFIXES[0])
                            && com.phoneserver.app.core.AppShareCore
                                    .onlineDownloadUrl()
                                    .endsWith("phone-server-debug.apk")
                            && com.phoneserver.app.core.AppShareCore
                                    .lanDownloadUrl("192.168.1.5",
                                            8123, tok)
                                    .equals("http://192.168.1.5:8123/d/"
                                            + tok)
                            && com.phoneserver.app.core.AppShareCore
                                    .downloadPageHtml("2.10.6",
                                            135_000_000L, tok)
                                    .contains("下载安装包")
                            && com.phoneserver.app.core.AppShareCore
                                    .downloadPageHtml("2.10.6",
                                            135_000_000L, tok)
                                    .contains("/d/" + tok + "/apk")
                            && !com.phoneserver.app.core.AppShareCore
                                    .downloadPageHtml("<script>", 1, tok)
                                    .contains("<script>"),
                    "share-text");
            long[] rg = com.phoneserver.app.core.AppShareCore
                    .parseRange("bytes=10-19", 100);
            long[] rg2 = com.phoneserver.app.core.AppShareCore
                    .parseRange("bytes=-5", 100);
            check("v2.10.6 share range parse",
                    rg != null && rg[0] == 10 && rg[1] == 19
                            && rg2 != null && rg2[0] == 95
                            && rg2[1] == 99
                            && com.phoneserver.app.core.AppShareCore
                                    .parseRange("bytes=100-", 100)
                                    == null
                            && com.phoneserver.app.core.AppShareCore
                                    .parseRange("junk", 100) == null,
                    "range");

            // LAN server end to end over a real loopback socket:
            // page, apk bytes, range, wrong token, other paths.
            Path shareDir = Files.createTempDirectory("app-share");
            Path fakeApk = shareDir.resolve("fake.apk");
            byte[] apkBytes = new byte[200_000];
            new java.util.Random(42).nextBytes(apkBytes);
            Files.write(fakeApk, apkBytes);
            com.phoneserver.app.core.AppShareCore.ShareServer srv =
                    new com.phoneserver.app.core.AppShareCore
                            .ShareServer(fakeApk.toFile(), "2.10.6",
                                    "127.0.0.1", 60_000);
            srv.start(); // sets expiry; requests go over streams
            try {
                String t = srv.token();
                String page = shareHttp(srv, "GET /d/" + t
                        + " HTTP/1.1\r\nHost: x\r\n\r\n");
                String apkResp = shareHttp(srv, "GET /d/" + t
                        + "/apk HTTP/1.1\r\nHost: x\r\n\r\n");
                String rangeResp = shareHttp(srv, "GET /d/" + t
                        + "/apk HTTP/1.1\r\nHost: x\r\n"
                        + "Range: bytes=100-199\r\n\r\n");
                String wrong = shareHttp(srv, "GET /d/"
                        + "00000000000000000000000000000000"
                        + " HTTP/1.1\r\nHost: x\r\n\r\n");
                String other = shareHttp(srv, "GET /sites/index.html"
                        + " HTTP/1.1\r\nHost: x\r\n\r\n");
                String post = shareHttp(srv, "POST /d/" + t
                        + "/apk HTTP/1.1\r\nHost: x\r\n"
                        + "Content-Length: 0\r\n\r\n");
                int apkBodyAt = apkResp.indexOf("\r\n\r\n") + 4;
                check("v2.10.6 lan share server page+apk+range",
                        page.startsWith("HTTP/1.1 200")
                                && page.contains(new String("下载安装包".getBytes(StandardCharsets.UTF_8), "ISO-8859-1"))
                                && apkResp.startsWith("HTTP/1.1 200")
                                && apkResp.contains(
                                        "application/vnd.android"
                                                + ".package-archive")
                                && apkResp.length() - apkBodyAt
                                        == apkBytes.length
                                && rangeResp.startsWith(
                                        "HTTP/1.1 206")
                                && rangeResp.contains(
                                        "Content-Range: bytes "
                                                + "100-199/200000")
                                && srv.downloads() == 2,
                        page.substring(0, Math.min(60,
                                page.length())));
                check("v2.10.6 lan share wrong token + only apk",
                        wrong.startsWith("HTTP/1.1 404")
                                && other.startsWith("HTTP/1.1 404")
                                && post.startsWith("HTTP/1.1 405")
                                && !wrong.contains(new String("下载安装包".getBytes(StandardCharsets.UTF_8), "ISO-8859-1")),
                        wrong.substring(0, Math.min(60,
                                wrong.length())));
            } finally {
                srv.close();
            }
            // Expiry: short TTL server stops itself, link dies.
            com.phoneserver.app.core.AppShareCore.ShareServer srv2 =
                    new com.phoneserver.app.core.AppShareCore
                            .ShareServer(fakeApk.toFile(), "2.10.6",
                                    "127.0.0.1", 300);
            srv2.start();
            String t2 = srv2.token();
            Thread.sleep(700);
            String expiredResp = shareHttp(srv2, "GET /d/" + t2
                    + " HTTP/1.1\r\nHost: x\r\n\r\n");
            check("v2.10.6 lan share expires and stops",
                    expiredResp.startsWith("HTTP/1.1 410")
                            && !srv2.isRunning(),
                    expiredResp.substring(0,
                            Math.min(40, expiredResp.length())));

            // UI wiring: entry in move card, three routes direct,
            // no GitHub address text in the share UI code.
            String main2106 = Files.readString(Path.of(
                    "app/src/main/java/com/phoneserver/app/"
                            + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            int shareUiAt = main2106.indexOf("showShareAppDialog");
            String shareUi = shareUiAt < 0 ? ""
                    : main2106.substring(shareUiAt,
                            Math.min(main2106.length(),
                                    shareUiAt + 9000));
            check("v2.10.6 share ui wiring three routes",
                    main2106.contains("分享这个软件到另一台手机")
                            && shareUi.contains("扫码下载（同一 Wi-Fi")
                            && shareUi.contains("扫码下载（有网就行）")
                            && shareUi.contains("蓝牙 / 微信发送安装包")
                            && shareUi.contains("ShareServer")
                            && shareUi.contains("onlineDownloadUrl()")
                            && shareUi.contains("ShareKit.shareFile")
                            && shareUi.contains("sourceDir")
                            && shareUi.contains("setOnDismissListener")
                            && !shareUi.contains("github"),
                    "share-ui");
        }


        // ---- v2.10.7 visit stats: today + total, persistent ----
        {
            // Counting rule: pages count, static assets / probes /
            // pay callback / HEAD / OPTIONS do not.
            check("v2.10.7 visit rule pages count static+probes not",
                    com.phoneserver.app.core.VisitStatsCore.shouldCount(
                            "GET", "/", "Mozilla/5.0")
                            && com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET",
                                            "/index.php?id=3",
                                            "Mozilla/5.0")
                            && com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("POST", "/order",
                                            "Mozilla/5.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET", "/style.css",
                                            "Mozilla/5.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET", "/img/a.PNG?v=2",
                                            "Mozilla/5.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET", "/app.js",
                                            "Mozilla/5.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET", "/favicon.ico",
                                            "Mozilla/5.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET", "/",
                                            "PhoneServer-Health/1.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET", "/",
                                            "PhoneServer-Prewarm/1.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("GET", "/",
                                            "PhoneServer-SelfCheck")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("POST",
                                            "/api/vmq_notify.php",
                                            "Mozilla/5.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("HEAD", "/",
                                            "Mozilla/5.0")
                            && !com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount("OPTIONS", "/",
                                            "Mozilla/5.0"),
                    "visit-rule");

            // Cross-day: today resets, total keeps growing; read
            // after midnight shows 0 before any new visit.
            com.phoneserver.app.core.VisitStatsCore.Counter vc =
                    new com.phoneserver.app.core.VisitStatsCore
                            .Counter();
            vc.add(5, "2026-12-26");
            boolean day1 = vc.todayOn("2026-12-26") == 5
                    && vc.total() == 5;
            boolean afterMidnight = vc.todayOn("2026-12-27") == 0
                    && vc.total() == 5;
            vc.add(3, "2026-12-27");
            check("v2.10.7 visit cross-day reset total keeps",
                    day1 && afterMidnight
                            && vc.todayOn("2026-12-27") == 3
                            && vc.total() == 8,
                    vc.todayOn("2026-12-27") + "/" + vc.total());

            // Persistence round-trip incl. log offsets; damaged
            // text parses tolerantly.
            vc.setLogOffset("nginx", 12345);
            com.phoneserver.app.core.VisitStatsCore.Counter vc2 =
                    com.phoneserver.app.core.VisitStatsCore.Counter
                            .parse(vc.serialize());
            com.phoneserver.app.core.VisitStatsCore.Counter bad =
                    com.phoneserver.app.core.VisitStatsCore.Counter
                            .parse("date=nope\ntoday=xx\ntotal=42\n"
                                    + "offset.nginx=7\ngarbage\n");
            check("v2.10.7 visit persist roundtrip + tolerant parse",
                    vc2.todayOn("2026-12-27") == 3
                            && vc2.total() == 8
                            && vc2.logOffset("nginx") == 12345
                            && vc2.logOffset("apache") == -1
                            && bad.total() == 42
                            && bad.logOffset("nginx") == 7,
                    vc2.serialize().replace("\n", ";"));

            // Move-pack merge never rewinds; today only same-day.
            com.phoneserver.app.core.VisitStatsCore.Counter vm =
                    new com.phoneserver.app.core.VisitStatsCore
                            .Counter();
            vm.add(2, "2026-12-27");
            vm.mergeImported("2026-12-27", 10, 100, "2026-12-27");
            boolean merged = vm.todayOn("2026-12-27") == 10
                    && vm.total() == 100;
            vm.mergeImported("2026-12-26", 999, 50, "2026-12-27");
            check("v2.10.7 visit move merge never rewinds",
                    merged && vm.todayOn("2026-12-27") == 10
                            && vm.total() == 100,
                    vm.todayOn("2026-12-27") + "/" + vm.total());

            // Concurrent adds are exact.
            com.phoneserver.app.core.VisitStatsCore.Counter vconc =
                    new com.phoneserver.app.core.VisitStatsCore
                            .Counter();
            Thread[] vts = new Thread[8];
            for (int i = 0; i < vts.length; i++) {
                vts[i] = new Thread(() -> {
                    for (int j = 0; j < 1000; j++) {
                        vconc.add(1, "2026-12-27");
                    }
                });
                vts[i].start();
            }
            for (Thread t : vts) t.join();
            check("v2.10.7 visit concurrent count exact",
                    vconc.total() == 8000
                            && vconc.todayOn("2026-12-27") == 8000,
                    String.valueOf(vconc.total()));

            // Access-log parsing (nginx/apache/lighttpd combined).
            String[] r1 = com.phoneserver.app.core.VisitStatsCore
                    .parseAccessLogLine("1.2.3.4 - - "
                            + "[26/Dec/2026:10:00:00 +0800] "
                            + "\"GET /index.php HTTP/1.1\" 200 1234 "
                            + "\"-\" \"Mozilla/5.0\"");
            String[] r2 = com.phoneserver.app.core.VisitStatsCore
                    .parseAccessLogLine("127.0.0.1 - - "
                            + "[26/Dec/2026:10:01:00 +0800] "
                            + "\"GET / HTTP/1.1\" 200 10 \"-\" "
                            + "\"PhoneServer-Health/1.0\"");
            check("v2.10.7 visit access log parse + probe excluded",
                    r1 != null && r1[0].equals("GET")
                            && r1[1].equals("/index.php")
                            && com.phoneserver.app.core.VisitStatsCore
                                    .shouldCount(r1[0], r1[1], r1[2])
                            && r2 != null
                            && !com.phoneserver.app.core
                                    .VisitStatsCore.shouldCount(
                                            r2[0], r2[1], r2[2])
                            && com.phoneserver.app.core
                                    .VisitStatsCore
                                    .parseAccessLogLine("garbage")
                                    == null,
                    r1 == null ? "null" : String.join("|", r1));

            // Wiring: observer on builtin+extra, engine log tail,
            // dashboard today/total + note, notification, flush
            // points, move pack carry.
            String appBase2107 =
                    "app/src/main/java/com/phoneserver/app/";
            String main2107 = Files.readString(Path.of(
                    appBase2107 + "MainActivity.java"),
                    StandardCharsets.UTF_8);
            String svc2107 = Files.readString(Path.of(
                    appBase2107 + "ServerService.java"),
                    StandardCharsets.UTF_8);
            String v2m2107 = Files.readString(Path.of(
                    appBase2107 + "V2Manager.java"),
                    StandardCharsets.UTF_8);
            String mig2107 = Files.readString(Path.of(
                    appBase2107 + "MigrationManager.java"),
                    StandardCharsets.UTF_8);
            String vs2107 = Files.readString(Path.of(
                    appBase2107 + "VisitStats.java"),
                    StandardCharsets.UTF_8);
            check("v2.10.7 visit wiring all engines + ui + flush",
                    svc2107.contains("cfg.visitObserver")
                            && v2m2107.contains("cfg.visitObserver")
                            && v2m2107.contains("initEngineBaseline")
                            && v2m2107.contains("pollEngineLogs")
                            && main2107.contains("今日外部访问")
                            && main2107.contains("累计外部访问")
                            && main2107.contains("visitText(")
                            && main2107.contains("VisitStats.todayExternal")
                            && main2107.contains("VisitStats.flushAsync")
                            && svc2107.contains("今日外部访问 ")
                            && svc2107.contains("VisitStats.flushNow")
                            && mig2107.contains("visit.total")
                            && mig2107.contains("importSnapshot")
                            && vs2107.contains("visit-stats.properties")
                            && vs2107.contains("access.log"),
                    "visit-wiring");
        }

        System.out.println("\n结果: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }


    /** Unmasked server-side WS frame for the tunnelmole fake server. */
    static byte[] serverFrame(boolean fin, int opcode, byte[] payload) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write((fin ? 0x80 : 0) | opcode);
        if (payload.length < 126) {
            buf.write(payload.length);
        } else if (payload.length <= 0xffff) {
            buf.write(126);
            buf.write((payload.length >>> 8) & 0xff);
            buf.write(payload.length & 0xff);
        } else {
            buf.write(127);
            for (int i = 7; i >= 0; i--) {
                buf.write((int) ((long) payload.length >>> (8 * i)) & 0xff);
            }
        }
        buf.write(payload, 0, payload.length);
        return buf.toByteArray();
    }

    static String readHttpHeadTest(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        byte[] end = {'\r', '\n', '\r', '\n'};
        int b;
        while ((b = in.read()) >= 0) {
            buf.write(b);
            if (b == end[matched]) {
                if (++matched == 4) break;
            } else {
                matched = b == '\r' ? 1 : 0;
            }
        }
        return buf.toString(StandardCharsets.UTF_8);
    }

    /** Stream-level HTTP for the v2.10.6 LAN share server test
        (sandbox intercepts real TCP; same handler code as the
        phone socket path). ISO-8859-1 keeps byte counts exact. */
    static String shareHttp(
            com.phoneserver.app.core.AppShareCore.ShareServer srv,
            String request) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        srv.handleConnection(new ByteArrayInputStream(
                request.getBytes(StandardCharsets.UTF_8)), out);
        return out.toString("ISO-8859-1");
    }

    static String header(Resp r, String name) {
        return r.headers.getOrDefault(name.toLowerCase(), "");
    }

    static void add(ZipOutputStream z, String name, String content) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }
}
