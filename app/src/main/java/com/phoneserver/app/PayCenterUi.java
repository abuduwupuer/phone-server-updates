package com.phoneserver.app;

import android.app.Activity;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.phoneserver.app.core.DashboardCore;
import com.phoneserver.app.core.PayAnalyticsCore;
import com.phoneserver.app.core.PayDiagCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.PayHealCore;
import com.phoneserver.app.core.EpayAccessCore;
import com.phoneserver.app.core.EpayCore;
import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.PayWatchCore;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * v4.1.3: payment page reorganised for beginners.
 *
 * Top to bottom, only what matters first: one plain sentence
 * saying whether payment works (with a fix button when it does
 * not), anything waiting for the user, then today's money as a
 * big number. Everything else folds away in plain groups:
 * 交易记录 / 开通检查 / 设置. No feature removed — filters,
 * trend, listener state, setup checks, log and the full
 * payment centre are all still here, one tap to unfold.
 * Numbers stay real: auto-confirmed only, 人工确认不计入，
 * and the trend still shows an empty state （不画假曲线）.
 */
public final class PayCenterUi {

    private final Activity activity;
    private TextView statusText;
    private Button fixBtn;
    private TextView pendingText;
    private Button pendingBtn;
    private TextView todayMoney;
    private TextView todayDetail;
    private LinearLayout trendBox;
    private LinearLayout listBox;
    private TextView listenerText;
    private TextView essentialText;
    private TextView epayText;
    private LinearLayout accessBox;
    private TextView accessTestText;
    private boolean accessOpen;
    private boolean showKey;
    private TextView logText;
    private TextView diagCardsText;
    private TextView diagResultText;
    private Button beginnerBtn;
    private LinearLayout advancedCard;
    private int filter = PayAnalyticsCore.FILTER_ALL;
    private String lastSig = "";
    private final java.util.List<Button> filterBtns =
            new java.util.ArrayList<>();

    public PayCenterUi(Activity activity) {
        this.activity = activity;
    }

    private int dp(int v) { return UiKit.dp(activity, v); }

