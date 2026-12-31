import com.phoneserver.app.core.MpayCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;

/** v6.5.1 收款系统 page + listener one-tap install verification. */
public class TestV651 {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static String read(String path) throws Exception {
        return new String(Files.readAllBytes(new File(path).toPath()),
                StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        String manifest = read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",
                manifest.contains("android:versionName=\"6.8.0\"")
                        && manifest.contains(
                                "android:versionCode=\"143\""));
        check("listener package visibility query",
                manifest.contains("<queries>")
                        && manifest.contains("cn.mpay.listener"));

        // Pinned identity of the supplied official 1.0.1 package.
        check("listener identity pinned",
                "cn.mpay.listener".equals(MpayCore.LISTENER_PACKAGE)
                        && MpayCore.LISTENER_VERSION_CODE == 8
                        && MpayCore.LISTENER_APK_SIZE == 9113673L
                        && MpayCore.LISTENER_APK_SHA256.length() == 64
                        && MpayCore.LISTENER_CERT_SHA256.length() == 64);

        check("official 1.0.1 accepted",
                MpayCore.verifyListener(MpayCore.LISTENER_PACKAGE,
                        8, MpayCore.LISTENER_APK_SHA256,
                        MpayCore.LISTENER_CERT_SHA256).isEmpty());
        check("wrong package refused",
                !MpayCore.verifyListener("com.example.fake",
                        8, MpayCore.LISTENER_APK_SHA256,
                        MpayCore.LISTENER_CERT_SHA256).isEmpty());
        check("wrong signer refused",
                !MpayCore.verifyListener(MpayCore.LISTENER_PACKAGE,
                        8, MpayCore.LISTENER_APK_SHA256,
                        "0000000000000000000000000000000000000000000000000000000000000000")
                        .isEmpty());
        check("tampered 1.0.1 refused",
                !MpayCore.verifyListener(MpayCore.LISTENER_PACKAGE,
                        8, "1111111111111111111111111111111111111111111111111111111111111111",
                        MpayCore.LISTENER_CERT_SHA256).isEmpty());
        check("older build refused",
                !MpayCore.verifyListener(MpayCore.LISTENER_PACKAGE,
                        7, MpayCore.LISTENER_APK_SHA256,
                        MpayCore.LISTENER_CERT_SHA256).isEmpty());
        check("newer same-signer build accepted",
                MpayCore.verifyListener(MpayCore.LISTENER_PACKAGE,
                        9, "2222222222222222222222222222222222222222222222222222222222222222",
                        MpayCore.LISTENER_CERT_SHA256).isEmpty());

        check("apk entry accepted",
                MpayCore.isListenerApkEntry(
                        "MPAY-1.0.1/MPAY监听助手-1.0.1.apk"));
        check("traversal entry refused",
                !MpayCore.isListenerApkEntry("../evil.apk")
                        && !MpayCore.isListenerApkEntry("/evil.apk"));
        check("non-apk entry refused",
                !MpayCore.isListenerApkEntry("使用说明.txt"));

        check("chain line all ready",
                MpayCore.paymentChainLine(true, true, true, 8, true)
                        .contains("监听助手已安装"));
        check("chain line nothing deployed",
                MpayCore.paymentChainLine(false, false, false, -1,
                        false).contains("MPay 未部署"));
        check("next step deploy first",
                MpayCore.paymentNextStep(true, false, false, -1, false)
                        .contains("上传"));
        check("next step enable mpay",
                MpayCore.paymentNextStep(true, true, false, -1, false)
                        .contains("启动 MPay"));
        check("next step import listener",
                MpayCore.paymentNextStep(true, true, true, -1, false)
                        .contains("一键下载安装监听助手"));
        check("next step install listener",
                MpayCore.paymentNextStep(true, true, true, -1, true)
                        .contains("一键安装监听助手"));
        check("next step start shop",
                MpayCore.paymentNextStep(false, true, true, 8, true)
                        .contains("启动商城"));
        check("source note says direct download + risk",
                MpayCore.listenerSourceNote().contains("不用选文件")
                        && MpayCore.listenerSourceNote()
                                .contains("校验不过不安装")
                        && MpayCore.listenerSourceNote()
                                .contains("再分发授权"));

        // Wiring: dedicated page first in capability centre,
        // one-tap entry, import verification, installer handoff.
        String ui = read("app/src/main/java/com/phoneserver/app/"
                + "CapabilityUi.java");
        check("payment page is first card",
                ui.indexOf("safeCard(\"收款系统\", "
                        + "this::paymentSystemCard)")
                        >= 0
                        && ui.indexOf("this::paymentSystemCard")
                                < ui.indexOf("this::cronCard"));
        check("payment page title + one-tap labels",
                ui.contains("\"收款系统\"")
                        && ui.contains("一键下载安装监听助手")
                        && ui.contains("打开监听助手"));
        String installer = read("app/src/main/java/com/phoneserver/"
                + "app/ListenerInstaller.java");
        check("installer verifies before install",
                installer.contains("verifyFile(ctx, apk)")
                        && installer.contains("verifyListener")
                        && installer.contains("GET_SIGNING_CERTIFICATES"));
        check("installer extracts zip apk entry",
                installer.contains("extractApkEntry")
                        && installer.contains("looksLikeApk"));
        String main = read("app/src/main/java/com/phoneserver/app/"
                + "MainActivity.java");
        check("workbench payment entry, no picker wiring",
                main.contains("showTab(EasyCore.TAB_MPAY)")
                        && !main.contains("REQ_PICK_LISTENER")
                        && !main.contains("handleListenerPicked"));
        String provider = read("app/src/main/java/com/phoneserver/"
                + "app/UpdateFileProvider.java");
        check("provider serves listener dir read-only",
                provider.contains("mpay-listener")
                        || provider.contains("listenerDir"));

        System.out.println("TestV651: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
