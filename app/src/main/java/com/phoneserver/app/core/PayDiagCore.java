package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v5.4.1 收款智能诊断 (pure logic).
 *
 * The old status said "收款正常" from switch + access +
 * connected alone, while no real arrival had ever been heard.
 * This class separates every link with real recorded data:
 * switch, notification access, listener really connected,
 * WeChat/Alipay notification heard, amount parsed, event saved,
 * sent to the bound site, order matched, callback done.
 *
 * Green only when critical links pass AND a real receipt was
 * parsed and confirmed. Connected but never heard a real
 * arrival is yellow "等待真实到账测试", never "正常".
 */
public final class PayDiagCore {

    private PayDiagCore() { }

    public enum Level { GREEN, YELLOW, RED }

    public enum CheckState {
        PASS("通过"), OFF("未开启"), NOT_TESTED("尚未测试"),
        NOT_DETECTED("未检测到"), FAIL("连接失败"),
        CONFIG_ERROR("配置错误"), MANUAL("需要人工确认");
        public final String label;
        CheckState(String label) { this.label = label; }
    }

    /** Real recorded state, filled by the Android layer. */
    public static final class Snapshot {
        public boolean enabled;
        public boolean access;
        public boolean connected;
        public boolean wechatInstalled;
        public boolean alipayInstalled;
        public long wechatHeardAt;
        public long alipayHeardAt;
        public long wechatParsedAt;
        public long alipayParsedAt;
        public long wechatParsedCents;
        public long alipayParsedCents;
        public String wechatFailReason = "";
        public String alipayFailReason = "";
        public boolean wechatQr;
        public boolean alipayQr;
        public boolean wechatQrReadable;
        public boolean alipayQrReadable;
        public boolean wechatQrSynced;
        public boolean alipayQrSynced;
        public String boundSiteName = "";
        public boolean boundSiteMissing;
        public boolean serverRunning;
        public boolean secretSet;
        public long testPassedAt;
        public int waiting;
        public int manual;
        public int failed;
        public int done;
        public int duplicates;
        public long lastArrivalAt;
        public long lastCallbackOkAt;

        public boolean anyQr() { return wechatQr || alipayQr; }
        public boolean anyParsed() {
            return wechatParsedAt > 0 || alipayParsedAt > 0;
        }
        public boolean anyHeard() {
            return wechatHeardAt > 0 || alipayHeardAt > 0;
        }
        /** Real receipt confirmed by the shop (not a test ping). */
        public boolean realConfirmed() {
            return done > 0 || lastCallbackOkAt > 0;
        }
    }

    public static final class Check {
        public final String title;
        public final CheckState state;
        public final String detail;
        public final String fix;
        Check(String title, CheckState state, String detail, String fix) {
            this.title = title; this.state = state;
            this.detail = detail; this.fix = fix;
        }
        public String line() {
            return state.label + " · " + title
                    + (detail.isEmpty() ? "" : "：" + detail)
                    + (fix.isEmpty() ? "" : "\n    怎么办：" + fix);
        }
    }

    public static Level level(Snapshot s) {
        if (s == null || !s.enabled || !s.access || !s.connected
                || !s.anyQr() || s.boundSiteName.isEmpty()
                || s.boundSiteMissing || !s.serverRunning) {
            return Level.RED;
        }
        if (s.failed > 0) return Level.YELLOW;
        if (!s.anyParsed() || !s.realConfirmed()) return Level.YELLOW;
        return Level.GREEN;
    }

    public static String levelLine(Snapshot s) {
        switch (level(s)) {
            case GREEN:
                return "绿色：收款真的可用。已收到真实到账并自动确认过订单。";
            case YELLOW:
                if (s != null && s.failed > 0) {
                    return "黄色：监听连上了，但有到账没成功通知网站，"
                            + "点一键检测看停在哪一步。";
                }
                return "黄色：监听已连接，但还没有收到真实到账测试。"
                        + "现在不能说收款正常，请用微信或支付宝测一笔小额到账。";
            default:
                return "红色：" + firstProblem(s)
                        + "。按下面卡片逐项修好。";
        }
    }

    public static String firstProblem(Snapshot s) {
        if (s == null) return "收款状态读不到";
        if (!s.enabled) return "收款开关还没打开";
        if (!s.access) return "还没允许 APP 读取到账通知";
        if (!s.connected) return "监听服务没有真实连接，听不到到账";
        if (!s.anyQr()) return "还没上传微信或支付宝收款码";
        if (s.boundSiteMissing) return "绑定的网站已经不在了";
        if (s.boundSiteName.isEmpty()) return "还没绑定商城网站";
        if (!s.serverRunning) return "网站还没启动";
        return "有关键项没通过";
    }