    public void build(LinearLayout root) {
        // 1) One sentence: does payment work right now?
        LinearLayout statusCard = UiKit.card(activity, root, "收款状态");
        statusText = UiKit.label(activity, "", 17, true,
                UiKit.textPrimary(activity));
        statusText.setSingleLine(false);
        statusText.setPadding(0, dp(8), 0, 0);
        statusCard.addView(statusText);
        fixBtn = UiKit.bigButton(activity, "点这里修",
                UiKit.primaryFill(activity));
        fixBtn.setSingleLine(false);
        // v4.1.4: the button repairs by itself; system settings
        // only when automatic repair cannot fix it.
        fixBtn.setOnClickListener(v -> PayHeal.autoFix(activity,
                () -> { lastSig = ""; refresh(); }));
        statusCard.addView(fixBtn);
        UiKit.help(activity, statusCard, "pay-page",
                "顾客扫你的微信或支付宝收款码付款后，APP 看到到账通知，"
                        + "会自动通知商城确认订单、发卡，你不用手动点。"
                        + "连接断了 APP 会自己修复；上面有按钮时点一下，"
                        + "它自己开好，实在修不了才让你去系统设置。"
                        + "今天的钱只算自动确认的，你手动确认的不算进来。");


        // v5.4.1: smart diagnosis - four plain cards, one-tap
        // 14 checks, WeChat/Alipay real-arrival tests, beginner
        // mode. Status above comes from the same real snapshot.
        LinearLayout diagCard = UiKit.card(activity, root,
                "收款智能诊断");
        beginnerBtn = UiKit.smallButton(activity, "");
        beginnerBtn.setSingleLine(false);
        beginnerBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        beginnerBtn.setOnClickListener(v -> {
            PayWatch.setBeginnerMode(activity,
                    !PayWatch.beginnerMode(activity));
            lastSig = "";
            refresh();
        });
        diagCard.addView(beginnerBtn);
        diagCardsText = UiKit.label(activity, "", 14, false,
                UiKit.textPrimary(activity));
        diagCardsText.setSingleLine(false);
        diagCardsText.setPadding(0, dp(8), 0, 0);
        diagCard.addView(diagCardsText);
        Button detectBtn = UiKit.bigButton(activity,
                "一键检测收款系统", UiKit.primaryFill(activity));
        detectBtn.setSingleLine(false);
        detectBtn.setOnClickListener(v -> runDiag());
        diagCard.addView(detectBtn);
        LinearLayout testRow = UiKit.row(activity);
        Button wxTest = UiKit.smallButton(activity,
                "测试微信到账监听");
        wxTest.setSingleLine(false);
        wxTest.setOnClickListener(v -> showChannelTest("wechat"));
        testRow.addView(wxTest);
        Button aliTest = UiKit.smallButton(activity,
                "测试支付宝到账监听");
        aliTest.setSingleLine(false);
        aliTest.setOnClickListener(v -> showChannelTest("alipay"));
        testRow.addView(aliTest);
        diagCard.addView(testRow);
        Button autoRepairBtn = UiKit.smallButton(activity,
                "自动修复（重连监听 / 重试到账 / 同步收款码）");
        autoRepairBtn.setSingleLine(false);
        autoRepairBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        autoRepairBtn.setOnClickListener(v -> autoRepair());
        diagCard.addView(autoRepairBtn);
        diagResultText = UiKit.label(activity, "", 13.5f, false,
                UiKit.textPrimary(activity));
        diagResultText.setSingleLine(false);
        diagResultText.setTextIsSelectable(true);
        diagResultText.setPadding(0, dp(8), 0, 0);
        diagResultText.setVisibility(View.GONE);
        diagCard.addView(diagResultText);

        // v5.2.0: two-step setup + 易支付 parameters to copy
        // into the shop backend's 支付通道 page.
        LinearLayout epayCard = UiKit.card(activity, root,
                "收款一体化：上传收款码就行");
        epayText = UiKit.label(activity, "", 14.5f, false,
                UiKit.textPrimary(activity));
        epayText.setSingleLine(false);
        epayText.setPadding(0, dp(8), 0, 0);
        epayCard.addView(epayText);
        Button step1Btn = UiKit.smallButton(activity,
                "第一步：开通到账通知检测");
        step1Btn.setSingleLine(false);
        step1Btn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        step1Btn.setOnClickListener(v -> PayHeal.autoFix(activity,
                () -> { lastSig = ""; refresh(); }));
        epayCard.addView(step1Btn);
        Button step2Btn = UiKit.smallButton(activity,
                "第二步：上传微信 / 支付宝收款码");
        step2Btn.setSingleLine(false);
        step2Btn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        step2Btn.setOnClickListener(v -> PayWatchUi.show(activity));
        epayCard.addView(step2Btn);
        TextView epayHint = UiKit.label(activity,
                "上传收款码后 APP 自动绑定网站、自动填好支付通道，"
                        + "不用你复制参数。顾客点充值/付款，直接出现"
                        + "你的收款码照片，扫码付完自动确认。"
                        + "下面复制参数只是备用，一般用不上。",
                13.5f, false, UiKit.textMuted(activity));
        epayHint.setSingleLine(false);
        epayHint.setPadding(0, dp(8), 0, 0);
        epayCard.addView(epayHint);
        // v5.4.0: generate the two channels' access material
        // to copy into the shop backend, with real tests.
        Button genBtn = UiKit.bigButton(activity,
                "生成网站支付接入资料", UiKit.primaryFill(activity));
        genBtn.setSingleLine(false);
        genBtn.setOnClickListener(v -> {
            accessOpen = !accessOpen;
            accessBox.setVisibility(accessOpen
                    ? View.VISIBLE : View.GONE);
            if (accessOpen) renderAccess();
        });
        epayCard.addView(genBtn);
        accessBox = new LinearLayout(activity);
        accessBox.setOrientation(LinearLayout.VERTICAL);
        accessBox.setVisibility(View.GONE);
        epayCard.addView(accessBox);
        accessTestText = UiKit.label(activity, "", 13.5f, false,
                UiKit.textPrimary(activity));
        accessTestText.setSingleLine(false);
        accessTestText.setTextIsSelectable(true);
        accessTestText.setPadding(0, dp(8), 0, 0);
        accessTestText.setVisibility(View.GONE);
        epayCard.addView(accessTestText);

        // 2) Anything waiting for the user, before the numbers.
        LinearLayout pendingCard = UiKit.card(activity, root,
                "要你处理的事");
        pendingText = UiKit.label(activity, "", 15, false,
                UiKit.textPrimary(activity));
        pendingText.setSingleLine(false);
        pendingText.setPadding(0, dp(8), 0, 0);
        pendingCard.addView(pendingText);
        pendingBtn = UiKit.smallButton(activity, "去处理");
        pendingBtn.setSingleLine(false);
        pendingBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        pendingBtn.setOnClickListener(v -> PayWatchUi.show(activity));
        pendingCard.addView(pendingBtn);

        // 3) Today's money, big.
        LinearLayout todayCard = UiKit.card(activity, root, "今天收到");
        todayMoney = UiKit.label(activity, "¥0.00", 34, true,
                UiKit.textPrimary(activity));
        todayMoney.setSingleLine(false);
        todayMoney.setPadding(0, dp(6), 0, 0);
        todayCard.addView(todayMoney);
        todayDetail = UiKit.label(activity, "", 14, false,
                UiKit.textMuted(activity));
        todayDetail.setSingleLine(false);
        todayDetail.setPadding(0, dp(4), 0, 0);
        todayCard.addView(todayDetail);

        // 4) The rest folds away, plain group names.
        LinearLayout tradeBody = foldGroup(root, "交易记录", "pay-fold-trade");
        for (int rowI = 0; rowI < 2; rowI++) {
            LinearLayout line = UiKit.row(activity);
            int from = rowI * 3;
            int to = Math.min(from + 3,
                    PayAnalyticsCore.PLAIN_FILTER_LABELS.length);
            for (int i = from; i < to; i++) {
                final int f = i;
                Button b = UiKit.smallButton(activity,
                        PayAnalyticsCore.PLAIN_FILTER_LABELS[i]);
                b.setSingleLine(false);
                b.setOnClickListener(v -> {
                    filter = f;
                    restyleFilters();
                    refresh();
                });
                filterBtns.add(b);
                line.addView(b);
            }
            tradeBody.addView(line);
        }
        listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        tradeBody.addView(listBox);
        TextView trendTitle = UiKit.label(activity, "近7天每天收到多少",
                14, true, UiKit.textPrimary(activity));
        trendTitle.setSingleLine(false);
        trendTitle.setPadding(0, dp(14), 0, 0);
        tradeBody.addView(trendTitle);
        trendBox = new LinearLayout(activity);
        trendBox.setOrientation(LinearLayout.VERTICAL);
        tradeBody.addView(trendBox);
        restyleFilters();

        // v4.1.4: one-tap setup — only the steps nobody can do
        // for the user; switch/binding/secret/sync are automatic.
        LinearLayout checkBody = foldGroup(root, "一键开通",
                "pay-fold-check");
        essentialText = UiKit.label(activity, "", 14, false,
                UiKit.textPrimary(activity));
        essentialText.setSingleLine(false);
        essentialText.setPadding(0, dp(8), 0, 0);
        checkBody.addView(essentialText);
        Button setupBtn = UiKit.smallButton(activity,
                "一键开通 / 自动修复");
        setupBtn.setSingleLine(false);
        setupBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setupBtn.setOnClickListener(v -> PayHeal.autoFix(activity,
                () -> { lastSig = ""; refresh(); }));
        checkBody.addView(setupBtn);
        Button uploadBtn = UiKit.smallButton(activity,
                "上传收款码");
        uploadBtn.setSingleLine(false);
        uploadBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        uploadBtn.setOnClickListener(v -> PayWatchUi.show(activity));
        checkBody.addView(uploadBtn);

        LinearLayout setBody = foldGroup(root, "高级设置",
                "pay-fold-advanced");
        advancedCard = (LinearLayout) setBody.getParent();
        TextView setHint = UiKit.label(activity,
                "以前的详细说明和复杂设置都收在这里，一般不用动。"
                        + "绑定商城、密钥、手动确认都在收款中心里。",
                13.5f, false, UiKit.textMuted(activity));
        setHint.setSingleLine(false);
        setHint.setPadding(0, dp(8), 0, 0);
        setBody.addView(setHint);
        Button centreBtn = UiKit.smallButton(activity, "打开收款中心");
        centreBtn.setSingleLine(false);
        centreBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        centreBtn.setOnClickListener(v -> PayWatchUi.show(activity));
        setBody.addView(centreBtn);
        listenerText = UiKit.label(activity, "", 14, false,
                UiKit.textPrimary(activity));
        listenerText.setSingleLine(false);
        listenerText.setPadding(0, dp(8), 0, 0);
        setBody.addView(listenerText);
        TextView logTitle = UiKit.label(activity, "最近的记录",
                14, true, UiKit.textPrimary(activity));
        logTitle.setSingleLine(false);
        logTitle.setPadding(0, dp(14), 0, 0);
        setBody.addView(logTitle);
        logText = UiKit.label(activity, "", 13, false,
                UiKit.textMuted(activity));
        logText.setSingleLine(false);
        logText.setTextIsSelectable(true);
        logText.setPadding(0, dp(8), 0, 0);
        setBody.addView(logText);

        refresh();
    }

