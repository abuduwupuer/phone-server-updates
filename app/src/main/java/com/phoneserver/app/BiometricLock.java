package com.phoneserver.app;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;

import com.phoneserver.app.core.FingerprintCore;

import java.util.concurrent.Executor;

/**
 * v4.2.6 指纹锁 device side. Uses the system BiometricPrompt
 * (API 28+): the fingerprint never leaves the system, this app
 * only hears yes/no. No AndroidX dependency. On older systems or
 * phones without enrolled fingerprint, capability() reports why
 * and the app-lock password remains the only way in.
 */
public final class BiometricLock {

    private BiometricLock() { }

    /** Request code for the pre-API-30 device-credential screen. */
    public static final int REQUEST_DEVICE_CREDENTIAL = 0x5645;
    private static volatile Callback pendingCredentialCallback;
    private static volatile boolean authInProgress;

    /** True while a system auth sheet is up (pause must not relock). */
    public static boolean authInProgress() { return authInProgress; }

    public interface Callback {
        void onSuccess();
        /** errorCode is a BiometricPrompt ERROR_* value. */
        void onError(int errorCode);
        /** One finger read but not recognized; prompt stays up. */
        void onFailed();
    }

    public static int capability(Context ctx) {
        if (Build.VERSION.SDK_INT < 28) {
            return FingerprintCore.CAP_TOO_OLD;
        }
        try {
            BiometricManager bm = ctx.getSystemService(
                    BiometricManager.class);
            if (bm == null) return FingerprintCore.CAP_NO_HARDWARE;
            int r = Build.VERSION.SDK_INT >= 30
                    ? bm.canAuthenticate(
                            BiometricManager.Authenticators
                                    .BIOMETRIC_WEAK)
                    : bm.canAuthenticate();
            switch (r) {
                case BiometricManager.BIOMETRIC_SUCCESS:
                    return FingerprintCore.CAP_OK;
                case BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE:
                    return FingerprintCore.CAP_NO_HARDWARE;
                case BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE:
                    return FingerprintCore.CAP_HW_UNAVAILABLE;
                case BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED:
                    return FingerprintCore.CAP_NONE_ENROLLED;
                default:
                    return FingerprintCore.CAP_HW_UNAVAILABLE;
            }
        } catch (Throwable t) {
            return FingerprintCore.CAP_HW_UNAVAILABLE;
        }
    }

