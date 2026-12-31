package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import com.phoneserver.app.core.AiDiagCore;
import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.DomainCore;
import com.phoneserver.app.core.MonitorCore;
import com.phoneserver.app.core.MpayCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.SmtpCore;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v4.1 stage 2: capability centre — the ten items.
 * Each item is real (backed by CapabilityRunner/CapabilityCore)
 * or explicitly marked 规划中； no fake pages. Destructive or
 * public-exposure actions are never one-tap: template deploy
 * creates a NEW site, WebDAV/SMTP go to the user's own
 * accounts, remote management stays loopback-only.
 */
public final class CapabilityUi {

    public interface Nav {
        void back();
        void monitorRuntime();
        void monitorFiles();
        void sitesBackup();
        void ai();
    }

    private final Activity activity;
    private final Nav nav;
    /** v6.5.3: the MPay bottom tab reuses this page with only
        the 收款系统 card; the capability centre no longer carries
        a duplicate copy. */
    private final boolean mpayOnly;
    private LinearLayout rootBox;

    public CapabilityUi(Activity activity, Nav nav) {
        this(activity, nav, false);
    }

    public CapabilityUi(Activity activity, Nav nav,
                        boolean mpayOnly) {
        this.activity = activity;
        this.nav = nav;
        this.mpayOnly = mpayOnly;
    }

    private int dp(int v) { return UiKit.dp(activity, v); }
    private boolean alive() {
        return !activity.isDestroyed() && !activity.isFinishing();
    }

    public void build(LinearLayout root) {
        rootBox = root;
        rebuild();
    }

    /** v6.5.2: refresh/rebuild must never crash the tap. A card
        that fails is skipped with a Chinese hint + run-log entry;
        the rest of the page still opens. */
    public void refresh() {
        try {
            if (rootBox != null) rebuild();
        } catch (Throwable e) {
            failHint("能力中心刷新", e);
        }
    }

    private void failHint(String where, Throwable e) {
        try {
            AppState.appendLog(activity, where
                    + "出错（已拦下，不影响网站运行）：" + e);
        } catch (Throwable ignored) { }
        try {
            UiKit.toast(activity, where
                    + "出了点问题，已记在服务器→运行记录，"
                    + "网站运行不受影响。");
        } catch (Throwable ignored) { }
    }

    /** Query failures: log only; the card itself shows 未检测到. */
    private void logOnly(String where, Throwable e) {
        try {
            AppState.appendLog(activity, where
                    + "出错（已拦下）：" + e);
        } catch (Throwable ignored) { }
    }

    private void safeCard(String name, Runnable build) {
        int before = rootBox.getChildCount();
        try {
            build.run();
        } catch (Throwable e) {
            while (rootBox.getChildCount() > before) {
                rootBox.removeViewAt(rootBox.getChildCount() - 1);
            }
            failHint(name, e);
            try {
                LinearLayout card = UiKit.card(activity, rootBox, name);
                body(card, "这一项暂时没检测到（读取出错，"
                        + "已记在运行记录）。其它功能照常能用，"
                        + "把运行记录截图发我。");
            } catch (Throwable ignored) { }
        }
    }

    private void rebuild() {
        rootBox.removeAllViews();
        if (mpayOnly) {
            LinearLayout head = UiKit.card(activity, rootBox, "MPay");
            TextView intro = UiKit.label(activity,
                    "MPay 单独启动、单独停止，不跟商城一起启动。"
                            + "想用时点启动，不想用就停止；"
                            + "商城启停不会影响它，它启停也不会"
                            + "影响商城。",
                    13.5f, false, UiKit.textMuted(activity));
            intro.setSingleLine(false);
            intro.setPadding(0, dp(8), 0, 0);
            head.addView(intro);
            safeCard("收款系统", this::paymentSystemCard);
            return;
        }
        LinearLayout head = UiKit.card(activity, rootBox, "能力中心");
        TextView intro = UiKit.label(activity,
                "十项能力逐项列在这里：能用的直接用，规划中的会明说，"
                        + "不做假页面。所有配置默认关、只连你自己的账号。",
                13.5f, false, UiKit.textMuted(activity));
        intro.setSingleLine(false);
        intro.setPadding(0, dp(8), 0, 0);
        head.addView(intro);
        Button back = UiKit.smallButton(activity, "返回工作台");
        back.setSingleLine(false);
        back.setOnClickListener(v -> nav.back());
        head.addView(back);

        safeCard("定时任务", this::cronCard);
        safeCard("健康检查", this::healthCard);
        safeCard("WebDAV 备份", this::webDavCard);
        safeCard("远程管理", this::remoteCard);
        safeCard("模板中心", this::templateCard);
        safeCard("流量分析", this::trafficCard);
        safeCard("资源预警", this::resourceCard);
        safeCard("邮件告警", this::smtpAlertCard);
        safeCard("安全体检", this::securityCard);
        safeCard("插件", this::pluginCard);
    }

    private LinearLayout itemCard(int index) {
        LinearLayout card = UiKit.card(activity, rootBox,
                (index + 1) + ". " + CapabilityCore.ITEMS[index]);
        TextView status = UiKit.label(activity,
                "状态：" + CapabilityCore.ITEM_STATUS[index], 12.5f,
                false, UiKit.accent(activity));
        status.setSingleLine(false);
        status.setPadding(0, dp(6), 0, 0);
        card.addView(status);
        return card;
    }

    private TextView body(LinearLayout card, String text) {
        TextView tv = UiKit.label(activity, text, 13.5f, false,
                UiKit.textPrimary(activity));
        tv.setSingleLine(false);
        tv.setPadding(0, dp(8), 0, 0);
        card.addView(tv);
        return tv;
    }

    private Button action(LinearLayout card, String label,
                          Runnable run) {
        Button b = UiKit.smallButton(activity, label);
        b.setSingleLine(false);
        b.setOnClickListener(v -> {
            try {
                run.run();
            } catch (Throwable e) {
                failHint(label, e);
            }
        });
        card.addView(b);
        return b;
    }

