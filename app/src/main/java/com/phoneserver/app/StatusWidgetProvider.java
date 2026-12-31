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
 * current site. Reads the snapshot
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
        // v6.8.0 audit #20: never repeat a stale snapshot's
        // 运行中. Live state wins; a fresh snapshot shows its
        // age; older than CapabilityCore.WIDGET_FRESH_MS the
        // widget says 状态未知 instead of guessing.
        long snapshotAt = AppState.safeLong(ctx, "widget_at", 0);
        boolean snapshotOn = AppState.safeBoolean(ctx,
                "widget_server_on", false);
        boolean snapshotTunnelOn = AppState.safeBoolean(ctx,
                "widget_tunnel_on", false);
        String site = AppState.safeString(ctx, "widget_site", "");
        views.setTextViewText(R.id.widget_server,
                com.phoneserver.app.core.CapabilityCore
                        .widgetServerLine(
                                ServerService.isRunning(),
                                ServerService.tunnelState()
                                        == ServerService.TunnelState.ON,
                                snapshotAt, snapshotOn,
                                snapshotTunnelOn,
                                System.currentTimeMillis()));
        views.setTextViewText(R.id.widget_site,
                "网站：" + (site.isEmpty() ? "还没有网站" : site));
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