    /**
     * Show the system fingerprint sheet. Negative button is
     * 「用密码」 so the fallback is always one tap away. Returns a
     * signal the caller can cancel when the page goes away, or
     * null when the prompt cannot be shown at all.
     */
    public static CancellationSignal prompt(Activity activity,
                                            String title,
                                            String subtitle,
                                            Callback cb) {
        if (Build.VERSION.SDK_INT < 28) {
            cb.onError(12 /* ERROR_HW_NOT_PRESENT */);
            return null;
        }
        try {
            Executor main = activity.getMainExecutor();
            BiometricPrompt prompt = new BiometricPrompt.Builder(activity)
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setNegativeButton("用密码", main,
                            (dialog, which) -> cb.onError(
                                    13 /* ERROR_NEGATIVE_BUTTON */))
                    .build();
            CancellationSignal signal = new CancellationSignal();
            prompt.authenticate(signal, main,
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(
                                BiometricPrompt.AuthenticationResult r) {
                            cb.onSuccess();
                        }

                        @Override
                        public void onAuthenticationError(int code,
                                                          CharSequence s) {
                            cb.onError(code);
                        }

                        @Override
                        public void onAuthenticationFailed() {
                            cb.onFailed();
                        }
                    });
            return signal;
        } catch (Throwable t) {
            cb.onError(1 /* ERROR_HW_UNAVAILABLE */);
            return null;
        }
    }

    // ---- v6.4.0 安全中心: system biometric + device credential ----

    /** Phone itself has a secure lock screen (PIN/pattern/password). */
    public static boolean isDeviceSecure(Context ctx) {
        try {
            KeyguardManager km = ctx.getSystemService(
                    KeyguardManager.class);
            return km != null && km.isDeviceSecure();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasFingerprintHardware(Context ctx) {
        try {
            return ctx.getPackageManager().hasSystemFeature(
                    PackageManager.FEATURE_FINGERPRINT);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Real face hardware only; never camera-photo comparison. */
    public static boolean hasFaceHardware(Context ctx) {
        try {
            return Build.VERSION.SDK_INT >= 29
                    && ctx.getPackageManager().hasSystemFeature(
                            PackageManager.FEATURE_FACE);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * System authentication sheet. API 30+ uses BiometricPrompt
     * with BIOMETRIC_WEAK and/or DEVICE_CREDENTIAL exactly as the
     * user chose; the system decides fingerprint vs face from
     * what is enrolled. Older systems fall back to the
     * KeyguardManager confirm-credential screen when the device
     * credential is allowed. Cancel/error never unlocks.
     */
    public static CancellationSignal promptSystem(Activity activity,
                                                  String title,
                                                  String subtitle,
                                                  boolean allowBiometric,
                                                  boolean allowDeviceCredential,
                                                  Callback cb) {
        if (!allowBiometric && !allowDeviceCredential) {
            cb.onError(12 /* ERROR_HW_NOT_PRESENT */);
            return null;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                int authenticators = 0;
                if (allowBiometric) {
                    authenticators |= BiometricManager.Authenticators
                            .BIOMETRIC_WEAK;
                }
                if (allowDeviceCredential) {
                    authenticators |= BiometricManager.Authenticators
                            .DEVICE_CREDENTIAL;
                }
                Executor main = activity.getMainExecutor();
                BiometricPrompt.Builder builder =
                        new BiometricPrompt.Builder(activity)
                                .setTitle(title)
                                .setSubtitle(subtitle)
                                .setAllowedAuthenticators(authenticators);
                if (!allowDeviceCredential) {
                    builder.setNegativeButton("取消", main,
                            (dialog, which) -> cb.onError(
                                    13 /* ERROR_NEGATIVE_BUTTON */));
                }
                authInProgress = true;
                CancellationSignal signal = new CancellationSignal();
                builder.build().authenticate(signal, main,
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(
                                    BiometricPrompt.AuthenticationResult r) {
                                authInProgress = false;
                                cb.onSuccess();
                            }
                            @Override
                            public void onAuthenticationError(int code,
                                                              CharSequence s) {
                                authInProgress = false;
                                cb.onError(code);
                            }
                            @Override
                            public void onAuthenticationFailed() {
                                cb.onFailed();
                            }
                        });
                return signal;
            } catch (Throwable t) {
                authInProgress = false;
                cb.onError(1 /* ERROR_HW_UNAVAILABLE */);
                return null;
            }
        }
        // API 26-29: biometric sheet has no device-credential
        // option, so use the keyguard confirm screen when the
        // lock-screen credential is allowed; biometric-only
        // keeps the fingerprint sheet.
        if (allowDeviceCredential) {
            return promptDeviceCredential(activity, title, subtitle, cb);
        }
        return prompt(activity, title, subtitle, cb);
    }

    private static CancellationSignal promptDeviceCredential(
            Activity activity, String title, String subtitle,
            Callback cb) {
        try {
            KeyguardManager km = activity.getSystemService(
                    KeyguardManager.class);
            if (km == null || !km.isDeviceSecure()) {
                cb.onError(14 /* ERROR_NO_DEVICE_CREDENTIAL */);
                return null;
            }
            Intent intent = km.createConfirmDeviceCredentialIntent(
                    title, subtitle);
            if (intent == null) {
                cb.onError(14 /* ERROR_NO_DEVICE_CREDENTIAL */);
                return null;
            }
            pendingCredentialCallback = cb;
            authInProgress = true;
            activity.startActivityForResult(
                    intent, REQUEST_DEVICE_CREDENTIAL);
            return new CancellationSignal();
        } catch (Throwable t) {
            authInProgress = false;
            pendingCredentialCallback = null;
            cb.onError(1 /* ERROR_HW_UNAVAILABLE */);
            return null;
        }
    }

    /** MainActivity forwards onActivityResult here. */
    public static boolean handleActivityResult(int requestCode,
                                               int resultCode) {
        if (requestCode != REQUEST_DEVICE_CREDENTIAL) return false;
        Callback cb = pendingCredentialCallback;
        pendingCredentialCallback = null;
        authInProgress = false;
        if (cb == null) return true;
        if (resultCode == Activity.RESULT_OK) {
            cb.onSuccess();
        } else {
            cb.onError(10 /* ERROR_USER_CANCELED */);
        }
        return true;
    }

    /** Jump to system security settings; false when no screen. */
    public static boolean openSecuritySettings(Activity activity) {
        String[] actions = {
                Settings.ACTION_SECURITY_SETTINGS,
                Settings.ACTION_SETTINGS};
        for (String action : actions) {
            try {
                activity.startActivity(new Intent(action));
                return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /** Jump to system biometric enrollment when available. */
    public static boolean openBiometricEnroll(Activity activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent intent = new Intent(
                        Settings.ACTION_BIOMETRIC_ENROLL);
                intent.putExtra(
                        Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                                | BiometricManager.Authenticators
                                        .DEVICE_CREDENTIAL);
                activity.startActivity(intent);
                return true;
            } catch (Throwable ignored) { }
        }
        return openSecuritySettings(activity);
    }
}
