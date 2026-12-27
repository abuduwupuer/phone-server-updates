package com.phoneserver.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;

/**
 * Unified notifications (v2.6.4). Before this, the foreground-service
 * notification used the old green system upload icon, which did not
 * match the aurora launcher icon, and there were no event
 * notifications at all (payment confirmed, URL changed, backup done
 * were only visible inside the app log).
 *
 * Channels (user can mute each one in system settings, and each
 * event type also has an in-app switch preference, default on):
 *   server_status_v2  ongoing foreground-service status (LOW, silent)
 *   pay_event_v2      collection auto-confirmed (HIGH, heads-up)
 *   order_event_v2    new order (DEFAULT) - channel + switch ready;
 *                  the app has no new-order source yet, see PayWatch
 *   channel_event_v2  public URL changed / expiring / tunnel dropped
 *   system_event_v2   server failed, auto backup done, ...
 *
 * Switch preference keys (in AppState.prefs, all default true):
 *   notify_pay / notify_order / notify_channel / notify_system
 * The settings UI only has to write those booleans; event() checks
 * them before posting.
 */
public final class Notify {

    public static final String CHANNEL_SERVER = "server_status_v2";
    public static final String CHANNEL_PAY = "pay_event_v2";
    public static final String CHANNEL_ORDER = "order_event_v2";
    public static final String CHANNEL_CHANNEL = "channel_event_v2";
    public static final String CHANNEL_SYSTEM = "system_event_v2";

    /** Ongoing server notification; id kept from before v2.6.4. */
    public static final int ID_SERVER = 1001;
    /** Fixed ids so a newer event replaces the stale one of its kind. */
    public static final int ID_CHANNEL_EVENT = 2003;
    public static final int ID_SYSTEM_EVENT = 2005;
    // Pay / order events get fresh ids (see freshId) so consecutive
    // payments stack instead of overwriting each other.

    public static final String KEY_NOTIFY_PAY = "notify_pay";
    public static final String KEY_NOTIFY_ORDER = "notify_order";
    public static final String KEY_NOTIFY_CHANNEL = "notify_channel";
    public static final String KEY_NOTIFY_SYSTEM = "notify_system";

    /** Pre-v2.6.4 channel id, deleted on first ensureChannels. */
    private static final String LEGACY_CHANNEL = "phone_server";

    /**
     * Pre-v2.10.9 channel ids. v2.10.9 renamed every channel with
     * a _v2 suffix because the user's vivo OriginOS shade kept
     * showing a green themed tile on the left of notifications
     * even after the small icon became a full-color bitmap
     * (v2.10.8): the shade seems to cache per-channel icon
     * rendering, and/or to use the adaptive icon's monochrome
     * layer (also removed in v2.10.9). Fresh ids + no monochrome
     * layer leave it nothing green to show. ensureChannels copies
     * the user's per-channel settings (importance, sound,
     * vibration, lights, badge) from each old id to its _v2
     * successor before deleting the old id, so a muted channel
     * stays muted. In-app notify switches are preferences and
     * are not touched.
     */
    private static final String[] LEGACY_CHANNELS_V1 = {
            "server_status", "pay_event", "order_event",
            "channel_event", "system_event"};
    private static final String[] CHANNELS_V2 = {
            CHANNEL_SERVER, CHANNEL_PAY, CHANNEL_ORDER,
            CHANNEL_CHANNEL, CHANNEL_SYSTEM};

    private Notify() { }

    // ---- switches ----

    /** In-app switch for a preference key; default on. */
    public static boolean isEnabled(Context ctx, String key) {
        if (ctx == null || key == null) return true;
        try {
            return AppState.safeBoolean(ctx, key, true);
        } catch (Exception e) {
            return true;
        }
    }

    public static void setEnabled(Context ctx, String key, boolean on) {
        AppState.prefs(ctx).edit().putBoolean(key, on).apply();
    }

