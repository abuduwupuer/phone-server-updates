import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** v6.6.8 audit fix #12: MPay wanted state was written by
 *  start/stop but never read, so a restart silently left MPay
 *  stopped. Now app open and service start restore MPay only
 *  when the user left it on; a stopped MPay stays stopped. */
public class TestV666 {
    static int passed, failed;
    static void check(String n, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL: " + n); }
    }
    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(new File(p).toPath()),
                StandardCharsets.UTF_8);
    }
    public static void main(String[] a) throws Exception {
        String manifest = read("app/src/main/AndroidManifest.xml");
        check("version 6.6.8/135",
                manifest.contains("versionName=\"6.8.3\"")
                && manifest.contains("versionCode=\"146\""));

        String runner = read("app/src/main/java/com/phoneserver/"
                + "app/CapabilityRunner.java");
        check("wanted state is read",
                runner.contains("public static boolean mpayWanted")
                && runner.contains("PREF_MPAY_WANTED, false"));
        check("restore only when wanted and not running",
                runner.contains("restoreMpayIfWanted")
                && runner.contains("if (!mpayWanted(ctx) "
                        + "|| mpayRunning(ctx)) return null;"));
        check("restore reuses startMpay",
                runner.contains("String result = startMpay(ctx);"));
        check("deleted site clears wanted",
                runner.contains("findMpaySite(ctx) == null")
                && runner.contains(".putBoolean(PREF_MPAY_WANTED, "
                        + "false).apply();"));
        check("restore is single-flight",
                runner.contains("MPAY_RESTORING.compareAndSet"));
        check("stop still clears wanted",
                runner.contains("stopMpay")
                && runner.indexOf("PREF_MPAY_WANTED, false")
                        > runner.indexOf("stopMpay"));

        String main = read("app/src/main/java/com/phoneserver/"
                + "app/MainActivity.java");
        check("app open restores off main thread",
                main.contains("mpay-restore")
                && main.contains(
                        "CapabilityRunner.restoreMpayIfWanted(this)"));

        String svc = read("app/src/main/java/com/phoneserver/"
                + "app/ServerService.java");
        check("service start restores wanted MPay",
                svc.contains(
                        "CapabilityRunner.restoreMpayIfWanted(this);"));

        System.out.println("TestV666: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