    private void bg(String title, java.util.concurrent.Callable<String> work) {
        UiKit.toast(activity, title + "，稍等…");
        Handler handler = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String result;
            try {
                result = work.call();
            } catch (Exception e) {
                result = title + "没成功（已拦下，不影响网站运行）。";
            }
            final String shown = result;
            handler.post(() -> {
                if (!alive()) return;
                new AlertDialog.Builder(activity)
                        .setTitle(title)
                        .setMessage(shown)
                        .setPositiveButton("知道了", null)
                        .show();
                rebuild();
            });
        }, "capability-bg").start();
    }

    // ---- 1. cron task centre ---------------------------------------

    private void cronCard() {
        LinearLayout card = itemCard(0);
        StringBuilder sb = new StringBuilder();
        sb.append("服务器运行时按间隔执行站点里的 PHP 脚本，"
                + "结果记在监控记录。");
        try {
            SiteStore store = store();
            SiteStore.Site site = store.loadSite(
                    AppState.currentSiteId(activity));
            if (site != null) {
                SiteConfig cfg = SiteConfig.load(
                        store.siteDirOf(site));
                sb.append("\n站点自带定时任务：")
                        .append(com.phoneserver.app.core.CronCore
                                .describe(cfg.cronScript,
                                        cfg.cronIntervalMin));
            }
        } catch (Throwable ignored) { }
        List<CapabilityCore.CronTask> tasks =
                CapabilityRunner.tasks(activity);
        if (tasks.isEmpty()) {
            sb.append("\n还没有额外任务。");
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat(
                    "MM-dd HH:mm", Locale.ROOT);
            for (CapabilityCore.CronTask t : tasks) {
                sb.append("\n· ").append(t.name).append("：每 ")
                        .append(t.intervalMin).append(" 分钟运行 ")
                        .append(t.script)
                        .append(" · ").append(taskSiteLabel(t))
                        .append(t.enabled ? "" : "（已停用）");
                if (t.lastRunMs > 0) {
                    sb.append("\n  上次 ")
                            .append(fmt.format(new Date(t.lastRunMs)));
                    if (!t.lastResult.isEmpty()) {
                        sb.append(" · ").append(t.lastResult);
                    }
                }
            }
        }
        body(card, sb.toString());
        LinearLayout row = UiKit.row(activity);
        Button add = UiKit.smallButton(activity, "添加定时任务");
        add.setSingleLine(false);
        add.setOnClickListener(v -> addTaskDialog());
        Button manage = UiKit.smallButton(activity, "管理任务");
        manage.setSingleLine(false);
        manage.setOnClickListener(v -> manageTasksDialog());
        row.addView(add);
        row.addView(manage);
        card.addView(row);
        UiKit.help(activity, card, "cap-cron",
                "脚本必须是当前网站里的 .php 文件，添加时自动"
                        + "绑定当前网站，只在该网站运行时执行，"
                        + "切到别的网站不会跑错站。服务器停止时"
                        + "任务不运行；重启后到期任务会补跑一次。"
                        + "不要把删除数据这类高风险脚本挂定时，"
                        + "先手动跑通再挂。");
    }

    /** v6.7.4 audit #20: which site a task is bound to. */
    private String taskSiteLabel(CapabilityCore.CronTask t) {
        if (t.siteId == null || t.siteId.trim().isEmpty()) {
            return "未绑定网站（不会运行，管理任务里绑定）";
        }
        try {
            SiteStore.Site s = store().loadSite(t.siteId.trim());
            if (s != null) return "网站「" + s.name + "」";
        } catch (Throwable ignored) { }
        return "网站已不存在（不会运行）";
    }

    private void addTaskDialog() {
        LinearLayout box = dialogBox();
        EditText name = input(box, "任务名，比如 清理过期缓存");
        EditText script = input(box, "脚本路径，比如 cron.php");
        EditText interval = input(box, "间隔分钟，比如 60");
        interval.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(activity)
                .setTitle("添加定时任务")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    CapabilityCore.CronTask t =
                            new CapabilityCore.CronTask();
                    t.name = name.getText().toString().trim();
                    t.script = script.getText().toString().trim();
                    t.intervalMin = parseInt(
                            interval.getText().toString(), 0);
                    // v6.7.4 audit #20: bind to the site that
                    // is current now; the task only ever runs
                    // inside that site.
                    t.siteId = AppState.currentSiteId(activity);
                    if (t.siteId == null || t.siteId.isEmpty()) {
                        UiKit.toast(activity,
                                "先选一个当前网站，再添加定时任务。");
                        return;
                    }
                    String err = CapabilityCore.validateTask(t);
                    if (!err.isEmpty()) {
                        UiKit.toast(activity, err);
                        return;
                    }
                    List<CapabilityCore.CronTask> tasks =
                            CapabilityRunner.tasks(activity);
                    if (tasks.size() >= CapabilityCore.MAX_TASKS) {
                        UiKit.toast(activity, "任务太多了，先删几个。");
                        return;
                    }
                    tasks.add(t);
                    CapabilityRunner.saveTasks(activity, tasks);
                    UiKit.toast(activity, "定时任务已保存并绑定"
                            + "当前网站，该网站运行时自动执行。");
                    rebuild();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void manageTasksDialog() {
        List<CapabilityCore.CronTask> tasks =
                CapabilityRunner.tasks(activity);
        if (tasks.isEmpty()) {
            UiKit.toast(activity, "还没有额外任务，先添加一个。");
            return;
        }
        String[] labels = new String[tasks.size()];
        for (int i = 0; i < tasks.size(); i++) {
            CapabilityCore.CronTask t = tasks.get(i);
            labels[i] = t.name + "（" + t.script + "，每"
                    + t.intervalMin + "分钟 · "
                    + taskSiteLabel(t)
                    + (t.enabled ? "" : "，已停用") + "）";
        }
        new AlertDialog.Builder(activity)
                .setTitle("管理定时任务")
                .setItems(labels, (d, which) -> {
                    CapabilityCore.CronTask t = tasks.get(which);
                    String currentId =
                            AppState.currentSiteId(activity);
                    boolean boundHere = CapabilityCore
                            .taskBelongsToSite(t, currentId);
                    new AlertDialog.Builder(activity)
                            .setTitle(t.name)
                            .setMessage("脚本 " + t.script + "，每 "
                                    + t.intervalMin + " 分钟。\n"
                                    + taskSiteLabel(t) + "。"
                                    + (boundHere ? ""
                                            : "\n不在当前网站，"
                                                    + "不会运行。")
                                    + (t.lastResult.isEmpty() ? ""
                                            : "\n上次结果："
                                                    + t.lastResult))
                            .setPositiveButton(boundHere
                                    ? (t.enabled ? "停用" : "启用")
                                    : "绑定到当前网站",
                                    (d2, w2) -> {
                                if (boundHere) {
                                    t.enabled = !t.enabled;
                                } else {
                                    if (currentId == null
                                            || currentId.isEmpty()) {
                                        UiKit.toast(activity,
                                                "先选一个当前网站。");
                                        return;
                                    }
                                    t.siteId = currentId;
                                    t.enabled = true;
                                    UiKit.toast(activity,
                                            "已绑定当前网站。");
                                }
                                CapabilityRunner.saveTasks(
                                        activity, tasks);
                                rebuild();
                            })
                            .setNeutralButton("删除任务", (d2, w2) -> {
                                tasks.remove(which);
                                CapabilityRunner.saveTasks(
                                        activity, tasks);
                                UiKit.toast(activity, "任务已删除。");
                                rebuild();
                            })
                            .setNegativeButton("取消", null)
                            .show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- 2. health check ---------------------------------------------

    private void healthCard() {
        LinearLayout card = itemCard(1);
        boolean on = AppState.safeBoolean(activity,
                CapabilityRunner.PREF_HEALTH_ON, false);
        int interval = AppState.safeInt(activity,
                CapabilityRunner.PREF_HEALTH_INTERVAL, 5);
        String state = AppState.safeString(activity,
                CapabilityRunner.PREF_HEALTH_STATE, "");
        String stateText = "还没检查过";
        try {
            if (!state.isEmpty()) {
                stateText = CapabilityCore.healthLabel(
                        CapabilityCore.Health.valueOf(state));
            }
        } catch (Exception ignored) { }
        body(card, "每 " + interval
                + " 分钟探一次本机网站；服务器异常停止时也会"
                + "告警（你自己手动停止不告警），打不开时通知"
                + "+记历史，恢复时再通知一次。当前："
                + stateText + "。");
        Switch toggle = switchRow(card, "开启自动健康检查", on,
                checked -> {
                    AppState.prefs(activity).edit()
                            .putBoolean(
                                    CapabilityRunner.PREF_HEALTH_ON,
                                    checked).apply();
                    // v6.7.4 audit #20: arm/cancel the
                    // out-of-server health alarm with the switch.
                    CapabilityRunner.scheduleHealthAlarm(activity);
                });
        LinearLayout row = UiKit.row(activity);
        Button now = UiKit.smallButton(activity, "现在检查一次");
        now.setSingleLine(false);
        now.setOnClickListener(v -> bg("网站健康检查", () ->
                CapabilityRunner.probeSite(activity).line));
        Button intervalBtn = UiKit.smallButton(activity,
                "检查间隔：" + interval + "分钟");
        intervalBtn.setSingleLine(false);
        intervalBtn.setOnClickListener(v -> {
            int[] options = {1, 5, 15, 30, 60};
            String[] labels = {"1分钟", "5分钟", "15分钟",
                    "30分钟", "60分钟"};
            new AlertDialog.Builder(activity)
                    .setTitle("健康检查间隔")
                    .setItems(labels, (d, which) -> {
                        AppState.prefs(activity).edit().putInt(
                                CapabilityRunner
                                        .PREF_HEALTH_INTERVAL,
                                options[which]).apply();
                        CapabilityRunner.scheduleHealthAlarm(
                                activity);
                        rebuild();
                    })
                    .show();
        });
        row.addView(now);
        row.addView(intervalBtn);
        card.addView(row);
    }

    // ---- 3. WebDAV -----------------------------------------------------

    private void webDavCard() {
        LinearLayout card = itemCard(2);
        String url = AppState.safeString(activity,
                CapabilityRunner.PREF_WEBDAV_URL, "");
        long last = AppState.safeLong(activity,
                CapabilityRunner.PREF_WEBDAV_LAST, 0);
        body(card, (url.isEmpty()
                ? "还没配 WebDAV。填你自己的网盘/NAS 地址，"
                        + "把最新整站备份上传异地保存。"
                : "已配地址（账号密码不显示）。")
                + (last > 0 ? "\n上次上传成功："
                        + new SimpleDateFormat("MM-dd HH:mm",
                                Locale.ROOT).format(new Date(last))
                        : "\n还没上传成功过。")
                + "\n备份含全部数据，WebDAV 账号要像密码一样保管；"
                + "公网地址必须 https。");
        LinearLayout row = UiKit.row(activity);
        Button config = UiKit.smallButton(activity, "配置 WebDAV");
        config.setSingleLine(false);
        config.setOnClickListener(v -> webDavDialog());
        Button upload = UiKit.smallButton(activity,
                "上传最新备份");
        upload.setSingleLine(false);
        upload.setOnClickListener(v -> bg("WebDAV 异地备份", () ->
                CapabilityRunner.uploadLatestToWebDav(activity)));
        row.addView(config);
        row.addView(upload);
        card.addView(row);
        // v6.7.1 audit #17: auto upload + remote restore, so
        // WebDAV is no longer manual-upload only.
        boolean auto = AppState.safeBoolean(activity,
                CapabilityRunner.PREF_WEBDAV_AUTO, false);
        body(card, auto
                ? "自动上传：开。有新整站备份时，服务器运行中"
                        + "或打开 APP 会自动传到 WebDAV，"
                        + "失败 30 分钟后重试。"
                : "自动上传：关。现在只有手动点上面按钮才传，"
                        + "异地副本容易过期。");
        LinearLayout row2 = UiKit.row(activity);
        Button autoBtn = UiKit.smallButton(activity,
                auto ? "关自动上传" : "开自动上传");
        autoBtn.setSingleLine(false);
        autoBtn.setOnClickListener(v -> {
            AppState.prefs(activity).edit().putBoolean(
                    CapabilityRunner.PREF_WEBDAV_AUTO, !auto)
                    .apply();
            if (!auto) {
                CapabilityRunner.maybeAutoWebDav(activity);
            }
            rebuild();
        });
        Button restore = UiKit.smallButton(activity,
                "从 WebDAV 恢复");
        restore.setSingleLine(false);
        restore.setOnClickListener(v -> webDavRestorePick());
        row2.addView(autoBtn);
        row2.addView(restore);
        card.addView(row2);
        action(card, "先去备份一次", nav::sitesBackup);
    }

    /** List remote backups, let the user pick, confirm, restore. */
    private void webDavRestorePick() {
        UiKit.toast(activity, "正在看 WebDAV 里的备份，稍等…");
        android.os.Handler handler = new android.os.Handler(
                android.os.Looper.getMainLooper());
        new Thread(() -> {
            java.util.List<String> names;
            String error = null;
            try {
                names = CapabilityRunner.listWebDavBackups(activity);
            } catch (Exception e) {
                names = java.util.Collections.emptyList();
                error = e.getMessage();
            }
            final java.util.List<String> shown = names;
            final String err = error;
            handler.post(() -> {
                if (!alive()) return;
                if (err != null) {
                    new AlertDialog.Builder(activity)
                            .setTitle("从 WebDAV 恢复")
                            .setMessage("没列出远端备份：" + err)
                            .setPositiveButton("知道了", null).show();
                    return;
                }
                if (shown.isEmpty()) {
                    new AlertDialog.Builder(activity)
                            .setTitle("从 WebDAV 恢复")
                            .setMessage("WebDAV 目录里还没有 .zip "
                                    + "备份。先上传一次最新备份。")
                            .setPositiveButton("知道了", null).show();
                    return;
                }
                String[] items = shown.toArray(new String[0]);
                new AlertDialog.Builder(activity)
                        .setTitle("选要恢复的远端备份（新→旧）")
                        .setItems(items, (d, which) -> {
                            String name = items[which];
                            new AlertDialog.Builder(activity)
                                    .setTitle("确认恢复")
                                    .setMessage("会下载「" + name
                                            + "」并恢复到当前网站。"
                                            + "恢复前会自动备份"
                                            + "现在的样子，可回滚。"
                                            + "恢复时服务器会重启。")
                                    .setPositiveButton("下载并恢复",
                                            (d2, w2) -> bg(
                                                    "从 WebDAV 恢复",
                                                    () -> CapabilityRunner
                                                            .downloadAndRestoreWebDav(
                                                                    activity,
                                                                    name)))
                                    .setNegativeButton("取消", null)
                                    .show();
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        }, "webdav-list").start();
    }

    private void webDavDialog() {
        LinearLayout box = dialogBox();
        EditText url = input(box, "WebDAV 地址 https://…/dav/");
        url.setText(AppState.safeString(activity,
                CapabilityRunner.PREF_WEBDAV_URL, ""));
        EditText user = input(box, "WebDAV 账号");
        user.setText(AppState.safeString(activity,
                CapabilityRunner.PREF_WEBDAV_USER, ""));
        boolean hasPass = SecureStore.has(activity,
                SecureStore.WEBDAV_PASSWORD);
        EditText pass = input(box, hasPass
                ? "应用密码已保存（点右眼显示，留空=不改）"
                : "应用密码（加密保存）");
        pass.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, pass,
                () -> SecureStore.get(activity, SecureStore.WEBDAV_PASSWORD));
        new AlertDialog.Builder(activity)
                .setTitle("配置 WebDAV 异地备份")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String u = url.getText().toString().trim();
                    String err = CapabilityCore.webDavUrlError(u);
                    if (!err.isEmpty()) {
                        UiKit.toast(activity, err);
                        return;
                    }
                    String typed = pass.getText().toString();
                    if (!typed.isEmpty() && !SecureStore.put(
                            activity, SecureStore.WEBDAV_PASSWORD,
                            typed)) {
                        UiKit.toast(activity,
                                "密码加密保存失败，没有存上。");
                        return;
                    }
                    AppState.prefs(activity).edit()
                            .putString(CapabilityRunner
                                    .PREF_WEBDAV_URL, u)
                            .putString(CapabilityRunner
                                    .PREF_WEBDAV_USER,
                                    user.getText().toString().trim())
                            .apply();
                    UiKit.toast(activity, "WebDAV 配置已保存。");
                    rebuild();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- 4. secure remote management -----------------------------------

    private void remoteCard() {
        LinearLayout card = itemCard(3);
        body(card, "浏览器管理页只在本机回环地址打开，令牌登录、"
                + "会话过期、失败锁定；FTP 传文件在监控→文件。"
                + "\n公网远程管理规划中：把管理入口暴露到公网"
                + "风险太高，在有可靠的身份验证和加密通道之前"
                + "不做假入口。需要异地看状态时用通知和邮件告警。");
        LinearLayout row = UiKit.row(activity);
        Button files = UiKit.smallButton(activity,
                "去文件（FTP/管理页）");
        files.setSingleLine(false);
        files.setOnClickListener(v -> nav.monitorFiles());
        Button runtime = UiKit.smallButton(activity, "去运行环境");
        runtime.setSingleLine(false);
        runtime.setOnClickListener(v -> nav.monitorRuntime());
        row.addView(files);
        row.addView(runtime);
        card.addView(row);
    }

    // ---- 5. templates ----------------------------------------------------

    private void templateCard() {
        LinearLayout card = itemCard(4);
        for (CapabilityCore.Template t :
                CapabilityCore.templates()) {
            body(card, "· " + t.name + "\n" + t.note);
            Button deploy = UiKit.smallButton(activity,
                    "部署「" + t.name + "」为新网站");
            deploy.setSingleLine(false);
            deploy.setOnClickListener(v ->
                    new AlertDialog.Builder(activity)
                            .setTitle("部署模板")
                            .setMessage("会新建一个网站并切换为当前"
                                    + "网站，原网站和数据不会被覆盖。"
                                    + "确定部署「" + t.name + "」？")
                            .setPositiveButton("部署", (d, w) ->
                                    bg("部署模板", () ->
                                            deployTemplate(t.id)))
                            .setNegativeButton("取消", null)
                            .show());
            card.addView(deploy);
        }
    }

    private String deployTemplate(String id) {
        return CapabilityRunner.deployBlankTemplate(activity,
                "php-blank".equals(id));
    }

    // ---- 收款系统 (v6.5.1 dedicated payment page) -------------------
    //
    // One page for the whole chain: shop -> MPay service ->
    // listener assistant. Status first, the single next step,
    // then one-tap actions. v6.5.4: the listener assistant
    // downloads directly in-app (no file picker), is verified
    // (package/signer/SHA-256), kept privately, and handed to
    // the system installer in one tap from here.

    private void paymentSystemCard() {
        LinearLayout card = UiKit.card(activity, rootBox, "收款系统");
        // v6.5.2: each query tolerates failure on its own; a
        // failed query shows 未检测到 instead of crashing the page.
        SiteStore.Site mpay = null;
        boolean mpayQueryFailed = false;
        try {
            mpay = CapabilityRunner.findMpaySite(activity);
        } catch (Throwable e) {
            mpayQueryFailed = true;
            logOnly("MPay 网站查询", e);
        }
        int port = 0;
        boolean portQueryFailed = false;
        try {
            port = CapabilityRunner.mpayPort(activity);
        } catch (Throwable e) {
            portQueryFailed = true;
            logOnly("MPay 端口查询", e);
        }
        boolean mpayRunning = false;
        try {
            mpayRunning = CapabilityRunner.mpayRunning(activity);
        } catch (Throwable ignored) { }
        boolean shopRunning = false;
        try {
            shopRunning = ServerService.isRunning();
        } catch (Throwable ignored) { }
        long listenerCode = -1;
        boolean listenerQueryFailed = false;
        try {
            listenerCode =
                    ListenerInstaller.installedVersionCode(activity);
        } catch (Throwable e) {
            listenerQueryFailed = true;
            logOnly("监听助手查询", e);
        }
        // v6.6.5 audit fix #11: verify the kept copy before
        // calling it ready; a corrupt copy is cleared inside
        // localState and the button falls back to download.
        int listenerState = com.phoneserver.app.core.MpayCore
                .LISTENER_LOCAL_NONE;
        try {
            listenerState =
                    ListenerInstaller.localState(activity);
        } catch (Throwable e) {
            listenerQueryFailed = true;
            logOnly("监听助手本地包查询", e);
        }
        boolean listenerLocal = listenerState
                == com.phoneserver.app.core.MpayCore
                        .LISTENER_LOCAL_READY;
        boolean listenerCorrupt = listenerState
                == com.phoneserver.app.core.MpayCore
                        .LISTENER_LOCAL_CORRUPT;
        String listenerVersion = "";
        if (listenerCode > 0) {
            try {
                listenerVersion = ListenerInstaller
                        .installedVersionName(activity);
            } catch (Throwable ignored) { }
        }
        body(card, MpayCore.paymentChainLine(shopRunning,
                mpay != null, mpayRunning, listenerCode,
                listenerLocal));
        String shopName = "";
        try {
            SiteStore.Site current = store().loadSite(
                    AppState.currentSiteId(activity));
            if (current != null) shopName = current.name;
        } catch (Throwable ignored) { }
        body(card, "1. 商城网站："
                + (shopName.isEmpty() ? "还没选当前网站" : shopName)
                + (shopRunning ? "，运行中" : "，未启动")
                + "\n2. MPay 支付服务："
                + (mpayQueryFailed
                        ? "未检测到（查询出错，已记运行记录，"
                                + "其它按钮照常能点）。"
                        : mpay == null
                        ? "还没部署。回工作台上传你的 MPay 源码 zip"
                                + "部署成网站，再回来一键启用。"
                        : mpayRunning
                                ? "「" + mpay.name + "」运行中，本机端口 "
                                        + port + "，外网收银台在商城"
                                        + "网址后面加 __mpay/。"
                                : portQueryFailed
                                        ? "已找到「" + mpay.name
                                                + "」，已停止"
                                                + "（端口查询出错，已记"
                                                + "运行记录）。"
                                        : "已找到「" + mpay.name
                                                + "」，已停止。"
                                                + "点「启动 MPay」单独"
                                                + "启动，不跟商城一起。")
                + "\n3. 监听助手："
                + (listenerQueryFailed && listenerCode <= 0
                        && !listenerLocal
                        ? "未检测到（查询出错，已记运行记录）。"
                        : listenerCode > 0
                        ? "已安装"
                                + (listenerVersion.isEmpty() ? ""
                                        : " v" + listenerVersion)
                                + "，负责把微信/支付宝到账通知"
                                        + "转发给 MPay。"
                                + (listenerCorrupt
                                        ? "本地损坏的安装包已清除，"
                                                + "重装时会重新下载。"
                                        : "")
                        : MpayCore.listenerLocalStatusText(
                                listenerState)));
        body(card, MpayCore.paymentNextStep(shopRunning,
                mpay != null, mpayRunning, listenerCode,
                listenerLocal));
        // v6.5.3: one big start/stop switch for MPay alone.
        final boolean mpayOn = mpayRunning;
        Button mpayToggle = mpayOn
                ? UiKit.secondaryBigButton(activity, "停止 MPay")
                : UiKit.bigButton(activity, "启动 MPay",
                        UiKit.accent(activity));
        mpayToggle.setOnClickListener(v -> {
            try {
                if (mpayOn) {
                    bg("停止 MPay",
                            () -> CapabilityRunner.stopMpay(activity));
                } else {
                    bg("启动 MPay",
                            () -> CapabilityRunner.startMpay(activity));
                }
            } catch (Throwable e) {
                failHint("MPay 启停", e);
            }
        });
        card.addView(mpayToggle);
        // Listener one-tap entry next.
        if (listenerCode > 0) {
            action(card, "打开监听助手", () -> {
                if (!ListenerInstaller.openListener(activity)) {
                    UiKit.toast(activity,
                            "打不开监听助手，可能刚被卸载，"
                                    + "点一键安装重新装。");
                    rebuild();
                }
            });
            action(card, listenerLocal
                    ? "一键重装/升级监听助手"
                    : "一键下载安装监听助手（升级用）",
                    this::listenerOneTap);
        } else {
            action(card, listenerLocal
                    ? "一键安装监听助手"
                    : "一键下载安装监听助手",
                    this::listenerOneTap);
        }
        action(card, "复制商城支付参数", this::copyMpayParams);
        action(card, "打开 MPay 后台（本机）", () -> {
            int p = CapabilityRunner.mpayPort(activity);
            if (p <= 0 || !CapabilityRunner.mpayRunning(activity)) {
                UiKit.toast(activity,
                        "先点启动 MPay。");
                return;
            }
            openUrl(MpayCore.localBase(p) + "admin/login");
        });
        action(card, "监听助手配合说明", () ->
                showText("监听助手配合说明",
                        MpayCore.listenerSteps() + "\n\n"
                                + MpayCore.listenerSourceNote()));
        action(card, "使用方法", () ->
                showText("收款系统使用方法", MpayCore.setupSteps()));
        UiKit.help(activity, card, "cap-mpay",
                MpayCore.listenerSourceNote());
    }

    /**
     * One tap (v6.5.4): install the verified local copy when
     * present; otherwise download the pinned listener APK
     * directly in-app over the built-in routes, verify it, and
     * open the system installer. No file picker.
     */
    private void listenerOneTap() {
        // v6.6.5: only a copy that passes verification right
        // now goes to local install; none/corrupt re-downloads.
        if (ListenerInstaller.localState(activity)
                == MpayCore.LISTENER_LOCAL_READY) {
            showText("安装监听助手",
                    ListenerInstaller.installLocal(activity));
            rebuild();
            return;
        }
        bg("一键下载安装监听助手",
                () -> ListenerInstaller.downloadAndInstall(activity));
    }

    private void copyMpayParams() {
        String main = ServerService.tunnelUrl();
        if (main == null || main.isEmpty()) {
            String domain = AppState.customDomain(activity);
            if (domain != null && !domain.isEmpty()) {
                main = DomainCore.httpsUrl(domain);
            }
        }
        String base = MpayCore.publicBase(main);
        boolean localOnly = base.isEmpty();
        if (localOnly) {
            int p = CapabilityRunner.mpayPort(activity);
            base = p > 0 ? MpayCore.localBase(p) : "";
        }
        String text = MpayCore.mallParamsText(base)
                + (localOnly
                        ? "\n注意：这是本机地址，只能这台手机用。"
                                + "先开启外网或配好固定域名，"
                                + "再复制一次给商城填。"
                        : "");
        if (UiKit.copyText(activity, "商城支付参数", text)) {
            showText("已复制，粘贴到商城支付通道", text);
        } else {
            showText("商城支付参数（长按复制）", text);
        }
    }

    private void showText(String title, String text) {
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton("知道了", null)
                .show();
    }

    private void openUrl(String url) {
        try {
            activity.startActivity(new android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url)));
        } catch (Exception e) {
            UiKit.toast(activity, "打不开浏览器，地址是：" + url);
        }
    }

    // ---- 6. traffic --------------------------------------------------------

    private void trafficCard() {
        LinearLayout card = itemCard(5);
        long nowMs = System.currentTimeMillis();
        CapabilityCore.Traffic t =
                VisitStats.rollingTraffic(activity, nowMs);
        CapabilityCore.Traffic events = CapabilityCore.traffic(
                HistoryLog.readLines(activity, HistoryCore.MAX_LINES),
                nowMs);
        t.channel24h = events.channel24h;
        t.anomaly24h = events.anomaly24h;
        body(card, "访问（外部访客打开页面，不含图片样式）：\n"
                + "近1小时 " + t.visits1h + " 次 · 近24小时 "
                + t.visits24h + " 次 · 近7天 " + t.visits7d + " 次"
                + "\n本机打开（不算外部访客）：近24小时 "
                + t.local24h + " 次 · 近7天 " + t.local7d + " 次"
                + "\n今日外部访问 "
                + VisitStats.todayExternal(activity)
                + " · 累计外部访问 "
                + VisitStats.totalExternal(activity)
                + "\n近24小时：通道事件 " + t.channel24h
                + " · 异常事件 " + t.anomaly24h
                + "\n近7天按分钟独立汇总保存，不受记录条数限制；"
                + "没有记录就显示 0。");
        action(card, "看监控趋势", nav::monitorRuntime);
    }

    // ---- 7. resource warnings ----------------------------------------------

    private void resourceCard() {
        LinearLayout card = itemCard(6);
        MonitorCore.Thresholds t =
                CapabilityRunner.thresholds(activity);
        MonitorCore.Sample now = MetricsStore.readNow(activity);
        List<String> warnings = MonitorCore.resourceWarnings(now, t);
        body(card, "预警线：内存 ≥" + t.memPct + "% · 剩余空间 <"
                + t.storageFreeMb + "MB · 本应用 CPU（占整机算力）≥" + t.cpuPct
                + "%。到线时通知+记历史（配了邮件告警会发邮件）。"
                + "\n当前：内存 " + pct(now.memPct) + " · 剩余 "
                + (now.storageFreeMb >= 0
                        ? now.storageFreeMb + "MB" : "暂不可用")
                + " · CPU " + pct(now.cpuPct)
                + (warnings.isEmpty() ? "\n现在没有资源预警。"
                        : "\n预警中：\n· "
                                + String.join("\n· ", warnings))
                + "\nCPU 是本应用进程占整机算力的比例"
                + "（不含 PHP/数据库子进程），和工作台同一口径。"
                + "\n超限自动保护：" + MonitorCore.limitLabel(
                        CapabilityRunner.limitMode(activity))
                + "。默认只提醒；选了暂停外网/停止服务器后，"
                + "连续两次检查（约 5 分钟一次）都超限才动作，"
                + "一次尖峰不会触发，动作后会通知你。"
                + "\nPHP 内存/上传等硬限制在站点 PHP 设置里改。");
        action(card, "调整预警线", this::thresholdDialog);
        action(card, "超限自动保护："
                + MonitorCore.limitLabel(
                        CapabilityRunner.limitMode(activity))
                + "（点按切换）", () -> {
            int next = (CapabilityRunner.limitMode(activity) + 1)
                    % 3;
            CapabilityRunner.saveLimitMode(activity, next);
            UiKit.toast(activity, "超限自动保护："
                    + MonitorCore.limitLabel(next));
            rebuild();
        });
    }

    private String pct(int v) {
        return v >= 0 ? v + "%" : "暂不可用";
    }

    private void thresholdDialog() {
        MonitorCore.Thresholds t =
                CapabilityRunner.thresholds(activity);
        LinearLayout box = dialogBox();
        EditText mem = input(box, "内存预警线 %（50~99）");
        mem.setText(String.valueOf(t.memPct));
        mem.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText free = input(box, "剩余空间预警线 MB");
        free.setText(String.valueOf(t.storageFreeMb));
        free.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText cpu = input(box, "CPU 预警线 %（占整机算力，10~100）");
        cpu.setText(String.valueOf(t.cpuPct));
        cpu.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(activity)
                .setTitle("资源预警线")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    AppState.prefs(activity).edit()
                            .putInt(CapabilityRunner.PREF_MEM_WARN,
                                    parseInt(mem.getText()
                                            .toString(), 90))
                            .putInt(CapabilityRunner.PREF_FREE_WARN,
                                    parseInt(free.getText()
                                            .toString(), 500))
                            .putInt(CapabilityRunner.PREF_CPU_WARN,
                                    parseInt(cpu.getText()
                                            .toString(), 80))
                            .apply();
                    UiKit.toast(activity, "预警线已保存。");
                    rebuild();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- 8. SMTP alerts ------------------------------------------------------

    private void smtpAlertCard() {
        LinearLayout card = itemCard(7);
        boolean on = AppState.safeBoolean(activity,
                CapabilityRunner.PREF_ALERT_ON, false);
        String to = AppState.safeString(activity,
                CapabilityRunner.PREF_ALERT_TO, "");
        SmtpCore.Config cfg = V2Manager.smtpConfig(activity);
        String smtpErr = SmtpCore.validate(cfg);
        body(card, "网站打不开、资源预警等异常时发邮件到你邮箱，"
                + "同类告警 30 分钟内只发一封。"
                + "\n发信邮箱（SMTP）："
                + (smtpErr == null ? "已配好" : "还没配好（"
                        + smtpErr + "）在监控→文件→发邮件里配")
                + "\n告警收件人：" + (to.isEmpty() ? "还没填" : to));
        switchRow(card, "开启邮件告警", on, checked ->
                AppState.prefs(activity).edit().putBoolean(
                        CapabilityRunner.PREF_ALERT_ON, checked)
                        .apply());
        LinearLayout row = UiKit.row(activity);
        Button config = UiKit.smallButton(activity, "填收件邮箱");
        config.setSingleLine(false);
        config.setOnClickListener(v -> {
            LinearLayout box = dialogBox();
            EditText toInput = input(box, "告警收件邮箱");
            toInput.setText(to);
            new AlertDialog.Builder(activity)
                    .setTitle("邮件告警收件人")
                    .setView(box)
                    .setPositiveButton("保存", (d, w) -> {
                        String addr = toInput.getText().toString()
                                .trim();
                        if (!SmtpCore.isValidEmail(addr)) {
                            UiKit.toast(activity,
                                    "收件邮箱格式不对。");
                            return;
                        }
                        AppState.prefs(activity).edit().putString(
                                CapabilityRunner.PREF_ALERT_TO, addr)
                                .apply();
                        UiKit.toast(activity, "收件邮箱已保存。");
                        rebuild();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });
        Button test = UiKit.smallButton(activity, "发一封测试告警");
        test.setSingleLine(false);
        test.setOnClickListener(v -> bg("测试告警邮件", () -> {
            // Bypass cooldown for the explicit test by clearing
            // the test-kind stamp first.
            AppState.prefs(activity).edit().remove(
                    "cap_alert_last_" + "测试告警".hashCode()).apply();
            return CapabilityRunner.maybeSmtpAlert(activity,
                    "测试告警", "这是一封测试告警邮件，"
                            + "收到说明邮件告警链路通了。");
        }));
        row.addView(config);
        row.addView(test);
        card.addView(row);
    }

    // ---- 9. security report ----------------------------------------------------

    private void securityCard() {
        LinearLayout card = itemCard(8);
        body(card, "一键跑全面只读检查，生成可复制的体检报告："
                + "风险等级、依据、操作建议。报告不含密码、密钥、"
                + "域名等隐私信息。");
        LinearLayout row = UiKit.row(activity);
        Button gen = UiKit.smallButton(activity, "生成体检报告");
        gen.setSingleLine(false);
        gen.setOnClickListener(v -> bg("安全体检报告", () -> {
            AiDiagCore.Snapshot snap = AiButlerUi.collect(activity);
            return CapabilityCore.securityReport(
                    AiDiagCore.localFindings(snap,
                            AiDiagCore.CAT_ALL),
                    System.currentTimeMillis());
        }));
        Button ai = UiKit.smallButton(activity, "去 AI 工作空间");
        ai.setSingleLine(false);
        ai.setOnClickListener(v -> nav.ai());
        row.addView(gen);
        row.addView(ai);
        card.addView(row);
    }

    // ---- 10. plugins --------------------------------------------------------------

    private void pluginCard() {
        LinearLayout card = itemCard(9);
        List<CapabilityCore.Plugin> plugins =
                CapabilityRunner.plugins(activity);
        StringBuilder sb = new StringBuilder();
        sb.append("插件必须带实际内容，装了就有效果：模板插件"
                + "可部署为新网站，主题插件真改外观，工具链接"
                + "真打开网址。没有内容的旧插件已自动停用。"
                + "要求执行代码的插件会被拒绝，代码插件规划中。");
        if (plugins.isEmpty()) {
            sb.append("\n还没有安装插件。");
        } else {
            for (CapabilityCore.Plugin p : plugins) {
                sb.append("\n· ").append(p.name).append(" v")
                        .append(p.version).append("（")
                        .append(CapabilityCore.pluginTypeLabel(
                                p.type)).append("）")
                        .append(p.enabled ? "（已启用）"
                                : "（已停用）");
                if (!p.description.isEmpty()) {
                    sb.append("\n  ").append(p.description);
                }
                sb.append("\n  ")
                        .append(CapabilityCore
                                .pluginEffectLine(p));
            }
        }
        body(card, sb.toString());
        // Enabled plugins get their real action right here.
        for (CapabilityCore.Plugin p : plugins) {
            if (!p.enabled
                    || CapabilityCore.pluginIsLegacy(p)) {
                continue;
            }
            final CapabilityCore.Plugin plugin = p;
            Button act = UiKit.smallButton(activity,
                    CapabilityCore.pluginActionLabel(plugin)
                            + "「" + plugin.name + "」");
            act.setSingleLine(false);
            act.setOnClickListener(v -> {
                try {
                    runPluginAction(plugin);
                } catch (Throwable e) {
                    failHint(plugin.name, e);
                }
            });
            card.addView(act);
        }
        LinearLayout row = UiKit.row(activity);
        Button install = UiKit.smallButton(activity, "安装插件");
        install.setSingleLine(false);
        install.setOnClickListener(v -> installPluginDialog());
        Button manage = UiKit.smallButton(activity, "管理插件");
        manage.setSingleLine(false);
        manage.setOnClickListener(v -> managePluginsDialog());
        row.addView(install);
        row.addView(manage);
        card.addView(row);
    }

    private void runPluginAction(CapabilityCore.Plugin plugin) {
        if ("tool-link".equals(plugin.type)) {
            try {
                activity.startActivity(new Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse(plugin.payload.trim())));
            } catch (Exception e) {
                UiKit.toast(activity,
                        "打不开这个工具链接，检查网址或浏览器。");
            }
            return;
        }
        if ("theme".equals(plugin.type)) {
            List<CapabilityCore.Plugin> plugins =
                    CapabilityRunner.plugins(activity);
            for (CapabilityCore.Plugin other : plugins) {
                if ("theme".equals(other.type)
                        && !other.id.equals(plugin.id)) {
                    other.enabled = false;
                }
            }
            CapabilityRunner.savePlugins(activity, plugins);
            CapabilityRunner.applyThemePlugin(activity, plugin);
            UiKit.toast(activity, "主题插件「" + plugin.name
                    + "」已应用。");
            activity.recreate();
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle("部署模板插件")
                .setMessage("会用「" + plugin.name
                        + "」新建一个网站并切换为当前网站，"
                        + "原网站和数据不会被覆盖。确定部署？")
                .setPositiveButton("部署", (d, w) ->
                        bg("部署模板插件", () ->
                                CapabilityRunner
                                        .deployPluginTemplate(
                                                activity, plugin)))
                .setNegativeButton("取消", null)
                .show();
    }

    private void installPluginDialog() {
        LinearLayout box = dialogBox();
        EditText manifest = input(box,
                "粘贴插件说明（三选一带实际内容）：\n"
                        + "工具链接：id=my-tool\nname=我的工具\n"
                        + "type=tool-link\nurl=https://example.com\n"
                        + "主题：type=theme\ntheme=dark\n"
                        + "accent=紫罗兰\n"
                        + "模板：type=template\nkind=php\n"
                        + "title=我的网站\nbody=首页文字");
        manifest.setSingleLine(false);
        manifest.setMinLines(6);
        new AlertDialog.Builder(activity)
                .setTitle("安装插件")
                .setView(box)
                .setPositiveButton("校验并安装", (d, w) -> {
                    CapabilityCore.Plugin p =
                            new CapabilityCore.Plugin();
                    String err = CapabilityCore
                            .validatePluginManifest(
                                    manifest.getText().toString(),
                                    p);
                    if (!err.isEmpty()) {
                        UiKit.toast(activity, err);
                        return;
                    }
                    List<CapabilityCore.Plugin> plugins =
                            CapabilityRunner.plugins(activity);
                    for (CapabilityCore.Plugin old : plugins) {
                        if (old.id.equals(p.id)) {
                            UiKit.toast(activity,
                                    "这个插件已经装过了，"
                                    + "先在管理插件里卸载再装。");
                            return;
                        }
                    }
                    p.enabled = true;
                    if ("theme".equals(p.type)) {
                        for (CapabilityCore.Plugin other
                                : plugins) {
                            if ("theme".equals(other.type)) {
                                other.enabled = false;
                            }
                        }
                    }
                    plugins.add(p);
                    CapabilityRunner.savePlugins(activity, plugins);
                    if ("theme".equals(p.type)) {
                        CapabilityRunner.applyThemePlugin(
                                activity, p);
                        UiKit.toast(activity, "主题插件「"
                                + p.name + "」已安装并应用。");
                        activity.recreate();
                        return;
                    }
                    UiKit.toast(activity, "插件「" + p.name
                            + "」已安装，在插件卡点「"
                            + CapabilityCore.pluginActionLabel(p)
                            + "」就能用。");
                    rebuild();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void managePluginsDialog() {
        List<CapabilityCore.Plugin> plugins =
                CapabilityRunner.plugins(activity);
        if (plugins.isEmpty()) {
            UiKit.toast(activity, "还没有插件，先安装一个。");
            return;
        }
        String[] labels = new String[plugins.size()];
        for (int i = 0; i < plugins.size(); i++) {
            CapabilityCore.Plugin p = plugins.get(i);
            labels[i] = p.name + "（"
                    + CapabilityCore.pluginTypeLabel(p.type)
                    + (CapabilityCore.pluginIsLegacy(p)
                            ? "，旧版无内容已停用"
                            : p.enabled ? "，已启用" : "，已停用")
                    + "）";
        }
        new AlertDialog.Builder(activity)
                .setTitle("管理插件")
                .setItems(labels, (d, which) -> {
                    CapabilityCore.Plugin p = plugins.get(which);
                    boolean legacy =
                            CapabilityCore.pluginIsLegacy(p);
                    String message = (p.description.isEmpty()
                            ? "" : p.description + "\n")
                            + CapabilityCore.pluginEffectLine(p);
                    AlertDialog.Builder b =
                            new AlertDialog.Builder(activity)
                            .setTitle(p.name)
                            .setMessage(message)
                            .setNeutralButton("卸载", (d2, w2) -> {
                                boolean wasEnabledTheme =
                                        p.enabled && "theme"
                                                .equals(p.type);
                                plugins.remove(which);
                                CapabilityRunner.savePlugins(
                                        activity, plugins);
                                UiKit.toast(activity,
                                        "插件已卸载。");
                                if (wasEnabledTheme
                                        && CapabilityRunner
                                                .themePluginRemoved(
                                                        activity, p,
                                                        enabledTheme(
                                                                plugins))) {
                                    activity.recreate();
                                } else {
                                    rebuild();
                                }
                            })
                            .setNegativeButton("取消", null);
                    if (!legacy) {
                        b.setPositiveButton(p.enabled
                                ? "停用" : "启用", (d2, w2) -> {
                            p.enabled = !p.enabled;
                            if (p.enabled && "theme"
                                    .equals(p.type)) {
                                for (CapabilityCore.Plugin
                                        other : plugins) {
                                    if (other != p && "theme"
                                            .equals(other.type)) {
                                        other.enabled = false;
                                    }
                                }
                            }
                            CapabilityRunner.savePlugins(
                                    activity, plugins);
                            if ("theme".equals(p.type)) {
                                if (p.enabled) {
                                    CapabilityRunner
                                            .applyThemePlugin(
                                                    activity, p);
                                    activity.recreate();
                                } else if (CapabilityRunner
                                        .themePluginRemoved(
                                                activity, p,
                                                enabledTheme(
                                                        plugins))) {
                                    activity.recreate();
                                } else {
                                    rebuild();
                                }
                            } else {
                                rebuild();
                            }
                        });
                    }
                    b.show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private CapabilityCore.Plugin enabledTheme(
            List<CapabilityCore.Plugin> plugins) {
        for (CapabilityCore.Plugin p : plugins) {
            if (p.enabled && "theme".equals(p.type)
                    && !CapabilityCore.pluginIsLegacy(p)) {
                return p;
            }
        }
        return null;
    }

    // ---- helpers -------------------------------------------------------------------

    private SiteStore store() {
        return new SiteStore(activity.getFilesDir(),
                AppState.phpRuntimeAvailable(activity),
                AppState.javaRuntimeAvailable(activity));
    }

    private Switch switchRow(LinearLayout card, String label,
                             boolean checked,
                             java.util.function.Consumer<Boolean> on) {
        Switch sw = new Switch(activity);
        sw.setText(label);
        sw.setTextSize(14);
        sw.setTextColor(UiKit.textPrimary(activity));
        sw.setChecked(checked);
        sw.setPadding(0, dp(10), 0, dp(4));
        UiKit.styleSwitch(activity, sw);
        card.addView(sw);
        sw.setOnCheckedChangeListener((v, c) -> on.accept(c));
        return sw;
    }

    private LinearLayout dialogBox() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        return box;
    }

    private EditText input(LinearLayout box, String hint) {
        EditText et = new EditText(activity);
        et.setHint(hint);
        et.setSingleLine(true);
        UiKit.styleInput(activity, et);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        et.setLayoutParams(lp);
        box.addView(et);
        return et;
    }

    private int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
