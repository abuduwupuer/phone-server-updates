import com.phoneserver.app.core.MpayCore;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** v6.6.8 audit fix #11: a corrupt kept listener APK trapped
 *  the one-tap entry -- existence alone was shown as
 *  "已下载校验存好" without verification, install always
 *  failed verification, and no re-download entry appeared.
 *  Now the local copy is re-verified for the status line,
 *  a corrupt copy is cleared, and the entry falls back to
 *  one-tap download. */
public class TestV665 {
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
                manifest.contains("versionName=\"6.8.2\"")
                && manifest.contains("versionCode=\"145\""));

        String ready = MpayCore.listenerLocalStatusText(
                MpayCore.LISTENER_LOCAL_READY);
        check("ready says verified", ready.contains("校验通过"));
        String corrupt = MpayCore.listenerLocalStatusText(
                MpayCore.LISTENER_LOCAL_CORRUPT);
        check("corrupt says cleared and re-download",
                corrupt.contains("已损坏")
                && corrupt.contains("已自动清除")
                && corrupt.contains("重新下载"));
        check("corrupt does not claim verified",
                !corrupt.contains("校验通过")
                && !corrupt.contains("校验存好"));
        String none = MpayCore.listenerLocalStatusText(
                MpayCore.LISTENER_LOCAL_NONE);
        check("none offers download",
                none.contains("一键下载安装")
                && !none.contains("校验存好"));

        // Corrupt pinned build: refusal points at re-download,
        // not at the removed file-picker import.
        String refusal = MpayCore.verifyListener(
                MpayCore.LISTENER_PACKAGE,
                MpayCore.LISTENER_VERSION_CODE,
                "0000000000000000000000000000000000000000"
                        + "000000000000000000000000",
                MpayCore.LISTENER_CERT_SHA256);
        check("sha refusal offers re-download",
                refusal.contains("重新下载")
                && !refusal.contains("再导入"));

        // Next step follows the verified state, not existence.
        check("next step corrupt/none is download",
                MpayCore.paymentNextStep(true, true, true, -1, false)
                        .contains("一键下载安装监听助手"));
        check("next step ready is install",
                MpayCore.paymentNextStep(true, true, true, -1, true)
                        .contains("一键安装监听助手"));

        String installer = read("app/src/main/java/com/"
                + "phoneserver/app/ListenerInstaller.java");
        check("localState re-verifies",
                installer.contains("public static int localState")
                && installer.contains("verifyFile(ctx, apk)"));
        check("localState clears corrupt copy",
                installer.contains("apk.delete()")
                && installer.contains("LISTENER_LOCAL_CORRUPT"));
        check("installLocal clears corrupt and points to download",
                installer.contains("损坏的本地包已清除")
                && installer.contains("重新下载"));
        check("no stale import guidance in verify paths",
                !installer.contains("重新拿到官方包再导入"));

        String ui = read("app/src/main/java/com/phoneserver/"
                + "app/CapabilityUi.java");
        check("ui status from verified state",
                ui.contains("ListenerInstaller.localState(activity)")
                && ui.contains("listenerLocalStatusText("));
        check("ui no unverified ready claim",
                !ui.contains("已下载校验存好"));
        check("one-tap only local-installs when ready",
                ui.contains("== MpayCore.LISTENER_LOCAL_READY")
                && ui.contains("downloadAndInstall(activity)"));
        System.out.println("TestV665 passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
