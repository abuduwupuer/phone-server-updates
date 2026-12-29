package com.phoneserver.app.core;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * v2.6.6 beginner shop-opening guide: one question per screen,
 * professional copy, each step either auto-detected as done or
 * completed by one clear action, then straight to the next step.
 *
 * Pure logic only: step order, copy, auto-done rules from a Facts
 * snapshot, and (de)serialisation of progress so the guide can be
 * left and resumed. All copy must stay clear of
 * {@link EasyCore#BANNED_EASY_TERMS} (tests scan {@link #allCopy()}),
 * so e.g. a domain is called 网址名字 here.
 */
public final class GuideCore {

    private GuideCore() { }

    public enum Step {
        SOURCE("第 1 步 · 网站源码",
                "你有源码吗？",
                "有就上传源码 zip，APP 自动配好。没有就用内置的发卡商城模板，一键装好。",
                "有，上传源码 zip", "没有，用现成模板"),
        DOMAIN("第 2 步 · 网址名字",
                "你有自己的网址名字吗？",
                "就是 www.某某.com 那种。有就配固定网址；没有先用免费生成的网址，以后再配。",
                "有，去配固定网址", "没有，用免费网址"),
        START("第 3 步 · 启动网站",
                "启动网站",
                "点启动，网站开始运行。启动后才能让别人打开。",
                "启动网站", ""),
        SETUP_BATTERY("第 4 步 · 后台运行",
                "允许后台一直运行",
                "关掉电池优化，锁屏后网站也不会被系统停掉。",
                "去设置", ""),
        SETUP_NOTIFICATION("第 5 步 · 通知",
                "允许发通知",
                "有人付款、网址变化、服务器异常时，你能收到提醒。",
                "去设置", ""),
        SETUP_PAY_LISTENER("第 6 步 · 收款确认",
                "允许读取到账通知",
                "客人付款后，APP 读到微信 / 支付宝到账通知，订单自动确认发货。",
                "去开启", ""),
        SETUP_AUTOSTART("第 7 步 · 自启动",
                "允许开机后自己启动",
                "手机重启后服务器自动起来，网站不用你手动开。",
                "去设置", ""),
        SETUP_WAKE("第 8 步 · 保持联网",
                "让 Wi-Fi 一直连着",
                "锁屏不断网，别人随时能打开网站。",
                "去设置", ""),
        PUBLIC("第 9 步 · 对外打开",
                "让别人也能打开",
                "生成一个网址发给别人，不用连同一个 Wi-Fi 也能打开。",
                "生成网址", "复制网址"),
        ADMIN("第 10 步 · 网站后台",
                "进入网站后台",
                "后台里加商品、看订单。填一次账号密码，以后自动登录。",
                "进入网站后台", "填后台账号"),
        PAY_QR("第 11 步 · 收款",
                "你有收款码吗？",
                "有支付商户就去后台支付设置里配。没有就上传微信 / 支付宝个人收款码，自动同步到商城，客人扫码付款后自动发卡。",
                "上传个人收款码", "有商户，去后台配"),
        BACKUP("第 12 步 · 备份",
                "导出一份备份",
                "把整站备份存到手机或发给自己。以后换手机、重装，导入就全部回来。",
                "导出整站备份", ""),
        DONE("完成",
                "开店准备完成",
                "下面是当前状态。以后在工作台点「新手开店向导」可以随时再走一遍。",
                "完成，回到首页", "再走一遍");

        public final String kicker;
        public final String title;
        public final String body;
        public final String primary;
        public final String secondary;

        Step(String kicker, String title, String body,
             String primary, String secondary) {
            this.kicker = kicker;
            this.title = title;
            this.body = body;
            this.primary = primary;
            this.secondary = secondary;
        }

        /** The SetupCore item this step configures, or null. */
        public SetupCore.Item setupItem() {
            switch (this) {
                case SETUP_BATTERY: return SetupCore.Item.BATTERY;
                case SETUP_NOTIFICATION:
                    return SetupCore.Item.NOTIFICATION;
                case SETUP_PAY_LISTENER:
                    return SetupCore.Item.PAY_LISTENER;
                case SETUP_AUTOSTART: return SetupCore.Item.AUTOSTART;
                case SETUP_WAKE: return SetupCore.Item.WAKE_WIFI;
                default: return null;
            }
        }
    }

    public static final Step[] STEPS = Step.values();

    /** 3-second opening screen lines (professional, no jokes). */
    public static final String[] INTRO_LINES = {
            "新手开店向导",
            "共 12 步，每步只做一件事",
            "已完成的会自动跳过，中途退出下次接着走",
    };

    /** Snapshot of real state, fed by the Android layer. */
    public static final class Facts {
        public boolean hasSite;
        public boolean hasDomain;
        public boolean running;
        public boolean[] setupDone;
        public boolean publicOn;
        public boolean adminReady;
        public boolean hasQr;
        public boolean payEnabled;
        public boolean hasBackup;
    }

    /** True when real state already satisfies this step. */
    public static boolean autoDone(Step step, Facts f) {
        if (step == null || f == null) return false;
        switch (step) {
            case SOURCE: return f.hasSite;
            case DOMAIN: return f.hasDomain;
            case START: return f.running;
            case PUBLIC: return f.publicOn;
            case ADMIN: return f.adminReady;
            case PAY_QR: return f.hasQr && f.payEnabled;
            case BACKUP: return f.hasBackup;
            case DONE: return false;
            default:
                SetupCore.Item item = step.setupItem();
                return item != null
                        && SetupCore.isDone(f.setupDone, item);
        }
    }

    /** Progress that survives leaving the guide. */
    public static final class State {
        public int index;
        public final Set<Step> done = EnumSet.noneOf(Step.class);
        public final Set<Step> skipped = EnumSet.noneOf(Step.class);
        public boolean finished;

        public boolean isSettled(Step s, Facts f) {
            return done.contains(s) || skipped.contains(s)
                    || autoDone(s, f);
        }

        /** First step at/after {@code from} that still needs work;
            DONE when everything before it is settled. */
        public int nextUnsettled(int from, Facts f) {
            for (int i = Math.max(0, from); i < STEPS.length; i++) {
                if (STEPS[i] == Step.DONE) return i;
                if (!isSettled(STEPS[i], f)) return i;
            }
            return STEPS.length - 1;
        }

        /** Mark current step done and advance past settled steps. */
        public void completeCurrent(Facts f) {
            Step cur = STEPS[clamp(index)];
            if (cur != Step.DONE) {
                done.add(cur);
                skipped.remove(cur);
            }
            index = nextUnsettled(index + 1, f);
            if (STEPS[index] == Step.DONE) finished = true;
        }

        /** Skip current step and advance past settled steps. */
        public void skipCurrent(Facts f) {
            Step cur = STEPS[clamp(index)];
            if (cur != Step.DONE && !done.contains(cur)) {
                skipped.add(cur);
            }
            index = nextUnsettled(index + 1, f);
            if (STEPS[index] == Step.DONE) finished = true;
        }

        /** Go back one screen (settled steps are shown, not hidden,
            so the user can review or redo them). */
        public void back() {
            index = Math.max(0, clamp(index) - 1);
            finished = false;
        }

        public void restart() {
            index = 0;
            done.clear();
            skipped.clear();
            finished = false;
        }

        /** Settled count over the 12 work steps (DONE excluded). */
        public int settledCount(Facts f) {
            int n = 0;
            for (Step s : STEPS) {
                if (s != Step.DONE && isSettled(s, f)) n++;
            }
            return n;
        }

        public int workStepCount() { return STEPS.length - 1; }

        public String progressText(Facts f) {
            return "已完成 " + settledCount(f) + "/" + workStepCount()
                    + " 步";
        }

        // ---- persistence (plain strings for SharedPreferences) ----

        public String encodeDone() { return encode(done); }
        public String encodeSkipped() { return encode(skipped); }

        private static String encode(Set<Step> set) {
            StringBuilder sb = new StringBuilder();
            for (Step s : STEPS) {
                if (set.contains(s)) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(s.name());
                }
            }
            return sb.toString();
        }

        public static State decode(int index, String doneCsv,
                                   String skippedCsv, boolean finished) {
            State st = new State();
            st.index = clamp(index);
            decodeInto(doneCsv, st.done);
            decodeInto(skippedCsv, st.skipped);
            st.skipped.removeAll(st.done);
            st.finished = finished;
            return st;
        }

        private static void decodeInto(String csv, Set<Step> out) {
            if (csv == null || csv.isEmpty()) return;
            for (String part : csv.split(",")) {
                try {
                    Step s = Step.valueOf(part.trim());
                    if (s != Step.DONE) out.add(s);
                } catch (IllegalArgumentException ignored) { }
            }
        }
    }

    static int clamp(int index) {
        return Math.max(0, Math.min(STEPS.length - 1, index));
    }

    /** Summary lines for the completion screen. */
    public static List<String> summaryLines(Facts f, String publicUrl,
                                            String siteName) {
        List<String> out = new ArrayList<>();
        out.add("网站：" + (f != null && f.hasSite
                ? (siteName == null || siteName.isEmpty()
                        ? "已放好" : siteName)
                : "还没放进来"));
        out.add("运行：" + (f != null && f.running
                ? "正在运行" : "未启动"));
        out.add("网址：" + (publicUrl != null && !publicUrl.isEmpty()
                ? publicUrl : "还没生成，工作台点「让别人也能打开」"));
        out.add("后台：" + (f != null && f.adminReady
                ? "已填账号，可自动登录" : "还没填账号"));
        out.add("收款：" + (f != null && f.hasQr
                ? (f.payEnabled
                        ? "收款码已上传，自动确认已开"
                        : "收款码已上传，自动确认还没开")
                : "还没上传收款码"));
        out.add("备份：" + (f != null && f.hasBackup
                ? "已有自动备份" : "还没有备份，建议导出一份"));
        return out;
    }

    /** Every beginner-facing string here, for the banned-term scan. */
    public static List<String> allCopy() {
        List<String> out = new ArrayList<>();
        for (String s : INTRO_LINES) out.add(s);
        for (Step s : STEPS) {
            out.add(s.kicker);
            out.add(s.title);
            out.add(s.body);
            out.add(s.primary);
            out.add(s.secondary);
        }
        Facts f = new Facts();
        out.addAll(summaryLines(f, "", ""));
        f.hasSite = f.running = f.adminReady = f.hasQr = true;
        f.payEnabled = f.hasBackup = true;
        out.addAll(summaryLines(f, "https://example.com", "示例"));
        out.add(new State().progressText(f));
        out.add("新手开店向导");
        out.add("上一步");
        out.add("跳过这步");
        out.add("先退出，下次接着走");
        out.add("这一项已完成");
        out.add("配好了，下一题");
        out.add("我开好了");
        return out;
    }
}
