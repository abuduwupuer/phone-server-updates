package com.phoneserver.app.core;

import java.util.Locale;

/**
 * v5.3.0 收款一体化 (pure logic, desktop-testable).
 *
 * Uploading a collection QR is the only manual step: the app
 * binds the shop site by itself and writes the 易支付 channel
 * rows straight into the site's own database, so the owner
 * never copies API地址/商户ID/商户密钥 into the shop backend.
 * The buyer who taps 充值/付款 lands directly on a page whose
 * whole content is the uploaded QR photo plus the exact amount
 * to pay - no 打开支付宝 / 一键付款 / 快捷支付 buttons, no app
 * jump links. Arrival notification confirms automatically.
 */
public final class PayAutoCore {

    private PayAutoCore() { }

    /** One auto-written payment channel row. */
    public static final class Spec {
        public final String channel;   // wechat / alipay
        public final String name;      // row name in the shop backend
        public final String payType;   // epay type value

        Spec(String channel, String name, String payType) {
            this.channel = channel;
            this.name = name;
            this.payType = payType;
        }
    }

    public static Spec specFor(String channel) {
        if (PayWatchCore.CHANNEL_ALIPAY.equals(channel)) {
            return new Spec(channel, "手机收款-支付宝",
                    EpayCore.TYPE_ALIPAY);
        }
        if (PayWatchCore.CHANNEL_WECHAT.equals(channel)) {
            return new Spec(channel, "手机收款-微信",
                    EpayCore.TYPE_WXPAY);
        }
        return null;
    }

    /** config JSON exactly as the shop's epay driver reads it. */
    public static String configJson(String apiBase, String pid,
            String key, String payType) {
        return "{\"api_url\":\"" + jsonEsc(apiBase)
                + "\",\"pid\":\"" + jsonEsc(pid)
                + "\",\"key\":\"" + jsonEsc(key)
                + "\",\"pay_type\":\"" + jsonEsc(payType) + "\"}";
    }

    static String jsonEsc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    /** Site database files worth probing for a channel table. */
    public static boolean isDbFileName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".sqlite3") || n.endsWith(".sqlite")
                || n.endsWith(".db");
    }

    /** payment_channels table, with any table prefix (shop_...). */
    public static boolean isChannelTable(String table) {
        if (table == null) return false;
        String t = table.toLowerCase(Locale.ROOT);
        return t.equals("payment_channels")
                || t.endsWith("_payment_channels");
    }

    /** system_config table, with any prefix, for qrpay switches. */
    public static boolean isConfigTable(String table) {
        if (table == null) return false;
        String t = table.toLowerCase(Locale.ROOT);
        return t.equals("system_config")
                || t.endsWith("_system_config");
    }

    /**
     * One-line integrated status for the 收款 page. siteName may
     * be "" when no site could be bound yet.
     */
    public static String statusLine(boolean hasQr, boolean bound,
            String siteName, int channelsWritten) {
        if (!hasQr) {
            return "一体化：上传收款码后，APP 自动绑定网站、"
                    + "自动填好支付通道，不用你填任何参数。";
        }
        if (!bound) {
            return "一体化：收款码已上传，还没找到可绑定的网站。"
                    + "先上传网站源码启动一次，APP 会自动绑定。";
        }
        if (channelsWritten > 0) {
            return "一体化已开通：已自动绑定「" + siteName
                    + "」并填好支付通道。顾客点充值/付款，"
                    + "直接出现你的收款码照片，扫码付完自动确认。";
        }
        return "一体化：已绑定「" + siteName
                + "」，支付通道正在自动填写…";
    }
}
