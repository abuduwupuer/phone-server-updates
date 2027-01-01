import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.UiPalette;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.util.Arrays;
import java.util.List;
/** v6.5.8 audit fix #4: plugin extensions were half-fake.
 *  Manifests were stored and toggled, but template/theme/
 *  tool-link plugins had no effect. Now a plugin must carry a
 *  payload the app really applies (deploy new site / apply
 *  appearance / open https link); payload-less manifests are
 *  refused, and legacy stored rows are forced disabled and
 *  labelled no-content. Code plugins stay 规划中. */
public class TestV658 {
    static int passed, failed;
    static void check(String n, boolean ok){ if(ok)passed++; else{failed++;System.out.println("FAIL: "+n);} }
    static String read(String p)throws Exception{return new String(Files.readAllBytes(new File(p).toPath()),StandardCharsets.UTF_8);}
    public static void main(String[] a)throws Exception{
        String manifest=read("app/src/main/AndroidManifest.xml");
        check("version 6.6.3/130",manifest.contains("versionName=\"6.8.3\"")&&manifest.contains("versionCode=\"146\""));

        // Payload-less manifests are refused for every type.
        for (String type : new String[]{"template","theme","tool-link"}) {
            check("no payload refused "+type,
                !CapabilityCore.validatePluginManifest(
                    "id=no-content\nname=空插件\ntype="+type+"\ndescription=说明",
                    new CapabilityCore.Plugin()).isEmpty());
        }
        // Tool link: https payload kept, http/credential refused.
        CapabilityCore.Plugin tool=new CapabilityCore.Plugin();
        check("tool accepted",CapabilityCore.validatePluginManifest(
            "id=my-tool\nname=我的工具\ntype=tool-link\nurl=https://example.com/tool?x=1|2",
            tool).isEmpty() && tool.payload.startsWith("https://example.com/"));
        check("tool http refused",!CapabilityCore.validatePluginManifest(
            "id=t2\nname=T\ntype=tool-link\nurl=http://example.com",
            new CapabilityCore.Plugin()).isEmpty());
        check("tool credential refused",!CapabilityCore.validatePluginManifest(
            "id=t3\nname=T\ntype=tool-link\nurl=https://u:p@example.com",
            new CapabilityCore.Plugin()).isEmpty());
        check("tool action",CapabilityCore.pluginActionLabel(tool).equals("打开工具")
            && CapabilityCore.pluginEffectLine(tool).contains("example.com"));

        // Theme: real mode/accent payload, labels + numbers.
        CapabilityCore.Plugin theme=new CapabilityCore.Plugin();
        check("theme accepted",CapabilityCore.validatePluginManifest(
            "id=night\nname=夜色\ntype=theme\ntheme=dark\naccent=紫罗兰",
            theme).isEmpty()
            && CapabilityCore.pluginThemeMode(theme)==UiPalette.THEME_DARK
            && CapabilityCore.pluginAccent(theme)==5);
        check("theme bad accent refused",!CapabilityCore.validatePluginManifest(
            "id=bad\nname=B\ntype=theme\naccent=99",
            new CapabilityCore.Plugin()).isEmpty());
        check("theme effect line",CapabilityCore.pluginEffectLine(theme)
            .contains("深色") && CapabilityCore.pluginEffectLine(theme).contains("紫罗兰"));

        // Template: title/body payload, generated page escaped.
        CapabilityCore.Plugin tpl=new CapabilityCore.Plugin();
        check("template accepted",CapabilityCore.validatePluginManifest(
            "id=shop-home\nname=商城首页\ntype=template\nkind=php\n"
            +"title=我的<商城>\nbody=欢迎 & 光临<script>alert(1)</script>",
            tpl).isEmpty() && CapabilityCore.pluginTemplateIsPhp(tpl));
        String page=CapabilityCore.pluginTemplateIndex(tpl);
        check("template page escaped",page.contains("&lt;商城&gt;")
            && page.contains("&amp;") && !page.contains("<script>alert")
            && page.contains("&lt;script&gt;"));
        check("template missing body refused",!CapabilityCore.validatePluginManifest(
            "id=tpl2\nname=T\ntype=template\ntitle=只有标题",
            new CapabilityCore.Plugin()).isEmpty());

        // Code / unknown keys still refused.
        check("code refused",!CapabilityCore.validatePluginManifest(
            "id=evil\nname=坏\ntype=tool-link\nurl=https://example.com\nexec=rm",
            new CapabilityCore.Plugin()).isEmpty());
        check("unknown key refused",!CapabilityCore.validatePluginManifest(
            "id=u1\nname=U\ntype=theme\ntheme=dark\nfoo=bar",
            new CapabilityCore.Plugin()).isEmpty());

        // Roundtrip keeps payloads (incl. | and newlines).
        List<CapabilityCore.Plugin> back=CapabilityCore.decodePlugins(
            CapabilityCore.encodePlugins(Arrays.asList(tool,theme,tpl)));
        check("roundtrip 3",back.size()==3);
        check("roundtrip payloads",back.get(0).payload.equals(tool.payload)
            && back.get(1).payload.equals(theme.payload)
            && back.get(2).payload.equals(tpl.payload)
            && back.get(0).enabled);

        // Legacy stored row (no payload): kept, forced disabled.
        List<CapabilityCore.Plugin> legacy=CapabilityCore.decodePlugins(
            "old-tool|旧工具|1.0|tool-link|1|旧说明");
        check("legacy kept disabled",legacy.size()==1
            && !legacy.get(0).enabled
            && CapabilityCore.pluginIsLegacy(legacy.get(0))
            && CapabilityCore.pluginEffectLine(legacy.get(0)).contains("没有实际内容")
            && CapabilityCore.pluginActionLabel(legacy.get(0)).isEmpty());
        // Re-encoding a legacy row can never re-enable it.
        legacy.get(0).enabled=true;
        check("legacy never re-enabled",!CapabilityCore.decodePlugins(
            CapabilityCore.encodePlugins(legacy)).get(0).enabled);
        // Corrupt payload rows are dropped, not shown as working.
        check("corrupt payload dropped",CapabilityCore.decodePlugins(
            "bad|坏|1.0|tool-link|1||http%3A%2F%2Fexample.com").isEmpty());

        // Status copy no longer claims a bare 安全插件已实现.
        check("status honest",CapabilityCore.ITEM_STATUS[9]
            .contains("模板/主题/工具链接已实现")
            && CapabilityCore.ITEM_STATUS[9].contains("代码插件规划中"));

        // Wiring: UI really opens/deploys/applies; runner really
        // deploys a new site and writes appearance prefs + restore.
        String ui=read("app/src/main/java/com/phoneserver/app/CapabilityUi.java");
        check("ui opens link",ui.contains("Intent.ACTION_VIEW")
            && ui.contains("Uri.parse(plugin.payload.trim())"));
        check("ui deploys template",ui.contains("deployPluginTemplate"));
        check("ui applies theme",ui.contains("applyThemePlugin")
            && ui.contains("themePluginRemoved")
            && ui.contains("activity.recreate()"));
        check("ui legacy labelled",ui.contains("旧版无内容已停用"));
        String runner=read("app/src/main/java/com/phoneserver/app/CapabilityRunner.java");
        check("runner deploy new site",runner.contains("deployPluginTemplate")
            && runner.contains("pluginTemplateIndex(plugin)")
            && runner.contains("store.importZip"));
        check("runner theme prefs",runner.contains("UiKit.setThemeMode")
            && runner.contains("UiKit.setAccentIndex")
            && runner.contains("PREF_PLUGIN_THEME_PREV"));
        System.out.println("TestV658 passed="+passed+" failed="+failed);
        if(failed>0)System.exit(1);
    }
}
