package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Shared preferences, persistent log file and network helpers. */
public final class AppState {

    private static final String PREFS = "phone_server";
    private static final long MAX_LOG_BYTES = 512 * 1024;

    private AppState() { }

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Type-safe reads: a pref written with the wrong type (old
    // version, damaged data, hand-edited move package) makes the
    // typed getter throw ClassCastException and crash whichever
    // page reads it. Return the default and drop the bad key.
    public static boolean safeBoolean(Context ctx, String key,
                                      boolean def) {
        try {
            return prefs(ctx).getBoolean(key, def);
        } catch (ClassCastException e) {
            prefs(ctx).edit().remove(key).apply();
            return def;
        }
    }

    public static int safeInt(Context ctx, String key, int def) {
        try {
            return prefs(ctx).getInt(key, def);
        } catch (ClassCastException e) {
            prefs(ctx).edit().remove(key).apply();
            return def;
        }
    }

    public static long safeLong(Context ctx, String key, long def) {
        try {
            return prefs(ctx).getLong(key, def);
        } catch (ClassCastException e) {
            prefs(ctx).edit().remove(key).apply();
            return def;
        }
    }

    public static String safeString(Context ctx, String key,
                                    String def) {
        try {
            String v = prefs(ctx).getString(key, def);
            return v == null ? def : v;
        } catch (ClassCastException e) {
            prefs(ctx).edit().remove(key).apply();
            return def;
        }
    }

    public static String currentSiteId(Context ctx) {
        return safeString(ctx, "currentSiteId", "");
    }

    public static void setCurrentSiteId(Context ctx, String id) {
        prefs(ctx).edit().putString("currentSiteId", id).apply();
    }

    /** v2.2: easy (beginner) mode is the default; choice remembered. */
    public static boolean easyMode(Context ctx) {
        SharedPreferences p = prefs(ctx);
        Boolean stored = p.contains(
                com.phoneserver.app.core.EasyCore.PREF_EASY_MODE)
                ? safeBoolean(ctx,
                        com.phoneserver.app.core.EasyCore.PREF_EASY_MODE, true)
                : null;
        return com.phoneserver.app.core.EasyCore.parseEasyMode(stored);
    }

    public static void setEasyMode(Context ctx, boolean easy) {
        prefs(ctx).edit().putBoolean(
                com.phoneserver.app.core.EasyCore.PREF_EASY_MODE, easy)
                .apply();
    }

    public static boolean onboardingSeen(Context ctx) {
        return safeBoolean(ctx, 
                com.phoneserver.app.core.EasyCore.PREF_ONBOARDING_SEEN,
                false);
    }

    public static void setOnboardingSeen(Context ctx) {
        prefs(ctx).edit().putBoolean(
                com.phoneserver.app.core.EasyCore.PREF_ONBOARDING_SEEN,
                true).apply();
    }

    public static int port(Context ctx) {
        // Sanitize on read: a stale/corrupt persisted port must not
        // turn into a cryptic bind failure after an upgrade.
        return com.phoneserver.app.core.SettingsCore.sanitizePort(
                safeInt(ctx, "port", 8080));
    }

    /** Whether the bundled php-cgi component exists on this device
        (arm64 native lib). Site detection/migration judge PHP sites
        against this current capability. */
    public static boolean phpRuntimeAvailable(Context ctx) {
        String dir = ctx.getApplicationInfo().nativeLibraryDir;
        return dir != null && new File(dir, "libphp.so").isFile();
    }

    /** Whether this device can run the bundled Java runtime
        (arm64 native components present; JDK itself is in assets). */
    public static boolean javaRuntimeAvailable(Context ctx) {
        String dir = ctx.getApplicationInfo().nativeLibraryDir;
        return dir != null && new File(dir, "libvalkey.so").isFile();
    }

    public static boolean localhostOnly(Context ctx) {
        return safeBoolean(ctx, "localhostOnly", false);
    }

    /** Global access password, Keystore-encrypted like every other
        secret. Migrates the legacy plaintext preference on first read. */
    public static String password(Context ctx) {
        String enc = SecureStore.get(ctx, SecureStore.GLOBAL_PASSWORD);
        if (!enc.isEmpty()) return enc;
        String legacy = safeString(ctx, "password", "");
        if (legacy != null && !legacy.isEmpty()) {
            if (SecureStore.put(ctx, SecureStore.GLOBAL_PASSWORD, legacy)) {
                prefs(ctx).edit().remove("password").apply();
            }
            return legacy;
        }
        return "";
    }

    public static void setPassword(Context ctx, String value) {
        SecureStore.put(ctx, SecureStore.GLOBAL_PASSWORD,
                value == null ? "" : value);
        prefs(ctx).edit().remove("password").apply();
    }

    public static boolean directoryListing(Context ctx) {
        return safeBoolean(ctx, "directoryListing", false);
    }

    public static boolean autostart(Context ctx) {
        return safeBoolean(ctx, "autostart", false);
    }

    public static boolean keepAwake(Context ctx) {
        return safeBoolean(ctx, "keepAwake", false);
    }

    /** PHP debug mode: display_errors on (restart server to apply). */
    public static boolean phpDebug(Context ctx) {
        return safeBoolean(ctx, "phpDebug", false);
    }

    public static void setPhpDebug(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("phpDebug", v).apply();
    }

    public static boolean wasRunning(Context ctx) {
        return safeBoolean(ctx, "wasRunning", false);
    }

    public static void setWasRunning(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("wasRunning", v).apply();
    }

    /** Whether the user left public (internet) access switched on. */
    public static boolean publicAccess(Context ctx) {
        return safeBoolean(ctx, "publicAccess", false);
    }

    public static void setPublicAccess(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("publicAccess", v).apply();
    }

    /** v2.6.3: fastest free channel on this network last time. */
    public static String preferredTunnel(Context ctx) {
        String v = safeString(ctx, "preferredTunnel", "");
        return v == null ? "" : v;
    }
    public static void setPreferredTunnel(Context ctx, String id) {
        prefs(ctx).edit().putString("preferredTunnel",
                id == null ? "" : id).apply();
    }

    /** v3.4.6: last tunnelmole attempt (free quota 10/hour gate).
        Persisted so an app restart cannot reset the spacing. */
    public static long tunnelmoleLastAttemptAt(Context ctx) {
        try {
            return prefs(ctx).getLong("tunnelmoleLastAttemptAt", 0);
        } catch (Exception e) {
            return 0;
        }
    }
    public static void setTunnelmoleLastAttemptAt(Context ctx, long atMs) {
        prefs(ctx).edit().putLong("tunnelmoleLastAttemptAt", atMs).apply();
    }

    /** v3.6.0: rolling 1-hour tunnelmole attempt ledger +
        server-side quota block. Persisted so a restart cannot
        reset the quota accounting. The legacy last-attempt
        value seeds the ledger once for upgrades. */
    public static java.util.List<Long> tunnelmoleLedger(Context ctx) {
        String raw = safeString(ctx, "tunnelmoleLedger", "");
        java.util.List<Long> times =
                com.phoneserver.app.core.TunnelCore.parseLedger(raw);
        if (times.isEmpty()) {
            long last = tunnelmoleLastAttemptAt(ctx);
            // Old quota push stored a future time; treat it as a
            // block, not an attempt.
            if (last > System.currentTimeMillis()) {
                setTunnelmoleBlockedUntil(ctx, last);
            } else if (last > 0) {
                times.add(last);
            }
        }
        return times;
    }
    public static void setTunnelmoleLedger(Context ctx,
                                           java.util.List<Long> times) {
        prefs(ctx).edit().putString("tunnelmoleLedger",
                com.phoneserver.app.core.TunnelCore
                        .encodeLedger(times)).apply();
    }
    public static long tunnelmoleBlockedUntil(Context ctx) {
        try {
            return prefs(ctx).getLong("tunnelmoleBlockedUntil", 0);
        } catch (Exception e) {
            return 0;
        }
    }
    public static void setTunnelmoleBlockedUntil(Context ctx, long atMs) {
        prefs(ctx).edit().putLong("tunnelmoleBlockedUntil", atMs).apply();
    }
    /** Quota warning line for UI/notification, "" when fine. */
    public static String tunnelmoleQuotaNote(Context ctx) {
        try {
            return com.phoneserver.app.core.TunnelCore
                    .tunnelmoleQuotaNote(tunnelmoleLedger(ctx),
                            tunnelmoleBlockedUntil(ctx),
                            System.currentTimeMillis());
        } catch (Exception e) {
            return "";
        }
    }

    /** "free" = auto-generated trycloudflare URL; "custom" = own domain. */
    public static String domainMode(Context ctx) {
        return com.phoneserver.app.core.SettingsCore.sanitizeDomainMode(
                safeString(ctx, "domainMode", "free"));
    }

    public static void setDomainMode(Context ctx, String mode) {
        prefs(ctx).edit().putString("domainMode",
                com.phoneserver.app.core.SettingsCore
                        .sanitizeDomainMode(mode)).apply();
    }

    public static String customDomain(Context ctx) {
        String d = safeString(ctx, "customDomain", "");
        return com.phoneserver.app.core.DomainCore.normalizeDomain(
                d == null ? "" : d);
    }

    public static void setCustomDomain(Context ctx, String domain) {
        prefs(ctx).edit().putString("customDomain",
                com.phoneserver.app.core.DomainCore.normalizeDomain(domain))
                .apply();
    }

    // ---- v6.5.2 crash pending (workbench banner) ----------------------

    public static void markCrashPending(Context ctx, String summary) {
        try {
            prefs(ctx).edit()
                    .putLong("crash_pending_at",
                            System.currentTimeMillis())
                    .putString("crash_pending_summary",
                            summary == null ? "" : summary)
                    .commit();
        } catch (Throwable ignored) { }
    }

    public static long crashPendingAt(Context ctx) {
        return safeLong(ctx, "crash_pending_at", 0);
    }

    public static String crashPendingSummary(Context ctx) {
        return safeString(ctx, "crash_pending_summary", "");
    }

    public static long crashAckAt(Context ctx) {
        return safeLong(ctx, "crash_ack_at", 0);
    }

    public static void ackCrash(Context ctx) {
        try {
            prefs(ctx).edit()
                    .putLong("crash_ack_at",
                            System.currentTimeMillis())
                    .remove("crash_pending_at")
                    .remove("crash_pending_summary")
                    .apply();
        } catch (Throwable ignored) { }
    }

    // ---- logs ------------------------------------------------------------

    private static File logFile(Context ctx) {
        return new File(ctx.getFilesDir(), "server.log");
    }

    public static synchronized void appendLog(Context ctx, String line) {
        try {
            File f = logFile(ctx);
            if (f.exists() && f.length() > MAX_LOG_BYTES) {
                // Keep the newest half.
                List<String> lines = readLogLines(ctx, 400);
                try (Writer w = new OutputStreamWriter(
                        new FileOutputStream(f, false), StandardCharsets.UTF_8)) {
                    for (String l : lines) w.write(l + "\n");
                }
            }
            line = com.phoneserver.app.core.DomainCore.redact(line,
                    SecureStore.get(ctx, SecureStore.TUNNEL_TOKEN));
            // v2.5.5: also strip any other decrypted secret (admin
            // auto-login passwords etc.) before it can reach disk.
            line = SecureStore.redactAll(line);
            // One physical line per log entry: no forged lines / ANSI.
            line = line.replace('\n', ' ').replace('\r', ' ')
                    .replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]", "?");
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)
                    .format(new Date());
            try (Writer w = new OutputStreamWriter(
                    new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
                w.write("[" + ts + "] " + line + "\n");
            }
        } catch (Exception ignored) { }
    }

