package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.phoneserver.app.core.CronCore;
import com.phoneserver.app.core.ErrorCore;
import com.phoneserver.app.core.PhpCgiCore;
import com.phoneserver.app.core.PhpVersionCore;
import com.phoneserver.app.core.RewriteCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteDiagCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.util.List;

/**
 * Per-site PHP settings card (站点页): visual php.ini editor, OPcache /
 * resident-pool switches, 伪静态 template + custom rules, scheduled
 * PHP script (cron), PHP error-log search/clear and in-APP phpinfo.
 * Settings persist in SiteConfig and apply on server restart.
 */
public final class PhpUi {

    private final Activity activity;
    private final SiteStore store;

    private EditText memoryEdit;
    private EditText uploadEdit;
    private EditText timeoutEdit;
    private Button timezoneBtn;
    private String timezone = "Asia/Shanghai";
    private Switch opcacheSwitch;
    private Switch poolSwitch;
    private Switch legacySwitch;
    private Button rewriteBtn;
    private String rewriteTemplate = "auto";
    private EditText customRewriteEdit;
    private EditText cronScriptEdit;
    private EditText cronIntervalEdit;
    private TextView diagText;
    private boolean loading;

    private static final String[] TIMEZONES = {
            "Asia/Shanghai", "Asia/Hong_Kong", "Asia/Taipei",
            "Asia/Singapore", "Asia/Tokyo", "UTC",
            "Europe/London", "America/New_York", "America/Los_Angeles"};
    private static final String[] TEMPLATES = {
            "auto", "none", "wordpress", "laravel", "thinkphp",
            "generic", "uri-php"};

    public PhpUi(Activity activity, SiteStore store) {
        this.activity = activity;
        this.store = store;
    }

    private int dp(int v) { return UiKit.dp(activity, v); }

    private EditText numberEdit(LinearLayout parent, String label,
                                String hint) {
        parent.addView(UiKit.label(activity, label, 14, false,
                UiKit.textMuted(activity)));
        EditText e = new EditText(activity);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setHint(hint);
        UiKit.styleInput(activity, e);
        parent.addView(e);
        return e;
    }

    private Switch addSwitch(LinearLayout parent, String text,
                             boolean checked) {
        Switch sw = new Switch(activity);
        sw.setText(text);
        sw.setChecked(checked);
        UiKit.styleSwitch(activity, sw);
        parent.addView(sw);
        return sw;
    }

