package com.phoneserver.app;

import android.app.ActivityManager;
import android.content.Context;

import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.ErrorCore;
import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.JavaProjectCore;
import com.phoneserver.app.core.MariaDbCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;

import org.tukaani.xz.XZInputStream;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v2.3 Java runtime manager: bundled OpenJDK 17 (Termux build, GPLv2+CE)
 * + Maven 3.9.16 + Valkey (Redis-compatible), all extracted to the
 * app-private dir on first use and executed through
 * /system/bin/linker64 (the system-linker-exec route Termux Play uses;
 * targetSdk 35 apps cannot exec files in their private dir directly).
 *
 * Flow for a Java site: detect -> (build with Maven/Gradle wrapper) ->
 * auto MariaDB database + SQL import -> auto Valkey when needed ->
 * java -jar on a loopback free port -> readiness probe -> HttpServerCore
 * reverse-proxies the public port to it. State is static so the
 * foreground service and UI share one truth. Blocking methods must be
 * called off the main thread.
 */
public final class JavaManager {

    private JavaManager() { }

    public static final String JDK_VERSION = "17.0.21.1";
    public static final int JDK_MAJOR = 17;
    public static final String MAVEN_VERSION = "3.9.16";
    public static final String VALKEY_VERSION = "9.2.2";
    private static final String RUNTIME_STAMP = "jdk" + JDK_VERSION
            + "-maven" + MAVEN_VERSION + "-v1";
    private static final long BUILD_TIMEOUT_MS = 60L * 60 * 1000;
    private static final long READY_TIMEOUT_MS = 180_000;

    public enum Phase {
        IDLE, PREPARING, DETECTING, BUILDING, DATABASE, STARTING,
        RUNNING, FAILED, STOPPED
    }

    private static volatile Phase phase = Phase.IDLE;
    private static volatile String phaseText = "";
    private static volatile String lastError = "";
    private static volatile String currentSiteId = "";
    private static volatile int backendPort = 0;
    private static volatile Process javaProcess;
    private static volatile Process valkeyProcess;
    private static volatile int valkeyPort = 0;
    private static volatile long javaStartedAtMs = 0;
    private static volatile int crashCount = 0;
    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static volatile boolean stopRequested = false;
    private static Thread worker;
    private static volatile JavaProjectCore.ProjectInfo lastInfo;

    // v2.4 multi-service runtime state (gateway + business services).
    static final class ServiceRuntime {
        JavaProjectCore.ServicePlan plan;
        volatile Process process;
        volatile int crashCount;
        volatile long startedAtMs;
        File logFile;
    }
    private static volatile List<ServiceRuntime> services =
            new ArrayList<>();
    private static volatile boolean multiMode = false;

    public static Phase phase() { return phase; }
    public static String phaseText() { return phaseText; }
    public static String lastError() { return lastError; }
    public static boolean isBusy() { return busy.get(); }
    public static boolean isRunning() {
        if (phase != Phase.RUNNING) return false;
        if (multiMode) {
            for (ServiceRuntime sr : services) {
                if ("gateway".equals(sr.plan.role)) {
                    Process p = sr.process;
                    return p != null && p.isAlive();
                }
            }
            for (ServiceRuntime sr : services) {
                Process p = sr.process;
                if (p != null && p.isAlive()) return true;
            }
            return false;
        }
        Process p = javaProcess;
        return p != null && p.isAlive();
    }

    /** Pure-backend landing page HTML, or null when the backend serves pages. */
    public static String landingHtml() {
        JavaProjectCore.ProjectInfo info = lastInfo;
        if (info == null || !info.backendOnly || !isRunning()) return null;
        List<String> lines = new ArrayList<>();
        if (multiMode) {
            for (ServiceRuntime sr : services) {
                Process proc = sr.process;
                lines.add(sr.plan.serviceName
                        + ("gateway".equals(sr.plan.role) ? "（网关入口）" : "（业务服务）")
                        + "：" + (proc != null && proc.isAlive()
                                ? "运行中" : "已退出，正在自动重启"));
            }
        } else {
            lines.add("后端服务：运行中");
        }
        return JavaProjectCore.backendOnlyPageHtml(info.summary, lines,
                JavaProjectCore.apiPathHints(info));
    }
    /** Loopback port of the Java backend, 0 when not ready. */
    public static int backendPort() { return isRunning() ? backendPort : 0; }
    public static String currentSiteId() { return currentSiteId; }
    public static JavaProjectCore.ProjectInfo lastInfo() { return lastInfo; }
    public static boolean valkeyRunning() {
        Process p = valkeyProcess;
        return p != null && p.isAlive();
    }

    /** One plain sentence for the easy home / waiting page. */
    public static String statusSentence() {
        switch (phase) {
            case PREPARING: return "正在准备 Java 运行环境（第一次要解压，约 110MB）…";
            case DETECTING: return "正在看这个 Java 项目需要什么…";
            case BUILDING: return "正在构建 Java 项目，第一次要下载依赖，可能要几分钟到几十分钟，请保持联网和插电…";
            case DATABASE: return "正在给网站准备数据库…";
            case STARTING: return phaseText.isEmpty()
                    ? "Java 网站正在启动，等它准备好…" : phaseText;
            case RUNNING: return multiMode
                    ? "Java 网站正在运行（" + services.size() + " 个服务一起运行）。"
                    : "Java 网站正在运行。";
            case FAILED: return lastError.isEmpty()
                    ? "Java 网站没能启动。" : lastError;
            default: return phaseText;
        }
    }

    // ---- runtime extraction ----------------------------------------------

    public static File runtimeDir(Context ctx) {
        return new File(ctx.getFilesDir(), "java-runtime");
    }
    public static File jdkHome(Context ctx) {
        return new File(runtimeDir(ctx), "jdk17");
    }
    public static File mavenHome(Context ctx) {
        return new File(runtimeDir(ctx), "maven-dist");
    }
    public static boolean runtimeReady(Context ctx) {
        File stamp = new File(runtimeDir(ctx), "stamp.txt");
        try {
            return stamp.isFile()
                    && RUNTIME_STAMP.equals(new String(
                            Files.readAllBytes(stamp.toPath()),
                            StandardCharsets.UTF_8).trim())
                    && new File(jdkHome(ctx), "bin/java").isFile()
                    && new File(mavenHome(ctx), "lib").isDirectory();
        } catch (IOException e) {
            return false;
        }
    }

