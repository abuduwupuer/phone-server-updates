package com.phoneserver.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.phoneserver.app.core.AccountCore;

/**
 * v2.9.1 optional app lock storage (v2.9.0 forced local account,
 * demoted: a single-device account cannot sync to a new phone, so
 * forcing login was pointless friction). The record (nickname,
 * account, optional contact, PBKDF2 password hash, recovery
 * question + hashed answer) and the remembered-login session are
 * kept in Keystore-encrypted storage via {@link SecureStore};
 * plaintext passwords never touch disk or logs. Failure counters
 * for the login lockout live in plain private preferences.
 *
 * The account locks the app UI only. It never stops the website,
 * notifications or the payment listener.
 */
public final class AccountManager {

    private AccountManager() { }

    private static final String KEY_RECORD = "local_account_record";
    private static final String KEY_SESSION = "local_account_session";
    private static final String PREFS = "phone_server_account";
    private static final String KEY_FAILURES = "login_failures";
    private static final String KEY_LAST_FAILURE = "login_last_failure";
    private static final String KEY_APP_LOCK = "app_lock_enabled";
    private static final String KEY_FINGERPRINT = "fingerprint_enabled";
    /** Unlocked for this process only; a fresh start locks again. */
    private static volatile boolean unlockedThisProcess = false;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Type-safe getters: a damaged / wrong-typed value in this
    // prefs file must fall back to the default, never ClassCast
    // on startup or on the unlock screen.
    private static boolean safeBoolean(Context ctx, String key,
                                       boolean def) {
        try {
            return prefs(ctx).getBoolean(key, def);
        } catch (ClassCastException e) {
            prefs(ctx).edit().remove(key).apply();
            return def;
        }
    }

    private static int safeInt(Context ctx, String key, int def) {
        try {
            return prefs(ctx).getInt(key, def);
        } catch (ClassCastException e) {
            prefs(ctx).edit().remove(key).apply();
            return def;
        }
    }

    private static long safeLong(Context ctx, String key, long def) {
        try {
            return prefs(ctx).getLong(key, def);
        } catch (ClassCastException e) {
            prefs(ctx).edit().remove(key).apply();
            return def;
        }
    }

    public static AccountCore.Account account(Context ctx) {
        return AccountCore.parse(SecureStore.get(ctx, KEY_RECORD));
    }

    public static boolean hasAccount(Context ctx) {
        return account(ctx) != null;
    }

    /** True when a remembered session is still valid. */
    public static boolean isLoggedIn(Context ctx) {
        return hasAccount(ctx) && AccountCore.sessionValid(
                SecureStore.get(ctx, KEY_SESSION),
                System.currentTimeMillis());
    }

    // ---- v2.9.1 optional app lock (default off) ----------------------

    /** Off by default; upgrading users are never locked out. */
    public static boolean appLockEnabled(Context ctx) {
        return hasAccount(ctx)
                && safeBoolean(ctx, KEY_APP_LOCK, false);
    }

