package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal tunnelmole client (v3.4.6), implemented from the published
 * protocol of the open-source tunnelmole client (MIT); no third-party
 * code or libraries. Pure Java (no Android APIs) so the desktop test
 * suite can exercise the WebSocket framing and message handling.
 *
 * Protocol: WSS to service.tunnelmole.com:8083, JSON text messages.
 *   client -> {type:"initialise", clientId, connectionInfo:{}}
 *   server -> {type:"hostnameAssigned", hostname:"xxx.tunnelmole.net"}
 *   server -> {type:"forwardedRequest", requestId, url, headers,
 *              method, body:base64}
 *   client -> {type:"forwardedResponse", requestId, url, statusCode,
 *              headers, body:base64}
 * Free tier (verified on tunnelmole.com pricing 2026-12): no signup,
 * random subdomain, no visitor warning page, 5 concurrent tunnels,
 * 10 tunnels/hour, 12-hour timeout. The hourly cap is why
 * ServerService gates attempts (see TunnelCore.tunnelmoleWaitMs).
 */
public final class TunnelmoleTunnel {

    public interface Listener {
        void onClosed(String reason);
        default void onLog(String line) { }
    }

    public static final String HOST = "service.tunnelmole.com";
    public static final int PORT = 8083;

    private static final String WS_GUID =
            "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int OP_CONTINUATION = 0;
    private static final int OP_TEXT = 1;
    private static final int OP_BINARY = 2;
    private static final int OP_CLOSE = 8;
    private static final int OP_PING = 9;
    private static final int OP_PONG = 10;
    /** Cap one reassembled WS message / one HTTP body (base64 inflates). */
    private static final int MAX_MESSAGE_BYTES = 64 * 1024 * 1024;
    private static final long PING_INTERVAL_MS = 25_000;
    private static final long SILENCE_LIMIT_MS = 75_000;

    private final String host;
    private final int port;
    private final boolean useTls;
    private final String localHost;
    private final int localPort;
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private final Object sendLock = new Object();
    private final CountDownLatch assignedLatch = new CountDownLatch(1);

    private volatile Socket socket;
    private volatile InputStream in;
    private volatile OutputStream out;
    private volatile boolean closedByUser = false;
    private volatile boolean connected = false;
    private volatile String url = null;
    private volatile String connectError = null;
    private volatile boolean quotaExceeded = false;
    private volatile long lastReceivedAt = 0;
    private volatile String closeReason = "tunnelmole 通道连接已断开";
    private ThreadPoolExecutor requestPool;

    public TunnelmoleTunnel(int localPort, Listener listener) {
        this(HOST, PORT, true, "127.0.0.1", localPort, listener);
    }

    /** Host/port/TLS/local-host override, used by unit tests with a
        local fake server (the sandbox intercepts IPv4 TCP, so tests
        run the fake over IPv6 loopback). */
    public TunnelmoleTunnel(String host, int port, boolean useTls,
                            String localHost, int localPort,
                            Listener listener) {
        this.host = host;
        this.port = port;
        this.useTls = useTls;
        this.localHost = localHost;
        this.localPort = localPort;
        this.listener = listener;
    }

    public String url() { return url; }

    /** True when the server said the free hourly quota is used up. */
    public boolean quotaExceeded() { return quotaExceeded; }

