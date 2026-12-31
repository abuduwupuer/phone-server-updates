package com.phoneserver.app.core;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.IDN;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Multi-site core (pure Java, desktop-testable): per-site port allocation,
 * conflict detection, domain bindings and Host-header routing.
 *
 * Routing model: the app may run one listener per site port, or a single
 * listener that dispatches by Host. {@link #route} implements the shared
 * decision so both setups behave the same:
 *   1. exact domain match (enabled sites; same-port match wins ties),
 *   2. wildcard domain match (*.example.com),
 *   3. the single enabled site bound to the local port,
 *   4. the site marked default,
 *   5. null (app answers 404 / a plain-Chinese "no such site" page).
 */
public final class MultiSiteCore {

    private MultiSiteCore() { }

    public static final int MIN_PORT = 1024;
    public static final int MAX_PORT = 65535;

    public static final class SiteBinding {
        public String id = "";
        public String name = "";
        /** Local listen port for this site; 0 = share the main listener. */
        public int port = 0;
        /** Bound domains, may include one wildcard like *.example.com. */
        public final List<String> domains = new ArrayList<>();
        public String rootPath = "";
        public boolean enabled = true;
        /** Fallback site for unmatched Hosts. At most one should be set. */
        public boolean isDefault = false;

        public SiteBinding() { }

        public SiteBinding(String id, String name, int port, String... domains) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.port = port;
            if (domains != null) {
                for (String d : domains) addDomain(d);
            }
        }

        public void addDomain(String domain) {
            String d = normalizeDomainBinding(domain);
            if (!d.isEmpty() && !domains.contains(d)) domains.add(d);
        }
    }

    // ------------------------------------------------------------------
    // Normalization / validation
    // ------------------------------------------------------------------

    /** Normalize a Host header or bound domain: strip port/scheme/trailing
        dot, lowercase, IDN to ASCII. Keeps a leading "*." for wildcards. */
    public static String normalizeHost(String host) {
        if (host == null) return "";
        String s = host.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("https://")) s = s.substring(8);
        else if (s.startsWith("http://")) s = s.substring(7);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        if (s.startsWith("[")) { // IPv6 literal [::1]:8080
            int end = s.indexOf(']');
            if (end > 0) s = s.substring(1, end);
        } else {
            int colon = s.indexOf(':');
            if (colon >= 0) s = s.substring(0, colon);
        }
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        boolean wildcard = s.startsWith("*.");
        String bare = wildcard ? s.substring(2) : s;
        try {
            bare = IDN.toASCII(bare);
        } catch (Exception ignored) { }
        return wildcard ? "*." + bare : bare;
    }

    public static String normalizeDomainBinding(String domain) {
        return normalizeHost(domain);
    }

    public static boolean isWildcard(String domain) {
        return domain != null && domain.startsWith("*.");
    }

    /** Plain-Chinese error for one binding, or null when valid. */
    public static String validateBinding(SiteBinding b) {
        if (b == null) return "站点数据为空。";
        if (b.id == null || b.id.trim().isEmpty()) return "站点缺少 ID。";
        if (b.port != 0 && (b.port < MIN_PORT || b.port > MAX_PORT)) {
            return "站点「" + displayName(b) + "」的端口不合法：" + b.port
                    + "。端口要在 " + MIN_PORT + "–" + MAX_PORT + " 之间。";
        }
        for (String d : b.domains) {
            String bare = isWildcard(d) ? d.substring(2) : d;
            String err = DomainCore.validateDomain(bare);
            if (err != null) {
                return "站点「" + displayName(b) + "」绑定的域名有问题（"
                        + d + "）：" + err;
            }
        }
        return null;
    }

    private static String displayName(SiteBinding b) {
        return b.name == null || b.name.trim().isEmpty() ? b.id : b.name;
    }

    // ------------------------------------------------------------------
    // Port allocation / conflicts
    // ------------------------------------------------------------------

    public static boolean isUsablePort(int port) {
        return port >= MIN_PORT && port <= MAX_PORT;
    }

    /**
     * First free port in [start, end] avoiding {@code used} and
     * {@code reserved} (FTP/admin/main listener...). -1 when exhausted.
     */
    public static int allocatePort(Set<Integer> used, Set<Integer> reserved,
                                   int start, int end) {
        int lo = Math.max(MIN_PORT, start);
        int hi = Math.min(MAX_PORT, end);
        for (int p = lo; p <= hi; p++) {
            if (used != null && used.contains(p)) continue;
            if (reserved != null && reserved.contains(p)) continue;
            return p;
        }
        return -1;
    }

    /** Suggest a port for a new site next to the existing ones. */
    public static int suggestPort(List<SiteBinding> existing, int basePort,
                                  Set<Integer> reserved) {
        Set<Integer> used = new HashSet<>();
        if (existing != null) {
            for (SiteBinding b : existing) if (b.port > 0) used.add(b.port);
        }
        int base = isUsablePort(basePort) ? basePort : 8080;
        int p = allocatePort(used, reserved, base, Math.min(MAX_PORT, base + 200));
        if (p > 0) return p;
        return allocatePort(used, reserved, MIN_PORT, MAX_PORT);
    }

    /**
     * Human-readable conflicts among enabled sites: duplicate ports,
     * duplicate domains, multiple defaults, invalid bindings.
     * Empty list = the set can run as-is.
     */
    public static List<String> findConflicts(List<SiteBinding> sites) {
        List<String> problems = new ArrayList<>();
        if (sites == null) return problems;
        Map<Integer, SiteBinding> byPort = new HashMap<>();
        Map<String, SiteBinding> byDomain = new HashMap<>();
        SiteBinding defaultSite = null;
        Set<String> ids = new HashSet<>();
        for (SiteBinding b : sites) {
            String err = validateBinding(b);
            if (err != null) problems.add(err);
            if (!ids.add(b.id)) {
                problems.add("有两个站点用了同一个 ID：" + b.id);
            }
            if (!b.enabled) continue;
            if (b.port > 0) {
                SiteBinding other = byPort.put(b.port, b);
                if (other != null) {
                    problems.add("端口 " + b.port + " 被「" + displayName(other)
                            + "」和「" + displayName(b)
                            + "」同时占用，改掉其中一个的端口。");
                }
            }
            for (String d : b.domains) {
                SiteBinding other = byDomain.put(d, b);
                if (other != null && other != b) {
                    problems.add("域名 " + d + " 同时绑给了「" + displayName(other)
                            + "」和「" + displayName(b) + "」，只能留一个。");
                }
            }
            if (b.isDefault) {
                if (defaultSite != null) {
                    problems.add("「" + displayName(defaultSite) + "」和「"
                            + displayName(b) + "」都设成了默认站点，只能留一个。");
                } else {
                    defaultSite = b;
                }
            }
        }
        return problems;
    }

    // ------------------------------------------------------------------
    // Host routing
    // ------------------------------------------------------------------

    /**
     * Pick the site for one request. {@code hostHeader} may include a
     * port; {@code localPort} is the port the request arrived on
     * (0 when unknown / shared listener without port info).
     */
    public static SiteBinding route(List<SiteBinding> sites,
                                    String hostHeader, int localPort) {
        if (sites == null || sites.isEmpty()) return null;
        String host = normalizeHost(hostHeader);

        // 1) Exact domain. Prefer a site also bound to this port.
        SiteBinding exact = null;
        if (!host.isEmpty()) {
            for (SiteBinding b : sites) {
                if (!b.enabled) continue;
                for (String d : b.domains) {
                    if (!isWildcard(d) && d.equals(host)) {
                        if (localPort > 0 && b.port == localPort) return b;
                        if (exact == null) exact = b;
                    }
                }
            }
            if (exact != null) return exact;

            // 2) Wildcard domain: *.example.com matches a.example.com
            //    (one label only, like TLS wildcards).
            SiteBinding wild = null;
            for (SiteBinding b : sites) {
                if (!b.enabled) continue;
                for (String d : b.domains) {
                    if (isWildcard(d) && wildcardMatches(d, host)) {
                        if (localPort > 0 && b.port == localPort) return b;
                        if (wild == null) wild = b;
                    }
                }
            }
            if (wild != null) return wild;
        }

        // 3) Port-only: exactly the enabled sites on this port. When
        //    several share it (should be a conflict), take the first.
        if (localPort > 0) {
            for (SiteBinding b : sites) {
                if (b.enabled && b.port == localPort) return b;
            }
        }

        // 4) Default site.
        for (SiteBinding b : sites) {
            if (b.enabled && b.isDefault) return b;
        }
        return null;
    }

    /**
     * v6.6.1 audit fix #7: domain-only routing used by every live
     * listener (main + extra sites). A request whose Host (or the
     * tunnel-forwarded public host) exactly/wildcard matches a bound
     * domain belongs to that site, whichever port it arrived on.
     * Unknown hosts, IPs, localhost and random tunnel hosts return
     * null so the listener that received the request serves it as
     * before -- binding a domain never breaks LAN-IP / tunnel access
     * to the other sites.
     */
    public static SiteBinding routeByDomain(List<SiteBinding> sites,
                                            String hostHeader) {
        if (sites == null || sites.isEmpty()) return null;
        String host = normalizeHost(hostHeader);
        if (host.isEmpty()) return null;
        SiteBinding wild = null;
        for (SiteBinding b : sites) {
            if (!b.enabled || b.port <= 0) continue;
            for (String d : b.domains) {
                if (!isWildcard(d) && d.equals(host)) return b;
                if (wild == null && isWildcard(d)
                        && wildcardMatches(d, host)) {
                    wild = b;
                }
            }
        }
        return wild;
    }

    /** True when this binding owns the host (exact or wildcard). */
    public static boolean ownsHost(SiteBinding b, String hostHeader) {
        if (b == null) return false;
        String host = normalizeHost(hostHeader);
        for (String d : b.domains) {
            if (!isWildcard(d) && d.equals(host)) return true;
            if (isWildcard(d) && wildcardMatches(d, host)) return true;
        }
        return false;
    }

    public static boolean wildcardMatches(String wildcardDomain, String host) {
        if (!isWildcard(wildcardDomain) || host == null) return false;
        String suffix = wildcardDomain.substring(1); // ".example.com"
        if (!host.endsWith(suffix)) return false;
        String label = host.substring(0, host.length() - suffix.length());
        return !label.isEmpty() && label.indexOf('.') < 0;
    }

    // ------------------------------------------------------------------
    // Persistence (Properties text; the app stores it in private storage)
    // ------------------------------------------------------------------

    public static String encode(List<SiteBinding> sites) {
        Properties p = new Properties();
        List<SiteBinding> list = sites == null
                ? new ArrayList<SiteBinding>() : sites;
        p.setProperty("count", String.valueOf(list.size()));
        for (int i = 0; i < list.size(); i++) {
            SiteBinding b = list.get(i);
            String prefix = "site." + i + ".";
            p.setProperty(prefix + "id", nullToEmpty(b.id));
            p.setProperty(prefix + "name", nullToEmpty(b.name));
            p.setProperty(prefix + "port", String.valueOf(b.port));
            p.setProperty(prefix + "domains", joinDomains(b.domains));
            p.setProperty(prefix + "rootPath", nullToEmpty(b.rootPath));
            p.setProperty(prefix + "enabled", String.valueOf(b.enabled));
            p.setProperty(prefix + "isDefault", String.valueOf(b.isDefault));
        }
        StringWriter sw = new StringWriter();
        try {
            p.store(sw, "phone-server multi-site bindings");
        } catch (IOException ignored) { }
        return sw.toString();
    }

    public static List<SiteBinding> decode(String text) {
        List<SiteBinding> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;
        Properties p = new Properties();
        try {
            p.load(new StringReader(text));
        } catch (IOException | IllegalArgumentException e) {
            return out;
        }
        int count = parseInt(p.getProperty("count"), 0);
        count = Math.max(0, Math.min(count, 200));
        for (int i = 0; i < count; i++) {
            String prefix = "site." + i + ".";
            SiteBinding b = new SiteBinding();
            b.id = p.getProperty(prefix + "id", "");
            if (b.id.trim().isEmpty()) continue;
            b.name = p.getProperty(prefix + "name", "");
            int port = parseInt(p.getProperty(prefix + "port"), 0);
            b.port = port == 0 || isUsablePort(port) ? port : 0;
            String domains = p.getProperty(prefix + "domains", "");
            if (!domains.trim().isEmpty()) {
                for (String d : domains.split(",")) b.addDomain(d);
            }
            b.rootPath = p.getProperty(prefix + "rootPath", "");
            b.enabled = Boolean.parseBoolean(
                    p.getProperty(prefix + "enabled", "true"));
            b.isDefault = Boolean.parseBoolean(
                    p.getProperty(prefix + "isDefault", "false"));
            out.add(b);
        }
        return out;
    }

    private static String joinDomains(List<String> domains) {
        StringBuilder sb = new StringBuilder();
        for (String d : domains) {
            if (sb.length() > 0) sb.append(',');
            sb.append(d);
        }
        return sb.toString();
    }

    private static String nullToEmpty(String s) { return s == null ? "" : s; }

    private static int parseInt(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Ports the app itself uses; pass to suggestPort as reserved. */
    public static Set<Integer> reservedPorts(int... ports) {
        Set<Integer> set = new HashSet<>();
        if (ports != null) {
            for (int p : ports) if (p > 0) set.add(p);
        }
        return set;
    }

    // Kept for callers that prefer arrays over lists.
    public static List<SiteBinding> asList(SiteBinding... bindings) {
        return bindings == null
                ? new ArrayList<SiteBinding>()
                : new ArrayList<>(Arrays.asList(bindings));
    }
}
