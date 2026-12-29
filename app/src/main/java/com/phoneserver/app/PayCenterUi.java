package com.phoneserver.app;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.phoneserver.app.core.DashboardCore;
import com.phoneserver.app.core.PayAnalyticsCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.PayQrCore;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * v4.1 stage 2: professional payment page.
 *
 * Top: today's receipts / count / auto-confirmed / WeChat /
 * Alipay (auto-confirmed only — manual confirmations never
 * enter these numbers). Trend: last 7 days from real DONE
 * events, empty state when there is no data (no fake curve).
 * Transactions with filters 全部/待匹配/已核验/已完成/待人工/
 * 异常， plus listener state, notification permission, payment
 * configuration and transaction log. Every existing payment
 * capability stays in the payment centre one tap away.
 */
public final class PayCenterUi {

    private final Activity activity;
    private TextView headlineText;
    private TextView anomalyText;
    private LinearLayout trendBox;
    private LinearLayout listBox;
    private TextView listenerText;
    private TextView logText;
    private int filter = PayAnalyticsCore.FILTER_ALL;
    private String lastSig = "";
    private final java.util.List<Button> filterBtns =
            new java.util.ArrayList<>();

    public PayCenterUi(Activity activity) {
        this.activity = activity;
    }

    private int dp(int v) { return UiKit.dp(activity, v); }

    public void build(LinearLayout root) {
        LinearLayout card = UiKit.card(activity, root, "收款经营");
        headlineText = UiKit.label(activity, "", 15, false,
                UiKit.textPrimary(activity));
        headlineText.setSingleLine(false);
        headlineText.setPadding(0, dp(8), 0, 0);
        card.addView(headlineText);
        anomalyText = UiKit.label(activity, "", 14, false,
                UiKit.textMuted(activity));
        anomalyText.setSingleLine(false);
        anomalyText.setPadding(0, dp(8), 0, 0);
        card.addView(anomalyText);
        LinearLayout row = UiKit.row(activity);
        Button centreBtn = UiKit.smallButton(activity, "打开收款中心");
        centreBtn.setSingleLine(false);
        centreBtn.setOnClickListener(v -> PayWatchUi.show(activity));
        Button manualBtn = UiKit.smallButton(activity, "待人工处理");
        manualBtn.setSingleLine(false);
        manualBtn.setOnClickListener(v -> PayWatchUi.show(activity));
        row.addView(centreBtn);
        row.addView(manualBtn);
        card.addView(row);
        UiKit.help(activity, card, "pay-page",
                "今日金额和笔数只算 APP 自动确认到账的，人工确认的"
                        + "不混进自动统计；微信、支付宝分开显示。"
                        + "待匹配是已收到到账通知、还在等商城确认的；"
                        + "待人工是金额对不上多笔订单、需要你手动确认的；"
                        + "回调失败是通知商城没成功、会自动重试的。"
                        + "上传收款码、开通检查、手动确认都在收款中心里。");

        LinearLayout trendCard = UiKit.card(activity, root,
                "近7天收款趋势（自动确认）");
        trendBox = new LinearLayout(activity);
        trendBox.setOrientation(LinearLayout.VERTICAL);
        trendCard.addView(trendBox);

        LinearLayout listCard = UiKit.card(activity, root, "交易列表");
        for (int rowI = 0; rowI < 2; rowI++) {
            LinearLayout line = UiKit.row(activity);
            int from = rowI * 3;
            int to = Math.min(from + 3,
                    PayAnalyticsCore.FILTER_LABELS.length);
            for (int i = from; i < to; i++) {
                final int f = i;
                Button b = UiKit.smallButton(activity,
                        PayAnalyticsCore.FILTER_LABELS[i]);
                b.setSingleLine(false);
                b.setOnClickListener(v -> {
                    filter = f;
                    restyleFilters();
                    refresh();
                });
                filterBtns.add(b);
                line.addView(b);
            }
            listCard.addView(line);
        }
        listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listCard.addView(listBox);
        restyleFilters();

        LinearLayout stateCard = UiKit.card(activity, root,
                "监听与配置");
        listenerText = UiKit.label(activity, "", 14, false,
                UiKit.textPrimary(activity));
        listenerText.setSingleLine(false);
        listenerText.setPadding(0, dp(8), 0, 0);
        stateCard.addView(listenerText);
        Button setupBtn = UiKit.smallButton(activity,
                "去收款中心开通 / 检查");
        setupBtn.setSingleLine(false);
        setupBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setupBtn.setOnClickListener(v -> PayWatchUi.show(activity));
        stateCard.addView(setupBtn);

        LinearLayout logCard = UiKit.card(activity, root, "交易日志");
        logText = UiKit.label(activity, "", 13, false,
                UiKit.textMuted(activity));
        logText.setSingleLine(false);
        logText.setTextIsSelectable(true);
        logText.setPadding(0, dp(8), 0, 0);
        logCard.addView(logText);

        refresh();
    }