    /**
     * Connect and wait for the assigned hostname. Blocks up to
     * timeoutMs; on success a reader thread keeps forwarding requests
     * and the listener is told if the tunnel later drops.
     */
    public void connect(long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + Math.max(3000, timeoutMs);
        Socket plain = dial(deadline);
        socket = plain;
        try {
            if (useTls) {
                SSLSocket tls = (SSLSocket) ((SSLSocketFactory)
                        SSLSocketFactory.getDefault()).createSocket(
                        plain, host, port, true);
                SSLParameters params = tls.getSSLParameters();
                params.setServerNames(java.util.Collections.singletonList(
                        new SNIHostName(host)));
                // SSLSocket alone does not verify the hostname.
                params.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(params);
                tls.setSoTimeout(remaining(deadline));
                tls.startHandshake();
                socket = tls;
            }
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(remaining(deadline));
            in = new BufferedInputStream(socket.getInputStream(), 65536);
            out = socket.getOutputStream();
            handshake(deadline);
            // Reader blocks indefinitely from here; changing SO_TIMEOUT
            // after it blocks is unreliable and could kill a quiet tunnel.
            socket.setSoTimeout(0);
            requestPool = new ThreadPoolExecutor(4, 8, 30,
                    TimeUnit.SECONDS, new ArrayBlockingQueue<>(32),
                    r -> {
                        Thread t = new Thread(r, "tunnelmole-req");
                        t.setDaemon(true);
                        return t;
                    });
            lastReceivedAt = System.currentTimeMillis();
            Thread reader = new Thread(this::readLoop, "tunnelmole-read");
            reader.setDaemon(true);
            reader.start();
            sendText(buildInitialiseMessage(UUID.randomUUID().toString()));
            long wait = deadline - System.currentTimeMillis();
            if (wait <= 0 || !assignedLatch.await(wait,
                    TimeUnit.MILLISECONDS)) {
                throw new IOException("tunnelmole 服务器超时没分配网址"
                        + "（当前网络可能连不上这个通道）");
            }
            if (url == null) {
                throw new IOException(connectError != null ? connectError
                        : "tunnelmole 服务器没有分配网址");
            }
            connected = true;
            Thread ping = new Thread(this::pingLoop, "tunnelmole-ping");
            ping.setDaemon(true);
            ping.start();
        } catch (Exception e) {
            close();
            throw e;
        }
    }

