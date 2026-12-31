package com.phoneserver.app.core;

/**
 * v4.2.6 指纹锁 pure logic (desktop-testable). Fingerprint is an
 * optional shortcut for the existing app lock: default off, only
 * usable when the app lock itself is on, and the app-lock password
 * always stays as the fallback. Nothing here touches Android APIs;
 * BiometricLock maps device state into these plain values.
 */
public final class FingerprintCore {

    private FingerprintCore() { }

    // Device capability, mirrored from BiometricManager results.
    public static final int CAP_OK = 0;
    public static final int CAP_NO_HARDWARE = 1;
    public static final int CAP_HW_UNAVAILABLE = 2;
    public static final int CAP_NONE_ENROLLED = 3;
    public static final int CAP_TOO_OLD = 4;

    /** Auto-prompt on the unlock page only when every gate is on. */
    public static boolean shouldPrompt(boolean appLockOn,
                                       boolean fingerprintOn,
                                       int capability) {
        return appLockOn && fingerprintOn && capability == CAP_OK;
    }

    /** Turning fingerprint on needs app lock + enrolled biometric. */
    public static boolean canEnable(boolean appLockOn, int capability) {
        return appLockOn && capability == CAP_OK;
    }

    /** One-sentence status for the 我的 app-lock card. */
    public static String statusText(boolean appLockOn,
                                    boolean fingerprintOn,
                                    int capability) {
        if (!appLockOn) return "指纹解锁：先开启应用锁才能用";
        if (fingerprintOn && capability == CAP_OK) {
            return "生物识别解锁：已开启，打开 APP 由系统选择"
                    + "指纹或人脸，不行还能输密码";
        }
        if (fingerprintOn) {
            return "指纹解锁：已开启，但现在用不了（"
                    + capabilityText(capability) + "），先输密码";
        }
        if (capability == CAP_OK) return "指纹解锁：已关闭";
        return "指纹解锁：这台手机现在用不了（"
                + capabilityText(capability) + "）";
    }

    public static String capabilityText(int capability) {
        switch (capability) {
            case CAP_OK: return "系统生物识别可用（不单独区分指纹/人脸）";
            case CAP_NO_HARDWARE: return "手机没有生物识别硬件";
            case CAP_HW_UNAVAILABLE: return "系统生物识别暂时不可用";
            case CAP_NONE_ENROLLED:
                return "还没在手机设置里录入指纹或人脸";
            case CAP_TOO_OLD: return "系统版本太旧，不支持生物识别解锁";
            default: return "生物识别状态未知";
        }
    }

    /**
     * Plain words for a BiometricPrompt error code. The password
     * field is always the way out, so every message says so except
     * a plain user cancel (they chose password themselves).
     */
    public static String errorText(int errorCode) {
        switch (errorCode) {
            case 10: // ERROR_USER_CANCELED
            case 13: // ERROR_NEGATIVE_BUTTON
                return "";
            case 7: // ERROR_LOCKOUT
                return "指纹试太多次被暂停了，先输应用锁密码解锁。";
            case 9: // ERROR_LOCKOUT_PERMANENT
                return "指纹被系统锁定了，先输应用锁密码解锁，"
                        + "之后去手机设置里重新录入指纹。";
            case 11: // ERROR_NO_BIOMETRICS
                return "手机里还没录入指纹，先输应用锁密码，"
                        + "去手机设置录入后再开指纹解锁。";
            case 12: // ERROR_HW_NOT_PRESENT
                return "这台手机没有指纹识别，请输应用锁密码。";
            case 1: // ERROR_HW_UNAVAILABLE
                return "指纹识别暂时不可用，请输应用锁密码。";
            case 5: // ERROR_CANCELED
                return "指纹验证被取消，请输应用锁密码，"
                        + "或点「指纹解锁」再试。";
            case 3: // ERROR_TIMEOUT
                return "指纹验证超时，请输应用锁密码，"
                        + "或点「指纹解锁」再试。";
            default:
                return "指纹验证没成功，请输应用锁密码，"
                        + "或点「指纹解锁」再试。";
        }
    }
}
