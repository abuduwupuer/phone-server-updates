package com.phoneserver.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import com.phoneserver.app.core.BackupCore;
import com.phoneserver.app.core.DbCore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * SQLite operations for the in-app database manager, using Android's
 * built-in SQLite. All calls are synchronous; UI must call off the
 * main thread for anything non-trivial.
 */
public final class DatabaseManager {

    private DatabaseManager() { }

    public static final class TableInfo {
        public String name;
        public long rowCount;
        public List<ColumnInfo> columns = new ArrayList<>();
    }

    public static final class ColumnInfo {
        public String name;
        public String type;
        public boolean notNull;
        public boolean primaryKey;
    }

    public static final class Page {
        public List<String> columns = new ArrayList<>(); // includes __rowid__ first
        public List<List<String>> rows = new ArrayList<>();
        public long totalRows;
    }

    public static final class SqlResult {
        public boolean isQuery;
        public List<String> columns = new ArrayList<>();
        public List<List<String>> rows = new ArrayList<>();
        public long affectedRows = -1;
        public String message = "";
    }

    private static SQLiteDatabase open(File dbFile, boolean readOnly) {
        int flags = readOnly
                ? SQLiteDatabase.OPEN_READONLY
                : SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY;
        return SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, flags);
    }

    /** Flush WAL into the main file so a plain file copy is a
        consistent backup. Best-effort. */
    public static void checkpoint(File dbFile) {
        try {
            SQLiteDatabase db = open(dbFile, false);
            try {
                try (Cursor c = db.rawQuery(
                        "PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                    c.moveToFirst();
                }
            } finally {
                db.close();
            }
        } catch (Exception ignored) { }
    }

    /** Create an empty database file (with a starter table) if missing. */
    public static void createDatabase(File dbFile) {
        File parent = dbFile.getParentFile();
        if (parent != null) parent.mkdirs();
        SQLiteDatabase db = open(dbFile, false);
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS notes ("
                    + "id INTEGER PRIMARY KEY, title TEXT, content TEXT, created_at TEXT)");
        } finally {
            db.close();
        }
    }

    public static List<TableInfo> listTables(File dbFile) {
        List<TableInfo> out = new ArrayList<>();
        SQLiteDatabase db = open(dbFile, true);
        try {
            List<String> names = new ArrayList<>();
            try (Cursor c = db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' "
                            + "AND name NOT LIKE 'sqlite_%' ORDER BY name", null)) {
                while (c.moveToNext()) names.add(c.getString(0));
            }
            for (String name : names) {
                TableInfo t = new TableInfo();
                t.name = name;
                t.columns = tableColumns(db, name);
                try (Cursor c = db.rawQuery(
                        "SELECT COUNT(*) FROM " + DbCore.quoteIdent(name), null)) {
                    if (c.moveToFirst()) t.rowCount = c.getLong(0);
                } catch (Exception ignored) {
                    t.rowCount = -1;
                }
                out.add(t);
            }
        } finally {
            db.close();
        }
        return out;
    }

    public static List<ColumnInfo> tableColumns(File dbFile, String table) {
        SQLiteDatabase db = open(dbFile, true);
        try {
            return tableColumns(db, table);
        } finally {
            db.close();
        }
    }

    private static List<ColumnInfo> tableColumns(SQLiteDatabase db, String table) {
        List<ColumnInfo> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "PRAGMA table_info(" + DbCore.quoteIdent(table) + ")", null)) {
            while (c.moveToNext()) {
                ColumnInfo col = new ColumnInfo();
                col.name = c.getString(1);
                col.type = c.getString(2);
                col.notNull = c.getInt(3) != 0;
                col.primaryKey = c.getInt(5) != 0;
                out.add(col);
            }
        }
        return out;
    }

    public static Page browse(File dbFile, String table, String search,
                              int pageSize, int pageIndex) {
        Page page = new Page();
        SQLiteDatabase db = open(dbFile, true);
        try {
            List<ColumnInfo> cols = tableColumns(db, table);
            List<String> colNames = new ArrayList<>();
            for (ColumnInfo c : cols) colNames.add(c.name);
            DbCore.SqlAndArgs q = DbCore.buildBrowseQuery(
                    table, colNames, search, pageSize, pageIndex * pageSize);
            Cursor cursor;
            try {
                cursor = db.rawQuery(q.sql, q.args.toArray(new String[0]));
                // Force execution now so WITHOUT ROWID tables fail here.
                cursor.getCount();
            } catch (Exception noRowid) {
                q = DbCore.buildBrowseQuery(table, colNames, search,
                        pageSize, pageIndex * pageSize, false);
                cursor = db.rawQuery(q.sql, q.args.toArray(new String[0]));
            }
            try (Cursor c = cursor) {
                for (String cn : c.getColumnNames()) page.columns.add(cn);
                while (c.moveToNext()) {
                    List<String> row = new ArrayList<>();
                    for (int i = 0; i < c.getColumnCount(); i++) {
                        row.add(cellText(c, i));
                    }
                    page.rows.add(row);
                }
            }
            // Total (respecting search) for pagination display.
            String countSql = "SELECT COUNT(*) FROM " + DbCore.quoteIdent(table);
            List<String> countArgs = new ArrayList<>();
            if (search != null && !search.trim().isEmpty() && !colNames.isEmpty()) {
                StringBuilder sb = new StringBuilder(countSql).append(" WHERE ");
                for (int i = 0; i < colNames.size(); i++) {
                    if (i > 0) sb.append(" OR ");
                    sb.append("CAST(").append(DbCore.quoteIdent(colNames.get(i)))
                            .append(" AS TEXT) LIKE ? ESCAPE '\\'");
                    countArgs.add("%" + DbCore.escapeLike(search.trim()) + "%");
                }
                countSql = sb.toString();
            }
            try (Cursor c = db.rawQuery(countSql, countArgs.toArray(new String[0]))) {
                if (c.moveToFirst()) page.totalRows = c.getLong(0);
            }
        } finally {
            db.close();
        }
        return page;
    }

    /** Execute one SQL statement. Caller classifies + confirms writes first. */
    public static SqlResult execute(File dbFile, String sql) {
        SqlResult r = new SqlResult();
        if (DbCore.hasMultipleStatements(sql)) {
            throw new IllegalArgumentException("一次只能执行一条 SQL，"
                    + "请拆开一条一条执行，免得后面的被悄悄跳过。");
        }
        DbCore.SqlKind kind = DbCore.classifySql(sql);
        String trimmed = sql.trim();
        if (trimmed.endsWith(";")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        if (kind == DbCore.SqlKind.READ) {
            r.isQuery = true;
            SQLiteDatabase db = open(dbFile, true);
            try (Cursor c = db.rawQuery(trimmed, null)) {
                for (String cn : c.getColumnNames()) r.columns.add(cn);
                int cap = 200;
                while (c.moveToNext() && r.rows.size() < cap) {
                    List<String> row = new ArrayList<>();
                    for (int i = 0; i < c.getColumnCount(); i++) row.add(cellText(c, i));
                    r.rows.add(row);
                }
                r.message = "查询完成，显示 " + r.rows.size() + " 行"
                        + (r.rows.size() >= cap ? "（只显示前 200 行）" : "") + "。";
            } finally {
                db.close();
            }
            return r;
        }
        SQLiteDatabase db = open(dbFile, false);
        try {
            String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("insert") || lower.startsWith("update")
                    || lower.startsWith("delete") || lower.startsWith("replace")
                    || lower.startsWith("with")) {
                try (SQLiteStatement st = db.compileStatement(trimmed)) {
                    long v = st.executeUpdateDelete();
                    // For INSERT this is the new rowid, not a row count.
                    r.affectedRows = lower.startsWith("insert")
                            || lower.startsWith("replace") ? 1 : v;
                }
                r.message = "执行成功，影响了 " + r.affectedRows + " 行。";
            } else {
                db.execSQL(trimmed);
                r.affectedRows = 0;
                r.message = "执行成功。";
            }
        } finally {
            db.close();
        }
        return r;
    }

    public static long insertRow(File dbFile, String table, ContentValues values) {
        SQLiteDatabase db = open(dbFile, false);
        try {
            if (values.size() == 0) {
                db.execSQL("INSERT INTO " + DbCore.quoteIdent(table) + " DEFAULT VALUES");
                return -1;
            }
            StringBuilder cols = new StringBuilder(), marks = new StringBuilder();
            List<String> args = new ArrayList<>();
            for (String k : values.keySet()) {
                if (cols.length() > 0) { cols.append(","); marks.append(","); }
                cols.append(DbCore.quoteIdent(k)); marks.append("?");
                args.add(values.getAsString(k));
            }
            try (SQLiteStatement st = db.compileStatement("INSERT INTO "
                    + DbCore.quoteIdent(table) + " (" + cols + ") VALUES (" + marks + ")")) {
                for (int i = 0; i < args.size(); i++) {
                    if (args.get(i) == null) st.bindNull(i + 1);
                    else st.bindString(i + 1, args.get(i));
                }
                return st.executeInsert();
            }
        } finally {
            db.close();
        }
    }

    public static int updateRow(File dbFile, String table, long rowid,
                                ContentValues values) {
        SQLiteDatabase db = open(dbFile, false);
        try {
            StringBuilder set = new StringBuilder();
            List<String> args = new ArrayList<>();
            for (String k : values.keySet()) {
                if (set.length() > 0) set.append(",");
                set.append(DbCore.quoteIdent(k)).append("=?");
                args.add(values.getAsString(k));
            }
            if (set.length() == 0) return 0;
            try (SQLiteStatement st = db.compileStatement("UPDATE "
                    + DbCore.quoteIdent(table) + " SET " + set + " WHERE rowid=?")) {
                for (int i = 0; i < args.size(); i++) {
                    if (args.get(i) == null) st.bindNull(i + 1);
                    else st.bindString(i + 1, args.get(i));
                }
                st.bindLong(args.size() + 1, rowid);
                return st.executeUpdateDelete();
            }
        } finally {
            db.close();
        }
    }

    public static int deleteRow(File dbFile, String table, long rowid) {
        SQLiteDatabase db = open(dbFile, false);
        try {
            try (SQLiteStatement st = db.compileStatement(
                    "DELETE FROM " + DbCore.quoteIdent(table) + " WHERE rowid=?")) {
                st.bindLong(1, rowid);
                return st.executeUpdateDelete();
            }
        } finally {
            db.close();
        }
    }

    /** Raw edit values: full text, null stays null, BLOB sentinel. */
    public static java.util.Map<String, String> rowRawValues(
            File dbFile, String table, long rowid) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        SQLiteDatabase db = open(dbFile, true);
        try (Cursor c = db.rawQuery("SELECT * FROM " + DbCore.quoteIdent(table)
                + " WHERE rowid=?", new String[]{String.valueOf(rowid)})) {
            if (c.moveToFirst()) {
                for (int i = 0; i < c.getColumnCount(); i++) {
                    if (c.isNull(i)) out.put(c.getColumnName(i), null);
                    else if (c.getType(i) == Cursor.FIELD_TYPE_BLOB) {
                        byte[] b = c.getBlob(i);
                        out.put(c.getColumnName(i),
                                "\u0000BLOB:" + (b == null ? 0 : b.length));
                    } else out.put(c.getColumnName(i), c.getString(i));
                }
            }
        } finally { db.close(); }
        return out;
    }

    public static String integrityCheck(File dbFile) {
        SQLiteDatabase db = open(dbFile, true);
        try (Cursor c = db.rawQuery("PRAGMA integrity_check", null)) {
            return c.moveToFirst() ? c.getString(0) : "无法检查";
        } finally { db.close(); }
    }

    // ---- whole-database SQL export / import (v2.6.0) ----------------------

    /** Dump schema + every row as a restorable .sql script. */
    public static String dumpSql(File dbFile) {
        checkpoint(dbFile);
        SQLiteDatabase db = open(dbFile, true);
        try {
            List<String> schema = new ArrayList<>();
            List<String> tables = new ArrayList<>();
            try (Cursor c = db.rawQuery(
                    "SELECT type, name, sql FROM sqlite_master "
                            + "WHERE sql IS NOT NULL "
                            + "AND name NOT LIKE 'sqlite_%' "
                            + "ORDER BY CASE type WHEN 'table' THEN 0 "
                            + "WHEN 'index' THEN 1 WHEN 'view' THEN 2 "
                            + "ELSE 3 END, name", null)) {
                while (c.moveToNext()) {
                    schema.add(c.getString(2));
                    if ("table".equals(c.getString(0))) {
                        tables.add(c.getString(1));
                    }
                }
            }
            java.util.Map<String, List<Object[]>> rows =
                    new java.util.LinkedHashMap<>();
            for (String table : tables) {
                List<Object[]> tableRows = new ArrayList<>();
                try (Cursor c = db.rawQuery(
                        "SELECT * FROM " + DbCore.quoteIdent(table), null)) {
                    while (c.moveToNext()) {
                        Object[] row = new Object[c.getColumnCount()];
                        for (int i = 0; i < row.length; i++) {
                            if (c.isNull(i)) row[i] = null;
                            else switch (c.getType(i)) {
                                case Cursor.FIELD_TYPE_INTEGER:
                                    row[i] = c.getLong(i); break;
                                case Cursor.FIELD_TYPE_FLOAT:
                                    row[i] = c.getDouble(i); break;
                                case Cursor.FIELD_TYPE_BLOB:
                                    row[i] = c.getBlob(i); break;
                                default:
                                    row[i] = c.getString(i); break;
                            }
                        }
                        tableRows.add(row);
                    }
                }
                rows.put(table, tableRows);
            }
            // AUTOINCREMENT bookkeeping, when present.
            try (Cursor c = db.rawQuery(
                    "SELECT name, seq FROM sqlite_sequence", null)) {
                List<Object[]> seq = new ArrayList<>();
                while (c.moveToNext()) {
                    seq.add(new Object[]{c.getString(0), c.getLong(1)});
                }
                if (!seq.isEmpty()) {
                    schema.add("CREATE TABLE IF NOT EXISTS "
                            + "sqlite_sequence(name,seq)");
                    rows.put("sqlite_sequence", seq);
                }
            } catch (Exception ignored) { }
            return BackupCore.buildSqliteDump(dbFile.getName(), schema, rows);
        } finally {
            db.close();
        }
    }

    /**
     * Replace the database contents with a .sql script (our own dump
     * format). Every statement is validated first; execution runs in
     * one transaction so a bad script rolls back instead of leaving a
     * half-imported database. Caller auto-backs-up the current file.
     * Returns the number of statements executed.
     */
    public static int importSql(File dbFile, String script) {
        List<String> statements = BackupCore.splitSqlStatements(script);
        if (statements.isEmpty()) {
            throw new IllegalArgumentException(
                    "这个文件里没有能导入的数据，原数据库没有动。");
        }
        for (String stmt : statements) {
            if (!BackupCore.isImportableStatement(stmt)) {
                String head = stmt.length() > 40
                        ? stmt.substring(0, 40) + "…" : stmt;
                throw new IllegalArgumentException(
                        "这个数据文件里有不能导入的内容（" + head
                                + "），已取消，原数据库没有动。");
            }
        }
        checkpoint(dbFile);
        SQLiteDatabase db = open(dbFile, false);
        try {
            db.beginTransaction();
            try {
                // Clear current user objects; the script recreates them.
                List<String[]> objects = new ArrayList<>();
                try (Cursor c = db.rawQuery(
                        "SELECT type, name FROM sqlite_master "
                                + "WHERE name NOT LIKE 'sqlite_%' "
                                + "AND type IN ('table','view','trigger')",
                        null)) {
                    while (c.moveToNext()) {
                        objects.add(new String[]{c.getString(0),
                                c.getString(1)});
                    }
                }
                db.execSQL("PRAGMA foreign_keys=OFF");
                for (String[] o : objects) {
                    if ("trigger".equals(o[0])) {
                        db.execSQL("DROP TRIGGER IF EXISTS "
                                + DbCore.quoteIdent(o[1]));
                    }
                }
                for (String[] o : objects) {
                    if ("view".equals(o[0])) {
                        db.execSQL("DROP VIEW IF EXISTS "
                                + DbCore.quoteIdent(o[1]));
                    } else if ("table".equals(o[0])) {
                        db.execSQL("DROP TABLE IF EXISTS "
                                + DbCore.quoteIdent(o[1]));
                    }
                }
                try {
                    db.execSQL("DELETE FROM sqlite_sequence");
                } catch (Exception ignored) { }
                int ran = 0;
                for (String stmt : statements) {
                    String lower = stmt.trim().toLowerCase(
                            java.util.Locale.ROOT);
                    if (lower.equals("begin transaction")
                            || lower.equals("begin")
                            || lower.equals("commit")
                            || lower.equals("end")
                            || lower.startsWith("pragma foreign_keys")) {
                        continue;
                    }
                    db.execSQL(stmt);
                    ran++;
                }
                db.setTransactionSuccessful();
                return ran;
            } finally {
                db.endTransaction();
                try { db.execSQL("PRAGMA foreign_keys=ON"); }
                catch (Exception ignored) { }
            }
        } finally {
            db.close();
        }
    }

    private static String cellText(Cursor c, int i) {
        if (c.isNull(i)) return "NULL";
        int type = c.getType(i);
        if (type == Cursor.FIELD_TYPE_BLOB) {
            byte[] b = c.getBlob(i);
            return "[二进制 " + (b == null ? 0 : b.length) + " 字节]";
        }
        String s = c.getString(i);
        if (s != null && s.length() > 500) s = s.substring(0, 500) + "…";
        return s == null ? "" : s;
    }
}
