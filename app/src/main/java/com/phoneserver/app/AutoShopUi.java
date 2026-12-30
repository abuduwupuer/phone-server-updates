package com.phoneserver.app;

import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.phoneserver.app.core.AutoShopCore;
import com.phoneserver.app.core.PaySetupCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;

import java.util.ArrayList;
import java.util.List;

/**
 * v4.2.9 「AI管家全自动开店」orchestration (decisions/copy in
 * {@link AutoShopCore}).
 *
 * One tap runs the whole chain in order, showing each step:
 * deploy (user picks the zip / template only when no site
 * exists yet) → detect + set PHP version → start → public
 * address → fixed-address sync when already configured
 * (otherwise the free address is used and fixed-address setup
 * is guided once, never faked) → payment setup (bind shop,
 * secret, QR sync and test callback automatically; system
 * switches only the user can flip are listed with a jump) →
 * notification + finish dialog with copy/share.
 *
 * Diagnosis stays read-only; this flow only acts because the
 * user tapped 「一键全自动开店」. Every wait is bounded and
 * every failure names the reason and the next step. Steps
 * already done are recognised and skipped, so tapping again
 * after fixing something resumes instead of restarting.
 */
public final class AutoShopUi {

    private AutoShopUi() { }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long START_TIMEOUT_MS = 45_000;
    private static final long PUBLIC_TIMEOUT_MS = 180_000;
    private static final long DOMAIN_TIMEOUT_MS = 75_000;

    private static MainActivity activity;
    private static AlertDialog dialog;
    private static LinearLayout box;
    private static boolean running;
    private static boolean cancelled;
    private static boolean waitingDeploy;
    private static final AutoShopCore.State[] states =
            new AutoShopCore.State[AutoShopCore.Step.values().length];
    private static final String[] details =
            new String[AutoShopCore.Step.values().length];
    private static final List<String> needUserLines = new ArrayList<>();
    private static boolean phpChanged;
    private static boolean domainSyncOk;
    private static boolean payNeedUser;
    private static boolean payNoQr;

    // ---- entry ---------------------------------------------------

    public static void start(MainActivity a) {
        if (running) {
            UiKit.toast(a, "管家正在开店，看进度弹窗就行。");
            if (dialog != null && !dialog.isShowing()) dialog.show();
            return;
        }
        activity = a;
        running = true;
        cancelled = false;
        waitingDeploy = false;
        phpChanged = false;
        domainSyncOk = false;
        payNeedUser = false;
        payNoQr = false;
        needUserLines.clear();
        for (int i = 0; i < states.length; i++) {
            states[i] = AutoShopCore.State.WAITING;
            details[i] = "";
        }
        AppState.appendLog(a, "AI管家全自动开店：开始");
        showProgress();
        stepDeploy();
    }

    /** Called by MainActivity after a zip import / template
        install finishes while auto-shop was waiting for it. */
    public static boolean onDeployDone(MainActivity a) {
        if (!running || !waitingDeploy) return false;
        waitingDeploy = false;
        activity = a;
        SiteStore.Site site = a.autoShopCurrentSite();
        set(AutoShopCore.Step.DEPLOY, AutoShopCore.State.OK,
                site == null ? "网站已放好" : "已放好「" + site.name + "」");
        showProgress();
        stepPhp();
        return true;
    }

    /** Zip pick cancelled while auto-shop waited for it. */
    public static boolean onDeployCancelled(MainActivity a) {
        if (!running || !waitingDeploy) return false;
        waitingDeploy = false;
        activity = a;
        fail(AutoShopCore.Step.DEPLOY, "还没选源码",
                "点「一键全自动开店」重新开始，这次选好源码 zip；"
                        + "没有源码可以选现成的发卡商城模板。");
        return true;
    }

    /** Zip import failed while auto-shop waited for it. */
    public static boolean onDeployFailed(MainActivity a, String msg) {
        if (!running || !waitingDeploy) return false;
        waitingDeploy = false;
        activity = a;
        fail(AutoShopCore.Step.DEPLOY,
                msg == null || msg.isEmpty() ? "源码没放进来" : msg,
                "确认选的是源码 .zip 文件、文件没损坏，"
                        + "再点「一键全自动开店」选一次。");
        return true;
    }

    public static boolean isWaitingDeploy() {
        return running && waitingDeploy;
    }

    // ---- steps ---------------------------------------------------

