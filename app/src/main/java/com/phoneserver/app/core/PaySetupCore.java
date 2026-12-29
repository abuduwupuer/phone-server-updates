package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v2.10 "收款开通检查": uploading the QR codes alone does NOT make
 * auto-confirm work. The phone also needs notification access, the
 * listener switch, a bound shop, the shared secret pasted into the
 * shop, WeChat/Alipay collection notifications turned on inside
 * those apps, this app allowed to notify and run in background,
 * and the site actually running with a public URL.
 *
 * This class owns the checklist copy and counting only. Reading
 * the real phone state is the Android layer's job
 * (PaySetupCheck); it feeds one boolean per {@link Item} (enum
 * order) plus the user's "我不用这个" skips.
 *
 * All copy is beginner-facing: keep it clear of
 * {@link EasyCore#BANNED_EASY_TERMS} (tests scan {@link #allCopy()}).
 */
public final class PaySetupCore {

    private PaySetupCore() { }

    /** One thing that must be on before money auto-confirms. */
    public enum Item {
        QR_WECHAT(
                "上传微信收款码",
                "没传的话，顾客用微信付款时看不到码。传好会自动同步到商城。",
                "去上传", true),
        QR_ALIPAY(
                "上传支付宝收款码",
                "没传的话，顾客用支付宝付款时看不到码。传好会自动同步到商城。",
                "去上传", true),
        LISTENER_ACCESS(
                "允许读取到账通知（通知使用权）",
                "这是最关键的一项：不允许的话，客人付了钱 APP 也听不到，"
                        + "订单不会自己发货。",
                "去开启", false),
        LISTENER_ON(
                "打开收款监听开关",
                "开关没开，收到到账通知也不会去确认订单。",
                "去打开", false),
        BIND_SITE(
                "绑定你的商城网站",
                "收款码同步到哪个商城、到账确认哪个商城的订单，要选对。",
                "去选择", false),
        SECRET_TESTED(
                "密钥填到商城后台并测试通过",
                "APP 和商城后台要填同一个密钥，商城才认这个到账消息。"
                        + "点「测试回调」显示商城已收到才算通。",
                "测试回调", false),
        WECHAT_NOTICE(
                "微信里打开收款到账通知",
                "微信不发到账通知，APP 就听不到。用微信收款必须开，"
                        + "步骤在下面，点「打开微信」照着开。",
                "打开微信", true),
        ALIPAY_NOTICE(
                "支付宝里打开收款到账通知",
                "支付宝不发到账通知，APP 就听不到。用支付宝收款必须开，"
                        + "步骤在下面，点「打开支付宝」照着开。",
                "打开支付宝", true),
        APP_NOTIFICATION(
                "允许这个 APP 发通知",
                "到账确认了、监听断了，都靠通知告诉你；关掉就收不到。",
                "去设置", false),
        BATTERY(
                "允许后台一直运行（关电池优化）",
                "手机省电把 APP 停掉，网站和收款监听都会停。",
                "去设置", false),
        AUTOSTART(
                "允许自启动和后台弹出",
                "重启手机后 APP 自己起来，网站和收款才不会一直停着。",
                "去设置", false),
        SERVER_RUNNING(
                "网站正在运行",
                "网站没启动，顾客打不开商城，到账消息也没地方确认。",
                "启动网站", false),
        PUBLIC_URL(
                "别人能打开的网址已生成",
                "顾客不在你身边，要靠这个网址进商城下单付款。",
                "去生成", false);

        public final String title;
        public final String why;
        public final String actionLabel;
        /** User may say "我不用这个" (e.g. only takes WeChat). */
        public final boolean skippable;

        Item(String title, String why, String actionLabel,
             boolean skippable) {
            this.title = title;
            this.why = why;
            this.actionLabel = actionLabel;
            this.skippable = skippable;
        }
    }

    public static int itemCount() {
        return Item.values().length;
    }

    private static boolean flag(boolean[] arr, Item item) {
        if (arr == null || item == null) return false;
        int i = item.ordinal();
        return i < arr.length && arr[i];
    }

    /** Done, or explicitly skipped by the user ("我不用这个"). */
    public static boolean isSettled(boolean[] done, boolean[] skipped,
                                    Item item) {
        return flag(done, item)
                || (item != null && item.skippable && flag(skipped, item));
    }

    public static int missingCount(boolean[] done, boolean[] skipped) {
        int n = 0;
        for (Item item : Item.values()) {
            if (!isSettled(done, skipped, item)) n++;
        }
        return n;
    }

    public static int settledCount(boolean[] done, boolean[] skipped) {
        return itemCount() - missingCount(done, skipped);
    }

    public static boolean allDone(boolean[] done, boolean[] skipped) {
        return missingCount(done, skipped) == 0;
    }

    /** First item still missing, or null when all settled. */
    public static Item firstMissing(boolean[] done, boolean[] skipped) {
        for (Item item : Item.values()) {
            if (!isSettled(done, skipped, item)) return item;
        }
        return null;
    }

    /**
     * At least one collection channel must be usable: a QR uploaded
     * (not skipped) AND that app's arrival notice confirmed. Both
     * channels skipped means nobody can pay at all.
     */
    public static boolean anyChannelReady(boolean[] done,
                                          boolean[] skipped) {
        boolean wechat = flag(done, Item.QR_WECHAT)
                && isSettled(done, skipped, Item.WECHAT_NOTICE);
        boolean alipay = flag(done, Item.QR_ALIPAY)
                && isSettled(done, skipped, Item.ALIPAY_NOTICE);
        return wechat || alipay;
    }

    /** Checklist heading inside the payment page. */
    public static String cardTitle(boolean[] done, boolean[] skipped) {
        int missing = missingCount(done, skipped);
        if (missing == 0 && anyChannelReady(done, skipped)) {
            return "收款已开通，可自动确认";
        }
        if (missing == 0) {
            return "还差一步：至少上传一个收款码";
        }
        return "收款开通检查，还差 " + missing + " 项";
    }

    public static String progressText(boolean[] done, boolean[] skipped) {
        return "已完成 " + settledCount(done, skipped)
                + "/" + itemCount() + " 项";
    }

    /**
     * One-line reminder for the workbench / payment card. Empty
     * string is never returned: all-green says so plainly.
     */
    public static String summaryLine(boolean[] done, boolean[] skipped) {
        int missing = missingCount(done, skipped);
        if (missing == 0 && anyChannelReady(done, skipped)) {
            return "收款已开通：顾客扫码付款后自动确认、自动发卡。";
        }
        Item first = firstMissing(done, skipped);
        if (first == null) {
            return "收款还差一步：至少上传微信或支付宝一个收款码，"
                    + "点「收款中心」去传。";
        }
        return "收款还没开通完，还差 " + missing + " 项，先做："
                + first.title + "。点「收款中心」逐项开好。";
    }

    /** Steps inside WeChat. Menu names vary slightly by version. */
    public static final String WECHAT_STEPS =
            "在微信里这样开（菜单名字各版本略有不同，找不到就搜「收款」）：\n"
            + "1. 打开微信，点右下角「我」\n"
            + "2. 点「服务」，再点「收付款」\n"
            + "3. 点「二维码收款」\n"
            + "4. 打开「收款到账语音提醒」，并允许微信发通知\n"
            + "5. 回到手机设置 → 应用 → 微信 → 通知，确认通知是开着的，"
            + "不要设成静默/不显示\n"
            + "开好后回来点「我开好了」。";

    /** Steps inside Alipay. */
    public static final String ALIPAY_STEPS =
            "在支付宝里这样开（菜单名字各版本略有不同，找不到就搜「收款」）：\n"
            + "1. 打开支付宝，点「收钱」\n"
            + "2. 点右上角设置（齿轮）\n"
            + "3. 打开「收款到账通知 / 语音播报」\n"
            + "4. 回到手机设置 → 应用 → 支付宝 → 通知，确认通知是开着的，"
            + "不要设成静默/不显示\n"
            + "开好后回来点「我开好了」。";

    /** "测试一笔" guide: prove the whole chain with real money. */
    public static final String TEST_GUIDE =
            "清单全绿后，自己测一笔才算真的通：\n"
            + "1. 在商城后台上架一个 0.01 元的测试商品（带一张测试卡密）\n"
            + "2. 用另一台手机（或请朋友）打开商城网址，下单选扫码付款\n"
            + "3. 页面会显示带尾数的金额（比如 0.03 元），必须一分不差"
            + "按这个金额付，多一分少一分都认不出来\n"
            + "4. 付完别关页面，等几秒：订单自己变成已完成、卡密自己出来，"
            + "这台手机也会收到「到账自动确认」的通知\n"
            + "5. 成功后再把测试商品下架。";

    /** When the test payment does not auto-confirm. */
    public static final String TROUBLESHOOT =
            "付了没自动确认，按这个顺序查：\n"
            + "1. 金额对不对：必须和页面显示的一分不差，尾数是用来认订单的\n"
            + "2. 这台手机收到微信/支付宝到账通知了吗：没收到就是那两个"
            + "APP 的到账通知没开，或通知被系统静默了\n"
            + "3. 本 APP 的「通知使用权」和「收款监听」开关都开着吗\n"
            + "4. 点「测试回调」：显示密钥不一致就去商城后台改成同一个密钥；"
            + "显示还没开启就去商城后台打开自动确认开关\n"
            + "5. 看下面「最近到账记录」：有记录但没匹配，多半是金额不对"
            + "或订单过期了\n"
            + "6. 网站和别人能打开的网址都正常吗\n"
            + "实在不行订单也不会丢：在商城后台订单里手动点确认，照样发卡。";

    /** Every beginner-facing string here, for the banned-term scan. */
    public static List<String> allCopy() {
        List<String> out = new ArrayList<>();
        for (Item item : Item.values()) {
            out.add(item.title);
            out.add(item.why);
            out.add(item.actionLabel);
        }
        boolean[] none = new boolean[itemCount()];
        boolean[] all = new boolean[itemCount()];
        java.util.Arrays.fill(all, true);
        out.add(cardTitle(none, none));
        out.add(cardTitle(all, none));
        out.add(progressText(none, none));
        out.add(summaryLine(none, none));
        out.add(summaryLine(all, none));
        out.add(WECHAT_STEPS);
        out.add(ALIPAY_STEPS);
        out.add(TEST_GUIDE);
        out.add(TROUBLESHOOT);
        return out;
    }
}