    public static void setAppLockEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_APP_LOCK, on).apply();
        if (on) unlockedThisProcess = true;
    }

    // ---- v4.2.6 optional fingerprint unlock (default off) ----------

    /** Only meaningful while the app lock itself is on. */
    public static boolean fingerprintEnabled(Context ctx) {
        return appLockEnabled(ctx)
                && safeBoolean(ctx, KEY_FINGERPRINT, false);
    }

    public static void setFingerprintEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_FINGERPRINT, on).apply();
    }

    /** System said the finger matches: same state as password OK. */
    public static void unlockWithBiometric(Context ctx) {
        clearFailures(ctx);
        startSession(ctx);
        unlockedThisProcess = true;
    }

    /** Gate only when the user turned the app lock on themselves. */
    public static boolean needsUnlock(Context ctx) {
        return appLockEnabled(ctx) && !unlockedThisProcess;
    }

    public static void lockNow(Context ctx) {
        unlockedThisProcess = false;
        SecureStore.remove(ctx, KEY_SESSION);
    }

    /** Verify the lock password (lockout shared with login). */
    public static LoginOutcome unlock(Context ctx, String password) {
        AccountCore.Account a = account(ctx);
        if (a == null) return new LoginOutcome(LoginResult.NO_ACCOUNT, 0);
        return login(ctx, a.account, password);
    }

    /** Create the lock record when none exists yet. */
    public static boolean setupLock(Context ctx, String password,
                                    String question, String answer) {
        if (hasAccount(ctx)) return false;
        boolean ok = register(ctx, "本机应用锁", "applock", password,
                "", question, answer);
        if (ok) setAppLockEnabled(ctx, true);
        return ok;
    }

    /** One-tap remove: record, session, failures and the switch. */
    public static void deleteAccount(Context ctx) {
        SecureStore.remove(ctx, KEY_RECORD);
        SecureStore.remove(ctx, KEY_SESSION);
        prefs(ctx).edit().remove(KEY_APP_LOCK)
                .remove(KEY_FINGERPRINT)
                .remove(KEY_FAILURES).remove(KEY_LAST_FAILURE).apply();
        unlockedThisProcess = false;
    }

    /** Register the (single) local account and log straight in. */
    public static boolean register(Context ctx, String nickname,
                                   String account, String password,
                                   String contact, String question,
                                   String answer) {
        AccountCore.Account a = new AccountCore.Account();
        a.nickname = nickname.trim();
        a.account = account.trim();
        a.contact = contact == null ? "" : contact.trim();
        a.passwordRecord = AccountCore.hashSecret(password);
        a.recoveryQuestion = question;
        a.recoveryRecord = AccountCore.hashSecret(
                AccountCore.normalizeAnswer(answer));
        a.createdAt = System.currentTimeMillis();
        if (!SecureStore.put(ctx, KEY_RECORD, AccountCore.serialize(a))) {
            return false;
        }
        clearFailures(ctx);
        startSession(ctx);
        return true;
    }

    public enum LoginResult { OK, NO_ACCOUNT, WRONG, LOCKED }

    public static final class LoginOutcome {
        public final LoginResult result;
        public final long lockedMs;
        LoginOutcome(LoginResult r, long lockedMs) {
            this.result = r;
            this.lockedMs = lockedMs;
        }
    }

    public static LoginOutcome login(Context ctx, String account,
                                     String password) {
        AccountCore.Account a = account(ctx);
        if (a == null) {
            return new LoginOutcome(LoginResult.NO_ACCOUNT, 0);
        }
        long now = System.currentTimeMillis();
        long locked = AccountCore.lockedForMs(
                safeInt(ctx, KEY_FAILURES, 0),
                safeLong(ctx, KEY_LAST_FAILURE, 0), now);
        if (locked > 0) {
            return new LoginOutcome(LoginResult.LOCKED, locked);
        }
        boolean ok = a.account.equalsIgnoreCase(
                        account == null ? "" : account.trim())
                && AccountCore.verifySecret(password, a.passwordRecord);
        if (!ok) {
            int failures = safeInt(ctx, KEY_FAILURES, 0) + 1;
            prefs(ctx).edit()
                    .putInt(KEY_FAILURES, failures)
                    .putLong(KEY_LAST_FAILURE, now)
                    .apply();
            long lock = AccountCore.lockedForMs(failures, now, now);
            return new LoginOutcome(
                    lock > 0 ? LoginResult.LOCKED : LoginResult.WRONG,
                    lock);
        }
        clearFailures(ctx);
        startSession(ctx);
        unlockedThisProcess = true;
        return new LoginOutcome(LoginResult.OK, 0);
    }

    /** Forgot password: recovery answer resets it, then logs in. */
    public static boolean resetWithRecovery(Context ctx, String answer,
                                            String newPassword) {
        AccountCore.Account a = account(ctx);
        if (a == null) return false;
        if (!AccountCore.verifySecret(
                AccountCore.normalizeAnswer(answer), a.recoveryRecord)) {
            return false;
        }
        a.passwordRecord = AccountCore.hashSecret(newPassword);
        if (!SecureStore.put(ctx, KEY_RECORD, AccountCore.serialize(a))) {
            return false;
        }
        clearFailures(ctx);
        startSession(ctx);
        unlockedThisProcess = true;
        return true;
    }

    /** Change password from inside (old password must match). */
    public static boolean changePassword(Context ctx, String oldPassword,
                                         String newPassword) {
        AccountCore.Account a = account(ctx);
        if (a == null) return false;
        if (!AccountCore.verifySecret(oldPassword, a.passwordRecord)) {
            return false;
        }
        a.passwordRecord = AccountCore.hashSecret(newPassword);
        return SecureStore.put(ctx, KEY_RECORD, AccountCore.serialize(a));
    }

    public static void logout(Context ctx) {
        SecureStore.remove(ctx, KEY_SESSION);
    }

    private static void startSession(Context ctx) {
        SecureStore.put(ctx, KEY_SESSION, AccountCore.sessionRecord(
                AccountCore.newSessionToken(),
                System.currentTimeMillis()));
    }

    private static void clearFailures(Context ctx) {
        prefs(ctx).edit().remove(KEY_FAILURES)
                .remove(KEY_LAST_FAILURE).apply();
    }
}
