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
        // v3.5.0: any process entry (boot, service restart,
        // notification action) flushes persisted payment
        // receipts; no-op when the outbox is empty.
        try { PayWatch.kickOutbox(this); } catch (Throwable ignored) { }
        // v4.1.4: payment listener self-heal heartbeat, whatever
        // entry point started this process.
        try { PayHeal.ensureConnected(this, "APP启动"); }
        catch (Throwable ignored) { }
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
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(thread, err);
        });
    }
}
