package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.phoneserver.app.core.AiButler2Core;
import com.phoneserver.app.core.AiDiagCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** V5.0 AI Butler 2.0 workspace cards + first-run wizard.
 *  Execution only through AiButler2Core registered tools, with
 *  risk decisions and a persisted audit log. No arbitrary shell,
 *  uploaded scripts are never executed, secrets stay in Keystore. */
public final class AiButler2Ui {
    private final Activity activity;
    private final Runnable onAutoShop;
    private TextView statusBox, reportBox, auditBox;
    private AiButler2Core.Analysis lastAnalysis;
    private boolean busy;

    static final String PREF_SETUP_DONE = "ai_butler2_setup_done";
    static final String PREF_AUDIT = "ai_butler2_audit";
    static final String PREF_AUTOFIX = "ai_butler2_autofix";
    static final String PREF_PATROL_H = "ai_butler2_patrol_hours";
    static final String PREF_BACKUP_H = "ai_butler2_backup_hours";
    static final String PREF_BUDGET = "ai_butler2_ai_budget";
    static final String PREF_USED = "ai_butler2_ai_used";
    static final String PREF_LAST_PATROL = "ai_butler2_last_patrol";

    public AiButler2Ui(Activity a, Runnable onAutoShop) {
        activity = a; this.onAutoShop = onAutoShop;
    }
    private int dp(int v) { return UiKit.dp(activity, v); }

    public void build(LinearLayout root) {
        LinearLayout card = UiKit.card(activity, root, "AI Butler 2.0 全自动建站与运维");
        TextView intro = label(AiButler2Core.STATUS_ANALYSIS, 13, true);
        card.addView(intro);
        statusBox = label("", 13.5f, false);
        statusBox.setPadding(0, dp(8), 0, 0);
        card.addView(statusBox);
        LinearLayout row1 = UiKit.row(activity);
        row1.addView(btn("刷新状态", v -> refreshStatus()));
        row1.addView(btn("AI 配置向导", v -> showWizard(activity, null)));
        row1.addView(btn("分析当前源码", v -> analyzeCurrent()));
        card.addView(row1);
        LinearLayout row2 = UiKit.row(activity);
        row2.addView(btn("查看部署计划", v -> showPlan()));
        row2.addView(btn("授权并执行计划", v -> confirmExecute()));
        row2.addView(btn("立即巡检", v -> runTool("ops.patrol")));
        card.addView(row2);
        reportBox = label("先点「分析当前源码」，管家会识别框架、PHP、数据库、SQL、"
                + "回调与风险，再生成部署计划。上传新源码用上面的一键全自动开店。", 13, true);
        reportBox.setPadding(0, dp(8), 0, 0);
        card.addView(reportBox);

        LinearLayout tools = UiKit.card(activity, root, "工具注册中心（风险分级）");
        StringBuilder tb = new StringBuilder();
        for (AiButler2Core.Tool t : AiButler2Core.tools()) {
            tb.append("· [").append(t.category).append("] ").append(t.label)
              .append("（").append(AiButler2Core.riskLabel(t.risk))
              .append(t.executable ? "" : "，不自动执行").append("）")
              .append(t.detail).append("\n");
        }
        tools.addView(label(tb.toString().trim(), 12.5f, true));
        LinearLayout trow = UiKit.row(activity);
        trow.addView(btn("测试网站首页", v -> runTool("site.test")));
        trow.addView(btn("域名诊断", v -> runTool("net.inspect")));
        trow.addView(btn("收款诊断", v -> runTool("pay.inspect")));
        tools.addView(trow);

        LinearLayout ops = UiKit.card(activity, root, "长期运维设置");
        ops.addView(label("巡检优先本地规则，异常才建议问 AI，不会高频调用 AI。"
                + "自动修复：0=只读，1=中风险确认计划，2=中风险自动（仍记录审计）。", 12.5f, true));
        EditText patrol = input("巡检间隔小时（0=关）",
                String.valueOf(AppState.safeInt(activity, PREF_PATROL_H, 24)));
        EditText backup = input("备份间隔小时（0=关）",
                String.valueOf(AppState.safeInt(activity, PREF_BACKUP_H, 24)));
        EditText autofix = input("自动修复权限 0/1/2",
                String.valueOf(AppState.safeInt(activity, PREF_AUTOFIX, 1)));
        EditText budget = input("AI 调用预算次数（0=不限）",
                String.valueOf(AppState.safeInt(activity, PREF_BUDGET, 0)));
        ops.addView(field("巡检间隔（小时）")); ops.addView(patrol);
        ops.addView(field("备份间隔（小时）")); ops.addView(backup);
        ops.addView(field("自动修复权限")); ops.addView(autofix);
        ops.addView(field("AI 预算（次数）")); ops.addView(budget);
        TextView used = label("AI 已调用 " + AppState.safeInt(activity, PREF_USED, 0)
                + " 次（只计数，不记录内容和密钥）", 12.5f, true);
        ops.addView(used);
        Button save = btn("保存运维设置", v -> {
            AppState.prefs(activity).edit()
                .putInt(PREF_PATROL_H, AiButler2Core.clampPatrolHours(num(patrol, 24)))
                .putInt(PREF_BACKUP_H, AiButler2Core.clampPatrolHours(num(backup, 24)))
                .putInt(PREF_AUTOFIX, Math.max(0, Math.min(2, num(autofix, 1))))
                .putInt(PREF_BUDGET, AiButler2Core.clampBudget(num(budget, 0)))
                .apply();
            UiKit.toast(activity, "运维设置已保存。");
        });
        ops.addView(save);

        LinearLayout audit = UiKit.card(activity, root, "最近执行记录（审计）");
        auditBox = label("", 12.5f, true);
        audit.addView(auditBox);
        refreshStatus();
        refreshAudit();
        maybePatrol(activity);
    }

