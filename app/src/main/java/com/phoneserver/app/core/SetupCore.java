package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v2.6.4 "必开功能" checklist: pure-Java logic behind the card that
 * walks a beginner through the phone settings a long-running server
 * needs (battery, notifications, payment listening, autostart,
 * Wi-Fi staying on, background data).
 *
 * This class only owns the copy and the counting. Reading the real
 * phone state and jumping to the system settings pages is the
 * Android layer's job; it feeds one boolean per {@link Item} (in
 * enum order) into {@link #missingCount(boolean[])} /
 * {@link #allDone(boolean[])} and renders {@link Item#title},
 * {@link Item#why} and {@link Item#actionLabel}.
 *
 * All copy is beginner-facing, so it must stay clear of
 * {@link EasyCore#BANNED_EASY_TERMS}; the tests scan
 * {@link #allCopy()} for that.
 */
public final class SetupCore {

    private SetupCore() { }

    /** One must-enable phone setting, in the order shown to the user. */
    public enum Item {
        BATTERY(
                "允许后台一直运行（关电池优化）",
                "不开的话，手机省电时可能把服务器停掉，网站就打不开了。",
                "去设置"),
        NOTIFICATION(
                "允许这个 APP 发通知",
                "不开的话，有人付款、网址变了、服务器停了，你都收不到提醒。",
                "去设置"),
        PAY_LISTENER(
                "允许读取微信 / 支付宝到账通知",
                "不开的话，客人付了钱 APP 也不知道，订单不会自己发货，"
                        + "要你手动处理。",
                "去开启"),
        AUTOSTART(
                "允许开机后自己启动",
                "不开的话，手机重启后服务器不会自己起来，网站会一直打不开，"
                        + "要你手动打开。",
                "去设置"),
        WAKE_WIFI(
                "让 Wi-Fi 一直连着（锁屏不断网）",
                "不开的话，锁屏久了 Wi-Fi 可能断开，别人就打不开网站了。",
                "去设置"),
        BACKGROUND_DATA(
                "允许后台用流量上网",
                "不开的话，APP 在后台时可能连不上网，别人打开网站会失败，"
                        + "付款提醒也可能收不到。",
                "去设置");

        /** What to turn on, in plain words. */
        public final String title;
        /** What goes wrong if it stays off. */
        public final String why;
        /** Button label that jumps to the phone's settings. */
        public final String actionLabel;

        Item(String title, String why, String actionLabel) {
            this.title = title;
            this.why = why;
            this.actionLabel = actionLabel;
        }
    }

    /** How many checklist items there are in total. */
    public static int itemCount() {
        return Item.values().length;
    }

    /**
     * Whether one item is done. {@code done} is indexed by enum
     * order; a null or too-short array counts as "not done yet"
     * rather than crashing the card.
     */
    public static boolean isDone(boolean[] done, Item item) {
        if (done == null || item == null) return false;
        int i = item.ordinal();
        return i < done.length && done[i];
    }

    /** How many items are already done (extra entries are ignored). */
    public static int doneCount(boolean[] done) {
        int n = 0;
        for (Item item : Item.values()) {
            if (isDone(done, item)) n++;
        }
        return n;
    }

    /** How many items are still missing. Null/short array = missing. */
    public static int missingCount(boolean[] done) {
        return itemCount() - doneCount(done);
    }

    /** True only when every item is done. */
    public static boolean allDone(boolean[] done) {
        return missingCount(done) == 0;
    }

    /** Card heading for the checklist. */
    public static String cardTitle(int missing) {
        if (missing > 0) {
            return "让服务器稳定运行，还差 " + missing + " 项";
        }
        return "服务器稳定运行设置已就绪";
    }

    /** Small progress line under the heading, e.g. "已完成 2/6 项". */
    public static String progressText(boolean[] done) {
        return "已完成 " + doneCount(done) + "/" + itemCount() + " 项";
    }

    /** Every beginner-facing string here, for the banned-term scan. */
    public static List<String> allCopy() {
        List<String> out = new ArrayList<>();
        for (Item item : Item.values()) {
            out.add(item.title);
            out.add(item.why);
            out.add(item.actionLabel);
        }
        out.add(cardTitle(0));
        out.add(cardTitle(1));
        out.add(cardTitle(itemCount()));
        out.add(progressText(null));
        out.add(progressText(new boolean[itemCount()]));
        return out;
    }
}
