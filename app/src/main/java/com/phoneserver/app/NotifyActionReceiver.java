package com.phoneserver.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

/**
 * Buttons on notifications (v2.6.4): 复制网址 / 打开网站.
 * Registered exported=false in the manifest; only this app's own
 * PendingIntents can trigger it. Only http/https URLs are acted on.
 */
public final class NotifyActionReceiver extends BroadcastReceiver {

    public static final String ACTION_COPY_URL =
            "com.phoneserver.app.NOTIFY_COPY_URL";
    public static final String ACTION_OPEN_URL =
            "com.phoneserver.app.NOTIFY_OPEN_URL";
    public static final String EXTRA_URL = "url";

    public static PendingIntent copyIntent(Context ctx, String url,
                                           int req) {
        Intent i = new Intent(ctx, NotifyActionReceiver.class)
                .setAction(ACTION_COPY_URL)
                .putExtra(EXTRA_URL, url);
        return PendingIntent.getBroadcast(ctx, req * 2 + 1, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    public static PendingIntent openIntent(Context ctx, String url,
                                           int req) {
        Intent i = new Intent(ctx, NotifyActionReceiver.class)
                .setAction(ACTION_OPEN_URL)
                .putExtra(EXTRA_URL, url);
        return PendingIntent.getBroadcast(ctx, req * 2 + 2, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;
        String url = intent.getStringExtra(EXTRA_URL);
        if (!isHttpUrl(url)) return;
        if (ACTION_COPY_URL.equals(intent.getAction())) {
            try {
                boolean ok = UiKit.copyText(ctx, "手机服务器网址", url);
                Toast.makeText(ctx, ok
                                ? "网址已复制：" + url
                                : "复制没成功，打开 APP 长按网址复制。",
                        Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) { }
        } else if (ACTION_OPEN_URL.equals(intent.getAction())) {
            try {
                Intent view = new Intent(Intent.ACTION_VIEW,
                        Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(view);
            } catch (Exception e) {
                Toast.makeText(ctx, "打不开这个网址：" + url,
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    static boolean isHttpUrl(String url) {
        return url != null && (url.startsWith("http://")
                || url.startsWith("https://"));
    }
}