    private TextView label(String s, float size, boolean muted) {
        TextView tv = UiKit.label(activity, s, size, false,
                muted ? UiKit.textMuted(activity) : UiKit.textPrimary(activity));
        tv.setSingleLine(false);
        tv.setTextIsSelectable(true);
        return tv;
    }
    private TextView field(String s) {
        TextView tv = label(s, 13, true);
        tv.setPadding(0, dp(10), 0, dp(4));
        return tv;
    }
    private Button btn(String s, android.view.View.OnClickListener l) {
        Button b = UiKit.smallButton(activity, s);
        b.setSingleLine(false);
        b.setOnClickListener(l);
        return b;
    }
    private EditText input(String hint, String value) {
        EditText et = new EditText(activity);
        et.setHint(hint); et.setText(value); et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        UiKit.styleInput(activity, et);
        return et;
    }
    private static int num(EditText et, int def) {
        try { return Integer.parseInt(et.getText().toString().trim()); }
        catch (Exception e) { return def; }
    }

    private SiteStore store() {
        return new SiteStore(activity.getFilesDir(),
                AppState.phpRuntimeAvailable(activity),
                AppState.javaRuntimeAvailable(activity));
    }
    private void refreshStatus() {
        new Thread(() -> {
            AiDiagCore.Snapshot s = AiButlerUi.collect(activity);
            int sites = 0;
            try { sites = store().listSites().size(); } catch (Throwable ignored) { }
            boolean hasQr = PayWatch.hasQr(activity, "wechat")
                    || PayWatch.hasQr(activity, "alipay");
            String text = "服务器：" + (s.serverRunning ? "运行中" : "已停止")
                + " · 网站：" + sites + " 个"
                + "\n数据库：" + s.dbKind + (s.mariaRunning ? "（MariaDB 运行中）" : "")
                + " · PHP：" + (s.phpVersion.isEmpty() ? "8.3 默认" : s.phpVersion)
                + "\n公网：" + s.tunnelState
                + (s.fixedDomainConfigured ? " · 固定域名已配" : " · 未配固定域名")
                + "\n收款：" + (hasQr ? "已上传收款码" : "未上传收款码")
                + " · 监听" + (s.payListenerConnected ? "正常" : "未连")
                + " · 待人工 " + s.payManual + " 笔";
            post(() -> statusBox.setText(text));
        }, "ai2-status").start();
    }
    private void post(Runnable r) {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (!activity.isDestroyed() && !activity.isFinishing()) r.run();
        });
    }

    private void analyzeCurrent() {
        if (busy) { UiKit.toast(activity, "管家正在忙，稍等。"); return; }
        busy = true;
        reportBox.setText("正在分析当前网站源码（只读，不执行任何脚本）…");
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            AiButler2Core.Result r = new AiButler2Core.Result();
            r.toolId = "file.inspect"; r.risk = AiButler2Core.Risk.LOW;
            try {
                SiteStore.Site site = store().loadSite(AppState.currentSiteId(activity));
                if (site == null) throw new Exception("还没有网站，先上传源码 zip");
                List<String> paths = new ArrayList<>();
                Map<String, String> texts = new HashMap<>();
                walk(site.filesDir, site.filesDir, paths, texts, new int[]{0});
                lastAnalysis = AiButler2Core.analyze(paths, texts);
                r.success = true;
                r.result = lastAnalysis.framework + "，文件 " + lastAnalysis.fileCount;
                String report = "源码分析报告\n" + lastAnalysis.report()
                    + "\n\n" + AiButler2Core.domainDiagnosis(
                        FreeDomainSync.configured(activity),
                        "ON".equals(ServerService.tunnelState().name()), true)
                    + "\n" + AiButler2Core.paymentDiagnosis(
                        PayWatch.hasQr(activity, "wechat") || PayWatch.hasQr(activity, "alipay"),
                        PayWatch.listenerConnected(),
                        PayWatch.notificationAccessGranted(activity));
                post(() -> reportBox.setText(report));
            } catch (Exception e) {
                r.error = e.getMessage();
                post(() -> reportBox.setText("分析没完成：" + e.getMessage()
                        + "。先上传源码，或点一键全自动开店。"));
            }
            r.executionMs = System.currentTimeMillis() - t0;
            audit(activity, r);
            busy = false;
            post(this::refreshAudit);
        }, "ai2-analyze").start();
    }
    private void walk(File root, File dir, List<String> paths,
                      Map<String, String> texts, int[] count) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (count[0]++ > 20000) return;
            String rel = root.toURI().relativize(f.toURI()).getPath();
            if (f.isDirectory()) { paths.add(rel); walk(root, f, paths, texts, count); }
            else {
                paths.add(rel);
                String low = rel.toLowerCase(Locale.ROOT);
                if ((low.endsWith("composer.json") || low.endsWith("package.json")
                        || low.endsWith(".env.example") || low.endsWith(".sql"))
                        && f.length() < 200_000 && texts.size() < 30) {
                    try {
                        texts.put(rel, new String(Files.readAllBytes(f.toPath()),
                                StandardCharsets.UTF_8));
                    } catch (Exception ignored) { }
                }
            }
        }
    }

    private List<String> plan() {
        return AiButler2Core.deploymentPlan(lastAnalysis,
                FreeDomainSync.configured(activity),
                PayWatch.hasQr(activity, "wechat") || PayWatch.hasQr(activity, "alipay"));
    }
    private void showPlan() {
        StringBuilder s = new StringBuilder();
        for (String line : plan()) s.append(line).append("\n");
        s.append("\n低风险自动执行；中风险需你确认本计划；")
         .append("删除网站/数据库、改支付凭证等高风险管家不自动做。");
        new AlertDialog.Builder(activity).setTitle("AI 部署计划")
            .setMessage(s.toString().trim())
            .setPositiveButton("知道了", null).show();
    }
    private void confirmExecute() {
        int autofix = AppState.safeInt(activity, PREF_AUTOFIX, 1);
        if (autofix == 0) {
            UiKit.toast(activity, "自动修复权限是 0（只读），先在运维设置改成 1。");
            return;
        }
        StringBuilder s = new StringBuilder();
        for (String line : plan()) s.append(line).append("\n");
        new AlertDialog.Builder(activity).setTitle("授权执行部署计划？")
            .setMessage(s.toString().trim()
                + "\n\n会先备份，再做数据库与一键开店链路；每步记录审计，失败写明原因。")
            .setNegativeButton("取消", null)
            .setPositiveButton("授权执行", (d, w) -> executePlan())
            .show();
    }
    private void executePlan() {
        if (busy) { UiKit.toast(activity, "管家正在执行，稍等。"); return; }
        busy = true;
        reportBox.setText("正在执行：备份 → 数据库 → 启动/公网/收款（一键开店链路）…");
        new Thread(() -> {
            StringBuilder log = new StringBuilder();
            try {
                SiteStore store = store();
                SiteStore.Site site = store.loadSite(AppState.currentSiteId(activity));
                if (site != null) {
                    long t0 = System.currentTimeMillis();
                    AiButler2Core.Result r = new AiButler2Core.Result();
                    r.toolId = "file.backup"; r.risk = AiButler2Core.Risk.MEDIUM;
                    try {
                        File snap = BackupManager.createSnapshot(activity, store, site,
                                "AI Butler 2.0 部署前");
                        r.success = snap != null;
                        r.result = "快照备份完成";
                        r.affectedFiles.add(site.name);
                    } catch (Exception e) { r.error = String.valueOf(e.getMessage()); }
                    r.executionMs = System.currentTimeMillis() - t0;
                    audit(activity, r);
                    log.append(r.summary()).append("\n");
                    if (lastAnalysis != null && lastAnalysis.dbKind.contains("MariaDB")
                            && !lastAnalysis.sqlFiles.isEmpty()) {
                        log.append(setupMaria(site, lastAnalysis)).append("\n");
                    }
                }
            } catch (Exception e) {
                log.append("备份/数据库阶段失败：").append(e.getMessage()).append("\n");
            }
            busy = false;
            post(() -> {
                reportBox.setText(log.toString().trim()
                    + "\n接着进入一键全自动开店：选 PHP、启动、公网、域名、收款、通知。");
                refreshAudit();
                if (onAutoShop != null) onAutoShop.run();
            });
        }, "ai2-execute").start();
    }
    private String setupMaria(SiteStore.Site site, AiButler2Core.Analysis a) {
        long t0 = System.currentTimeMillis();
        AiButler2Core.Result r = new AiButler2Core.Result();
        r.toolId = "db.create_import"; r.risk = AiButler2Core.Risk.MEDIUM;
        try {
            String sqlRel = a.sqlFiles.get(0);
            File sqlFile = new File(site.filesDir, sqlRel);
            String sql = new String(Files.readAllBytes(sqlFile.toPath()),
                    StandardCharsets.UTF_8);
            if (AiButler2Core.dangerousSql(sql)) {
                r.error = "SQL 含删除/清空语句，已拦截，需单独确认";
                return finish(r, t0);
            }
            String err = V2Manager.startMaria(activity);
            if (err != null) { r.error = err; return finish(r, t0); }
            String db = AiButler2Core.safeDbName(site.id);
            String user = db.length() > 28 ? db.substring(0, 28) : db;
            String passKey = "site_db_pass_" + site.id;
            String pass = SecureStore.get(activity, passKey);
            if (pass == null || pass.isEmpty()) {
                pass = randomPassword();
                if (!SecureStore.put(activity, passKey, pass)) {
                    r.error = "数据库密码加密保存失败"; return finish(r, t0);
                }
            }
            V2Manager.mariaQuery(activity,
                    "CREATE DATABASE IF NOT EXISTS `" + db
                    + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;");
            V2Manager.mariaQuery(activity,
                    "CREATE USER IF NOT EXISTS '" + user
                    + "'@'127.0.0.1' IDENTIFIED BY '" + pass + "';");
            V2Manager.mariaQuery(activity,
                    "GRANT ALL PRIVILEGES ON `" + db + "`.* TO '" + user
                    + "'@'127.0.0.1'; FLUSH PRIVILEGES;");
            String imp = V2Manager.mariaImport(activity, db, sqlFile);
            if (imp != null && !imp.isEmpty()) { r.error = imp; return finish(r, t0); }
            String cfg = patchDbConfig(site, db, user, pass);
            r.success = true;
            r.result = "MariaDB 数据库已创建并导入 SQL" + cfg;
            r.affectedServices.add("MariaDB");
        } catch (Exception e) {
            r.error = String.valueOf(e.getMessage());
        }
        return finish(r, t0);
    }
    private String finish(AiButler2Core.Result r, long t0) {
        r.executionMs = System.currentTimeMillis() - t0;
        audit(activity, r);
        return r.summary();
    }
    private String patchDbConfig(SiteStore.Site site, String db, String user,
                                 String pass) {
        // Conservative: only well-known .env keys, with a backup copy.
        File env = new File(site.filesDir, ".env");
        if (!env.isFile()) return "；项目配置格式未识别，数据库账号已加密保存，需在网站配置里填一次";
        try {
            String text = new String(Files.readAllBytes(env.toPath()),
                    StandardCharsets.UTF_8);
            Files.write(new File(site.filesDir, ".env.ai-butler.bak").toPath(),
                    text.getBytes(StandardCharsets.UTF_8));
            text = replaceEnv(text, "DB_HOST", "127.0.0.1");
            text = replaceEnv(text, "DB_PORT", "3306");
            text = replaceEnv(text, "DB_DATABASE", db);
            text = replaceEnv(text, "DB_USERNAME", user);
            text = replaceEnv(text, "DB_PASSWORD", pass);
            Files.write(env.toPath(), text.getBytes(StandardCharsets.UTF_8));
            return "；.env 数据库配置已更新（原文件已备份）";
        } catch (Exception e) {
            return "；.env 更新失败：" + e.getMessage();
        }
    }
    private static String replaceEnv(String text, String key, String value) {
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "(?m)^" + key + "=.*$");
        if (p.matcher(text).find())
            return p.matcher(text).replaceFirst(key + "=" + value);
        return text + (text.endsWith("\n") ? "" : "\n") + key + "=" + value + "\n";
    }
    private static String randomPassword() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
        SecureRandom rnd = new SecureRandom();
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 24; i++) s.append(chars.charAt(rnd.nextInt(chars.length())));
        return s.toString();
    }

    private void runTool(String toolId) {
        AiButler2Core.Decision d = AiButler2Core.decision(toolId,
                AppState.safeInt(activity, PREF_AUTOFIX, 1), false);
        if (d == AiButler2Core.Decision.BLOCKED) {
            UiKit.toast(activity, "这个工具高风险或未注册，管家不自动执行。");
            return;
        }
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            AiButler2Core.Result r = new AiButler2Core.Result();
            r.toolId = toolId;
            AiButler2Core.Tool t = AiButler2Core.tool(toolId);
            r.risk = t == null ? AiButler2Core.Risk.LOW : t.risk;
            try {
                if ("ops.patrol".equals(toolId)) {
                    AiDiagCore.Snapshot s = AiButlerUi.collect(activity);
                    r.result = String.join("；", AiButler2Core.opsFindings(s));
                    AppState.prefs(activity).edit()
                        .putLong(PREF_LAST_PATROL, System.currentTimeMillis()).apply();
                } else if ("net.inspect".equals(toolId)) {
                    r.result = AiButler2Core.domainDiagnosis(
                        FreeDomainSync.configured(activity),
                        "ON".equals(ServerService.tunnelState().name()),
                        ServerService.tunnelUrl().startsWith("https://"));
                } else if ("pay.inspect".equals(toolId)) {
                    r.result = AiButler2Core.paymentDiagnosis(
                        PayWatch.hasQr(activity, "wechat") || PayWatch.hasQr(activity, "alipay"),
                        PayWatch.listenerConnected(),
                        PayWatch.notificationAccessGranted(activity));
                } else if ("site.test".equals(toolId)) {
                    r.result = testHome();
                } else r.result = "已检查";
                r.success = true;
            } catch (Exception e) { r.error = String.valueOf(e.getMessage()); }
            r.executionMs = System.currentTimeMillis() - t0;
            audit(activity, r);
            post(() -> { reportBox.setText(r.summary()); refreshAudit(); refreshStatus(); });
        }, "ai2-tool").start();
    }
    private String testHome() throws Exception {
        if (!ServerService.isRunning()) return "服务器未运行，首页无法测试";
        HttpURLConnection c = (HttpURLConnection) new URL(
                "http://127.0.0.1:" + AppState.port(activity) + "/").openConnection();
        c.setConnectTimeout(5000); c.setReadTimeout(8000);
        c.setInstanceFollowRedirects(false);
        int code = c.getResponseCode();
        c.disconnect();
        return "本机首页 HTTP " + code + (code < 400 ? "，可打开" : "，需看监控记录");
    }

    static synchronized void audit(Activity a, AiButler2Core.Result r) {
        String old = AppState.safeString(a, PREF_AUDIT, "");
        String line = AiButler2Core.auditLine(System.currentTimeMillis(), r);
        String[] lines = old.isEmpty() ? new String[0] : old.split("\n");
        StringBuilder s = new StringBuilder(line);
        for (int i = 0; i < Math.min(lines.length, 29); i++)
            s.append("\n").append(lines[i]);
        AppState.prefs(a).edit().putString(PREF_AUDIT, s.toString()).apply();
        AppState.appendLog(a, "AI Butler 2.0 " + r.summary());
    }
    private void refreshAudit() {
        String raw = AppState.safeString(activity, PREF_AUDIT, "");
        if (raw.isEmpty()) { auditBox.setText("还没有执行记录。"); return; }
        StringBuilder s = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT);
        for (String line : raw.split("\n")) {
            String[] p = line.split("\\|", 6);
            if (p.length < 6) continue;
            long at = 0;
            try { at = Long.parseLong(p[0]); } catch (Exception ignored) { }
            s.append(fmt.format(new Date(at))).append(" · ").append(p[1])
             .append(" · ").append(p[2]).append(" · ").append(p[3])
             .append(" · ").append(p[5]).append("\n");
        }
        auditBox.setText(s.toString().trim());
    }

    /** Due patrol on app/workspace open: local rules only. */
    public static void maybePatrol(Activity a) {
        int hours = AppState.safeInt(a, PREF_PATROL_H, 24);
        if (hours <= 0) return;
        long last = AppState.prefs(a).getLong(PREF_LAST_PATROL, 0);
        if (System.currentTimeMillis() - last < hours * 3600_000L) return;
        new Thread(() -> {
            AiDiagCore.Snapshot s = AiButlerUi.collect(a);
            List<String> findings = AiButler2Core.opsFindings(s);
            AppState.prefs(a).edit()
                .putLong(PREF_LAST_PATROL, System.currentTimeMillis()).apply();
            boolean normal = findings.size() == 1 && findings.get(0).startsWith("巡检正常");
            if (!normal) Notify.system(a, "AI 管家巡检提醒",
                    String.join("；", findings));
            int backupH = AppState.safeInt(a, PREF_BACKUP_H, 24);
            if (backupH > 0) BackupManager.maybeDailySnapshot(a);
        }, "ai2-patrol").start();
    }

    // ---- first-run / AI config wizard ----
    public static void maybeShowFirstWizard(Activity a) {
        if (AppState.safeBoolean(a, PREF_SETUP_DONE, false)) return;
        // Existing users with real sites are not forced through it.
        try {
            SiteStore store = new SiteStore(a.getFilesDir(),
                    AppState.phpRuntimeAvailable(a), AppState.javaRuntimeAvailable(a));
            for (SiteStore.Site s : store.listSites()) {
                if (!"示例站点".equals(s.name)) {
                    AppState.prefs(a).edit().putBoolean(PREF_SETUP_DONE, true).apply();
                    return;
                }
            }
        } catch (Throwable ignored) { }
        showWizard(a, null);
    }
    public static void showWizard(Activity a, Runnable done) {
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(a, 20);
        root.setPadding(pad, UiKit.dp(a, 8), pad, UiKit.dp(a, 8));
        TextView intro = UiKit.label(a,
            "第一次使用：选「手动配置」继续原流程；选「AI 帮配置」填自己的 AI，"
            + "之后管家可分析源码、生成计划，经你授权后自动部署与运维。"
            + "不填 AI 也能用本地规则和一键开店。", 13.5f, false,
            UiKit.textMuted(a));
        intro.setSingleLine(false);
        root.addView(intro);
        final String[] provider = {AiButler2Core.PROVIDERS[0][0]};
        EditText url = wizardInput(a, "API Base URL，如 https://服务商域名/v1",
                AppState.safeString(a, AiButlerUi.PREF_URL, ""), false);
        EditText model = wizardInput(a, "Model Name",
                AppState.safeString(a, AiButlerUi.PREF_MODEL, ""), false);
        boolean hasKey = SecureStore.has(a, SecureStore.AI_BUTLER_KEY);
        EditText key = wizardInput(a, hasKey ? "API Key 已保存（不显示，留空不改）"
                : "API Key（Keystore 加密，不显示）", "", true);
        LinearLayout provRow = UiKit.row(a);
        for (String[] p : AiButler2Core.PROVIDERS) {
            Button b = UiKit.smallButton(a, p[0]);
            b.setSingleLine(false);
            b.setOnClickListener(v -> {
                provider[0] = p[0];
                if (!p[1].isEmpty()) url.setText(p[1]);
                if (!p[2].isEmpty()) model.setText(p[2]);
            });
            provRow.addView(b);
        }
        root.addView(provRow);
        root.addView(wizardLabel(a, "API Base URL")); root.addView(url);
        root.addView(wizardLabel(a, "Model Name")); root.addView(model);
        root.addView(wizardLabel(a, "API Key")); root.addView(key);
        TextView status = UiKit.label(a, "密钥用 Android Keystore 加密保存，"
                + "不写日志、不发给网站源码；可随时修改/清除。", 12.5f, false,
                UiKit.textMuted(a));
        status.setSingleLine(false);
        root.addView(status);
        LinearLayout row = UiKit.row(a);
        Button test = UiKit.smallButton(a, "测试连接");
        Button save = UiKit.smallButton(a, "保存并进入 AI 建站");
        Button manual = UiKit.smallButton(a, "手动配置");
        test.setSingleLine(false); save.setSingleLine(false); manual.setSingleLine(false);
        row.addView(test); row.addView(save); row.addView(manual);
        root.addView(row);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(a)
            .setTitle("AI Butler 2.0 初始化")
            .setView(scroll).setCancelable(false).create();
        manual.setOnClickListener(v -> {
            AppState.prefs(a).edit().putBoolean(PREF_SETUP_DONE, true).apply();
            dialog.dismiss();
            if (done != null) done.run();
        });
        test.setOnClickListener(v -> {
            String u = url.getText().toString().trim();
            String m = model.getText().toString().trim();
            String err = AiButler2Core.configError(u, m);
            if (!err.isEmpty()) { status.setText(err); return; }
            status.setText("正在测试连接（网络、地址、密钥、模型）…");
            test.setEnabled(false);
            new Thread(() -> {
                String typed = key.getText().toString().trim();
                String k = typed.isEmpty()
                        ? SecureStore.get(a, SecureStore.AI_BUTLER_KEY) : typed;
                String result = testConnection(u, m, k);
                new Handler(Looper.getMainLooper()).post(() -> {
                    test.setEnabled(true);
                    status.setText(result);
                });
            }, "ai2-test").start();
        });
        save.setOnClickListener(v -> {
            String u = url.getText().toString().trim();
            String m = model.getText().toString().trim();
            String err = AiButler2Core.configError(u, m);
            if (!err.isEmpty()) { status.setText(err); return; }
            String typed = key.getText().toString().trim();
            if (!typed.isEmpty() && !SecureStore.put(a,
                    SecureStore.AI_BUTLER_KEY, typed)) {
                status.setText("密钥加密保存失败，没有存上，请重试。");
                return;
            }
            AppState.prefs(a).edit()
                .putString(AiButlerUi.PREF_URL, u)
                .putString(AiButlerUi.PREF_MODEL, m)
                .putBoolean(AiButlerUi.PREF_ENABLED, true)
                .putBoolean(PREF_SETUP_DONE, true)
                .apply();
            dialog.dismiss();
            UiKit.toast(a, "AI 配置已保存。去 AI 工作空间上传/分析源码。");
            if (done != null) done.run();
        });
        dialog.show();
    }
    private static TextView wizardLabel(Activity a, String s) {
        TextView tv = UiKit.label(a, s, 13, false, UiKit.textMuted(a));
        tv.setPadding(0, UiKit.dp(a, 10), 0, UiKit.dp(a, 4));
        tv.setSingleLine(false);
        return tv;
    }
    private static EditText wizardInput(Activity a, String hint, String value,
                                        boolean password) {
        EditText et = new EditText(a);
        et.setHint(hint);
        if (value != null && !value.isEmpty()) et.setText(value);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | (password
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_URI));
        UiKit.styleInput(a, et);
        return et;
    }
    static String testConnection(String rawUrl, String model, String key) {
        String url = AiDiagCore.normalizeApiUrl(rawUrl);
        if (url.isEmpty()) return "API 地址不对，未测试。";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000); conn.setReadTimeout(20000);
            conn.setRequestMethod("POST"); conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (key != null && !key.isEmpty())
                conn.setRequestProperty("Authorization", "Bearer " + key);
            String body = AiDiagCore.buildRequestJson(model, "只回复：连接正常");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            java.io.InputStream in = code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream();
            String resp = "";
            if (in != null) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096]; int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 65536) break;
                }
                resp = bos.toString(StandardCharsets.UTF_8.name());
            }
            if (code < 200 || code >= 300)
                return "连接测试失败（" + code + "）："
                    + (code == 401 || code == 403 ? "密钥不对或没权限"
                    : code == 404 ? "地址或模型名不对"
                    : code == 429 ? "限流或额度不足" : "服务商返回错误")
                    + "。没有保存为成功。";
            String text = AiDiagCore.parseResponse(resp);
            if (text.isEmpty())
                return "连上了但返回看不懂，接口可能不是 OpenAI 兼容格式。";
            return "连接测试成功，模型有正常文本响应。可以保存。";
        } catch (Exception e) {
            return "连接测试失败：连不上该地址。检查网络、VPN 和地址。";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