    private void restyleFilters() {
        for (int i = 0; i < filterBtns.size(); i++) {
            UiKit.setChipSelected(activity, filterBtns.get(i),
                    i == filter);
        }
    }

    public void refresh() {
        if (headlineText == null) return;
        try {
            PayQrCore.Today today = PayWatch.todaySummary(activity);
            PayOutboxCore.Stats stats = PayWatch.payStats(activity);
            List<PayOutboxCore.Event> events =
                    PayWatch.outboxEvents(activity);
            // Signature gate: the 5s ticker must not rebuild the
            // list under the user's finger when nothing changed.
            StringBuilder sig = new StringBuilder()
                    .append(filter).append('|').append(today.cents)
                    .append('|').append(today.count).append('|')
                    .append(stats.waiting).append('|')
                    .append(stats.manual).append('|')
                    .append(stats.failed).append('|')
                    .append(PayWatch.listenerConnected()).append('|')
                    .append(PayWatch.records(activity).size());
            for (PayOutboxCore.Event e : events) {
                sig.append('|').append(e.id).append(e.state);
            }
            if (sig.toString().equals(lastSig)) return;
            lastSig = sig.toString();
            String split = today.channelSplitComplete()
                    || today.count == 0
                    ? "微信 " + DashboardCore.formatMoneyCents(
                            today.wechatCents)
                            + " · " + today.wechatCount + " 笔"
                            + "\n支付宝 "
                            + DashboardCore.formatMoneyCents(
                                    today.alipayCents)
                            + " · " + today.alipayCount + " 笔"
                    : "微信 / 支付宝分开的数暂时不可用";
            UiKit.setTextIfChanged(headlineText,
                    "今日收款 " + DashboardCore.formatMoneyCents(
                            today.cents)
                            + " · " + today.count + " 笔"
                            + "\n今日自动确认 " + today.count + " 笔"
                            + "（人工确认不计入）\n" + split);
            UiKit.setTextIfChanged(anomalyText,
                    "待匹配 " + stats.waiting
                            + " 笔 · 待人工 " + stats.manual
                            + " 笔 · 回调失败 " + stats.failed + " 笔"
                            + (stats.anomaly() == 0
                                    ? "\n现在没有需要你处理的收款。"
                                    : "\n点「打开收款中心」处理，"
                                            + "到账记录不会丢。"));
            renderTrend(events);
            renderList(events);
            renderState();
            renderLog();
        } catch (Exception e) {
            UiKit.setTextIfChanged(headlineText,
                    "收款数据暂时读不到，稍后再看。");
            UiKit.setTextIfChanged(anomalyText, "");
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
                "只统计自动确认到账；人工确认不进入趋势。",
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
                    "这个筛选下暂无交易。", 13.5f, false,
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
                    .append(PayAnalyticsCore.stateLabel(e));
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
                    "只显示最近 " + cap + " 笔，全部记录在收款中心。",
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
        sb.append("收款监听：").append(enabled ? "已开启" : "未开启")
                .append("\n通知使用权：")
                .append(access ? "已允许" : "未允许（读不到到账通知）")
                .append("\n监听连接：")
                .append(connected ? "已连接" : "未连接");
        String heartbeat = PayWatch.listenerHeartbeatLine();
        if (heartbeat != null && !heartbeat.isEmpty()) {
            sb.append("\n").append(heartbeat);
        }
        sb.append("\n支付配置：").append(PayWatchUi.summary(activity));
        UiKit.setTextIfChanged(listenerText, sb.toString());
    }

    private void renderLog() {
        List<String> records = PayWatch.records(activity);
        if (records.isEmpty()) {
            UiKit.setTextIfChanged(logText,
                    "暂无交易日志。收到到账通知后会记在这里。");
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
