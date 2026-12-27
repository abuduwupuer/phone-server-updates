package com.phoneserver.app;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;

import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.PaySetupCore;
import com.phoneserver.app.core.SiteStore;

/**
 * v2.10: reads the REAL phone state behind every
 * {@link PaySetupCore.Item} so the 收款开通检查 checklist never
 * shows a fake green tick. Only the two in-app notice switches
 * (WeChat / Alipay) and autostart cannot be read by another app;
 * those use the user's remembered "我开好了" confirmation.
 */
public final class PaySetupCheck {

    private PaySetupCheck() { }

    /** done[] indexed by PaySetupCore.Item ordinal. */
    public static boolean[] doneStates(Context ctx) {
        boolean[] done = new boolean[PaySetupCore.itemCount()];
        done[PaySetupCore.Item.QR_WECHAT.ordinal()] =
                PayWatch.qrSyncedToSite(ctx, PayQrCore.CHANNEL_WECHAT);
        done[PaySetupCore.Item.QR_ALIPAY.ordinal()] =
                PayWatch.qrSyncedToSite(ctx, PayQrCore.CHANNEL_ALIPAY);
        done[PaySetupCore.Item.LISTENER_ACCESS.ordinal()] =
                PayWatch.notificationAccessGranted(ctx);
        done[PaySetupCore.Item.LISTENER_ON.ordinal()] =
                PayWatch.enabled(ctx);
        SiteStore.Site site = PayWatch.boundSite(ctx);
        String boundId = PayWatch.boundSiteId(ctx);
        // Strict: the bound id must still resolve to that same
        // site. boundSite() silently falls back to the current
        // site when the bound one was deleted; that fallback must
        // not read as "bound correctly".
        done[PaySetupCore.Item.BIND_SITE.ordinal()] = site != null
                && !boundId.isEmpty() && boundId.equals(site.id);
        done[PaySetupCore.Item.SECRET_TESTED.ordinal()] =
                !PayWatch.secret(ctx).isEmpty()
                        && PayWatch.testPassedAt(ctx) > 0;
        done[PaySetupCore.Item.WECHAT_NOTICE.ordinal()] =
                PayWatch.setupManualDone(ctx, "wechat_notice");
        done[PaySetupCore.Item.ALIPAY_NOTICE.ordinal()] =
                PayWatch.setupManualDone(ctx, "alipay_notice");
        done[PaySetupCore.Item.APP_NOTIFICATION.ordinal()] =
                appNotificationsOn(ctx);
        PowerManager pm = (PowerManager)
                ctx.getSystemService(Context.POWER_SERVICE);
        done[PaySetupCore.Item.BATTERY.ordinal()] = pm != null
                && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        done[PaySetupCore.Item.AUTOSTART.ordinal()] =
                AppState.safeBoolean(ctx, "setup_autostart_done", false);
        done[PaySetupCore.Item.SERVER_RUNNING.ordinal()] =
                ServerService.isRunning();
        done[PaySetupCore.Item.PUBLIC_URL.ordinal()] =
                ServerService.tunnelState()
                        == ServerService.TunnelState.ON
                        && !ServerService.tunnelUrl().isEmpty();
        return done;
    }

    /** skipped[] indexed by ordinal ("我不用这个"). */
    public static boolean[] skippedStates(Context ctx) {
        boolean[] skipped = new boolean[PaySetupCore.itemCount()];
        for (PaySetupCore.Item item : PaySetupCore.Item.values()) {
            skipped[item.ordinal()] = item.skippable
                    && PayWatch.setupSkipped(ctx, item.name());
        }
        return skipped;
    }

    public static int missingCount(Context ctx) {
        return PaySetupCore.missingCount(
                doneStates(ctx), skippedStates(ctx));
    }

    /** Workbench / card one-liner, from real state. */
    public static String summaryLine(Context ctx) {
        return PaySetupCore.summaryLine(
                doneStates(ctx), skippedStates(ctx));
    }

    public static boolean appNotificationsOn(Context ctx) {
        boolean granted = Build.VERSION.SDK_INT < 33
                || ctx.checkSelfPermission(
                        Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
        NotificationManager nm = ctx.getSystemService(
                NotificationManager.class);
        if (nm != null && !nm.areNotificationsEnabled()) granted = false;
        // The in-app pay-notification switch and the system
        // pay_event channel can each silence arrival alerts even
        // when the app-level permission is on.
        if (!Notify.isEnabled(ctx, Notify.KEY_NOTIFY_PAY)) {
            granted = false;
        }
        if (nm != null) {
            android.app.NotificationChannel ch =
                    nm.getNotificationChannel(Notify.CHANNEL_PAY);
            if (ch != null && ch.getImportance()
                    == NotificationManager.IMPORTANCE_NONE) {
                granted = false;
            }
        }
        return granted;
    }
}
