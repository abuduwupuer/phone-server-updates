package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** V5.0 AI Butler 2.0 pure logic: source analysis, tool registry,
 *  risk policy, deployment plan, domain/payment diagnosis and ops.
 *  Android execution lives in AiButler2Ui and may only call tools
 *  registered here. No arbitrary shell, no secret values. */
public final class AiButler2Core {
    private AiButler2Core() { }

    public enum Risk { LOW, MEDIUM, HIGH }
    public enum Decision { AUTO, CONFIRM_PLAN, CONFIRM_EACH, BLOCKED }

    public static final class Tool {
        public final String id, category, label, detail;
        public final Risk risk;
        public final boolean executable;
        Tool(String id, String category, String label, Risk risk,
             boolean executable, String detail) {
            this.id=id; this.category=category; this.label=label;
            this.risk=risk; this.executable=executable; this.detail=detail;
        }
    }

    private static final List<Tool> TOOLS = new ArrayList<>();
    static {
        add("file.inspect","文件","查看项目目录",Risk.LOW,true,"只列目录与文件类型，不执行源码");
        add("file.backup","文件","创建网站快照备份",Risk.MEDIUM,true,"执行前确认；可回滚");
        add("php.inspect","PHP","检查 PHP 版本与需求",Risk.LOW,true,"读取当前站点配置与源码要求");
        add("php.set_version","PHP","设置 PHP 版本",Risk.MEDIUM,true,"按分析结果设置，重启后生效");
        add("db.inspect","数据库","检查数据库状态",Risk.LOW,true,"SQLite/MariaDB 状态与 SQL 文件");
        add("db.create_import","数据库","创建数据库并导入 SQL",Risk.MEDIUM,true,"新库导入；已有数据先备份，危险语句拦截");
        add("db.backup","数据库","备份数据库",Risk.MEDIUM,true,"随网站快照备份");
        add("site.deploy","网站","部署/启动网站",Risk.MEDIUM,true,"复用一键开店链路");
        add("site.test","网站","测试网站首页",Risk.LOW,true,"真实 HTTP 请求本机站点");
        add("net.inspect","网络","检查公网/域名状态",Risk.LOW,true,"隧道、固定域名、HTTPS 状态");
        add("net.tunnel_on","网络","开启公网通道",Risk.MEDIUM,true,"自动选无警告通道优先");
        add("pay.inspect","收款","收款接入诊断",Risk.LOW,true,"区分静态码与商户接口，检查监听");
        add("code.edit_preview","源码","AI 编辑源码生成预览",Risk.LOW,true,"只生成预览不写文件；含密钥文件不发送");
        add("code.edit_apply","源码","确认后应用 AI 改动",Risk.MEDIUM,true,"整站备份+逐文件留底，应用后测首页，500自动回滚");
        add("code.edit_rollback","源码","回滚上次 AI 改动",Risk.MEDIUM,true,"恢复改动前文件，删除新建文件");
        add("ops.patrol","运维","立即巡检",Risk.LOW,true,"本地规则优先，不调用 AI");
        add("ops.backup","运维","自动备份",Risk.MEDIUM,true,"网站快照");
        add("site.delete","网站","删除网站",Risk.HIGH,false,"高风险：管家不自动执行，请手动操作");
        add("db.drop","数据库","删除/清空数据库",Risk.HIGH,false,"高风险：管家不自动执行");
        add("pay.credentials","收款","修改支付凭证",Risk.HIGH,false,"只能由用户在安全界面填写");
    }
    private static void add(String id,String c,String l,Risk r,boolean e,String d){
        TOOLS.add(new Tool(id,c,l,r,e,d));
    }
    public static List<Tool> tools() { return new ArrayList<>(TOOLS); }
    public static Tool tool(String id) {
        for (Tool t: TOOLS) if (t.id.equals(id)) return t;
        return null;
    }
    /** autoFix: 0=只读,1=低风险自动+中风险确认计划,2=中风险也可自动(仍记录) */
    public static Decision decision(String toolId, int autoFix, boolean planConfirmed) {
        Tool t = tool(toolId);
        if (t == null || !t.executable) return Decision.BLOCKED;
        if (t.risk == Risk.HIGH) return Decision.BLOCKED;
        if (t.risk == Risk.LOW) return Decision.AUTO;
        if (autoFix >= 2) return Decision.AUTO;
        return planConfirmed ? Decision.AUTO : Decision.CONFIRM_PLAN;
    }
    public static String riskLabel(Risk r){
        return r==Risk.LOW?"低风险":r==Risk.MEDIUM?"中风险":"高风险";
    }

