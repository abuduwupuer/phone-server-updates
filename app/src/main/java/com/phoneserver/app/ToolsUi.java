package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.phoneserver.app.core.ComposerCore;
import com.phoneserver.app.core.ErrorCore;
import com.phoneserver.app.core.EditorCore;
import com.phoneserver.app.core.EngineConfigCore;
import com.phoneserver.app.core.MariaDbCore;
import com.phoneserver.app.core.MultiSiteCore;
import com.phoneserver.app.core.PhpVersionCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.SmtpCore;
import com.phoneserver.app.core.WebAdminCore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 「工具」tab (v2.0): MariaDB server, PHP version picker, engine switch,
 * FTP, code editor, Composer console, SMTP mail, loopback Web admin
 * and multi-site ports. Every blocking action runs on a background
 * thread with a timeout-bounded progress dialog.
 */
public final class ToolsUi {

    public interface FileActions {
        void pickSqlFile(ToolsUi ui, String database);
    }

    private final Activity activity;
    private final SiteStore store;
    private final FileActions fileActions;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private TextView mariaStatus;
    private TextView engineStatus;
    private TextView ftpStatus;
    private TextView webAdminStatus;
    private TextView siteInfo;
    private EditText multiPortInput;
    private EditText multiDomainInput;
    private TextView multiStatus;
    private String multiSiteId = "";
    private TextView javaStatus;
    private final List<Button> javaMirrorChips = new ArrayList<>();
    private final List<Button> phpChips = new ArrayList<>();
    private final List<Button> engineChips = new ArrayList<>();

    public ToolsUi(Activity activity, SiteStore store, FileActions fileActions) {
        this.activity = activity;
        this.store = store;
        this.fileActions = fileActions;
    }

    private SiteStore.Site currentSite() {
        return store.loadSite(AppState.currentSiteId(activity));
    }

    private boolean alive() {
        return !activity.isDestroyed() && !activity.isFinishing();
    }

    private void toast(String msg) {
        try {
            if (alive()) {
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
            }
        } catch (Throwable ignored) { }
    }

    private interface BgWork { String run() throws Exception; }

    /** Run blocking work with a cancellable-looking progress dialog. */
    private void bg(String title, BgWork work) {
        if (!alive()) return;
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage("正在处理，请稍等…（最长几分钟，超时会自动停）")
                .setCancelable(false)
                .create();
        dialog.show();
        new Thread(() -> {
            String result;
            try {
                result = work.run();
            } catch (Throwable e) {
                result = ErrorCore.plain("失败",
                        e instanceof Exception ? (Exception) e
                                : new Exception(e));
            }
            String shown = result;
            handler.post(() -> {
                try {
                    if (dialog.isShowing()) dialog.dismiss();
                } catch (Throwable ignored) { }
                if (!alive()) return;
                if (shown != null && !shown.isEmpty()) showText(title, shown);
                refresh();
            });
        }, "tools-bg").start();
    }

    private void showText(String title, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setPadding(UiKit.dp(activity, 20), UiKit.dp(activity, 12),
                UiKit.dp(activity, 20), UiKit.dp(activity, 12));
        tv.setTextColor(UiKit.textPrimary(activity));
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(activity);
        sv.addView(tv);
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("知道了", null)
                .show();
    }

    private EditText input(String hint, String value, boolean password) {
        return input(hint, value, password, null);
    }

    private EditText input(String hint, String value, boolean password,
                           String secretKey) {
        EditText et = new EditText(activity);
        et.setHint(hint);
        if (value != null) et.setText(value);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        UiKit.styleInput(activity, et);
        if (password) UiKit.addSecretEye(activity, et,
                secretKey == null ? null
                        : () -> SecureStore.get(activity, secretKey));
        return et;
    }

    public View build() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        // ---- MariaDB ----
        LinearLayout maria = UiKit.card(activity, root, "数据库（MySQL，网站存数据的地方）");
        mariaStatus = UiKit.hint(activity, "");
        maria.addView(mariaStatus);
        UiKit.help(activity, maria, "tools-maria",
                "手机里直接跑 MySQL 兼容数据库（MariaDB 10.11），PHP 用 127.0.0.1:3306 连接。"
                + "只监听本机，外网访问不了数据库本身。首次启动要初始化约半分钟。");
        LinearLayout mariaRow = UiKit.row(activity);
        Button mariaToggle = UiKit.smallButton(activity, "启动/停止数据库");
        mariaToggle.setOnClickListener(v -> bg("MariaDB", () -> {
            if (V2Manager.mariaRunning()) {
                V2Manager.stopMaria(activity);
                return "MariaDB 已停止。";
            }
            String err = V2Manager.startMaria(activity);
            return err != null ? err
                    : "MariaDB 已启动。PHP 连接：主机 127.0.0.1，端口 3306。";
        }));
        Button mariaCreate = UiKit.smallButton(activity, "一键建库建用户");
        mariaCreate.setOnClickListener(v -> promptCreateDatabase());
        Button mariaSql = UiKit.smallButton(activity, "执行 SQL / 看表");
        mariaSql.setOnClickListener(v -> promptMariaSql());
        mariaRow.addView(mariaToggle);
        mariaRow.addView(mariaCreate);
        mariaRow.addView(mariaSql);
        maria.addView(mariaRow);
        LinearLayout mariaRow2 = UiKit.row(activity);
        Button mariaImport = UiKit.smallButton(activity, "导入 .sql 文件");
        mariaImport.setOnClickListener(v -> promptImportSql());
        Button mariaRoot = UiKit.smallButton(activity, "查看 root 密码");
        mariaRoot.setOnClickListener(v -> {
            String pw = V2Manager.mariaRootPassword(activity);
            showText("MariaDB root 密码", pw.isEmpty()
                    ? "还没初始化，启动一次数据库后自动生成。"
                    : "root 密码：" + pw + "\n\n只在本机能连，别发给别人。");
        });
        Button mariaDbs = UiKit.smallButton(activity, "查看所有库");
        mariaDbs.setOnClickListener(v -> bg("数据库列表", () -> {
            if (!V2Manager.mariaRunning()) return "先启动数据库。";
            return V2Manager.mariaQuery(activity, "SHOW DATABASES;");
        }));
        mariaRow2.addView(mariaImport);
        mariaRow2.addView(mariaRoot);
        mariaRow2.addView(mariaDbs);
        maria.addView(mariaRow2);

