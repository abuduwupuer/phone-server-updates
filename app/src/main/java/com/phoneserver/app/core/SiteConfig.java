package com.phoneserver.app.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * Per-site settings, stored in sites/<id>/site-config.properties — outside
 * files/ and data/, so it is never served over HTTP. Pure Java/testable.
 */
public final class SiteConfig {

    public String indexFile = "";        // empty = auto (index.html/htm/php)
    public boolean spaMode = false;      // unknown paths fall back to index
    public String custom404 = "404.html";
    public boolean cors = false;
    public boolean useSitePassword = false; // password itself lives in Keystore
    // ---- PHP per-site settings (v1.6) ----
    public int phpMemoryMb = 256;
    public int phpUploadMb = 32;
    public int phpTimeoutSec = 60;
    public String phpTimezone = "Asia/Shanghai";
    public boolean phpOpcache = true;
    public boolean phpPool = true;       // resident FastCGI pool vs cold CGI
    public boolean legacyCompat = false; // relax disable_functions (risky)
    public String rewriteTemplate = "auto"; // auto/none/wordpress/laravel/thinkphp/generic/uri-php
    public String customRewrites = "";   // custom .htaccess-style rules
    public String cronScript = "";       // e.g. cron.php, empty = off
    public int cronIntervalMin = 0;      // 0 = off
    // ---- v2.0 ----
    public String phpVersion = PhpVersionCore.DEFAULT_ID; // 8.3 default
    public boolean phpDefault83Migrated = false;
    public int sitePort = 0;             // 0 = main port only
    public String siteDomain = "";       // Host binding for multi-site
    // ---- v2.3 Java ----
    public String javaMirror = "aliyun"; // official/aliyun/tencent/huawei
    public String javaBuildArgs = "";    // extra Maven/Gradle args
    public String javaJvmArgs = "";      // extra JVM args
    public String adaptMode = ""; // v6.8 auto/manual/empty=未选

    public static File configFile(File siteDir) {
        return new File(siteDir, "site-config.properties");
    }