    /** Switch key governing a channel, or null (always allowed). */
    public static String switchKeyFor(String channelId) {
        if (CHANNEL_PAY.equals(channelId)) return KEY_NOTIFY_PAY;
        if (CHANNEL_ORDER.equals(channelId)) return KEY_NOTIFY_ORDER;
        if (CHANNEL_CHANNEL.equals(channelId)) return KEY_NOTIFY_CHANNEL;
        if (CHANNEL_SYSTEM.equals(channelId)) return KEY_NOTIFY_SYSTEM;
        return null; // server_status_v2 is the foreground-service notice
    }

    // ---- channels ----

    public static void ensureChannels(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = ctx.getSystemService(
                NotificationManager.class);
        if (nm == null) return;
        try {
            nm.deleteNotificationChannel(LEGACY_CHANNEL);
        } catch (Exception ignored) { }
        migrateLegacyChannels(nm);
        create(nm, CHANNEL_SERVER, "服务器运行状态",
                NotificationManager.IMPORTANCE_LOW,
                "服务器运行时常驻显示站点、网址、访问数和收款情况");
        create(nm, CHANNEL_PAY, "收款到账",
                NotificationManager.IMPORTANCE_HIGH,
                "微信/支付宝到账并自动发卡或充值成功时提醒");
        create(nm, CHANNEL_ORDER, "新订单",
                NotificationManager.IMPORTANCE_DEFAULT,
                "网站有新订单时提醒");
        create(nm, CHANNEL_CHANNEL, "网址变化",
                NotificationManager.IMPORTANCE_DEFAULT,
                "外网网址换新、即将到期或通道断开时提醒，记得把新网址发给别人");
        create(nm, CHANNEL_SYSTEM, "系统提醒",
                NotificationManager.IMPORTANCE_DEFAULT,
                "服务器异常停止、自动备份完成等提醒");
    }

    /**
     * One-time v1 -> _v2 channel migration (v2.10.9): for each old
     * channel that still exists, remember its user settings, then
     * delete it; create() applies the remembered settings to the
     * new channel. Runs on every ensureChannels but is a no-op
     * once the old ids are gone. Settings that cannot be copied
     * through the public API (per-channel lock-screen visibility
     * choices beyond importance) reset to defaults; importance,
     * sound, vibration, lights and badge are preserved.
     */
    private static final java.util.Map<String, NotificationChannel>
            migratedSettings = new java.util.HashMap<>();

    private static void migrateLegacyChannels(NotificationManager nm) {
        for (int i = 0; i < LEGACY_CHANNELS_V1.length; i++) {
            try {
                NotificationChannel old = nm.getNotificationChannel(
                        LEGACY_CHANNELS_V1[i]);
                if (old != null) {
                    synchronized (migratedSettings) {
                        migratedSettings.put(CHANNELS_V2[i], old);
                    }
                    nm.deleteNotificationChannel(LEGACY_CHANNELS_V1[i]);
                }
            } catch (Exception ignored) { }
        }
    }

    private static void create(NotificationManager nm, String id,
                               String name, int importance, String desc) {
        NotificationChannel old;
        synchronized (migratedSettings) {
            old = migratedSettings.remove(id);
        }
        int imp = importance;
        if (old != null && nm.getNotificationChannel(id) == null
                && old.getImportance()
                        != NotificationManager.IMPORTANCE_UNSPECIFIED) {
            // Preserve a user-muted / user-raised channel.
            imp = old.getImportance();
        }
        NotificationChannel ch = new NotificationChannel(id, name, imp);
        ch.setDescription(desc);
        if (imp <= NotificationManager.IMPORTANCE_LOW) {
            ch.setShowBadge(false);
        }
        if (old != null && nm.getNotificationChannel(id) == null) {
            try {
                ch.setSound(old.getSound(),
                        old.getAudioAttributes());
                ch.enableVibration(old.shouldVibrate());
                if (old.getVibrationPattern() != null) {
                    ch.setVibrationPattern(old.getVibrationPattern());
                }
                ch.enableLights(old.shouldShowLights());
                ch.setLightColor(old.getLightColor());
                ch.setShowBadge(old.canShowBadge());
                ch.setBypassDnd(old.canBypassDnd());
                ch.setLockscreenVisibility(
                        old.getLockscreenVisibility());
            } catch (Exception ignored) { }
        }
        nm.createNotificationChannel(ch);
    }

