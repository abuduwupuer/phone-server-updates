import com.phoneserver.app.core.FreeDomainCore;
import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.PayWatchCore;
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
 * v3.5.0 (V4.0 stage-1 P0 reliability): persistent payment
 * outbox, tunnel identity probe, fixed-domain latest-target
 * sync queue + reconcile helpers.
 */
public final class TestReliability {
    private static int passed;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        outboxIdentity();
        outboxStates();
        outboxCodec();
        classify();
        signV2();
        probeLogic();
        probeEndpoint();
        syncQueue();
        reconcileHelpers();
        wiring();
        manualWorkbench();
        quotaLedger();
        adaptiveHealth();
        stage23Wiring();
        System.out.println("TestReliability: " + passed + " checks passed");
    }

    private static void outboxIdentity() {
        String a = PayOutboxCore.eventId("wechat", 1005, 1700000000000L,
                "0|com.tencent.mm|1|null|1000");
        String again = PayOutboxCore.eventId("wechat", 1005,
                1700000000000L, "0|com.tencent.mm|1|null|1000");
        check(a.equals(again), "same notification re-post = same event");
        String secondPayment = PayOutboxCore.eventId("wechat", 1005,
                1700000030000L, "0|com.tencent.mm|2|null|1000");
        check(!a.equals(secondPayment),
                "second same-amount payment 30s later is a new event");
        String otherChannel = PayOutboxCore.eventId("alipay", 1005,
                1700000000000L, "0|com.tencent.mm|1|null|1000");
        check(!a.equals(otherChannel), "channel separates events");
        check(a.length() == 32 && a.matches("[0-9a-f]+"),
                "event id is nonce-safe hex");
    }

    private static void outboxStates() {
        long now = 1700000000000L;
        PayOutboxCore.Event e = PayOutboxCore.newEvent("wechat", 1005,
                now, "key1", now);
        check(e.state == PayOutboxCore.State.PENDING
                && PayOutboxCore.isDue(e, now), "new event due now");
        PayOutboxCore.markSending(e, now);
        check(!PayOutboxCore.isDue(e, now + 1000),
                "sending not immediately due");
        check(PayOutboxCore.isDue(e,
                        now + PayOutboxCore.SENDING_STALE_MS + 1),
                "crashed sending reclaimed after stale window");
        PayOutboxCore.applyOutcome(e, PayOutboxCore.Outcome.RETRYABLE,
                "连不上商城", now);
        check(e.state == PayOutboxCore.State.PENDING && e.attempts == 1
                && e.nextRetryAtMs == now + 5000,
                "retryable backs off 5s first");
        check(PayOutboxCore.backoffMs(2) == 10000
                && PayOutboxCore.backoffMs(3) == 20000
                && PayOutboxCore.backoffMs(100) == 30L * 60_000L,
                "backoff doubles to 30min cap");
        PayOutboxCore.defer(e, "网站还没启动", now, 60000);
        check(e.attempts == 1
                && e.state == PayOutboxCore.State.PENDING,
                "defer does not burn attempts");
        for (int i = e.attempts; i < PayOutboxCore.MAX_ATTEMPTS; i++) {
            PayOutboxCore.applyOutcome(e,
                    PayOutboxCore.Outcome.RETRYABLE, "x", now);
        }
        check(e.state == PayOutboxCore.State.FAILED && e.terminal(),
                "budget exhausted -> FAILED manual entry, not dropped");
        PayOutboxCore.requeue(e, now);
        check(e.state == PayOutboxCore.State.PENDING && e.attempts == 0
                && PayOutboxCore.isDue(e, now),
                "manual requeue makes it due again");
        PayOutboxCore.applyOutcome(e, PayOutboxCore.Outcome.MANUAL,
                "没匹配到订单", now);
        check(e.state == PayOutboxCore.State.MANUAL,
                "unmatched -> MANUAL");
        PayOutboxCore.Event ok = PayOutboxCore.newEvent("alipay", 200,
                now, "key2", now);
        PayOutboxCore.applyOutcome(ok, PayOutboxCore.Outcome.CONFIRMED,
                "已自动确认发卡", now);
        check(ok.state == PayOutboxCore.State.DONE && ok.confirmed,
                "confirmed -> DONE");
        List<PayOutboxCore.Event> list = new ArrayList<>();
        list.add(e);
        list.add(ok);
        check(PayOutboxCore.nextDueAtMs(list, now) == -1,
                "no waiting events -> no wake");
    }

    private static void outboxCodec() {
        long now = 1700000000000L;
        PayOutboxCore.Event e = PayOutboxCore.newEvent("wechat", 1005,
                now, "key|with|pipes", now);
        e.attempts = 3;
        e.message = "连不上商城（网站没启动？）|含竖线";
        e.lastError = "错误\n换行";
        e.orderNo = "ORD-1";
        e.kind = "order";
        e.warned = true;
        List<PayOutboxCore.Event> in = new ArrayList<>();
        in.add(e);
        List<PayOutboxCore.Event> out = PayOutboxCore.decode(
                PayOutboxCore.encode(in) + "garbage line\nv1|bad\n");
        check(out.size() == 1, "codec skips bad lines");
        PayOutboxCore.Event d = out.get(0);
        check(d.id.equals(e.id) && d.amountCents == 1005
                && d.attempts == 3 && d.warned
                && d.message.equals(e.message)
                && d.lastError.equals(e.lastError)
                && d.orderNo.equals("ORD-1"),
                "codec roundtrip incl. Chinese/pipes/newlines");
        // Prune keeps every non-terminal event.
        List<PayOutboxCore.Event> many = new ArrayList<>();
        for (int i = 0; i < PayOutboxCore.MAX_TERMINAL_KEPT + 5; i++) {
            PayOutboxCore.Event t = PayOutboxCore.newEvent("wechat",
                    100 + i, now + i, "k" + i, now + i);
            t.state = PayOutboxCore.State.DONE;
            many.add(t);
        }
        PayOutboxCore.Event waiting = PayOutboxCore.newEvent("wechat",
                999, now, "waiting", now);
        many.add(0, waiting);
        List<PayOutboxCore.Event> pruned = PayOutboxCore.prune(many);
        check(pruned.size() == PayOutboxCore.MAX_TERMINAL_KEPT + 1
                && pruned.contains(waiting),
                "prune bounds terminal, never drops waiting money");
    }

    private static void classify() {
        check(PayOutboxCore.classify(
                        "{\"ok\":true,\"matched\":true,\"order_no\":\"A\"}")
                == PayOutboxCore.Outcome.CONFIRMED, "matched confirmed");
        check(PayOutboxCore.classify(
                        "{\"ok\":true,\"duplicate\":true,\"matched\":true}")
                == PayOutboxCore.Outcome.CONFIRMED,
                "duplicate matched confirmed (crash resend)");
        check(PayOutboxCore.classify(
                        "{\"ok\":true,\"duplicate\":true,\"matched\":false}")
                == PayOutboxCore.Outcome.MANUAL,
                "duplicate unmatched manual");
        check(PayOutboxCore.classify("{\"ok\":true,\"matched\":false}")
                == PayOutboxCore.Outcome.MANUAL, "unmatched manual");
        check(PayOutboxCore.classify(
                        "{\"ok\":false,\"error\":\"deliver_failed\"}")
                == PayOutboxCore.Outcome.MANUAL, "deliver failed manual");
        check(PayOutboxCore.classify(
                        "{\"ok\":false,\"error\":\"bad_sign\"}")
                == PayOutboxCore.Outcome.RETRYABLE, "bad sign retryable");
        check(PayOutboxCore.classify(
                        "{\"ok\":false,\"error\":\"vmq_disabled\"}")
                == PayOutboxCore.Outcome.RETRYABLE, "disabled retryable");
        check(PayOutboxCore.classify("") == PayOutboxCore.Outcome.RETRYABLE
                && PayOutboxCore.classify(null)
                        == PayOutboxCore.Outcome.RETRYABLE
                && PayOutboxCore.classify("<html>502</html>")
                        == PayOutboxCore.Outcome.RETRYABLE,
                "unknown/empty retryable, never dropped");
    }

    private static void signV2() {
        // Known vector, computed independently (HMAC-SHA256).
        String sign = PayWatchCore.signV2("vmq_secret", "wechat", 1005,
                1700000000L, "abc123", true, "abc123");
        check(sign.equals("856682e6fd67323be59ee63fa7bfee596ef83328ed10"
                        + "afa5dd2d5be77f05e58d"),
                "v2 sign known vector: " + sign);
        String real = PayWatchCore.signV2("vmq_secret", "wechat", 1005,
                1700000000L, "abc123", false, "abc123");
        check(!sign.equals(real),
                "test flag is covered by the signature");
        String body = PayWatchCore.callbackBodyV2("vmq_secret",
                "wechat", 1005, 1700000000L, "abc123", false, "abc123");
        check(body.contains("test=0") && body.contains("event_id=abc123")
                && body.contains("nonce=abc123")
                && body.contains("sign=" + real),
                "v2 body carries signed test=0 + event id");
        String testBody = PayWatchCore.callbackBodyV2("vmq_secret",
                "wechat", 1, 1700000000L, "n1", true, "n1");
        check(testBody.contains("test=1"), "v2 test body test=1");
        // Legacy form unchanged for already-installed shops.
        String legacy = PayWatchCore.callbackBody("vmq_secret",
                "wechat", 1005, 1700000000L, "abc123", false);
        check(legacy.contains("sign=" + PayWatchCore.sign("vmq_secret",
                        "wechat", 1005, 1700000000L, "abc123"))
                && !legacy.contains("test="),
                "legacy body unchanged");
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
        check(manifest.contains("android:versionName=\"3.6.0\"")
                && manifest.contains("android:versionCode=\"76\""),
                "version 3.6.0/76");
        String payWatch = read(
                "app/src/main/java/com/phoneserver/app/PayWatch.java");
        check(payWatch.contains("pay_outbox.txt")
                && payWatch.contains("enqueueReceipt")
                && payWatch.contains("kickOutbox")
                && payWatch.contains("retryFailedOutbox")
                && !payWatch.contains("AttemptGate.Dedupe"),
                "outbox wired, 90s amount dedupe gone");
        String service = read(
                "app/src/main/java/com/phoneserver/app/PayWatchService.java");
        check(service.contains("enqueueReceipt")
                && service.contains("getPostTime")
                && service.contains("getKey")
                && service.contains("FLAG_GROUP_SUMMARY"),
                "listener enqueues with notification identity");
        check(read("app/src/main/java/com/phoneserver/app/BootReceiver.java")
                        .contains("kickOutbox")
                && read("app/src/main/java/com/phoneserver/app/"
                        + "PhoneServerApplication.java")
                        .contains("kickOutbox")
                && read("app/src/main/java/com/phoneserver/app/"
                        + "ServerService.java").contains("kickOutbox"),
                "boot/app-start/server-start flush outbox");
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

    // ---- v3.6.0 stage 2: manual workbench ----
    private static void manualWorkbench() {
        long now = 1700000000000L;
        // Reason / candidates parsing from shop responses.
        check("ambiguous".equals(PayOutboxCore.reasonOf(
                        "{\"matched\":false,\"reason\":\"ambiguous\","
                        + "\"candidates\":[\"A1\",\"B2\"]}")),
                "ambiguous reason parsed");
        check("A1,B2".equals(PayOutboxCore.candidatesOf(
                        "{\"candidates\":[\"A1\", \"B2\"]}")),
                "candidates parsed");
        check("late".equals(PayOutboxCore.reasonOf(
                        "{\"matched\":false,\"reason\":\"late\"}")),
                "late reason parsed");
        check("unmatched".equals(PayOutboxCore.reasonOf(
                        "{\"matched\":false,\"reason\":\"unmatched\"}")),
                "unmatched reason parsed");
        check(PayOutboxCore.classify(
                        "{\"matched\":false,\"reason\":\"ambiguous\"}")
                        == PayOutboxCore.Outcome.MANUAL
                && PayOutboxCore.classify(
                        "{\"matched\":false,\"reason\":\"late\"}")
                        == PayOutboxCore.Outcome.MANUAL,
                "ambiguous/late go manual, never auto-deliver");
        // MANUAL resend: fresh nonce; FAILED resend: same nonce.
        PayOutboxCore.Event m = PayOutboxCore.newEvent("wechat",
                1005, now, "k1", now);
        PayOutboxCore.applyOutcome(m, PayOutboxCore.Outcome.MANUAL,
                "歧义", now);
        m.reason = "ambiguous"; m.candidates = "A1,B2";
        String oldNonce = m.nonce();
        PayOutboxCore.resend(m, now + 1000);
        check(m.state == PayOutboxCore.State.PENDING
                && !m.nonce().equals(oldNonce)
                && m.nonce().equals(m.id + "r1")
                && m.audit.contains("人工重发"),
                "manual resend fresh nonce + audit");
        PayOutboxCore.Event f = PayOutboxCore.newEvent("wechat",
                1005, now, "k2", now);
        f.state = PayOutboxCore.State.FAILED; f.reason = "failed";
        String fNonce = f.nonce();
        PayOutboxCore.resend(f, now);
        check(f.nonce().equals(fNonce) && f.resendCount == 0,
                "failed resend keeps nonce (unknown delivery)");
        // Resolve confirm / reject are terminal + audited.
        PayOutboxCore.Event c = PayOutboxCore.newEvent("alipay",
                2005, now, "k3", now);
        c.state = PayOutboxCore.State.MANUAL; c.reason = "late";
        PayOutboxCore.resolveConfirmed(c, "ORD9", now);
        check(c.state == PayOutboxCore.State.RESOLVED && c.terminal()
                && c.confirmed && "ORD9".equals(c.orderNo)
                && c.audit.contains("ORD9"),
                "manual confirm resolves + audit");
        PayOutboxCore.Event r = PayOutboxCore.newEvent("alipay",
                2005, now, "k4", now);
        r.state = PayOutboxCore.State.MANUAL;
        PayOutboxCore.resolveRejected(r, now);
        check(r.state == PayOutboxCore.State.RESOLVED
                && !r.confirmed && "rejected".equals(r.reason),
                "manual reject resolves, no confirm");
        // v2 codec roundtrip + v1 backward compat.
        m.reason = "ambiguous"; m.candidates = "A1,B2";
        java.util.List<PayOutboxCore.Event> in =
                new java.util.ArrayList<>();
        in.add(m); in.add(c);
        java.util.List<PayOutboxCore.Event> out =
                PayOutboxCore.decode(PayOutboxCore.encode(in));
        check(out.size() == 2
                && "ambiguous".equals(out.get(0).reason)
                && "A1,B2".equals(out.get(0).candidates)
                && out.get(0).resendCount == 1
                && out.get(0).audit.equals(m.audit)
                && out.get(1).state == PayOutboxCore.State.RESOLVED,
                "v2 codec roundtrip workbench fields");
        String v1 = "v1|abc123|wechat|1005|" + now + "|" + now
                + "|0|" + now + "|MANUAL|0|1|0|order||"
                + java.util.Base64.getUrlEncoder().withoutPadding()
                        .encodeToString("没匹配".getBytes(
                                java.nio.charset.StandardCharsets.UTF_8))
                + "|\n";
        java.util.List<PayOutboxCore.Event> old =
                PayOutboxCore.decode(v1);
        check(old.size() == 1
                && old.get(0).state == PayOutboxCore.State.MANUAL
                && old.get(0).resendCount == 0
                && old.get(0).nonce().equals("abc123"),
                "v1 outbox lines from 3.5.0 still decode");
        // v3 manual signature covers action + order.
        String body = PayWatchCore.manualBody("vmq_secret",
                "wechat", 1005, 1700000000L, "nonce1", "ev1",
                "manual_confirm", "ORD9");
        check(body.contains("action=manual_confirm")
                && body.contains("order_no=ORD9")
                && body.contains("sign=" + PayWatchCore.signV3(
                        "vmq_secret", "wechat", 1005, 1700000000L,
                        "nonce1", false, "ev1", "manual_confirm",
                        "ORD9")),
                "v3 manual body signed");
        check(!PayWatchCore.signV3("vmq_secret", "wechat", 1005,
                        1700000000L, "nonce1", false, "ev1",
                        "manual_confirm", "ORD9")
                .equals(PayWatchCore.signV3("vmq_secret", "wechat",
                        1005, 1700000000L, "nonce1", false, "ev1",
                        "manual_confirm", "OTHER")),
                "picked order inside signature");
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
        String payWatch = read(
                "app/src/main/java/com/phoneserver/app/PayWatch.java");
        check(payWatch.contains("boundSiteMissing")
                && payWatch.contains("manualAction")
                && payWatch.contains("resendEvent")
                && !payWatch.contains(
                        "if (site == null) site = store.loadSite"),
                "bound site deleted: no silent fallback, workbench wired");
        String ui = read(
                "app/src/main/java/com/phoneserver/app/PayWatchUi.java");
        check(ui.contains("待人工处理")
                && ui.contains("选订单确认")
                && ui.contains("驳回")
                && ui.contains("重发"),
                "workbench UI present");
        String server = read(
                "app/src/main/java/com/phoneserver/app/ServerService.java");
        check(server.contains("tunnelmoleLedgerWaitMs")
                && server.contains("retryDelayAlignedMs")
                && server.contains("healthIntervalMs")
                && server.contains("namedRetryable")
                && server.contains("tunnel-custom-first-probe"),
                "ledger + aligned retry + adaptive health + named loop");
        // Template qrpay.php inside the zip.
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(
                "app/src/main/assets/templates/faka-app-ready.zip")) {
            String php = new String(zip.getInputStream(
                    zip.getEntry("includes/qrpay.php")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            check(php.contains("VMQ_QUARANTINE_MINUTES")
                    && php.contains("'reason' => 'ambiguous'")
                    && php.contains("'reason' => 'late'")
                    && php.contains("handleManualAction")
                    && php.contains("manual_confirm")
                    && php.contains("amount_mismatch"),
                    "template quarantine/ambiguous/late/manual");
        }
        check(read("docs/PAYMENT-MANUAL.md").contains("隔离期"),
                "manual-handling doc present");
    }
}
