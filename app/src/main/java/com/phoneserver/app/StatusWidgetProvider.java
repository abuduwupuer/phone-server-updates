package com.phoneserver.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * v4.1 stage 2: home-screen widget — server online state,
 * current site, payment-listener state. Reads the snapshot
 * MetricsStore writes (plus live service state when the
 * process is alive); tapping opens the workbench. Shows
 * 未知/暂不可用 rather than guessing when no snapshot exists.
 */
public class StatusWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager,
                         int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, buildViews(context));
        }
    }

    static RemoteViews buildViews(Context ctx) {
        RemoteViews views = new RemoteViews(ctx.getPackageName(),
                R.layout.widget_status);
        boolean known = AppState.prefs(ctx).contains("widget_at");
        boolean serverOn = known
                ? AppState.safeBoolean(ctx, "widget_server_on", false)
                : ServerService.isRunning();
        boolean tunnelOn = AppState.safeBoolean(ctx,
                "widget_tunnel_on", false);
        String site = AppState.safeString(ctx, "widget_site", "");
        boolean payOn = AppState.safeBoolean(ctx, "widget_pay_on",
                false);
        views.setTextViewText(R.id.widget_server,
                "服务器：" + (serverOn
                        ? (tunnelOn ? "运行中 · 外网已开" : "运行中")
                        : "已停止"));
        views.setTextViewText(R.id.widget_site,
                "网站：" + (site.isEmpty() ? "还没有网站" : site));
        views.setTextViewText(R.id.widget_pay,
                "收款监听：" + (payOn ? "监听中" : "未开启/未连接"));
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 4101, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_root, pi);
        return views;
    }

    /** Refresh every placed widget (no-op when none placed). */
    public static void refreshAll(Context ctx) {
        try {
            AppWidgetManager manager = AppWidgetManager
                    .getInstance(ctx);
            int[] ids = manager.getAppWidgetIds(new ComponentName(
                    ctx, StatusWidgetProvider.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews views = buildViews(ctx);
            for (int id : ids) manager.updateAppWidget(id, views);
        } catch (Throwable ignored) { }
    }
}