    // ---- icons ----

    private static volatile Bitmap largeIconCache;
    private static volatile boolean largeIconTried;

    /**
     * Aurora launcher icon as the large icon, or null. On API 26+
     * R.mipmap.ic_launcher is an adaptive-icon XML, which
     * BitmapFactory cannot decode (returns null), so fall back to
     * rendering the drawable; if that also fails, no large icon.
     */
    public static Bitmap largeIcon(Context ctx) {
        if (largeIconTried) return largeIconCache;
        synchronized (Notify.class) {
            if (largeIconTried) return largeIconCache;
            largeIconTried = true;
            try {
                Bitmap bmp = BitmapFactory.decodeResource(
                        ctx.getResources(), R.mipmap.ic_launcher);
                if (bmp == null) {
                    Drawable d = ctx.getDrawable(R.mipmap.ic_launcher);
                    if (d != null) {
                        int size = 192;
                        bmp = Bitmap.createBitmap(size, size,
                                Bitmap.Config.ARGB_8888);
                        Canvas canvas = new Canvas(bmp);
                        d.setBounds(0, 0, size, size);
                        d.draw(canvas);
                    }
                }
                largeIconCache = bmp;
            } catch (Exception e) {
                largeIconCache = null;
            }
            return largeIconCache;
        }
    }

    // ---- building / posting ----

    private static volatile Bitmap smallIconCache;
    private static volatile boolean smallIconTried;

    /**
     * Full-color small-icon bitmap (v2.10.8). The old white-on-
     * transparent silhouette PNG (v2.10.2; v2.10.6 claimed a baked
     * blue tile but the pixels were still white+transparent) is
     * rendered by the user's vivo OriginOS shade as a white glyph
     * on vivo's own GREEN tile, ignoring setColor. The new
     * ic_stat_server.png is the aurora artwork on an opaque
     * blue-purple gradient (alpha 255 everywhere, verified by
     * pixel stats in scripts/render-notify-icon-v2108.py), and it
     * is handed over as a bitmap Icon instead of a resource id:
     * OEM shades that show app icons in color (as vivo does for
     * other apps in the user's screenshot) display a bitmap small
     * icon as-is, while a resource silhouette gets recolored.
     * No setColor either, so nothing invites a tinting path.
     */
    public static Bitmap smallIconBitmap(Context ctx) {
        if (smallIconTried) return smallIconCache;
        synchronized (Notify.class) {
            if (smallIconTried) return smallIconCache;
            smallIconTried = true;
            try {
                smallIconCache = BitmapFactory.decodeResource(
                        ctx.getResources(), R.drawable.ic_stat_server);
            } catch (Exception e) {
                smallIconCache = null;
            }
            return smallIconCache;
        }
    }

    /**
     * Small icon (v2.10.9): the launcher mipmap resource itself.
     * Round 3 of the green-icon saga: v2.10.8's full-color bitmap
     * small icon still showed green on the user's vivo (20:04
     * screenshot, notification 2 minutes old), which means the
     * OriginOS shade does not use the small icon for the left
     * tile at all — it renders the app icon, and with a
     * monochrome adaptive layer present it used that layer on
     * its own green tile. v2.10.9 therefore (a) removes the
     * monochrome layer, (b) points the small icon at
     * @mipmap/ic_launcher so every path resolves to the same
     * full-color aurora artwork other apps show in that shade,
     * and (c) renames the channels (_v2) to drop any cached
     * per-channel rendering. The v2.10.8 bitmap stays as the
     * fallback if resource creation ever fails.
     */
    public static Icon smallIcon(Context ctx) {
        try {
            return Icon.createWithResource(ctx, R.mipmap.ic_launcher);
        } catch (Exception e) {
            Bitmap bmp = smallIconBitmap(ctx);
            if (bmp != null && Build.VERSION.SDK_INT >= 23) {
                return Icon.createWithBitmap(bmp);
            }
            return Icon.createWithResource(ctx,
                    R.drawable.ic_stat_server);
        }
    }

