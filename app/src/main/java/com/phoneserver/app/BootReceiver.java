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
        // v6.7.4 audit #20: alarms do not survive reboot or
        // update; re-arm health checks even when the server
        // itself is not auto-started.
        CapabilityRunner.scheduleHealthAlarm(context);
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