        // ---- PHP version + engine ----
        LinearLayout phpCard = UiKit.card(activity, root, "PHP 版本（网站运行环境）");
        siteInfo = UiKit.hint(activity, "");
        phpCard.addView(siteInfo);
        LinearLayout phpRow = UiKit.row(activity);
        for (PhpVersionCore.Version ver : PhpVersionCore.VERSIONS) {
            Button chip = UiKit.smallButton(activity,
                    PhpVersionCore.DEFAULT_ID.equals(ver.id)
                            ? ver.id + " 默认" : ver.id);
            chip.setOnClickListener(v -> selectPhpVersion(ver.id));
            phpChips.add(chip);
            phpRow.addView(chip);
        }
        phpCard.addView(phpRow);
        UiKit.help(activity, phpCard, "tools-php-version",
                "默认 PHP 8.3（8.0 以上），新站自动用 8.3；老源码跑不了时才切 7.4/7.3。切换后重启服务器生效。"
                + "旧版本为兼容老源码保留、不删除：7.3/7.4 已停止安全更新（EOL），"
                + "只建议临时跑老源码，不要长期开外网。");

        // ---- Java (v2.3) ----
        LinearLayout javaCard = UiKit.card(activity, root, "Java 网站（Spring 等）");
        javaStatus = UiKit.hint(activity, "");
        javaCard.addView(javaStatus);
        LinearLayout javaMirrorRow = UiKit.row(activity);
        String[][] mirrors = {
                {"aliyun", "阿里云源"}, {"official", "官方源"},
                {"tencent", "腾讯源"}, {"huawei", "华为源"}};
        for (String[] m : mirrors) {
            Button chip = UiKit.smallButton(activity, m[1]);
            chip.setOnClickListener(v -> selectJavaMirror(m[0]));
            javaMirrorChips.add(chip);
            javaMirrorRow.addView(chip);
        }
        javaCard.addView(javaMirrorRow);
        LinearLayout javaRow = UiKit.row(activity);
        Button javaRebuild = UiKit.smallButton(activity, "重新构建");
        javaRebuild.setOnClickListener(v -> {
            SiteStore.Site site = currentSite();
            if (site == null) { toast("还没有站点。"); return; }
            try {
                site.dataDir.mkdirs();
                java.nio.file.Files.write(
                        new File(site.dataDir, "java-rebuild.flag").toPath(),
                        new byte[0]);
            } catch (Exception ignored) { }
            toast("已标记重新构建，重启服务器后开始。");
        });
        Button javaLog = UiKit.smallButton(activity, "看 Java 记录");
        javaLog.setOnClickListener(v -> {
            SiteStore.Site site = currentSite();
            if (site == null) { toast("还没有站点。"); return; }
            String log = JavaManager.logTail(activity, site);
            showText("Java 记录", log.isEmpty()
                    ? "还没有记录。启动 Java 网站后这里会显示构建和运行记录。"
                    : log);
        });
        Button javaArgs = UiKit.smallButton(activity, "构建/启动参数");
        javaArgs.setOnClickListener(v -> promptJavaArgs());
        javaRow.addView(javaRebuild);
        javaRow.addView(javaLog);
        javaRow.addView(javaArgs);
        javaCard.addView(javaRow);
        UiKit.help(activity, javaCard, "tools-java",
                "内置 OpenJDK 17、Maven 和 Redis 兼容缓存。上传 Java 源码 zip 后点启动，"
                + "APP 自动构建、建数据库、导 SQL、启动并给网址。第一次构建要下载依赖，"
                + "可能几分钟到几十分钟，保持联网插电；国内网络选阿里云源更快。"
                + "Gradle 项目需要自带 gradlew。前端页面（Vue 等）需要已构建好的 dist，"
                + "或单独上传静态部分。");