    /** Builder pre-filled with the server small icon + large icon. */
    public static Notification.Builder builder(Context ctx,
                                               String channelId) {
        ensureChannels(ctx);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, channelId)
                : new Notification.Builder(ctx);
        // Every notification in the app goes through this builder
        // (foreground service, events, update download, backup,
        // abnormal-stop). v2.10.9: small icon is the launcher
        // mipmap (see smallIcon), large icon stays the aurora
        // artwork on the right (user never objected to it), and
        // setColor is back to steady blue as a belt-and-braces
        // tint for any shade that masks the icon: blue, never
        // vivo's green.
        if (Build.VERSION.SDK_INT >= 23) {
            b.setSmallIcon(smallIcon(ctx));
        } else {
            b.setSmallIcon(R.mipmap.ic_launcher);
        }
        b.setColor(0xFF335C7D);
        b.setShowWhen(true)
                .setWhen(System.currentTimeMillis());
        Bitmap large = largeIcon(ctx);
        if (large != null) b.setLargeIcon(large);
        return b;
    }

    /** Tap target: open the app. */
    public static PendingIntent openAppIntent(Context ctx, int req) {
        Intent open = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(ctx, req, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Action button with the server icon (non-deprecated API). */
    public static Notification.Action action(Context ctx, String title,
                                             PendingIntent pi) {
        return new Notification.Action.Builder(
                smallIcon(ctx), title, pi).build();
    }

    /** Fresh notification id for stacking events (pay / order). */
    public static int freshId() {
        int id = (int) (System.currentTimeMillis() & 0x3fffffff);
        return id <= ID_SYSTEM_EVENT ? id + 10000 : id;
    }

    /**
     * Post one event notification. Clicking opens the app; when url
     * is non-empty the notification also gets 复制网址 / 打开网站
     * buttons (handled by NotifyActionReceiver). Respects the
     * in-app switch for the channel. Returns true when posted.
     */
    public static boolean event(Context ctx, String channelId, int id,
                                String title, String text, String url) {
        if (ctx == null) return false;
        String key = switchKeyFor(channelId);
        if (key != null && !isEnabled(ctx, key)) return false;
        try {
            Notification.Builder b = builder(ctx, channelId)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(text))
                    .setContentIntent(openAppIntent(ctx, id))
                    .setAutoCancel(true);
            if (url != null && !url.isEmpty()) {
                b.addAction(action(ctx, "复制网址",
                        NotifyActionReceiver.copyIntent(ctx, url, id)));
                b.addAction(action(ctx, "打开网站",
                        NotifyActionReceiver.openIntent(ctx, url, id)));
            }
            NotificationManager nm = ctx.getSystemService(
                    NotificationManager.class);
            if (nm == null) return false;
            nm.notify(id, b.build());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // Convenience wrappers with the fixed ids / switches applied.

    public static boolean pay(Context ctx, String title, String text) {
        return event(ctx, CHANNEL_PAY, freshId(), title, text, null);
    }

    public static boolean order(Context ctx, String title, String text,
                                String url) {
        return event(ctx, CHANNEL_ORDER, freshId(), title, text, url);
    }

    public static boolean channel(Context ctx, String title, String text,
                                  String url) {
        return event(ctx, CHANNEL_CHANNEL, ID_CHANNEL_EVENT,
                title, text, url);
    }

    public static boolean system(Context ctx, String title, String text) {
        return event(ctx, CHANNEL_SYSTEM, ID_SYSTEM_EVENT,
                title, text, null);
    }
}
