package com.phoneserver.app.core;

import java.net.IDN;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure-Java domain validation / token hygiene helpers (desktop-testable). */
public final class DomainCore {

    private static final Pattern LABEL =
            Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$");
    private static final Pattern IPV4 =
            Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    private DomainCore() { }

    /** Strip scheme/path/port the user may paste; return bare hostname. */
    public static String normalizeDomain(String input) {
        if (input == null) return "";
        String s = input.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("https://")) s = s.substring(8);
        else if (s.startsWith("http://")) s = s.substring(7);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int colon = s.indexOf(':');
        if (colon >= 0) s = s.substring(0, colon);
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        try {
            s = IDN.toASCII(s);
        } catch (Exception ignored) { }
        return s;
    }

    /** Returns a plain-Chinese error, or null when the domain looks valid. */
    public static String validateDomain(String input) {
        String d = normalizeDomain(input);
        if (d.isEmpty()) return "域名不能为空。填你自己的域名，比如 www.example.com。";
        if (d.length() > 253) return "域名太长了，检查一下是不是填错了。";
        if (IPV4.matcher(d).matches()) {
            return "这里要填域名，不能填 IP 地址。没有域名的话，用「无域名模式」自动生成网址。";
        }
        if (!d.contains(".")) {
            return "域名格式不对，要带后缀，比如 www.example.com 或 example.com。";
        }
        String[] labels = d.split("\\.");
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63 || !LABEL.matcher(label).matches()) {
                return "域名里有不合法的部分：「" + label + "」。域名只能用字母、数字和短横线。";
            }
        }
        String tld = labels[labels.length - 1];
        if (tld.length() < 2 || tld.matches("\\d+")) {
            return "域名后缀看起来不对，比如 .com、.cn、.net 这样的才行。";
        }
        if (d.endsWith(".trycloudflare.com")) {
            return "这是免费临时网址，不用填在这里。想用它就选「无域名模式」自动生成。";
        }
        return null;
    }

    public static boolean isValidDomain(String input) {
        return validateDomain(input) == null;
    }

    public static String httpsUrl(String domain) {
        return "https://" + normalizeDomain(domain);
    }

    /** True only when custom mode is selected AND a valid domain is saved.
        v1.3 checked the mode alone and announced
        "已配置固定域名：，开启后网址固定不变" with an empty domain. */
    public static boolean isCustomConfigured(String mode, String domain) {
        return "custom".equals(mode) && isValidDomain(domain);
    }

    /** Honest one-line status for the public-access card while off. */
    public static String publicOffHint(String mode, String domain) {
        if (isCustomConfigured(mode, domain)) {
            return "已配置固定域名：" + normalizeDomain(domain)
                    + "，开启后网址固定不变。";
        }
        if ("custom".equals(mode)) {
            return "还没配置好固定域名。开启后先自动生成 https 临时网址；"
                    + "想固定网址，去「域名」页填域名和 Token。";
        }
        return "开启后自动生成 https 临时网址；"
                + "想固定网址去「域名」页配自己的域名。";
    }


    /** v6.6.2 audit fix #8: fixed domain is only usable when the
     *  last sync succeeded AND it synced the current tunnel origin.
     *  Configured-but-failed / stale-origin must not show green. */
    public static boolean fixedDomainUsable(boolean syncOk,
            String syncOrigin, String currentTunnelUrl) {
        if (!syncOk || syncOrigin == null || currentTunnelUrl == null)
            return false;
        String cur = currentTunnelUrl.trim().toLowerCase(Locale.ROOT);
        int slash = cur.indexOf('/', cur.indexOf("://") + 3);
        if (slash >= 0) cur = cur.substring(0, slash);
        return syncOrigin.trim().equalsIgnoreCase(cur);
    }

    /** Mask a tunnel token for display: keep only first/last 4 chars. */
    public static String maskToken(String token) {
        if (token == null || token.isEmpty()) return "（未填写）";
        String t = token.trim();
        if (t.length() <= 8) return "••••••••";
        return t.substring(0, 4) + "••••••••" + t.substring(t.length() - 4)
                + "（共 " + t.length() + " 个字符，已加密保存）";
    }

    /** Remove any occurrence of the token from a log line before storing it. */
    public static String redact(String text, String token) {
        if (text == null) return "";
        if (token == null || token.trim().isEmpty()) return text;
        return text.replace(token.trim(), "[已隐藏的Token]");
    }

    /** Basic sanity check for a Cloudflare Tunnel token (long base64-ish). */
    public static String validateToken(String token) {
        if (token == null || token.trim().isEmpty()) {
            return "Token 不能为空。在 Cloudflare Zero Trust 里创建隧道后，把那串长长的 Token 复制粘贴进来。";
        }
        String t = token.trim();
        if (t.length() < 50) {
            return "这个 Token 太短了，不像 Cloudflare 隧道 Token（通常有一百多个字符）。确认复制完整了。";
        }
        if (t.contains(" ") || t.contains("\n")) {
            return "Token 里有空格或换行，复制时可能带进了多余内容，请重新复制。";
        }
        return null;
    }
}
