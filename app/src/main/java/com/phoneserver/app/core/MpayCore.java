package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * v6.5.0 MPay optional payment service integration.
 *
 * v6.8.1: at the user's explicit request the MPay v1.4.0 package
 * they supplied is bundled as a template asset and
 * default-deployed on first start (no accounts/keys bundled);
 * its licence only covers ThinkPHP, so if the MPay author
 * objects the template must be removed. This core then
 * runs it as an extra site on its own loopback port alongside the
 * shop, and the main server reverse-proxies /__mpay/ to it so the
 * cashier is reachable through the same public address / fixed
 * domain as the shop. Arrival listening stays with the separate
 * MPay listener assistant app on the same phone.
 */
public final class MpayCore {

    public static final String PREFIX = "/__mpay";
    public static final int DEFAULT_PORT = 18081;

    // ---- v6.5.4 listener assistant direct download ----------------
    //
    // The listener assistant is a closed-source third-party APK.
    // The package the user supplied contains no redistribution
    // licence and no official download address. At the user's
    // explicit request the unmodified 1.0.1 APK is hosted as a
    // release asset next to VEYR so one tap downloads it in-app
    // (no file picker); this carries a redistribution risk if
    // the MPay author objects, in which case the asset must be
    // taken down. Safety does not depend on the route: the
    // download must match the pinned package, signing
    // certificate, size and SHA-256 below before the system
    // installer is opened. A newer official build is accepted
    // only with the same package and signing certificate.

    public static final String LISTENER_PACKAGE = "cn.mpay.listener";
    // v6.6.5 audit fix #11: state of the kept local listener
    // APK. READY means it was actually re-verified (package,
    // signer, SHA-256); a corrupt copy is cleared and the UI
    // falls back to one-tap re-download instead of trapping
    // the user on a local install that can never succeed.
    public static final int LISTENER_LOCAL_NONE = 0;
    public static final int LISTENER_LOCAL_READY = 1;
    public static final int LISTENER_LOCAL_CORRUPT = 2;

    /** Truthful third-line status for the local listener copy. */
    public static String listenerLocalStatusText(int localState) {
        if (localState == LISTENER_LOCAL_READY) {
            return "已下载并校验通过，点一键安装即可。";
        }
        if (localState == LISTENER_LOCAL_CORRUPT) {
            return "本地安装包已损坏，已自动清除。"
                    + "点一键下载安装重新下载。";
        }
        return "还没装。点下面一键下载安装，"
                + "APP 内直接下载，不用选文件，"
                + "校验通过自动打开安装。";
    }
    public static final String LISTENER_VERSION_NAME = "1.0.1";
    public static final long LISTENER_VERSION_CODE = 8;
    public static final long LISTENER_APK_SIZE = 9113673L;
    public static final String LISTENER_APK_SHA256 =
            "f208b2f5dcadc8ddf5953e5360591eea89a16d6a4e36528a96db2f83f56c6615";
    public static final String LISTENER_CERT_SHA256 =
            "9a5b4bb07d0e52065e66ceebfa4cdee40edaa3810edcabca749af0f8c2097715";
    /** Refuse absurd imports before they fill the phone. */
    public static final long LISTENER_MAX_BYTES = 64L * 1024 * 1024;
    /** Direct in-app download (v6.5.4): release asset + mirrors.
        Routes are never shown in the UI; whichever route answers,
        the pinned SHA-256/signer check decides. */
    public static final String LISTENER_ASSET_NAME =
            "mpay-listener-1.0.1.apk";
    public static final String LISTENER_DOWNLOAD_URL =
            "https://github.com/abuduwupuer/phone-server-updates"
            + "/releases/download/v6.5.4/" + LISTENER_ASSET_NAME;