    /** The 14 one-tap checks, each from real state. */
    public static List<Check> checks(Snapshot s) {
        List<Check> out = new ArrayList<>();
        out.add(new Check("通知权限（通知使用权）",
                s.access ? CheckState.PASS : CheckState.OFF,
                s.access ? "已允许 APP 读取到账通知"
                        : "没允许，收了钱 APP 也不知道",
                s.access ? "" : "点自动修复，去系统设置打开「手机服务器」的通知使用权"));
        out.add(new Check("监听服务真实连接",
                s.connected ? CheckState.PASS : CheckState.FAIL,
                s.connected ? "系统已把到账通知交给 APP"
                        : "开关开着也不算，必须真实连上",
                s.connected ? "" : "点自动修复重新连接；还不行就检查后台限制和电池优化"));
        out.add(new Check("微信 APP 是否安装",
                s.wechatInstalled ? CheckState.PASS : CheckState.NOT_DETECTED,
                s.wechatInstalled ? "已安装" : "这台手机没装微信",
                s.wechatInstalled ? "" : "用微信收款要先在这台手机装微信并登录"));
        out.add(new Check("支付宝 APP 是否安装",
                s.alipayInstalled ? CheckState.PASS : CheckState.NOT_DETECTED,
                s.alipayInstalled ? "已安装" : "这台手机没装支付宝",
                s.alipayInstalled ? "" : "用支付宝收款要先在这台手机装支付宝并登录"));
        out.add(heardCheck("最近微信通知", s.wechatHeardAt,
                s.wechatParsedAt, "微信"));
        out.add(heardCheck("最近支付宝通知", s.alipayHeardAt,
                s.alipayParsedAt, "支付宝"));
        boolean parsed = s.anyParsed();
        String fail = !s.wechatFailReason.isEmpty()
                ? s.wechatFailReason : s.alipayFailReason;
        out.add(new Check("通知金额识别",
                parsed ? CheckState.PASS
                        : s.anyHeard() ? CheckState.NOT_DETECTED
                        : CheckState.NOT_TESTED,
                parsed ? "已成功读出到账金额"
                        : fail.isEmpty() ? "还没有真实到账可识别"
                        : "上次没识别成功：" + fail,
                parsed ? "" : "测一笔真实小额到账；普通聊天消息不算到账"));
        out.add(qrCheck("微信收款码文件", s.wechatQr,
                s.wechatQrReadable, s.wechatQrSynced));
        out.add(qrCheck("支付宝收款码文件", s.alipayQr,
                s.alipayQrReadable, s.alipayQrSynced));
        out.add(new Check("绑定网站",
                s.boundSiteMissing ? CheckState.CONFIG_ERROR
                        : s.boundSiteName.isEmpty() ? CheckState.OFF
                        : CheckState.PASS,
                s.boundSiteMissing ? "绑定的网站已删除"
                        : s.boundSiteName.isEmpty() ? "还没绑定商城"
                        : "已绑定：" + s.boundSiteName,
                s.boundSiteName.isEmpty() || s.boundSiteMissing
                        ? "在收款中心重新选择你的商城网站" : ""));
        out.add(new Check("收款回调接口",
                !s.serverRunning ? CheckState.FAIL
                        : s.testPassedAt > 0 || s.realConfirmed()
                        ? CheckState.PASS : CheckState.NOT_TESTED,
                !s.serverRunning ? "网站没启动，接口连不上"
                        : s.realConfirmed() ? "真实到账已成功通知网站"
                        : s.testPassedAt > 0 ? "测试回调通过过，还差真实到账"
                        : "还没测试过网站能不能收到到账消息",
                s.serverRunning && s.testPassedAt <= 0
                        && !s.realConfirmed()
                        ? "点测试回调；显示密钥不一致就把商城后台改成同一个密钥"
                        : ""));
        out.add(new Check("待发送到账队列",
                s.failed > 0 ? CheckState.FAIL
                        : s.waiting > 0 ? CheckState.MANUAL
                        : CheckState.PASS,
                s.failed > 0 ? s.failed + " 笔多次重试没连上网站"
                        : s.waiting > 0 ? s.waiting + " 笔正在自动重试"
                        : "没有积压的到账",
                s.failed > 0 ? "点自动修复重试；先确认网站正在运行" : ""));
        out.add(new Check("网站订单匹配",
                s.manual > 0 ? CheckState.MANUAL
                        : s.done > 0 ? CheckState.PASS
                        : CheckState.NOT_TESTED,
                s.manual > 0 ? s.manual + " 笔到账没匹配到订单，要人工看"
                        : s.done > 0 ? "已有到账成功匹配订单"
                        : "还没有真实订单匹配记录",
                s.manual > 0
                        ? "多半是付款金额尾数不对或订单过期，到待处理里选单确认"
                        : ""));
        out.add(new Check("订单处理状态",
                s.failed > 0 || s.manual > 0 ? CheckState.MANUAL
                        : s.done > 0 ? CheckState.PASS
                        : CheckState.NOT_TESTED,
                "已确认 " + s.done + " 笔，待人工 " + s.manual
                        + " 笔，回调失败 " + s.failed + " 笔",
                ""));
        return out;
    }

