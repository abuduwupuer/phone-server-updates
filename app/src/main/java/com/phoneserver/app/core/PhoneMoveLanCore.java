package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v4.2.5 扫码搬家: same-Wi-Fi direct transfer, no file picking.
 *
 * Old phone packs everything into the normal PhoneMoveCore pack
 * encrypted with a fresh random password, serves that one file on
 * the LAN behind a one-time 128-bit token, and shows a QR code
 * carrying LAN address + port + token + pack password. New phone
 * scans it (QrScanActivity), downloads with Range resume and
 * automatic retry, then imports through the existing verified
 * PhoneMoveManager.importPack path. The pack itself is AES-GCM
 * encrypted, so secrets never cross the Wi-Fi in plaintext; the
 * token dies after one complete download, on expiry (30 min), or
 * when the QR dialog closes. Pure Java, desktop-testable.
 */
public final class PhoneMoveLanCore {

    private PhoneMoveLanCore() { }

    public static final long TTL_MS = 30 * 60 * 1000L;
    public static final String PREFIX = "PSMOVE1|";

    public interface Progress {
        boolean isCancelled();
        void onProgress(long done, long total);
    }

    public interface Listener {
        /** Plain-language state for the old phone's QR dialog. */
        void onState(String text);
        void onSent(long sent, long total);
    }

    // ---- QR payload ------------------------------------------------

    public static final class Payload {
        public String host;
        public int port;
        public String token;
        public String password;
    }

    /** Random pack password, only ever shown inside the QR code. */
    public static String newPassword(SecureRandom random) {
        byte[] b = new byte[18];
        (random == null ? new SecureRandom() : random).nextBytes(b);
        StringBuilder sb = new StringBuilder(24);
        for (byte v : b) {
            sb.append(Character.forDigit((v >> 4) & 0xf, 16));
            sb.append(Character.forDigit(v & 0xf, 16));
        }
        return sb.toString();
    }

    public static String payloadText(String host, int port,
                                     String token, String password) {
        return PREFIX + host + "|" + port + "|" + token + "|"
                + password;
    }

    /** Parse a scanned QR; null when it is not a move code. */
    public static Payload parsePayload(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (!t.startsWith(PREFIX)) return null;
        String[] parts = t.substring(PREFIX.length()).split("\\|", -1);
        if (parts.length != 4) return null;
        Payload p = new Payload();
        p.host = parts[0].trim();
        p.token = parts[2].trim();
        p.password = parts[3].trim();
        try {
            p.port = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (p.host.isEmpty() || p.port <= 0 || p.port > 65535
                || p.token.length() < 16 || p.password.length() < 12) {
            return null;
        }
        return p;
    }

    // ---- old phone: one-file LAN server ----------------------------

    public static final class MoveServer implements Closeable {
        private final File packFile;
        private final String bindIp;
        private final long ttlMs;
        private final Listener listener;
        private final String token;
        private final AtomicLong maxSent = new AtomicLong();
        private volatile ServerSocket socket;
        private volatile Thread expiryThread;
        private volatile long expiresAtMs =
                System.currentTimeMillis() + TTL_MS;
        private volatile boolean running;
        private volatile boolean completed;

        public MoveServer(File packFile, String bindIp, long ttlMs,
                          Listener listener) {
            this.packFile = packFile;
            this.bindIp = bindIp;
            this.ttlMs = ttlMs > 0 ? ttlMs : TTL_MS;
            this.listener = listener;
            this.token = AppShareCore.newToken(null);
        }

        public synchronized void start() throws IOException {
            if (running) return;
            if (packFile == null || !packFile.isFile()
                    || packFile.length() == 0) {
                throw new IOException("搬家包还没打包好");
            }
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            if (bindIp != null && !bindIp.isEmpty()) {
                ss.bind(new InetSocketAddress(
                        InetAddress.getByName(bindIp), 0));
            } else {
                ss.bind(new InetSocketAddress(0));
            }
            socket = ss;
            expiresAtMs = System.currentTimeMillis() + ttlMs;
            running = true;
            Thread accept = new Thread(this::acceptLoop,
                    "phone-move-lan-accept");
            accept.setDaemon(true);
            accept.start();
            expiryThread = new Thread(() -> {
                try {
                    Thread.sleep(ttlMs);
                } catch (InterruptedException ignored) {
                    return;
                }
                if (!completed) state("二维码已过期，关掉重新生成。");
                close();
            }, "phone-move-lan-expiry");
            expiryThread.setDaemon(true);
            expiryThread.start();
        }

        public boolean isRunning() { return running; }
        public boolean isCompleted() { return completed; }
        public String token() { return token; }
        public long packSize() { return packFile.length(); }
        public int port() {
            ServerSocket ss = socket;
            return ss == null ? -1 : ss.getLocalPort();
        }

        public String qrText(String host, String password) {
            return payloadText(host, port(), token, password);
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

        private void state(String text) {
            if (listener != null) {
                try { listener.onState(text); }
                catch (Throwable ignored) { }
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
                    return;
                }
                Thread worker = new Thread(() -> {
                    try (Socket c = conn) {
                        c.setSoTimeout(30000);
                        handleConnection(c.getInputStream(),
                                c.getOutputStream());
                    } catch (Throwable ignored) { }
                }, "phone-move-lan-conn");
                worker.setDaemon(true);
                worker.start();
            }
        }

        /** One HTTP request; only /m/<token>/pack exists. */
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
                String path = parts[1];
                int q = path.indexOf('?');
                if (q >= 0) path = path.substring(0, q);
                String expected = "/m/" + token + "/pack";
                boolean tokenOk = path.startsWith("/m/")
                        && path.endsWith("/pack")
                        && AppShareCore.tokenMatches(
                                path.substring(3, path.length() - 5),
                                token);
                if (!"GET".equals(parts[0]) || !tokenOk
                        || !path.equals(expected)) {
                    writeText(out, 404, "Not Found", "没有这个页面");
                    out.flush();
                    return;
                }
                if (completed
                        || AppShareCore.isExpired(expiresAtMs,
                                System.currentTimeMillis())) {
                    writeText(out, 410, "Gone", "二维码已失效");
                    out.flush();
                    return;
                }
                servePack(out, range);
                out.flush();
            } catch (Throwable ignored) { }
        }