    /** Collapsed-by-default group; open state remembered. */
    private LinearLayout foldGroup(LinearLayout root, String title,
            String prefKey) {
        LinearLayout card = UiKit.card(activity, root, "");
        boolean open = activity.getSharedPreferences("pay_ui",
                Context.MODE_PRIVATE).getBoolean(prefKey, false);
        Button head = UiKit.smallButton(activity,
                (open ? "▾ " : "▸ ") + title);
        head.setSingleLine(false);
        head.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        head.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(head);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(open ? View.VISIBLE : View.GONE);
        card.addView(body);
        head.setOnClickListener(v -> {
            boolean now = body.getVisibility() != View.VISIBLE;
            body.setVisibility(now ? View.VISIBLE : View.GONE);
            head.setText((now ? "▾ " : "▸ ") + title);
            activity.getSharedPreferences("pay_ui",
                    Context.MODE_PRIVATE).edit()
                    .putBoolean(prefKey, now).apply();
        });
        return body;
    }

    private void restyleFilters() {
        for (int i = 0; i < filterBtns.size(); i++) {
            UiKit.setChipSelected(activity, filterBtns.get(i),
                    i == filter);
        }
    }

    public void refresh() {
        if (statusText == null) return;
        try {
            PayQrCore.Today today = PayWatch.todaySummary(activity);
            PayOutboxCore.Stats stats = PayWatch.payStats(activity);
            List<PayOutboxCore.Event> events =
                    PayWatch.outboxEvents(activity);
            boolean enabled = PayWatch.enabled(activity);
            boolean access = PayWatch.notificationAccessGranted(
                    activity);
            boolean connected = PayWatch.listenerConnected();
            boolean healing = PayHeal.healing(activity);
            boolean exhausted = PayHeal.exhausted(activity);
            // Signature gate: the 5s ticker must not rebuild the
            // list under the user's finger when nothing changed.
            StringBuilder sig = new StringBuilder()
                    .append(filter).append('|').append(today.cents)
                    .append('|').append(today.count).append('|')
                    .append(stats.waiting).append('|')
                    .append(stats.manual).append('|')
                    .append(stats.failed).append('|')
                    .append(enabled).append(access).append(connected)
                    .append(healing).append(exhausted)
                    .append(PayHealCore.remainingEssentialSteps(
                            PaySetupCheck.doneStates(activity),
                            PaySetupCheck.skippedStates(activity))
                            .size())
                    .append('|').append(PayWatch.records(activity).size())
                    .append(PayWatch.hasQr(activity, "wechat"))
                    .append(PayWatch.hasQr(activity, "alipay"))
                    .append(PayWatch.beginnerMode(activity))
                    .append(PayWatch.diagSnapshot(activity)
                            .wechatHeardAt)
                    .append(PayWatch.diagSnapshot(activity)
                            .alipayHeardAt)
                    .append(PayWatch.diagSnapshot(activity)
                            .wechatParsedAt)
                    .append(PayWatch.diagSnapshot(activity)
                            .alipayParsedAt);
            for (PayOutboxCore.Event e : events) {
                sig.append('|').append(e.id).append(e.state);
            }
            if (sig.toString().equals(lastSig)) return;
            lastSig = sig.toString();

            PayDiagCore.Snapshot snap =
                    PayWatch.diagSnapshot(activity);
            PayDiagCore.Level level = PayDiagCore.level(snap);
            UiKit.setTextIfChanged(statusText,
                    PayDiagCore.levelLine(snap));
            UiKit.setTextColorIfChanged(statusText,
                    level == PayDiagCore.Level.GREEN
                            ? UiKit.success(activity)
                            : level == PayDiagCore.Level.YELLOW
                            ? UiKit.warning(activity)
                            : UiKit.danger(activity));
            renderDiagCards(snap);
            String fix = PayHealCore.fixLabel(enabled, access,
                    connected, healing, exhausted);
            fixBtn.setVisibility(fix.isEmpty()
                    ? View.GONE : View.VISIBLE);
            if (!fix.isEmpty()) UiKit.setTextIfChanged(fixBtn, fix);

            String pending = PayAnalyticsCore.plainPendingLine(
                    stats.waiting, stats.manual, stats.failed);
            UiKit.setTextIfChanged(pendingText, pending.isEmpty()
                    ? "没有要你处理的事，放心。"
                    : pending + "。到账记录不会丢。");
            pendingBtn.setVisibility(stats.anomaly() == 0
                    ? View.GONE : View.VISIBLE);

            UiKit.setTextIfChanged(todayMoney,
                    DashboardCore.formatMoneyCents(today.cents));
            String split = today.channelSplitComplete()
                    || today.count == 0
                    ? "微信 " + DashboardCore.formatMoneyCents(
                            today.wechatCents)
                            + " · " + today.wechatCount + " 笔"
                            + "　支付宝 "
                            + DashboardCore.formatMoneyCents(
                                    today.alipayCents)
                            + " · " + today.alipayCount + " 笔"
                    : "微信 / 支付宝分开的数暂时看不到";
            UiKit.setTextIfChanged(todayDetail,
                    "今天自动确认 " + today.count + " 笔"
                            + "（人工确认不计入）\n" + split);
            if (accessOpen) renderAccess();
            renderTrend(events);
            renderList(events);
            renderState();
            renderLog();
        } catch (Exception e) {
            UiKit.setTextIfChanged(statusText,
                    "收款情况暂时看不到，稍后再打开。");
            fixBtn.setVisibility(View.GONE);
        }
    }

