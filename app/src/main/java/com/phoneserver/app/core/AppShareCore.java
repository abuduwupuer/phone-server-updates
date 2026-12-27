package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * v2.10.6 分享这个软件: hand the app itself to another phone.
 *
 * Three routes (UI in MainActivity, 我的 → 常用 → 换手机搬家卡):
 *   1. Same-Wi-Fi QR: ShareServer below serves ONLY this app's own
 *      installed APK on the LAN behind a random 128-bit token in
 *      the path, for 10 minutes, then stops. No site files, no
 *      directory listing, wrong token is a plain 404.
 *   2. Online QR: a mirror download route for the latest release
 *      APK (same mirrors as software update, no VPN needed).
 *      The address only lives inside the QR code, never as text
 *      in the UI.
 *   3. Bluetooth / WeChat: copy the installed APK into the share
 *      dir and go through ShareKit (UI side).
 *
 * The shared APK is the installed one (same signing certificate),
 * so the other phone can overlay-install and update in-app.
 * Pure Java so the whole LAN download path is desktop-testable.
 */
public final class AppShareCore {

    private AppShareCore() { }

    /** LAN share link lifetime: 10 minutes. */
    public static final long LAN_TTL_MS = 10 * 60 * 1000L;

    /** Latest-release APK (route 2). Never shown as UI text. */
    public static final String LATEST_APK_URL =
            "https://github.com/abuduwupuer/phone-server-updates"
                    + "/releases/latest/download"
                    + "/phone-server-debug.apk";

    /** Route 2 QR content: fastest mirror first, no VPN needed. */
    public static String onlineDownloadUrl() {
        return UpdateCore.MIRROR_PREFIXES[0] + LATEST_APK_URL;
    }

    // ---- token ----

