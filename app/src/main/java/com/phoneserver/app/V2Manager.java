package com.phoneserver.app;

import android.content.Context;

import com.phoneserver.app.core.ComposerCore;
import com.phoneserver.app.core.ErrorCore;
import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.EditorCore;
import com.phoneserver.app.core.EngineConfigCore;
import com.phoneserver.app.core.FtpServerCore;
import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.MariaDbCore;
import com.phoneserver.app.core.MultiSiteCore;
import com.phoneserver.app.core.PhpCgiCore;
import com.phoneserver.app.core.PhpFastCgi;
import com.phoneserver.app.core.PhpVersionCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.SmtpCore;
import com.phoneserver.app.core.WebAdminCore;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v2.0 runtime manager: MariaDB server, external engine (nginx)
 * with a resident PHP FastCGI pool, FTP,
 * loopback Web admin, extra multi-site listeners, Composer and SMTP
 * plumbing. All blocking methods must be called off the main thread.
 * State is static so the foreground service and UI share one truth.
 */
public final class V2Manager {

    private V2Manager() { }

    // ---- shared helpers ---------------------------------------------------

    public static File nativeBin(Context ctx, String name) {
        String dir = ctx.getApplicationInfo().nativeLibraryDir;
        return dir == null ? null : new File(dir, name);
    }

    public static File phpBinary(Context ctx, String versionId) {
        return nativeBin(ctx, PhpVersionCore.byId(versionId).binary);
    }

    public static String engine(Context ctx) {
        String stored = AppState.safeString(ctx, "engine",
                EngineConfigCore.BUILTIN);
        if (EngineConfigCore.isRemovedEngine(stored)) {
            // v6.5.7 audit fix #3: Apache/Lighttpd binaries are not
            // bundled, so claiming they are retained was false. Migrate
            // the stored choice once, say so in the log, and serve
            // with the builtin engine (site data untouched).
            AppState.prefs(ctx).edit()
                    .putString("engine", EngineConfigCore.BUILTIN).apply();
            AppState.appendLog(ctx, "旧引擎 "
                    + EngineConfigCore.label(stored)
                    + "，已自动切换，网站照常启动。");
            return EngineConfigCore.BUILTIN;
        }
        return EngineConfigCore.sanitizeEngine(stored);
    }

    public static void setEngine(Context ctx, String engine) {
        AppState.prefs(ctx).edit()
                .putString("engine", EngineConfigCore.sanitizeEngine(engine))
                .apply();
    }