    private static void stepDeploy() {
        SiteStore.Site site = activity.autoShopCurrentSite();
        if (activity.autoShopHasRealSite(site)) {
            set(AutoShopCore.Step.DEPLOY, AutoShopCore.State.OK,
                    "已放好「" + site.name + "」");
            stepPhp();
            return;
        }
        waitingDeploy = true;
        set(AutoShopCore.Step.DEPLOY, AutoShopCore.State.NEED_USER,
                "还没有网站。选你的源码 zip，剩下的管家自己做；"
                        + "没有源码就用现成的发卡商城模板。");
        render();
    }

    private static void stepPhp() {
        set(AutoShopCore.Step.PHP, AutoShopCore.State.RUNNING,
                "正在看源码需要哪个 PHP 版本…");
        final MainActivity a = activity;
        new Thread(() -> {
            SiteStore.Site site = a.autoShopCurrentSite();
            if (site == null) {
                MAIN.post(() -> fail(AutoShopCore.Step.PHP,
                        "找不到刚放好的网站",
                        "回工作台确认网站在「我的网站」里，再点一次。"));
                return;
            }
            String logText = "";
            try {
                logText = String.join("\n",
                        AppState.readLogLines(a, 80));
            } catch (Throwable ignored) { }
            AutoShopCore.PhpPick pick =
                    AutoShopCore.detectForSite(site.filesDir, logText);
            if (!pick.impossible.isEmpty()) {
                MAIN.post(() -> fail(AutoShopCore.Step.PHP,
                        pick.impossible,
                        "换一份源码后重新点「一键全自动开店」。"));
                return;
            }
            boolean changed = false;
            String current = "";
            try {
                SiteConfig cfg = SiteConfig.load(
                        a.autoShopStore().siteDirOf(site));
                current = cfg.phpVersion;
                if (!pick.phpId.equals(cfg.phpVersion)) {
                    cfg.phpVersion = pick.phpId;
                    cfg.save(a.autoShopStore().siteDirOf(site));
                    changed = true;
                }
            } catch (Exception e) {
                MAIN.post(() -> fail(AutoShopCore.Step.PHP,
                        "PHP 版本没存上（" + e.getMessage() + "）",
                        "去「监控 → 运行环境」手动选 PHP "
                                + pick.phpId + "，再点一次。"));
                return;
            }
            final boolean ch = changed;
            final String cur = current;
            MAIN.post(() -> {
                if (!alive()) return;
                phpChanged = ch;
                set(AutoShopCore.Step.PHP, AutoShopCore.State.OK,
                        pick.reason + (ch
                                ? "（原来是 " + cur + "，已改好）"
                                : "（已经是这个版本）"));
                AppState.appendLog(a, "AI管家全自动开店：PHP "
                        + pick.phpId + "，" + pick.reason);
                stepStart();
            });
        }, "autoshop-php").start();
    }

    private static void stepStart() {
        SiteStore.Site site = activity.autoShopCurrentSite();
        if (ServerService.isRunning() && !phpChanged) {
            set(AutoShopCore.Step.START, AutoShopCore.State.OK,
                    "网站已经在运行");
            stepPublic();
            return;
        }
        set(AutoShopCore.Step.START, AutoShopCore.State.RUNNING,
                phpChanged && ServerService.isRunning()
                        ? "PHP 版本变了，正在重新启动网站…"
                        : "正在启动网站…");
        activity.autoShopPrepareStart();
        if (ServerService.isRunning()) {
            ServerService.restart(activity);
        } else {
            ServerService.start(activity);
            BackupManager.maybeDailySnapshot(activity);
        }
        if (site != null && !site.canRun) {
            details[AutoShopCore.Step.START.ordinal()] =
                    "正在启动（提醒：" + site.note + "）";
            render();
        }
        pollStart(System.currentTimeMillis() + START_TIMEOUT_MS);
    }

    private static void pollStart(long deadline) {
        MAIN.postDelayed(() -> {
            if (!alive() || cancelled) return;
            if (ServerService.isRunning()) {
                set(AutoShopCore.Step.START, AutoShopCore.State.OK,
                        "网站已启动");
                stepPublic();
            } else if (System.currentTimeMillis() > deadline) {
                fail(AutoShopCore.Step.START,
                        "等了 45 秒网站还没起来",
                        "看「监控 → 监控记录」最新一行写的什么；"
                                + "常见是源码缺文件或数据库没配好。"
                                + "修好再点一次，前面做好的不会丢。");
            } else {
                pollStart(deadline);
            }
        }, 700);
    }