    public static SiteConfig load(File siteDir) {
        SiteConfig c = new SiteConfig();
        File f = configFile(siteDir);
        if (!f.isFile()) return c;
        Properties p = new Properties();
        try (java.io.Reader r = new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (Exception ignored) {
            // IOException or malformed unicode escape
            // (IllegalArgumentException from Properties.load):
            // a damaged config must fall back to defaults,
            // never crash the page that opened it.
            return c;
        }
        // Sanitize persisted values on load: an invalid relative file
        // name written by an older version must fall back to defaults
        // instead of silently breaking index/404 handling.
        String idx = p.getProperty("indexFile", "").trim();
        c.indexFile = validateRelativeFile(idx, true) == null ? idx : "";
        c.spaMode = Boolean.parseBoolean(p.getProperty("spaMode", "false"));
        String nf = p.getProperty("custom404", "404.html").trim();
        c.custom404 = validateRelativeFile(nf, false) == null ? nf : "404.html";
        c.cors = Boolean.parseBoolean(p.getProperty("cors", "false"));
        c.useSitePassword = Boolean.parseBoolean(p.getProperty("useSitePassword", "false"));
        c.phpMemoryMb = clampInt(p.getProperty("phpMemoryMb"), 256, 64, 1024);
        c.phpUploadMb = clampInt(p.getProperty("phpUploadMb"), 32, 1, 256);
        c.phpTimeoutSec = clampInt(p.getProperty("phpTimeoutSec"), 60, 5, 600);
        String tz = p.getProperty("phpTimezone", "Asia/Shanghai").trim();
        c.phpTimezone = tz.matches("[A-Za-z0-9/_+\\-]{1,64}") ? tz : "Asia/Shanghai";
        c.phpOpcache = Boolean.parseBoolean(p.getProperty("phpOpcache", "true"));
        c.phpPool = Boolean.parseBoolean(p.getProperty("phpPool", "true"));
        c.legacyCompat = Boolean.parseBoolean(p.getProperty("legacyCompat", "false"));
        String tpl = p.getProperty("rewriteTemplate", "auto").trim().toLowerCase(java.util.Locale.ROOT);
        c.rewriteTemplate = tpl.matches("auto|none|wordpress|laravel|thinkphp|generic|uri-php")
                ? tpl : "auto";
        c.customRewrites = p.getProperty("customRewrites", "");
        if (c.customRewrites.length() > 32768) {
            c.customRewrites = c.customRewrites.substring(0, 32768);
        }
        String cron = p.getProperty("cronScript", "");
        c.cronScript = CronCore.validateScript(cron) == null
                ? CronCore.normalizeScript(cron) : "";
        c.cronIntervalMin = CronCore.sanitizeIntervalMin(
                clampInt(p.getProperty("cronIntervalMin"), 0, 0, 7 * 24 * 60));
        c.phpVersion = PhpVersionCore.sanitize(p.getProperty("phpVersion", PhpVersionCore.DEFAULT_ID));
        c.phpDefault83Migrated = Boolean.parseBoolean(p.getProperty("phpDefault83Migrated", "false"));
        // v4.3.1: PHP 8.3 is the default. Sites stuck on 7.3/7.4 from
        // older auto-detection are moved up once; a later manual choice
        // of an old version is kept (flag saved with the config).
        if (!c.phpDefault83Migrated) {
            if ("7.3".equals(c.phpVersion) || "7.4".equals(c.phpVersion)) {
                c.phpVersion = PhpVersionCore.DEFAULT_ID;
            }
            c.phpDefault83Migrated = true;
        }
        c.sitePort = clampInt(p.getProperty("sitePort"), 0, 0, 65535);
        if (c.sitePort > 0 && c.sitePort < 1024) c.sitePort = 0;
        String dom = p.getProperty("siteDomain", "").trim().toLowerCase(java.util.Locale.ROOT);
        c.siteDomain = dom.matches("[a-z0-9.*-]{1,253}") ? dom : "";
        String mir = p.getProperty("javaMirror", "aliyun").trim()
                .toLowerCase(java.util.Locale.ROOT);
        c.javaMirror = mir.matches("official|aliyun|tencent|huawei")
                ? mir : "aliyun";
        c.javaBuildArgs = clampText(p.getProperty("javaBuildArgs", ""));
        c.javaJvmArgs = clampText(p.getProperty("javaJvmArgs", ""));
        String am=p.getProperty("adaptMode","").trim(); c.adaptMode=am.matches("auto|manual")?am:"";
        return c;
    }

    public Properties toProperties() {
        Properties p = new Properties();
        String idx = indexFile == null ? "" : indexFile.trim();
        p.setProperty("indexFile",
                validateRelativeFile(idx, true) == null ? idx : "");
        p.setProperty("spaMode", String.valueOf(spaMode));
        String nf = custom404 == null ? "404.html" : custom404.trim();
        p.setProperty("custom404",
                validateRelativeFile(nf, false) == null ? nf : "404.html");
        p.setProperty("cors", String.valueOf(cors));
        p.setProperty("useSitePassword", String.valueOf(useSitePassword));
        p.setProperty("phpMemoryMb", String.valueOf(clampInt(phpMemoryMb, 64, 1024)));
        p.setProperty("phpUploadMb", String.valueOf(clampInt(phpUploadMb, 1, 256)));
        p.setProperty("phpTimeoutSec", String.valueOf(clampInt(phpTimeoutSec, 5, 600)));
        p.setProperty("phpTimezone", phpTimezone == null ? "Asia/Shanghai" : phpTimezone);
        p.setProperty("phpOpcache", String.valueOf(phpOpcache));
        p.setProperty("phpPool", String.valueOf(phpPool));
        p.setProperty("legacyCompat", String.valueOf(legacyCompat));
        p.setProperty("rewriteTemplate", rewriteTemplate == null ? "auto" : rewriteTemplate);
        p.setProperty("customRewrites", customRewrites == null ? "" : customRewrites);
        p.setProperty("cronScript", CronCore.normalizeScript(cronScript));
        p.setProperty("cronIntervalMin",
                String.valueOf(CronCore.sanitizeIntervalMin(cronIntervalMin)));
        p.setProperty("phpVersion", PhpVersionCore.sanitize(phpVersion));
        p.setProperty("phpDefault83Migrated", String.valueOf(phpDefault83Migrated));
        p.setProperty("sitePort", String.valueOf(sitePort));
        p.setProperty("siteDomain", siteDomain == null ? "" : siteDomain);
        p.setProperty("javaMirror", javaMirror == null ? "aliyun" : javaMirror);
        p.setProperty("javaBuildArgs", clampText(javaBuildArgs));
        p.setProperty("javaJvmArgs", clampText(javaJvmArgs));
        p.setProperty("adaptMode", adaptMode==null?"":adaptMode);
        return p;
    }

    public void save(File siteDir) throws IOException {
        if (!siteDir.exists()) siteDir.mkdirs();
        try (java.io.Writer w = new OutputStreamWriter(
                new FileOutputStream(configFile(siteDir)), StandardCharsets.UTF_8)) {
            toProperties().store(w,
                    "phone-server site config (never served)");
        }
    }

    static String clampText(String v) {
        if (v == null) return "";
        String t = v.replaceAll("[\\r\\n]", " ").trim();
        return t.length() > 1024 ? t.substring(0, 1024) : t;
    }

    static int clampInt(String v, int def, int min, int max) {
        try {
            return clampInt(Integer.parseInt(v.trim()), min, max);
        } catch (Exception e) {
            return def;
        }
    }

    static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    /** Validate a user-entered relative file name for index/404 settings. */
    public static String validateRelativeFile(String name, boolean allowEmpty) {
        if (name == null || name.trim().isEmpty()) {
            return allowEmpty ? null : "文件名不能为空。";
        }
        String n = name.trim().replace('\\', '/');
        if (n.startsWith("/") || n.contains("..") || n.contains(":")) {
            return "只能填站点里的相对文件名，比如 index.html，不要带路径穿越或盘符。";
        }
        return null;
    }
}
