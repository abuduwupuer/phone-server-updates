package com.phoneserver.app.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v4.2.9 「AI管家全自动开店」pure logic.
 *
 * The user uploads source + a collection QR code once; the
 * butler then does every step an app can do alone, in order:
 * deploy the site, detect the PHP version the source needs
 * and set it, start the site, open the public address, sync
 * the fixed address when one is already configured (never
 * pretend one exists when it does not), run the payment
 * setup checks (bind shop / secret / QR sync automatically;
 * system switches only the user can flip are guided once),
 * and finish with a notification + a shareable address.
 *
 * This class owns decisions and copy only. Android work
 * (file picking, starting services, tunnels, settings jumps)
 * lives in MainActivity / PayHeal / FreeDomainSync.
 * Copy avoids EasyCore.BANNED_EASY_TERMS (tests scan allCopy).
 */
public final class AutoShopCore {

    private AutoShopCore() { }

    public static final String ENTRY_LABEL = "一键全自动开店";
    public static final String TITLE = "AI管家全自动开店";
    public static final String INTRO =
            "你只要上传源码和收款码，剩下的管家自己做：放好网站、"
            + "选对 PHP 版本、启动、生成别人能打开的网址、"
            + "配好固定网址（配过的话）、开通收款检查。"
            + "只有手机系统不让 APP 自己开的开关，才会请你点一次。";

    /** Ordered steps of one auto-shop run. */
    public enum Step {
        DEPLOY("放好网站", "把源码放进来并自动配好"),
        PHP("选对 PHP 版本", "看源码需要哪个版本，自动设好"),
        START("启动网站", "把网站开起来"),
        PUBLIC("生成别人能打开的网址", "不用连同一个 Wi-Fi 也能打开"),
        DOMAIN("固定网址", "配过固定网址就自动同步；没配就先用免费网址"),
        PAY("收款开通检查", "绑商城、密钥、收款码自动弄好，系统开关引导你开"),
        DONE("开店完成", "把网址发给顾客就能营业");

        public final String title;
        public final String hint;
        Step(String title, String hint) {
            this.title = title;
            this.hint = hint;
        }
    }

    public enum State { WAITING, RUNNING, OK, NEED_USER, FAILED, SKIPPED }

    public static String stateMark(State s) {
        switch (s) {
            case OK: return "✓";
            case RUNNING: return "…";
            case NEED_USER: return "!";
            case FAILED: return "✗";
            case SKIPPED: return "–";
            default: return "○";
        }
    }

    /** One rendered progress line. */
    public static String stepLine(Step step, State state, String detail) {
        StringBuilder sb = new StringBuilder();
        sb.append(stateMark(state)).append(' ').append(step.title);
        if (detail != null && !detail.trim().isEmpty()) {
            sb.append("：").append(detail.trim());
        }
        return sb.toString();
    }

    public static String progressText(int settled, int total) {
        if (total <= 0) return "";
        int s = Math.max(0, Math.min(settled, total));
        return "已完成 " + s + " / " + total + " 步";
    }

    // ---- PHP version detection -----------------------------------

    /** Result of detecting which bundled PHP a site needs. */
    public static final class PhpPick {
        /** Bundled PhpVersionCore id to set, never null. */
        public final String phpId;
        /** Plain-language reason, shown to the user. */
        public final String reason;
        /** True when a real signal (not the default) decided. */
        public final boolean detected;
        /** Non-empty when no bundled version can satisfy the source. */
        public final String impossible;

        PhpPick(String phpId, String reason, boolean detected,
                String impossible) {
            this.phpId = phpId;
            this.reason = reason;
            this.detected = detected;
            this.impossible = impossible;
        }
    }

