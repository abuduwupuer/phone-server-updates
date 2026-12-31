package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java helpers for public-access tunnels. v1.5: several free,
 * account-less providers are tried in order until one yields a URL,
 * because any single provider (notably Cloudflare Quick Tunnel from
 * mainland-China mobile networks) can be unreachable. Kept Android-free
 * so the desktop test suite can verify the parsing logic that decides
 * which URL we show the user.
 */
public final class TunnelCore {

    /** Public quick-tunnel hostnames look like https://word-word.trycloudflare.com */
    private static final Pattern QUICK_TUNNEL_URL =
            Pattern.compile("https://([a-z0-9][a-z0-9-]*)\\.trycloudflare\\.com\\b");

    /** Hosts that appear in cloudflared logs but are NOT the public site URL. */
    private static final String[] NON_SITE_HOSTS = {"api", "www", "developers"};

    private TunnelCore() { }

    /**
     * Extract the public site URL from one line of cloudflared output.
     * Returns null when the line has no usable URL. The API endpoint
     * (api.trycloudflare.com) is explicitly rejected: it shows up in error
     * messages and must never be presented as the site address.
     */
    public static String parsePublicUrl(String line) {
        if (line == null) return null;
        Matcher m = QUICK_TUNNEL_URL.matcher(line);
        while (m.find()) {
            String host = m.group(1);
            boolean skip = false;
            for (String bad : NON_SITE_HOSTS) {
                if (bad.equals(host)) { skip = true; break; }
            }
            if (!skip) return "https://" + host + ".trycloudflare.com";
        }
        return null;
    }

    /** Command line for an account-less Quick Tunnel to the local server. */
    public static List<String> buildCommand(String binaryPath, int localPort) {
        List<String> cmd = new ArrayList<>();
        cmd.add(binaryPath);
        cmd.add("tunnel");
        // http2 (TCP) is far more reliable than QUIC/UDP on home and mobile
        // networks; QUIC is frequently blocked and then the URL serves 530.
        cmd.add("--protocol");
        cmd.add("http2");
        // Broken/partial IPv6 on mobile networks is a common cause of
        // edge dial failures; the quick-tunnel API + edge work over IPv4.
        cmd.add("--edge-ip-version");
        cmd.add("4");
        cmd.add("--no-autoupdate");
        cmd.add("--url");
        cmd.add("http://127.0.0.1:" + localPort);
        return cmd;
    }

    /** v6.4.2 backup Cloudflare route: QUIC/UDP instead of
     *  http2/TCP, edge IP version auto. When the network blocks
     *  one transport (7844 TCP vs UDP) the other may still pass;
     *  same no-warning trycloudflare URL. */
    public static List<String> buildCommandQuic(String binaryPath,
                                                int localPort) {
        List<String> cmd = new ArrayList<>();
        cmd.add(binaryPath);
        cmd.add("tunnel");
        cmd.add("--protocol");
        cmd.add("quic");
        cmd.add("--edge-ip-version");
        cmd.add("auto");
        cmd.add("--no-autoupdate");
        cmd.add("--url");
        cmd.add("http://127.0.0.1:" + localPort);
        return cmd;
    }

    /**
     * Command line for a named (own-domain) tunnel. The token is passed via
     * the TUNNEL_TOKEN environment variable, never on the command line, so
     * it cannot leak through process listings or logs.
     */
    public static List<String> buildNamedCommand(String binaryPath) {
        List<String> cmd = new ArrayList<>();
        cmd.add(binaryPath);
        cmd.add("tunnel");
        cmd.add("--protocol");
        cmd.add("http2");
        cmd.add("--edge-ip-version");
        cmd.add("4");
        cmd.add("--no-autoupdate");
        cmd.add("run");
        return cmd;
    }

    /** True when a log line means the tunnel connection is actually up. */
    public static boolean isConnectedLine(String line) {
        if (line == null) return false;
        String s = line.toLowerCase();
        return s.contains("connection established")
                || s.contains("registered tunnel connection");
    }

