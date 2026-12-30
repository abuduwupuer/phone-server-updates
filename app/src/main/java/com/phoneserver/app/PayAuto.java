package com.phoneserver.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.phoneserver.app.core.PayAutoCore;
import com.phoneserver.app.core.PayWatchCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v5.3.0 收款一体化: after the owner uploads a collection QR,
 * everything else is automatic -
 *   1. bind the shop site (current site, else first site whose
 *      database has a payment-channel table);
 *   2. write/update the 易支付 channel rows directly in the
 *      site's own SQLite database (API地址/商户ID/商户密钥/
 *      支付类型), idempotent by row name;
 *   3. switch the shop's scan-pay on (qrpay_enabled/vmq) when
 *      its config table exists.
 * The buyer then taps 充值/付款 and sees only the uploaded QR
 * photo + exact amount (PayEpay.payPage); arrival notification
 * confirms. No manual parameter copying anywhere.
 */
public final class PayAuto {

    private static final Object LOCK = new Object();
    private static volatile long lastRunMs;
    private static volatile String lastLine = "";

    private PayAuto() { }

    public static String lastLine() { return lastLine; }

    /** Fire-and-forget, throttled; safe from any thread/UI. */
    public static void runAsync(Context ctx) {
        final Context app = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        if (now - lastRunMs < 15_000L) return;
        lastRunMs = now;
        new Thread(() -> {
            try { run(app); } catch (Throwable ignored) { }
        }, "pay-auto").start();
    }

    /** Synchronous integrated setup; returns the status line. */
    public static String run(Context ctx) {
        synchronized (LOCK) {
            boolean wx = PayWatch.hasQr(ctx,
                    PayWatchCore.CHANNEL_WECHAT);
            boolean ali = PayWatch.hasQr(ctx,
                    PayWatchCore.CHANNEL_ALIPAY);
            if (!wx && !ali) {
                lastLine = PayAutoCore.statusLine(false, false, "", 0);
                return lastLine;
            }
            SiteStore.Site site = resolveSite(ctx);
            if (site == null) {
                lastLine = PayAutoCore.statusLine(true, false, "", 0);
                return lastLine;
            }
            if (PayWatch.boundSiteId(ctx).isEmpty()) {
                PayWatch.setBoundSiteId(ctx, site.id);
            }
            PayWatch.syncToBoundSite(ctx);
            int written = writeChannels(ctx, site, wx, ali);
            lastLine = PayAutoCore.statusLine(true, true,
                    site.name == null ? "网站" : site.name, written);
            if (written > 0) {
                AppState.appendLog(ctx, "收款一体化：" + lastLine);
            }
            return lastLine;
        }
    }

    /**
     * Bound site first; when nothing was ever bound, the current
     * site if it has a channel table, else the first site that
     * does. An explicitly bound-but-deleted site is never
     * silently re-bound (same rule as PayWatch.boundSite).
     */
    private static SiteStore.Site resolveSite(Context ctx) {
        SiteStore.Site bound = PayWatch.boundSite(ctx);
        if (bound != null) return bound;
        if (!PayWatch.boundSiteId(ctx).isEmpty()) return null;
        SiteStore store = PayWatch.store(ctx);
        SiteStore.Site current =
                store.loadSite(AppState.currentSiteId(ctx));
        if (current != null && !dbFiles(current).isEmpty()) {
            return current;
        }
        for (SiteStore.Site s : store.listSites()) {
            if (!dbFiles(s).isEmpty()) return s;
        }
        return current;
    }

    /** Candidate site database files (files + preserved data). */
    static List<File> dbFiles(SiteStore.Site site) {
        List<File> out = new ArrayList<>();
        if (site == null) return out;
        collect(site.filesDir, 0, out);
        collect(site.dataDir, 0, out);
        return out;
    }

