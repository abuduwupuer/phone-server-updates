package com.phoneserver.app.core;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Resident php-cgi FastCGI process pool.
 *
 * Instead of cold-starting a php-cgi process for every request (the old
 * CGI mode), a small pool of php-cgi processes stays alive bound to
 * loopback TCP ports in FastCGI server mode (`php-cgi -b 127.0.0.1:PORT`).
 * Each request opens a short FastCGI connection to a free worker; the
 * PHP interpreter, its extensions and (when built in) the OPcache shared
 * memory stay warm between requests.
 *
 * Pure Java: the same code is exercised on a desktop JVM against a host
 * php-cgi binary. Workers are recycled after a request budget or any
 * failure so a leaking/crashed script cannot poison the pool forever.
 */
public final class PhpFastCgi {

    // FastCGI record types
    private static final int FCGI_BEGIN_REQUEST = 1;
    private static final int FCGI_END_REQUEST = 3;
    private static final int FCGI_PARAMS = 4;
    private static final int FCGI_STDIN = 5;
    private static final int FCGI_STDOUT = 6;
    private static final int FCGI_STDERR = 7;
    private static final int FCGI_RESPONDER = 1;
    private static final int REQUEST_ID = 1;
    /** Recycle a worker after this many requests (leak guard). */
    static final int MAX_REQUESTS_PER_WORKER = 500;
    private static final int MAX_STDOUT = 64 * 1024 * 1024;
    private static final int MAX_STDERR = 256 * 1024;

    private PhpFastCgi() { }

    public interface Logger {
        void log(String line);
    }

    private static final class Worker {
        Process process;
        int port;
        int served;
        boolean dead;
    }

    public static final class Pool {
        private final File binary;
        private final File phpIni;
        private final File workDir;
        private final int size;
        private final Logger logger;
        private final BlockingQueue<Worker> idle;
        private final List<Worker> all = new ArrayList<>();
        private volatile boolean closed;

        public Pool(File binary, File phpIni, File workDir, int size,
                    Logger logger) {
            this.binary = binary;
            this.phpIni = phpIni;
            this.workDir = workDir;
            this.size = Math.max(1, Math.min(8, size));
            this.logger = logger != null ? logger : line -> { };
            this.idle = new ArrayBlockingQueue<>(this.size);
        }

        /** Start all workers; returns how many came up. 0 = pool unusable,
            caller should fall back to per-request CGI. */
        public synchronized int start() {
            int ok = 0;
            for (int i = 0; i < size; i++) {
                Worker w = spawn();
                if (w != null) {
                    all.add(w);
                    idle.offer(w);
                    ok++;
                }
            }
            if (ok > 0) {
                logger.log("PHP 常驻进程池已启动（" + ok + " 个进程，"
                        + "页面打开会明显变快）");
            }
            return ok;
        }

        public int size() { return size; }

        /** Live worker ports (external engines point FastCGI here). */
        public java.util.List<Integer> ports() {
            java.util.List<Integer> out = new ArrayList<>();
            synchronized (all) {
                for (Worker w : all) if (!w.dead && w.port > 0) out.add(w.port);
            }
            return out;
        }
        public boolean isClosed() { return closed; }

        private Worker spawn() {
            for (int attempt = 0; attempt < 3; attempt++) {
                int port = freePort();
                if (port <= 0) return null;
                try {
                    List<String> cmd = new ArrayList<>();
                    cmd.add(binary.getAbsolutePath());
                    if (phpIni != null && phpIni.isFile()) {
                        cmd.add("-c");
                        cmd.add(phpIni.getAbsolutePath());
                    }
                    cmd.add("-b");
                    cmd.add("127.0.0.1:" + port);
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    if (workDir != null && workDir.isDirectory()) {
                        pb.directory(workDir);
                    }
                    Map<String, String> env = pb.environment();
                    env.clear();
                    env.put("REDIRECT_STATUS", "200");
                    // We manage the pool ourselves: no forked children,
                    // no self-termination after N requests.
                    env.put("PHP_FCGI_CHILDREN", "0");
                    env.put("SSL_CERT_DIR", "/system/etc/security/cacerts");
                    env.put("PHP_FCGI_MAX_REQUESTS", "0");
                    if (workDir != null) {
                        env.put("HOME", workDir.getAbsolutePath());
                        env.put("TMPDIR",
                                new File(workDir, "php/tmp").getAbsolutePath());
                    }
                    pb.redirectErrorStream(false);
                    Process proc = pb.start();
                    drainQuietly(proc);
                    // Wait until the worker accepts connections.
                    long deadline = System.currentTimeMillis() + 5000;
                    while (System.currentTimeMillis() < deadline) {
                        if (!proc.isAlive()) break;
                        try (Socket probe = new Socket()) {
                            probe.connect(new java.net.InetSocketAddress(
                                    "127.0.0.1", port), 300);
                            Worker w = new Worker();
                            w.process = proc;
                            w.port = port;
                            return w;
                        } catch (IOException notYet) {
                            Thread.sleep(60);
                        }
                    }
                    proc.destroyForcibly();
                } catch (Exception e) {
                    logger.log("PHP 常驻进程启动失败：" + e.getMessage());
                }
            }
            return null;
        }

