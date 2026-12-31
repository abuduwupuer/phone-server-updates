import com.phoneserver.app.core.TunnelCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** v6.4.2 tunnel all-fail fix: extra no-screen route, two rounds,
 *  faster retry, warning channels explicit last resort only. */
public class TestV642 {
    static int passed, failed;
    static void check(String name, boolean ok) {
        if (ok) passed++;
        else { failed++; System.out.println("FAIL: " + name); }
    }
    public static void main(String[] args) throws Exception {
        String manifest = Files.readString(Path.of(
                "app/src/main/AndroidManifest.xml"), StandardCharsets.UTF_8);
        check("version 6.5.5/123",
                manifest.contains("android:versionName=\"6.5.5\"")
                && manifest.contains("android:versionCode=\"123\""));

        TunnelCore.Provider quic = TunnelCore.providerById("cloudflare-quic");
        check("cloudflare-quic no screen", quic != null && !quic.visitorScreen
                && quic.screenNote().contains("没有提示页"));
        check("no-screen set includes quic, excludes warning",
                TunnelCore.noScreenProviders().size() == 5
                && TunnelCore.noScreenProviders().stream()
                        .anyMatch(p -> p.id.equals("cloudflare-quic"))
                && TunnelCore.noScreenProviders().stream()
                        .noneMatch(p -> p.visitorScreen));
        List<String> cmd = TunnelCore.buildCommandQuic("/bin/cloudflared", 8080);
        check("quic command", cmd.contains("quic") && cmd.contains("auto")
                && cmd.contains("http://127.0.0.1:8080")
                && !cmd.contains("http2"));
        check("quic url parse", "https://abc-def.trycloudflare.com".equals(
                TunnelCore.parseProviderUrl("cloudflare-quic",
                        "https://abc-def.trycloudflare.com ready")));
        check("quic probe", "api.trycloudflare.com".equals(
                TunnelCore.probeHost("cloudflare-quic")));
        // Fixed-domain race: warning channels never appear, even
        // when they would be fastest.
        Map<String, Long> lat = Map.of("pinggy", 1L, "serveo", 2L,
                "localhostrun", -1L, "cloudflare", -1L,
                "cloudflare-quic", -1L, "tunnelmole", -1L, "bore", -1L);
        List<TunnelCore.Provider> fixed =
                TunnelCore.raceOrder(lat, "pinggy", null, true);
        check("fixed domain never warning", fixed.size() == 5
                && fixed.stream().noneMatch(p -> p.visitorScreen));
        List<TunnelCore.Provider> free =
                TunnelCore.raceOrder(lat, null, null, false);
        check("warning only last resort",
                free.get(free.size() - 1).id.equals("pinggy")
                && free.get(free.size() - 2).id.equals("serveo")
                && free.stream().limit(5).noneMatch(p -> p.visitorScreen));
        check("retry ladder faster",
                TunnelCore.retryDelayMs(1) == 30_000L
                && TunnelCore.retryDelayMs(2) == 60_000L
                && TunnelCore.retryDelayMs(3) == 120_000L
                && TunnelCore.retryDelayMs(4) == 300_000L
                && TunnelCore.retryDelayMs(9) == 600_000L);
        check("retry note seconds",
                TunnelCore.retryNote(1, 30_000L).contains("30 秒"));
        check("failure summary explicit fallback",
                TunnelCore.failureSummary(List.of("x：超时"))
                        .contains("只作最后兜底")
                && TunnelCore.failureSummary(List.of("x：超时"))
                        .contains("永不启用有提示页"));

        String svc = Files.readString(Path.of(
                "app/src/main/java/com/phoneserver/app/ServerService.java"),
                StandardCharsets.UTF_8);
        check("two rounds wired", svc.contains("round <= 2")
                && svc.contains("第一轮通道都没连上")
                && svc.contains("round == 1 ? 15000L"));
        check("quic attempt wired", svc.contains("\"cloudflare-quic\"")
                && svc.contains("buildCommandQuic"));

        System.out.println("TestV642: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
