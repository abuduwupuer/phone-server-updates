import com.phoneserver.app.core.DomainCore;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** v6.6.3 audit fix #8: workbench fixed-domain false green.
 *  Sync failed/stale still showed fixed domain as usable. Now only
 *  last-sync-ok for the current tunnel origin counts as usable;
 *  otherwise workbench warns and shares the tunnel URL. */
public class TestV662 {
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
        check("version 6.6.3/130",
                manifest.contains("versionName=\"6.6.9\"")
                && manifest.contains("versionCode=\"137\""));
        check("sync ok current usable", DomainCore.fixedDomainUsable(
                true, "https://abc.tunnelmole.net",
                "https://abc.tunnelmole.net/"));
        check("sync ok current path usable", DomainCore.fixedDomainUsable(
                true, "https://abc.tunnelmole.net",
                "https://abc.tunnelmole.net/shop"));
        check("sync failed not usable", !DomainCore.fixedDomainUsable(
                false, "https://abc.tunnelmole.net",
                "https://abc.tunnelmole.net"));
        check("stale origin not usable", !DomainCore.fixedDomainUsable(
                true, "https://old.tunnelmole.net",
                "https://new.tunnelmole.net"));
        check("never synced not usable", !DomainCore.fixedDomainUsable(
                false, "", "https://new.tunnelmole.net"));
        check("nulls not usable", !DomainCore.fixedDomainUsable(
                true, null, null));

        String sync = read("app/src/main/java/com/phoneserver/app/FreeDomainSync.java");
        check("outcome persisted", sync.contains("freeDomainSyncOk")
                && sync.contains("recordOutcome(app, outcome.ok, origin)"));
        check("syncedForCurrent gate", sync.contains("syncedForCurrent"));
        String main = read("app/src/main/java/com/phoneserver/app/MainActivity.java");
        check("workbench warns on fixedBad",
                main.contains("固定域名还没同步成功")
                && main.contains("现在别发这个"));
        check("workbench dot warning not green",
                main.contains("fixedBad ? UiKit.warning(this)"));
        check("share uses synced gate",
                main.contains("FreeDomainSync.syncedForCurrent(this, pub)"));
        check("no configured-only fixed display left in workbench",
                !main.contains("FreeDomainSync.configured(this)\n                            ? \"https://\""));
        System.out.println("TestV662 passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