    private static void collect(File dir, int depth, List<File> out) {
        if (dir == null || depth > 3 || out.size() >= 12) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) {
                String n = f.getName();
                if (!n.equals("vendor") && !n.equals("node_modules")
                        && !n.equals("runtime")) {
                    collect(f, depth + 1, out);
                }
            } else if (PayAutoCore.isDbFileName(f.getName())
                    && f.length() > 0) {
                out.add(f);
            }
            if (out.size() >= 12) return;
        }
    }

    /**
     * Upsert the 手机收款-* channel rows in every site database
     * that has a payment-channel table. Returns rows written.
     */
    private static int writeChannels(Context ctx,
            SiteStore.Site site, boolean wx, boolean ali) {
        int written = 0;
        String api = PayEpay.apiBase(ctx);
        String pid = PayEpay.pid(ctx);
        String key = PayEpay.key(ctx);
        List<PayAutoCore.Spec> specs = new ArrayList<>();
        if (ali) specs.add(PayAutoCore.specFor(
                PayWatchCore.CHANNEL_ALIPAY));
        if (wx) specs.add(PayAutoCore.specFor(
                PayWatchCore.CHANNEL_WECHAT));
        for (File dbFile : dbFiles(site)) {
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(
                        dbFile.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READWRITE);
                try { db.execSQL("PRAGMA busy_timeout=3000"); }
                catch (Throwable ignored) { }
                for (String table : tables(db)) {
                    if (PayAutoCore.isChannelTable(table)
                            && hasColumns(db, table, "name", "driver",
                                    "config", "status")) {
                        for (PayAutoCore.Spec spec : specs) {
                            written += upsertChannel(db, table, spec,
                                    api, pid, key);
                        }
                    } else if (PayAutoCore.isConfigTable(table)
                            && hasColumns(db, table, "config_key",
                                    "config_value")) {
                        // Shop scan-pay switches on, so 充值 shows
                        // the QR photo straight away.
                        upsertConfig(db, table, "qrpay_enabled", "1");
                        upsertConfig(db, table, "vmq_enabled", "1");
                        upsertConfig(db, table, "vmq_secret", key);
                    }
                }
            } catch (Throwable ignored) {
                // Not a readable SQLite db / locked: skip, the
                // copy-parameters fallback stays available.
            } finally {
                if (db != null) {
                    try { db.close(); } catch (Throwable ignored) { }
                }
            }
        }
        return written;
    }

    private static List<String> tables(SQLiteDatabase db) {
        List<String> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table'",
                null)) {
            while (c.moveToNext()) out.add(c.getString(0));
        }
        return out;
    }

    private static boolean hasColumns(SQLiteDatabase db, String table,
            String... wanted) {
        Set<String> cols = new HashSet<>();
        try (Cursor c = db.rawQuery(
                "PRAGMA table_info(" + table + ")", null)) {
            while (c.moveToNext()) cols.add(c.getString(1));
        } catch (Throwable e) {
            return false;
        }
        for (String w : wanted) if (!cols.contains(w)) return false;
        return true;
    }

    private static int upsertChannel(SQLiteDatabase db, String table,
            PayAutoCore.Spec spec, String api, String pid, String key) {
        ContentValues v = new ContentValues();
        v.put("name", spec.name);
        v.put("driver", "epay");
        v.put("config", PayAutoCore.configJson(api, pid, key,
                spec.payType));
        v.put("status", 1);
        Set<String> cols = new HashSet<>();
        try (Cursor c = db.rawQuery(
                "PRAGMA table_info(" + table + ")", null)) {
            while (c.moveToNext()) cols.add(c.getString(1));
        }
        if (cols.contains("sort_order")) v.put("sort_order", 0);
        String now = new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT)
                .format(new java.util.Date());
        if (cols.contains("updated_at")) v.put("updated_at", now);
        long id = -1;
        try (Cursor c = db.query(table, new String[]{"id"},
                "name=?", new String[]{spec.name}, null, null, null)) {
            if (c.moveToFirst()) id = c.getLong(0);
        }
        if (id >= 0) {
            return db.update(table, v, "id=?",
                    new String[]{String.valueOf(id)}) > 0 ? 1 : 0;
        }
        if (cols.contains("created_at")) v.put("created_at", now);
        return db.insert(table, null, v) >= 0 ? 1 : 0;
    }

    private static void upsertConfig(SQLiteDatabase db, String table,
            String k, String value) {
        ContentValues v = new ContentValues();
        v.put("config_key", k);
        v.put("config_value", value);
        int n = db.update(table, v, "config_key=?",
                new String[]{k});
        if (n == 0) {
            try { db.insert(table, null, v); }
            catch (Throwable ignored) { }
        }
    }
}