    private static void stepPublic() {
        if (ServerService.tunnelState()
                == ServerService.TunnelState.ON
                && !ServerService.tunnelUrl().isEmpty()) {
            set(AutoShopCore.Step.PUBLIC, AutoShopCore.State.OK,
                    ServerService.tunnelUrl());
            stepDomain();
            return;
        }
        set(AutoShopCore.Step.PUBLIC, AutoShopCore.State.RUNNING,
                "正在生成别人能打开的网址，一般十几秒到一分钟…");
        AppState.appendLog(activity,
                "AI管家全自动开店：开启别人也能打开");
        ServerService.tunnelOn(activity);
        pollPublic(System.currentTimeMillis() + PUBLIC_TIMEOUT_MS);
    }

    private static void pollPublic(long deadline) {
        MAIN.postDelayed(() -> {
            if (!alive() || cancelled) return;
            ServerService.TunnelState st = ServerService.tunnelState();
            if (st == ServerService.TunnelState.ON
                    && !ServerService.tunnelUrl().isEmpty()) {
                set(AutoShopCore.Step.PUBLIC, AutoShopCore.State.OK,
                        ServerService.tunnelUrl());
                stepDomain();
                return;
            }
            String progress = ServerService.tunnelProgress();
            String note = ServerService.tunnelRetryNote();
            String shown = progress == null || progress.isEmpty()
                    ? "正在生成别人能打开的网址…"
                    : progress;
            if (note != null && !note.isEmpty()) {
                shown = shown + "（" + note + "）";
            }
            if (!shown.equals(
                    details[AutoShopCore.Step.PUBLIC.ordinal()])) {
                details[AutoShopCore.Step.PUBLIC.ordinal()] = shown;
                render();
            }
            if (System.currentTimeMillis() > deadline) {
                String err = ServerService.tunnelError();
                fail(AutoShopCore.Step.PUBLIC,
                        err == null || err.isEmpty()
                                ? "等了 3 分钟网址还没生成出来"
                                : err,
                        "换个网络（关掉 VPN 或切 Wi-Fi/流量）再点"
                                + "一次；管家在后台也会自己重试，"
                                + "网址出来会发通知。");
            } else {
                pollPublic(deadline);
            }
        }, 1200);
    }

    private static void stepDomain() {
        boolean configured = FreeDomainSync.configured(activity);
        if (AutoShopCore.domainPlan(configured)
                == AutoShopCore.DomainPlan.FREE_NOW_GUIDE_ONCE) {
            domainSyncOk = false;
            set(AutoShopCore.Step.DOMAIN, AutoShopCore.State.NEED_USER,
                    AutoShopCore.domainDetail(false, "", false, ""));
            needUserLines.add("配固定网址（可选，填一次网址就一直"
                    + "不变；不配就先用免费网址）");
            stepPay();
            return;
        }
        set(AutoShopCore.Step.DOMAIN, AutoShopCore.State.RUNNING,
                "正在把固定网址同步到新地址…");
        final boolean[] answered = {false};
        FreeDomainSync.syncAsync(activity, ServerService.tunnelUrl(),
                (ok, msg) -> MAIN.post(() -> {
                    if (answered[0] || !alive() || cancelled) return;
                    answered[0] = true;
                    domainSyncOk = ok;
                    set(AutoShopCore.Step.DOMAIN,
                            ok ? AutoShopCore.State.OK
                                    : AutoShopCore.State.NEED_USER,
                            AutoShopCore.domainDetail(true,
                                    FreeDomainSync.domain(activity),
                                    ok, msg));
                    if (!ok) {
                        needUserLines.add("固定网址这次没同步上，"
                                + "先用免费网址营业，稍后会自动再同步");
                    }
                    stepPay();
                }));
        MAIN.postDelayed(() -> {
            if (answered[0] || !alive() || cancelled) return;
            answered[0] = true;
            domainSyncOk = false;
            set(AutoShopCore.Step.DOMAIN,
                    AutoShopCore.State.NEED_USER,
                    AutoShopCore.domainDetail(true,
                            FreeDomainSync.domain(activity), false,
                            "同步超时"));
            needUserLines.add("固定网址同步超时，先用免费网址营业");
            stepPay();
        }, DOMAIN_TIMEOUT_MS);
    }

