package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v4.1.4 "收款省心": the payment listener heals itself.
 *
 * User asked for payment to work like the server — upload and
 * start, everything else automatic, the old long instructions
 * locked away under 高级设置. This class owns the pure decisions:
 *
 *  - how a dropped listener connection is repaired, in order:
 *    ask the system to rebind (a few times, backing off), then
 *    toggle our own listener component off/on to force a fresh
 *    bind, and only then ask the user to touch system settings;
 *  - which setup items the APP handles by itself (listener
 *    switch, binding the current shop), which few steps truly
 *    need the user (upload a QR code, allow notification
 *    access, turn on arrival notices inside WeChat/Alipay,
 *    paste the secret into the shop backend once), and which
 *    are advanced extras that stay folded away;
 *  - the one-sentence status + button label for every state,
 *    including "正在自动修复，不用你管".
 *
 * Android side effects live in PayHeal; this stays testable.
 * Copy avoids {@link EasyCore#BANNED_EASY_TERMS}.
 */
public final class PayHealCore {

    private PayHealCore() { }

    /** What to do next about a disconnected listener. */
    public enum Action {
        /** Connected (or payment off): nothing to repair. */
        NONE,
        /** Ask the system to rebind the listener service. */
        REBIND,
        /** Disable + re-enable our listener component, forcing
         *  the system to bind it again from scratch. */
        TOGGLE_COMPONENT,
        /** Automatic repair is exhausted (or access was never
         *  granted): only the user in system settings can fix. */
        NEED_USER
    }

    /** Rebind tries before escalating to a component toggle. */
    public static final int REBIND_TRIES = 3;

    /** Watchdog heartbeat period while payment is on. */
    public static final long WATCHDOG_MS = 60_000L;

    /** After a full failed repair cycle, keep retrying this
     *  slowly in the background instead of giving up forever. */
    public static final long SLOW_RETRY_MS = 5 * 60_000L;

    /**
     * Next repair action. {@code attempts} counts repair tries
     * already made in this cycle (0 = just noticed the drop).
     */
    public static Action nextAction(boolean enabled,
            boolean accessGranted, boolean connected, int attempts) {
        if (connected) return Action.NONE;
        if (!enabled) return Action.NONE;
        if (!accessGranted) return Action.NEED_USER;
        if (attempts < REBIND_TRIES) return Action.REBIND;
        if (attempts == REBIND_TRIES) return Action.TOGGLE_COMPONENT;
        return Action.NEED_USER;
    }

    /** True when a whole repair cycle failed and the user is
     *  the only remaining fix (slow background retry aside). */
    public static boolean exhausted(boolean enabled,
            boolean accessGranted, boolean connected, int attempts) {
        return enabled && accessGranted && !connected
                && attempts > REBIND_TRIES;
    }

    /** Delay before repair try number {@code attempts} (0-based
     *  count of tries already made). First try is immediate. */
    public static long delayBeforeAttempt(int attempts) {
        switch (attempts) {
            case 0: return 0L;
            case 1: return 10_000L;
            case 2: return 30_000L;
            case 3: return 60_000L;
            default: return SLOW_RETRY_MS;
        }
    }

    /** Is a repair try due at {@code nowMs}? */
    public static boolean healDue(long nowMs, long lastAttemptMs,
            int attempts) {
        if (lastAttemptMs <= 0) return true;
        return nowMs - lastAttemptMs >= delayBeforeAttempt(attempts);
    }

    // ---- setup tiers: auto / essential / advanced -------------

    /** Who handles a setup item. */
    public enum Tier {
        /** APP does it alone; never shown as homework. */
        AUTO,
        /** Truly needs the user; the only steps kept visible. */
        ESSENTIAL,
        /** Old detailed settings; folded under 高级设置. */
        ADVANCED
    }

    public static Tier tierOf(PaySetupCore.Item item) {
        if (item == null) return Tier.ADVANCED;
        switch (item) {
            case LISTENER_ON:
            case BIND_SITE:
                // One-tap setup flips the switch and binds the
                // current shop; asking the user was pure noise.
                return Tier.AUTO;
            case QR_WECHAT:
            case QR_ALIPAY:
            case LISTENER_ACCESS:
            case SECRET_TESTED:
            case WECHAT_NOTICE:
            case ALIPAY_NOTICE:
                return Tier.ESSENTIAL;
            default:
                return Tier.ADVANCED;
        }
    }

    /** The few steps only the user can do, in order. */
    public enum Step {
        UPLOAD_QR("上传微信或支付宝收款码（传一个就行）"),
        ALLOW_ACCESS("允许 APP 看到账通知（点按钮去开一次）"),
        WECHAT_NOTICE("微信里打开收款到账通知"),
        ALIPAY_NOTICE("支付宝里打开收款到账通知"),
        PASTE_SECRET("把密钥粘贴到商城后台（只填这一次）");

        public final String label;

        Step(String label) { this.label = label; }
    }

    private static boolean flag(boolean[] arr,
            PaySetupCore.Item item) {
        int i = item.ordinal();
        return arr != null && i < arr.length && arr[i];
    }

    private static boolean settled(boolean[] done,
            boolean[] skipped, PaySetupCore.Item item) {
        return PaySetupCore.isSettled(done, skipped, item);
    }

    /**
     * Essential steps still missing, from real done/skipped
     * state. A channel's arrival-notice step only appears when
     * that channel's QR is actually uploaded; the secret step
     * disappears once a test callback passed. Auto items
     * (switch, binding) never appear here.
     */
    public static List<Step> remainingEssentialSteps(
            boolean[] done, boolean[] skipped) {
        List<Step> out = new ArrayList<>();
        boolean wechatQr = flag(done, PaySetupCore.Item.QR_WECHAT);
        boolean alipayQr = flag(done, PaySetupCore.Item.QR_ALIPAY);
        if (!wechatQr && !alipayQr) out.add(Step.UPLOAD_QR);
        if (!flag(done, PaySetupCore.Item.LISTENER_ACCESS)) {
            out.add(Step.ALLOW_ACCESS);
        }
        if (wechatQr && !settled(done, skipped,
                PaySetupCore.Item.WECHAT_NOTICE)) {
            out.add(Step.WECHAT_NOTICE);
        }
        if (alipayQr && !settled(done, skipped,
                PaySetupCore.Item.ALIPAY_NOTICE)) {
            out.add(Step.ALIPAY_NOTICE);
        }
        if (!flag(done, PaySetupCore.Item.SECRET_TESTED)) {
            out.add(Step.PASTE_SECRET);
        }
        return out;
    }

    /** One line over the essential steps, "" steps = all done. */
    public static String essentialTitle(List<Step> remaining) {
        if (remaining == null || remaining.isEmpty()) {
            return "必要步骤都开好了，收款自己会工作。";
        }
        return "只剩 " + remaining.size()
                + " 步要你动手，其余 APP 自己弄好：";
    }

    // ---- one-sentence status ----------------------------------

    /**
     * Status sentence for the payment page / centre.
     * {@code healing} = an automatic repair cycle is running;
     * {@code exhausted} = it failed and needs the user.
     */
    public static String statusLine(boolean enabled,
            boolean accessGranted, boolean connected,
            boolean healing, boolean exhausted) {
        if (!enabled) {
            return "收款还没打开。点下面按钮，APP 自己开好，"
                    + "你只管传收款码。";
        }
        if (!accessGranted) {
            return "还差一步：允许 APP 看到账通知，"
                    + "收了钱它才知道。";
        }
        if (connected) {
            return "监听已连接，但还没有收到真实到账测试，暂时不能说收款正常。请测一笔小额到账。";
        }
        if (exhausted) {
            return "收款连接断了，自动修复没成功。"
                    + "点下面按钮去系统设置里重新允许一次。";
        }
        if (healing) {
            return "收款连接断了，正在自动修复，不用你管，"
                    + "稍等一会儿就好。";
        }
        return "收款没连上，点下面按钮自动修复。";
    }

    /** Button under the status; empty when healthy. */
    public static String fixLabel(boolean enabled,
            boolean accessGranted, boolean connected,
            boolean healing, boolean exhausted) {
        if (enabled && accessGranted && connected) return "";
        if (!enabled) return "一键开通收款";
        if (!accessGranted) return "点这里去允许";
        if (exhausted) return "点这里去系统设置修";
        if (healing) return "正在自动修复，点这里加快";
        return "一键自动修复";
    }

    public static boolean healthy(boolean enabled,
            boolean accessGranted, boolean connected) {
        return enabled && accessGranted && connected;
    }

    /** Every beginner-facing string here, for the banned scan. */
    public static List<String> allCopy() {
        List<String> out = new ArrayList<>();
        for (Step s : Step.values()) out.add(s.label);
        out.add(essentialTitle(null));
        out.add(essentialTitle(remainingEssentialSteps(
                new boolean[PaySetupCore.itemCount()],
                new boolean[PaySetupCore.itemCount()])));
        boolean[] states = {false, true};
        for (boolean e : states) {
            for (boolean a : states) {
                for (boolean c : states) {
                    for (boolean h : states) {
                        for (boolean x : states) {
                            out.add(statusLine(e, a, c, h, x));
                            out.add(fixLabel(e, a, c, h, x));
                        }
                    }
                }
            }
        }
        return out;
    }
}