    /**
     * Decide the PHP version from every signal we have, strongest
     * first: an explicit error message from the site itself
     * ("requires PHP >= 8.0"), the composer.json constraint,
     * code features that only exist in newer PHP, removed-in-8
     * functions (old source), else the tuned default 8.3.
     * A ">= 8.0" need picks 8.3 (the version the app is tuned
     * for), not the newest, unless 8.3 cannot satisfy it.
     */
    public static PhpPick detectPhp(String composerConstraint,
                                    String errorText,
                                    String codeSample,
                                    boolean usesRemovedInPhp8) {
        String fromError = phpNeedFromError(errorText);
        if (fromError != null) {
            return pickForNeed(fromError,
                    "网站自己提示需要 PHP " + fromError + " 以上");
        }
        if (composerConstraint != null
                && !composerConstraint.trim().isEmpty()) {
            String picked = EasyCore.pickForConstraint(
                    composerConstraint.trim());
            if (picked != null) {
                return new PhpPick(picked,
                        "源码写明需要 PHP " + composerConstraint.trim()
                                + "，已选 " + picked,
                        true, "");
            }
            return new PhpPick(PhpVersionCore.DEFAULT_ID,
                    "源码写明需要 PHP " + composerConstraint.trim()
                            + "，手机里没有能满足的版本",
                    true,
                    "源码需要 PHP " + composerConstraint.trim()
                            + "，手机里带的版本（7.3 / 7.4 / 8.2 / "
                            + "8.3 / 8.5）都满足不了。换一份支持这些"
                            + "版本的源码，或让源码作者放宽要求。");
        }
        String feature = phpFeatureNeed(codeSample);
        if (feature != null) {
            return pickForNeed(feature,
                    "源码用了 PHP " + feature + " 才有的写法");
        }
        if (usesRemovedInPhp8) {
            return new PhpPick("7.4",
                    "源码用了新版 PHP 已删掉的老写法，已选 7.4",
                    true, "");
        }
        return new PhpPick(PhpVersionCore.DEFAULT_ID,
                "没看出特殊要求，用推荐的 PHP "
                        + PhpVersionCore.DEFAULT_ID,
                false, "");
    }

    /** Lowest sensible bundled version for a ">= X.Y" need. */
    private static PhpPick pickForNeed(String need, String why) {
        // Prefer the tuned default when it satisfies the need.
        if (compare(PhpVersionCore.DEFAULT_ID, need) >= 0) {
            return new PhpPick(PhpVersionCore.DEFAULT_ID,
                    why + "，已选 " + PhpVersionCore.DEFAULT_ID,
                    true, "");
        }
        for (PhpVersionCore.Version v : PhpVersionCore.VERSIONS) {
            if (compare(v.id, need) >= 0) {
                return new PhpPick(v.id, why + "，已选 " + v.id,
                        true, "");
            }
        }
        return new PhpPick(PhpVersionCore.DEFAULT_ID,
                why + "，手机里没有这么新的版本", true,
                why + "，手机里最新只有 PHP 8.5，跑不了这份源码。"
                        + "换一份要求低一点的源码再试。");
    }

    private static final Pattern[] ERROR_PATTERNS = {
            // requires PHP >= 8.0 / requires PHP version 8.0 or higher
            Pattern.compile("(?i)requires?\\s+php(?:\\s+version)?"
                    + "\\s*(?:>=|>|at\\s+least)?\\s*(\\d+)\\.(\\d+)"),
            // PHP 7.4.33 ... >= 8.0  (current version named first)
            Pattern.compile("(?i)php\\s+\\d+\\.\\d+(?:\\.\\d+)?[^\\n]{0,60}?"
                    + ">=\\s*(\\d+)\\.(\\d+)"),
            // 需要 PHP 8.0 以上 / PHP 版本需 >= 8.0
            Pattern.compile("php[^\\n]{0,20}?(\\d+)\\.(\\d+)\\s*"
                    + "(?:以上|或更高|及以上)"),
            Pattern.compile("(?:需要|要求|需)[^\\n]{0,12}?php\\s*"
                    + "(?:>=\\s*)?(\\d+)\\.(\\d+)",
                    Pattern.CASE_INSENSITIVE),
    };

    /**
     * Extract a "needs PHP >= X.Y" requirement from an error page
     * or log text. Returns "X.Y" or null. A bare mention of the
     * current version ("PHP 7.4.33") is not a requirement.
     */
    public static String phpNeedFromError(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        for (Pattern p : ERROR_PATTERNS) {
            Matcher m = p.matcher(text);
            if (m.find()) {
                int major = Integer.parseInt(m.group(1));
                int minor = Integer.parseInt(m.group(2));
                if (major >= 5 && major <= 9 && minor <= 9) {
                    return major + "." + minor;
                }
            }
        }
        return null;
    }

