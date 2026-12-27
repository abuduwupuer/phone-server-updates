package com.phoneserver.app.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * v2.9.0 local (single-device) account: pure-Java logic, no Android.
 *
 * The account lives only on this phone. There is no server and no
 * domain behind it: registering never sends anything anywhere, and
 * the password is stored only as a salted PBKDF2 hash. The account
 * locks the app UI only; a running website, notifications and the
 * payment listener keep working while logged out.
 */
public final class AccountCore {

    private AccountCore() { }

    public static final int PBKDF2_ITERATIONS = 120_000;
    public static final int SALT_BYTES = 16;
    public static final int HASH_BITS = 256;
    /** Wrong passwords in a row before a cooling-off lock. */
    public static final int MAX_FAILURES = 5;
    public static final long LOCK_MS = 60_000L;
    /** Remembered login lasts this long, then password again. */
    public static final long SESSION_MS = 30L * 24 * 3600 * 1000;

    // ---- validation (returns "" when ok, else a plain reason) ----

    public static String validateNickname(String nickname) {
        String n = trim(nickname);
        if (n.isEmpty()) return "先给自己起个昵称。";
        if (n.length() > 20) return "昵称太长了，20 个字以内。";
        return "";
    }

    public static String validateAccount(String account) {
        String a = trim(account);
        if (a.length() < 3 || a.length() > 24) {
            return "账号要 3 到 24 个字符。";
        }
        for (int i = 0; i < a.length(); i++) {
            char c = a.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-'
                    || c == '.' || c == '@';
            if (!ok) return "账号只能用字母、数字和 _ - . @ 这几个符号。";
        }
        return "";
    }

    public static String validatePassword(String password) {
        if (password == null || password.length() < 6) {
            return "密码至少 6 位。";
        }
        if (password.length() > 64) return "密码太长了，64 位以内。";
        return "";
    }

    /** Optional contact: empty is fine, otherwise phone or email shape. */
    public static String validateContact(String contact) {
        String c = trim(contact);
        if (c.isEmpty()) return "";
        if (c.contains("@")) {
            int at = c.indexOf('@');
            boolean ok = at > 0 && c.indexOf('.', at) > at + 1
                    && !c.contains(" ") && c.length() <= 64;
            return ok ? "" : "邮箱看起来不对，检查一下，或者留空。";
        }
        String digits = c.replaceAll("[\\s-]", "");
        boolean ok = digits.matches("\\+?\\d{7,15}");
        return ok ? "" : "手机号看起来不对，检查一下，或者留空。";
    }

    public static String validateRegister(String nickname, String account,
                                          String password, String confirm,
                                          String contact,
                                          String recoveryQuestion,
                                          String recoveryAnswer) {
        String err = validateNickname(nickname);
        if (!err.isEmpty()) return err;
        err = validateAccount(account);
        if (!err.isEmpty()) return err;
        err = validatePassword(password);
        if (!err.isEmpty()) return err;
        if (!password.equals(confirm == null ? "" : confirm)) {
            return "两次填的密码不一样，再填一次。";
        }
        err = validateContact(contact);
        if (!err.isEmpty()) return err;
        if (trim(recoveryQuestion).isEmpty()) {
            return "选一个找回问题，忘记密码时靠它。";
        }
        if (trim(recoveryAnswer).length() < 2) {
            return "找回问题的答案至少 2 个字，记牢它。";
        }
        return "";
    }

    // ---- password hashing ----

    /** Salted PBKDF2 record: pbkdf2$iterations$saltB64$hashB64. */
    public static String hashSecret(String secret) {
        byte[] salt = new byte[SALT_BYTES];
        new SecureRandom().nextBytes(salt);
        byte[] hash = pbkdf2(secret, salt, PBKDF2_ITERATIONS);
        return "pbkdf2$" + PBKDF2_ITERATIONS + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(hash);
    }

