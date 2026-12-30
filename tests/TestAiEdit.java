import com.phoneserver.app.core.AiEditCore;
import java.nio.file.*;
import java.util.*;

public class TestAiEdit {
    static int fail = 0;
    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + n);
        if (!ok) fail++;
    }
    public static void main(String[] args) throws Exception {
        String manifest = new String(Files.readAllBytes(
            Paths.get("app/src/main/AndroidManifest.xml")), "UTF-8");
        check("version 5.3.1/106",
            manifest.contains("android:versionName=\"5.3.1\"")
            && manifest.contains("android:versionCode=\"106\""));

        // path safety
        check("path ok", AiEditCore.pathError("index.php").isEmpty()
            && AiEditCore.pathError("assets/style.css").isEmpty()
            && AiEditCore.pathError("includes/qrpay.php").isEmpty());
        check("path traversal blocked",
            !AiEditCore.pathError("../secret.php").isEmpty()
            && !AiEditCore.pathError("/etc/passwd.php").isEmpty()
            && !AiEditCore.pathError("a/../../b.php").isEmpty());
        check("secret/db files blocked",
            !AiEditCore.pathError(".env").isEmpty()
            && !AiEditCore.pathError("data/shop.sqlite").isEmpty()
            && !AiEditCore.pathError("x.sql").isEmpty()
            && !AiEditCore.pathError("vendor/a/b.php").isEmpty()
            && !AiEditCore.pathError("img/logo.png").isEmpty());

        // secret detection + prompt exclusion
        check("looksSecret", AiEditCore.looksSecret(
                "$password = 'abc12345';")
            && !AiEditCore.looksSecret("echo 'hello';"));
        Map<String, String> cand = new LinkedHashMap<>();
        cand.put("index.php", "<?php echo 'home';");
        cand.put("config.php", "<?php $secret = 'abcd1234efgh';");
        cand.put("style.css", "body{color:#111}");
        List<String> excluded = new ArrayList<>();
        Map<String, String> picked = AiEditCore.pickPromptFiles(
            cand, "首页改深色样式", excluded);
        check("secret file excluded from prompt",
            !picked.containsKey("config.php")
            && excluded.contains("config.php")
            && picked.containsKey("index.php"));
        String prompt = AiEditCore.buildEditPrompt("首页改深色",
            Arrays.asList("index.php", "style.css"), picked);
        check("prompt format+no secret", prompt.contains("===FILE:")
            && prompt.contains("首页改深色")
            && !prompt.contains("abcd1234efgh"));

        // parse proposal: modify + new + warnings
        Map<String, String> current = new HashMap<>();
        current.put("index.php", "<?php\necho 'old';\n");
        current.put("includes/qrpay.php", "<?php\n// pay\n");
        String ai = "SUMMARY: 首页改深色，收款页加切换\n"
            + "===FILE: index.php===\n<?php\necho 'new dark';\n===END===\n"
            + "===FILE: includes/qrpay.php===\n<?php\n// pay switch wechat alipay\n===END===\n"
            + "===FILE: assets/new.css===\nbody{background:#000}\n===END===\n";
        AiEditCore.Proposal p = AiEditCore.parseProposal(ai, current);
        check("proposal ok 3 files", p.ok() && p.edits.size() == 3
            && p.summary.contains("深色"));
        check("new file flagged", p.edits.get(2).isNew
            && !p.edits.get(0).isNew);
        check("pay warning", p.edits.get(1).warnings.toString()
            .contains("收款"));
        check("preview text", AiEditCore.previewText(p).contains("index.php")
            && AiEditCore.previewText(p).contains("回滚"));

        // rejected: traversal, placeholder, truncated, empty
        AiEditCore.Proposal bad = AiEditCore.parseProposal(
            "===FILE: ../evil.php===\n<?php evil();\n===END===\n", current);
        check("traversal proposal rejected", !bad.ok());
        AiEditCore.Proposal ph = AiEditCore.parseProposal(
            "===FILE: index.php===\n<?php $k='[已隐藏]';\n===END===\n",
            current);
        check("placeholder rejected", !ph.ok());
        AiEditCore.Proposal trunc = AiEditCore.parseProposal(
            "===FILE: index.php===\n<?php echo 1;\n", current);
        check("truncated rejected", !trunc.ok()
            && trunc.errors.toString().contains("没写完"));
        check("empty rejected",
            !AiEditCore.parseProposal("好的我来改", current).ok());

        // dangerous new code warned, not silently applied
        AiEditCore.Proposal danger = AiEditCore.parseProposal(
            "===FILE: index.php===\n<?php eval($_GET['x']);\n===END===\n",
            current);
        check("dangerous warned", danger.ok()
            && danger.edits.get(0).warnings.toString().contains("执行命令"));

        // request/response round trip helpers
        String req = AiEditCore.buildEditRequestJson("m1", "需求\"x\"\n行");
        check("edit request json", req.contains("\"max_tokens\":8000")
            && req.contains("\\\"x\\\""));
        String resp = "{\"choices\":[{\"message\":{\"content\":"
            + "\"SUMMARY: ok\\n===FILE: a.css===\\nbody{}\\n===END===\"}}]}";
        check("edit response parse",
            AiEditCore.parseEditResponse(resp).contains("===FILE: a.css==="));

        // wiring: preview/confirm/backup/rollback in UI, no shell
        String ui = new String(Files.readAllBytes(Paths.get(
            "app/src/main/java/com/phoneserver/app/AiButler2Ui.java")),
            "UTF-8");
        check("ui edit flow", ui.contains("AI 编辑源码")
            && ui.contains("生成改动预览") && ui.contains("确认应用改动")
            && ui.contains("回滚上次改动") && ui.contains("createSnapshot")
            && ui.contains("ai-edit-backups") && ui.contains("自动回滚"));
        check("ui no shell", !ui.contains("Runtime.getRuntime().exec")
            && !ui.contains("ProcessBuilder"));
        String core2 = new String(Files.readAllBytes(Paths.get(
            "app/src/main/java/com/phoneserver/app/core/AiButler2Core.java")),
            "UTF-8");
        check("tools registered", core2.contains("code.edit_apply")
            && core2.contains("code.edit_rollback"));

        if (fail > 0) { System.out.println(fail + " FAILURES"); System.exit(1); }
        System.out.println("ALL PASS");
    }
}