    public static java.util.List<String> listenerDownloadUrls() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String prefix : UpdateCore.MIRROR_PREFIXES) {
            out.add(prefix + LISTENER_DOWNLOAD_URL);
        }
        out.add(LISTENER_DOWNLOAD_URL);
        return out;
    }

    /**
     * Verify an imported listener APK identity. Returns "" when
     * it may be installed, otherwise a plain-words refusal.
     * The known 1.0.1 build must match its pinned SHA-256; a
     * newer build must still carry the same package and signer.
     */
    public static String verifyListener(String packageName,
            long versionCode, String apkSha256, String certSha256) {
        if (packageName == null
                || !LISTENER_PACKAGE.equals(packageName)) {
            return "下载到的不是 MPay 监听助手（包名不对），没有安装。";
        }
        if (certSha256 == null || !LISTENER_CERT_SHA256
                .equalsIgnoreCase(certSha256.trim())) {
            return "监听助手签名对不上，可能不是官方版本，"
                    + "没有安装。签名不符时先核对 APK 来源，"
                    + "不要卸载旧版来绕过。";
        }
        if (versionCode < LISTENER_VERSION_CODE) {
            return "这个监听助手版本太旧（" + versionCode
                    + "），没有安装。用 1.0.1 或更新的官方包。";
        }
        if (versionCode == LISTENER_VERSION_CODE
                && (apkSha256 == null || !LISTENER_APK_SHA256
                        .equalsIgnoreCase(apkSha256.trim()))) {
            return "监听助手文件校验没通过（内容和官方 1.0.1 "
                    + "对不上，可能下载坏了或被改过），没有安装。"
                    + "点一键下载安装重新下载。";
        }
        return "";
    }

    /** Zip entry that may hold the listener APK. */
    public static boolean isListenerApkEntry(String entryName) {
        if (entryName == null) return false;
        String n = entryName.replace('\\', '/');
        if (n.startsWith("/") || n.contains("../")
                || n.endsWith("/")) {
            return false;
        }
        return n.toLowerCase(Locale.ROOT).endsWith(".apk");
    }

    /**
     * One-line state for the 收款系统 page chain:
     * shop -> MPay service -> listener assistant.
     */
    public static String paymentChainLine(boolean shopRunning,
            boolean mpayDeployed, boolean mpayEnabled,
            long listenerInstalledCode, boolean listenerReadyLocal) {
        String shop = shopRunning ? "商城运行中" : "商城未启动";
        String mpay = !mpayDeployed ? "MPay 未部署"
                : mpayEnabled ? "MPay 运行中" : "MPay 已停止";
        String listener = listenerInstalledCode > 0
                ? "监听助手已安装"
                : listenerReadyLocal ? "监听助手待安装"
                : "监听助手未安装";
        return shop + " · " + mpay + " · " + listener;
    }

    /** Next single step, so the page never leaves the user guessing. */
    public static String paymentNextStep(boolean shopRunning,
            boolean mpayDeployed, boolean mpayEnabled,
            long listenerInstalledCode, boolean listenerReadyLocal) {
        if (!mpayDeployed) {
            return "下一步：在 MPay 页点「启动 MPay」，APP 会自动部署好，不用再上传源码。";
        }
        if (!mpayEnabled) {
            return "下一步：在 MPay 页点「启动 MPay」，它单独启动，不跟商城一起。";
        }
        if (listenerInstalledCode <= 0 && !listenerReadyLocal) {
            return "下一步：点「一键下载安装监听助手」，"
                    + "APP 内直接下载，校验通过自动打开安装。";
        }
        if (listenerInstalledCode <= 0) {
            return "下一步：点「一键安装监听助手」，在系统页面点安装。";
        }
        if (!shopRunning) {
            return "下一步：回工作台启动商城，再复制支付参数填到商城。";
        }
        return "下一步：在 MPay 后台加收款通道，监听助手填通知地址"
                + "和通知密钥，小额真付一笔验证。";
    }

    public static String listenerSourceNote() {
        return "监听助手是 MPay 官方的单独 APP。点一键下载"
                + "安装后，VEYR 直接在 APP 内下载原版 1.0.1"
                + "（不用选文件），下载完校验包名、官方签名"
                + "和文件指纹，校验不过不安装；通过后自动"
                + "打开系统安装页，你点一次「安装」即可。"
                + "说明：原包没有附再分发授权，这个下载"
                + "是应你的要求提供的原版文件转发，若 MPay"
                + "作者要求下架就需要停掉这个下载。";
    }

    private MpayCore() { }

    /** Marker files of an MPay (ThinkPHP) deployment. */
    public static boolean looksLikeMpay(File siteFilesDir, String siteName) {
        if (siteFilesDir != null
                && new File(siteFilesDir, "public/index.php").isFile()
                && new File(siteFilesDir,
                        "app/command/PaymentWatchCommand.php").isFile()) {
            return true;
        }
        if (siteName == null) return false;
        String n = siteName.toLowerCase(Locale.ROOT);
        return n.contains("mpay") && siteFilesDir != null
                && new File(siteFilesDir, "public/index.php").isFile();
    }

    /** MPay finished its web installer (runtime/install.lock). */
    public static boolean isInstalled(File siteFilesDir) {
        return siteFilesDir != null && new File(siteFilesDir,
                "runtime/install.lock").isFile();
    }

    public static boolean installPending(File siteFilesDir) {
        return siteFilesDir != null && new File(siteFilesDir,
                "runtime/install-pending.json").isFile();
    }

    /**
     * v6.8.2 root cause of the MPay 500: the APP auto-created the
     * database and injected DB_NAME/DB_USER/DB_PASS into PHP.
     * MPay's needsSetup() only redirects "/" to /install when the
     * configured database name is EMPTY (or an install is pending);
     * with DB_NAME injected before the installer ever ran it
     * assumed MPay was installed, queried tables that do not exist
     * yet, and answered an empty 500. So until install.lock exists,
     * withhold the database name/user/password from PHP (host/port
     * stay, they only prefill the installer). The installer writes
     * its own .env when it finishes, and after install.lock exists
     * the full env is injected again. Returns a copy; input intact.
     */
    public static Map<String, String> envForPhp(
            Map<String, String> env, File siteFilesDir) {
        Map<String, String> out = new LinkedHashMap<>();
        if (env != null) out.putAll(env);
        if (!isInstalled(siteFilesDir)) {
            out.remove("DB_NAME");
            out.remove("DB_USER");
            out.remove("DB_PASS");
            out.remove("DATABASE_URL");
        }
        return out;
    }

    /**
     * Same trap via a leftover .env: if a previous attempt wrote
     * DB_NAME into the site .env but the installer never finished
     * (no install.lock, no pending progress), ThinkPHP loads that
     * .env and "/" 500s instead of redirecting to /install. Move
     * such a stale .env aside (kept as .env.before-install.bak,
     * never deleted) so the installer can run. A pending install
     * keeps its .env: needsSetup() already redirects then, and the
     * installer needs the saved target to resume.
     * Returns true when a stale .env was moved aside.
     */
    public static boolean healStaleInstallEnv(File siteFilesDir) {
        try {
            if (siteFilesDir == null || isInstalled(siteFilesDir)
                    || installPending(siteFilesDir)) return false;
            File env = new File(siteFilesDir, ".env");
            if (!env.isFile() || env.length() > 65536) return false;
            String text = new String(java.nio.file.Files
                    .readAllBytes(env.toPath()),
                    StandardCharsets.UTF_8);
            boolean hasDb = false;
            for (String line : text.split("\n")) {
                String s = line.trim();
                if (s.startsWith("DB_NAME")
                        && s.contains("=")
                        && !s.substring(s.indexOf('=') + 1)
                                .trim().isEmpty()) {
                    hasDb = true;
                    break;
                }
            }
            if (!hasDb) return false;
            File bak = new File(siteFilesDir,
                    ".env.before-install.bak");
            java.nio.file.Files.move(env.toPath(), bak.toPath(),
                    java.nio.file.StandardCopyOption
                            .REPLACE_EXISTING);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- v6.8.6 critical-file integrity repair -------------------
    // The user's MPay site is their own upload, reused untouched
    // by default-deploy. If that upload is incomplete/corrupt
    // (missing view, truncated vendor file, stale config), the
    // install route dies inside ThinkPHP and its exception page
    // (which itself renders a view + writes runtime/log) can
    // collapse into an empty 500 with no log -- exactly the
    // real-device symptom. Repair compares critical code files
    // against the bundled v1.4.0 template and restores missing
    // or differing ones (replaced files are backed up under
    // runtime/veyr-repair-backup/, never deleted). Data is never
    // touched: .env, runtime/ (install.lock, sessions, logs),
    // public/storage and uploads are excluded. When MPay is
    // already installed only MISSING files are restored, so a
    // working customized install is not overwritten.

    private static boolean isCriticalEntry(String name) {
        if (name == null || name.endsWith("/")) return false;
        String n = name.replace('\\', '/');
        if (n.startsWith("/") || n.contains("../")) return false;
        if (n.equals(".env") || n.startsWith("runtime/")
                || n.startsWith("public/storage/")
                || n.startsWith("public/uploads/")) return false;
        return n.equals("public/index.php")
                || n.equals("composer.json")
                || n.startsWith("app/") || n.startsWith("config/")
                || n.startsWith("route/") || n.startsWith("view/")
                || n.startsWith("vendor/topthink/")
                || n.startsWith("vendor/composer/")
                || n.equals("vendor/autoload.php")
                || n.equals("vendor/services.php");
    }

    public static final class RepairReport {
        public int checked;
        public int restoredMissing;
        public int replacedDiffering;
        public final List<String> restored = new ArrayList<>();
        public String summary() {
            return "MPay关键文件检查" + checked + "个，补回缺失"
                    + restoredMissing + "个，修复不一致"
                    + replacedDiffering + "个"
                    + (restored.isEmpty() ? ""
                            : "（" + String.join("、",
                                    restored.subList(0,
                                            Math.min(6, restored.size())))
                                    + (restored.size() > 6 ? "等" : "")
                                    + "）");
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] d = java.security.MessageDigest
                    .getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    /** Repair critical files from the template zip stream.
        replaceDiffering=false restores only missing files. */
    public static RepairReport repairFromTemplate(InputStream zipIn,
            File siteRoot, boolean replaceDiffering) {
        RepairReport rep = new RepairReport();
        if (zipIn == null || siteRoot == null) return rep;
        try (java.util.zip.ZipInputStream zin =
                new java.util.zip.ZipInputStream(zipIn)) {
            java.util.zip.ZipEntry e;
            byte[] buf = new byte[32768];
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (!isCriticalEntry(name)) continue;
                java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                int n;
                while ((n = zin.read(buf)) > 0) bos.write(buf, 0, n);
                byte[] want = bos.toByteArray();
                rep.checked++;
                File target = new File(siteRoot,
                        name.replace('/', File.separatorChar));
                boolean exists = target.isFile();
                if (exists && !replaceDiffering) continue;
                if (exists) {
                    byte[] have = java.nio.file.Files
                            .readAllBytes(target.toPath());
                    if (have.length == want.length
                            && sha256Hex(have).equals(sha256Hex(want))) {
                        continue;
                    }
                    // Back up the differing file before replacing.
                    File bak = new File(siteRoot,
                            "runtime/veyr-repair-backup/"
                                    + name.replace('/',
                                            File.separatorChar));
                    if (bak.getParentFile() != null) {
                        bak.getParentFile().mkdirs();
                    }
                    java.nio.file.Files.copy(target.toPath(),
                            bak.toPath(),
                            java.nio.file.StandardCopyOption
                                    .REPLACE_EXISTING);
                    rep.replacedDiffering++;
                } else {
                    rep.restoredMissing++;
                }
                if (target.getParentFile() != null) {
                    target.getParentFile().mkdirs();
                }
                java.nio.file.Files.write(target.toPath(), want);
                rep.restored.add(name);
            }
        } catch (Throwable ignored) {
            // Repair is best-effort; start must not crash on it.
        }
        return rep;
    }

    /** First free port at/after DEFAULT_PORT not in used. */
    public static int pickPort(Set<Integer> used) {
        for (int p = DEFAULT_PORT; p < DEFAULT_PORT + 100; p++) {
            if (used == null || !used.contains(p)) return p;
        }
        return DEFAULT_PORT;
    }

    public static String localBase(int port) {
        return "http://127.0.0.1:" + port + "/";
    }

    /** Public base for the cashier through the main site address. */
    public static String publicBase(String mainPublicUrl) {
        String base = normalizeBase(mainPublicUrl);
        return base.isEmpty() ? "" : base + PREFIX.substring(1) + "/";
    }

    public static String normalizeBase(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            return "";
        }
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u + "/";
    }

    /**
     * Parameters to paste into the shop's 易支付 channel settings.
     * PID/KEY are placeholders: they live in the user's own MPay
     * backend and are never stored by VEYR.
     */
    public static String mallParamsText(String mpayBase) {
        String base = normalizeBase(mpayBase);
        if (base.isEmpty()) base = "（先开启外网，拿到网址再复制）";
        return "商城支付通道（易支付）这样填：\n"
                + "网关地址：" + base + "\n"
                + "商户 PID：填 MPay 后台「应用」里的 PID\n"
                + "商户 KEY：填 MPay 后台「应用」里的 KEY"
                + "（不要发给任何人）\n"
                + "微信通道类型：wxpay\n"
                + "支付宝通道类型：alipay\n"
                + "下单接口：" + base + "submit.php"
                + "（商城一般只填网关地址即可）\n"
                + "填好后在商城下一笔小额订单真付测试，"
                + "确认自动发货再正式用。";
    }

    public static String listenerSteps() {
        return "到账监听用 MPay 监听助手（单独安装，和 VEYR、"
                + "微信/支付宝装在同一台手机）。在收款系统页点"
                + "「一键下载安装监听助手」即可装好：\n"
                + "1. MPay 后台新增微信/支付宝手机监听通道，"
                + "上传你的收款码，拿到通道的通知地址和通知密钥。\n"
                + "2. 打开监听助手 → 我的 → 转发通道 → 添加，"
                + "填通知地址和通知密钥（不是商户 PID/KEY），"
                + "选微信或支付宝。\n"
                + "3. 监听助手里开通知读取权限、关电池优化、"
                + "允许后台运行，首页开始监听。\n"
                + "4. 微信/支付宝本身要开收款到账通知，"
                + "没有通知栏消息助手就读不到。\n"
                + "5. 小额真付一笔，核对助手日志、MPay 订单、"
                + "真实到账三处都对上。";
    }

    public static String setupSteps() {
        return "MPay 支付服务（可选，不装不影响商城）：\n"
                + "1. 不用上传 MPay 源码：点「启动 MPay」时 "
                + "APP 会自动部署好 MPay 网站、配好 PHP 和"
                + "数据库（已有 MPay 网站则直接用，不覆盖）。\n"
                + "2. 到底部「MPay」页点「启动 MPay」，它单独"
                + "启动、单独停止，不跟商城一起启动；想用时"
                + "再启动，不想用就停止。\n"
                + "3. 打开 MPay 安装页，按 APP 给的数据库信息"
                + "填好、设管理员；装好后在 MPay 后台加收款通道。\n"
                + "4. 点「复制商城支付参数」，粘贴到商城后台"
                + "支付通道里，PID/KEY 填 MPay 后台应用里的。\n"
                + "5. 按「监听助手配合说明」装好监听助手，"
                + "小额真付验证自动确认。\n"
                + "注意：MPay 后台任务（查单/商户通知）能否在"
                + "手机上完整常驻要真付实测，不能保证只靠助手"
                + "就全自动。";
    }

    // ---- /__mpay/ reverse proxy ------------------------------------

    public static boolean isProxyPath(String rawTarget) {
        if (rawTarget == null) return false;
        String p = rawTarget;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        return p.equals(PREFIX) || p.startsWith(PREFIX + "/");
    }

    /** Strip the prefix; /__mpay alone becomes /. */
    public static String stripPrefix(String rawTarget) {
        String p = rawTarget;
        String query = "";
        int q = p.indexOf('?');
        if (q >= 0) {
            query = p.substring(q);
            p = p.substring(0, q);
        }
        String rest = p.substring(PREFIX.length());
        if (rest.isEmpty()) rest = "/";
        return rest + query;
    }

    /** Rewrite an absolute-path Location back under the prefix. */
    public static String rewriteLocation(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.startsWith("/") && !v.startsWith("//")
                && !v.equals(PREFIX) && !v.startsWith(PREFIX + "/")) {
            return PREFIX + v;
        }
        return value;
    }

    /** Scope cookies to the prefix so they don't leak to the shop. */
    public static String rewriteCookie(String value) {
        if (value == null) return null;
        String v = value.replaceAll("(?i);\\s*Path=/[^;]*",
                "; Path=" + PREFIX + "/");
        if (!v.toLowerCase(Locale.ROOT).contains("path=")) {
            v = v + "; Path=" + PREFIX + "/";
        }
        return v;
    }

    /**
     * Rewrite root-absolute links in HTML/CSS/JS so assets and
     * routes stay under /__mpay/. Protocol-relative and already
     * prefixed links are left alone.
     */
    public static String rewriteBodyLinks(String body) {
        if (body == null || body.isEmpty()) return body;
        String out = body;
        String[] attrs = {"href=\"/", "href='/", "src=\"/", "src='/",
                "action=\"/", "action='/", "url(/", "url('/",
                "url(\"/"};
        for (String a : attrs) {
            StringBuilder sb = new StringBuilder();
            int i = 0;
            while (true) {
                int at = out.indexOf(a, i);
                if (at < 0) {
                    sb.append(out.substring(i));
                    break;
                }
                int after = at + a.length();
                sb.append(out, i, after);
                // skip //host and already-prefixed links
                if (!out.startsWith("/", after)
                        && !out.startsWith("__mpay/", after)) {
                    sb.append("__mpay/");
                }
                i = after;
            }
            out = sb.toString();
        }
        return out;
    }

    public static final class ProxyResult {
        public int status;
        public long responseBodyBytes;
        public String error = "";
    }

    /**
     * Forward one parsed request to the MPay loopback port and
     * stream the response back with prefix rewriting. The caller
     * (HttpServerCore) has already authenticated and parsed the
     * request head; body bytes still sit in {@code in}.
     */
    public static ProxyResult proxy(String method, String rawTarget,
            Map<String, String> headers, InputStream in,
            OutputStream out, int backendPort, String remoteIp,
            String scheme) throws IOException {
        return proxy(method, rawTarget, headers, in, out,
                backendPort, remoteIp, scheme, null);
    }

    /** Connector override is a test hook; null = real loopback. */
    public static ProxyResult proxy(String method, String rawTarget,
            Map<String, String> headers, InputStream in,
            OutputStream out, int backendPort, String remoteIp,
            String scheme,
            JavaProjectCore.BackendConnector connector)
            throws IOException {
        ProxyResult result = new ProxyResult();
        String target = stripPrefix(rawTarget);
        JavaProjectCore.BackendConnector conn = connector != null
                ? connector : JavaProjectCore.socketConnector();
        JavaProjectCore.BackendConnection backend = null;
        try {
            backend = conn.connect(backendPort, 3000, 60000);
            OutputStream backendOut = backend.out();
            StringBuilder head = new StringBuilder();
            head.append(method).append(' ').append(target)
                    .append(" HTTP/1.1\r\n");
            for (Map.Entry<String, String> h : headers.entrySet()) {
                String name = h.getKey().toLowerCase(Locale.ROOT);
                if (name.equals("connection")
                        || name.equals("keep-alive")
                        || name.equals("transfer-encoding")
                        || VisitorCore.isSpoofableHeader(name)) {
                    continue;
                }
                head.append(h.getKey()).append(": ")
                        .append(h.getValue()).append("\r\n");
            }
            if (remoteIp != null && !remoteIp.isEmpty()) {
                head.append("X-Forwarded-For: ").append(remoteIp)
                        .append("\r\nX-Real-IP: ").append(remoteIp)
                        .append("\r\n");
            }
            head.append("X-Forwarded-Proto: ")
                    .append(scheme == null || scheme.isEmpty()
                            ? "http" : scheme)
                    .append("\r\nX-Forwarded-Prefix: ").append(PREFIX)
                    .append("\r\nConnection: close\r\n\r\n");
            backendOut.write(head.toString()
                    .getBytes(StandardCharsets.ISO_8859_1));
            long bodyLen = -1;
            String cl = headers.get("content-length");
            if (cl != null) {
                try { bodyLen = Long.parseLong(cl.trim()); }
                catch (NumberFormatException ignored) { }
            }
            if (bodyLen > 0) copyExact(in, backendOut, bodyLen);
            backendOut.flush();

            BufferedInputStream backendIn =
                    new BufferedInputStream(backend.in());
            String statusLine = readLine(backendIn);
            if (statusLine == null) {
                result.status = 502;
                writeError(out, 502, "MPay 服务没有响应",
                        "MPay 可能还没启动或刚退出。回能力中心"
                                + "点「启动 MPay」再试。");
                return result;
            }
            result.status = parseStatus(statusLine);
            Map<String, List<String>> respHeaders =
                    new LinkedHashMap<>();
            List<String[]> ordered = new ArrayList<>();
            String line;
            while ((line = readLine(backendIn)) != null
                    && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String name = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                ordered.add(new String[]{name, value});
                respHeaders.computeIfAbsent(
                        name.toLowerCase(Locale.ROOT),
                        k -> new ArrayList<>()).add(value);
            }
            byte[] body = readBody(backendIn, respHeaders, method,
                    result.status);
            String contentType = first(respHeaders, "content-type");
            if (body.length > 0 && contentType != null
                    && (contentType.contains("text/html")
                        || contentType.contains("text/css")
                        || contentType.contains("javascript"))) {
                String text = new String(body, StandardCharsets.UTF_8);
                body = rewriteBodyLinks(text)
                        .getBytes(StandardCharsets.UTF_8);
            }
            StringBuilder headOut = new StringBuilder();
            headOut.append(statusLine).append("\r\n");
            for (String[] h : ordered) {
                String name = h[0].toLowerCase(Locale.ROOT);
                if (name.equals("connection")
                        || name.equals("keep-alive")
                        || name.equals("transfer-encoding")
                        || name.equals("content-length")) {
                    continue;
                }
                String value = h[1];
                if (name.equals("location")) {
                    value = rewriteLocation(value);
                } else if (name.equals("set-cookie")) {
                    value = rewriteCookie(value);
                }
                headOut.append(h[0]).append(": ").append(value)
                        .append("\r\n");
            }
            headOut.append("Content-Length: ").append(body.length)
                    .append("\r\nConnection: close\r\n\r\n");
            out.write(headOut.toString()
                    .getBytes(StandardCharsets.ISO_8859_1));
            if (!"HEAD".equals(method) && body.length > 0) {
                out.write(body);
            }
            out.flush();
            result.responseBodyBytes = body.length;
            return result;
        } catch (IOException e) {
            result.error = e.getClass().getSimpleName()
                    + ": " + e.getMessage();
            result.status = 502;
            writeError(out, 502, "MPay 服务还没启动",
                    "连不上本机 MPay 服务。回能力中心点"
                            + "「启动 MPay」，等它启动后再打开。");
            return result;
        } finally {
            if (backend != null) backend.close();
        }
    }

    private static String first(Map<String, List<String>> headers,
                                String name) {
        List<String> v = headers.get(name);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    private static byte[] readBody(BufferedInputStream in,
            Map<String, List<String>> headers, String method,
            int status) throws IOException {
        if ("HEAD".equals(method) || status == 204 || status == 304
                || (status >= 100 && status < 200)) {
            return new byte[0];
        }
        String te = first(headers, "transfer-encoding");
        if (te != null && te.toLowerCase(Locale.ROOT)
                .contains("chunked")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) break;
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                long size;
                try {
                    size = Long.parseLong(sizeLine.trim(), 16);
                } catch (NumberFormatException e) {
                    break;
                }
                if (size <= 0) {
                    // trailer headers until blank line
                    String t;
                    while ((t = readLine(in)) != null && !t.isEmpty()) {
                        // skip
                    }
                    break;
                }
                copyExact(in, bos, size);
                readLine(in); // trailing CRLF
            }
            return bos.toByteArray();
        }
        String cl = first(headers, "content-length");
        if (cl != null) {
            long len;
            try { len = Long.parseLong(cl.trim()); }
            catch (NumberFormatException e) { len = -1; }
            if (len > 0) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                copyExact(in, bos, len);
                return bos.toByteArray();
            }
            return new byte[0];
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static void copyExact(InputStream in, OutputStream out,
                                  long length) throws IOException {
        byte[] buf = new byte[8192];
        long left = length;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) break;
            out.write(buf, 0, n);
            left -= n;
        }
    }

    private static String readLine(BufferedInputStream in)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) >= 0) {
            any = true;
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > 65536) break;
        }
        if (!any && bos.size() == 0) return null;
        return bos.toString("ISO-8859-1");
    }

    private static int parseStatus(String statusLine) {
        String[] parts = statusLine.split(" ");
        if (parts.length >= 2) {
            try { return Integer.parseInt(parts[1]); }
            catch (NumberFormatException ignored) { }
        }
        return 502;
    }

    private static void writeError(OutputStream out, int status,
                                   String title, String detail)
            throws IOException {
        String body = "<!DOCTYPE html><html lang=\"zh-CN\"><head>"
                + "<meta charset=\"utf-8\"><meta name=\"viewport\" "
                + "content=\"width=device-width,initial-scale=1\">"
                + "<title>" + title + "</title></head><body>"
                + "<h1>" + title + "</h1><p>" + detail + "</p>"
                + "</body></html>";
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " Bad Gateway\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(b);
        out.flush();
    }
}
