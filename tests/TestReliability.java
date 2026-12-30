import com.phoneserver.app.core.FreeDomainCore;
import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.TunnelCore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * v3.5.0 (V4.0 stage-1 P0 reliability): tunnel identity
 * probe, fixed-domain latest-target sync queue + reconcile
 * helpers. v6.0.0: pure server edition.
 */
public final class TestReliability {
    private static int passed;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        probeLogic();
        probeEndpoint();
        syncQueue();
        reconcileHelpers();
        wiring();
        quotaLedger();
        adaptiveHealth();
        stage23Wiring();
        stage45Security();
        stage45Monitoring();
        aiButler();
        System.out.println("TestReliability: " + passed + " checks passed");
    }






    private static void probeLogic() {
        check(TunnelCore.isProbeAlive(200,
                        TunnelCore.PROBE_MARKER + "\n", null),
                "200 + marker body alive");
        check(TunnelCore.isProbeAlive(200, "", TunnelCore.PROBE_MARKER),
                "200 + marker header alive");
        check(!TunnelCore.isProbeAlive(200,
                        "<html>Enter site to continue</html>", null),
                "warning page is dead, not alive");
        check(!TunnelCore.isProbeAlive(200, "<html>error</html>", null),
                "provider error page is dead");
        check(!TunnelCore.isProbeAlive(302, TunnelCore.PROBE_MARKER,
                        TunnelCore.PROBE_MARKER),
                "redirect is dead even with marker");
        check(!TunnelCore.isProbeAlive(502, "", null)
                && !TunnelCore.isProbeAlive(401, "", null)
                && !TunnelCore.isProbeAlive(404, "", null),
                "error statuses dead");
        check("https://abc.trycloudflare.com/__phoneserver_probe__?_ps=7"
                        .equals(TunnelCore.probeUrl(
                                "https://abc.trycloudflare.com/", 7)),
                "probe url from tunnel url");
        check("http://host.example:12345/__phoneserver_probe__?_ps=7"
                        .equals(TunnelCore.probeUrl(
                                "http://host.example:12345/some/path", 7)),
                "probe url keeps authority only");
        check(TunnelCore.probeUrl("not a url", 7) == null
                && TunnelCore.probeUrl(null, 7) == null,
                "probe url rejects junk");
        check(TunnelCore.isProbePath("/__phoneserver_probe__?_ps=1")
                && !TunnelCore.isProbePath("/__phoneserver_probe__/x")
                && !TunnelCore.isProbePath("/"),
                "probe path exact match");
    }

    private static String send(HttpServerCore s, String req)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.handleConnection(new ByteArrayInputStream(
                req.getBytes(StandardCharsets.UTF_8)), out, "127.0.0.1");
        return out.toString("UTF-8");
    }

    private static void probeEndpoint() throws Exception {
        File root = Files.createTempDirectory("probe-site").toFile();
        Files.write(new File(root, "index.html").toPath(),
                "hello".getBytes(StandardCharsets.UTF_8));
        HttpServerCore.Config c = new HttpServerCore.Config();
        c.rootDir = root;
        c.password = "secretpw";
        final int[] visits = {0};
        c.visitObserver = (m, p, ua) -> visits[0]++;
        HttpServerCore s = new HttpServerCore(c, line -> { });
        String r = send(s, "GET /__phoneserver_probe__?_ps=1 HTTP/1.1\r\n"
                + "Host: x\r\nUser-Agent: PhoneServer-Health/1.0\r\n\r\n");
        check(r.startsWith("HTTP/1.1 200")
                && r.contains(TunnelCore.PROBE_MARKER)
                && r.contains(TunnelCore.PROBE_HEADER),
                "probe endpoint answers marker despite access password");
        check(visits[0] == 0, "probe does not count as a visit");
        String head = send(s, "HEAD /__phoneserver_probe__ HTTP/1.1\r\n"
                + "Host: x\r\n\r\n");
        check(head.startsWith("HTTP/1.1 200")
                && !head.contains(TunnelCore.PROBE_MARKER + "\n"),
                "HEAD probe has header, no body");
        String post = send(s, "POST /__phoneserver_probe__ HTTP/1.1\r\n"
                + "Host: x\r\nContent-Length: 0\r\n\r\n");
        check(post.startsWith("HTTP/1.1 401"),
                "POST probe path still goes through access password");
    }

    private static void syncQueue() {
        FreeDomainCore.SyncQueue q = new FreeDomainCore.SyncQueue();
        long now = 1000000L;
        check("https://a.example".equals(q.offer("https://a.example", now)),
                "first origin starts sync");
        check(q.offer("https://b.example", now) == null && q.busy(),
                "newer origin queued while busy, not dropped");
        check("https://b.example".equals(q.desired()),
                "latest desired remembered");
        check("https://b.example".equals(
                        q.complete("https://a.example", true, now)),
                "finishing old sync starts latest origin next");
        check(q.complete("https://b.example", true, now) == null
                && !q.pending(), "settled on latest origin");
        check(q.offer("https://b.example", now) == null,
                "same origin not re-synced");
        check("https://b.example".equals(
                        q.offer("https://b.example", now, true)),
                "manual force re-syncs same origin (reconcile)");
        check(q.complete("https://b.example", false, now) == null
                && q.failures() == 1 && q.pending(),
                "failure recorded, still pending");
        check(q.retryDue(now + 1000) == null,
                "retry waits out backoff");
        check("https://b.example".equals(q.retryDue(now + 15000)),
                "retry due after 15s backoff");
        // Newer origin supersedes backoff.
        check(q.complete("https://b.example", false, now) == null,
                "second failure backs off longer");
        check("https://c.example".equals(
                        q.offer("https://c.example", now + 1000)),
                "newer origin supersedes failure backoff");
        check("https://c.example".equals(q.inFlight()),
                "newer origin in flight");
        check(FreeDomainCore.SyncQueue.backoffMs(1) == 15000
                && FreeDomainCore.SyncQueue.backoffMs(100)
                        == 15L * 60_000L,
                "sync backoff capped at 15min");
        q.reset();
        check(!q.pending() && !q.busy() && q.failures() == 0,
                "reset clears queue");
    }

    private static void reconcileHelpers() {
        String settings = "{\"result\":{\"bindings\":[{\"type\":"
                + "\"plain_text\",\"name\":\"TARGET\",\"text\":"
                + "\"https://new.example\"}]}}";
        check("https://new.example".equals(
                        FreeDomainCore.workerTargetFromSettings(settings)),
                "worker TARGET read back");
        check(FreeDomainCore.workerTargetFromSettings("{}") == null
                && FreeDomainCore.workerTargetFromSettings(null) == null,
                "missing TARGET -> null");
        String entry = "{\"result\":{\"rules\":[{\"ref\":"
                + "\"phoneserver_redirect\",\"action_parameters\":"
                + "{\"from_value\":{\"target_url\":{\"expression\":"
                + "\"concat(\\\"https://new.example\\\", "
                + "http.request.uri.path)\"}}}}]}}";
        check(FreeDomainCore.redirectPointsAt(entry,
                        "https://new.example"),
                "redirect read-back matches origin");
        check(!FreeDomainCore.redirectPointsAt(entry,
                        "https://old.example"),
                "redirect read-back rejects stale origin");
        check(!FreeDomainCore.redirectPointsAt("{}", "https://x.example"),
                "redirect read-back requires our rule");
    }

    private static void wiring() throws Exception {
        String manifest = Files.readString(
                Path.of("app/src/main/AndroidManifest.xml"),
                StandardCharsets.UTF_8);
        check(manifest.contains("android:versionName=\"6.0.0\"")
                && manifest.contains("android:versionCode=\"109\""),
                "version 6.0.0/109");
        String server = read(
                "app/src/main/java/com/phoneserver/app/ServerService.java");
        check(server.contains("TunnelCore.isProbeAlive")
                && server.contains("TunnelCore.probeUrl")
                && !server.contains("Any HTTP status"),
                "identity probe wired in health check");
        String sync = read(
                "app/src/main/java/com/phoneserver/app/FreeDomainSync.java");
        check(sync.contains("SyncQueue")
                && sync.contains("QUEUE.offer")
                && sync.contains("reconcileWorker")
                && sync.contains("reconcileRedirect")
                && !sync.contains("origin.equals(lastOrigin)"),
                "latest-target queue + reconcile wired, race gone");
        String nginx = read("app/src/main/assets/engines/nginx.conf.tpl");
        check(nginx.contains("/__phoneserver_probe__")
                && nginx.contains(TunnelCore.PROBE_MARKER),
                "nginx template answers probe marker");
    }

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }


    // ---- v3.6.0 stage 3: quota ledger ----
    private static void quotaLedger() {
        long now = 1700000000000L;
        java.util.List<Long> times = new java.util.ArrayList<>();
        check(TunnelCore.tunnelmoleLedgerWaitMs(times, 0, now) == 0,
                "empty ledger may attempt");
        times = TunnelCore.ledgerRecord(times, now);
        check(TunnelCore.tunnelmoleLedgerWaitMs(times, 0, now)
                        == TunnelCore.TUNNELMOLE_MIN_INTERVAL_MS,
                "spacing after attempt");
        check(TunnelCore.tunnelmoleLedgerWaitMs(times, 0,
                        now + TunnelCore.TUNNELMOLE_MIN_INTERVAL_MS)
                        == 0,
                "spacing expires");
        // Fill to cap inside the hour: wait until oldest leaves.
        java.util.List<Long> full = new java.util.ArrayList<>();
        for (int i = 0; i < TunnelCore.TUNNELMOLE_HOURLY_CAP; i++) {
            full.add(now - 50L * 60 * 1000 + i * 60_000L);
        }
        long wait = TunnelCore.tunnelmoleLedgerWaitMs(full, 0, now);
        check(wait == 10L * 60 * 1000,
                "cap wait = oldest leaves window: " + wait);
        check(TunnelCore.tunnelmoleUsedInHour(full, now)
                        == TunnelCore.TUNNELMOLE_HOURLY_CAP,
                "used-in-hour counts cap");
        check(TunnelCore.tunnelmoleUsedInHour(full,
                        now + 11L * 60 * 1000)
                        == TunnelCore.TUNNELMOLE_HOURLY_CAP - 2,
                "rolling window drops oldest");
        // Server quota block dominates.
        check(TunnelCore.tunnelmoleLedgerWaitMs(times,
                        now + 3600_000L, now) == 3600_000L,
                "blockedUntil honoured");
        // Warning thresholds.
        java.util.List<Long> warn = new java.util.ArrayList<>();
        for (int i = 0; i < TunnelCore.TUNNELMOLE_WARN_AT; i++) {
            warn.add(now - i * 60_000L);
        }
        check(TunnelCore.tunnelmoleQuotaNote(warn, 0, now)
                        .contains("额度提醒"),
                "quota warning at threshold");
        check(TunnelCore.tunnelmoleQuotaNote(times, 0, now).isEmpty(),
                "no warning when comfortable");
        check(TunnelCore.tunnelmoleQuotaNote(times,
                        now + 1800_000L, now).contains("额度已用完"),
                "quota exhausted note");
        // Ledger codec.
        check(TunnelCore.parseLedger(
                        TunnelCore.encodeLedger(full)).equals(full)
                && TunnelCore.parseLedger("junk,,x").isEmpty(),
                "ledger codec tolerant");
        // Retry alignment.
        check(TunnelCore.retryDelayAlignedMs(1, 3600_000L, true)
                        == TunnelCore.retryDelayMs(1),
                "early retry not delayed by quota");
        check(TunnelCore.retryDelayAlignedMs(4, 1800_000L, true)
                        == 1800_000L,
                "steady retry aligns to cooldown");
        check(TunnelCore.retryDelayAlignedMs(4, 1800_000L, false)
                        == TunnelCore.retryDelayMs(4),
                "no alignment when warning channels allowed");
    }

    private static void adaptiveHealth() {
        check(TunnelCore.healthIntervalMs(1, 100, 3600_000L)
                        == 15_000L
                && TunnelCore.healthIntervalMs(2, 100, 3600_000L)
                        == 10_000L,
                "failures probe sooner");
        check(TunnelCore.healthIntervalMs(0, 100, 60_000L)
                        == 30_000L,
                "just connected probes at 30s");
        check(TunnelCore.healthIntervalMs(0, 3000, 3600_000L)
                        == 45_000L,
                "slow latency closer eye");
        check(TunnelCore.healthIntervalMs(0, 100, 3600_000L)
                        == 120_000L,
                "stable fast backs off to 120s");
        check(TunnelCore.healthIntervalMs(0, 100, 300_000L)
                        == 60_000L,
                "mid-age 60s");
        check(TunnelCore.namedRetryable("连接 Cloudflare 超时")
                && !TunnelCore.namedRetryable(
                        "域名隧道的 Token 不对或已失效")
                && TunnelCore.namedRetryDelayMs(1) == 60_000L
                && TunnelCore.namedRetryDelayMs(9) == 600_000L,
                "named retry ladder, config errors terminal");
    }

    private static void stage23Wiring() throws Exception {
        String server = read(
                "app/src/main/java/com/phoneserver/app/ServerService.java");
        check(server.contains("tunnelmoleLedgerWaitMs")
                && server.contains("retryDelayAlignedMs")
                && server.contains("healthIntervalMs")
                && server.contains("namedRetryable")
                && server.contains("tunnel-custom-first-probe"),
                "ledger + aligned retry + adaptive health + named loop");
    }

    // ---- v3.7.0 stage 4: security ----
    private static void stage45Security() throws Exception {
        String secret = "0123456789abcdef0123456789abcdef"
                + "0123456789abcdef0123456789abcdef";
        java.util.Map<String, String> h =
                new java.util.HashMap<>();
        // Direct tunnel client forging XFF: ignored, unknown.
        h.put("host", "abc.trycloudflare.com");
        h.put("x-forwarded-for", "1.2.3.4");
        com.phoneserver.app.core.VisitorCore.Visitor v =
                com.phoneserver.app.core.VisitorCore.resolve(
                        "127.0.0.1", h, secret);
        check(v.source == com.phoneserver.app.core.VisitorCore
                        .Source.TUNNEL
                && v.ip.isEmpty()
                && v.remoteAddr("127.0.0.1").equals("127.0.0.1"),
                "forged XFF via direct tunnel ignored");
        // Forged worker marker without valid signature: ignored.
        h.put("x-phoneserver-visitor", "1.2.3.4");
        h.put("x-phoneserver-visitor-sig", "deadbeef");
        v = com.phoneserver.app.core.VisitorCore.resolve(
                "127.0.0.1", h, secret);
        check(v.source == com.phoneserver.app.core.VisitorCore
                        .Source.TUNNEL,
                "unsigned worker marker ignored");
        // Real worker marker: verified real IP, own bucket.
        h.put("x-phoneserver-visitor-sig",
                com.phoneserver.app.core.VisitorCore.sign(
                        secret, "1.2.3.4"));
        v = com.phoneserver.app.core.VisitorCore.resolve(
                "127.0.0.1", h, secret);
        check(v.source == com.phoneserver.app.core.VisitorCore
                        .Source.WORKER
                && v.ip.equals("1.2.3.4")
                && v.gateKey.equals("visitor:1.2.3.4")
                && v.authMaxFails == 20,
                "signed worker marker = real visitor");
        // Signature for a different IP does not transfer.
        h.put("x-phoneserver-visitor", "5.6.7.8");
        v = com.phoneserver.app.core.VisitorCore.resolve(
                "127.0.0.1", h, secret);
        check(v.source == com.phoneserver.app.core.VisitorCore
                        .Source.TUNNEL,
                "signature binds the IP");
        // LAN socket is the visitor; forwarded headers ignored.
        h.clear();
        h.put("host", "192.168.1.5:8080");
        h.put("x-forwarded-for", "1.2.3.4");
        v = com.phoneserver.app.core.VisitorCore.resolve(
                "192.168.1.9", h, secret);
        check(v.source == com.phoneserver.app.core.VisitorCore
                        .Source.LAN && v.ip.equals("192.168.1.9"),
                "LAN visitor = socket address");
        // Phone itself: loopback host, no forwarded headers.
        h.clear();
        h.put("host", "127.0.0.1:8080");
        v = com.phoneserver.app.core.VisitorCore.resolve(
                "127.0.0.1", h, secret);
        check(v.source == com.phoneserver.app.core.VisitorCore
                        .Source.LOCAL && !v.external(),
                "local preview is local");
        // Tunnel cannot pose as local: public host present.
        h.put("host", "abc.trycloudflare.com");
        v = com.phoneserver.app.core.VisitorCore.resolve(
                "127.0.0.1", h, secret);
        check(v.source == com.phoneserver.app.core.VisitorCore
                        .Source.TUNNEL,
                "public host via loopback = tunnel visitor");
        // Worker script strips + signs; metadata carries secret
        // only when well-formed.
        String ws = FreeDomainCore.workerScript();
        check(ws.contains("x-phoneserver-visitor-sig")
                && ws.contains("cf-connecting-ip")
                && ws.contains("headers.delete(h)")
                && ws.contains("VISITOR_SECRET"),
                "worker strips claimed headers, signs real IP");
        check(ws.contains("127") && ws.contains("fixUrl")
                && ws.contains("text\\/css"),
                "worker rewrites localhost links in html/css/js");
        check(FreeDomainCore.workerMetadata(
                        "https://x.example", secret)
                        .contains("VISITOR_SECRET")
                && !FreeDomainCore.workerMetadata(
                        "https://x.example", "junk")
                        .contains("VISITOR_SECRET"),
                "visitor secret binding gated on format");
        // AdCore dead code gone.
        check(!new File("app/src/main/java/com/phoneserver/app"
                        + "/core/AdCore.java").exists(),
                "AdCore deleted");
        // CORS warning + compat annotations present, PHP/engine
        // versions retained.
        String main = read("app/src/main/java/com/phoneserver"
                + "/app/MainActivity.java");
        check(main.contains("警告：打开跨域后"),
                "CORS warning shown at the switch");
        String tools = read("app/src/main/java/com/phoneserver"
                + "/app/ToolsUi.java");
        check(tools.contains("旧版本为兼容老源码保留")
                && tools.contains("旧引擎（Lighttpd/Apache）"
                        + "为兼容已配置站点保留"),
                "php/engine compat annotations");
        check(com.phoneserver.app.core.PhpVersionCore.VERSIONS
                        .size() == 5,
                "php versions retained for compat");

        // Password gate buckets by real visitor: two signed
        // visitors guessing do not lock each other out; a
        // forged XFF cannot mint a fresh bucket.
        File root = Files.createTempDirectory("gate-site").toFile();
        Files.write(new File(root, "index.html").toPath(),
                "hello".getBytes(StandardCharsets.UTF_8));
        HttpServerCore.Config c = new HttpServerCore.Config();
        c.rootDir = root;
        c.password = "rightpw";
        c.visitorSecret = secret;
        HttpServerCore srv = new HttpServerCore(c, line -> { });
        String badAuth = "Authorization: Basic "
                + java.util.Base64.getEncoder().encodeToString(
                        "x:wrong".getBytes(StandardCharsets.UTF_8))
                + "\r\n";
        for (int i = 0; i < 20; i++) {
            String ip = "1.2.3.4";
            String r = send(srv, "GET / HTTP/1.1\r\n"
                    + "Host: shop.example\r\n" + badAuth
                    + "X-PhoneServer-Visitor: " + ip + "\r\n"
                    + "X-PhoneServer-Visitor-Sig: "
                    + com.phoneserver.app.core.VisitorCore.sign(
                            secret, ip)
                    + "\r\n\r\n");
            check(r.startsWith("HTTP/1.1 401"),
                    "wrong password 401 try " + i);
        }
        String locked = send(srv, "GET / HTTP/1.1\r\n"
                + "Host: shop.example\r\n" + badAuth
                + "X-PhoneServer-Visitor: 1.2.3.4\r\n"
                + "X-PhoneServer-Visitor-Sig: "
                + com.phoneserver.app.core.VisitorCore.sign(
                        secret, "1.2.3.4")
                + "\r\n\r\n");
        check(locked.startsWith("HTTP/1.1 429"),
                "real visitor locked after 20 fails");
        String other = send(srv, "GET / HTTP/1.1\r\n"
                + "Host: shop.example\r\n" + badAuth
                + "X-PhoneServer-Visitor: 5.6.7.8\r\n"
                + "X-PhoneServer-Visitor-Sig: "
                + com.phoneserver.app.core.VisitorCore.sign(
                        secret, "5.6.7.8")
                + "\r\n\r\n");
        check(other.startsWith("HTTP/1.1 401"),
                "other real visitor not locked out");

        // Backup checksum: export carries checksums, inspect
        // verifies, tampered copy refused, legacy still ok.
        Path base = Files.createTempDirectory("bk45");
        com.phoneserver.app.core.SiteStore store =
                new com.phoneserver.app.core.SiteStore(base.toFile());
        com.phoneserver.app.core.SiteStore.Site sample =
                store.createSampleSite();
        ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
        store.exportSiteZip(sample, zipOut);
        File bk = new File(base.toFile(), "backup.zip");
        Files.write(bk.toPath(), zipOut.toByteArray());
        com.phoneserver.app.core.BackupCore.Preview pv =
                com.phoneserver.app.core.BackupCore.inspect(bk);
        check(pv.checksumVerified && pv.checksumEntries >= 4,
                "backup checksum verified on inspect");
        // Tamper: rewrite one entry, keep checksums as-is.
        File evil = new File(base.toFile(), "evil.zip");
        try (java.util.zip.ZipFile zf =
                     new java.util.zip.ZipFile(bk);
             java.util.zip.ZipOutputStream zos =
                     new java.util.zip.ZipOutputStream(
                             Files.newOutputStream(evil.toPath()))) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry>
                    en = zf.entries();
            while (en.hasMoreElements()) {
                java.util.zip.ZipEntry e = en.nextElement();
                byte[] data = zf.getInputStream(e).readAllBytes();
                if (e.getName().equals("files/index.html")) {
                    data = "<h1>tampered</h1>".getBytes(
                            StandardCharsets.UTF_8);
                }
                zos.putNextEntry(new java.util.zip.ZipEntry(
                        e.getName()));
                zos.write(data);
                zos.closeEntry();
            }
        }
        boolean refused = false;
        try {
            com.phoneserver.app.core.BackupCore.inspect(evil);
        } catch (java.io.IOException e) {
            refused = e.getMessage().contains("校验");
        }
        check(refused, "tampered backup refused before restore");
        // Legacy backup without checksums still inspects.
        File legacy = new File(base.toFile(), "legacy.zip");
        try (java.util.zip.ZipFile zf =
                     new java.util.zip.ZipFile(bk);
             java.util.zip.ZipOutputStream zos =
                     new java.util.zip.ZipOutputStream(
                             Files.newOutputStream(legacy.toPath()))) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry>
                    en = zf.entries();
            while (en.hasMoreElements()) {
                java.util.zip.ZipEntry e = en.nextElement();
                if (e.getName().equals(com.phoneserver.app.core
                        .BackupCore.CHECKSUMS)) continue;
                zos.putNextEntry(new java.util.zip.ZipEntry(
                        e.getName()));
                zos.write(zf.getInputStream(e).readAllBytes());
                zos.closeEntry();
            }
        }
        com.phoneserver.app.core.BackupCore.Preview lpv =
                com.phoneserver.app.core.BackupCore.inspect(legacy);
        check(!lpv.checksumVerified,
                "legacy backup allowed, flagged unverified");
    }

    // ---- v3.7.0 stage 5: monitoring truthfulness ----
    private static void stage45Monitoring() throws Exception {
        // Status filter.
        check(com.phoneserver.app.core.VisitStatsCore
                        .shouldCountStatus(200)
                && com.phoneserver.app.core.VisitStatsCore
                        .shouldCountStatus(302)
                && com.phoneserver.app.core.VisitStatsCore
                        .shouldCountStatus(304)
                && !com.phoneserver.app.core.VisitStatsCore
                        .shouldCountStatus(401)
                && !com.phoneserver.app.core.VisitStatsCore
                        .shouldCountStatus(404)
                && !com.phoneserver.app.core.VisitStatsCore
                        .shouldCountStatus(500),
                "only opened pages count");
        // External/local split + legacy migration.
        com.phoneserver.app.core.VisitStatsCore.Counter counter =
                new com.phoneserver.app.core.VisitStatsCore.Counter();
        counter.add(3, "2026-12-29", true);
        counter.add(2, "2026-12-29", false);
        check(counter.todayExternalOn("2026-12-29") == 3
                && counter.todayLocalOn("2026-12-29") == 2
                && counter.todayOn("2026-12-29") == 5
                && counter.totalExternal() == 3,
                "external/local split");
        com.phoneserver.app.core.VisitStatsCore.Counter rt =
                com.phoneserver.app.core.VisitStatsCore.Counter
                        .parse(counter.serialize());
        check(rt.todayExternalOn("2026-12-29") == 3
                && rt.todayLocalOn("2026-12-29") == 2,
                "split persists");
        com.phoneserver.app.core.VisitStatsCore.Counter old =
                com.phoneserver.app.core.VisitStatsCore.Counter
                        .parse("date=2026-12-29\ntoday=7\ntotal=70\n");
        check(old.todayExternalOn("2026-12-29") == 7
                && old.totalExternal() == 70,
                "legacy counts kept as external, headline not zeroed");
        // Access log status parsed.
        String[] req = com.phoneserver.app.core.VisitStatsCore
                .parseAccessLogLine("1.2.3.4 - - [29/Dec/2026:10:00:00"
                        + " +0800] \"GET / HTTP/1.1\" 404 123 \"-\""
                        + " \"Mozilla\"");
        check(req != null && req[3].equals("404")
                && req[4].equals("1.2.3.4")
                && !com.phoneserver.app.core.VisitStatsCore
                        .shouldCount(req[0], req[1], req[2], 404),
                "engine log 404 not counted");
        // Metric names + measured-at.
        check(com.phoneserver.app.core.DashboardCore
                        .LABEL_MEMORY.contains("整机") && com.phoneserver.app.core.DashboardCore
                        .LABEL_VISITS.contains("外部访问"),
                "metric names match caliber");
        long now = 1700000000000L;
        check(com.phoneserver.app.core.DashboardCore
                        .measuredAtText(now, now + 30_000)
                        .equals("刚刚测的")
                && com.phoneserver.app.core.DashboardCore
                        .measuredAtText(now, now + 5 * 60_000)
                        .equals("5 分钟前测的")
                && com.phoneserver.app.core.DashboardCore
                        .speedNoteText(210, "", now, now + 30_000)
                        .contains("刚刚测的"),
                "speed carries measure time");
        // History format/prune/display.
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < com.phoneserver.app.core.HistoryCore
                .MAX_LINES + 10; i++) {
            lines.add(com.phoneserver.app.core.HistoryCore.format(
                    now + i, com.phoneserver.app.core.HistoryCore
                            .VISIT, "外部访问 GET / -> 200"));
        }
        check(com.phoneserver.app.core.HistoryCore.prune(lines)
                        .size() == com.phoneserver.app.core
                        .HistoryCore.MAX_LINES,
                "history capped");
        String disp = com.phoneserver.app.core.HistoryCore.display(
                com.phoneserver.app.core.HistoryCore.format(now,
                        com.phoneserver.app.core.HistoryCore.VISIT,
                        "外部访问 GET / -> 200"));
        check(disp.contains("外部访问"),
                "history display line");
        // Wiring: history + anomaly UI.
        String server = read("app/src/main/java/com/phoneserver"
                + "/app/ServerService.java");
        check(server.contains("startAnomalyMonitor")
                && server.contains("checkMariaAnomaly")
                && server.contains("checkQuotaAnomaly")
                && server.contains("HistoryLog.record")
                && server.contains("tunnelLatencyAtMs"),
                "anomaly monitor + history + latency time wired");
        String backupMgr = read("app/src/main/java/com/phoneserver"
                + "/app/BackupManager.java");
        check(backupMgr.contains("自动备份没成功")
                && backupMgr.contains("HistoryLog.record"),
                "backup failure notified + history");
        String main = read("app/src/main/java/com/phoneserver"
                + "/app/MainActivity.java");
        check(main.contains("历史事件")
                && main.contains("todayExternal")
                && main.contains("整机内存占用"),
                "history view + external headline wired");
    }

    // ---- v4.0.0 AI butler: read-only diagnosis ----
    private static void aiButler() throws Exception {
        com.phoneserver.app.core.AiDiagCore.Snapshot s =
                new com.phoneserver.app.core.AiDiagCore.Snapshot();
        s.appVersion = "4.0.0";
        s.hasSite = true;
        s.siteType = "PHP";
        s.phpVersion = "8.3";
        s.serverRunning = true;
        s.tunnelState = "FAILED";
        s.fixedDomainConfigured = true;
        s.tunnelVisitorScreen = true;
        s.dbKind = "mysql";
        s.mariaRunning = false;
        s.historyAnomaly24h = 3;
        s.recentLogs.add("打开 https://secret-shop.example.com/admin"
                + " 失败 IP 203.0.113.9 token=abc123secretvalue"
                + " 订单 2026122900012345 金额 ¥88.50"
                + " 路径 /data/user/0/com.example/files/db.sqlite"
                + " 邮箱 owner@example.com 电话 13800138000");
        s.recentEvents.add("[12-29 10:00] 通道失败 外网打不开"
                + " https://example.com/notify?key=deadbeefcafe");

        String clean = com.phoneserver.app.core.AiDiagCore
                .sanitize(s.recentLogs.get(0));
        check(!clean.contains("secret-shop")
                && !clean.contains("203.0.113.9")
                && !clean.contains("abc123secretvalue")
                && !clean.contains("2026122900012345")
                && !clean.contains("88.50")
                && !clean.contains("/data/user")
                && !clean.contains("owner@example.com")
                && !clean.contains("13800138000"),
                "sanitize strips url/ip/secret/order/amount/path/mail/phone");

        String prompt = com.phoneserver.app.core.AiDiagCore
                .buildPrompt(s, com.phoneserver.app.core.AiDiagCore
                        .CAT_ALL);
        check(prompt.contains("只读") && prompt.contains("绝不声称")
                && !prompt.contains("secret-shop")
                && !prompt.contains("example.com")
                                && !prompt.contains("deadbeefcafe"),
                "prompt whitelist + sanitized, no identifiers/secrets");

        String local = com.phoneserver.app.core.AiDiagCore
                .localReport(s, com.phoneserver.app.core.AiDiagCore
                        .CAT_ALL);
        check(local.contains("外网通道连不上") && local.contains("固定域名落到了警告页通道") && local.contains("MariaDB 没运行") && local.contains("你来操作") && local.contains("只读诊断"), "local report findings");
        com.phoneserver.app.core.AiDiagCore.Snapshot ok =
                new com.phoneserver.app.core.AiDiagCore.Snapshot();
        ok.hasSite = true; ok.serverRunning = true;
        ok.tunnelState = "ON"; ok.dbKind = "sqlite";
        check(com.phoneserver.app.core.AiDiagCore.localReport(ok,
                        com.phoneserver.app.core.AiDiagCore.CAT_ALL)
                        .contains("正常"),
                "healthy state reports normal, never empty");
        check(com.phoneserver.app.core.AiDiagCore.localReport(null,
                        null).contains("本地规则诊断"),
                "null snapshot still answers locally");

        check(com.phoneserver.app.core.AiDiagCore.normalizeApiUrl(
                        "https://api.example.com/v1")
                        .equals("https://api.example.com/v1/chat/completions")
                && com.phoneserver.app.core.AiDiagCore.normalizeApiUrl(
                        "https://api.example.com/v1/chat/completions/")
                        .endsWith("/chat/completions")
                && com.phoneserver.app.core.AiDiagCore.normalizeApiUrl(
                        "http://127.0.0.1:11434/v1")
                        .startsWith("http://127.0.0.1")
                && com.phoneserver.app.core.AiDiagCore.normalizeApiUrl(
                        "http://api.example.com/v1").isEmpty()
                && com.phoneserver.app.core.AiDiagCore.normalizeApiUrl(
                        "https://user:pass@api.example.com/v1").isEmpty(),
                "api url https-only, loopback http, no credentials");
        String req = com.phoneserver.app.core.AiDiagCore
                .buildRequestJson("model-x", "诊断 \"引号\" 与\\斜杠");
        check(req.contains("\"model\":\"model-x\"")
                && req.contains("\\\"引号\\\"")
                && req.contains("只读诊断助手"),
                "request json escaped + read-only system prompt");
        String resp = "{\"choices\":[{\"message\":{\"content\":"
                + "\"第一行\\n第二行 \\u4e2d\\u6587\"}}]}";
        check(com.phoneserver.app.core.AiDiagCore.parseResponse(resp)
                        .equals("第一行\n第二行 中文")
                && com.phoneserver.app.core.AiDiagCore
                        .parseResponse("{}").isEmpty()
                && com.phoneserver.app.core.AiDiagCore
                        .parseResponse(null).isEmpty(),
                "response content parsed, junk tolerated");

        String ui = read("app/src/main/java/com/phoneserver/app"
                + "/AiButlerUi.java");
        check(ui.contains("PREF_ENABLED")
                && ui.contains("safeBoolean(a, PREF_ENABLED, false)")
                && ui.contains("SecureStore.AI_BUTLER_KEY")
                && ui.contains("本地规则诊断")
                && ui.contains("setInstanceFollowRedirects(false)")
                && ui.contains("READ_ONLY_WHITELIST"),
                "butler default off, keystore key, local-first, no redirect leak");
        check(!ui.contains("ServerService.start") && !ui.contains("ServerService.stop") && !ui.contains("ServerService.restart") && !ui.contains("tunnelOn") && !ui.contains("tunnelOff") && !ui.contains("manualAction") && !ui.contains("regenerateSecret") && !ui.contains("FreeDomainSync.domain") && !ui.contains("AppState.password"),
                "butler executes nothing and reads no other secret");
        String secure = read("app/src/main/java/com/phoneserver/app"
                + "/SecureStore.java");
        check(secure.contains("AI_BUTLER_KEY"),
                "ai key name in keystore store");
        String main = read("app/src/main/java/com/phoneserver/app"
                + "/MainActivity.java");
        check(main.contains("AI 智能管家") && main.contains("PANEL_AI_WORKSPACE") && read("app/src/main/java/com/phoneserver/app"
                        + "/AiWorkspaceUi.java")
                        .contains("AI 工作空间") && main.contains("AI管家") && main.contains("服务器工作台"), "ai workspace + workbench wiring");
        check(com.phoneserver.app.core.UiPalette.DARK_BG_TOP
                        == 0xFF0B1220
                && com.phoneserver.app.core.UiPalette.DARK_ACCENT
                        == 0xFF22D3EE
                && com.phoneserver.app.core.UiPalette
                        .GRADIENT_SIGNATURE[0]
                        != com.phoneserver.app.core.UiPalette
                                .GRADIENT_SIGNATURE[1]
                && com.phoneserver.app.core.UiPalette
                        .resolveDark(com.phoneserver.app.core
                                .UiPalette.THEME_SYSTEM, true),
                "v4.1 glass gradient, theme resolve");
    }
}
