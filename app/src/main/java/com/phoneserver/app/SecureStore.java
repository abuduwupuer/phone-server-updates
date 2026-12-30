package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Secret storage backed by Android Keystore (AES-256-GCM). Used for the
 * Cloudflare Tunnel token, per-site passwords and env/database config.
 * Ciphertext lives in private SharedPreferences; plaintext never touches
 * disk or logs.
 */
public final class SecureStore {

    private static final String PREFS = "phone_server_secrets";
    private static final String KEY_ALIAS = "phone_server_master_key";
    private static final String IV_SUFFIX = "__iv";

    /** Decrypted values cached in memory: appendLog redacts the tunnel
        token on every line and must not hit Keystore per request. */
    private static final java.util.concurrent.ConcurrentHashMap<String, String>
            CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    private SecureStore() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SecretKey masterKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return gen.generateKey();
    }

    public static synchronized boolean put(Context ctx, String name, String value) {
        try {
            if (value == null || value.isEmpty()) {
                remove(ctx, name);
                return true;
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, masterKey());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            prefs(ctx).edit()
                    .putString(name, Base64.encodeToString(ct, Base64.NO_WRAP))
                    .putString(name + IV_SUFFIX, Base64.encodeToString(iv, Base64.NO_WRAP))
                    .apply();
            CACHE.put(name, value);
            return true;
        } catch (Exception e) {
            // No logging here: appendLog takes another lock and calls
            // back into SecureStore for redaction (lock-order deadlock).
            return false;
        }
    }

    /** Cached value without locking/decrypting; for log redaction. */
    public static String peekCached(String name) {
        String v = CACHE.get(name);
        return v == null ? "" : v;
    }

    public static synchronized String get(Context ctx, String name) {
        String cached = CACHE.get(name);
        if (cached != null) return cached;
        try {
            String ct = prefs(ctx).getString(name, null);
            String iv = prefs(ctx).getString(name + IV_SUFFIX, null);
            if (ct == null || iv == null) return "";
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, masterKey(),
                    new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            byte[] pt = cipher.doFinal(Base64.decode(ct, Base64.NO_WRAP));
            String value = new String(pt, StandardCharsets.UTF_8);
            CACHE.put(name, value);
            return value;
        } catch (Exception e) {
            return "";
        }
    }

    public static synchronized boolean has(Context ctx, String name) {
        return prefs(ctx).contains(name);
    }

    /**
     * v4.1.9 换手机搬家: decrypt EVERY secret for the move pack
     * (domain token, payment secret, admin auto-login, database
     * env, ...). The caller packs them inside the move pack,
     * encrypted by the user's move password when one is set;
     * never log the result.
     */
    public static synchronized java.util.Map<String, String> exportAll(
            Context ctx) {
        java.util.Map<String, String> out =
                new java.util.TreeMap<>();
        for (String name : prefs(ctx).getAll().keySet()) {
            if (name == null || name.endsWith(IV_SUFFIX)) continue;
            String v = get(ctx, name);
            if (v != null && !v.isEmpty()) out.put(name, v);
        }
        return out;
    }

    /**
     * v4.1.9: restore secrets from a move pack, re-encrypted with
     * THIS phone's Keystore key. Names are validated so a crafted
     * pack cannot write arbitrary preference keys. Returns how
     * many secrets were stored.
     */
    public static synchronized int importAll(Context ctx,
            java.util.Map<String, String> secrets) {
        int n = 0;
        if (secrets == null) return 0;
        for (java.util.Map.Entry<String, String> e
                : secrets.entrySet()) {
            String name = e.getKey();
            String value = e.getValue();
            if (name == null || value == null || value.isEmpty()
                    || name.endsWith(IV_SUFFIX)
                    || !name.matches("[A-Za-z0-9_\\-]{1,128}")) {
                continue;
            }
            if (put(ctx, name, value)) n++;
        }
        return n;
    }

    public static synchronized void remove(Context ctx, String name) {
        CACHE.remove(name);
        prefs(ctx).edit().remove(name).remove(name + IV_SUFFIX).apply();
    }

    // Well-known secret names.
    public static final String TUNNEL_TOKEN = "cloudflare_tunnel_token";
    public static final String GLOBAL_PASSWORD = "global_access_password";
    public static String sitePasswordKey(String siteId) { return "site_password_" + siteId; }
    public static String siteEnvKey(String siteId) { return "site_env_" + siteId; }
    public static final String MARIADB_ROOT = "mariadb_root_password";
    public static final String FTP_PASSWORD = "ftp_password";
    public static final String SMTP_PASSWORD = "smtp_password";
    public static final String WEBADMIN_TOKEN = "webadmin_token";
    // v2.5.8: V免签 callback shared secret (same value pasted into
    // the shop admin). Encrypted at rest, redacted from logs.
    // v3.7.0: per-install secret shared with the user's own
    // Cloudflare Worker to sign the real visitor IP
    // (VisitorCore). Encrypted at rest, redacted from logs.
    public static final String WORKER_VISITOR_SECRET =
            "worker_visitor_secret";
    public static final String PAYWATCH_SECRET = "paywatch_secret";
    // v2.5.5: per-site admin account for auto-login. Both halves are
    // encrypted; v4.2.3 后台设置 may decrypt the password back into
    // its field only when the user taps the 显示 eye (hidden by
    // default), and saving re-encrypts it through put().
    public static String adminUserKey(String siteId) {
        return "admin_user_" + siteId;
    }
    public static String adminPassKey(String siteId) {
        return "admin_pass_" + siteId;
    }
    // v4.0.0: user's own AI endpoint key for the read-only
    // butler (AiButlerUi). Keystore-encrypted like every other
    // secret, never shown back, only sent to the user's own
    // configured API address when they tap AI 诊断.
    public static final String AI_BUTLER_KEY = "ai_butler_api_key";
    // v4.1 stage 2: WebDAV off-site backup app password.
    // Keystore-encrypted, never shown back, only sent as HTTP
    // Basic auth to the user's own WebDAV address on upload.
    public static final String WEBDAV_PASSWORD = "webdav_password";

    /**
     * Strip every decrypted secret we currently hold from a log line.
     * Belt and braces for auto-login: credentials are never logged
     * on purpose, and if one ever slipped into a message it still
     * would not reach the log file. Reads only the in-memory cache,
     * takes no lock (appendLog calls this while holding its own).
     */
    public static String redactAll(String line) {
        if (line == null) return "";
        String out = line;
        for (String v : CACHE.values()) {
            if (v != null && v.length() >= 4 && out.contains(v)) {
                out = out.replace(v, "[已隐藏]");
            }
        }
        return out;
    }
}