    /**
     * Turn a raw cloudflared failure line into plain Chinese the user can act
     * on. Returns null when the line is not a recognizable failure.
     */
    public static String friendlyError(String line) {
        if (line == null) return null;
        String s = line.toLowerCase();
        if (s.contains("failed to request quick tunnel")
                || s.contains("failed to request quicktunnel")) {
            return "向 Cloudflare 申请外网网址失败。请检查手机网络（关掉 VPN 再试，或换个 Wi-Fi/流量）。";
        }
        if (s.contains("no such host") || s.contains("server misbehaving")
                || s.contains("dial tcp") && s.contains("lookup")) {
            return "网络域名解析失败（DNS）。请检查手机网络，关掉 VPN/代理再试。";
        }
        if (s.contains("connection refused") && s.contains("127.0.0.1")) {
            return "本地服务器没有在运行，外网通道连不上它。请先启动服务器再开启外网访问。";
        }
        if (s.contains("permission denied") || s.contains("operation not permitted")) {
            return "系统不允许运行外网通道组件。这台手机的系统限制较严，请把截图发给开发者。";
        }
        if (s.contains("tls:") || s.contains("certificate")) {
            return "安全连接（TLS）失败，可能是网络被拦截或手机时间不对。请校对手机时间并换个网络再试。";
        }
        if (s.contains("invalid tunnel secret") || s.contains("unauthorized")
                || s.contains("authentication") && s.contains("fail")
                || s.contains("token") && (s.contains("invalid") || s.contains("expired"))) {
            return "域名隧道的 Token 不对或已失效。去 Cloudflare Zero Trust 里重新复制 Token，粘贴到「域名」页再试。";
        }
        if (s.contains("429") || s.contains("too many requests")
                || s.contains("rate limit")) {
            return "免费外网通道被限流了。等几分钟再试，或不要频繁开关。";
        }
        return null;
    }

    // ---- multi-provider free tunnels (v1.5) -------------------------------

    /** One free, account-less public tunnel provider. */
    public static final class Provider {
        public final String id;
        public final String label;
        /** Plain-Chinese lifetime/limit note shown with the URL. */
        public final String limitNote;
        /** Per-attempt timeout; the next provider starts after this. */
        public final long timeoutMs;
        /** True when a browser visitor first sees the provider's own
         *  warning/screening page (Pinggy/Serveo free tiers). Verified
         *  2026-12-25: Pinggy docs say the free screening page can only
         *  be skipped by API clients sending X-Pinggy-No-Screen or a
         *  custom User-Agent; ordinary browsers cannot, only Pro
         *  removes it. Serveo free likewise. localhost.run and
         *  Cloudflare Quick Tunnel show no such page. */
        public final boolean visitorScreen;
        Provider(String id, String label, String limitNote, long timeoutMs,
                 boolean visitorScreen) {
            this.id = id; this.label = label;
            this.limitNote = limitNote; this.timeoutMs = timeoutMs;
            this.visitorScreen = visitorScreen;
        }
        /** One plain line for the UI: will visitors see a prompt page? */
        public String screenNote() {
            return visitorScreen
                    ? "访客第一次打开会先看到通道的英文提示页，点红色的"
                      + "「Enter site」就能进你的网站（这是免费通道的"
                      + "规定，关不掉；点「换一条通道」可试无提示页的）"
                    : "访客打开直接进你的网站，没有提示页";
        }
    }

    /**
     * Attempt order for free mode. SSH-over-443 providers first: port 443
     * passes mobile/carrier firewalls that block SSH 22, QUIC/UDP and the
     * Cloudflare quick-tunnel API. Cloudflare stays in the list (best URL
     * quality when reachable); bore is the last-resort raw TCP channel
     * (plain http URL with a random port).
     */
    public static List<Provider> freeProviders() {
        List<Provider> list = new ArrayList<>();
        // v3.4.4: no-screen channels first, always. localhost.run,
        // Cloudflare and tunnelmole (https, no screen; tunnelmole
        // added v3.4.6 after the others all failed on the user's
        // network - free, no signup, no warning page), then bore
        // (http, no screen), then Serveo (warning page), Pinggy
        // LAST only: its free Enter-site screening page must never
        // be the default when any no-screen channel can connect.
        list.add(new Provider("localhostrun", "localhost.run 通道",
                "免费网址每次重启都会变，速度有限制；访客打开直接进网站，"
                + "没有提示页", 25000, false));
        list.add(new Provider("cloudflare", "Cloudflare 通道",
                "免费网址每次重启都会变；访客打开直接进网站，没有提示页",
                30000, false));
        list.add(new Provider("cloudflare-quic", "Cloudflare 备用通道",
                "和 Cloudflare 通道同一家、换一种连接方式（UDP），"
                + "主通道连不上时自动试它；访客打开直接进网站，"
                + "没有提示页", 25000, false));
        list.add(new Provider("tunnelmole", "tunnelmole 通道",
                "免费网址每次重启都会变，最长约 12 小时；访客打开直接进"
                + "网站，没有提示页。免费版每小时最多开 10 次，APP 会"
                + "自动控制重试次数，不用手动反复开关", 25000, false));
        list.add(new Provider("bore", "bore 通道",
                "网址是 http（不是 https）带随机端口，每次重启都会变；"
                + "访客打开直接进网站，没有提示页", 20000, false));
        list.add(new Provider("serveo", "Serveo 通道",
                "免账号网址约 10 分钟有效，到期会自动换新网址（记得重新发给别人）；"
                + "访客第一次打开会先看到 Serveo 的警告页，点继续即可",
                25000, true));
        list.add(new Provider("pinggy", "Pinggy 通道",
                "免费网址约 60 分钟有效，到期会自动换新网址（记得重新发给别人）；"
                + "访客第一次打开会先看到 Pinggy 的英文提示页，"
                + "点红色的「Enter site」就能进", 30000, true));
        return list;
    }

