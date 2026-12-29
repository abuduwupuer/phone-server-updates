package com.phoneserver.app.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Composer runner core (pure Java, desktop-testable).
 *
 * The app ships a PHP binary; Composer itself is a .phar the app layer
 * downloads/bundles and passes in. This class owns the safety rules:
 *  - subcommand whitelist (no arbitrary composer plugins/scripts entry
 *    points like `exec` or `run-script`),
 *  - flag whitelist, package-name and version-constraint validation,
 *  - no shell ever: ProcessBuilder with an argv list, so metacharacters
 *    in user input cannot become command injection,
 *  - streamed output lines for the UI console, hard timeout with kill,
 *  - vendor/ missing detection so the UI can offer "install dependencies"
 *    exactly when a site needs it.
 */
public final class ComposerCore {

    private ComposerCore() { }

    public interface OutputListener {
        void onLine(String line, boolean stderr);
    }

    private static final Set<String> COMMANDS = new HashSet<>(Arrays.asList(
            "install", "update", "require", "remove", "dump-autoload",
            "validate", "show", "outdated", "check-platform-reqs",
            "diagnose", "clear-cache", "version", "--version", "about"));

    /** Flags that are safe for every whitelisted command. */
    private static final Set<String> SAFE_FLAGS = new HashSet<>(Arrays.asList(
            "--no-dev", "--prefer-dist", "--optimize-autoloader", "-o",
            "--classmap-authoritative", "-a", "--no-interaction", "-n",
            "--no-progress", "--no-ansi", "--no-scripts", "--dry-run",
            "--with-dependencies", "-w", "--with-all-dependencies", "-W",
            "--ignore-platform-reqs", "--lock", "--no-update",
            "--strict", "--no-check-publish", "--direct", "-D",
            "--tree", "-t", "--latest", "-l", "--minor-only", "-m",
            "--format=json", "--format=text"));

    private static final Pattern PACKAGE =
            Pattern.compile("^[a-z0-9][a-z0-9_.-]*/[a-z0-9][a-z0-9_.-]*$");
    /** Version constraint: ^1.2, ~1.2.3, >=1.0 <2.0, 1.2.*, dev-main ... */
    private static final Pattern CONSTRAINT = Pattern.compile(
            "^[0-9A-Za-z.*+~^<>=!| ,-]+$");
    private static final Pattern PLATFORM_REQ = Pattern.compile(
            "^--ignore-platform-req=(ext-[a-z0-9_-]+|php|php-64bit|lib-[a-z0-9_-]+)$");

    /** Commands whose positional args must be package names. */
    private static boolean takesPackages(String cmd) {
        return cmd.equals("require") || cmd.equals("remove")
                || cmd.equals("update") || cmd.equals("show")
                || cmd.equals("outdated");
    }

    /**
     * Validate composer arguments (without the leading "composer").
     * Returns a plain-Chinese error, or null when the command may run.
     */
    public static String validate(List<String> args) {
        if (args == null || args.isEmpty()) {
            return "先选一个 Composer 命令，比如 install（安装依赖）。";
        }
        String cmd = args.get(0) == null ? "" : args.get(0).trim().toLowerCase(Locale.ROOT);
        if (!COMMANDS.contains(cmd)) {
            return "这个命令不允许在 APP 里运行：" + args.get(0)
                    + "。可用命令：install / update / require / remove / "
                    + "dump-autoload / validate / show / outdated。";
        }
        int packages = 0;
        for (int i = 1; i < args.size(); i++) {
            String a = args.get(i);
            if (a == null || a.trim().isEmpty()) return "参数里有空内容，检查一下。";
            String arg = a.trim();
            // No shell is involved, but reject metacharacters anyway: they
            // are never legitimate here and this keeps logs/UI honest.
            for (int j = 0; j < arg.length(); j++) {
                char c = arg.charAt(j);
                if (c < 0x20 || ";|&$`<>\\\n\r".indexOf(c) >= 0) {
                    return "参数里有不允许的字符：" + arg;
                }
            }
            if (arg.startsWith("-")) {
                if (SAFE_FLAGS.contains(arg) || PLATFORM_REQ.matcher(arg).matches()) {
                    continue;
                }
                return "这个选项不允许：" + arg
                        + "。为了安全，APP 里只能用常用选项（--no-dev、"
                        + "--prefer-dist、-o 等）。";
            }
            // Positional argument.
            if (!takesPackages(cmd)) {
                return "命令 " + cmd + " 不需要参数「" + arg + "」。";
            }
            String pkg = arg;
            String constraint = null;
            int colon = arg.indexOf(':');
            if (colon >= 0) {
                pkg = arg.substring(0, colon);
                constraint = arg.substring(colon + 1);
            }
            if (cmd.equals("show") && pkg.equals("--self")) {
                return "这个选项不允许：" + arg;
            }
            if (!PACKAGE.matcher(pkg.toLowerCase(Locale.ROOT)).matches()) {
                return "包名格式不对：" + arg
                        + "。Composer 包名长这样：vendor/name，比如 monolog/monolog。";
            }
            if (constraint != null
                    && (constraint.isEmpty()
                        || !CONSTRAINT.matcher(constraint).matches())) {
                return "版本约束格式不对：" + arg + "，比如 monolog/monolog:^3.0。";
            }
            packages++;
        }
        if ((cmd.equals("require") || cmd.equals("remove")) && packages == 0) {
            return "命令 " + cmd + " 后面要写包名，比如 "
                    + cmd + " monolog/monolog。";
        }
        return null;
    }