    public void buildCard(LinearLayout root) {
        LinearLayout card = UiKit.card(activity, root, "PHP 设置（网站运行环境）");
        UiKit.help(activity, card, "sites-php-settings",
                "这些是这个站点专属的 PHP 配置，保存后重启服务器生效。"
                + "常驻进程池 + OPcache 开着时页面打开明显更快。"
                + "定时任务只在服务器运行时执行，结果写进「日志」页。"
                + "老站兼容模式会放宽 exec/system 等禁用函数，有安全风险，"
                + "只给可信老源码开。");
        diagText = UiKit.hint(activity, "");
        card.addView(diagText);

        memoryEdit = numberEdit(card, "PHP 内存上限（MB，64–1024）", "256");
        uploadEdit = numberEdit(card, "单文件上传上限（MB，1–256）", "32");
        timeoutEdit = numberEdit(card, "PHP 执行超时（秒，5–600）", "60");

        card.addView(UiKit.label(activity, "时区", 14, false,
                UiKit.textMuted(activity)));
        timezoneBtn = UiKit.smallButton(activity, timezone);
        timezoneBtn.setOnClickListener(v -> new AlertDialog.Builder(activity)
                .setTitle("选择时区")
                .setItems(TIMEZONES, (d, which) -> {
                    timezone = TIMEZONES[which];
                    timezoneBtn.setText(timezone);
                })
                .show());
        card.addView(timezoneBtn);

        opcacheSwitch = addSwitch(card,
                "OPcache 加速（缓存编译后的 PHP，强烈建议开）", true);
        poolSwitch = addSwitch(card,
                "常驻进程池（PHP 进程常驻内存，打开页面不用冷启动）", true);
        legacySwitch = addSwitch(card,
                "老站兼容模式（放宽 exec/system 等禁用函数，有安全风险）",
                false);
        legacySwitch.setOnCheckedChangeListener((v, checked) -> {
            if (checked && !loading) {
                new AlertDialog.Builder(activity)
                        .setTitle("确认开启老站兼容模式？")
                        .setMessage("开启后 PHP 代码可以执行系统命令"
                                + "（exec/system/shell_exec 等）。"
                                + "如果源码被攻破，攻击者能借此控制手机上的"
                                + "这个 APP 数据。只有老站点确实依赖这些函数、"
                                + "且源码来源可信时才开。开外网时尤其危险。")
                        .setNegativeButton("不开", (d, w) -> {
                            loading = true;
                            legacySwitch.setChecked(false);
                            loading = false;
                        })
                        .setPositiveButton("我知道风险，开启", null)
                        .show();
            }
        });

        card.addView(UiKit.label(activity, "伪静态规则", 14, false,
                UiKit.textMuted(activity)));
        rewriteBtn = UiKit.smallButton(activity,
                RewriteCore.templateLabel(rewriteTemplate));
        rewriteBtn.setOnClickListener(v -> {
            String[] labels = new String[TEMPLATES.length];
            for (int i = 0; i < TEMPLATES.length; i++) {
                labels[i] = RewriteCore.templateLabel(TEMPLATES[i]);
            }
            new AlertDialog.Builder(activity)
                    .setTitle("选择伪静态模板")
                    .setItems(labels, (d, which) -> {
                        rewriteTemplate = TEMPLATES[which];
                        rewriteBtn.setText(
                                RewriteCore.templateLabel(rewriteTemplate));
                    })
                    .show();
        });
        card.addView(rewriteBtn);
        card.addView(UiKit.label(activity,
                "自定义伪静态规则（.htaccess 写法，填了就覆盖上面的模板；留空不用）",
                14, false, UiKit.textMuted(activity)));
        customRewriteEdit = new EditText(activity);
        customRewriteEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        customRewriteEdit.setMinLines(3);
        customRewriteEdit.setHint("RewriteEngine On\n"
                + "RewriteCond %{REQUEST_FILENAME} !-f\n"
                + "RewriteRule ^(.*)$ index.php/$1 [QSA,L]");
        UiKit.styleInput(activity, customRewriteEdit);
        card.addView(customRewriteEdit);

        card.addView(UiKit.label(activity,
                "定时任务：脚本路径（留空关闭，比如 cron.php）",
                14, false, UiKit.textMuted(activity)));
        cronScriptEdit = new EditText(activity);
        cronScriptEdit.setHint("比如 cron.php 或 task/run.php");
        UiKit.styleInput(activity, cronScriptEdit);
        card.addView(cronScriptEdit);
        cronIntervalEdit = numberEdit(card,
                "定时任务间隔（分钟，0=关闭；60=每小时，1440=每天）", "0");
        Button saveBtn = UiKit.bigButton(activity, "保存 PHP 设置",
                Color.parseColor("#1565C0"));
        saveBtn.setOnClickListener(v -> save());
        card.addView(saveBtn);

        LinearLayout row = UiKit.row(activity);
        Button logBtn = UiKit.smallButton(activity, "PHP 错误日志");
        logBtn.setOnClickListener(v -> showErrorLog());
        Button infoBtn = UiKit.smallButton(activity, "phpinfo");
        infoBtn.setOnClickListener(v -> showPhpInfo());
        Button extBtn = UiKit.smallButton(activity, "扩展清单");
        extBtn.setOnClickListener(v -> showExtensions());
        row.addView(logBtn);
        row.addView(infoBtn);
        row.addView(extBtn);
        card.addView(row);
    }

