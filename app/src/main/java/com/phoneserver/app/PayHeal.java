package com.phoneserver.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

import com.phoneserver.app.core.PayHealCore;
import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.SiteStore;

/**
 * v4.1.4 收款自愈 + 一键开通 (Android side; decisions in
 * {@link PayHealCore}).
 *
 * The listener used to stay deaf after a system disconnect
 * until the user toggled notification access off/on by hand —
 * "一直连不上有点难受". Now a dropped connection repairs
 * itself: requestRebind with backoff, then toggling our own
 * listener component to force a fresh bind, then slow
 * background retries forever. Only when a full cycle fails
 * does the UI ask the user to visit system settings.
 *
 * A 60s heartbeat watchdog (started from Application, boot,
 * server start and the payment pages) notices a silent drop
 * even when no disconnect callback arrived. One-tap setup
 * flips the listener switch, binds the current shop, makes
 * sure a secret exists and syncs the QR codes, so the only
 * steps left for the user are the ones no app can do itself.
 */
public final class PayHeal {

    private static final String PREF_ATTEMPTS = "payheal_attempts";
    private static final String PREF_LAST_AT = "payheal_last_at";
    private static final String PREF_EXHAUSTED = "payheal_exhausted";
    private static final String PREF_LAST_LINE = "payheal_last_line";

    private static final Handler MAIN =
            new Handler(Looper.getMainLooper());
    private static boolean watchdogOn = false;
    private static boolean cycleScheduled = false;
    private static Context appCtx = null;

    private PayHeal() { }

    private static ComponentName listenerComponent(Context ctx) {
        return new ComponentName(ctx, PayWatchService.class);
    }

    // ---- state for the UI --------------------------------------

    public static int attempts(Context ctx) {
        return AppState.safeInt(ctx, PREF_ATTEMPTS, 0);
    }

    public static boolean exhausted(Context ctx) {
        return PayHealCore.exhausted(PayWatch.enabled(ctx),
                PayWatch.notificationAccessGranted(ctx),
                PayWatch.listenerConnected(), attempts(ctx))
                || (AppState.safeBoolean(ctx, PREF_EXHAUSTED, false)
                        && PayWatch.enabled(ctx)
                        && PayWatch.notificationAccessGranted(ctx)
                        && !PayWatch.listenerConnected());
    }

    /** A repair cycle is running (or due) right now. */
    public static boolean healing(Context ctx) {
        return PayWatch.enabled(ctx)
                && PayWatch.notificationAccessGranted(ctx)
                && !PayWatch.listenerConnected()
                && !exhausted(ctx);
    }

    /** Last repair outcome in plain words, "" when none yet. */
    public static String lastLine(Context ctx) {
        String s = AppState.safeString(ctx, PREF_LAST_LINE, "");
        return s == null ? "" : s;
    }

    private static void note(Context ctx, String line) {
        AppState.prefs(ctx).edit()
                .putString(PREF_LAST_LINE, line).apply();
        try { AppState.appendLog(ctx, line); } catch (Throwable ignored) { }
    }

    // ---- entry points ------------------------------------------

