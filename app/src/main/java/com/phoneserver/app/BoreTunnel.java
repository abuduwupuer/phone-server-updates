package com.phoneserver.app;

import com.phoneserver.app.core.TunnelCore;
import com.phoneserver.app.core.ErrorCore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Minimal bore.pub client (protocol: null-delimited JSON frames on
 * bore.pub:7835, see ekzhang/bore). Last-resort free channel: the public
 * address is http://bore.pub:<random port>/ (plain HTTP, no TLS).
 * Implemented from the published protocol; no third-party code.
 */
final class BoreTunnel {

    interface Listener {
        void onClosed(String reason);
    }

    private static final String HOST = "bore.pub";
    private static final int CONTROL_PORT = 7835;

    private final int localPort;
    private final Listener listener;
    private volatile Socket control;
    private volatile boolean closed = false;
    private volatile String url = null;

    BoreTunnel(int localPort, Listener listener) {
        this.localPort = localPort;
        this.listener = listener;
    }

    String url() { return url; }

    /** Connect; blocks until the public port is assigned or it fails. */
    void connect(long timeoutMs) throws Exception {
        Socket s = new Socket();
        control = s;
        s.connect(new InetSocketAddress(HOST, CONTROL_PORT),
                (int) Math.min(timeoutMs, 12000));
        s.setSoTimeout((int) Math.min(timeoutMs, 15000));
        OutputStream out = s.getOutputStream();
        out.write((TunnelCore.boreHelloFrame() + "\0")
                .getBytes(StandardCharsets.UTF_8));
        out.flush();
        InputStream in = s.getInputStream();
        String frame = readFrame(in);
        String parsed = TunnelCore.parseBoreFrame(frame);
        if (parsed == null || !parsed.startsWith("hello:")) {
            close();
            if ("challenge".equals(parsed)) {
                throw new Exception("bore 服务器要求认证，免账号通道不可用");
            }
            if (parsed != null && parsed.startsWith("error:")) {
                throw new Exception("bore 服务器报错：" + parsed.substring(6));
            }
            throw new Exception("bore 服务器返回了看不懂的内容");
        }
        int remotePort = Integer.parseInt(parsed.substring(6));
        url = "http://" + HOST + ":" + remotePort + "/";
        s.setSoTimeout(0);
        Thread reader = new Thread(() -> readControl(in), "bore-control");
        reader.setDaemon(true);
        reader.start();
    }

    private void readControl(InputStream in) {
        String reason = "bore 通道连接已断开";
        try {
            String frame;
            while (!closed && (frame = readFrame(in)) != null) {
                String parsed = TunnelCore.parseBoreFrame(frame);
                if (parsed == null || parsed.equals("heartbeat")) continue;
                if (parsed.startsWith("conn:")) {
                    String id = parsed.substring(5);
                    Thread t = new Thread(() -> accept(id), "bore-accept");
                    t.setDaemon(true);
                    t.start();
                } else if (parsed.startsWith("error:")) {
                    reason = "bore 服务器报错：" + parsed.substring(6);
                    break;
                }
            }
        } catch (Exception e) {
            if (!closed) reason = ErrorCore.plain("bore 通道连接已断开", e);
        } finally {
            boolean wasClosed = closed;
            closed = true;
            if (!wasClosed) listener.onClosed(reason);
        }
    }

    /** Accept one forwarded connection and proxy it to the local server. */
    private void accept(String id) {
        Socket remote = null;
        Socket local = null;
        try {
            remote = new Socket();
            remote.connect(new InetSocketAddress(HOST, CONTROL_PORT), 10000);
            OutputStream rout = remote.getOutputStream();
            rout.write((TunnelCore.boreAcceptFrame(id) + "\0")
                    .getBytes(StandardCharsets.UTF_8));
            rout.flush();
            local = new Socket();
            local.connect(new InetSocketAddress("127.0.0.1", localPort), 10000);
            final Socket r = remote;
            final Socket l = local;
            Thread up = new Thread(() -> pump(l, r), "bore-up");
            up.setDaemon(true);
            up.start();
            pump(r, l);
        } catch (Exception ignored) {
        } finally {
            closeQuiet(remote);
            closeQuiet(local);
        }
    }

    private static void pump(Socket from, Socket to) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                    out.flush();
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { to.shutdownOutput(); } catch (Exception ignored) { }
        }
    }

    /** Read one null-delimited frame (max 256 bytes per protocol). */
    private static String readFrame(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == 0) {
                return new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
            buf.write(b);
            if (buf.size() > 1024) throw new IOException("bore 帧太长");
        }
        return buf.size() == 0 ? null
                : new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    void close() {
        closed = true;
        Socket s = control;
        control = null;
        closeQuiet(s);
    }

    private static void closeQuiet(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Exception ignored) { }
        }
    }
}