    public void load() {
        if (memoryEdit == null) return;
        loading = true;
        try {
            SiteStore.Site site = store.loadSite(AppState.currentSiteId(activity));
            if (site == null) {
                diagText.setText("还没有当前站点。");
                return;
            }
            SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
            memoryEdit.setText(String.valueOf(cfg.phpMemoryMb));
            uploadEdit.setText(String.valueOf(cfg.phpUploadMb));
            timeoutEdit.setText(String.valueOf(cfg.phpTimeoutSec));
            timezone = cfg.phpTimezone;
            timezoneBtn.setText(timezone);
            opcacheSwitch.setChecked(cfg.phpOpcache);
            poolSwitch.setChecked(cfg.phpPool);
            legacySwitch.setChecked(cfg.legacyCompat);
            rewriteTemplate = cfg.rewriteTemplate;
            rewriteBtn.setText(RewriteCore.templateLabel(rewriteTemplate));
            customRewriteEdit.setText(cfg.customRewrites);
            cronScriptEdit.setText(cfg.cronScript);
            cronIntervalEdit.setText(String.valueOf(cfg.cronIntervalMin));
            String diag = SiteDiagCore.diagnose(site.filesDir).summary();
            diagText.setText(diag.isEmpty()
                    ? "站点诊断：没发现安装/数据库方面的明显问题。" : diag);
        } finally {
            loading = false;
        }
    }