    /** TCP dial, IPv4 first (broken mobile IPv6 is a common failure). */
    private Socket dial(long deadline) throws IOException {
        InetAddress[] addrs = InetAddress.getAllByName(host);
        List<InetAddress> ordered = new ArrayList<>();
        for (InetAddress a : addrs) {
            if (a instanceof Inet4Address) ordered.add(a);
        }
        for (InetAddress a : addrs) {
            if (!(a instanceof Inet4Address)) ordered.add(a);
        }
        IOException last = null;
        for (InetAddress a : ordered) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(a, port), remaining(deadline));
                return s;
            } catch (IOException e) {
                last = e;
                try { s.close(); } catch (IOException ignored) { }
                if (System.currentTimeMillis() >= deadline) break;
            }
        }
        throw last != null ? last
                : new IOException("tunnelmole 服务器域名解析失败（DNS）");
    }

    private static int remaining(long deadline) throws IOException {
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) throw new IOException("tunnelmole 连接超时");
        return (int) Math.min(left, 30000);
    }

    private void handshake(long deadline) throws IOException {
        byte[] keyBytes = new byte[16];
        random.nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);
        String req = "GET / HTTP/1.1\r\n"
                + "Host: " + host + ":" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "User-Agent: PhoneServer tunnelmole-client\r\n"
                + "\r\n";
        out.write(req.getBytes(StandardCharsets.UTF_8));
        out.flush();
        String head = readHttpHead(in, 16384);
        String[] lines = head.split("\r\n");
        String status = lines.length > 0 ? lines[0] : "";
        if (!status.contains(" 101")) {
            if (status.contains(" 429")) {
                quotaExceeded = true;
                throw new IOException("tunnelmole 免费额度已用完"
                        + "（每小时最多开 10 次），等一会儿再试");
            }
            throw new IOException("tunnelmole 服务器拒绝了连接（"
                    + status.trim() + "），当前网络可能拦截了这个通道");
        }
        String accept = null;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0 && lines[i].substring(0, colon).trim()
                    .equalsIgnoreCase("Sec-WebSocket-Accept")) {
                accept = lines[i].substring(colon + 1).trim();
            }
        }
        if (accept == null || !accept.equals(acceptKey(key))) {
            throw new IOException("tunnelmole 服务器身份校验没通过"
                    + "（WebSocket 握手对不上），已拒绝连接以防冒充");
        }
    }

    /** Sec-WebSocket-Accept value for a client key (RFC 6455). */
    public static String acceptKey(String key) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] digest = sha1.digest((key + WS_GUID)
                    .getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- message loop ----------------------------------------------------

    private void readLoop() {
        ByteArrayOutputStream fragments = null;
        int fragmentOpcode = -1;
        try {
            while (!closedByUser) {
                Frame frame = decodeFrame(in);
                if (frame == null) break; // clean EOF
                lastReceivedAt = System.currentTimeMillis();
                switch (frame.opcode) {
                    case OP_PING:
                        sendFrame(OP_PONG, frame.payload);
                        break;
                    case OP_PONG:
                        break;
                    case OP_CLOSE:
                        closeReason = "tunnelmole 服务器关闭了通道"
                                + closeDetail(frame.payload);
                        return;
                    case OP_TEXT:
                    case OP_BINARY:
                        if (frame.fin) {
                            onMessage(new String(frame.payload,
                                    StandardCharsets.UTF_8));
                        } else {
                            fragments = new ByteArrayOutputStream();
                            fragments.write(frame.payload);
                            fragmentOpcode = frame.opcode;
                        }
                        break;
                    case OP_CONTINUATION:
                        if (fragments == null) {
                            throw new IOException("tunnelmole 协议错误"
                                    + "（收到没有开头的分片帧）");
                        }
                        fragments.write(frame.payload);
                        if (fragments.size() > MAX_MESSAGE_BYTES) {
                            throw new IOException("tunnelmole 消息太大");
                        }
                        if (frame.fin) {
                            byte[] whole = fragments.toByteArray();
                            fragments = null;
                            fragmentOpcode = -1;
                            onMessage(new String(whole,
                                    StandardCharsets.UTF_8));
                        }
                        break;
                    default:
                        throw new IOException("tunnelmole 协议错误"
                                + "（未知帧类型 " + frame.opcode + "）");
                }
            }
        } catch (Exception e) {
            if (!closedByUser && connectError == null) {
                closeReason = friendly(e);
            }
        } finally {
            boolean wasConnected = connected;
            connected = false;
            if (connectError == null && !wasConnected && !closedByUser) {
                connectError = closeReason;
            }
            assignedLatch.countDown();
            shutdownPool();
            closeSocket();
            if (wasConnected && !closedByUser) {
                listener.onClosed(closeReason);
            }
        }
    }

    private static String closeDetail(byte[] payload) {
        if (payload == null || payload.length < 2) return "";
        int code = ((payload[0] & 0xff) << 8) | (payload[1] & 0xff);
        String text = payload.length > 2
                ? new String(payload, 2, payload.length - 2,
                        StandardCharsets.UTF_8).trim() : "";
        return "（代码 " + code + (text.isEmpty() ? "" : "：" + text) + "）";
    }

    private void onMessage(String text) {
        Map<String, Object> msg;
        try {
            msg = parseJsonObject(text);
        } catch (Exception e) {
            listener.onLog("tunnelmole 发来一条看不懂的消息，已忽略");
            return;
        }
        String type = str(msg.get("type"));
        if ("hostnameAssigned".equals(type)) {
            String hostname = str(msg.get("hostname"));
            if (hostname != null && hostname.matches(
                    "[a-z0-9][a-z0-9-]*\\.tunnelmole\\.net")) {
                url = "https://" + hostname;
            } else if (hostname != null && !hostname.isEmpty()) {
                // Trust an assigned hostname shape we did not predict
                // only if it is a plain DNS name (no scheme/path).
                if (hostname.matches("[a-z0-9][a-z0-9.-]*[a-z0-9]")) {
                    url = "https://" + hostname;
                } else {
                    connectError = "tunnelmole 分配的网址格式不对："
                            + hostname;
                }
            } else {
                connectError = "tunnelmole 服务器没有分配网址";
            }
            assignedLatch.countDown();
            return;
        }
        if ("forwardedRequest".equals(type)) {
            dispatchRequest(msg);
            return;
        }
        String error = errorReasonForMessage(msg);
        if (error != null) {
            if ("tooManyDomains".equals(type)) quotaExceeded = true;
            if (url == null) {
                connectError = error;
                assignedLatch.countDown();
            } else {
                closeReason = error;
                listener.onLog(error);
            }
            // hostnameAlreadyTaken / tooManyDomains / clientDisconnect
            // are terminal for this connection; clientMessage is not.
            if (!"clientMessage".equals(type)) closeSocket();
            return;
        }
        listener.onLog("tunnelmole 消息（" + type + "），已忽略");
    }

    private void dispatchRequest(Map<String, Object> msg) {
        ThreadPoolExecutor pool = requestPool;
        if (pool == null) return;
        try {
            pool.execute(() -> {
                String response;
                try {
                    response = handleForwardedRequest(msg, localHost,
                            localPort);
                } catch (Exception e) {
                    response = buildForwardedResponse(
                            str(msg.get("requestId")), str(msg.get("url")),
                            502, textHeaders(),
                            ("本地服务器暂时打不开，请稍后再试。")
                                    .getBytes(StandardCharsets.UTF_8));
                }
                try {
                    sendText(response);
                } catch (Exception e) {
                    closeSocket();
                }
            });
        } catch (Exception rejected) {
            // Pool + queue full: answer 503 instead of dropping the
            // visitor on a hanging connection.
            try {
                sendText(buildForwardedResponse(
                        str(msg.get("requestId")), str(msg.get("url")),
                        503, textHeaders(),
                        "服务器正忙，请稍后再试。"
                                .getBytes(StandardCharsets.UTF_8)));
            } catch (Exception e) {
                closeSocket();
            }
        }
    }

    private void pingLoop() {
        while (!closedByUser && connected) {
            try {
                Thread.sleep(PING_INTERVAL_MS);
            } catch (InterruptedException e) {
                return;
            }
            if (closedByUser || !connected) return;
            if (System.currentTimeMillis() - lastReceivedAt
                    > SILENCE_LIMIT_MS) {
                closeReason = "tunnelmole 通道长时间没响应，已断开";
                closeSocket();
                return;
            }
            try {
                sendFrame(OP_PING, new byte[0]);
            } catch (Exception e) {
                closeSocket();
                return;
            }
        }
    }

    /** User-initiated close: no onClosed callback. */
    public void close() {
        closedByUser = true;
        connected = false;
        try {
            if (out != null) sendFrame(OP_CLOSE, new byte[0]);
        } catch (Exception ignored) { }
        shutdownPool();
        closeSocket();
        assignedLatch.countDown();
    }

    private void shutdownPool() {
        ThreadPoolExecutor pool = requestPool;
        requestPool = null;
        if (pool != null) pool.shutdownNow();
    }

    private void closeSocket() {
        Socket s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    private static String friendly(Exception e) {
        String m = e.getMessage();
        if (m != null && m.contains("tunnelmole")) return m;
        String raw = e.getClass().getSimpleName()
                + (m != null ? ": " + m : "");
        return TunnelCore.friendlySshError(raw)
                .replace("通道", "tunnelmole 通道");
    }

    // ---- WebSocket framing ------------------------------------------------

    public static final class Frame {
        public final boolean fin;
        public final int opcode;
        public final byte[] payload;
        Frame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    private void sendText(String text) throws IOException {
        sendFrame(OP_TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    private void sendFrame(int opcode, byte[] payload) throws IOException {
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        byte[] frame = encodeFrame(opcode, payload, mask);
        synchronized (sendLock) {
            OutputStream o = out;
            if (o == null) throw new IOException("tunnelmole 连接已关闭");
            o.write(frame);
            o.flush();
        }
    }

    /**
     * Encode one client frame (FIN set, masked as RFC 6455 requires
     * of clients). maskKey must be 4 bytes; tests pass a fixed key.
     */
    public static byte[] encodeFrame(int opcode, byte[] payload,
                                     byte[] maskKey) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(
                payload.length + 14);
        buf.write(0x80 | (opcode & 0x0f));
        long len = payload.length;
        if (len < 126) {
            buf.write(0x80 | (int) len);
        } else if (len <= 0xffff) {
            buf.write(0x80 | 126);
            buf.write((int) (len >>> 8) & 0xff);
            buf.write((int) len & 0xff);
        } else {
            buf.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) {
                buf.write((int) (len >>> (8 * i)) & 0xff);
            }
        }
        buf.write(maskKey, 0, 4);
        for (int i = 0; i < payload.length; i++) {
            buf.write(payload[i] ^ maskKey[i & 3]);
        }
        return buf.toByteArray();
    }

    /** Decode one frame; null on clean EOF before a new frame. */
    public static Frame decodeFrame(InputStream in) throws IOException {
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = readByte(in);
        boolean fin = (b0 & 0x80) != 0;
        if ((b0 & 0x70) != 0) {
            throw new IOException("tunnelmole 协议错误（帧带未知扩展位）");
        }
        int opcode = b0 & 0x0f;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7f;
        if (len == 126) {
            len = ((long) readByte(in) << 8) | readByte(in);
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) len = (len << 8) | readByte(in);
        }
        if (len < 0 || len > MAX_MESSAGE_BYTES) {
            throw new IOException("tunnelmole 消息太大");
        }
        if (opcode >= OP_CLOSE && len > 125) {
            throw new IOException("tunnelmole 协议错误（控制帧太长）");
        }
        byte[] mask = null;
        if (masked) {
            mask = readExact(in, 4);
        }
        byte[] payload = readExact(in, (int) len);
        if (masked) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= mask[i & 3];
            }
        }
        return new Frame(fin, opcode, payload);
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new IOException("tunnelmole 连接中途断开");
        return b;
    }

    private static byte[] readExact(InputStream in, int n)
            throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new IOException("tunnelmole 连接中途断开");
            off += r;
        }
        return buf;
    }

    // ---- tunnelmole messages ----------------------------------------------

    public static String buildInitialiseMessage(String clientId) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "initialise");
        msg.put("clientId", clientId);
        msg.put("connectionInfo", new LinkedHashMap<>());
        return writeJson(msg);
    }

    /**
     * Plain-Chinese reason for a server error message, or null when
     * the message is not an error type we know.
     */
    public static String errorReasonForMessage(Map<String, Object> msg) {
        if (msg == null) return null;
        String type = str(msg.get("type"));
        if (type == null) return null;
        String detail = str(msg.get("message"));
        if (detail == null) detail = str(msg.get("error"));
        String suffix = detail != null && !detail.isEmpty()
                ? "（服务器说：" + detail + "）" : "";
        switch (type) {
            case "hostnameAlreadyTaken":
                return "tunnelmole 随机网址已被占用，已换其他通道" + suffix;
            case "tooManyDomains":
                return "tunnelmole 免费额度已用完（每小时最多开 10 次、"
                        + "同时最多 5 条），等一会儿再试它，已换其他通道"
                        + suffix;
            case "clientMessage":
                return "tunnelmole 服务器消息：" + (detail != null
                        ? detail : "（没有内容）");
            case "clientDisconnect":
                return "tunnelmole 服务器断开了通道" + suffix;
            default:
                return null;
        }
    }

    public static String buildForwardedResponse(String requestId,
            String url, int statusCode, Map<String, Object> headers,
            byte[] body) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "forwardedResponse");
        msg.put("requestId", requestId);
        msg.put("url", url);
        msg.put("statusCode", statusCode);
        msg.put("headers", headers);
        msg.put("body", Base64.getEncoder().encodeToString(
                body == null ? new byte[0] : body));
        return writeJson(msg);
    }

    private static Map<String, Object> textHeaders() {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("content-type", "text/plain; charset=utf-8");
        return h;
    }

    /**
     * Forward one forwardedRequest to the local HTTP server and build
     * the forwardedResponse JSON. Local failures become a 502 the
     * visitor can read instead of a hanging page.
     */
    public static String handleForwardedRequest(
            Map<String, Object> msg, int localPort) {
        return handleForwardedRequest(msg, "127.0.0.1", localPort);
    }

    public static String handleForwardedRequest(
            Map<String, Object> msg, String localHost, int localPort) {
        String requestId = str(msg.get("requestId"));
        String url = str(msg.get("url"));
        String method = str(msg.get("method"));
        if (method == null || method.isEmpty()) method = "GET";
        method = method.toUpperCase(Locale.ROOT);
        byte[] body = decodeBody(str(msg.get("body")));
        try (Socket local = new Socket()) {
            local.connect(new InetSocketAddress(localHost, localPort),
                    10000);
            local.setSoTimeout(120000);
            local.setTcpNoDelay(true);
            OutputStream lout = local.getOutputStream();
            StringBuilder head = new StringBuilder();
            head.append(method).append(' ').append(requestTarget(url))
                    .append(" HTTP/1.1\r\n");
            head.append("Host: 127.0.0.1:").append(localPort).append("\r\n");
            String originalHost = null;
            boolean hasForwardedHost = false;
            Map<String, Object> headers = asMap(msg.get("headers"));
            if (headers != null) {
                for (Map.Entry<String, Object> e : headers.entrySet()) {
                    String name = e.getKey();
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (lower.equals("host")) {
                        originalHost = headerValue(e.getValue());
                        continue;
                    }
                    if (isHopByHop(lower)
                            || lower.equals("content-length")) continue;
                    if (lower.equals("x-forwarded-host")) {
                        hasForwardedHost = true;
                    }
                    for (String value : headerValues(e.getValue())) {
                        head.append(name).append(": ").append(value)
                                .append("\r\n");
                    }
                }
            }
            if (originalHost != null && !hasForwardedHost) {
                head.append("X-Forwarded-Host: ").append(originalHost)
                        .append("\r\n");
            }
            head.append("X-Forwarded-Proto: https\r\n");
            head.append("Connection: close\r\n");
            if (body.length > 0 || method.equals("POST")
                    || method.equals("PUT") || method.equals("PATCH")) {
                head.append("Content-Length: ").append(body.length)
                        .append("\r\n");
            }
            head.append("\r\n");
            lout.write(head.toString().getBytes(StandardCharsets.UTF_8));
            if (body.length > 0) lout.write(body);
            lout.flush();

            BufferedInputStream lin = new BufferedInputStream(
                    local.getInputStream(), 65536);
            String respHead = readHttpHead(lin, 65536);
            String[] lines = respHead.split("\r\n");
            int status = parseStatus(lines.length > 0 ? lines[0] : "");
            Map<String, Object> respHeaders = new LinkedHashMap<>();
            String transferEncoding = null;
            long contentLength = -1;
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0) continue;
                String name = lines[i].substring(0, colon).trim();
                String value = lines[i].substring(colon + 1).trim();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.equals("transfer-encoding")) {
                    transferEncoding = value.toLowerCase(Locale.ROOT);
                }
                if (lower.equals("content-length")) {
                    try {
                        contentLength = Long.parseLong(value);
                    } catch (NumberFormatException ignored) { }
                }
                // The tunnelmole server sets framing from the body we
                // return; forwarding length/encoding would corrupt it.
                if (isHopByHop(lower) || lower.equals("content-length")) {
                    continue;
                }
                addHeader(respHeaders, name, value);
            }
            byte[] respBody;
            if (method.equals("HEAD") || status == 204 || status == 304
                    || (status >= 100 && status < 200)) {
                respBody = new byte[0];
            } else if (transferEncoding != null
                    && transferEncoding.contains("chunked")) {
                respBody = readChunked(lin);
            } else if (contentLength >= 0) {
                if (contentLength > MAX_MESSAGE_BYTES) {
                    throw new IOException("本地响应太大");
                }
                respBody = readExact(lin, (int) contentLength);
            } else {
                respBody = readToEof(lin);
            }
            return buildForwardedResponse(requestId, url, status,
                    respHeaders, respBody);
        } catch (Exception e) {
            return buildForwardedResponse(requestId, url, 502,
                    textHeaders(),
                    "本地服务器暂时打不开，请稍后再试。"
                            .getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Origin-form target (path?query) from a full URL or a path. */
    public static String requestTarget(String url) {
        if (url == null || url.isEmpty()) return "/";
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return url.startsWith("/") ? url : "/" + url;
        }
        try {
            URI uri = new URI(url);
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            return path;
        } catch (Exception e) {
            return "/";
        }
    }

    private static boolean isHopByHop(String lowerName) {
        switch (lowerName) {
            case "connection":
            case "keep-alive":
            case "proxy-connection":
            case "te":
            case "trailer":
            case "transfer-encoding":
            case "upgrade":
            case "proxy-authorization":
            case "proxy-authenticate":
                return true;
            default:
                return false;
        }
    }

    private static void addHeader(Map<String, Object> headers,
                                  String name, String value) {
        // Duplicate headers (notably Set-Cookie) become a JSON array,
        // matching what the official client forwards.
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) {
                Object existing = headers.get(key);
                if (existing instanceof List) {
                    @SuppressWarnings("unchecked")
                    List<Object> list = (List<Object>) existing;
                    list.add(value);
                } else {
                    List<Object> list = new ArrayList<>();
                    list.add(existing);
                    list.add(value);
                    headers.put(key, list);
                }
                return;
            }
        }
        headers.put(name, value);
    }

    private static int parseStatus(String statusLine) {
        String[] parts = statusLine.split(" ");
        if (parts.length >= 2) {
            try {
                return Integer.parseInt(parts[1]);
            } catch (NumberFormatException ignored) { }
        }
        return 502;
    }

    /** Read an HTTP head up to and including the blank line. */
    private static String readHttpHead(InputStream in, int cap)
            throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        final byte[] end = {'\r', '\n', '\r', '\n'};
        int b;
        while ((b = in.read()) >= 0) {
            buf.write(b);
            if (buf.size() > cap) throw new IOException("HTTP 头太大");
            if (b == end[matched]) {
                matched++;
                if (matched == 4) break;
            } else {
                matched = b == '\r' ? 1 : 0;
            }
        }
        if (buf.size() == 0) throw new IOException("对方直接关闭了连接");
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            long size;
            try {
                size = Long.parseLong(sizeLine.trim(), 16);
            } catch (NumberFormatException e) {
                throw new IOException("本地响应分块格式不对");
            }
            if (size == 0) {
                // Trailer headers end with a blank line.
                while (!readLine(in).isEmpty()) { }
                break;
            }
            if (body.size() + size > MAX_MESSAGE_BYTES) {
                throw new IOException("本地响应太大");
            }
            body.write(readExact(in, (int) size));
            readLine(in); // trailing CRLF after the chunk
        }
        return body.toByteArray();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) throw new IOException("行太长");
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] readToEof(InputStream in) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) >= 0) {
            body.write(buf, 0, n);
            if (body.size() > MAX_MESSAGE_BYTES) {
                throw new IOException("本地响应太大");
            }
        }
        return body.toByteArray();
    }

    private static byte[] decodeBody(String base64) {
        if (base64 == null || base64.isEmpty()) return new byte[0];
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            try {
                return Base64.getMimeDecoder().decode(base64);
            } catch (IllegalArgumentException e2) {
                return new byte[0];
            }
        }
    }

    // ---- minimal JSON (no third-party library) -----------------------------

    public static Map<String, Object> parseJsonObject(String text) {
        Object value = new JsonParser(text).parse();
        Map<String, Object> map = asMap(value);
        if (map == null) throw new IllegalArgumentException("不是 JSON 对象");
        return map;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static String str(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static String headerValue(Object value) {
        List<String> values = headerValues(value);
        return values.isEmpty() ? null : values.get(0);
    }

    private static List<String> headerValues(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                if (item != null) out.add(String.valueOf(item));
            }
        } else if (value != null) {
            out.add(String.valueOf(value));
        }
        return out;
    }

    public static String writeJson(Object value) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, value);
        return sb.toString();
    }

    private static void writeJson(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String) {
            writeJsonString(sb, (String) value);
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeJsonString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeJson(sb, e.getValue());
            }
            sb.append('}');
        } else if (value instanceof List) {
            sb.append('[');
            boolean first = true;
            for (Object item : (List<?>) value) {
                if (!first) sb.append(',');
                first = false;
                writeJson(sb, item);
            }
            sb.append(']');
        } else {
            writeJsonString(sb, String.valueOf(value));
        }
    }

    private static void writeJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    private static final class JsonParser {
        private final String s;
        private int pos;
        private int depth;

        JsonParser(String s) {
            this.s = s == null ? "" : s;
        }

        Object parse() {
            Object value = value();
            skipWs();
            if (pos != s.length()) throw error();
            return value;
        }

        private IllegalArgumentException error() {
            return new IllegalArgumentException("JSON 格式不对 @" + pos);
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private Object value() {
            skipWs();
            if (pos >= s.length()) throw error();
            if (++depth > 64) throw error();
            try {
                char c = s.charAt(pos);
                switch (c) {
                    case '{': return object();
                    case '[': return array();
                    case '"': return string();
                    case 't': expect("true"); return Boolean.TRUE;
                    case 'f': expect("false"); return Boolean.FALSE;
                    case 'n': expect("null"); return null;
                    default: return number();
                }
            } finally {
                depth--;
            }
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, pos)) throw error();
            pos += literal.length();
        }

        private Map<String, Object> object() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++; // {
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != '"') throw error();
                String key = string();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') throw error();
                pos++;
                map.put(key, value());
                skipWs();
                if (pos >= s.length()) throw error();
                char c = s.charAt(pos++);
                if (c == '}') return map;
                if (c != ',') throw error();
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            pos++; // [
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(value());
                skipWs();
                if (pos >= s.length()) throw error();
                char c = s.charAt(pos++);
                if (c == ']') return list;
                if (c != ',') throw error();
            }
        }

        private String string() {
            StringBuilder sb = new StringBuilder();
            pos++; // opening quote
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw error();
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw error();
                            sb.append((char) Integer.parseInt(
                                    s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default: throw error();
                    }
                } else {
                    sb.append(c);
                }
            }
            throw error();
        }

        private Number number() {
            int start = pos;
            while (pos < s.length()
                    && "-+0123456789.eE".indexOf(s.charAt(pos)) >= 0) {
                pos++;
            }
            if (start == pos) throw error();
            String text = s.substring(start, pos);
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException e) {
                try {
                    return Double.parseDouble(text);
                } catch (NumberFormatException e2) {
                    throw error();
                }
            }
        }
    }
}