        private void drainQuietly(Process proc) {
            Thread t = new Thread(() -> {
                try {
                    byte[] buf = new byte[4096];
                    while (proc.getErrorStream().read(buf) >= 0) { }
                } catch (IOException ignored) { }
            }, "php-fcgi-stderr");
            t.setDaemon(true);
            t.start();
            Thread t2 = new Thread(() -> {
                try {
                    byte[] buf = new byte[4096];
                    while (proc.getInputStream().read(buf) >= 0) { }
                } catch (IOException ignored) { }
            }, "php-fcgi-stdout");
            t2.setDaemon(true);
            t2.start();
        }

        private static int freePort() {
            try (ServerSocket ss = new ServerSocket(0, 1,
                    InetAddress.getByName("127.0.0.1"))) {
                return ss.getLocalPort();
            } catch (IOException e) {
                return -1;
            }
        }

        /**
         * Run one request on a pooled worker. Returns null when no worker
         * is available in time (caller may fall back to cold CGI).
         */
        public PhpCgiCore.Result execute(Map<String, String> env,
                                         byte[] requestBody,
                                         long timeoutMs) {
            if (closed) return null;
            Worker w;
            try {
                w = idle.poll(Math.min(10000, Math.max(1000, timeoutMs)),
                        TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            if (w == null) return null;
            boolean recycle = false;
            try {
                if (w.dead || !w.process.isAlive()) {
                    recycle = true;
                    return null;
                }
                PhpCgiCore.Result r = request(w.port, env, requestBody,
                        timeoutMs);
                w.served++;
                if (r.timedOut || w.served >= MAX_REQUESTS_PER_WORKER) {
                    recycle = true;
                }
                return r;
            } catch (IOException e) {
                recycle = true;
                logger.log("PHP 常驻进程出错，已重启该进程：" + e.getMessage());
                return null;
            } finally {
                if (recycle || closed) {
                    retire(w);
                    if (!closed) {
                        Worker fresh = spawn();
                        if (fresh != null) {
                            synchronized (all) {
                                all.remove(w);
                                all.add(fresh);
                            }
                            idle.offer(fresh);
                        }
                    }
                } else {
                    idle.offer(w);
                }
            }
        }

        private void retire(Worker w) {
            w.dead = true;
            try { w.process.destroy(); } catch (Exception ignored) { }
            try {
                if (!w.process.waitFor(800, TimeUnit.MILLISECONDS)) {
                    w.process.destroyForcibly();
                }
            } catch (Exception ignored) {
                try { w.process.destroyForcibly(); } catch (Exception ignored2) { }
            }
        }

        public void close() {
            closed = true;
            List<Worker> copy;
            synchronized (all) {
                copy = new ArrayList<>(all);
                all.clear();
            }
            idle.clear();
            for (Worker w : copy) retire(w);
        }
    }

    /** One FastCGI request/response exchange with a worker on {@code port}. */
    public static PhpCgiCore.Result request(int port, Map<String, String> env,
                                     byte[] requestBody, long timeoutMs)
            throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", port),
                    3000);
            socket.setTcpNoDelay(true);
            return requestStreams(socket.getInputStream(),
                    socket.getOutputStream(), env, requestBody, timeoutMs,
                    ms -> {
                        try { socket.setSoTimeout(ms); }
                        catch (IOException ignored) { }
                    });
        }
    }

    interface TimeoutSetter { void set(int ms); }

    /** Protocol exchange over arbitrary streams (unit-testable without
        sockets; the pool uses TCP loopback on device). */
    public static PhpCgiCore.Result requestStreams(
            java.io.InputStream rawIn, OutputStream out,
            Map<String, String> env, byte[] requestBody, long timeoutMs,
            TimeoutSetter timeoutSetter) throws IOException {
        long deadline = System.currentTimeMillis()
                + Math.max(1000, timeoutMs);
        PhpCgiCore.Result r = new PhpCgiCore.Result();
        try {
            DataInputStream in = new DataInputStream(rawIn);

            // BEGIN_REQUEST: role=responder, flags=0 (close after request)
            byte[] begin = new byte[8];
            begin[1] = FCGI_RESPONDER;
            writeRecord(out, FCGI_BEGIN_REQUEST, begin, 0, begin.length);

            ByteArrayOutputStream params = new ByteArrayOutputStream();
            for (Map.Entry<String, String> e : env.entrySet()) {
                writeNameValue(params, e.getKey(),
                        e.getValue() == null ? "" : e.getValue());
            }
            writeStream(out, FCGI_PARAMS, params.toByteArray());
            writeRecord(out, FCGI_PARAMS, new byte[0], 0, 0);
            if (requestBody != null && requestBody.length > 0) {
                writeStream(out, FCGI_STDIN, requestBody);
            }
            writeRecord(out, FCGI_STDIN, new byte[0], 0, 0);
            out.flush();

            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            boolean[] truncated = {false};
            byte[] header = new byte[8];
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    r.timedOut = true;
                    break;
                }
                if (timeoutSetter != null) {
                    timeoutSetter.set((int) Math.min(remain, 60000));
                }
                int got = readFully(in, header, 8);
                if (got < 8) break; // worker closed the connection
                int type = header[1] & 0xff;
                int contentLen = ((header[4] & 0xff) << 8) | (header[5] & 0xff);
                int padding = header[6] & 0xff;
                byte[] content = new byte[contentLen];
                if (contentLen > 0 && readFully(in, content, contentLen)
                        < contentLen) {
                    break;
                }
                if (padding > 0) {
                    byte[] pad = new byte[padding];
                    readFully(in, pad, padding);
                }
                if (type == FCGI_STDOUT) {
                    appendCapped(stdout, content, MAX_STDOUT, truncated);
                } else if (type == FCGI_STDERR) {
                    appendCapped(stderr, content, MAX_STDERR, null);
                } else if (type == FCGI_END_REQUEST) {
                    if (contentLen >= 4) {
                        r.exitCode = ((content[0] & 0xff) << 24)
                                | ((content[1] & 0xff) << 16)
                                | ((content[2] & 0xff) << 8)
                                | (content[3] & 0xff);
                    }
                    break;
                }
            }
            r.truncated = truncated[0];
            r.stderr = new String(stderr.toByteArray(), StandardCharsets.UTF_8);
            PhpCgiCore.parseCgiOutput(stdout.toByteArray(), r);
            return r;
        } catch (java.net.SocketTimeoutException e) {
            r.timedOut = true;
            return r;
        }
    }

    private static void appendCapped(ByteArrayOutputStream buf, byte[] data,
                                     int cap, boolean[] truncated) {
        if (buf.size() >= cap) {
            if (truncated != null) truncated[0] = true;
            return;
        }
        int keep = Math.min(data.length, cap - buf.size());
        buf.write(data, 0, keep);
        if (keep < data.length && truncated != null) truncated[0] = true;
    }

    private static int readFully(DataInputStream in, byte[] buf, int len)
            throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private static void writeStream(OutputStream out, int type, byte[] data)
            throws IOException {
        int off = 0;
        while (off < data.length) {
            int chunk = Math.min(65535, data.length - off);
            writeRecord(out, type, data, off, chunk);
            off += chunk;
        }
    }

    private static void writeRecord(OutputStream out, int type, byte[] data,
                                    int off, int len) throws IOException {
        int padding = (8 - (len % 8)) % 8;
        byte[] header = new byte[8];
        header[0] = 1; // FCGI_VERSION_1
        header[1] = (byte) type;
        header[2] = (byte) (REQUEST_ID >> 8);
        header[3] = (byte) REQUEST_ID;
        header[4] = (byte) (len >> 8);
        header[5] = (byte) len;
        header[6] = (byte) padding;
        out.write(header);
        if (len > 0) out.write(data, off, len);
        if (padding > 0) out.write(new byte[padding]);
    }

    private static void writeNameValue(ByteArrayOutputStream out, String name,
                                       String value) {
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        byte[] v = value.getBytes(StandardCharsets.UTF_8);
        writeLength(out, n.length);
        writeLength(out, v.length);
        out.write(n, 0, n.length);
        out.write(v, 0, v.length);
    }

    private static void writeLength(ByteArrayOutputStream out, int len) {
        if (len < 128) {
            out.write(len);
        } else {
            out.write(0x80 | (len >> 24));
            out.write(len >> 16);
            out.write(len >> 8);
            out.write(len);
        }
    }

    /** Adaptive pool size from device memory class (MB) and CPU cores. */
    public static int adaptivePoolSize(long memoryClassMb, int cores) {
        int byMem = memoryClassMb <= 0 ? 4
                : memoryClassMb < 128 ? 2
                : memoryClassMb < 256 ? 3
                : memoryClassMb < 512 ? 4 : 6;
        int byCpu = Math.max(2, Math.min(6, cores));
        return Math.max(2, Math.min(byMem, byCpu + 1));
    }
}