    /** Extract JDK + Maven from assets when missing/stale. Blocking. */
    public static synchronized String ensureRuntime(Context ctx) {
        if (runtimeReady(ctx)) return null;
        try {
            File base = runtimeDir(ctx);
            File tmp = new File(base.getParentFile(), "java-runtime.tmp");
            deleteTree(tmp);
            tmp.mkdirs();
            extractTarXz(ctx, "jdk/openjdk17-android-arm64.tar.xz", tmp);
            // tar contains jdk-17.0.21.1-arm64/ as top dir
            File extracted = null;
            File[] kids = tmp.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    if (k.isDirectory() && new File(k, "bin/java").isFile()) {
                        extracted = k;
                        break;
                    }
                }
            }
            if (extracted == null) {
                throw new IOException("JDK 解压后没找到 bin/java，安装包可能损坏。");
            }
            File jdkDst = new File(tmp, "jdk17");
            if (!extracted.renameTo(jdkDst)) {
                throw new IOException("JDK 目录整理失败，手机存储可能不足。");
            }
            extractTarXz(ctx, "tools/maven.tar.xz", tmp);
            if (!new File(tmp, "maven-dist/lib").isDirectory()) {
                throw new IOException("Maven 解压后不完整，安装包可能损坏。");
            }
            Files.write(new File(tmp, "stamp.txt").toPath(),
                    RUNTIME_STAMP.getBytes(StandardCharsets.UTF_8));
            deleteTree(base);
            if (!tmp.renameTo(base)) {
                throw new IOException("运行环境落盘失败，手机存储可能不足。");
            }
            AppState.appendLog(ctx, "Java 运行环境已准备好（OpenJDK "
                    + JDK_VERSION + " + Maven " + MAVEN_VERSION + "）");
            return null;
        } catch (Exception e) {
            return ErrorCore.plain("Java 运行环境准备失败", e)
                    + "。检查手机剩余存储（至少留 500MB）后重试。";
        }
    }

    private static void extractTarXz(Context ctx, String asset, File dstDir)
            throws IOException {
        try (InputStream raw = ctx.getAssets().open(asset);
             XZInputStream xz = new XZInputStream(raw)) {
            untar(xz, dstDir);
        }
    }

    /** Minimal ustar reader: regular files + dirs, path-traversal safe. */
    static void untar(InputStream in, File dstDir) throws IOException {
        byte[] header = new byte[512];
        String longName = null;
        String dstPath = dstDir.getCanonicalPath();
        while (true) {
            int read = readFully(in, header);
            if (read < 512) break;
            boolean empty = true;
            for (byte b : header) if (b != 0) { empty = false; break; }
            if (empty) break;
            String name = tarString(header, 0, 100);
            String prefix = tarString(header, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            long size = tarOctal(header, 124, 12);
            char type = (char) header[156];
            if (type == 'L') { // GNU long name
                byte[] buf = new byte[(int) size];
                readFully(in, buf);
                longName = new String(buf, StandardCharsets.UTF_8)
                        .replace("\0", "");
                skipFully(in, pad512(size));
                continue;
            }
            if (longName != null) {
                name = longName;
                longName = null;
            }
            if (type == 'x' || type == 'g') { // pax headers: skip
                skipFully(in, size + pad512(size));
                continue;
            }
            File out = new File(dstDir, name);
            String outPath = out.getCanonicalPath();
            if (!outPath.equals(dstPath)
                    && !outPath.startsWith(dstPath + File.separator)) {
                throw new IOException("压缩包里有不安全的路径：" + name);
            }
            if (type == '5' || name.endsWith("/")) {
                out.mkdirs();
                skipFully(in, size + pad512(size));
            } else if (type == '0' || type == 0) {
                if (out.getParentFile() != null) out.getParentFile().mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    long left = size;
                    byte[] buf = new byte[65536];
                    while (left > 0) {
                        int n = in.read(buf, 0,
                                (int) Math.min(buf.length, left));
                        if (n < 0) throw new IOException("压缩包提前结束");
                        os.write(buf, 0, n);
                        left -= n;
                    }
                }
                int mode = (int) tarOctal(header, 100, 8);
                if ((mode & 0111) != 0) out.setExecutable(true, false);
                skipFully(in, pad512(size));
            } else {
                // symlinks/hardlinks/devices: skip content, never create
                skipFully(in, size + pad512(size));
            }
        }
    }

    private static long pad512(long size) {
        return (512 - (size % 512)) % 512;
    }

    private static int readFully(InputStream in, byte[] buf)
            throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private static void skipFully(InputStream in, long bytes)
            throws IOException {
        long left = bytes;
        byte[] buf = new byte[65536];
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) break;
            left -= n;
        }
    }

    private static String tarString(byte[] h, int off, int len) {
        int end = off;
        while (end < off + len && h[end] != 0) end++;
        return new String(h, off, end - off, StandardCharsets.UTF_8);
    }

    private static long tarOctal(byte[] h, int off, int len) {
        String s = tarString(h, off, len).trim();
        if (s.isEmpty()) return 0;
        try {
            return Long.parseLong(s, 8);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }

    // ---- process helpers ---------------------------------------------------

    /** Command prefix that runs a JDK tool through the system linker. */
    static List<String> javaCmd(Context ctx, String tool) {
        List<String> cmd = new ArrayList<>();
        cmd.add("/system/bin/linker64");
        cmd.add(new File(jdkHome(ctx), "bin/" + tool).getAbsolutePath());
        return cmd;
    }

    private static Map<String, String> baseEnv(Context ctx, File siteDataDir) {
        Map<String, String> env = new java.util.LinkedHashMap<>();
        File home = new File(runtimeDir(ctx), "home");
        File tmp = new File(runtimeDir(ctx), "tmp");
        home.mkdirs();
        tmp.mkdirs();
        env.put("JAVA_HOME", jdkHome(ctx).getAbsolutePath());
        env.put("HOME", home.getAbsolutePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        env.put("PATH", new File(jdkHome(ctx), "bin").getAbsolutePath()
                + ":/system/bin:/system/xbin");
        env.put("LANG", "C.UTF-8");
        if (siteDataDir != null) siteDataDir.mkdirs();
        return env;
    }

    private static List<String> jvmSystemProps(Context ctx) {
        List<String> args = new ArrayList<>();
        args.add("-Djava.awt.headless=true");
        args.add("-Dfile.encoding=UTF-8");
        args.add("-Duser.home="
                + new File(runtimeDir(ctx), "home").getAbsolutePath());
        args.add("-Djava.io.tmpdir="
                + new File(runtimeDir(ctx), "tmp").getAbsolutePath());
        args.add("-Duser.timezone="
                + java.util.TimeZone.getDefault().getID());
        return args;
    }

    /** Run a process, stream output to a log file, hard timeout. */
    private static int runLogged(List<String> cmd, Map<String, String> env,
                                 File workDir, File logFile,
                                 long timeoutMs, String tag)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (workDir != null) pb.directory(workDir);
        if (env != null) pb.environment().putAll(env);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(),
                            StandardCharsets.UTF_8));
                 OutputStream os = new FileOutputStream(logFile, true)) {
                String line;
                while ((line = br.readLine()) != null) {
                    os.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } catch (IOException ignored) { }
        }, tag);
        reader.setDaemon(true);
        reader.start();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (proc.isAlive()) {
            if (stopRequested) {
                proc.destroyForcibly();
                throw new IOException("已取消。");
            }
            if (System.currentTimeMillis() > deadline) {
                proc.destroyForcibly();
                throw new IOException("超时（" + (timeoutMs / 60000)
                        + " 分钟），已停掉。网络慢时依赖下载会很久，"
                        + "换个下载源或连 Wi-Fi 再试。");
            }
            Thread.sleep(500);
        }
        reader.join(3000);
        return proc.exitValue();
    }

    private static String tail(File f, int maxChars) {
        // Read only the file tail: logs grow unbounded, and
        // readAllBytes on a huge log OOMs (Error, which
        // catch (Exception) cannot stop) and kills the process.
        try {
            if (!f.isFile()) return "";
            long len = f.length();
            int want = (int) Math.min(len,
                    Math.max(1024, maxChars * 4L));
            byte[] buf = new byte[want];
            try (java.io.RandomAccessFile raf =
                    new java.io.RandomAccessFile(f, "r")) {
                raf.seek(len - want);
                raf.readFully(buf);
            }
            String s = new String(buf, StandardCharsets.UTF_8);
            return s.length() > maxChars
                    ? s.substring(s.length() - maxChars) : s;
        } catch (Throwable e) {
            return "";
        }
    }

    public static String logTail(Context ctx, SiteStore.Site site) {
        File log = new File(site.dataDir, "java.log");
        File build = new File(site.dataDir, "java-build.log");
        StringBuilder sb = new StringBuilder();
        String b = tail(build, 6000);
        if (!b.isEmpty()) sb.append("【构建记录】\n").append(b).append("\n");
        String r = tail(log, 6000);
        if (!r.isEmpty()) sb.append("【运行记录】\n").append(r);
        for (ServiceRuntime sr : services) {
            String t = tail(sr.logFile, 4000);
            if (!t.isEmpty()) {
                sb.append("\n【").append(sr.plan.serviceName)
                        .append(" 记录】\n").append(t);
            }
        }
        return sb.toString();
    }

    private static String diagnose(String log, String fallback) {
        List<JavaProjectCore.Diagnosis> list =
                JavaProjectCore.translateLog(log);
        if (list.isEmpty()) return fallback;
        JavaProjectCore.Diagnosis d = list.get(0);
        return d.title + "：" + d.cause + " 下一步：" + d.nextStep;
    }

    // ---- Valkey (Redis-compatible) -----------------------------------------

    public static synchronized String startValkey(Context ctx, File dataDir) {
        if (valkeyRunning()) return null;
        try {
            File bin = V2Manager.nativeBin(ctx, "libvalkey.so");
            if (bin == null || !bin.isFile()) {
                return "这台手机没有内置缓存组件（只支持 64 位 ARM）。";
            }
            File dir = new File(ctx.getFilesDir(), "valkey");
            dir.mkdirs();
            int port = freePort(16379);
            List<String> cmd = new ArrayList<>();
            cmd.add(bin.getAbsolutePath());
            cmd.add("--bind"); cmd.add("127.0.0.1");
            cmd.add("--port"); cmd.add(String.valueOf(port));
            cmd.add("--protected-mode"); cmd.add("yes");
            cmd.add("--dir"); cmd.add(dir.getAbsolutePath());
            cmd.add("--dbfilename"); cmd.add("dump.rdb");
            cmd.add("--save"); cmd.add("60"); cmd.add("1");
            cmd.add("--appendonly"); cmd.add("no");
            cmd.add("--maxmemory"); cmd.add("128mb");
            cmd.add("--maxmemory-policy"); cmd.add("allkeys-lru");
            cmd.add("--io-threads"); cmd.add("1");
            cmd.add("--daemonize"); cmd.add("no");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(new File(dir, "valkey.log"));
            valkeyProcess = pb.start();
            valkeyPort = port;
            long deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline) {
                if (!valkeyProcess.isAlive()) {
                    return "缓存服务启动失败，看工具页 Java 记录。";
                }
                if (tcpOpen(port)) {
                    AppState.appendLog(ctx, "缓存服务（Valkey "
                            + VALKEY_VERSION + "，Redis 兼容）已启动，端口 "
                            + port);
                    return null;
                }
                Thread.sleep(300);
            }
            return "缓存服务启动超时。";
        } catch (Exception e) {
            return ErrorCore.plain("缓存服务启动失败", e);
        }
    }

    public static synchronized void stopValkey() {
        Process p = valkeyProcess;
        if (p != null) {
            p.destroy();
            valkeyProcess = null;
            valkeyPort = 0;
        }
    }

    // ---- main flow -----------------------------------------------------------

    /**
     * Start (building first when needed) the Java site asynchronously.
     * Progress is visible through phase()/statusSentence(); the HTTP
     * layer shows a waiting page until backendPort() becomes ready.
     */
    public static void startAsync(Context ctx, SiteStore store,
                                  SiteStore.Site site) {
        if (isRunning() && site.id.equals(currentSiteId)) return;
        if (!busy.compareAndSet(false, true)) return;
        stopRequested = false;
        currentSiteId = site.id;
        lastError = "";
        final Context appCtx = ctx.getApplicationContext();
        worker = new Thread(() -> {
            try {
                runFlow(appCtx, store, site);
            } catch (Exception e) {
                fail(appCtx, ErrorCore.plain("Java 网站启动失败", e));
            } finally {
                busy.set(false);
            }
        }, "java-site");
        worker.setDaemon(true);
        worker.start();
    }

    public static void stop() {
        stopRequested = true;
        Process p = javaProcess;
        if (p != null) {
            p.destroy();
            javaProcess = null;
        }
        for (ServiceRuntime sr : services) {
            Process sp = sr.process;
            if (sp != null) sp.destroy();
            sr.process = null;
        }
        services = new ArrayList<>();
        multiMode = false;
        stopValkey();
        backendPort = 0;
        if (phase == Phase.RUNNING || phase == Phase.STARTING) {
            phase = Phase.STOPPED;
        }
    }

    public static void cancel() {
        stop();
        Thread w = worker;
        if (w != null) w.interrupt();
    }

    private static void fail(Context ctx, String msg) {
        phase = Phase.FAILED;
        lastError = msg;
        backendPort = 0;
        AppState.appendLog(ctx, "Java 网站启动失败：" + msg);
    }

    private static void runFlow(Context ctx, SiteStore store,
                                SiteStore.Site site) throws Exception {
        phase = Phase.PREPARING;
        phaseText = statusSentence();
        String err = ensureRuntime(ctx);
        if (err != null) { fail(ctx, err); return; }
        if (stopRequested) return;

        phase = Phase.DETECTING;
        JavaProjectCore.DetectOptions detectOpt =
                new JavaProjectCore.DetectOptions();
        detectOpt.bundledJdkMajor = JDK_MAJOR;
        JavaProjectCore.ProjectInfo info =
                JavaProjectCore.detect(site.filesDir, detectOpt);
        lastInfo = info;
        AppState.appendLog(ctx, "Java 项目识别：" + info.summary);
        for (String risk : info.risks) {
            AppState.appendLog(ctx, "提醒：" + risk);
        }
        if (JavaProjectCore.KIND_NOT_JAVA.equals(info.kind)) {
            fail(ctx, "没识别出 Java 项目结构（缺 pom.xml / build.gradle"
                    + " / 可运行 jar）。确认 zip 里是完整源码。");
            return;
        }
        if (info.javaTooNew) {
            // Build would burn minutes of downloads before failing; stop now.
            fail(ctx, info.javaTooNewText);
            return;
        }
        SiteConfig siteCfg = SiteConfig.load(store.siteDirOf(site));

        // Build when needed (or forced rebuild flag file from UI).
        File jar = null;
        File rebuildFlag = new File(site.dataDir, "java-rebuild.flag");
        boolean forceRebuild = rebuildFlag.isFile();
        if (forceRebuild) rebuildFlag.delete();
        if (!forceRebuild && info.runnableJarRel != null
                && !info.needsBuild && !info.multiService) {
            jar = new File(site.filesDir, info.runnableJarRel);
        } else if (!forceRebuild && info.multiService) {
            // Skip the build only when every service jar already exists.
            boolean allPresent = true;
            for (JavaProjectCore.ModuleInfo mi
                    : JavaProjectCore.runnableModules(info)) {
                if (JavaProjectCore.findBuiltJarForModule(info, mi) == null) {
                    allPresent = false;
                    break;
                }
            }
            if (allPresent) jar = JavaProjectCore.findBuiltJar(info);
        } else if (!forceRebuild) {
            jar = JavaProjectCore.findBuiltJar(info);
        }
        if (jar == null || forceRebuild) {
            phase = Phase.BUILDING;
            jar = build(ctx, site, siteCfg, info);
            if (jar == null) return; // fail() already called
        }
        if (stopRequested) return;

        // Database: auto MariaDB + create db/user + import SQL once.
        String dbName = "";
        String dbUser = "";
        String dbPass = "";
        if (info.needsMysql) {
            phase = Phase.DATABASE;
            String[] db = setupDatabase(ctx, site, info);
            if (db == null) return;
            dbName = db[0]; dbUser = db[1]; dbPass = db[2];
        }
        int redisPort = 0;
        if (info.needsRedis) {
            String vErr = startValkey(ctx, site.dataDir);
            if (vErr != null) {
                AppState.appendLog(ctx, vErr
                        + " 项目可能因此起不来或部分功能不可用。");
            } else {
                redisPort = valkeyPort;
            }
        }
        if (stopRequested) return;

        if (info.multiService) {
            phase = Phase.STARTING;
            runMulti(ctx, site, siteCfg, info,
                    dbName, dbUser, dbPass, redisPort);
            return;
        }

        // Run with crash-restart backoff.
        phase = Phase.STARTING;
        int port = freePort(18080);
        backendPort = 0;
        while (!stopRequested) {
            long started = System.currentTimeMillis();
            boolean ready = launchOnce(ctx, site, siteCfg, info, jar, port,
                    dbName, dbUser, dbPass, redisPort);
            if (ready) {
                phase = Phase.RUNNING;
                backendPort = port;
                javaStartedAtMs = started;
                AppState.appendLog(ctx, "Java 网站已启动，本机端口 " + port
                        + "，对外网址走服务器页显示的地址。");
                // Wait for exit (watchdog).
                Process p = javaProcess;
                if (p != null) p.waitFor();
                backendPort = 0;
                if (stopRequested) break;
                long uptime = System.currentTimeMillis() - started;
                crashCount = JavaProjectCore.RestartPolicy
                        .nextCrashCount(crashCount, uptime);
                if (!JavaProjectCore.RestartPolicy
                        .shouldRestart(crashCount, uptime)) {
                    fail(ctx, diagnose(tail(new File(site.dataDir,
                                    "java.log"), 65536),
                            "Java 网站反复退出，已停止自动重启。"
                            + "去工具页看 Java 记录，或点重新构建。"));
                    return;
                }
                phase = Phase.STARTING;
                long delay = JavaProjectCore.RestartPolicy
                        .backoffDelayMs(crashCount);
                AppState.appendLog(ctx, "Java 网站退出了，"
                        + (delay / 1000) + " 秒后自动重启（第 "
                        + crashCount + " 次）。");
                Thread.sleep(delay);
            } else {
                return; // fail() already called in launchOnce
            }
        }
        phase = Phase.STOPPED;
    }

    private static File build(Context ctx, SiteStore.Site site,
                              SiteConfig siteCfg,
                              JavaProjectCore.ProjectInfo info)
            throws Exception {
        File buildLog = new File(site.dataDir, "java-build.log");
        site.dataDir.mkdirs();
        Files.write(buildLog.toPath(), ("开始构建 " + info.summary + "\n")
                .getBytes(StandardCharsets.UTF_8));
        JavaProjectCore.BuildOptions opt =
                new JavaProjectCore.BuildOptions();
        opt.javaHome = jdkHome(ctx).getAbsolutePath();
        opt.mirror = siteCfg.javaMirror;
        opt.localRepoDir = new File(runtimeDir(ctx), "m2");
        opt.settingsFile = new File(runtimeDir(ctx), "settings.xml");
        opt.skipTests = true;
        List<String> cmd;
        Map<String, String> env = baseEnv(ctx, site.dataDir);
        if (JavaProjectCore.TOOL_GRADLE.equals(info.buildTool)) {
            File wrapperJar = new File(info.projectRoot,
                    "gradle/wrapper/gradle-wrapper.jar");
            if (!wrapperJar.isFile()) {
                fail(ctx, "这个 Gradle 项目没有自带 gradlew，APP 还没内置"
                        + " Gradle 本体。把 gradle/wrapper 一起打包，"
                        + "或改用 Maven 项目 / 直接上传打好的 jar。");
                return null;
            }
            cmd = javaCmd(ctx, "java");
            cmd.addAll(jvmSystemProps(ctx));
            cmd.add("-cp");
            cmd.add(wrapperJar.getAbsolutePath());
            cmd.add("org.gradle.wrapper.GradleWrapperMain");
            cmd.add("--no-daemon");
            cmd.add("--console=plain");
            JavaProjectCore.BuildPlan gPlan =
                    JavaProjectCore.buildPlan(info, opt);
            boolean pastGradle = false;
            for (String arg : gPlan.command) {
                if (!pastGradle) {
                    if (arg.contains("bootJar") || arg.equals("jar")) {
                        pastGradle = true;
                    } else {
                        continue;
                    }
                }
                cmd.add(arg);
            }
            if (!pastGradle) {
                cmd.add("bootJar");
                cmd.add("-x");
                cmd.add("test");
            }
            for (String note : gPlan.notes) AppState.appendLog(ctx, note);
            env.put("GRADLE_USER_HOME",
                    new File(runtimeDir(ctx), "gradle").getAbsolutePath());
        } else {
            JavaProjectCore.BuildPlan plan =
                    JavaProjectCore.buildPlan(info, opt);
            if (plan.settingsXmlContent != null
                    && plan.settingsFile != null) {
                if (plan.settingsFile.getParentFile() != null) {
                    plan.settingsFile.getParentFile().mkdirs();
                }
                Files.write(plan.settingsFile.toPath(),
                        plan.settingsXmlContent
                                .getBytes(StandardCharsets.UTF_8));
            }
            // Replace the mvn script invocation with a direct java
            // launcher call (no shell script exec on Android).
            cmd = javaCmd(ctx, "java");
            cmd.addAll(jvmSystemProps(ctx));
            cmd.add("-Dmaven.home=" + mavenHome(ctx).getAbsolutePath());
            cmd.add("-Dmaven.multiModuleProjectDirectory="
                    + info.projectRoot.getAbsolutePath());
            cmd.add("-Dclassworlds.conf=" + new File(mavenHome(ctx),
                    "bin/m2.conf").getAbsolutePath());
            File classworlds = findClassworldsJar(ctx);
            if (classworlds == null) {
                fail(ctx, "内置 Maven 不完整，重新打开 APP 再试。");
                return null;
            }
            cmd.add("-cp");
            cmd.add(classworlds.getAbsolutePath());
            cmd.add("org.codehaus.plexus.classworlds.launcher.Launcher");
            // plan.command starts with the mvn executable placeholder;
            // append the rest of the arguments.
            for (int i = 1; i < plan.command.size(); i++) {
                cmd.add(plan.command.get(i));
            }
            env.putAll(plan.env);
            for (String note : plan.notes) {
                AppState.appendLog(ctx, note);
            }
        }
        // Extra build args from advanced settings (whitespace split,
        // no shell, so no injection surface beyond Maven flags).
        if (siteCfg.javaBuildArgs != null
                && !siteCfg.javaBuildArgs.trim().isEmpty()) {
            for (String a : siteCfg.javaBuildArgs.trim().split("\\s+")) {
                if (!a.isEmpty()) cmd.add(a);
            }
        }
        AppState.appendLog(ctx, "开始构建 Java 项目（第一次要下载依赖，"
                + "可能几分钟到几十分钟，保持联网插电）。");
        int exit = runLogged(cmd, env, info.projectRoot, buildLog,
                BUILD_TIMEOUT_MS, "java-build");
        if (exit != 0) {
            fail(ctx, diagnose(tail(buildLog, 262144),
                    "构建失败（退出码 " + exit + "）。去工具页看 Java"
                    + " 构建记录最后几行，或换个下载源重试。"));
            return null;
        }
        if (info.multiService) {
            List<String> missing = new ArrayList<>();
            File entryJar = null;
            for (JavaProjectCore.ModuleInfo mi
                    : JavaProjectCore.runnableModules(info)) {
                File mj = JavaProjectCore.findBuiltJarForModule(info, mi);
                if (mj == null) {
                    missing.add(mi.serviceName + "（" + mi.relativePath + "）");
                } else {
                    AppState.appendLog(ctx, "构建完成：" + mi.serviceName
                            + " -> " + mj.getName());
                    if (entryJar == null) entryJar = mj;
                }
            }
            if (!missing.isEmpty()) {
                fail(ctx, "构建完了，但这些服务没打出可运行的 jar："
                        + String.join("、", missing)
                        + "。它们可能不是 Spring Boot 可执行包，"
                        + "去工具页看构建记录。");
                return null;
            }
            return entryJar;
        }
        File jar = JavaProjectCore.findBuiltJar(info);
        if (jar == null) {
            fail(ctx, "构建完了但没找到可运行的 jar。项目可能不是"
                    + " Spring Boot 可执行包，或启动模块识别错了；"
                    + "去工具页看构建记录。");
            return null;
        }
        AppState.appendLog(ctx, "构建完成：" + jar.getName());
        return jar;
    }

    private static File findClassworldsJar(Context ctx) {
        File boot = new File(mavenHome(ctx), "boot");
        File[] files = boot.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.getName().startsWith("plexus-classworlds")
                        && f.getName().endsWith(".jar")) return f;
            }
        }
        File lib = new File(mavenHome(ctx), "lib");
        files = lib.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.getName().startsWith("plexus-classworlds")
                        && f.getName().endsWith(".jar")) return f;
            }
        }
        return null;
    }

    /** Returns {dbName, user, password} or null after fail(). */
    private static String[] setupDatabase(Context ctx, SiteStore.Site site,
                                          JavaProjectCore.ProjectInfo info)
            throws Exception {
        String err = V2Manager.startMaria(ctx);
        if (err != null) {
            fail(ctx, "数据库启动失败：" + err);
            return null;
        }
        String dbName = "";
        for (JavaProjectCore.ModuleInfo mi
                : JavaProjectCore.runnableModules(info)) {
            if (!mi.config.databaseName.isEmpty()) {
                dbName = mi.config.databaseName;
                break;
            }
        }
        if (dbName.isEmpty()) dbName = info.config.databaseName;
        if (dbName == null || !dbName.matches("[A-Za-z0-9_]{1,64}")) {
            dbName = EasyCore.autoDbName(site.id, site.name);
        }
        Map<String, String> env = DbCore.parseEnv(
                SecureStore.get(ctx, SecureStore.siteEnvKey(site.id)));
        String pw = env.getOrDefault("DB_PASS", "");
        if (!pw.matches("[A-Za-z0-9]{8,}")) {
            pw = MariaDbCore.generatePassword(20);
        }
        V2Manager.mariaQuery(ctx,
                MariaDbCore.createDatabaseSql(dbName, dbName, pw));
        // Import project SQL once (only when the db has no tables yet).
        String tables = V2Manager.mariaQuery(ctx,
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema='" + dbName + "'");
        boolean empty = tables == null || tables.trim().equals("0")
                || tables.contains("\n0");
        if (empty && !info.sqlFiles.isEmpty()) {
            for (String rel : info.sqlFiles) {
                File sql = new File(site.filesDir, rel);
                if (!sql.isFile() || sql.length() > 200L * 1024 * 1024) {
                    continue;
                }
                try {
                    String imp = V2Manager.mariaImport(ctx, dbName, sql);
                    AppState.appendLog(ctx, "已导入数据库脚本 " + rel
                            + (imp == null ? "" : "：" + imp));
                } catch (Exception e) {
                    AppState.appendLog(ctx, "导入 " + rel + " 失败：" + e + "（继续启动，网站可能"
                            + "因缺表报错）");
                }
            }
        }
        // Persist connection for reuse / install pages.
        env.put("DB_HOST", "127.0.0.1");
        env.put("DB_PORT", String.valueOf(MariaDbCore.DEFAULT_PORT));
        env.put("DB_NAME", dbName);
        env.put("DB_USER", dbName);
        env.put("DB_PASS", pw);
        SecureStore.put(ctx, SecureStore.siteEnvKey(site.id),
                DbCore.serializeEnv(env));
        AppState.appendLog(ctx, "数据库已准备好：" + dbName
                + "（账号同名，密码已加密保存）");
        return new String[]{dbName, dbName, pw};
    }

    // ---- v2.4 multi-service orchestration ---------------------------------
    // Business services first (concurrently), gateway last; each JVM has
    // its own port/heap/log; a crashed service restarts alone on the same
    // port; stop() destroys every process. Nacos/Seata are disabled by
    // the core plan and services reach each other over loopback.

    private static void runMulti(Context ctx, SiteStore.Site site,
            SiteConfig siteCfg, JavaProjectCore.ProjectInfo info,
            String dbName, String dbUser, String dbPass, int redisPort)
            throws Exception {
        JavaProjectCore.MultiOptions opt = new JavaProjectCore.MultiOptions();
        opt.deviceRamMb = deviceRamMb(ctx);
        opt.mysqlDatabase = dbName;
        opt.mysqlUsername = dbUser;
        opt.mysqlPassword = dbPass;
        opt.redisPort = redisPort;
        for (JavaProjectCore.ModuleInfo mi
                : JavaProjectCore.runnableModules(info)) {
            opt.freePorts.add(freePort(18080 + opt.freePorts.size() * 7));
            File jar = JavaProjectCore.findBuiltJarForModule(info, mi);
            if (jar != null) opt.jarsByModule.put(mi.relativePath, jar);
        }
        List<JavaProjectCore.ServicePlan> plans =
                JavaProjectCore.multiServicePlan(info, opt);
        List<ServiceRuntime> runtimes = new ArrayList<>();
        site.dataDir.mkdirs();
        for (JavaProjectCore.ServicePlan sp : plans) {
            ServiceRuntime sr = new ServiceRuntime();
            sr.plan = sp;
            sr.logFile = new File(site.dataDir,
                    "java-" + sp.serviceName.replaceAll("[^A-Za-z0-9_.-]", "_")
                            + ".log");
            runtimes.add(sr);
            for (String note : sp.notes) AppState.appendLog(ctx, note);
            AppState.appendLog(ctx, "服务 " + sp.serviceName
                    + ("gateway".equals(sp.role) ? "（网关）" : "")
                    + "：本机端口 " + sp.port + "，内存上限 " + sp.heapMb + "MB");
        }
        services = runtimes;
        multiMode = true;
        JavaProjectCore.ServicePlan entry =
                JavaProjectCore.entryPlan(plans);
        backendPort = 0;

        // Start business services, wait for each, gateway last.
        for (ServiceRuntime sr : runtimes) {
            if (stopRequested) { stopAllServices(); return; }
            phaseText = "正在启动服务 " + sr.plan.serviceName + "（"
                    + (sr.plan.startOrder + 1) + "/" + runtimes.size() + "）…";
            if (!launchService(ctx, site, siteCfg, info, sr)) {
                stopAllServices();
                return; // fail() already called
            }
        }
        phase = Phase.RUNNING;
        phaseText = "";
        backendPort = entry != null ? entry.port : 0;
        AppState.appendLog(ctx, "全部 " + runtimes.size()
                + " 个 Java 服务已启动，入口本机端口 " + backendPort
                + "，对外网址走服务器页显示的地址。");

        // Watchdog: restart a crashed service alone, same port.
        while (!stopRequested) {
            Thread.sleep(2000);
            for (ServiceRuntime sr : runtimes) {
                if (stopRequested) break;
                Process proc = sr.process;
                if (proc != null && proc.isAlive()) continue;
                long uptime = System.currentTimeMillis() - sr.startedAtMs;
                sr.crashCount = JavaProjectCore.RestartPolicy
                        .nextCrashCount(sr.crashCount, uptime);
                if (!JavaProjectCore.RestartPolicy
                        .shouldRestart(sr.crashCount, uptime)) {
                    fail(ctx, "服务 " + sr.plan.serviceName + " 反复退出，"
                            + diagnose(tail(sr.logFile, 65536),
                                    "已停止自动重启。去工具页看该服务记录。"));
                    stopAllServices();
                    return;
                }
                long delay = JavaProjectCore.RestartPolicy
                        .backoffDelayMs(sr.crashCount);
                AppState.appendLog(ctx, "服务 " + sr.plan.serviceName
                        + " 退出了，" + (delay / 1000) + " 秒后自动重启（第 "
                        + sr.crashCount + " 次），其它服务不受影响。");
                Thread.sleep(delay);
                if (stopRequested) break;
                launchService(ctx, site, siteCfg, info, sr);
            }
        }
        phase = Phase.STOPPED;
    }

    private static void stopAllServices() {
        for (ServiceRuntime sr : services) {
            Process p = sr.process;
            if (p != null) p.destroy();
            sr.process = null;
        }
        backendPort = 0;
    }

    /** Launch one service and wait for readiness. False after fail(). */
    private static boolean launchService(Context ctx, SiteStore.Site site,
            SiteConfig siteCfg, JavaProjectCore.ProjectInfo info,
            ServiceRuntime sr) throws Exception {
        JavaProjectCore.ServicePlan sp = sr.plan;
        if (sp.jarFile == null || !sp.jarFile.isFile()) {
            fail(ctx, "服务 " + sp.serviceName + " 的 jar 不存在，"
                    + "点重新构建再试。");
            return false;
        }
        List<String> cmd = new ArrayList<>();
        cmd.add("/system/bin/linker64");
        cmd.add(new File(jdkHome(ctx), "bin/java").getAbsolutePath());
        cmd.addAll(jvmSystemProps(ctx));
        cmd.add("-Xms" + Math.max(64, sp.heapMb / 4) + "m");
        cmd.add("-Xmx" + sp.heapMb + "m");
        cmd.add("-XX:+UseSerialGC");
        cmd.add("-Dfile.encoding=UTF-8");
        cmd.addAll(sp.systemProps);
        if (siteCfg.javaJvmArgs != null
                && !siteCfg.javaJvmArgs.trim().isEmpty()) {
            for (String a : siteCfg.javaJvmArgs.trim().split("\\s+")) {
                if (!a.isEmpty()) cmd.add(a);
            }
        }
        cmd.add("-jar");
        cmd.add(sp.jarFile.getAbsolutePath());
        Map<String, String> env = baseEnv(ctx, site.dataDir);
        env.putAll(sp.env);
        Map<String, String> userEnv = DbCore.parseEnv(
                SecureStore.get(ctx, SecureStore.siteEnvKey(site.id)));
        for (Map.Entry<String, String> e : userEnv.entrySet()) {
            if (!e.getKey().startsWith("DB_")
                    && !env.containsKey(e.getKey())) {
                env.put(e.getKey(), e.getValue());
            }
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(info.projectRoot != null ? info.projectRoot
                : site.filesDir);
        pb.environment().putAll(env);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(sr.logFile));
        sr.startedAtMs = System.currentTimeMillis();
        sr.process = pb.start();
        final Process proc = sr.process;
        JavaProjectCore.ReadinessChecker checker =
                new JavaProjectCore.ReadinessChecker(
                        System.currentTimeMillis(), READY_TIMEOUT_MS);
        while (!stopRequested) {
            final int p = sp.port;
            final String health = sp.healthPath;
            JavaProjectCore.Readiness state = checker.poll(
                    System.currentTimeMillis(),
                    new JavaProjectCore.Probe() {
                        public boolean processAlive() { return proc.isAlive(); }
                        public boolean portOpen() { return tcpOpen(p); }
                        public int httpStatus() {
                            return httpStatusProbe(p, health);
                        }
                    });
            if (state == JavaProjectCore.Readiness.READY) {
                AppState.appendLog(ctx, "服务 " + sp.serviceName + " 已就绪。");
                return true;
            }
            if (state == JavaProjectCore.Readiness.FAILED_PROCESS_EXITED) {
                fail(ctx, "服务 " + sp.serviceName + " 启动后马上退出了。"
                        + diagnose(tail(sr.logFile, 262144),
                                "去工具页看该服务记录最后几行。"));
                return false;
            }
            if (state == JavaProjectCore.Readiness.TIMEOUT) {
                proc.destroyForcibly();
                fail(ctx, "服务 " + sp.serviceName
                        + " 启动超时（3 分钟还没准备好）。"
                        + diagnose(tail(sr.logFile, 262144),
                                "去工具页看该服务记录，或重新构建。"));
                return false;
            }
            Thread.sleep(Math.max(300,
                    checker.nextPollDelayMs(System.currentTimeMillis())));
        }
        proc.destroy();
        return false;
    }

    private static boolean launchOnce(Context ctx, SiteStore.Site site,
                                      SiteConfig siteCfg,
                                      JavaProjectCore.ProjectInfo info,
                                      File jar, int port,
                                      String dbName, String dbUser,
                                      String dbPass, int redisPort)
            throws Exception {
        JavaProjectCore.RunOptions opt = new JavaProjectCore.RunOptions();
        opt.javaExecutable = new File(jdkHome(ctx), "bin/java")
                .getAbsolutePath();
        opt.jarFile = jar;
        opt.port = port;
        opt.deviceRamMb = deviceRamMb(ctx);
        opt.mysqlDatabase = dbName;
        opt.mysqlUsername = dbUser;
        opt.mysqlPassword = dbPass;
        opt.redisPort = redisPort;
        opt.logFile = new File(site.dataDir, "java.log");
        if (siteCfg.javaJvmArgs != null
                && !siteCfg.javaJvmArgs.trim().isEmpty()) {
            for (String a : siteCfg.javaJvmArgs.trim().split("\\s+")) {
                if (!a.isEmpty()) opt.extraJvmArgs.add(a);
            }
        }
        JavaProjectCore.RunPlan plan = JavaProjectCore.runPlan(info, opt);
        for (String note : plan.notes) AppState.appendLog(ctx, note);
        // plan.command[0] is bin/java; run it through linker64.
        List<String> cmd = new ArrayList<>();
        cmd.add("/system/bin/linker64");
        cmd.addAll(plan.command);
        // Insert system props right after the java executable.
        cmd.addAll(2, jvmSystemProps(ctx));
        Map<String, String> env = baseEnv(ctx, site.dataDir);
        env.putAll(plan.env);
        // User env from advanced settings (site env store), minus the
        // DB_* keys we manage ourselves.
        Map<String, String> userEnv = DbCore.parseEnv(
                SecureStore.get(ctx, SecureStore.siteEnvKey(site.id)));
        for (Map.Entry<String, String> e : userEnv.entrySet()) {
            if (!e.getKey().startsWith("DB_")
                    && !env.containsKey(e.getKey())) {
                env.put(e.getKey(), e.getValue());
            }
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(plan.workingDir != null ? plan.workingDir
                : site.filesDir);
        pb.environment().putAll(env);
        pb.redirectErrorStream(true);
        File logFile = new File(site.dataDir, "java.log");
        site.dataDir.mkdirs();
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile));
        javaProcess = pb.start();
        final Process proc = javaProcess;
        JavaProjectCore.ReadinessChecker checker =
                new JavaProjectCore.ReadinessChecker(
                        System.currentTimeMillis(), READY_TIMEOUT_MS);
        while (!stopRequested) {
            final int p = port;
            final String health = plan.healthPath;
            JavaProjectCore.Readiness state = checker.poll(
                    System.currentTimeMillis(),
                    new JavaProjectCore.Probe() {
                        public boolean processAlive() {
                            return proc.isAlive();
                        }
                        public boolean portOpen() { return tcpOpen(p); }
                        public int httpStatus() {
                            return httpStatusProbe(p, health);
                        }
                    });
            if (state == JavaProjectCore.Readiness.READY) return true;
            if (state == JavaProjectCore.Readiness.FAILED_PROCESS_EXITED) {
                fail(ctx, diagnose(tail(logFile, 262144),
                        "Java 网站启动后马上退出了。去工具页看 Java"
                        + " 运行记录最后几行。"));
                return false;
            }
            if (state == JavaProjectCore.Readiness.TIMEOUT) {
                proc.destroyForcibly();
                fail(ctx, diagnose(tail(logFile, 262144),
                        "Java 网站启动超时（3 分钟还没准备好）。"
                        + "去工具页看运行记录，或重新构建。"));
                return false;
            }
            phaseText = checker.describe();
            Thread.sleep(Math.max(300,
                    checker.nextPollDelayMs(System.currentTimeMillis())));
        }
        proc.destroy();
        return false;
    }

    // ---- small helpers -------------------------------------------------------

    static int freePort(int preferred) {
        for (int p = preferred; p < preferred + 200; p++) {
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(false);
                ss.bind(new InetSocketAddress("127.0.0.1", p));
                return p;
            } catch (IOException ignored) { }
        }
        try (ServerSocket ss = new ServerSocket(0)) {
            return ss.getLocalPort();
        } catch (IOException e) {
            return preferred;
        }
    }

    static boolean tcpOpen(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 800);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static int httpStatusProbe(int port, String path) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://127.0.0.1:" + port
                    + (path == null || path.isEmpty() ? "/" : path));
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(3000);
            conn.setInstanceFollowRedirects(false);
            return conn.getResponseCode();
        } catch (IOException e) {
            return -1;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static int deviceRamMb(Context ctx) {
        try {
            ActivityManager am = (ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi =
                    new ActivityManager.MemoryInfo();
            if (am != null) {
                am.getMemoryInfo(mi);
                return (int) (mi.totalMem / (1024 * 1024));
            }
        } catch (Exception ignored) { }
        return 4096;
    }

    /** Human summary for UI cards. */
    public static String describe(Context ctx, SiteStore.Site site) {
        JavaProjectCore.ProjectInfo info = lastInfo;
        StringBuilder sb = new StringBuilder();
        sb.append("运行环境：OpenJDK ").append(JDK_VERSION)
                .append(" + Maven ").append(MAVEN_VERSION)
                .append(" + Valkey ").append(VALKEY_VERSION)
                .append("（Redis 兼容）");
        sb.append(runtimeReady(ctx) ? "，已准备好。" : "，第一次启动时自动解压（约 110MB）。");
        if (info != null && site.id.equals(currentSiteId)) {
            sb.append("\n").append(info.summary);
            for (String r : info.risks) sb.append("\n· ").append(r);
        }
        sb.append("\n状态：").append(statusSentence());
        return sb.toString();
    }

    static String mirrorLabel(String mirror) {
        switch (mirror == null ? "" : mirror.toLowerCase(Locale.ROOT)) {
            case JavaProjectCore.MIRROR_OFFICIAL: return "官方源";
            case JavaProjectCore.MIRROR_TENCENT: return "腾讯镜像";
            case JavaProjectCore.MIRROR_HUAWEI: return "华为镜像";
            default: return "阿里云镜像（国内推荐）";
        }
    }
}
