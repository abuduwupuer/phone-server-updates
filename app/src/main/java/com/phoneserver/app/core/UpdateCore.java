package com.phoneserver.app.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v2.6.5 in-app update: pure-Java logic (no Android, no JSON lib)
 * behind "检查更新 / 下载并安装" so the user stops downloading the
 * APK by hand in chat every release.
 *
 * v2.6.7: releases live on GitHub (abuduwupuer/phone-server-updates);
 * the default manifest address below always points at the latest
 * release. An update is described by a small manifest.json uploaded
 * next to the APK:
 *   {"versionCode":41,"versionName":"2.6.6",
 *    "apkUrl":"https://.../phone-server-debug.apk",
 *    "sha256":"<64 hex>","size":135201174,
 *    "notes":"这次改了什么","minVersionCode":39}
 * The app fetches the manifest from the built-in address only
 * (v2.10.2: the editable address field was removed at the user's
 * request so other installers cannot see or change it; a
 * phoneserver://update deep link now only triggers a check and
 * any address parameter it carries is ignored),
 * compares versionCode, downloads the APK in the background,
 * verifies SHA-256 + package + signing certificate, then hands it
 * to the system installer. Android still asks the user to tap
 * "安装" once; that last tap cannot be skipped by a normal app.
 *
 * All beginner-facing copy here must stay clear of
 * {@link EasyCore#BANNED_EASY_TERMS}; tests scan {@link #allCopy()}.
 */
public final class UpdateCore {

    private UpdateCore() { }

    /** Hard cap for a downloaded APK (current APK is ~129 MiB). */
    public static final long MAX_APK_BYTES = 500L * 1024 * 1024;
    /** Manifests are tiny; anything bigger is not a manifest. */
    public static final int MAX_MANIFEST_BYTES = 64 * 1024;
    public static final String PACKAGE_NAME = "com.phoneserver.app";
    public static final String DEEP_LINK_SCHEME = "phoneserver";
    public static final String DEEP_LINK_HOST = "update";
    /** https fallback host declared in the manifest intent-filter. */
    public static final String HTTPS_LINK_HOST = "phoneserver.app";
    public static final String HTTPS_LINK_PATH = "/update";
    /** Built-in update address (v2.6.7): latest release. This is
     *  the only update address since v2.10.2; it is never shown in
     *  the UI and cannot be changed from the app. */
    public static final String DEFAULT_MANIFEST_URL =
            "https://github.com/abuduwupuer/phone-server-updates"
            + "/releases/latest/download/manifest.json";

    /**
     * The update address is fixed. Any address saved by an older
     * version (settings field / deep link) is ignored here and
     * cleared by UpdateManager, so nobody can redirect updates.
     */
    public static String resolveManifestUrl(String saved) {
        return DEFAULT_MANIFEST_URL;
    }

    // ---- multi-route update (v2.10.5) ----
    // The release host is overseas; on a mainland connection
    // without a VPN the direct route is slow or unreachable, so
    // checking and downloading try several built-in routes and
    // use whichever answers. Routes are never shown in the UI.
    // Safety does not depend on the route: the APK must still
    // match the manifest SHA-256/size and the installed signing
    // certificate, so a tampered mirror file is refused.

    /** Public GitHub-accelerator prefixes, best first (sandbox
     *  probed 2026-12-26: manifest + APK Range 206 all answered;
     *  mainland reachability still needs the user's phone). */
    public static final String[] MIRROR_PREFIXES = {
            "https://gh.monlor.com/",
            "https://gh.dpik.top/",
            "https://gh-proxy.org/",
            "https://gh.sixyin.com/",
            "https://ghproxy.vip/",
            "https://ghproxy.net/",
    };

    /**
     * Manifest sources in preference order. The same manifest is
     * also committed to the repo main branch root so CDN routes
     * (jsDelivr / statically) can serve it inside the mainland;
     * CDN caches can lag a release, so the checker asks every
     * source and takes the highest versionCode (pickBestManifest).
     */
    public static java.util.List<String> manifestSources() {
        java.util.List<String> out = new java.util.ArrayList<>();
        String repo = "abuduwupuer/phone-server-updates";
        out.add("https://fastly.jsdelivr.net/gh/" + repo
                + "@main/manifest.json");
        out.add("https://testingcf.jsdelivr.net/gh/" + repo
                + "@main/manifest.json");
        out.add("https://cdn.statically.io/gh/" + repo
                + "/main/manifest.json");
        for (int i = 0; i < 3 && i < MIRROR_PREFIXES.length; i++) {
            out.add(MIRROR_PREFIXES[i] + DEFAULT_MANIFEST_URL);
        }
        out.add(DEFAULT_MANIFEST_URL);
        out.add("https://raw.githubusercontent.com/" + repo
                + "/main/manifest.json");
        return out;
    }

    /**
     * Choose among manifests fetched from several sources: the
     * highest versionCode wins (a lagging CDN cache must not hide
     * a new release); among equals, the SHA-256 most sources
     * agree on wins, then earliest source order. Invalid entries
     * are ignored; null when none is usable.
     */
    public static Manifest pickBestManifest(
            java.util.List<Manifest> candidates) {
        if (candidates == null) return null;
        Manifest best = null;
        for (Manifest m : candidates) {
            if (m == null || !m.isValid()) continue;
            if (best == null || m.versionCode > best.versionCode) {
                best = m;
            }
        }
        if (best == null) return null;
        java.util.Map<String, Integer> votes =
                new java.util.LinkedHashMap<>();
        for (Manifest m : candidates) {
            if (m == null || !m.isValid()
                    || m.versionCode != best.versionCode) continue;
            votes.merge(m.sha256, 1, Integer::sum);
        }
        String winnerSha = best.sha256;
        int winnerVotes = -1;
        for (java.util.Map.Entry<String, Integer> e
                : votes.entrySet()) {
            if (e.getValue() > winnerVotes) {
                winnerVotes = e.getValue();
                winnerSha = e.getKey();
            }
        }
        for (Manifest m : candidates) {
            if (m != null && m.isValid()
                    && m.versionCode == best.versionCode
                    && winnerSha.equals(m.sha256)) {
                return m;
            }
        }
        return best;
    }

    /**
     * Download routes for one manifest, best first: the mirrors
     * the manifest itself lists, then the direct apkUrl, then
     * accelerator prefixes generated from a github.com apkUrl
     * (so even an old manifest without "mirrors" gets backup
     * routes). Only https routes, de-duplicated, capped.
     */
    public static java.util.List<String> downloadUrls(Manifest m) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (m == null) return out;
        if (m.mirrors != null) {
            for (String u : m.mirrors) addRoute(out, u);
        }
        addRoute(out, m.apkUrl);
        if (m.apkUrl != null && m.apkUrl.startsWith(
                "https://github.com/")) {
            for (String prefix : MIRROR_PREFIXES) {
                addRoute(out, prefix + m.apkUrl);
            }
        }
        while (out.size() > 8) out.remove(out.size() - 1);
        return out;
    }

    private static void addRoute(java.util.List<String> out,
                                 String url) {
        if (url == null) return;
        String u = url.trim();
        if (isHttpsUrl(u) && !out.contains(u)) out.add(u);
    }

    /** Status line when one download route dies and the next
     *  takes over from the same .part offset. No addresses. */
    public static String switchingRouteText(int route, int routes,
                                            int percent) {
        return "这条线路连不上，正在换备用线路（第 " + route
                + " / " + routes + " 条）"
                + (percent > 0 ? "，已下载 " + percent
                        + "%，接着下不用从头来" : "")
                + "，不用开加速器，等它自己换。";
    }

    public static String checkingText() {
        return "正在连接更新服务器，有几条线路会自动挑能通的，"
                + "不用开加速器…";
    }

    public static String checkFailedText() {
        return "几条更新线路都没连上，检查一下网络，"
                + "过一会儿再点「检查更新」。不用开加速器；"
                + "实在不行让我在聊天里直接发你新版安装包。";
    }

    // ---- manifest ----

    public static final class Manifest {
        public int versionCode;
        public String versionName = "";
        public String apkUrl = "";
        public String sha256 = "";
        public long size;
        public String notes = "";
        /** Oldest installed versionCode that may update directly;
         *  0 = no floor. Below it the update is flagged forced. */
        public int minVersionCode;
        /** Optional backup download routes for the same APK file
         *  (v2.10.5). Older apps ignore the field; every route
         *  must still pass the same SHA-256/signature checks. */
        public java.util.List<String> mirrors =
                new java.util.ArrayList<>();

        public boolean isValid() { return validate() == null; }

        /** Null when usable, otherwise a plain-words reason. */
        public String validate() {
            if (versionCode <= 0) return "更新说明里没有版本号。";
            if (!isHttpsUrl(apkUrl)) {
                return "下载地址不是安全的 https 地址，已拒绝。";
            }
            if (!isSha256Hex(sha256)) {
                return "更新说明里没有完整的文件校验码，已拒绝。";
            }
            if (size <= 0) return "更新说明里没有文件大小。";
            if (size > MAX_APK_BYTES) {
                return "更新文件太大了（超过 500 MB），已拒绝。";
            }
            return null;
        }
    }

    /**
     * Parse a manifest. Tolerant on purpose: unknown fields are
     * ignored, numbers may arrive as strings, notes may use \n.
     * Returns null only when the text is not a JSON object at all;
     * field problems are reported by {@link Manifest#validate()}.
     */
    public static Manifest parseManifest(String json) {
        Map<String, String> fields = parseFlatJsonObject(json);
        if (fields == null) return null;
        Manifest m = new Manifest();
        m.versionCode = (int) parseLong(first(fields,
                "versionCode", "version_code", "code"), 0);
        m.versionName = trim(first(fields,
                "versionName", "version_name", "version"));
        m.apkUrl = trim(first(fields, "apkUrl", "apk_url", "url",
                "downloadUrl", "download_url"));
        m.sha256 = trim(first(fields, "sha256", "sha_256", "hash"))
                .toLowerCase(java.util.Locale.ROOT);
        m.size = parseLong(first(fields, "size", "fileSize",
                "file_size", "bytes"), 0);
        m.notes = first(fields, "notes", "note", "changelog",
                "description", "updateNotes");
        if (m.notes == null) m.notes = "";
        m.notes = m.notes.trim();
        m.minVersionCode = (int) parseLong(first(fields,
                "minVersionCode", "min_version_code", "minVersion"), 0);
        m.mirrors = parseUrlArray(fields.get("mirrors"));
        if (m.versionName.isEmpty()) {
            m.versionName = String.valueOf(m.versionCode);
        }
        return m;
    }

    /** "mirrors": ["https://...", ...] — the flat parser hands
     *  arrays over as raw text; pull the quoted https URLs out.
     *  Anything else (missing, not an array, http) yields fewer
     *  routes, never an invalid manifest. */
    static java.util.List<String> parseUrlArray(String raw) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw == null) return out;
        String s = raw.trim();
        if (!s.startsWith("[")) return out;
        int[] p = {0};
        while (p[0] < s.length() && out.size() < 8) {
            int quote = s.indexOf('"', p[0]);
            if (quote < 0) break;
            p[0] = quote;
            String value = parseJsonString(s, p);
            if (value == null) break;
            addRoute(out, value);
        }
        return out;
    }

    private static String first(Map<String, String> f, String... keys) {
        for (String k : keys) {
            String v = f.get(k);
            if (v != null && !v.trim().isEmpty()) return v;
        }
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static long parseLong(String s, long fallback) {
        if (s == null) return fallback;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            try {
                return (long) Double.parseDouble(s.trim());
            } catch (NumberFormatException e2) {
                return fallback;
            }
        }
    }

    /**
     * Minimal flat JSON object parser: string keys, string / number
     * / boolean / null values, standard string escapes including
     * \\uXXXX. Nested objects/arrays are skipped as raw text.
     * Returns null when the input is not an object.
     */
    static Map<String, String> parseFlatJsonObject(String json) {
        if (json == null) return null;
        String s = json.trim();
        // Tolerate a UTF-8 BOM from Windows editors / upload tools.
        if (s.startsWith("\uFEFF")) s = s.substring(1).trim();
        if (!s.startsWith("{") || !s.endsWith("}")) return null;
        Map<String, String> out = new LinkedHashMap<>();
        int[] p = {1};
        skipWs(s, p);
        if (p[0] < s.length() && s.charAt(p[0]) == '}') return out;
        while (p[0] < s.length()) {
            skipWs(s, p);
            String key = parseJsonString(s, p);
            if (key == null) return null;
            skipWs(s, p);
            if (p[0] >= s.length() || s.charAt(p[0]) != ':') return null;
            p[0]++;
            skipWs(s, p);
            if (p[0] >= s.length()) return null;
            char c = s.charAt(p[0]);
            String value;
            if (c == '"') {
                value = parseJsonString(s, p);
                if (value == null) return null;
            } else if (c == '{' || c == '[') {
                value = skipNested(s, p);
                if (value == null) return null;
            } else {
                int start = p[0];
                while (p[0] < s.length()
                        && ",}] \t\r\n".indexOf(s.charAt(p[0])) < 0) {
                    p[0]++;
                }
                value = s.substring(start, p[0]);
                if (value.isEmpty()) return null;
                if ("null".equals(value)) value = "";
                else if (!"true".equals(value)
                        && !"false".equals(value)
                        && !value.matches("-?[0-9][0-9.eE+-]*")) {
                    return null;
                }
            }
            out.put(key, value);
            skipWs(s, p);
            if (p[0] < s.length() && s.charAt(p[0]) == ',') {
                p[0]++;
                continue;
            }
            if (p[0] < s.length() && s.charAt(p[0]) == '}') return out;
            return null;
        }
        return null;
    }

    private static void skipWs(String s, int[] p) {
        while (p[0] < s.length()
                && " \t\r\n".indexOf(s.charAt(p[0])) >= 0) {
            p[0]++;
        }
    }

    private static String parseJsonString(String s, int[] p) {
        if (p[0] >= s.length() || s.charAt(p[0]) != '"') return null;
        p[0]++;
        StringBuilder sb = new StringBuilder();
        while (p[0] < s.length()) {
            char c = s.charAt(p[0]++);
            if (c == '"') return sb.toString();
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (p[0] >= s.length()) return null;
            char e = s.charAt(p[0]++);
            switch (e) {
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case 'u':
                    if (p[0] + 4 > s.length()) return null;
                    try {
                        sb.append((char) Integer.parseInt(
                                s.substring(p[0], p[0] + 4), 16));
                    } catch (NumberFormatException ex) {
                        return null;
                    }
                    p[0] += 4;
                    break;
                default: return null;
            }
        }
        return null;
    }

    private static String skipNested(String s, int[] p) {
        int start = p[0];
        int depth = 0;
        boolean inStr = false;
        while (p[0] < s.length()) {
            char c = s.charAt(p[0]++);
            if (inStr) {
                if (c == '\\') p[0]++;
                else if (c == '"') inStr = false;
            } else if (c == '"') {
                inStr = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) return s.substring(start, p[0]);
            }
        }
        return null;
    }

    // ---- validation helpers ----

    public static boolean isSha256Hex(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    /**
     * Update traffic must be https. Plain http is only accepted for
     * loopback so a local test server still works; a LAN address
     * would let anyone on the Wi-Fi swap the APK.
     */
    public static boolean isHttpsUrl(String url) {
        if (url == null) return false;
        String u = url.trim();
        String lower = u.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("https://") && u.length() > 8
                && !u.substring(8).startsWith("/")) {
            return !hasSpaceOrControl(u);
        }
        if (lower.startsWith("http://127.0.0.1")
                || lower.startsWith("http://localhost")) {
            return !hasSpaceOrControl(u);
        }
        return false;
    }

    private static boolean hasSpaceOrControl(String u) {
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c <= ' ' || c == 0x7f) return true;
        }
        return false;
    }

    /** A manifest address the user pasted / a deep link carried. */
    public static boolean isValidManifestUrl(String url) {
        return isHttpsUrl(url);
    }

    // ---- version decision ----

    public enum Decision {
        /** Manifest unusable; reason says why. */
        INVALID,
        /** Already on this or a newer version. */
        UP_TO_DATE,
        /** Newer version available. */
        UPDATE_AVAILABLE,
        /** Newer version, and the installed one is below the
         *  manifest floor: still downloadable, but the dialog
         *  should not offer "以后再说" as the easy way out. */
        UPDATE_FORCED
    }

    public static Decision decide(int currentVersionCode, Manifest m) {
        if (m == null || !m.isValid()) return Decision.INVALID;
        if (m.versionCode <= currentVersionCode) {
            return Decision.UP_TO_DATE;
        }
        if (m.minVersionCode > 0
                && currentVersionCode < m.minVersionCode) {
            return Decision.UPDATE_FORCED;
        }
        return Decision.UPDATE_AVAILABLE;
    }

    /** "2.6.5" / "2.6.6" style compare for display only; the
     *  versionCode decides. Returns <0, 0, >0 like compareTo. */
    public static int compareVersionName(String a, String b) {
        String[] pa = trim(a).split("[^0-9]+");
        String[] pb = trim(b).split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            long va = i < pa.length ? parseLong(pa[i], 0) : 0;
            long vb = i < pb.length ? parseLong(pb[i], 0) : 0;
            if (va != vb) return va < vb ? -1 : 1;
        }
        return 0;
    }

    // ---- deep link ----

    /**
     * Is this our update deep link?
     *   phoneserver://update            (any query is ignored)
     *   https://phoneserver.app/update  (any query is ignored)
     * v2.10.2: the link only triggers a check against the built-in
     * address. It used to carry a manifest address that got saved,
     * which meant anyone could point the app at another update
     * source; that parameter is now ignored completely.
     */
    public static boolean isUpdateDeepLink(String uri) {
        if (uri == null) return false;
        String lower = uri.trim().toLowerCase(java.util.Locale.ROOT);
        return hasLinkPrefix(lower, DEEP_LINK_SCHEME + "://"
                        + DEEP_LINK_HOST)
                || hasLinkPrefix(lower, "https://" + HTTPS_LINK_HOST
                        + HTTPS_LINK_PATH)
                || hasLinkPrefix(lower, "http://" + HTTPS_LINK_HOST
                        + HTTPS_LINK_PATH);
    }

    /** Prefix match that ends at a real boundary (/ ? # or end),
     *  so phoneserver://updateevil does not count as ours. */
    private static boolean hasLinkPrefix(String uri, String prefix) {
        if (!uri.startsWith(prefix)) return false;
        if (uri.length() == prefix.length()) return true;
        char c = uri.charAt(prefix.length());
        return c == '/' || c == '?' || c == '#';
    }

    // ---- download state machine ----

    public enum Phase {
        IDLE, CHECKING, AVAILABLE, DOWNLOADING, VERIFYING,
        READY, INSTALLING, FAILED, UP_TO_DATE
    }

    /**
     * Legal phase transitions. The Android layer drives a download
     * through these; anything else is a bug and is refused, so a
     * cancelled download can never jump straight to installing.
     */
    public static boolean canTransition(Phase from, Phase to) {
        if (from == null || to == null) return false;
        if (to == Phase.FAILED) {
            return from == Phase.CHECKING || from == Phase.DOWNLOADING
                    || from == Phase.VERIFYING
                    || from == Phase.INSTALLING;
        }
        switch (from) {
            case IDLE:
                return to == Phase.CHECKING;
            case CHECKING:
                return to == Phase.AVAILABLE || to == Phase.UP_TO_DATE
                        || to == Phase.IDLE;
            case AVAILABLE:
                return to == Phase.DOWNLOADING || to == Phase.IDLE
                        || to == Phase.CHECKING;
            case DOWNLOADING:
                return to == Phase.VERIFYING || to == Phase.IDLE;
            case VERIFYING:
                return to == Phase.READY || to == Phase.IDLE;
            case READY:
                return to == Phase.INSTALLING || to == Phase.IDLE;
            case INSTALLING:
                return to == Phase.IDLE;
            case FAILED:
                return to == Phase.CHECKING || to == Phase.DOWNLOADING
                        || to == Phase.IDLE;
            case UP_TO_DATE:
                return to == Phase.CHECKING || to == Phase.IDLE;
            default:
                return false;
        }
    }

    /** 0..100, or -1 when the total is unknown. */
    public static int progressPercent(long done, long total) {
        if (total <= 0) return -1;
        if (done <= 0) return 0;
        if (done >= total) return 100;
        return (int) (done * 100 / total);
    }

    /**
     * Resume decision for a partial file: reuse it only when it is
     * smaller than the full size. A partial at/over the full size
     * is either complete (verify it) or garbage (start over) —
     * never append to it.
     */
    public enum Resume { FRESH, RESUME, VERIFY_EXISTING }

    public static Resume resumeDecision(long partialBytes, long total) {
        if (partialBytes <= 0 || total <= 0) return Resume.FRESH;
        if (partialBytes < total) return Resume.RESUME;
        if (partialBytes == total) return Resume.VERIFY_EXISTING;
        return Resume.FRESH;
    }

    // ---- download retry / resume (v2.9.3) ----
    // Real-device failure: on VPN+5G the stream broke mid-download
    // ("unexpected end of stream") and the raw English exception
    // was shown with no automatic resume. The downloader now
    // retries transient breaks, resuming from the .part file with
    // a Range header re-sent across the GitHub redirect.

    /** Automatic retries after the first attempt (6 tries total). */
    public static final int MAX_DOWNLOAD_RETRIES = 5;

    /** Exponential backoff before retry N (1-based), capped. */
    public static long retryBackoffMs(int retry) {
        if (retry <= 1) return 2_000L;
        long ms = 2_000L << Math.min(retry - 1, 4);
        return Math.min(ms, 30_000L);
    }

    /**
     * Is this failure worth an automatic resume? Stream breaks,
     * timeouts, resets and transient HTTP statuses yes; a missing
     * file (404) or a bad address no. Classified by exception type
     * name + message so the pure core stays Android-free.
     */
    public static boolean isRetryableDownloadError(
            String exceptionType, String message, int httpCode) {
        if (httpCode > 0) {
            return httpCode == 403 || httpCode == 408
                    || httpCode == 416 || httpCode == 429
                    || httpCode >= 500;
        }
        String t = exceptionType == null ? "" : exceptionType;
        String m = message == null ? ""
                : message.toLowerCase(java.util.Locale.ROOT);
        if (t.endsWith("SocketTimeoutException")
                || t.endsWith("ConnectException")
                || t.endsWith("UnknownHostException")
                || t.endsWith("SocketException")
                || t.endsWith("EOFException")
                || t.endsWith("SSLException")
                || t.endsWith("ProtocolException")
                || t.endsWith("IOException")) {
            return true;
        }
        return m.contains("unexpected end of stream")
                || m.contains("connection reset")
                || m.contains("broken pipe")
                || m.contains("timed out")
                || m.contains("timeout")
                || m.contains("premature end")
                || m.contains("stream was reset");
    }

    /** What to do with an HTTP response during a (resumed) download. */
    public enum RangeAction {
        /** 206 starting exactly at have: append. */
        APPEND,
        /** 200 (Range ignored) or 206 from 0: truncate, write fresh. */
        FRESH,
        /** 416 and have == total: already complete, go verify. */
        ALREADY_COMPLETE,
        /** 416 with have != total, or a 206 from a wrong offset:
         *  the partial cannot be trusted; drop it and retry fresh. */
        DROP_AND_RETRY,
        /** Transient status: keep the partial, retry with Range. */
        RETRY,
        /** Permanent failure (e.g. 404): stop, tell the user. */
        FAIL
    }

    public static RangeAction rangeAction(long have, long total,
                                          int httpCode,
                                          long contentRangeStart) {
        if (httpCode == 416) {
            return have > 0 && have == total
                    ? RangeAction.ALREADY_COMPLETE
                    : RangeAction.DROP_AND_RETRY;
        }
        if (httpCode == 206) {
            if (contentRangeStart == have && have > 0) {
                return RangeAction.APPEND;
            }
            if (contentRangeStart == 0) return RangeAction.FRESH;
            if (contentRangeStart < 0 && have > 0) {
                // No Content-Range header to check; trust the 206.
                return RangeAction.APPEND;
            }
            return RangeAction.DROP_AND_RETRY;
        }
        if (httpCode == 200) return RangeAction.FRESH;
        return isRetryableDownloadError("", "", httpCode)
                ? RangeAction.RETRY : RangeAction.FAIL;
    }

    /** Content-Range start offset; -2 for star form, else -1. */
    public static long contentRangeStart(String header) {
        if (header == null) return -1;
        String h = header.trim().toLowerCase(java.util.Locale.ROOT);
        if (!h.startsWith("bytes")) return -1;
        h = h.substring(5).trim();
        if (h.startsWith("*")) return -2;
        int dash = h.indexOf('-');
        if (dash <= 0) return -1;
        return parseLong(h.substring(0, dash), -1);
    }

    /** Content-Range total size, else -1. */
    public static long contentRangeTotal(String header) {
        if (header == null) return -1;
        int slash = header.lastIndexOf('/');
        if (slash < 0 || slash == header.length() - 1) return -1;
        return parseLong(header.substring(slash + 1).trim(), -1);
    }

    public static boolean isRedirect(int httpCode) {
        return httpCode == 301 || httpCode == 302 || httpCode == 303
                || httpCode == 307 || httpCode == 308;
    }

    /**
     * Plain-Chinese version of a download/check failure. The raw
     * English exception goes to the log, never to the user. A
     * message that is already Chinese (our own copy) passes through.
     */
    public static String plainDownloadError(String exceptionType,
                                            String message,
                                            int httpCode) {
        if (httpCode == 404) {
            return "更新文件找不到了，链接可能已过期。"
                    + "过一会儿再检查更新试试。";
        }
        if (httpCode == 403) {
            return "下载链接过期了，重新点「继续下载」"
                    + "会换一条新链接接着下。";
        }
        if (httpCode > 0) {
            return "下载服务器暂时没响应（状态 " + httpCode
                    + "），网络恢复后点「继续下载」接着下。";
        }
        String t = exceptionType == null ? "" : exceptionType;
        String m = message == null ? "" : message;
        if (containsCjk(m)) return m;
        String lower = m.toLowerCase(java.util.Locale.ROOT);
        if (t.endsWith("UnknownHostException")
                || t.endsWith("ConnectException")) {
            return "连不上下载地址，检查一下网络，"
                    + "或者关掉加速器再试。";
        }
        if (t.endsWith("SocketTimeoutException")
                || lower.contains("timed out")
                || lower.contains("timeout")) {
            return "网络太慢，下载等太久断了。"
                    + "换个好点的网络，点「继续下载」接着下，"
                    + "不用从头来。";
        }
        if (lower.contains("unexpected end of stream")
                || lower.contains("premature end")
                || t.endsWith("EOFException")) {
            return "下载中途网络断了。已经下好的部分还在，"
                    + "点「继续下载」会接着下，不用从头来。";
        }
        if (lower.contains("connection reset")
                || lower.contains("broken pipe")
                || lower.contains("stream was reset")
                || t.endsWith("SocketException")) {
            return "网络连接被中断了。已经下好的部分还在，"
                    + "点「继续下载」会接着下，不用从头来。";
        }
        if (t.endsWith("SSLException")) {
            return "安全连接没建好，可能是加速器或网络拦截。"
                    + "关掉加速器或换个网络，点「继续下载」接着下。";
        }
        return "下载没完成，网络可能不稳定。"
                + "已经下好的部分还在，点「继续下载」接着下。";
    }

    private static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    public static String retryingText(int retry, int maxRetries,
                                      int percent) {
        return "网络中断，正在自动续传（第 " + retry + " / "
                + maxRetries + " 次）"
                + (percent >= 0 ? "，已下载 " + percent + "%" : "")
                + "，不用管它，断网恢复会自己接着下。";
    }

    /** Final failure after all retries: Chinese + how far it got. */
    public static String downloadFailedText(String plainReason,
                                            long done, long total) {
        int percent = progressPercent(done, total);
        StringBuilder sb = new StringBuilder();
        sb.append(plainReason == null || plainReason.isEmpty()
                ? "下载没完成。" : plainReason);
        if (percent > 0 && percent < 100) {
            sb.append("\n\n已经下载了 ").append(percent)
                    .append("%（").append(formatSize(done))
                    .append(" / ").append(formatSize(total))
                    .append("），这部分不会丢。点「继续下载」"
                            + "从这里接着下，不用从头来。");
        } else if (percent == 0) {
            sb.append("\n\n还没下载到内容，网络好一点时"
                    + "点「继续下载」再试。");
        }
        return sb.toString();
    }

    /** Daily auto-check gate. */
    public static boolean autoCheckDue(boolean enabled,
                                       boolean hasManifestUrl,
                                       long lastCheckAt, long now) {
        if (!enabled || !hasManifestUrl) return false;
        if (lastCheckAt <= 0) return true;
        return now - lastCheckAt >= 24L * 60 * 60 * 1000;
    }

    // ---- copy ----

    public static String formatSize(long bytes) {
        if (bytes < 0) bytes = 0;
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return trimNum(kb) + " KB";
        double mb = kb / 1024.0;
        if (mb < 1024) return trimNum(mb) + " MB";
        return trimNum(mb / 1024.0) + " GB";
    }

    private static String trimNum(double v) {
        if (v >= 100) return String.valueOf(Math.round(v));
        String s = String.format(java.util.Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    public static String currentVersionText(String versionName,
                                            int versionCode) {
        String name = trim(versionName);
        if (name.isEmpty()) name = String.valueOf(versionCode);
        return "当前版本 v" + name;
    }

    public static String updateAvailableTitle(Manifest m) {
        return "有新版本 v" + (m == null ? "" : m.versionName);
    }

    public static String updateAvailableBody(Manifest m,
                                             String currentName) {
        if (m == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("当前 v").append(trim(currentName))
                .append("，新版本 v").append(m.versionName)
                .append("，大小约 ").append(formatSize(m.size))
                .append("。\n");
        if (!m.notes.isEmpty()) {
            sb.append("\n这次更新：\n").append(m.notes).append("\n");
        }
        sb.append("\n下载前会先自动备份你的网站，更新后网站、商品、"
                + "订单都在，不用重新上传。下载完手机会弹出安装确认，"
                + "点「安装」就行，这是安卓的规定，最后一下要你自己点。");
        return sb.toString();
    }

    public static String upToDateText(String versionName) {
        return "已经是最新版本 v" + trim(versionName) + "，不用更新。";
    }

    public static String noManifestUrlText() {
        return "更新地址已经内置好了，不用填。点「检查更新」"
                + "就能看有没有新版本；APP 每天也会自己检查，"
                + "有新版会通知你。";
    }

    public static String installPermissionText() {
        return "第一次在 APP 里更新，要先允许本应用安装新版本："
                + "点下面按钮，在打开的页面把开关打开，再回来点下载。"
                + "只用开这一次，以后更新不用再开。";
    }

    public static String verifyFailedText() {
        return "下载的文件对不上（可能下载时断网或文件被换过），"
                + "已经删掉、不会安装。重新下载一次就好。";
    }

    public static String downloadingText(int percent, long done,
                                         long total) {
        if (percent < 0) {
            return "正在下载新版本，已下载 " + formatSize(done) + "…";
        }
        return "正在下载新版本 " + percent + "%（"
                + formatSize(done) + " / " + formatSize(total) + "）";
    }

    /** Every beginner-facing string, for the banned-term scan. */
    public static java.util.List<String> allCopy() {
        java.util.List<String> out = new java.util.ArrayList<>();
        Manifest sample = new Manifest();
        sample.versionCode = 41;
        sample.versionName = "2.6.6";
        sample.apkUrl = "https://example.com/a.apk";
        sample.sha256 = "0123456789abcdef0123456789abcdef"
                + "0123456789abcdef0123456789abcdef";
        sample.size = 135_000_000L;
        sample.notes = "修了几个小问题。";
        out.add(currentVersionText("2.6.5", 40));
        out.add(updateAvailableTitle(sample));
        out.add(updateAvailableBody(sample, "2.6.5"));
        out.add(upToDateText("2.6.5"));
        out.add(noManifestUrlText());
        out.add(installPermissionText());
        out.add(verifyFailedText());
        out.add(downloadingText(42, 50_000_000L, 135_000_000L));
        out.add(downloadingText(-1, 50_000_000L, 0));
        out.add(retryingText(2, MAX_DOWNLOAD_RETRIES, 42));
        out.add(downloadFailedText(
                plainDownloadError("java.io.IOException",
                        "unexpected end of stream", 0),
                50_000_000L, 135_000_000L));
        out.add(switchingRouteText(2, 6, 42));
        out.add(switchingRouteText(2, 6, 0));
        out.add(checkingText());
        out.add(checkFailedText());
        out.add(plainDownloadError("", "", 404));
        out.add(plainDownloadError("", "", 503));
        out.add(sample.validate() == null ? "ok" : sample.validate());
        Manifest bad = new Manifest();
        out.add(bad.validate());
        bad.versionCode = 41;
        bad.apkUrl = "http://example.com/a.apk";
        out.add(bad.validate());
        bad.apkUrl = "https://example.com/a.apk";
        out.add(bad.validate());
        bad.sha256 = sample.sha256;
        out.add(bad.validate());
        bad.size = MAX_APK_BYTES + 1;
        out.add(bad.validate());
        return out;
    }
}
