package com.phoneserver.app.core;

import java.io.File;

/**
 * Independent PHP diagnostic system (v6.8.4, extended v6.8.5).
 * v6.8.5: real device /install still empty-500 with no diag record.
 * Checked flaw: diag switch read getenv('PHONE_SERVER_DIAG'), but
 * FastCGI params land in $_SERVER (variables_order=GPCS, no E), so
 * the env switch never fired on the pool path. Now $_SERVER too.
 * Adds BOOT_01..10 markers (01/02 written by prepend itself = proof
 * it executed; later stages inferred at shutdown from included
 * files/classes), a standalone token-gated diagnostic entry (no
 * ThinkPHP/Composer/DB) self-probed over loopback at start, and a
 * full environment snapshot. Errors to private logs only.
 */
public final class PhpDiagCore {

    private PhpDiagCore() { }

    public static File diagDir(File dataDir) {
        return new File(dataDir, "diagnostics/mpay");
    }

    public static File diagLog(File dataDir) {
        return new File(diagDir(dataDir), "mpay-diagnostic.log");
    }

    public static File lastBootFile(File dataDir) {
        return new File(diagDir(dataDir), "last-boot.txt");
    }

    public static File diagEntryFile(File dataDir) {
        return new File(new File(dataDir, "php"), "veyr-diag.php");
    }

    /** v6.8.6 minimal ThinkPHP probe entry (token-gated). */
    public static File tpEntryFile(File dataDir) {
        return new File(new File(dataDir, "php"), "veyr-tp.php");
    }

    private static String phpStr(String s) {
        return "'" + (s == null ? "" : s.replace("\\", "\\\\")
                .replace("'", "\\'")) + "'";
    }

    private static final String[] REQUIRED_EXT = {
        "pdo", "pdo_mysql", "mysqli", "mbstring", "openssl", "curl",
        "fileinfo", "json", "xml", "dom", "gd", "zip", "session",
        "tokenizer", "bcmath", "ctype", "iconv", "redis"};

    private static String extListPhp() {
        StringBuilder sb = new StringBuilder("[");
        for (String e : REQUIRED_EXT) {
            if (sb.length() > 1) sb.append(",");
            sb.append('\'').append(e).append('\'');
        }
        return sb.append(']').toString();
    }

    private static String writeClosures(String log, String alt,
                                        String bootFile, String altBoot) {
        return " $__ps_log = " + phpStr(log) + ";\n"
            + " $__ps_alt = " + phpStr(alt) + ";\n"
            + " $__ps_bootf = " + phpStr(bootFile) + ";\n"
            + " $__ps_altboot = " + phpStr(altBoot) + ";\n"
            + " $__ps_write = static function ($line) use ($__ps_log, $__ps_alt) {\n"
            + "  $line = '[' . date('Y-m-d H:i:s') . '] ' . $line . \"\\n\";\n"
            + "  foreach ([$__ps_log, $__ps_alt] as $f) {\n"
            + "   if ($f === '') continue;\n"
            + "   try { $d = dirname($f); if (!is_dir($d)) @mkdir($d, 0777, true);\n"
            + "    if (@file_put_contents($f, $line, FILE_APPEND | LOCK_EX) !== false) return;\n"
            + "   } catch (Throwable $e) { }\n"
            + "  }\n"
            + "  try { @error_log('[veyr-diag] ' . trim($line)); } catch (Throwable $e) { }\n"
            + "  try { @file_put_contents('php://stderr', '[veyr-diag] ' . $line); } catch (Throwable $e) { }\n"
            + " };\n"
            + " $__ps_clean = static function ($s) {\n"
            + "  $s = preg_replace('#(password|passwd|pwd|token|secret|key)\\s*[=:]\\s*\\S+#i', '$1=***', (string)$s);\n"
            + "  return substr(str_replace([\"\\r\", \"\\n\"], ' ', $s), 0, 600);\n"
            + " };\n"
            + " $__ps_boot = static function ($stage) use ($__ps_write, $__ps_bootf, $__ps_altboot) {\n"
            + "  $__ps_write($stage);\n"
            + "  foreach ([$__ps_bootf, $__ps_altboot] as $f) {\n"
            + "   if ($f === '') continue;\n"
            + "   try { $d = dirname($f); if (!is_dir($d)) @mkdir($d, 0777, true);\n"
            + "    if (@file_put_contents($f, $stage . ' ' . date('Y-m-d H:i:s') . \"\\n\", LOCK_EX) !== false) return;\n"
            + "   } catch (Throwable $e) { }\n"
            + "  }\n"
            + " };\n";
    }


