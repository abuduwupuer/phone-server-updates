package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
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
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal FTP server core (pure Java, desktop-testable, no Android deps).
 *
 * Security posture:
 *  - OFF by default: nothing listens until the app layer constructs this
 *    and calls {@link #start()}. The app must ask the user for a username
 *    and password first; anonymous login is never accepted.
 *  - Every path is resolved inside the configured root directory using
 *    canonical paths, so ".." segments and symlinks pointing outside the
 *    root are rejected instead of escaping.
 *  - Passwords are compared in constant time and never written to the log.
 *  - Connection count, command-line length, login attempts and idle time
 *    are all bounded so a stray client cannot pin the phone forever.
 *
 * Compatibility: the command set FileZilla / WinSCP / common phone FTP
 * clients actually use — USER/PASS, PWD/CWD/CDUP, LIST/NLST/MLSD/MLST,
 * RETR/STOR/APPE with REST resume, DELE/MKD/RMD, RNFR/RNTO, SIZE/MDTM,
 * TYPE, PASV/EPSV (and PORT restricted to the control peer), FEAT/OPTS
 * (UTF-8), SYST/NOOP/QUIT.
 */
public final class FtpServerCore {

    public interface Logger {
        void log(String line);
    }

    public static final class Config {
        /** Directory exposed over FTP. Must exist. */
        public File rootDir;
        public String username = "";
        public String password = "";
        /** 0 = ephemeral (tests). The app should pass >= 1024, e.g. 2121. */
        public int port = 2121;
        /** null = all interfaces. The app may pin the LAN address. */
        public String bindAddress = null;
        public boolean readOnly = false;
        public int maxConnections = 8;
        public int idleTimeoutMs = 120_000;
        public int dataTimeoutMs = 30_000;
        /** Optional passive port range; 0/0 = any ephemeral port. */
        public int passivePortMin = 0;
        public int passivePortMax = 0;
        public Logger logger = null;
    }

    /**
     * How data connections are made. The default uses real sockets; the
     * seam exists so the exact session/protocol code can be exercised on
     * the desktop (and in sandboxes that intercept TCP) over an in-JVM
     * transport. Returned sockets only need working streams + close().
     */
    public interface DataTransport {
        /** Start listening for one passive data connection; return the
            port to advertise in the PASV/EPSV reply. */
        int listenPassive(InetAddress local, int portMin, int portMax,
                          int timeoutMs) throws IOException;
        /** Accept the pending passive connection (after listenPassive). */
        Socket acceptPassive() throws IOException;
        /** Connect out for PORT (active) mode. */
        Socket connectActive(InetSocketAddress target, int timeoutMs)
                throws IOException;
        void closePassive();
    }

    /** Real-socket transport used on the phone. */
    public static final class SocketDataTransport implements DataTransport {
        private ServerSocket passive;
        private int timeoutMs = 30_000;

        @Override public int listenPassive(InetAddress local, int portMin,
                                           int portMax, int timeoutMs)
                throws IOException {
            closePassive();
            this.timeoutMs = timeoutMs;
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            if (portMin > 0 && portMax >= portMin) {
                IOException last = null;
                for (int port = portMin; port <= portMax; port++) {
                    try {
                        ss.bind(new InetSocketAddress(local, port));
                        passive = ss;
                        ss.setSoTimeout(Math.max(5_000, timeoutMs));
                        return port;
                    } catch (IOException e) { last = e; }
                }
                try { ss.close(); } catch (IOException ignored) { }
                throw last != null ? last
                        : new IOException("no passive port available");
            }
            ss.bind(new InetSocketAddress(local, 0));
            ss.setSoTimeout(Math.max(5_000, timeoutMs));
            passive = ss;
            return ss.getLocalPort();
        }

        @Override public Socket acceptPassive() throws IOException {
            try {
                Socket d = passive.accept();
                d.setSoTimeout(Math.max(5_000, timeoutMs));
                return d;
            } finally {
                closePassive();
            }
        }

        @Override public Socket connectActive(InetSocketAddress target,
                                              int timeoutMs) throws IOException {
            Socket d = new Socket();
            d.connect(target, Math.max(5_000, timeoutMs));
            d.setSoTimeout(Math.max(5_000, timeoutMs));
            return d;
        }

        @Override public void closePassive() {
            if (passive != null) {
                try { passive.close(); } catch (IOException ignored) { }
                passive = null;
            }
        }
    }

    private static final int MAX_COMMAND_BYTES = 4096;
    private static final int MAX_LOGIN_ATTEMPTS = 5;
    /** Across sessions: reconnecting must not reset the guess budget. */
    private final AttemptGate.Limiter loginGate = new AttemptGate.Limiter(60_000L);

    private final Config cfg;
    private final File rootCanonical;
    private final AtomicInteger active = new AtomicInteger(0);
    private volatile ServerSocket serverSocket;
    private volatile boolean running = false;
    private Thread acceptThread;

    public FtpServerCore(Config cfg) throws IOException {
        if (cfg == null || cfg.rootDir == null || !cfg.rootDir.isDirectory()) {
            throw new IOException("FTP 根目录不存在。先选一个站点目录再开启 FTP。");
        }
        if (cfg.username == null || cfg.username.trim().isEmpty()
                || cfg.password == null || cfg.password.isEmpty()) {
            throw new IOException("FTP 必须设置账号和密码，不支持匿名登录。");
        }
        if (cfg.port < 0 || cfg.port > 65535) {
            throw new IOException("FTP 端口不合法：" + cfg.port);
        }
        this.cfg = cfg;
        this.rootCanonical = cfg.rootDir.getCanonicalFile();
    }

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        InetAddress bind = cfg.bindAddress == null || cfg.bindAddress.trim().isEmpty()
                ? null : InetAddress.getByName(cfg.bindAddress.trim());
        ss.bind(new InetSocketAddress(bind, cfg.port));
        serverSocket = ss;
        running = true;
        acceptThread = new Thread(this::acceptLoop, "ftp-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        log("FTP 已开启，端口 " + getPort() + "，根目录 " + rootCanonical.getName()
                + (cfg.readOnly ? "（只读）" : ""));
    }

    public synchronized void stop() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (IOException ignored) { }
        }
        log("FTP 已关闭");
    }

    public boolean isRunning() { return running; }

    public int getPort() {
        ServerSocket ss = serverSocket;
        return ss == null ? cfg.port : ss.getLocalPort();
    }

    public int activeConnections() { return active.get(); }

    /**
     * Run one control session over the given streams until QUIT/EOF.
     * start() calls this for every accepted socket; tests call it
     * directly with an in-JVM transport. Blocks the calling thread.
     */
    public void serveControl(InputStream in, OutputStream out,
                             InetAddress localAddr, InetAddress peerAddr,
                             DataTransport transport) {
        new Session(in, out, localAddr, peerAddr,
                transport == null ? new SocketDataTransport() : transport).run();
    }

    private void log(String line) {
        Logger l = cfg.logger;
        if (l != null) {
            try { l.log("[FTP] " + line); } catch (Exception ignored) { }
        }
    }

    private void acceptLoop() {
        while (running) {
            Socket s;
            try {
                s = serverSocket.accept();
            } catch (IOException e) {
                if (running) log("接受连接失败：" + e.getMessage());
                return;
            }
            int max = Math.max(1, cfg.maxConnections);
            if (active.incrementAndGet() > max) {
                active.decrementAndGet();
                try {
                    OutputStream o = s.getOutputStream();
                    o.write("421 连接太多，请稍后再试。\r\n".getBytes(StandardCharsets.UTF_8));
                    o.flush();
                    s.close();
                } catch (IOException ignored) { }
                log("拒绝连接：已达上限 " + max);
                continue;
            }
            Thread t = new Thread(() -> {
                try {
                    s.setSoTimeout(Math.max(5_000, cfg.idleTimeoutMs));
                    s.setTcpNoDelay(true);
                    serveControl(s.getInputStream(), s.getOutputStream(),
                            s.getLocalAddress(), s.getInetAddress(),
                            new SocketDataTransport());
                } catch (IOException ignored) {
                } finally {
                    active.decrementAndGet();
                    try { s.close(); } catch (IOException ignored) { }
                }
            }, "ftp-session");
            t.setDaemon(true);
            t.start();
        }
    }

    // ------------------------------------------------------------------
    // Path safety (also useful to the app layer / tests)
    // ------------------------------------------------------------------

    /** Normalize a virtual FTP path: "/"-rooted, "." and ".." folded,
        ".." at the root stays at the root (never escapes upward). */
    public static String normalizeVirtual(String cwd, String arg) {
        String base = cwd == null || cwd.isEmpty() ? "/" : cwd;
        String p = arg == null ? "" : arg.trim().replace('\\', '/');
        String joined;
        if (p.startsWith("/")) joined = p;
        else if (p.isEmpty()) joined = base;
        else joined = (base.endsWith("/") ? base : base + "/") + p;
        List<String> parts = new ArrayList<>();
        for (String seg : joined.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
                continue;
            }
            parts.add(seg);
        }
        return "/" + String.join("/", parts);
    }

    /** Resolve a virtual path to a real file, or null when the canonical
        path would leave the root (symlink escape included). */
    public File resolve(String virtualPath) {
        String v = normalizeVirtual("/", virtualPath);
        File f = v.equals("/") ? rootCanonical
                : new File(rootCanonical, v.substring(1));
        try {
            File canon = f.getCanonicalFile();
            String rootPath = rootCanonical.getPath();
            if (canon.getPath().equals(rootPath)
                    || canon.getPath().startsWith(rootPath + File.separator)) {
                return canon;
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // One control connection
    // ------------------------------------------------------------------

    private final class Session {
        private final InetAddress localAddr;
        private final InetAddress peerAddr;
        private final DataTransport transport;
        private InputStream in;
        private OutputStream out;
        private String cwd = "/";
        private boolean authed = false;
        private String pendingUser = null;
        private int loginAttempts = 0;
        private boolean binary = true;
        private long restOffset = 0;
        private boolean passiveOpen = false;
        private InetSocketAddress activeTarget; // PORT mode
        private String renameFrom = null;

        Session(InputStream in, OutputStream out, InetAddress localAddr,
                InetAddress peerAddr, DataTransport transport) {
            this.in = new BufferedInputStream(in);
            this.out = new BufferedOutputStream(out);
            this.localAddr = localAddr;
            this.peerAddr = peerAddr;
            this.transport = transport;
        }

        void run() {
            String peer = String.valueOf(peerAddr);
            try {
                reply(220, "PhoneServer FTP ready (UTF-8)");
                log("连接来自 " + peer);
                String line;
                while ((line = readCommandLine()) != null) {
                    if (!handle(line)) break;
                }
            } catch (IOException e) {
                log("连接结束 " + peer + "：" + e.getMessage());
            } finally {
                closePassive();
            }
        }

        /** Read one CRLF-terminated command, bounded in length. */
        private String readCommandLine() throws IOException {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            int prev = -1;
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n' && prev == '\r') {
                    byte[] raw = buf.toByteArray();
                    return new String(raw, 0, Math.max(0, raw.length - 1),
                            StandardCharsets.UTF_8);
                }
                buf.write(b);
                prev = b;
                if (buf.size() > MAX_COMMAND_BYTES) {
                    reply(500, "Command line too long");
                    return null;
                }
            }
            return null;
        }

        private void reply(int code, String text) throws IOException {
            out.write((code + " " + text + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        /** @return false to close the session. */
        private boolean handle(String line) throws IOException {
            String verb;
            String arg;
            int sp = line.indexOf(' ');
            if (sp < 0) { verb = line.trim(); arg = ""; }
            else { verb = line.substring(0, sp).trim(); arg = line.substring(sp + 1); }
            verb = verb.toUpperCase(Locale.ROOT);
            // Never log the password; other args are paths/options only.
            if (!verb.equals("PASS")) {
                log(verb + (arg.isEmpty() ? "" : " " + arg));
            } else {
                log("PASS ******");
            }

            switch (verb) {
                case "USER":
                    pendingUser = arg.trim();
                    authed = false;
                    reply(331, "Password required");
                    return true;
                case "PASS":
                    return doPass(arg);
                case "QUIT":
                    reply(221, "Bye");
                    return false;
                case "NOOP":
                    reply(200, "OK");
                    return true;
                case "SYST":
                    reply(215, "UNIX Type: L8");
                    return true;
                case "FEAT":
                    out.write(("211-Features:\r\n"
                            + " UTF8\r\n"
                            + " MLST type*;size*;modify*;\r\n"
                            + " REST STREAM\r\n"
                            + " SIZE\r\n"
                            + " MDTM\r\n"
                            + "211 End\r\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return true;
                case "OPTS":
                    if (arg.trim().equalsIgnoreCase("UTF8 ON")) reply(200, "UTF8 ON");
                    else reply(501, "Unknown option");
                    return true;
                case "HELP":
                    reply(214, "USER PASS PWD CWD CDUP LIST NLST MLSD MLST RETR STOR "
                            + "APPE DELE MKD RMD RNFR RNTO SIZE MDTM TYPE PASV EPSV "
                            + "PORT REST FEAT OPTS SYST NOOP QUIT");
                    return true;
                default:
                    break;
            }

            if (!authed) {
                reply(530, "Please login with USER and PASS");
                return true;
            }

            switch (verb) {
                case "PWD": case "XPWD":
                    reply(257, "\"" + cwd.replace("\"", "\"\"") + "\" is current directory");
                    break;
                case "CWD": case "XCWD": {
                    String v = normalizeVirtual(cwd, arg);
                    File f = resolve(v);
                    if (f != null && f.isDirectory()) {
                        cwd = v;
                        reply(250, "Directory changed to " + cwd);
                    } else {
                        reply(550, "Failed to change directory");
                    }
                    break;
                }
                case "CDUP": case "XCUP":
                    cwd = normalizeVirtual(cwd, "..");
                    reply(250, "Directory changed to " + cwd);
                    break;
                case "TYPE":
                    if (arg.trim().equalsIgnoreCase("I")) {
                        binary = true;
                        reply(200, "Type set to I");
                    } else if (arg.trim().toUpperCase(Locale.ROOT).startsWith("A")) {
                        binary = false;
                        reply(200, "Type set to A");
                    } else {
                        reply(504, "Unknown TYPE");
                    }
                    break;
                case "PASV": doPasv(false); break;
                case "EPSV": doPasv(true); break;
                case "PORT": doPort(arg); break;
                case "REST": {
                    try {
                        long off = Long.parseLong(arg.trim());
                        if (off < 0) throw new NumberFormatException();
                        restOffset = off;
                        reply(350, "Restart position accepted (" + off + ")");
                    } catch (NumberFormatException e) {
                        reply(501, "Bad REST offset");
                    }
                    break;
                }
                case "LIST": doList(arg, false, false); break;
                case "NLST": doList(arg, true, false); break;
                case "MLSD": doList(arg, false, true); break;
                case "MLST": doMlst(arg); break;
                case "RETR": doRetr(arg); break;
                case "STOR": doStor(arg, false); break;
                case "APPE": doStor(arg, true); break;
                case "DELE": doDelete(arg, false); break;
                case "RMD": case "XRMD": doDelete(arg, true); break;
                case "MKD": case "XMKD": doMkdir(arg); break;
                case "RNFR": {
                    String v = normalizeVirtual(cwd, arg);
                    File f = resolve(v);
                    if (f != null && f.exists() && !v.equals("/")) {
                        renameFrom = v;
                        reply(350, "Ready for RNTO");
                    } else {
                        renameFrom = null;
                        reply(550, "RNFR failed");
                    }
                    break;
                }
                case "RNTO": doRenameTo(arg); break;
                case "SIZE": {
                    File f = resolve(normalizeVirtual(cwd, arg));
                    if (f != null && f.isFile()) reply(213, String.valueOf(f.length()));
                    else reply(550, "SIZE failed");
                    break;
                }
                case "MDTM": {
                    File f = resolve(normalizeVirtual(cwd, arg));
                    if (f != null && f.exists()) {
                        reply(213, mdtm(f.lastModified()));
                    } else {
                        reply(550, "MDTM failed");
                    }
                    break;
                }
                case "ABOR":
                    reply(226, "Abort successful");
                    break;
                default:
                    reply(502, "Command not implemented");
                    break;
            }
            return true;
        }

        private boolean doPass(String arg) throws IOException {
            String peer = peerAddr == null ? "?" : peerAddr.getHostAddress();
            if (loginGate.blocked(peer, 20, System.currentTimeMillis())) {
                reply(421, "Too many failed logins, wait a minute");
                return false;
            }
            boolean userOk = pendingUser != null
                    && MessageDigest.isEqual(
                            pendingUser.getBytes(StandardCharsets.UTF_8),
                            cfg.username.getBytes(StandardCharsets.UTF_8));
            boolean passOk = MessageDigest.isEqual(
                    arg.getBytes(StandardCharsets.UTF_8),
                    cfg.password.getBytes(StandardCharsets.UTF_8));
            if (userOk && passOk) {
                authed = true;
                loginAttempts = 0;
                reply(230, "Login successful");
                log("用户 " + pendingUser + " 登录成功");
                return true;
            }
            authed = false;
            loginAttempts++;
            loginGate.fail(peer, System.currentTimeMillis());
            log("登录失败（第 " + loginAttempts + " 次）");
            if (loginAttempts >= MAX_LOGIN_ATTEMPTS) {
                reply(421, "Too many failed logins");
                return false;
            }
            reply(530, "Login incorrect");
            return true;
        }

        private void closePassive() {
            passiveOpen = false;
            transport.closePassive();
        }

        private void doPasv(boolean epsv) throws IOException {
            closePassive();
            activeTarget = null;
            int chosen;
            try {
                chosen = transport.listenPassive(localAddr,
                        cfg.passivePortMin, cfg.passivePortMax,
                        Math.max(5_000, cfg.dataTimeoutMs));
            } catch (IOException e) {
                reply(425, "Cannot open passive port: " + e.getMessage());
                return;
            }
            passiveOpen = true;
            if (epsv) {
                reply(229, "Entering Extended Passive Mode (|||" + chosen + "|)");
            } else {
                String ip = localAddr == null ? "127.0.0.1"
                        : localAddr.getHostAddress();
                String[] oct = ip.split("\\.");
                if (oct.length != 4) { // IPv6 control: steer client to EPSV
                    reply(425, "Use EPSV");
                    closePassive();
                    return;
                }
                reply(227, "Entering Passive Mode (" + oct[0] + "," + oct[1] + ","
                        + oct[2] + "," + oct[3] + "," + (chosen / 256) + ","
                        + (chosen % 256) + ")");
            }
        }

        private void doPort(String arg) throws IOException {
            String[] p = arg.trim().split(",");
            if (p.length != 6) { reply(501, "Bad PORT"); return; }
            try {
                int[] n = new int[6];
                for (int i = 0; i < 6; i++) {
                    n[i] = Integer.parseInt(p[i].trim());
                    if (n[i] < 0 || n[i] > 255) throw new NumberFormatException();
                }
                String ip = n[0] + "." + n[1] + "." + n[2] + "." + n[3];
                // Anti-bounce: active data may only go back to the peer
                // that owns this control connection.
                String peerIp = peerAddr == null ? ""
                        : peerAddr.getHostAddress();
                if (!ip.equals(peerIp)) {
                    reply(504, "PORT address must match control connection");
                    return;
                }
                closePassive();
                activeTarget = new InetSocketAddress(ip, n[4] * 256 + n[5]);
                reply(200, "PORT command successful");
            } catch (NumberFormatException e) {
                reply(501, "Bad PORT");
            }
        }

        /** Open the negotiated data socket (passive accept or active connect). */
        private Socket openData() throws IOException {
            if (passiveOpen) {
                passiveOpen = false;
                return transport.acceptPassive();
            }
            if (activeTarget != null) {
                InetSocketAddress target = activeTarget;
                activeTarget = null;
                return transport.connectActive(target,
                        Math.max(5_000, cfg.dataTimeoutMs));
            }
            return null;
        }

        private void doList(String arg, boolean namesOnly, boolean mlsd)
                throws IOException {
            // FileZilla may send "LIST -a /path" or "LIST -al"; drop flags.
            String path = arg.trim();
            while (path.startsWith("-")) {
                int sp = path.indexOf(' ');
                if (sp < 0) { path = ""; break; }
                path = path.substring(sp + 1).trim();
            }
            String v = normalizeVirtual(cwd, path);
            File f = resolve(v);
            if (f == null || !f.exists()) {
                reply(550, "No such file or directory");
                return;
            }
            List<File> entries = new ArrayList<>();
            if (f.isDirectory()) {
                File[] kids = f.listFiles();
                if (kids != null) entries.addAll(Arrays.asList(kids));
                Collections.sort(entries, new Comparator<File>() {
                    @Override public int compare(File a, File b) {
                        if (a.isDirectory() != b.isDirectory()) {
                            return a.isDirectory() ? -1 : 1;
                        }
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
            } else {
                entries.add(f);
            }
            if (!passiveOpen && activeTarget == null) {
                reply(425, "Use PASV first");
                return;
            }
            Socket data = null;
            try {
                reply(150, "Opening data connection for listing");
                data = openData();
                if (data == null) { reply(425, "Use PASV first"); return; }
                OutputStream dout = new BufferedOutputStream(data.getOutputStream());
                StringBuilder sb = new StringBuilder();
                for (File e : entries) {
                    if (namesOnly) sb.append(e.getName()).append("\r\n");
                    else if (mlsd) sb.append(mlsdLine(e)).append("\r\n");
                    else sb.append(listLine(e)).append("\r\n");
                }
                dout.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                dout.flush();
                data.close();
                data = null;
                reply(226, "Directory listing OK");
            } catch (IOException e) {
                reply(425, "Data connection failed: " + e.getMessage());
            } finally {
                if (data != null) try { data.close(); } catch (IOException ignored) { }
            }
        }

        private void doMlst(String arg) throws IOException {
            String v = normalizeVirtual(cwd, arg.trim());
            File f = resolve(v);
            if (f == null || !f.exists()) {
                reply(550, "No such file or directory");
                return;
            }
            out.write(("250-Listing " + v + "\r\n " + mlsdLine(f)
                    + "\r\n250 End\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        private String mlsdLine(File f) {
            String type = f.isDirectory() ? "dir" : "file";
            StringBuilder sb = new StringBuilder();
            sb.append("type=").append(type).append(';');
            if (f.isFile()) sb.append("size=").append(f.length()).append(';');
            sb.append("modify=").append(mdtm(f.lastModified())).append(';');
            sb.append(' ').append(f.getName());
            return sb.toString();
        }

        private String listLine(File f) {
            boolean dir = f.isDirectory();
            SimpleDateFormat fmt = new SimpleDateFormat("MMM dd HH:mm", Locale.US);
            long age = System.currentTimeMillis() - f.lastModified();
            if (age > 180L * 24 * 3600 * 1000 || age < -3600_000L) {
                fmt = new SimpleDateFormat("MMM dd  yyyy", Locale.US);
            }
            return (dir ? "drwxr-xr-x" : "-rw-r--r--")
                    + " 1 owner group "
                    + (dir ? 4096 : f.length()) + " "
                    + fmt.format(new Date(f.lastModified())) + " " + f.getName();
        }

        private String mdtm(long ms) {
            SimpleDateFormat fmt =
                    new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            return fmt.format(new Date(ms));
        }

        private void doRetr(String arg) throws IOException {
            String v = normalizeVirtual(cwd, arg);
            File f = resolve(v);
            long offset = restOffset;
            restOffset = 0;
            if (f == null || !f.isFile()) {
                reply(550, "Failed to open file");
                return;
            }
            if (offset > f.length()) {
                reply(550, "REST offset beyond end of file");
                return;
            }
            if (!passiveOpen && activeTarget == null) {
                reply(425, "Use PASV first");
                return;
            }
            Socket data = null;
            try {
                reply(150, "Opening data connection for " + f.getName()
                        + " (" + (f.length() - offset) + " bytes)");
                data = openData();
                if (data == null) { reply(425, "Use PASV first"); return; }
                OutputStream dout = new BufferedOutputStream(data.getOutputStream());
                try (InputStream fin = new BufferedInputStream(new FileInputStream(f))) {
                    skipFully(fin, offset);
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    int prev = -1;
                    while ((n = fin.read(buf)) > 0) {
                        if (binary) {
                            dout.write(buf, 0, n);
                        } else {
                            for (int i = 0; i < n; i++) {
                                if (buf[i] == '\n' && prev != '\r') dout.write('\r');
                                dout.write(buf[i]);
                                prev = buf[i];
                            }
                        }
                    }
                }
                dout.flush();
                data.close();
                data = null;
                reply(226, "Transfer complete");
                log("下载 " + v + (offset > 0 ? "（续传自 " + offset + "）" : ""));
            } catch (IOException e) {
                reply(426, "Transfer aborted: " + e.getMessage());
            } finally {
                if (data != null) try { data.close(); } catch (IOException ignored) { }
            }
        }

        private void doStor(String arg, boolean append) throws IOException {
            String v = normalizeVirtual(cwd, arg);
            long offset = append ? -1 : restOffset;
            restOffset = 0;
            if (cfg.readOnly) {
                reply(550, "Server is read-only");
                return;
            }
            if (v.equals("/")) {
                reply(550, "Cannot store to root");
                return;
            }
            File f = resolve(v);
            if (f == null || f.isDirectory()) {
                reply(550, "Failed to open file for writing");
                return;
            }
            File parent = f.getParentFile();
            if (parent == null || !parent.isDirectory()) {
                reply(550, "Parent directory does not exist");
                return;
            }
            if (offset > 0 && (!f.isFile() || offset > f.length())) {
                reply(550, "REST offset beyond end of file");
                return;
            }
            if (!passiveOpen && activeTarget == null) {
                reply(425, "Use PASV first");
                return;
            }
            Socket data = null;
            long written = 0;
            try {
                reply(150, "Ok to send data");
                data = openData();
                if (data == null) { reply(425, "Use PASV first"); return; }
                InputStream din = new BufferedInputStream(data.getInputStream());
                if (offset > 0 || append) {
                    try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
                        raf.seek(append ? raf.length() : offset);
                        byte[] buf = new byte[32 * 1024];
                        int n;
                        while ((n = din.read(buf)) > 0) {
                            if (binary) {
                                raf.write(buf, 0, n);
                                written += n;
                            } else {
                                for (int i = 0; i < n; i++) {
                                    if (buf[i] != '\r') { raf.write(buf[i]); written++; }
                                }
                            }
                        }
                        raf.setLength(raf.getFilePointer());
                    }
                } else {
                    try (OutputStream fout =
                                 new BufferedOutputStream(new FileOutputStream(f))) {
                        byte[] buf = new byte[32 * 1024];
                        int n;
                        while ((n = din.read(buf)) > 0) {
                            if (binary) {
                                fout.write(buf, 0, n);
                                written += n;
                            } else {
                                for (int i = 0; i < n; i++) {
                                    if (buf[i] != '\r') { fout.write(buf[i]); written++; }
                                }
                            }
                        }
                    }
                }
                data.close();
                data = null;
                reply(226, "Transfer complete");
                log("上传 " + v + "（" + written + " 字节"
                        + (offset > 0 ? "，续传自 " + offset : "") + "）");
            } catch (IOException e) {
                reply(426, "Transfer aborted: " + e.getMessage());
            } finally {
                if (data != null) try { data.close(); } catch (IOException ignored) { }
            }
        }

        private void doDelete(String arg, boolean dirOnly) throws IOException {
            String v = normalizeVirtual(cwd, arg);
            if (cfg.readOnly) { reply(550, "Server is read-only"); return; }
            if (v.equals("/")) { reply(550, "Cannot delete root"); return; }
            File f = resolve(v);
            if (f == null || !f.exists()) {
                reply(550, "Delete failed");
                return;
            }
            if (dirOnly && !f.isDirectory()) { reply(550, "Not a directory"); return; }
            if (!dirOnly && f.isDirectory()) { reply(550, "Use RMD for directories"); return; }
            // File.delete() on a non-empty dir fails, which is what we want:
            // FTP clients delete recursively file-by-file themselves.
            if (f.delete()) {
                reply(250, dirOnly ? "Directory removed" : "File deleted");
                log("删除 " + v);
            } else {
                reply(550, dirOnly ? "Remove directory failed (not empty?)"
                        : "Delete failed");
            }
        }

        private void doMkdir(String arg) throws IOException {
            String v = normalizeVirtual(cwd, arg);
            if (cfg.readOnly) { reply(550, "Server is read-only"); return; }
            File f = resolve(v);
            if (f != null && !f.exists() && f.mkdir()) {
                reply(257, "\"" + v + "\" created");
                log("新建目录 " + v);
            } else {
                reply(550, "Create directory failed");
            }
        }

        private void doRenameTo(String arg) throws IOException {
            if (cfg.readOnly) { reply(550, "Server is read-only"); return; }
            if (renameFrom == null) { reply(503, "RNFR required first"); return; }
            String from = renameFrom;
            renameFrom = null;
            String to = normalizeVirtual(cwd, arg);
            if (to.equals("/") || to.equals(from)) {
                reply(550, "Rename failed");
                return;
            }
            File src = resolve(from);
            File dst = resolve(to);
            if (src == null || dst == null || !src.exists() || dst.exists()
                    || dst.getParentFile() == null
                    || !dst.getParentFile().isDirectory()) {
                reply(550, "Rename failed");
                return;
            }
            if (src.renameTo(dst)) {
                reply(250, "Rename successful");
                log("重命名 " + from + " -> " + to);
            } else {
                reply(550, "Rename failed");
            }
        }

        private void skipFully(InputStream in, long bytes) throws IOException {
            long left = bytes;
            while (left > 0) {
                long skipped = in.skip(left);
                if (skipped <= 0) {
                    if (in.read() == -1) break;
                    skipped = 1;
                }
                left -= skipped;
            }
        }
    }
}
