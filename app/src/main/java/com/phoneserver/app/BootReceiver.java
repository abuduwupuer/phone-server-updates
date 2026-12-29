package com.phoneserver.app;

import com.phoneserver.app.core.ErrorCore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restarts the server after reboot when the user enabled autostart. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        boolean booted = Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction());
        // An in-app update kills the process; bring a running site back.
        boolean updated = Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction());
        if (!booted && !updated) return;
        // v3.5.0: receipts persisted before the reboot/update get
        // delivered even when the server itself does not autostart
        // (the drain defers until the site is running).
        try { PayWatch.kickOutbox(context); } catch (Throwable ignored) { }
        // v4.1.4:开机/更新后自动拉起收款监听（不依赖网站自启）。
        try { PayHeal.ensureConnected(context,
                booted ? "开机" : "应用更新"); }
        catch (Throwable ignored) { }
        try {
            if (booted && !AppState.autostart(context)) return;
            if (!AppState.wasRunning(context)) return;
            ServerService.start(context);
            BackupManager.maybeDailySnapshot(context);
            AppState.appendLog(context, booted ? "开机自启：已尝试恢复服务器"
                    : "应用更新完成：已尝试恢复服务器");
        } catch (Throwable e) {
            try {
                AppState.appendLog(context, ErrorCore.plain(booted ? "开机自启失败" : "更新后恢复失败",
                        e instanceof Exception ? (Exception) e
                                : new Exception(e))
                        + "（部分手机需要在系统设置里允许自启动）");
            } catch (Throwable ignored) { }
        }
    }
}
