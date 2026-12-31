package com.phoneserver.app;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.DashboardCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.MonitorCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;

import java.util.List;

/**
 * v4.1 stage 2: monitor page.
 *
 * CPU / memory / storage / network / PHP / MariaDB / site
 * health / tunnel / visit trend / uptime / anomaly history /
 * security events, with 1小时/24小时/7天/30天 ranges. Charts
 * draw only samples this app really collected (MetricsStore,
 * one per minute, kept 30 days); a range or metric without
 * real data shows 暂不可用 instead of a fabricated line.
 */
public final class MonitorCenterUi {

    public interface Nav {
        void logs();
        void runtime();
        void files();
        void ai();
        void capability();
    }

    private final Activity activity;
    private final Nav nav;
    private TextView overviewText;
    private TextView detailText;
    private TextView eventsText;
    private LinearLayout chartBox;
    private int range = 1; // 24小时
    private String lastSig = "";
    private final java.util.List<Button> rangeBtns =
            new java.util.ArrayList<>();

    public MonitorCenterUi(Activity activity, Nav nav) {
        this.activity = activity;
        this.nav = nav;
    }

    private int dp(int v) { return UiKit.dp(activity, v); }

    public void build(LinearLayout root) {
        LinearLayout card = UiKit.card(activity, root, "监控概览");
        overviewText = UiKit.label(activity, "", 15, false,
                UiKit.textPrimary(activity));
        overviewText.setSingleLine(false);
        overviewText.setPadding(0, dp(8), 0, 0);
        card.addView(overviewText);
        LinearLayout row = UiKit.row(activity);
        Button logsBtn = UiKit.smallButton(activity, "监控记录");
        logsBtn.setSingleLine(false);
        logsBtn.setOnClickListener(v -> nav.logs());
        Button aiBtn = UiKit.smallButton(activity, "AI 工作空间");
        aiBtn.setSingleLine(false);
        aiBtn.setOnClickListener(v -> nav.ai());
        row.addView(logsBtn);
        row.addView(aiBtn);
        card.addView(row);
        LinearLayout row2 = UiKit.row(activity);
        Button runtimeBtn = UiKit.smallButton(activity, "运行环境");
        runtimeBtn.setSingleLine(false);
        runtimeBtn.setOnClickListener(v -> nav.runtime());
        Button filesBtn = UiKit.smallButton(activity, "文件");
        filesBtn.setSingleLine(false);
        filesBtn.setOnClickListener(v -> nav.files());
        Button capBtn = UiKit.smallButton(activity, "能力中心");
        capBtn.setSingleLine(false);
        capBtn.setOnClickListener(v -> nav.capability());
        row2.addView(runtimeBtn);
        row2.addView(filesBtn);
        row2.addView(capBtn);
        card.addView(row2);
        UiKit.help(activity, card, "monitor-page",
                "这里看网站和手机的真实状态。运行环境里是数据库、"
                        + "PHP、Java 和打开网站的方式；文件里是传文件、"
                        + "改代码、配套文件、发邮件和浏览器管理页；"
                        + "监控记录里是运行记录；能力中心里是定时任务、"
                        + "健康检查、异地备份和告警等。图表只画本机"
                        + "真实采集的数据，没有数据就显示暂不可用。");

        LinearLayout chartCard = UiKit.card(activity, root,
                "趋势（真实采集）");
        LinearLayout rangeRow = UiKit.row(activity);
        for (int i = 0; i < MonitorCore.RANGE_LABELS.length; i++) {
            final int r = i;
            Button b = UiKit.smallButton(activity,
                    MonitorCore.RANGE_LABELS[i]);
            b.setSingleLine(false);
            b.setOnClickListener(v -> {
                range = r;
                restyleRanges();
                refresh();
            });
            rangeBtns.add(b);
            rangeRow.addView(b);
        }
        chartCard.addView(rangeRow);
        chartBox = new LinearLayout(activity);
        chartBox.setOrientation(LinearLayout.VERTICAL);
        chartCard.addView(chartBox);
        restyleRanges();

        LinearLayout detailCard = UiKit.card(activity, root,
                "资源与服务");
        detailText = UiKit.label(activity, "", 14, false,
                UiKit.textPrimary(activity));
        detailText.setSingleLine(false);
        detailText.setPadding(0, dp(8), 0, 0);
        detailCard.addView(detailText);

        LinearLayout eventCard = UiKit.card(activity, root,
                "异常历史与安全事件");
        eventsText = UiKit.label(activity, "", 13, false,
                UiKit.textMuted(activity));
        eventsText.setSingleLine(false);
        eventsText.setTextIsSelectable(true);
        eventsText.setPadding(0, dp(8), 0, 0);
        eventCard.addView(eventsText);

        refresh();
    }

