package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

/**
 * Pure-Java HTTP/1.1 static file server core. No Android dependencies so the
 * exact same code can be unit-tested on a desktop JVM.
 *
 * Security posture:
 *  - Path traversal is rejected after canonicalisation.
 *  - Dotfiles/dot-directories (.env, .git, ...) are never served.
 *  - Server-side source and config files (.php, .sql, .ini, ...) are never
 *    served as downloads; .php returns an explanatory 501 page instead of
 *    leaking source code.
 *  - Directory listing is off by default.
 *  - Optional HTTP Basic auth password.
 */
public final class HttpServerCore {

    public interface Logger {
        void log(String line);
    }

    /** v2.10.7: notified for every parsed request (builtin engine,
     *  Java reverse proxy and extra-site listeners all pass here)
     *  so visit counting has one rule everywhere.
     *  v3.7.0: onComplete fires after the response with the
     *  final status and visitor source, so counting can require
     *  a page that actually opened (2xx/3xx) and split external
     *  visitors from the owner's own local preview. */
    public interface RequestObserver {
        void onRequest(String method, String path, String userAgent);

        default void onComplete(String method, String path,
                                String userAgent, int status,
                                VisitorCore.Source source) {
            onRequest(method, path, userAgent);
        }
    }

    public static final class Config {
        public File rootDir;
        public int port = 8080;
        /** true = bind 127.0.0.1 only; false = bind all interfaces (LAN). */
        public boolean localhostOnly = false;
        /** Empty/null = no password. */
        public String password = "";
        public boolean directoryListing = false;
        public String siteName = "手机服务器";
        public String siteTypeNote = "";
        /** Custom index file name (relative), empty = auto-detect. */
        public String indexFile = "";
        /** SPA mode: unknown GET paths fall back to the index page. */
        public boolean spaMode = false;
        /** Custom 404 page file name relative to root. */
        public String custom404 = "404.html";
        /** Send CORS headers and answer OPTIONS preflight. */
        public boolean cors = false;
        /** Bundled php-cgi binary (libphp.so); null = PHP unavailable. */
        public File phpBinary = null;
        public File phpIni = null;
        public File phpDataDir = null;
        /** Site env vars / DB config injected into the PHP process. */
        public Map<String, String> phpEnv = null;
        /** Route unknown non-asset paths to root index.php (伪静态). */
        public boolean phpFallback = false;
        public long phpTimeoutMs = 60000;
        /** Resident FastCGI pool size; 0 = cold CGI per request. */
        public int phpPoolSize = 0;
        /** 伪静态 template: auto/none/wordpress/laravel/thinkphp/generic/uri-php */
        public String rewriteTemplate = "auto";
        public String customRewrites = "";
        /** gzip text responses when the client accepts it. */
        public boolean gzip = true;
        /** HTTP/1.1 keep-alive (connection reuse). */
        public boolean keepAlive = true;
        /** Log requests slower than this separately; 0 = off. */
        public long slowLogMs = 2000;
        /** Max PHP request body (MB), synced from upload settings. */
        public int phpMaxBodyMb = 64;
        /** Secret token proving the request came through this server
            (see PhpCgiCore.Options.poolToken). */
        public String phpToken;
        /** v2.3 Java site: reverse-proxy every request (after auth)
            to the loopback Java backend instead of serving files. */
        public boolean javaProxy = false;
        /** Supplies the backend port, 0 = not ready yet. */
        public java.util.function.IntSupplier javaBackendPort;
        /** Supplies a plain-language status while not ready/failed. */
        public java.util.function.Supplier<String> javaStatusText;
        /** Test hook: backend connector override (null = real socket). */
        public JavaProjectCore.BackendConnector javaProxyConnector;
        /** v2.4: pure-backend landing page HTML for browser GET /,
            null/empty = proxy everything (backend serves its own pages). */
        public java.util.function.Supplier<String> javaLandingHtml;
        /** Visit counting hook; null = do not count. */
        public RequestObserver visitObserver;
        /** v3.7.0 per-install secret shared with the user's
            Cloudflare Worker; verifies the real-visitor marker
            (see VisitorCore). Empty = no Worker marker trusted. */
        public String visitorSecret = "";
        /** v6.5.0 MPay optional payment service: loopback port of
            the MPay extra site; /__mpay/ requests on this (main)
            server reverse-proxy to it so the cashier shares the
            shop's public address / fixed domain. 0 = off. */
        public volatile int mpayProxyPort = 0;
        /** v6.8.3: MPay project root when this listener serves MPay
            itself. While runtime/install.lock is missing, GET /,
            /index.php and /admin are answered by the APP with a 303
            to /install instead of letting PHP decide: on the real
            device the home controller answered an empty 500 (stale
            .env DB name + unwritable runtime template compile), so
            the installer was never reached. Checked per request, so
            finishing the installer restores the home page with no
            restart. */
        public File installGateRoot;
        /** v6.8.5: per-start random token for /__veyr_diag. */
        public volatile String diagToken;
        /** v6.8.5: loopback self-probe summary (diag entry + /install). */
        public volatile String lastSelfProbe = "";
        /** Test hook: MPay backend connector override. */
        public JavaProjectCore.BackendConnector mpayProxyConnector;
        /** v6.6.1 audit fix #7: live multi-site domain bindings
            shared by the main listener and every extra-site
            listener. A request whose effective Host matches a
            binding on ANOTHER port is reverse-proxied to that
            site; unmatched hosts are served locally as before. */
        public volatile java.util.List<MultiSiteCore.SiteBinding>
                hostBindings = java.util.Collections.emptyList();
        /** Test hook: host-route backend connector override. */
        public JavaProjectCore.BackendConnector hostRouteConnector;
    }

    private final Config config;
    private final Logger logger;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong requestCount = new AtomicLong(0);
    private final AtomicLong bytesServed = new AtomicLong(0);
    private volatile long startedAtMs = 0;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private Thread acceptThread;
    private volatile Semaphore phpSlots = new Semaphore(4);
    private volatile PhpFastCgi.Pool phpPool;
    private volatile RewriteCore.Rules rewriteRules;
    /** Per-connection keep-alive decision for the current request. */
    private final ThreadLocal<Boolean> keepAliveTl =
            ThreadLocal.withInitial(() -> Boolean.FALSE);
    /** Sockets currently being served; stop() closes them all so a
        stopped/restarted server never keeps serving with old config. */
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    /** Global cap on request bodies held in memory (MB units). */
    private final Semaphore bodyBudgetMb = new Semaphore(128);
    /** Failed Basic-auth attempts per visitor bucket. */
    private final AttemptGate.Limiter authGate = new AttemptGate.Limiter(60_000L);
    /** v3.7.0 callback attempts per visitor bucket. */
    private final AttemptGate.Limiter callbackGate =
            new AttemptGate.Limiter(60_000L);

    /** v6.5.3: MPay starts/stops on its own tab, so the main
        server takes the proxy target live instead of restarting
        the shop to pick it up. 0 = MPay stopped. */
    public void setMpayProxyPort(int port) {
        config.mpayProxyPort = Math.max(0, port);
    }

    public int mpayProxyPort() { return config.mpayProxyPort; }

    /** v6.6.1: domain bindings change when sites are saved /
        started / stopped; push the new table live instead of
        restarting every listener. */
    public void setHostBindings(
            java.util.List<MultiSiteCore.SiteBinding> bindings) {
        config.hostBindings = bindings == null
                ? java.util.Collections.emptyList() : bindings;
    }

    public java.util.List<MultiSiteCore.SiteBinding> hostBindings() {
        return config.hostBindings;
    }

    public HttpServerCore(Config config, Logger logger) {
        this.config = config;
        this.logger = logger != null ? logger : line -> { };
    }

    public synchronized void start() throws IOException {
        if (running.get()) return;
        if (config.rootDir == null || !config.rootDir.isDirectory()) {
            throw new IOException("站点目录不存在：" + config.rootDir);
        }
        InetAddress bind = config.localhostOnly
                ? InetAddress.getByName("127.0.0.1")
                : InetAddress.getByName("0.0.0.0");
        serverSocket = new ServerSocket(config.port, 256, bind);
        // Bounded queue: a flood of connections must be refused, not
        // queued forever eating file descriptors (slowloris DoS).
        pool = new ThreadPoolExecutor(32, 32, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(128), r -> {
                    Thread t = new Thread(r, "http-worker");
                    t.setDaemon(true);
                    return t;
                });
        if (config.phpPoolSize > 0) {
            phpSlots = new Semaphore(Math.max(4, config.phpPoolSize));
        }
        // v6.4.1: ThinkPHP/Laravel packages (e.g. Mpay) keep the real
        // entry at public/index.php and have no index at the project
        // root. Serving the project root made "/" answer 这个目录没有首页
        // even though deploy detected ThinkPHP. Switch the document
        // root to public/ at start, so already-deployed sites heal on
        // restart after updating -- no re-upload needed.
        File projectRoot = config.rootDir;
        File docRoot = effectiveDocRoot(config.rootDir, config.indexFile);
        if (!docRoot.equals(config.rootDir)) {
            config.rootDir = docRoot;
            if (config.phpBinary != null) config.phpFallback = true;
            logger.log("已自动把网站根目录切到 public（入口 public/index.php）");
        }
        // v6.4.3: framework sites (ThinkPHP/Laravel, e.g. Mpay) need
        // writable runtime/ + public/storage before the first page;
        // heal missing/unwritable dirs instead of an empty 500.
        if (!isFrameworkRoot(projectRoot)
                && "public".equals(projectRoot.getName())
                && isFrameworkRoot(projectRoot.getParentFile())) {
            projectRoot = projectRoot.getParentFile();
        }
        if (isFrameworkRoot(projectRoot)) {
            List<String> bad = ensureFrameworkRuntimeDirs(projectRoot);
            if (!bad.isEmpty()) {
                logger.log("框架运行目录仍不可写：" + String.join("、", bad)
                        + "，页面可能打不开，请重新上传源码或检查存储空间");
            }
        }
        // v6.8.5: standalone diag entry + per-start token (MPay only,
        // uninstalled). Public access without the token is refused;
        // the APP probes it over loopback itself after start.
        if (config.installGateRoot != null && config.phpBinary != null
                && config.phpDataDir != null
                && !MpayCore.isInstalled(config.installGateRoot)) {
            try {
                byte[] tb = new byte[16];
                new java.security.SecureRandom().nextBytes(tb);
                StringBuilder th = new StringBuilder();
                for (byte b : tb) th.append(String.format("%02x", b));
                config.diagToken = th.toString();
                File entry = PhpDiagCore.diagEntryFile(config.phpDataDir);
                if (entry.getParentFile() != null) {
                    entry.getParentFile().mkdirs();
                }
                Files.write(entry.toPath(), PhpDiagCore.diagEntryPhp(
                        config.phpDataDir,
                        config.installGateRoot.getAbsolutePath())
                        .getBytes(StandardCharsets.UTF_8));
                // v6.8.6 minimal ThinkPHP probe entry.
                Files.write(PhpDiagCore.tpEntryFile(config.phpDataDir)
                        .toPath(), PhpDiagCore.tpEntryPhp(
                        config.phpDataDir,
                        config.installGateRoot.getAbsolutePath())
                        .getBytes(StandardCharsets.UTF_8));
                PhpDiagCore.diagDir(config.phpDataDir).mkdirs();
            } catch (Throwable e) {
                logger.log("诊断入口生成失败：" + e.getMessage());
            }
        }
        rewriteRules = RewriteCore.loadForSite(config.rootDir,
                config.rewriteTemplate, config.customRewrites);
        if ((config.indexFile == null || config.indexFile.trim().isEmpty())
                && !rewriteRules.directoryIndex.isEmpty()) {
            config.indexFile = rewriteRules.directoryIndex;
        }
        for (String note : rewriteRules.notes) logger.log(note);
        if (config.phpBinary != null && config.phpPoolSize > 0) {
            PhpFastCgi.Pool pool = new PhpFastCgi.Pool(config.phpBinary,
                    config.phpIni, config.phpDataDir, config.phpPoolSize,
                    logger::log);
            if (pool.start() > 0) {
                phpPool = pool;
            } else {
                logger.log("PHP 常驻进程池没能启动，改用每请求启动模式（稍慢）");
                pool.close();
            }
        }
        running.set(true);
        startedAtMs = System.currentTimeMillis();
        acceptThread = new Thread(this::acceptLoop, "http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        if (config.diagToken != null) {
            Thread probe = new Thread(this::selfProbeMpay, "mpay-self-probe");
            probe.setDaemon(true);
            probe.start();
        }
        logger.log("服务器已启动，端口 " + config.port
                + (config.localhostOnly ? "（仅本机）" : "（局域网可访问）")
                + "，站点：" + config.siteName);
    }