    /**
     * v6.8.7 glob polyfill; v6.8.8 hotfix: real device still
     * reported "Call to undefined function think\glob()" with
     * v6.8.7, so the global-only definition did not take effect
     * there (stale OPcache file-cache serving the old guard.php
     * compiled unit and/or namespace fallback not resolving in
     * that build). Fixes, all in the always-on prepend, before
     * ThinkPHP App.php runs:
     * 1) explicit namespace functions think\glob, think\route\glob,
     *    think\log\driver\glob,
     *    think\console\command\optimize\glob,
     *    app\service\payment\plugin\glob,
     *    app\service\system\install\glob (every glob() call site
     *    namespace in MPay v1.4.0, checked in the template zip);
     * 2) implementation __veyr_glob_impl with its own wildcard
     *    matcher -- no fnmatch dependency (fnmatch is POSIX and
     *    may also be absent in the Android build, which would
     *    have made the v6.8.7 polyfill return empty scans);
     * 3) guard file renamed guard-v688.php (PhpCgiCore) so a
     *    stale OPcache file-cache entry for guard.php can never
     *    be served again; pool is recreated on every start.
     * Native glob (PHP 8.5/host) is used when present: namespace
     * wrappers delegate to \glob, global glob is only defined
     * when missing. No MPay/vendor file is modified.
     */
    public static String globPolyfillPhp() {
        StringBuilder sb = new StringBuilder();
        sb.append("namespace {\n");
        sb.append(" if (!defined('GLOB_ONLYDIR')) {\n"
            + "  foreach (['GLOB_ERR'=>1,'GLOB_MARK'=>2,'GLOB_NOSORT'=>4,"
            + "'GLOB_NOCHECK'=>16,'GLOB_NOESCAPE'=>64,'GLOB_BRACE'=>1024,"
            + "'GLOB_ONLYDIR'=>8192] as $__ps_gk => $__ps_gv) {"
            + " if (!defined($__ps_gk)) define($__ps_gk, $__ps_gv); }\n"
            + "  unset($__ps_gk, $__ps_gv);\n }\n");
        sb.append(" if (!function_exists('__veyr_glob_match')) {\n"
            + "  function __veyr_glob_match($pat, $name, $noesc) {\n"
            + "   $re = ''; $len = strlen($pat);\n"
            + "   for ($i = 0; $i < $len; $i++) {\n"
            + "    $c = $pat[$i];\n"
            + "    if ($c === '*' ) { $re .= '[^/]*'; continue; }\n"
            + "    if ($c === '?') { $re .= '[^/]'; continue; }\n"
            + "    if ($c === '\\\\' && !$noesc && $i + 1 < $len) { $re .= preg_quote($pat[++$i], '#'); continue; }\n"
            + "    if ($c === '[') {\n"
            + "     $j = $i + 1; if ($j < $len && ($pat[$j] === '!' || $pat[$j] === '^')) $j++;\n"
            + "     if ($j < $len && $pat[$j] === ']') $j++;\n"
            + "     while ($j < $len && $pat[$j] !== ']') $j++;\n"
            + "     if ($j < $len) { $cls = substr($pat, $i + 1, $j - $i - 1);\n"
            + "      if ($cls !== '' && $cls[0] === '!') $cls = '^' . substr($cls, 1);\n"
            + "      $re .= '[' . str_replace('\\\\', '\\\\\\\\', $cls) . ']'; $i = $j; continue; }\n"
            + "    }\n"
            + "    $re .= preg_quote($c, '#');\n"
            + "   }\n"
            + "   return (bool)preg_match('#^' . $re . '$#D', $name);\n"
            + "  }\n }\n");
        sb.append(" if (!function_exists('__veyr_glob_impl')) {\n"
            + "  function __veyr_glob_impl($pattern, $flags = 0) {\n"
            + "   $flags = (int)$flags; $pattern = (string)$pattern;\n"
            + "   if ($pattern === '') return ($flags & 16) ? [''] : [];\n"
            + "   if (($flags & 1024) && preg_match('/\\\\{([^{}]*,[^{}]*)\\\\}/', $pattern, $m, PREG_OFFSET_CAPTURE)) {\n"
            + "    $out = [];\n"
            + "    foreach (explode(',', $m[1][0]) as $alt) {\n"
            + "     $sub = substr($pattern, 0, $m[0][1]) . $alt . substr($pattern, $m[0][1] + strlen($m[0][0]));\n"
            + "     foreach (__veyr_glob_impl($sub, $flags & ~1024) as $hit) $out[] = $hit;\n"
            + "    }\n"
            + "    if (!($flags & 4)) sort($out, SORT_STRING);\n"
            + "    return $out;\n"
            + "   }\n"
            + "   $abs = ($pattern[0] === '/');\n"
            + "   $parts = explode('/', $pattern);\n"
            + "   $dirs = [$abs ? '' : '.']; $last = count($parts) - 1;\n"
            + "   foreach ($parts as $i => $part) {\n"
            + "    if ($i === 0 && $abs) continue;\n"
            + "    if ($part === '') { if ($i !== $last) continue; else break; }\n"
            + "    $wild = (bool)preg_match('/(?<!\\\\\\\\)[*?[]/', $part);\n"
            + "    $next = [];\n"
            + "    foreach ($dirs as $dir) {\n"
            + "     if (!$wild) {\n"
            + "      $lit = ($flags & 64) ? $part : stripcslashes($part);\n"
            + "      $cand = ($dir === '' ? '/' : $dir . '/') . $lit;\n"
            + "      if (file_exists($cand) || is_link($cand)) $next[] = $cand;\n"
            + "      continue;\n"
            + "     }\n"
            + "     $scan = ($dir === '' ? '/' : $dir);\n"
            + "     $names = null;\n"
            + "     try { $names = scandir($scan); } catch (Throwable $e) { $names = false; }\n"
            + "     if ($names === false || $names === null) continue;\n"
            + "     foreach ($names as $name) {\n"
            + "      if ($name === '.' || $name === '..') continue;\n"
            + "      if ($name[0] === '.' && $part[0] !== '.') continue;\n"
            + "      if (__veyr_glob_match($part, $name, (bool)($flags & 64)))"
            + " $next[] = ($dir === '' ? '/' : $dir . '/') . $name;\n"
            + "     }\n"
            + "    }\n"
            + "    $dirs = $next; if (!$dirs) break;\n"
            + "   }\n"
            + "   $out = [];\n"
            + "   foreach ($dirs as $hit) {\n"
            + "    if (($flags & 8192) && !is_dir($hit)) continue;\n"
            + "    if (!$abs && strpos($hit, './') === 0 && strpos($pattern, './') !== 0) $hit = substr($hit, 2);\n"
            + "    if (($flags & 2) && is_dir($hit) && substr($hit, -1) !== '/') $hit .= '/';\n"
            + "    $out[] = $hit;\n"
            + "   }\n"
            + "   if (!$out && ($flags & 16)) return [$pattern];\n"
            + "   if (!($flags & 4)) sort($out, SORT_STRING);\n"
            + "   return $out;\n"
            + "  }\n }\n");
        sb.append(" if (!function_exists('glob')) {\n"
            + "  function glob($pattern, $flags = 0) {"
            + " return __veyr_glob_impl($pattern, $flags); }\n }\n");
        sb.append("}\n");
        String[] ns = {"think", "think\\route", "think\\log\\driver",
            "think\\console\\command\\optimize",
            "app\\service\\payment\\plugin",
            "app\\service\\system\\install"};
        for (String n : ns) {
            sb.append("namespace ").append(n).append(" {\n")
              .append(" if (!function_exists('").append(n).append("\\\\glob')) {\n")
              .append("  function glob($pattern, $flags = 0) {"
                      + " return \\glob($pattern, $flags); }\n }\n}\n");
        }
        return sb.toString();
    }

