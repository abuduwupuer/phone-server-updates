package com.phoneserver.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * v6.8.0 audit #20: health-check alarm entry point. Runs even
 * when the server (and its in-process tick) is dead, which is
 * exactly when the 网站打不开 alert matters. Re-arms the next
 * alarm after every check; a user-stopped server stays silent
 * inside CapabilityRunner.maybeHealthCheck.
 */
public class HealthCheckReceiver extends BroadcastReceiver {

    public static final String ACTION =
            "com.phoneserver.app.HEALTH_CHECK";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        final PendingResult pending = goAsync();
        Thread t = new Thread(() -> {
            try {
                CapabilityRunner.maybeHealthCheck(appCtx);
            } catch (Throwable ignored) {
            } finally {
                CapabilityRunner.scheduleHealthAlarm(appCtx);
                try { pending.finish(); } catch (Throwable ignored) { }
            }
        }, "health-check");
        t.setDaemon(true);
        t.start();
    }
}
