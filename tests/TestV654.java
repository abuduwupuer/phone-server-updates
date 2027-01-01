import com.phoneserver.app.core.MpayCore;
import com.phoneserver.app.core.UpdateCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.util.List;

/** v6.5.4: listener assistant direct in-app download, no picker. */
public class TestV654 {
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
                manifest.contains("android:versionName=\"6.8.3\"")
                        && manifest.contains(
                                "android:versionCode=\"146\""));
        List<String> urls = MpayCore.listenerDownloadUrls();
        check("download routes mirrors + direct last",
                urls.size() == UpdateCore.MIRROR_PREFIXES.length + 1
                        && urls.get(urls.size() - 1)
                                .equals(MpayCore.LISTENER_DOWNLOAD_URL)
                        && MpayCore.LISTENER_DOWNLOAD_URL.startsWith(
                                "https://github.com/abuduwupuer/"
                                + "phone-server-updates/releases/"
                                + "download/v6.5.4/")
                        && MpayCore.LISTENER_DOWNLOAD_URL.endsWith(
                                "mpay-listener-1.0.1.apk"));
        boolean allHttps = true;
        for (String u : urls) {
            if (!u.startsWith("https://")
                    || !u.endsWith("mpay-listener-1.0.1.apk")) {
                allHttps = false;
            }
        }
        check("all download routes https asset", allHttps);
        check("next step says direct download no picker",
                MpayCore.paymentNextStep(true, true, true, -1, false)
                        .contains("APP 内直接下载"));
        check("chain line uninstalled wording",
                MpayCore.paymentChainLine(true, true, true, -1, false)
                        .contains("监听助手未安装"));
        check("source note risk disclosed",
                MpayCore.listenerSourceNote().contains("再分发授权")
                        && MpayCore.listenerSourceNote()
                                .contains("下架"));
        String ui = read("app/src/main/java/com/phoneserver/app/"
                + "CapabilityUi.java");
        check("one tap downloads in-app, no picker",
                ui.contains("downloadAndInstall")
                        && !ui.contains("pickListenerPackage")
                        && !ui.contains("选监听助手包"));
        String installer = read("app/src/main/java/com/phoneserver/"
                + "app/ListenerInstaller.java");
        check("downloader caps + verifies pinned identity",
                installer.contains("downloadAndInstall")
                        && installer.contains("LISTENER_APK_SIZE")
                        && installer.contains("verifyFile(ctx, tmp)")
                        && installer.contains("installLocal(ctx)"));
        String main = read("app/src/main/java/com/phoneserver/app/"
                + "MainActivity.java");
        check("no listener file picker left",
                !main.contains("REQ_PICK_LISTENER")
                        && !main.contains("handleListenerPicked"));
        System.out.println("TestV654: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
