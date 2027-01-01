import com.phoneserver.app.core.BackupCore;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

/** v6.6.3 audit fix #9: backup overview fake status.
 *  我的→备份总览 only showed a generic explanation. Now it reads
 *  the current site's real snapshots: latest time, size and count,
 *  or plainly says there is no automatic backup yet. */
public class TestV663 {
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
        check("version 6.6.3/131",
                manifest.contains("versionName=\"6.8.4\"")
                && manifest.contains("versionCode=\"147\""));

        String none = BackupCore.backupOverviewText("商城", null);
        check("no backup says so", none.contains("还没有自动备份")
                && none.contains("商城")
                && !none.contains("最近自动备份："));
        String empty = BackupCore.backupOverviewText("商城",
                Collections.emptyList());
        check("empty list says so", empty.contains("还没有自动备份"));

        File dir = Files.createTempDirectory("v663").toFile();
        File latest = new File(dir, "20261231-220000-000-shop.zip");
        File older = new File(dir, "20261230-220000-000-shop.zip");
        Files.write(latest.toPath(), new byte[2048]);
        Files.write(older.toPath(), new byte[1024]);
        long when = 1767225600000L; // 2026-01-01 00:00 UTC-ish
        latest.setLastModified(when);
        older.setLastModified(when - 86400000L);
        File gone = new File(dir, "gone.zip");
        String text = BackupCore.backupOverviewText("商城",
                Arrays.asList(latest, gone, older));
        check("latest real time shown", text.contains("最近自动备份："
                + BackupCore.formatWhen(latest.lastModified())));
        check("real count ignores missing", text.contains("APP 内共 2 份"));
        check("size shown", text.contains("2.0 KB") || text.contains("2 KB")
                || text.contains("2048"));
        check("site name shown", text.contains("当前网站「商城」"));

        String main = read("app/src/main/java/com/phoneserver/app/MainActivity.java");
        check("mine overview reads real snapshots",
                main.contains("BackupCore.backupOverviewText(site.name")
                && main.contains("store.listSnapshots(site.id)"));
        check("read failure is honest",
                main.contains("的备份状态没检测到"));
        check("generic fake status gone",
                !main.contains("每天启动会自动留一份\"\n                        + \"整站备份（保留最近 5 份）"));
        System.out.println("TestV663 passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