    public static String prependPhp(String poolToken, File dataDir,
                                    String siteRoot) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?php\n// Generated by VEYR v6.8.8: pool guard + glob compat + diag.\nnamespace {\n");
        if (poolToken != null && !poolToken.isEmpty()) {
            sb.append("$__ps_t = $_SERVER['PHONE_SERVER_TOKEN'] ?? '';\n")
              .append("if (!is_string($__ps_t) || !hash_equals('")
              .append(poolToken.replaceAll("[^A-Za-z0-9]", ""))
              .append("', $__ps_t)) { http_response_code(403);"
                      + " echo 'Forbidden'; exit; }\n")
              .append("unset($__ps_t);\n");
        }
        sb.append("}\n");
        sb.append(globPolyfillPhp());
        sb.append("namespace {\n");
        String log = diagLog(dataDir).getAbsolutePath();
        String alt = siteRoot == null ? ""
                : new File(siteRoot, "runtime/mpay-diagnostic.log")
                        .getAbsolutePath();
        String boot = lastBootFile(dataDir).getAbsolutePath();
        String altBoot = siteRoot == null ? ""
                : new File(siteRoot, "runtime/last-boot.txt")
                        .getAbsolutePath();
        String lock = siteRoot == null ? ""
                : new File(siteRoot, "runtime/install.lock")
                        .getAbsolutePath();
        String runtime = siteRoot == null ? ""
                : new File(siteRoot, "runtime").getAbsolutePath();
        sb.append("$__ps_diag_on = (getenv('PHONE_SERVER_DIAG') === '1')"
                + " || (($_SERVER['PHONE_SERVER_DIAG'] ?? '') === '1')");
        if (!lock.isEmpty()) {
            sb.append(" || !file_exists(").append(phpStr(lock)).append(")");
        }
        sb.append(";\n");
        sb.append("if ($__ps_diag_on) {\n");
        sb.append(writeClosures(log, alt, boot, altBoot));
        sb.append(" $__ps_runtime = ").append(phpStr(runtime)).append(";\n");
        sb.append(" $__ps_req = preg_replace('/[^A-Za-z0-9_-]/', '',"
                + " (string)($_SERVER['PHONE_SERVER_REQ_ID'] ?? ''));\n");
        sb.append(" $__ps_boot('BOOT_01 REQUEST_START PHP_REQUEST_ENTER req=' . $__ps_req);\n");
        // v6.8.6: output-buffer callback runs at the very end of
        // the request, AFTER ThinkPHP's own exception/shutdown
        // rendering (our shutdown function was registered first,
        // so it runs before ThinkPHP appShutdown and can see a
        // stale 200). The callback logs the final status + body
        // size actually sent, classifying who produced a 500.
        sb.append(" try { ob_start(static function ($buf) use ($__ps_write, $__ps_req) {\n"
                + "  try { $__ps_write('RESPONSE_SEND req=' . $__ps_req"
                + " . ' status=' . http_response_code()"
                + " . ' buffer_chunk_bytes=' . strlen((string)$buf)"
                + " . ' headers_sent=' . (headers_sent() ? '1' : '0')); }"
                + " catch (Throwable $e) { }\n"
                + "  return $buf; }); } catch (Throwable $e) { }\n");
        sb.append(" try {\n"
                + "  $__ps_uri = parse_url($_SERVER['REQUEST_URI'] ?? '', PHP_URL_PATH);\n"
                + "  $__ps_ext = []; $__ps_missing = [];\n"
                + "  foreach (" + extListPhp() + " as $e) { if (extension_loaded($e)) $__ps_ext[] = $e; else $__ps_missing[] = $e; }\n"
                + "  $__ps_uid = function_exists('posix_getuid') ? posix_getuid() : (function_exists('getmyuid') ? getmyuid() : -1);\n"
                + "  $__ps_rp = ($__ps_runtime !== '' && file_exists($__ps_runtime)) ? substr(sprintf('%o', fileperms($__ps_runtime)), -4) : 'missing';\n"
                + "  $__ps_write('env php=' . PHP_VERSION . ' sapi=' . PHP_SAPI"
                + " . ' binary=' . (defined('PHP_BINARY') ? PHP_BINARY : '')"
                + " . ' ini=' . (php_ini_loaded_file() ?: 'none')"
                + " . ' ext_dir=' . ini_get('extension_dir')"
                + " . ' uid=' . $__ps_uid . ' cwd=' . getcwd()"
                + " . ' method=' . ($_SERVER['REQUEST_METHOD'] ?? '')"
                + " . ' uri=' . $__ps_uri"
                + " . ' docroot=' . ($_SERVER['DOCUMENT_ROOT'] ?? '')"
                + " . ' script=' . ($_SERVER['SCRIPT_FILENAME'] ?? '')"
                + " . ' path_info=' . ($_SERVER['PATH_INFO'] ?? '')"
                + " . ' ext=' . implode(',', $__ps_ext)"
                + " . ' missing_ext=' . implode(',', $__ps_missing)"
                + " . ' session_path=' . ini_get('session.save_path')"
                + " . ' session_writable=' . (is_writable((string)ini_get('session.save_path')) ? '1' : '0')"
                + " . ' runtime_perms=' . $__ps_rp"
                + " . ' runtime_writable=' . ($__ps_runtime !== '' && is_writable($__ps_runtime) ? '1' : '0')"
                + " . ' open_basedir=' . ini_get('open_basedir')"
                + " . ' disable=' . ini_get('disable_functions')"
                + " . ' glob=' . (function_exists('glob') ? '1' : '0')"
                + " . ' glob_user=' . (function_exists('glob') && (new ReflectionFunction('glob'))->isUserDefined() ? '1' : '0')"
                + " . ' glob_onlydir_const=' . (defined('GLOB_ONLYDIR') ? GLOB_ONLYDIR : 'undef')"
                + " . ' upload_tmp=' . ini_get('upload_tmp_dir')"
                + " . ' mem=' . ini_get('memory_limit')"
                + " . ' max_exec=' . ini_get('max_execution_time')"
                + " . ' tz=' . date_default_timezone_get());\n"
                + " } catch (Throwable $e) { $__ps_write('env-snapshot-failed ' . $__ps_clean($e->getMessage())); }\n");
        sb.append(" set_error_handler(static function ($no, $str, $file, $line) use ($__ps_write, $__ps_clean) {\n"
                + "  $__ps_write('php-error no=' . $no . ' ' . $__ps_clean($str) . ' at ' . $file . ':' . $line);\n"
                + "  return false;\n"
                + " });\n");
        sb.append(" set_exception_handler(static function ($e) use ($__ps_write, $__ps_clean) {\n"
                + "  $__ps_write('exception ' . get_class($e) . ' ' . $__ps_clean($e->getMessage()) . ' at ' . $e->getFile() . ':' . $e->getLine());\n"
                + "  try { $n = 0; foreach ($e->getTrace() as $fr) { if (++$n > 8) break;"
                + " $__ps_write('trace ' . ($fr['class'] ?? '') . ($fr['type'] ?? '') . ($fr['function'] ?? '')"
                + " . ' at ' . ($fr['file'] ?? '?') . ':' . ($fr['line'] ?? 0)); } } catch (Throwable $x) { }\n"
                + "  if (!headers_sent()) { http_response_code(500); header('Content-Type: text/plain; charset=utf-8'); }\n"
                + "  echo '服务暂时出现问题，请稍后重试 (diag)';\n"
                + " });\n");
        sb.append(" $__ps_seen = [];\n"
                + " try { spl_autoload_register(static function ($cls) use ($__ps_write, &$__ps_seen) {\n"
                + "  $l = strtolower($cls);\n"
                + "  if (!isset($__ps_seen['tp']) && strpos($l, 'think\\\\') === 0) { $__ps_seen['tp'] = 1; $__ps_write('BOOT_04 thinkphp-core-loading ' . $cls); }\n"
                + "  if (!isset($__ps_seen['ctl']) && preg_match('#(^|\\\\\\\\)controller\\\\\\\\#', $l)) { $__ps_seen['ctl'] = 1; $__ps_write('BOOT_09 controller-loading ' . $cls); }\n"
                + " }, true, true); } catch (Throwable $e) { }\n");
        sb.append(" $__ps_boot('BOOT_02 diag-initialized req=' . $__ps_req);\n");
        sb.append(" try { $__ps_cg = function_exists('think\\glob');"
                + " $__ps_write('COMPAT_GLOB_FILE_LOADED v688 guard-v688.php');"
                + " $__ps_write('COMPAT_GLOB_FUNCTION_EXISTS think=' . ($__ps_cg ? '1' : '0')"
                + " . ' global=' . (function_exists('glob') ? '1' : '0')"
                + " . ' think_route=' . (function_exists('think\\route\\glob') ? '1' : '0'));"
                + " $__ps_root2 = " + "''" + ";"
                + " $__ps_cfg = $__ps_cg && $__ps_runtime !== '' ? \\think\\glob(dirname($__ps_runtime) . '/config/*.php') : [];"
                + " $__ps_rte = $__ps_cg && $__ps_runtime !== '' ? \\think\\glob(dirname($__ps_runtime) . '/route/*.php') : [];"
                + " $__ps_write('COMPAT_GLOB_TEST_PASSED config_scan=' . (is_array($__ps_cfg) ? count($__ps_cfg) : -1)"
                + " . ' route_scan=' . (is_array($__ps_rte) ? count($__ps_rte) : -1));"
                + " $__ps_write('COMPAT_GLOB_DIRECTORY_SCAN_PASSED config=' . (is_array($__ps_cfg) && count($__ps_cfg) > 0 ? '1' : '0')"
                + " . ' route=' . (is_array($__ps_rte) && count($__ps_rte) > 0 ? '1' : '0'));"
                + " } catch (Throwable $e) { $__ps_write('COMPAT_GLOB_FAILED ' . $__ps_clean($e->getMessage())); }\n");
        sb.append(" register_shutdown_function(static function () use ($__ps_write, $__ps_clean, $__ps_boot, $__ps_req) {\n"
                + "  $err = error_get_last();\n"
                + "  $fatal = $err && in_array($err['type'], [E_ERROR, E_PARSE, E_CORE_ERROR, E_COMPILE_ERROR, E_USER_ERROR], true);\n"
                + "  $stages = ['BOOT_01', 'BOOT_02']; $lastInc = [];\n"
                + "  try {\n"
                + "   foreach (get_included_files() as $f) {\n"
                + "    $n = str_replace('\\\\', '/', $f); $lastInc[] = basename($n);\n"
                + "    if (substr($n, -19) === 'vendor/autoload.php') $stages[] = 'BOOT_03';\n"
                + "    if (strpos($n, 'topthink/framework') !== false || substr($n, -16) === 'thinkphp/base.php') $stages[] = 'BOOT_04';\n"
                + "    if (substr($n, -14) === 'config/app.php') $stages[] = 'BOOT_05';\n"
                + "    if (preg_match('#/route/[^/]+\\.php$#', $n)) $stages[] = 'BOOT_08';\n"
                + "    if (preg_match('#/controller/[^/]+\\.php$#i', $n)) $stages[] = 'BOOT_09';\n"
                + "    if (strpos($n, '/runtime/temp/') !== false) $stages[] = 'BOOT_10';\n"
                + "   }\n"
                + "   if (class_exists('think\\\\facade\\\\Env', false) || class_exists('think\\\\Env', false)) $stages[] = 'BOOT_06';\n"
                + "   if (session_status() === PHP_SESSION_ACTIVE || class_exists('think\\\\Session', false)) $stages[] = 'BOOT_07';\n"
                + "   if (class_exists('think\\\\Route', false)) $stages[] = 'BOOT_08';\n"
                + "  } catch (Throwable $e) { }\n"
                + "  $stages = array_values(array_unique($stages)); sort($stages);\n"
                + "  $last = $stages ? end($stages) : 'BOOT_00';\n"
                + "  $__ps_write('shutdown req=' . $__ps_req . ' status=' . http_response_code()"
                + " . ' out_bytes=' . (ob_get_level() > 0 ? ob_get_length() : -1)"
                + " . ' stages=' . implode(',', $stages)"
                + " . ' included=' . count($lastInc)"
                + " . ' last_included=' . implode(',', array_slice($lastInc, -6))"
                + " . ($fatal ? ' FATAL no=' . $err['type'] . ' ' . $__ps_clean($err['message']) . ' at ' . $err['file'] . ':' . $err['line'] : ''));\n"
                + "  $__ps_boot('BOOT_LAST ' . $last . ' status=' . http_response_code()"
                + " . ($fatal ? ' FATAL ' . $__ps_clean($err['message']) . ' at ' . $err['file'] . ':' . $err['line'] : ''));\n"
                + " });\n");
        sb.append("}\nunset($__ps_diag_on);\n}\n");
        return sb.toString();
    }

    /** Standalone diagnostic entry: no ThinkPHP/Composer/DB/secrets.
        Served only behind a per-start random token (Java gate). */
    public static String diagEntryPhp(File dataDir, String siteRoot) {
        String log = diagLog(dataDir).getAbsolutePath();
        String alt = siteRoot == null ? ""
                : new File(siteRoot, "runtime/mpay-diagnostic.log")
                        .getAbsolutePath();
        String boot = lastBootFile(dataDir).getAbsolutePath();
        String altBoot = siteRoot == null ? ""
                : new File(siteRoot, "runtime/last-boot.txt")
                        .getAbsolutePath();
        String runtime = siteRoot == null ? ""
                : new File(siteRoot, "runtime").getAbsolutePath();
        StringBuilder sb = new StringBuilder();
        sb.append("<?php\n// VEYR standalone diag entry (v6.8.5).\n");
        sb.append("header('Content-Type: text/plain; charset=utf-8');\n");
        sb.append("header('Cache-Control: no-store');\n");
        sb.append(writeClosures(log, alt, boot, altBoot));
        sb.append(" $__ps_runtime = ").append(phpStr(runtime)).append(";\n");
        sb.append(" $__ps_boot('BOOT_DIAG standalone-entry-executed');\n");
        sb.append(" echo \"VEYR-DIAG-OK\\n\";\n");
        sb.append(" try {\n"
                + "  $__ps_ext = []; $__ps_missing = [];\n"
                + "  foreach (" + extListPhp() + " as $e) { if (extension_loaded($e)) $__ps_ext[] = $e; else $__ps_missing[] = $e; }\n"
                + "  $__ps_uid = function_exists('posix_getuid') ? posix_getuid() : (function_exists('getmyuid') ? getmyuid() : -1);\n"
                + "  echo 'php=' . PHP_VERSION . \"\\n\";\n"
                + "  echo 'sapi=' . PHP_SAPI . \"\\n\";\n"
                + "  echo 'binary=' . (defined('PHP_BINARY') ? PHP_BINARY : '') . \"\\n\";\n"
                + "  echo 'ini=' . (php_ini_loaded_file() ?: 'none') . \"\\n\";\n"
                + "  echo 'extension_dir=' . ini_get('extension_dir') . \"\\n\";\n"
                + "  echo 'uid=' . $__ps_uid . \"\\n\";\n"
                + "  echo 'cwd=' . getcwd() . \"\\n\";\n"
                + "  echo 'document_root=' . ($_SERVER['DOCUMENT_ROOT'] ?? '') . \"\\n\";\n"
                + "  echo 'script_filename=' . ($_SERVER['SCRIPT_FILENAME'] ?? '') . \"\\n\";\n"
                + "  echo 'path_info=' . ($_SERVER['PATH_INFO'] ?? '') . \"\\n\";\n"
                + "  echo 'request_uri_path=' . parse_url($_SERVER['REQUEST_URI'] ?? '', PHP_URL_PATH) . \"\\n\";\n"
                + "  echo 'open_basedir=' . ini_get('open_basedir') . \"\\n\";\n"
                + "  echo 'disable_functions=' . ini_get('disable_functions') . \"\\n\";\n"
                + "  echo 'glob_exists=' . (function_exists('glob') ? '1' : '0') . \"\\n\";\n"
                + "  echo 'glob_user_defined=' . (function_exists('glob') && (new ReflectionFunction('glob'))->isUserDefined() ? '1' : '0') . \"\\n\";\n"
                + "  echo 'glob_onlydir_const=' . (defined('GLOB_ONLYDIR') ? GLOB_ONLYDIR : 'undef') . \"\\n\";\n"
                + "  echo 'think_glob_exists=' . (function_exists('think\\glob') ? '1' : '0') . \"\\n\";\n"
                + "  echo 'compat_glob_file_loaded=v688' . \"\\n\";\n"
                + "  echo 'glob_selftest=' . (function_exists('glob') ? count(glob($__ps_runtime . '/*')) : -1) . \"\\n\";\n"
                + "  echo 'session_save_path=' . ini_get('session.save_path') . \"\\n\";\n"
                + "  echo 'upload_tmp_dir=' . ini_get('upload_tmp_dir') . \"\\n\";\n"
                + "  echo 'memory_limit=' . ini_get('memory_limit') . \"\\n\";\n"
                + "  echo 'max_execution_time=' . ini_get('max_execution_time') . \"\\n\";\n"
                + "  echo 'timezone=' . date_default_timezone_get() . \"\\n\";\n"
                + "  echo 'ext_loaded=' . implode(',', $__ps_ext) . \"\\n\";\n"
                + "  echo 'ext_missing=' . implode(',', $__ps_missing) . \"\\n\";\n"
                + " } catch (Throwable $e) { echo 'env_failed=' . $__ps_clean($e->getMessage()) . \"\\n\"; }\n");
        sb.append(" try {\n"
                + "  $r = $__ps_runtime;\n"
                + "  echo 'runtime=' . $r . \"\\n\";\n"
                + "  echo 'runtime_exists=' . (is_dir($r) ? '1' : '0') . \"\\n\";\n"
                + "  echo 'runtime_perms=' . (file_exists($r) ? substr(sprintf('%o', fileperms($r)), -4) : 'missing') . \"\\n\";\n"
                + "  $probe = $r . '/.veyr-diag-probe'; $probe2 = $probe . '.renamed';\n"
                + "  $w = @file_put_contents($probe, 'veyr-probe');\n"
                + "  echo 'runtime_write=' . ($w !== false ? '1' : '0') . \"\\n\";\n"
                + "  echo 'runtime_read=' . (@file_get_contents($probe) === 'veyr-probe' ? '1' : '0') . \"\\n\";\n"
                + "  echo 'runtime_rename=' . (@rename($probe, $probe2) ? '1' : '0') . \"\\n\";\n"
                + "  echo 'runtime_delete=' . (@unlink($probe2) ? '1' : '0') . \"\\n\";\n"
                + " } catch (Throwable $e) { echo 'runtime_probe_failed=' . $__ps_clean($e->getMessage()) . \"\\n\"; }\n");
        sb.append(" try {\n"
                + "  $ok = @session_start();\n"
                + "  echo 'session_start=' . ($ok ? '1' : '0') . \"\\n\";\n"
                + "  if ($ok) { $_SESSION['veyr_diag'] = 1; echo 'session_write=' . (($_SESSION['veyr_diag'] ?? 0) === 1 ? '1' : '0') . \"\\n\"; @session_write_close(); }\n"
                + " } catch (Throwable $e) { echo 'session_failed=' . $__ps_clean($e->getMessage()) . \"\\n\"; }\n");
        sb.append(" $__ps_write('diag-entry done');\n");
        return sb.toString();
    }

    /** v6.8.6 minimal ThinkPHP probe: loads Composer autoload and
        initializes the framework app (config/env/services) but
        runs no route/controller/DB. Token-gated by Java like the
        standalone diag entry. Separates "ThinkPHP bootstrap
        dies" from "install route/controller/view dies". */
    public static String tpEntryPhp(File dataDir, String siteRoot) {
        String log = diagLog(dataDir).getAbsolutePath();
        String alt = siteRoot == null ? ""
                : new File(siteRoot, "runtime/mpay-diagnostic.log")
                        .getAbsolutePath();
        String boot = lastBootFile(dataDir).getAbsolutePath();
        String altBoot = siteRoot == null ? ""
                : new File(siteRoot, "runtime/last-boot.txt")
                        .getAbsolutePath();
        StringBuilder sb = new StringBuilder();
        sb.append("<?php\n// VEYR minimal ThinkPHP probe (v6.8.6).\n");
        sb.append("header('Content-Type: text/plain; charset=utf-8');\n");
        sb.append("header('Cache-Control: no-store');\n");
        sb.append(writeClosures(log, alt, boot, altBoot));
        sb.append(" $__ps_root = ").append(phpStr(siteRoot)).append(";\n");
        sb.append(" $__ps_boot('TP_01 probe-entered');\n");
        sb.append(" try {\n"
                + "  require $__ps_root . '/vendor/autoload.php';\n"
                + "  $__ps_boot('TP_02 COMPOSER_LOAD ok');\n"
                + "  $app = new think\\App($__ps_root . '/');\n"
                + "  $__ps_boot('TP_03 THINKPHP_BOOTSTRAP app-created');\n"
                + "  $app->initialize();\n"
                + "  $__ps_boot('TP_04 APP_CONFIG_LOAD ENV_LOAD initialize-ok');\n"
                + "  echo \"VEYR-TP-OK\\n\";\n"
                + "  echo 'root=' . $app->getRootPath() . \"\\n\";\n"
                + "  echo 'runtime=' . $app->getRuntimePath() . \"\\n\";\n"
                + "  echo 'debug=' . ($app->isDebug() ? '1' : '0') . \"\\n\";\n"
                + " } catch (Throwable $e) {\n"
                + "  $__ps_write('TP_FAIL ' . get_class($e) . ' '"
                + " . $__ps_clean($e->getMessage()) . ' at '"
                + " . $e->getFile() . ':' . $e->getLine());\n"
                + "  if (!headers_sent()) http_response_code(500);\n"
                + "  echo \"VEYR-TP-FAIL\\n\";\n"
                + " }\n");
        return sb.toString();
    }

    public static int clearOpcacheFileCache(File dataDir) {
        int[] n = {0};
        try {
            File php = new File(dataDir, "php");
            File[] kids = php.listFiles();
            if (kids == null) return 0;
            for (File k : kids) {
                if (k.isDirectory() && k.getName().startsWith("opcache")) {
                    deleteTree(k, n, 0);
                }
            }
        } catch (Throwable ignored) { }
        return n[0];
    }

    private static void deleteTree(File f, int[] n, int depth) {
        if (depth > 12 || n[0] > 20000) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteTree(k, n, depth + 1);
        }
        if (f.delete()) n[0]++;
    }
}