    /**
     * Code features that pin a minimum PHP version. Bounded and
     * conservative: only unmistakable syntax counts.
     * Returns "X.Y" or null.
     */
    public static String phpFeatureNeed(String code) {
        if (code == null || code.isEmpty()) return null;
        // PHP 8.1: enums, readonly properties, first-class callable
        if (Pattern.compile("(?m)^\\s*(?:final\\s+)?enum\\s+\\w+\\s*"
                + "(?::\\s*\\w+\\s*)?\\{").matcher(code).find()
                || Pattern.compile("\\breadonly\\s+(?:public|private"
                        + "|protected|class)\\b").matcher(code).find()
                || code.contains("(...)")) {
            return "8.1";
        }
        // PHP 8.0: match expression, named arguments, ?->, union types
        // in a signature, str_contains family, constructor promotion.
        if (Pattern.compile("\\bmatch\\s*\\([^)]*\\)\\s*\\{")
                        .matcher(code).find()
                || code.contains("?->")
                || Pattern.compile("\\bstr_(?:contains|starts_with"
                        + "|ends_with)\\s*\\(").matcher(code).find()
                || Pattern.compile("function\\s+__construct\\s*\\(\\s*"
                        + "(?:public|private|protected)\\s+")
                        .matcher(code).find()) {
            return "8.0";
        }
        // PHP 7.4: typed properties, arrow functions.
        if (Pattern.compile("\\bfn\\s*\\([^)]*\\)\\s*=>")
                        .matcher(code).find()
                || Pattern.compile("(?m)^\\s*(?:public|private|protected)"
                        + "\\s+(?:\\?\\w+|int|string|float|bool|array)"
                        + "\\s+\\$\\w+\\s*[;=]")
                        .matcher(code).find()) {
            return "7.4";
        }
        return null;
    }

