import com.phoneserver.app.core.FingerprintCore;

import java.nio.file.Files;
import java.nio.file.Paths;

/** v4.2.6 指纹锁 tests. */
public class TestFingerprint {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    public static void main(String[] args) throws Exception {
        check("prompt only when all gates on",
                FingerprintCore.shouldPrompt(true, true,
                        FingerprintCore.CAP_OK));
        check("no prompt when fingerprint off (default)",
                !FingerprintCore.shouldPrompt(true, false,
                        FingerprintCore.CAP_OK));
        check("no prompt when app lock off",
                !FingerprintCore.shouldPrompt(false, true,
                        FingerprintCore.CAP_OK));
        check("no prompt when none enrolled",
                !FingerprintCore.shouldPrompt(true, true,
                        FingerprintCore.CAP_NONE_ENROLLED));
        check("can enable with lock + enrolled",
                FingerprintCore.canEnable(true,
                        FingerprintCore.CAP_OK));
        check("cannot enable without app lock",
                !FingerprintCore.canEnable(false,
                        FingerprintCore.CAP_OK));
        check("status off",
                FingerprintCore.statusText(true, false,
                        FingerprintCore.CAP_OK).contains("已关闭"));
        check("status on mentions password fallback",
                FingerprintCore.statusText(true, true,
                        FingerprintCore.CAP_OK).contains("输密码"));
        check("status none enrolled plain words",
                FingerprintCore.statusText(true, false,
                        FingerprintCore.CAP_NONE_ENROLLED)
                        .contains("录入指纹"));
        check("cancel is silent",
                FingerprintCore.errorText(10).isEmpty()
                        && FingerprintCore.errorText(13).isEmpty());
        check("lockout points to password",
                FingerprintCore.errorText(7).contains("密码"));
        check("no biometrics points to password",
                FingerprintCore.errorText(11).contains("密码"));

        String manifest = new String(Files.readAllBytes(Paths.get(
                "app/src/main/AndroidManifest.xml")), "UTF-8");
        check("version 4.2.6/95",
                manifest.contains("android:versionName=\"4.2.6\"")
                        && manifest.contains(
                                "android:versionCode=\"95\""));
        check("USE_BIOMETRIC permission",
                manifest.contains("android.permission.USE_BIOMETRIC"));
        check("fingerprint feature not required",
                manifest.contains("android.hardware.fingerprint")
                        && manifest.contains("android:required=\"false\""));
        String ui = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app/AccountUi.java")),
                "UTF-8");
        check("unlock page fingerprint button + password fallback",
                ui.contains("指纹解锁") && ui.contains("应用锁密码")
                        && ui.contains("promptFingerprint"));
        String mgr = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app/AccountManager.java")),
                "UTF-8");
        check("fingerprint default off + biometric unlock",
                mgr.contains("fingerprint_enabled")
                        && mgr.contains("unlockWithBiometric"));
        String main = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app/MainActivity.java")),
                "UTF-8");
        check("settings toggle present",
                main.contains("开启指纹解锁")
                        && main.contains("toggleFingerprint"));

        System.out.println("TestFingerprint: " + passed
                + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