    public static synchronized List<String> readLogLines(Context ctx, int maxLines) {
        List<String> all = new ArrayList<>();
        File f = logFile(ctx);
        if (!f.isFile()) return all;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) all.add(line);
        } catch (Exception ignored) { }
        if (all.size() > maxLines) {
            return new ArrayList<>(all.subList(all.size() - maxLines, all.size()));
        }
        return all;
    }

    public static synchronized void clearLog(Context ctx) {
        try {
            File f = logFile(ctx);
            if (f.exists()) f.delete();
        } catch (Exception ignored) { }
    }

    // ---- network ---------------------------------------------------------

    private static volatile com.phoneserver.app.core.NetCore.LanPick cachedLan;
    private static volatile long cachedLanAt;

    /** Best LAN address other Wi-Fi devices can open, or null. VPN/tunnel
        and cellular interfaces are excluded (NetCore); when only a VPN
        address exists the pick is flagged vpnOnly so UI can say so.
        Cached 15s: enumerating interfaces every UI tick blocked scrolling. */
    public static com.phoneserver.app.core.NetCore.LanPick lanPick() {
        long now = System.currentTimeMillis();
        if (now - cachedLanAt < 15000) return cachedLan;
        com.phoneserver.app.core.NetCore.LanPick pick = lanPickUncached();
        cachedLan = pick;
        cachedLanAt = now;
        return pick;
    }

    public static String lanIp() {
        com.phoneserver.app.core.NetCore.LanPick pick = lanPick();
        return pick == null ? null : pick.ip;
    }

    private static com.phoneserver.app.core.NetCore.LanPick lanPickUncached() {
        List<com.phoneserver.app.core.NetCore.Iface> ifaces = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(
                    NetworkInterface.getNetworkInterfaces())) {
                List<String> ips = new ArrayList<>();
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()
                            && addr.getHostAddress() != null) {
                        ips.add(addr.getHostAddress());
                    }
                }
                ifaces.add(new com.phoneserver.app.core.NetCore.Iface(
                        ni.getName(), ni.isUp(), ni.isLoopback(),
                        ni.isVirtual(), ips));
            }
        } catch (Exception ignored) { }
        return com.phoneserver.app.core.NetCore.pickLan(ifaces);
    }
}
