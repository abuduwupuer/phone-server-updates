import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.MpayCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.util.Arrays;

/** v6.5.3: MPay own bottom tab, own start/stop, never coupled
    to the shop start/stop. */
public class TestV653 {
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
                manifest.contains("android:versionName=\"6.8.5\"")
                        && manifest.contains(
                                "android:versionCode=\"148\""));

        // Own bottom tab between 服务器 and AI管家.
        check("six nav tabs with MPay",
                EasyCore.NAV_TABS.length == 6
                        && EasyCore.NAV_TABS[3] == EasyCore.TAB_MPAY
                        && "MPay".equals(EasyCore.NAV_LABELS[3])
                        && EasyCore.isTabVisible(true,
                                EasyCore.TAB_MPAY));
        check("mpay tab own panel",
                Arrays.equals(EasyCore.panelsForTab(
                        EasyCore.TAB_MPAY),
                        new int[]{EasyCore.TAB_MPAY}));
        check("saved mpay tab restored, old payment tab migrates",
                EasyCore.migrateTab(EasyCore.TAB_MPAY)
                        == EasyCore.TAB_MPAY
                        && EasyCore.migrateTab(9) == EasyCore.TAB_HOME);

        String main = read("app/src/main/java/com/phoneserver/app/"
                + "MainActivity.java");
        check("mpay panel built mpay-only",
                main.contains("case EasyCore.TAB_MPAY:")
                        && main.contains("mpayUi.build(panels[idx])")
                        && main.contains("}, true);"));
        check("mpay tab refreshes on entry",
                main.contains("idx == EasyCore.TAB_MPAY")
                        && main.contains("mpayUi.refresh()"));
        check("workbench entry goes to mpay tab",
                main.contains("showTab(EasyCore.TAB_MPAY)"));
        check("panels sized for tab 13",
                main.contains("new LinearLayout[14]"));

        String capUi = read("app/src/main/java/com/phoneserver/app/"
                + "CapabilityUi.java");
        check("big start/stop switch",
                capUi.contains("\"启动 MPay\"")
                        && capUi.contains("\"停止 MPay\"")
                        && capUi.contains("CapabilityRunner.startMpay")
                        && capUi.contains("CapabilityRunner.stopMpay"));
        check("status is real running, not saved port",
                capUi.contains("CapabilityRunner.mpayRunning")
                        && capUi.contains("mpay != null, mpayRunning"));
        check("no duplicate payment card in capability centre",
                capUi.indexOf("safeCard(\"收款系统\"")
                        == capUi.lastIndexOf("safeCard(\"收款系统\""));

        String runner = read("app/src/main/java/com/phoneserver/app/"
                + "CapabilityRunner.java");
        check("start/stop only mpay, no shop restart",
                runner.contains("V2Manager.startMpaySite(ctx)")
                        && runner.contains("V2Manager.stopExtraSite(site.id)")
                        && !runner.contains("ServerService.restart"));
        check("proxy target set live",
                runner.contains("ServerService.setMpayProxyPort"));

        String v2 = read("app/src/main/java/com/phoneserver/app/"
                + "V2Manager.java");
        check("shop extra start excludes mpay",
                v2.contains("MPay starts only from its own tab")
                        && v2.contains("stopExtraSitesExcept(mpayId)"));
        check("running port needs live listener",
                v2.contains("runningMpayPort")
                        && v2.contains("isExtraSiteRunning(id)"));

        String svc = read("app/src/main/java/com/phoneserver/app/"
                + "ServerService.java");
        check("shop stop keeps mpay state",
                svc.contains("V2Manager.stopExtraSites(this)"));
        check("proxy only while mpay running",
                svc.contains("V2Manager.runningMpayPort(this)"));

        check("chain line says stopped",
                MpayCore.paymentChainLine(true, true, false, 8, true)
                        .contains("MPay 已停止"));
        check("next step is mpay tab start",
                MpayCore.paymentNextStep(true, true, false, 8, true)
                        .contains("启动 MPay"));

        System.out.println("TestV653: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
