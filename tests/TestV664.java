import com.phoneserver.app.core.PhoneMoveCore;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

/** v6.6.4 audit fix #10: phone-move import failure copy was
 *  untrue -- it always said "现在的数据没有动" even though
 *  secrets/settings (written before sites) and already-restored
 *  sites had landed. Now the failure names what was written. */
public class TestV664 {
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
        check("version 6.6.4/132",
                manifest.contains("versionName=\"6.7.2\"")
                && manifest.contains("versionCode=\"140\""));

        String none = PhoneMoveCore.importWrittenText(
                0, false, Collections.emptyList(), "");
        check("nothing written says untouched",
                none.equals("现在的数据没有动。"));
        check("nothing written flag",
                !PhoneMoveCore.importWroteAnything(
                        0, false, null, null));

        String partial = PhoneMoveCore.importWrittenText(
                5, true, Arrays.asList("商城"), "博客");
        check("partial does not claim untouched",
                !partial.contains("现在的数据没有动"));
        check("partial names secrets", partial.contains("5 项密码密钥"));
        check("partial names settings", partial.contains("设置"));
        check("partial names restored site",
                partial.contains("已恢复 1 个网站（商城）"));
        check("partial names restoring site",
                partial.contains("「博客」可能已写入一部分"));
        check("partial warns not auto-undone",
                partial.contains("不会自动撤销")
                && partial.contains("避免重复导入"));
        check("partial flag", PhoneMoveCore.importWroteAnything(
                0, true, Collections.emptyList(), ""));

        String secretsOnly = PhoneMoveCore.importWrittenText(
                3, false, Collections.emptyList(), "");
        check("secrets-only is partial",
                secretsOnly.contains("3 项密码密钥")
                && !secretsOnly.contains("现在的数据没有动"));

        String mgr = read("app/src/main/java/com/phoneserver/app/"
                + "PhoneMoveManager.java");
        check("manager tracks writes",
                mgr.contains("secretsWritten")
                && mgr.contains("settingsAttempted")
                && mgr.contains("restoredSoFar")
                && mgr.contains("restoringName"));
        check("manager appends truthful state",
                mgr.contains("PhoneMoveCore.importWrittenText("));
        check("manager strips false claim after writes",
                mgr.contains(".replace(\"现在的数据没有动。\", \"\")"));
        check("cancel after writes not passed through raw",
                mgr.contains("msg.startsWith(\"已取消\") && !wrote"));

        String main = read("app/src/main/java/com/phoneserver/app/"
                + "MainActivity.java");
        int dlg = main.indexOf("搬家包导入不了");
        String around = main.substring(dlg, dlg + 900);
        check("failure dialog has no blanket untouched claim",
                !around.contains("现在的数据没有动"));
        check("readme no half-restore promise",
                !PhoneMoveCore.readme(2, 1766620800000L, true, true)
                        .contains("不会恢复一半"));
        System.out.println("TestV664 passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
