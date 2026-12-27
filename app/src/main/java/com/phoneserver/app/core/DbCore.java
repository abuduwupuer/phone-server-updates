package com.phoneserver.app.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java database helpers: SQLite file discovery/validation, SQL
 * classification, backup rotation, env-config parsing and TCP probing.
 * Actual SQLite execution on Android uses android.database.sqlite;
 * everything here is desktop-testable without Android APIs.
 */
public final class DbCore {

    private DbCore() { }

    public static final class DbFile {
        public File file;
        public String name;
        /** Path relative to the site dir, for display (e.g. data/app.db). */
        public String relativePath;
        public long sizeBytes;
        public boolean inDataDir;
    }

    public enum SqlKind { READ, WRITE, DDL, DANGEROUS, EMPTY }

    public static final class SqlAndArgs {
        public String sql;
        public List<String> args = new ArrayList<>();
    }

    // ---- discovery --------------------------------------------------------

    public static boolean isDatabaseFileName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".db") || n.endsWith(".sqlite") || n.endsWith(".sqlite3");
    }

    /** True when the file starts with the SQLite 3 header. */
    public static boolean isSqliteFile(File f) {
        if (f == null || !f.isFile() || f.length() < 16) return false;
        byte[] head = new byte[16];
        try (InputStream in = new FileInputStream(f)) {
            int read = 0;
            while (read < 16) {
                int n = in.read(head, read, 16 - read);
                if (n < 0) break;
                read += n;
            }
            if (read < 16) return false;
        } catch (IOException e) {
            return false;
        }
        String magic = new String(head, StandardCharsets.US_ASCII);
        return magic.startsWith("SQLite format 3");
    }

    /** Find SQLite databases under the site's files/ and data/ dirs. */
    public static List<DbFile> discover(File siteDir, File filesDir, File dataDir) {
        List<DbFile> out = new ArrayList<>();
        collect(siteDir, filesDir, false, out, 0);
        collect(siteDir, dataDir, true, out, 0);
        out.sort(Comparator.comparing((DbFile d) -> !d.inDataDir)
                .thenComparing(d -> d.relativePath.toLowerCase(Locale.ROOT)));
        return out;
    }

    /**
     * Collapse seed/live duplicates for the easy viewer: preconfigured
     * packages ship a seed database inside the site files (e.g.
     * data/faka.sqlite3) that is copied into the app data dir on
     * first run, and the data-dir copy is the live one users and
     * orders land in. Showing both invites opening the empty seed,
     * so when the same file name exists in the data dir, the files/
     * copy is dropped. Order of the survivors is preserved.
     */
    public static List<DbFile> preferLiveDatabases(List<DbFile> dbs) {
        if (dbs == null || dbs.isEmpty()) return new ArrayList<>();
        java.util.Set<String> liveNames = new java.util.HashSet<>();
        for (DbFile d : dbs) {
            if (d.inDataDir) liveNames.add(d.name.toLowerCase(Locale.ROOT));
        }
        List<DbFile> out = new ArrayList<>();
        for (DbFile d : dbs) {
            if (!d.inDataDir
                    && liveNames.contains(d.name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            out.add(d);
        }
        return out;
    }

    /** Database size including WAL sidecars, so the number the user
        sees does not jump around while the site is writing. */
    public static long sizeWithWal(File dbFile) {
        if (dbFile == null) return 0;
        long total = dbFile.isFile() ? dbFile.length() : 0;
        File wal = new File(dbFile.getPath() + "-wal");
        if (wal.isFile()) total += wal.length();
        File shm = new File(dbFile.getPath() + "-shm");
        if (shm.isFile()) total += shm.length();
        return total;
    }

    private static void collect(File siteDir, File dir, boolean inData,
                                List<DbFile> out, int depth) {
        if (dir == null || !dir.isDirectory() || depth > 6 || out.size() >= 100) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            if (f.isDirectory()) {
                if (!f.getName().equals(".git")) collect(siteDir, f, inData, out, depth + 1);
            } else if (isDatabaseFileName(f.getName()) && isSqliteFile(f)) {
                DbFile d = new DbFile();
                d.file = f;
                d.name = f.getName();
                d.sizeBytes = f.length();
                d.inDataDir = inData;
                try {
                    d.relativePath = siteDir.getCanonicalFile().toPath()
                            .relativize(f.getCanonicalFile().toPath()).toString();
                } catch (Exception e) {
                    d.relativePath = (inData ? "data/" : "files/") + f.getName();
                }
                out.add(d);
            }
        }
    }

    // ---- SQL classification -------------------------------------------------

    /**
     * Classify one SQL statement so the UI can run reads directly and ask
     * for confirmation before anything that changes data.
     */
    /** True when more than one statement (semicolon outside quotes). */
    public static boolean hasMultipleStatements(String sql) {
        if (sql == null) return false;
        String s = sql.trim();
        if (s.endsWith(";")) s = s.substring(0, s.length() - 1);
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inDouble) {
                if (inSingle && i + 1 < s.length() && s.charAt(i + 1) == '\'') i++;
                else inSingle = !inSingle;
            } else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == ';' && !inSingle && !inDouble) return true;
        }
        return false;
    }

    public static SqlKind classifySql(String sql) {
        if (sql == null) return SqlKind.EMPTY;
        String s = stripComments(sql).trim();
        if (s.isEmpty()) return SqlKind.EMPTY;
        // Multiple statements are treated as dangerous: run them one by one.
        String core = s.endsWith(";") ? s.substring(0, s.length() - 1) : s;
        if (core.contains(";")) return SqlKind.DANGEROUS;
        String lower = core.toLowerCase(Locale.ROOT);
        String first = lower.split("\\s+", 2)[0];
        switch (first) {
            case "select":
            case "explain":
            case "values":
                // load_extension can load native code: never a plain read.
                if (lower.contains("load_extension")) return SqlKind.DANGEROUS;
                return SqlKind.READ;
            case "pragma":
                return lower.contains("=") ? SqlKind.WRITE : SqlKind.READ;
            case "with":
                // WITH ... SELECT is a read; WITH ... INSERT/UPDATE/DELETE/
                // REPLACE writes.
                if (lower.contains(" insert ") || lower.contains(" update ")
                        || lower.contains(" delete ")
                        || lower.contains(" replace ")) return SqlKind.WRITE;
                return SqlKind.READ;
            case "insert":
            case "update":
            case "delete":
            case "replace":
                return SqlKind.WRITE;
            case "create":
            case "alter":
                return SqlKind.DDL;
            case "drop":
            case "truncate":
            case "vacuum":
            case "attach":
            case "detach":
            case "reindex":
                return SqlKind.DANGEROUS;
            default:
                return SqlKind.DANGEROUS;
        }
    }

    private static String stripComments(String sql) {
        StringBuilder sb = new StringBuilder();
        boolean inSingle = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') inSingle = !inSingle;
            if (!inSingle && c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                while (i < sql.length() && sql.charAt(i) != '\n') i++;
                continue;
            }
            if (!inSingle && c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? sql.length() - 1 : end + 1;
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    public static String quoteIdent(String ident) {
        return "\"" + String.valueOf(ident).replace("\"", "\"\"") + "\"";
    }

    /** Paged browse query with optional LIKE search across the given columns. */
    public static SqlAndArgs buildBrowseQuery(String table, List<String> columns,
                                              String search, int limit, int offset) {
        return buildBrowseQuery(table, columns, search, limit, offset, true);
    }

    public static SqlAndArgs buildBrowseQuery(String table, List<String> columns,
                                              String search, int limit, int offset,
                                              boolean withRowid) {
        SqlAndArgs q = new SqlAndArgs();
        StringBuilder sb = new StringBuilder(withRowid
                ? "SELECT rowid AS __rowid__, * FROM "
                : "SELECT NULL AS __rowid__, * FROM ")
                .append(quoteIdent(table));
        if (search != null && !search.trim().isEmpty()
                && columns != null && !columns.isEmpty()) {
            sb.append(" WHERE ");
            for (int i = 0; i < columns.size(); i++) {
                if (i > 0) sb.append(" OR ");
                sb.append("CAST(").append(quoteIdent(columns.get(i)))
                        .append(" AS TEXT) LIKE ? ESCAPE '\\'");
                q.args.add("%" + escapeLike(search.trim()) + "%");
            }
        }
        sb.append(" LIMIT ").append(Math.max(1, limit))
                .append(" OFFSET ").append(Math.max(0, offset));
        q.sql = sb.toString();
        return q;
    }

    public static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%")
                .replace("_", "\\_");
    }

    public static String createTableTemplate(String table) {
        String t = (table == null || table.trim().isEmpty()) ? "my_table" : table.trim();
        return "CREATE TABLE " + quoteIdent(t) + " (\n"
                + "  id INTEGER PRIMARY KEY,\n"
                + "  name TEXT,\n"
                + "  value TEXT,\n"
                + "  created_at TEXT\n"
                + ")";
    }

    // ---- backup / restore ---------------------------------------------------

    /** Copy db into backupDir with a timestamped name; keep newest `keep`. */
    public static File backupDatabase(File db, File backupDir, int keep) throws IOException {
        if (!backupDir.exists()) backupDir.mkdirs();
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        // Path hash: same-named DBs in files/ and data/ get separate pools.
        String base = db.getName() + "-" + Integer.toHexString(db.getAbsolutePath().hashCode());
        File dest = new File(backupDir, base + "." + ts + ".bak");
        int n = 1;
        while (dest.exists()) {
            dest = new File(backupDir, base + "." + ts + "-" + (n++) + ".bak");
        }
        copyFile(db, dest);
        pruneBackups(backupDir, base, keep);
        return dest;
    }

    public static String backupBaseName(File db) {
        return db.getName() + "-" + Integer.toHexString(db.getAbsolutePath().hashCode());
    }

    public static void pruneBackups(File backupDir, String baseName, int keep) {
        File[] files = backupDir.listFiles((d, name) ->
                name.startsWith(baseName + ".") && name.endsWith(".bak"));
        if (files == null || files.length <= keep) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = keep; i < files.length; i++) {
            try { files[i].delete(); } catch (Exception ignored) { }
        }
    }

    public static List<File> listBackups(File backupDir, String baseName) {
        List<File> out = new ArrayList<>();
        File[] files = backupDir.listFiles((d, name) ->
                name.startsWith(baseName + ".") && name.endsWith(".bak"));
        if (files != null) {
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            out.addAll(Arrays.asList(files));
        }
        return out;
    }

    /**
     * Replace target db with an imported file after validating it is really
     * SQLite; the previous db is auto-backed-up first. Returns backup file
     * (or null when there was nothing to back up).
     */
    public static File importDatabase(File imported, File target, File backupDir)
            throws IOException {
        if (!isSqliteFile(imported)) {
            throw new IOException("这个文件不是 SQLite 数据库（文件头不对），已取消导入，原数据库没动。");
        }
        File backup = null;
        if (target.isFile()) backup = backupDatabase(target, backupDir, 5);
        File parent = target.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".importing");
        copyFile(imported, tmp);
        if (!isSqliteFile(tmp)) {
            tmp.delete();
            throw new IOException("导入的数据库校验失败，已取消，原数据库没动。");
        }
        // Atomic swap with rollback; WAL sidecars removed only after
        // the new file is in place.
        File aside = new File(target.getPath() + ".old-" + System.currentTimeMillis());
        boolean movedAside = target.exists() && target.renameTo(aside);
        if (target.exists() && !movedAside) {
            tmp.delete();
            throw new IOException("原数据库文件被占用，导入已取消，原数据库没动。");
        }
        try {
            if (!tmp.renameTo(target)) { copyFile(tmp, target); tmp.delete(); }
        } catch (IOException e) {
            target.delete();
            if (movedAside) aside.renameTo(target);
            throw new IOException("导入失败，已恢复原数据库：" + e.getMessage());
        }
        new File(target.getPath() + "-wal").delete();
        new File(target.getPath() + "-shm").delete();
        new File(target.getPath() + "-journal").delete();
        if (movedAside) aside.delete();
        return backup;
    }

    public static void copyFile(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = new FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    // ---- env / database connection config -----------------------------------

    public static final String[] KNOWN_ENV_KEYS = {
            "DB_HOST", "DB_PORT", "DB_NAME", "DB_USER", "DB_PASS",
            "DATABASE_URL", "APP_ENV", "APP_DEBUG"
    };

    public static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String k = key.toUpperCase(Locale.ROOT);
        return k.contains("PASS") || k.contains("SECRET") || k.contains("TOKEN")
                || k.contains("KEY") || k.contains("DATABASE_URL") || k.contains("PWD")
                || k.contains("AUTH") || k.contains("DSN") || k.contains("CREDENTIAL")
                || k.contains("PRIVATE");
    }

    public static String maskValue(String key, String value) {
        if (value == null || value.isEmpty()) return "（未填写）";
        if (!isSensitiveKey(key)) return value;
        if (value.length() <= 4) return "••••";
        return value.substring(0, 2) + "••••••" + value.substring(value.length() - 2);
    }

    /** Parse KEY=VALUE lines (also accepts a pasted .env). */
    public static LinkedHashMap<String, String> parseEnv(String text) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        if (text == null) return map;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("export ")) line = line.substring(7).trim();
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim().toUpperCase(Locale.ROOT);
            String value = line.substring(eq + 1).trim();
            if ((value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2)
                    || (value.startsWith("'") && value.endsWith("'") && value.length() >= 2)) {
                value = value.substring(1, value.length() - 1);
            }
            if (key.matches("[A-Z_][A-Z0-9_]*")) map.put(key, value);
        }
        return map;
    }

    public static String serializeEnv(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    /** TCP reachability probe for an external DB server; honest result text. */
    public static String tcpProbe(String host, int port, int timeoutMs) {
        if (host == null || host.trim().isEmpty()) return "还没填数据库服务器地址（DB_HOST）。";
        if (port < 1 || port > 65535) return "端口不对，要在 1–65535 之间（MySQL 默认 3306）。";
        long t0 = System.currentTimeMillis();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host.trim(), port), timeoutMs);
            long ms = System.currentTimeMillis() - t0;
            return "✅ 能连上 " + host.trim() + ":" + port + "（用了 " + ms + " 毫秒）。"
                    + "这只说明网络通、端口开着，账号密码对不对要等后端运行时真正登录时才知道。";
        } catch (Exception e) {
            return "❌ 连不上 " + host.trim() + ":" + port + "：" + e.getMessage()
                    + "。检查地址、端口、服务器防火墙，以及 MySQL 是否允许远程连接。";
        }
    }
}
