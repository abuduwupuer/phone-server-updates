package com.phoneserver.app;

import android.app.Activity;
import android.content.Context;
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
}
