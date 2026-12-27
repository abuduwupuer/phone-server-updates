package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.phoneserver.app.core.AdCore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * v2.8 自有广告位: ad content comes from ad.json in the user's own
 * GitHub update repository (raw address below). Cached locally;
 * fetch failure keeps the cache, no cache shows the built-in
 * house ad. Impression/click counts are real local counts only.
 */
public final class AdManager {

    public static final String AD_URL =
            "https://raw.githubusercontent.com/abuduwupuer/"
                    + "phone-server-updates/main/ad.json";

    private static final String PREF_ENABLED = "ad_enabled";
    private static final String PREF_CACHE_JSON = "ad_cache_json";
    private static final String PREF_CACHE_AT = "ad_cache_at";
    private static final String PREF_COUNTS = "ad_counts";
    private static final String PREF_CONTACT = "ad_contact";
    private static final long FETCH_INTERVAL_MS = 6 * 3600_000L;
    private static volatile boolean fetching;

    private AdManager() { }

    public static boolean userEnabled(Context ctx) {
        return AppState.safeBoolean(ctx, PREF_ENABLED, true);
    }

    public static void setUserEnabled(Context ctx, boolean on) {
        AppState.prefs(ctx).edit().putBoolean(PREF_ENABLED, on).apply();
    }

    /** Contact the user set in 我的 (overrides ad.json contact). */
    public static String contact(Context ctx) {
        String own = AppState.safeString(ctx, PREF_CONTACT, "");
        if (own != null && !own.trim().isEmpty()) return own.trim();
        return currentAd(ctx).contact;
    }

    public static void setContact(Context ctx, String contact) {
        AppState.prefs(ctx).edit().putString(PREF_CONTACT,
                contact == null ? "" : contact.trim()).apply();
    }

    /** Cached remote ad, or the built-in house ad. Never null. */
    public static AdCore.Ad currentAd(Context ctx) {
        String json = AppState.safeString(ctx, PREF_CACHE_JSON, "");
        return AdCore.parse(json);
    }

    public static boolean shouldShow(Context ctx) {
        return userEnabled(ctx) && AdCore.shouldShow(currentAd(ctx));
    }

    /** Refresh ad.json in background at most every 6 hours. */
    public static void maybeFetch(Context ctx) {
        long at = AppState.safeLong(ctx, PREF_CACHE_AT, 0);
        if (System.currentTimeMillis() - at < FETCH_INTERVAL_MS) return;
        fetchNow(ctx, null);
    }

    public interface FetchCallback { void done(boolean ok); }

    public static void fetchNow(Context ctx, FetchCallback cb) {
        if (fetching) { if (cb != null) cb.done(false); return; }
        fetching = true;
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            boolean ok = false;
            try {
                String json = httpGetText(AD_URL, AdCore.MAX_JSON_CHARS);
                AdCore.Ad ad = AdCore.parse(json);
                // Only cache a real remote ad, not the fallback, so a
                // broken publish cannot wipe a good cached ad.
                if (!ad.isDefault) {
                    AppState.prefs(app).edit()
                            .putString(PREF_CACHE_JSON, json)
                            .putLong(PREF_CACHE_AT,
                                    System.currentTimeMillis())
                            .apply();
                    ok = true;
                }
            } catch (Exception ignored) { }
            fetching = false;
            if (cb != null) cb.done(ok);
        }, "ad-fetch").start();
    }

    public static AdCore.Counts counts(Context ctx) {
        return AdCore.parseCounts(
                AppState.safeString(ctx, PREF_COUNTS, ""),
                AdCore.todayKey());
    }

    public static synchronized void recordImpression(Context ctx) {
        AdCore.Counts c = AdCore.recordImpression(
                counts(ctx), AdCore.todayKey());
        AppState.prefs(ctx).edit()
                .putString(PREF_COUNTS, AdCore.serializeCounts(c))
                .apply();
    }

    public static synchronized void recordClick(Context ctx) {
        AdCore.Counts c = AdCore.recordClick(
                counts(ctx), AdCore.todayKey());
        AppState.prefs(ctx).edit()
                .putString(PREF_COUNTS, AdCore.serializeCounts(c))
                .apply();
    }

    /** Load ad image (https only, size capped) off the UI thread. */
    public static void loadImage(String url,
                                 java.util.function.Consumer<Bitmap> cb) {
        String safe = AdCore.safeHttpsUrl(url);
        if (safe.isEmpty()) { cb.accept(null); return; }
        new Thread(() -> {
            Bitmap bmp = null;
            try {
                byte[] data = httpGetBytes(safe, 2 * 1024 * 1024);
                bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
            } catch (Exception ignored) { }
            cb.accept(bmp);
        }, "ad-image").start();
    }

    private static String httpGetText(String url, int maxChars)
            throws Exception {
        byte[] data = httpGetBytes(url, maxChars * 3);
        return new String(data, StandardCharsets.UTF_8);
    }

    private static byte[] httpGetBytes(String url, int maxBytes)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "PhoneServer/2.8");
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > maxBytes) {
                    throw new IllegalStateException("too large");
                }
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }
}