    private void renderTrend(List<PayOutboxCore.Event> events) {
        trendBox.removeAllViews();
        List<PayAnalyticsCore.DayBucket> buckets =
                PayAnalyticsCore.dailyTrend(events, 7,
                        System.currentTimeMillis(),
                        TimeZone.getDefault());
        if (buckets.isEmpty()) {
            TextView tv = UiKit.label(activity,
                    "暂无自动确认的收款数据，有到账后这里会显示"
                            + "真实趋势（不画假曲线）。",
                    13.5f, false, UiKit.textMuted(activity));
            tv.setSingleLine(false);
            tv.setPadding(0, dp(8), 0, 0);
            trendBox.addView(tv);
            return;
        }
        long max = Math.max(1, PayAnalyticsCore.maxCents(buckets));
        LinearLayout bars = new LinearLayout(activity);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        bars.setGravity(Gravity.BOTTOM);
        bars.setPadding(0, dp(12), 0, 0);
        for (PayAnalyticsCore.DayBucket b : buckets) {
            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView amount = UiKit.label(activity,
                    b.count == 0 ? "—"
                            : DashboardCore.formatMoneyCents(b.cents),
                    10.5f, false, UiKit.textMuted(activity));
            amount.setGravity(Gravity.CENTER);
            amount.setSingleLine(false);
            col.addView(amount);
            View bar = new View(activity);
            int h = b.cents <= 0 ? dp(3)
                    : dp(8) + (int) (dp(56) * b.cents / max);
            LinearLayout.LayoutParams barLp =
                    new LinearLayout.LayoutParams(dp(18), h);
            barLp.topMargin = dp(4);
            bar.setLayoutParams(barLp);
            bar.setBackground(UiKit.gradient(
                    UiKit.accentGradient(activity), dp(6)));
            col.addView(bar);
            TextView day = UiKit.label(activity,
                    b.label + "\n" + b.count + "笔", 10.5f, false,
                    UiKit.textMuted(activity));
            day.setGravity(Gravity.CENTER);
            day.setSingleLine(false);
            day.setPadding(0, dp(4), 0, 0);
            col.addView(day);
            bars.addView(col);
        }
        trendBox.addView(bars);
        TextView note = UiKit.label(activity,
                "只算自动确认的，你手动确认的不算进来。",
                11.5f, false, UiKit.textMuted(activity));
        note.setSingleLine(false);
        note.setPadding(0, dp(6), 0, 0);
        trendBox.addView(note);
    }