        private void servePack(OutputStream out, String rangeHeader)
                throws IOException {
            long size = packFile.length();
            long[] range = AppShareCore.parseRange(rangeHeader, size);
            long start = range == null ? 0 : range[0];
            long end = range == null ? size - 1 : range[1];
            long len = end - start + 1;
            StringBuilder h = new StringBuilder();
            h.append(range == null ? "HTTP/1.1 200 OK\r\n"
                    : "HTTP/1.1 206 Partial Content\r\n");
            h.append("Content-Type: application/octet-stream\r\n");
            h.append("Content-Length: ").append(len).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            if (range != null) {
                h.append("Content-Range: bytes ").append(start)
                        .append('-').append(end).append('/')
                        .append(size).append("\r\n");
            }
            h.append("Cache-Control: no-store\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            state("新手机已连上，正在传输…");
            long sent = start;
            try (InputStream fin = new BufferedInputStream(
                    new FileInputStream(packFile))) {
                skipFully(fin, start);
                byte[] buf = new byte[65536];
                long left = len;
                while (left > 0) {
                    int n = fin.read(buf, 0,
                            (int) Math.min(buf.length, left));
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                    sent += n;
                    if (sent > maxSent.get()) {
                        maxSent.set(sent);
                        if (listener != null) {
                            try { listener.onSent(sent, size); }
                            catch (Throwable ignored) { }
                        }
                    }
                }
            }
            out.flush();
            if (end == size - 1 && sent == size) {
                completed = true;
                state("传输完成！新手机正在校验和恢复，"
                        + "这台旧手机可以关掉这个窗口了。");
                // One-time token: stop serving right away.
                Thread closer = new Thread(() -> {
                    try { Thread.sleep(500); }
                    catch (InterruptedException ignored) { }
                    close();
                }, "phone-move-lan-done");
                closer.setDaemon(true);
                closer.start();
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

        private static String readHead(InputStream in)
                throws IOException {
            StringBuilder sb = new StringBuilder();
            int matched = 0;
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
                    break;
                } else {
                    matched = b == '\r' ? 1 : 0;
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }

        private static void writeText(OutputStream out, int code,
                                      String reason, String body)
                throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            String h = "HTTP/1.1 " + code + " " + reason + "\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + bytes.length + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(h.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
        }
    }

    // ---- new phone: resumable download with retry ------------------

    /**
     * Download the pack into destPart, resuming from whatever is
     * already there. Retries dropped connections up to maxAttempts
     * (backoff grows); the partial file is kept on failure so the
     * next try continues instead of restarting. Returns total
     * bytes. Throws IOException with a plain-language reason.
     */
    /** Transport seam: real socket on phones, pipes in tests
     *  (this sandbox intercepts TCP connect, even loopback). */
    public interface Connector {
        Connection open(Payload p) throws IOException;
    }

    public static final class Connection implements Closeable {
        public final InputStream in;
        public final OutputStream out;
        private final Closeable closer;

        public Connection(InputStream in, OutputStream out,
                          Closeable closer) {
            this.in = in;
            this.out = out;
            this.closer = closer;
        }

        @Override
        public void close() {
            if (closer != null) {
                try { closer.close(); } catch (IOException ignored) { }
            }
        }
    }

    public static long download(Payload p, File destPart,
                                Progress progress, int maxAttempts,
                                long backoffMs) throws IOException {
        return download(p, destPart, progress, maxAttempts,
                backoffMs, payload -> {
                    Socket socket = new Socket();
                    socket.connect(new InetSocketAddress(
                            payload.host, payload.port), 10000);
                    socket.setSoTimeout(30000);
                    return new Connection(socket.getInputStream(),
                            socket.getOutputStream(), socket);
                });
    }

    public static long download(Payload p, File destPart,
                                Progress progress, int maxAttempts,
                                long backoffMs, Connector connector)
            throws IOException {
        if (p == null) throw new IOException("二维码不对");
        int attempts = Math.max(1, maxAttempts);
        IOException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            if (progress != null && progress.isCancelled()) {
                throw new IOException("已取消");
            }
            try {
                return downloadOnce(p, destPart, progress, connector);
            } catch (IOException e) {
                last = e;
                String msg = e.getMessage();
                if (msg != null && (msg.startsWith("已取消")
                        || msg.contains("已失效")
                        || msg.contains("二维码不对"))) {
                    throw e;
                }
                if (attempt < attempts) {
                    try {
                        Thread.sleep(Math.max(0, backoffMs) * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("已取消");
                    }
                }
            }
        }
        throw new IOException("连不上旧手机或传输中断（已自动重试 "
                + attempts + " 次）。"
                + "确认两台手机连同一个 Wi-Fi、旧手机的二维码"
                + "窗口还开着，再点重试，已传的部分不会重传。"
                + (last != null && last.getMessage() != null
                        ? "（" + last.getMessage() + "）" : ""));
    }

    private static long downloadOnce(Payload p, File destPart,
                                     Progress progress,
                                     Connector connector)
            throws IOException {
        long offset = destPart.isFile() ? destPart.length() : 0;
        Connection conn = connector.open(p);
        try {
            OutputStream out = conn.out;
            StringBuilder req = new StringBuilder();
            req.append("GET /m/").append(p.token)
                    .append("/pack HTTP/1.1\r\n");
            req.append("Host: ").append(p.host).append(':')
                    .append(p.port).append("\r\n");
            if (offset > 0) {
                req.append("Range: bytes=").append(offset)
                        .append("-\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            out.write(req.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();

            InputStream in = new BufferedInputStream(conn.in);
            String head = MoveServer.readHead(in);
            if (head == null) {
                throw new IOException("旧手机没回应");
            }
            String[] lines = head.split("\r\n|\n");
            int status = 0;
            if (lines.length > 0) {
                String[] sp = lines[0].split(" ");
                if (sp.length >= 2) {
                    try { status = Integer.parseInt(sp[1]); }
                    catch (NumberFormatException ignored) { }
                }
            }
            if (status == 410) {
                throw new IOException("二维码已失效，"
                        + "让旧手机重新生成二维码再扫。");
            }
            if (status == 404) {
                throw new IOException("二维码不对，"
                        + "请扫旧手机上刚生成的搬家二维码。");
            }
            if (status != 200 && status != 206) {
                throw new IOException("旧手机回应异常（" + status
                        + "）");
            }
            long contentLength = -1;
            long total = -1;
            long rangeStart = -1;
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0) continue;
                String name = lines[i].substring(0, colon).trim()
                        .toLowerCase(Locale.ROOT);
                String value = lines[i].substring(colon + 1).trim();
                try {
                    if (name.equals("content-length")) {
                        contentLength = Long.parseLong(value);
                    } else if (name.equals("content-range")) {
                        // bytes start-end/total
                        String v = value.replace("bytes", "").trim();
                        int dash = v.indexOf('-');
                        int slash = v.indexOf('/');
                        if (dash > 0 && slash > dash) {
                            rangeStart = Long.parseLong(
                                    v.substring(0, dash).trim());
                            total = Long.parseLong(
                                    v.substring(slash + 1).trim());
                        }
                    }
                } catch (NumberFormatException ignored) { }
            }
            if (status == 200) {
                // Server sent from the start: restart the file.
                offset = 0;
                total = contentLength;
            } else {
                if (rangeStart != offset) {
                    throw new IOException("续传位置对不上");
                }
                if (total < 0 && contentLength >= 0) {
                    total = offset + contentLength;
                }
            }
            if (contentLength < 0) {
                throw new IOException("旧手机没报文件大小");
            }
            if (destPart.getParentFile() != null) {
                destPart.getParentFile().mkdirs();
            }
            long done = offset;
            long left = contentLength;
            try (RandomAccessFile raf =
                         new RandomAccessFile(destPart, "rw")) {
                raf.setLength(offset);
                raf.seek(offset);
                byte[] buf = new byte[65536];
                while (left > 0) {
                    if (progress != null && progress.isCancelled()) {
                        throw new IOException("已取消");
                    }
                    int n = in.read(buf, 0,
                            (int) Math.min(buf.length, left));
                    if (n < 0) {
                        throw new IOException("传输中断，"
                                + "已传 " + done + " 字节");
                    }
                    raf.write(buf, 0, n);
                    left -= n;
                    done += n;
                    if (progress != null) {
                        progress.onProgress(done, total);
                    }
                }
            }
            if (total > 0 && done != total) {
                throw new IOException("没传完（" + done + "/"
                        + total + "）");
            }
            return done;
        } finally {
            conn.close();
        }
    }
}