        LinearLayout engineCard = UiKit.card(activity, root, "打开网站的方式（服务器引擎）");
        engineStatus = UiKit.hint(activity, "");
        engineCard.addView(engineStatus);
        LinearLayout engineRow = UiKit.row(activity);
        String[][] engines = {
                {EngineConfigCore.BUILTIN, "自研"},
                {EngineConfigCore.NGINX, "Nginx"}};
        for (String[] e : engines) {
            Button chip = UiKit.smallButton(activity, e[1]);
            chip.setOnClickListener(v -> {
                V2Manager.setEngine(activity, e[0]);
                toast("引擎已切到" + EngineConfigCore.label(e[0])
                        + "，重启服务器生效。");
                refresh();
            });
            engineChips.add(chip);
            engineRow.addView(chip);
        }
        engineCard.addView(engineRow);
        LinearLayout engineRow2 = UiKit.row(activity);
        Button engineConfig = UiKit.smallButton(activity, "高级：编辑引擎配置");
        engineConfig.setOnClickListener(v -> promptEngineConfig());
        Button engineReset = UiKit.smallButton(activity, "恢复默认配置");
        engineReset.setOnClickListener(v -> {
            String eng = V2Manager.engine(activity);
            AppState.prefs(activity).edit()
                    .remove("engineConfig_" + eng).apply();
            toast("已恢复" + EngineConfigCore.label(eng) + "默认配置。");
        });
        engineRow2.addView(engineConfig);
        engineRow2.addView(engineReset);
        engineCard.addView(engineRow2);
        UiKit.help(activity, engineCard, "tools-engine",
                "自研引擎最稳、带全部中文诊断；Nginx 是原版服务器，"
                + "兼容性更全。Nginx 会带上和自研引擎相同的访问密码"
                + "（用户名填 user 或 admin）、仅本机、站点设置、数据库"
                + "环境变量和 MPay 收银台；带不上的情况（自定义配置又开"
                + "了保护、自定义伪静态规则）会自动回退自研引擎并在运行"
                + "记录写明原因，不会裸奔。引擎启动失败也会自动回退自研"
                + "引擎，不会打不开站。"
                + "旧引擎 Lighttpd/Apache 已移除（安装包里没有它们的"
                + "组件）；以前选过它们的站点会自动改用自研引擎启动，"
                + "网站数据不动，运行记录里会写明。");

        // ---- FTP ----
        LinearLayout ftpCard = UiKit.card(activity, root, "传文件（FTP）");
        ftpStatus = UiKit.hint(activity, "");
        ftpCard.addView(ftpStatus);
        UiKit.riskHelp(activity, ftpCard, "tools-ftp",
                "FTP 是明文传输，不用记得关。",
                "电脑上用 FileZilla 等 FTP 软件连接手机局域网地址和下面"
                + "的端口，根目录是当前站点文件。账号密码加密保存；"
                + "只读模式只能下载。明文传输意味着同一网络里可能被窃听，"
                + "传完就关，不要在公共 Wi-Fi 下开。");
        EditText ftpUser = input("FTP 账号", AppState.safeString(activity, "ftpUser", "ftp"), false);
        EditText ftpPass = input("FTP 密码（点右眼显示已保存的）", "", true, SecureStore.FTP_PASSWORD);
        EditText ftpPort = input("端口（默认 2121）",
                String.valueOf(AppState.safeInt(activity, "ftpPort", 2121)),
                false);
        ftpPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        Switch ftpReadOnly = new Switch(activity);
        ftpReadOnly.setText("只读模式（只能下载，不能上传/删除）");
        ftpReadOnly.setChecked(AppState.safeBoolean(activity, "ftpReadOnly", false));
        UiKit.styleSwitch(activity, ftpReadOnly);
        ftpCard.addView(ftpUser);
        ftpCard.addView(ftpPass);
        ftpCard.addView(ftpPort);
        ftpCard.addView(ftpReadOnly);
        LinearLayout ftpRow = UiKit.row(activity);
        Button ftpSave = UiKit.smallButton(activity, "保存 FTP 设置");
        ftpSave.setOnClickListener(v -> {
            int port = parsePort(ftpPort.getText().toString(), 2121);
            AppState.prefs(activity).edit()
                    .putString("ftpUser", ftpUser.getText().toString().trim())
                    .putInt("ftpPort", port)
                    .putBoolean("ftpReadOnly", ftpReadOnly.isChecked())
                    .apply();
            String pw = ftpPass.getText().toString();
            if (!pw.isEmpty()) {
                SecureStore.put(activity, SecureStore.FTP_PASSWORD, pw);
                ftpPass.setText("");
            }
            toast("FTP 设置已保存。");
            refresh();
        });
        Button ftpToggle = UiKit.smallButton(activity, "开启/关闭 FTP");
        ftpToggle.setOnClickListener(v -> bg("FTP", () -> {
            if (V2Manager.ftpRunning()) {
                V2Manager.stopFtp();
                return "FTP 已关闭。";
            }
            SiteStore.Site site = currentSite();
            if (site == null) return "还没有站点。";
            String err = V2Manager.startFtp(activity, site.filesDir);
            if (err != null) return err;
            String lan = AppState.lanIp();
            return "FTP 已开启。电脑上用 FileZilla 连接：\n主机 "
                    + (lan == null ? "手机局域网IP" : lan)
                    + "，端口 " + AppState.safeInt(activity, "ftpPort", 2121)
                    + "，账号 " + AppState.safeString(activity, "ftpUser", "ftp")
                    + "。\n根目录是当前站点文件。明文传输，不用记得关。";
        }));
        ftpRow.addView(ftpSave);
        ftpRow.addView(ftpToggle);
        ftpCard.addView(ftpRow);

        // ---- Editor ----
        LinearLayout editorCard = UiKit.card(activity, root, "代码编辑器");
        UiKit.help(activity, editorCard, "tools-editor",
                "直接在 APP 里改当前站点的文件：语法高亮、查找替换、保存前自动备份。");
        LinearLayout editorRow = UiKit.row(activity);
        Button openEditor = UiKit.smallButton(activity, "打开文件列表");
        openEditor.setOnClickListener(v -> showFileList(""));
        Button newFile = UiKit.smallButton(activity, "新建文件");
        newFile.setOnClickListener(v -> promptNewFile());
        editorRow.addView(openEditor);
        editorRow.addView(newFile);
        editorCard.addView(editorRow);

