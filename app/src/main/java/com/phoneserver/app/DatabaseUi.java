package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「数据库」tab: discover SQLite files in the current site, browse/edit
 * tables and rows, run SQL with write-confirmation, backup/import/export,
 * and manage DB connection env config (MySQL stays external).
 */
public final class DatabaseUi {

    /** File-picker actions delegated to MainActivity (SAF request codes). */
    public interface FileActions {
        void pickImportDatabase(DatabaseUi ui);
        void exportDatabase(File dbFile);
        void exportDatabaseSql(File dbFile);
    }

    private final Activity activity;
    private final SiteStore store;
    private final FileActions fileActions;

    private TextView siteText;
    private LinearLayout dbListLayout;
    private TextView currentDbText;
    private LinearLayout tableLayout;
    private EditText searchEdit;
    private TextView pageInfoText;
    private LinearLayout rowsLayout;
    private EditText sqlEdit;
    private TextView sqlResultText;
    private final Map<String, EditText> envEdits = new LinkedHashMap<>();
    private TextView envSavedText;

    private File currentDb;
    private String currentTable;
    private List<DatabaseManager.ColumnInfo> currentColumns = new ArrayList<>();
    private int pageIndex = 0;
    private boolean tablesExpanded = false;
    private volatile int requestGen = 0; // drops stale async results
    private static final int PAGE_SIZE = 20;
    private DatabaseManager.Page currentPage;

    public DatabaseUi(Activity activity, SiteStore store, FileActions fileActions) {
        this.activity = activity;
        this.store = store;
        this.fileActions = fileActions;
    }

    private SiteStore.Site currentSite() {
        return store.loadSite(AppState.currentSiteId(activity));
    }

    public View build() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = UiKit.card(activity, root, "数据库（网站存数据的地方）");
        siteText = UiKit.hint(activity, "");
        head.addView(siteText);
        UiKit.help(activity, head, "db-manage",
                "这里能看、能改当前站点里的 SQLite 数据库。数据库文件永远不会通过网址对外下载，"
                + "只能在 APP 里操作。改数据前会自动备份，改错了能恢复。");
        LinearLayout headRow = UiKit.row(activity);
        Button refreshBtn = UiKit.smallButton(activity, "刷新数据库列表");
        refreshBtn.setOnClickListener(v -> refresh());
        Button newDbBtn = UiKit.smallButton(activity, "新建数据库");
        newDbBtn.setOnClickListener(v -> promptNewDatabase());
        headRow.addView(refreshBtn);
        headRow.addView(newDbBtn);
        head.addView(headRow);
        dbListLayout = new LinearLayout(activity);
        dbListLayout.setOrientation(LinearLayout.VERTICAL);
        head.addView(dbListLayout);

        LinearLayout tableCard = UiKit.card(activity, root, "表和数据");
        currentDbText = UiKit.hint(activity, "先在上面选一个数据库。");
        tableCard.addView(currentDbText);
        tableLayout = new LinearLayout(activity);
        tableLayout.setOrientation(LinearLayout.VERTICAL);
        tableCard.addView(tableLayout);
        searchEdit = new EditText(activity);
        searchEdit.setHint("搜索当前表（输入关键词，点搜索）");
        tableCard.addView(searchEdit);
        LinearLayout searchRow = UiKit.row(activity);
        Button searchBtn = UiKit.smallButton(activity, "搜索");
        searchBtn.setOnClickListener(v -> { pageIndex = 0; loadRows(); });
        Button clearSearchBtn = UiKit.smallButton(activity, "清除搜索");
        clearSearchBtn.setOnClickListener(v -> {
            searchEdit.setText("");
            pageIndex = 0;
            loadRows();
        });
        Button addRowBtn = UiKit.smallButton(activity, "添加一行");
        addRowBtn.setOnClickListener(v -> promptRowEdit(null, null));
        searchRow.addView(searchBtn);
        searchRow.addView(clearSearchBtn);
        searchRow.addView(addRowBtn);
        tableCard.addView(searchRow);
        pageInfoText = UiKit.hint(activity, "");
        tableCard.addView(pageInfoText);
        rowsLayout = new LinearLayout(activity);
        rowsLayout.setOrientation(LinearLayout.VERTICAL);
        tableCard.addView(rowsLayout);
        LinearLayout pageRow = UiKit.row(activity);
        Button prevBtn = UiKit.smallButton(activity, "上一页");
        prevBtn.setOnClickListener(v -> {
            if (pageIndex > 0) { pageIndex--; loadRows(); }
        });
        Button nextBtn = UiKit.smallButton(activity, "下一页");
        nextBtn.setOnClickListener(v -> { pageIndex++; loadRows(); });
        pageRow.addView(prevBtn);
        pageRow.addView(nextBtn);
        tableCard.addView(pageRow);

