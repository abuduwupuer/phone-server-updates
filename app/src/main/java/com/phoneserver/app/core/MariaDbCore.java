package com.phoneserver.app.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * MariaDB 10.11 integration logic (v2.0): my.cnf generation, bootstrap
 * SQL assembly, credential hashing and safe SQL builders. Pure Java so
 * the exact strings fed to mariadbd are desktop-testable. The Android
 * layer (V2Manager) owns processes and files.
 */
public final class MariaDbCore {

    public static final String VERSION = "10.11.20-MariaDB";
    public static final int DEFAULT_PORT = 3306;

    private MariaDbCore() { }

    /** Low-memory my.cnf with every path pinned inside the app sandbox. */
    public static String myCnf(File baseDir, int port, int bufferPoolMb) {
        String b = baseDir.getAbsolutePath();
        int pool = Math.max(32, Math.min(512, bufferPoolMb));
        return "[mysqld]\n"
                + "basedir=" + b + "\n"
                + "datadir=" + b + "/data\n"
                + "tmpdir=" + b + "/tmp\n"
                + "socket=" + b + "/run/mariadb.sock\n"
                + "pid-file=" + b + "/run/mariadbd.pid\n"
                + "log-error=" + b + "/log/error.log\n"
                + "lc-messages-dir=" + b + "/share\n"
                + "character-set-server=utf8mb4\n"
                + "collation-server=utf8mb4_unicode_ci\n"
                + "bind-address=127.0.0.1\n"
                + "port=" + port + "\n"
                + "skip-name-resolve=ON\n"
                + "innodb_buffer_pool_size=" + pool + "M\n"
                + "innodb_log_file_size=16M\n"
                + "innodb_flush_log_at_trx_commit=2\n"
                + "innodb_flush_method=fsync\n"
                + "innodb_use_native_aio=OFF\n"
                + "key_buffer_size=8M\n"
                + "aria_pagecache_buffer_size=8M\n"
                + "tmp_table_size=16M\n"
                + "max_heap_table_size=16M\n"
                + "sort_buffer_size=256K\n"
                + "join_buffer_size=256K\n"
                + "read_buffer_size=256K\n"
                + "read_rnd_buffer_size=256K\n"
                + "thread_cache_size=4\n"
                + "table_open_cache=128\n"
                + "max_connections=30\n"
                + "loose-performance_schema=OFF\n"
                + "query_cache_size=0\n"
                + "max_allowed_packet=64M\n"
                + "wait_timeout=300\n"
                + "interactive_timeout=300\n"
                + "sql_mode=NO_ENGINE_SUBSTITUTION\n"
                + "[client]\n"
                + "socket=" + b + "/run/mariadb.sock\n"
                + "default-character-set=utf8mb4\n";
    }

