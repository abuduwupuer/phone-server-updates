package com.phoneserver.app.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs the bundled php-cgi binary (packaged as libphp.so, executed from
 * nativeLibraryDir) for one HTTP request and parses the CGI response.
 * Pure Java so the exact same code is testable on a desktop JVM with a
 * host php-cgi or a fake CGI script.
 */
public final class PhpCgiCore {

    public static final String PHP_VERSION = "8.3.38";
    public static final String EXTENSIONS =
            "bcmath, calendar, ctype, curl, dom, exif, fileinfo, filter, gd, "
            + "iconv, json, mbstring, mysqli, mysqlnd, openssl, pdo, "
            + "pdo_mysql, pdo_sqlite, phar, posix, session, simplexml, "
            + "sockets, sqlite3, tokenizer, xml, xmlreader, xmlwriter, zip, zlib, "
            + "ftp, pcntl, soap, redis, opcache";
    public static final String MISSING_EXTENSIONS =
            "intl（ICU 库太大）、swoole、imagick（需 ImageMagick 大库）等未内置";

    public static final class Result {
        public int status = 200;
        /** Response headers in order, excluding Status. Values may repeat. */
        public final List<String[]> headers = new ArrayList<>();
        public byte[] body = new byte[0];
        public String stderr = "";
        public boolean timedOut = false;
        public boolean truncated = false;
        public int exitCode = 0;
        /** v6.8.6: where the HTTP status came from, so a 500 can
            be classified instead of guessed: php-status-header
            (PHP/ThinkPHP actively sent Status:), location-302,
            default-200 (no Status header), empty-exit-502. */
        public String statusSource = "default-200";
        /** Header names PHP actually sent (no values/secrets). */
        public final List<String> rawHeaderNames = new ArrayList<>();
    }

    private PhpCgiCore() { }

    /** Per-site PHP settings (visual php.ini editor in the APP). */
    public static final class Options {
        public int memoryMb = 256;
        public int uploadMb = 32;
        public int timeoutSec = 60;
        public String timezone = "Asia/Shanghai";
        public boolean debug = false;
        public boolean opcache = true;
        /** Absolute path of libopcache.so in nativeLibraryDir (may be
            null on desktop tests, then the zend_extension line is
            skipped and opcache.* settings are inert). */
        public String opcachePath;
        /** Per-start secret token. The resident FastCGI pool listens on
            TCP loopback, which any app on the phone could connect to
            and bypass the site password by naming SCRIPT_FILENAME
            directly. A generated auto_prepend guard rejects every PHP
            request that does not carry this token (only the APP's own
            HTTP layer and cron know it). Null = no guard (desktop
            tests / cold-CGI-only setups). */
        public String poolToken;
        /** Relax disable_functions for legacy sites (user-confirmed risk). */
        public boolean legacyCompat = false;
        public String phpVersion = "8.3";
        public String sendmailPath = ""; // msmtp for mail()
        /** v6.8.4: MPay site root; diagnostic prepend stays active
            until runtime/install.lock exists, then inert. */
        public String diagnosticSiteRoot;
        public String mysqliSocket = "";

        public static Options fromSiteConfig(SiteConfig c, boolean debug) {
            Options o = new Options();
            if (c != null) {
                o.memoryMb = c.phpMemoryMb;
                o.uploadMb = c.phpUploadMb;
                o.timeoutSec = c.phpTimeoutSec;
                o.timezone = c.phpTimezone;
                o.opcache = c.phpOpcache;
                o.legacyCompat = c.legacyCompat;
                o.phpVersion = PhpVersionCore.sanitize(c.phpVersion);
            }
            o.debug = debug;
            return o;
        }
    }