        LinearLayout sqlCard = UiKit.card(activity, root, "直接改数据（执行 SQL）");
        UiKit.help(activity, sqlCard, "db-sql",
                "查询（SELECT）直接执行；增删改和建表/删表会先让你确认，并显示影响行数。"
                + "一次只写一条语句。");
        sqlEdit = new EditText(activity);
        sqlEdit.setHint("比如：SELECT * FROM users LIMIT 10");
        sqlEdit.setMinLines(3);
        sqlEdit.setTypeface(Typeface.MONOSPACE);
        sqlCard.addView(sqlEdit);
        LinearLayout sqlRow = UiKit.row(activity);
        Button runBtn = UiKit.smallButton(activity, "直接改数据（执行 SQL）");
        runBtn.setOnClickListener(v -> runSql());
        Button templateBtn = UiKit.smallButton(activity, "新建表模板");
        templateBtn.setOnClickListener(v ->
                sqlEdit.setText(DbCore.createTableTemplate("my_table")));
        sqlRow.addView(runBtn);
        sqlRow.addView(templateBtn);
        sqlCard.addView(sqlRow);
        sqlResultText = UiKit.label(activity, "", 13, false, UiKit.textPrimary(activity));
        sqlResultText.setTypeface(Typeface.MONOSPACE);
        sqlResultText.setPadding(0, UiKit.dp(activity, 8), 0, 0);
        // No nested ScrollView: it trapped vertical swipes inside the page
        // scroll. Result text flows with the page instead.
        sqlCard.addView(sqlResultText);

        LinearLayout manageCard = UiKit.card(activity, root, "备份 / 导入 / 导出");
        UiKit.help(activity, manageCard, "db-backup",
                "备份保存在站点数据目录里，自动保留最近 5 份。导入替换前会自动备份当前数据库。");
        LinearLayout manageRow = UiKit.row(activity);
        Button backupBtn = UiKit.smallButton(activity, "立即备份");
        backupBtn.setOnClickListener(v -> backupNow());
        Button backupsBtn = UiKit.smallButton(activity, "查看备份/恢复");
        backupsBtn.setOnClickListener(v -> showBackups());
        Button exportBtn = UiKit.smallButton(activity, "导出数据库文件");
        exportBtn.setOnClickListener(v -> {
            if (requireDb() && fileActions != null) fileActions.exportDatabase(currentDb);
        });
        manageRow.addView(backupBtn);
        manageRow.addView(backupsBtn);
        manageRow.addView(exportBtn);
        manageCard.addView(manageRow);
        LinearLayout manageRow2 = UiKit.row(activity);
        Button exportSqlBtn = UiKit.smallButton(activity, "导出 SQL");
        exportSqlBtn.setOnClickListener(v -> {
            if (requireDb() && fileActions != null) {
                fileActions.exportDatabaseSql(currentDb);
            }
        });
        manageRow2.addView(exportSqlBtn);
        Button importBtn = UiKit.smallButton(activity,
                "导入替换当前数据库（文件或 SQL）");
        importBtn.setOnClickListener(v -> {
            if (requireDb() && fileActions != null) fileActions.pickImportDatabase(this);
        });
        Button deleteBtn = UiKit.smallButton(activity, "删除当前数据库");
        deleteBtn.setOnClickListener(v -> confirmDeleteDatabase());
        manageRow2.addView(importBtn);
        manageRow2.addView(deleteBtn);
        manageCard.addView(manageRow2);

