package com.phoneserver.app.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v5.4.0: 网站支付接入资料 (pure Java, testable).
 *
 * Uploading WeChat/Alipay collection QRs is enough: the app
 * generates two independent 易支付（彩虹）channel configs the
 * owner copies into the shop backend's 添加支付通道 page.
 * The API base must be a real public address (fixed domain
 * first, then the live tunnel); localhost / LAN addresses are
 * never handed out as external access material, and when no
 * public address exists we say so instead of inventing one.
 */
public final class EpayAccessCore {

    public static final String NO_PUBLIC =
            "尚未配置公网访问，暂时无法生成可用的外部接入地址。"
            + "先在工作台启动服务器并打开外网，或配置固定域名，"
            + "再回来生成接入资料。";
    public static final String DRIVER = "易支付(彩虹)";

    private EpayAccessCore() { }

    public static String channelName(String type) {
        return EpayCore.TYPE_WXPAY.equals(type)
                ? "Phone Server 微信支付" : "Phone Server 支付宝支付";
    }

    public static String channelTitle(String type) {
        return EpayCore.TYPE_WXPAY.equals(type)
                ? "【微信支付接入资料】" : "【支付宝支付接入资料】";
    }

    /**
     * Public API base: fixed domain wins, then the live tunnel.
     * Returns "" when neither is a usable public address.
     */
    public static String publicApiBase(String domain, String tunnel) {
        if (domain != null && !domain.trim().isEmpty()) {
            String d = domain.trim();
            if (d.startsWith("http://") || d.startsWith("https://")) {
                d = d.replaceFirst("^https?://", "");
            }
            int slash = d.indexOf('/');
            if (slash >= 0) d = d.substring(0, slash);
            String base = "https://" + d + EpayCore.PATH_PREFIX;
            if (isPublicApiBase(base)) return base;
        }
        if (tunnel != null && tunnel.trim().startsWith("http")) {
            String t = tunnel.trim();
            while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
            if (!t.endsWith(EpayCore.PATH_PREFIX)) {
                t = t + EpayCore.PATH_PREFIX;
            }
            if (isPublicApiBase(t)) return t;
        }
        return "";
    }

    /** True only for a public http(s) .../__epay address. */
    public static boolean isPublicApiBase(String base) {
        if (base == null) return false;
        String b = base.trim();
        if (!b.endsWith(EpayCore.PATH_PREFIX)) return false;
        String rest;
        if (b.startsWith("https://")) rest = b.substring(8);
        else if (b.startsWith("http://")) rest = b.substring(7);
        else return false;
        int slash = rest.indexOf('/');
        String hostPort = slash >= 0 ? rest.substring(0, slash) : rest;
        String host = hostPort;
        int colon = hostPort.lastIndexOf(':');
        if (colon > 0) host = hostPort.substring(0, colon);
        host = host.toLowerCase();
        if (host.isEmpty() || host.equals("localhost")
                || host.endsWith(".local") || host.equals("::1")
                || host.startsWith("127.") || host.startsWith("10.")
                || host.startsWith("192.168.")
                || host.startsWith("169.254.")) return false;
        if (host.startsWith("172.")) {
            String[] parts = host.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) return false;
                } catch (NumberFormatException ignored) { }
            }
        }
        return host.contains(".");
    }

    public static String maskKey(String key) {
        if (key == null || key.length() <= 4) return "••••";
        return key.substring(0, 2) + "••••••••"
                + key.substring(key.length() - 2);
    }

    /** One field value by key, for single-item copy buttons. */
    public static String fieldValue(String field, String type,
            String apiBase, String pid, String key) {
        switch (field == null ? "" : field) {
            case "name": return channelName(type);
            case "driver": return DRIVER;
            case "api": return apiBase == null ? "" : apiBase;
            case "pid": return pid == null ? "" : pid;
            case "key": return key == null ? "" : key;
            case "type": return type;
            case "sort": return "0";
            case "status": return "启用";
            case "whitelist": return "";
            default: return "";
        }
    }

    /**
     * Full copyable material for one channel. With no public
     * API base this returns the honest NO_PUBLIC message, never
     * a localhost address dressed up as external material.
     */
    public static String materialsText(String type, String apiBase,
            String pid, String key, boolean includeKey) {
        if (!isPublicApiBase(apiBase)) return NO_PUBLIC;
        return channelTitle(type) + "\n\n"
                + "名称：" + channelName(type) + "\n\n"
                + "驱动：" + DRIVER + "\n\n"
                + "API地址：" + apiBase + "\n\n"
                + "商户ID：" + pid + "\n\n"
                + "商户密钥：" + (includeKey ? key : maskKey(key))
                + "\n\n"
                + "支付类型：" + type + "\n\n"
                + "排序：0\n\n"
                + "状态：启用\n\n"
                + "回调IP白名单：留空";
    }

    /** Signed test-order params exactly as a shop driver sends. */
    public static Map<String, String> testOrderParams(String type,
            String pid, String key, String outTradeNo,
            String notifyUrl, String returnUrl) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("pid", pid);
        p.put("type", type);
        p.put("out_trade_no", outTradeNo);
        p.put("notify_url", notifyUrl);
        p.put("return_url", returnUrl);
        p.put("name", "Phone Server 接入测试");
        p.put("money", "0.01");
        p.put("sign", EpayCore.sign(p, key));
        p.put("sign_type", "MD5");
        return p;
    }

    public static String resultLine(String name, boolean ok,
            String detail) {
        return (ok ? "✓ " : "✗ ") + name
                + (detail == null || detail.isEmpty()
                        ? "" : "：" + detail);
    }

    public static String tutorialText() {
        return "第一步：在 Phone Server 上传微信收款码和支付宝收款码。\n"
                + "第二步：配置公网域名或隧道（启动服务器、打开外网）。\n"
                + "第三步：点「生成网站支付接入资料」。\n"
                + "第四步：进入自己的网站后台。\n"
                + "第五步：进入支付通道管理。\n"
                + "第六步：点击添加通道。\n"
                + "第七步：驱动选择「易支付（彩虹）」。\n"
                + "第八步：把 Phone Server 生成的资料分别复制到对应输入框。\n"
                + "第九步：微信通道填写 wxpay，支付宝通道填写 alipay"
                + "（两个通道分别添加）。\n"
                + "第十步：保存并启用，排序填 0，回调IP白名单留空。\n"
                + "第十一步：返回 Phone Server 点接入测试，"
                + "再下一笔小额真实订单确认付款和自动确认。";
    }
}