    private void restyleRanges() {
        for (int i = 0; i < rangeBtns.size(); i++) {
            UiKit.setChipSelected(activity, rangeBtns.get(i),
                    i == range);
        }
    }

    public void refresh() {
        if (overviewText == null) return;
        MonitorCore.Sample now = MetricsStore.collect(activity,
                false);
        List<MonitorCore.Sample> all = MetricsStore.samples(
                activity);
        long nowMs = System.currentTimeMillis();
        List<MonitorCore.Sample> inRange = MonitorCore.inRange(
                all, range, nowMs);
        // Signature gate: rebuild charts at most when the minute,
        // sample count or service state changes, not every tick.
        String sig = range + "|" + (nowMs / 60_000L) + "|"
                + all.size() + "|" + ServerService.isRunning()
                + "|" + ServerService.tunnelState() + "|"
                + V2Manager.mariaRunning();
        if (sig.equals(lastSig)) return;
        lastSig = sig;
        renderOverview(now, inRange);
        renderCharts(all, nowMs);
        renderDetail(now, inRange);
        renderEvents();
    }

    private void renderOverview(MonitorCore.Sample now,
                                List<MonitorCore.Sample> inRange) {
        boolean running = ServerService.isRunning();
        String siteName = currentSiteName();
        StringBuilder sb = new StringBuilder();
        sb.append(running ? "网站运行中" : "网站已停止");
        if (!siteName.isEmpty()) {
            sb.append(" · 当前「").append(siteName).append("」");
        }
        if (running) {
            sb.append("\n已运行 ").append(DashboardCore
                    .formatUptimeSec(ServerService.uptimeMs() / 1000));
            sb.append(" · 今日外部访问 ")
                    .append(VisitStats.todayExternal(activity))
                    .append(" · 累计 ")
                    .append(VisitStats.totalExternal(activity));
        }
        ServerService.TunnelState tunnel =
                ServerService.tunnelState();
        sb.append("\n公网：").append(tunnel
                == ServerService.TunnelState.ON ? "已开启"
                : tunnel == ServerService.TunnelState.CONNECTING
                        ? "正在开启"
                        : tunnel == ServerService.TunnelState.FAILED
                                ? "开启失败" : "未开启");
        long latency = tunnel == ServerService.TunnelState.ON
                ? ServerService.tunnelLatencyMs() : -1;
        if (latency > 0) {
            sb.append(" · 打开速度 ")
                    .append(DashboardCore.formatLatency(latency))
                    .append("（")
                    .append(DashboardCore.latencyRating(latency))
                    .append("）");
        }
        int runningPct = MonitorCore.runningPercent(inRange);
        sb.append("\n").append(MonitorCore.RANGE_LABELS[range])
                .append("内采样 ").append(inRange.size()).append(" 次");
        if (runningPct >= 0) {
            sb.append(" · 服务器运行占比 ").append(runningPct)
                    .append("%");
        } else {
            sb.append(" · 运行占比暂不可用（还没采集到数据）");
        }
        String err = ServerService.lastError();
        if (!running && err != null && !err.isEmpty()) {
            sb.append("\n上次启动失败：").append(err);
        }
        sb.append("\n").append(AiButlerUi.lastDiagnosisLine(
                activity));
        UiKit.setTextIfChanged(overviewText, sb.toString());
    }

    private void renderCharts(List<MonitorCore.Sample> all,
                              long nowMs) {
        chartBox.removeAllViews();
        addChart(all, nowMs, "cpu", "本应用 CPU（占整机算力 %）");
        addChart(all, nowMs, "mem", "整机内存占用（%）");
        addChart(all, nowMs, "latency", "外网打开延迟（ms）");
        // Visit trend from real history events, bucketed by day.
        TextView visitTitle = UiKit.label(activity,
                "访问趋势（历史事件计数）", 13.5f, true,
                UiKit.textPrimary(activity));
        visitTitle.setSingleLine(false);
        visitTitle.setPadding(0, dp(12), 0, 0);
        chartBox.addView(visitTitle);
        CapabilityCore.Traffic traffic =
                VisitStats.rollingTraffic(activity, nowMs);
        TextView visitText = UiKit.label(activity,
                "近1小时 " + traffic.visits1h + " 次 · 近24小时 "
                        + traffic.visits24h + " 次 · 近7天 "
                        + traffic.visits7d + " 次"
                        + "\n（外部访客打开页面计数，不含图片样式文件，"
                        + "本机打开另计：近24小时 " + traffic.local24h
                        + " 次；今日外部访问 "
                        + VisitStats.todayExternal(activity) + "）",
                13.5f, false, UiKit.textMuted(activity));
        visitText.setSingleLine(false);
        visitText.setPadding(0, dp(4), 0, 0);
        chartBox.addView(visitText);
    }

