import com.phoneserver.app.core.FingerprintCore;
import com.phoneserver.app.core.SecurityCore;

import java.nio.file.Files;
import java.nio.file.Paths;

/** v6.4.0 安全中心 native biometric + device credential tests. */
public class TestV640 {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), "UTF-8");
    }

    public static void main(String[] args) throws Exception {
        // Enable rules: no secure lock screen = cannot enable.
        check("no device credential cannot enable",
                !SecurityCore.canEnableSystemLock(false, true,
                        FingerprintCore.CAP_OK, true));
        check("device credential alone can enable",
                SecurityCore.canEnableSystemLock(true, false,
                        FingerprintCore.CAP_NONE_ENROLLED, true));
        check("biometric alone needs enrollment",
                !SecurityCore.canEnableSystemLock(true, true,
                        FingerprintCore.CAP_NONE_ENROLLED, false)
                        && SecurityCore.canEnableSystemLock(true, true,
                                FingerprintCore.CAP_OK, false));
        check("at least one method stays on",
                !SecurityCore.methodChangeAllowed(true, false, false)
                && SecurityCore.methodChangeAllowed(true, true, false)
                && SecurityCore.methodChangeAllowed(false, false, false));

        // Auto-lock timing.
        long t0 = 1_000_000L;
        check("immediate relock on background return",
                SecurityCore.shouldRelock(true, true, t0, t0 + 1, 0));
        check("1 minute not yet due",
                !SecurityCore.shouldRelock(true, true, t0,
                        t0 + 59_000L, 1));
        check("1 minute due",
                SecurityCore.shouldRelock(true, true, t0,
                        t0 + 60_000L, 1));
        check("background switch off never relocks",
                !SecurityCore.shouldRelock(true, false, t0,
                        t0 + 3_600_000L, 0));
        check("lock off never relocks",
                !SecurityCore.shouldRelock(false, true, t0,
                        t0 + 3_600_000L, 0));
        check("auto lock cycle",
                SecurityCore.nextAutoLockMinutes(0) == 1
                && SecurityCore.nextAutoLockMinutes(30) == 0
                && SecurityCore.autoLockLabel(0).equals("立即"));

        // Gate rules.
        check("every open gates fresh process",
                SecurityCore.needsGate(true, false, true, false));
        check("every open off + no relock due = no gate",
                !SecurityCore.needsGate(true, false, false, false));
        check("relock due gates even if every-open off",
                SecurityCore.needsGate(true, false, false, true));
        check("unlocked never gates",
                !SecurityCore.needsGate(true, true, true, true));

        // Capability lines are honest per hardware.
        check("no fingerprint hardware line",
                SecurityCore.fingerprintLine(false, true,
                        FingerprintCore.CAP_NO_HARDWARE)
                        .contains("没有指纹硬件"));
        check("face unsupported line, no fake face",
                SecurityCore.faceLine(false, true,
                        FingerprintCore.CAP_NO_HARDWARE)
                        .contains("不支持"));
        check("both hardware aggregate does not fake both enrolled",
                SecurityCore.faceLine(true, true,
                        FingerprintCore.CAP_OK)
                        .contains("不单独告知")
                && SecurityCore.fingerprintLine(true, true,
                        FingerprintCore.CAP_OK)
                        .contains("不单独告知"));
        check("no lock screen line guides setup",
                SecurityCore.deviceCredentialLine(false)
                        .contains("还没设置"));
        check("cancel stays locked wording",
                SecurityCore.systemErrorText(10).contains("保持锁定"));
        check("no device credential error guides setup",
                SecurityCore.systemErrorText(14).contains("锁屏密码"));

        String manifest = read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130 package unchanged",
                manifest.contains("versionName=\"6.6.7\"")
                && manifest.contains("versionCode=\"135\"")
                && manifest.contains("package=\"com.phoneserver.app\""));
        check("biometric permission + optional face/fingerprint",
                manifest.contains("USE_BIOMETRIC")
                && manifest.contains("android.hardware.fingerprint")
                && manifest.contains("android.hardware.biometrics.face"));

        String bio = read("app/src/main/java/com/phoneserver/app/"
                + "BiometricLock.java");
        check("system prompt uses allowed authenticators",
                bio.contains("setAllowedAuthenticators")
                && bio.contains("BIOMETRIC_WEAK")
                && bio.contains("DEVICE_CREDENTIAL"));
        check("keyguard fallback + device secure check",
                bio.contains("createConfirmDeviceCredentialIntent")
                && bio.contains("isDeviceSecure")
                && bio.contains("FEATURE_FACE"));
        check("no camera face comparison",
                !bio.contains("android.hardware.camera"));

        String mgr = read("app/src/main/java/com/phoneserver/app/"
                + "AccountManager.java");
        check("system lock settings + relock state in memory",
                mgr.contains("system_lock_enabled")
                && mgr.contains("security_auto_lock_minutes")
                && mgr.contains("checkRelock")
                && mgr.contains("markBackgrounded"));

        String main = read("app/src/main/java/com/phoneserver/app/"
                + "MainActivity.java");
        check("security center settings present",
                main.contains("安全中心")
                && main.contains("启用应用锁")
                && main.contains("指纹/人脸")
                && main.contains("锁屏密码")
                && main.contains("每次打开验证")
                && main.contains("后台返回验证")
                && main.contains("自动锁定"));
        check("background relock + deep link gate wired",
                main.contains("AccountManager.checkRelock(this)")
                && main.contains("AccountManager.markBackgrounded(this)")
                && main.contains("deep links never bypass"));
        check("no new VEYR password setup in settings",
                !main.contains("showSetupLockDialog"));

        String ui = read("app/src/main/java/com/phoneserver/app/"
                + "AccountUi.java");
        check("unlock page system verification",
                ui.contains("renderSystemLogin")
                && ui.contains("promptSystem")
                && ui.contains("取消验证会保持锁定"));

        System.out.println("TestV640: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
