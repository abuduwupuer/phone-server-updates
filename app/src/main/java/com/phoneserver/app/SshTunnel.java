package com.phoneserver.app;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.KeyPair;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SocketFactory;
import com.jcraft.jsch.UserInfo;
import com.phoneserver.app.core.TunnelCore;
import com.phoneserver.app.core.ErrorCore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * One free SSH reverse tunnel (Pinggy / localhost.run / Serveo) via the
 * bundled JSch library (BSD-style license, see assets/licenses).
 *
 * Security: the server host key is pinned to the provider's published
 * RSA key (fingerprints verified against provider docs); a mismatch
 * aborts the attempt instead of asking the user. Authentication is the
 * providers' account-less mode (none / any password / throwaway key);
 * no user credential is ever sent.
 */
final class SshTunnel {

    interface Listener {
        void onLine(String line);
        void onUrl(String url);
        void onClosed(String reason);
    }

    static final class Spec {
        final String providerId;
        final String host;
        final int sshPort;
        final String user;
        /** Remote bind port requested (0 = provider assigns, Pinggy). */
        final int remotePort;
        /** Shell command sent after connect, or null for no command. */
        final String command;
        final boolean pty;
        /** Pinned RSA host key (base64), from provider documentation. */
        final String pinnedRsaKey;
        /** Per-provider auth order (wrong order can get the attempt cut). */
        final String authMethods;

        Spec(String providerId, String host, int sshPort, String user,
             int remotePort, String command, boolean pty, String pinnedRsaKey,
             String authMethods) {
            this.providerId = providerId; this.host = host;
            this.sshPort = sshPort; this.user = user;
            this.remotePort = remotePort; this.command = command;
            this.pty = pty; this.pinnedRsaKey = pinnedRsaKey;
            this.authMethods = authMethods;
        }
    }

    // Pinned host keys (RSA). Fingerprints:
    //  free.pinggy.io  SHA256:nFd5rfJMGuZXvfeRzJ/BtT3TfksAxTWMajcrHRcI7AM
    //  localhost.run   SHA256:FV8IMJ4IYjYUTnd6on7PqbRjaZf4c1EhhEBgeUdE94I (official docs)
    //  serveo.net      SHA256:07jcXlJ4SkBnyTmaVnmTpXuBiRx2+Q2adxbttO9gt0M (official docs)
    static Spec pinggy() {
        return new Spec("pinggy", "free.pinggy.io", 443, "auth", 0,
                "x:xff", true,
                "AAAAB3NzaC1yc2EAAAADAQABAAACAQDF0YJigZJU62vn4rsKGRjIRTtMe/suc3d4YDe0iIvFzLMuaN78oxhWn9Uqefe1gN++dYVssspsgsvTXTTBcxxo3WoFeNr1z/+osJ45+Yxoa0pbaJdAwbr8CqjDa96r9/AhAXHoKncAByEOSiXfdWCXf84YC+Hu48/gZOqSZ3VqPz+nNGFByJcqYJ+jSELSqCNWVLWFxx7vH270Kymw2XkdOW47zzDNO7X4uByxHfaZMgI6phoaNglGizM0VNMQPL5GbspVGejFQE85QJbX3oF8vuCYnM+OMkwopHG+muh6Tro8+fm6G/fcmu34YJNbU3oaTdW1YPqvcKFX1AuIY9CA5lLZR9A1rOJ+fd4JEYaoTxwUN2ZPcrf7JEnvHmcV9hmupTSllJzLk4smDpl5PSknDm68/h/z/ZmaDlunGsHnn397fwCwS7sO9Q1yIuZ+Bri0td7+N2EK1mvM/qsnrSauOymcmqYVy6TLiejHdoVl8+lKqatkTxyFf/3MP8ylCKSoP0SJZratcU1n+0EciG+IjEzdPZ/1tuJZhBWqOUbYfUl+WgovH+J+AQKtoNzPP+fLtLNcmLEhx99N2y5l7A8IOlyy41Minq4N7V5X8Q7QHhEoocatNNn5JRYe/25P9aQelF0ItMD0PEmf8rIHWMqbwnwQ8pVVdDhE6mwhDskBIw==",
                "publickey,password,keyboard-interactive");
    }