    private void addChart(List<MonitorCore.Sample> all, long nowMs,
                          String metric, String title) {
        TextView tv = UiKit.label(activity, title, 13.5f, true,
                UiKit.textPrimary(activity));
        tv.setSingleLine(false);
        tv.setPadding(0, dp(12), 0, 0);
        chartBox.addView(tv);
        double[] buckets = MonitorCore.bucketAverages(all, range,
                nowMs, 24, metric);
        if (!MonitorCore.hasAny(buckets)) {
            TextView empty = UiKit.label(activity,
                    "暂不可用：这个时间段还没有真实采集数据，"
                            + "保持 APP 运行一会儿就会有。",
                    13, false, UiKit.textMuted(activity));
            empty.setSingleLine(false);
            empty.setPadding(0, dp(4), 0, 0);
            chartBox.addView(empty);
            return;
        }
        LineChart chart = new LineChart(buckets,
                UiKit.accent(activity));
        chart.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));
        chartBox.addView(chart);
        double last = -1, max = -1;
        for (double v : buckets) {
            if (v >= 0) { last = v; max = Math.max(max, v); }
        }
        TextView note = UiKit.label(activity,
                "最近 " + Math.round(last) + " · 峰值 "
                        + Math.round(max) + "（"
                        + MonitorCore.RANGE_LABELS[range] + "）",
                11.5f, false, UiKit.textMuted(activity));
        note.setSingleLine(false);
        chartBox.addView(note);
    }

    private void renderDetail(MonitorCore.Sample now,
                              List<MonitorCore.Sample> inRange) {
        StringBuilder sb = new StringBuilder();
        sb.append("CPU（本应用进程，占整机算力，不含 PHP/数据库）：").append(now.cpuPct >= 0
                ? now.cpuPct + "%" : "暂不可用");
        sb.append("\n内存（整机）：").append(now.memPct >= 0
                ? now.memPct + "%" : "暂不可用");
        sb.append("\n存储剩余：").append(now.storageFreeMb >= 0
                ? now.storageFreeMb + " MB" : "暂不可用");
        long[] net = MonitorCore.networkDelta(inRange);
        sb.append("\n网络（本应用，")
                .append(MonitorCore.RANGE_LABELS[range]).append("）：");
        if (net[0] < 0 && net[1] < 0) {
            sb.append("暂不可用（采样不足）");
        } else {
            sb.append("下载 ").append(net[0] < 0 ? "暂不可用"
                    : DashboardCore.formatBytes(net[0]))
                    .append(" · 上传 ").append(net[1] < 0
                            ? "暂不可用"
                            : DashboardCore.formatBytes(net[1]));
        }
        sb.append("\nPHP：").append(phpLine());
        sb.append("\nMariaDB：").append(V2Manager.mariaRunning()
                ? "运行中" : "未运行");
        String mariaErr = V2Manager.mariaError();
        if (!V2Manager.mariaRunning() && mariaErr != null
                && !mariaErr.isEmpty()) {
            sb.append("（").append(mariaErr).append("）");
        }
        sb.append("\n网站健康：").append(healthLine());
        sb.append("\n隧道：").append(tunnelLine());
        List<String> warnings = MonitorCore.resourceWarnings(now,
                CapabilityRunner.thresholds(activity));
        if (!warnings.isEmpty()) {
            sb.append("\n资源预警：");
            for (String w : warnings) sb.append("\n· ").append(w);
        }
        UiKit.setTextIfChanged(detailText, sb.toString());
    }

    private String phpLine() {
        try {
            SiteStore store = new SiteStore(activity.getFilesDir(),
                    AppState.phpRuntimeAvailable(activity),
                    AppState.javaRuntimeAvailable(activity));
            SiteStore.Site site = store.loadSite(
                    AppState.currentSiteId(activity));
            if (site == null) return "还没有网站";
            SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
            String v = cfg.phpVersion == null
                    || cfg.phpVersion.isEmpty() ? "默认"
                            : cfg.phpVersion;
            return site.typeLabel + " · PHP " + v
                    + (ServerService.isRunning() ? " · 运行中"
                            : " · 已停止");
        } catch (Throwable e) {
            return "暂不可用";
        }
    }

    private String healthLine() {
        String state = AppState.safeString(activity,
                CapabilityRunner.PREF_HEALTH_STATE, "");
        boolean on = AppState.safeBoolean(activity,
                CapabilityRunner.PREF_HEALTH_ON, false);
        if (state.isEmpty()) {
            return on ? "自动检查已开，还没出结果"
                    : "自动检查未开（能力中心里开）";
        }
        try {
            return CapabilityCore.healthLabel(
                    CapabilityCore.Health.valueOf(state))
                    + (on ? " · 自动检查中" : " · 上次检查结果");
        } catch (Exception e) {
            return "暂不可用";
        }
    }

    private String tunnelLine() {
        ServerService.TunnelState t = ServerService.tunnelState();
        String base = t == ServerService.TunnelState.ON ? "已连接"
                : t == ServerService.TunnelState.CONNECTING
                        ? "连接中"
                        : t == ServerService.TunnelState.FAILED
                                ? "连接失败" : "未开启";
        String provider = ServerService.tunnelProviderLabel();
        if (provider != null && !provider.isEmpty()
                && t == ServerService.TunnelState.ON) {
            base += " · " + provider;
        }
        return base;
    }

    private void renderEvents() {
        List<String> lines = HistoryLog.readLines(activity,
                HistoryCore.MAX_LINES);
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (int i = lines.size() - 1; i >= 0 && shown < 20; i--) {
            String[] p = HistoryCore.parse(lines.get(i));
            if (p == null) continue;
            boolean anomaly = HistoryCore.ANOMALY.equals(p[1]);
            boolean security = p[2] != null
                    && (p[2].contains("警告页")
                            || p[2].contains("安全")
                            || p[2].contains("密码"));
            boolean probeFail = HistoryCore.PROBE.equals(p[1])
                    && p[2] != null && p[2].contains("失败");
            if (!anomaly && !security && !probeFail) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(HistoryCore.display(lines.get(i)));
            shown++;
        }
        if (shown == 0) {
            sb.append("暂无异常或安全事件。通道失败、备份失败、"
                    + "探活失败和安全警告会记在这里。");
        }
        UiKit.setTextIfChanged(eventsText, sb.toString());
    }

    private String currentSiteName() {
        try {
            SiteStore store = new SiteStore(activity.getFilesDir(),
                    AppState.phpRuntimeAvailable(activity),
                    AppState.javaRuntimeAvailable(activity));
            SiteStore.Site site = store.loadSite(
                    AppState.currentSiteId(activity));
            return site == null ? "" : site.name;
        } catch (Throwable e) {
            return "";
        }
    }

    /** Minimal line chart; -1 buckets are gaps, never invented. */
    private final class LineChart extends View {
        private final double[] values;
        private final int color;

        LineChart(double[] values, int color) {
            super(activity);
            this.values = values;
            this.color = color;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            double max = 0;
            for (double v : values) max = Math.max(max, v);
            if (max <= 0) max = 1;
            float w = getWidth();
            float h = getHeight();
            float pad = dp(6);
            Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
            grid.setColor(UiKit.stroke(activity));
            grid.setStrokeWidth(1f);
            canvas.drawLine(pad, h - pad, w - pad, h - pad, grid);
            Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
            line.setColor(color);
            line.setStrokeWidth(dp(2));
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setColor(color);
            dot.setStyle(Paint.Style.FILL);
            Path path = new Path();
            boolean started = false;
            for (int i = 0; i < values.length; i++) {
                double v = values[i];
                if (v < 0) { started = false; continue; }
                float x = pad + (w - 2 * pad) * i
                        / Math.max(1, values.length - 1);
                float y = h - pad - (float) ((h - 2 * pad) * v / max);
                if (!started) {
                    path.moveTo(x, y);
                    started = true;
                } else {
                    path.lineTo(x, y);
                }
                canvas.drawCircle(x, y, dp(2), dot);
            }
            canvas.drawPath(path, line);
        }
    }
}