        // ---- Composer ----
        LinearLayout composerCard = UiKit.card(activity, root, "配套文件安装（Composer）");
        UiKit.help(activity, composerCard, "tools-composer",
                "PHP 依赖管理。站点缺 vendor 时点「安装依赖」；需要联网下载包。");
        EditText composerCmd = input("命令，比如 install / require 包名 / update",
                "", false);
        composerCard.addView(composerCmd);
        LinearLayout composerRow = UiKit.row(activity);
        Button composerInstall = UiKit.smallButton(activity, "安装依赖");
        composerInstall.setOnClickListener(v -> runComposerUi("install"));
        Button composerRun = UiKit.smallButton(activity, "运行命令");
        composerRun.setOnClickListener(v ->
                runComposerUi(composerCmd.getText().toString().trim()));
        Button composerCheck = UiKit.smallButton(activity, "检测依赖状态");
        composerCheck.setOnClickListener(v -> {
            SiteStore.Site site = currentSite();
            if (site == null) { toast("还没有站点。"); return; }
            showText("Composer 依赖状态",
                    ComposerCore.inspect(site.filesDir).summary());
        });
        composerRow.addView(composerInstall);
        composerRow.addView(composerRun);
        composerRow.addView(composerCheck);
        composerCard.addView(composerRow);

        // ---- SMTP ----
        LinearLayout mailCard = UiKit.card(activity, root, "发邮件（SMTP）");
        UiKit.help(activity, mailCard, "tools-mail",
                "填你的邮箱 SMTP 服务器和授权码（不是登录密码，QQ/163 "
                + "邮箱要在网页版设置里生成授权码）。保存后重启服务器，"
                + "PHP 的 mail() 就能发信；先点「发送测试邮件」确认能通。"
                + "端口 465 用 SSL、587 用 STARTTLS，会按端口自动选。");
        EditText smtpHost = input("SMTP 服务器，比如 smtp.qq.com",
                AppState.safeString(activity, "smtpHost", ""), false);
        EditText smtpPort = input("端口（465 SSL / 587 STARTTLS / 25 明文）",
                String.valueOf(AppState.safeInt(activity, "smtpPort", 0)),
                false);
        smtpPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText smtpUser = input("邮箱账号",
                AppState.safeString(activity, "smtpUser", ""), false);
        EditText smtpPass = input("授权码/密码（点右眼显示已保存的）", "", true, SecureStore.SMTP_PASSWORD);
        EditText smtpFrom = input("发件人邮箱（可空，默认同账号）",
                AppState.safeString(activity, "smtpFrom", ""), false);
        mailCard.addView(smtpHost);
        mailCard.addView(smtpPort);
        mailCard.addView(smtpUser);
        mailCard.addView(smtpPass);
        mailCard.addView(smtpFrom);
        LinearLayout mailRow = UiKit.row(activity);
        Button mailSave = UiKit.smallButton(activity, "保存邮件设置");
        mailSave.setOnClickListener(v -> {
            int port = parsePort(smtpPort.getText().toString(), 0);
            String security = port == 465 ? "SSL"
                    : port == 25 ? "NONE" : "STARTTLS";
            AppState.prefs(activity).edit()
                    .putString("smtpHost", smtpHost.getText().toString().trim())
                    .putInt("smtpPort", port)
                    .putString("smtpSecurity", security)
                    .putString("smtpUser", smtpUser.getText().toString().trim())
                    .putString("smtpFrom", smtpFrom.getText().toString().trim())
                    .apply();
            String pw = smtpPass.getText().toString();
            if (!pw.isEmpty()) {
                SecureStore.put(activity, SecureStore.SMTP_PASSWORD, pw);
                smtpPass.setText("");
            }
            V2Manager.prepareMsmtp(activity);
            toast("邮件设置已保存（加密方式按端口自动选：" + security
                    + "）。重启服务器后 PHP mail() 生效。");
        });
        Button mailTest = UiKit.smallButton(activity, "发送测试邮件");
        mailTest.setOnClickListener(v -> {
            EditText to = input("收件邮箱", smtpUser.getText().toString(), false);
            new AlertDialog.Builder(activity)
                    .setTitle("发送测试邮件")
                    .setView(to)
                    .setPositiveButton("发送", (d, w) -> bg("测试邮件", () -> {
                        SmtpCore.Result r = SmtpCore.sendTest(
                                V2Manager.smtpConfig(activity),
                                to.getText().toString().trim());
                        return r.message;
                    }))
                    .setNegativeButton("取消", null)
                    .show();
        });
        mailRow.addView(mailSave);
        mailRow.addView(mailTest);
        mailCard.addView(mailRow);

        // ---- Web admin ----
        LinearLayout webCard = UiKit.card(activity, root, "浏览器管理页");
        webAdminStatus = UiKit.hint(activity, "");
        webCard.addView(webAdminStatus);
        UiKit.help(activity, webCard, "tools-web-admin",
                "浏览器打开的本机管理页，只限这台手机（127.0.0.1），需要管理令牌登录。");
        LinearLayout webRow = UiKit.row(activity);
        Button webToggle = UiKit.smallButton(activity, "开启/关闭 Web 管理");
        webToggle.setOnClickListener(v -> bg("Web 管理", () -> {
            if (V2Manager.webAdminRunning()) {
                V2Manager.stopWebAdmin();
                return "Web 管理已关闭。";
            }
            String err = V2Manager.startWebAdmin(activity);
            return err != null ? err
                    : "已开启。在这台手机浏览器打开 http://127.0.0.1:18080/ ，"
                    + "用下面生成的令牌登录。";
        }));
        Button webToken = UiKit.smallButton(activity, "生成/查看令牌");
        webToken.setOnClickListener(v -> {
            String token = WebAdminCore.generateToken();
            SecureStore.put(activity, SecureStore.WEBADMIN_TOKEN,
                    WebAdminCore.hashToken(token));
            showText("Web 管理令牌",
                    "新令牌（只显示这一次）：\n\n" + token
                    + "\n\n旧令牌已失效。不要把令牌发给任何人。");
        });
        webRow.addView(webToggle);
        webRow.addView(webToken);
        webCard.addView(webRow);