    static Spec localhostRun() {
        return new Spec("localhostrun", "localhost.run", 22, "nokey", 80,
                null, false,
                "AAAAB3NzaC1yc2EAAAADAQABAAABAQC3lJnhW1oCXuAYV9IBdcJA+Vx7AHL5S/ZQvV2fhceOAPgO2kNQZla6xvUwoE4iw8lYu3zoE1KtieCU9yInWOVI6W/wFaT/ETH1tn55T2FVsK/zaxPiHZVJGLPPdEEid0vS2p1JDfc9onZ0pNSHLl1QusIOeMUyZ2bUMMLLgw46KOT9S3s/LmxgoJ3PocVUn5rVXz/Dng7Y8jYNe4IFrZOAUsi7hNBa+OYja6ceefpDvNDEJ1BdhbYfGolBdNA7f+FNl0kfaWru4Cblr843wBe2ckO/sNqgeAMXO/qH+SSgQxUXF2AgAw+TGp3yCIyYoOPvOgvcPsQziJLmDbUuQpnH", "none,publickey");
    }

    static Spec serveo() {
        // Serveo also listens for SSH on 443; 22 is blocked on many
        // mobile networks, so prefer 443.
        return new Spec("serveo", "serveo.net", 443, "phoneserver", 80,
                null, false,
                "AAAAB3NzaC1yc2EAAAADAQABAAABAQDxYGqSKVwJpQD1F0YIhz+bd5lpl7YesKjtrn1QD1RjQcSj724lJdCwlv4J8PcLuFFtlAA8AbGQju7qWdMN9ihdHvRcWf0tSjZ+bzwYkxaCydq4JnCrbvLJPwLFaqV1NdcOzY2NVLuX5CfY8VTHrps49LnO0QpGaavqrbk+wTWDD9MHklNfJ1zSFpQAkSQnSNSYi/M2J3hX7P0G2R7dsUvNov+UgNKpc4n9+Lq5Vmcqjqo2KhFyHP0NseDLpgjaqGJq2Kvit3QowhqZkK4K77AA65CxZjdDfpjwZSuX075F9vNi0IFpFkGJW9KlrXzI4lIzSAjPZBURhUb8nZSiPuzj", "publickey,none,password");
    }

    private final Spec spec;
    private final int localPort;
    private final Listener listener;
    private volatile Session session;
    private volatile boolean closed = false;
    private volatile String url = null;
    private volatile String failure = null;
    private volatile String stage = "准备";
    private final Object waitLock = new Object();
    private Thread reader;

    SshTunnel(Spec spec, int localPort, Listener listener) {
        this.spec = spec;
        this.localPort = localPort;
        this.listener = listener;
    }

    String url() { return url; }
    boolean isClosed() { return closed; }