    /**
     * Make sure the listener is (getting) connected. Safe to
     * call from anywhere, any number of times: no-op when
     * payment is off, already connected, or access was never
     * granted (that one step is the user's).
     */
    public static synchronized void ensureConnected(Context ctx,
            String reason) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        startWatchdog(appCtx);
        if (!PayWatch.enabled(appCtx)
                || !PayWatch.notificationAccessGranted(appCtx)
                || PayWatch.listenerConnected()) {
            return;
        }
        scheduleCycle(appCtx, reason);
    }

    /** Listener connected again: reset the repair cycle. */
    public static synchronized void onConnected(Context ctx) {
        if (ctx == null) return;
        boolean wasRepairing = attempts(ctx) > 0
                || AppState.safeBoolean(ctx, PREF_EXHAUSTED, false);
        AppState.prefs(ctx).edit()
                .putInt(PREF_ATTEMPTS, 0)
                .putBoolean(PREF_EXHAUSTED, false)
                .apply();
        cycleScheduled = false;
        if (wasRepairing) {
            note(ctx, "收款连接已自动修复，连上了。");
        }
    }

    /** 60s heartbeat: catch silent drops, slow-retry forever. */
    public static synchronized void startWatchdog(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        if (watchdogOn) return;
        watchdogOn = true;
        MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    Context c = appCtx;
                    if (c != null && PayWatch.enabled(c)
                            && PayWatch.notificationAccessGranted(c)
                            && !PayWatch.listenerConnected()) {
                        // Heartbeat found it dead: repair, but
                        // respect the backoff / slow-retry pace.
                        long last = AppState.safeLong(
                                c, PREF_LAST_AT, 0);
                        if (PayHealCore.healDue(
                                System.currentTimeMillis(), last,
                                attempts(c))) {
                            scheduleCycle(c, "心跳发现断开");
                        }
                    }
                } catch (Throwable ignored) { }
                MAIN.postDelayed(this, PayHealCore.WATCHDOG_MS);
            }
        }, PayHealCore.WATCHDOG_MS);
    }

    // ---- repair cycle ------------------------------------------

    private static synchronized void scheduleCycle(Context ctx,
            String reason) {
        if (cycleScheduled) return;
        cycleScheduled = true;
        long delay = PayHealCore.delayBeforeAttempt(attempts(ctx));
        MAIN.postDelayed(() -> {
            synchronized (PayHeal.class) { cycleScheduled = false; }
            runAttempt(ctx, reason);
        }, delay);
    }

    private static void runAttempt(Context ctx, String reason) {
        try {
            if (!PayWatch.enabled(ctx)
                    || !PayWatch.notificationAccessGranted(ctx)
                    || PayWatch.listenerConnected()) {
                return;
            }
            int tries = attempts(ctx);
            PayHealCore.Action action = PayHealCore.nextAction(
                    true, true, false, tries);
            AppState.prefs(ctx).edit()
                    .putLong(PREF_LAST_AT, System.currentTimeMillis())
                    .putInt(PREF_ATTEMPTS, tries + 1)
                    .apply();
            switch (action) {
                case REBIND:
                    requestRebindNow(ctx);
                    note(ctx, "收款连接断了，正在自动修复（第 "
                            + (tries + 1) + " 次尝试）。");
                    break;
                case TOGGLE_COMPONENT:
                    toggleComponent(ctx);
                    note(ctx, "收款连接还没恢复，正在重启收款监听"
                            + "自动修复。");
                    break;
                case NEED_USER:
                    AppState.prefs(ctx).edit()
                            .putBoolean(PREF_EXHAUSTED, true).apply();
                    note(ctx, "收款连接自动修复没成功：请到收款页"
                            + "点按钮，去系统设置里把「手机服务器」"
                            + "的通知使用权关掉再打开。后台还会"
                            + "慢慢自己重试。");
                    break;
                default:
                    return;
            }
            // Next step of the cycle (backoff, then slow retry).
            scheduleCycle(ctx, reason);
        } catch (Throwable e) {
            try {
                AppState.appendLog(ctx,
                        "收款自动修复出错（已拦下）：" + e);
            } catch (Throwable ignored) { }
        }
    }

    /** Ask the system to rebind our listener right now. */
    public static void requestRebindNow(Context ctx) {
        try {
            NotificationListenerService.requestRebind(
                    listenerComponent(ctx));
        } catch (Throwable ignored) { }
    }

    /**
     * Disable + re-enable our own listener component. The
     * notification-access grant is stored by component name
     * and survives this; the system binds the listener fresh,
     * which clears the stuck state rebind alone cannot.
     */
    public static void toggleComponent(Context ctx) {
        final Context app = ctx.getApplicationContext();
        try {
            PackageManager pm = app.getPackageManager();
            ComponentName cn = listenerComponent(app);
            pm.setComponentEnabledSetting(cn,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
            MAIN.postDelayed(() -> {
                try {
                    pm.setComponentEnabledSetting(cn,
                            PackageManager
                                    .COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP);
                } catch (Throwable ignored) { }
                MAIN.postDelayed(() -> requestRebindNow(app), 1200);
            }, 800);
        } catch (Throwable ignored) { }
    }

    // ---- one-tap setup / auto fix ------------------------------

    /**
     * Everything the APP can do alone, done silently: bind the
     * current shop when nothing is bound (never rebind away
     * from a deleted binding — that stays a human choice),
     * make sure a secret exists, turn the listener switch on
     * when a QR code is already uploaded, sync QR copies to
     * the shop, flush the outbox, kick the repair cycle.
     * Returns true when a QR code exists.
     */
    public static boolean autoSetup(Context ctx) {
        boolean hasQr = PayWatch.hasQr(ctx, PayQrCore.CHANNEL_WECHAT)
                || PayWatch.hasQr(ctx, PayQrCore.CHANNEL_ALIPAY);
        try {
            if (PayWatch.boundSiteId(ctx).isEmpty()) {
                String current = AppState.currentSiteId(ctx);
                SiteStore.Site site = current == null
                        || current.isEmpty() ? null
                        : PayWatch.store(ctx).loadSite(current);
                if (site != null) {
                    PayWatch.setBoundSiteId(ctx, site.id);
                }
            }
            PayWatch.ensureSecret(ctx);
            if (hasQr && !PayWatch.enabled(ctx)) {
                PayWatch.setEnabled(ctx, true);
            }
        } catch (Throwable ignored) { }
        // File sync off the main thread; outcome lands in the
        // usual sync status line.
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try { PayWatch.syncToBoundSite(app); }
            catch (Throwable ignored) { }
        }, "payheal-sync").start();
        try { PayWatch.kickOutbox(ctx); } catch (Throwable ignored) { }
        ensureConnected(ctx, "一键开通");
        return hasQr;
    }

    /**
     * The one button: auto-setup, then repair the connection
     * in front of the user. Only falls back to system settings
     * when automatic repair truly cannot fix it (access never
     * granted, or a full cycle already failed). {@code done}
     * runs on the main thread after each visible change so the
     * page can repaint; may run more than once.
     */
    public static void autoFix(Activity activity, Runnable done) {
        autoFix(activity, done, true);
    }

    public static void autoFix(Activity activity, Runnable done,
            boolean openCentreIfNoQr) {
        boolean hasQr = autoSetup(activity);
        if (done != null) done.run();
        if (!hasQr) {
            UiKit.toast(activity,
                    "先上传一张微信或支付宝收款码，其余的 APP 自己开。");
            if (openCentreIfNoQr) PayWatchUi.show(activity);
            return;
        }
        if (!PayWatch.notificationAccessGranted(activity)) {
            openListenerSettings(activity,
                    "找到「手机服务器」，打开它的通知使用权，"
                            + "回来就自动连上，不用再点别的。");
            return;
        }
        if (PayWatch.listenerConnected()) {
            UiKit.toast(activity,
                    "监听已连接。还没有真实到账测试前，不能说收款正常，请测一笔小额到账。");
            return;
        }
        // Force a fresh cycle now instead of waiting out backoff.
        AppState.prefs(activity).edit()
                .putInt(PREF_ATTEMPTS, 0)
                .putBoolean(PREF_EXHAUSTED, false)
                .apply();
        synchronized (PayHeal.class) { cycleScheduled = false; }
        UiKit.toast(activity, "正在自动修复收款连接，稍等几秒…");
        requestRebindNow(activity);
        pollConnected(activity, done, 0);
    }

    /** Wait for the rebind; escalate once, then hand to user. */
    private static void pollConnected(Activity activity,
            Runnable done, int stage) {
        MAIN.postDelayed(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            if (PayWatch.listenerConnected()) {
                onConnected(activity);
                UiKit.toast(activity, "修好了，收款已连上。");
                if (done != null) done.run();
                return;
            }
            if (stage == 0) {
                toggleComponent(activity);
                pollConnected(activity, done, 1);
                return;
            }
            AppState.prefs(activity).edit()
                    .putBoolean(PREF_EXHAUSTED, true)
                    .putInt(PREF_ATTEMPTS,
                            PayHealCore.REBIND_TRIES + 1)
                    .apply();
            if (done != null) done.run();
            openListenerSettings(activity,
                    "自动修复没成功：把「手机服务器」的通知使用权"
                            + "关掉再打开，回来就连上了。");
            // Background slow retry keeps going regardless.
            ensureConnected(activity, "手动修复未成功");
        }, stage == 0 ? 3500 : 5000);
    }

    private static void openListenerSettings(Activity activity,
            String guidance) {
        try {
            activity.startActivity(new Intent(
                    Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            UiKit.toast(activity, guidance);
        } catch (Exception e) {
            UiKit.toast(activity,
                    "打不开系统设置，请到手机设置里搜「通知使用权」，"
                            + "允许「手机服务器」读取通知。");
        }
    }
}