    public static final class Result {
        public boolean success; public String toolId="", error="", result="";
        public final List<String> affectedFiles=new ArrayList<>();
        public final List<String> affectedServices=new ArrayList<>();
        public long executionMs; public Risk risk=Risk.LOW; public boolean rolledBack;
        public String summary(){
            return (success?"成功":"失败")+" · "+toolId+" · "+riskLabel(risk)
                +" · "+executionMs+"ms"
                +(result.isEmpty()?"":" · "+AiDiagCore.sanitize(result))
                +(error.isEmpty()?"":" · "+AiDiagCore.sanitize(error))
                +(rolledBack?" · 已回滚":"");
        }
    }
    public static String auditLine(long atMs, Result r){
        if(r==null) return "";
        return atMs+"|"+clean(r.toolId)+"|"+r.risk.name()+"|"
            +(r.success?"ok":"fail")+"|"+r.executionMs+"|"
            +clean(AiDiagCore.sanitize(r.result+" "+r.error));
    }
    private static String clean(String s){
        return s==null?"":s.replace("|"," ").replace("\n"," ").trim();
    }

    // ---- AI provider config ----
    public static final String[][] PROVIDERS = {
        {"OpenAI 兼容（自定义）","",""},
        {"OpenAI","https://api.openai.com/v1","gpt-4o-mini"},
        {"DeepSeek","https://api.deepseek.com/v1","deepseek-chat"},
        {"通义千问兼容","https://dashscope.aliyuncs.com/compatible-mode/v1","qwen-plus"},
        {"本地模型（局域网）","http://127.0.0.1:11434/v1","llama3.1"},
    };
    public static String configError(String url,String model){
        String e=AiDiagCore.apiUrlError(url==null?"":url.trim());
        if(!e.isEmpty()) return e;
        if(model==null||model.trim().isEmpty()) return "请填写模型名。";
        return "";
    }
    public static int clampPatrolHours(int h){ return h<=0?0:Math.min(168,Math.max(1,h)); }
    public static int clampBudget(int n){ return Math.min(100000,Math.max(0,n)); }
    public static boolean budgetExceeded(int used,int budget){
        return budget>0 && used>=budget;
    }

    // ---- source analysis ----
    public static final class Analysis {
        public String framework="未识别", entry="", phpRequired="", dbKind="未识别";
        public boolean composer, envFile, installer, callback, cron, adminHint;
        public final List<String> sqlFiles=new ArrayList<>();
        public final List<String> extensions=new ArrayList<>();
        public final List<String> uploadDirs=new ArrayList<>();
        public final List<String> warnings=new ArrayList<>();
        public final List<String> missing=new ArrayList<>();
        public int fileCount;
        public String report(){
            StringBuilder s=new StringBuilder();
            s.append("项目类型：").append(framework).append("\n");
            s.append("文件数：").append(fileCount).append("\n");
            s.append("入口：").append(entry.isEmpty()?"没找到 index 入口":entry).append("\n");
            s.append("PHP 要求：").append(phpRequired.isEmpty()?"未写明，默认 8.3":phpRequired).append("\n");
            s.append("数据库：").append(dbKind).append("\n");
            s.append("SQL 文件：").append(sqlFiles.isEmpty()?"无":join(sqlFiles)).append("\n");
            s.append("Composer：").append(composer?"有":"无")
             .append(" · 环境配置：").append(envFile?"有":"无")
             .append(" · 安装脚本：").append(installer?"有（不会自动执行）":"无").append("\n");
            if(!extensions.isEmpty()) s.append("PHP 扩展：").append(join(extensions)).append("\n");
            if(!uploadDirs.isEmpty()) s.append("上传目录：").append(join(uploadDirs)).append("\n");
            s.append("定时任务：").append(cron?"检测到":"未检测到")
             .append(" · 支付回调：").append(callback?"检测到":"未检测到")
             .append(" · 后台入口：").append(adminHint?"检测到":"未检测到").append("\n");
            for(String w:warnings) s.append("提醒：").append(w).append("\n");
            for(String m:missing) s.append("缺少：").append(m).append("\n");
            return s.toString().trim();
        }
    }
    private static String join(List<String> xs){
        StringBuilder s=new StringBuilder();
        for(String x:xs){ if(s.length()>0)s.append("、"); s.append(x); }
        return s.toString();
    }