    /**
     * Connect and request remote forwarding. Blocks until the public URL
     * appears, the attempt times out, or it fails (exception with a raw
     * message the caller turns into Chinese). On success the reader
     * thread keeps running and reports closure via the listener.
     */
    void connect(long timeoutMs) throws Exception {
        JSch jsch = new JSch();
        // Throwaway in-memory identity: Serveo/localhost.run accept any
        // key for anonymous tunnels; nothing user-owned is sent.
        try {
            KeyPair kp = KeyPair.genKeyPair(jsch, KeyPair.RSA, 2048);
            ByteArrayOutputStream priv = new ByteArrayOutputStream();
            kp.writePrivateKey(priv);
            jsch.addIdentity("phoneserver", priv.toByteArray(), null, null);
            kp.dispose();
        } catch (Exception ignored) { }
        jsch.setHostKeyRepository(new PinnedHostKeys(spec));
        Session s = jsch.getSession(spec.user, spec.host, spec.sshPort);
        session = s;
        Properties cfg = new Properties();
        cfg.put("StrictHostKeyChecking", "yes");
        cfg.put("server_host_key", "rsa-sha2-512,rsa-sha2-256,ssh-rsa");
        cfg.put("PreferredAuthentications", spec.authMethods);
        cfg.put("ConnectTimeout", "12000");
        // v2.6.3: negotiate SSH compression when the provider supports
        // it (helps text-heavy pages on slow links; falls back to none).
        cfg.put("compression.s2c", "zlib@openssh.com,zlib,none");
        cfg.put("compression.c2s", "zlib@openssh.com,zlib,none");
        cfg.put("compression_level", "6");
        s.setConfig(cfg);
        // Pinggy "auth" keyword: any password is accepted.
        s.setPassword("0000");
        s.setUserInfo(new UserInfo() {
            public String getPassphrase() { return null; }
            public String getPassword() { return "0000"; }
            public boolean promptPassword(String message) { return true; }
            public boolean promptPassphrase(String message) { return false; }
            public boolean promptYesNo(String message) { return false; }
            public void showMessage(String message) { }
        });
        s.setSocketFactory(new Ipv4FirstSocketFactory());
        s.setServerAliveInterval(15000);
        s.setServerAliveCountMax(4);
        int connectTimeout = (int) Math.min(timeoutMs, 20000);
        stage = "TCP/SSH 握手与登录（" + spec.host + ":" + spec.sshPort + "）";
        s.connect(connectTimeout);
        // Remote forwarding: provider forwards public traffic back to
        // our local HTTP server. Must be set before the shell/exec
        // channel that prints the URL.
        stage = "申请远程转发";
        // Bind address MUST be empty: Serveo/localhost.run interpret the
        // bind field as a custom-subdomain request, and JSch's 3-arg
        // overload sends "localhost", i.e. it asked for the reserved
        // subdomain "localhost" and got refused. OpenSSH sends "".
        s.setPortForwardingR("", spec.remotePort, "127.0.0.1", localPort);

        stage = "打开通道等网址";
        InputStream in;
        InputStream extIn = null;
        if (spec.command != null) {
            ChannelExec exec = (ChannelExec) s.openChannel("exec");
            exec.setCommand(spec.command);
            if (spec.pty) exec.setPty(true);
            exec.setInputStream(null);
            in = exec.getInputStream();
            try { extIn = exec.getExtInputStream(); } catch (Exception ignored) { }
            exec.connect(10000);
        } else {
            ChannelShell shell = (ChannelShell) s.openChannel("shell");
            if (spec.pty) shell.setPty(true);
            shell.setInputStream(null);
            in = shell.getInputStream();
            try { extIn = shell.getExtInputStream(); } catch (Exception ignored) { }
            shell.connect(10000);
        }
        if (extIn != null) startExtReader(extIn);

        // Reader thread owns the (blocking) channel stream from the
        // start; connect() just waits on it with a real deadline.
        // The old inline read + Session.setTimeout(1000) never timed
        // out (JSch channel input is a pipe, socket timeout cannot
        // interrupt it) and the 1s socket timeout also made JSch
        // fire keepalives every second and kill idle sessions.
        startReader(in, new StringBuilder());
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (waitLock) {
            while (url == null && failure == null && !closed) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                try { waitLock.wait(remain); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (url != null) return;
        String f = failure;
        close();
        throw new Exception("[" + stage + "] "
                + (f != null ? f
                        : closed ? "cancelled"
                        : "timeout waiting for tunnel URL"));
    }

    /** Emit complete lines to the listener; return URL if one appears. */
    private String scanLines(StringBuilder pending) {
        String found = null;
        int idx;
        while ((idx = indexOfLineEnd(pending)) >= 0) {
            String line = pending.substring(0, idx)
                    .replaceAll("\u001B\\[[0-9;?]*[A-Za-z]", "").trim();
            pending.delete(0, idx + 1);
            if (!line.isEmpty()) {
                listener.onLine(line);
                String u = TunnelCore.parseProviderUrl(spec.providerId, line);
                if (u != null) found = u;
            }
        }
        // URL may arrive without a trailing newline yet.
        if (found == null) {
            found = TunnelCore.parseProviderUrl(
                    spec.providerId, pending.toString());
        }
        return found;
    }

    private static int indexOfLineEnd(StringBuilder sb) {
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == '\n' || c == '\r') return i;
        }
        return -1;
    }