        buildEnvCard(root);
        // Lazy: first refresh happens when the tab is actually opened
        // (MainActivity.showTab). Querying databases + decrypting env
        // config during onCreate slowed first screen for nothing.
        return root;
    }

    private void buildEnvCard(LinearLayout root) {
        LinearLayout envCard = UiKit.card(activity, root, "连接信息（MySQL 等）");
        UiKit.help(activity, envCard, "db-env",
                "这里填外部 MySQL 服务器（云服务器或电脑）的连接配置，"
                + "PHP 会读取它连数据库。只想用手机自带的数据库，去「监控→运行环境」页"
                + "启动 MariaDB。密码加密保存、界面掩码显示，不会通过网址对外。");
        String[][] fields = {
                {"DB_HOST", "数据库服务器地址（比如 1.2.3.4 或 db.example.com）"},
                {"DB_PORT", "端口（MySQL 默认 3306）"},
                {"DB_NAME", "数据库名"},
                {"DB_USER", "用户名"},
                {"DB_PASS", "密码"},
        };
        for (String[] f : fields) {
            envCard.addView(UiKit.label(activity, f[0], 14, false, UiKit.textMuted(activity)));
            EditText e = new EditText(activity);
            e.setHint(f[1]);
            if (DbCore.isSensitiveKey(f[0])) {
                e.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                // Prefilled masked; empty on save deletes, so
                // hiding must keep the value (clearOnHide=false).
                UiKit.addSecretEye(activity, e, null, false);
            }
            envEdits.put(f[0], e);
            envCard.addView(e);
        }
        envSavedText = UiKit.hint(activity, "");
        envCard.addView(envSavedText);
        LinearLayout row = UiKit.row(activity);
        Button saveBtn = UiKit.smallButton(activity, "保存连接配置");
        saveBtn.setOnClickListener(v -> saveEnvFromFields());
        Button testBtn = UiKit.smallButton(activity, "测试能否连上");
        testBtn.setOnClickListener(v -> testConnection());
        Button allEnvBtn = UiKit.smallButton(activity, "编辑全部环境变量");
        allEnvBtn.setOnClickListener(v -> promptAllEnv());
        row.addView(saveBtn);
        row.addView(testBtn);
        row.addView(allEnvBtn);
        envCard.addView(row);
    }

    // ---- env config --------------------------------------------------------

    private LinkedHashMap<String, String> loadEnv() {
        SiteStore.Site site = currentSite();
        if (site == null) return new LinkedHashMap<>();
        String raw = SecureStore.get(activity, SecureStore.siteEnvKey(site.id));
        return DbCore.parseEnv(raw);
    }

    private void saveEnv(Map<String, String> env) {
        SiteStore.Site site = currentSite();
        if (site == null) return;
        if (!SecureStore.put(activity, SecureStore.siteEnvKey(site.id),
                DbCore.serializeEnv(env))) {
            UiKit.toast(activity, "加密保存失败，配置没有存上。"
                    + "可能是系统加密钥匙失效，请重新填写后再试。");
            return;
        }
        AppState.appendLog(activity, "已保存站点「" + site.name
                + "」的数据库/环境配置（加密存储，密码未记录）");
    }

    private void saveEnvFromFields() {
        LinkedHashMap<String, String> env = loadEnv();
        for (Map.Entry<String, EditText> e : envEdits.entrySet()) {
            String v = e.getValue().getText().toString().trim();
            if (v.isEmpty()) env.remove(e.getKey());
            else env.put(e.getKey(), v);
        }
        saveEnv(env);
        refreshEnvSummary();
        UiKit.toast(activity, "连接配置已加密保存");
    }

    private void refreshEnvSummary() {
        SiteStore.Site site = currentSite();
        if (site == null) {
            envSavedText.setText("还没有站点。");
            return;
        }
        LinkedHashMap<String, String> env = loadEnv();
        for (Map.Entry<String, EditText> e : envEdits.entrySet()) {
            String v = env.get(e.getKey());
            if (v != null && !v.equals(e.getValue().getText().toString())) {
                e.getValue().setText(v);
            }
        }
        if (env.isEmpty()) {
            envSavedText.setText("当前站点还没有保存连接配置。");
            return;
        }
        StringBuilder sb = new StringBuilder("已保存（密码已掩码）：");
        for (Map.Entry<String, String> e : env.entrySet()) {
            sb.append("\n· ").append(e.getKey()).append(" = ")
                    .append(DbCore.maskValue(e.getKey(), e.getValue()));
        }
        envSavedText.setText(sb.toString());
    }

    private void testConnection() {
        String host = envEdits.get("DB_HOST").getText().toString().trim();
        int port = 3306;
        try {
            String p = envEdits.get("DB_PORT").getText().toString().trim();
            if (!p.isEmpty()) port = Integer.parseInt(p);
        } catch (Exception e) {
            UiKit.toast(activity, "端口要填数字，比如 3306");
            return;
        }
        int finalPort = port;
        envSavedText.setText("正在测试连接 " + host + ":" + finalPort + " …");
        new Thread(() -> {
            String result = DbCore.tcpProbe(host, finalPort, 6000);
            activity.runOnUiThread(() -> envSavedText.setText(result));
        }).start();
    }

    private void promptAllEnv() {
        SiteStore.Site site = currentSite();
        if (site == null) {
            UiKit.toast(activity, "还没有站点");
            return;
        }
        EditText editor = new EditText(activity);
        UiKit.styleInput(activity, editor);
        editor.setMinLines(8);
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setText(DbCore.serializeEnv(loadEnv()));
        editor.setHint("每行一个，比如：\nDB_HOST=1.2.3.4\nDB_NAME=my_db\nAPP_ENV=production");
        new AlertDialog.Builder(activity)
                .setTitle("全部环境变量（加密保存）")
                .setMessage("每行 KEY=VALUE。这些配置存在手机私有加密存储里，"
                        + "不会通过网址对外。以后后端运行时会读取它们。")
                .setView(editor)
                .setPositiveButton("保存", (d, w) -> {
                    saveEnv(DbCore.parseEnv(editor.getText().toString()));
                    refreshEnvSummary();
                    UiKit.toast(activity, "环境变量已加密保存");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- database list / tables ---------------------------------------------

    public void refresh() {
        if (dbListLayout == null) return;
        SiteStore.Site site = currentSite();
        if (site == null) {
            siteText.setText("还没有站点。先去「站点」页上传源码 zip。");
            dbListLayout.removeAllViews();
            return;
        }
        siteText.setText("当前站点：「" + site.name + "」。下面是它里面的 SQLite 数据库。");
        refreshEnvSummary();
        dbListLayout.removeAllViews();
        dbListLayout.addView(UiKit.hint(activity, "正在查找数据库…"));
        new Thread(() -> {
            // Make sure the sample site always has its demo database.
            try {
                if ("示例站点".equals(site.name)) {
                    SiteStore.ensureSampleDatabase(site.dataDir);
                }
            } catch (Exception ignored) { }
            List<DbCore.DbFile> dbs = DbCore.discover(
                    store.siteDirOf(site), site.filesDir, site.dataDir);
            Map<String, Integer> tableCounts = new LinkedHashMap<>();
            for (DbCore.DbFile d : dbs) {
                try {
                    tableCounts.put(d.file.getAbsolutePath(),
                            DatabaseManager.listTables(d.file).size());
                } catch (Exception e) {
                    tableCounts.put(d.file.getAbsolutePath(), -1);
                }
            }
            final int gen = ++requestGen;
            activity.runOnUiThread(() -> {
                if (!activity.isDestroyed()) renderDbList(site, dbs, tableCounts);
            });
        }).start();
    }

    private void renderDbList(SiteStore.Site site, List<DbCore.DbFile> dbs,
                              Map<String, Integer> tableCounts) {
        dbListLayout.removeAllViews();
        if (dbs.isEmpty()) {
            dbListLayout.addView(UiKit.hint(activity,
                    "这个站点里还没有 SQLite 数据库。点「新建数据库」创建一个，"
                    + "或者上传带 .db/.sqlite 文件的源码 zip 后再刷新。"));
            currentDb = null;
            currentDbText.setText("先在上面选一个数据库。");
            tableLayout.removeAllViews();
            rowsLayout.removeAllViews();
            return;
        }
        for (DbCore.DbFile d : dbs) {
            boolean selected = currentDb != null
                    && currentDb.getAbsolutePath().equals(d.file.getAbsolutePath());
            int tc = tableCounts.getOrDefault(d.file.getAbsolutePath(), -1);
            Button b = UiKit.smallButton(activity,
                    (selected ? "当前 · " : "") + d.name + "（"
                            + HttpServerCore.humanSize(d.sizeBytes) + "，"
                            + (tc < 0 ? "表数量未知" : tc + " 张表") + "）\n"
                            + d.relativePath);
            b.setGravity(android.view.Gravity.CENTER_VERTICAL
                    | android.view.Gravity.START);
            b.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            b.setOnClickListener(v -> selectDatabase(d.file));
            dbListLayout.addView(b);
        }
        if (currentDb == null || !currentDb.isFile()) {
            selectDatabase(dbs.get(0).file);
        } else {
            loadTables();
        }
    }

    private void selectDatabase(File db) {
        currentDb = db;
        currentTable = null;
        pageIndex = 0;
        refreshDbListOnly();
        loadTables();
    }

    private void refreshDbListOnly() {
        // Re-run discovery rendering without losing selection.
        SiteStore.Site site = currentSite();
        if (site == null) return;
        new Thread(() -> {
            List<DbCore.DbFile> dbs = DbCore.discover(
                    store.siteDirOf(site), site.filesDir, site.dataDir);
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (DbCore.DbFile d : dbs) {
                try {
                    counts.put(d.file.getAbsolutePath(),
                            DatabaseManager.listTables(d.file).size());
                } catch (Exception e) {
                    counts.put(d.file.getAbsolutePath(), -1);
                }
            }
            activity.runOnUiThread(() -> {
                File keep = currentDb;
                renderDbList(site, dbs, counts);
                currentDb = keep;
            });
        }).start();
    }

    private void loadTables() {
        if (currentDb == null) return;
        final File db = currentDb;
        final int gen = ++requestGen;
        currentDbText.setText("正在读取 " + db.getName() + " 的表…");
        new Thread(() -> {
            try {
                List<DatabaseManager.TableInfo> tables =
                        DatabaseManager.listTables(db);
                activity.runOnUiThread(() -> {
                    if (gen == requestGen && db.equals(currentDb)
                            && !activity.isDestroyed()) renderTables(tables);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (gen == requestGen) currentDbText.setText(
                            "读取数据库失败：" + e.getMessage()
                            + "。文件可能损坏，可以从备份恢复。");
                });
            }
        }).start();
    }

    private void renderTables(List<DatabaseManager.TableInfo> tables) {
        tableLayout.removeAllViews();
        currentDbText.setText("当前数据库：" + currentDb.getName()
                + "（" + HttpServerCore.humanSize(currentDb.length()) + "，"
                + tables.size() + " 张表）。点表名看数据，点「结构」看字段。");
        if (tables.isEmpty()) {
            tableLayout.addView(UiKit.hint(activity,
                    "这个数据库里还没有表。用下面的 SQL 模板新建一张表试试。"));
            rowsLayout.removeAllViews();
            pageInfoText.setText("");
            return;
        }
        // v2.9.2: grow with content — first tables only until
        // expanded (empty already returns one hint line above).
        // A selected table past the cap forces expansion so the
        // current table is never hidden.
        int selIdx = -1;
        for (int i = 0; i < tables.size(); i++) {
            if (tables.get(i).name.equals(currentTable)) selIdx = i;
        }
        boolean expanded = tablesExpanded || selIdx >=
                com.phoneserver.app.core.ListDisplayCore
                        .TABLES_COLLAPSED;
        java.util.List<DatabaseManager.TableInfo> shownTables =
                com.phoneserver.app.core.ListDisplayCore.headVisible(
                        tables, expanded,
                        com.phoneserver.app.core.ListDisplayCore
                                .TABLES_COLLAPSED,
                        Integer.MAX_VALUE);
        for (DatabaseManager.TableInfo t : shownTables) {
            LinearLayout row = UiKit.row(activity);
            boolean selected = t.name.equals(currentTable);
            Button nameBtn = UiKit.smallButton(activity,
                    (selected ? "当前 · " : "") + t.name + "（" + t.rowCount + " 行）");
            nameBtn.setOnClickListener(v -> {
                currentTable = t.name;
                currentColumns = t.columns;
                pageIndex = 0;
                renderTables(tables);
                loadRows();
            });
            Button schemaBtn = UiKit.smallButton(activity, "结构");
            schemaBtn.setOnClickListener(v -> showSchema(t));
            row.addView(nameBtn);
            row.addView(schemaBtn);
            tableLayout.addView(row);
        }
        if (com.phoneserver.app.core.ListDisplayCore.needsToggle(
                tables.size(),
                com.phoneserver.app.core.ListDisplayCore
                        .TABLES_COLLAPSED)) {
            Button toggle = UiKit.smallButton(activity,
                    com.phoneserver.app.core.ListDisplayCore
                            .toggleLabel(tables.size(), expanded,
                                    com.phoneserver.app.core
                                            .ListDisplayCore
                                            .TABLES_COLLAPSED)
                            .replace("条", "张表"));
            toggle.setOnClickListener(v -> {
                tablesExpanded = !expanded;
                renderTables(tables);
            });
            tableLayout.addView(toggle);
        }
        if (currentTable == null) {
            currentTable = tables.get(0).name;
            currentColumns = tables.get(0).columns;
            loadRows();
        }
    }

    private void showSchema(DatabaseManager.TableInfo t) {
        StringBuilder sb = new StringBuilder();
        for (DatabaseManager.ColumnInfo c : t.columns) {
            sb.append("· ").append(c.name).append("  ")
                    .append(c.type == null || c.type.isEmpty() ? "(无类型)" : c.type);
            if (c.primaryKey) sb.append("  主键");
            if (c.notNull) sb.append("  不能为空");
            sb.append("\n");
        }
        new AlertDialog.Builder(activity)
                .setTitle("表 " + t.name + " 的结构（" + t.rowCount + " 行）")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null)
                .show();
    }

    private void loadRows() {
        if (currentDb == null || currentTable == null) return;
        final File db = currentDb;
        final String table = currentTable;
        final int gen = ++requestGen;
        String search = searchEdit.getText().toString();
        int requestedPage = pageIndex;
        new Thread(() -> {
            try {
                int p = requestedPage;
                DatabaseManager.Page page = DatabaseManager.browse(
                        db, table, search, PAGE_SIZE, p);
                if (page.rows.isEmpty() && p > 0) {
                    p--;
                    page = DatabaseManager.browse(db, table, search, PAGE_SIZE, p);
                }
                final int finalP = p;
                DatabaseManager.Page finalPage = page;
                activity.runOnUiThread(() -> {
                    if (gen == requestGen && db.equals(currentDb)
                            && table.equals(currentTable)
                            && !activity.isDestroyed()) {
                        pageIndex = finalP;
                        renderRows(finalPage);
                    }
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (gen == requestGen) pageInfoText.setText(
                            "读取数据失败：" + e.getMessage());
                });
            }
        }).start();
    }

    private void renderRows(DatabaseManager.Page page) {
        currentPage = page;
        rowsLayout.removeAllViews();
        long totalPages = Math.max(1,
                (page.totalRows + PAGE_SIZE - 1) / PAGE_SIZE);
        pageInfoText.setText("表 " + currentTable + "：共 " + page.totalRows
                + " 行，第 " + (pageIndex + 1) + "/" + totalPages
                + " 页。点一行可以编辑或删除。");
        if (page.rows.isEmpty()) {
            rowsLayout.addView(UiKit.hint(activity, "（没有数据。点「添加一行」试试。）"));
            return;
        }
        // Header
        StringBuilder head = new StringBuilder();
        for (int i = 1; i < page.columns.size(); i++) {
            if (i > 1) head.append(" | ");
            head.append(page.columns.get(i));
        }
        TextView headTv = UiKit.label(activity, head.toString(), 13, true,
                UiKit.accent(activity));
        headTv.setTypeface(Typeface.MONOSPACE);
        rowsLayout.addView(headTv);
        for (List<String> row : page.rows) {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < row.size(); i++) {
                if (i > 1) sb.append(" | ");
                String v = row.get(i);
                sb.append(v.length() > 40 ? v.substring(0, 40) + "…" : v);
            }
            Button b = UiKit.smallButton(activity, sb.toString());
            b.setGravity(android.view.Gravity.CENTER_VERTICAL
                    | android.view.Gravity.START);
            b.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            b.setOnClickListener(v -> promptRowEdit(row, page.columns));
            rowsLayout.addView(b);
        }
    }

    /** row == null means add a new row. */
    private void promptRowEdit(List<String> row, List<String> columns) {
        if (!requireDb() || currentTable == null) {
            UiKit.toast(activity, "先选一个数据库和一张表");
            return;
        }
        boolean isNew = row == null;
        final File editDb = currentDb;
        final String editTable = currentTable;
        final List<DatabaseManager.ColumnInfo> editColumns = currentColumns;
        if (!isNew) {
            // Fetch raw values first: display text is truncated / BLOB /
            // NULL-mangled and must never be written back.
            long rowid0;
            try { rowid0 = Long.parseLong(row.get(0)); }
            catch (Exception e) { UiKit.toast(activity, "这一行没有 rowid，不能编辑"); return; }
            new Thread(() -> {
                try {
                    java.util.Map<String, String> raw =
                            DatabaseManager.rowRawValues(editDb, editTable, rowid0);
                    activity.runOnUiThread(() -> {
                        if (!activity.isDestroyed()) {
                            showRowEditDialog(row, editDb, editTable, editColumns, raw);
                        }
                    });
                } catch (Exception e) {
                    activity.runOnUiThread(() -> UiKit.toast(activity,
                            "读取这一行失败：" + e.getMessage()));
                }
            }).start();
            return;
        }
        showRowEditDialog(null, editDb, editTable, editColumns, null);
    }

    private void showRowEditDialog(List<String> row, File editDb, String editTable,
                                   List<DatabaseManager.ColumnInfo> editColumns,
                                   java.util.Map<String, String> rawValues) {
        boolean isNew = row == null;
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 8),
                UiKit.dp(activity, 20), 0);
        Map<String, EditText> edits = new LinkedHashMap<>();
        for (DatabaseManager.ColumnInfo col : editColumns) {
            form.addView(UiKit.label(activity,
                    col.name + (col.type == null ? "" : "（" + col.type + "）"),
                    14, false, UiKit.textMuted(activity)));
            EditText e = new EditText(activity);
            UiKit.styleInput(activity, e);
            if (!isNew && rawValues != null) {
                String raw = rawValues.get(col.name);
                if (raw != null && raw.startsWith("\u0000BLOB:")) {
                    e.setText("[二进制 " + raw.substring(6) + " 字节，不能在这里编辑]");
                    e.setEnabled(false);
                } else if (raw != null) {
                    e.setText(raw);
                } else {
                    e.setHint("（空 NULL，留空保持不变）");
                }
            }
            if (isNew && col.primaryKey) e.setHint("留空自动编号");
            edits.put(col.name, e);
            form.addView(e);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(form);
        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                .setTitle(isNew ? "添加一行到 " + editTable
                        : "编辑 " + editTable + " 的一行")
                .setView(scroll)
                .setPositiveButton("保存", (d, w) -> {
                    ContentValues values = new ContentValues();
                    for (Map.Entry<String, EditText> e : edits.entrySet()) {
                        if (!e.getValue().isEnabled()) continue; // BLOB: untouched
                        String v = e.getValue().getText().toString();
                        if (isNew && v.trim().isEmpty()) continue;
                        if (!isNew && rawValues != null
                                && rawValues.get(e.getKey()) == null
                                && v.isEmpty()) continue; // keep NULL
                        values.put(e.getKey(), v);
                    }
                    new Thread(() -> {
                        try {
                            backupBeforeWrite();
                            if (isNew) {
                                DatabaseManager.insertRow(editDb, editTable, values);
                            } else {
                                long rowid = Long.parseLong(row.get(0));
                                int n = DatabaseManager.updateRow(
                                        editDb, editTable, rowid, values);
                                if (n == 0) throw new Exception(
                                        "这一行已经不存在了，没有保存任何修改");
                            }
                            activity.runOnUiThread(() -> {
                                UiKit.toast(activity, "已保存");
                                loadTables();
                                loadRows();
                            });
                        } catch (Exception ex) {
                            activity.runOnUiThread(() -> UiKit.toast(activity,
                                    "保存失败：" + ex.getMessage()));
                        }
                    }).start();
                })
                .setNegativeButton("取消", null);
        if (!isNew) {
            b.setNeutralButton("删除这一行", (d, w) -> confirmDeleteRow(row));
        }
        b.show();
    }

    private void confirmDeleteRow(List<String> row) {
        final File delDb = currentDb;
        final String delTable = currentTable;
        new AlertDialog.Builder(activity)
                .setTitle("删除这一行？")
                .setMessage("删掉后不能直接恢复（会自动先备份整个数据库）。")
                .setPositiveButton("删除", (d, w) -> new Thread(() -> {
                    try {
                        backupBeforeWrite();
                        long rowid = Long.parseLong(row.get(0));
                        int n = DatabaseManager.deleteRow(delDb, delTable, rowid);
                        activity.runOnUiThread(() -> {
                            UiKit.toast(activity, "已删除 " + n + " 行");
                            loadTables();
                            loadRows();
                        });
                    } catch (Exception ex) {
                        activity.runOnUiThread(() -> UiKit.toast(activity,
                                "删除失败：" + ex.getMessage()));
                    }
                }).start())
                .setNegativeButton("取消", null)
                .show();
    }

    /** Backup before a write; throws so the write is aborted when the
        safety backup could not be made. */
    private void backupBeforeWrite() throws Exception {
        SiteStore.Site site = currentSite();
        if (site != null && currentDb != null && currentDb.isFile()) {
            DatabaseManager.checkpoint(currentDb);
            DbCore.backupDatabase(currentDb,
                    new File(site.dataDir, "db-backups"), 5);
        }
    }

    // ---- SQL -----------------------------------------------------------------

    private void runSql() {
        if (!requireDb()) return;
        String sql = sqlEdit.getText().toString().trim();
        if (sql.isEmpty()) {
            UiKit.toast(activity, "先写一句 SQL");
            return;
        }
        DbCore.SqlKind kind = DbCore.classifySql(sql);
        if (kind == DbCore.SqlKind.READ) {
            executeSql(sql);
            return;
        }
        String warn = kind == DbCore.SqlKind.DANGEROUS
                ? "这句 SQL 可能删表或一次执行多条语句，很危险。执行前会自动备份整个数据库。"
                : "这句 SQL 会修改数据。执行前会自动备份整个数据库。";
        new AlertDialog.Builder(activity)
                .setTitle("确认执行？")
                .setMessage(warn + "\n\n" + sql)
                .setPositiveButton("确认执行", (d, w) -> executeSql(sql))
                .setNegativeButton("取消", null)
                .show();
    }

    private void executeSql(String sql) {
        sqlResultText.setText("正在执行…");
        new Thread(() -> {
            try {
                if (DbCore.classifySql(sql) != DbCore.SqlKind.READ) backupBeforeWrite();
                DatabaseManager.SqlResult r = DatabaseManager.execute(currentDb, sql);
                StringBuilder sb = new StringBuilder(r.message).append("\n");
                if (r.isQuery && !r.columns.isEmpty()) {
                    sb.append(String.join(" | ", r.columns)).append("\n");
                    for (List<String> row : r.rows) {
                        sb.append(String.join(" | ", row)).append("\n");
                    }
                }
                String text = sb.toString();
                activity.runOnUiThread(() -> {
                    sqlResultText.setText(text);
                    loadTables();
                    loadRows();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> sqlResultText.setText(
                        "执行失败：" + e.getMessage()
                        + "\n检查表名、字段名和 SQL 写法。数据没有被改动（写操作前已自动备份）。"));
            }
        }).start();
    }

    // ---- manage --------------------------------------------------------------

    private boolean requireDb() {
        if (currentDb == null || !currentDb.isFile()) {
            UiKit.toast(activity, "先选一个数据库");
            return false;
        }
        return true;
    }

    private void promptNewDatabase() {
        SiteStore.Site site = currentSite();
        if (site == null) {
            UiKit.toast(activity, "还没有站点");
            return;
        }
        EditText nameEdit = new EditText(activity);
        UiKit.styleInput(activity, nameEdit);
        nameEdit.setHint("比如 app.db");
        nameEdit.setText("app.db");
        new AlertDialog.Builder(activity)
                .setTitle("新建数据库")
                .setMessage("会在站点数据目录里创建一个 SQLite 数据库，"
                        + "并带一张示例 notes 表。网站以后接入后端时可以直接用它。")
                .setView(nameEdit)
                .setPositiveButton("创建", (d, w) -> {
                    String name = nameEdit.getText().toString().trim();
                    if (!DbCore.isDatabaseFileName(name) || name.contains("/")
                            || name.contains("\\") || name.contains("..")) {
                        UiKit.toast(activity, "文件名要以 .db / .sqlite / .sqlite3 结尾，且不能带路径。");
                        return;
                    }
                    File target = new File(site.dataDir, name);
                    if (target.exists()) {
                        UiKit.toast(activity, "已经有同名数据库了，换个名字。");
                        return;
                    }
                    new Thread(() -> {
                        try {
                            DatabaseManager.createDatabase(target);
                            activity.runOnUiThread(() -> {
                                UiKit.toast(activity, "数据库已创建：" + name);
                                currentDb = target;
                                refresh();
                            });
                        } catch (Exception e) {
                            activity.runOnUiThread(() -> UiKit.toast(activity,
                                    "创建失败：" + e.getMessage()));
                        }
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void backupNow() {
        if (!requireDb()) return;
        SiteStore.Site site = currentSite();
        new Thread(() -> {
            try {
                DatabaseManager.checkpoint(currentDb);
                File backup = DbCore.backupDatabase(currentDb,
                        new File(site.dataDir, "db-backups"), 5);
                activity.runOnUiThread(() -> UiKit.toast(activity,
                        "已备份：" + backup.getName() + "（自动保留最近 5 份）"));
            } catch (Exception e) {
                activity.runOnUiThread(() -> UiKit.toast(activity,
                        "备份失败：" + e.getMessage()));
            }
        }).start();
    }

    private void showBackups() {
        if (!requireDb()) return;
        SiteStore.Site site = currentSite();
        if (site == null) {
            UiKit.toast(activity,
                    "当前网站找不到了，先回「我的网站」选一个网站。");
            return;
        }
        File backupDir = new File(site.dataDir, "db-backups");
        List<File> backups = DbCore.listBackups(backupDir, DbCore.backupBaseName(currentDb));
        if (backups.isEmpty()) {
            UiKit.toast(activity, "还没有备份。点「立即备份」先备一份。");
            return;
        }
        String[] labels = new String[backups.size()];
        for (int i = 0; i < backups.size(); i++) {
            labels[i] = backups.get(i).getName() + "（"
                    + HttpServerCore.humanSize(backups.get(i).length()) + "）";
        }
        new AlertDialog.Builder(activity)
                .setTitle("选择要恢复的备份")
                .setItems(labels, (d, which) -> {
                    File chosen = backups.get(which);
                    new AlertDialog.Builder(activity)
                            .setTitle("恢复这个备份？")
                            .setMessage(chosen.getName()
                                    + "\n当前数据库会先自动备份，再被这个备份替换。")
                            .setPositiveButton("恢复", (d2, w2) -> importFromFile(chosen))
                            .setNegativeButton("取消", null)
                            .show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Called by MainActivity after the user picks a database file. */
    public void importFromFile(File imported) {
        if (!requireDb()) return;
        SiteStore.Site site = currentSite();
        new Thread(() -> {
            try {
                DatabaseManager.checkpoint(currentDb);
                File backup = DbCore.importDatabase(imported, currentDb,
                        new File(site.dataDir, "db-backups"));
                activity.runOnUiThread(() -> {
                    UiKit.toast(activity, "导入完成"
                            + (backup != null ? "，原数据库已备份为 " + backup.getName() : ""));
                    currentTable = null;
                    pageIndex = 0;
                    refresh();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> UiKit.toast(activity,
                        "导入失败：" + e.getMessage()));
            }
        }).start();
    }

    /** Called by MainActivity after the user picks a .sql file.
        Current database is auto-backed-up first; a bad script rolls
        back inside DatabaseManager.importSql. */
    public void importSqlFromFile(File imported) {
        if (!requireDb()) return;
        if (imported == null || !imported.isFile()) {
            UiKit.toast(activity, "没读到这个 SQL 文件，重新选一次。");
            return;
        }
        SiteStore.Site site = currentSite();
        if (site == null) {
            UiKit.toast(activity,
                    "当前网站找不到了，先回「我的网站」选一个网站。");
            return;
        }
        new Thread(() -> {
            try {
                // 64MB cap: whole-file String + split copies on a
                // phone already running PHP/MariaDB OOM-crashes
                // (Error escapes catch (Exception)).
                String sql = BackupManager.readTextFile(imported,
                        64L * 1024 * 1024);
                DatabaseManager.checkpoint(currentDb);
                File backup = DbCore.backupDatabase(currentDb,
                        new File(site.dataDir, "db-backups"), 5);
                int ran = DatabaseManager.importSql(currentDb, sql);
                imported.delete();
                activity.runOnUiThread(() -> {
                    UiKit.toast(activity, "SQL 导入完成（" + ran
                            + " 条语句），原数据库已备份为 "
                            + backup.getName());
                    currentTable = null;
                    pageIndex = 0;
                    refresh();
                });
            } catch (Throwable e) {
                try { imported.delete(); } catch (Throwable ignored) { }
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()
                            && !activity.isFinishing()) {
                        UiKit.toast(activity, e instanceof Exception
                                ? "SQL 导入失败，已回滚："
                                        + ((Exception) e).getMessage()
                                : "SQL 导入失败：文件可能太大了。"
                                        + "原数据库没动。");
                    }
                });
            }
        }).start();
    }

    private void confirmDeleteDatabase() {
        if (!requireDb()) return;
        new AlertDialog.Builder(activity)
                .setTitle("删除数据库 " + currentDb.getName() + "？")
                .setMessage("删除前会自动备份一份到备份目录，删错了还能从备份恢复。")
                .setPositiveButton("删除", (d, w) -> {
                    SiteStore.Site site = currentSite();
                    new Thread(() -> {
                        try {
                            DatabaseManager.checkpoint(currentDb);
                            DbCore.backupDatabase(currentDb,
                                    new File(site.dataDir, "db-backups"), 5);
                            boolean ok = currentDb.delete();
                            new File(currentDb.getPath() + "-wal").delete();
                            new File(currentDb.getPath() + "-shm").delete();
                            activity.runOnUiThread(() -> {
                                UiKit.toast(activity, ok ? "已删除（备份保留）"
                                        : "删除失败，文件可能正被占用");
                                currentDb = null;
                                currentTable = null;
                                refresh();
                            });
                        } catch (Exception e) {
                            activity.runOnUiThread(() -> UiKit.toast(activity,
                                    "删除失败：" + e.getMessage()));
                        }
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
