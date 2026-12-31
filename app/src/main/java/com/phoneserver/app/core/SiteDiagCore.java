package com.phoneserver.app.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Post-deploy site diagnosis: framework detection, install entry,
 * database requirement, Composer vendor check, .htaccess notes.
 * Pure Java, read-only scanning of the site root (bounded).
 */
public final class SiteDiagCore {

    private SiteDiagCore() { }

    public static final class Diag {
        public String framework = "";
        public String installPath = "";   // e.g. /install.php
        public boolean needsMysql;
        public boolean hasSqlite;
        public boolean composerMissingVendor;
        /** v2.2 automatic defaults for this site. */
        public String recommendedPhp = PhpVersionCore.DEFAULT_ID;
        public String autoRewrite = "auto";
        public final List<String> hints = new ArrayList<>();

        public String summary() {
            StringBuilder sb = new StringBuilder();
            if (!framework.isEmpty()) sb.append("识别为 ").append(framework).append(" 站点。");
            for (String h : hints) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(h);
            }
            return sb.toString();
        }
    }

    public static Diag diagnose(File root) {
        Diag d = new Diag();
        if (root == null || !root.isDirectory()) return d;
        boolean hasIndexPhp = new File(root, "index.php").isFile()
                || new File(root, "public/index.php").isFile();
        // Framework fingerprints
        if (new File(root, "wp-config.php").isFile()
                || new File(root, "wp-load.php").isFile()) {
            d.framework = "WordPress";
        } else if (new File(root, "artisan").isFile()) {
            d.framework = "Laravel";
        } else if (new File(root, "think").isFile()
                || new File(root, "app").isDirectory()
                        && new File(root, "config/app.php").isFile()) {
            d.framework = "ThinkPHP";
        } else if (new File(root, "config.php").isFile()
                && new File(root, "uc_client").isDirectory()) {
            d.framework = "Discuz!";
        } else if (hasIndexPhp) {
            d.framework = "PHP";
        }
        // Install entry
        String[] installCandidates = {
                "install.php", "install/index.php", "install/install.php",
                "setup.php", "wp-admin/install.php"};
        for (String c : installCandidates) {
            if (new File(root, c).isFile()) {
                d.installPath = "/" + c;
                break;
            }
        }
        if (!d.installPath.isEmpty()) {
            d.hints.add("检测到安装入口 " + d.installPath
                    + "，首次使用先打开它完成安装（装完记得删除或改名安装文件）。");
        }
        // Composer
        if (new File(root, "composer.json").isFile()
                && !new File(root, "vendor/autoload.php").isFile()) {
            d.composerMissingVendor = true;
            d.hints.add("这个站点还缺一些配套文件（vendor 目录），页面可能报错。"
                    + "在「监控→文件」的 Composer 控制台点「安装依赖」就能补上（需要联网）。");
        }
        // Database hints from config-ish files (names only, bounded read)
        String[] configNames = {
                "config.php", "confing/config.php", "config/database.php",
                ".env", ".env.example", "wp-config.php",
                "data/config.php", "common/config.php"};
        boolean mentionsMysql = false;
        boolean mentionsSqlite = false;
        for (String name : configNames) {
            File f = new File(root, name);
            if (!f.isFile() || f.length() > 256 * 1024) continue;
            try {
                String text = new String(Files.readAllBytes(f.toPath()),
                        StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                if (text.contains("mysql")) mentionsMysql = true;
                if (text.contains("sqlite")) mentionsSqlite = true;
            } catch (Exception ignored) { }
        }
        // v2.5.2: some packages never write the
        // word "mysql" in their config -- config/database.php only
        // holds db_host/db_name/... and the MySQL requirement lives
        // in the install wizard / DB layer. The old scan missed
        // those, so no database was auto-created and the user was
        // stranded on the wizard's database form. Scan those files
        // (bounded) for unambiguous MySQL markers. A config that
        // already says sqlite still wins below (pre-configured
        // SQLite packages keep a MySQL fallback in their DB layer).
        String[] dbLayerNames = {
                "install/index.php", "install/install.php",
                "install.php", "setup.php",
                "includes/database.php", "includes/common.php",
                "includes/db.php", "core/database.php"};
        for (String name : dbLayerNames) {
            File f = new File(root, name);
            if (!f.isFile() || f.length() > 256 * 1024) continue;
            try {
                String text = new String(Files.readAllBytes(f.toPath()),
                        StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                if (text.contains("pdo_mysql") || text.contains("mysql:")
                        || text.contains("mysqli")
                        || text.contains("create database")) {
                    mentionsMysql = true;
                }
            } catch (Exception ignored) { }
        }
        // A bundled .sql dump with no SQLite file usually means the
        // site expects a manual MySQL import.
        boolean hasSqlDump = false;
        boolean hasDbFile = false;
        File[] top = root.listFiles();
        if (top != null) {
            for (File f : top) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith(".sql")) hasSqlDump = true;
                if (n.endsWith(".db") || n.endsWith(".sqlite")
                        || n.endsWith(".sqlite3")) hasDbFile = true;
            }
        }
        d.hasSqlite = mentionsSqlite || hasDbFile;
        d.needsMysql = mentionsMysql && !d.hasSqlite;
        if (d.needsMysql) {
            d.hints.add("这个站点需要 MySQL 数据库存数据，APP 会自动在手机里"
                    + "启动数据库并建好库，把连接信息填给网站。"
                    + (hasSqlDump ? "源码里的 .sql 文件可以在「监控→文件」导入。" : "")
                    + "如果网站的安装页还要你填，照结果页给的信息填。");
        } else if (d.hasSqlite) {
            d.hints.add("这个站点用 SQLite 数据库，手机上可直接运行，"
                    + "数据可在 APP「数据库」页查看修改。");
        }
        if (new File(root, ".htaccess").isFile()) {
            RewriteCore.Rules r = RewriteCore.loadForSite(root, "auto", "");
            if (!r.rules.isEmpty()) {
                d.hints.add("已读取站点 .htaccess 伪静态规则（"
                        + r.rules.size() + " 条），无扩展名链接可正常打开。");
            }
            d.hints.addAll(r.notes);
        }
        // v2.2: automatic defaults so a beginner chooses nothing.
        d.recommendedPhp = EasyCore.recommendPhpVersion(
                EasyCore.composerPhpConstraint(root),
                EasyCore.siteUsesRemovedInPhp8(root), d.framework);
        d.autoRewrite = EasyCore.autoRewriteTemplate(d.framework);
        // v6.4.1: entry under public/ (ThinkPHP/Laravel) -- the server
        // switches the document root to public/ automatically.
        if (!new File(root, "index.php").isFile()
                && new File(root, "public/index.php").isFile()) {
            d.hints.add("入口在 public/index.php，启动时自动把网站根目录"
                    + "切到 public，浏览器直接打开网址即可。");
        }
        if (hasIndexPhp && d.installPath.isEmpty() && !d.needsMysql
                && !d.composerMissingVendor) {
            d.hints.add("PHP 站点已就绪，启动服务器后打开地址即可访问。");
        }
        return d;
    }
}