    private void startReader(InputStream in, StringBuilder pending) {
        reader = new Thread(() -> {
            byte[] buf = new byte[4096];
            String reason = "通道连接已断开";
            try {
                while (!closed) {
                    int n;
                    try {
                        n = in.read(buf);
                    } catch (Exception e) {
                        Session s = session;
                        if (s == null || !s.isConnected()) {
                            reason = ErrorCore.plain("通道连接已断开", e);
                            break;
                        }
                        continue;
                    }
                    if (n < 0) break;
                    if (n == 0) continue;
                    pending.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                    String u = scanLines(pending);
                    if (u != null && !u.equals(url)) {
                        boolean first = url == null;
                        url = u;
                        synchronized (waitLock) { waitLock.notifyAll(); }
                        if (!first) listener.onUrl(u);
                    }
                    if (pending.length() > 65536) {
                        pending.delete(0, pending.length() - 8192);
                    }
                }
            } finally {
                boolean wasClosed = closed;
                boolean hadUrl = url != null;
                if (!hadUrl && failure == null) failure = reason;
                closed = true;
                synchronized (waitLock) { waitLock.notifyAll(); }
                if (!wasClosed && hadUrl) listener.onClosed(reason);
            }
        }, "ssh-tunnel-reader-" + spec.providerId);
        reader.setDaemon(true);
        reader.start();
    }

    void close() {
        closed = true;
        synchronized (waitLock) { waitLock.notifyAll(); }
        Session s = session;
        session = null;
        if (s != null) {
            try { s.disconnect(); } catch (Exception ignored) { }
        }
    }

    /** Drain stderr too: some providers print the URL/error there. */
    private void startExtReader(InputStream extIn) {
        Thread t = new Thread(() -> {
            StringBuilder pending = new StringBuilder();
            byte[] buf = new byte[4096];
            try {
                int n;
                while (!closed && (n = extIn.read(buf)) >= 0) {
                    if (n == 0) continue;
                    pending.append(new String(buf, 0, n,
                            StandardCharsets.UTF_8));
                    String u = scanLines(pending);
                    if (u != null && url == null) {
                        url = u;
                        synchronized (waitLock) { waitLock.notifyAll(); }
                    }
                    if (pending.length() > 65536) {
                        pending.delete(0, pending.length() - 8192);
                    }
                }
            } catch (Exception ignored) { }
        }, "ssh-tunnel-ext-" + spec.providerId);
        t.setDaemon(true);
        t.start();
    }

    /**
     * Resolve all addresses and try IPv4 first with a short per-address
     * timeout. JSch's default takes a single (often IPv6/VPN fake-IP)
     * address and hangs on it; mobile networks frequently have broken
     * IPv6 routes while IPv4 works.
     */
    static final class Ipv4FirstSocketFactory implements SocketFactory {
        public Socket createSocket(String host, int port) throws IOException {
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
                Socket sock = new Socket();
                try {
                    sock.setTcpNoDelay(true);
                    sock.setSendBufferSize(262144);
                    sock.setReceiveBufferSize(262144);
                    sock.connect(new InetSocketAddress(a, port), 8000);
                    return sock;
                } catch (IOException e) {
                    last = e;
                    try { sock.close(); } catch (Exception ignored) { }
                }
            }
            throw last != null ? last
                    : new UnknownHostException(host);
        }
        public InputStream getInputStream(Socket socket) throws IOException {
            return socket.getInputStream();
        }
        public OutputStream getOutputStream(Socket socket) throws IOException {
            return socket.getOutputStream();
        }
    }

    /** Host-key repository that only trusts the pinned provider key. */
    private static final class PinnedHostKeys implements HostKeyRepository {
        private final Spec spec;
        PinnedHostKeys(Spec spec) { this.spec = spec; }

        public int check(String host, byte[] key) {
            try {
                String presented = java.util.Base64.getEncoder()
                        .encodeToString(key);
                return presented.equals(spec.pinnedRsaKey)
                        ? HostKeyRepository.OK
                        : HostKeyRepository.CHANGED;
            } catch (Exception e) {
                return HostKeyRepository.CHANGED;
            }
        }

        public void add(HostKey hostkey, UserInfo ui) { }
        public void remove(String host, String type) { }
        public void remove(String host, String type, byte[] key) { }
        public String getKnownHostsRepositoryID() { return "pinned-" + spec.providerId; }
        public HostKey[] getHostKey() { return new HostKey[0]; }
        public HostKey[] getHostKey(String host, String type) {
            return new HostKey[0];
        }
    }
}