    private static void stepPay() {
        set(AutoShopCore.Step.PAY, AutoShopCore.State.RUNNING,
                "正在自动绑商城、配密钥、同步收款码…");
        final MainActivity a = activity;
        // Bind shop / secret / listener switch / QR sync kick.
        boolean hasQr = PayHeal.autoSetup(a);
        payNoQr = !hasQr;
        new Thread(() -> {
            String testResult = "";
            try {
                // Make sure the QR + secret actually landed in
                // the shop before judging the checklist.
                PayWatch.syncToBoundSite(a);
            } catch (Throwable ignored) { }
            if (hasQr && ServerService.isRunning()) {
                try {
                    testResult = PayWatch.testCallback(a);
                } catch (Throwable ignored) { }
            }
            final String test = testResult;
            MAIN.post(() -> {
                if (!alive() || cancelled) return;
                boolean[] done = PaySetupCheck.doneStates(a);
                boolean[] skipped = PaySetupCheck.skippedStates(a);
                AutoShopCore.PayPlan plan =
                        AutoShopCore.payPlan(done, skipped);
                payNeedUser = !hasQr || !plan.allSettled();
                String detail = AutoShopCore.payDetail(hasQr, plan);
                if (hasQr && !test.isEmpty()
                        && !"商城已收到，密钥和网址都对".equals(test)) {
                    detail = detail + "（测试回调：" + test + "）";
                }
                set(AutoShopCore.Step.PAY,
                        payNeedUser ? AutoShopCore.State.NEED_USER
                                : AutoShopCore.State.OK,
                        detail);
                if (!hasQr) {
                    needUserLines.add("上传一张微信或支付宝收款码，"
                            + "传好再点一次「一键全自动开店」");
                } else {
                    for (PaySetupCore.Item item : plan.needUser) {
                        needUserLines.add(item.title);
                    }
                }
                stepDone();
            });
        }, "autoshop-pay").start();
    }

    private static void stepDone() {
        SiteStore.Site site = activity.autoShopCurrentSite();
        boolean configured = FreeDomainSync.configured(activity);
        String address = AutoShopCore.shareAddress(configured,
                domainSyncOk, FreeDomainSync.domain(activity),
                ServerService.tunnelUrl());
        boolean fullyReady = needUserLines.isEmpty();
        set(AutoShopCore.Step.DONE, AutoShopCore.State.OK,
                address);
        AppState.appendLog(activity, "AI管家全自动开店：完成，网址 "
                + address);
        Notify.channel(activity,
                AutoShopCore.notifyTitle(fullyReady),
                AutoShopCore.notifyBody(address), address);
        running = false;
        activity.autoShopRefresh();
        showFinish(site == null ? "" : site.name, address,
                configured, fullyReady);
    }

    // ---- dialogs -------------------------------------------------

    private static boolean alive() {
        return activity != null && !activity.isDestroyed()
                && !activity.isFinishing() && !cancelled;
    }

    private static void set(AutoShopCore.Step step,
                            AutoShopCore.State state, String detail) {
        states[step.ordinal()] = state;
        details[step.ordinal()] = detail == null ? "" : detail;
        render();
    }

    private static void showProgress() {
        if (dialog != null && dialog.isShowing()) {
            render();
            return;
        }
        box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        box.setPadding(pad, UiKit.dp(activity, 8), pad,
                UiKit.dp(activity, 8));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog = new AlertDialog.Builder(activity)
                .setTitle(AutoShopCore.TITLE)
                .setView(scroll)
                .setNegativeButton("先关掉（后台继续）", (d, w) -> {
                    // Work continues; finish still notifies.
                })
                .setCancelable(true)
                .create();
        dialog.show();
        render();
    }

