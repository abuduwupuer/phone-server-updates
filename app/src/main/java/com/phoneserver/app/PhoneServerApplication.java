package com.phoneserver.app;

import android.app.Application;
import android.content.Context;

/**
 * Installs the crash logger for every process entry point, not
 * just MainActivity: boot autostart, foreground-service restart
 * and notification actions can all start the process with no
 * Activity, and a crash there used to leave no evidence in
 * 监控→监控记录. The previous handler still runs; crashes are
 * recorded, never swallowed.
 */
public class PhoneServerApplication extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        installCrashLogger(this);
        // v6.7.4 audit #20: re-arm the health-check alarm on
        // every process start (update / kill / reboot paths
        // that never open the UI included).
        CapabilityRunner.scheduleHealthAlarm(this);
    }

    static void installCrashLogger(Context ctx) {
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        if (prev != null && prev.getClass().getName()
                .contains("phoneserver")) {
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        Thread.setDefaultUncaughtExceptionHandler((thread, err) -> {
            try {
                AppState.appendLog(appCtx, "APP 崩溃了（"
                        + thread.getName() + "）：" + err
                        + "。重新打开 APP 后把这条截图发我。");
                // v6.5.2: next open shows a workbench banner
                // straight to the run log.
                AppState.markCrashPending(appCtx, String.valueOf(err));
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(thread, err);
        });
    }
}