    private void renderList(List<PayOutboxCore.Event> events) {
        listBox.removeAllViews();
        List<PayOutboxCore.Event> shown =
                PayAnalyticsCore.filter(events, filter);
        if (shown.isEmpty()) {
            TextView tv = UiKit.label(activity,
                    "这里还没有记录。", 13.5f, false,
                    UiKit.textMuted(activity));
            tv.setSingleLine(false);
            tv.setPadding(0, dp(8), 0, 0);
            listBox.addView(tv);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm",
                Locale.ROOT);
        int cap = Math.min(shown.size(), 50);
        for (int i = 0; i < cap; i++) {
            PayOutboxCore.Event e = shown.get(i);
            long at = e.notifyTimeMs > 0 ? e.notifyTimeMs
                    : e.createdAtMs;
            StringBuilder sb = new StringBuilder();
            sb.append(e.channelLabel()).append(" ¥")
                    .append(e.amountYuan()).append(" · ")
                    .append(PayAnalyticsCore.plainStateLabel(e))
                    .append(" · ")
                    .append(PayDiagCore.flowLabel(e));
            if (at > 0) {
                sb.append("\n").append(fmt.format(new Date(at)));
            }
            if (e.orderNo != null && !e.orderNo.isEmpty()) {
                sb.append(" · 订单 ").append(e.orderNo);
            }
            if (e.message != null && !e.message.isEmpty()) {
                sb.append("\n").append(e.message);
            }
            TextView tv = UiKit.label(activity, sb.toString(),
                    13.5f, false, UiKit.textPrimary(activity));
            tv.setSingleLine(false);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(12), dp(10), dp(12), dp(10));
            tv.setBackground(UiKit.glass(activity, 14));
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            tv.setLayoutParams(lp);
            tv.setClickable(true);
            tv.setFocusable(true);
            tv.setOnClickListener(v -> PayWatchUi.show(activity));
            UiKit.pressable(tv);
            listBox.addView(tv);
        }
        if (shown.size() > cap) {
            TextView more = UiKit.label(activity,
                    "只显示最近 " + cap + " 笔，全部记录点开「高级设置」里的收款中心看。",
                    12, false, UiKit.textMuted(activity));
            more.setSingleLine(false);
            more.setPadding(0, dp(8), 0, 0);
            listBox.addView(more);
        }
    }

    private void renderState() {
        boolean enabled = PayWatch.enabled(activity);
        boolean access = PayWatch.notificationAccessGranted(
                activity);
        boolean connected = PayWatch.listenerConnected();
        StringBuilder sb = new StringBuilder();
        sb.append(enabled ? "✓ 收款开关：开着" : "✗ 收款开关：没打开")
                .append("\n").append(access
                        ? "✓ 到账通知：允许看了"
                        : "✗ 到账通知：还没允许，收了钱 APP 不知道")
                .append("\n").append(connected
                        ? "✓ 收款连接：连上了"
                        : "✗ 收款连接：没连上，听不到到账");
        String heartbeat = PayWatch.listenerHeartbeatLine();
        if (heartbeat != null && !heartbeat.isEmpty()) {
            sb.append("\n").append(heartbeat);
        }
        sb.append("\n收款码和商城：").append(PayWatchUi.summary(activity));
        String healLine = PayHeal.lastLine(activity);
        if (!healLine.isEmpty()) {
            sb.append("\n最近自动修复：").append(healLine);
        }
        UiKit.setTextIfChanged(listenerText, sb.toString());
        java.util.List<PayHealCore.Step> steps =
                PayHealCore.remainingEssentialSteps(
                        PaySetupCheck.doneStates(activity),
                        PaySetupCheck.skippedStates(activity));
        StringBuilder es = new StringBuilder(
                PayHealCore.essentialTitle(steps));
        for (int i = 0; i < steps.size(); i++) {
            es.append("\n").append(i + 1).append(". ")
                    .append(steps.get(i).label);
        }
        PayAuto.runAsync(activity);
        if (epayText != null) {
            boolean step1 = PayWatch.enabled(activity)
                    && PayWatch.notificationAccessGranted(activity)
                    && PayWatch.listenerConnected();
            boolean wx = PayWatch.hasQr(activity,
                    PayWatchCore.CHANNEL_WECHAT);
            boolean ali = PayWatch.hasQr(activity,
                    PayWatchCore.CHANNEL_ALIPAY);
            UiKit.setTextIfChanged(epayText,
                    EpayCore.stepLine(step1,
                            "第一步 开通到账通知检测"
                                    + (step1 ? "（已开通）"
                                            : "（点下面按钮开通）"))
                    + "\n" + EpayCore.stepLine(wx || ali,
                            "第二步 上传收款码（微信"
                                    + (wx ? "已传" : "未传") + " · 支付宝"
                                    + (ali ? "已传" : "未传") + "）")
                    + "\n驱动：易支付(彩虹)"
                    + "\nAPI地址：" + (PayEpay.publicApiBase(activity)
                            .isEmpty()
                            ? "还没有公网地址，先启动服务器打开外网"
                            : PayEpay.publicApiBase(activity))
                    + "\n商户ID：" + PayEpay.pid(activity)
                    + "\n商户密钥：生成接入资料后复制（别发给别人）"
                    + "\n" + PayAuto.lastLine());
        }
        if (essentialText != null) {
            UiKit.setTextIfChanged(essentialText, es.toString());
        }
    }


    /** v5.4.0: two independent channel material sections. */
    private void renderAccess() {
        if (accessBox == null) return;
        accessBox.removeAllViews();
        String api = PayEpay.publicApiBase(activity);
        if (api.isEmpty()) {
            TextView tv = UiKit.label(activity,
                    EpayAccessCore.NO_PUBLIC, 14, false,
                    UiKit.warning(activity));
            tv.setSingleLine(false);
            tv.setPadding(0, dp(8), 0, 0);
            accessBox.addView(tv);
            Button recheck = UiKit.smallButton(activity,
                    "重新检测连接");
            recheck.setSingleLine(false);
            recheck.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            recheck.setOnClickListener(v -> renderAccess());
            accessBox.addView(recheck);
            addTutorialButton(accessBox);
            return;
        }
        String pid = PayEpay.pid(activity);
        String key = PayEpay.key(activity);
        for (String type : new String[]{EpayCore.TYPE_WXPAY,
                EpayCore.TYPE_ALIPAY}) {
            TextView tv = UiKit.label(activity,
                    EpayAccessCore.materialsText(type, api, pid, key,
                            showKey),
                    14, false, UiKit.textPrimary(activity));
            tv.setSingleLine(false);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(12), dp(10), dp(12), dp(10));
            tv.setBackground(UiKit.glass(activity, 14));
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(10);
            tv.setLayoutParams(lp);
            accessBox.addView(tv);
            Button copyAll = UiKit.bigButton(activity,
                    "一键复制全部资料（" + (EpayCore.TYPE_WXPAY
                            .equals(type) ? "微信" : "支付宝") + "）",
                    UiKit.primaryFill(activity));
            copyAll.setSingleLine(false);
            copyAll.setOnClickListener(v -> {
                UiKit.copyText(activity, "接入资料",
                        EpayAccessCore.materialsText(type, api, pid,
                                key, true));
                UiKit.toast(activity,
                        "已复制，去网站后台添加通道对照填写");
            });
            accessBox.addView(copyAll);
            String[][] fields = {
                    {"复制名称", "name"}, {"复制驱动", "driver"},
                    {"复制API地址", "api"}, {"复制商户ID", "pid"},
                    {"复制商户密钥", "key"},
                    {"复制支付类型 " + type, "type"}};
            for (int rowI = 0; rowI < 2; rowI++) {
                LinearLayout row = UiKit.row(activity);
                for (int i = rowI * 3; i < rowI * 3 + 3; i++) {
                    String[] f = fields[i];
                    Button b = UiKit.smallButton(activity, f[0]);
                    b.setSingleLine(false);
                    b.setOnClickListener(v -> {
                        UiKit.copyText(activity, f[0],
                                EpayAccessCore.fieldValue(f[1], type,
                                        api, pid, key));
                        UiKit.toast(activity, "已复制：" + f[0]);
                    });
                    row.addView(b);
                }
                accessBox.addView(row);
            }
        }
        Button keyBtn = UiKit.smallButton(activity,
                showKey ? "隐藏商户密钥" : "显示商户密钥");
        keyBtn.setSingleLine(false);
        keyBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        keyBtn.setOnClickListener(v -> {
            showKey = !showKey;
            renderAccess();
        });
        accessBox.addView(keyBtn);
        TextView testTitle = UiKit.label(activity, "接入测试",
                15, true, UiKit.textPrimary(activity));
        testTitle.setSingleLine(false);
        testTitle.setPadding(0, dp(14), 0, 0);
        accessBox.addView(testTitle);
        String[][] tests = {
                {"测试 API 连接", "api"},
                {"测试商户身份", "identity"},
                {"测试签名", "sign"},
                {"测试微信通道", "wxpay"},
                {"测试支付宝通道", "alipay"},
                {"测试订单下单", "order"},
                {"测试回调", "callback"},
                {"全部测试", "all"}};
        for (int rowI = 0; rowI < 4; rowI++) {
            LinearLayout row = UiKit.row(activity);
            for (int i = rowI * 2; i < rowI * 2 + 2; i++) {
                String[] t = tests[i];
                Button b = UiKit.smallButton(activity, t[0]);
                b.setSingleLine(false);
                b.setOnClickListener(v -> runAccessTest(t[1]));
                row.addView(b);
            }
            accessBox.addView(row);
        }
        Button recheck = UiKit.smallButton(activity, "重新检测连接");
        recheck.setSingleLine(false);
        recheck.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        recheck.setOnClickListener(v -> {
            renderAccess();
            runAccessTest("api");
        });
        accessBox.addView(recheck);
        addTutorialButton(accessBox);
    }

    private void addTutorialButton(LinearLayout parent) {
        Button b = UiKit.smallButton(activity, "查看接入教程");
        b.setSingleLine(false);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        b.setOnClickListener(v -> new android.app.AlertDialog
                .Builder(activity)
                .setTitle("网站支付接入教程")
                .setMessage(EpayAccessCore.tutorialText())
                .setPositiveButton("知道了", null)
                .show());
        parent.addView(b);
    }

    private void runAccessTest(String which) {
        accessTestText.setVisibility(View.VISIBLE);
        accessTestText.setText("正在测试…（真实请求公网接口）");
        PayEpayAccess.runAsync(activity, which, text ->
                activity.runOnUiThread(() -> {
                    accessTestText.setVisibility(View.VISIBLE);
                    accessTestText.setText(text);
                }));
    }


    private String timeText(long at) {
        if (at <= 0) return "还没有";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
                .format(new Date(at));
    }

    private String yn(boolean v) { return v ? "是" : "否"; }

    private void renderDiagCards(PayDiagCore.Snapshot s) {
        if (diagCardsText == null) return;
        boolean beginner = PayWatch.beginnerMode(activity);
        UiKit.setTextIfChanged(beginnerBtn, beginner
                ? "新手模式：开着（只说人话，点这里切高级模式）"
                : "新手模式：关着（高级模式，点这里切新手模式）");
        if (advancedCard != null) {
            advancedCard.setVisibility(beginner
                    ? View.GONE : View.VISIBLE);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("【手机监听】\n")
                .append("通知权限：").append(s.access ? "已允许" : "未开启")
                .append("\n收款开关：").append(s.enabled ? "开着" : "没打开")
                .append("\n监听服务：").append(s.connected
                        ? "真实连接" : "没有连接")
                .append("\n最近微信通知：").append(timeText(s.wechatHeardAt))
                .append(s.wechatParsedAt > 0
                        ? "，已识别到账 ¥" + PayWatchCore.formatCents(
                                s.wechatParsedCents) : "，还没识别到到账")
                .append("\n最近支付宝通知：")
                .append(timeText(s.alipayHeardAt))
                .append(s.alipayParsedAt > 0
                        ? "，已识别到账 ¥" + PayWatchCore.formatCents(
                                s.alipayParsedCents) : "，还没识别到到账");
        if (!s.wechatFailReason.isEmpty()) {
            sb.append("\n微信上次没识别原因：")
                    .append(s.wechatFailReason);
        }
        if (!s.alipayFailReason.isEmpty()) {
            sb.append("\n支付宝上次没识别原因：")
                    .append(s.alipayFailReason);
        }
        sb.append("\n\n【收款码】\n")
                .append("微信收款码：").append(s.wechatQr
                        ? "已上传" : "未上传")
                .append("，同步到网站：").append(yn(s.wechatQrSynced))
                .append("\n支付宝收款码：").append(s.alipayQr
                        ? "已上传" : "未上传")
                .append("，同步到网站：").append(yn(s.alipayQrSynced))
                .append("\n\n【网站连接】\n")
                .append("绑定网站：").append(s.boundSiteName.isEmpty()
                        ? "还没绑定" : s.boundSiteName)
                .append("\n网站运行：").append(s.serverRunning
                        ? "正在运行" : "没启动")
                .append("\n收款接口：").append(s.realConfirmed()
                        ? "真实到账已通知成功"
                        : s.testPassedAt > 0 ? "测试回调通过过"
                        : "还没测试通过")
                .append("\n商户密钥：").append(s.secretSet
                        ? "已生成（不显示）" : "还没生成")
                .append("\n最后成功通信：")
                .append(timeText(Math.max(s.testPassedAt,
                        s.lastCallbackOkAt)))
                .append("\n\n【订单处理】\n")
                .append("已检测到账：").append(s.done + s.manual
                        + s.failed + s.waiting).append(" 笔")
                .append("\n已成功匹配订单：").append(s.done)
                .append(" 笔")
                .append("\n待人工处理：").append(s.manual).append(" 笔")
                .append("\n回调失败：").append(s.failed).append(" 笔")
                .append("\n重复通知已去重：").append(s.duplicates)
                .append(" 次")
                .append("\n最近一次到账：")
                .append(timeText(s.lastArrivalAt));
        UiKit.setTextIfChanged(diagCardsText, sb.toString());
    }

    private void runDiag() {
        // Low-risk auto repair first, then report real state.
        PayHeal.autoSetup(activity);
        PayWatch.kickOutbox(activity);
        PayDiagCore.Snapshot s = PayWatch.diagSnapshot(activity);
        StringBuilder sb = new StringBuilder();
        sb.append(PayDiagCore.levelLine(s)).append("\n");
        java.util.List<PayDiagCore.Check> list =
                PayDiagCore.checks(s);
        for (int i = 0; i < list.size(); i++) {
            sb.append("\n").append(i + 1).append(". ")
                    .append(list.get(i).line());
        }
        diagResultText.setVisibility(View.VISIBLE);
        diagResultText.setText(sb.toString());
        lastSig = "";
        refresh();
        diagResultText.setVisibility(View.VISIBLE);
        diagResultText.setText(sb.toString());
    }

    private void showChannelTest(String channel) {
        PayDiagCore.Snapshot s = PayWatch.diagSnapshot(activity);
        boolean wx = "wechat".equals(channel);
        long heard = wx ? s.wechatHeardAt : s.alipayHeardAt;
        long parsed = wx ? s.wechatParsedAt : s.alipayParsedAt;
        long cents = wx ? s.wechatParsedCents : s.alipayParsedCents;
        String fail = wx ? s.wechatFailReason : s.alipayFailReason;
        String state = parsed > 0
                ? "已检测到到账通知，识别金额 ¥"
                        + PayWatchCore.formatCents(cents)
                        + "，时间 " + timeText(parsed) + "。"
                : heard > 0
                ? "听到过通知，但还没检测到到账通知。"
                        + (fail.isEmpty() ? "" : "上次原因：" + fail)
                : "还没有检测到任何通知。";
        if (!s.access) {
            state += "\n原因：还没允许读取到账通知，先点自动修复。";
        } else if (!s.connected) {
            state += "\n原因：监听服务没有真实连接，先点自动修复重新连接。";
        }
        new android.app.AlertDialog.Builder(activity)
                .setTitle(wx ? "测试微信到账监听" : "测试支付宝到账监听")
                .setMessage(state + "\n\n"
                        + PayDiagCore.testGuide(channel)
                        + "\n\n" + PayDiagCore.fixGuide(channel))
                .setPositiveButton("知道了", null)
                .setNeutralButton("一键检测", (d, w) -> runDiag())
                .show();
    }

    private void autoRepair() {
        // Only low-risk repairs: reconnect listener, retry unsent
        // arrivals, resync QR codes, refresh state. Never touches
        // the secret, orders or database.
        int retried = PayWatch.retryFailedOutbox(activity);
        PayHeal.autoFix(activity, () -> { lastSig = ""; refresh(); },
                false);
        PayWatch.kickOutbox(activity);
        UiKit.toast(activity, retried > 0
                ? "正在自动修复，并重试 " + retried + " 笔到账"
                : "正在自动修复收款连接");
        runDiag();
    }

    private void renderLog() {
        List<String> records = PayWatch.records(activity);
        if (records.isEmpty()) {
            UiKit.setTextIfChanged(logText,
                    "还没有记录。收到到账通知后会记在这里。");
            return;
        }
        StringBuilder sb = new StringBuilder();
        int cap = Math.min(records.size(), 30);
        for (int i = 0; i < cap; i++) {
            if (i > 0) sb.append('\n');
            sb.append(records.get(i));
        }
        UiKit.setTextIfChanged(logText, sb.toString());
    }
}
