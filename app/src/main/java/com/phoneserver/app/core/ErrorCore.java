package com.phoneserver.app.core;

import java.util.Locale;

/**
 * v2.10 audit: user-facing errors must be plain Chinese. Raw
 * exception messages ("unexpected end of stream", "Permission
 * denied", SQL English, ...) used to leak into toasts and dialogs
 * all over the app. Callers log the raw exception themselves and
 * show {@link #plain(String, Throwable)} instead.
 */
public final class ErrorCore {

    private ErrorCore() { }

    /**
     * Chinese explanation for common failures, prefixed with what
     * the user was doing. Unknown errors fall back to a generic
     * Chinese line; the English original never reaches the screen.
     */
    public static String plain(String what, Throwable e) {
        String head = (what == null || what.trim().isEmpty())
                ? "没成功" : what.trim();
        String msg = e == null || e.getMessage() == null
                ? "" : e.getMessage();
        String type = e == null ? "" : e.getClass().getSimpleName();
        String hay = (type + " " + msg).toLowerCase(Locale.ROOT);
        String why;
        if (hay.contains("unexpected end of stream")
                || hay.contains("connection reset")
                || hay.contains("broken pipe")
                || hay.contains("eofexception")) {
            why = "网络中途断了，请检查网络后重试";
        } else if (hay.contains("timed out") || hay.contains("timeout")
                || hay.contains("sockettimeout")) {
            why = "等太久没回应，网络太慢或对方没开机，请稍后重试";
        } else if (hay.contains("unable to resolve host")
                || hay.contains("unknownhost")
                || hay.contains("no address associated")) {
            why = "连不上网，请检查 Wi-Fi / 流量和 VPN 后重试";
        } else if (hay.contains("connection refused")
                || hay.contains("connectexception")) {
            why = "对方没在运行或地址不对，先确认网站已启动";
        } else if (hay.contains("permission denied")
                || hay.contains("eacces")
                || hay.contains("securityexception")) {
            why = "没有权限，请到手机设置里允许这个 APP 后重试";
        } else if (hay.contains("no space")
                || hay.contains("enospc")) {
            why = "手机存储空间不够了，清出一些空间再重试";
        } else if (hay.contains("no such file")
                || hay.contains("filenotfound")) {
            why = "文件找不到了，可能已被移动或删除，请重新选择";
        } else if (hay.contains("ssl") || hay.contains("certificate")
                || hay.contains("handshake")) {
            why = "安全连接没建立起来，请检查手机时间和网络后重试";
        } else if (containsChinese(msg)) {
            // Already a human Chinese message from our own code.
            return head + "：" + msg;
        } else {
            why = "出了点问题，请重试；还不行就截图发我，"
                    + "详细原因已记在「工具 → 记录」里";
        }
        return head + "：" + why + "。";
    }

    static boolean containsChinese(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    /** True when a string still looks like a raw English error. */
    public static boolean looksLikeRawEnglishError(String s) {
        if (s == null || s.trim().isEmpty()) return false;
        if (containsChinese(s)) return false;
        String low = s.toLowerCase(Locale.ROOT);
        return low.contains("exception") || low.contains("error")
                || low.contains("failed") || low.contains("denied")
                || low.contains("stream") || low.contains("timeout")
                || low.contains("null");
    }
}