    public static boolean verifySecret(String secret, String record) {
        if (secret == null || record == null) return false;
        String[] parts = record.split("\\$", -1);
        if (parts.length != 4 || !"pbkdf2".equals(parts[0])) return false;
        try {
            int iterations = Integer.parseInt(parts[1]);
            if (iterations < 10_000 || iterations > 2_000_000) return false;
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(secret, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String secret, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(
                    secret.toCharArray(), salt, iterations, HASH_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("hash unavailable", e);
        }
    }

    /** Recovery answers compare forgivingly: trim + lower case. */
    public static String normalizeAnswer(String answer) {
        return trim(answer).toLowerCase(java.util.Locale.ROOT);
    }

    // ---- account record (single line, tab separated, escaped) ----

    public static final class Account {
        public String nickname = "";
        public String account = "";
        public String contact = "";
        public String passwordRecord = "";
        public String recoveryQuestion = "";
        public String recoveryRecord = "";
        public long createdAt;
    }

    public static String serialize(Account a) {
        return String.join("\t",
                esc(a.nickname), esc(a.account), esc(a.contact),
                esc(a.passwordRecord), esc(a.recoveryQuestion),
                esc(a.recoveryRecord), String.valueOf(a.createdAt));
    }

    public static Account parse(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String[] p = raw.split("\t", -1);
        if (p.length != 7) return null;
        Account a = new Account();
        a.nickname = unesc(p[0]);
        a.account = unesc(p[1]);
        a.contact = unesc(p[2]);
        a.passwordRecord = unesc(p[3]);
        a.recoveryQuestion = unesc(p[4]);
        a.recoveryRecord = unesc(p[5]);
        try {
            a.createdAt = Long.parseLong(p[6]);
        } catch (NumberFormatException e) {
            a.createdAt = 0;
        }
        if (a.account.isEmpty() || a.passwordRecord.isEmpty()) return null;
        return a;
    }

    private static String esc(String s) {
        return (s == null ? "" : s)
                .replace("\\", "\\\\").replace("\t", "\\t")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unesc(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                out.append(n == 't' ? '\t' : n == 'n' ? '\n'
                        : n == 'r' ? '\r' : n);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    // ---- login lockout ----

    /** Milliseconds still locked at {@code now}, 0 when free. */
    public static long lockedForMs(int failures, long lastFailureAt,
                                   long now) {
        if (failures < MAX_FAILURES) return 0;
        long until = lastFailureAt + LOCK_MS;
        return now >= until ? 0 : until - now;
    }

    public static String lockText(long lockedMs) {
        long sec = (lockedMs + 999) / 1000;
        return "密码错太多次了，先等 " + sec + " 秒再试。";
    }

    // ---- remembered session ----

    public static String newSessionToken() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw);
    }

    /** Session record: token + "\t" + expiry epoch ms. */
    public static String sessionRecord(String token, long now) {
        return token + "\t" + (now + SESSION_MS);
    }

    public static boolean sessionValid(String record, long now) {
        if (record == null) return false;
        int tab = record.lastIndexOf('\t');
        if (tab <= 0) return false;
        try {
            return now < Long.parseLong(record.substring(tab + 1));
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ---- copy (plain language, shown on the login page) ----

    public static final String[] RECOVERY_QUESTIONS = {
            "你小时候住的城市叫什么？",
            "你第一所学校叫什么？",
            "你最喜欢吃的东西是什么？",
            "你家人的名字里有一个字是什么？",
    };

    public static String localAccountNote() {
        return "应用锁只防别人打开这个 APP，密码只存在这台手机里，"
                + "不用服务器也不用联网。它不是云账号：换手机不会"
                + "自动跟过去，换手机请用「换手机搬家」。"
                + "密码忘了只能靠找回问题，所以答案要记牢。";
    }

    public static String upgradeNote() {
        return "你原来的网站和数据都还在。应用锁默认关，"
                + "打开直接进工作台；想防别人打开 APP，"
                + "再到「我的」里自己开启。";
    }

    public static String[] allCopy() {
        java.util.List<String> copy = new java.util.ArrayList<>();
        copy.add(localAccountNote());
        copy.add(upgradeNote());
        copy.add(lockText(30_000));
        for (String q : RECOVERY_QUESTIONS) copy.add(q);
        return copy.toArray(new String[0]);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** UTF-8 bytes helper kept for callers that hash outside. */
    public static byte[] utf8(String s) {
        return (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
    }
}