    static String readAsset(Context ctx, String path) throws IOException {
        try (InputStream in = ctx.getAssets().open(path)) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    static void writeFile(File f, String content) throws IOException {
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    static String tail(File f, int maxChars) {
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

    /** Run a process, capture combined output, hard timeout. */
    static String runCapture(List<String> cmd, Map<String, String> env,
                             File stdinFile, long timeoutMs)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (env != null) pb.environment().putAll(env);
        pb.redirectErrorStream(true);
        if (stdinFile != null) pb.redirectInput(stdinFile);
        Process proc = pb.start();
        StringBuilder out = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    synchronized (out) {
                        if (out.length() < 200_000) out.append(line).append('\n');
                    }
                }
            } catch (IOException ignored) { }
        }, "v2-proc-reader");
        reader.setDaemon(true);
        reader.start();
        boolean done = proc.waitFor(timeoutMs,
                java.util.concurrent.TimeUnit.MILLISECONDS);
        if (!done) {
            proc.destroyForcibly();
            throw new IOException("命令超时（" + (timeoutMs / 1000) + " 秒），已停掉。");
        }
        reader.join(2000);
        synchronized (out) {
            if (proc.exitValue() != 0) {
                throw new IOException(out.toString().trim());
            }
            return out.toString();
        }
    }

    // ---- MariaDB ----------------------------------------------------------

    private static volatile Process mariaProcess;
    private static volatile String mariaError = "";

    public static File mariaBase(Context ctx) {
        return new File(ctx.getFilesDir(), "mariadb");
    }

    public static boolean mariaRunning() {
        Process p = mariaProcess;
        return p != null && p.isAlive();
    }

    public static String mariaError() { return mariaError; }

    public static boolean mariaInitialized(Context ctx) {
        return new File(mariaBase(ctx), "data/mysql").isDirectory();
    }

    public static String mariaRootPassword(Context ctx) {
        return SecureStore.get(ctx, SecureStore.MARIADB_ROOT);
    }

    private static void extractMariaShare(Context ctx) throws IOException {
        File share = new File(mariaBase(ctx), "share/mysql");
        String[] names = ctx.getAssets().list("mariadb-share/mysql");
        if (names == null) throw new IOException("MariaDB 资源缺失（assets）。");
        for (String name : names) {
            String asset = "mariadb-share/mysql/" + name;
            String[] sub = ctx.getAssets().list(asset);
            if (sub != null && sub.length > 0) {
                File dir = new File(share, name);
                dir.mkdirs();
                for (String s : sub) {
                    File dst = new File(dir, s);
                    if (!dst.isFile()) {
                        try (InputStream in = ctx.getAssets().open(asset + "/" + s);
                             OutputStream os = new FileOutputStream(dst)) {
                            os.write(readAll(in));
                        }
                    }
                }
            } else {
                File dst = new File(share, name);
                if (!dst.isFile()) {
                    share.mkdirs();
                    try (InputStream in = ctx.getAssets().open(asset);
                         OutputStream os = new FileOutputStream(dst)) {
                        os.write(readAll(in));
                    }
                }
            }
        }
    }

    /** Initialize (first run) and start MariaDB. Blocking, ~seconds. */
    public static synchronized String startMaria(Context ctx) {
        try {
            if (mariaRunning()) return null;
            File bin = nativeBin(ctx, "libmariadbd.so");
            if (bin == null || !bin.isFile()) {
                return "这台手机没有 MariaDB 组件（只支持 64 位 ARM）。";
            }
            File base = mariaBase(ctx);
            for (String d : new String[]{"data", "tmp", "run", "log"}) {
                new File(base, d).mkdirs();
            }
            extractMariaShare(ctx);
            int poolMb = AppState.safeInt(ctx, "mariaPoolMb", 64);
            // v6.9.0 long-run: conservative DB cache cap.
            if (AppState.safeBoolean(ctx,
                    com.phoneserver.app.core.LongRunCore.PREF_MODE,
                    false)) {
                poolMb = Math.min(poolMb,
                        com.phoneserver.app.core.LongRunCore
                                .DB_BUFFER_POOL_MB);
            }
            File cnf = new File(base, "my.cnf");
            writeFile(cnf, MariaDbCore.myCnf(base, MariaDbCore.DEFAULT_PORT, poolMb));

            if (!mariaInitialized(ctx)) {
                String rootPw = mariaRootPassword(ctx);
                if (rootPw.isEmpty()) {
                    rootPw = MariaDbCore.generatePassword(24);
                    if (!SecureStore.put(ctx, SecureStore.MARIADB_ROOT, rootPw)) {
                        return "root 密码保存失败，数据库没有初始化。";
                    }
                }
                StringBuilder sql = new StringBuilder(MariaDbCore.bootstrapHeadSql());
                for (String f : MariaDbCore.BOOTSTRAP_FILES) {
                    sql.append(new String(Files.readAllBytes(
                            new File(base, "share/mysql/" + f).toPath()),
                            StandardCharsets.UTF_8)).append('\n');
                }
                sql.append(MariaDbCore.bootstrapTailSql(rootPw));
                File boot = new File(base, "bootstrap.sql");
                writeFile(boot, sql.toString());
                List<String> cmd = new ArrayList<>();
                cmd.add(bin.getAbsolutePath());
                cmd.add("--defaults-file=" + cnf.getAbsolutePath());
                cmd.add("--bootstrap");
                cmd.add("--skip-networking");
                cmd.add("--log-warnings=0");
                cmd.add("--enforce-storage-engine=");
                cmd.add("--max_allowed_packet=8M");
                cmd.add("--net_buffer_length=16K");
                Map<String, String> env = new LinkedHashMap<>();
                env.put("TMPDIR", new File(base, "tmp").getAbsolutePath());
                env.put("HOME", ctx.getFilesDir().getAbsolutePath());
                try {
                    runCapture(cmd, env, boot, 120_000);
                } finally {
                    boot.delete();
                }
                if (!mariaInitialized(ctx)) {
                    return "MariaDB 初始化失败。错误日志：\n"
                            + tail(new File(base, "log/error.log"), 1200);
                }
                writeFile(new File(base, "data/mysql_upgrade_info"),
                        MariaDbCore.VERSION + "\n");
                AppState.appendLog(ctx, "MariaDB 首次初始化完成（root 密码已加密保存）");
            }

            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                    "--defaults-file=" + cnf.getAbsolutePath());
            pb.environment().put("TMPDIR", new File(base, "tmp").getAbsolutePath());
            pb.environment().put("HOME", ctx.getFilesDir().getAbsolutePath());
            pb.redirectOutput(new File(base, "log/stdout.log"));
            pb.redirectError(new File(base, "log/stderr.log"));
            mariaProcess = pb.start();
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline) {
                if (!mariaProcess.isAlive()) break;
                try {
                    String v = mariaQuery(ctx, "SELECT VERSION();");
                    if (v != null && v.contains("MariaDB")) {
                        mariaError = "";
                        AppState.appendLog(ctx, "MariaDB 已启动（127.0.0.1:"
                                + MariaDbCore.DEFAULT_PORT + "）");
                        return null;
                    }
                } catch (Exception ignored) { }
                Thread.sleep(500);
            }
            String err = tail(new File(base, "log/error.log"), 1200);
            stopMaria(ctx);
            mariaError = err;
            return "MariaDB 启动超时或失败。错误日志：\n" + err;
        } catch (Exception e) {
            mariaError = String.valueOf(e.getMessage());
            return ErrorCore.plain("MariaDB 启动失败", e);
        }
    }

    public static synchronized void stopMaria(Context ctx) {
        Process p = mariaProcess;
        if (p == null) return;
        try {
            File admin = nativeBin(ctx, "libmariadb-admin.so");
            String pw = mariaRootPassword(ctx);
            if (admin != null && admin.isFile() && !pw.isEmpty() && p.isAlive()) {
                Map<String, String> env = new LinkedHashMap<>();
                env.put("MYSQL_PWD", pw);
                List<String> cmd = new ArrayList<>();
                cmd.add(admin.getAbsolutePath());
                cmd.add("--defaults-file="
                        + new File(mariaBase(ctx), "my.cnf").getAbsolutePath());
                cmd.add("-u");
                cmd.add("root");
                cmd.add("shutdown");
                runCapture(cmd, env, null, 15_000);
            }
        } catch (Exception ignored) { }
        try {
            if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroy();
                if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            }
        } catch (Exception ignored) { }
        mariaProcess = null;
        AppState.appendLog(ctx, "MariaDB 已停止");
    }

    /** Run SQL as root via the bundled client; returns TSV output. */
    public static String mariaQuery(Context ctx, String sql) throws Exception {
        return mariaQuery(ctx, sql, null);
    }

    public static String mariaQuery(Context ctx, String sql, String database)
            throws Exception {
        File client = nativeBin(ctx, "libmariadb-client.so");
        if (client == null || !client.isFile()) {
            throw new IOException("MariaDB 客户端组件缺失。");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(client.getAbsolutePath());
        cmd.add("--defaults-file="
                + new File(mariaBase(ctx), "my.cnf").getAbsolutePath());
        cmd.add("-u");
        cmd.add("root");
        cmd.add("--batch");
        cmd.add("--skip-column-names");
        if (database != null && !database.isEmpty()) cmd.add(database);
        cmd.add("-e");
        cmd.add(sql);
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MYSQL_PWD", mariaRootPassword(ctx));
        return runCapture(cmd, env, null, 60_000);
    }

    public static String mariaImport(Context ctx, String database, File sqlFile)
            throws Exception {
        File client = nativeBin(ctx, "libmariadb-client.so");
        List<String> cmd = new ArrayList<>();
        cmd.add(client.getAbsolutePath());
        cmd.add("--defaults-file="
                + new File(mariaBase(ctx), "my.cnf").getAbsolutePath());
        cmd.add("-u");
        cmd.add("root");
        cmd.add(database);
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MYSQL_PWD", mariaRootPassword(ctx));
        return runCapture(cmd, env, sqlFile, 600_000);
    }

    public static String mariaDump(Context ctx, String database, File outFile)
            throws Exception {
        File dump = nativeBin(ctx, "libmariadb-dump.so");
        List<String> cmd = new ArrayList<>();
        cmd.add(dump.getAbsolutePath());
        cmd.add("--defaults-file="
                + new File(mariaBase(ctx), "my.cnf").getAbsolutePath());
        cmd.add("-u");
        cmd.add("root");
        cmd.add("--single-transaction");
        cmd.add("--routines");
        cmd.add("--triggers");
        cmd.add(database);
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MYSQL_PWD", mariaRootPassword(ctx));
        String out = runCapture(cmd, env, null, 600_000);
        writeFile(outFile, out);
        return outFile.getAbsolutePath();
    }

    // ---- External engines ---------------------------------------------------

    private static volatile Process engineProcess;
    private static volatile PhpFastCgi.Pool enginePool;
    private static volatile String engineRunning = "";
    private static volatile long engineStartedAt = 0;

    public static boolean engineRunning() {
        Process p = engineProcess;
        return p != null && p.isAlive();
    }

    public static String engineRunningName() { return engineRunning; }
    public static long engineUptimeMs() {
        return engineRunning() ? System.currentTimeMillis() - engineStartedAt : 0;
    }

    /**
     * Start nginx for the current site on the main port,
     * with a resident PHP pool (site's PHP version) behind FastCGI.
     * Returns null on success, Chinese error otherwise (caller falls
     * back to the builtin engine).
     */
    public static synchronized String startEngine(Context ctx, String engine,
                                                  SiteStore store,
                                                  SiteStore.Site site,
                                                  int port) {
        try {
            stopEngine(ctx);
            if (EngineConfigCore.isRemovedEngine(engine)) {
                return EngineConfigCore.label(engine)
                        + "。已改用自研引擎启动。";
            }
            String eng = EngineConfigCore.sanitizeEngine(engine);
            File bin = nativeBin(ctx, EngineConfigCore.binaryName(eng));
            if (bin == null || !bin.isFile()) {
                return "这台手机没有 " + EngineConfigCore.label(eng)
                        + " 组件（只支持 64 位 ARM）。";
            }
            SiteConfig siteCfg = SiteConfig.load(store.siteDirOf(site));
            // PHP pool for this site/version.
            File phpBin = phpBinary(ctx, siteCfg.phpVersion);
            String engineToken = "";
            List<Integer> phpPorts = new ArrayList<>();
            if (phpBin != null && phpBin.isFile()) {
                File ini = new File(store.siteDirOf(site), "php.ini");
                PhpCgiCore.Options opt = PhpCgiCore.Options
                        .fromSiteConfig(siteCfg, AppState.phpDebug(ctx));
                byte[] tokenBytes = new byte[24];
                new java.security.SecureRandom().nextBytes(tokenBytes);
                StringBuilder tokenHex = new StringBuilder();
                for (byte b : tokenBytes) {
                    tokenHex.append(String.format("%02x", b));
                }
                opt.poolToken = tokenHex.toString();
                engineToken = opt.poolToken;
                PhpVersionCore.Version ver = PhpVersionCore.byId(siteCfg.phpVersion);
                if (ver.opcache != null) {
                    File oc = nativeBin(ctx, ver.opcache);
                    if (oc != null && oc.isFile()) {
                        opt.opcachePath = oc.getAbsolutePath();
                    }
                }
                applyMailAndDb(ctx, opt);
                PhpCgiCore.writePhpIni(ini, site.filesDir, site.dataDir, opt);
                // Engine passes the token as a FastCGI param so the
                // auto_prepend guard accepts engine-originated requests.
                writeFile(new File(store.siteDirOf(site), "engine-token.txt"),
                        opt.poolToken);
                enginePool = new PhpFastCgi.Pool(phpBin, ini, site.dataDir, 2,
                        line -> AppState.appendLog(ctx, line));
                if (enginePool.start() > 0) phpPorts = enginePool.ports();
            }
            if (phpPorts.isEmpty()) phpPorts.add(19000);

            File engBase = new File(ctx.getFilesDir(), "engines/" + eng);
            for (String d : new String[]{"conf", "logs", "tmp",
                    "tmp/client_body", "tmp/proxy", "tmp/fastcgi",
                    "tmp/uwsgi", "tmp/scgi", "tmp/deflate"}) {
                new File(engBase, d).mkdirs();
            }
            // mime.types assets
            String mimeAsset = eng.equals(EngineConfigCore.NGINX)
                    ? "engines/nginx-mime.types" : null;
            if (mimeAsset != null) {
                writeFile(new File(engBase, "conf/mime.types"),
                        readAsset(ctx, mimeAsset));
            }
            String tplName = eng + ".conf.tpl";
            String custom = AppState.safeString(ctx, "engineConfig_" + eng, "");
            // v6.5.6 audit fix #2: nginx must not bypass the
            // protections the builtin engine enforces. Resolve the
            // same password / localhost / site settings / DB env /
            // MPay proxy and inject them; anything nginx cannot
            // guarantee refuses here and the caller falls back to
            // the builtin engine (fail closed, never bare).
            File docRoot = HttpServerCore.effectiveDocRoot(
                    site.filesDir, siteCfg.indexFile);
            String config;
            if (eng.equals(EngineConfigCore.NGINX)) {
                if (siteCfg.customRewrites != null
                        && !siteCfg.customRewrites.trim().isEmpty()) {
                    stopEngine(ctx);
                    return "这个站有自定义伪静态规则，Nginx 没法保证"
                            + "和自研引擎一模一样，已改用自研引擎启动"
                            + "（规则和访问保护都生效）。";
                }
                String gatePassword = AppState.password(ctx);
                if (siteCfg.useSitePassword) {
                    String sp = SecureStore.get(ctx,
                            SecureStore.sitePasswordKey(site.id));
                    if (sp.isEmpty()) {
                        stopEngine(ctx);
                        return "站点密码已开启但读不到保存的密码，"
                                + "Nginx 没有启动。去「站点」页重新填"
                                + "一次站点密码再启动。";
                    }
                    gatePassword = sp;
                }
                EngineConfigCore.Guard guard = new EngineConfigCore.Guard();
                guard.localhostOnly = AppState.localhostOnly(ctx);
                guard.directoryListing = AppState.directoryListing(ctx);
                guard.indexFile = siteCfg.indexFile;
                guard.spaMode = siteCfg.spaMode;
                guard.custom404 = siteCfg.custom404;
                guard.cors = siteCfg.cors;
                guard.rewriteTemplate = siteCfg.rewriteTemplate;
                int mpayPort = configuredMpayPort(ctx);
                if (mpayPort > 0 && !mpaySiteId(ctx).equals(site.id)) {
                    guard.mpayPort = mpayPort;
                }
                // v6.6.1: bound domains of OTHER sites become nginx
                // vhosts proxying to those sites' own ports, same
                // Host routing the builtin engine now does.
                for (MultiSiteCore.SiteBinding b
                        : buildHostBindings(ctx)) {
                    if (b.port == port) continue;
                    for (String d : b.domains) {
                        guard.hostRoutes.put(d, b.port);
                    }
                }
                guard.phpEnv = PhpCgiCore.sanitizeEnv(DbCore.parseEnv(
                        SecureStore.get(ctx,
                                SecureStore.siteEnvKey(site.id))));
                File htpasswd = new File(engBase, "conf/.htpasswd");
                if (gatePassword != null && !gatePassword.isEmpty()) {
                    // Builtin accepts any username; nginx needs named
                    // users, so accept the two obvious ones.
                    writeFile(htpasswd,
                            EngineConfigCore.htpasswdLine("user", gatePassword)
                            + EngineConfigCore.htpasswdLine("admin",
                                    gatePassword));
                    guard.htpasswdPath = htpasswd.getAbsolutePath();
                } else if (htpasswd.isFile()) {
                    htpasswd.delete();
                }
                if (!custom.trim().isEmpty() && guard.anyProtection()) {
                    stopEngine(ctx);
                    return "你改过 Nginx 自定义配置，同时又开了访问密码"
                            + "/仅本机/MPay/数据库环境变量，APP 没法保证"
                            + "自定义配置不绕过这些保护，已改用自研引擎"
                            + "启动。恢复默认配置后 Nginx 就能带保护启动。";
                }
                config = EngineConfigCore.render(eng,
                        !custom.trim().isEmpty() ? custom
                                : readAsset(ctx, "engines/" + tplName),
                        ctx.getFilesDir().getAbsolutePath(),
                        docRoot.getAbsolutePath(), port, phpPorts,
                        Math.max(64, siteCfg.phpUploadMb * 2), engineToken);
                EngineConfigCore.GuardResult guarded =
                        EngineConfigCore.applyNginxGuard(config, port, guard);
                if (guarded.error != null) {
                    stopEngine(ctx);
                    return guarded.error + "已改用自研引擎启动。";
                }
                config = guarded.config;
                AppState.appendLog(ctx, "Nginx 已带上和自研引擎相同的"
                        + "保护："
                        + (guard.htpasswdPath.isEmpty() ? "无访问密码"
                                : "访问密码（用户名填 user 或 admin）")
                        + "、" + (guard.localhostOnly ? "仅本机"
                                : "局域网可访问")
                        + (guard.mpayPort > 0
                                ? "、MPay 收银台 /__mpay/" : "")
                        + (guard.phpEnv.isEmpty() ? ""
                                : "、数据库环境变量 "
                                        + guard.phpEnv.size() + " 项")
                        + "。");
            } else if (!custom.trim().isEmpty()) {
                config = EngineConfigCore.render(eng, custom,
                        ctx.getFilesDir().getAbsolutePath(),
                        docRoot.getAbsolutePath(), port, phpPorts,
                        Math.max(64, siteCfg.phpUploadMb * 2), engineToken);
            } else {
                config = EngineConfigCore.render(eng,
                        readAsset(ctx, "engines/" + tplName),
                        ctx.getFilesDir().getAbsolutePath(),
                        docRoot.getAbsolutePath(), port, phpPorts,
                        Math.max(64, siteCfg.phpUploadMb * 2), engineToken);
            }
            String invalid = EngineConfigCore.validateRendered(eng, config, port);
            if (invalid != null) {
                stopEngine(ctx);
                return invalid;
            }
            File confFile = new File(engBase, "conf/" + eng + ".conf");
            writeFile(confFile, config);

            // Validate with the engine itself before starting.
            List<String> check = engineCommand(eng, bin, engBase, confFile, true);
            try {
                runCapture(check, null, null, 20_000);
            } catch (Exception e) {
                stopEngine(ctx);
                return EngineConfigCore.explainEngineError(eng, e.getMessage());
            }
            List<String> run = engineCommand(eng, bin, engBase, confFile, false);
            // v2.10.7: baseline access.log so pre-existing history
            // is not counted; new lines are tailed for visits.
            VisitStats.initEngineBaseline(ctx, eng);
            ProcessBuilder pb = new ProcessBuilder(run);
            pb.redirectOutput(new File(engBase, "logs/stdout.log"));
            pb.redirectError(new File(engBase, "logs/stderr.log"));
            engineProcess = pb.start();
            engineRunning = eng;
            engineStartedAt = System.currentTimeMillis();
            // Probe until it answers or dies (15s cap, no infinite spin).
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                if (!engineProcess.isAlive()) break;
                try (Socket s = new Socket()) {
                    s.connect(new java.net.InetSocketAddress(
                            "127.0.0.1", port), 500);
                    AppState.appendLog(ctx, EngineConfigCore.label(eng)
                            + " 已启动（端口 " + port + "，PHP "
                            + siteCfg.phpVersion + "）");
                    return null;
                } catch (IOException notYet) {
                    Thread.sleep(300);
                }
            }
            String err = tail(new File(engBase, "logs/error.log"), 1000)
                    + tail(new File(engBase, "logs/stderr.log"), 1000);
            stopEngine(ctx);
            return EngineConfigCore.explainEngineError(eng, err);
        } catch (Exception e) {
            stopEngine(ctx);
            return EngineConfigCore.label(engine) + ErrorCore.plain("启动失败", e);
        }
    }

    private static List<String> engineCommand(String eng, File bin, File base,
                                              File conf, boolean checkOnly) {
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        switch (eng) {
            case EngineConfigCore.NGINX:
                cmd.add("-p");
                cmd.add(base.getAbsolutePath());
                cmd.add("-c");
                cmd.add(conf.getAbsolutePath());
                if (checkOnly) cmd.add("-t");
                break;
            default:
                break;
        }
        return cmd;
    }

    public static synchronized void stopEngine(Context ctx) {
        Process p = engineProcess;
        if (p != null) {
            p.destroy();
            try {
                if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (Exception ignored) { }
            engineProcess = null;
        }
        if (enginePool != null) {
            enginePool.close();
            enginePool = null;
        }
        engineRunning = "";
        // v2.10.7: count the engine's final access.log lines.
        VisitStats.pollEngineLogs(ctx, true);
    }

    /** Rendered default config text for the advanced editor. */
    public static String defaultEngineConfig(Context ctx, String engine)
            throws IOException {
        String eng = EngineConfigCore.sanitizeEngine(engine);
        String tplName = eng + ".conf.tpl";
        return readAsset(ctx, "engines/" + tplName);
    }

    // ---- FTP ----------------------------------------------------------------

    private static volatile FtpServerCore ftp;

    public static boolean ftpRunning() {
        FtpServerCore f = ftp;
        return f != null && f.isRunning();
    }

    public static synchronized String startFtp(Context ctx, File rootDir) {
        try {
            stopFtp();
            String user = AppState.safeString(ctx, "ftpUser", "ftp");
            String pass = SecureStore.get(ctx, SecureStore.FTP_PASSWORD);
            if (pass.isEmpty()) return "先给 FTP 设置一个密码再开启。";
            FtpServerCore.Config cfg = new FtpServerCore.Config();
            cfg.rootDir = rootDir;
            cfg.username = user;
            cfg.password = pass;
            cfg.port = AppState.safeInt(ctx, "ftpPort", 2121);
            cfg.readOnly = AppState.safeBoolean(ctx, "ftpReadOnly", false);
            cfg.passivePortMin = 50000;
            cfg.passivePortMax = 50100;
            cfg.logger = line -> AppState.appendLog(ctx, "FTP：" + line);
            ftp = new FtpServerCore(cfg);
            ftp.start();
            AppState.appendLog(ctx, "FTP 已开启（端口 " + cfg.port + "，账号 "
                    + user + "）。局域网明文传输，不用记得关。");
            return null;
        } catch (Exception e) {
            return ErrorCore.plain("FTP 开启失败", e);
        }
    }

    public static synchronized void stopFtp() {
        if (ftp != null) {
            ftp.stop();
            ftp = null;
        }
    }

    // ---- Web admin (loopback only) -------------------------------------------

    private static volatile Thread webAdminThread;
    private static volatile ServerSocket webAdminSocket;
    private static final WebAdminCore.TokenManager webSessions =
            new WebAdminCore.TokenManager();
    private static final WebAdminCore.LoginGuard webGuard =
            new WebAdminCore.LoginGuard(5, 5 * 60_000L);

    public static boolean webAdminRunning() {
        return webAdminSocket != null && !webAdminSocket.isClosed();
    }

    public static synchronized String startWebAdmin(Context ctx) {
        try {
            stopWebAdmin();
            int port = AppState.safeInt(ctx, "webAdminPort", 18080);
            webAdminSocket = new ServerSocket(port, 8,
                    InetAddress.getByName("127.0.0.1"));
            webAdminThread = new Thread(() -> webAdminLoop(ctx), "web-admin");
            webAdminThread.setDaemon(true);
            webAdminThread.start();
            AppState.appendLog(ctx, "Web 管理已开启（只限本机 http://127.0.0.1:"
                    + port + "/）");
            return null;
        } catch (Exception e) {
            return ErrorCore.plain("Web 管理开启失败", e);
        }
    }

    public static synchronized void stopWebAdmin() {
        try {
            if (webAdminSocket != null) webAdminSocket.close();
        } catch (Exception ignored) { }
        webAdminSocket = null;
        webSessions.revoke();
    }

    private static void webAdminLoop(Context ctx) {
        while (webAdminRunning()) {
            try {
                java.net.ServerSocket server = webAdminSocket;
                if (server == null) return;
                Socket s = server.accept();
                Thread t = new Thread(() -> handleWebAdmin(ctx, s), "web-admin-req");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (webAdminRunning()) {
                    AppState.appendLog(ctx, ErrorCore.plain("Web 管理连接出错", e));
                }
                return;
            }
        }
    }

    private static void handleWebAdmin(Context ctx, Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(10_000);
            if (!WebAdminCore.isLoopback(
                    sock.getInetAddress().getHostAddress())) {
                return; // loopback only, silently drop others
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    sock.getInputStream(), StandardCharsets.UTF_8));
            String requestLine = br.readLine();
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String path = parts.length > 1 ? parts[1] : "/";
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            int contentLength = 0;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                int i = line.indexOf(':');
                if (i > 0) {
                    headers.put(line.substring(0, i).trim().toLowerCase(
                            java.util.Locale.ROOT), line.substring(i + 1).trim());
                }
            }
            try {
                contentLength = Integer.parseInt(
                        headers.getOrDefault("content-length", "0"));
            } catch (Exception ignored) { }
            String body = "";
            if (contentLength > 0 && contentLength < 65536) {
                char[] buf = new char[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = br.read(buf, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read);
            }
            String cookie = WebAdminCore.cookieValue(
                    headers.getOrDefault("cookie", ""),
                    WebAdminCore.SESSION_COOKIE);
            boolean authed = webSessions.check(cookie,
                    System.currentTimeMillis());
            OutputStream os = sock.getOutputStream();
            if ("POST".equals(method) && path.startsWith("/login")) {
                long now = System.currentTimeMillis();
                if (webGuard.isLocked(now)) {
                    respond(os, 429, "text/html; charset=utf-8",
                            WebAdminCore.renderLoginPage(
                                    "尝试太多次，已锁定几分钟再试。"), null);
                    return;
                }
                String token = formValue(body, "token");
                String storedHash = SecureStore.get(ctx,
                        SecureStore.WEBADMIN_TOKEN);
                if (WebAdminCore.verifyToken(token, storedHash)) {
                    webGuard.recordSuccess();
                    String session = webSessions.issue(2 * 3600_000L, now);
                    respond(os, 302, "text/html; charset=utf-8", "",
                            "Location: /\r\nSet-Cookie: "
                                    + WebAdminCore.sessionCookie(session, 7200));
                } else {
                    webGuard.recordFailure(now);
                    respond(os, 401, "text/html; charset=utf-8",
                            WebAdminCore.renderLoginPage("令牌不对，再检查一下。"),
                            null);
                }
                return;
            }
            if (WebAdminCore.isLogoutRequest(method, path)) {
                // v6.5.9 audit fix #5: the dashboard 退出登录 form
                // posts here; without this route it fell through
                // to the dashboard and the session was never
                // revoked. Revoke server-side (the old cookie
                // stops working even if copied), clear the
                // browser cookie, and land on the login page.
                // An unauthenticated / invalid cookie must not
                // kill someone else's live session.
                if (authed) webSessions.revoke();
                respond(os, 302, "text/html; charset=utf-8", "",
                        "Location: /\r\nSet-Cookie: "
                                + WebAdminCore.clearSessionCookie());
                return;
            }
            if (!authed) {
                respond(os, 200, "text/html; charset=utf-8",
                        WebAdminCore.renderLoginPage(null), null);
                return;
            }
            WebAdminCore.Status st = webStatus(ctx);
            if (path.startsWith("/api/status")) {
                respond(os, 200, "application/json; charset=utf-8",
                        WebAdminCore.statusJson(st), null);
            } else if (path.startsWith("/api/logs")) {
                respond(os, 200, "application/json; charset=utf-8",
                        WebAdminCore.logsJson(AppState.readLogLines(ctx, 100)),
                        null);
            } else {
                respond(os, 200, "text/html; charset=utf-8",
                        WebAdminCore.renderDashboard(st), null);
            }
        } catch (Exception ignored) { }
    }

    private static WebAdminCore.Status webStatus(Context ctx) {
        WebAdminCore.Status st = new WebAdminCore.Status();
        st.running = ServerService.isRunning() || engineRunning();
        st.siteName = ServerService.runningSiteName();
        st.port = AppState.port(ctx);
        st.publicUrl = ServerService.tunnelUrl();
        String lan = AppState.lanIp();
        st.lanUrl = lan == null ? "" : "http://" + lan + ":" + st.port + "/";
        st.uptimeSec = Math.max(ServerService.uptimeMs(), engineUptimeMs()) / 1000;
        st.ftpOn = ftpRunning();
        st.ftpPort = AppState.safeInt(ctx, "ftpPort", 2121);
        st.dbType = mariaRunning() ? "MariaDB 运行中" : "SQLite / MariaDB 未启动";
        st.recentLogs = AppState.readLogLines(ctx, 30);
        try {
            SiteStore store = new SiteStore(ctx.getFilesDir(),
                    AppState.phpRuntimeAvailable(ctx),
                    AppState.javaRuntimeAvailable(ctx));
            st.siteCount = store.listSites().size();
            SiteStore.Site cur = store.loadSite(AppState.currentSiteId(ctx));
            if (cur != null) {
                st.phpVersion = SiteConfig.load(store.siteDirOf(cur)).phpVersion;
            }
        } catch (Exception ignored) { }
        return st;
    }

    private static String formValue(String body, String key) {
        for (String pair : body.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0 && pair.substring(0, i).equals(key)) {
                try {
                    return java.net.URLDecoder.decode(pair.substring(i + 1),
                            "UTF-8");
                } catch (Exception e) {
                    return "";
                }
            }
        }
        return "";
    }

    private static void respond(OutputStream os, int code, String type,
                                String body, String extraHeaders)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(code).append(" OK\r\n");
        head.append("Content-Type: ").append(type).append("\r\n");
        head.append("Content-Length: ").append(bytes.length).append("\r\n");
        head.append("Connection: close\r\n");
        for (Map.Entry<String, String> e
                : WebAdminCore.securityHeaders().entrySet()) {
            head.append(e.getKey()).append(": ").append(e.getValue())
                    .append("\r\n");
        }
        if (extraHeaders != null) head.append(extraHeaders).append("\r\n");
        head.append("\r\n");
        os.write(head.toString().getBytes(StandardCharsets.UTF_8));
        os.write(bytes);
        os.flush();
    }

    // ---- Multi-site extra listeners -------------------------------------------
    //
    // v6.5.3: MPay is independent. The shop (main server) starting
    // or stopping restarts/stops the OTHER extra sites only; the
    // MPay listener is started and stopped solely from its own
    // bottom tab. A running MPay therefore survives shop restarts,
    // and starting the shop never brings MPay up with it.

    private static final Map<String, HttpServerCore> extraServers =
            new LinkedHashMap<>();

    private static SiteStore extraStore(Context ctx) {
        return new SiteStore(ctx.getFilesDir(),
                AppState.phpRuntimeAvailable(ctx),
                AppState.javaRuntimeAvailable(ctx));
    }

    /** v6.6.1 audit fix #7: the shared domain-binding table.
        Every site with a bound domain appears once: the current
        (main) site routes to the main port, other sites to their
        own extra port. Sites with a domain but no port (and not
        main) cannot be reached by Host routing, so they are left
        out instead of silently serving the wrong site. */
    public static synchronized List<MultiSiteCore.SiteBinding>
            buildHostBindings(Context ctx) {
        List<MultiSiteCore.SiteBinding> out = new ArrayList<>();
        try {
            SiteStore store = extraStore(ctx);
            String mainId = AppState.currentSiteId(ctx);
            int mainPort = AppState.port(ctx);
            for (SiteStore.Site site : store.listSites()) {
                SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
                String domain = MultiSiteCore.normalizeDomainBinding(
                        cfg.siteDomain);
                if (domain.isEmpty()) continue;
                int port = site.id.equals(mainId) && mainPort > 0
                        ? mainPort : cfg.sitePort;
                if (port <= 0) continue;
                MultiSiteCore.SiteBinding b =
                        new MultiSiteCore.SiteBinding(
                                site.id, site.name, port, domain);
                b.rootPath = site.filesDir.getAbsolutePath();
                out.add(b);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** Push the current binding table to the main listener and
        every extra-site listener, live. */
    public static synchronized void refreshHostBindings(Context ctx) {
        List<MultiSiteCore.SiteBinding> bindings =
                buildHostBindings(ctx);
        for (HttpServerCore server : extraServers.values()) {
            server.setHostBindings(bindings);
        }
        ServerService.setHostBindings(bindings);
    }

    /** The user's MPay site id, or "" when none is deployed. */
    public static synchronized String mpaySiteId(Context ctx) {
        try {
            for (SiteStore.Site site : extraStore(ctx).listSites()) {
                if (com.phoneserver.app.core.MpayCore
                        .looksLikeMpay(site.filesDir, site.name)) {
                    return site.id;
                }
            }
        } catch (Throwable ignored) { }
        return "";
    }

    public static synchronized boolean isExtraSiteRunning(
            String siteId) {
        HttpServerCore s = siteId == null
                ? null : extraServers.get(siteId);
        return s != null && s.isRunning();
    }

    /** Loopback port of a RUNNING MPay listener, else 0. A saved
        port alone never counts as running. */
    public static synchronized int runningMpayPort(Context ctx) {
        String id = mpaySiteId(ctx);
        if (id.isEmpty() || !isExtraSiteRunning(id)) return 0;
        try {
            SiteStore store = extraStore(ctx);
            SiteStore.Site site = store.loadSite(id);
            if (site == null) return 0;
            return SiteConfig.load(store.siteDirOf(site)).sitePort;
        } catch (Throwable e) {
            return 0;
        }
    }

    /** Configured MPay loopback port even while MPay is stopped.
        v6.5.6: nginx mounts /__mpay/ on this port permanently, so
        starting/stopping MPay from its tab works without restarting
        the shop (a stopped MPay answers 502 on that path only). */
    public static synchronized int configuredMpayPort(Context ctx) {
        String id = mpaySiteId(ctx);
        if (id.isEmpty()) return 0;
        try {
            SiteStore store = extraStore(ctx);
            SiteStore.Site site = store.loadSite(id);
            if (site == null) return 0;
            return SiteConfig.load(store.siteDirOf(site)).sitePort;
        } catch (Throwable e) {
            return 0;
        }
    }

    private static HttpServerCore startOneExtra(Context ctx,
            SiteStore store, SiteStore.Site site,
            SiteConfig siteCfg) throws Exception {
        HttpServerCore.Config cfg = new HttpServerCore.Config();
        cfg.visitObserver = VisitStats.observer(ctx);
        cfg.visitorSecret = FreeDomainSync.visitorSecret(ctx);
        cfg.rootDir = site.filesDir;
        cfg.port = siteCfg.sitePort;
        cfg.localhostOnly = AppState.localhostOnly(ctx);
        cfg.siteName = site.name;
        cfg.indexFile = siteCfg.indexFile;
        cfg.spaMode = siteCfg.spaMode;
        cfg.custom404 = siteCfg.custom404;
        cfg.cors = siteCfg.cors;
        cfg.rewriteTemplate = siteCfg.rewriteTemplate;
        cfg.customRewrites = siteCfg.customRewrites;
        // v6.8.4: same MPay PHP 8.3 pin as the main-site path.
        if (com.phoneserver.app.core.MpayCore
                .looksLikeMpay(site.filesDir, site.name)
                && !"8.3".equals(siteCfg.phpVersion)) {
            siteCfg.phpVersion = "8.3";
            siteCfg.rewriteTemplate = "thinkphp";
            cfg.rewriteTemplate = "thinkphp";
            try { siteCfg.save(store.siteDirOf(site)); }
            catch (Throwable ignored) { }
        }
        File phpBin = phpBinary(ctx, siteCfg.phpVersion);
        if (phpBin != null && phpBin.isFile()) {
            cfg.phpBinary = phpBin;
            cfg.phpDataDir = site.dataDir;
            File ini = new File(store.siteDirOf(site), "php.ini");
            PhpCgiCore.Options opt = PhpCgiCore.Options
                    .fromSiteConfig(siteCfg, AppState.phpDebug(ctx));
            PhpVersionCore.Version ver =
                    PhpVersionCore.byId(siteCfg.phpVersion);
            if (ver.opcache != null) {
                File oc = nativeBin(ctx, ver.opcache);
                if (oc != null && oc.isFile()) {
                    opt.opcachePath = oc.getAbsolutePath();
                }
            }
            applyMailAndDb(ctx, opt);
            // v6.8.6: extra sites get the same pool guard token
            // as the main site (was missing here, so the guard
            // prepend had no token check on this path).
            byte[] tokenBytes = new byte[24];
            new java.security.SecureRandom().nextBytes(tokenBytes);
            StringBuilder tokenHex = new StringBuilder();
            for (byte b : tokenBytes) {
                tokenHex.append(String.format("%02x", b));
            }
            opt.poolToken = tokenHex.toString();
            cfg.phpToken = opt.poolToken;
            if (com.phoneserver.app.core.MpayCore
                    .looksLikeMpay(site.filesDir, site.name)) {
                opt.diagnosticSiteRoot =
                        site.filesDir.getAbsolutePath();
                if (!com.phoneserver.app.core.MpayCore
                        .isInstalled(site.filesDir)) {
                    com.phoneserver.app.core.PhpDiagCore
                            .clearOpcacheFileCache(site.dataDir);
                }
            }
            PhpCgiCore.writePhpIni(ini, site.filesDir, site.dataDir, opt);
            cfg.phpIni = ini;
            cfg.phpEnv = DbCore.parseEnv(SecureStore.get(ctx,
                    SecureStore.siteEnvKey(site.id)));
            // v6.8.2: uninstalled MPay must reach /install, not
            // 500 -- withhold DB_NAME until install.lock exists.
            if (com.phoneserver.app.core.MpayCore
                    .looksLikeMpay(site.filesDir, site.name)) {
                com.phoneserver.app.core.MpayCore
                        .healStaleInstallEnv(site.filesDir);
                cfg.phpEnv = com.phoneserver.app.core.MpayCore
                        .envForPhp(cfg.phpEnv, site.filesDir);
                cfg.installGateRoot = site.filesDir;
                if (!com.phoneserver.app.core.MpayCore
                        .isInstalled(site.filesDir)) {
                    cfg.phpEnv.put("PHONE_SERVER_DIAG", "1");
                }
            }
            cfg.phpFallback = "PHP".equals(site.type)
                    || new File(site.filesDir, "index.php").isFile();
            cfg.phpPoolSize = siteCfg.phpPool ? 2 : 0;
        }
        cfg.hostBindings = buildHostBindings(ctx);
        HttpServerCore server = new HttpServerCore(cfg,
                line -> AppState.appendLog(ctx, line));
        server.start();
        return server;
    }

    /**
     * (Re)start extra listeners for sites with their own port,
     * EXCEPT MPay: starting the shop must not start MPay, and a
     * running MPay is left untouched. Host/domain bindings are
     * validated with MultiSiteCore conflict detection (a running
     * MPay port still counts for conflicts).
     */
    public static synchronized String startExtraSites(Context ctx) {
        String mpayId = mpaySiteId(ctx);
        stopExtraSitesExcept(mpayId);
        try {
            SiteStore store = extraStore(ctx);
            List<MultiSiteCore.SiteBinding> bindings = new ArrayList<>();
            Map<String, SiteStore.Site> byId = new LinkedHashMap<>();
            for (SiteStore.Site site : store.listSites()) {
                SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
                if (cfg.sitePort <= 0) continue;
                boolean isMpay = site.id.equals(mpayId);
                if (isMpay && !isExtraSiteRunning(site.id)) {
                    continue; // MPay starts only from its own tab
                }
                MultiSiteCore.SiteBinding b = new MultiSiteCore.SiteBinding(
                        site.id, site.name, cfg.sitePort,
                        cfg.siteDomain.isEmpty()
                                ? new String[0] : new String[]{cfg.siteDomain});
                b.rootPath = site.filesDir.getAbsolutePath();
                bindings.add(b);
                if (!isMpay) byId.put(site.id, site);
            }
            if (byId.isEmpty()) {
                refreshHostBindings(ctx);
                return null;
            }
            List<String> conflicts = MultiSiteCore.findConflicts(bindings);
            if (!conflicts.isEmpty()) {
                refreshHostBindings(ctx);
                return "多站点配置有冲突：" + String.join("；", conflicts);
            }
            StringBuilder started = new StringBuilder();
            for (SiteStore.Site site : byId.values()) {
                SiteConfig siteCfg =
                        SiteConfig.load(store.siteDirOf(site));
                extraServers.put(site.id,
                        startOneExtra(ctx, store, site, siteCfg));
                started.append(site.name).append(" :")
                        .append(siteCfg.sitePort).append("；");
            }
            AppState.appendLog(ctx, "多站点已启动：" + started);
            refreshHostBindings(ctx);
            return null;
        } catch (Throwable e) {
            stopExtraSitesExcept(mpayId);
            refreshHostBindings(ctx);
            return ErrorCore.plain("多站点启动失败", e);
        }
    }

    /** Start ONLY the MPay listener (its own tab button). Other
        extra sites and the shop are not restarted. */
    public static synchronized String startMpaySite(Context ctx) {
        String mpayId = mpaySiteId(ctx);
        if (mpayId.isEmpty()) return "还没找到 MPay 网站。";
        if (isExtraSiteRunning(mpayId)) return null;
        try {
            SiteStore store = extraStore(ctx);
            SiteStore.Site site = store.loadSite(mpayId);
            if (site == null) return "还没找到 MPay 网站。";
            SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
            if (cfg.sitePort <= 0) return "MPay 还没配好启动端口。";
            for (SiteStore.Site other : store.listSites()) {
                if (other.id.equals(mpayId)) continue;
                if (!isExtraSiteRunning(other.id)) continue;
                int port = SiteConfig.load(
                        store.siteDirOf(other)).sitePort;
                if (port == cfg.sitePort) {
                    return "端口 " + cfg.sitePort + " 已被网站「"
                            + other.name + "」占用，MPay 没启动。";
                }
            }
            stopExtraSite(mpayId);
            extraServers.put(mpayId,
                    startOneExtra(ctx, store, site, cfg));
            AppState.appendLog(ctx, "MPay 已单独启动（本机端口 "
                    + cfg.sitePort + "），不跟商城一起启停");
            refreshHostBindings(ctx);
            return null;
        } catch (Throwable e) {
            // v6.8.1: class-load Errors (VerifyError) must not
            // flash-crash the app when MPay is started.
            try { stopExtraSite(mpayId); } catch (Throwable ignored) { }
            return "MPay 启动失败（已拦下）：" + e;
        }
    }

    /** Stop ONLY one extra listener (MPay tab stop button). */
    public static synchronized void stopExtraSite(String siteId) {
        if (siteId == null) return;
        HttpServerCore s = extraServers.remove(siteId);
        if (s != null) {
            try { s.stop(); } catch (Exception ignored) { }
        }
    }

    private static void stopExtraSitesExcept(String keepId) {
        java.util.Iterator<Map.Entry<String, HttpServerCore>> it =
                extraServers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, HttpServerCore> e = it.next();
            if (e.getKey().equals(keepId)) continue;
            try { e.getValue().stop(); } catch (Exception ignored) { }
            it.remove();
        }
    }

    /** Stop extra sites except MPay (shop stop / multi-site tool):
        MPay keeps whatever state its own tab left it in. */
    public static synchronized void stopExtraSites(Context ctx) {
        stopExtraSitesExcept(mpaySiteId(ctx));
        refreshHostBindings(ctx);
    }

    public static synchronized int extraSiteCount() {
        return extraServers.size();
    }

    // ---- Composer --------------------------------------------------------------

    /** Extract bundled composer phar(s) to filesDir/tools on first use. */
    public static File ensureComposer(Context ctx, String phpVersionId)
            throws IOException {
        String name = PhpVersionCore.composerPharFor(phpVersionId);
        File dst = new File(ctx.getFilesDir(), "tools/" + name);
        if (!dst.isFile()) {
            dst.getParentFile().mkdirs();
            try (InputStream in = ctx.getAssets().open("tools/" + name);
                 OutputStream os = new FileOutputStream(dst)) {
                os.write(readAll(in));
            }
        }
        return dst;
    }

    public static ComposerCore.RunResult runComposer(
            Context ctx, SiteStore.Site site, String phpVersionId,
            List<String> args, ComposerCore.OutputListener listener) {
        try {
            File phar = ensureComposer(ctx, phpVersionId);
            File phpBin = phpBinary(ctx, phpVersionId);
            Map<String, String> env = new LinkedHashMap<>();
            File home = new File(ctx.getFilesDir(), "tools/composer-home");
            home.mkdirs();
            env.put("COMPOSER_HOME", home.getAbsolutePath());
            env.put("COMPOSER_CACHE_DIR",
                    new File(home, "cache").getAbsolutePath());
            return ComposerCore.run(site.filesDir, phpBin, phar, args, env,
                    listener, 10 * 60_000L);
        } catch (Exception e) {
            return new ComposerCore.RunResult(-1, false,
                    ErrorCore.plain("Composer 准备失败", e), new ArrayList<>());
        }
    }

    // ---- SMTP / msmtp ------------------------------------------------------------

    public static SmtpCore.Config smtpConfig(Context ctx) {
        SmtpCore.Config cfg = new SmtpCore.Config();
        cfg.host = AppState.safeString(ctx, "smtpHost", "");
        cfg.port = AppState.safeInt(ctx, "smtpPort", 0);
        String sec = AppState.safeString(ctx, "smtpSecurity", "STARTTLS");
        try {
            cfg.security = SmtpCore.Security.valueOf(sec);
        } catch (Exception e) {
            cfg.security = SmtpCore.Security.STARTTLS;
        }
        cfg.username = AppState.safeString(ctx, "smtpUser", "");
        cfg.password = SecureStore.get(ctx, SecureStore.SMTP_PASSWORD);
        cfg.from = AppState.safeString(ctx, "smtpFrom", "");
        return cfg;
    }

    /** Write msmtprc (0600-ish private dir) and return sendmail_path. */
    public static String prepareMsmtp(Context ctx) {
        try {
            File bin = nativeBin(ctx, "libmsmtp.so");
            if (bin == null || !bin.isFile()) return "";
            SmtpCore.Config cfg = smtpConfig(ctx);
            if (SmtpCore.validate(cfg) != null) return "";
            File conf = new File(ctx.getFilesDir(), "tools/msmtprc");
            writeFile(conf, SmtpCore.generateMsmtpConfig(cfg, "default"));
            return SmtpCore.sendmailPathIni(bin.getAbsolutePath(),
                    conf.getAbsolutePath());
        } catch (Exception e) {
            return "";
        }
    }

    /** Fill php.ini options that depend on app-level services. */
    public static void applyMailAndDb(Context ctx, PhpCgiCore.Options opt) {
        String sp = prepareMsmtp(ctx);
        // sendmailPathIni returns a full ini line; Options wants the value.
        if (!sp.isEmpty()) {
            int eq = sp.indexOf('=');
            opt.sendmailPath = eq > 0 ? sp.substring(eq + 1).trim() : sp;
        }
        opt.mysqliSocket = new File(mariaBase(ctx), "run/mariadb.sock")
                .getAbsolutePath();
    }

    // ---- Editor -------------------------------------------------------------------

    public static EditorCore editorFor(SiteStore.Site site) throws IOException {
        return new EditorCore(site.filesDir);
    }

    public static File editorBackupDir(Context ctx, SiteStore.Site site) {
        File dir = new File(ctx.getFilesDir(),
                "editor-backups/" + site.id);
        dir.mkdirs();
        return dir;
    }
}