        // ---- Multi-site ----
        LinearLayout multiCard = UiKit.card(activity, root, "多个网站同时开");
        UiKit.help(activity, multiCard, "tools-multi-site",
                "给当前站点单独设一个端口（和域名），多个站点可以同时运行、各自 PHP 版本。"
                + "主站点仍用服务器页的端口。绑了域名后，用这个域名打开"
                + "主端口或它自己的端口，都会进这个站点（按域名分流）；"
                + "用局域网 IP 或临时网址打开不受影响。域名要先解析到"
                + "这台手机（或在路由器/电脑 hosts 里指向手机 IP）。");
        multiStatus = UiKit.hint(activity, "");
        multiCard.addView(multiStatus);
        // v6.6.1 audit fix #7: inputs are prefilled with the
        // saved values (see refreshInner). Before this they were
        // always blank, so tapping 保存 silently cleared the
        // configured port/domain.
        multiPortInput = input("当前站点独立端口（0 = 不启用，比如 8081）", "",
                false);
        multiPortInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        multiDomainInput = input("绑定域名（可空，比如 test.local）", "", false);
        multiCard.addView(multiPortInput);
        multiCard.addView(multiDomainInput);
        LinearLayout multiRow = UiKit.row(activity);
        Button multiSave = UiKit.smallButton(activity, "保存并启动多站点");
        multiSave.setOnClickListener(v -> {
            // Read the fields on the UI thread, validate BEFORE
            // saving: a typo must never clear a working config.
            String portText = multiPortInput.getText().toString().trim();
            String domainText = multiDomainInput.getText().toString().trim();
            bg("多站点", () -> {
                SiteStore.Site site = currentSite();
                if (site == null) return "还没有站点。";
                int port;
                if (portText.isEmpty()) {
                    port = 0;
                } else {
                    try {
                        port = Integer.parseInt(portText);
                    } catch (NumberFormatException e) {
                        return "端口填得不对：「" + portText
                                + "」。填 1024–65535 的数字，"
                                + "或者填 0 不启用。原来的配置没动。";
                    }
                    if (port != 0 && !MultiSiteCore.isUsablePort(port)) {
                        return "端口 " + port + " 不能用。填 1024–65535，"
                                + "或者填 0 不启用。原来的配置没动。";
                    }
                }
                if (port > 0 && port == AppState.port(activity)) {
                    return "端口 " + port + " 是主站正在用的端口，"
                            + "换一个（比如 8081）。原来的配置没动。";
                }
                String domain = MultiSiteCore
                        .normalizeDomainBinding(domainText);
                if (!domain.isEmpty()) {
                    MultiSiteCore.SiteBinding probe =
                            new MultiSiteCore.SiteBinding(
                                    site.id, site.name,
                                    Math.max(port, 8080), domain);
                    String err = MultiSiteCore.validateBinding(probe);
                    if (err != null) {
                        return err + "原来的配置没动。";
                    }
                    if (port == 0
                            && !site.id.equals(
                                    AppState.currentSiteId(activity))) {
                        return "绑了域名还要给这个站点设一个独立端口"
                                + "（比如 8081），不然域名分流没法转到它。"
                                + "原来的配置没动。";
                    }
                }
                // Conflict-check the whole set with the proposed
                // values BEFORE writing anything.
                List<MultiSiteCore.SiteBinding> all =
                        new ArrayList<>();
                for (SiteStore.Site other : store.listSites()) {
                    SiteConfig oc = SiteConfig.load(
                            store.siteDirOf(other));
                    int p = other.id.equals(site.id) ? port : oc.sitePort;
                    String d = other.id.equals(site.id)
                            ? domain : oc.siteDomain;
                    if (p <= 0 && d.isEmpty()) continue;
                    all.add(new MultiSiteCore.SiteBinding(
                            other.id, other.name, p,
                            d.isEmpty() ? new String[0]
                                    : new String[]{d}));
                }
                List<String> conflicts =
                        MultiSiteCore.findConflicts(all);
                if (!conflicts.isEmpty()) {
                    return "没保存：" + String.join("；", conflicts)
                            + "。原来的配置没动。";
                }
                SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
                cfg.sitePort = port;
                cfg.siteDomain = domain;
                cfg.save(store.siteDirOf(site));
                String err = V2Manager.startExtraSites(activity);
                V2Manager.refreshHostBindings(activity);
                return err != null ? err
                        : "已保存。正在运行的额外站点："
                        + V2Manager.extraSiteCount() + " 个。"
                        + (domain.isEmpty() ? ""
                                : "域名 " + domain
                                        + " 已按域名分流到这个站点。")
                        + "给其他站点设端口时，先切换到那个站点再来这里设置。";
            });
        });
        Button multiStop = UiKit.smallButton(activity,
                "停止额外站点（MPay 除外）");
        multiStop.setOnClickListener(v -> {
            V2Manager.stopExtraSites(activity);
            toast("额外站点已停止，MPay 不受影响。");
            refresh();
        });
        multiRow.addView(multiSave);
        multiRow.addView(multiStop);
        multiCard.addView(multiRow);