    private static void render() {
        if (box == null || activity == null) return;
        if (dialog == null || !dialog.isShowing()) return;
        box.removeAllViews();
        TextView intro = UiKit.label(activity, AutoShopCore.INTRO,
                13.5f, false, UiKit.textMuted(activity));
        intro.setSingleLine(false);
        box.addView(intro);
        int settled = 0;
        for (AutoShopCore.State s : states) {
            if (s == AutoShopCore.State.OK
                    || s == AutoShopCore.State.NEED_USER
                    || s == AutoShopCore.State.SKIPPED) settled++;
        }
        TextView progress = UiKit.label(activity,
                AutoShopCore.progressText(settled, states.length),
                13, true, UiKit.accent(activity));
        progress.setPadding(0, UiKit.dp(activity, 10), 0, 0);
        box.addView(progress);
        for (AutoShopCore.Step step : AutoShopCore.Step.values()) {
            AutoShopCore.State s = states[step.ordinal()];
            int color = s == AutoShopCore.State.OK
                    ? UiKit.success(activity)
                    : s == AutoShopCore.State.FAILED
                            ? UiKit.danger(activity)
                            : s == AutoShopCore.State.NEED_USER
                                    ? UiKit.warning(activity)
                                    : UiKit.textPrimary(activity);
            TextView line = UiKit.label(activity,
                    AutoShopCore.stepLine(step, s,
                            details[step.ordinal()]),
                    14.5f, s == AutoShopCore.State.RUNNING, color);
            line.setSingleLine(false);
            line.setTextIsSelectable(true);
            line.setPadding(0, UiKit.dp(activity, 8), 0, 0);
            box.addView(line);
        }
        // The one user input: pick source when there is no site.
        if (waitingDeploy) {
            Button pick = UiKit.bigButton(activity, "上传源码 zip",
                    Color.parseColor("#1565C0"));
            pick.setOnClickListener(v -> {
                if (dialog != null) dialog.dismiss();
                activity.autoShopPickZip();
            });
            box.addView(pick);
            Button template = UiKit.secondaryBigButton(activity,
                    "没有源码，用现成的发卡商城模板");
            template.setOnClickListener(v -> {
                if (dialog != null) dialog.dismiss();
                activity.autoShopInstallTemplate();
            });
            box.addView(template);
        }
    }

    private static void showFinish(String siteName, String address,
                                   boolean configured,
                                   boolean fullyReady) {
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        root.setPadding(pad, UiKit.dp(activity, 8), pad,
                UiKit.dp(activity, 8));
        TextView body = UiKit.label(activity,
                AutoShopCore.finishBody(siteName, address, configured,
                        needUserLines),
                14.5f, false, UiKit.textPrimary(activity));
        body.setSingleLine(false);
        body.setTextIsSelectable(true);
        root.addView(body);

        Button copy = UiKit.bigButton(activity, "复制网址",
                Color.parseColor("#1565C0"));
        copy.setOnClickListener(v -> {
            if (UiKit.copyText(activity, "顾客网址", address)) {
                UiKit.toast(activity, "网址已复制，粘贴发给顾客就行："
                        + address);
            } else {
                UiKit.toast(activity, "复制没成功，长按网址手动复制："
                        + address);
            }
        });
        root.addView(copy);
        Button share = UiKit.secondaryBigButton(activity, "发给别人");
        share.setOnClickListener(v -> ShareKit.shareText(activity,
                AutoShopCore.shareText(siteName, address),
                "把网址发给顾客"));
        root.addView(share);
        if (payNoQr) {
            Button qr = UiKit.secondaryBigButton(activity,
                    "上传收款码");
            qr.setOnClickListener(v -> PayWatchUi.show(activity));
            root.addView(qr);
        } else if (payNeedUser) {
            Button go = UiKit.secondaryBigButton(activity,
                    "去开还差的开关");
            go.setOnClickListener(v -> PayWatchUi.show(activity));
            root.addView(go);
        }
        if (!configured) {
            Button domain = UiKit.secondaryBigButton(activity,
                    "配固定网址（填一次，网址一直不变）");
            domain.setOnClickListener(v -> activity.autoShopGoDomain());
            root.addView(domain);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog = new AlertDialog.Builder(activity)
                .setTitle(AutoShopCore.finishTitle(fullyReady))
                .setView(scroll)
                .setPositiveButton("完成", null)
                .show();
    }

    private static void fail(AutoShopCore.Step step, String reason,
                             String nextStep) {
        running = false;
        waitingDeploy = false;
        states[step.ordinal()] = AutoShopCore.State.FAILED;
        details[step.ordinal()] = reason == null ? "" : reason;
        AppState.appendLog(activity, "AI管家全自动开店失败："
                + AutoShopCore.failureText(step, reason, nextStep));
        Notify.system(activity, "全自动开店没完成",
                AutoShopCore.failureText(step, reason, nextStep));
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        if (activity == null || activity.isDestroyed()
                || activity.isFinishing()) return;
        final MainActivity a = activity;
        dialog = new AlertDialog.Builder(a)
                .setTitle(step.title + "这步没成功")
                .setMessage(AutoShopCore.failureText(step, reason,
                        nextStep))
                .setPositiveButton("再试一次", (d, w) -> start(a))
                .setNegativeButton("先关掉", null)
                .show();
    }

}