    /**
     * Bounded scan of a site's own PHP files for version-pinning
     * features (skips vendor/, caps files and size). Returns the
     * highest minimum version found, or null.
     */
    public static String scanCodeFeatureNeed(File siteRoot) {
        if (siteRoot == null || !siteRoot.isDirectory()) return null;
        List<File> queue = new ArrayList<>();
        queue.add(siteRoot);
        int scanned = 0;
        String best = null;
        while (!queue.isEmpty() && scanned < 80) {
            File dir = queue.remove(queue.size() - 1);
            File[] kids = dir.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k.isDirectory()) {
                    String n = k.getName();
                    if (!n.equals("vendor") && !n.startsWith(".")) {
                        queue.add(k);
                    }
                } else if (k.getName().toLowerCase(Locale.ROOT)
                        .endsWith(".php") && k.length() <= 256 * 1024) {
                    scanned++;
                    try {
                        String text = new String(
                                Files.readAllBytes(k.toPath()),
                                StandardCharsets.UTF_8);
                        String need = phpFeatureNeed(text);
                        if (need != null && (best == null
                                || compare(need, best) > 0)) {
                            best = need;
                        }
                    } catch (Exception ignored) { }
                    if (scanned >= 80) break;
                }
            }
        }
        return best;
    }

    /** Full detection against a deployed site directory. */
    public static PhpPick detectForSite(File siteRoot, String errorText) {
        String constraint = EasyCore.composerPhpConstraint(siteRoot);
        String feature = constraint == null
                ? scanCodeFeatureNeed(siteRoot) : null;
        boolean removed = constraint == null
                && EasyCore.siteUsesRemovedInPhp8(siteRoot);
        // Old source can use 7.4-era syntax AND functions PHP 8
        // deleted: the deleted functions win, pin to 7.4.
        if (removed && phpNeedFromError(errorText) == null
                && (feature == null || compare(feature, "8.0") < 0)) {
            return new PhpPick("7.4",
                    "源码用了新版 PHP 已删掉的老写法，已选 7.4",
                    true, "");
        }
        // Reuse detectPhp ordering: error > composer > feature.
        if (feature != null && phpNeedFromError(errorText) == null) {
            return pickForNeed(feature,
                    "源码用了 PHP " + feature + " 才有的写法");
        }
        return detectPhp(constraint, errorText, null, removed);
    }

    static int compare(String a, String b) {
        int[] x = parts(a);
        int[] y = parts(b);
        if (x[0] != y[0]) return x[0] - y[0];
        return x[1] - y[1];
    }

    private static int[] parts(String v) {
        int[] out = {0, 0};
        if (v == null) return out;
        String[] s = v.trim().split("\\.");
        try {
            if (s.length > 0) out[0] = Integer.parseInt(
                    s[0].replaceAll("[^0-9]", ""));
            if (s.length > 1) out[1] = Integer.parseInt(
                    s[1].replaceAll("[^0-9]", ""));
        } catch (Exception ignored) { }
        return out;
    }

    // ---- fixed address decision ----------------------------------

    public enum DomainPlan {
        /** Already configured: sync it to the new address. */
        SYNC_CONFIGURED,
        /** Not configured: free address now, guide once. */
        FREE_NOW_GUIDE_ONCE
    }

    public static DomainPlan domainPlan(boolean configured) {
        return configured ? DomainPlan.SYNC_CONFIGURED
                : DomainPlan.FREE_NOW_GUIDE_ONCE;
    }

    public static String domainDetail(boolean configured, String domain,
                                      boolean syncOk, String syncMsg) {
        if (!configured) {
            return "还没配固定网址，先用免费生成的网址营业；"
                    + "想网址不变，点下面「配固定网址」填一次就行。";
        }
        String d = domain == null ? "" : domain.trim();
        if (syncOk) {
            return "固定网址 " + d + " 已同步，顾客打开它就是你的店。";
        }
        return "固定网址 " + d + " 这次没同步上"
                + (syncMsg == null || syncMsg.trim().isEmpty()
                        ? "" : "（" + syncMsg.trim() + "）")
                + "。先用免费网址营业，稍后管家会自动再同步；"
                + "一直不行就去固定网址设置里看原因。";
    }

    // ---- payment setup decision ----------------------------------

    /**
     * Split the missing payment items into what the app fixes
     * alone vs. what only the user can flip. Input: done/skipped
     * arrays in PaySetupCore.Item order (after auto-setup ran).
     */
    public static final class PayPlan {
        public final List<PaySetupCore.Item> autoFixed =
                new ArrayList<>();
        public final List<PaySetupCore.Item> needUser =
                new ArrayList<>();
        public boolean allSettled() { return needUser.isEmpty(); }
    }

    /** Items the app can settle without the user touching settings. */
    public static boolean payItemAuto(PaySetupCore.Item item) {
        switch (item) {
            case LISTENER_ON:
            case BIND_SITE:
            case SERVER_RUNNING:
            case PUBLIC_URL:
                return true;
            default:
                return false;
        }
    }

    public static PayPlan payPlan(boolean[] done, boolean[] skipped) {
        PayPlan plan = new PayPlan();
        for (PaySetupCore.Item item : PaySetupCore.Item.values()) {
            if (PaySetupCore.isSettled(done, skipped, item)) continue;
            // QR upload is the user's one input, not a settings
            // switch: missing QR means "upload it", guided once.
            if (payItemAuto(item)) plan.autoFixed.add(item);
            else plan.needUser.add(item);
        }
        return plan;
    }

    public static String payDetail(boolean hasQr, PayPlan plan) {
        if (!hasQr) {
            return "还没上传收款码：点下面「上传收款码」传一张微信或"
                    + "支付宝的，绑商城、密钥、同步管家自动弄好。";
        }
        if (plan == null || plan.allSettled()) {
            return "收款检查全部通过。最后真付一笔小额测试单，"
                    + "看到自动确认才算真的通了。";
        }
        StringBuilder sb = new StringBuilder(
                "绑商城、密钥、收款码已自动弄好，还差你点一次的：");
        for (int i = 0; i < plan.needUser.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(plan.needUser.get(i).title);
        }
        sb.append("。点下面按钮逐项开，开完回来不用再点别的。");
        return sb.toString();
    }

    // ---- finish / failure copy -----------------------------------

    /** The address to share: fixed when synced, else the free one. */
    public static String shareAddress(boolean domainConfigured,
                                      boolean domainSyncOk,
                                      String domain,
                                      String publicUrl) {
        if (domainConfigured && domainSyncOk && domain != null
                && !domain.trim().isEmpty()) {
            return "https://" + domain.trim();
        }
        return publicUrl == null ? "" : publicUrl.trim();
    }

    public static String shareText(String siteName, String address) {
        String name = siteName == null || siteName.trim().isEmpty()
                ? "我的店" : siteName.trim();
        return name + "开好了，打开就能下单：" + address;
    }

    public static String finishTitle(boolean fullyReady) {
        return fullyReady ? "开店完成，可以营业了"
                : "店开好了，还差你点一次";
    }

    public static String finishBody(String siteName, String address,
                                    boolean domainConfigured,
                                    List<String> needUserLines) {
        StringBuilder sb = new StringBuilder();
        String name = siteName == null || siteName.trim().isEmpty()
                ? "你的店" : "「" + siteName.trim() + "」";
        sb.append(name).append("已经开起来了。\n\n顾客网址：\n")
                .append(address).append("\n\n");
        if (!domainConfigured) {
            sb.append("这是免费生成的网址，重启手机或换网络后可能"
                    + "会变，变了要重新发给顾客。想一直不变，"
                    + "去配固定网址（填一次就行）。\n\n");
        }
        if (needUserLines != null && !needUserLines.isEmpty()) {
            sb.append("还差你点一次的（不影响先打开店）：\n");
            for (String line : needUserLines) {
                sb.append("· ").append(line).append("\n");
            }
            sb.append("\n");
        }
        sb.append("手机要一直开机、联网，店才开着。"
                + "最后真付一笔小额测试单，看到自动确认才算收款通了。");
        return sb.toString();
    }

    public static String notifyTitle(boolean fullyReady) {
        return fullyReady ? "开店完成" : "店开好了，还差一步";
    }

    public static String notifyBody(String address) {
        return "顾客网址：" + address + "，点开可以复制发给顾客。";
    }

    /** Failure line: what failed, why, and the exact next step. */
    public static String failureText(Step step, String reason,
                                     String nextStep) {
        StringBuilder sb = new StringBuilder();
        sb.append(step.title).append("这步没成功");
        if (reason != null && !reason.trim().isEmpty()) {
            sb.append("：").append(reason.trim());
        }
        sb.append("。");
        if (nextStep != null && !nextStep.trim().isEmpty()) {
            sb.append("下一步：").append(nextStep.trim());
        }
        sb.append("前面做好的不会丢，修好再点一次「")
                .append(ENTRY_LABEL).append("」会接着走。");
        return sb.toString();
    }

    /** Every user-facing string, for the banned-terms scan. */
    public static String allCopy() {
        StringBuilder sb = new StringBuilder();
        sb.append(ENTRY_LABEL).append(TITLE).append(INTRO);
        for (Step s : Step.values()) {
            sb.append(s.title).append(s.hint)
                    .append(stepLine(s, State.OK, "示例"));
        }
        sb.append(domainDetail(true, "example.com", true, ""));
        sb.append(domainDetail(true, "example.com", false, "示例"));
        sb.append(domainDetail(false, "", false, ""));
        sb.append(payDetail(false, null));
        sb.append(payDetail(true, payPlan(new boolean[0],
                new boolean[0])));
        sb.append(finishBody("示例店", "https://example.com", false,
                java.util.Collections.singletonList("示例")));
        sb.append(finishBody("示例店", "https://example.com", true,
                null));
        sb.append(shareText("示例店", "https://example.com"));
        sb.append(notifyBody("https://example.com"));
        sb.append(failureText(Step.PUBLIC, "示例原因", "示例下一步"));
        sb.append(detectPhp(">=8.0", null, null, false).reason);
        sb.append(detectPhp(null, "requires PHP >= 8.0", null,
                false).reason);
        sb.append(detectPhp(null, null, null, true).reason);
        sb.append(detectPhp(null, null, null, false).reason);
        sb.append(detectPhp(">=9.0", null, null, false).impossible);
        return sb.toString();
    }
}
