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
        check(manifest.contains("android:versionName=\"3.5.0\"")
                && manifest.contains("android:versionCode=\"75\""),
                "version 3.5.0/75");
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
}