    /** paths are relative; texts maps a few small config files to content
     *  (caller must cap size and never pass secret files' values to AI). */
    public static Analysis analyze(List<String> paths, Map<String,String> texts){
        Analysis a=new Analysis();
        Set<String> p=new LinkedHashSet<>();
        if(paths!=null) for(String x:paths){
            if(x==null) continue;
            String n=x.replace('\\','/').toLowerCase(Locale.ROOT);
            while(n.startsWith("./")) n=n.substring(2);
            if(!n.isEmpty()) p.add(n);
        }
        a.fileCount=p.size();
        String all=join(new ArrayList<>(p));
        String text="";
        if(texts!=null){
            StringBuilder b=new StringBuilder();
            for(Map.Entry<String,String> e:texts.entrySet()){
                if(e.getValue()!=null) b.append("\n").append(e.getValue());
            }
            text=b.toString();
        }
        String low=text.toLowerCase(Locale.ROOT);
        if(has(p,"artisan")||all.contains("laravel/framework")) a.framework="Laravel";
        else if(all.contains("thinkphp")||has(p,"think")||all.contains("topthink")) a.framework="ThinkPHP";
        else if(has(p,"wp-config.php")||all.contains("wp-content/")) a.framework="WordPress";
        else if(all.contains("crmeb")||all.contains("crmeb/")) a.framework="CRMEB";
        else if(anySuffix(p,".php")) a.framework="PHP 原生项目";
        else if(anySuffix(p,".html")||anySuffix(p,".htm")) a.framework="静态网站";
        if(all.contains("package.json")&&(all.contains("vue")||all.contains("react")
                ||low.contains("\"vue\"")||low.contains("\"react\"")))
            a.framework=a.framework+"（含前端工程）";
        for(String e:new String[]{"public/index.php","index.php","index.html","index.htm"}){
            if(p.contains(e)){ a.entry=e; break; }
        }
        if(a.entry.isEmpty()){
            for(String x:p) if(x.endsWith("/index.php")||x.endsWith("/index.html")){
                a.entry=x; break;
            }
        }
        if(a.entry.isEmpty()) a.missing.add("网站入口 index.php/index.html");
        a.composer=p.contains("composer.json")||all.contains("/composer.json");
        a.envFile=p.contains(".env")||p.contains(".env.example")||all.contains("/.env");
        a.installer=all.contains("install.php")||all.contains("install/index")
            ||all.contains("setup.php");
        a.cron=all.contains("cron")||low.contains("schedule:run")||low.contains("crontab");
        a.callback=all.contains("notify")||all.contains("callback")
            ||low.contains("notify_url")||low.contains("callback");
        a.adminHint=all.contains("admin")||all.contains("backend");
        for(String x:p){
            if(x.endsWith(".sql")&&a.sqlFiles.size()<20) a.sqlFiles.add(x);
            if((x.contains("upload")||x.contains("storage/")||x.contains("runtime/"))
                    &&a.uploadDirs.size()<10&&!a.uploadDirs.contains(x))
                a.uploadDirs.add(x);
        }
        Matcher m=Pattern.compile("(?i)php[^0-9]{0,12}(>=?\\s*)?([578]\\.[0-9])")
            .matcher(text);
        if(m.find()) a.phpRequired="PHP "+m.group(2)+" 起";
        else if(low.contains("php >= 8")||low.contains("php>=8")) a.phpRequired="PHP 8.0 起";
        for(String ext:new String[]{"mysqli","pdo_mysql","pdo_sqlite","gd","curl",
                "mbstring","openssl","zip","redis","fileinfo","bcmath","intl"}){
            if(low.contains("ext-"+ext)||low.contains(ext+"_")||low.contains(ext+"("))
                if(!a.extensions.contains(ext)) a.extensions.add(ext);
        }
        if(low.contains("sqlite")||anySuffix(p,".sqlite")||anySuffix(p,".db"))
            a.dbKind="SQLite";
        else if(low.contains("mysql")||low.contains("mariadb")||!a.sqlFiles.isEmpty())
            a.dbKind="MySQL / MariaDB";
        else if(a.framework.contains("静态")) a.dbKind="不需要数据库";
        if(a.composer&&!all.contains("vendor/autoload.php"))
            a.warnings.add("有 Composer 依赖但没看到 vendor 目录，可能需要安装依赖");
        if(a.installer) a.warnings.add("含安装脚本，管家不会自动执行，需你确认后按网站向导操作");
        if(low.contains("drop table")||low.contains("truncate "))
            a.warnings.add("SQL 含删除/清空语句，自动导入会拦截，需单独确认");
        if(all.contains(".env")&&!p.contains(".env.example"))
            a.warnings.add("检测到 .env 配置，内容不会发送给 AI");
        if(a.dbKind.contains("MariaDB")&&a.sqlFiles.isEmpty())
            a.missing.add("数据库 SQL 文件（或已有数据库配置）");
        return a;
    }
    private static boolean has(Set<String> p,String name){
        for(String x:p) if(x.equals(name)||x.endsWith("/"+name)) return true;
        return false;
    }
    private static boolean anySuffix(Set<String> p,String suf){
        for(String x:p) if(x.endsWith(suf)) return true;
        return false;
    }
    public static boolean dangerousSql(String sql){
        if(sql==null) return false;
        String s=sql.toLowerCase(Locale.ROOT);
        return s.contains("drop database")||s.contains("drop table")
            ||s.contains("truncate ")||s.contains("delete from");
    }
    public static String safeDbName(String siteId){
        String s=siteId==null?"site":siteId.toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9_]","_");
        if(s.isEmpty()||Character.isDigit(s.charAt(0))) s="site_"+s;
        return s.length()>48?s.substring(0,48):s;
    }

    public static List<String> deploymentPlan(Analysis a, boolean hasDomain,
                                              boolean hasQr){
        List<String> plan=new ArrayList<>();
        plan.add("1. 备份当前网站（中风险，执行前确认）");
        plan.add("2. 按分析设置 PHP 版本："
            +(a==null||a.phpRequired.isEmpty()?"8.3（默认）":a.phpRequired));
        if(a!=null&&a.dbKind.contains("MariaDB"))
            plan.add("3. 启动 MariaDB，创建独立数据库"
                +(a.sqlFiles.isEmpty()?"":"并导入 SQL（危险语句拦截）"));
        else if(a!=null&&a.dbKind.equals("SQLite"))
            plan.add("3. 检查 SQLite 数据库文件与读写");
        else plan.add("3. 检查数据库需求");
        plan.add("4. 启动网站并真实测试首页");
        plan.add("5. 开启公网通道"
            +(hasDomain?"并同步已配固定域名":"（未配固定域名先用免费网址，不伪造域名）"));
        plan.add(hasQr?"6. 收款诊断：绑定商城、同步收款码、检查监听"
                      :"6. 收款诊断：未上传收款码时只提示，不假装已接入");
        plan.add("7. 巡检与完成通知，给出可分享网址");
        return plan;
    }

    public static String domainDiagnosis(boolean fixedConfigured,boolean tunnelOn,
                                         boolean https){
        if(fixedConfigured&&tunnelOn)
            return "固定域名已配、公网通道已开"+(https?"、HTTPS 正常":"，HTTPS 待确认")
                +"。通道变化时自动同步，不伪报成功。";
        if(tunnelOn) return "公网免费网址可用；未配固定域名。免费域名通常需人工注册/验证，"
            +"管家不会伪造域名，可引导你填一次令牌后自动同步。";
        return "公网通道未开。先开启通道；固定域名需你提供域名或令牌后自动同步。";
    }
    public static String paymentDiagnosis(boolean hasQr,boolean listener,
                                          boolean notificationAccess){
        if(!hasQr) return "还没上传收款码。静态收款码只能展示/配合通知监听，"
            +"不是商户支付接口，没有官方回调。";
        if(!notificationAccess) return "已有收款码，但通知使用权未开，自动确认无法工作。";
        if(!listener) return "已有收款码、通知使用权已开，但监听未连，正在自愈/需检查电池与自启动。";
        return "收款码与监听已就绪。个人码靠到账通知匹配金额确认，"
            +"不是商户接口；真实商户支付需商户凭证与签名回调，由你在安全界面填写。";
    }
    public static List<String> opsFindings(AiDiagCore.Snapshot s){
        List<String> out=new ArrayList<>();
        if(s==null){ out.add("状态未读全"); return out; }
        if(!s.hasSite) out.add("还没有网站");
        if(s.hasSite&&!s.serverRunning) out.add("服务器未运行");
        if(!"ON".equals(s.tunnelState)) out.add("公网通道未连通");
        if(s.storageFreeMb>=0&&s.storageFreeMb<1024) out.add("剩余空间不足 1GB");
        if(s.payEnabled&&!s.payListenerConnected) out.add("收款监听未连");
        if(s.payManual>0) out.add("有 "+s.payManual+" 笔待人工处理");
        if(s.payFailed>0) out.add("有 "+s.payFailed+" 笔回调失败");
        if(s.historyAnomaly24h>0) out.add("近24小时异常 "+s.historyAnomaly24h+" 次");
        if(out.isEmpty()) out.add("巡检正常：网站、公网、收款与空间未发现问题");
        return out;
    }
    public static final String STATUS_ANALYSIS =
        "现状审查：已有 PHP/MariaDB/网站/隧道/收款/备份与一键开店链路，"
        +"AI 此前为只读诊断。V5.0 复用这些能力，新增向导、源码分析、"
        +"工具注册与风险审计、数据库自动部署、巡检设置；不执行任意命令，"
        +"不自动执行上传源码里的脚本，高风险操作不自动做。";
}
