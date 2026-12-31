package com.phoneserver.app.core;

/**
 * v6.4.0 安全中心 pure logic (desktop-testable). The app lock now
 * uses the phone's own system authentication: BiometricPrompt
 * (fingerprint / face, whichever the system enrolled) and the
 * device credential (PIN / pattern / password). VEYR never sees,
 * collects or stores any biometric template or lock-screen
 * secret; it only hears yes/no from Android.
 */
public final class SecurityCore {

    private SecurityCore() { }

    /** Auto-lock choices in minutes; 0 = lock immediately. */
    public static final int[] AUTO_LOCK_MINUTES = {0, 1, 5, 15, 30};

    public static String autoLockLabel(int minutes) {
        if (minutes <= 0) return "立即";
        return minutes + " 分钟";
    }

    public static int nextAutoLockMinutes(int current) {
        for (int i = 0; i < AUTO_LOCK_MINUTES.length; i++) {
            if (AUTO_LOCK_MINUTES[i] == current) {
                return AUTO_LOCK_MINUTES[
                        (i + 1) % AUTO_LOCK_MINUTES.length];
            }
        }
        return AUTO_LOCK_MINUTES[1];
    }

    public static boolean validAutoLockMinutes(int minutes) {
        for (int m : AUTO_LOCK_MINUTES) if (m == minutes) return true;
        return false;
    }

    /**
     * System lock can only turn on when the phone itself has a
     * secure lock screen and at least one usable method is chosen.
     * No secure lock screen = nothing real to verify against, so
     * enabling is refused instead of faking a lock.
     */
    public static boolean canEnableSystemLock(boolean deviceSecure,
                                              boolean useBiometric,
                                              int biometricCapability,
                                              boolean useDeviceCredential) {
        if (!deviceSecure) return false;
        if (useDeviceCredential) return true;
        return useBiometric
                && biometricCapability == FingerprintCore.CAP_OK;
    }

    /** At least one method must stay on while the lock is enabled. */
    public static boolean methodChangeAllowed(boolean lockEnabled,
                                              boolean biometricAfter,
                                              boolean deviceCredAfter) {
        if (!lockEnabled) return true;
        return biometricAfter || deviceCredAfter;
    }

    /**
     * Background-return relock decision. backgroundedAt is when
     * the app last went to background (0 = never / already
     * handled). Immediate (0 minutes) relocks on any return when
     * the background-return switch is on.
     */
    public static boolean shouldRelock(boolean lockEnabled,
                                       boolean lockOnBackground,
                                       long backgroundedAt,
                                       long now,
                                       int autoLockMinutes) {
        if (!lockEnabled || !lockOnBackground) return false;
        if (backgroundedAt <= 0 || now < backgroundedAt) return false;
        if (autoLockMinutes <= 0) return true;
        return now - backgroundedAt >= autoLockMinutes * 60_000L;
    }

    /**
     * Fresh-process gate: lock on every open only when the user
     * chose it; a due background relock always gates.
     */
    public static boolean needsGate(boolean lockEnabled,
                                    boolean unlockedThisProcess,
                                    boolean lockEveryOpen,
                                    boolean relockDue) {
        if (!lockEnabled || unlockedThisProcess) return false;
        return lockEveryOpen || relockDue;
    }

    /**
     * One short capability line per method. Android only reports
     * aggregate BIOMETRIC_WEAK state, never which modality is
     * enrolled. When both fingerprint and face hardware exist, an
     * aggregate OK therefore must not be shown as both enrolled:
     * say the hardware exists and let the system choose. Only a
     * single-modality phone can attribute the aggregate result.
     */
    public static String fingerprintLine(boolean hasHardware,
                                         boolean hasOtherHardware,
                                         int capability) {
        return biometricLine("指纹识别", hasHardware,
                hasOtherHardware, capability,
                "这台手机没有指纹硬件");
    }

    public static String faceLine(boolean hasHardware,
                                  boolean hasOtherHardware,
                                  int capability) {
        return biometricLine("人脸识别", hasHardware,
                hasOtherHardware, capability,
                "这台手机不支持");
    }

    private static String biometricLine(String name,
                                        boolean hasHardware,
                                        boolean hasOtherHardware,
                                        int capability,
                                        String noHardware) {
        if (!hasHardware) return name + "：" + noHardware;
        switch (capability) {
            case FingerprintCore.CAP_OK:
                return hasOtherHardware
                        ? name + "：有硬件；系统已录入生物识别，"
                                + "但不单独告知是哪一种，"
                                + "验证时由系统选择"
                        : name + "：可用（已录入）";
            case FingerprintCore.CAP_NONE_ENROLLED:
                return hasOtherHardware
                        ? name + "：有硬件；系统生物识别未录入，"
                                + "去手机设置录入指纹或人脸"
                        : name + "：还没录入，去手机设置录入";
            case FingerprintCore.CAP_HW_UNAVAILABLE:
                return hasOtherHardware
                        ? name + "：有硬件；系统生物识别暂时不可用，"
                                + "不能单独判断这一项"
                        : name + "：暂时不可用";
            case FingerprintCore.CAP_NO_HARDWARE:
                return name + "：有硬件声明，但系统生物识别不可用，"
                        + "不能单独判断这一项";
            case FingerprintCore.CAP_TOO_OLD:
                return name + "：系统版本太旧";
            default:
                return name + "：状态未知";
        }
    }

    public static String deviceCredentialLine(boolean deviceSecure) {
        return deviceSecure
                ? "手机锁屏密码：已设置（PIN / 图案 / 密码）"
                : "手机锁屏密码：还没设置，先去手机设置里设置";
    }

    /** Plain words for a system-auth error; cancel stays locked. */
    public static String systemErrorText(int errorCode) {
        switch (errorCode) {
            case 10: // ERROR_USER_CANCELED
            case 13: // ERROR_NEGATIVE_BUTTON
                return "已取消验证，应用保持锁定。";
            case 7: // ERROR_LOCKOUT
                return "试太多次被系统暂停了，等一会儿，"
                        + "或用手机锁屏密码验证。";
            case 9: // ERROR_LOCKOUT_PERMANENT
                return "生物识别被系统锁定了，"
                        + "请用手机锁屏密码验证。";
            case 11: // ERROR_NO_BIOMETRICS
                return "手机里还没录入指纹或人脸，"
                        + "请用手机锁屏密码，或去手机设置录入。";
            case 12: // ERROR_HW_NOT_PRESENT
                return "这台手机没有生物识别硬件，"
                        + "请用手机锁屏密码验证。";
            case 14: // ERROR_NO_DEVICE_CREDENTIAL
                return "手机还没设置锁屏密码，"
                        + "先去手机设置里设置 PIN、图案或密码。";
            case 3: // ERROR_TIMEOUT
                return "验证超时，再点一次验证。";
            case 5: // ERROR_CANCELED
                return "验证被取消，应用保持锁定。";
            default:
                return "验证没成功，再点一次验证。";
        }
    }
}