    /** mysql_native_password hash: '*' + hex(SHA1(SHA1(password))). */
    public static String nativePasswordHash(String password) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] first = sha1.digest(password.getBytes(StandardCharsets.UTF_8));
            byte[] second = sha1.digest(first);
            StringBuilder sb = new StringBuilder("*");
            for (byte x : second) sb.append(String.format(Locale.ROOT, "%02X", x));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Alphanumeric-only generated password (safe in SQL and config). */
    public static String generatePassword(int length) {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
        SecureRandom rnd = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            sb.append(chars.charAt(rnd.nextInt(chars.length())));
        }
        return sb.toString();
    }

    /**
     * SQL appended to the official bootstrap stream: set the root
     * password and drop extra root accounts in the same bootstrap run,
     * so the server never listens with a passwordless root. Bootstrap
     * runs skip-grant-tables, so ALTER USER is rejected (ERROR 1290,
     * host-verified); global_priv JSON is updated directly.
     */
    public static String bootstrapTailSql(String rootPassword) {
        String hash = nativePasswordHash(rootPassword);
        return "\nUPDATE mysql.global_priv\n"
                + "  SET Priv=JSON_SET(Priv,'$.plugin','mysql_native_password',"
                + "'$.authentication_string','" + hash + "')\n"
                + "  WHERE User='root' AND Host IN ('localhost','127.0.0.1');\n"
                + "DELETE FROM mysql.global_priv WHERE User='root' "
                + "AND Host NOT IN ('localhost','127.0.0.1');\n"
                + "DELETE FROM mysql.proxies_priv WHERE User='root' "
                + "AND Host NOT IN ('localhost','127.0.0.1');\n";
    }

    public static String bootstrapHeadSql() {
        return "create database if not exists mysql;\nuse mysql;\n"
                + "SET @auth_root_socket=NULL;\n";
    }

    /** Official bootstrap SQL files in mariadb-install-db order. */
    public static final String[] BOOTSTRAP_FILES = {
            "mysql_system_tables.sql",
            "mysql_performance_tables.sql",
            "mysql_system_tables_data.sql",
            "maria_add_gis_sp_bootstrap.sql",
            "mysql_sys_schema.sql",
    };

    /** Identifier whitelist for database / user names built into SQL. */
    public static String validateIdentifier(String name) {
        if (name == null || name.trim().isEmpty()) return "名字不能为空。";
        String n = name.trim();
        if (n.length() > 64) return "名字太长（最多 64 个字符）。";
        if (!n.matches("[A-Za-z0-9_]+")) {
            return "只能用英文字母、数字和下划线，比如 site1、my_db。";
        }
        String lower = n.toLowerCase(Locale.ROOT);
        if (lower.equals("mysql") || lower.equals("root")
                || lower.equals("information_schema")
                || lower.equals("performance_schema")
                || lower.equals("sys")) {
            return "这个名字是系统保留的，换一个。";
        }
        return null;
    }

    /** Create database + dual-host user (TCP 127.0.0.1 and socket). */
    public static String createDatabaseSql(String db, String user, String password) {
        String err = validateIdentifier(db);
        if (err != null) throw new IllegalArgumentException(err);
        err = validateIdentifier(user);
        if (err != null) throw new IllegalArgumentException(err);
        if (password == null || !password.matches("[A-Za-z0-9]+")) {
            throw new IllegalArgumentException("密码只能用字母和数字。");
        }
        return "CREATE DATABASE IF NOT EXISTS `" + db + "` "
                + "CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;\n"
                + "CREATE USER IF NOT EXISTS '" + user + "'@'127.0.0.1' "
                + "IDENTIFIED BY '" + password + "';\n"
                + "CREATE USER IF NOT EXISTS '" + user + "'@'localhost' "
                + "IDENTIFIED BY '" + password + "';\n"
                + "ALTER USER '" + user + "'@'127.0.0.1' IDENTIFIED BY '"
                + password + "';\n"
                + "ALTER USER '" + user + "'@'localhost' IDENTIFIED BY '"
                + password + "';\n"
                + "GRANT ALL PRIVILEGES ON `" + db + "`.* TO '" + user
                + "'@'127.0.0.1';\n"
                + "GRANT ALL PRIVILEGES ON `" + db + "`.* TO '" + user
                + "'@'localhost';\n"
                + "FLUSH PRIVILEGES;\n";
    }

    public static String dropDatabaseSql(String db, String user) {
        String err = validateIdentifier(db);
        if (err != null) throw new IllegalArgumentException(err);
        StringBuilder sb = new StringBuilder();
        sb.append("DROP DATABASE IF EXISTS `").append(db).append("`;\n");
        if (user != null && validateIdentifier(user) == null) {
            sb.append("DROP USER IF EXISTS '").append(user)
                    .append("'@'127.0.0.1';\n");
            sb.append("DROP USER IF EXISTS '").append(user)
                    .append("'@'localhost';\n");
        }
        sb.append("FLUSH PRIVILEGES;\n");
        return sb.toString();
    }

    /** Heuristic: does this site look like it needs MySQL? */
    public static boolean looksLikeMysqlSite(String combinedText) {
        if (combinedText == null) return false;
        String t = combinedText.toLowerCase(Locale.ROOT);
        return t.contains("mysqli_connect") || t.contains("new mysqli")
                || t.contains("mysql:host") || t.contains("pdo_mysql")
                || t.contains("db_host") || t.contains("database host");
    }
}