    /** 128-bit random token, hex. Unguessable in 10 minutes. */
    public static String newToken(SecureRandom random) {
        byte[] b = new byte[16];
        (random == null ? new SecureRandom() : random).nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte v : b) {
            sb.append(Character.forDigit((v >> 4) & 0xf, 16));
            sb.append(Character.forDigit(v & 0xf, 16));
        }
        return sb.toString();
    }

    public static boolean tokenMatches(String given, String expected) {
        if (given == null || expected == null) return false;
        return MessageDigest.isEqual(
                given.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    public static boolean isExpired(long expiresAtMs, long nowMs) {
        return nowMs >= expiresAtMs;
    }

    // ---- naming / text ----

    /** e.g. 手机服务器-v2.10.6.apk (version sanitised). */
    public static String apkFileName(String versionName) {
        String v = versionName == null ? "" : versionName.trim();
        v = v.replaceAll("[^0-9A-Za-z._-]", "");
        if (v.isEmpty()) v = "latest";
        return "手机服务器-v" + v + ".apk";
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.ROOT, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.ROOT, "%.0f MB", mb);
        return String.format(Locale.ROOT, "%.1f GB", mb / 1024.0);
    }

    public static String lanDownloadUrl(String ip, int port,
                                        String token) {
        return "http://" + ip + ":" + port + "/d/" + token;
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    /**
     * The page the other phone sees after scanning the LAN QR.
     * Plain Chinese steps; the only link is the APK itself.
     */
    public static String downloadPageHtml(String versionName,
                                          long sizeBytes,
                                          String token) {
        String v = esc(versionName == null ? "" : versionName.trim());
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,"
                + "initial-scale=1\">"
                + "<title>下载手机服务器</title><style>"
                + "body{font-family:sans-serif;margin:0;padding:28px 20px;"
                + "background:#f5f5f4;color:#1c1c1e}"
                + ".card{background:#fff;border:1px solid #e3e3e0;"
                + "border-radius:14px;padding:22px;max-width:480px;"
                + "margin:0 auto}"
                + "h1{font-size:21px;margin:0 0 6px}"
                + ".sub{color:#6b6b70;font-size:14px;margin:0 0 18px}"
                + "a.btn{display:block;text-align:center;background:#335c7d;"
                + "color:#fff;text-decoration:none;font-size:17px;"
                + "padding:15px;border-radius:10px}"
                + "ol{font-size:14.5px;line-height:1.75;padding-left:20px;"
                + "margin:18px 0 0;color:#333}"
                + ".tip{font-size:13px;color:#6b6b70;line-height:1.6;"
                + "margin-top:14px}"
                + "</style></head><body><div class=\"card\">"
                + "<h1>手机服务器" + (v.isEmpty() ? "" : " v" + v)
                + "</h1>"
                + "<p class=\"sub\">把手机变成服务器，上传网站源码就能"
                + "运行。安装包约 " + humanSize(sizeBytes) + "。</p>"
                + "<a class=\"btn\" href=\"/d/" + esc(token)
                + "/apk\">下载安装包</a>"
                + "<ol>"
                + "<li>点上面的按钮下载，下载完点文件安装。</li>"
                + "<li>如果提示「不允许安装未知应用」，点「设置」"
                + "允许浏览器安装，再回来点安装。</li>"
                + "<li>装好打开，按里面的新手向导一步步来就行。</li>"
                + "</ol>"
                + "<p class=\"tip\">这个下载页面是对方手机临时开的，"
                + "10 分钟后失效；下不动就让对方重新打开分享二维码。"
                + "下载和安装都不花钱，也不用注册账号。</p>"
                + "</div></body></html>";
    }

    public static String expiredPageHtml() {
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,"
                + "initial-scale=1\"><title>链接已失效</title></head>"
                + "<body style=\"font-family:sans-serif;padding:32px 20px;"
                + "color:#1c1c1e\"><h1 style=\"font-size:20px\">"
                + "这个下载链接已失效</h1>"
                + "<p>让分享的人重新打开「分享这个软件」的二维码，"
                + "再扫一次就行。</p></body></html>";
    }

    // ---- routing ----

    public static final int ROUTE_PAGE = 1;
    public static final int ROUTE_APK = 2;
    public static final int ROUTE_EXPIRED = 3;
    public static final int ROUTE_NOT_FOUND = 4;

    /**
     * Decide what a request path gets. Only /d/&lt;token&gt; (page)
     * and /d/&lt;token&gt;/apk (the file) exist; everything else,
     * including a wrong token, is NOT_FOUND so the server reveals
     * nothing. A correct-but-expired token gets the expired page.
     */
    public static int route(String rawPath, String token,
                            long expiresAtMs, long nowMs) {
        if (rawPath == null || token == null) return ROUTE_NOT_FOUND;
        String path = rawPath;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        String base = "/d/" + token;
        boolean page = path.equals(base) || path.equals(base + "/");
        boolean apk = path.equals(base + "/apk");
        if (!page && !apk) {
            // Correct token but some other sub-path: still nothing.
            return ROUTE_NOT_FOUND;
        }
        if (isExpired(expiresAtMs, nowMs)) return ROUTE_EXPIRED;
        return page ? ROUTE_PAGE : ROUTE_APK;
    }

    /**
     * Parse a single "Range: bytes=start-end" header.
     * Returns {start, endInclusive} clamped to the file, or null
     * to serve the whole file (absent / malformed / unsatisfiable
     * ranges fall back to a full 200, which browsers accept).
     */
    public static long[] parseRange(String header, long size) {
        if (header == null || size <= 0) return null;
        String h = header.trim().toLowerCase(Locale.ROOT);
        if (!h.startsWith("bytes=")) return null;
        String spec = h.substring(6).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) spec = spec.substring(0, comma).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        try {
            String a = spec.substring(0, dash).trim();
            String b = spec.substring(dash + 1).trim();
            long start;
            long end;
            if (a.isEmpty()) {
                // suffix range: last N bytes
                long n = Long.parseLong(b);
                if (n <= 0) return null;
                start = Math.max(0, size - n);
                end = size - 1;
            } else {
                start = Long.parseLong(a);
                end = b.isEmpty() ? size - 1 : Long.parseLong(b);
            }
            if (start < 0 || start >= size || end < start) return null;
            if (end >= size) end = size - 1;
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---- LAN share server ----

    /**
     * Temporary one-file HTTP server for route 1. Serves only the
     * given APK behind the token; stops itself at expiry and when
     * close()d (dialog dismissed). Bind to the LAN address when
     * known so it is not reachable on other interfaces.
     */
    public static final class ShareServer implements Closeable {
        private final File apkFile;
        private final String versionName;
        private final String bindIp;
        private final long ttlMs;
        private final String token;
        private final AtomicInteger downloads = new AtomicInteger();
        private volatile ServerSocket socket;
        private volatile Thread acceptThread;
        private volatile Thread expiryThread;
        private volatile long expiresAtMs;
        private volatile boolean running;

        public ShareServer(File apkFile, String versionName,
                           String bindIp, long ttlMs) {
            this.apkFile = apkFile;
            this.versionName = versionName == null ? "" : versionName;
            this.bindIp = bindIp;
            this.ttlMs = ttlMs > 0 ? ttlMs : LAN_TTL_MS;
            this.token = newToken(null);
        }

        public synchronized void start() throws IOException {
            if (running) return;
            if (apkFile == null || !apkFile.isFile()
                    || apkFile.length() == 0) {
                throw new IOException("安装包文件不存在");
            }
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            if (bindIp != null && !bindIp.isEmpty()) {
                ss.bind(new java.net.InetSocketAddress(
                        InetAddress.getByName(bindIp), 0));
            } else {
                ss.bind(new java.net.InetSocketAddress(0));
            }
            socket = ss;
            expiresAtMs = System.currentTimeMillis() + ttlMs;
            running = true;
            acceptThread = new Thread(this::acceptLoop,
                    "app-share-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            expiryThread = new Thread(() -> {
                try {
                    Thread.sleep(ttlMs);
                } catch (InterruptedException ignored) {
                    return;
                }
                close();
            }, "app-share-expiry");
            expiryThread.setDaemon(true);
            expiryThread.start();
        }

        public boolean isRunning() { return running; }
        public int port() {
            ServerSocket ss = socket;
            return ss == null ? -1 : ss.getLocalPort();
        }
        public String token() { return token; }
        public long expiresAtMs() { return expiresAtMs; }
        public int downloads() { return downloads.get(); }

        public String url(String ip) {
            return lanDownloadUrl(ip, port(), token);
        }

        @Override
        public synchronized void close() {
            running = false;
            Thread t = expiryThread;
            if (t != null && t != Thread.currentThread()) {
                t.interrupt();
            }
            ServerSocket ss = socket;
            socket = null;
            if (ss != null) {
                try { ss.close(); } catch (IOException ignored) { }
            }
        }

        private void acceptLoop() {
            while (running) {
                final Socket conn;
                try {
                    ServerSocket ss = socket;
                    if (ss == null) return;
                    conn = ss.accept();
                } catch (IOException e) {
                    return; // closed or expired
                }
                Thread worker = new Thread(() -> handle(conn),
                        "app-share-conn");
                worker.setDaemon(true);
                worker.start();
            }
        }

        private void handle(Socket conn) {
            try (Socket c = conn) {
                c.setSoTimeout(15000);
                handleConnection(c.getInputStream(),
                        c.getOutputStream());
            } catch (Throwable ignored) {
                // One bad connection must not kill the share server.
            }
        }

        /**
         * One HTTP request over streams (socket on the phone,
         * byte arrays in desktop tests). Only the token page and
         * the APK exist; see route().
         */
        public void handleConnection(InputStream rawIn,
                                     OutputStream rawOut) {
            try {
                InputStream in = new BufferedInputStream(rawIn);
                String head = readHead(in);
                if (head == null) return;
                String[] lines = head.split("\r\n|\n");
                if (lines.length == 0) return;
                String[] parts = lines[0].split(" ");
                if (parts.length < 2) return;
                String method = parts[0];
                String path = parts[1];
                String range = null;
                for (int i = 1; i < lines.length; i++) {
                    int colon = lines[i].indexOf(':');
                    if (colon <= 0) continue;
                    if (lines[i].substring(0, colon).trim()
                            .equalsIgnoreCase("Range")) {
                        range = lines[i].substring(colon + 1).trim();
                    }
                }
                OutputStream out = new BufferedOutputStream(rawOut);
                if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    writeText(out, 405, "Method Not Allowed",
                            "text/plain; charset=utf-8", "不支持");
                    out.flush();
                    return;
                }
                boolean headOnly = "HEAD".equals(method);
                int r = route(path, token, expiresAtMs,
                        System.currentTimeMillis());
                if (r == ROUTE_PAGE) {
                    writeText(out, 200, "OK",
                            "text/html; charset=utf-8",
                            headOnly ? null : downloadPageHtml(
                                    versionName, apkFile.length(),
                                    token));
                } else if (r == ROUTE_APK) {
                    serveApk(out, range, headOnly);
                } else if (r == ROUTE_EXPIRED) {
                    writeText(out, 410, "Gone",
                            "text/html; charset=utf-8",
                            headOnly ? null : expiredPageHtml());
                } else {
                    writeText(out, 404, "Not Found",
                            "text/plain; charset=utf-8",
                            headOnly ? null : "没有这个页面");
                }
                out.flush();
            } catch (Throwable ignored) {
                // One bad connection must not kill the share server.
            }
        }

        /** Read request line + headers, capped; null on garbage. */
        private static String readHead(InputStream in)
                throws IOException {
            StringBuilder sb = new StringBuilder();
            int matched = 0; // progress through \r\n\r\n
            int b;
            while (sb.length() < 16384 && (b = in.read()) >= 0) {
                sb.append((char) b);
                if ((matched == 0 || matched == 2) && b == '\r') {
                    matched++;
                } else if ((matched == 1 || matched == 3)
                        && b == '\n') {
                    matched++;
                    if (matched == 4) break;
                } else if (b == '\n' && sb.length() >= 2
                        && sb.charAt(sb.length() - 2) == '\n') {
                    break; // bare \n\n
                } else {
                    matched = b == '\r' ? 1 : 0;
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }

        private void serveApk(OutputStream out, String rangeHeader,
                              boolean headOnly) throws IOException {
            long size = apkFile.length();
            long[] range = parseRange(rangeHeader, size);
            long start = range == null ? 0 : range[0];
            long end = range == null ? size - 1 : range[1];
            long len = end - start + 1;
            String fileName = apkFileName(versionName);
            String encoded = URLEncoder.encode(fileName, "UTF-8")
                    .replace("+", "%20");
            StringBuilder h = new StringBuilder();
            h.append(range == null
                    ? "HTTP/1.1 200 OK\r\n"
                    : "HTTP/1.1 206 Partial Content\r\n");
            h.append("Content-Type: application/vnd.android"
                    + ".package-archive\r\n");
            h.append("Content-Disposition: attachment; "
                    + "filename=\"phone-server.apk\"; "
                    + "filename*=UTF-8''").append(encoded)
                    .append("\r\n");
            h.append("Content-Length: ").append(len).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            if (range != null) {
                h.append("Content-Range: bytes ").append(start)
                        .append('-').append(end).append('/')
                        .append(size).append("\r\n");
            }
            h.append("Cache-Control: no-store\r\n");
            h.append("X-Content-Type-Options: nosniff\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            if (headOnly) return;
            downloads.incrementAndGet();
            try (InputStream fin = new BufferedInputStream(
                    new FileInputStream(apkFile))) {
                skipFully(fin, start);
                byte[] buf = new byte[65536];
                long left = len;
                while (left > 0) {
                    int n = fin.read(buf, 0,
                            (int) Math.min(buf.length, left));
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
        }

        private static void skipFully(InputStream in, long n)
                throws IOException {
            long left = n;
            while (left > 0) {
                long skipped = in.skip(left);
                if (skipped <= 0) {
                    if (in.read() < 0) return;
                    skipped = 1;
                }
                left -= skipped;
            }
        }

        private static void writeText(OutputStream out, int code,
                                      String reason, String type,
                                      String body) throws IOException {
            byte[] bytes = body == null ? new byte[0]
                    : body.getBytes(StandardCharsets.UTF_8);
            String h = "HTTP/1.1 " + code + " " + reason + "\r\n"
                    + "Content-Type: " + type + "\r\n"
                    + "Content-Length: " + bytes.length + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "X-Content-Type-Options: nosniff\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(h.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
        }
    }
}