        refresh();
        return root;
    }

    private int parsePort(String text, int def) {
        try {
            int p = Integer.parseInt(text.trim());
            return (p >= 0 && p <= 65535) ? p : def;
        } catch (Exception e) {
            return def;
        }
    }

    public void refresh() {
        try {
            refreshInner();
        } catch (Throwable e) {
            // One bad status read must not crash opening 工具.
            try {
                AppState.appendLog(activity,
                        "监控页刷新出错（已拦下）：" + e);
            } catch (Throwable ignored) { }
        }
    }

    private void refreshInner() {
        if (mariaStatus == null) return;
        SiteStore.Site site = currentSite();
        UiKit.setTextIfChanged(mariaStatus,"状态：" + (V2Manager.mariaRunning()
                ? "运行中（127.0.0.1:3306）"
                : V2Manager.mariaInitialized(activity)
                ? "已初始化，未启动" : "未初始化（首次启动自动初始化）"));
        UiKit.setTextIfChanged(engineStatus,"当前引擎：" + EngineConfigCore.label(V2Manager.engine(activity))
                + (V2Manager.engineRunning()
                ? "，运行中：" + EngineConfigCore.label(V2Manager.engineRunningName())
                : ""));
        UiKit.setTextIfChanged(ftpStatus,"状态：" + (V2Manager.ftpRunning()
                ? "运行中（端口 " + AppState.safeInt(activity, "ftpPort", 2121) + "）"
                : "未开启（默认关）"));
        UiKit.setTextIfChanged(webAdminStatus,"状态：" + (V2Manager.webAdminRunning()
                ? "运行中 http://127.0.0.1:18080/" : "未开启"));
        if (site == null) {
            // Clear stale values instead of showing the deleted /
            // previous site as if it were current.
            if (siteInfo != null) {
                UiKit.setTextIfChanged(siteInfo,
                        "当前站点：还没有，先上传源码 zip");
            }
            if (javaStatus != null) {
                UiKit.setTextIfChanged(javaStatus,
                        "Java 状态：还没有网站");
            }
        }
        if (site != null) {
            SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
            UiKit.setTextIfChanged(siteInfo,"当前站点：" + site.name + "，PHP " + cfg.phpVersion);
            for (int i = 0; i < phpChips.size(); i++) {
                UiKit.setChipSelected(activity, phpChips.get(i),
                        PhpVersionCore.VERSIONS.get(i).id.equals(cfg.phpVersion));
            }
        }
        if (javaStatus != null && site != null) {
            SiteConfig jcfg = SiteConfig.load(store.siteDirOf(site));
            UiKit.setTextIfChanged(javaStatus,
                    JavaManager.describe(activity, site));
            String[] mirrorIds = {"aliyun", "official", "tencent", "huawei"};
            for (int i = 0; i < javaMirrorChips.size()
                    && i < mirrorIds.length; i++) {
                UiKit.setChipSelected(activity, javaMirrorChips.get(i),
                        mirrorIds[i].equals(jcfg.javaMirror));
            }
        }
        // v6.6.1: refill multi-site inputs when the current site
        // changes (never clobber typing for the same site), and
        // show the saved binding as a status line.
        if (multiPortInput != null && site != null) {
            SiteConfig mcfg = SiteConfig.load(store.siteDirOf(site));
            if (!site.id.equals(multiSiteId)) {
                multiSiteId = site.id;
                multiPortInput.setText(mcfg.sitePort > 0
                        ? String.valueOf(mcfg.sitePort) : "");
                multiDomainInput.setText(mcfg.siteDomain);
            }
            if (multiStatus != null) {
                UiKit.setTextIfChanged(multiStatus,
                        "当前站点「" + site.name + "」："
                        + (mcfg.sitePort > 0
                                ? "独立端口 " + mcfg.sitePort
                                : "没有独立端口（只用主端口）")
                        + (mcfg.siteDomain.isEmpty()
                                ? "，没绑域名。"
                                : "，绑定域名 " + mcfg.siteDomain
                                        + "（按域名分流到这个站点）。"));
            }
        }
        String[] ids = {EngineConfigCore.BUILTIN, EngineConfigCore.NGINX};
        for (int i = 0; i < engineChips.size() && i < ids.length; i++) {
            UiKit.setChipSelected(activity, engineChips.get(i),
                    ids[i].equals(V2Manager.engine(activity)));
        }
    }

    private void selectJavaMirror(String mirror) {
        SiteStore.Site site = currentSite();
        if (site == null) { toast("还没有站点。"); return; }
        try {
            SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
            cfg.javaMirror = mirror;
            cfg.save(store.siteDirOf(site));
            toast("依赖下载源已切到" + JavaManager.mirrorLabel(mirror)
                    + "，下次构建生效。");
            refresh();
        } catch (Exception e) {
            toast(ErrorCore.plain("保存失败", e));
        }
    }

    private void promptJavaArgs() {
        SiteStore.Site site = currentSite();
        if (site == null) { toast("还没有站点。"); return; }
        SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText buildArgs = input("构建参数，如 -Pprod（可空）",
                cfg.javaBuildArgs, false);
        EditText jvmArgs = input("启动参数，如 -Xmx1024m（可空）",
                cfg.javaJvmArgs, false);
        box.addView(buildArgs);
        box.addView(jvmArgs);
        new AlertDialog.Builder(activity)
                .setTitle("Java 构建/启动参数")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        SiteConfig c = SiteConfig.load(store.siteDirOf(site));
                        c.javaBuildArgs = buildArgs.getText().toString();
                        c.javaJvmArgs = jvmArgs.getText().toString();
                        c.save(store.siteDirOf(site));
                        toast("已保存，重启服务器生效。");
                    } catch (Exception e) {
                        toast(ErrorCore.plain("保存失败", e));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void selectPhpVersion(String versionId) {
        SiteStore.Site site = currentSite();
        if (site == null) { toast("还没有站点。"); return; }
        Runnable apply = () -> {
            try {
                SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
                cfg.phpVersion = versionId; cfg.adaptMode="manual";
                cfg.save(store.siteDirOf(site));
                toast("当前站点 PHP 已切到 " + versionId + "，重启服务器生效。");
                refresh();
            } catch (Exception e) {
                toast(ErrorCore.plain("保存失败", e));
            }
        };
        String warning = PhpVersionCore.eolWarning(versionId);
        if (warning != null) {
            new AlertDialog.Builder(activity)
                    .setTitle("PHP " + versionId + " 安全提醒")
                    .setMessage(warning)
                    .setPositiveButton("仍然切换", (d, w) -> apply.run())
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            apply.run();
        }
    }

    private void promptCreateDatabase() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText db = input("数据库名，比如 site1", "", false);
        EditText user = input("用户名（可空，默认同库名）", "", false);
        box.addView(db);
        box.addView(user);
        new AlertDialog.Builder(activity)
                .setTitle("一键建库建用户")
                .setView(box)
                .setPositiveButton("创建", (d, w) -> bg("建库", () -> {
                    if (!V2Manager.mariaRunning()) {
                        String err = V2Manager.startMaria(activity);
                        if (err != null) return err;
                    }
                    String dbName = db.getText().toString().trim();
                    String userName = user.getText().toString().trim();
                    if (userName.isEmpty()) userName = dbName;
                    String err = MariaDbCore.validateIdentifier(dbName);
                    if (err != null) return err;
                    err = MariaDbCore.validateIdentifier(userName);
                    if (err != null) return err;
                    String pw = MariaDbCore.generatePassword(20);
                    V2Manager.mariaQuery(activity,
                            MariaDbCore.createDatabaseSql(dbName, userName, pw));
                    return "创建成功。把这组填到你的网站配置里：\n\n"
                            + "主机：127.0.0.1\n端口：3306\n数据库：" + dbName
                            + "\n用户名：" + userName + "\n密码：" + pw
                            + "\n\n密码只显示这一次，记下来。";
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptMariaSql() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText db = input("数据库名（可空）", "", false);
        EditText sql = input("SQL，比如 SHOW TABLES;", "", false);
        sql.setMinLines(3);
        sql.setTypeface(Typeface.MONOSPACE);
        box.addView(db);
        box.addView(sql);
        new AlertDialog.Builder(activity)
                .setTitle("执行 SQL")
                .setView(box)
                .setPositiveButton("执行", (d, w) -> bg("SQL 结果", () -> {
                    if (!V2Manager.mariaRunning()) return "先启动数据库。";
                    String out = V2Manager.mariaQuery(activity,
                            sql.getText().toString(),
                            db.getText().toString().trim());
                    return out.trim().isEmpty() ? "执行成功（无输出）。" : out;
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptImportSql() {
        EditText db = input("导入到哪个数据库（先建好库）", "", false);
        new AlertDialog.Builder(activity)
                .setTitle("导入 .sql 文件")
                .setView(db)
                .setPositiveButton("选择文件", (d, w) -> {
                    String name = db.getText().toString().trim();
                    if (MariaDbCore.validateIdentifier(name) != null) {
                        toast("数据库名只能用字母、数字和下划线。");
                        return;
                    }
                    if (fileActions != null) fileActions.pickSqlFile(this, name);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Called by MainActivity after the user picks a .sql file. */
    public void importSqlFile(String database, File sqlFile) {
        bg("导入 SQL", () -> {
            if (!V2Manager.mariaRunning()) {
                String err = V2Manager.startMaria(activity);
                if (err != null) return err;
            }
            V2Manager.mariaImport(activity, database, sqlFile);
            return "导入完成到数据库 " + database + "。";
        });
    }

    private void promptEngineConfig() {
        String eng = V2Manager.engine(activity);
        if (EngineConfigCore.BUILTIN.equals(eng)) {
            toast("自研引擎不用写配置文件。先切到 Nginx。");
            return;
        }
        bg("读取配置", () -> {
            String custom = AppState.safeString(activity, "engineConfig_" + eng, "");
            String text = custom.trim().isEmpty()
                    ? V2Manager.defaultEngineConfig(activity, eng) : custom;
            handler.post(() -> {
                if (!alive()) return;
                EditText edit = new EditText(activity);
                edit.setText(text);
                edit.setTypeface(Typeface.MONOSPACE);
                edit.setTextSize(12.5f);
                edit.setMinLines(18);
                ScrollView sv = new ScrollView(activity);
                sv.addView(edit);
                new AlertDialog.Builder(activity)
                        .setTitle(EngineConfigCore.label(eng) + " 配置（高级）")
                        .setMessage("{{FILES_DIR}}、{{SITE_ROOT}}、{{PORT}}、"
                                + "{{PHP_FCGI_PORT}}、{{PHP_TOKEN}} 会自动替换。"
                                + "保存后重启服务器时先校验，校验不过不会启动并说明原因。")
                        .setView(sv)
                        .setPositiveButton("保存", (d, w) -> {
                            AppState.prefs(activity).edit()
                                    .putString("engineConfig_" + eng,
                                            edit.getText().toString())
                                    .apply();
                            toast("配置已保存，重启服务器生效。");
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
            return "";
        });
    }

    // ---- Editor UI ----

    private void showFileList(String relDir) {
        SiteStore.Site site = currentSite();
        if (site == null) { toast("还没有站点。"); return; }
        bg("文件列表", () -> {
            EditorCore editor = V2Manager.editorFor(site);
            List<EditorCore.Node> nodes = editor.list(relDir);
            handler.post(() -> {
                if (!alive()) return;
                List<String> labels = new ArrayList<>();
                if (!relDir.isEmpty()) labels.add("..（上一级）");
                for (EditorCore.Node n : nodes) {
                    labels.add((n.dir ? "[文件夹] " : "") + n.name
                            + (n.dir ? "" : "  (" + (n.size / 1024) + "KB)"));
                }
                new AlertDialog.Builder(activity)
                        .setTitle(relDir.isEmpty() ? site.name : relDir)
                        .setItems(labels.toArray(new String[0]), (d, which) -> {
                            int idx = which - (relDir.isEmpty() ? 0 : 1);
                            if (idx < 0) {
                                int slash = relDir.lastIndexOf('/');
                                showFileList(slash < 0 ? ""
                                        : relDir.substring(0, slash));
                                return;
                            }
                            EditorCore.Node node = nodes.get(idx);
                            if (node.dir) showFileList(node.relPath);
                            else openEditor(node.relPath);
                        })
                        .setNegativeButton("关闭", null)
                        .show();
            });
            return "";
        });
    }

    private void openEditor(String relPath) {
        SiteStore.Site site = currentSite();
        if (site == null) return;
        bg("打开文件", () -> {
            EditorCore editor = V2Manager.editorFor(site);
            String content = editor.readText(relPath);
            handler.post(() -> {
                if (!alive()) return;
                EditText edit = new EditText(activity);
                edit.setTypeface(Typeface.MONOSPACE);
                edit.setTextSize(13);
                edit.setMinLines(16);
                edit.setText(highlighted(relPath, content));
                ScrollView sv = new ScrollView(activity);
                sv.addView(edit);
                new AlertDialog.Builder(activity)
                        .setTitle(relPath)
                        .setView(sv)
                        .setPositiveButton("保存（自动备份）", (d, w) ->
                                bg("保存", () -> {
                                    editor.save(relPath,
                                            edit.getText().toString(),
                                            V2Manager.editorBackupDir(activity, site));
                                    EditorCore.pruneBackups(
                                            V2Manager.editorBackupDir(activity, site),
                                            50);
                                    return "已保存 " + relPath
                                            + "（旧版已备份）。刷新网站看效果。";
                                }))
                        .setNeutralButton("查找替换", (d, w) ->
                                promptReplace(edit))
                        .setNegativeButton("关闭", null)
                        .show();
            });
            return "";
        });
    }

    private CharSequence highlighted(String relPath, String content) {
        String lang = EditorCore.languageForFile(relPath);
        SpannableStringBuilder sb = new SpannableStringBuilder(content);
        for (EditorCore.Token t : EditorCore.highlight(lang, content)) {
            int color;
            switch (t.type) {
                // v2.5 restrained syntax palette (theme-aware).
                case EditorCore.Token.KEYWORD: color = UiKit.accent(activity); break;
                case EditorCore.Token.STRING: color = UiKit.success(activity); break;
                case EditorCore.Token.COMMENT: color = UiKit.textMuted(activity); break;
                case EditorCore.Token.NUMBER: color = UiKit.warning(activity); break;
                case EditorCore.Token.VARIABLE: color = UiKit.textPrimary(activity); break;
                case EditorCore.Token.TAG: color = UiKit.accent(activity); break;
                default: continue;
            }
            if (t.start >= 0 && t.end <= content.length() && t.start < t.end) {
                sb.setSpan(new ForegroundColorSpan(color), t.start, t.end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    private void promptReplace(EditText edit) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText find = input("查找", "", false);
        EditText replace = input("替换为", "", false);
        box.addView(find);
        box.addView(replace);
        new AlertDialog.Builder(activity)
                .setTitle("查找替换")
                .setView(box)
                .setPositiveButton("全部替换", (d, w) -> {
                    EditorCore.ReplaceResult r = EditorCore.replaceAll(
                            edit.getText().toString(),
                            find.getText().toString(),
                            replace.getText().toString(), false, false);
                    edit.setText(r.text);
                    toast("替换了 " + r.count + " 处（还没保存）。");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptNewFile() {
        EditText name = input("相对路径，比如 new.php 或 css/extra.css", "", false);
        new AlertDialog.Builder(activity)
                .setTitle("新建文件")
                .setView(name)
                .setPositiveButton("创建", (d, w) -> bg("新建文件", () -> {
                    SiteStore.Site site = currentSite();
                    if (site == null) return "还没有站点。";
                    EditorCore editor = V2Manager.editorFor(site);
                    editor.createFile(name.getText().toString().trim(), "");
                    String created = name.getText().toString().trim();
                    handler.post(() -> {
                        if (alive()) openEditor(created);
                    });
                    return "";
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void runComposerUi(String commandLine) {
        SiteStore.Site site = currentSite();
        if (site == null) { toast("还没有站点。"); return; }
        if (commandLine == null || commandLine.trim().isEmpty()) {
            toast("先输入 Composer 命令，比如 install。");
            return;
        }
        List<String> args = ComposerCore.parseCommandLine(commandLine.trim());
        String invalid = ComposerCore.validate(args);
        if (invalid != null) { toast(invalid); return; }
        SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
        bg("Composer " + commandLine, () -> {
            StringBuilder out = new StringBuilder();
            ComposerCore.RunResult r = V2Manager.runComposer(activity, site,
                    cfg.phpVersion, args, (line, isErr) -> {
                        synchronized (out) {
                            if (out.length() < 60000) out.append(line).append('\n');
                        }
                    });
            String text = out.toString();
            if (r.error != null) text += "\n" + r.error;
            return text.trim().isEmpty()
                    ? (r.ok() ? "Composer 执行成功。" : "Composer 执行失败。")
                    : text;
        });
    }
}