    private static Check heardCheck(String title, long heardAt,
                                    long parsedAt, String app) {
        if (parsedAt > 0) {
            return new Check(title, CheckState.PASS,
                    "收到过" + app + "到账通知并识别成功", "");
        }
        if (heardAt > 0) {
            return new Check(title, CheckState.NOT_DETECTED,
                    "听到过" + app + "通知，但还没听到到账通知",
                    "普通消息不算；请测一笔真实小额到账，并确认"
                            + app + "收款到账通知已打开");
        }
        return new Check(title, CheckState.NOT_TESTED,
                "还没听到" + app + "任何通知",
                "打开" + app + "收款到账通知，再测一笔小额到账");
    }

    private static Check qrCheck(String title, boolean has,
                                 boolean readable, boolean synced) {
        if (!has) {
            return new Check(title, CheckState.OFF, "还没上传",
                    "上传这个渠道的收款码；不用这个渠道可以不管");
        }
        if (!readable) {
            return new Check(title, CheckState.CONFIG_ERROR,
                    "图片读不出来", "重新上传一张清楚的收款码截图");
        }
        if (!synced) {
            return new Check(title, CheckState.FAIL,
                    "已上传，但还没同步到绑定网站",
                    "点自动修复重新同步；确认绑定网站选对了");
        }
        return new Check(title, CheckState.PASS,
                "已上传、能读取、已同步到网站", "");
    }

    /** Plain flow label: where this arrival is stuck. */
    public static String flowLabel(PayOutboxCore.Event e) {
        if (e == null) return "需要人工处理";
        switch (e.state) {
            case DONE:
                return e.confirmed ? "回调成功" : "匹配成功";
            case RESOLVED:
                return "匹配成功";
            case MANUAL:
                return "需要人工处理";
            case FAILED:
                return "需要人工处理";
            case SENDING:
                return "等待回调";
            case PENDING:
            default:
                return e.attempts > 0 ? "等待回调" : "到账已识别";
        }
    }

    public static String testGuide(String channel) {
        boolean wx = PayWatchCore.CHANNEL_WECHAT.equals(channel);
        String app = wx ? "微信" : "支付宝";
        return "测试" + app + "到账监听：\n"
                + "1. 先确认这台手机的" + app + "已打开收款到账通知。\n"
                + "2. 请别人或用另一台手机，扫你的" + app
                + "收款码付一笔真实小额（比如 0.01 元）。\n"
                + "3. 付完回来看这里：会显示有没有检测到通知、"
                + "识别金额和下一步结果。\n"
                + "没有收到通知时，先查" + app + "到账通知和手机系统通知权限，"
                + "再点一键检测。APP 不会伪造到账，也不会自动扣款。";
    }

    public static String fixGuide(String problem) {
        if ("wechat".equals(problem)) {
            return "没有检测到微信到账通知时：\n1. 打开微信\n"
                    + "2. 进入收款相关设置\n3. 开启收款到账通知\n"
                    + "4. 检查手机系统里微信的通知权限，不要静默\n"
                    + "5. 回到 Phone Server\n6. 点击重新检测";
        }
        if ("alipay".equals(problem)) {
            return "没有检测到支付宝到账通知时：\n1. 打开支付宝\n"
                    + "2. 进入收钱设置\n3. 开启收款到账通知\n"
                    + "4. 检查手机系统里支付宝的通知权限，不要静默\n"
                    + "5. 回到 Phone Server\n6. 点击重新检测";
        }
        if ("listener".equals(problem)) {
            return "监听服务没有连接时：\n1. 检查通知使用权是否允许\n"
                    + "2. 点自动修复重新连接\n3. 检查后台运行限制\n"
                    + "4. 检查电池优化设置";
        }
        return "网站连接失败时：\n1. 检查网站是否运行\n"
                + "2. 检查绑定网站是否选对\n3. 检查回调地址\n"
                + "4. 检查商户 ID 和密钥\n5. 检查网站收款接口";
    }

    public static List<String> allCopy() {
        List<String> out = new ArrayList<>();
        Snapshot empty = new Snapshot();
        Snapshot yellow = new Snapshot();
        yellow.enabled = yellow.access = yellow.connected = true;
        yellow.wechatQr = true;
        yellow.boundSiteName = "商城";
        yellow.serverRunning = true;
        Snapshot green = new Snapshot();
        green.enabled = green.access = green.connected = true;
        green.wechatQr = true;
        green.boundSiteName = "商城";
        green.serverRunning = true;
        green.wechatParsedAt = 1;
        green.done = 1;
        for (Snapshot s : new Snapshot[]{empty, yellow, green}) {
            out.add(levelLine(s));
            for (Check c : checks(s)) out.add(c.line());
        }
        out.add(testGuide("wechat"));
        out.add(testGuide("alipay"));
        out.add(fixGuide("wechat"));
        out.add(fixGuide("alipay"));
        out.add(fixGuide("listener"));
        out.add(fixGuide("site"));
        return out;
    }
}