    private int parseInt(EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception ex) {
            return def;
        }
    }

    private void save() {
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(activity));
        if (site == null) {
            UiKit.toast(activity, "还没有站点");
            return;
        }
        String cron = cronScriptEdit.getText().toString();
        String cronErr = CronCore.validateScript(cron);
        if (cronErr != null) {
            UiKit.toast(activity, cronErr);
            return;
        }
        String custom = customRewriteEdit.getText().toString();
        RewriteCore.Rules parsed = RewriteCore.parse(custom);
        SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
        cfg.phpMemoryMb = parseInt(memoryEdit, 256);
        cfg.phpUploadMb = parseInt(uploadEdit, 32);
        cfg.phpTimeoutSec = parseInt(timeoutEdit, 60);
        cfg.phpTimezone = timezone;
        cfg.phpOpcache = opcacheSwitch.isChecked();
        cfg.phpPool = poolSwitch.isChecked();
        cfg.legacyCompat = legacySwitch.isChecked();
        cfg.rewriteTemplate = rewriteTemplate; cfg.adaptMode="manual";
        cfg.customRewrites = custom;
        cfg.cronScript = CronCore.normalizeScript(cron);
        cfg.cronIntervalMin = parseInt(cronIntervalEdit, 0);
        try {
            cfg.save(store.siteDirOf(site));
        } catch (Exception e) {
            UiKit.toast(activity, ErrorCore.plain("保存失败", e));
            return;
        }
        load(); // reflect clamped values
        String msg = ServerService.isRunning()
                ? "PHP 设置已保存，点「重启服务器」生效"
                : "PHP 设置已保存";
        if (!custom.trim().isEmpty()) {
            msg += "（自定义规则 " + parsed.rules.size() + " 条）";
        }
        UiKit.toast(activity, msg);
    }

    private void showErrorLog() {
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(activity));
        if (site == null) {
            UiKit.toast(activity, "还没有当前站点");
            return;
        }
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        EditText search = new EditText(activity);
        search.setHint("输入关键字搜索，比如 Fatal");
        UiKit.styleInput(activity, search);
        box.addView(search);
        TextView tv = new TextView(activity);
        tv.setTextSize(12.5f);
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(activity);
        sv.addView(tv);
        box.addView(sv);
        Runnable refresh = () -> {
            List<String> lines = PhpCgiCore.searchErrorLog(site.dataDir,
                    search.getText().toString(), 200);
            tv.setText(lines.isEmpty()
                    ? "没有匹配的 PHP 错误记录。"
                    : String.join("\n", lines));
        };
        refresh.run();
        new AlertDialog.Builder(activity)
                .setTitle("PHP 错误日志（"
                        + HttpServerCoreHuman.size(
                                PhpCgiCore.errorLogSize(site.dataDir)) + "）")
                .setView(box)
                .setNeutralButton("清空日志", (d, w) -> {
                    boolean ok = PhpCgiCore.clearErrorLog(site.dataDir);
                    UiKit.toast(activity, ok ? "PHP 错误日志已清空"
                            : "清空失败");
                })
                .setNegativeButton("搜索", (d, w) -> {
                    // Reopen with the same dialog content refreshed.
                    refresh.run();
                    showErrorLogWith(site, search.getText().toString());
                })
                .setPositiveButton("知道了", null)
                .show();
    }

    private void showErrorLogWith(SiteStore.Site site, String keyword) {
        List<String> lines = PhpCgiCore.searchErrorLog(site.dataDir,
                keyword, 200);
        TextView tv = new TextView(activity);
        tv.setText(lines.isEmpty() ? "没有匹配「" + keyword + "」的记录。"
                : String.join("\n", lines));
        tv.setTextSize(12.5f);
        tv.setPadding(dp(20), dp(12), dp(20), dp(12));
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(activity);
        sv.addView(tv);
        new AlertDialog.Builder(activity)
                .setTitle("PHP 错误日志搜索：" + keyword)
                .setView(sv)
                .setPositiveButton("知道了", null)
                .show();
    }

    /** PHP version + binary for the current site (audit fix #6:
        phpinfo/extensions must follow the site, not always 8.3). */
    private PhpVersionCore.Version sitePhpVersion(SiteStore.Site site) {
        if (site == null) return PhpVersionCore.byId(PhpVersionCore.DEFAULT_ID);
        SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
        return PhpVersionCore.byId(cfg.phpVersion);
    }

    private void showPhpInfo() {
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(activity));
        PhpVersionCore.Version ver = sitePhpVersion(site);
        File bin = V2Manager.phpBinary(activity, ver.id);
        if (bin == null || !bin.isFile()) {
            UiKit.toast(activity, "这台手机没有 PHP " + ver.full + " 运行组件");
            return;
        }
        UiKit.toast(activity, "正在生成 phpinfo…");
        Thread t = new Thread(() -> {
            File ini = site == null ? null
                    : new File(store.siteDirOf(site), "php.ini");
            String head = "当前站点 PHP " + ver.full
                    + (site == null ? "（默认版）" : "（" + site.name + "）")
                    + "\n\n";
            String text = head + PhpCgiCore.phpInfoText(bin, ini);
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed() || activity.isFinishing()) return;
                TextView tv = new TextView(activity);
                tv.setText(text);
                tv.setTextSize(11.5f);
                tv.setPadding(dp(16), dp(10), dp(16), dp(10));
                tv.setTextIsSelectable(true);
                ScrollView sv = new ScrollView(activity);
                sv.addView(tv);
                new AlertDialog.Builder(activity)
                        .setTitle("phpinfo · PHP " + ver.full
                                + "（只在 APP 内显示）")
                        .setView(sv)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "phpinfo");
        t.setDaemon(true);
        t.start();
    }

    private void showExtensions() {
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(activity));
        PhpVersionCore.Version ver = sitePhpVersion(site);
        File bin = V2Manager.phpBinary(activity, ver.id);
        if (bin == null || !bin.isFile()) {
            UiKit.toast(activity, "这台手机没有 PHP " + ver.full + " 运行组件");
            return;
        }
        UiKit.toast(activity, "正在读取扩展清单…");
        Thread t = new Thread(() -> {
            File ini = site == null ? null
                    : new File(store.siteDirOf(site), "php.ini");
            String text = "当前站点 PHP " + ver.full
                    + (site == null ? "（默认版）" : "（" + site.name + "）")
                    + "\n以下为该版本实际运行 -m 的结果：\n\n"
                    + PhpCgiCore.phpModulesText(bin, ini);
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed() || activity.isFinishing()) return;
                TextView tv = new TextView(activity);
                tv.setText(text);
                tv.setTextSize(13f);
                tv.setPadding(dp(20), dp(12), dp(20), dp(12));
                tv.setTextIsSelectable(true);
                ScrollView sv = new ScrollView(activity);
                sv.addView(tv);
                new AlertDialog.Builder(activity)
                        .setTitle("PHP " + ver.full + " 扩展清单")
                        .setView(sv)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "php-extensions");
        t.setDaemon(true);
        t.start();
    }

    /** Tiny local size formatter (avoids exposing core internals). */
    private static final class HttpServerCoreHuman {
        static String size(long bytes) {
            if (bytes < 1024) return bytes + " B";
            if (bytes < 1024 * 1024) {
                return String.format(java.util.Locale.ROOT, "%.1f KB",
                        bytes / 1024.0);
            }
            return String.format(java.util.Locale.ROOT, "%.1f MB",
                    bytes / 1048576.0);
        }
    }
}