    /** v3.4.10: channels with NO visitor warning page only. When a
     *  fixed free domain is configured these are the ONLY channels
     *  allowed: Pinggy/Serveo are disabled outright (not just last),
     *  because the Worker proxy forwarding to them still served
     *  their Enter-site screening page on the user's own domain. */
    public static List<Provider> noScreenProviders() {
        List<Provider> out = new ArrayList<>();
        for (Provider pr : freeProviders())
            if (!pr.visitorScreen) out.add(pr);
        return out;
    }
    public static boolean isWarningProviderId(String id) {
        Provider pr = providerById(id);
        return pr != null && pr.visitorScreen;
    }
    /** True for a tunnel URL whose visitors hit a warning page
     *  (Pinggy free / Serveo free hosts), whatever provider made it. */
    public static boolean isWarningTunnelUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return u.contains("pinggy") || u.contains("serveo.net")
                || u.contains("serveousercontent.com");
    }

    public static Provider providerById(String id) {
        if (id == null) return null;
        for (Provider p : freeProviders()) if (p.id.equals(id)) return p;
        return null;
    }

    /**
     * Order for 「换一条通道」: start from the provider after the
     * current one and wrap around, so switching always tries a
     * different channel first but can still fall back to all.
     */
    public static List<Provider> rotatedProviders(String currentId) {
        List<Provider> all = freeProviders();
        int idx = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(currentId)) { idx = i; break; }
        }
        if (idx < 0) return all;
        List<Provider> out = new ArrayList<>();
        for (int i = 1; i <= all.size(); i++) {
            out.add(all.get((idx + i) % all.size()));
        }
        return out;
    }


    // ---- v2.6.3 speed race / health --------------------------------------
    /** Endpoint probed (TCP connect timing) before choosing a channel. */
    public static String probeHost(String id) {
        if (id == null) return null;
        switch (id) {
            case "localhostrun": return "localhost.run";
            case "cloudflare":
            case "cloudflare-quic": return "api.trycloudflare.com";
            case "pinggy": return "free.pinggy.io";
            case "serveo": return "serveo.net";
            case "bore": return "bore.pub";
            case "tunnelmole": return "service.tunnelmole.com";
            default: return null;
        }
    }
    public static int probePort(String id) {
        if (id == null) return 443;
        switch (id) {
            case "localhostrun": return 22;
            case "bore": return 7835;
            case "tunnelmole": return 8083;
            default: return 443;
        }
    }
    /**
     * Race order: STRICT tiers, latency only within a tier (v3.4.4).
     * Tier 0: no-screen https (localhost.run, Cloudflare, tunnelmole).
     * Tier 1: bore (no screen, plain http).
     * Tier 2: Serveo (warning page). Tier 3: Pinggy (Enter-site
     * screening page) - last resort only, however fast it probes.
     * The old +400ms penalty let fast Pinggy (SSH 443) beat slower
     * no-screen channels, so visitors hit the warning page even
     * though a no-screen channel was reachable; the remembered
     * fastest bonus compounded it. Preferred bonus now applies
     * only within its tier. Excluded (manual switch) goes after
     * all tiers but is still tried if everything else fails.
     * Unreachable-in-probe channels sort after reachable ones
     * within their tier (probe can false-negative), never jumping
     * a tier: a reachable Pinggy must not pre-empt even an
     * unprobed no-screen channel, which gets its real attempt.
     */
    public static List<Provider> raceOrder(Map<String, Long> latencyMs,
                                           String preferredId,
                                           String excludeId) {
        return raceOrder(latencyMs, preferredId, excludeId, false);
    }
    /** noScreenOnly (fixed domain configured): warning-page channels
     *  are removed entirely, even as last resort / manual switch.
     *  If every no-screen channel fails the caller retries with
     *  backoff instead of ever landing on Pinggy/Serveo. */
    public static List<Provider> raceOrder(Map<String, Long> latencyMs,
                                           String preferredId,
                                           String excludeId,
                                           boolean noScreenOnly) {
        List<Provider> all = noScreenOnly
                ? noScreenProviders() : freeProviders();
        all.sort((a, b) -> {
            int ta = raceTier(a, excludeId), tb = raceTier(b, excludeId);
            if (ta != tb) return Integer.compare(ta, tb);
            return Long.compare(raceScore(a, latencyMs, preferredId, excludeId),
                    raceScore(b, latencyMs, preferredId, excludeId));
        });
        return all;
    }
    static int raceTier(Provider p, String excludeId) {
        if (p.id.equals(excludeId)) return 99;
        if ("pinggy".equals(p.id)) return 3;
        if (p.visitorScreen) return 2;
        if ("bore".equals(p.id)) return 1;
        return 0; // localhost.run / Cloudflare / tunnelmole
    }
    static long raceScore(Provider p, Map<String, Long> latencyMs,
                          String preferredId, String excludeId) {
        Long ms = latencyMs == null ? null : latencyMs.get(p.id);
        long score = (ms == null || ms < 0) ? 100_000L : ms;
        if (p.id.equals(preferredId)) score -= 150;
        return score;
    }
    /** Plain speed rating for a measured round-trip. */
    public static String ratingFor(long ms) {
        if (ms < 0) return "还没测速";
        if (ms <= 300) return "很快";
        if (ms <= 800) return "正常";
        if (ms <= 2000) return "偏慢";
        return "很慢";
    }
    public static String speedNote(String label, long ms, boolean screen) {
        if (ms < 0) return label + " · 正在测速…";
        return label + " · 延迟约 " + ms + " 毫秒（" + ratingFor(ms) + "）"
                + (screen ? " · 访客先点 Enter site" : " · 访客直接进网站");
    }
    /** Free-channel lifetime; 0 = no known fixed expiry. */
    public static long lifetimeMs(String id) {
        if ("pinggy".equals(id)) return 60L * 60 * 1000;
        if ("serveo".equals(id)) return 10L * 60 * 1000;
        if ("tunnelmole".equals(id)) return 12L * 60 * 60 * 1000;
        return 0;
    }
    /** Renew (fresh URL) this long after connecting, before expiry. */
    public static long renewAfterMs(String id) {
        long life = lifetimeMs(id);
        return life == 0 ? 0 : life - 5L * 60 * 1000;
    }
    /** Auto-switch after this many consecutive health-probe failures. */
    public static boolean shouldAutoSwitch(int consecutiveFailures) {
        return consecutiveFailures >= 3;
    }

    // ---- v3.5.0 identity health probe ----
    // The old probe counted ANY HTTP status as alive, so a dead
    // tunnel serving the provider's error page, a screening /
    // warning page, or a redirect to nowhere all looked healthy
    // and the fixed domain kept pointing at a corpse. The probe
    // now asks for a fixed path that only this app's own HTTP
    // server answers, with a fixed marker in body + header.
    // Alive means: status 200 AND the marker came back, i.e.
    // the request really travelled the tunnel and reached the
    // site on this phone. Warning pages, error pages and
    // redirects are dead by definition.

    /** Fixed probe path answered by HttpServerCore / nginx tpl. */
    public static final String PROBE_PATH = "/__phoneserver_probe__";
    /** Fixed marker the probe endpoint returns. */
    public static final String PROBE_MARKER = "phoneserver-probe-ok-v1";
    /** Response header carrying the same marker. */
    public static final String PROBE_HEADER = "X-PhoneServer-Probe";

    /** Probe URL for a public tunnel/domain URL (cache-busted). */
    public static String probeUrl(String publicUrl, long nowMs) {
        if (publicUrl == null) return null;
        String base = publicUrl.trim();
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            return null;
        }
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        // Keep only scheme://authority from the public URL.
        int path = base.indexOf('/', base.indexOf("://") + 3);
        if (path >= 0) base = base.substring(0, path);
        return base + PROBE_PATH + "?_ps=" + nowMs;
    }

    /** True only when the response provably came from this app. */
    public static boolean isProbeAlive(int status, String body,
                                       String headerValue) {
        if (status != 200) return false;
        if (PROBE_MARKER.equals(headerValue == null
                ? "" : headerValue.trim())) return true;
        return body != null && body.contains(PROBE_MARKER);
    }

    /** True when a request target is the probe path (query ok). */
    public static boolean isProbePath(String target) {
        if (target == null) return false;
        String p = target;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int h = p.indexOf('#');
        if (h >= 0) p = p.substring(0, h);
        return PROBE_PATH.equals(p);
    }

    private static final Pattern PINGGY_URL = Pattern.compile(
            "https://[a-z0-9][a-z0-9-]*\\.(?:a\\.free\\.pinggy\\.link|free\\.pinggy\\.net|run\\.pinggy-free\\.link|a\\.pinggy\\.link|pinggy\\.link)\\b");
    private static final Pattern LOCALHOST_RUN_URL = Pattern.compile(
            "https://[a-z0-9][a-z0-9-]*\\.lhr\\.life\\b");
    private static final Pattern TUNNELMOLE_URL = Pattern.compile(
            "https://[a-z0-9][a-z0-9-]*\\.tunnelmole\\.net\\b");
    private static final Pattern SERVEO_URL = Pattern.compile(
            "https://[a-z0-9][a-z0-9-]*\\.(?:serveousercontent\\.com|serveo\\.net)\\b");

    /**
     * Extract the public URL for a provider from one line of its output.
     * Returns null when the line carries no usable URL for that provider.
     * Banner/documentation URLs of the provider itself are rejected by
     * matching only the tunnel hostname shapes.
     */
    public static String parseProviderUrl(String providerId, String line) {
        if (line == null || providerId == null) return null;
        switch (providerId) {
            case "cloudflare":
            case "cloudflare-quic":
                return parsePublicUrl(line);
            case "pinggy": {
                Matcher m = PINGGY_URL.matcher(line);
                return m.find() ? m.group() : null;
            }
            case "localhostrun": {
                Matcher m = LOCALHOST_RUN_URL.matcher(line);
                return m.find() ? m.group() : null;
            }
            case "tunnelmole": {
                Matcher m = TUNNELMOLE_URL.matcher(line);
                return m.find() ? m.group() : null;
            }
            case "serveo": {
                Matcher m = SERVEO_URL.matcher(line);
                while (m.find()) {
                    String url = m.group();
                    // serveo.net itself / www are the provider site, not a tunnel.
                    if (!url.equals("https://serveo.net")
                            && !url.startsWith("https://www.")) return url;
                }
                return null;
            }
            default:
                return null;
        }
    }

    /** bore protocol: null-delimited JSON frames on bore.pub:7835. */
    public static String boreHelloFrame() { return "{\"Hello\":0}"; }
    public static String boreAcceptFrame(String uuid) {
        return "{\"Accept\":\"" + uuid + "\"}";
    }

    /** Parse a bore server frame. Returns "hello:<port>", "conn:<uuid>",
        "heartbeat", "error:<msg>", "challenge", or null if unrecognized. */
    public static String parseBoreFrame(String frame) {
        if (frame == null) return null;
        String f = frame.trim();
        if (f.equals("\"Heartbeat\"")) return "heartbeat";
        Matcher hello = Pattern.compile("\\{\"Hello\":(\\d+)\\}").matcher(f);
        if (hello.matches()) return "hello:" + hello.group(1);
        Matcher conn = Pattern.compile(
                "\\{\"Connection\":\"([0-9a-fA-F-]{36})\"\\}").matcher(f);
        if (conn.matches()) return "conn:" + conn.group(1);
        Matcher err = Pattern.compile("\\{\"Error\":\"(.*)\"\\}").matcher(f);
        if (err.matches()) return "error:" + err.group(1);
        if (f.startsWith("{\"Challenge\":")) return "challenge";
        return null;
    }

    /**
     * Plain-Chinese reason for an SSH tunnel failure, from the raw
     * exception/output text. Never returns null: the fallback keeps a
     * trimmed raw detail so the log/report stays diagnosable.
     */
    public static String friendlySshError(String raw) {
        String s = raw == null ? "" : raw.toLowerCase();
        if (s.contains("unknownhost") || s.contains("no such host")
                || s.contains("unable to resolve") || s.contains("name or service")) {
            return "域名解析失败（DNS），当前网络可能拦截了这个通道";
        }
        if (s.contains("hostkey") || s.contains("host key")
                || s.contains("reject hostkey") || s.contains("fingerprint")) {
            return "通道服务器身份校验没通过（主机密钥对不上），已拒绝连接以防冒充";
        }
        if (s.contains("auth fail") || s.contains("authentication failed")
                || s.contains("permission denied")) {
            return "通道拒绝了免账号登录（可能临时限流）";
        }
        if (s.contains("timeout") || s.contains("timed out")) {
            return "连接超时，当前网络可能连不上这个通道";
        }
        if (s.contains("connection refused")) {
            return "连接被拒绝，当前网络可能拦截了这个通道";
        }
        if (s.contains("network is unreachable") || s.contains("no route")) {
            return "网络不通（没有可用网络或被 VPN/代理拦截）";
        }
        if (s.contains("forward") && (s.contains("fail") || s.contains("denied")
                || s.contains("not allowed"))) {
            return "通道不允许转发（可能临时限流）";
        }
        String detail = raw == null ? "" : raw.trim();
        if (detail.length() > 120) detail = detail.substring(0, 120);
        return detail.isEmpty() ? "连接失败（没有更多信息）"
                : "连接失败：" + detail;
    }

    /** "第 2/5 个通道（localhost.run 通道）…" progress line for the UI. */
    public static String attemptProgress(int index, int total, Provider p) {
        return "正在尝试第 " + (index + 1) + "/" + total + " 个通道（"
                + p.label + (p.visitorScreen ? "，访客会看到提示页"
                        : "，访客直接进网站")
                + "），连不上会自动换下一个…";
    }

    /** Final all-providers-failed summary, one line per provider. */
    public static String failureSummary(List<String> providerReasons) {
        StringBuilder sb = new StringBuilder(
                "所有免费外网通道都连不上（本地/局域网访问不受影响）。逐个原因：\n");
        for (String r : providerReasons) sb.append("· ").append(r).append("\n");
        sb.append("有提示页的通道只作最后兜底：无提示页通道全部"
                + "失败后才会用；已配置固定域名时永不启用有提示页"
                + "通道，固定域名不会跳到警告页。\n");
        sb.append("不用手动重试：APP 会在后台自动重试，网络一恢复"
                + "（比如关掉 VPN、换 Wi-Fi/流量）会立刻再试，连上后"
                + "发通知告诉你新网址。一直连不上就点外网卡片里的"
                + "「外网通道诊断」，把诊断结果复制发给开发者。");
        return sb.toString();
    }

    // ---- v3.4.6 tunnelmole free-quota gate ----

    /**
     * tunnelmole free tier allows 10 tunnels/hour. The all-channels
     * retry chain reruns every 1/2/5/10 minutes, which would burn
     * that quota (and a quota rejection helps nobody), so tunnelmole
     * attempts are spaced at least 10 minutes apart: at most ~6 per
     * hour from this app, leaving headroom. Other channels are not
     * gated. Returns ms still to wait, 0 = may attempt now.
     */
    public static final long TUNNELMOLE_MIN_INTERVAL_MS = 5L * 60 * 1000;

    public static long tunnelmoleWaitMs(long lastAttemptAtMs, long nowMs) {
        if (lastAttemptAtMs <= 0) return 0;
        long wait = lastAttemptAtMs + TUNNELMOLE_MIN_INTERVAL_MS - nowMs;
        return wait > 0 ? wait : 0;
    }

    /** "tunnelmole 通道冷却中…" reason while the quota gate is closed. */
    public static String tunnelmoleCooldownNote(long waitMs) {
        long min = Math.max(1, (waitMs + 59999) / 60000);
        return "为避免超过免费额度（每小时最多开 10 次），tunnelmole "
                + "通道冷却中，约 " + min + " 分钟后再试它；"
                + "这次先自动试其他通道";
    }

    // ---- v2.10.8 automatic retry after all channels fail ----

    /**
     * Backoff before retry attempt N (1-based): 1, 2, 5, then
     * 10 minutes forever. The whole chain itself takes a while
     * and probes five endpoints, so a flat short interval would
     * burn battery and hammer free providers; 10 minutes is the
     * steady state, and a network change retries immediately
     * regardless of the timer.
     */
    public static long retryDelayMs(int attempt) {
        // v6.4.2: faster early ladder (30s/1m/2m/5m/10m) - most
        // outages here are transient (VPN toggle, quota window,
        // carrier blip) and a 1-minute first wait felt dead.
        if (attempt <= 1) return 30_000L;
        if (attempt == 2) return 60_000L;
        if (attempt == 3) return 2 * 60_000L;
        if (attempt == 4) return 5 * 60_000L;
        return 10 * 60_000L;
    }

    /** "约 2 分钟后自动重试（第 2 次）" for UI / notification. */
    public static String retryNote(int attempt, long delayMs) {
        String when = delayMs < 60000L
                ? "约 " + Math.max(1, delayMs / 1000) + " 秒后再试"
                : "约 " + Math.max(1,
                        Math.round(delayMs / 60000.0)) + " 分钟后再试";
        return "外网暂时连不上，正在自动重试：" + when
                + "（第 " + attempt + " 次），"
                + "网络恢复会立刻重试，连上后通知你新网址。"
                + "本地/局域网访问不受影响。";
    }

    // ---- v3.6.0 tunnelmole rolling-hour quota ledger ----
    // The old gate was a flat 10-minute spacing (~6/hour max,
    // and a quota rejection pushed the next try ~1h out blind).
    // Now every attempt timestamp is kept in a rolling 1-hour
    // ledger: at most TUNNELMOLE_HOURLY_CAP attempts in any
    // rolling hour (free tier is 10/hour; cap 8 leaves headroom
    // for a manual switch), attempts at least
    // TUNNELMOLE_MIN_INTERVAL_MS apart, and the wait is exactly
    // until the oldest in-window attempt leaves the window, so
    // the retry timer can align to it instead of waking early
    // and skipping tunnelmole again. A server-side quota
    // rejection sets blockedUntil, which the ledger honours.

    public static final int TUNNELMOLE_HOURLY_CAP = 8;
    public static final int TUNNELMOLE_WARN_AT = 6;
    public static final long TUNNELMOLE_WINDOW_MS = 60L * 60 * 1000;

    /** Parse "t1,t2,..." ledger text; junk entries dropped. */
    public static java.util.List<Long> parseLedger(String text) {
        java.util.List<Long> out = new ArrayList<>();
        if (text == null) return out;
        for (String part : text.split(",")) {
            try {
                long v = Long.parseLong(part.trim());
                if (v > 0) out.add(v);
            } catch (Exception ignored) { }
        }
        java.util.Collections.sort(out);
        return out;
    }

    public static String encodeLedger(java.util.List<Long> times) {
        StringBuilder sb = new StringBuilder();
        if (times != null) {
            for (Long t : times) {
                if (t == null || t <= 0) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(t);
            }
        }
        return sb.toString();
    }

    /** Attempts still inside the rolling hour at nowMs. */
    public static java.util.List<Long> ledgerInWindow(
            java.util.List<Long> times, long nowMs) {
        java.util.List<Long> out = new ArrayList<>();
        if (times != null) {
            for (Long t : times) {
                if (t != null && t > nowMs - TUNNELMOLE_WINDOW_MS
                        && t <= nowMs + TUNNELMOLE_WINDOW_MS) {
                    out.add(t);
                }
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    public static int tunnelmoleUsedInHour(
            java.util.List<Long> times, long nowMs) {
        return ledgerInWindow(times, nowMs).size();
    }

    /**
     * Ms until tunnelmole may be attempted again (0 = now):
     * max of min-interval spacing, rolling-cap expiry and a
     * server-side quota block.
     */
    public static long tunnelmoleLedgerWaitMs(
            java.util.List<Long> times, long blockedUntilMs,
            long nowMs) {
        long wait = 0;
        if (blockedUntilMs > nowMs) {
            wait = Math.max(wait, blockedUntilMs - nowMs);
        }
        java.util.List<Long> in = ledgerInWindow(times, nowMs);
        if (!in.isEmpty()) {
            long last = in.get(in.size() - 1);
            // A future-dated last attempt (clock moved / old
            // quota push) still spaces from now, not forever.
            long spacingBase = Math.min(last, nowMs);
            wait = Math.max(wait,
                    spacingBase + TUNNELMOLE_MIN_INTERVAL_MS - nowMs);
            if (in.size() >= TUNNELMOLE_HOURLY_CAP) {
                long oldest = in.get(in.size() - TUNNELMOLE_HOURLY_CAP);
                wait = Math.max(wait,
                        oldest + TUNNELMOLE_WINDOW_MS - nowMs);
            }
        }
        return wait > 0 ? wait : 0;
    }

    /** Record one attempt; returns pruned ledger to persist. */
    public static java.util.List<Long> ledgerRecord(
            java.util.List<Long> times, long nowMs) {
        java.util.List<Long> out = ledgerInWindow(times, nowMs);
        out.add(nowMs);
        return out;
    }

    /** Quota warning line, "" when comfortably under the cap. */
    public static String tunnelmoleQuotaNote(
            java.util.List<Long> times, long blockedUntilMs,
            long nowMs) {
        long wait = tunnelmoleLedgerWaitMs(times, blockedUntilMs, nowMs);
        int used = tunnelmoleUsedInHour(times, nowMs);
        if (blockedUntilMs > nowMs) {
            long min = Math.max(1, (wait + 59999) / 60000);
            return "tunnelmole 免费额度已用完，约 " + min
                    + " 分钟后恢复；期间自动用其他无提示页通道，"
                    + "不用反复开关外网（开关也恢复不了额度）";
        }
        if (used >= TUNNELMOLE_HOURLY_CAP) {
            long min = Math.max(1, (wait + 59999) / 60000);
            return "tunnelmole 本小时额度已用满（已开 " + used
                    + " 次），约 " + min + " 分钟后恢复；"
                    + "期间自动用其他通道";
        }
        if (used >= TUNNELMOLE_WARN_AT) {
            return "tunnelmole 免费额度提醒：本小时已开 " + used
                    + " 次（上限约 10 次），APP 已自动控制重试，"
                    + "请不要反复开关外网";
        }
        return "";
    }

    /**
     * Retry delay aligned to the tunnelmole cooldown (v3.6.0):
     * early retries still run on the normal backoff so other
     * channels get their chance, but once in steady state
     * (attempt >= 3) the next chain waits until tunnelmole is
     * allowed again, instead of waking every 10 minutes,
     * skipping it, and failing the same way.
     */
    public static long retryDelayAlignedMs(int attempt,
                                           long tunnelmoleWaitMs,
                                           boolean noScreenOnly) {
        long base = retryDelayMs(attempt);
        if (!noScreenOnly || attempt < 3 || tunnelmoleWaitMs <= 0) {
            return base;
        }
        return Math.min(Math.max(base, tunnelmoleWaitMs),
                TUNNELMOLE_WINDOW_MS + 5L * 60 * 1000);
    }

    // ---- v3.6.0 adaptive health-probe interval ----
    // Flat 45s forever wasted battery on a stable tunnel and
    // was slow to notice a dying one. Now: just connected or
    // recently failed -> probe soon; stable and fast -> back
    // off; slow latency -> keep a closer eye.

    public static long healthIntervalMs(int consecutiveFailures,
                                        long latencyMs,
                                        long connectedAgeMs) {
        if (consecutiveFailures > 0) {
            return consecutiveFailures >= 2 ? 10_000L : 15_000L;
        }
        if (connectedAgeMs >= 0 && connectedAgeMs < 2L * 60 * 1000) {
            return 30_000L;
        }
        if (latencyMs > 2000) return 45_000L;
        if (connectedAgeMs > 10L * 60 * 1000) return 120_000L;
        return 60_000L;
    }

    /**
     * Named (own-domain) tunnel retry backoff (v3.6.0): same
     * 1/2/5/10-minute ladder as free channels. Config errors
     * (bad token/domain) are NOT retried: retrying cannot fix
     * them and would hide the real problem.
     */
    public static boolean namedRetryable(String reason) {
        if (reason == null) return true;
        String r = reason;
        return !(r.contains("Token 不对") || r.contains("Token不对")
                || r.contains("域名格式") || r.contains("请先填")
                || r.contains("没有外网通道组件")
                || r.contains("只支持 64 位"));
    }
    public static long namedRetryDelayMs(int attempt) {
        return retryDelayMs(attempt);
    }
}