    /**
     * Document root for a site directory. Framework packages whose
     * entry is public/index.php (ThinkPHP: think file or app/+config;
     * Laravel: artisan) and which have no root index are served from
     * public/, exactly like a normal web server vhost. A custom index
     * file setting or a root index always wins.
     */
    public static File effectiveDocRoot(File root, String indexFile) {
        if (root == null) return root;
        File pub = new File(root, "public");
        boolean pubEntry = new File(pub, "index.php").isFile();
        if (indexFile != null && !indexFile.trim().isEmpty()) {
            String idx = indexFile.trim().replace('\\', '/');
            // v6.4.3: a saved index setting only wins when that file
            // really exists at the project root. Sites deployed before
            // the public/ switch (e.g. Mpay) can carry indexFile=
            // "index.php" while the only entry is public/index.php;
            // honouring the stale setting served the project root and
            // "/" answered 这个目录没有首页 / a blank error.
            if (idx.equals("public/index.php") && pubEntry) return pub;
            if (new File(root, idx).isFile()) return root;
            if (!pubEntry) return root;
            // Stale index setting, fall through to framework check.
        }
        if (!pubEntry) return root;
        if (new File(root, "index.php").isFile()
                || new File(root, "index.html").isFile()
                || new File(root, "index.htm").isFile()) return root;
        return isFrameworkRoot(root) ? pub : root;
    }

    /** ThinkPHP (think file, or app/ + config/app.php) / Laravel. */
    public static boolean isFrameworkRoot(File root) {
        return root != null && (new File(root, "think").isFile()
                || new File(root, "artisan").isFile()
                || (new File(root, "app").isDirectory()
                        && new File(root, "config/app.php").isFile()));
    }

    /**
     * v6.4.3: ThinkPHP/Laravel write cache, compiled views, sessions
     * and logs under runtime/ (Mpay also public/storage for receipt
     * images, and .env in the project root at install time). Zip
     * extraction, backup restore or a previous read-only copy can
     * leave those directories missing or unwritable, and the first
     * page then dies with an empty 500 while other sites open fine.
     * Recreate them and make them writable at every start; returns
     * the paths that are still not writable (empty = all good).
     */
    public static List<String> ensureFrameworkRuntimeDirs(File projectRoot) {
        List<String> bad = new ArrayList<>();
        if (projectRoot == null) return bad;
        // v6.8.3: canWrite() lied on the real device. Reproduced
        // locally: MPay with a stale .env DB name and an unwritable
        // runtime/ answers an EMPTY 500 with no PHP/framework log
        // (exception render needs runtime/temp template compile,
        // SafeLogger needs runtime/log; both fail silently). So
        // probe with a real write, chmod wide, and recreate any
        // directory that still cannot be written (renamed aside,
        // never deleted). install.lock / install-pending.json live
        // in runtime/ itself and are preserved.
        String[] dirs = {"runtime", "runtime/cache", "runtime/log",
                "runtime/session", "runtime/session/mpay",
                "runtime/temp", "runtime/access", "runtime/status",
                "runtime/receipt", "public/storage"};
        for (String d : dirs) {
            File dir = new File(projectRoot, d);
            if (!probeWritable(dir)) {
                chmodWide(dir);
                if (!probeWritable(dir) && !"runtime".equals(d)) {
                    File aside = new File(projectRoot,
                            d + ".unwritable-" + System.currentTimeMillis());
                    try {
                        java.nio.file.Files.move(dir.toPath(),
                                aside.toPath());
                    } catch (Throwable ignored) { }
                    dir.mkdirs();
                    chmodWide(dir);
                }
            }
            if (!probeWritable(dir)) bad.add(d);
        }
        if (!projectRoot.canWrite()) {
            chmodWide(projectRoot);
            if (!projectRoot.canWrite()) bad.add("项目根目录");
        }
        // Stale compiled views / cached config from a previous
        // half-install can pin the old DB name and old templates;
        // both are rebuildable caches, clear them at start.
        File temp = new File(projectRoot, "runtime/temp");
        File[] compiled = temp.listFiles();
        if (compiled != null) {
            for (File f : compiled) {
                if (f.isFile() && f.getName().endsWith(".php")) {
                    try { java.nio.file.Files.deleteIfExists(f.toPath()); }
                    catch (Throwable ignored) { }
                }
            }
        }
        try {
            java.nio.file.Files.deleteIfExists(
                    new File(projectRoot, "runtime/config.php").toPath());
        } catch (Throwable ignored) { }
        return bad;
    }

    /** Real write probe (canWrite is not proof on Android). */
    public static boolean probeWritable(File dir) {
        try {
            if (dir == null) return false;
            if (!dir.isDirectory()) dir.mkdirs();
            if (!dir.isDirectory()) return false;
            File probe = new File(dir, ".veyr-write-probe");
            java.nio.file.Files.write(probe.toPath(),
                    new byte[]{1});
            java.nio.file.Files.deleteIfExists(probe.toPath());
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static void chmodWide(File f) {
        try {
            if (f == null) return;
            if (!f.exists()) f.mkdirs();
            f.setReadable(true, false);
            f.setWritable(true, false);
            f.setExecutable(true, false);
        } catch (Throwable ignored) { }
    }

    public synchronized void stop() {
        if (!running.getAndSet(false)) return;
        PhpFastCgi.Pool fcgiPool = phpPool;
        phpPool = null;
        if (fcgiPool != null) fcgiPool.close();
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) { }
        for (Socket s : activeSockets) {
            try { s.close(); } catch (Exception ignored) { }
        }
        if (pool != null) pool.shutdownNow();
        logger.log("服务器已停止");
    }

    public boolean isRunning() { return running.get(); }
    public long getRequestCount() { return requestCount.get(); }
    public long getBytesServed() { return bytesServed.get(); }
    public long getUptimeMs() { return running.get() ? System.currentTimeMillis() - startedAtMs : 0; }
    public int getPort() { return config.port; }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket s = serverSocket.accept();
                activeSockets.add(s);
                try {
                    pool.execute(() -> handle(s));
                } catch (RejectedExecutionException full) {
                    activeSockets.remove(s);
                    try { s.close(); } catch (Exception ignored) { }
                }
            } catch (IOException e) {
                if (running.get()) {
                    logger.log("接受连接出错：" + e.getMessage());
                    try { Thread.sleep(200); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            } catch (Exception e) {
                if (running.get()) logger.log("连接处理出错：" + e.getMessage());
            }
        }
    }