    /**
     * Execute php-cgi. {@code env} must already contain the CGI variables
     * (SCRIPT_FILENAME etc.). Request body is piped to stdin.
     */
    public static Result run(File binary, File phpIni, Map<String, String> env,
                             byte[] requestBody, long timeoutMs) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(binary.getAbsolutePath());
        if (phpIni != null && phpIni.isFile()) {
            cmd.add("-c");
            cmd.add(phpIni.getAbsolutePath());
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        Map<String, String> penv = pb.environment();
        penv.clear();
        penv.putAll(env);
        // php-cgi refuses to run without this (protects against direct
        // invocation tricks); we always set SCRIPT_FILENAME ourselves.
        penv.put("REDIRECT_STATUS", "200");
        penv.put("SSL_CERT_DIR", "/system/etc/security/cacerts");
        Process proc = pb.start();

        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        boolean[] outTruncated = {false};
        Thread outThread = pump(proc.getInputStream(), outBuf,
                64 * 1024 * 1024, outTruncated);
        Thread errThread = pump(proc.getErrorStream(), errBuf, 256 * 1024, null);
        Thread inThread = new Thread(() -> {
            try (OutputStream os = proc.getOutputStream()) {
                if (requestBody != null && requestBody.length > 0) {
                    os.write(requestBody);
                }
                os.flush();
            } catch (IOException ignored) { }
        }, "php-cgi-stdin");
        inThread.setDaemon(true);
        inThread.start();

        Result r = new Result();
        boolean finished;
        try {
            finished = proc.waitFor(Math.max(1000, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finished = false;
        }
        if (!finished) {
            r.timedOut = true;
            proc.destroyForcibly();
            // Close pipes so pump threads unblock even if a grandchild
            // process still holds the write end.
            try { proc.getInputStream().close(); } catch (IOException ignored) { }
            try { proc.getErrorStream().close(); } catch (IOException ignored) { }
            try { proc.waitFor(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        } else {
            r.exitCode = proc.exitValue();
        }
        joinQuiet(outThread);
        joinQuiet(errThread);
        r.truncated = outTruncated[0];
        r.stderr = new String(errBuf.toByteArray(), StandardCharsets.UTF_8);
        parseCgiOutput(outBuf.toByteArray(), r);
        return r;
    }

    private static Thread pump(InputStream in, ByteArrayOutputStream buf, int cap,
                               boolean[] truncatedFlag) {
        Thread t = new Thread(() -> {
            byte[] chunk = new byte[16384];
            try {
                int n;
                while ((n = in.read(chunk)) >= 0) {
                    synchronized (buf) {
                        if (buf.size() < cap) {
                            int keep = Math.min(n, cap - buf.size());
                            buf.write(chunk, 0, keep);
                            if (keep < n && truncatedFlag != null) {
                                truncatedFlag[0] = true;
                            }
                        } else if (truncatedFlag != null) {
                            truncatedFlag[0] = true;
                        }
                    }
                }
            } catch (IOException ignored) { }
        }, "php-cgi-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void joinQuiet(Thread t) {
        try { t.join(600); } catch (InterruptedException ignored) { }
    }

    /** Split CGI output into status/headers/body. Handles \r\n\r\n and \n\n. */
    static void parseCgiOutput(byte[] raw, Result r) {
        int headerEnd = -1;
        int sepLen = 0;
        for (int i = 0; i + 3 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') {
                headerEnd = i; sepLen = 4; break;
            }
        }
        if (headerEnd < 0) {
            for (int i = 0; i + 1 < raw.length; i++) {
                if (raw[i] == '\n' && raw[i + 1] == '\n') { headerEnd = i; sepLen = 2; break; }
            }
        }
        if (headerEnd < 0) {
            // No header block: treat whole output as body (broken script).
            r.body = raw;
            r.statusSource = raw.length == 0
                    ? "empty-no-headers" : "no-headers-body";
            if (raw.length == 0 && r.exitCode != 0) {
                r.status = 502;
                r.statusSource = "empty-exit-502";
            }
            return;
        }
        String head = new String(raw, 0, headerEnd, StandardCharsets.UTF_8);
        boolean hasLocation = false;
        boolean hasStatus = false;
        for (String line : head.split("\r?\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            r.rawHeaderNames.add(name);
            if (name.equalsIgnoreCase("Status")) {
                r.statusSource = "php-status-header";
                hasStatus = true;
                try {
                    int st = Integer.parseInt(value.split(" ")[0]);
                    if (st >= 100 && st <= 599) r.status = st;
                } catch (NumberFormatException ignored) { }
            } else if (isHopByHop(name)) {
                continue;
            } else {
                if (name.equalsIgnoreCase("Location")) hasLocation = true;
                r.headers.add(new String[]{name, value});
            }
        }
        if (hasLocation && !hasStatus) {
            r.status = 302;
            r.statusSource = "location-302";
        }
        int bodyStart = headerEnd + sepLen;
        r.body = new byte[raw.length - bodyStart];
        System.arraycopy(raw, bodyStart, r.body, 0, r.body.length);
    }

    private static boolean isHopByHop(String name) {
        return name.equalsIgnoreCase("Connection")
                || name.equalsIgnoreCase("Transfer-Encoding")
                || name.equalsIgnoreCase("Content-Length")
                || name.equalsIgnoreCase("Keep-Alive")
                || name.equalsIgnoreCase("Proxy-Connection")
                || name.equalsIgnoreCase("Trailer")
                || name.equalsIgnoreCase("Upgrade")
                || name.equalsIgnoreCase("TE");
    }

    /**
     * Generate php.ini for a site. Sessions/uploads/tmp live in the site's
     * private data dir; open_basedir confines PHP to site files + data.
     */
    public static File writePhpIni(File iniFile, File filesDir, File dataDir,
                                   boolean debug) throws IOException {
        Options o = new Options();
        o.debug = debug;
        return writePhpIni(iniFile, filesDir, dataDir, o);
    }

    public static File writePhpIni(File iniFile, File filesDir, File dataDir,
                                   Options opt) throws IOException {
        Options o = opt != null ? opt : new Options();
        boolean debug = o.debug;
        File phpData = new File(dataDir, "php");
        File sessions = new File(phpData, "sessions");
        File uploads = new File(phpData, "uploads");
        File tmp = new File(phpData, "tmp");
        File opcacheDir = new File(phpData, "opcache-" + PhpVersionCore.sanitize(o.phpVersion));
        sessions.mkdirs();
        uploads.mkdirs();
        tmp.mkdirs();
        opcacheDir.mkdirs();
        File errorLog = new File(phpData, "php-error.log");
        // Rotate an overgrown error log so a warning-spamming site
        // cannot fill the phone storage.
        if (errorLog.isFile() && errorLog.length() > 5L * 1024 * 1024) {
            File old = new File(phpData, "php-error.log.1");
            try {
                java.nio.file.Files.move(errorLog.toPath(), old.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) { }
        }
        String sep = File.pathSeparator;
        int mem = Math.max(64, Math.min(1024, o.memoryMb));
        int up = Math.max(1, Math.min(256, o.uploadMb));
        int timeout = Math.max(5, Math.min(600, o.timeoutSec));
        String tz = o.timezone != null
                && o.timezone.matches("[A-Za-z0-9/_+\\-]{1,64}")
                ? o.timezone : "Asia/Shanghai";
        String ini = "; Generated by PhoneServer APP. Edit settings in the APP, not here.\n"
                + "memory_limit = " + mem + "M\n"
                + "upload_max_filesize = " + up + "M\n"
                + "post_max_size = " + (up * 2) + "M\n"
                + "max_execution_time = " + timeout + "\n"
                + "max_input_time = " + timeout + "\n"
                + "date.timezone = " + tz + "\n"
                // OPcache: shared memory in the resident FastCGI pool +
                // second-level file cache so even cold CGI starts warm.
                // Harmless when the extension is absent (unknown ini keys
                // are ignored); zend_extension line is only emitted when
                // the build actually bundles opcache (see EXTENSIONS).
                + (o.opcache && o.opcachePath != null
                        && !o.opcachePath.isEmpty()
                        ? "zend_extension = " + o.opcachePath + "\n" : "")
                + "opcache.enable = " + (o.opcache ? "1" : "0") + "\n"
                + "opcache.enable_cli = " + (o.opcache ? "1" : "0") + "\n"
                + "opcache.memory_consumption = 64\n"
                + "opcache.interned_strings_buffer = 8\n"
                + "opcache.max_accelerated_files = 4000\n"
                + "opcache.validate_timestamps = 1\n"
                + "opcache.revalidate_freq = 2\n"
                + "opcache.file_cache = " + opcacheDir.getAbsolutePath() + "\n"
                + "opcache.file_cache_only = 0\n"
                // Android has no writable /tmp and bionic has no
                // shm_open; without this opcache fatals on startup.
                + "opcache.lockfile_path = " + phpData.getAbsolutePath() + "\n"
                + "opcache.jit = off\n"
                // realpath/stat caches: fewer syscalls per request.
                + "realpath_cache_size = 4096K\n"
                + "realpath_cache_ttl = 120\n"
                + "default_charset = UTF-8\n"
                + "expose_php = Off\n"
                + (o.sendmailPath != null && !o.sendmailPath.isEmpty()
                        ? "sendmail_path = " + o.sendmailPath + "\n" : "")
                + (o.mysqliSocket != null && !o.mysqliSocket.isEmpty()
                        ? "mysqli.default_socket = " + o.mysqliSocket + "\n"
                        + "pdo_mysql.default_socket = " + o.mysqliSocket + "\n" : "")
                + "display_errors = " + (debug ? "On" : "Off") + "\n"
                + "display_startup_errors = " + (debug ? "On" : "Off") + "\n"
                + "log_errors = On\n"
                + "error_log = " + errorLog.getAbsolutePath() + "\n"
                + "error_reporting = E_ALL & ~E_DEPRECATED & ~E_NOTICE\n"
                + "session.save_path = " + sessions.getAbsolutePath() + "\n"
                + "session.cookie_httponly = On\n"
                + "session.cookie_samesite = Lax\n"
                + "session.use_strict_mode = On\n"
                + "session.use_only_cookies = On\n"
                + "session.cookie_path = /\n"
                + "upload_tmp_dir = " + uploads.getAbsolutePath() + "\n"
                + "sys_temp_dir = " + tmp.getAbsolutePath() + "\n"
                + "cgi.fix_pathinfo = 1\n"
                + "variables_order = \"GPCS\"\n"
                + "allow_url_fopen = On\n"
                + "allow_url_include = Off\n"
                + "openssl.capath = /system/etc/security/cacerts\n"
                + "curl.cainfo = \n"
                // v6.8.7: glob must never be added to disable_functions
                // (ThinkPHP config/route scan calls it; the Android PHP
                // build lacks native glob, PhpDiagCore polyfills it).
                // ini_set stays enabled: many legacy sites call it (disabling
                // it is a fatal), and it cannot loosen open_basedir or
                // disable_functions (PHP_INI_SYSTEM / tighten-only).
                + (o.legacyCompat
                        // Legacy-compat mode (user confirmed the risk in
                        // the APP): only the truly dangerous process /
                        // code-loading functions stay disabled.
                        ? "disable_functions = pcntl_exec,pcntl_fork,dl,"
                                + "show_source,highlight_file\n"
                        : "disable_functions = exec,shell_exec,system,"
                                + "passthru,proc_open,popen,pcntl_exec,pcntl_fork,"
                                + "symlink,link,readlink,putenv,mail,"
                                + "mb_send_mail,posix_kill,show_source,"
                                + "highlight_file,dl\n")
                + "open_basedir = " + filesDir.getAbsolutePath() + sep
                + dataDir.getAbsolutePath() + sep + tmp.getAbsolutePath() + "\n"
                + "auto_prepend_file = "
                + new File(phpData, "guard-v688.php").getAbsolutePath()
                + "\n";
        // v6.8.4: always prepend (pool guard + independent diag).
        // Diag is inert unless MPay is uninstalled / env flag set.
        PhpDiagCore.diagDir(dataDir).mkdirs();
        // v6.8.8: versioned guard filename + OPcache file-cache
        // clear on every start, so a stale compiled guard.php
        // (pre-glob-compat) can never be served to a new pool.
        PhpDiagCore.clearOpcacheFileCache(dataDir);
        byte[] guardBytes = PhpDiagCore.prependPhp(o.poolToken,
                dataDir, o.diagnosticSiteRoot)
                .getBytes(StandardCharsets.UTF_8);
        Files.write(new File(phpData, "guard-v688.php").toPath(),
                guardBytes);
        Files.write(new File(phpData, "guard.php").toPath(),
                guardBytes);
        if (iniFile.getParentFile() != null) iniFile.getParentFile().mkdirs();
        Files.write(iniFile.toPath(), ini.getBytes(StandardCharsets.UTF_8));
        return errorLog;
    }

    /** Read the tail of the PHP error log for display in the APP.
        Reads only the last chunk of the file, however big it grew. */
    public static List<String> readErrorLogTail(File dataDir, int maxLines) {
        List<String> out = new ArrayList<>();
        File f = new File(new File(dataDir, "php"), "php-error.log");
        if (!f.isFile()) return out;
        try (java.io.RandomAccessFile raf =
                     new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0, len - 256 * 1024);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            int from = Math.max(start > 0 ? 1 : 0, lines.length - maxLines);
            for (int i = from; i < lines.length; i++) {
                String l = lines[i].trim();
                if (!l.isEmpty()) out.add(l);
            }
        } catch (IOException ignored) { }
        return out;
    }

    /** Search the PHP error log (case-insensitive substring). */
    public static List<String> searchErrorLog(File dataDir, String keyword,
                                              int maxLines) {
        List<String> all = readErrorLogTail(dataDir, 2000);
        if (keyword == null || keyword.trim().isEmpty()) {
            int from = Math.max(0, all.size() - maxLines);
            return new ArrayList<>(all.subList(from, all.size()));
        }
        String kw = keyword.trim().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String line : all) {
            if (line.toLowerCase(Locale.ROOT).contains(kw)) out.add(line);
        }
        int from = Math.max(0, out.size() - maxLines);
        return new ArrayList<>(out.subList(from, out.size()));
    }

    public static boolean clearErrorLog(File dataDir) {
        File f = new File(new File(dataDir, "php"), "php-error.log");
        try {
            if (f.isFile()) {
                Files.write(f.toPath(), new byte[0]);
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static long errorLogSize(File dataDir) {
        File f = new File(new File(dataDir, "php"), "php-error.log");
        return f.isFile() ? f.length() : 0;
    }

    /**
     * Safe in-APP phpinfo: runs `php-cgi -i` locally and returns plain
     * text. Never served over HTTP, so it cannot leak config to visitors.
     */
    public static String phpInfoText(File binary, File phpIni) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(binary.getAbsolutePath());
            if (phpIni != null && phpIni.isFile()) {
                cmd.add("-c");
                cmd.add(phpIni.getAbsolutePath());
            }
            cmd.add("-i");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().clear();
            pb.environment().put("REDIRECT_STATUS", "200");
            Process proc = pb.start();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread t = pump(proc.getInputStream(), buf, 2 * 1024 * 1024, null);
            Thread e = pump(proc.getErrorStream(),
                    new ByteArrayOutputStream(), 65536, null);
            if (!proc.waitFor(10, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return "phpinfo 运行超时。";
            }
            joinQuiet(t);
            joinQuiet(e);
            String html = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            int bodyStart = html.indexOf("<body>");
            if (bodyStart >= 0) html = html.substring(bodyStart);
            String text = html
                    .replaceAll("(?is)<style.*?</style>", " ")
                    .replaceAll("(?i)</(tr|h1|h2|p|div|table)>", "\n")
                    .replaceAll("(?i)</t[dh]>", " : ")
                    .replaceAll("<[^>]+>", " ")
                    .replace("&nbsp;", " ")
                    .replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&amp;", "&").replace("&quot;", "\"");
            StringBuilder sb = new StringBuilder();
            for (String line : text.split("\n")) {
                String l = line.replaceAll("\\s+", " ").trim();
                if (!l.isEmpty()) sb.append(l).append('\n');
            }
            return sb.length() > 60000
                    ? sb.substring(0, 60000) + "\n…（已截断）"
                    : sb.toString();
        } catch (Exception e) {
            return "phpinfo 没能运行：" + e.getMessage();
        }
    }


    /**
     * Real extension list for one bundled PHP binary: runs
     * `php-cgi -m` with the site's php.ini and returns its module
     * sections verbatim. Never a hard-coded list, so switching the
     * site PHP version changes what is shown (audit fix #6).
     */
    public static String phpModulesText(File binary, File phpIni) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(binary.getAbsolutePath());
            if (phpIni != null && phpIni.isFile()) {
                cmd.add("-c");
                cmd.add(phpIni.getAbsolutePath());
            }
            cmd.add("-m");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().clear();
            pb.environment().put("REDIRECT_STATUS", "200");
            Process proc = pb.start();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Thread t = pump(proc.getInputStream(), buf, 256 * 1024, null);
            Thread e = pump(proc.getErrorStream(), err, 65536, null);
            if (!proc.waitFor(10, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return "扩展清单运行超时。";
            }
            joinQuiet(t);
            joinQuiet(e);
            String out = new String(buf.toByteArray(),
                    StandardCharsets.UTF_8).trim();
            if (out.isEmpty()) {
                String msg = new String(err.toByteArray(),
                        StandardCharsets.UTF_8).trim();
                return "扩展清单没能运行"
                        + (msg.isEmpty() ? "。" : "：" + msg);
            }
            return out;
        } catch (Exception e) {
            return "扩展清单没能运行：" + e.getMessage();
        }
    }

    /** Validate an env var name coming from user config before injection. */
    public static boolean isValidEnvName(String name) {
        if (name == null || name.isEmpty() || name.length() > 64) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || c == '_' || (i > 0 && c >= '0' && c <= '9');
            if (!ok) return false;
        }
        return true;
    }

    /** Keys a site env config must never override: CGI variables and
        process-level knobs that would break out of the sandbox
        (LD_PRELOAD, PHPRC pointing at a rogue php.ini, ...). */
    private static boolean isReservedEnvName(String name) {
        String u = name.toUpperCase(Locale.ROOT);
        return u.startsWith("LD_") || u.startsWith("SCRIPT_")
                || u.startsWith("REQUEST_") || u.startsWith("DOCUMENT_")
                || u.startsWith("SERVER_") || u.startsWith("HTTP_")
                || u.startsWith("CONTENT_") || u.startsWith("PHP_")
                || u.startsWith("PHONE_SERVER_")
                || u.equals("PHPRC") || u.equals("HOME") || u.equals("TMPDIR")
                || u.equals("PATH") || u.equals("REDIRECT_STATUS")
                || u.equals("GATEWAY_INTERFACE") || u.equals("REMOTE_ADDR")
                || u.equals("HTTPS") || u.equals("PATH_INFO")
                || u.equals("PATH_TRANSLATED") || u.equals("QUERY_STRING");
    }

    public static Map<String, String> sanitizeEnv(Map<String, String> in) {
        Map<String, String> out = new LinkedHashMap<>();
        if (in == null) return out;
        for (Map.Entry<String, String> e : in.entrySet()) {
            if (isValidEnvName(e.getKey()) && e.getValue() != null
                    && !isReservedEnvName(e.getKey())) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }
}