    /** Split a user-typed command line into argv, honoring single/double
        quotes. Returns null on an unterminated quote. */
    public static List<String> parseCommandLine(String line) {
        List<String> out = new ArrayList<>();
        if (line == null) return out;
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean has = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                has = true;
            } else if (Character.isWhitespace(c)) {
                if (has || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
            } else {
                cur.append(c);
            }
        }
        if (quote != 0) return null;
        if (has || cur.length() > 0) out.add(cur.toString());
        // Tolerate a leading "composer" the user may type.
        if (!out.isEmpty() && out.get(0).equalsIgnoreCase("composer")) {
            out.remove(0);
        }
        return out;
    }

    /** Full argv: [php, composer.phar, subcommand, ..., safe defaults]. */
    public static List<String> buildArgv(File phpBinary, File composerPhar,
                                         List<String> args) {
        List<String> argv = new ArrayList<>();
        argv.add(phpBinary.getAbsolutePath());
        argv.add(composerPhar.getAbsolutePath());
        argv.addAll(args);
        // Non-interactive + no ANSI colors in the phone console, and never
        // run package scripts automatically on a phone server.
        if (!args.contains("--no-interaction") && !args.contains("-n")) {
            argv.add("--no-interaction");
        }
        if (!args.contains("--no-ansi")) argv.add("--no-ansi");
        String cmd = args.isEmpty() ? "" : args.get(0);
        if ((cmd.equals("install") || cmd.equals("update") || cmd.equals("require"))
                && !args.contains("--no-scripts")) {
            argv.add("--no-scripts");
        }
        return argv;
    }

    public static final class RunResult {
        public final int exitCode;     // -1 when timed out / failed to start
        public final boolean timedOut;
        public final String error;     // Chinese, null on clean finish
        public final List<String> tail; // last output lines (capped)

        public RunResult(int exitCode, boolean timedOut, String error, List<String> tail) {
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.error = error;
            this.tail = tail;
        }

        public boolean ok() { return exitCode == 0 && !timedOut; }
    }

    private static final int TAIL_LINES = 200;

    /**
     * Run a validated composer command in the site directory, streaming
     * each output line to the listener. Blocks until exit or timeout;
     * the app layer calls this from a background thread.
     *
     * @param extraEnv extra environment (e.g. COMPOSER_HOME inside app
     *                 private storage); may be null. HOME is defaulted to
     *                 the work dir so composer never needs a real home.
     */
    public static RunResult run(File workDir, File phpBinary, File composerPhar,
                                List<String> args, Map<String, String> extraEnv,
                                OutputListener listener, long timeoutMs) {
        List<String> tail = new ArrayList<>();
        String invalid = validate(args);
        if (invalid != null) return new RunResult(-1, false, invalid, tail);
        if (workDir == null || !workDir.isDirectory()) {
            return new RunResult(-1, false, "站点目录不存在。", tail);
        }
        if (phpBinary == null || !phpBinary.isFile()) {
            return new RunResult(-1, false, "PHP 运行时还没准备好，先启动一次服务器。", tail);
        }
        if (composerPhar == null || !composerPhar.isFile()) {
            return new RunResult(-1, false,
                    "Composer 还没下载好。在「监控→文件」里点下载 Composer 再试。", tail);
        }
        ProcessBuilder pb = new ProcessBuilder(buildArgv(phpBinary, composerPhar, args));
        pb.directory(workDir);
        Map<String, String> env = pb.environment();
        env.put("HOME", workDir.getAbsolutePath());
        env.put("COMPOSER_DISABLE_XDEBUG_WARN", "1");
        env.put("COMPOSER_NO_INTERACTION", "1");
        if (extraEnv != null) env.putAll(extraEnv);
        Process proc;
        try {
            proc = pb.start();
        } catch (IOException e) {
            return new RunResult(-1, false, "Composer 启动失败：" + e.getMessage(), tail);
        }
        Thread outThread = pump(proc.getInputStream(), false, listener, tail);
        Thread errThread = pump(proc.getErrorStream(), true, listener, tail);
        long timeout = timeoutMs > 0 ? timeoutMs : 10 * 60_000L;
        boolean finished;
        try {
            finished = proc.waitFor(timeout, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.destroyForcibly();
            return new RunResult(-1, false, "已取消。", tail);
        }
        if (!finished) {
            proc.destroy();
            try {
                if (!proc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                    proc.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                proc.destroyForcibly();
            }
            joinQuietly(outThread);
            joinQuietly(errThread);
            return new RunResult(-1, true,
                    "Composer 运行超时（" + (timeout / 1000)
                            + " 秒）已停止。网络慢的话换个网络再试。", tail);
        }
        joinQuietly(outThread);
        joinQuietly(errThread);
        int code = proc.exitValue();
        return new RunResult(code, false,
                code == 0 ? null : "Composer 退出码 " + code + "，看上面的输出找原因。",
                tail);
    }

    private static Thread pump(final InputStream in, final boolean stderr,
                               final OutputListener listener,
                               final List<String> tail) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (tail) {
                            tail.add(line);
                            while (tail.size() > TAIL_LINES) tail.remove(0);
                        }
                        if (listener != null) {
                            try { listener.onLine(line, stderr); }
                            catch (Exception ignored) { }
                        }
                    }
                } catch (IOException ignored) { }
            }
        }, stderr ? "composer-stderr" : "composer-stdout");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void joinQuietly(Thread t) {
        try { t.join(2_000); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------
    // vendor/ detection
    // ------------------------------------------------------------------

    public static final class VendorStatus {
        public final boolean hasComposerJson;
        public final boolean hasLock;
        public final boolean hasVendorDir;
        public final boolean hasAutoload;
        /** composer.json exists but dependencies were never installed. */
        public final boolean missingVendor;
        public final String projectName;   // from composer.json "name", may be ""
        public final String phpRequirement; // require.php, may be ""
        public final List<String> requiredPackages;

        VendorStatus(boolean json, boolean lock, boolean vendor, boolean autoload,
                     String name, String phpReq, List<String> pkgs) {
            this.hasComposerJson = json;
            this.hasLock = lock;
            this.hasVendorDir = vendor;
            this.hasAutoload = autoload;
            this.missingVendor = json && !autoload;
            this.projectName = name;
            this.phpRequirement = phpReq;
            this.requiredPackages = pkgs;
        }

        /** One-line Chinese status for the site card. */
        public String summary() {
            if (!hasComposerJson) return "这个站点没有 composer.json，不需要 Composer。";
            if (missingVendor) {
                return "检测到 composer.json，但依赖还没安装（缺 vendor/autoload.php）。"
                        + "点「安装依赖」运行 composer install。";
            }
            return "依赖已安装（vendor/autoload.php 存在）"
                    + (hasLock ? "。" : "，但没有 composer.lock，建议运行一次 install 生成。");
        }
    }

    public static VendorStatus inspect(File siteRoot) {
        boolean json = false, lock = false, vendor = false, autoload = false;
        String name = "", phpReq = "";
        List<String> pkgs = new ArrayList<>();
        if (siteRoot != null && siteRoot.isDirectory()) {
            File cj = new File(siteRoot, "composer.json");
            json = cj.isFile();
            lock = new File(siteRoot, "composer.lock").isFile();
            File vd = new File(siteRoot, "vendor");
            vendor = vd.isDirectory();
            autoload = new File(vd, "autoload.php").isFile();
            if (json) {
                try {
                    String text = new String(Files.readAllBytes(cj.toPath()),
                            StandardCharsets.UTF_8);
                    name = jsonString(text, "name");
                    phpReq = requireValue(text, "php");
                    pkgs = requireKeys(text);
                } catch (IOException ignored) { }
            }
        }
        return new VendorStatus(json, lock, vendor, autoload, name, phpReq, pkgs);
    }

    /** Suggested first command for the UI button, or null when unneeded. */
    public static List<String> suggestedInstall(VendorStatus status) {
        if (status == null || !status.missingVendor) return null;
        return new ArrayList<>(Arrays.asList(
                "install", "--no-dev", "--prefer-dist", "--optimize-autoloader"));
    }

    // Minimal composer.json peeking (no JSON library in the core). These
    // only feed display/detection, never a security decision.

    private static String jsonString(String json, String key) {
        Matcher m = Pattern.compile(
                "\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    private static String requireBlock(String json) {
        Matcher m = Pattern.compile("\"require\"\\s*:\\s*\\{").matcher(json);
        if (!m.find()) return "";
        int start = m.end();
        int depth = 1;
        int i = start;
        boolean inStr = false;
        while (i < json.length() && depth > 0) {
            char c = json.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}') depth--;
            i++;
        }
        return json.substring(start, Math.max(start, i - 1));
    }

    private static String requireValue(String json, String pkg) {
        String block = requireBlock(json);
        Matcher m = Pattern.compile(
                "\"" + Pattern.quote(pkg) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(block);
        return m.find() ? m.group(1) : "";
    }

    private static List<String> requireKeys(String json) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"\\s*:").matcher(requireBlock(json));
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** Environment the app layer should pass (kept here for one source of truth). */
    public static Map<String, String> defaultEnv(File composerHome, File cacheDir) {
        Map<String, String> env = new HashMap<>();
        if (composerHome != null) {
            env.put("COMPOSER_HOME", composerHome.getAbsolutePath());
        }
        if (cacheDir != null) {
            env.put("COMPOSER_CACHE_DIR", cacheDir.getAbsolutePath());
        }
        return env;
    }
}