    private void handle(Socket socket) {
        String remote = socket.getInetAddress() != null
                ? socket.getInetAddress().getHostAddress() : "?";
        try {
            socket.setSoTimeout(15000);
            // v2.6.3: no Nagle delay on small responses; larger buffers
            // so big assets stream in fewer writes through the tunnel.
            try { socket.setTcpNoDelay(true); } catch (Exception ignored) { }
            try { socket.setSendBufferSize(262144); } catch (Exception ignored) { }
            try { socket.setReceiveBufferSize(262144); } catch (Exception ignored) { }
            handleConnection(new BufferedInputStream(socket.getInputStream(), 65536),
                    new BufferedOutputStream(socket.getOutputStream(), 65536), remote);
        } catch (Exception e) {
            if (running.get()) logger.log("连接处理出错 " + remote + "：" + e.getMessage());
        } finally {
            activeSockets.remove(socket);
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    /**
     * Handle one HTTP request from streams. Public so desktop tests can feed
     * raw request bytes without a real socket; the socket path delegates here.
     */
    public void handleConnection(InputStream in, OutputStream out, String remote) {
        // HTTP/1.1 keep-alive: serve sequential requests on one
        // connection (browsers/tunnels reuse it for page assets,
        // avoiding a fresh TCP+TLS handshake per file).
        for (int i = 0; i < 200; i++) {
            keepAliveTl.set(Boolean.FALSE);
            boolean again = handleOne(in, out, remote);
            try { out.flush(); } catch (IOException ignored) { }
            if (!again) break;
        }
        keepAliveTl.set(Boolean.FALSE);
    }


    /** Result of an extracted proxy branch of handleOne. */
    private static final class ProxyOutcome {
        final int status; final long bytes;
        ProxyOutcome(int status, long bytes) {
            this.status = status; this.bytes = bytes;
        }
    }

    /** v6.6.1 multi-site Host routing, extracted in v6.8.1:
        handleOne had grown past 255 dex registers and ART
        rejected HttpServerCore with VerifyError (MPay start
        flash-crash). Returns null when not routed. */
    private ProxyOutcome tryHostRoute(String method,
            String rawTarget, Map<String, String> headers,
            InputStream in, OutputStream out, String remote,
            VisitorCore.Visitor visitor) throws IOException {
        if (headers.containsKey("x-veyr-host-route")) return null;
        String effHost = headers.getOrDefault("host", "");
        String xfHost = headers.getOrDefault(
                "x-forwarded-host", "").trim();
        if (VisitorCore.isLoopback(remote)
                && xfHost.matches(
                        "[A-Za-z0-9.\\-]{1,253}(:[0-9]{1,5})?")
                && !VisitorCore.loopbackHost(xfHost)) {
            effHost = xfHost;
        }
        MultiSiteCore.SiteBinding target =
                MultiSiteCore.routeByDomain(
                        config.hostBindings, effHost);
        if (target == null || target.port <= 0
                || target.port == config.port) return null;
        StringBuilder head = new StringBuilder();
        head.append(method).append(' ').append(rawTarget)
                .append(" HTTP/1.1\r\n");
        for (Map.Entry<String, String> h : headers.entrySet()) {
            if (VisitorCore.isSpoofableHeader(h.getKey())
                    || h.getKey().equals("x-veyr-host-route")) {
                continue;
            }
            head.append(h.getKey()).append(": ")
                    .append(h.getValue()).append("\r\n");
        }
        head.append("x-veyr-host-route: 1\r\n\r\n");
        java.io.InputStream proxyIn =
                new java.io.SequenceInputStream(
                        new java.io.ByteArrayInputStream(
                                head.toString().getBytes(
                                        StandardCharsets.UTF_8)),
                        in);
        JavaProjectCore.ProxyOptions po =
                new JavaProjectCore.ProxyOptions();
        po.backendPort = target.port;
        po.backendLabel = "网站「" + target.name + "」";
        po.forwardedHost = effHost;
        po.remoteIp = visitor != null
                ? visitor.remoteAddr(remote) : remote;
        String xfProto = headers.get("x-forwarded-proto");
        po.scheme = xfProto != null && !xfProto.isEmpty()
                ? xfProto : "http";
        if (config.hostRouteConnector != null) {
            po.connector = config.hostRouteConnector;
        }
        JavaProjectCore.ProxyResult pr =
                JavaProjectCore.proxyOnce(proxyIn, out, po);
        if (!pr.error.isEmpty()) {
            logger.log("域名 " + effHost + " 转到网站「"
                    + target.name + "」失败：" + pr.error);
        }
        bytesServed.addAndGet(pr.responseBodyBytes);
        return new ProxyOutcome(
                pr.status > 0 ? pr.status : 502,
                pr.responseBodyBytes);
    }

    /** v6.5.0 /__mpay/ proxy, extracted in v6.8.1 (registers).
        Runs after the access-password check in handleOne. */
    private ProxyOutcome tryMpayProxy(String method,
            String rawTarget, Map<String, String> headers,
            InputStream in, OutputStream out, String remote,
            VisitorCore.Visitor visitor) throws IOException {
        String xfProto = headers.get("x-forwarded-proto");
        MpayCore.ProxyResult pr = MpayCore.proxy(method,
                rawTarget, headers, in, out,
                config.mpayProxyPort,
                visitor != null ? visitor.remoteAddr(remote)
                        : remote,
                xfProto != null && !xfProto.isEmpty()
                        ? xfProto : "http",
                config.mpayProxyConnector);
        if (!pr.error.isEmpty()) {
            logger.log("MPay 代理转发失败：" + pr.error);
        }
        bytesServed.addAndGet(pr.responseBodyBytes);
        return new ProxyOutcome(
                pr.status > 0 ? pr.status : 502,
                pr.responseBodyBytes);
    }


    private static final class ServeResult {
        final int status; final String path; final boolean keep;
        ServeResult(int status, String path, boolean keep) {
            this.status = status; this.path = path; this.keep = keep;
        }
    }

    /** Static/PHP site serving, extracted in v6.8.1:
        handleOne exceeded 255 dex registers (ART VerifyError,
        MPay start flash-crash). Behaviour unchanged. */
    private ServeResult serveSite(InputStream in, OutputStream out,
            String remote, String method, String rawTarget,
            Map<String, String> headers, boolean headOnly,
            boolean keepWanted, long[] responseBytes,
            int[] bodyBudgetHeld, VisitorCore.Visitor visitor)
            throws IOException {
        int status = 500;
        String pathForLog = "-";
        String rawPath = rawTarget;
        String queryString = "";
        int q = rawPath.indexOf('?');
        if (q >= 0) {
            queryString = rawPath.substring(q + 1);
            rawPath = rawPath.substring(0, q);
        }
        int hash = rawPath.indexOf('#');
        if (hash >= 0) rawPath = rawPath.substring(0, hash);
        String decoded;
        try {
            // '+' is a literal plus in a path, not a space.
            decoded = URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            decoded = rawPath;
        }
        if (decoded.isEmpty()) decoded = "/";
        if (decoded.indexOf('\0') >= 0) {
            status = 400;
            sendHtml(out, 400, "请求格式不对", "网址里有不合法字符。", headOnly);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }
        if (!decoded.startsWith("/")) decoded = "/" + decoded;
        pathForLog = sanitizeForLog(decoded);

        File root = config.rootDir.getCanonicalFile();
        // 伪静态 rules (.htaccess / template / custom). The
        // rewritten path goes through exactly the same canonical,
        // dot-segment and sensitive-file checks below.
        RewriteCore.Rules rules = rewriteRules;
        if (rules != null && !rules.isEmpty()) {
            final File probeRoot = root;
            RewriteCore.FileProbe probe = new RewriteCore.FileProbe() {
                private File resolve(String urlPath) {
                    try {
                        File f = new File(probeRoot, urlPath
                                .replace('/', File.separatorChar))
                                .getCanonicalFile();
                        String rp = probeRoot.getPath();
                        if (!f.getPath().equals(rp) && !f.getPath()
                                .startsWith(rp + File.separator)) {
                            return null;
                        }
                        return f;
                    } catch (IOException e) {
                        return null;
                    }
                }
                public boolean isFile(String urlPath) {
                    File f = resolve(urlPath);
                    return f != null && f.isFile();
                }
                public boolean isDir(String urlPath) {
                    File f = resolve(urlPath);
                    return f != null && f.isDirectory();
                }
                public long fileSize(String urlPath) {
                    File f = resolve(urlPath);
                    return f != null && f.isFile() ? f.length() : 0;
                }
            };
            RewriteCore.Result rw = RewriteCore.apply(rules, decoded,
                    queryString, method, headers.getOrDefault("host", ""),
                    probe);
            if (rw.forbidden) {
                status = 403;
                sendHtml(out, 403, "不允许访问",
                        "这个地址被站点的伪静态规则禁止访问。", headOnly);
                out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
            }
            if (rw.gone) {
                status = 410;
                sendHtml(out, 410, "页面已删除",
                        "这个页面已经被站点删除了。", headOnly);
                out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
            }
            if (rw.redirectStatus > 0 && rw.redirectUrl != null) {
                status = rw.redirectStatus;
                writeHead(out, status, "text/html; charset=utf-8", 0,
                        true, "Location: " + rw.redirectUrl);
                out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
            }
            if (rw.changed) {
                decoded = rw.path;
                queryString = rw.query;
                pathForLog = sanitizeForLog(decoded);
                if (!decoded.startsWith("/")) decoded = "/" + decoded;
            }
        }
        File target = new File(root, decoded.replace('/', File.separatorChar))
                .getCanonicalFile();
        String rootPath = root.getPath();
        if (!target.getPath().equals(rootPath)
                && !target.getPath().startsWith(rootPath + File.separator)) {
            status = 403;
            sendHtml(out, 403, "不允许访问", "这个路径在站点目录外面，已被拦截。", headOnly);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }

        // Block dotfiles / dot-directories anywhere in the path.
        String rel = target.getPath().equals(rootPath)
                ? "" : target.getPath().substring(rootPath.length() + 1);
        if (hasDotSegment(rel)) {
            status = 403;
            sendHtml(out, 403, "不允许访问",
                    "隐藏文件和配置文件（比如 .env、.git）默认不对外提供，这是为了保护你的密钥和源码。", headOnly);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }

        // Directory without trailing slash: redirect so relative
        // links in the page resolve against the right base.
        if (target.isDirectory() && !decoded.endsWith("/")) {
            status = 301;
            String loc = encodePath(decoded) + "/"
                    + (queryString.isEmpty() ? "" : "?" + queryString);
            writeHead(out, 301, "text/html; charset=utf-8", 0, true,
                    "Location: " + loc);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }

        // ---- PHP routing (decided before reading any body, so a
        // huge POST to a static file is refused without buffering) ----
        PhpRoute phpRoute = config.phpBinary != null
                ? resolvePhpRoute(root, target, decoded) : null;
        if (phpRoute != null) {
            byte[] requestBody = new byte[0];
            boolean chunked = headers.getOrDefault("transfer-encoding", "")
                    .toLowerCase(Locale.ROOT).contains("chunked");
            if (headers.containsKey("content-length") || chunked) {
                long declared = -1;
                try {
                    declared = Long.parseLong(
                            headers.getOrDefault("content-length", "-1").trim());
                } catch (NumberFormatException ignored) { }
                long maxBody = Math.max(1, config.phpMaxBodyMb)
                        * 1024L * 1024L;
                if (declared > maxBody) {
                    keepAliveTl.set(Boolean.FALSE);
                    status = 413;
                    sendHtml(out, 413, "提交的内容太大了",
                            "一次提交不能超过 " + config.phpMaxBodyMb
                            + "MB。文件太大请压缩后再上传，"
                            + "或在「站点」页 PHP 设置里调大上传上限。", headOnly);
                    out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
                }
                int needMb = (int) Math.max(1,
                        ((declared >= 0 ? declared : maxBody)
                                + 1024 * 1024 - 1) / (1024 * 1024));
                boolean got = false;
                try {
                    got = bodyBudgetMb.tryAcquire(needMb, 5, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                if (!got) {
                    keepAliveTl.set(Boolean.FALSE);
                    status = 503;
                    sendHtml(out, 503, "服务器忙",
                            "同时上传/提交的人有点多，请等几秒再试。", headOnly);
                    out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
                }
                bodyBudgetHeld[0] = needMb;
                if ("100-continue".equalsIgnoreCase(
                        headers.getOrDefault("expect", ""))) {
                    out.write("HTTP/1.1 100 Continue\r\n\r\n"
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                requestBody = readBody(in, headers, maxBody);
                if (requestBody == null) {
                    status = 400;
                    sendHtml(out, 400, "提交的内容不完整",
                            "提交的数据中途断了或格式不对，请重新提交。", headOnly);
                    out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
                }
            }
            keepAliveTl.set(keepWanted); // body fully consumed
            status = runPhp(out, phpRoute, method, rawTarget, queryString,
                    headers, requestBody, remote, headOnly,
                    responseBytes, visitor);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }
        if (!method.equals("GET") && !method.equals("HEAD")) {
            keepAliveTl.set(Boolean.FALSE);
            status = 405;
            sendHtml(out, 405, "暂时不支持这种操作",
                    "这个地址是静态文件，只支持打开页面。表单提交、登录等功能需要提交到 PHP 页面地址。",
                    false);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }

        if (target.isDirectory()) {
            // PHP directory index was already routed above; here we
            // only serve static index files, each canonical-checked
            // so a symlinked index cannot escape the site root.
            File index = null;
            if (config.indexFile != null && !config.indexFile.trim().isEmpty()) {
                index = safeSiteFile(root, new File(target,
                        config.indexFile.trim()));
            }
            if (index == null) index = safeSiteFile(root, new File(target, "index.html"));
            if (index == null) index = safeSiteFile(root, new File(target, "index.htm"));
            if (index != null) {
                String idxName = index.getName().toLowerCase(Locale.ROOT);
                if (idxName.endsWith(".php") || idxName.endsWith(".phtml")) {
                    status = 501;
                    sendPhpNotSupported(out, headOnly);
                    out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
                }
                if (isSensitiveFile(idxName)) {
                    status = 403;
                    sendHtml(out, 403, "不允许访问",
                            "首页文件设置成了敏感文件，已拦截。", headOnly);
                    out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
                }
                target = index;
            } else if (safeSiteFile(root, new File(target, "index.php")) != null) {
                status = 501;
                sendPhpNotSupported(out, headOnly);
                out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
            } else if (config.directoryListing) {
                status = 200;
                sendListing(out, target, decoded, headOnly);
                out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
            } else {
                status = 403;
                sendHtml(out, 403, "这个目录没有首页",
                        "目录里没有 index.html，所以打不开。可以在 APP 设置里打开“目录列表”，或者检查源码里是不是缺了首页文件。", headOnly);
                out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
            }
        }

        if (!target.isFile()) {
            if (config.spaMode && !looksLikeAsset(decoded)) {
                File spaIndex = spaIndexFile(root);
                if (spaIndex != null) {
                    status = sendFile(out, spaIndex, headers, headOnly, 200);
                    out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
                }
            }
            status = 404;
            String c404Name = (config.custom404 == null
                    || config.custom404.trim().isEmpty())
                    ? "404.html" : config.custom404.trim();
            File custom404 = safeSiteFile(root, new File(root, c404Name));
            if (custom404 == null) {
                custom404 = safeSiteFile(root, new File(root, "404.html"));
            }
            if (custom404 != null && !decoded.equals("/" + c404Name)
                    && !isSensitiveFile(custom404.getName().toLowerCase(Locale.ROOT))
                    && !custom404.getName().toLowerCase(Locale.ROOT).endsWith(".php")) {
                status = sendFile(out, custom404, headers, headOnly, 404);
            } else {
                sendHtml(out, 404, "页面不存在（404）",
                        "你要找的页面不在这个站点里。检查一下网址有没有写错，或者源码里是不是少了这个文件。", headOnly);
            }
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }

        String nameLower = target.getName().toLowerCase(Locale.ROOT);
        if (nameLower.endsWith(".php") || nameLower.endsWith(".phtml")) {
            status = 501;
            sendPhpNotSupported(out, headOnly);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }
        if (isSensitiveFile(nameLower)) {
            status = 403;
            sendHtml(out, 403, "不允许访问",
                    "这类文件（配置、数据库、备份等）默认不对外提供，这是为了保护你的数据。", headOnly);
            out.flush(); return new ServeResult(status, pathForLog, keepAliveTl.get());
        }

        status = sendFile(out, target, headers, headOnly, 200);
        out.flush();
        return new ServeResult(status, pathForLog, keepAliveTl.get());
    }

    /** v6.8.3 install gate (see Config.installGateRoot). */
    boolean tryInstallGate(String method, String rawTarget,
            OutputStream out, boolean headOnly) throws IOException {
        File root = config.installGateRoot;
        if (root == null || !("GET".equals(method)
                || "HEAD".equals(method))) return false;
        String path = rawTarget == null ? "" : rawTarget;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        if (!("/".equals(path) || "/index.php".equals(path)
                || "/admin".equals(path) || "/admin/".equals(path))) {
            return false;
        }
        if (new File(root, "runtime/install.lock").isFile()) {
            return false;
        }
        writeHead(out, 303, "text/html; charset=utf-8", 0, true,
                "Location: /install\r\nCache-Control: no-store");
        return true;
    }

    /** v6.8.5 standalone diagnostic entry. Token-gated, GET only,
        MPay-uninstalled only; runs a generated PHP file outside the
        docroot (no ThinkPHP/Composer/DB) through the same PHP
        engine, proving plain PHP executes in the real environment.
        Returns status, or -1 when this is not the diag path. */
    int tryDiagEntry(String method, String rawTarget,
            Map<String, String> headers, OutputStream out, String remote,
            boolean headOnly, long[] responseBytes,
            VisitorCore.Visitor visitor) throws IOException {
        String path = rawTarget == null ? "" : rawTarget;
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) { query = path.substring(q + 1); path = path.substring(0, q); }
        boolean tp = "/__veyr_tp".equals(path);
        if (!"/__veyr_diag".equals(path) && !tp) return -1;
        if (config.installGateRoot == null || config.diagToken == null
                || config.phpBinary == null || config.phpDataDir == null
                || MpayCore.isInstalled(config.installGateRoot)) {
            sendHtml(out, 404, "页面不存在（404）", "这个页面不在这个站点里。", headOnly);
            return 404;
        }
        String token = "";
        for (String kv : query.split("&")) {
            if (kv.startsWith("t=")) token = kv.substring(2);
        }
        if (!MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                config.diagToken.getBytes(StandardCharsets.UTF_8))) {
            sendHtml(out, 403, "不允许访问",
                    "诊断入口需要 APP 本次启动的临时令牌，公网默认禁止。", headOnly);
            return 403;
        }
        File entry = tp ? PhpDiagCore.tpEntryFile(config.phpDataDir)
                : PhpDiagCore.diagEntryFile(config.phpDataDir);
        if (!entry.isFile()) {
            sendHtml(out, 500, "诊断入口不存在", "诊断文件没生成，看运行记录。", headOnly);
            return 500;
        }
        return runPhp(out, new PhpRoute(entry,
                tp ? "/__veyr_tp" : "/__veyr_diag", ""),
                method, rawTarget, query, headers, new byte[0],
                remote, headOnly, responseBytes, visitor);
    }

    /** v6.8.5 loopback self-probe: A diag entry, B /install.
        Records status + first evidence lines; never counts as a
        visit (probe header path is internal, token required). */
    void selfProbeMpay() {
        try {
            Thread.sleep(400);
            String a = loopbackProbe("/__veyr_diag?t=" + config.diagToken);
            String c = loopbackProbe("/__veyr_tp?t=" + config.diagToken);
            String b = loopbackProbe("/install");
            config.lastSelfProbe = "本机自测 A普通PHP=" + a
                    + "；C最小ThinkPHP=" + c
                    + "；D/install=" + b;
            logger.log("MPay " + config.lastSelfProbe);
        } catch (Throwable e) {
            config.lastSelfProbe = "本机自测失败：" + e.getMessage();
            logger.log("MPay " + config.lastSelfProbe);
        }
    }

    private String loopbackProbe(String path) {
        try (Socket sock = new Socket()) {
            sock.connect(new java.net.InetSocketAddress("127.0.0.1",
                    config.port), 3000);
            sock.setSoTimeout(15000);
            OutputStream o = sock.getOutputStream();
            o.write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                    + "Accept: text/html,*/*\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            o.flush();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            InputStream in = sock.getInputStream();
            int n;
            while ((n = in.read(chunk)) >= 0 && buf.size() < 65536) {
                buf.write(chunk, 0, n);
            }
            String text = new String(buf.toByteArray(),
                    StandardCharsets.UTF_8);
            String first = text.split("\r?\n", 2)[0];
            String marker = text.contains("VEYR-DIAG-OK")
                    ? " VEYR-DIAG-OK"
                    : text.contains("VEYR-TP-OK") ? " VEYR-TP-OK"
                    : text.contains("VEYR-TP-FAIL") ? " VEYR-TP-FAIL"
                    : text.contains("安装 MPAY") ? " 安装表单已显示"
                    : "";
            String boot = "";
            int bi = text.indexOf("BOOT_LAST");
            if (bi >= 0) {
                boot = " " + text.substring(bi,
                        Math.min(text.length(), bi + 90))
                        .replaceAll("<[^>]+>", " ").trim();
            }
            return first + marker + boot;
        } catch (Throwable e) {
            return "失败(" + e.getClass().getSimpleName() + ":"
                    + e.getMessage() + ")";
        }
    }

    /** v6.8.5 Java-side evidence for the 500 page: proves whether
        the prepend/diag log/self-probe actually ran on this device,
        instead of only saying "no PHP error read". No secrets. */
    /** v6.8.6: A=PHP/ThinkPHP actively sent 500 Status header;
        B=Java mapping (does not happen for PHP responses, status
        is passed through); C=ThinkPHP caught exception and
        rendered 500 (same wire evidence as A, diag log stages
        separate them); D=PHP empty output, Java diagnostic. */
    static String classify500(PhpCgiCore.Result r) {
        if (r == null) return "未知";
        if ("php-status-header".equals(r.statusSource)
                && r.status >= 500) {
            return r.body != null && r.body.length == 0
                    ? "A/C PHP主动500空正文(ThinkPHP异常渲染塌陷)"
                    : "A PHP主动500";
        }
        if (r.body == null || r.body.length == 0) {
            return "D PHP空输出Java诊断页";
        }
        return "非500空响应";
    }

    String javaDiagEvidence(PhpRoute route, PhpCgiCore.Result r) {
        StringBuilder sb = new StringBuilder();
        sb.append("引擎=内置HttpServerCore");
        sb.append(" php=").append(config.phpBinary == null ? "无"
                : config.phpBinary.getName());
        sb.append(" ini=").append(config.phpIni != null
                && config.phpIni.isFile() ? "有" : "无");
        sb.append(" 进程池=").append(phpPool != null ? "常驻" : "每请求");
        if (route != null) {
            sb.append(" 脚本=").append(route.script == null ? "?"
                    : route.script.getName());
            sb.append(" path_info=").append(route.pathInfo);
        }
        if (r != null) {
            sb.append(" php退出码=").append(r.exitCode);
            sb.append(" stderr字节=").append(r.stderr == null
                    ? 0 : r.stderr.length());
            // v6.8.6 classification evidence: who produced the
            // status, how many body bytes PHP sent, which header
            // names it sent. Java never invents a PHP status:
            // it only passes through r.status (or 502/504 for
            // engine failure/timeout, labelled as such).
            sb.append(" 状态来源=").append(r.statusSource);
            sb.append(" php正文字节=").append(r.body == null
                    ? 0 : r.body.length);
            sb.append(" php响应头=").append(r.rawHeaderNames);
            sb.append(" 分类=").append(classify500(r));
        }
        if (config.phpDataDir != null) {
            File guard = new File(new File(config.phpDataDir, "php"),
                    "guard-v688.php");
            sb.append(" guard=").append(guard.isFile()
                    ? guard.length() + "字节" : "不存在");
            File log = PhpDiagCore.diagLog(config.phpDataDir);
            sb.append(" 诊断日志=").append(log.isFile()
                    ? log.length() + "字节" : "不存在");
            String boot = readTail(PhpDiagCore.lastBootFile(
                    config.phpDataDir), 512).trim();
            if (!boot.isEmpty()) sb.append(" last_boot=").append(boot);
        }
        if (config.installGateRoot != null) {
            sb.append(" install.lock=").append(new File(
                    config.installGateRoot, "runtime/install.lock")
                    .isFile() ? "有" : "无");
        }
        if (config.lastSelfProbe != null
                && !config.lastSelfProbe.isEmpty()) {
            sb.append(" ").append(config.lastSelfProbe);
        }
        return sb.toString();
    }

    private boolean handleOne(InputStream in, OutputStream out, String remote) {
        long t0 = System.currentTimeMillis();
        int status = 500;
        String method = "-";
        String pathForLog = "-";
        String rawTargetForCount = "-";
        String userAgentForCount = null;
        VisitorCore.Visitor visitor = null;
        int[] bodyBudgetHeld = {0};
        boolean[] hostRouted = {false};
        long[] responseBytes = {0};
        try {
            // Total deadline for request line + headers: a trickle of
            // 1 byte every 14s must not hold a worker thread forever.
            long headerDeadline = t0 + 15000;
            String requestLine = readLine(in, 8192, headerDeadline);
            if (requestLine == null || requestLine.isEmpty()) { return false; }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || !parts[0].matches("[A-Za-z]{1,20}")) {
                status = 400;
                sendHtml(out, 400, "请求格式不对", "浏览器发来的请求看不懂，请刷新重试。", false);
                out.flush(); return keepAliveTl.get();
            }
            method = parts[0].toUpperCase(Locale.ROOT);
            String rawTarget = parts[1];
            rawTargetForCount = rawTarget;
            // Absolute-form target (proxies): keep only path+query.
            if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) {
                int slash = rawTarget.indexOf('/', rawTarget.indexOf("://") + 3);
                rawTarget = slash >= 0 ? rawTarget.substring(slash) : "/";
            }

            Map<String, String> headers = new HashMap<>();
            String line;
            int headerBytes = 0;
            int headerCount = 0;
            while ((line = readLine(in, 8192, headerDeadline)) != null && !line.isEmpty()) {
                headerBytes += line.length();
                headerCount++;
                if (headerBytes > 65536 || headerCount > 100) {
                    status = 431;
                    sendHtml(out, 431, "请求头太大了",
                            "浏览器发来的请求头超过上限，已拒绝。", false);
                    out.flush(); return keepAliveTl.get();
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String hn = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String hv = line.substring(colon + 1).trim();
                    if ((hn.equals("content-length") || hn.equals("host"))
                            && headers.containsKey(hn)
                            && !headers.get(hn).equals(hv)) {
                        status = 400;
                        sendHtml(out, 400, "请求格式不对",
                                "请求里有互相冲突的头，已拒绝。", false);
                        out.flush(); return keepAliveTl.get();
                    }
                    headers.put(hn, hv);
                }
            }
            if (headers.containsKey("content-length")
                    && headers.containsKey("transfer-encoding")) {
                status = 400;
                sendHtml(out, 400, "请求格式不对",
                        "请求同时带了两种长度声明，已拒绝。", false);
                out.flush(); return keepAliveTl.get();
            }
            // v3.5.0 tunnel identity probe: a fixed path only this
            // server answers, with a fixed marker. Answered before
            // the access password, the Java proxy and visit
            // counting, so the health check proves "the tunnel
            // reached this phone's server" even for password /
            // Java sites, and never inflates visit counts. It
            // reveals nothing but the marker itself.
            if (("GET".equals(method) || "HEAD".equals(method))
                    && TunnelCore.isProbePath(rawTarget)) {
                status = 200;
                pathForLog = TunnelCore.PROBE_PATH;
                byte[] marker = (TunnelCore.PROBE_MARKER + "\n")
                        .getBytes(StandardCharsets.UTF_8);
                writeHead(out, 200, "text/plain; charset=utf-8",
                        marker.length, "HEAD".equals(method),
                        TunnelCore.PROBE_HEADER + ": "
                                + TunnelCore.PROBE_MARKER
                                + "\r\nCache-Control: no-store");
                if (!"HEAD".equals(method)) out.write(marker);
                responseBytes[0] = marker.length;
                out.flush();
                return false;
            }
            requestCount.incrementAndGet();
            rawTargetForCount = rawTarget;
            userAgentForCount = headers.get("user-agent");
            // v3.7.0 visitor trust model: real IP only from the
            // socket (LAN) or a signature-verified Worker marker;
            // client X-Forwarded-For via a direct tunnel URL is
            // ignored (see VisitorCore).
            visitor = VisitorCore.resolve(remote, headers,
                    config.visitorSecret);
            // v3.7.0 callback rate limit: the site's callback
            // endpoint is a known path anyone can POST to; cap
            // attempts per real visitor (shared bucket for
            // unknown tunnel visitors, high cap for local
            // callbacks) so flooding it cannot burn PHP
            // workers. Signature checks still happen in the
            // site; this only bounds the rate.
            if (VisitorCore.isCallbackPath(rawTarget)) {
                long nowMs = System.currentTimeMillis();
                int cap = VisitorCore.callbackMaxPerMinute(visitor);
                if (callbackGate.blocked(visitor.gateKey, cap,
                        nowMs)) {
                    status = 429;
                    sendHtml(out, 429, "请求太频繁了",
                            "这个接口短时间内请求太多次，请等一分钟再试。",
                            "HEAD".equals(method));
                    out.flush(); return false;
                }
                callbackGate.hit(visitor.gateKey, nowMs);
            }
            // Keep-alive only when the request body will be fully
            // consumed by us (GET/HEAD, or PHP route below). Paths that
            // refuse a body reset this to false before returning.
            String connHdr = headers.getOrDefault("connection", "")
                    .toLowerCase(Locale.ROOT);
            boolean http11 = parts.length < 3 || !parts[2].equals("HTTP/1.0");
            boolean clientKeep = http11
                    ? !connHdr.contains("close")
                    : connHdr.contains("keep-alive");
            keepAliveTl.set(config.keepAlive && clientKeep
                    && (method.equals("GET") || method.equals("HEAD")
                        || method.equals("POST") || method.equals("PUT")
                        || method.equals("DELETE") || method.equals("PATCH")));
            // An unread body would be parsed as the next request.
            boolean hasBody = headers.containsKey("transfer-encoding")
                    || !"0".equals(headers.getOrDefault("content-length", "0"));
            boolean keepWanted = keepAliveTl.get();
            if (hasBody) keepAliveTl.set(Boolean.FALSE);

            // v6.8.1: host routing extracted to tryHostRoute()
            // (handleOne exceeded the 255-register dex limit,
            // ART VerifyError on MPay start).
            ProxyOutcome routed = tryHostRoute(method, rawTarget,
                    headers, in, out, remote, visitor);
            if (routed != null) {
                hostRouted[0] = true;
                status = routed.status;
                responseBytes[0] = routed.bytes;
                pathForLog = sanitizeForLog(rawTarget);
                out.flush();
                keepAliveTl.set(Boolean.FALSE);
                return false;
            }

            if (method.equals("OPTIONS") && config.cors) {
                status = 204;
                writeHead(out, 204, null, 0, true,
                        "Access-Control-Allow-Methods: GET, HEAD, POST, PUT, DELETE, OPTIONS\r\n"
                        + "Access-Control-Allow-Headers: *\r\n"
                        + "Access-Control-Max-Age: 600");
                out.flush(); return keepAliveTl.get();
            }
            boolean headOnly = method.equals("HEAD");

            // Optional Basic auth.
            if (config.password != null && !config.password.isEmpty()) {
                String auth = headers.get("authorization");
                // Check the limit BEFORE the password, otherwise a locked-out
                // guesser still gets 200 as soon as a guess is right.
                // v3.7.0: bucket by real visitor (Worker-verified
                // IP / LAN IP); unknown direct-tunnel visitors
                // share one bucket with a higher allowance, and
                // a forged X-Forwarded-For cannot mint a fresh
                // bucket to keep guessing.
                String gateKey = visitor != null
                        ? visitor.gateKey : remote;
                int maxFails = visitor != null
                        ? visitor.authMaxFails : 20;
                boolean limited = auth != null && authGate.blocked(
                        gateKey, maxFails, System.currentTimeMillis());
                if (limited || !checkAuth(auth)) {
                    if (limited) {
                        status = 429;
                        sendHtml(out, 429, "试密码太频繁了",
                                "短时间内密码试错太多次，请等一分钟再试。", headOnly);
                        out.flush(); return keepAliveTl.get();
                    }
                    if (auth != null) {
                        authGate.fail(gateKey,
                                System.currentTimeMillis());
                    }
                    keepAliveTl.set(Boolean.FALSE);
                    status = 401;
                    String body = page("需要密码", "这个站点设置了访问密码，请输入密码后继续。");
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    writeHead(out, 401, "text/html; charset=utf-8", b.length, headOnly,
                            "WWW-Authenticate: Basic realm=\"PhoneServer\", charset=\"UTF-8\"");
                    if (!headOnly) out.write(b);
                    out.flush(); return keepAliveTl.get();
                }
            }

            // v6.5.0 MPay proxy; v6.8.1 extracted (registers).
            if (config.mpayProxyPort > 0
                    && MpayCore.isProxyPath(rawTarget)) {
                ProxyOutcome pr = tryMpayProxy(method, rawTarget,
                        headers, in, out, remote, visitor);
                status = pr.status;
                responseBytes[0] = pr.bytes;
                pathForLog = sanitizeForLog(rawTarget);
                out.flush();
                keepAliveTl.set(Boolean.FALSE);
                return false;
            }

            if (config.javaProxy) {
                int backend = config.javaBackendPort != null
                        ? config.javaBackendPort.getAsInt() : 0;
                if (backend <= 0) {
                    String msg = config.javaStatusText != null
                            ? config.javaStatusText.get() : "";
                    status = 503;
                    sendHtml(out, 503, "Java 网站还没准备好",
                            (msg == null || msg.isEmpty()
                                    ? "正在构建或启动，请稍等一会儿再刷新。"
                                    : msg)
                            + " 过一会儿刷新这一页。", headOnly);
                    out.flush();
                    return keepAliveTl.get();
                }
                // Pure-backend project: a browser opening / gets a
                // Chinese explanation page instead of a blank/404 from
                // the gateway. API calls (non-root, or Accept without
                // text/html) always go to the backend untouched.
                if (config.javaLandingHtml != null
                        && ("GET".equals(method) || "HEAD".equals(method))) {
                    String pathOnly = rawTarget;
                    int qq = pathOnly.indexOf('?');
                    if (qq >= 0) pathOnly = pathOnly.substring(0, qq);
                    String accept = headers.getOrDefault("accept", "");
                    if (("/".equals(pathOnly)
                            || "/index.html".equals(pathOnly))
                            && (accept.isEmpty()
                                    || accept.contains("text/html")
                                    || accept.contains("*/*"))) {
                        String landing = config.javaLandingHtml.get();
                        if (landing != null && !landing.isEmpty()) {
                            status = 200;
                            byte[] lb = landing.getBytes(
                                    StandardCharsets.UTF_8);
                            writeHead(out, 200,
                                    "text/html; charset=utf-8", lb.length,
                                    headOnly, "Cache-Control: no-cache");
                            if (!headOnly) out.write(lb);
                            out.flush();
                            return keepAliveTl.get();
                        }
                    }
                }
                // Re-serialize the parsed request and stream the rest
                // of the body through the proxy core. One request per
                // connection (proxy answers Connection: close).
                StringBuilder head = new StringBuilder();
                head.append(method).append(' ').append(rawTarget)
                        .append(" HTTP/1.1\r\n");
                for (Map.Entry<String, String> h : headers.entrySet()) {
                    // v3.7.0: never forward client-claimed
                    // visitor headers to the Java backend; the
                    // proxy core re-adds sanitized ones from
                    // po.remoteIp.
                    if (VisitorCore.isSpoofableHeader(h.getKey())) {
                        continue;
                    }
                    head.append(h.getKey()).append(": ")
                            .append(h.getValue()).append("\r\n");
                }
                head.append("\r\n");
                java.io.InputStream proxyIn =
                        new java.io.SequenceInputStream(
                                new java.io.ByteArrayInputStream(
                                        head.toString().getBytes(
                                                StandardCharsets.UTF_8)),
                                in);
                JavaProjectCore.ProxyOptions po =
                        new JavaProjectCore.ProxyOptions();
                po.backendPort = backend;
                po.remoteIp = visitor != null
                        ? visitor.remoteAddr(remote) : remote;
                String xfProto = headers.get("x-forwarded-proto");
                po.scheme = xfProto != null && !xfProto.isEmpty()
                        ? xfProto : "http";
                if (config.javaProxyConnector != null) {
                    po.connector = config.javaProxyConnector;
                }
                JavaProjectCore.ProxyResult pr =
                        JavaProjectCore.proxyOnce(proxyIn, out, po);
                status = pr.status > 0 ? pr.status : 502;
                responseBytes[0] = pr.responseBodyBytes;
                bytesServed.addAndGet(pr.responseBodyBytes);
                pathForLog = sanitizeForLog(rawTarget);
                out.flush();
                keepAliveTl.set(Boolean.FALSE);
                return false;
            }

            int diagStatus = tryDiagEntry(method, rawTarget, headers,
                    out, remote, headOnly, responseBytes, visitor);
            if (diagStatus >= 0) {
                status = diagStatus;
                pathForLog = "/__veyr_diag";
                out.flush();
                return keepAliveTl.get();
            }
            if (tryInstallGate(method, rawTarget, out, headOnly)) {
                status = 303;
                pathForLog = sanitizeForLog(rawTarget);
                responseBytes[0] = 0;
                out.flush();
                return keepAliveTl.get();
            }
            ServeResult served = serveSite(in, out, remote, method,
                    rawTarget, headers, headOnly, keepWanted,
                    responseBytes, bodyBudgetHeld, visitor);
            status = served.status;
            pathForLog = served.path;
            return served.keep;
        } catch (HeaderTooLongException e) {
            status = 431;
            try {
                sendHtml(out, 431, "请求头太大了",
                        "浏览器发来的请求头超过上限，已拒绝。", false);
                out.flush();
            } catch (Exception ignored) { }
        } catch (Exception e) {
            if (running.get()) logger.log("处理请求出错 " + remote + " " + method + " "
                    + pathForLog + "：" + e.getMessage());
        } finally {
            // v3.7.0: count after the response, with final
            // status + visitor source (probe path excluded).
            if (config.visitObserver != null && !hostRouted[0]
                    && !method.equals("-")
                    && !TunnelCore.isProbePath(rawTargetForCount)) {
                try {
                    config.visitObserver.onComplete(method,
                            rawTargetForCount, userAgentForCount,
                            status,
                            visitor != null ? visitor.source
                                    : VisitorCore.Source.TUNNEL);
                } catch (Throwable ignored) {
                    // Counting must never break serving.
                }
            }
            if (bodyBudgetHeld[0] > 0) bodyBudgetMb.release(bodyBudgetHeld[0]);
            if (!method.equals("-")) {
                long ms = System.currentTimeMillis() - t0;
                logger.log(remote + " " + method + " " + pathForLog + " -> " + status
                        + (responseBytes[0] > 0
                            ? " " + responseBytes[0] + "字节" : "")
                        + " (" + ms + "ms)");
                if (config.slowLogMs > 0 && ms >= config.slowLogMs) {
                    logger.log("慢请求：" + method + " " + pathForLog
                            + " 用了 " + ms + "ms（状态 " + status + "）。"
                            + "经常慢可能是程序计算量大、连不上数据库，"
                            + "或同时访问的人多。");
                }
            }
        }
        return keepAliveTl.get();
    }

    private File spaIndexFile(File root) {
        try {
            if (config.indexFile != null && !config.indexFile.trim().isEmpty()) {
                File f = safeSiteFile(root, new File(root, config.indexFile.trim()));
                if (f != null && !isSensitiveFile(
                        f.getName().toLowerCase(Locale.ROOT))
                        && !f.getName().toLowerCase(Locale.ROOT).endsWith(".php")) {
                    return f;
                }
            }
            File f = safeSiteFile(root, new File(root, "index.html"));
            if (f != null) return f;
            return safeSiteFile(root, new File(root, "index.htm"));
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Canonicalise a candidate file and return it only when it is a real
     * file inside the site root with no hidden path segment. Every file
     * we send or execute (index, SPA fallback, custom 404, PHP script)
     * must pass through here so symlinks/config cannot escape the root.
     */
    private File safeSiteFile(File root, File candidate) throws IOException {
        if (candidate == null) return null;
        File canon = candidate.getCanonicalFile();
        String rootPath = root.getPath();
        if (!canon.getPath().startsWith(rootPath + File.separator)) return null;
        String rel = canon.getPath().substring(rootPath.length() + 1);
        if (hasDotSegment(rel)) return null;
        return canon.isFile() ? canon : null;
    }

    private static boolean looksLikeAsset(String path) {
        String last = path.substring(path.lastIndexOf('/') + 1);
        return last.contains(".");
    }

    private boolean checkAuth(String authorization) {
        if (authorization == null || !authorization.startsWith("Basic ")) return false;
        try {
            String decoded = new String(Base64.getDecoder()
                    .decode(authorization.substring(6).trim()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon < 0) return false;
            String pass = decoded.substring(colon + 1);
            return MessageDigest.isEqual(pass.getBytes(StandardCharsets.UTF_8),
                    config.password.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasDotSegment(String relPath) {
        if (relPath == null || relPath.isEmpty()) return false;
        for (String seg : relPath.split("[/\\\\]")) {
            if (seg.equals(".well-known")) continue;
            if (seg.startsWith(".") && seg.length() > 1) return true;
        }
        return false;
    }

    private static boolean isSensitiveFile(String nameLower) {
        String n = nameLower;
        // Backup/editor variants of anything: file.php~, x.save, y.orig...
        if (n.endsWith("~") || n.endsWith(".save") || n.endsWith(".orig")
                || n.endsWith(".tmp") || n.endsWith(".part")
                || n.endsWith(".crdownload") || n.endsWith(".importing")
                || n.endsWith(".swo") || n.endsWith(".swp")) return true;
        // Server-side source variants that must never download.
        if (n.endsWith(".phps") || n.endsWith(".inc") || n.endsWith(".phar")
                || n.endsWith(".php3") || n.endsWith(".php4")
                || n.endsWith(".php5") || n.endsWith(".php7")
                || n.endsWith(".phtml") || n.endsWith(".dist")) return true;
        // Config / credentials / keys.
        if (n.endsWith(".sql") || n.endsWith(".ini") || n.endsWith(".conf")
                || n.endsWith(".config") || n.endsWith(".log")
                || n.endsWith(".bak") || n.endsWith(".old")
                || n.endsWith(".key") || n.endsWith(".pem")
                || n.endsWith(".ppk") || n.endsWith(".p12")
                || n.endsWith(".pfx") || n.endsWith(".jks")
                || n.endsWith(".keystore") || n.endsWith(".properties")
                || n.endsWith(".env") || n.startsWith(".env.")
                || n.equals("composer.json") || n.equals("composer.lock")
                || n.equals("package.json") || n.equals("package-lock.json")
                || n.equals("id_rsa") || n.equals("id_ed25519")
                || n.equals("credentials.json") || n.equals("config.json")
                || n.endsWith(".htaccess") || n.equals("readme-app.txt")
                || n.endsWith(".yaml") || n.endsWith(".yml")
                || n.endsWith(".toml")) return true;
        // Databases and their journals.
        if (n.endsWith(".db") || n.endsWith(".sqlite") || n.endsWith(".sqlite3")
                || n.endsWith(".mdb") || n.contains(".db-")
                || n.contains(".sqlite-") || n.contains(".sqlite3-")) return true;
        // Archives / dumps: a backup zip in the web root must not be
        // downloadable wholesale.
        if (n.endsWith(".zip") || n.endsWith(".tar") || n.endsWith(".tgz")
                || n.endsWith(".tar.gz") || n.endsWith(".gz")
                || n.endsWith(".rar") || n.endsWith(".7z")
                || n.endsWith(".dump")) return true;
        return false;
    }

    private int sendFile(OutputStream out, File file, Map<String, String> headers,
                         boolean headOnly, int okStatus) throws IOException {
        long len = file.length();
        long modified = file.lastModified();
        String etag = "\"" + len + "-" + modified + "\"";
        String ifNoneMatch = headers.get("if-none-match");
        String ifModified = headers.get("if-modified-since");
        if (okStatus == 200 && etag.equals(ifNoneMatch)) {
            writeHead(out, 304, null, 0, true, "ETag: " + etag);
            return 304;
        }
        if (okStatus == 200 && ifModified != null) {
            try {
                long since = parseHttpDate(ifModified);
                if (since >= modified / 1000 * 1000) {
                    writeHead(out, 304, null, 0, true, "ETag: " + etag);
                    return 304;
                }
            } catch (Exception ignored) { }
        }

        long start = 0;
        long end = len - 1;
        boolean partial = false;
        String range = headers.get("range");
        if (range != null && range.startsWith("bytes=") && okStatus == 200 && len > 0) {
            try {
                String spec = range.substring(6).split(",")[0].trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String a = spec.substring(0, dash).trim();
                    String b = spec.substring(dash + 1).trim();
                    if (a.isEmpty() && !b.isEmpty()) {
                        long suffix = Long.parseLong(b);
                        start = Math.max(0, len - suffix);
                        end = len - 1;
                    } else {
                        start = Long.parseLong(a);
                        end = b.isEmpty() ? len - 1 : Math.min(Long.parseLong(b), len - 1);
                    }
                    if (start > end || start >= len) {
                        writeHead(out, 416, "text/plain; charset=utf-8", 0, true,
                                "Content-Range: bytes */" + len);
                        return 416;
                    }
                    partial = true;
                }
            } catch (NumberFormatException ignored) {
                start = 0; end = len - 1; partial = false;
            }
        }

        long count = len == 0 ? 0 : (end - start + 1);
        String mime = mimeType(file.getName());
        StringBuilder extra = new StringBuilder();
        extra.append("ETag: ").append(etag).append("\r\n");
        extra.append("Last-Modified: ").append(httpDate(modified)).append("\r\n");
        extra.append("Accept-Ranges: bytes\r\n");
        boolean gated = config.password != null && !config.password.isEmpty();
        extra.append("Cache-Control: ")
                .append(gated ? "private, no-store" : cacheControlFor(file.getName()))
                .append("\r\n");
        extra.append("X-Content-Type-Options: nosniff\r\n");
        if (partial) {
            extra.append("Content-Range: bytes ").append(start).append('-')
                    .append(end).append('/').append(len).append("\r\n");
        }
        int status = partial ? 206 : okStatus;
        // gzip small/medium text assets (CSS/JS/HTML/JSON/SVG...).
        // Range and HEAD keep the identity encoding so byte ranges and
        // Content-Length stay exact.
        if (config.gzip && !partial && !headOnly && okStatus == 200
                && len >= 256 && len <= 8L * 1024 * 1024
                && acceptsGzip(headers) && isCompressible(mime)) {
            try {
                byte[] gz = gzipCached(file, len, modified);
                if (gz != null && gz.length < len) {
                    extra.append("Content-Encoding: gzip\r\n");
                    extra.append("Vary: Accept-Encoding\r\n");
                    writeHead(out, status, mime, gz.length, false,
                            extra.toString().trim());
                    out.write(gz);
                    bytesServed.addAndGet(gz.length);
                    return status;
                }
            } catch (IOException ignored) {
                // fall through to identity streaming
            }
        }
        writeHead(out, status, mime, count, headOnly, extra.toString().trim());
        if (!headOnly && count > 0) {
            try (FileInputStream fis = new FileInputStream(file)) {
                skipFully(fis, start);
                byte[] buf = new byte[131072];
                long remaining = count;
                while (remaining > 0) {
                    int n = fis.read(buf, 0, (int) Math.min(buf.length, remaining));
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    remaining -= n;
                    bytesServed.addAndGet(n);
                }
            }
        }
        return status;
    }

    private void sendListing(OutputStream out, File dir, String urlPath,
                             boolean headOnly) throws IOException {
        File[] files = dir.listFiles();
        StringBuilder sb = new StringBuilder();
        sb.append("<h1>目录：").append(escapeHtml(urlPath)).append("</h1><ul>");
        if (!urlPath.equals("/")) sb.append("<li><a href=\"../\">../ 上一层</a></li>");
        if (files != null) {
            java.util.Arrays.sort(files, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });
            for (File f : files) {
                if (f.getName().startsWith(".")
                        || isSensitiveFile(f.getName().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String href = encodePathSegment(f.getName()) + (f.isDirectory() ? "/" : "");
                sb.append("<li><a href=\"").append(href).append("\">")
                        .append(escapeHtml(f.getName())).append(f.isDirectory() ? "/" : "")
                        .append("</a>");
                if (f.isFile()) sb.append(" <small>(").append(humanSize(f.length())).append(")</small>");
                sb.append("</li>");
            }
        }
        sb.append("</ul>");
        String body = page("目录列表", sb.toString(), true);
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        writeHead(out, 200, "text/html; charset=utf-8", b.length, headOnly, null);
        if (!headOnly) out.write(b);
    }

    private void sendPhpNotSupported(OutputStream out, boolean headOnly) throws IOException {
        String msg = "这个站点是 PHP 站点，但这台手机的处理器架构不支持 "
                + "APP 内置的 PHP 运行组件（只支持 64 位 ARM），"
                + "所以 PHP 页面在这台手机上运行不了"
                + "（静态图片、CSS、JS 文件可以正常访问）。"
                + "我们没有把 PHP 源码直接发给浏览器，那样会泄露你的代码和密码。"
                + "换一台 64 位 ARM 手机，或把站点部署到电脑/云服务器即可运行。";
        sendHtml(out, 501, "这台手机架构不支持 PHP", msg, headOnly);
    }

    private void sendHtml(OutputStream out, int status, String title, String message,
                          boolean headOnly) throws IOException {
        String body = page(title, "<p>" + message + "</p>", true);
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        writeHead(out, status, "text/html; charset=utf-8", b.length, headOnly,
                "Cache-Control: no-store");
        if (!headOnly) out.write(b);
    }

    private String page(String title, String innerHtml) {
        return page(title, innerHtml, false);
    }

    private String page(String title, String innerHtml, boolean rawHtml) {
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + escapeHtml(title) + " - " + escapeHtml(config.siteName) + "</title>"
                + "<style>body{font-family:sans-serif;margin:0;background:#f4f6f8;color:#222}"
                + ".box{max-width:640px;margin:40px auto;background:#fff;border-radius:16px;"
                + "padding:28px;box-shadow:0 4px 24px rgba(0,0,0,.08)}h1{font-size:22px}"
                + "p{line-height:1.7;color:#444}small{color:#888}</style></head><body>"
                + "<div class=\"box\"><h1>" + escapeHtml(title) + "</h1>"
                + (rawHtml ? innerHtml : "<p>" + escapeHtml(innerHtml) + "</p>")
                + "<p><small>由「手机服务器」APP 提供 · " + escapeHtml(config.siteName)
                + "</small></p></div></body></html>";
    }

    private void writeHead(OutputStream out, int status, String contentType,
                           long contentLength, boolean headOnly, String extraHeaders)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        sb.append("Server: PhoneServer/1.6.0\r\n");
        sb.append("Date: ").append(httpDate(System.currentTimeMillis())).append("\r\n");
        if (contentType != null) sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(contentLength).append("\r\n");
        sb.append("Connection: ").append(keepAliveTl.get() ? "keep-alive" : "close").append("\r\n");
        if (keepAliveTl.get()) sb.append("Keep-Alive: timeout=30, max=200\r\n");
        if (config.cors) {
            sb.append("Access-Control-Allow-Origin: *\r\n");
        }
        if (extraHeaders != null && !extraHeaders.isEmpty()) {
            sb.append(extraHeaders.replace("\r\n", "\n").replace("\n", "\r\n")).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 204: return "No Content";
            case 206: return "Partial Content";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 303: return "See Other";
            case 304: return "Not Modified";
            case 307: return "Temporary Redirect";
            case 308: return "Permanent Redirect";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            case 408: return "Request Timeout";
            case 410: return "Gone";
            case 416: return "Range Not Satisfiable";
            case 429: return "Too Many Requests";
            case 431: return "Request Header Fields Too Large";
            case 500: return "Internal Server Error";
            case 501: return "Not Implemented";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            case 504: return "Gateway Timeout";
            default: return "Status";
        }
    }

    /** Read request body; null = too large, truncated or malformed. */
    private static byte[] readBody(InputStream in, Map<String, String> headers,
                                   long cap) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        String te = headers.getOrDefault("transfer-encoding", "")
                .toLowerCase(Locale.ROOT);
        if (te.contains("chunked")) {
            int trailers = 0;
            while (true) {
                String sizeLine = readLine(in, 128);
                if (sizeLine == null) return null;
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                long size;
                try { size = Long.parseLong(sizeLine.trim(), 16); }
                catch (NumberFormatException e) { return null; }
                if (size < 0) return null;
                if (size == 0) {
                    String t;
                    while ((t = readLine(in, 8192)) != null && !t.isEmpty()) {
                        if (++trailers > 50) return null;
                    }
                    break;
                }
                if (buf.size() + size > cap) return null;
                if (!copyExact(in, buf, size)) return null;
                String crlf = readLine(in, 128);
                if (crlf == null || !crlf.isEmpty()) return null;
            }
            return buf.toByteArray();
        }
        String cl = headers.get("content-length");
        if (cl == null) return new byte[0];
        long len;
        try { len = Long.parseLong(cl.trim()); }
        catch (NumberFormatException e) { return null; }
        if (len < 0 || len > cap) return null;
        if (!copyExact(in, buf, len)) return null;
        return buf.toByteArray();
    }

    private static boolean copyExact(InputStream in, ByteArrayOutputStream buf,
                                     long len) throws IOException {
        byte[] chunk = new byte[16384];
        long remaining = len;
        while (remaining > 0) {
            int n = in.read(chunk, 0, (int) Math.min(chunk.length, remaining));
            if (n < 0) return false;
            buf.write(chunk, 0, n);
            remaining -= n;
        }
        return true;
    }

    private static final class PhpRoute {
        final File script;
        final String scriptName;
        final String pathInfo;
        PhpRoute(File script, String scriptName, String pathInfo) {
            this.script = script;
            this.scriptName = scriptName;
            this.pathInfo = pathInfo;
        }
    }

    private PhpRoute resolvePhpRoute(File root, File target, String decoded)
            throws IOException {
        String lower = decoded.toLowerCase(Locale.ROOT);
        // /index.php/foo/bar  -> PATH_INFO style
        int phpIdx = lower.indexOf(".php/");
        if (phpIdx >= 0) {
            String scriptPath = decoded.substring(0, phpIdx + 4);
            File script = safeSiteFile(root, new File(root,
                    scriptPath.replace('/', File.separatorChar)));
            if (script != null) {
                return new PhpRoute(script, scriptPath, decoded.substring(phpIdx + 4));
            }
            return null;
        }
        if (target.isFile() && (lower.endsWith(".php") || lower.endsWith(".phtml"))) {
            return new PhpRoute(target, decoded, "");
        }
        if (target.isDirectory()) {
            String base = decoded.endsWith("/") ? decoded : decoded + "/";
            if (config.indexFile != null && !config.indexFile.trim().isEmpty()) {
                File ci = safeSiteFile(root, new File(target,
                        config.indexFile.trim()));
                if (ci != null && ci.getName().toLowerCase(Locale.ROOT)
                        .endsWith(".php")) {
                    return new PhpRoute(ci, base + ci.getName(), "");
                }
            }
            File idx = safeSiteFile(root, new File(target, "index.php"));
            if (idx != null) return new PhpRoute(idx, base + "index.php", "");
        }
        // 伪静态 try_files $uri.php: /index/login -> /index/login.php.
        // Legacy PHP sites link extensionless URLs and rely on the
        // nginx rule `try_files $uri $uri/ $uri.php`; without this step
        // /index/index fell through to the root welcome page (which
        // ignores PATH_INFO), so links appeared dead and the page's
        // relative CSS/JS then resolved under /index/ and 404'd.
        if (!target.exists() && config.phpFallback
                && !decoded.endsWith("/") && !looksLikeAsset(decoded)) {
            String candidate = decoded + ".php";
            File script = safeSiteFile(root, new File(root,
                    candidate.replace('/', File.separatorChar)));
            if (script != null) return new PhpRoute(script, candidate, "");
        }
        // 伪静态 fallback: unknown non-asset path -> root index.php
        if (!target.exists() && config.phpFallback && !looksLikeAsset(decoded)) {
            File indexPhp = new File(root, "index.php");
            if (indexPhp.isFile()) {
                return new PhpRoute(indexPhp, "/index.php", decoded);
            }
        }
        return null;
    }

    private int runPhp(OutputStream out, PhpRoute route, String method,
                       String rawTarget, String queryString,
                       Map<String, String> headers, byte[] requestBody,
                       String remote, boolean headOnly,
                       long[] responseBytes,
                       VisitorCore.Visitor visitor) throws IOException {
        boolean acquired = false;
        try {
            acquired = phpSlots.tryAcquire(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!acquired) {
            sendHtml(out, 503, "服务器忙",
                    "同时访问的人有点多，请等几秒再刷新。", headOnly);
            return 503;
        }
        try {
            Map<String, String> env = new LinkedHashMap<>();
            // Site env first: CGI variables below always win, and
            // sanitizeEnv blacklists process-level keys (LD_*, PHPRC...).
            env.putAll(PhpCgiCore.sanitizeEnv(config.phpEnv));
            env.put("GATEWAY_INTERFACE", "CGI/1.1");
            env.put("SERVER_SOFTWARE", "PhoneServer/1.6.0");
            env.put("SERVER_PROTOCOL", "HTTP/1.1");
            env.put("REQUEST_METHOD", method);
            env.put("REQUEST_URI", rawTarget);
            env.put("QUERY_STRING", queryString == null ? "" : queryString);
            env.put("SCRIPT_NAME", route.scriptName);
            env.put("SCRIPT_FILENAME", route.script.getAbsolutePath());
            env.put("PATH_INFO", route.pathInfo == null ? "" : route.pathInfo);
            // v6.4.3: ThinkPHP derives pathinfo from PHP_SELF when
            // PATH_INFO is empty; set it explicitly so /install,
            // /admin etc. route the same under CGI and the FastCGI
            // pool instead of depending on SAPI defaults.
            env.put("PHP_SELF", route.scriptName
                    + (route.pathInfo == null ? "" : route.pathInfo));
            if (route.pathInfo != null && !route.pathInfo.isEmpty()) {
                env.put("PATH_TRANSLATED",
                        config.rootDir.getAbsolutePath() + route.pathInfo);
            }
            env.put("DOCUMENT_ROOT", config.rootDir.getAbsolutePath());
            String host = headers.getOrDefault("host", "");
            if (!host.matches("[A-Za-z0-9.\\-\\[\\]:]{1,255}")) host = "";
            // v4.3.1: tunnels forward with Host 127.0.0.1:port, so PHP
            // generated absolute links/CSS to the phone itself and
            // visitors could not load them. When the request came
            // through our tunnel/Worker (loopback peer) trust the
            // forwarded public host as HTTP_HOST/SERVER_NAME.
            String xfHostEarly = headers.getOrDefault(
                    "x-forwarded-host", "").trim();
            boolean publicHost = VisitorCore.isLoopback(remote)
                    && xfHostEarly.matches("[A-Za-z0-9.\\-]{1,253}(:[0-9]{1,5})?")
                    && !VisitorCore.loopbackHost(xfHostEarly);
            if (publicHost) host = xfHostEarly;
            env.put("HTTP_HOST", host);
            env.put("SERVER_NAME", host.contains(":")
                    ? host.substring(0, host.indexOf(':')) : host);
            env.put("SERVER_PORT", publicHost ? "443"
                    : String.valueOf(config.port));
            // v3.7.0 visitor trust model (VisitorCore): REMOTE_ADDR
            // is the real visitor only when known - LAN socket or
            // signature-verified Worker marker. A direct-tunnel
            // client's X-Forwarded-For is ignored, so it cannot
            // spoof its IP into PHP (logs, IP bans, rate limits).
            // Scheme still honours the tunnel process's own
            // X-Forwarded-Proto from loopback.
            boolean fromTunnel = VisitorCore.isLoopback(remote);
            String effectiveRemote = visitor != null
                    ? visitor.remoteAddr(remote) : remote;
            if (fromTunnel && "https".equalsIgnoreCase(
                    headers.getOrDefault("x-forwarded-proto", ""))) {
                env.put("HTTPS", "on");
                env.put("REQUEST_SCHEME", "https");
            }
            env.put("REMOTE_ADDR", effectiveRemote);
            if (visitor != null
                    && visitor.source == VisitorCore.Source.WORKER) {
                // Sanitized forwarded headers, re-added by us:
                // PHP code reading XFF sees the verified IP only.
                env.put("HTTP_X_FORWARDED_FOR", visitor.ip);
                env.put("HTTP_X_REAL_IP", visitor.ip);
                String xfHost = headers.getOrDefault(
                        "x-forwarded-host", "");
                if (xfHost.matches("[A-Za-z0-9.\\-\\[\\]:]{1,255}")) {
                    env.put("HTTP_X_FORWARDED_HOST", xfHost);
                }
            }
            env.put("CONTENT_TYPE", headers.getOrDefault("content-type", ""));
            env.put("CONTENT_LENGTH", String.valueOf(requestBody.length));
            for (Map.Entry<String, String> h : headers.entrySet()) {
                String key = h.getKey();
                // Never hand the site gate password (Authorization) or
                // the httpoxy-prone Proxy header to PHP code.
                if (key.equals("content-type") || key.equals("content-length")
                        || key.equals("authorization") || key.equals("proxy")
                        // v3.7.0: client-claimed visitor headers
                        // never reach PHP; verified ones were
                        // re-added above.
                        || VisitorCore.isSpoofableHeader(key)) {
                    continue;
                }
                env.put("HTTP_" + key.toUpperCase(Locale.ROOT).replace('-', '_'),
                        h.getValue());
            }
            if (config.phpDataDir != null) {
                env.put("PHONE_SERVER_DATA_DIR", config.phpDataDir.getAbsolutePath());
                env.put("TMPDIR", new File(config.phpDataDir, "php/tmp").getAbsolutePath());
            }
            env.put("HOME", config.rootDir.getAbsolutePath());
            if (config.phpToken != null && !config.phpToken.isEmpty()) {
                env.put("PHONE_SERVER_TOKEN", config.phpToken);
            }
            // v6.8.4: diag switch (sanitizeEnv strips PHONE_SERVER_*
            // from site env, so set it here, after sanitizing).
            if (config.installGateRoot != null
                    && !MpayCore.isInstalled(config.installGateRoot)) {
                env.put("PHONE_SERVER_DIAG", "1");
            }
            // v6.8.6 per-request trace id, echoed in diag stages.
            env.put("PHONE_SERVER_REQ_ID",
                    Long.toString(System.currentTimeMillis(), 36)
                            + "-" + Integer.toString(
                                    (int) (Math.random() * 1679616), 36));

            PhpCgiCore.Result r = null;
            PhpFastCgi.Pool pool = phpPool;
            if (pool != null) {
                r = pool.execute(env, requestBody, config.phpTimeoutMs);
            }
            if (r == null) {
                // Pool unavailable/busy/failed: cold CGI fallback so a
                // pool problem never takes the site down.
                r = PhpCgiCore.run(config.phpBinary, config.phpIni,
                        env, requestBody, config.phpTimeoutMs);
            }
            if (!r.stderr.trim().isEmpty()) {
                String err = r.stderr.trim();
                if (err.length() > 500) err = err.substring(0, 500);
                logger.log("PHP: " + err.replace('\n', ' '));
            }
            if (r.timedOut) {
                sendHtml(out, 504, "页面运行超时",
                        "这个 PHP 页面运行太久被停掉了。可能是程序卡住、连不上数据库，"
                        + "或者计算量太大。可以到 APP「日志」页看 PHP 错误日志。", headOnly);
                return 504;
            }
            if (r.body.length == 0 && r.headers.isEmpty() && r.exitCode != 0) {
                sendHtml(out, 502, "PHP 页面出错了",
                        "这个 PHP 页面没能正常运行。可以到 APP「日志」页看 PHP 错误日志，"
                        + "或者打开 APP 里的 PHP 调试模式看详细报错。", headOnly);
                return 502;
            }
            if (r.truncated) {
                sendHtml(out, 502, "PHP 页面输出太大了",
                        "这个 PHP 页面一次输出超过 64MB，已停止发送。", headOnly);
                return 502;
            }
            int phpStatus = r.status;
            if (phpStatus < 100 || phpStatus > 599) phpStatus = 200;
            boolean hasLocation = false;
            for (String[] h : r.headers) {
                if (h[0].equalsIgnoreCase("Location")) hasLocation = true;
            }
            // v6.4.3: a framework fatal (missing runtime dir, bad
            // .env, DB down) often returns 500 with an empty body;
            // browsers and the fixed-domain proxy then show only a
            // generic error. For browser page loads, answer a Chinese
            // diagnostic page carrying the last PHP error line so one
            // screenshot locates the cause. API calls keep the
            // original empty response.
            if (phpStatus >= 500 && r.body.length == 0 && !hasLocation
                    && ("GET".equals(method) || "HEAD".equals(method))) {
                String accept = headers.getOrDefault("accept", "")
                        .toLowerCase(Locale.ROOT);
                if (accept.isEmpty() || accept.contains("text/html")
                        || accept.contains("*/*")) {
                    String diag = phpDiagnosticText(r.stderr);
                    String evidence = javaDiagEvidence(route, r);
                    diag = (diag.isEmpty() ? "" : diag + "\n")
                            + "Java侧实证：" + evidence;
                    logger.log("PHP 返回空 " + phpStatus + " " + method
                            + " " + route.scriptName
                            + (diag.isEmpty() ? "（没读到 PHP 错误）"
                                    : "：" + diag.replace('\n', ' ')));
                    sendHtml(out, phpStatus, "这个网站出错了",
                            "网站程序运行出错（状态 " + phpStatus
                            + "），所以页面打不开。其他网站能打开时，"
                            + "一般是这个网站自己的问题：还没完成安装、"
                            + "数据库没启动或没配好、运行目录不可写。"
                            + (diag.isEmpty()
                                    ? "</p><p>真实 PHP 错误：这次没读到"
                                            + "（PHP 错误日志和框架日志"
                                            + "都没有新记录，程序是空"
                                            + "返回 " + phpStatus + "）。"
                                    : "</p><p>真实 PHP 错误（最近记录）："
                                            + "<br>"
                                            + escapeHtml(diag)
                                                    .replace("\n", "<br>"))
                            + "</p><p>可以到 APP「服务器」页点「本机自检」，"
                            + "或打开 PHP 调试模式看详细报错；"
                            + "把这一页截图发给开发者也能定位。",
                            headOnly);
                    responseBytes[0] = -1;
                    return phpStatus;
                }
            }
            // A PHP page that outputs nothing leaves the browser blank
            // ("该站点暂无有效内容") with no clue why. For browser page
            // loads, explain in Chinese instead; API/form calls keep
            // the original empty response.
            if (SelfCheckCore.shouldShowEmptyPhpDiagnostic(method,
                    headers.getOrDefault("accept", ""), phpStatus,
                    r.body.length, hasLocation)) {
                logger.log("PHP 页面无输出 " + method + " " + route.scriptName
                        + "（状态 " + phpStatus + "，0 字节），已返回中文诊断页");
                sendHtml(out, 200, "PHP 已执行但没有输出",
                        "这个 PHP 页面运行了，但没有输出任何内容，所以浏览器本来会是空白的。"
                        + "常见原因：站点还没安装（需要打开安装页）、数据库还没配好"
                        + "（需要 MySQL 的站点去 APP「数据库」页填连接配置）、"
                        + "或者程序提前结束了。"
                        + "可以到 APP「服务器」页点「本机自检」看诊断，"
                        + "或打开 PHP 调试模式/错误日志看详细报错。", headOnly);
                responseBytes[0] = -1; // diagnostic page, size not tracked
                return 200;
            }
            responseBytes[0] = r.body.length;
            byte[] phpBody = (phpStatus == 204 || phpStatus == 304)
                    ? new byte[0] : r.body;
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(phpStatus).append(' ')
                    .append(reason(phpStatus)).append("\r\n");
            head.append("Server: PhoneServer/1.6.0\r\n");
            head.append("Date: ").append(httpDate(System.currentTimeMillis())).append("\r\n");
            boolean hasContentType = false;
            for (String[] h : r.headers) {
                if (h[0].equalsIgnoreCase("Content-Type")) hasContentType = true;
                head.append(h[0]).append(": ").append(h[1]).append("\r\n");
            }
            if (!hasContentType) head.append("Content-Type: text/html; charset=utf-8\r\n");
            if (config.cors) head.append("Access-Control-Allow-Origin: *\r\n");
            // gzip text-like PHP responses when accepted and worthwhile.
            byte[] wireBody = phpBody;
            boolean gzipped = false;
            if (config.gzip && !headOnly && phpBody.length >= 256
                    && phpStatus >= 200 && phpStatus < 300
                    && acceptsGzip(headers)
                    && isCompressible(contentTypeOf(r.headers))) {
                byte[] gz = gzip(phpBody);
                if (gz != null && gz.length < phpBody.length) {
                    wireBody = gz;
                    gzipped = true;
                }
            }
            head.append("Content-Length: ").append(wireBody.length).append("\r\n");
            if (gzipped) {
                head.append("Content-Encoding: gzip\r\n");
                head.append("Vary: Accept-Encoding\r\n");
            }
            head.append("Connection: ")
                    .append(keepAliveTl.get() ? "keep-alive" : "close")
                    .append("\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.UTF_8));
            if (!headOnly && wireBody.length > 0) {
                out.write(wireBody);
                bytesServed.addAndGet(wireBody.length);
            }
            return phpStatus;
        } catch (IOException e) {
            logger.log("PHP 引擎启动失败：" + e.getMessage());
            sendHtml(out, 502, "PHP 引擎没能启动",
                    "手机上的 PHP 运行组件启动失败。可以重启服务器再试；"
                    + "如果一直这样，把 APP「日志」页截图发给开发者。", headOnly);
            return 502;
        } finally {
            phpSlots.release();
        }
    }

    /**
     * v6.8.2: real error text for the 500 diagnostic page.
     * Sources, newest evidence first: this request's PHP stderr,
     * the site php-error.log tail, and the framework runtime/log
     * tail (ThinkPHP/Laravel log exceptions there, not in
     * php-error.log -- that is why the old page showed no error
     * line for MPay). Paths are stripped, length capped.
     */
    String phpDiagnosticText(String stderr) {
        StringBuilder sb = new StringBuilder();
        appendDiag(sb, "本次运行", tailLines(stderr, 4));
        // v6.8.4: independent diagnostic log (pre-framework).
        if (config.phpDataDir != null) {
            appendDiag(sb, "独立诊断", tailLines(readTail(
                    PhpDiagCore.diagLog(config.phpDataDir), 16384), 8));
        }
        if (config.phpDataDir != null) {
            appendDiag(sb, "PHP 错误日志", tailLines(readTail(
                    new File(new File(config.phpDataDir, "php"),
                            "php-error.log"), 16384), 6));
        }
        File fw = frameworkLogTail();
        if (fw != null) {
            appendDiag(sb, "框架日志", tailLines(
                    readTail(fw, 16384), 6));
        }
        String out = stripSitePaths(sb.toString()).trim();
        return out.length() > 1800 ? out.substring(0, 1800) : out;
    }

    private static void appendDiag(StringBuilder sb, String label,
            String text) {
        if (text == null || text.trim().isEmpty()) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(label).append("：").append(text.trim());
    }

    public static String tailLines(String text, int maxLines) {
        if (text == null) return "";
        String[] lines = text.split("\n");
        StringBuilder sb = new StringBuilder();
        int kept = 0;
        for (int i = lines.length - 1; i >= 0 && kept < maxLines; i--) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            if (sb.length() > 0) sb.insert(0, "\n");
            sb.insert(0, line.length() > 400
                    ? line.substring(0, 400) : line);
            kept++;
        }
        return sb.toString();
    }

    private static String readTail(File f, int maxBytes) {
        try {
            if (f == null || !f.isFile() || f.length() == 0) return "";
            long len = f.length();
            int want = (int) Math.min(len, maxBytes);
            byte[] buf = new byte[want];
            try (java.io.RandomAccessFile raf =
                    new java.io.RandomAccessFile(f, "r")) {
                raf.seek(len - want);
                raf.readFully(buf);
            }
            return new String(buf, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Newest file under <project>/runtime/log, or null. */
    private File frameworkLogTail() {
        try {
            File root = config.rootDir;
            if (root == null) return null;
            File project = "public".equals(root.getName())
                    && root.getParentFile() != null
                    ? root.getParentFile() : root;
            File dir = new File(project, "runtime/log");
            File[] files = dir.listFiles();
            if (files == null) return null;
            File newest = null;
            for (File f : files) {
                if (f.isFile() && (newest == null
                        || f.lastModified() > newest.lastModified())) {
                    newest = f;
                }
            }
            return newest;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String stripSitePaths(String s) {
        String out = s;
        if (config.rootDir != null) {
            out = out.replace(config.rootDir.getAbsolutePath(), "");
            File parent = config.rootDir.getParentFile();
            if (parent != null) {
                out = out.replace(parent.getAbsolutePath(), "");
            }
        }
        if (config.phpDataDir != null) {
            out = out.replace(config.phpDataDir.getAbsolutePath(), "");
        }
        return out;
    }

    /**
     * Last line of this site's php-error.log, with the site's own
     * absolute paths stripped so the diagnostic page shows the error
     * itself, not phone directory layout. Empty when unavailable.
     */
    private String lastPhpErrorLine() {
        try {
            if (config.phpDataDir == null) return "";
            File log = new File(new File(config.phpDataDir, "php"),
                    "php-error.log");
            if (!log.isFile() || log.length() == 0) return "";
            long len = log.length();
            int want = (int) Math.min(len, 8192);
            byte[] buf = new byte[want];
            try (java.io.RandomAccessFile raf =
                    new java.io.RandomAccessFile(log, "r")) {
                raf.seek(len - want);
                raf.readFully(buf);
            }
            String text = new String(buf, StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                String line = lines[i].trim();
                if (line.isEmpty()) continue;
                if (config.rootDir != null) {
                    line = line.replace(
                            config.rootDir.getAbsolutePath(), "");
                    File parent = config.rootDir.getParentFile();
                    if (parent != null) {
                        line = line.replace(parent.getAbsolutePath(), "");
                    }
                }
                if (config.phpDataDir != null) {
                    line = line.replace(
                            config.phpDataDir.getAbsolutePath(), "");
                }
                return line.length() > 300
                        ? line.substring(0, 300) : line;
            }
        } catch (Exception ignored) { }
        return "";
    }

    private static final class HeaderTooLongException extends IOException { }

    private static String readLine(InputStream in, int maxLen) throws IOException {
        return readLine(in, maxLen, 0);
    }

    private static String readLine(InputStream in, int maxLen, long deadlineMs)
            throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) != -1) {
            any = true;
            if (deadlineMs > 0 && (baos.size() & 63) == 0
                    && System.currentTimeMillis() > deadlineMs) {
                throw new IOException("请求头读取超时");
            }
            if (c == '\n') break;
            if (c != '\r') baos.write(c);
            if (baos.size() > maxLen) throw new HeaderTooLongException();
        }
        if (!any && baos.size() == 0) return null;
        return baos.toString("UTF-8");
    }

    private static String sanitizeForLog(String s) {
        if (s == null) return "-";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 300; i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? '?' : c);
        }
        return sb.toString();
    }

    private static String encodePath(String decoded) {
        StringBuilder sb = new StringBuilder();
        String[] segs = decoded.split("/", -1);
        for (int i = 0; i < segs.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(encodePathSegment(segs[i]));
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) break;
                skipped = 1;
            }
            remaining -= skipped;
        }
    }

    static boolean acceptsGzip(Map<String, String> headers) {
        String ae = headers.getOrDefault("accept-encoding", "")
                .toLowerCase(Locale.ROOT);
        if (!ae.contains("gzip")) return false;
        // Respect an explicit gzip;q=0 refusal.
        return !ae.matches(".*gzip\\s*;\\s*q=0(\\.0+)?\\b.*");
    }

    static boolean isCompressible(String contentType) {
        if (contentType == null) return false;
        String ct = contentType.toLowerCase(Locale.ROOT);
        return ct.startsWith("text/") || ct.contains("javascript")
                || ct.contains("json") || ct.contains("xml")
                || ct.contains("svg") || ct.contains("wasm");
    }

    private static String contentTypeOf(List<String[]> headers) {
        for (String[] h : headers) {
            if (h[0].equalsIgnoreCase("Content-Type")) return h[1];
        }
        return "text/html; charset=utf-8";
    }

    static byte[] gzip(byte[] raw) {
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            // Best compression: tunnel bandwidth is the bottleneck,
            // phone CPU is not; smaller payload = faster first paint.
            try (GZIPOutputStream gz = new GZIPOutputStream(buf, 65536) {
                { def.setLevel(java.util.zip.Deflater.BEST_COMPRESSION); }
            }) {
                gz.write(raw);
            }
            return buf.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    /** Bounded in-memory cache of gzipped static assets (path+mtime+len),
        so repeat visits through a slow tunnel skip recompression. */
    private static final java.util.Map<String, byte[]> GZIP_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<String, byte[]>(32, 0.75f, true) {
                        protected boolean removeEldestEntry(
                                java.util.Map.Entry<String, byte[]> e) {
                            return size() > 64;
                        }
                    });

    static byte[] gzipCached(File file, long len, long modified)
            throws IOException {
        String key = file.getAbsolutePath() + "|" + len + "|" + modified;
        byte[] hit = GZIP_CACHE.get(key);
        if (hit != null) return hit;
        byte[] gz = gzip(Files.readAllBytes(file.toPath()));
        if (gz != null) GZIP_CACHE.put(key, gz);
        return gz;
    }

    public static String mimeType(String fileName) {
        String n = fileName.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String ext = dot >= 0 ? n.substring(dot + 1) : "";
        switch (ext) {
            case "html": case "htm": return "text/html; charset=utf-8";
            case "css": return "text/css; charset=utf-8";
            case "js": case "mjs": return "application/javascript; charset=utf-8";
            case "json": return "application/json; charset=utf-8";
            case "xml": return "application/xml; charset=utf-8";
            case "txt": case "md": return "text/plain; charset=utf-8";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "svg": return "image/svg+xml";
            case "ico": return "image/x-icon";
            case "bmp": return "image/bmp";
            case "avif": return "image/avif";
            case "mp4": return "video/mp4";
            case "webm": return "video/webm";
            case "mov": return "video/quicktime";
            case "mp3": return "audio/mpeg";
            case "wav": return "audio/wav";
            case "ogg": return "audio/ogg";
            case "m4a": return "audio/mp4";
            case "pdf": return "application/pdf";
            case "zip": return "application/zip";
            case "gz": return "application/gzip";
            case "tar": return "application/x-tar";
            case "rar": return "application/vnd.rar";
            case "7z": return "application/x-7z-compressed";
            case "doc": return "application/msword";
            case "docx": return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xls": return "application/vnd.ms-excel";
            case "xlsx": return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "ppt": return "application/vnd.ms-powerpoint";
            case "pptx": return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "woff": return "font/woff";
            case "woff2": return "font/woff2";
            case "ttf": return "font/ttf";
            case "otf": return "font/otf";
            case "eot": return "application/vnd.ms-fontobject";
            case "wasm": return "application/wasm";
            case "apk": return "application/vnd.android.package-archive";
            case "csv": return "text/csv; charset=utf-8";
            case "manifest": case "appcache": return "text/cache-manifest; charset=utf-8";
            default: return "application/octet-stream";
        }
    }

    private static String cacheControlFor(String fileName) {
        String n = fileName.toLowerCase(Locale.ROOT);
        if (n.endsWith(".html") || n.endsWith(".htm")) return "no-cache";
        // Fingerprinted assets (app.a1b2c3d4.js) never change in place.
        if (n.matches(".*[._-][0-9a-f]{8,}.*\\.(css|js|png|jpg|jpeg|gif|webp|svg|woff2?)$")) {
            return "public, max-age=31536000, immutable";
        }
        if (n.matches(".*\\.(png|jpg|jpeg|gif|webp|svg|ico|woff|woff2|ttf|otf|mp4|mp3)$")) {
            return "public, max-age=2592000";
        }
        if (n.matches(".*\\.(css|js|mjs|json|xml|txt|md|csv)$")) {
            return "public, max-age=604800, stale-while-revalidate=86400";
        }
        return "public, max-age=3600";
    }

    private static String httpDate(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date(ms));
    }

    private static long parseHttpDate(String s) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.parse(s.trim()).getTime();
    }

    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String encodePathSegment(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0);
    }
}
