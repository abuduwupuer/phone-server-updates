import com.phoneserver.app.core.CrashCore;
import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.SubTabCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** v6.5.2: 我的 update-first + dedupe + sub-tab switching,
    capability-centre crash guards, crash banner wiring. */
public class TestV652 {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static String read(String path) throws Exception {
        return new String(Files.readAllBytes(new File(path).toPath()),
                StandardCharsets.UTF_8);
    }

    static int count(String hay, String needle) {
        int n = 0, i = 0;
        while ((i = hay.indexOf(needle, i)) >= 0) { n++; i++; }
        return n;
    }

    public static void main(String[] args) throws Exception {
        String manifest = read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",
                manifest.contains("android:versionName=\"6.7.0\"")
                        && manifest.contains(
                                "android:versionCode=\"138\""));

        String main = read("app/src/main/java/com/phoneserver/app/"
                + "MainActivity.java");

        // 我的→常用： update card first, before 安全中心/搬家.
        int helpStart = main.indexOf("private void buildEasyHelpPanel");
        String help = main.substring(helpStart,
                main.indexOf("updateMineBackupText", helpStart));
        int upd = help.indexOf("safeMineCard(root, \"软件更新\"");
        int sec = help.indexOf("safeMineCard(root, \"安全中心\"");
        int move = help.indexOf("safeMineCard(root, \"换手机搬家\"");
        check("update card first on mine page",
                upd >= 0 && upd < sec && sec < move);
        check("update button checks directly",
                main.contains("checkBtn.setOnClickListener"
                        + "(v -> checkForUpdate(true))"));

        // No duplicate cards: each built exactly once in source,
        // and a failed panel build clears half-built children
        // before retry instead of stacking copies.
        check("security card built once",
                count(main, "UiKit.card(this, root, \"安全中心\")") == 1);
        check("move card built once",
                count(main, "UiKit.card(this, root, \"换手机搬家\")") == 1);
        check("update card built once",
                count(main, "UiKit.card(this, root, \"软件更新\")") == 1);
        check("panel retry clears half-built children",
                count(main, "panels[idx].removeAllViews();") >= 2);
        check("mine card failure drops half-built card",
                help.contains("safeMineCard")
                        && main.contains("root.removeViewAt"));
        check("subtab registration deduped",
                main.contains("!groups.get(sub).contains(v)"));

        // Five mine tabs: distinct labels, distinct contents.
        String[] labels = SubTabCore.labels(EasyCore.TAB_MINE);
        check("mine five tabs distinct",
                labels.length == 5
                        && new HashSet<>(Arrays.asList(labels))
                                .size() == 5
                        && "常用".equals(labels[0]));
        String[] cards = {"软件更新", "安全中心", "换手机搬家",
                "稳定运行检查", "备份总览", "外观", "帮助",
                "常见问题", "高级设置", "关于"};
        int[] assign = {0, 0, 0, 1, 1, 2, 3, 3, 4, 4};
        check("grouping assign in source",
                main.contains("new int[]{\n                        "
                        + "0, 0, 0, 1, 1, 2, 3, 3, 4, 4}"));
        java.util.Set<String> seenCards = new HashSet<>();
        boolean[] groupHas = new boolean[5];
        String[] groupFirst = new String[5];
        for (int i = 0; i < cards.length; i++) {
            seenCards.add(cards[i]);
            groupHas[assign[i]] = true;
            if (groupFirst[assign[i]] == null) {
                groupFirst[assign[i]] = cards[i];
            }
            check("card in help panel: " + cards[i],
                    help.contains("\"" + cards[i] + "\""));
        }
        check("every tab group non-empty, cards unique",
                seenCards.size() == 10
                        && groupHas[0] && groupHas[1] && groupHas[2]
                        && groupHas[3] && groupHas[4]);
        check("tab contents differ (first card per tab)",
                new HashSet<>(Arrays.asList(groupFirst)).size() == 5
                        && "软件更新".equals(groupFirst[0])
                        && "外观".equals(groupFirst[2])
                        && "高级设置".equals(groupFirst[4]));
        check("applySubTabs toggles visibility",
                main.contains("v.setVisibility(i == sel "
                        + "? View.VISIBLE : View.GONE)"));

        // 搬家/安全中心 reachable: buttons exist and the move
        // site-count query is guarded before them.
        int moveStart = main.indexOf("private void buildPhoneMoveCard");
        String moveCard = main.substring(moveStart,
                main.indexOf("分享这个软件", moveStart));
        check("move query guarded before buttons",
                moveCard.indexOf("网站数量暂时没检测到") >= 0
                        && moveCard.indexOf("网站数量暂时没检测到")
                                < moveCard.indexOf("scanSendBtn")
                        && moveCard.contains("扫码搬家：我是旧手机")
                        && moveCard.contains("从旧手机导入"));
        check("security buttons reachable",
                main.contains("启用应用锁")
                        && main.contains("toggleSystemLock()"));

        // Capability centre: refresh guarded, per-card guard,
        // per-query tolerance with 未检测到.
        String cap = read("app/src/main/java/com/phoneserver/app/"
                + "CapabilityUi.java");
        check("capability refresh guarded",
                cap.contains("public void refresh()")
                        && cap.contains("catch (Throwable e)")
                        && cap.contains("failHint(\"能力中心刷新\""));
        check("capability cards individually guarded",
                cap.contains("safeCard(\"收款系统\"")
                        && cap.contains("safeCard(\"定时任务\"")
                        && cap.contains("rootBox.removeViewAt"));
        check("mpay queries tolerate failure",
                cap.contains("mpayQueryFailed")
                        && cap.contains("portQueryFailed")
                        && cap.contains("listenerQueryFailed")
                        && count(cap, "未检测到") >= 3);
        check("capability action clicks guarded",
                cap.contains("failHint(label, e)"));

        // Crash banner: pure logic + wiring.
        check("crash shouldShow",
                CrashCore.shouldShow(100, 50)
                        && !CrashCore.shouldShow(50, 100)
                        && !CrashCore.shouldShow(0, 0));
        List<String> lines = Arrays.asList(
                "[01-01 10:00:00] 启动",
                "[01-01 10:01:00] APP 崩溃了（main）：x",
                "[01-01 10:02:00] 启动");
        check("last crash line found",
                CrashCore.lastCrashLine(lines).contains("崩溃")
                        && CrashCore.lastCrashLine(
                                Arrays.asList("ok")).isEmpty());
        check("banner text short + points to log",
                CrashCore.bannerText("boom").contains("看运行记录"));
        String app = read("app/src/main/java/com/phoneserver/app/"
                + "PhoneServerApplication.java");
        check("crash marks pending",
                app.contains("markCrashPending"));
        check("banner first on workbench + log jump + ack",
                main.contains("buildCrashBanner(root);")
                        && main.indexOf("buildCrashBanner(root);")
                                < main.indexOf("LinearLayout hero",
                                        main.indexOf(
                                                "private void buildEasyHomePanel"))
                        && main.contains("\"看运行记录\"")
                        && main.contains("ackCrash(this)")
                        && main.contains("refreshCrashBanner()"));

        System.out.println("TestV652: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
